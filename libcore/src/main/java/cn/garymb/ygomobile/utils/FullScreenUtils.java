package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.os.Build;
import android.view.View;

public class FullScreenUtils {
    private boolean isFullscreen;
    private final Activity activity;
    private static final int windowsFlags =
            Build.VERSION.SDK_INT >=Build.VERSION_CODES.KITKAT ? (
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) :
                    View.SYSTEM_UI_FLAG_LOW_PROFILE;

    /**
     * 沉浸式（sticky）标志组合：隐状态栏 + 隐虚拟键，自屏幕边缘轻扫可临时唤出、片刻后自动收回。
     * 与上面 {@link #windowsFlags} 的差别在于刻意<b>不带</b> {@code LAYOUT_*}：页面不必把内容
     * 画到系统栏底下，可视区就是窗口内容区，{@code fitsSystemWindows} 的页面（如 activity_home）
     * 会随系统栏收起自动补齐内边距，不会留下原状态栏/导航栏高度的空白带。
     */
    private static final int immersiveFlags =
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN;

    public FullScreenUtils(Activity activity) {
        this.activity = activity;
    }

    public FullScreenUtils(Activity activity, boolean isFullscreen) {
        this.activity = activity;
        this.isFullscreen = isFullscreen;
    }

    public boolean isFullscreen() {
        return isFullscreen;
    }

    public void setFullscreen(boolean fullscreen) {
        isFullscreen = fullscreen;
    }

    public void fullscreen() {
        if (isFullscreen() && activity != null) {
            activity.getWindow().getDecorView().setSystemUiVisibility(windowsFlags);
        }
    }

    /**
     * 静态入口：给任意窗口下发 {@link #immersiveFlags}（启动页 LogoActivity 在用）。
     * <p>与实例方法 {@link #fullscreen()} 的区别：那条受「沉浸式游戏界面」设置项
     *（{@code AppsSettings.isImmerSiveMode}）支配并额外带 {@code LAYOUT_*}，专供决斗界面；
     * 本入口不受该设置项支配。
     * <p>本方法幂等，可在 onCreate / onResume / onWindowFocusChanged 反复重申：部分 ROM 会在
     * 窗口 resize、输入法弹收后把 decor 的 systemUiVisibility 重置为 0。
     * <p>另注：独立 Dialog 窗口不会继承本标志（需在主题/窗口上自行声明，见
     * {@code DialogWindowHost}）；minSdk 已在 KitKat 之上，不再保留旧 API 分支。
     * <p>给带 AppCompat ActionBar 的页面用本入口前先看一眼顶部：ActionBarOverlayLayout 按
     * stable 状态栏高度加的顶边距在状态栏隐藏后不会归零，会裸露成一条背景空带（主界面试过
     * 后因这问题撤回，见 {@code AppTheme.Home}）。
     */
    public static void applyImmersive(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        activity.getWindow().getDecorView().setSystemUiVisibility(immersiveFlags);
    }

    public void onCreate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT && isFullscreen() && activity != null) {
            activity.getWindow().getDecorView().setOnSystemUiVisibilityChangeListener(new View.OnSystemUiVisibilityChangeListener() {

                @Override
                public void onSystemUiVisibilityChange(int visibility) {
                    if ((visibility & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
                        activity.getWindow().getDecorView().setSystemUiVisibility(windowsFlags);
                    }
                }
            });
        }
    }
}
