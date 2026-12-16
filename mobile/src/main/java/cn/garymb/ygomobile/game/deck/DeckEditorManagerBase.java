package cn.garymb.ygomobile.game.deck;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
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
import cn.garymb.ygomobile.YGOProActivity;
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
import cn.garymb.ygomobile.ui.cards.deck.DeckHistory;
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
import ocgcore.DataManager;
import ocgcore.LimitManager;
import ocgcore.StringManager;
import ocgcore.data.Card;
import ocgcore.data.LimitList;
import ocgcore.enums.LimitType;


/**
 * Deck editor facade, base layer of the split inheritance chain
 * (DeckEditorManagerBase <- DeckEditorManagerMid <- DeckEditorManager).
 * Owns all shared state fields and the DeckEditorListener contract, the
 * limit-list refresh and ban-list gate, deck loading / last-deck restore,
 * the push / checkLimit / shuffle / sort / side data rules, clear / delete
 * / save / save-as with cloud sync, readonly state, card-info callbacks,
 * the unified deck-changed refresh and the confirm-dialog helper.
 */
abstract class DeckEditorManagerBase {

    protected static final String TAG = "DeckEditorManager";

    /**
     * 比赛模式局间换副卡组（isSiding）时临时放宽主/额外/副卡组最大上限的张数：
     * 对齐 C++ deck_con.cpp push_main/extra/side 的 "is_siding ? MAX + n : MAX"，
     * n 按需求取 15，使换侧过程中可临时超限存放待调换的卡，完成时由 sideFinish 校验张数还原。
     */
    protected static final int DECK_SIDE_SWAP_EXTRA = 15;

    /**
     * 换副卡组（isSiding）时主/额外/副网格需能容纳显示的最大列数（每行列数上限）：
     * 对齐 C++ drawing.cpp DrawDeckBd 的动态列数算法——主卡组超过 40 张时增列
     * (lx=(mainsize-41)/4+11) 保持 4 行不变，额外/副卡组单行按 dx=436/(size-1) 压缩铺满。
     * CardGroupView 容量 = lines × line_max_count 必须 ≥ 换侧放宽后的上限
     * (DECK_*_MAX + DECK_SIDE_SWAP_EXTRA)，否则第 61 张 / 第 16 张会被 getMaxCardCount
     * 截断而不显示。主卡组 4 行需 19 列(4×19=76≥75)，额外/副卡组单行需 30 列(1×30=30≥30)。
     * 供同包 DeckGridLayoutApplier 在按实测尺寸重设主网格 line limit 时复用。
     */
    static final int SIDE_DISPLAY_MAIN_COLS = (Constants.DECK_MAIN_MAX + DECK_SIDE_SWAP_EXTRA + 3) / 4; // ceil(75/4)=19
    static final int SIDE_DISPLAY_EXTRA_COLS = Constants.DECK_EXTRA_MAX + DECK_SIDE_SWAP_EXTRA; // 30

    public interface DeckEditorListener {
        void onDeckModified();

        void onDeckSaved();

        void onExitEditor();

        void onCardSelected(Card card);

        void onSearchResultsUpdated(int count);

        void onSideDeckFinished(List<Integer> main, List<Integer> extra, List<Integer> side);
    }

