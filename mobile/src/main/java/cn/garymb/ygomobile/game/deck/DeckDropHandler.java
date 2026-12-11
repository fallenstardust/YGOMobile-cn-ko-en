package cn.garymb.ygomobile.game.deck;

import android.view.View;
import android.view.ViewConfiguration;

import java.util.List;

import cn.garymb.ygomobile.bean.DeckInfo;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.widget.CardGroupView;
import ocgcore.data.Card;

/**
 * === 卡组拖放（网格内换位、跨网格移动、搜索结果拖入、拖离卡组区/拖回搜索列表删除）===
 * 自 DeckEditorManager 拆出：落点回调由 DeckEditorManager#onCardDrop 一行转发，
 * 跨网格移动只校验类型与容量（卡片已在卡组中，不改变全局同名卡数与 GeneSys 总分），
 * 校验失败还原原位；从搜索结果拖入走 DeckEditorManager 的 pushMain/pushExtra/pushSide
 * 完整禁限校验。仅在 UI 线程调用。
 */
class DeckDropHandler {

    private final DeckEditorManager owner;

    DeckDropHandler(DeckEditorManager owner) {
        this.owner = owner;
    }

    /** 注册三个卡组网格与搜索结果列表为落点目标，并把拖拽阈值同步给卡池面板 */
    void setup() {
        owner.touchSlop = ViewConfiguration.get(owner.activity).getScaledTouchSlop();
        owner.cardSearcherManager.setDragState(owner.touchSlop, owner.isReadonly || owner.isPackMode);
        owner.dragHelper.addDropTarget(owner.cgvMain);
        owner.dragHelper.addDropTarget(owner.cgvExtra);
        owner.dragHelper.addDropTarget(owner.cgvSide);
        if (owner.rootView != null) {
            View rvSearchResults = owner.rootView.findViewById(R.id.rv_deck_search_results);
            if (rvSearchResults != null) owner.dragHelper.addDropTarget(rvSearchResults);
        }
    }

    /**
     * 应用内自定义拖拽的落点回调：按落点目标完成卡片的移动/新增/删除。
     * 来自卡组网格的卡先移出原位再插入落点（复用类型/数量/禁限校验），校验失败还原原位。
     */
    void onCardDrop(View target, DeckInfo.Type source, int index, Card card, float rawX, float rawY) {
        if (card == null || owner.isReadonly) return;

        if (target == null) {
            // 竖屏搜索结果已改为右缘抽屉（layoutSearchDrawer 非空）：列表不再常驻，删除判定改为
            // 「把卡拖离卡组区即删」（用户规格），即落点未命中任何网格/搜索结果列表、且虚影中心
            // 已离开三个网格的外接范围时删除；落在网格之间的统计行夹缝内不删（仍属卡组区）。
            // 横屏无抽屉，保持原样：落空即归位，不删卡。
            if (owner.layoutSearchDrawer != null && source != null && !insideDeckArea(rawX, rawY)) {
                deleteFromDeck(source, index);
            }
            return;
        }

        View searchRV = owner.cardSearcherManager.getSearchRecyclerView();
        if (target == searchRV) {
            // 竖屏抽屉里搜索列表仍可作删除落点（两种口径并存）；换副卡组期间禁止删卡，
            // 见 deleteFromDeck 内的 isSiding 闸门
            deleteFromDeck(source, index);
            return;
        }

        if (!(target instanceof CardGroupView)) return;
        DeckInfo.Type targetType;
        if (target == owner.cgvMain) targetType = DeckInfo.Type.Main;
        else if (target == owner.cgvExtra) targetType = DeckInfo.Type.Extra;
        else targetType = DeckInfo.Type.Side;

        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        int dropIndex = ((CardGroupView) target).getIndexByPosition(rawX - loc[0], rawY - loc[1]);

        if (source != null) {
            List<Card> sourceList = getDeckList(source);
            if (index < 0 || index >= sourceList.size()) return;
            Card moved = sourceList.remove(index);

            if (source == targetType) {
                int insert = (index < dropIndex) ? dropIndex - 1 : dropIndex;
                insert = Math.max(0, Math.min(insert, sourceList.size()));
                sourceList.add(insert, moved);
                owner.isModified = true;
                owner.notifyDeckChanged();
                return;
            }

            owner.currentDeck.syncCounts();
            if (!moveToDeck(targetType, moved, dropIndex)) {
                sourceList.add(Math.min(index, sourceList.size()), moved);
                owner.notifyDeckChanged();
            }
            return;
        }

        //搜索结果拖入：直接插入目标网格
        pushToDeck(targetType, card, dropIndex);
    }

