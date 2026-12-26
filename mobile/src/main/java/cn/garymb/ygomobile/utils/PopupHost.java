package cn.garymb.ygomobile.utils;

/**
 * 弹窗窗口宿主抽象：把「承载一个全窗口包装层的窗口」这一角色从具体窗口类型里摘出来，
 * 使 {@link DragFrameLayout} 包装层的三项能力不再绑死 {@code android.widget.PopupWindow}：
 * <ul>
 *   <li><b>区域锚定</b>（贴 layout_game_right 中心/左缘/右上角）与其后的旋转重排；</li>
 *   <li><b>IME 升降后重锚</b>（{@code onSizeChanged} 只在宿主仍在显且未被输入法抬升时补锚）；</li>
 *   <li><b>点击置顶</b>（把宿主窗口重排到同类窗口最上层；仅 PopupWindow 宿主，Dialog 宿主
 *       不做窗口级重建，见 {@link #isDialogHost()}）。</li>
 * </ul>
 * 两个实现：{@link DraggablePopupHelper#popupHost}（PopupWindow，决斗弹窗主流形态，
 * 在 API 23+ 作为子视图挂进 Activity 的 DecorView）与
 * {@link DraggablePopupHelper#dialogHost}（{@link DialogWindowHost} 的独立 Dialog 窗口，
 * lobby 类弹窗用）。包装层自身的定位一律按<b>屏幕坐标</b>解算，所以两者共用同一套几何公式：
 * 跨窗口时区域矩形与包装层矩形不再共享同一个窗口原点，改用屏幕坐标才不会在 Dialog 窗口被
 * 输入法收缩后把内容锚到错位的地方。
 */
public interface PopupHost {

    /** 宿主窗口当前是否在显：包装层据此决定要不要继续重锚（已 dismiss 时窗口矩形无意义） */
    boolean isShowing();

    /**
     * 该窗口此刻是否正处于 {@link ImePopupAdjuster} 驱动的输入法抬升态。
     * <p>抬升期间内容按「底边贴抬高后的聊天输入框上沿」临时定位，区域锚定的 margin 会把内容
     * 拉回区域中央而与输入框重叠（用户规格：互不遮挡），故锚定必须先让路，等 {@code ImePopupAdjuster}
     * 还原时再补做。Dialog 宿主不参与该联动（其抬高由 宿主抬升 以 translationY
     * 实现，与 margin 正交），恒返回 false。
     */
    boolean isImeAdjusted();

    /**
     * 宿主是否为独立 Dialog 窗口（{@link DialogWindowHost} 承载的大厅父窗）。
     * <p>点击置顶对 PopupWindow 宿主可以安全地做一次无动画的
     * {@code removeViewImmediate + addView} 重排（PopupDecorView 只是 Activity DecorView 的子视图）；
     * 而 Dialog 宿主本身就是整个父窗，窗内还挂着同窗 overlay 子窗（如 P2 选卡组窗），拆掉再挂
     * 会让整棵树连同子窗一起脱离/重入窗口，焦点、输入法目标与 surface 全部重建，重则表现为
     * 界面长时间无响应（选卡组窗 ANR），故该类宿主不参与重建式置顶。
     */
    default boolean isDialogHost() {
        return false;
    }
}