    // 以下共享字段/方法被同包协作类（DeckGridLayoutApplier / DeckStatsPanel / DeckDropHandler）
    // 经包级私有直连访问
    Activity activity;
    protected ImageLoader imageLoader;
    protected final Handler mainHandler = new Handler(Looper.getMainLooper());
    protected CardLoader cardLoader;
    protected DeckEditorListener listener;
    DeckInfo currentDeck;
    protected final Random random = new Random();
    boolean isModified = false;
    boolean isReadonly = false;
    boolean isPackMode = false;
    protected boolean isSiding = false;
    protected int preMainCount = 0, preExtraCount = 0, preSideCount = 0;
    /** 换侧起点（enterSideMode 时的当前对局卡组三区卡码）：“重置”键恢复到这份内容，
     *  而不是从磁盘 ydk 重读——第 2/3 局之间磁盘上那份已不是当前对局使用的卡组 */
    protected final List<Integer> sidingBaseMain = new ArrayList<>();
    protected final List<Integer> sidingBaseExtra = new ArrayList<>();
    protected final List<Integer> sidingBaseSide = new ArrayList<>();
    /** 换侧提交闸门：点“完成”后置真，防双击把同一席位卡组重复提交——solo 下服务端会把
     *  第二份按内容归位到另一席位槽位，两席位卡组张数不同即回 ERRMSG_SIDEERROR（副卡组错误） */
    protected boolean sideSubmitting = false;
    int savedNormalCardWidth = 0;
    int savedNormalCardHeight = 0;
    View rootView;
    protected CardDetailPanel cardDetailPanel;
    TextView tvMainCountNum, tvExtraCountNum, tvSideCountNum;
    View llGenesysScoreboard;
    TextView tvCreditLimit, tvCreditCount, tvCreditRemain;
    TextView tvMainMonsterCount, tvMainSpellCount, tvMainTrapCount;
    TextView tvExtraFusionCount, tvExtraSynchroCount, tvExtraXyzCount, tvExtraLinkCount;
    TextView tvSideMonsterCount, tvSideSpellCount, tvSideTrapCount;
    protected TextView tvLabelDeck, tvLabelType, tvLabelAttribute, tvLabelRace;
    protected TextView tvLabelStar, tvLabelScale, tvLabelLimit, tvLabelAttack, tvLabelDefense, tvLabelKeyword;
    TextView tvLabelMainDeck, tvLabelExtraDeck, tvLabelSideDeck;
    CardGroupView cgvMain, cgvExtra, cgvSide;
    View layoutExtraStats, layoutSideStats;
    protected View layoutDeckInfoPanel, layoutFilterPanel;
    protected View llSideController, layoutDeckRightPanel;
    // 竖屏搜索结果抽屉（layout-port 专用：右缘面板 + 底部按钮行的开关 + 外点遮罩；横屏均为 null，
    // 整套抽屉逻辑不启用）。用户规格：结果数量/展现模式切换/排序 + 结果列表整体做成右缘抽屉，
    // 卡组网格占满全宽
    protected View layoutSearchDrawer;
    /** 抽屉外点击遮罩：展开时铺在卡组区上、抽屉之下，点击立即收起 */
    protected View searchDrawerScrim;
    /** 底部按钮行最右侧的抽屉开关（listicon 图标，无文字） */
    protected View btnSearchDrawerToggle;
    /** 竖屏搜索结果抽屉展开态：收起时面板完全滑出屏外，发起搜索时自动滑出 */
    protected boolean searchDrawerOpen = false;
    protected EditText etDeckName;
    protected Button btnSave, btnSaveAs, btnShuffle, btnSort, btnClear, btnDelete, btnExit;
    protected Button btnDeckManager;
    protected Button btnSideFinish, btnSideShuffle, btnSideSort, btnSideReset;
    // 卡组编辑侧边按钮列：同一份 layout_deck_side_buttons 按方向限定符各自解析——
    // 横屏为纵向一列贴界面左下缘（layout_deck_editor 顶层水平行的首列 include），
    // 竖屏为横向一行贴左下角（layout_deck_editor 根末尾的悬浮 include），
    // 运行时每个方向只有一份副本（早先描述的 activity_ygo_game 内 dock 双副本机制已不存在）。
    // 接线只涉及 设置(btn_deck_settings)/音乐(btn_deck_sound) 两键，撤销/重做另见 historyPanel；
    // 用独立 ID（btn_deck_* 而非决斗场的 btn_settings 等）避免共存视图树下同 ID 错绑
    protected ImageView btnDeckSettings, btnDeckSound;
    // 卡组编辑侧边按钮列的撤销/重做两键（与卡组编辑页同一语义、共用同一份历史）：
    // 横屏排在设置键上方、竖屏排在可见键行末尾，由 DeckEditorHistoryPanel 接线与点亮
    protected ImageButton btnDeckUndo, btnDeckRedo;
    // 侧边按钮列上的“退出多选模式”键（绿勾图标 + 多选短标签）：只在长按进入批量勾选模式时点亮
    // （横屏在 undo/redo 上方、竖屏在 undo 左侧），点击清空全部勾选并退出，
    // 接线与显隐见 DeckBatchSelectionManager
    protected Button btnDeckBatchExit;
    protected ImageTop mImageTop;
    protected CardTypeImage mCardTypeImage;
    protected ImageView ivMainMonsterType, ivMainSpellType, ivMainTrapType;
    protected ImageView ivExtraFusionType, ivExtraSynchroType, ivExtraXyzType, ivExtraLinkType;
    protected ImageView ivSideMonsterType, ivSideSpellType, ivSideTrapType;
    LimitList mLimitList;
    String currentDeckCategoryName = "";
    String currentDeckName = "";
    String currentDeckFilePath = "";
    protected DeckSelectorDialog deckSelectorDialog;
    int touchSlop;
    CardDragHelper dragHelper;
    protected int availLm = 0;
    final StringManager mStringManager = DataManager.get().getStringManager();
    protected SoundManager soundManager;

    CardSearcherManager cardSearcherManager;

    // 自本类拆出的同包协作件（构造仅注入本类引用，无额外初始化顺序依赖）
    protected DeckGridLayoutApplier gridLayout;
    protected DeckStatsPanel statsPanel;
    protected DeckDropHandler dropHandler;
    /** 长按进入的批量勾选模式（点击勾选、按住整组拖动），与单卡拖拽互斥协作 */
    protected DeckBatchSelectionManager batchSelection;
    /** 侧边按钮列上的撤销/重做，与卡组编辑页共用 DeckHistory 单例 */
    protected DeckEditorHistoryPanel historyPanel;

    public CardSearcherManager getCardSearcherManager() {
        return cardSearcherManager;
    }

