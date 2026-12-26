package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.HorizontalScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.core.view.ScrollingView;
import androidx.core.widget.NestedScrollView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.lite.R;

/**
 * 可拖动弹窗辅助工具（拆分后的具体叶子类，保持原类名与全部调用方式）。
 *
 * <p>原单一文件共 2005 行，拆为 {@link DraggablePopupHelperBase} ← 本类；本层持有弹窗包装、
 * 显示/区域锚定与输入法联动的对外 API。各对话框仍经 {@code new DraggablePopupHelper(context, id)}
 * 实例化并调用，静态方法仍经 {@code DraggablePopupHelper.xxx} 限定调用（继承自基类）。</p>
 *
 * <p>原嵌套类 DragFrameLayout 拆至同包 {@link DragFrameLayoutBase} ← {@link DragFrameLayoutImpl}，
 * 壳声明在基类中，行为与实现细节与拆分前完全一致。</p>
 */
public class DraggablePopupHelper extends DraggablePopupHelperBase {
    /**
     * 手势独占视图登记（弱引用，仅主线程读写）：登记后，触点落在该视图上的按下手势由子视图
     * 独占，包装层不得拖窗抢占（DragFrameLayoutImpl 在 ACTION_DOWN 时判定）。用于卡片列表
     * 弹窗的卡片图：按住卡片滑动要跳卡切换详情，若包装层在滑动超过拖窗阈值时抢走手势并
     * 补发 CANCEL，卡片就收不到 ACTION_MOVE。
     */
    private static final Set<View> GESTURE_EXCLUSIVE_VIEWS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    public DraggablePopupHelper(Context context, String dialogId) {
        this.context = context;
        this.dialogId = dialogId;
        this.prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        loadPosition();
    }

    /**
     * PopupWindow 宿主适配器：把 {@code android.widget.PopupWindow} 接入 {@link PopupHost}。
     * 抬升态直接查 {@link ImePopupAdjuster} 的登记表（决斗弹窗全部经它驱动）。
     */
    public static PopupHost popupHost(final PopupWindow popup) {
        return new PopupHost() {
            @Override public boolean isShowing() {
                return popup != null && popup.isShowing();
            }
            @Override public boolean isImeAdjusted() {
                return ImePopupAdjuster.isAdjusted(popup);
            }
        };
    }

    /**
     * Dialog 宿主适配器（{@link DialogWindowHost}）：不参与 {@code ImePopupAdjuster} 的窗口收缩/贴底
     * 联动（那一套专为铺满窗口的 PopupWindow 设计，会改写窗口矩形与内容重力），其抬高由
     * 宿主自身不叠加 translationY 抬升，故抬升态恒为 false；同时标记为 Dialog 宿主，
     * 点击置顶时跳过窗口级重建（见 {@link PopupHost#isDialogHost()}）。
     */
    public static PopupHost dialogHost(final Dialog dialog) {
        return new PopupHost() {
            @Override public boolean isShowing() {
                return dialog != null && dialog.isShowing();
            }
            @Override public boolean isImeAdjusted() {
                return false;
            }
            @Override public boolean isDialogHost() {
                return true;
            }
        };
    }

    /**
     * 为 PopupWindow 宿主造一个「父窗同窗 overlay」宿主（{@link OverlayHost}）：父窗包装层就是该
     * popup 的内容视图（{@link #setupDraggablePopup} 包出的 DragFrameLayout，铺满整屏），子窗
     * {@code addView} 成最后一个子视图即恒在父窗面板与聊天行之上，并被其全屏容器拦住父窗内的点击。
     * <p>与 {@link DialogWindowHost#addOverlayChild} 同语义：未在显/包装层不可用时 add 返回 false，
     * 调用方退回独立 PopupWindow 路径。
     */
    public static OverlayHost popupOverlayHost(final PopupWindow popup) {
        return new OverlayHost() {
            @Override public boolean isShowing() {
                return popup != null && popup.isShowing();
            }
            @Override public View getWrapper() {
                return popup == null ? null : popup.getContentView();
            }
            @Override public boolean addOverlayChild(View view, int w, int h, int gravity) {
                View wrapper = getWrapper();
                if (view == null || !isShowing() || !(wrapper instanceof ViewGroup)) return false;
                if (view.getParent() instanceof ViewGroup) {
                    ((ViewGroup) view.getParent()).removeView(view);
                }
                ViewGroup group = (ViewGroup) wrapper;
                group.addView(view, new FrameLayout.LayoutParams(w, h, gravity));
                // 挂上子窗期间父窗包装层暂停自身拖拽：手势归子窗（否则父窗抢拖并给子窗补 CANCEL）
                if (group instanceof DragFrameLayout) {
                    ((DragFrameLayout) group).setOverlayChildShown(true);
                }
                return true;
            }
            @Override public void removeOverlayChild(View view) {
                if (view == null || !(view.getParent() instanceof ViewGroup)) return;
                ViewGroup group = (ViewGroup) view.getParent();
                group.removeView(view);
                if (group instanceof DragFrameLayout) {
                    ((DragFrameLayout) group).setOverlayChildShown(false);
                }
            }
        };
    }

    /** 登记一个手势独占视图（按住该视图滑动时不拖窗，见 {@link #isTouchOnGestureExclusiveView}） */
    public static void registerGestureExclusiveView(View view) {
        if (view != null) GESTURE_EXCLUSIVE_VIEWS.add(view);
    }

