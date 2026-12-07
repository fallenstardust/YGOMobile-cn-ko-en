package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.RoundedCorner;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import cn.garymb.ygomobile.AppsSettings;

/**
 * 屏幕边缘适配：竖屏贴底按钮行按屏幕底部实际显示范围左右内缩，整窗屏蔽左右边缘手势返回，
 * 竖屏顶部面板按刘海/挖孔安全区下推（避开前置摄像头）
 */
public class ScreenEdgeUtil {

    /** 系统对单侧手势排除带宽度的上限（dp），超出则整组请求会被系统忽略 */
    private static final float GESTURE_EXCLUSION_DP = 24f;
    /** 厂商只暴露「有圆角」标志而不给半径时（vivo）的缺省内缩量（dp） */
    private static final float FALLBACK_CORNER_DP = 24f;
    /** 每侧最多让出的屏宽比例，防止异常半径把整行挤没 */
    private static final float MAX_INSET_RATIO = 0.125f;
    /** 顶部让位最多占面板自身高度的比例，防止异常 insets 把面板内容整个顶没 */
    private static final float MAX_TOP_INSET_RATIO = 0.25f;
    /** 各厂商在 android 包下公开的屏幕圆角半径资源名（探不到即为 0，不参与计算） */
    private static final String[] CORNER_RADIUS_DIMENS = {
            "rounded_corner_radius_bottom", "rounded_corner_radius",
            "rounded_corner_radius_top", "screen_round_corner_radius"};

    /** 边缘手势排除区的布局监听：旋转/窗口尺寸变化后按新的 DecorView 尺寸重算排除带 */
    private static View.OnLayoutChangeListener sGestureLayoutListener;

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

    /**
     * 与 {@link #applyBottomRowInset} 同一套让位量，但以内缩**外边距**施加（而非内边距）：
     * 供弹窗窗口内贴底的自定义行（等待弹窗的大厅聊天行）使用——整行（含按钮与输入框）
     * 连同行布局区一起向内收，行内元素不会贴在圆角/挖孔下方。横屏清空外边距（侧栏布局
     * 不属本适配范围）；rootWindowInsets 要等视图随窗口完成首次遍历后才拿得到，推迟到
     * 布局完成再算；幂等，旋转重建后由调用方再调一次即可按新方向重算。
     */
    public static void applyBottomRowMarginInset(final View row) {
        if (row == null) return;
        row.post(new Runnable() {
            @Override
            public void run() {
                if (!(row.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) return;
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) row.getLayoutParams();
                int left = 0;
                int right = 0;
                if (row.getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_PORTRAIT) {
                    WindowInsets insets = row.getRootWindowInsets();
                    if (insets != null) {
                        Context context = row.getContext();
                        int screenWidth = row.getRootView().getWidth();
                        if (screenWidth <= 0) {
                            screenWidth = context.getResources().getDisplayMetrics().widthPixels;
                        }
                        left = edgeInset(context, insets, screenWidth, true);
                        right = edgeInset(context, insets, screenWidth, false);
                    }
                }
                if (mlp.leftMargin == left && mlp.rightMargin == right) return;
                mlp.leftMargin = left;
                mlp.rightMargin = right;
                row.setLayoutParams(mlp);
            }
        });
    }

    /**
     * 竖屏顶部面板按刘海/挖孔安全区下推（幂等，可重复调用）：决斗界面用
     * {@code AppTheme.NativeGame}（{@code windowFullscreen=true}），窗口一直画到屏幕物理顶边，
     * 而竖屏顶部面板 layout_game_top_panel 的第一行就是卡片名称，正被前置摄像头压住。
     * 这里把安全区高度加成本面板的顶部内边距，面板整块（卡名 → 卡图/详情 → 时点/录像/卡组
     * 按钮行）一起让位；面板背景仍铺满含刘海的整块区域，不会露出透底或背景断层。
     * <p>横屏布局没有这块面板（findViewById 为 null 直接早退），且侧边挖孔属上面
     * {@link #applyBottomRowInset} 的左右让位范围，本方法只处理顶部。
     */
    public static void applyTopCutoutInset(final View panel) {
        if (panel == null) return;
        if (panel.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT) {
            // 横屏不需要顶部让位；把竖屏时加过的内缩收回，避免旋转后残留
            if (panel.getPaddingTop() != 0) {
                panel.setPadding(panel.getPaddingLeft(), 0, panel.getPaddingRight(),
                        panel.getPaddingBottom());
            }
            return;
        }
        // rootWindowInsets 要等视图随窗口完成首次遍历后才拿得到，推迟到布局完成再算
        panel.post(new Runnable() {
            @Override
            public void run() {
                int top = topInset(panel.getRootWindowInsets());
                int height = panel.getHeight();
                if (height > 0) {
                    top = Math.min(top, Math.round(height * MAX_TOP_INSET_RATIO));
                }
                if (top < 0) top = 0;
                if (panel.getPaddingTop() == top) return;
                panel.setPadding(panel.getPaddingLeft(), top, panel.getPaddingRight(),
                        panel.getPaddingBottom());
            }
        });
    }

    /**
     * 顶部要让出的高度：API 28+ 一律以系统挖孔 insets 为准（报不出挖孔就是真没有，不能拿
     * 旧的厂商刘海高度硬补）；28 以下没有 DisplayCutout API，取 HomeActivity 启动时按厂商接口
     * 检测并持久化的刘海高度（非刘海机为 0）。
     */
    private static int topInset(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            DisplayCutout cutout = insets == null ? null : insets.getDisplayCutout();
            return cutout == null ? 0 : cutout.getSafeInsetTop();
        }
        // 本方法在 view.post 里跑，理论上早于 AppsSettings.init 也能走到这里，取不到就当无刘海
        AppsSettings settings = AppsSettings.get();
        return settings == null ? 0 : settings.getNotchHeight();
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