    public void setListener(DeckEditorListener listener) {
        this.listener = listener;
        this.cardSearcherManager.setListener(new CardSearcherManagerBase.SearchListener() {
            @Override
            public void onSearchResultsUpdated(int count) {
                if (listener != null) listener.onSearchResultsUpdated(count);
            }

            /**
             * 禁限下拉选了 OCG/TCG/简体中文/OCG独有/TCG独有：记下档位并让三个网格就地重画
             * 卡底的赛制独有标识。只走 updateAvail 而不重建网格（notifyDeckChanged 会把卡片视图
             * 全部重做，连拖拽监听与批量勾选都要重贴，为个标识不值得）
             */
            @Override
            public void onAvailDisplayChanged(int availLm) {
                DeckEditorManagerBase.this.availLm = availLm;
                if (cgvMain != null) cgvMain.updateAvail(mImageTop, availLm);
                if (cgvExtra != null) cgvExtra.updateAvail(mImageTop, availLm);
                if (cgvSide != null) cgvSide.updateAvail(mImageTop, availLm);
            }
        });
    }
    public void refreshLimitList() {
        mLimitList = isBanListActive()
                ? (AppsSettings.get().getGenesysMode() == 1
                   ? cardLoader.getGenesysLimitList()
                   : cardLoader.getLimitList())
                : null;
        if (cgvMain != null) cgvMain.updateTopImage(mImageTop, mLimitList);
        if (cgvExtra != null) cgvExtra.updateTopImage(mImageTop, mLimitList);
        if (cgvSide != null) cgvSide.updateTopImage(mImageTop, mLimitList);
        cardSearcherManager.setLimitList(mLimitList);
        statsPanel.updateCounts();
    }

    /**
     * 禁限卡表是否生效：对应模式的开关开启（use_lflist/use_genesys_lflist）
     * 且所选禁卡表名不是N/A。未生效时不做checkLimit校验、不显示禁限角标与GeneSys记分板。
     * 口径收口到 {@link LimitManager#isBanListActive(boolean)}，与卡组管理页同一根据。
     */
    protected boolean isBanListActive() {
        return DataManager.get().getLimitManager().isBanListActive();
    }
    //应用选中的卡组：加载、刷新按钮文本并记录最后分类/卡组（点击item与确认共用）
    protected void applySelectedDeck(String deckPath, String deckName, String categoryName) {
        currentDeckFilePath = deckPath;
        currentDeckCategoryName = categoryName;
        currentDeckName = deckName;
        loadDeckFromPath(deckPath);
        updateDeckManagerButtonText();
        AppsSettings.get().saveSettings("lastcategory", categoryName);
        AppsSettings.get().saveSettings("lastdeck", deckName);
        // 同步持久化路径（此前仅在退出编辑器时保存）：会话中换卡组后若 Activity 被系统
        // 整体重建，loadLastDeck 才能回到同一卡组/卡包，而非停留在旧 lastdeckpath
        AppsSettings.get().saveSettings("lastdeckpath", deckPath);
    }

    protected void updateDeckManagerButtonText() {
        if (btnDeckManager != null) {
            if (currentDeckName != null && !currentDeckName.isEmpty()) {
                String uncatName = activity.getString(R.string.category_Uncategorized);
                if (currentDeckCategoryName != null && !currentDeckCategoryName.isEmpty()
                        && !currentDeckCategoryName.equals(uncatName)) {
                    btnDeckManager.setText(currentDeckCategoryName + "|" + currentDeckName);
                } else {
                    btnDeckManager.setText(currentDeckName);
                }
            } else {
                btnDeckManager.setText(mStringManager.getSystemString(1460, "卡组管理"));
            }
        }
    }

    protected void loadDeckFromPath(String deckPath) {
        // 换卡组后三个区的卡片列表整体替新，批量勾选的下标与旧卡组绑定，必须先退出批量模式
        if (batchSelection != null) batchSelection.reset();
        // 载入期屏蔽快照写入：本方法中途的 notifyDeckChanged / applyPackMode 会把“刚读盘的
        // 旧内容”推成会话游标，末尾就没有更晚的未保存修改可采纳，还会反过来把对端刷回磁盘版本
        if (historyPanel != null) historyPanel.beginDeckLoad(deckPath);
        try {
            // ydk 可能在磁盘上，也可能在卡包 zip/ypk 里（引用路径，无实体文件），
            // 因此统一用 DeckUtil.ydkExists 守门、readDeck(path) 读取
            boolean loaded = false;
            if (DeckUtil.ydkExists(deckPath)) {
                DeckInfo loadedDeck = DeckLoader.readDeck(cardLoader, deckPath);
                if (loadedDeck != null) {
                    currentDeck.update(loadedDeck);
                    currentDeck.source = new File(deckPath);
                    isModified = false;
                    loaded = true;
                }
            }
            //只读与卡包判定统一取 DeckHistory 的目录口径，与“不参与跨编辑器同步”同一根据
            isReadonly = DeckHistory.isReadonlyDeck(deckPath);
            if (loaded) {
                boolean packMode = DeckHistory.isPackDeck(deckPath);
                if (isPackMode != packMode) {
                    gridLayout.applyPackMode(packMode);
                } else {
                    notifyDeckChanged();
                }
            }
            refreshReadonly();
        } finally {
            // 载入收尾必达：读卡或目录解析抛异常时也要解除载入屏蔽，
            // 否则 recordSnapshot 从此永远短路，本侧再也不会写历史也不会广播
            if (historyPanel != null) historyPanel.endDeckLoad();
        }
    }