    /**
     * 撤销手势独占登记：登记表的语义是「触点落在此视图上的手势由子视图独占」，overlay 子窗
     * 收起后若不摘掉，其内容区变成的新内容（同一 view 实例被复用，父窗内容本就在复用池里）
     * 仍会被当成独占层，拖窗/滚动手势判定错位。
     */
    public static void unregisterGestureExclusiveView(View view) {
        if (view != null) GESTURE_EXCLUSIVE_VIEWS.remove(view);
    }

    /**
     * 屏幕点是否落在已登记的手势独占视图上（拖窗抢占判据，仅 ACTION_DOWN 当拍调用）。
     * <p>
     * 基准统一为 {@link View#getLocationOnScreen(int[])} + 由布局坐标推导的源点：旧写法直接拿
     * {@code event.getRawX()} 与 {@code getLocationOnScreen()} 比较，raw 属输入系统基准，
     * 弹窗窗口被移动/收缩/重建后两者会错开一个固定量，按住卡片时会被误判成按住邻卡/空白，
     * 拖窗抢占判定随之错位（用户反馈的点击偏移）。命中框另按 scaleX/scaleY 折算，
     * 与绘制面一致。
     */
    public static boolean isTouchOnGestureExclusiveView(float screenX, float screenY) {
        int[] loc = new int[2];
        for (View view : GESTURE_EXCLUSIVE_VIEWS) {
            if (view == null || !view.isShown()) {
                continue;
            }
            int w = view.getWidth();
            int h = view.getHeight();
            if (w <= 0 || h <= 0) {
                continue;
            }
            float sx = view.getScaleX();
            float sy = view.getScaleY();
            if (sx <= 0f || sy <= 0f) {
                continue;
            }
            view.getLocationOnScreen(loc);
            if (screenX >= loc[0] && screenX < loc[0] + w * sx
                    && screenY >= loc[1] && screenY < loc[1] + h * sy) {
                return true;
            }
        }
        return false;
    }
    public void setupDraggablePopup(PopupWindow popupWindow, View contentView,
                                     int designW, int designH) {
        setupDraggablePopup(popupWindow, contentView, designW, designH, false);
    }

    /**
     * @param swapForPortrait 竖屏宽高比重排（供建主/局域网/单机/录像/玩家等待这类横屏设计为宽大于高的弹窗使用）：
     *                        竖屏宽铺满屏宽（与 Activity 同宽）且高与宽相等（正方形），转回横屏
     *                        恢复设计宽高比（宽大于高）；平板/折叠屏大分辨率近方屏下正方形边长按
     *                        设计宽 420dp 封顶（见 {@link DialogScale#portraitSquareCapPx}）；其余弹窗传 false 行为不变。
     */
    public void setupDraggablePopup(PopupWindow popupWindow, View contentView,
                                     int designW, int designH, boolean swapForPortrait) {
        if (!ENABLE_DRAG) return;

        ViewGroup originalParent = (ViewGroup) contentView.getParent();
        int index = -1;
        ViewGroup.LayoutParams lp = contentView.getLayoutParams();
        if (originalParent != null) {
            index = originalParent.indexOfChild(contentView);
            originalParent.removeView(contentView);
        }

        DragFrameLayout wrapper = new DragFrameLayout(
                contentView.getContext(), prefs, dialogId);
        // 包装层铺满窗口，内部对话框以 Gravity.CENTER 居中，内容区之外的触摸需转发给下层弹窗或 Activity 窗口，
        // 否则弹窗显示期间决斗场、双方手卡公开面板等下层 UI 无法响应点击
        wrapper.setHostPopup(popupHost(popupWindow));
        wrapper.setPassThroughTarget(resolveActivityDecorView(contentView.getContext()));
        // 记录设计尺寸与创建时的等比系数：屏幕旋转后按新屏宽重新解算弹窗显示宽度、并按
        // 当前方向系数相对创建系数的比例重缩放弹窗（见 relayoutActivePopupsForOrientation），
        // 故此处入参语义为“设计（未限宽）尺寸”，由本方法统一按当前屏宽解算实际显示尺寸
        wrapper.setDesignSize(designW, designH, DialogScale.factor(contentView.getContext()));
        wrapper.setSwapForPortrait(swapForPortrait);

        int[] fitted = orientedFitSize(contentView.getContext(), designW, designH, swapForPortrait);
        FrameLayout.LayoutParams centerLp = new FrameLayout.LayoutParams(fitted[0], fitted[1]);
        centerLp.gravity = Gravity.CENTER;
        contentView.setLayoutParams(centerLp);
        wrapper.addView(contentView);

        if (originalParent != null) {
            originalParent.addView(wrapper, index, lp);
        } else {
            wrapper.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            wrapper.setClipChildren(false);
            popupWindow.setContentView(wrapper);
            popupWindow.setWidth(ViewGroup.LayoutParams.MATCH_PARENT);
            popupWindow.setHeight(ViewGroup.LayoutParams.MATCH_PARENT);
        }
        // 用户规格：所有 dialog 不响应返回键/返回手势（含输入框的弹窗除外，见方法注释）
        ignoreBackKey(popupWindow, contentView);
        // 用户规格：聊天输入框与输入法显示在所有弹窗前面——统一应用 Android 12+ 键盘分层修复
        applyImeLayeringFix(popupWindow);
    }

