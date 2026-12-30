package cn.garymb.ygomobile.game.deck;

import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.bean.DeckInfo;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.widget.CardGroupView;
import cn.garymb.ygomobile.ui.widget.CardView;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.data.Card;

/**
 * === 卡组编辑器批量勾选模式（长按进入 / 点击勾选 / 按住整组拖动）===
 * <p>
 * 与单卡拖拽（{@link DeckDropHandler}）互斥协作：本类只在“批量模式”激活时接管卡片的点击、
 * 长按与拖动，退出后一切恢复原有单卡语义。整组拖动松手后的三条落点规则：
 * <ul>
 * <li>落点为主卡组：勾选里只能放额外卡组的卡（融合 / 同调 / 超量 / 连接）保持原位不动，
 *     其余卡参与搬运；若整组都是额外卡组卡则本次不动并提示。</li>
 * <li>落点为额外卡组：主卡组向的卡保持原位不动，其余（即额外卡组卡）可整组移入额外或副卡组区。</li>
 * <li>落点为副卡组：全部勾选卡都可整组移入。</li>
 * </ul>
 * 搬运前先按 {@code getMaxMainCount / getMaxExtraCount / getMaxSideCount}（含换副卡组期间的
 * 临时放宽口径）预演拖动后三个区各自的张数，任一区会超出上限则整组移动全部作废并 toast 原因，
 * 不做部分生效。校验通过才真正改 {@link DeckInfo} 的三个列表。仅在 UI 线程调用。
 * <p>
 * 退出本模式的专用入口是侧边按钮列上的退出多选键（{@code btn_deck_batch_exit}，只在模式内点亮，
 * 取代以前每次进模式弹一次、挡住卡片的操作提示 toast）与返回键；按用户规格取消掉最后一张勾
 * 也直接退出，批量删除与整组搬运落定后同样自动退出。
 * <p>
 * 长按与拖动互斥：按住期间位移超 slop 即作废长按计时；本次手势刚进多选、手指随即真拖起来的，
 * 当场退出多选并接回单卡拖拽（与卡组管理页同一仲裁口径），拖动半途不会再变成多选。
 */
class DeckBatchSelectionManager implements BatchCardDragHelper.BatchDropHandler {

    /** 勾选条目在卡区间固定按 主→额外→副、区内按下标升序排列，保证移动顺序可预期 */
    private static final DeckInfo.Type[] ZONE_ORDER =
            {DeckInfo.Type.Main, DeckInfo.Type.Extra, DeckInfo.Type.Side};

    /** 长按门槛：与卡组管理页同一口径（调手感只改 {@link Constants#LONG_PRESS_DRAG}）。
     *  门槛沿用旧版 500ms 的手感，不再靠拉长门槛迁就「按住拖动」；那一类手势改由起拖仲裁否决
     *  （见 {@link #enteredBatchByCurrentGesture}） */
    private static final long HOLD_LONG_PRESS_MS = Constants.LONG_PRESS_DRAG;

    private final DeckEditorManager owner;
    /**
     * 勾选集：卡区 → （区内下标 → 勾选当时该下标上的 Card 实例）。
     * 额外存卡片实例是为了在下标因洗牌/排序/换卡组/整组搬运而失去原义时，
     * 能自动识别并丢弃失效勾选，不会把勾错到另一张卡上。
     */
    private final Map<DeckInfo.Type, TreeMap<Integer, Card>> checked = new EnumMap<>(DeckInfo.Type.class);
    /** 按用户勾选先后顺序记录的勾选条目（与 checked 同步增删清），供指定起手按序取牌 */
    private final List<Entry> checkOrder = new ArrayList<>();

    private BatchCardDragHelper batchDragHelper;
    /**
     * 整组拖到此处即批量删除的落点（搜索结果列表）。本方法在
     * {@code cardSearcherManager.bindViews} 之前执行，故不能用 getSearchRecyclerView()（此时还是
     * 上一棵视图树 / null 的引用），与 DeckDropHandler#setup 同样直接从 rootView 查。
     */
    private View deleteTargetView;
    private boolean batchMode;
    /**
     * 本次手势刚把批量模式从「关」开到（长按当场进模式）。手指随后真的移动起来，说明本次手势其实
     * 是要拖这张卡：与卡组管理页 DeckBatchEditController 同口径，当场退出多选并接回单卡拖拽，
     * 而不是把这次拖动变成整组搬运。手势结束（UP/CANCEL/新 DOWN）即复位。
     */
    private boolean enteredBatchByCurrentGesture;

    /** 一个勾选条目：所属卡区 + 区内下标 + 卡片 */
    private static final class Entry {
        final DeckInfo.Type zone;
        final int index;
        final Card card;