    /**
     * 从卡组网格删一张卡（拖到搜索结果列表，或竖屏抽屉形态下拖离卡组区）。
     * 副卡组替换（isSiding）期间禁止把卡拖到卡组区之外删除：局间换副卡组只能在主/额外/副
     * 三区之间调配，删卡会造成卡组不可逆减员；常规卡组编辑模式（非 siding）不受此限。
     */
    private void deleteFromDeck(DeckInfo.Type source, int index) {
        if (owner.isSiding || source == null) return;
        List<Card> list = getDeckList(source);
        if (index >= 0 && index < list.size()) {
            list.remove(index);
            owner.isModified = true;
            owner.notifyDeckChanged();
        }
    }

    /**
     * 落点（虚影中心）是否仍在卡组区：取三个可见网格的外接矩形，网格之间夹着的主/额外/副
     * 统计行也包含在内——这些细行不是落点目标，但不应被误判为「离开卡组区」而删卡。
     * 包级可见：多选模式的整组拖动（{@link DeckBatchSelectionManager}）拖到卡组区外松手
     * 也按同一口径判定删卡，两处不得各自维护一套边界。
     */
    boolean insideDeckArea(float rawX, float rawY) {
        int[] loc = new int[2];
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (CardGroupView g : new CardGroupView[]{owner.cgvMain, owner.cgvExtra, owner.cgvSide}) {
            if (g == null || g.getVisibility() != View.VISIBLE) continue;
            g.getLocationOnScreen(loc);
            if (loc[0] < minX) minX = loc[0];
            if (loc[0] + g.getWidth() > maxX) maxX = loc[0] + g.getWidth();
            if (loc[1] < minY) minY = loc[1];
            if (loc[1] + g.getHeight() > maxY) maxY = loc[1] + g.getHeight();
        }
        if (minX == Integer.MAX_VALUE) return false;
        return rawX >= minX && rawX <= maxX && rawY >= minY && rawY <= maxY;
    }

    /**
     * 跨卡组移动：跳过checkLimit禁限/分数校验，仅校验卡片类型兼容性和目标卡组容量。
     * 卡片已在卡组中（非新增），移动不改变全局同名卡总数和GeneSys总分。
     */
    private boolean moveToDeck(DeckInfo.Type type, Card card, int seq) {
        if (card == null) return false;
        if (type == DeckInfo.Type.Main && Card.isExtraCard(card.Type)) return false;
        if (type == DeckInfo.Type.Extra && !Card.isExtraCard(card.Type)) return false;
        if (type == DeckInfo.Type.Main && !owner.isPackMode
                && owner.currentDeck.getMainCount() >= owner.getMaxMainCount()) return false;
        if (type == DeckInfo.Type.Extra
                && owner.currentDeck.getExtraCount() >= owner.getMaxExtraCount()) return false;
        if (type == DeckInfo.Type.Side
                && owner.currentDeck.getSideCount() >= owner.getMaxSideCount()) return false;
        List<Card> list = getDeckList(type);
        int insert = Math.max(0, Math.min(seq, list.size()));
        list.add(insert, card);
        owner.currentDeck.syncCounts();
        owner.isModified = true;
        owner.notifyDeckChanged();
        return true;
    }

    private boolean pushToDeck(DeckInfo.Type type, Card card, int seq) {
        if (type == DeckInfo.Type.Main) return owner.pushMain(card, seq);
        if (type == DeckInfo.Type.Extra) return owner.pushExtra(card, seq);
        return owner.pushSide(card, seq);
    }

    private List<Card> getDeckList(DeckInfo.Type type) {
        if (type == DeckInfo.Type.Main) return owner.currentDeck.mainCards;
        if (type == DeckInfo.Type.Extra) return owner.currentDeck.extraCards;
        return owner.currentDeck.sideCards;
    }
}
