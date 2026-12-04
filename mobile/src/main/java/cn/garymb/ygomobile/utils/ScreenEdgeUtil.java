package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.RoundedCorner;
import android.view.View;
import android.view.WindowInsets;
import android.widget.PopupWindow;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** 屏幕边缘适配：竖屏贴底按钮行按屏幕底部实际显示范围左右内缩，整窗屏蔽左右边缘手势返回 */
public class ScreenEdgeUtil {

    /** 系统对单侧手势排除带宽度的上限（dp），超出则整组请求会被系统忽略 */
    private static final float GESTURE_EXCLUSION_DP = 24f;
    /** 厂商只暴露「有圆角」标志而不给半径时（vivo）的缺省内缩量（dp） */
    private static final float FALLBACK_CORNER_DP = 24f;
    /** 每侧最多让出的屏宽比例，防止异常半径把整行挤没 */
    private static final float MAX_INSET_RATIO = 0.125f;
    /** 各厂商在 android 包下公开的屏幕圆角半径资源名（探不到即为 0，不参与计算） */
    private static final String[] CORNER_RADIUS_DIMENS = {
            "rounded_corner_radius_bottom", "rounded_corner_radius",
            "rounded_corner_radius_top", "screen_round_corner_radius"};

    /** 边缘手势排除区的布局监听：旋转/窗口尺寸变化后按新的 DecorView 尺寸重算排除带 */
    private static View.OnLayoutChangeListener sGestureLayoutListener;
    /** 弹窗窗口各自的排除带监听（弱引用键：窗口销毁后条目可被回收） */
    private static final Map<View, View.OnLayoutChangeListener> sWindowGestureListeners = new WeakHashMap<>();

    /**
     * 竖屏贴屏幕底缘的横向按钮行按底部实际显示范围设置左右内边距（幂等，可重复调用）：
     * 圆角机上贴边的设置按钮/聊天输入框会被物理圆角裁掉，横屏按钮列贴左侧不属本适配范围。
     */
    public static void applyBottomRowInset(final View row) {
        if (row == null) return;
        if (row.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT) {
            return;
        }
        // rootWindowInsets 要等视图随窗口完成首次遍历后才拿得到，推迟到布局完成再算
        row.post(new Runnable() {
            @Override
            public void run() {
                WindowInsets insets = row.getRootWindowInsets();
                if (insets == null) return;
                Context context = row.getContext();
                int screenWidth = row.getRootView().getWidth();
                if (screenWidth <= 0) {
                    screenWidth = context.getResources().getDisplayMetrics().widthPixels;
                }
                int left = edgeInset(context, insets, screenWidth, true);
                int right = edgeInset(context, insets, screenWidth, false);
                if (row.getPaddingLeft() == left && row.getPaddingRight() == right) return;
                row.setPadding(left, row.getPaddingTop(), right, row.getPaddingBottom());
            }
        });
    }