    /**
     * 为改用 Dialog 承载的 lobby 弹窗构建全窗口包装层（与 {@link #setupDraggablePopup}
     * 同口径）：内容按当前方向解算尺寸居中，包装层铺满窗口并带「内容区之外触摸转发给
     * Activity」的转发目标。
     * <p>走本入口的 lobby 弹窗按用户规格一律不可拖动（对齐 C++ 定位弹窗），也不做区域锚定。
     *
     * @return 包装层，调用方应设为 Dialog 的内容视图
     */
    public View createFullWindowWrapper(View contentView, int designW, int designH,
                                        boolean swapForPortrait) {
        return createFullWindowWrapper(contentView, designW, designH, swapForPortrait,
                null, null, false);
    }

    /**
     * 全窗口包装层完整版：除了尺寸/居中/转发，还把窗口宿主与可选居中区域一并登记，
     * 使 Dialog 宿主拿到与 PopupWindow 同级的窗口能力：
     * <ul>
     *   <li><b>区域锚定</b>：传 {@code centerRegion}（如 layout_game_right）时内容贴其中心而非整屏中心；</li>
     *   <li><b>IME 升降后重锚</b>：包装层 {@code onSizeChanged} 只在 {@code host.isShowing()} 为真时
     *       补锚（旧写法 Dialog 路径根子上没设 host，能力全部静默失效）；</li>
     *   <li><b>点击置顶</b>：仅 PopupWindow 宿主生效（对 PopupDecorView 做无动画重排）；Dialog 宿主
     *       承载整个父窗且窗内挂着同窗 overlay，不做窗口级重建（见 {@link PopupHost#isDialogHost()}）。</li>
     * </ul>
     *
     * @param host         宿主适配器（{@link #dialogHost(Dialog)}），可为 null（无守卫与置顶）
     * @param centerRegion 内容居中基准区域；null = 整窗居中（保持旧行为）
     * @param dragEnabled  是否允许按住拖动（ lobby 定位弹窗传 false）
     */
    public View createFullWindowWrapper(View contentView, int designW, int designH,
                                        boolean swapForPortrait, PopupHost host,
                                        View centerRegion, boolean dragEnabled) {
        if (contentView == null) return null;
        ViewGroup originalParent = (ViewGroup) contentView.getParent();
        if (originalParent != null) {
            originalParent.removeView(contentView);
        }
        DragFrameLayout wrapper = new DragFrameLayout(
                contentView.getContext(), prefs, dialogId);
        wrapper.setHostPopup(host);
        wrapper.setPassThroughTarget(resolveActivityDecorView(contentView.getContext()));
        // 设计与创建系数按当前方向记录：旋转后由 relayoutActivePopupsForOrientation 重排
        wrapper.setDesignSize(designW, designH, DialogScale.factor(contentView.getContext()));
        wrapper.setSwapForPortrait(swapForPortrait);
        wrapper.setDragEnabled(dragEnabled);
        int[] fitted = orientedFitSize(contentView.getContext(), designW, designH, swapForPortrait);
        FrameLayout.LayoutParams centerLp = new FrameLayout.LayoutParams(fitted[0], fitted[1]);
        centerLp.gravity = Gravity.CENTER;
        contentView.setLayoutParams(centerLp);
        wrapper.addView(contentView);
        wrapper.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wrapper.setClipChildren(false);
        // 区域锚定登记与首次应用：与 PopupWindow 路径同语义，几何就绪前由重试监听等位
        if (centerRegion != null) {
            centerWrapperInRegion(wrapper, centerRegion);
        }
        return wrapper;
    }
    /**
     * 为「父窗同窗 overlay」（{@link DialogWindowHost#addOverlayChild}）造一个可拖动的包装层。
     * <p>为什么需要单独的入口：走 overlay 的子窗不经 {@link #setupDraggablePopup}（那个方法的
     * 全部逻辑围绕一个 PopupWindow），也就没有 DragFrameLayout，于是一次拖动都不响应（用户
     * 反馈：P2 选卡组窗拖不动）。本方法只补拖动需要的最小集：尺寸限宽、内容居中与可拖
     * （拖拽位置不跨次记忆）。
     * <p>拖拽只在按在面板内时起效：面板外（暗区）的按下/滑动只作拦截，不会把子窗拖走——
     * 与 PopupWindow 路径「面板外触摸转发出去、不进拖拽」的操作体验一致。
     * <p>与 PopupWindow 路径的四点差异：
     * <ul>
     *   <li><b>不做区域锚定</b>（{@code centerRegionId} 保持 NO_ID）：overlay 不需要贴
     *       layout_game_right，也不应被旋转/IME 重锚抢掉玩家拖到的位置；</li>
     *   <li><b>不记忆拖拽位置</b>：拖拽只在本次显示内生效（{@code setDragPersistPosition(false)}
     *       不写 prefs），也不再回放上一次的落点，关闭后重开一律回到父窗默认居中（用户规格：
     *       竖屏把选卡组窗拖走后点确定关闭，再次打开不应停在关闭前的位置）；</li>
     *   <li><b>无宿主窗口</b>（{@code setHostPopup(null)}）：不参与点击置顶与在显守卫，因为
     *       它根本没有自己的窗口，置顶就等于置顶整个父窗；</li>
     *   <li><b>转发目标指向父窗包装层</b>：登记为 {@code passThroughTarget}，避免
     *       {@code onAttachedToWindow} 兜底成 Activity decor（那样会绕过父窗直接点到身后的
     *       决斗场/主菜单）；但该目标与本层构成父子关系，直接派发会被父层重新派发回本层，
     *       故 {@code DragFrameLayoutImpl#isForwardingCycle} 会把它判为转发环，面板外触摸
     *       改由本层消化（不再绕回去）。</li>
     * </ul>
     *
     * @param passThroughTarget 面板外触摸的转发目标（传父窗包装层）
     * @return 拖拽层（宽高均为 MATCH_PARENT），调用方将其作为 overlay 子 view 加入父窗
     */
    public View createDraggableOverlay(View content, int designW, int designH,
                                      View passThroughTarget) {
        if (content == null) return null;
        ViewGroup parent = (ViewGroup) content.getParent();
        if (parent != null) parent.removeView(content);
        DragFrameLayout layer = new DragFrameLayout(
                content.getContext(), prefs, dialogId);
        layer.setHostPopup(null);
        layer.setPassThroughTarget(passThroughTarget);
        layer.setDesignSize(designW, designH, DialogScale.factor(content.getContext()));
        layer.setSwapForPortrait(false);
        layer.setDragEnabled(true);
        // 不写拖拽落点：同窗 overlay 的位置不跨次记忆，每次打开都回默认居中（见方法注释）
        layer.setDragPersistPosition(false);
        // 拖拽起始阈值抬到 14dp：overlay 里玩家主要是在选分类/选卡组/按确定，而默认
        // DRAG_THRESHOLD=8px 在高密度屏上比手指按下的天然抖动还小，会把点击误判为拖动
        // 并给列表/按钮补发 ACTION_CANCEL（拖一次之后整个面板点不动，用户反馈）。
        // 14dp 仍是一次明显示意的拖动幅度，拖窗手感不受影响；其他弹窗继续用默认值。
        layer.setDragThresholdPx(dp(content.getContext(), 14));
        // 标记为 overlay 层：旋转重排后强制回真居中并清拖拽记忆位（无自有窗口锚点可依赖）
        layer.setOverlayLayer(true);
        // 与 PopupWindow 路径同一套限宽解算：直接用未限宽的设计尺寸会在竖屏/窄屏上把面板
        // 撑得比屏宽还宽，右侧按钮整排落在屏外（用户反馈）
        int[] fitted = orientedFitSize(content.getContext(), designW, designH, false);
        FrameLayout.LayoutParams centerLp = new FrameLayout.LayoutParams(fitted[0], fitted[1]);
        centerLp.gravity = Gravity.CENTER;
        content.setLayoutParams(centerLp);
        layer.addView(content);
        layer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        layer.setClipChildren(false);
        return layer;
    }