        Entry(DeckInfo.Type zone, int index, Card card) {
            this.zone = zone;
            this.index = index;
            this.card = card;
        }
    }

    DeckBatchSelectionManager(DeckEditorManager owner) {
        this.owner = owner;
        for (DeckInfo.Type zone : ZONE_ORDER) checked.put(zone, new TreeMap<>());
    }

    /**
     * 建立整组拖动助手、把三个卡组网格与搜索结果列表登记为落点，并接线侧边按钮列上的
     * 退出多选键（视图树重建后需重新调用）
     */
    void setup() {
        SoundManager sound = owner.soundManager;
        batchDragHelper = new BatchCardDragHelper(owner.activity, this, sound);
        batchDragHelper.addDropTarget(owner.cgvMain);
        batchDragHelper.addDropTarget(owner.cgvExtra);
        batchDragHelper.addDropTarget(owner.cgvSide);
        //与单卡拖拽同口径：搜索结果列表也是落点，整组松手在此即视为批量删除
        deleteTargetView = owner.rootView == null ? null
                : owner.rootView.findViewById(R.id.rv_deck_search_results);
        if (deleteTargetView != null) batchDragHelper.addDropTarget(deleteTargetView);
        // 退出多选键（owner.btnDeckBatchExit，横屏在 undo/redo 上方、竖屏在 undo 左侧）：
        // 该键在视图树里的位置随方向而变，故经 activity 全树查找；点击即走与返回键同一条
        // 收口路径（清空勾选 + 恢复单卡拖拽语义）
        owner.btnDeckBatchExit = owner.activity.findViewById(R.id.btn_deck_batch_exit);
        if (owner.btnDeckBatchExit != null) owner.btnDeckBatchExit.setOnClickListener(v -> reset());
        applyExitButtonVisibility();
    }

    /** 退出批量模式：收起在飞浮层、清空勾选与打勾图标（切卡组 / 旋转重绑 / 退出编辑器 / 返回键共用） */
    void reset() {
        boolean wasBatch = batchMode;
        enteredBatchByCurrentGesture = false;
        //旋转或退出时可能正处于整组拖动中：先把浮层收掉，否则卡图快照会残留在界面上
        if (batchDragHelper != null && batchDragHelper.isDragging()) {
            batchDragHelper.cancelDrag();
        }
        batchMode = false;
        clearChecks();
        applyExitButtonVisibility();
        if (wasBatch) {
            rebindCardViewTouchListeners();
            // 退出批量勾选后重算崩溃诊断场景名（收掉 -批量勾选 子态）
            owner.refreshCrashScene();
        }
    }

    boolean isBatchMode() {
        return batchMode;
    }

    /**
     * 卡片被点击：批量模式下改为切换该卡勾选并吞掉点击（不再走显示卡详的旧路径）。
     *
     * @return true 表示本次点击已被批量模式消费，调用方不应再执行卡片详情展示
     */
    boolean handleTap(DeckInfo.Type type, int position) {
        if (!batchMode) return false;
        toggleCheck(type, position);
        return true;
    }

    /**
     * 给网格里的每张卡挂上批量模式的长按入口与打勾态。卡组每次刷新后都要调用，
     * 否则视图重建会丢掉打勾图标。
     */
    void attachCardView(CardView cardView, DeckInfo.Type type, int index) {
        if (cardView == null) return;
        // 显式置长按可点：CardView 自身只由卡组刷新挂了 click / touch 监听，
        // 不预设该标志时部分 ROM 上不会起长按计时
        cardView.setLongClickable(true);
        // View 内建长按到点时刻固定 500ms（改不了），这里只负责吞掉那一次点击（长按不该再弹卡详）；
        // 长按是否生效一律由下面 beginHold 的计时器按 HOLD_LONG_PRESS_MS 当场结算
        cardView.setOnLongClickListener(v -> true);
        cardView.setBatchChecked(isChecked(type, index));
    }

    /**
     * 批量模式下的触摸监听：按住已勾选（或长按刚勾选）的卡片移动超过阈值即整组拖动；
     * 未勾选的卡片被按住拖动时先补勾上，保证“按住即搬整组”的手势不被打断。
     * 与单卡 {@code CardDragTouchListener} 一样，ACTION_DOWN 返回 false 让 CardView 继续
     * 走自身的 click / long-click 判定，只有真正进入拖动后才接管事件流。
     */
    View.OnTouchListener createBatchTouchListener(DeckInfo.Type type, int index, CardView cardView) {
        return new BatchTouchListener(type, index, cardView);
    }

