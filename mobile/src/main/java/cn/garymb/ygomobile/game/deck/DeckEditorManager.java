package cn.garymb.ygomobile.game.deck;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.bean.DeckInfo;
import cn.garymb.ygomobile.bean.events.DeckFile;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.CardLoader;
import cn.garymb.ygomobile.loader.DeckLoader;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.render.card.CardDetailPanel;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.ui.cards.deck.CardTypeImage;
import cn.garymb.ygomobile.ui.cards.deck.DeckUtils;
import cn.garymb.ygomobile.ui.cards.deck.ImageTop;
import cn.garymb.ygomobile.ui.cards.deck.MyDeckItem;
import cn.garymb.ygomobile.ui.cards.deck_square.DeckSquareApiUtil;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.LoginToken;
import cn.garymb.ygomobile.ui.dialogs.deck.DeckSelectorDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;
import cn.garymb.ygomobile.ui.plus.VUiKit;
import cn.garymb.ygomobile.ui.widget.CardGroupView;
import cn.garymb.ygomobile.ui.widget.CardView;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.SharedPreferenceUtil;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.YGOProActivity;
import ocgcore.DataManager;
import ocgcore.StringManager;
import ocgcore.data.Card;
import ocgcore.data.LimitList;
import ocgcore.enums.LimitType;


/**
 * 卡组编辑器门面：视图绑定与装配、卡组数据增删改查/排序/侧换、保存与云端同步、
 * 读写与副卡组模式切换留在本类；按 // === 分栏拆出同包协作类（经包级私有直连本类共享状态）：
 * - {@link DeckGridLayoutApplier}：网格卡面尺寸计算与卡包展示模式版面
 * - {@link DeckStatsPanel}：张数 / 分类计数 / GeneSys 起源点数统计刷新
 * - {@link DeckDropHandler}：拖放落点（网格内换位、跳网格移动、搜索拖入、拖回搜索区删除）
 * - {@link DeckBatchSelectionManager}：长按进入的批量勾选模式与整组拖动
 * - {@link DeckEditorHistoryPanel}：侧边按钮列上的撤销/重做（与卡组编辑页共用同一份历史）
 */
public class DeckEditorManager extends DeckEditorManagerMid implements CardDragHelper.DropHandler {

    /** 非卡组区按下后滑过卡组卡片时的详情浏览是否开启（本次手势） */
    private boolean hoverBrowseActive;
    /** 本次按住浏览最近一次展示过详情的卡片视图，仅命中卡片变化时才刷新详情 */
    private CardView hoverLastCardView;