    // === 对应 deck_con.cpp: push_main ===
    // 副卡组替换（isSiding）期间按 +DECK_SIDE_SWAP_EXTRA 临时放宽上限，其余场景用常规上限。
    // 包级私有：同包协作类 DeckDropHandler 跨网格移动校验亦复用此口径。
    int getMaxMainCount() {
        return isSiding ? Constants.DECK_MAIN_MAX + DECK_SIDE_SWAP_EXTRA : Constants.DECK_MAIN_MAX;
    }

    int getMaxExtraCount() {
        return isSiding ? Constants.DECK_EXTRA_MAX + DECK_SIDE_SWAP_EXTRA : Constants.DECK_EXTRA_MAX;
    }

    int getMaxSideCount() {
        return isSiding ? Constants.DECK_SIDE_MAX + DECK_SIDE_SWAP_EXTRA : Constants.DECK_SIDE_MAX;
    }
    public boolean pushMain(Card card, int seq) {
        if (card == null || Card.isExtraCard(card.Type)) return false;
        if (!isPackMode && currentDeck.getMainCount() >= getMaxMainCount()) return false;
        if (!checkLimit(card)) return false;
        boolean result = (seq >= 0 && seq <= currentDeck.mainCards.size())
                ? currentDeck.addMainCards(seq, card, isPackMode) : currentDeck.addMainCards(card);
        if (result) {
            isModified = true;
            notifyDeckChanged();
        }
        return result;
    }

    public boolean pushExtra(Card card, int seq) {
        if (card == null || !Card.isExtraCard(card.Type)) return false;
        if (currentDeck.getExtraCount() >= getMaxExtraCount()) return false;
        if (!checkLimit(card)) return false;
        boolean result = (seq >= 0 && seq <= currentDeck.extraCards.size())
                ? currentDeck.addExtraCards(seq, card) : currentDeck.addExtraCards(card);
        if (result) {
            isModified = true;
            notifyDeckChanged();
        }
        return result;
    }

    public boolean pushSide(Card card, int seq) {
        if (card == null) return false;
        if (currentDeck.getSideCount() >= getMaxSideCount()) return false;
        if (!checkLimit(card)) return false;
        boolean result = (seq >= 0 && seq <= currentDeck.sideCards.size())
                ? currentDeck.addSideCards(seq, card) : currentDeck.addSideCards(card);
        if (result) {
            isModified = true;
            notifyDeckChanged();
        }
        return result;
    }

    // === 对应 deck_con.cpp: check_limit ===
    public boolean checkLimit(Card card) {
        if (card == null) return false;
        //禁限卡表未启用（关闭或选N/A）：跳过所有禁限数量与GeneSys点数校验
        if (mLimitList == null) return true;
        int gameCode = card.getGameCode();
        int limit = 3;
        if (mLimitList != null) {
            if (mLimitList.check(gameCode, gameCode, LimitType.Forbidden)) limit = 0;
            else if (mLimitList.check(gameCode, gameCode, LimitType.Limit)) limit = 1;
            else if (mLimitList.check(gameCode, gameCode, LimitType.SemiLimit)) limit = 2;
        }
        int count = 0;
        for (Card c : currentDeck.mainCards) if (c.getGameCode() == gameCode) count++;
        for (Card c : currentDeck.extraCards) if (c.getGameCode() == gameCode) count++;
        for (Card c : currentDeck.sideCards) if (c.getGameCode() == gameCode) count++;
        if (count >= limit) return false;
        if (mLimitList != null && mLimitList.getCreditLimits() != null) {
            int totalCredit = 0;
            for (Card c : currentDeck.mainCards) totalCredit += getCardCredit(c);
            for (Card c : currentDeck.extraCards) totalCredit += getCardCredit(c);
            for (Card c : currentDeck.sideCards) totalCredit += getCardCredit(c);
            if (totalCredit + getCardCredit(card) > mLimitList.getCreditLimits()) return false;
        }
        return true;
    }

    //GeneSys模式单卡起源点数：按规则同名卡code（getGameCode）查询，与禁限判断口径一致
    int getCardCredit(Card card) {
        if (card == null || mLimitList == null || mLimitList.getCredits() == null) return 0;
        Integer credit = mLimitList.getCredits().get(card.getGameCode());
        return credit != null ? credit : 0;
    }

    // === 对应 deck_con.cpp: BUTTON_SHUFFLE_DECK ===
    public void shuffleDeck() {
        if (isReadonly) return;
        Collections.shuffle(currentDeck.mainCards, random);
        isModified = true;
        notifyDeckChanged();
    }