    /**
     * 给单卡/整组拖拽监听套上长按计时：按下起算门槛、按住期间移动超 slop 即改判为拖动并作废计时、
     * 到点当场结算长按。同时保留原来的抬手兜底：贴屏边卡片长按常常只出白色选中框、进不了多选模式，
     * 因为落在屏幕左右边缘的 ACTION_DOWN 会被系统边缘手势压到判定结束才送达（中途还补一个
     * CANCEL），自带长按计时跑不完，抬手只结算成一次点击。
     */
    View.OnTouchListener withHoldLongPress(View.OnTouchListener inner, DeckInfo.Type type, int index) {
        return inner == null ? null : new HoldLongPressListener(inner, type, index);
    }

    /** 本次按下的起点与事件时间戳（位移容差判定与长按门槛基准；0 = 本监听没亲眼收到过 DOWN） */
    private float holdDownX, holdDownY;
    private long holdDownEventTime;
    /** 本次手势是否已移动超 slop：超了就是拖动意图，长按计时当场作废 */
    private boolean holdMoved;
    /** 本次手势的长按是否已结算：计时器到点与抬手兜底只生效一次 */
    private boolean holdSettled;
    /** 本次按下落在哪张卡上（计时到点按它结算） */
    private DeckInfo.Type holdType;
    private int holdIndex;

    /** 按住满门槛且未移动、未起拖 → 当场结算长按（与卡组管理页同口径：不是抬手才触发） */
    private final Runnable enterBatchHold = new Runnable() {
        @Override
        public void run() {
            if (holdMoved || holdSettled || holdDownEventTime <= 0) return;
            // 单卡或整组拖动已经起手：本次手势语义是「拖卡」，不是「按住不动」
            if (owner.dragHelper != null && owner.dragHelper.isDragging()) return;
            if (batchDragHelper != null && batchDragHelper.isDragging()) return;
            holdSettled = true;
            onLongPress(holdType, holdIndex);
        }
    };

    /**
     * 按下开始计长按。门槛按「已经按住多久」折算：被系统边缘手势压住的 DOWN，送达时刻晚于
     * 事件时间戳，被压住的那段要算进按住时长，否则玩家还要多等一整个门槛
     */
    private void beginHold(DeckInfo.Type type, int index, MotionEvent event) {
        holdType = type;
        holdIndex = index;
        holdDownX = event.getX();
        holdDownY = event.getY();
        holdDownEventTime = event.getEventTime();
        holdMoved = false;
        holdSettled = false;
        enteredBatchByCurrentGesture = false;
        owner.mainHandler.removeCallbacks(enterBatchHold);
        long remaining = HOLD_LONG_PRESS_MS - (SystemClock.uptimeMillis() - holdDownEventTime);
        owner.mainHandler.postDelayed(enterBatchHold, Math.max(0L, remaining));
    }

    /** 按住期间移动超 slop：本次手势改判为拖动，长按计时作废（「兼顾按住拖动」的关键） */
    private void updateHoldMove(MotionEvent event) {
        if (holdMoved || holdDownEventTime <= 0) return;
        if (Math.abs(event.getX() - holdDownX) <= owner.touchSlop
                && Math.abs(event.getY() - holdDownY) <= owner.touchSlop) return;
        holdMoved = true;
        owner.mainHandler.removeCallbacks(enterBatchHold);
    }

    /** 抬手/取消/换监听：待发的长按计时不再补发 */
    private void endHold() {
        holdDownEventTime = 0L;
        owner.mainHandler.removeCallbacks(enterBatchHold);
    }

    private final class HoldLongPressListener implements View.OnTouchListener {
        private final View.OnTouchListener inner;
        private final DeckInfo.Type type;
        private final int index;