    public DeckEditorManager(Activity activity, ImageLoader imageLoader, CardDetailPanel cardDetailPanel) {
        this.activity = activity;
        this.imageLoader = imageLoader;
        this.cardDetailPanel = cardDetailPanel;
        this.cardLoader = new CardLoader();
        this.currentDeck = new DeckInfo();
        // 获取 SoundManager（对齐 C++ deck_con.cpp 中的音效调用）：须先于 dragHelper 赋值，
        // 供拖拽拾起/放置音效（CARD_PICK/CARD_DROP）使用
        this.soundManager = ((YGOProActivity) activity).getSoundManager();
        this.dragHelper = new CardDragHelper(activity, this, soundManager);
        this.cardSearcherManager = new CardSearcherManager(activity, cardLoader);
        this.gridLayout = new DeckGridLayoutApplier(this);
        this.statsPanel = new DeckStatsPanel(this);
        this.dropHandler = new DeckDropHandler(this);
        this.batchSelection = new DeckBatchSelectionManager(this);
        this.historyPanel = new DeckEditorHistoryPanel(this);
    }
    public void initialize(View rootView) {
        bindAndSetupViews(rootView);
        // 新视图树上的卡片实例已全部重建，批量勾选的旧下标与旧视图引用均失效，一律退出批量模式
        batchSelection.reset();
        loadLastDeck();
        statsPanel.updateCounts();
        isModified = false;
    }
    /**
     * 横竖屏切换专用重绑：旋转后 Activity 不重建、本实例常驻，currentDeck/isPackMode/
     * isModified/searchResults 等内存态均仍在，只需把视图与监听重挂到新视图树并按
     * 现态重新渲染。绝不可走 initialize 的 loadLastDeck 路径：那会用持久化设置里的
     * 旧卡组覆盖内存中已编辑的 currentDeck（丢修改）、并因未持久化 lastdeckpath
     * 而加载到另一个卡组/卡包（丢卡包展示）。
     *
     * @param restoreUserInput 是否把旧视图树上的用户输入（检索面板条件与另存卡组名
     *                         草稿）带到新视图树：旋转传 true；换副卡组是全新会话，
     *                         传 false（不要把上一次编辑的检索条件/草稿带进去）
     */
    public void rebindAfterRotation(View rootView, boolean restoreUserInput) {
        // 旋转前旧视图树仍挂在字段引用上：先把用户输入快照下来，bindAndSetupViews 会换上新控件
        CardSearcherManager.FilterPanelState filterState =
                restoreUserInput ? cardSearcherManager.captureFilterPanelState() : null;
        String deckNameDraft = restoreUserInput && etDeckName != null
                ? etDeckName.getText().toString() : null;
        // 旋转后卡片视图已全部重建，批量勾选的旧下标与旧视图引用失效：先退出批量模式，
        // 再绑新视图树，避免 bindAndSetupViews 期间的刷新把旧勾选施加到新网格上
        batchSelection.reset();
        bindAndSetupViews(rootView);
        // 当前卡组名/分类/按钮文本随实例保留，仅需刷到新视图树的控件上
        updateDeckManagerButtonText();
        if (isPackMode) {
            // 新视图树额外/副卡组区默认 VISIBLE，卡包模式需按现态重新压回 GONE 并铺满主网格
            // （applyPackMode 的 isPackMode==packMode 守卫会跳过，走无守卫重应用变体）
            gridLayout.reapplyPackModeForNewTree();
        }
        // 把内存中的卡组（含未保存的增删/拖拽改序）重新渲染到新网格
        notifyDeckChanged();
        // 搜索结果列表：setupSearchRecyclerView 新建了空适配器，把旧列表回填
        cardSearcherManager.rebindResultsToNewAdapter();
        // 用户规格：横竖屏切换保持原本输入——检索词/攻守星刻度文本、种族/属性/类型/禁限/排序
        // 等下拉选择、连接标记与效果分类选择，以及另存卡组名输入框的草稿
        cardSearcherManager.restoreFilterPanelState(filterState);
        if (deckNameDraft != null && etDeckName != null) {
            etDeckName.setText(deckNameDraft);
            etDeckName.setSelection(deckNameDraft.length());
        }
        refreshReadonly();
        // 副卡组替换（side）模式：旋转经 setContentView 重 inflate activity_ygo_game（layout_deck_editor
        // 为其 include），卡组信息面板/右侧搜索结果面板在新树里回到 XML 默认 VISIBLE，会把换侧态下
        // 应隐藏的布局漏显；须按现态整体重挂（信息/筛选面板隐藏、侧栏控制行显示、结果面板按方向隐藏、
        // 卡详卡组控制按钮收起），故与 enterSideMode 共用 applySidingScreenState。
        if (isSiding) {
            applySidingScreenState();
        }
        statsPanel.updateCounts();
        // 注意：不重置 isModified、不重载卡组，保持编辑态与当前卡组/卡包不变
    }
    /** initialize / rebindAfterRotation 共用的视图绑定与装配（不含数据加载与状态重置） */
    protected void bindAndSetupViews(View rootView) {
        this.rootView = rootView;
        bindViews(rootView);
        setupLabels();
        setupRecyclerViews();
        dropHandler.setup();
        batchSelection.setup();
        historyPanel.setup();
        setupButtons();
        cardSearcherManager.bindViews(rootView);
        cardSearcherManager.setupLabels();
        // 传递 soundManager 给 CardSearcherManager
        if (soundManager != null) {
            cardSearcherManager.setSoundManager(soundManager);
        }
        cardSearcherManager.setupSearchRecyclerView(imageLoader, dragHelper, this);
        cardSearcherManager.setupSpinners();
        cardSearcherManager.setupButtons();
        // 竖屏搜索结果抽屉：结果面板定宽、底部按钮行开关接线、默认收起（横屏无此容器，
        // setupSearchDrawer 与回调均为空转）；发起搜索时自动滑出结果抽屉，
        // 从结果列表起拖时自动收起让卡组区露出作为落点（用户规格）
        setupSearchDrawer();
        cardSearcherManager.setOnSearchStartedListener(this::openSearchDrawerOnSearch);
        dragHelper.setOnSearchDragStarted(this::closeSearchDrawerForDrag);
        // 卡组编辑态：卡详描述里高亮词点击直接填入卡组检索词并搜索（结果呈现在 rv_deck_search_results），
        // 不再另弹 KeywordCardListDialog；退出卡组编辑（DeckEditorViewHost.hide）时置空恢复决斗态弹窗行为
        if (cardDetailPanel != null) {
            cardDetailPanel.setDeckKeywordNavigator(cardSearcherManager::searchByKeyword);
            // 卡组编辑态：点击卡详关联卡片按钮把关联卡列表直接填到卡组搜索结果列表，不另弹关键词列表弹窗
            cardDetailPanel.setDeckCardListHandler(cardSearcherManager::showRelatedCards);
            // 卡组编辑态（用户新规格）：检索词不为空时，卡详的卡名与描述里完全匹配该词的子段
            // 铺半透明灰底（与 CardSearcher 同款）；每次绑定现取，改完词再点下一张卡就是新词
            cardDetailPanel.setKeywordHighlightSource(cardSearcherManager::getKeywordText);
            // 卡详多语言 tab（用户规格）：仅编辑卡组时显示；换副卡组中不显示
            // （换侧初始化时 isSiding 可能尚未置位，随后的 applySidingScreenState 会再压回隐藏）
            cardDetailPanel.setCardLangTabsEnabled(!isSiding);
        }
        setupDeckSelectorDialog();
    }
    // === 拖放：网格内换位、跳网格移动、搜索结果拖入、拖回搜索区删除
    //   （实现已拆至 DeckDropHandler，本类仅作为 CardDragHelper.DropHandler 接收回调并转发）===

