package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.widget.PopupWindow;

/**
 * 弹窗自身输入框的输入法抬升（用户规格：点击弹窗里的 EditText 唤起输入法时，
 * 弹窗要像 {@code DialogPlus}（Dialog 宿主，窗口随 {@code adjustResize} 原生上移）那样
 * 正好抬到输入法上方一层，不被键盘盖住）。
 *
 * <p>为什么现有链路不够：决斗内的输入类弹窗（宣言卡片、录像保存/重命名、卡组与分类重命名
 * 统一走的 {@code EditTextDialog}）都是 {@code PopupWindow}，且被 {@code DraggablePopupHelper}
 * 包装成铺满窗口的层。系统对全屏窗口忽略 {@code SOFT_INPUT_ADJUST_RESIZE}，键盘直接画在
 * 弹窗之上；{@code ImePopupAdjuster} 的抬升只由「聊天输入框被抬高」驱动，点击弹窗自己的
 * 输入框时不能依赖它。
 *
 * <p>实现：弹窗显示期间按 {@link #TICK_MS} 轮询（键盘升降是带动画的连续 resize，一次性
 * 回调取不到终值），用与 {@code YGOProActivityBase#applyImeBottomCover} 同源的权威来源量键盘
 * 顶边——API 30+ 取窗口 insets 的 {@code WindowInsets.Type.ime()}（优先弹窗自身窗口，其次
 * Activity 窗口），更早版本退回 {@code getWindowVisibleDisplayFrame}——再让面板底边停在
 * 键盘顶边之上 {@link #GAP_DP}dp。
 *
 * <p><b>位移由拖拽层统一写</b>：面板的 translationY 同时被拖拽（{@code DragFrameLayout}）
 * 与抬升使用，若两方各写各的就会每轮互相覆盖（拖到别处被拉回原位、拖动不跟手、幅度跳变）。
 * 故抬升只设置拖拽层的「附加纵向偏移」（{@link DragFrameLayoutBase#setExtraTranslationY}），
 * 由该层把 {@code 拖拽量 + 抬升量} 合成后一次写入子视图：拖拽期间抬升保持叠加、跟手不跳；
 * 键盘收起只清空附加偏移，面板留在拖到的位置而不回弹。未包装的弹窗直接写 translationY。
 *
 * <p>登记随面板视图 detach 自动注销。
 */
public final class ImeDialogLift {

    /** 键盘升降动画期间逐轮解算的间隔 */
    private static final long TICK_MS = 80L;
    /** 抬升后弹窗底边与键盘顶边保留的间隙 */
    private static final int GAP_DP = 8;

    private ImeDialogLift() {
    }

