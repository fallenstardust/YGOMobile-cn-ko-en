package cn.garymb.ygomobile.utils;

import android.view.View;

/**
 * 「父窗同窗 overlay」宿主抽象：把一个子窗（选卡组窗、/ai 人机列表等）作为父窗窗口内
 * 最顶层子视图显示所需的四项能力。
 * <p>两种实现：{@link DialogWindowHost}（大厅父窗是独立 Dialog 窗口）与
 * {@link DraggablePopupHelper#popupOverlayHost}（父窗是铺满整屏的 PopupWindow，如玩家等待界面）。
 * <p>为什么走同窗 overlay 而不是另开窗口：同窗时层级由 FrameLayout 子序保证（后加者绘制在上、
 * 最先命中触摸），不赌 WMS 对多个窗口的排序，也不会出现「子窗被父窗整层盖住看不见点不动」；
 * 子窗自带的全屏容器同时充当拦截层，显示期间父窗面板/聊天行与窗口外区域都点不到
 * （用户规格：子窗显示时暂时禁用点击区域外）。
 */
public interface OverlayHost {

    /** 父窗是否在显（未在显时不能挂 overlay，调用方应退回独立弹窗路径） */
    boolean isShowing();

    /** 父窗全窗口包装层：overlay 的父容器，同时作为拖拽层面板外触摸的转发目标基准 */
    View getWrapper();

    /**
     * 在父窗内以最顶层子视图挂上 overlay（加在包装层最后一个子 view，后加者绘制在上）。
     *
     * @param w,h     子窗尺寸，直接作为 LayoutParams 宽高传入（可传 MATCH_PARENT/WRAP_CONTENT）
     * @param gravity 在包装层内的对齐方式
     * @return 是否成功加入（父窗未在显/包装层不可用时 false）
     */
    boolean addOverlayChild(View view, int w, int h, int gravity);

    /** 从父窗摘除 overlay（未挂着时为无操作） */
    void removeOverlayChild(View view);
}