    @Override
    public void onCardDrop(View target, DeckInfo.Type source, int index, Card card, float rawX, float rawY) {
        dropHandler.onCardDrop(target, source, index, card, rawX, rawY);
    }

    // === 批量勾选模式：对外入口（返回键退出、模式查询）===

    /** 当前是否处于长按进入的批量勾选模式 */
    public boolean isBatchSelectionMode() {
        return batchSelection != null && batchSelection.isBatchMode();
    }

    /**
     * 返回键专用的批量模式退出入口：处于批量模式时清空勾选、恢复单卡拖拽语义并返回 true
     * （表示本次返回键已被消费，不应继续退出编辑器/应用）；否则返回 false 交给上层继续派发。
     */
    public boolean exitBatchSelectionMode() {
        if (batchSelection == null || !batchSelection.isBatchMode()) return false;
        batchSelection.reset();
        return true;
    }

    /**
     * 退出卡组编辑时摘除对共享历史 {@link DeckHistory} 与收藏变化事件的监听（单例常驻，
     * 不摘会随 Activity 重建累积指向旧视图树的回调）；下次进入编辑器经 setup 重新挂上。
     */
    public void releaseHistoryListener() {
        if (historyPanel != null) historyPanel.release();
        if (cardSearcherManager != null) cardSearcherManager.release();
    }

    /**
     * 卡组编辑态全局触摸观察（由 YGOProActivity 派发点非消费式转发）：
     * 手指从非卡片位置按下（卡组区外或卡组区内的空白处）后划过卡片时，
     * 命中路径上的卡片逐个切换选中态（白色外框）并刷新卡片详情。
     * 起点落在卡片上（点卡/拖卡/长按多选手势）时不开启；移到空白处保持上一张卡详情。
     */
    public void onEditorTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                hoverLastCardView = null;
                hoverBrowseActive = findDeckCardViewAt(event.getRawX(), event.getRawY()) == null;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!hoverBrowseActive) return;
                // 拖拽进行中不改卡片详情（网格内拖卡/搜索列表拖入均走各自拖拽逻辑）
                if (dragHelper != null && dragHelper.isDragging()) return;
                CardView hit = findDeckCardViewAt(event.getRawX(), event.getRawY());
                if (hit != null && hit != hoverLastCardView) {
                    Card card = hit.getCard();
                    if (card != null) {
                        hoverLastCardView = hit;
                        selectDeckCard(hit);
                        showCardInfo(card);
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                hoverBrowseActive = false;
                hoverLastCardView = null;
                break;
            default:
                break;
        }
    }

    /** 按住浏览命中卡片：与点击选卡同一套选中态（清掉三个卡区选中，命中卡显示白色外框） */
    private void selectDeckCard(CardView hit) {
        if (cgvMain != null) cgvMain.clearSelection();
        if (cgvExtra != null) cgvExtra.clearSelection();
        if (cgvSide != null) cgvSide.clearSelection();
        hit.setSelected(true);
    }

    /** 按屏幕坐标命中卡组三区内的卡片视图，未命中返回 null */
    private CardView findDeckCardViewAt(float rawX, float rawY) {
        if (layoutSearchDrawer != null && searchDrawerOpen
                && isPointInScreenBounds(layoutDeckRightPanel, rawX, rawY)) {
            return null;
        }
        CardView hit = findCardViewAt(cgvMain, rawX, rawY);
        if (hit != null) return hit;
        hit = findCardViewAt(cgvExtra, rawX, rawY);
        if (hit != null) return hit;
        return findCardViewAt(cgvSide, rawX, rawY);
    }

    private static CardView findCardViewAt(CardGroupView group, float rawX, float rawY) {
        if (group == null || group.getVisibility() != View.VISIBLE || !group.isShown()) return null;
        int[] loc = new int[2];
        group.getLocationOnScreen(loc);
        float x = rawX - loc[0];
        float y = rawY - loc[1];
        if (x < 0 || y < 0 || x >= group.getWidth() || y >= group.getHeight()) return null;
        for (int i = group.getChildCount() - 1; i >= 0; i--) {
            View child = group.getChildAt(i);
            if (!(child instanceof CardView) || child.getVisibility() != View.VISIBLE) continue;
            if (x >= child.getLeft() && x < child.getRight()
                    && y >= child.getTop() && y < child.getBottom()) {
                CardView cardView = (CardView) child;
                if (cardView.getCard() != null) return cardView;
            }
        }
        return null;
    }

    private static boolean isPointInScreenBounds(View view, float rawX, float rawY) {
        if (view == null || view.getVisibility() != View.VISIBLE || !view.isShown()
                || view.getWidth() <= 0 || view.getHeight() <= 0) {
            return false;
        }
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX < loc[0] + view.getWidth()
                && rawY >= loc[1] && rawY < loc[1] + view.getHeight();
    }
}
