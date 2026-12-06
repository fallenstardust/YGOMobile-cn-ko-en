package cn.garymb.ygomobile.utils;

import android.app.Activity;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.PopupWindow;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import cn.garymb.ygomobile.lite.R;

/**
 * 大厅层宿主窗：一个 Activity 一个宿主 Dialog 窗口，窗口内自带「常驻底部行（大厅专属
 * 4 按钮 + 聊天输入框）」与「弹窗层栈」，两者同属一个窗口。
 *
 * <p><b>为什么要这样一个宿主窗，而不是各弹窗各自建窗</b>：
 * <ul>
 *   <li><b>层与层之间不再遮挡</b>：宿主窗只有这一个窗口，LanMode → CreateHost → PlayerWaiting
 *       之类的前后关系由 {@code FrameLayout} 的子序保证（后加者绘制在上、最先命中触摸），
 *       不需要赌 WMS 对同 token 下多个窗口的排序，也不会出现「父窗是独立窗、子窗仍是
 *       Activity DecorView 子视图」那种整层盖住子窗的情况。</li>
 *   <li><b>聊天输入框与输入法同步抬高</b>：输入框就在宿主窗口内，它自己就是输入法目标；
 *       本窗是非浮动 + MATCH_PARENT + {@code ADJUST_RESIZE}，键盘一升起 WMS 直接压缩本窗内容区
 *       ——底部行贴住键盘上沿、层面板（Gravity.CENTER）同步上移，整组一起抬高，
 *       <b>零测距、零补偿代码</b>。这正是把聊天行从 Activity 的 layout_game_right 搬进来的原因：
 *       放在 Activity 窗里时，弹窗窗与输入框分属两窗，只能靠外部测距互让（历史上反复闪动、
 *       贴不住的根源）。</li>
 *   <li><b>旋转只有一处要处理</b>：窗口尺寸重解析与系统栏同步由 {@link DialogWindowHost} 承担
 *       （它已修好深蓝条/下半屏黑/托盘露出三件事），层的尺寸在 {@link #refreshAllForOrientation}
 *       里逐层按新方向重解，不必每个弹窗自己再写一遍。</li>
 *   <li><b>返回键由窗口层吞掉</b>：同 {@link DialogWindowHost}，关闭只走界面退出键。</li>
 * </ul>
 *
 * <p>决斗弹窗不在本宿主内：它们必须保持「与 Activity 的聊天输入框同窗」才能满足
 * 「决斗中聊天框必须可用」这条既有规格，继续走 PopupWindow + {@code ImePopupAdjuster}。
 */
public final class DialogLayerHost {

    /** Activity 级单例（同进程只有一个决斗界面实例，与 YGOProActivity singleTop 一致） */
    private static DialogLayerHost sHost;

    private final DialogWindowHost windowHost;
    /** 全屏根：child0 = 底部行（可空），其后依次为各弹窗层容器（越靠后越在上） */
    private final FrameLayout root;
    private final List<Layer> layers = new ArrayList<>();
    private View bottomBar;

    /** 一层：外层容器铺满根、面板按方向解算后居中；记录设计尺寸供旋转重解 */
    private static final class Layer {
        final FrameLayout container;
        final View panel;
        final int designW;
        final int designH;
        final boolean swapForPortrait;
        PopupWindow.OnDismissListener onPop;

        Layer(FrameLayout container, View panel, int designW, int designH, boolean swap) {
            this.container = container;
            this.panel = panel;
            this.designW = designW;
            this.designH = designH;
            this.swapForPortrait = swap;
        }
    }

    private DialogLayerHost(Activity activity) {
        root = new FrameLayout(activity);
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setClipChildren(false);
        windowHost = DialogWindowHost.forLayeredRoot(activity, root, "dialog_layer_host");
    }

    public static DialogLayerHost get(Activity activity) {
        if (sHost == null) sHost = new DialogLayerHost(activity);
        return sHost;
    }