    // === 对应 deck_con.cpp: BUTTON_SORT_DECK ===
    public void sortDeck() {
        if (isReadonly) return;
        currentDeck.sortAll();
        isModified = true;
        notifyDeckChanged();
    }
    // === 对应 deck_con.cpp: BUTTON_SIDE_OK ===
    public void sideFinish() {
        if (!isSiding || sideSubmitting) return;
        if (currentDeck.mainCards.size() != preMainCount
                || currentDeck.extraCards.size() != preExtraCount
                || currentDeck.sideCards.size() != preSideCount) {
            // 卡组编辑相关提示统一走屏幕顶部：底部会被搜索输入框的输入法挡住（用户规格）
            YGOUtil.show(Gravity.TOP, mStringManager.getSystemString(1410, "副卡组替换不能改变卡组张数"));
            return;
        }
        List<Integer> main = new ArrayList<>();
        List<Integer> extra = new ArrayList<>();
        List<Integer> side = new ArrayList<>();
        for (Card c : currentDeck.mainCards) main.add(c.Code);
        for (Card c : currentDeck.extraCards) extra.add(c.Code);
        for (Card c : currentDeck.sideCards) side.add(c.Code);
        // 提交闸门：防双击/连点把同一席位卡组重复提交（见字段注释）；下一席位 enterSideMode 复位
        sideSubmitting = true;
        if (listener != null) listener.onSideDeckFinished(main, extra, side);
    }

    // === 对应 deck_con.cpp: BUTTON_SIDE_RELOAD ===
    // 换侧重置见 DeckEditorManagerMid#sideReset（重新读盘回到卡组最初保存的配置，与 C++ 同口径）

    // === 对应 deck_con.cpp: BUTTON_CLEAR_DECK ===
    public void clearDeck() {
        if (isReadonly) return;
        showConfirmDialog(mStringManager.getSystemString(1339, "是否清空正在编辑的卡组？"), () -> {
            if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
            currentDeck.mainCards.clear();
            currentDeck.extraCards.clear();
            currentDeck.sideCards.clear();
            isModified = true;
            notifyDeckChanged();
        });
    }

    // === 对应 deck_con.cpp: BUTTON_DELETE_DECK ===
    public void deleteDeck() {
        if (isReadonly) return;
        if (currentDeckFilePath == null || currentDeckFilePath.isEmpty()) return;
        String deckName = currentDeckName != null && !currentDeckName.isEmpty()
                ? currentDeckName : new File(currentDeckFilePath).getName().replace(".ydk", "");
        String deletedCategory = currentDeckCategoryName;
        showConfirmDialog(deckName + "\n" + DataManager.get().getStringManager().getSystemString(1337, "是否删除这个卡组？"), () -> {
            File deckFile = new File(currentDeckFilePath);
            if (deckFile.exists()) {
                //先同步删除云端卡组（DeckFile必须在 ydk 文件从磁盘删除之前构造，
                //以便读取其中保存的 deckId；未登录时 deleteDecks 内部会直接跳过）
                syncDeckDeleteFromCloud(deckFile);

                deckFile.delete();
                currentDeckFilePath = "";
                currentDeckName = "";
                currentDeck.mainCards.clear();
                currentDeck.extraCards.clear();
                currentDeck.sideCards.clear();
                notifyDeckChanged();
                isModified = false;

                // 自动加载同分类第一个卡组，若分类已空则回退到未分类
                List<DeckFile> allDecks = DeckUtil.getDeckAllList();
                DeckFile targetDeck = null;
                for (DeckFile df : allDecks) {
                    if (df.getTypeName().equals(deletedCategory)) {
                        targetDeck = df;
                        break;
                    }
                }
                if (targetDeck == null) {
                    String uncatName = activity.getString(R.string.category_Uncategorized);
                    for (DeckFile df : allDecks) {
                        if (df.getTypeName().equals(uncatName)) {
                            targetDeck = df;
                            break;
                        }
                    }
                }
                if (targetDeck != null) {
                    applySelectedDeck(targetDeck.getPath(), targetDeck.getName(), targetDeck.getTypeName());
                } else {
                    updateDeckManagerButtonText();
                }

                if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
                YGOUtil.show(Gravity.TOP, DataManager.get().getStringManager().getSystemString(1338, "删除成功"));
            }
        });
    }

    public void saveDeck() {
        // 卡包档案/assets 里的 ydk 没有实体文件可写：写回会在磁盘上造出“xxx.ypk!/pack/xxx.ydk”这类垃圾文件
        if (isReadonly || DeckUtil.isVirtualYdk(currentDeckFilePath)) return;
        if (currentDeckFilePath == null || currentDeckFilePath.isEmpty()) {
            YGOUtil.show(Gravity.TOP, "请先选择或另存卡组");
            return;
        }
        File deckFile = new File(currentDeckFilePath);
        boolean result = DeckUtils.save(currentDeck, deckFile);
        if (result) {
            isModified = false;
            //已落盘内容成为历史原点：undo 回到这里时不再算“已修改”
            if (historyPanel != null) historyPanel.markOrigin();
            if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
            YGOUtil.show(Gravity.TOP, DataManager.get().getStringManager().getSystemString(1335, "保存成功"));
            if (listener != null) listener.onDeckSaved();
            //保存到本地成功后，同步上传到卡组广场云端（萌卡账号已登录时）
            syncDeckUploadToCloud(deckFile, false);
        }
    }

