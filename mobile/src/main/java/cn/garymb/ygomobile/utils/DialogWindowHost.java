package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.PopupWindow;

import cn.garymb.ygomobile.lite.R;

/**
 * 以 Dialog 承载全窗口 lobby 弹窗的窗口外壳（替代原来的 PopupWindow 宿主）。
 * <p>
 * 动机：PopupWindow 的 PopupDecorView 在把返回键下发给内容层之前就自行 {@code dismiss}，
 * 内容层（OnKeyListener / 重写 dispatchKeyEvent）一律拦不到，含输入框的弹窗因此会随
 * 物理返回键与手势返回关闭。这里改用 Dialog 作窗口宿主：窗口保持可获焦，EditText 输入
 * 法照常可用；同时在 {@code dispatchKeyEvent} 里直接吞掉 BACK/ESCAPE，物理返回键与
 * 手势返回（targetSdk 低于 33 时按旧管线以返回键下发）都不会关闭弹窗——关闭只走界面上
 * 的退出键。
 * <p>
 * 内容仍套 {@link DraggablePopupHelper#createFullWindowWrapper} 的全窗口包装层：内容
 * 居中、按方向解算尺寸、内容区之外的触摸继续转发给 Activity，与 PopupWindow 版本行为
 * 一致；弹窗按用户规格不可拖动。窗口全屏非浮动（键盘只按 adjustResize 收缩）、透明
 * 背景、不压暗。
 */
public class DialogWindowHost {
    private final Dialog dialog;
    private PopupWindow.OnDismissListener dismissListener;

    public DialogWindowHost(Context context, View contentView, int designW, int designH,
                            boolean swapForPortrait, String dialogId) {
        DraggablePopupHelper helper = new DraggablePopupHelper(context, dialogId);
        View wrapper = helper.createFullWindowWrapper(contentView, designW, designH, swapForPortrait);
        dialog = new Dialog(context, R.style.AppTheme_BlockingLobbyDialog) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                int keyCode = event.getKeyCode();
                if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    // 物理返回键/ESC 一律吞掉：本窗只允许界面上的退出键关闭
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            @Override
            public void onBackPressed() {
                // 返回手势在个别 ROM/旧管线上直接走 onBackPressed：同样不关闭
            }
        };
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);
        if (wrapper != null) {
            dialog.setContentView(wrapper);
        } else {
            dialog.setContentView(contentView);
        }
        dialog.setOnDismissListener(d -> {
            if (dismissListener != null) dismissListener.onDismiss();
        });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            // 只按 adjustResize 收缩；初始不自动弹键盘（进入窗口时焦点落在首个输入框上也不拉起输入法）
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
            window.setWindowAnimations(R.style.PopupCenterAnimation);
        }
    }

    /** 沿用 PopupWindow 的监听器类型：调用方原有的 internal/external 两层 dismiss 逻辑无需改动 */
    public void setOnDismissListener(PopupWindow.OnDismissListener listener) {
        this.dismissListener = listener;
    }

    public void show() {
        if (dialog.isShowing()) return;
        Context context = dialog.getContext();
        if (context instanceof Activity) {
            Activity activity = (Activity) context;
            if (activity.isFinishing() || activity.isDestroyed()) return;
        }
        try {
            dialog.show();
        } catch (Throwable ignored) {
            // 窗口令牌失效（Activity 收尾中）等瞬态异常：放弃本次显示，不影响调用方状态
            return;
        }
        // show 之后按全屏重设一次布局：个别 ROM 上浮动/非浮动主题会在首次显示时套用默认尺寸
        Window window = dialog.getWindow();
        if (window == null) return;
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        // 沿用宿主 Activity 的沉浸式系统栏标志：Dialog 是独立窗口，默认会重新露出系统栏，
        // 使包装层的「全屏」尺寸与弹窗版不一致（内容居中与跨窗口触摸转发都以全屏为基准）
        if (context instanceof Activity) {
            View activityDecor = ((Activity) context).getWindow().getDecorView();
            window.getDecorView().setSystemUiVisibility(activityDecor.getSystemUiVisibility());
        }
    }

    public void dismiss() {
        if (dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    public boolean isShowing() {
        return dialog.isShowing();
    }

    public Dialog getDialog() {
        return dialog;
    }
}