    /**
     * 登记弹窗参与「自身输入框驱动」的输入法抬升。
     *
     * @param popup 已显示的弹窗
     * @param panel 弹窗里的对话框面板（PopupWindow 内容视图，即被拖拽/居中的那块）
     */
    public static void attach(PopupWindow popup, View panel) {
        if (popup == null || panel == null) return;
        Activity act = resolveActivity(panel.getContext());
        if (act == null || act.getWindow() == null) return;
        final View decor = act.getWindow().getDecorView();
        if (decor == null || decor.getWindowToken() == null) return;
        final int gapPx = (int) (GAP_DP * panel.getResources().getDisplayMetrics().density);
        // 拖拽层必须沿父链查找：PopupWindow 内容视图的 getRootView() 返回的是窗口根
        // PopupDecorView（内容外面还包了一层），并不是 DragFrameLayout，用它做 instanceof
        // 会永远落空而退回直接写 panel.translationY（与拖拽互相覆盖——回弹/不跟手）
        final DragFrameLayoutBase layer = findDragLayer(panel);
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!popup.isShowing() || panel.getWindowToken() == null) {
                    setLift(panel, layer, 0f);
                    return;   // 弹窗已关闭：停止轮询（detach 回调也会移除）
                }
                applyLift(panel, layer, decor, gapPx);
                handler.postDelayed(this, TICK_MS);
            }
        };
        panel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                panel.removeOnAttachStateChangeListener(this);
                handler.removeCallbacks(tick);
                setLift(panel, layer, 0f);
            }
        });
        handler.post(tick);
    }

    /** 沿父链找所在拖拽包装层（未包装弹窗返回 null） */
    private static DragFrameLayoutBase findDragLayer(View panel) {
        View v = panel;
        while (v != null) {
            if (v instanceof DragFrameLayoutBase) return (DragFrameLayoutBase) v;
            ViewParent parent = v.getParent();
            v = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    /** 按当前键盘顶边解算面板上移量（幂等，可在轮询中反复调用） */
    private static void applyLift(View panel, DragFrameLayoutBase layer, View decor, int gapPx) {
        if (panel.getHeight() <= 0) return;
        int keyboardTop = imeTop(decor, panel);
        if (keyboardTop <= 0) {
            setLift(panel, layer, 0f);
            return;
        }
        int[] loc = new int[2];
        panel.getLocationOnScreen(loc);
        // getLocationOnScreen 含 translationY：减掉还原成布局位置，避免逐轮叠加
        int baseTop = Math.round(loc[1] - panel.getTranslationY());
        int panelBottom = baseTop + panel.getHeight();
        int overlap = panelBottom - keyboardTop + gapPx;
        setLift(panel, layer, overlap > 0 ? -overlap : 0f);
    }

    /** 下发抬升量：包装弹窗交给拖拽层与拖拽量合成写入，未包装的直接写 translationY */
    private static void setLift(View panel, DragFrameLayoutBase layer, float dy) {
        if (layer != null) {
            layer.setExtraTranslationY(dy);
            return;
        }
        panel.setTranslationY(dy);
    }

    /**
     * 输入法顶边（屏幕坐标）；未显示返回 -1。
     * <p>检测源按可靠性排序：弹窗自身窗口的 insets → Activity 窗口的 insets → 窗口可视帧。
     * 点弹窗内 EditText 时输入连接属于 PopupWindow，IME insets 可能只派发给它的窗口，
     * 只看 Activity 窗口会得到「键盘未显示」的假象。
     */
    private static int imeTop(View decor, View panel) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            View popupRoot = panel.getRootView();
            if (popupRoot != null && popupRoot.isAttachedToWindow()) {
                WindowInsets pi = popupRoot.getRootWindowInsets();
                if (pi != null && pi.isVisible(WindowInsets.Type.ime())) {
                    int ime = pi.getInsets(WindowInsets.Type.ime()).bottom;
                    if (ime > 0) {
                        int[] pl = new int[2];
                        popupRoot.getLocationOnScreen(pl);
                        return pl[1] + popupRoot.getHeight() - ime;
                    }
                }
            }
            WindowInsets ai = decor.getRootWindowInsets();
            if (ai != null) {
                if (ai.isVisible(WindowInsets.Type.ime())) {
                    int ime = ai.getInsets(WindowInsets.Type.ime()).bottom;
                    if (ime > 0) {
                        int[] dl = new int[2];
                        decor.getLocationOnScreen(dl);
                        return dl[1] + decor.getHeight() - ime;
                    }
                } else {
                    return -1;
                }
            }
        }
        int[] dl = new int[2];
        decor.getLocationOnScreen(dl);
        int windowBottom = dl[1] + decor.getHeight();
        if (windowBottom <= 0) return -1;
        Rect frame = new Rect();
        decor.getWindowVisibleDisplayFrame(frame);
        if (windowBottom - frame.bottom > windowBottom * 0.15f) {
            return frame.bottom;
        }
        return -1;
    }

    private static Activity resolveActivity(Context ctx) {
        while (ctx instanceof ContextWrapper) {
            if (ctx instanceof Activity) return (Activity) ctx;
            ctx = ((ContextWrapper) ctx).getBaseContext();
        }
        return null;
    }
}
