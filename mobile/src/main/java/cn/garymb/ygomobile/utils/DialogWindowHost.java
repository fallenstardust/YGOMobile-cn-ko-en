package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.PopupWindow;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import cn.garymb.ygomobile.lite.R;

/**
 * 以 Dialog 承载全窗口 lobby 弹窗的窗口外壳（替代原来的 PopupWindow 宿主）。
 * <p>
 * 动机：PopupWindow 的 PopupDecorView 在把返回键下发给内容层之前就自行 {@code dismiss}，
 * 内容层（OnKeyListener / 重写 dispatchKeyEvent）一律拦不到，含输入框的弹窗因此会随
 * 物理返回键与手势返回关闭。这里改用 Dialog 作窗口宿主：窗口保持可获焦，EditText 输入
 * 法照常可用；同时在 {@code dispatchKeyEvent} 里直接吞掉 BACK/ESCAPE，物理返回键与
 * 手势返回都不会关闭弹窗——关闭只走界面上的退出键。
 * <p>
 * 返回依旧以按键形式下发，靠的是清单里<b>没有</b>声明 {@code enableOnBackInvokedCallback}
 * （该开关才是预测性返回的入口，与 targetSdk 数值无关）；下方的 {@code onBackPressed}
 * 空实现则覆盖不走按键管线的个别 ROM/路径。
 * <p>
 * 内容仍套 {@link DraggablePopupHelper#createFullWindowWrapper} 的全窗口包装层：内容
 * 居中、按方向解算尺寸、内容区之外的触摸继续转发给 Activity，与 PopupWindow 版本行为
 * 一致；弹窗按用户规格不可拖动。窗口全屏非浮动（键盘只按 adjustResize 收缩）、透明
 * 背景、不压暗。
 * <p>
 * <b>系统栏必须逐位跟随宿主 Activity</b>：Dialog 是独立窗口，不会继承 Activity 窗口的
 * {@code FLAG_FULLSCREEN} 与「是否绘制系统栏背景」。不处理时本窗自己把状态栏露出来并按
 * 主题 {@code colorPrimaryDark} 画一条深蓝底（横屏顶部不正常的深蓝色横条，且带里显示系统
 * 时间与通知图标），同时包装层按全屏解算的居中几何也随之错位。见 {@link #syncSystemBars}。
 */
public class DialogWindowHost implements OverlayHost {
    /**
     * 在显宿主窗登记（仅主线程读写）：旋转重建时由 {@link #refreshAllForOrientation(Context)}
     * 逐个重下窗口尺寸。show 时登记、dismiss 时摘除；即使调用方漏调 dismiss，refreshForOrientation
     * 也会因 {@code isShowing()} 为假而跳过，并在这里顺手把已停显的条目清掉。
     */
    private static final List<DialogWindowHost> LIVE = new ArrayList<>();

    private final Dialog dialog;
    /** 全窗口包装层（即 Dialog 的内容视图）：区域锚定、同窗 overlay 置顶都靠它 */
    private View wrapper;
    /** 内容居中基准区域（如 layout_game_right）；null = 整窗居中 */
    private View centerRegion;
    private PopupWindow.OnDismissListener dismissListener;

    /** 输入法遮挡补偿的内容视图（= Dialog 内容：分层根或居中包装层） */
    private View imeCoverView;
    /** 键盘升降动画/窗口重排的中间帧不可信，insets 下发后再延迟复查一次 */
    private final Runnable imeCoverRecheck = this::applyImeCover;

    public DialogWindowHost(Context context, View contentView, int designW, int designH,
                            boolean swapForPortrait, String dialogId) {
        this(context, contentView, designW, designH, swapForPortrait, dialogId, null, false, false);
    }

    /**
     * @param centerRegion 内容居中基准区域（传 layout_game_right 等）；null = 整窗居中。
     *                     登记后包装层会同时拿到旋转重排与 IME 升降后的自动重锚（两项原本
     *                     只在 PopupWindow 宿主上生效）。
     * @param dragEnabled  是否允许按住拖动（ lobby 定位弹窗按用户规格传 false）
     */
    public DialogWindowHost(Context context, View contentView, int designW, int designH,
                            boolean swapForPortrait, String dialogId,
                            View centerRegion, boolean dragEnabled) {
        this(context, contentView, designW, designH, swapForPortrait, dialogId,
                centerRegion, dragEnabled, false);
    }