    /**
     * 挂上常驻底部行（{@code R.layout.layout_lobby_chat_row} 的根 view）。
     * 作为 child0 常驻，弹窗层始终叠在它之上；本窗被压缩时它与层一起上移。
     */
    public void attachBottomBar(View row) {
        if (row == null || bottomBar == row) return;
        detachBottomBar();
        if (row.getParent() instanceof ViewGroup) {
            ((ViewGroup) row.getParent()).removeView(row);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        bottomBar = row;
        root.addView(row, 0, lp);
    }

    /** 撤下底部行（离开大厅聊天语境时调用；此时若已无层，宿主窗随之关闭） */
    public void detachBottomBar() {
        if (bottomBar == null) return;
        root.removeView(bottomBar);
        bottomBar = null;
        if (layers.isEmpty()) windowHost.dismiss();
    }

    public View getBottomBar() {
        return bottomBar;
    }

    /**
     * 显示一个弹窗层（同一 view 重复调用即置到最前并重解尺寸）。
     *
     * @param designW/designH 该弹窗的<b>设计（未限宽）尺寸</b>，与调用方原先传给
     *                        {@link DialogWindowHost} 的值同口径
     * @param swapForPortrait 竖屏是否换位成正方形（建主/局域网/单机/等待类弹窗为 true）
     * @param onPop           本层被收起时的回调（对应原 PopupWindow 的 OnDismissListener）
     */
    public void showLayer(View panel, int designW, int designH, boolean swapForPortrait,
                          PopupWindow.OnDismissListener onPop) {
        if (panel == null) return;
        Layer exist = findLayer(panel);
        if (exist != null) {
            root.removeView(exist.container);
            layers.remove(exist);
            exist.onPop = onPop;
            layers.add(exist);
            root.addView(exist.container, layerParams(exist));
            windowHost.show();
            return;
        }
        FrameLayout container = new FrameLayout(panel.getContext());
        container.setClickable(true);
        container.setFocusable(true);
        Layer layer = new Layer(container, panel, designW, designH, swapForPortrait);
        layer.onPop = onPop;
        if (panel.getParent() instanceof ViewGroup) {
            ((ViewGroup) panel.getParent()).removeView(panel);
        }
        container.addView(panel, layerParams(layer));
        layers.add(layer);
        root.addView(container, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        windowHost.show();
    }

    /** 收起一个层；层与底部行都空了就把宿主窗一起关掉（触发各层 onPop 由调用方收尾） */
    public void hideLayer(View panel) {
        Layer layer = findLayer(panel);
        if (layer == null) return;
        root.removeView(layer.container);
        layers.remove(layer);
        if (layer.onPop != null) layer.onPop.onDismiss();
        if (layers.isEmpty() && bottomBar == null) windowHost.dismiss();
    }

    public boolean isLayerShowing(View panel) {
        return findLayer(panel) != null;
    }

    /** 强制收起全部层（保留底部行）：用于宿主窗整体退场前的一次性收口 */
    public void popAllLayers() {
        for (Layer l : new ArrayList<>(layers)) hideLayer(l.panel);
    }

    /** 关闭宿主窗并清空全部内容（含底部行） */
    public void dismiss() {
        for (Layer l : new ArrayList<>(layers)) {
            root.removeView(l.container);
            if (l.onPop != null) l.onPop.onDismiss();
        }
        layers.clear();
        if (bottomBar != null) {
            root.removeView(bottomBar);
            bottomBar = null;
        }
        windowHost.dismiss();
    }

    public boolean isShowing() {
        return windowHost.isShowing();
    }

    public View getRoot() {
        return root;
    }

    /** 宿主窗的窗口外壳（需要窗口级能力时用，例如系统栏与置顶已由它负责） */
    public DialogWindowHost getWindowHost() {
        return windowHost;
    }

    /**
     * 旋转后逐层重解尺寸（由 {@code YGOProActivityBase.setupFullScreen()} 统一驱动）。
     * <p>层面板的 LayoutParams 是按当时方向解算的固定像素值，Activity 声明了 configChanges
     * 不会重建这些弹窗，旋转后不重解就会沿用另一方向的比例（横屏下高度超屏、显示不完）。
     * {@link DialogWindowHost#refreshAllForOrientation} 负责把窗口本身按新屏幕重下
     * {@code MATCH_PARENT}，本方法负责窗口内的各层。
     */
    public static void refreshAllForOrientation(Context ctx) {
        DialogLayerHost host = sHost;
        if (host == null) return;
        if (!host.windowHost.isShowing()) return;
        for (Layer l : new ArrayList<>(host.layers)) {
            ViewGroup.LayoutParams raw = l.panel.getLayoutParams();
            if (!(raw instanceof FrameLayout.LayoutParams)) continue;
            l.panel.setLayoutParams(layerParams(l));
            l.panel.requestLayout();
        }
    }

    /** 释放单例（Activity onDestroy 调用，避免持有已销毁的 Activity 与整棵视图树） */
    public static void release() {
        if (sHost == null) return;
        sHost.windowHost.dismiss();
        sHost.layers.clear();
        sHost.bottomBar = null;
        sHost = null;
    }

    /** 按当前方向解算层面板的居中布局参数（与 {@link DialogWindowHost} 同一套尺寸公式） */
    private static FrameLayout.LayoutParams layerParams(Layer layer) {
        Context ctx = layer.panel.getContext();
        int[] fitted = DraggablePopupHelper.orientedFitSize(
                ctx, layer.designW, layer.designH, layer.swapForPortrait);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(fitted[0], fitted[1]);
        lp.gravity = Gravity.CENTER;
        return lp;
    }

    private Layer findLayer(View panel) {
        for (Iterator<Layer> it = layers.iterator(); it.hasNext(); ) {
            Layer l = it.next();
            if (l.panel == panel) return l;
            // 面板已脱离视图树（被调用方自行摘走）：顺手清掉残留条目，避免持有整棵视图树
            if (l.container.getParent() == null) {
                it.remove();
            }
        }
        return null;
    }
}