    /**
     * 按 dialog 单独启用/禁用拖拽（须在 {@link #setupDraggablePopup} 包装生效后调用）：
     * 用户规格——建主/局域网/单机/录像/玩家等待五个 dialog 对齐 C++ 定位弹窗不可
     * 拖动，禁用时一并清除其记忆的拖拽位置并把已有的整层平移归零；其他 dialog 不受影响仍可拖动。
     */
    public void setDragEnabled(PopupWindow popupWindow, boolean enabled) {
        DragFrameLayout layer = findLayerOfPopup(popupWindow);
        if (layer == null) return;
        layer.setDragEnabled(enabled);
        if (!enabled) clearSavedPosition();
    }

    /**
     * 按 dialog 控制拖拽落点是否持久化（须在 {@link #setupDraggablePopup} 包装生效后调用）：
     * false 时仍可拖动，但只保留会话内平移，不写 prefs——供右上角区域锚定且未登记
     * centerRegionId 的浮层（如决斗记录）使用，避免记忆位被 showPopup 回放成全屏窗口的
     * 绝对偏移把转发层推离屏幕（见 DragFrameLayoutBase#dragPersistsPosition）。
     */
    public void setDragPersistPosition(PopupWindow popupWindow, boolean persist) {
        DragFrameLayout layer = findLayerOfPopup(popupWindow);
        if (layer == null) return;
        layer.setDragPersistPosition(persist);
    }

    /**
     * 为经 {@link #setupDraggablePopup} 包装的弹窗注册自定义旋转重排逻辑：默认重排只按设计
     * 尺寸重解弹窗显示宽度，而选卡/卡片确认类弹窗宽度由 <code>layout_game_right</code> 区域
     * 实时解算并据此烘焙每张卡图尺寸，默认重排无法同步子视图尺寸，会导致横竖屏切换后卡片被裁剪。
     * 注册后旋转重排改由传入的 runnable 全权负责（重解宽度、重烘焙子视图、重新限宽与居中）。
     */
    public void registerOrientationRelayout(PopupWindow popupWindow, Runnable handler) {
        if (popupWindow == null || !(popupWindow.getContentView() instanceof DragFrameLayout)) {
            return;
        }
        ((DragFrameLayout) popupWindow.getContentView()).setCustomRelayout(handler);
    }

    public void applySavedPositionToView(View targetView) {
        if (hasSavedPosition) {
            targetView.post(() -> {
                targetView.setLeft(lastX);
                targetView.setTop(lastY);
                targetView.setRight(lastX + targetView.getWidth());
                targetView.setBottom(lastY + targetView.getHeight());
            });
        }
    }