    /** 单侧让位宽度：刘海安全区与屏幕底部圆角切割取大，再按屏宽比例限幅（瀑布屏 insets 非公开 API，不参与） */
    private static int edgeInset(Context context, WindowInsets insets, int screenWidth,
                                 boolean left) {
        int inset = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            DisplayCutout cutout = insets.getDisplayCutout();
            if (cutout != null) {
                inset = left ? cutout.getSafeInsetLeft() : cutout.getSafeInsetRight();
            }
        }
        inset = Math.max(inset, cornerInset(context, insets, left));
        return Math.min(inset, Math.round(screenWidth * MAX_INSET_RATIO));
    }

    /** 屏幕底部圆角切掉的横向宽度：Android 12+ 取 RoundedCorner 半径，更低版本探测厂商资源/标志 */
    private static int cornerInset(Context context, WindowInsets insets, boolean left) {
        int radius = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            RoundedCorner corner = insets.getRoundedCorner(left
                    ? RoundedCorner.POSITION_BOTTOM_LEFT : RoundedCorner.POSITION_BOTTOM_RIGHT);
            if (corner != null) {
                radius = corner.getRadius();
            }
        }
        if (radius <= 0) {
            radius = vendorCornerRadius(context);
        }
        // 贴底行被导航栏顶起（未走沉浸式）时圆角裁不到内容，不必让位
        if (radius <= 0 || bottomInset(insets) >= radius) {
            return 0;
        }
        return radius;
    }

    /** 导航栏占位高度：Android 11+ 按可见态取导航栏 insets，更早版本取系统窗口底内缩 */
    private static int bottomInset(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
        }
        return insets.getSystemWindowInsetBottom();
    }

    /** 厂商圆角半径：MIUI/澎湃公开 rounded_corner_radius_bottom/top 资源，vivo 仅有圆角标志取缺省值 */
    private static int vendorCornerRadius(Context context) {
        int radius = 0;
        for (String name : CORNER_RADIUS_DIMENS) {
            int id = context.getResources().getIdentifier(name, "dimen", "android");
            if (id > 0) {
                radius = Math.max(radius, context.getResources().getDimensionPixelSize(id));
            }
        }
        if (radius <= 0 && isVivoRoundedCorner()) {
            radius = dp2px(context, FALLBACK_CORNER_DP);
        }
        return radius;
    }

    /** vivo 圆角标志：android.util.FtFeature.isFeatureSupport(VIVO_FILLET)，非 vivo 机型直接为假 */
    private static boolean isVivoRoundedCorner() {
        try {
            Class<?> ftFeature = Class.forName("android.util.FtFeature");
            Method method = ftFeature.getMethod("isFeatureSupport", int.class);
            return Boolean.TRUE.equals(method.invoke(ftFeature, ScreenUtil.VIVO_FILLET));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 屏蔽左右边缘的系统手势返回（Android 10+）：给 DecorView 两侧设满系统允许宽度的排除带
     * 并贯通整屏高度，整窗生效，贴边拖卡不再被边缘返回抢走触摸；旋转后重设，低版本无此 API。
     */
    public static void blockEdgeBackGesture(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || activity == null) return;
        final View decor = activity.getWindow().getDecorView();
        if (sGestureLayoutListener == null) {
            sGestureLayoutListener = new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                           int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    applyEdgeExclusion(v);
                }
            };
        }
        // 同一 DecorView 反复进入（旋转重建/回前台）先摘再挂，避免监听叠加
        decor.removeOnLayoutChangeListener(sGestureLayoutListener);
        decor.addOnLayoutChangeListener(sGestureLayoutListener);
        decor.post(new Runnable() {
            @Override
            public void run() {
                applyEdgeExclusion(decor);
            }
        });
    }

    /** 恢复边缘手势返回（退出 Activity 时调用）：清空排除带并摘除布局监听 */
    public static void restoreEdgeBackGesture(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || activity == null) return;
        View decor = activity.getWindow().getDecorView();
        if (sGestureLayoutListener != null) {
            decor.removeOnLayoutChangeListener(sGestureLayoutListener);
            sGestureLayoutListener = null;
        }
        decor.setSystemGestureExclusionRects(Collections.<Rect>emptyList());
    }

    /**
     * 屏蔽弹窗自己窗口左右边缘的系统手势返回（Android 10+）。
     * <p>
     * PopupWindow 是独立窗口：含输入框的弹窗必须保持可获焦，返回手势会落到该窗口并按
     * 「它自己的」排除带判定，Activity DecorView 上设好的排除带盖不住它（局域网/单人
     * 弹窗因此仍会被边缘返回手势关闭）。这里在弹窗自己的窗口根视图上按同一口径再设
     * 一遍左右排除带，窗口尺寸变化（旋转重排）后由布局监听重设。
     * <p>
     * 须在弹窗已显示后调用（根视图挂到窗口上才能生效）；重复显示幂等。
     */
    public static void blockEdgeBackGesture(PopupWindow popupWindow) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || popupWindow == null
                || !popupWindow.isShowing()) {
            return;
        }
        View content = popupWindow.getContentView();
        if (content == null) return;
        final View windowRoot = content.getRootView();
        // 同一窗口反复显示（隐藏复用后 reshow）先摘旧监听再挂，避免监听叠加
        View.OnLayoutChangeListener old = sWindowGestureListeners.remove(windowRoot);
        if (old != null) windowRoot.removeOnLayoutChangeListener(old);
        View.OnLayoutChangeListener listener = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                applyEdgeExclusion(v);
            }
        };
        sWindowGestureListeners.put(windowRoot, listener);
        windowRoot.addOnLayoutChangeListener(listener);
        windowRoot.post(new Runnable() {
            @Override
            public void run() {
                applyEdgeExclusion(windowRoot);
            }
        });
    }

    /** 按 DecorView 当前尺寸重设左右两条贯通整屏高度的排除带（宽度不超过系统上限，且不超屏宽 1/4） */
    private static void applyEdgeExclusion(View decor) {
        int width = decor.getWidth();
        int height = decor.getHeight();
        if (width <= 0 || height <= 0) return;
        int band = Math.min(dp2px(decor.getContext(), GESTURE_EXCLUSION_DP), width / 4);
        if (band <= 0) return;
        List<Rect> rects = new ArrayList<>(2);
        rects.add(new Rect(0, 0, band, height));
        rects.add(new Rect(width - band, 0, width, height));
        decor.setSystemGestureExclusionRects(rects);
    }

    private static int dp2px(Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }
}