        HoldLongPressListener(View.OnTouchListener inner, DeckInfo.Type type, int index) {
            this.inner = inner;
            this.type = type;
            this.index = index;
        }

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    beginHold(type, index, event);
                    return inner.onTouch(v, event);
                case MotionEvent.ACTION_MOVE:
                    updateHoldMove(event);
                    return inner.onTouch(v, event);
                case MotionEvent.ACTION_UP: {
                    // 起点与位移按 DOWN 时的值算，故先取再交给内层（内层起拖会改自己的状态）
                    boolean still = holdDownEventTime > 0
                            && Math.abs(event.getX() - holdDownX) <= owner.touchSlop
                            && Math.abs(event.getY() - holdDownY) <= owner.touchSlop;
                    // 事件时间戳与实际送达时刻取大：被系统压住再补发的一段只体现在送达时刻上
                    long held = Math.max(event.getEventTime(), SystemClock.uptimeMillis())
                            - holdDownEventTime;
                    boolean dragging = owner.dragHelper != null && owner.dragHelper.isDragging();
                    // 内层先走：真正拖起卡（含拖拽中抬手落位）时不改写本次手势的语义
                    boolean handled = inner.onTouch(v, event);
                    boolean settled = holdSettled;
                    endHold();
                    // 计时器已当场结算过就不再补发；这里只兜「按住满门槛、来回移动后又回到
                    // 原位抬手」这一类自带长按跑不完的场景
                    if (handled || dragging || settled || !still
                            || held < HOLD_LONG_PRESS_MS) return handled;
                    return onLongPress(type, index);
                }
                case MotionEvent.ACTION_CANCEL:
                    endHold();
                    return inner.onTouch(v, event);
                default:
                    return inner.onTouch(v, event);
            }
        }
    }

    private final class BatchTouchListener implements View.OnTouchListener {
        private final DeckInfo.Type type;
        private final int index;
        private final CardView cardView;
        private float downX, downY;
        /**
         * 本监听器是否亲眼收到过 ACTION_DOWN。进入批量模式时会在手指还按着的这次手势
         * 中途被换上，此时 downX/downY 还是初始 0，不区分就会把第一个 MOVE 当成“已移动超阈值”
         * 而凭空起拖（且锚点抓取坐标错乱）。
         */
        private boolean sawDown;

        BatchTouchListener(DeckInfo.Type type, int index, CardView cardView) {
            this.type = type;
            this.index = index;
            this.cardView = cardView;
        }

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            if (batchDragHelper == null) return false;
            //拖动进行中：后续触摸事件全部转交整组拖动助手
            if (batchDragHelper.isDragging()) {
                return batchDragHelper.onTouchEvent(event);
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    sawDown = true;
                    //与单卡拖拽同源：按下先清扫可能残留的整组拖动虚影（抬手丢失时它点不动也删不掉）
                    DragLayers.sweep();
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (!canEdit() || cardView.getCard() == null) return false;
                    if (!sawDown) {
                        //以当前点为起点补算，本次不判拖动；同时取消 View 仍挂着的长按计时，
                        //否则拖动中途到点会回灌一次 onLongPress 把已拖的卡组又切回批量勾选
                        v.cancelLongPress();
                        downX = event.getX();
                        downY = event.getY();
                        sawDown = true;
                        return false;
                    }
                    if (Math.abs(event.getX() - downX) <= owner.touchSlop
                            && Math.abs(event.getY() - downY) <= owner.touchSlop) {
                        return false;
                    }
                    //长按刚当场把这次手势判成多选、手指随即真的移动：本次手势是要「拖这张卡」，
                    //当场退出多选并接回单卡拖拽，不让拖动半途变成整组搬运
                    if (enteredBatchByCurrentGesture) {
                        v.cancelLongPress();
                        return switchToSingleDrag(cardView, type, index, event);
                    }
                    //接管本事件后 View.onTouchEvent 不再跑，需自己取消长按，保证“按住=拖动”
                    v.cancelLongPress();
                    //按住未勾选的卡也先把它勾上，整组包含它
                    if (!isChecked(type, index)) setChecked(type, index, true);
                    List<BatchCardDragHelper.BatchItem> items = buildDragItems();
                    int anchor = indexOfItem(items, type, index);
                    if (items.isEmpty() || anchor < 0) return false;
                    if (v.getParent() != null) {
                        //禁止父级拦截后续事件，保证拖动期间持续收到 MOVE/UP
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    boolean started = batchDragHelper.startDrag(items, anchor, event);
                    if (!started) sawDown = false;
                    return started;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    sawDown = false;
                    return false;
                default:
                    return false;
            }
        }
    }

    /**
     * 长按入口：未在批量模式时进入并勾选该卡（同时点亮侧边的退出多选键，不再弹操作提示）；
     * 已在批量模式时只补勾该卡，已勾选的卡长按不取消
     * （否则“按住准备整组拖动”会被 500ms 长按误判成取消勾选）。
     *
     * @return 是否已消费本次长按
     */
    private boolean onLongPress(DeckInfo.Type type, int index) {
        if (!canEdit()) return false;
        // 单卡拖拽已经在跟着手指：本次手势的语义是「拖卡」，不是「按住不动」，一律不进多选；
        // 不在此取消在飞拖拽（那正好就是“拖到一半变成多选”），阴影仍归 CardDragHelper 直到抬手
        if (owner.dragHelper != null && owner.dragHelper.isDragging()) return false;
        if (!batchMode) {
            batchMode = true;
            //长按当场进模式：记下「本次手势刚进模式」，手指随即起拖时据此退回单卡拖拽
            enteredBatchByCurrentGesture = true;
            clearChecks();
            // 模式切换后卡片触摸语义也要立刻切换（不重建视图，否则手指还按着的
            // 这次手势会被取消，无法“长按后直接拖动”）
            rebindCardViewTouchListeners();
            // 不再弹操作提示 toast（会盖住卡片），改由侧边按钮列上只在本模式点亮的退出键提示
            applyExitButtonVisibility();
            // 本模式是删卡/整组搬运类崩溃的发生现场，场景名带上子态便于定位
            owner.refreshCrashScene();
        }
        if (!isChecked(type, index)) setChecked(type, index, true);
        return true;
    }

    /**
     * 不重建卡片视图，只按当前模式重新施加每张卡的触摸监听：
     * 批量模式 → 整组拖动；否则 → 原来的单卡拖拽。卡组重建（notifyDeckChanged）时由
     * {@code refreshCardGroupView} 自行分流，这里只处理“模式当场切换”的场景。
     * 整组拖动进行中不换监听，否则会把正在跟随手指的浮层与事件流一同拆掉。
     */
    private void rebindCardViewTouchListeners() {
        if (batchDragHelper != null && batchDragHelper.isDragging()) return;
        DeckCardAdapter adapter = batchMode ? null : owner.cardSearcherManager.getSearchAdapter();
        for (DeckInfo.Type zone : ZONE_ORDER) {
            CardGroupView group = groupView(zone);
            if (group == null) continue;
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                CardView cardView = group.getCardViewAt(i);
                if (cardView == null) continue;
                if (batchMode) {
                    // 批量模式同样套长按计时：模式内长按的「补勾该卡」与模式外走同一门槛
                    cardView.setOnTouchListener(withHoldLongPress(
                            createBatchTouchListener(zone, i, cardView), zone, i));
                } else if (adapter != null) {
                    cardView.setOnTouchListener(withHoldLongPress(adapter.createDragTouchListener(
                            zone, i, cardView.getCard(), owner.touchSlop,
                            owner.isReadonly || owner.isPackMode), zone, i));
                }
                cardView.setBatchChecked(isChecked(zone, i));
            }
        }
    }

    /**
     * 本次手势刚被长按判成多选、手指随即真的移动：按「拖这张卡」处理——退出刚进入的批量模式
     * （进入分支先清空勾选再勾这一张，故退出不丢任何勾选），触摸监听按单卡语义重挂，
     * 并就地起单卡拖拽。与卡组管理页 DeckBatchEditController#rollbackGestureBatchMode 同一口径。
     */
    private boolean switchToSingleDrag(CardView cardView, DeckInfo.Type type, int index, MotionEvent event) {
        Card card = cardView.getCard();
        if (card == null || owner.dragHelper == null) return false;
        reset();
        if (cardView.getParent() != null) {
            //与单卡拖拽同口径：拖动期间禁止父级拦截后续事件，保证持续收到 MOVE/UP
            cardView.getParent().requestDisallowInterceptTouchEvent(true);
        }
        owner.dragHelper.startDrag(cardView, type, index, card, event);
        return owner.dragHelper.isDragging();
    }

    private boolean canEdit() {
        return !owner.isReadonly && !owner.isPackMode;
    }

    /** 勾选位上当前的卡与勾选当时记录的卡是否同一实例（实例失配即视为未勾选） */
    private boolean isChecked(DeckInfo.Type type, int index) {
        TreeMap<Integer, Card> map = checked.get(type);
        if (map == null || !map.containsKey(index)) return false;
        return map.get(index) == cardAt(type, index);
    }

    private Card cardAt(DeckInfo.Type type, int index) {
        List<Card> list = cardList(type);
        return index >= 0 && index < list.size() ? list.get(index) : null;
    }

    private void toggleCheck(DeckInfo.Type type, int index) {
        setChecked(type, index, !isChecked(type, index));
    }

    private void setChecked(DeckInfo.Type type, int index, boolean value) {
        TreeMap<Integer, Card> map = checked.get(type);
        if (map == null) return;
        if (value) {
            Card card = cardAt(type, index);
            // 越界或空位不记录，避免把“不存在的位置”当成已勾选
            if (card == null) return;
            map.put(index, card);
            removeFromCheckOrder(type, index);
            checkOrder.add(new Entry(type, index, card));
        } else {
            map.remove(index);
            removeFromCheckOrder(type, index);
            // 用户规格：取消掉最后一张勾即直接退出批量模式，不必再点退出键或按返回键
            if (batchMode && hasNoCheck()) {
                reset();
                return;
            }
        }
        CardGroupView view = groupView(type);
        if (view != null) view.applyBatchChecked(validIndexes(type));
        owner.refreshOpeningHandButton();
    }

    private void removeFromCheckOrder(DeckInfo.Type type, int index) {
        for (int i = checkOrder.size() - 1; i >= 0; i--) {
            Entry e = checkOrder.get(i);
            if (e.zone == type && e.index == index) checkOrder.remove(i);
        }
    }

    /** 按勾选先后顺序返回当前仍有效的主卡组被勾卡（实例校验口径与 isChecked 一致） */
    List<Card> getMainCheckedInOrder() {
        List<Card> picked = new ArrayList<>();
        if (!batchMode) return picked;
        for (Entry e : new ArrayList<>(checkOrder)) {
            if (e.zone != DeckInfo.Type.Main) continue;
            if (isChecked(DeckInfo.Type.Main, e.index)
                    && cardAt(DeckInfo.Type.Main, e.index) == e.card) {
                picked.add(e.card);
            }
        }
        return picked;
    }

    /** 三个卡区是否都不再有任何有效勾选（区上残留的下标已换卡也视为无勾选） */
    private boolean hasNoCheck() {
        for (DeckInfo.Type zone : ZONE_ORDER) {
            if (!validIndexes(zone).isEmpty()) return false;
        }
        return true;
    }

    /** 退出多选键的显隐：非批量模式走 INVISIBLE 而非 GONE（用户规格），
     *  使侧边按钮列在进出多选模式时不因为本键的插入而位移 */
    private void applyExitButtonVisibility() {
        if (owner.btnDeckBatchExit != null)
            owner.btnDeckBatchExit.setVisibility(batchMode ? View.VISIBLE : View.INVISIBLE);
    }

    /** 当前卡区里仍然有效的勾选下标（位上卡片实例与记录一致的那些） */
    private TreeSet<Integer> validIndexes(DeckInfo.Type type) {
        TreeSet<Integer> valid = new TreeSet<>();
        TreeMap<Integer, Card> map = checked.get(type);
        if (map == null) return valid;
        for (Map.Entry<Integer, Card> entry : map.entrySet()) {
            if (entry.getValue() != null && entry.getValue() == cardAt(type, entry.getKey())) {
                valid.add(entry.getKey());
            }
        }
        return valid;
    }

    private void clearChecks() {
        for (TreeMap<Integer, Card> map : checked.values()) map.clear();
        checkOrder.clear();
        applyChecks();
        owner.refreshOpeningHandButton();
    }

    /** 按当前勾选集合重刷三个网格的打勾图标（卡组刷新后由 DeckEditorManager 调用） */
    void applyChecks() {
        owner.refreshOpeningHandButton();
        // 视图尚未绑定（initialize 之前的数据刷新）时直接跳过，网格重建后会另行施加
        if (owner.cgvMain == null || owner.cgvExtra == null || owner.cgvSide == null) return;
        if (!canEdit()) {
            owner.cgvMain.clearBatchChecked();
            owner.cgvExtra.clearBatchChecked();
            owner.cgvSide.clearBatchChecked();
            return;
        }
        owner.cgvMain.applyBatchChecked(validIndexes(DeckInfo.Type.Main));
        owner.cgvExtra.applyBatchChecked(validIndexes(DeckInfo.Type.Extra));
        owner.cgvSide.applyBatchChecked(validIndexes(DeckInfo.Type.Side));
    }

    private CardGroupView groupView(DeckInfo.Type type) {
        if (type == DeckInfo.Type.Main) return owner.cgvMain;
        if (type == DeckInfo.Type.Extra) return owner.cgvExtra;
        return owner.cgvSide;
    }

    private CardGroupView groupViewOfTarget(View target) {
        if (target == owner.cgvMain || target == owner.cgvExtra || target == owner.cgvSide) {
            return (CardGroupView) target;
        }
        return null;
    }

    private List<Card> cardList(DeckInfo.Type type) {
        if (type == DeckInfo.Type.Main) return owner.currentDeck.mainCards;
        if (type == DeckInfo.Type.Extra) return owner.currentDeck.extraCards;
        return owner.currentDeck.sideCards;
    }

    /**
     * 当前勾选条目，按 主→额外→副、区内下标升序。顺手剪掉因洗牌 / 排序 / 换卡组而
     * “下标上的卡片实例与勾选记录不再同一”的失效条目，保证拖动与搬运只会作用于原本勾选的卡。
     */
    private List<Entry> snapshotSelection() {
        List<Entry> list = new ArrayList<>();
        for (DeckInfo.Type zone : ZONE_ORDER) {
            TreeMap<Integer, Card> map = checked.get(zone);
            if (map == null || map.isEmpty()) continue;
            List<Integer> stale = null;
            for (Map.Entry<Integer, Card> entry : map.entrySet()) {
                Card current = cardAt(zone, entry.getKey());
                if (entry.getValue() != null && entry.getValue() == current) {
                    list.add(new Entry(zone, entry.getKey(), current));
                } else {
                    if (stale == null) stale = new ArrayList<>();
                    stale.add(entry.getKey());
                }
            }
            if (stale != null) map.keySet().removeAll(stale);
        }
        return list;
    }

    /** 勾选条目转成拖动浮层数据（视图已附加的才有浮层） */
    private List<BatchCardDragHelper.BatchItem> buildDragItems() {
        List<Entry> selection = snapshotSelection();
        List<BatchCardDragHelper.BatchItem> items = new ArrayList<>(selection.size());
        for (Entry entry : selection) {
            CardGroupView group = groupView(entry.zone);
            CardView cardView = group != null ? group.getCardViewAt(entry.index) : null;
            items.add(new BatchCardDragHelper.BatchItem(cardView, entry.zone, entry.index, entry.card));
        }
        return items;
    }

    private int indexOfItem(List<BatchCardDragHelper.BatchItem> items, DeckInfo.Type zone, int index) {
        for (int i = 0; i < items.size(); i++) {
            BatchCardDragHelper.BatchItem item = items.get(i);
            if (item.zone == zone && item.index == index) return i;
        }
        return -1;
    }

    @Override
    public void onBatchDrop(View target, float rawX, float rawY) {
        if (!batchMode || !canEdit()) return;
        // 搜索结果列表区：与单卡“拖到卡组区外删除”同一语义，整组一律删除
        if (deleteTargetView != null && target == deleteTargetView) {
            deleteSelection();
            return;
        }
        CardGroupView group = groupViewOfTarget(target);
        if (group == null) {
            // 用户规格：多选模式下把按住的卡拖到卡组区（三个网格的外接范围）之外松手，
            // 和该卡一起被勾选的卡一并从卡组删除；网格之间的统计行夹缝仍属卡组区，
            // 不删（边界与单卡「拖离卡组区即删」同一口径，见 DeckDropHandler#insideDeckArea）
            if (target == null && !owner.dropHandler.insideDeckArea(rawX, rawY)) {
                deleteSelection();
            }
            return;
        }
        DeckInfo.Type targetType = target == owner.cgvMain ? DeckInfo.Type.Main
                : target == owner.cgvExtra ? DeckInfo.Type.Extra : DeckInfo.Type.Side;
        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        int dropIndex = group.getIndexByPosition(rawX - loc[0], rawY - loc[1]);
        moveSelectionTo(targetType, dropIndex);
    }

    /**
     * 批量删除：把当前勾选的卡从各自卡区摘掉，删完立即退出批量模式。
     * 与单卡拖到搜索区同口径受换副卡组限制（isSiding 期间不得减员），且同样不弹二次确认：
     * 删除已计入卡组历史，侧边的撤销键可直接回退。
     */
    private void deleteSelection() {
        // 副卡组替换期间只允许三区调配，批量删卡会造成不可逆减员
        if (owner.isSiding) return;
        List<Entry> selection = snapshotSelection();
        if (selection.isEmpty()) return;
        removeEntries(selection);
        owner.currentDeck.syncCounts();
        owner.isModified = true;
        owner.notifyDeckChanged();
        // 用户规格：批量删除完立即退出批量勾选模式
        reset();
        // 删除结果提示统一走屏幕顶部：底部会被搜索输入框的输入法挡住（用户规格）
        YGOUtil.show(Gravity.TOP, owner.activity.getString(R.string.batch_delete_done, selection.size()));
    }

    /**
     * 把条目从所属卡区列表中摘除：同一区内按下标降序删除，避免前面的摘除影响后面的下标。
     * 不在此处动 currentDeck 计数与刷新，由调用方统一处理。
     */
    private void removeEntries(List<Entry> entries) {
        Map<DeckInfo.Type, List<Entry>> byZone = new EnumMap<>(DeckInfo.Type.class);
        for (Entry entry : entries) {
            List<Entry> zoneEntries = byZone.get(entry.zone);
            if (zoneEntries == null) {
                zoneEntries = new ArrayList<>();
                byZone.put(entry.zone, zoneEntries);
            }
            zoneEntries.add(entry);
        }
        for (Map.Entry<DeckInfo.Type, List<Entry>> group : byZone.entrySet()) {
            List<Entry> zoneEntries = group.getValue();
            zoneEntries.sort(Comparator.comparingInt((Entry e) -> e.index).reversed());
            List<Card> sourceList = cardList(group.getKey());
            for (Entry entry : zoneEntries) {
                if (entry.index < sourceList.size()) sourceList.remove(entry.index);
            }
        }
    }

    /**
     * 执行整组搬运：先按落点卡区筛掉不允许进入的卡（保持原位），再预演三区张数，
     * 任一区超限则整组作废并 toast 原因；通过后一次性完成“从原区摘除 + 插入落点”。
     */
    private void moveSelectionTo(DeckInfo.Type targetType, int dropIndex) {
        List<Entry> selection = snapshotSelection();
        if (selection.isEmpty()) return;

        List<Entry> movable = new ArrayList<>(selection.size());
        for (Entry entry : selection) {
            if (acceptsInZone(targetType, entry.card)) movable.add(entry);
        }
        if (movable.isEmpty()) {
            // 整组都是与落点卡区互斥的卡：没有任何卡可动，直接提示原因
            YGOUtil.show(Gravity.TOP, owner.activity.getString(
                    targetType == DeckInfo.Type.Main ? R.string.tip_drag_extra_in_main
                            : R.string.tip_drag_normal_in_extra));
            return;
        }

        if (!checkCapacity(targetType, movable)) return;

        // 落点在原列表中的位置要扣掉“同区内已摘除且位于落点之前”的条目，否则插入点整体后移
        int shift = 0;
        for (Entry entry : movable) {
            if (entry.zone == targetType && entry.index < dropIndex) shift++;
        }
        List<Card> targetList = cardList(targetType);
        int insert = Math.max(0, Math.min(dropIndex - shift, targetList.size()));

        // 每个来源区内按下标降序摘除，避免前面的摘除影响后面的下标
        removeEntries(movable);
        // 按 主→额外→副、区内升序（movable 本身已是该序）依次插入落点，保持组内相对顺序
        for (Entry entry : movable) {
            targetList.add(Math.min(insert, targetList.size()), entry.card);
            insert++;
        }
        owner.currentDeck.syncCounts();
        owner.isModified = true;
        owner.notifyDeckChanged();
        // 与批量删除同口径：整组搬运落定后立即退出批量勾选模式（拖动已收完成，此处重绑监听安全，
        // BatchCardDragHelper 在回调本方法前已将 dragging 置 false）
        reset();
    }

    /**
     * 预演整组搬运后三区张数：来源区减去被摘除数、落点区加上插入数（同区时先减后加净为零）。
     * 任一区超出当前上限（卡包展示模式不限制主卡组张数，与 {@code moveToDeck} 口径一致）
     * 即返回 false 并 toast 具体原因，调用方据此整组作废。
     */
    private boolean checkCapacity(DeckInfo.Type targetType, List<Entry> movable) {
        Map<DeckInfo.Type, Integer> movedOut = new EnumMap<>(DeckInfo.Type.class);
        for (Entry entry : movable) {
            Integer prev = movedOut.get(entry.zone);
            movedOut.put(entry.zone, prev == null ? 1 : prev + 1);
        }
        int maxMain = owner.getMaxMainCount();
        int maxExtra = owner.getMaxExtraCount();
        int maxSide = owner.getMaxSideCount();
        int newMain = owner.currentDeck.mainCards.size() - count(movedOut, DeckInfo.Type.Main)
                + (targetType == DeckInfo.Type.Main ? movable.size() : 0);
        int newExtra = owner.currentDeck.extraCards.size() - count(movedOut, DeckInfo.Type.Extra)
                + (targetType == DeckInfo.Type.Extra ? movable.size() : 0);
        int newSide = owner.currentDeck.sideCards.size() - count(movedOut, DeckInfo.Type.Side)
                + (targetType == DeckInfo.Type.Side ? movable.size() : 0);
        if (!owner.isPackMode && newMain > maxMain) {
            YGOUtil.show(Gravity.TOP, owner.activity.getString(R.string.tip_drag_main_full, maxMain));
            return false;
        }
        if (newExtra > maxExtra) {
            YGOUtil.show(Gravity.TOP, owner.activity.getString(R.string.tip_drag_extra_full, maxExtra));
            return false;
        }
        if (newSide > maxSide) {
            YGOUtil.show(Gravity.TOP, owner.activity.getString(R.string.tip_drag_side_full, maxSide));
            return false;
        }
        return true;
    }

    private int count(Map<DeckInfo.Type, Integer> map, DeckInfo.Type type) {
        Integer value = map.get(type);
        return value == null ? 0 : value;
    }

    /**
     * 卡片能否落入目标卡区：主卡组不收额外卡组卡（融合 / 同调 / 超量 / 连接），
     * 额外卡组只收额外卡组卡，副卡组两者皆收——与 {@code DeckDropHandler#moveToDeck} 同口径。
     */
    private boolean acceptsInZone(DeckInfo.Type zone, Card card) {
        boolean extraOnly = Card.isExtraCard(card.Type);
        if (zone == DeckInfo.Type.Main) return !extraOnly;
        if (zone == DeckInfo.Type.Extra) return extraOnly;
        return true;
    }
}