    public void showPopup(PopupWindow popupWindow, View anchorView) {
        showPopup(popupWindow, anchorView, Gravity.CENTER, 0, 0);
    }
    /**
     * 将经 setupDraggablePopup 包装为全窗口的 popup 内容，从「整个窗口居中」改为
     * 「按指定区域宽高居中」（如 layout_game_right）：
     * 包装层（DragFrameLayout）铺满窗口，内部对话框以 Gravity.CENTER 居中，
     * 通过非对称 margin 把内容中心平移「区域中心 - 窗口中心」的偏移量即可。
     * 区域/窗口此刻未解算出有效几何（旋转重建瞬间视图树尚未布局、popup 自身窗口 resize
     * 滞后）时挂布局监听逐帧重试，直到几何就绪应用成功后才摘除——旧写法「先摘监听再
     * 应用、几何无效直接放弃」会让询问/宣言弹窗旋转后偶发地永不回区域中心（用户反馈）。
     */
    public static void centerPopupInRegion(PopupWindow popupWindow, View region) {
        if (popupWindow == null || region == null) return;
        // 记录居中区域到底层包装层，供屏幕旋转重建视图树后按同 id 重新解析并再次居中
        if (popupWindow.getContentView() instanceof DragFrameLayout) {
            ((DragFrameLayout) popupWindow.getContentView()).setCenterRegion(region);
        }
        if (!applyRegionAnchor(popupWindow, region, ANCHOR_CENTER)) {
            addRegionAnchorRetryListener(popupWindow, region, ANCHOR_CENTER);
        }
    }
    /**
     * 将经 {@link #setupDraggablePopup} 包装为全窗口的 popup 内容贴到指定区域（如 layout_game_right）
     * 的**左缘**、区域内垂直居中（区别于 {@link #centerPopupInRegion} 的水平居中）：
     * 包装层内对话框内容以 Gravity.CENTER 布局，左缘基准 = 窗口左 +（窗口宽 - 内容宽）/2，
     * 据此反推 leftMargin 使内容左缘 = 区域左缘；topMargin 与居中同式使内容垂直居中于区域。
     * 同时把区域与 dockLeft 模式记入包装层，旋转重建后由 {@link DragFrameLayout#relayoutForOrientation}
     * 按同 id 新实例重新贴回左缘。区域/窗口尚未布局时挂布局监听重试至应用成功（同 {@link #centerPopupInRegion}）。
     */
    public static void dockPopupInRegionLeft(PopupWindow popupWindow, View region) {
        if (popupWindow == null || region == null) return;
        if (popupWindow.getContentView() instanceof DragFrameLayout) {
            ((DragFrameLayout) popupWindow.getContentView()).setCenterRegion(region, true);
        }
        if (!applyRegionAnchor(popupWindow, region, ANCHOR_DOCK_LEFT)) {
            addRegionAnchorRetryListener(popupWindow, region, ANCHOR_DOCK_LEFT);
        }
    }
    /**
     * 将经 {@link #setupDraggablePopup} 包装为全窗口的 popup 内容贴到指定区域（如 layout_game_right）
     * 的**右上角**（区别于 {@link #centerPopupInRegion} 居中、{@link #dockPopupInRegionLeft} 贴左缘）：
     * 包装层（DragFrameLayout）铺满整屏，内容以 Gravity.TOP|END 布局，通过 rightMargin 把内容右缘
     * 从窗口右缘向左平移「窗口右 - 区域右」的距离，topMargin 把内容顶缘对齐到区域顶缘。
     * 区域/窗口尚未布局时挂布局监听重试至应用成功（同 {@link #centerPopupInRegion}）。供决斗记录这类
     * 固定在右上角、需铺满整屏参与跨窗口触摸转发与点击置顶的浮层使用。
     */
    public static void anchorPopupInRegionTopRight(PopupWindow popupWindow, View region) {
        if (popupWindow == null || region == null) return;
        if (!applyRegionAnchor(popupWindow, region, ANCHOR_TOP_RIGHT)) {
            addRegionAnchorRetryListener(popupWindow, region, ANCHOR_TOP_RIGHT);
        }
    }

    /**
     * 区域居中（包装层版，窗口宿主无关）：与 {@link #centerPopupInRegion} 同语义，但只拿到包装层，
     * 因此 {@link DialogWindowHost} 的 Dialog 宿主也能用。几何按屏幕坐标以包装层为窗口参照解算
     *（见 {@code applyRegionAnchorToWrapper}），跨窗口时不会错开一个窗口原点。
     * 抬升守卫也在核心里按宿主判定，Dialog 宿主恒不命中。
     */
    public static void centerWrapperInRegion(View wrapper, View region) {
        if (wrapper == null || region == null) return;
        if (wrapper instanceof DragFrameLayout) {
            ((DragFrameLayout) wrapper).setCenterRegion(region);
        }
        if (!applyRegionAnchorToWrapper(wrapper, region, ANCHOR_CENTER)) {
            addWrapperAnchorRetryListener(wrapper, region, ANCHOR_CENTER);
        }
    }