    /**
     * 以调用方自备的<b>全屏根视图</b>建宿主窗（{@link DialogLayerHost} 与用）。
     * <p>与普通 lobby 弹窗的区别：普通弹窗的根就是居中面板，尺寸由 orientedFitSize 解算；
     * 而宿主窗的根是一块铺满屏幕的容器，底下放常驻底部行（聊天输入框）、上面逐层叠弹窗，
     * 所以不能套居中面板包装层，直接拿调用方的根作为 Dialog 内容。
     */
    public static DialogWindowHost forLayeredRoot(Context context, View layeredRoot,
                                                 String dialogId) {
        return new DialogWindowHost(context, layeredRoot, 0, 0, false, dialogId,
                null, false, true);
    }

    private DialogWindowHost(Context context, View contentView, int designW, int designH,
                             boolean swapForPortrait, String dialogId,
                             View centerRegion, boolean dragEnabled, boolean layeredRoot) {
        this.centerRegion = centerRegion;
        DraggablePopupHelper helper = new DraggablePopupHelper(context, dialogId);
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
        // 先建 Dialog 再建包装层：包装层需要拿到窗口宿主（dialogHost(dialog)）才能做区域
        // 锚定守卫与点击置顶，旧写法在 createFullWindowWrapper 里根本不传 host，三项能力静默失效
        wrapper = layeredRoot
                ? prepareLayeredRoot(contentView)
                : helper.createFullWindowWrapper(contentView, designW, designH, swapForPortrait,
                        DraggablePopupHelper.dialogHost(dialog), centerRegion, dragEnabled);
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);
        if (wrapper != null) {
            dialog.setContentView(wrapper);
        } else {
            dialog.setContentView(contentView);
        }
        // 新版系统（Android 15+ 强制边缘到边 / 部分新 ROM）不再因输入法压缩窗口：键盘只盖不压，
        // 静置的层面板与层内输入框被遮住（用户反馈：LanModeDialog 的昵称/主机/端口/密码输入框
        // 弹键盘后不跟随抬高，而同类的 CreateHostDialog 弹窗正常）。监听本窗 insets，窗口未被
        // 系统压缩时按键盘高度给内容加底部内边距，层面板与底部行像旧系统 ADJUST_RESIZE 一样
        // 整体上移；窗口已被压缩（旧系统）时判据不成立，不会双重抬高。
        installImeCover(wrapper != null ? wrapper : contentView);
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
            syncSystemBars(window);
        }
    }

    /**
     * 换更区域锚定基准（旋转重建后区域视图换新实例时由调用方重设）：立刻重锚一次，
     * 几何未就绪时由包装层上的重试监听逐帧等位。
     */
    public void setCenterRegion(View region) {
        this.centerRegion = region;
        if (wrapper == null) return;
        if (region == null) {
            // 回退整窗居中：归零上次锚定施加的 margin
            DraggablePopupHelper.centerWrapperInRegion(wrapper, wrapper);
            return;
        }
        DraggablePopupHelper.centerWrapperInRegion(wrapper, region);
    }

    /** 包装层（= Dialog 内容视图）：供同窗 overlay（子窗直接加为最后一个子 view）使用 */
    public View getWrapper() {
        return wrapper;
    }

    /**
     * 在本窗内以最顶层 overlay 显示一个子视图（选卡组窗等父窗子窗用）。
     * <p><b>为何走同窗 overlay而不是另开窗口</b>：子窗若仍是 PopupWindow，在 API 23+ 会作为子
     * 视图挂进 Activity 的 DecorView，而本窗是独立窗口、层级恒在 Activity 窗口之上——于是子窗
     * 看不见也点不动（用户反馈过的选不了 P2 卡组）。而把子窗也改成独立 Dialog 只会把同一个
     * 问题推到下一层（子窗自己弹出的 EditTextDialog/YesOrNoDialog 又被挡住），而且依赖
     * WMS 对同 token 不同类型窗口的排序结果。
     * <p>改为加到包装层的<b>最后一个子 view</b>：FrameLayout 按子序绘制（最后 = 最上），触摸
     * 派发从后往前命中（最后 = 最先拿事件），所以上层关系由视图树结构保证，不赌窗口层级；
     * 父窗保持可见且仍在下面一层，也不需要为了子窗先把父窗隐藏（用户规格）。
     *
     * @param view    子窗内容（调用方自己保证尚未附着其它父视图）
     * @param w,h     子窗尺寸，直接作为 LayoutParams 宽高传入（可传
     *                {@code MATCH_PARENT}/{@code WRAP_CONTENT}）
     * @param gravity 在本窗内的对齐方式（传 Gravity.CENTER 居中）
     * @return 是否成功加入（未显示/包装层不可用时 false，调用方应退回原本的弹窗路径）
     */
    public boolean addOverlayChild(View view, int w, int h, int gravity) {
        if (view == null || !(wrapper instanceof ViewGroup) || !dialog.isShowing()) return false;
        ViewGroup parent = (ViewGroup) wrapper;
        if (view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, gravity);
        // 此处**有意不**把 overlay 登记为手势独占层：isTouchOnGestureExclusiveView 是一全局
        // 登记表且无自排除，而本 overlay 内部自己的拖拽层（DraggablePopupHelper
        // #createDraggableOverlay）同样会查这张表，一登记它就把自己的按下当成「落在独占子视图
        // 上」而跳过 handleDrag，子窗反而拖不动了（用户反馈的同一个现象）。父窗拖拽改由下方
        // setWrapperOverlayChildShown 直接暂停，不靠手势独占登记。
        parent.addView(view, lp);
        // 挂上子窗期间父窗包装层暂停自身拖拽：手势归子窗，父窗不会被拖着走、子窗也不会被补 CANCEL
        setWrapperOverlayChildShown(true);
        return true;
    }

    /** 移除同窗 overlay */
    public void removeOverlayChild(View view) {
        if (view == null) return;
        if (view.getParent() == wrapper) {
            ((ViewGroup) wrapper).removeView(view);
        }
        setWrapperOverlayChildShown(false);
    }

    /** 同步「包装层正挂着 overlay 子窗」标记（包装层非 DragFrameLayout 时为无操作） */
    private void setWrapperOverlayChildShown(boolean shown) {
        if (wrapper instanceof DraggablePopupHelperBase.DragFrameLayout) {
            ((DraggablePopupHelperBase.DragFrameLayout) wrapper).setOverlayChildShown(shown);
        }
    }

    /** 本窗内是否已挂着该 overlay */
    public boolean hasOverlayChild(View view) {
        return view != null && view.getParent() == wrapper;
    }

    /**
     * 把本窗锁成与宿主一致的全屏、无系统栏底窗：窗口级 FLAG_FULLSCREEN + 不绘制系统栏背景
     * + 系统栏全透明，再按宿主 decor 的当前值同步一次沉浸标志。
     * <p><b>不按宿主当前的 FLAG_FULLSCREEN 条件清除</b>：上一版写成「宿主没置位就
     * clearFlags(FLAG_FULLSCREEN)」，而宿主窗口标志在横屏切换 / 输入法升降 / 部分 ROM 的
     * 窗口重排后会被框架清掉，读到假就把主题（AppTheme.BlockingLobbyDialog 的
     * windowFullscreen=true）已经带来的全屏一并抹掉——表现为横屏顶部重新露出系统状态栏
     * 与时间/通知图标（背后透出 Activity 的 FallNavy 底色），同时窗口高度少一整条状态栏、
     * 按全屏尺寸解算的弹窗被裁切。
     */
    private void syncSystemBars(Window window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        applyImmersiveFlags(window);
    }

    /**
     * 同步 decor 级沉浸标志：<b>以宿主 Activity decor 的当前值为准</b>。
     * <p>上一版为了让旋转不再自激，把它改成只下发
     * {@code SYSTEM_UI_FLAG_FULLSCREEN | LAYOUT_STABLE}，结果只隐了状态栏、<b>不隐导航栏</b>：
     * 横屏下系统手势托盘重新露出来，本该沉浸式自动隐藏（用户反馈）。而 {@code HIDE_NAVIGATION /
     * IMMERSIVE_STICKY / LAYOUT_*} 这套组合本就是 {@code FullScreenUtils} 按用户的「沉浸式」
     * 设置在 Activity decor 上维护的唯一真源（旋转重建里 {@code setupFullScreen()} 会重新下发），
     * 本窗自己重推一份反而与它分歧。
     * <p>调用时机只在 show 后与旋转重建时（{@link #refreshForOrientation()}），<b>不挂在任何布局
     * 监听上</b>；并且先比对再下发，值相同不重设，避开「在布局回调里改自身可见性→再触发布局」的自激。
     */
    private void applyImmersiveFlags(Window window) {
        Context ctx = dialog.getContext();
        int want;
        if (ctx instanceof Activity) {
            View activityDecor = ((Activity) ctx).getWindow().getDecorView();
            // 宿主也没设（未启用沉浸式）时至少保证状态栏不露
            int host = activityDecor.getSystemUiVisibility();
            want = (host & View.SYSTEM_UI_FLAG_FULLSCREEN) != 0
                    ? host : (host | View.SYSTEM_UI_FLAG_FULLSCREEN);
        } else {
            want = View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        }
        View decor = window.getDecorView();
        if (decor.getSystemUiVisibility() != want) {
            decor.setSystemUiVisibility(want);
        }
    }

    /**
     * 旋转后刷新全部在显宿主窗。<b>必须由 Activity 的旋转重建流程显式调用</b>，不能靠在
     * decor 上挂布局监听自觉。
     * <p>为何必须这么做：WMS 在窗口首次添加时把 {@code MATCH_PARENT} 解析成<b>当时的屏幕像素
     * 尺寸</b>；此后方向变了，若不重新下发一次 {@code setLayout}，本窗 surface 会停在旧方向的
     * 宽度/高度上——新方向多出来的那半屏无人绘制（用户反馈的「屏幕下半部变黑」），且落在旧
     * surface 边界外的触摸不会送达（看起来就是界面卡死点不动），从桌面切回仍复用这个坏 surface。
     */
    public static void refreshAllForOrientation(Context ctx) {
        for (DialogWindowHost h : new ArrayList<>(LIVE)) {
            h.refreshForOrientation();
        }
    }

    /** 本窗按当前方向重解窗口尺寸与系统栏（幂等，可在 onResume / 方向自愈处重复调） */
    private void refreshForOrientation() {
        Window window = dialog.getWindow();
        if (window == null || !dialog.isShowing()) return;
        // 顺序重要：先同步系统栏（决定可用区高度），再按新屏幕重解窗口尺寸
        syncSystemBars(window);
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (wrapper != null) {
            wrapper.requestLayout();
            // 新方向下重新按当前输入法态算一次内容底部让位（键盘未开时为 0）
            wrapper.requestApplyInsets();
        }
        // 面板尺寸/居中不在此重解：包装层已登记在 DraggablePopupHelper 的 ACTIVE_LAYERS，
        // 由 rebuildUiForOrientation 尾部的 relayoutActivePopupsForOrientation 统一按新屏处理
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
        // AppCompat 会在首次 show 的窗口装饰流程里按主题重设系统栏相关 flag，构造期的下发可能
        // 被覆盖，故显示后再原样重做一次（否则状态栏仍露出并带一条深蓝底）
        syncSystemBars(window);
        // 按当前方向重解面板尺寸：本窗可能被隐掉复用（canReshow/reshow）而不是重建，而创建时的
        // 尺寸只按当时方向算过一次；Activity 又声明了 configChanges 不会重建本窗，不重解就会沿用
        // 另一方向的宽高比例（竖屏创建→横屏重显时高度超屏、上下显示不完，用户反馈）。
        refitPanel();
        // 再隔一帧重下一次 MATCH_PARENT：WMS 在首次 show 时把 MATCH_PARENT 解析为当时的屏幕
        // 像素值，若本窗是从另一方向复用，需再下发一次才会按新屏幕重解（只做这一件事）
        window.getDecorView().post(() -> {
            Window w = dialog.getWindow();
            if (w != null && dialog.isShowing()) {
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
                // 窗口尺寸真正按新屏幕落定后再重解一次，避开按旧可用区解算的比例残留
                refitPanel();
            }
        });
        // 登记供旋转重建时统一下窗口尺寸（先清掉本实例可能残留的旧条目，避免重显叠加）
        pruneAndRegister();
        // 复用重显：按当前输入法态补一次 insets 下发（键盘未开时底部内边距为 0，无副作用）
        if (imeCoverView != null) imeCoverView.requestApplyInsets();
    }

    /**
     * 挂输入法遮挡补偿监听（惰性生效：show 后 requestApplyInsets 触发首轮）。
     * 监听挂在 Dialog 内容视图上（本窗生命周期内不变，复用重显无需重挂）。
     */
    private void installImeCover(View content) {
        if (content == null) return;
        imeCoverView = content;
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            applyImeCover(insets);
            // 键盘升降带动画、窗口重排也有延迟：落定后复查一次（中间帧不可信）
            v.removeCallbacks(imeCoverRecheck);
            v.postDelayed(imeCoverRecheck, 120L);
            return insets;
        });
    }

    /** 延迟复查入口：取本窗最新 insets 重算（视图未附着时跳过） */
    private void applyImeCover() {
        View v = imeCoverView;
        Window window = dialog.getWindow();
        if (v == null || !v.isAttachedToWindow() || window == null) return;
        applyImeCover(v.getRootWindowInsets());
    }

    /**
     * 新版系统输入法遮挡补偿（与 {@code YGOProActivityBase#installImeBottomCover} 同口径）：
     * ADJUST_RESIZE 在新系统/边缘到边窗口上失效后，键盘只覆盖不压缩窗口，静置的层面板与
     * 层内输入框被盖住。把「窗口未被压缩而键盘盖在窗口上」的高度补给内容视图底部内边距，
     * 使层面板（Gravity.CENTER）与底部行像旧系统一样整体上移；键盘收起后清零还原。
     * <p>判据双保险：①窗口高度仍≈整屏且 ime inset&gt;0（未被 WMS 压缩）；②可视帧被侵占
     * 超过屏高 15% 兜底。旧系统 ADJUST_RESIZE 已把窗口压到键盘上方，两条都不成立，不会
     * 双重抬高。
     */
    private void applyImeCover(WindowInsets insets) {
        View target = imeCoverView;
        Window window = dialog.getWindow();
        if (target == null || window == null) return;
        View decor = window.getDecorView();
        int height = decor.getHeight();
        if (height <= 0) return;
        int cover = 0;
        float density = dialog.getContext().getResources().getDisplayMetrics().density;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && insets != null) {
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            int screenHeight = dialog.getContext().getResources()
                    .getDisplayMetrics().heightPixels;
            int tolerance = Math.max(1, Math.round(2 * density));
            // 窗口仍占满整屏（未被系统压缩）时键盘才是「盖在窗口上」，需自行让位；
            // adjustResize 生效的旧系统窗口高度已减掉键盘，不会走到这里
            if (ime > 0 && height >= screenHeight - tolerance) cover = ime;
        }
        if (cover == 0) {
            // 旧系统/个别 ROM 的 insets 不可靠时，按可视帧被输入法侵占的高度兜底
            Rect frame = new Rect();
            decor.getWindowVisibleDisplayFrame(frame);
            int occluded = height - frame.bottom;
            if (occluded > height * 0.15f) cover = occluded;
        }
        if (cover < 0) cover = 0;
        if (target.getPaddingBottom() == cover) return;
        target.setPadding(target.getPaddingLeft(), target.getPaddingTop(),
                target.getPaddingRight(), cover);
    }

    private void pruneAndRegister() {
        for (Iterator<DialogWindowHost> it = LIVE.iterator(); it.hasNext(); ) {
            DialogWindowHost h = it.next();
            if (h == this || !h.dialog.isShowing()) it.remove();
        }
        LIVE.add(this);
    }

    /**
     * 分层根预处理：不套居中包装层，只把调用方的根铺满窗口并允许子视图超出裁切（旋转重解
     * 时子层尺寸可能短暂大于可用区，裁切会造成闪一下）。
     */
    private static View prepareLayeredRoot(View root) {
        if (root == null) return null;
        if (root.getParent() instanceof ViewGroup) {
            ((ViewGroup) root.getParent()).removeView(root);
        }
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (root instanceof ViewGroup) {
            ((ViewGroup) root).setClipChildren(false);
        }
        return root;
    }

    /**
     * 按当前屏幕方向重解面板显示尺寸（横屏按设计宽高比限宽，竖屏按换位标志取正方形）。
     * relayoutForOrientation 内部用的是 setScaleX/Y 赋值而非累乘、createdFactor 不随调用变化，
     * 所以反复调幂等；它开头会 clearDragOffset，而 lobby 定位弹窗本就禁用拖拽，无副作用。
     */
    private void refitPanel() {
        // DragFrameLayout 是 DraggablePopupHelperBase 的包内嵌套类（DraggablePopupHelper 靠继承
        // 直接引用它，本类不是其子类，必须限定名引用）
        if (!(wrapper instanceof DraggablePopupHelperBase.DragFrameLayout)) return;
        ((DraggablePopupHelperBase.DragFrameLayout) wrapper).relayoutForOrientation();
    }

    public void dismiss() {
        LIVE.remove(this);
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