    public void saveDeckAs() {
        if (isReadonly) return;
        if (etDeckName == null) return;
        String name = etDeckName.getText().toString().trim();
        if (name.isEmpty()) {
            YGOUtil.show(Gravity.TOP, "请输入卡组名称");
            return;
        }
        File deckFile = new File(AppsSettings.get().getDeckDir(), name + ".ydk");
        // 目标就是正在编辑的这份 ydk（未分类下沿用原名另存）时，语义上是保存而非新建：
        // 再申请新 deckId 会让原 deckId 的云端记录失去本地对应，下一次同步会把旧内容
        // 当“云端独有”下载回同名文件，盖掉刚另存的结果
        boolean ontoCurrentDeck = currentDeckFilePath != null && !currentDeckFilePath.isEmpty()
                && deckFile.getAbsolutePath().equals(new File(currentDeckFilePath).getAbsolutePath());
        // DeckUtils.save 先删后写：撞上另一份 ydk 会把它静默毁掉，那份 ydk 里的 deckId 随之丢失，
        // 其云端记录变成“云端独有”又在下次同步下载回来，看起来像删不掉、改回去
        if (deckFile.exists() && !ontoCurrentDeck) {
            YGOUtil.show(Gravity.TOP, activity.getString(R.string.file_exist));
            return;
        }
        boolean result = DeckUtils.save(currentDeck, deckFile);
        if (result) {
            currentDeckFilePath = deckFile.getAbsolutePath();
            currentDeckName = name;
            String uncatName = activity.getString(R.string.category_Uncategorized);
            currentDeckCategoryName = uncatName;
            isModified = false;
            //另存为新卡组：会话跟着换户到新路径，并以当前内容定原点
            if (historyPanel != null) {
                historyPanel.markSavedAs(currentDeckFilePath);
            }
            updateDeckManagerButtonText();
            AppsSettings.get().saveSettings("lastcategory", uncatName);
            AppsSettings.get().saveSettings("lastdeck", name);
            if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
            YGOUtil.show(Gravity.TOP, "卡组已保存为：" + name);
            if (listener != null) listener.onDeckSaved();
            //另存为相当于新建卡组：向云端申请新的 deckId 后再上传（萌卡账号已登录时）；
            //原地另存（同名同文件）仍按保存走，沿用 ydk 内已有的 deckId
            syncDeckUploadToCloud(deckFile, !ontoCurrentDeck);
        }
    }
    /**
     * 保存/另存卡组成功后，将卡组同步到卡组广场云端（仅在萌卡账号已登录时执行），
     * 逻辑对齐 DeckManagerFragment 中 action_save / 新建卡组 两处对 DeckSquareApiUtil 的调用。
     *
     * @param ydkFile   刚保存成功的本地卡组文件
     * @param isNewDeck 是否为“另存为”新建的卡组：true 时先向服务器申请新的 deckId 再上传，
     *                  false 时按 ydk 文件中已有的 deckId 覆盖云端同一条记录
     */
    protected void syncDeckUploadToCloud(File ydkFile, boolean isNewDeck) {
        if (SharedPreferenceUtil.getServerToken() == null) {
            return;
        }
        if (!isNewDeck) {
            // 保存已有卡组：以 ydk 内的 deckId 命中云端记录覆盖上传（没有 deckId 时按同名同分类兜底），
            // 未命中时由内部改为申请新 deckId，不再拿空 deckId 去上传
            DeckSquareApiUtil.syncDeckIdentityChangeAsync(ydkFile, ydkFile.getAbsolutePath());
            return;
        }
        LoginToken loginToken = new LoginToken(SharedPreferenceUtil.getServerUserId(),
                SharedPreferenceUtil.getServerToken());
        VUiKit.defer().when(() -> {
            try {
                List<MyDeckItem> deckItemList = new ArrayList<>();
                deckItemList.add(DeckUtil.getMyDeckItem(ydkFile));
                DeckSquareApiUtil.requestIdAndPushNewDecks(deckItemList, loginToken);
            } catch (IOException e) {
                return e;
            }
            return 0;
        }).fail(e -> LogUtil.e(TAG, "Upload deck failed: " + e))
                .done(result -> LogUtil.d(TAG, "Deck uploaded successfully"));
    }

    /**
     * 删除卡组时先删除云端对应记录；必须在 ydk 文件从磁盘删除之前构造 DeckFile，
     * 以便读取其中保存的 deckId。未登录时 DeckSquareApiUtil.deleteDecks 内部会直接跳过。
     */
    protected void syncDeckDeleteFromCloud(File ydkFile) {
        List<DeckFile> deckFileList = new ArrayList<>();
        deckFileList.add(new DeckFile(ydkFile));
        DeckSquareApiUtil.deleteDecks(deckFileList);
    }
    // === 对应 deck_con.cpp: RefreshReadonly ===
    public void refreshReadonly() {
        boolean disabled = isReadonly || isPackMode;
        int textColor = disabled ? Color.GRAY : Color.WHITE;
        if (btnSave != null) btnSave.setEnabled(!disabled);
        if (btnSaveAs != null) btnSaveAs.setEnabled(!disabled);
        setBtnState(btnClear, disabled, textColor);
        setBtnState(btnShuffle, disabled, textColor);
        setBtnState(btnSort, disabled, textColor);
        setBtnState(btnDelete, disabled, textColor);
        // 只读与卡包展示不可回退，同步收起侧边撤销/重做两键
        if (historyPanel != null) historyPanel.refresh();
        // 用户规则：只用当前卡组是卡包展示(人机卡组)时锁死搜索结果列表的拖入，
        // 切到其它分类的卡组时要解开。loadDeckFromPath 里 isPackMode 变化会走
        // applyPackModeLayout()：它会在 pack<->普通 切换时调 setDragState；
        // 但 只读态（人机卡组）切换、以及 pack 态与只读态之间的转换不经过
        // applyPackModeLayout，需要在这里统一同步，否则开关只停在初次初始化那一次。
        if (cardSearcherManager != null) {
            cardSearcherManager.setDragState(touchSlop, disabled);
        }
    }