    /** 贴区域左缘 + 区域垂直居中（包装层版，同 {@link #dockPopupInRegionLeft}） */
    public static void dockWrapperInRegionLeft(View wrapper, View region) {
        if (wrapper == null || region == null) return;
        if (wrapper instanceof DragFrameLayout) {
            ((DragFrameLayout) wrapper).setCenterRegion(region, true);
        }
        if (!applyRegionAnchorToWrapper(wrapper, region, ANCHOR_DOCK_LEFT)) {
            addWrapperAnchorRetryListener(wrapper, region, ANCHOR_DOCK_LEFT);
        }
    }

    /** 贴区域右上角（包装层版，同 {@link #anchorPopupInRegionTopRight}） */
    public static void anchorWrapperInRegionTopRight(View wrapper, View region) {
        if (wrapper == null || region == null) return;
        if (!applyRegionAnchorToWrapper(wrapper, region, ANCHOR_TOP_RIGHT)) {
            addWrapperAnchorRetryListener(wrapper, region, ANCHOR_TOP_RIGHT);
        }
    }
    public void showPopup(PopupWindow popupWindow, View anchorView, int gravity, int xOffset, int yOffset) {
        if (context instanceof Activity) {
            Activity activity = (Activity) context;
            if (activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
        }

        View effectiveAnchor = null;
        if (context instanceof Activity) {
            Activity activity = (Activity) context;
            View decorView = activity.getWindow().getDecorView();
            effectiveAnchor = decorView;
        }
        if (effectiveAnchor == null) {
            effectiveAnchor = anchorView;
        }
        if (effectiveAnchor == null || effectiveAnchor.getWindowToken() == null) {
            return;
        }

        try {
            if (hasSavedPosition && !isRegionAnchoredPopup(popupWindow)) {
                popupWindow.showAtLocation(effectiveAnchor, Gravity.NO_GRAVITY, lastX, lastY);
            } else {
                // 区域锚定的全窗口包装层不接受“整窗绝对偏移”式记忆位：那是上一方向的屏幕坐标，
                // 在新方向重放会把铺满整屏的层连同 margin 定位一起推出屏外，故忽略并清除
                if (hasSavedPosition) clearSavedPosition();
                popupWindow.showAtLocation(effectiveAnchor, gravity, xOffset, yOffset);
            }
        } catch (Exception e) {
            // Token may become invalid (e.g. OPPO ColorOS OplusViewRootImplHooks$ColorW)
        }
    }

    /**
     * 该弹窗是否为“内容按区域定位”的全窗口包装层（已由 {@link #centerPopupInRegion} /
     * {@link #dockPopupInRegionLeft} 记下过居中区）：这类弹窗每次显示/旋转都重算区域定位，
     * 拖拽位置仅作会话内平移，不应以窗口绝对偏移形式恢复。
     */
    protected static boolean isRegionAnchoredPopup(PopupWindow popupWindow) {
        if (popupWindow == null) return false;
        View content = popupWindow.getContentView();
        return content instanceof DragFrameLayout
                && ((DragFrameLayout) content).centerRegionId != View.NO_ID;
    }

    /**
     * 该弹窗是否为 {@link #setupDraggablePopup} 包装成「铺满窗口的包装层」的弹窗：
     * 供 {@link ImePopupAdjuster} 区分抬升方式——包装层弹窗收缩窗口并把内容贴底，
     * 而猜拳/先后攻/位置选择这类自定位弹窗改为整窗上移（尺寸不动，不裁剪内容）。
     */
    public static boolean isWrappedFullscreenPopup(PopupWindow popupWindow) {
        return popupWindow != null && popupWindow.getContentView() instanceof DragFrameLayout;
    }

    /**
     * 把包装层的某个子视图登记为「钉在窗口底缘、不参与拖拽」（等待弹窗的大厅聊天行）：
     * 拖拽平移只作用于弹窗面板，聊天行原地不动、始终贴住窗口底缘——键盘抬起窗口
     * ADJUST_RESIZE 压缩时行随底边上移，与面板同窗同帧抬高，面板不可能盖住它。
     */
    public static void setPinnedChild(PopupWindow popupWindow, View child) {
        if (popupWindow == null || child == null) return;
        View content = popupWindow.getContentView();
        if (content instanceof DragFrameLayout) {
            ((DragFrameLayout) content).setPinnedChild(child);
        }
    }
    /**
     * 该弹窗当前是否收缩成底部横条（包装层的收缩态）：未包装、无包装层或处于展开态返回 false。
     * 供 {@link ImePopupAdjuster} 跳过收缩态弹窗——横条几何（贴区域底部、与聊天输入框同高同位）
     * 由各 dialog 自己按布局变化解算，输入法抬升联动介入会把横条推离输入框或撑回整块窗口。
     */
    public static boolean isPopupCollapsed(PopupWindow popupWindow) {
        if (popupWindow == null) return false;
        View content = popupWindow.getContentView();
        return content instanceof DragFrameLayout && ((DragFrameLayout) content).collapsed;
    }
    /**
     * 该弹窗当前是否处于 {@link ImePopupAdjuster} 驱动的输入法自动最小化态：
     * 供联动工具区分「自己收缩的」（需继续每帧重锚横条底边）与「dialog 自己手动收缩的」
     * （交由其自身锚定逻辑，本工具不介入）。
     */
    public static boolean isPopupAutoCollapsed(PopupWindow popupWindow) {
        if (popupWindow == null) return false;
        View content = popupWindow.getContentView();
        return content instanceof DragFrameLayout
                && ((DragFrameLayout) content).imeAutoCollapsed
                && ((DragFrameLayout) content).collapsed;
    }
    /**
     * 程序化把弹窗自动最小化为底部横条，并把横条底边贴到 {@code barBottomScreenY}
     * （屏幕坐标）。未启用收缩的弹窗会动态补装横条与把手；已是用户手动收缩态的只接管
     * 横条重锚不重复收缩。返回 false 表示弹窗结构不可收缩（调用方应跳过该弹窗）。
     */
    public static boolean collapsePopupForIme(PopupWindow popupWindow, int barBottomScreenY) {
        if (popupWindow == null) return false;
        View content = popupWindow.getContentView();
        return content instanceof DragFrameLayout
                && ((DragFrameLayout) content).collapseForIme(barBottomScreenY);
    }

    /** 撤销输入法自动最小化，恢复原始尺寸（非本工具收缩的弹窗为无操作） */
    public static boolean expandPopupFromIme(PopupWindow popupWindow) {
        if (popupWindow == null) return false;
        View content = popupWindow.getContentView();
        return content instanceof DragFrameLayout && ((DragFrameLayout) content).expandFromIme();
    }

    /** 收缩态横条视图（未收缩/未包装返回 null）：供联动工具实测横条底边与目标线是否收敛 */
    public static View getCollapseBarView(PopupWindow popupWindow) {
        if (popupWindow == null) return null;
        View content = popupWindow.getContentView();
        return content instanceof DragFrameLayout ? ((DragFrameLayout) content).collapseBar : null;
    }

    /** 核对窗口是否撑开时的允许误差（px）：实测宽高 ≥ 目标值 − 此值即视为已撑开 */
    private static final int GROW_VERIFY_TOL_PX = 4;
    /** 尺寸下发后的核对延后（ms）：{@code update} 只提交请求，本帧内实测高仍是旧值 */
    private static final long GROW_VERIFY_DELAY_MS = 60L;

    /**
     * 核对弹窗窗口是否真被撑到目标矩形，未撑开就按该矩形重建窗口。
     * <p>
     * 真机结论（{@link ImePopupAdjuster} 的输入法还原路径同样验证）：{@code PopupWindow.update}
     * 能把窗口缩小、却可能拒绝把它撑回原尺寸。收缩成横条的 dialog（如 PosSelectDialog 自壳层经
     * {@code popup.update} 在展开几何与横条几何之间切换）点横条恢复时，窗口停在横条高而内容已
     * 重新显示，弹窗就被裁成一小条——即「最小化后展不开」。重建（{@code removeViewImmediate +
     * addView}）是按 {@code WindowManager.LayoutParams} 直接向窗口管理器申请尺寸，不受 update
     * 只缩不撑的限制；不经 {@code PopupWindow.dismiss}，故不触发任何 dialog 的 OnDismissListener
     * 与应答语义（与多层弹窗置顶同手法）。
     *
     * @param x,y,w,h 刚下发的目标矩形（重建时原样写回窗口参数）
     */
    public static void ensurePopupWindowSize(PopupWindow popupWindow, int x, int y, int w, int h) {
        if (popupWindow == null || w <= 0 || h <= 0) return;
        final View content = popupWindow.getContentView();
        if (content == null) return;
        content.postDelayed(() -> {
            if (!popupWindow.isShowing() || !content.isAttachedToWindow()) return;
            // 实测取承载 WindowManager.LayoutParams 的窗口 decor：内容视图可能因内边距/背景
            // inset 与窗口高不一致；PopupWindow.update 会同步改写内容的 LayoutParams，
            // 故绝不能拿 getLayoutParams().height 当判据（下发后立刻就是目标值）
            View window = content;
            while (window != null
                    && !(window.getLayoutParams() instanceof WindowManager.LayoutParams)) {
                window = window.getParent() instanceof View ? (View) window.getParent() : null;
            }
            if (window == null) return;
            // 两维一并核对：ROM 拒绝撑回时不区分方向，只判高度会让被裁窄的弹窗漏兜底
            if (window.getHeight() >= h - GROW_VERIFY_TOL_PX
                    && window.getWidth() >= w - GROW_VERIFY_TOL_PX) return;
            WindowManager.LayoutParams lp =
                    (WindowManager.LayoutParams) window.getLayoutParams();
            lp.x = x;
            lp.y = y;
            lp.width = w;
            lp.height = h;
            int animations = lp.windowAnimations;
            // 重建期间抑制进出场动画，避免弹窗闪烁
            lp.windowAnimations = 0;
            try {
                WindowManager wm = (WindowManager) window.getContext()
                        .getSystemService(Context.WINDOW_SERVICE);
                if (wm == null) return;
                wm.removeViewImmediate(window);
                wm.addView(window, lp);
            } catch (Exception ignored) {
                // token 失效或窗口正在销毁时放弃重建，弹窗随 dismiss 自行清理
            } finally {
                lp.windowAnimations = animations;
            }
        }, GROW_VERIFY_DELAY_MS);
    }
    /**
     * 弹窗参与输入法抬升联动的「内容根」：{@code setupDraggablePopup} 包装成全窗口的弹窗，
     * 其区域锚定 margin 与贴底重力都作用在包装层的第一个子 view（真正的对话框根布局）上，
     * 故抬升/还原必须改这个子 view 而不是包装层本身；未包装的自定位弹窗返回值即其内容视图。
     */
    public static View liftedContentView(PopupWindow popupWindow) {
        if (popupWindow == null) return null;
        View root = popupWindow.getContentView();
        if (root instanceof DragFrameLayout && ((DragFrameLayout) root).getChildCount() > 0) {
            return ((DragFrameLayout) root).getChildAt(0);
        }
        return root;
    }
    /**
     * 让弹窗按已登记的区域重新定位（未登记过区域的弹窗为无操作）：
     * 供 {@link ImePopupAdjuster} 在输入法收起、窗口恢复全尺寸后补做被推迟的区域锚定，
     * 使弹窗回到 layout_game_right 中央（用户规格）。收缩态改为逐轮重锚横条，使其跟随
     * 降回原位的聊天输入框贴回其上方（用户规格：已最小化的 dialog 随输入法一起升降）。
     */
    public static void reanchorPopup(PopupWindow popupWindow) {
        if (popupWindow == null) return;
        View wrapper = popupWindow.getContentView();
        if (!(wrapper instanceof DragFrameLayout)) return;
        DragFrameLayout layer = (DragFrameLayout) wrapper;
        if (layer.collapsed) {
            layer.refreshCollapseAnchors();
        } else {
            layer.reanchorToRegion();
        }
    }

    /** 清除本弹窗持久化的拖拽位置，下次显示回到默认居中布局。 */
    public void clearSavedPosition() {
        lastX = 0;
        lastY = 0;
        hasSavedPosition = false;
        prefs.edit().remove(dialogId + KEY_X).remove(dialogId + KEY_Y).apply();
    }

    /** 按 dialogId 清除某个弹窗持久化的拖拽位置（供对话框释放自身布局时调用，不影响其他弹窗）。 */
    public static void clearPosition(Context context, String dialogId) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(dialogId + KEY_X)
            .remove(dialogId + KEY_Y)
            .apply();
    }