    protected void setBtnState(Button btn, boolean disabled, int textColor) {
        if (btn != null) {
            btn.setEnabled(!disabled);
            btn.setTextColor(textColor);
        }
    }

    public void showCardInfo(Card card) {
        if (card == null) return;
        if (cardDetailPanel != null) {
            cardDetailPanel.showCard(card);
        }
        if (listener != null) listener.onCardSelected(card);
    }

    public void onSearchCardClicked(Card card) {
        if (card == null || isReadonly) return;
        showCardInfo(card);
    }

    public void onDeckCardClicked(DeckInfo.Type type, int position) {
        // 批量勾选模式：点击只切换勾选，不再清除单选框、也不再显示卡片详情
        if (batchSelection != null && batchSelection.handleTap(type, position)) return;
        if (cgvMain != null) cgvMain.clearSelection();
        if (cgvExtra != null) cgvExtra.clearSelection();
        if (cgvSide != null) cgvSide.clearSelection();
        Card card = null;
        if (type == DeckInfo.Type.Main) {
            card = currentDeck.getMainCard(position);
            if (cgvMain != null) cgvMain.setSelectedIndex(position);
        } else if (type == DeckInfo.Type.Extra) {
            card = currentDeck.getExtraCard(position);
            if (cgvExtra != null) cgvExtra.setSelectedIndex(position);
        } else if (type == DeckInfo.Type.Side) {
            card = currentDeck.getSideCard(position);
            if (cgvSide != null) cgvSide.setSelectedIndex(position);
        }
        if (card != null) showCardInfo(card);
    }
    // === Private helpers ===

    // 卡片增删后统一刷新（包级私有：同包协作类 DeckGridLayoutApplier / DeckDropHandler 亦经此刷新）
    void notifyDeckChanged() {
        statsPanel.updateCounts();
        refreshCardGroupView(cgvMain, currentDeck.mainCards, DeckInfo.Type.Main);
        refreshCardGroupView(cgvExtra, currentDeck.extraCards, DeckInfo.Type.Extra);
        refreshCardGroupView(cgvSide, currentDeck.sideCards, DeckInfo.Type.Side);
        // 网格卡片视图已整体重建，批量勾选的打勾图标需按当前勾选集合重新施加
        if (batchSelection != null) batchSelection.applyChecks();
        // 卡组内容变化即记一次快照（与游标相同会被去重），供两个编辑器共用的 undo/redo 使用
        if (historyPanel != null) historyPanel.recordSnapshot();
        if (listener != null) listener.onDeckModified();
    }

    protected void refreshCardGroupView(CardGroupView groupView, List<Card> cards, DeckInfo.Type type) {
        if (groupView == null) return;
        groupView.removeAllCards();
        for (int i = 0; i < cards.size(); i++) groupView.addCard(cards.get(i));
        groupView.updateTopImage(mImageTop, mLimitList);
        groupView.updateAvail(mImageTop, availLm);
        int count = groupView.getChildCount();
        boolean batchMode = batchSelection != null && batchSelection.isBatchMode();
        for (int i = 0; i < count; i++) {
            CardView cardView = (CardView) groupView.getChildAt(i);
            final int index = i;
            cardView.setOnClickListener(v -> onDeckCardClicked(type, index));
            // 批量模式下拖动语义变为“整组搬运”，由 batchSelection 提供触摸监听；
            // 未进入批量模式时维持原单卡拖拽路径不变
            if (batchMode) {
                // 同样套长按计时：模式内长按走与模式外同一门槛（见 withHoldLongPress）
                cardView.setOnTouchListener(batchSelection.withHoldLongPress(
                        batchSelection.createBatchTouchListener(type, index, cardView), type, index));
            } else {
                DeckCardAdapter adapter = cardSearcherManager.getSearchAdapter();
                if (adapter != null) {
                    // 套长按兜底：贴屏边卡片因系统边缘手势压住 DOWN 而跑不完自带长按计时（见该包装注释）
                    cardView.setOnTouchListener(batchSelection.withHoldLongPress(
                            adapter.createDragTouchListener(type, index, cardView.getCard(),
                                    touchSlop, isReadonly || isPackMode), type, index));
                }
            }
            // 长按入口（进入批量模式）与打勾态随视图重建一并施加
            if (batchSelection != null) batchSelection.attachCardView(cardView, type, index);
        }
    }