    public static void resetAllPositions(Context context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply();
    }
    public void setupDraggableView(View targetView) {
        if (!ENABLE_DRAG) return;
        if (!(targetView instanceof ViewGroup)) {
            setupSimpleDraggableView(targetView);
            return;
        }

        final ViewGroup viewGroup = (ViewGroup) targetView;
        final float[] grabDX = new float[1];
        final float[] grabDY = new float[1];
        final boolean[] dragging = new boolean[]{false};

        View.OnTouchListener dragListener = (v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    grabDX[0] = event.getRawX() - targetView.getLeft();
                    grabDY[0] = event.getRawY() - targetView.getTop();
                    dragging[0] = false;
                    return false;

                case MotionEvent.ACTION_MOVE:
                    if (!dragging[0]) {
                        float dx = event.getRawX() - (targetView.getLeft() + grabDX[0]);
                        float dy = event.getRawY() - (targetView.getTop() + grabDY[0]);
                        if (Math.abs(dx) < 8 && Math.abs(dy) < 8) {
                            return false;
                        }
                        dragging[0] = true;
                        targetView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    }
                    int newX = (int) (event.getRawX() - grabDX[0]);
                    int newY = (int) (event.getRawY() - grabDY[0]);
                    targetView.setLeft(newX);
                    targetView.setTop(newY);
                    targetView.setRight(newX + targetView.getWidth());
                    targetView.setBottom(newY + targetView.getHeight());
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging[0]) {
                        savePosition(targetView.getLeft(), targetView.getTop());
                    }
                    dragging[0] = false;
                    return false;
            }
            return false;
        };

        setTouchListenerRecursively(viewGroup, dragListener);
        targetView.setOnTouchListener(dragListener);
    }

    protected void setTouchListenerRecursively(ViewGroup parent, View.OnTouchListener listener) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            child.setOnTouchListener(listener);
            
            if (child instanceof ViewGroup) {
                setTouchListenerRecursively((ViewGroup) child, listener);
            }
        }
    }
    protected void setupSimpleDraggableView(View targetView) {
        if (!ENABLE_DRAG) return;
        final float[] grabDX = new float[1];
        final float[] grabDY = new float[1];
        final boolean[] dragging = new boolean[]{false};

        targetView.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    grabDX[0] = event.getRawX() - targetView.getLeft();
                    grabDY[0] = event.getRawY() - targetView.getTop();
                    dragging[0] = false;
                    return false;

                case MotionEvent.ACTION_MOVE:
                    if (!dragging[0]) {
                        float dx = event.getRawX() - (targetView.getLeft() + grabDX[0]);
                        float dy = event.getRawY() - (targetView.getTop() + grabDY[0]);
                        if (Math.abs(dx) < 8 && Math.abs(dy) < 8) {
                            return false;
                        }
                        dragging[0] = true;
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    }
                    int newX = (int) (event.getRawX() - grabDX[0]);
                    int newY = (int) (event.getRawY() - grabDY[0]);
                    targetView.setLeft(newX);
                    targetView.setTop(newY);
                    targetView.setRight(newX + targetView.getWidth());
                    targetView.setBottom(newY + targetView.getHeight());
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging[0]) {
                        savePosition(targetView.getLeft(), targetView.getTop());
                    }
                    dragging[0] = false;
                    return false;
            }
            return false;
        });
    }
}