    /**
     * 请宿主 Activity 重算崩溃诊断场景名：场景归宿主统一核算（它才知道编辑器/决斗场/菜单
     * 当前哪一层在显示，批量勾选子态则经 {@code DeckEditorManager#isBatchSelectionMode()} 回读），
     * 本类只在批量勾选进出时调用，避免两处各自维护字符串
     */
    void refreshCrashScene() {
        if (activity instanceof YGOProActivity) {
            ((YGOProActivity) activity).updateCrashScene();
        }
    }

    protected void loadLastDeck() {
        // 优先打开共享会话里正在编辑的那份卡组：settings 的 lastdeckpath 只由本编辑器写入，
        // 卡组编辑页切卡组不会更新它，直接沿用它会让两侧停在不同卡组上、看不到对方最后修改
        String sessionPath = historyPanel != null ? historyPanel.sessionDeckPath() : "";
        if (!sessionPath.isEmpty() && DeckUtil.ydkExists(sessionPath)) {
            currentDeckFilePath = sessionPath;
            currentDeckCategoryName = DeckUtil.getDeckTypeName(sessionPath);
            currentDeckName = DeckUtil.ydkDisplayName(sessionPath);
            loadDeckFromPath(sessionPath);
            updateDeckManagerButtonText();
            return;
        }

        AppsSettings settings = AppsSettings.get();
        String lastDeckPath = settings.getLastDeckPath();
        String lastDeckName = settings.getLastDeckName();
        String lastCategory = settings.getLastCategory();

        String savedPath = settings.getSettings("lastdeckpath");
        if (savedPath != null && !savedPath.isEmpty()) {
            if (!DeckUtil.ydkExists(savedPath)) {
                // 旧版本把卡包 ydk 解压到 cacheDeck 再把那条实体路径存为“最后卡组”；
                // 现在不再解压，同一个卡包只能从档案里读，按同名换回引用路径，
                // 升级后打开编辑器仍然落在同一份卡包上
                String cacheDeckDir = settings.getCacheDeckDir();
                if (cacheDeckDir != null && savedPath.startsWith(cacheDeckDir)) {
                    String relocated = DeckUtil.findPackYdkByName(new File(savedPath).getName());
                    if (relocated != null) {
                        savedPath = relocated;
                    }
                }
            }
            if (DeckUtil.ydkExists(savedPath)) {
                currentDeckFilePath = savedPath;
                currentDeckCategoryName = lastCategory != null ? lastCategory : "";
                currentDeckName = lastDeckName != null ? lastDeckName : "";
                loadDeckFromPath(savedPath);
                updateDeckManagerButtonText();
                return;
            }
        }

        if (lastDeckPath != null && !lastDeckPath.isEmpty()) {
            if (DeckUtil.ydkExists(lastDeckPath)) {
                currentDeckFilePath = lastDeckPath;
                currentDeckCategoryName = lastCategory != null ? lastCategory : "";
                currentDeckName = lastDeckName != null ? lastDeckName : "";
                loadDeckFromPath(lastDeckPath);
                updateDeckManagerButtonText();
                return;
            }
        }

        if (lastDeckName != null && !lastDeckName.isEmpty()) {
            File deckFile = new File(AppsSettings.get().getDeckDir(), lastDeckName + ".ydk");
            if (deckFile.exists()) {
                currentDeckFilePath = deckFile.getAbsolutePath();
                currentDeckCategoryName = lastCategory != null ? lastCategory : "";
                currentDeckName = lastDeckName;
                loadDeckFromPath(deckFile.getAbsolutePath());
                updateDeckManagerButtonText();
                return;
            }
        }

        File deckDir = new File(settings.getDeckDir());
        if (deckDir.exists() && deckDir.isDirectory()) {
            File[] files = deckDir.listFiles((dir, name) -> name.endsWith(".ydk"));
            if (files != null && files.length > 0) {
                Arrays.sort(files);
                File first = files[0];
                currentDeckFilePath = first.getAbsolutePath();
                currentDeckCategoryName = "";
                currentDeckName = first.getName().replace(".ydk", "");
                loadDeckFromPath(first.getAbsolutePath());
                updateDeckManagerButtonText();
            }
        }
    }

    protected void saveLastCategoryAndDeck() {
        if (currentDeckCategoryName != null && !currentDeckCategoryName.isEmpty()) {
            AppsSettings.get().saveSettings("lastcategory", currentDeckCategoryName);
        }
        if (currentDeckFilePath != null && !currentDeckFilePath.isEmpty()) {
            AppsSettings.get().saveSettings("lastdeckpath", currentDeckFilePath);
            // 卡包 ydk 现在可能是压缩包引用路径，取名字不能用 File.getName 之外的目录假设
            AppsSettings.get().saveSettings("lastdeck", DeckUtil.ydkDisplayName(currentDeckFilePath));
        }
    }

    protected void showConfirmDialog(String message, Runnable onConfirm) {
        mainHandler.post(() -> {
            new YesOrNoDialog(activity)
                    .setMessage(message)
                    .setType(YesOrNoDialog.TYPE_YES_NO)
                    .setPositiveButtonText(mStringManager.getSystemString(1213, "是"))
                    .setNegativeButtonText(mStringManager.getSystemString(1214, "否"))
                    .setPositiveButton(v -> {
                        onConfirm.run();
                    })
                    .show(rootView);
        });
    }
}
