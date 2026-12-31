package cn.garymb.ygomobile.render.card;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;
import android.text.style.LineBackgroundSpan;
import android.util.Log;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Stack;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.game.deck.CardSearcherManager;
import cn.garymb.ygomobile.game.deck.CardSearcherManagerBase;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.EffectActivatableHints;
import cn.garymb.ygomobile.game.gamefield.EffectActivationLedger;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.ui.cards.CardFavorites;
import cn.garymb.ygomobile.ui.dialogs.duel.KeywordCardListDialog;
import cn.garymb.ygomobile.utils.CardUtils;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.DataManager;
import ocgcore.MultiLangData;
import ocgcore.StringManager;
import ocgcore.data.Card;
import ocgcore.enums.CardType;

/**
 * 卡片详情绑定器（自 CardDetailPanel 拆分，逻辑零改）：
 * 卡图/卡名/字段/属性/等级/描述的视图绑定与显示状态（currentCardCode/coverBitmap）归本类管理，
 * 详情控件由 CardDetailPanel.bindViews() 经 attachViews 注入；面板留显隐协调与按钮域。
 */
class CardInfoBinder {

    private ImageLoader imageLoader;

    private LinearLayout layout;
    private LinearLayout panelRoot;
    private ImageView ivCardImage;
    private TextView tvCardName, tvCardSetname, tvCardAttr, tvCardLevel, tvCardDesc;
    private ScrollView svCardDesc;

    private int currentCardCode = -1;
    private Bitmap coverBitmap;
    /** 对方卡背（cover2.jpg）缓存：点对方未公开信息的卡时贴，对齐 tCover[1] */
    private Bitmap coverBitmapOpp;
    private StringManager mStringManager = DataManager.get().getStringManager();

    /** 卡详多语言 tab：当前显示语言（下标对齐 AppsSettings.languageEnum，默认跟随主数据语言） */
    private int displayLang = MultiLangData.resolveMainLangIndex();
    /** 语言 tab 视图（横竖屏布局同 ID 结构；attachViews 重绑新视图树时重建） */
    private TextView[] langTabs;
    /** 语言 tab 整行容器（layout_card_lang_tabs）与显隐开关：用户规格只在编辑卡组时显示，
     *  决斗中（含更换副卡组）不显示；默认关闭 */
    private View langTabsContainer;
    private boolean langTabsEnabled;
    private static final int[] LANG_TAB_IDS = {
            R.id.btn_card_lang_0, R.id.btn_card_lang_1, R.id.btn_card_lang_2,
            R.id.btn_card_lang_3, R.id.btn_card_lang_4, R.id.btn_card_lang_5};
    /** 卡表卡（非场卡）展示路径：卡名按规则同名卡取（bindCardNameByGameCode），
     *  语言重绑时需按原路径重建卡名 */
    private boolean nameByGameCode;
    /** 多语言数据就绪回调：刷新 tab 可用态（未就绪半透明）；attachViews 注册、onDestroy 摘除 */
    private final MultiLangData.Listener multiLangListener = lang -> refreshLangTabs();

    // 关键词卡片列表弹窗支撑（详情描述「」/""高亮点击后在 layout_game_right 最左侧停靠显示命中列表）：
    // context/anchor 由 attachViews 注入，currentDisplayCard 用于 queryable 判定（唯一命中即自身则不可点）
    private Context context;
    private View anchor;
    private Card currentDisplayCard;
    /** 最近一次经 ClientCard 路径展示的场卡引用（纯卡表展示/面板收起置空）：发动账本变化
     *  的及时刷新沿此引用重算标记（半场权威，无需玩家重新点卡，用户规格1） */
    private ClientCard lastShownClientCard;
    /** 当前展示卡的半场（0=我方 1=对方 -1=半场未知按双方合并展示）：决定账本过滤与绿/红勾 */
    private int displayedSide = -1;
    /** 正在展示的卡详绑定器：引擎派发线程 notifyLedgerChanged 的回调入口（决斗面板为唯一活动实例） */
    private static volatile CardInfoBinder sActiveBinder;
    private KeywordCardListDialog keywordDialog;
    /**
     * 卡组编辑模式下的关键词导航器：非空时点击高亮词不再弹 {@link KeywordCardListDialog}，
     * 而是把关键词交由此处理器（由 {@code DeckEditorManager} 注入为填入卡组搜索框并搜索，
     * 结果显示在卡组编辑搜索结果列表上）。进入卡组编辑时注入、退出时置空恢复决斗态弹窗行为。
     */
    private KeywordNavigator deckKeywordNavigator;

    /**
     * 卡组编辑模式下的关联卡片列表展示器（{@code DeckEditorManager} 进入时注入、退出时置空）：
     * 非空即视为处于卡组编辑态，点击关联卡片按钮不再弹 {@link KeywordCardListDialog}，
     * 而是把关联卡片列表直接呈现到卡组编辑的搜索结果列表上。
     */
    private CardListHandler deckCardListHandler;

    /**
     * 卡组编辑检索词供体（{@code DeckEditorManager} 注入 {@code cardSearcherManager::getKeywordText}，
     * 退出编辑置空）：非空且当前词不为空时，卡名与描述里完全匹配该词的子段同样铺半透明灰底
     *（用户新规格，与 {@code CardDetail}/{@code CardSearcher} 的关键词高亮同口径）。
     * <p>取供体而不是推进一个定值：每次绑定现取，玩家改完检索词再点下一张卡就是新词，
     * 不需要在输入监听里多挂一条刷新链。
     */
    private Supplier<String> keywordSource;
    /** {@link #keywordSource} 是否由关键词卡片列表弹窗临时挂上（面板收口时要摘，
     *  否则关掉弹窗后随便点张场卡仍带着上一个搜索词的高亮） */
    private boolean dialogKeywordOwned;

    /** 收藏按钮（卡名行最左侧 image_fav，selector_favorite 星标）：由 CardDetailPanel 注入，
     *  选中态随当前展示卡刷新，点击添加/取消收藏 */
    private View btnFavorite;
    /** 关联卡片入口（横竖屏布局同 ID btn_related_cards，卡名行最右侧 ic_related 图标 ImageButton）：
     *  由 CardDetailPanel 注入，仅当前卡存在关联卡时显示；类型用 View 兼容不同布局容器 */
    private View btnRelatedCards;
    /** 当前卡描述里解析出的「」/""关键词，供 relatedCards 匹配（对齐 CardDetail.spanStringList） */
    private final List<String> spanStringList = new ArrayList<>();
    /** 当前卡已计算的关联卡列表：随卡详绑定刷新，点击按钮时直接复用避免再次全表扫描 */
    private List<Card> lastRelatedCards = Collections.emptyList();
    /** 已成功落地关联卡结果的卡码（-1=未就绪/已重置）：结果回主线程落地时才写入，
     *  在途任务被新刷新抢占时不误判为已就绪 */
    private int relatedLoadedCode = -1;

    /** 卡详绑定代际：每次绑定/重置自增，后台任务完成时代际已变即丢弃结果——
     *  连续快速点卡时旧任务不再把过期的高亮/关联卡状态覆盖到新卡上 */
    private volatile int bindGen = 0;

    // 异步线程池用于关联卡片和高亮词存在性检查；2 线程：换卡/切语言的新过滤任务不被旧任务阻塞
    // （过期任务的结果按 bindGen 代际丢弃）
    private final ExecutorService executorService = Executors.newFixedThreadPool(2);
    /** 已随 Activity 销毁释放（见 {@link #onDestroy()}）：此后迟到的 Handler 回调（防抖计时）与
     *  静态登记簿通知一律不再提交后台任务、也不再碰视图——池已 shutdown，再 execute 会抛
     *  RejectedExecutionException 直接崩主线程（用户反馈的 FATAL） */
    private volatile boolean released;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** 关键词点击导航回调（卡组编辑模式复用卡详高亮，点击直接作用到卡组搜索列表） */
    public interface KeywordNavigator {
        void onKeywordClick(String keyword);
    }

    /** 关联卡片列表展示回调（卡组编辑模式复用卡组搜索结果列表展示关联卡，不弹关键词列表弹窗） */
    public interface CardListHandler {
        void onShowCardList(List<Card> cards);
    }

    /** 由 CardDetailPanel 转发 DeckEditorManager 的注入：非空即视为处于卡组编辑模式 */
    public void setDeckKeywordNavigator(KeywordNavigator navigator) {
        this.deckKeywordNavigator = navigator;
    }

    /** 由 CardDetailPanel 转发 DeckEditorManager 的注入：非空即卡组编辑态，关联卡直接进搜索结果列表 */
    public void setDeckCardListHandler(CardListHandler handler) {
        this.deckCardListHandler = handler;
    }

    /** 由 CardDetailPanel 转发卡组编辑器的检索词供体（退出卡组编辑时置空，决斗态不带高亮） */
    public void setKeywordHighlightSource(Supplier<String> source) {
        this.keywordSource = source;
    }

    /** 由 CardDetailPanel.bindViews 注入收藏按钮引用（用于随当前展示卡刷新显隐与选中态） */
    void setFavoriteButton(View button) {
        this.btnFavorite = button;
        updateFavoriteButtonState();
    }

    /** 由 CardDetailPanel.bindViews 注入关联卡片入口引用（用于随当前卡刷新显隐） */
    void setRelatedButton(View button) {
        this.btnRelatedCards = button;
    }

    /** bindViews() 重绑新视图树后注入详情控件（旋转重建场景）；anchor 为关键词卡片列表停靠的 layout_game_right */
    void attachViews(LinearLayout layout, LinearLayout panelRoot, ImageView ivCardImage,
                     TextView tvCardName, TextView tvCardSetname, TextView tvCardAttr,
                     TextView tvCardLevel, TextView tvCardDesc, ScrollView svCardDesc, View anchor) {
        this.layout = layout;
        this.panelRoot = panelRoot;
        this.ivCardImage = ivCardImage;
        this.tvCardName = tvCardName;
        this.tvCardSetname = tvCardSetname;
        this.tvCardAttr = tvCardAttr;
        this.tvCardLevel = tvCardLevel;
        this.tvCardDesc = tvCardDesc;
        this.svCardDesc = svCardDesc;
        this.anchor = anchor;
        this.context = layout != null ? layout.getContext()
                : (panelRoot != null ? panelRoot.getContext() : null);
        // 关键词卡片列表弹窗已改用 DraggablePopupHelper：旋转重排/重居中由其 relayoutActivePopupsForOrientation
        //（YGOProActivity 旋转重建末尾统一调用）按 dialogId 处理，本处无需再手动重锚。
        // 卡详多语言 tab（用户规格）：横竖屏布局同 ID 结构，按固定下标数组绑定，
        // 点击切显示语言；数据就绪回调使未就绪 tab 从半透明恢复、可点。
        // 数组下标为显示位置，位置→语言经 MultiLangData.TAB_ORDER 换算（中/日/韩/英/西/葡）
        langTabsContainer = layout != null ? layout.findViewById(R.id.layout_card_lang_tabs) : null;
        langTabs = new TextView[MultiLangData.LANG_COUNT];
        for (int pos = 0; pos < langTabs.length; pos++) {
            TextView tab = layout != null ? layout.findViewById(LANG_TAB_IDS[pos]) : null;
            langTabs[pos] = tab;
            if (tab != null) {
                final int lang = MultiLangData.TAB_ORDER[pos];
                tab.setOnClickListener(v -> onLangTabClicked(lang));
            }
        }
        refreshLangTabs();
        MultiLangData.get().addListener(multiLangListener);
    }

    void setImageLoader(ImageLoader imageLoader) {
        this.imageLoader = imageLoader;
    }

    // ==================== 卡详多语言 tab（用户新规格） ====================

    /** 当前语言是否为主数据语言（主语言走原有绑定管线：关键词高亮/发动标记/呼吸） */
    private boolean isMainLang() {
        return displayLang == MultiLangData.resolveMainLangIndex();
    }

    /** 当前语言下的卡名（直接取主表卡上的 6 语言缓存槽，无该语言文本时回退主语言 Name） */
    private String localizedName(Card mainCard) {
        return mainCard != null ? mainCard.getNameForLang(displayLang) : null;
    }

    /** 当前语言下的字符串管理器（属性/种族/类型/字段名）：主语言用主 strings.conf，缺数据回退 */
    private StringManager localizedStringManager() {
        if (!isMainLang()) {
            StringManager localized = MultiLangData.get().getStringManager(displayLang);
            if (localized != null) return localized;
        }
        return mStringManager = DataManager.get().getStringManager();
    }

    /** 当前语言下展示卡（cardData 为主表卡）的描述文本（6 语言缓存槽，无回退主语言 Desc） */
    private String localizedDesc(Card cardData) {
        String desc = cardData != null ? cardData.getDescForLang(displayLang) : null;
        return desc != null ? desc : "";
    }

    /** 语言 tab 点击：切到该语言并重绑当前卡的卡名/属性/种族/类型/字段/效果文本 */
    private void onLangTabClicked(int lang) {
        if (lang == displayLang) return;
        if (lang != MultiLangData.resolveMainLangIndex() && !MultiLangData.get().isReady(lang)) {
            // 后台尚未载入完该语言：提示并忽略本次点击，载完后 tab 恢复不透明可点
            YGOUtil.show("该语言数据载入中，请稍候");
            return;
        }
        displayLang = lang;
        refreshLangTabs();
        rebindShownLanguageTexts();
    }

    /** 换卡时回到“资料语言”默认显示（用户规格：语言 tab 切换只对当前这张卡生效，
     *  点开其他卡片时按设置里的资料语言显示、tab 选中也回到该语言） */
    private void resetLangToMain() {
        displayLang = MultiLangData.resolveMainLangIndex();
        refreshLangTabs();
    }

    /** 语言 tab 显隐开关（用户规格：只在编辑卡组时显示，决斗中/更换副卡组不显示） */
    void setLangTabsEnabled(boolean enabled) {
        langTabsEnabled = enabled;
        refreshLangTabs();
    }

    /** 刷新语言 tab：选中项白框金字，未就绪的非主语言半透明（提示暂不可用）；
     *  当前卡在非主语言 cdb 里没有对应文本时该语言 tab 用 INVISIBLE 占位隐藏（用户规格：
     *  不用 GONE，保持行内宽度与其余 tab 位置稳定）；整行容器按编辑态开关显隐 */
    private void refreshLangTabs() {
        if (langTabs == null) return;
        int main = MultiLangData.resolveMainLangIndex();
        int code = currentCardCode;
        // 用户规格：语言切换仅在编辑卡组时显示，且当前卡只有一种语言文本时整行也 GONE
        // 隐藏（点到多种语言卡后再重新显示）；决斗中（含换副卡组）同理不占高度
        boolean showRow = langTabsEnabled && hasMultiLangText(code);
        if (langTabsContainer != null) {
            langTabsContainer.setVisibility(showRow ? View.VISIBLE : View.GONE);
        }
        for (int pos = 0; pos < langTabs.length; pos++) {
            TextView tab = langTabs[pos];
            if (tab == null) continue;
            // 位置→语言换算（用户规格：tab 显示顺序中/日/韩/英/西/葡）
            int lang = MultiLangData.TAB_ORDER[pos];
            boolean selected = lang == displayLang;
            boolean usable = lang == main || MultiLangData.get().isReady(lang);
            // 该语言已就绪却查不到当前卡的文本：隐藏 tab（INVISIBLE 占位不改变布局宽度）
            boolean show = !usable || hasLangText(lang, code);
            tab.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
            tab.setBackgroundResource(selected ? R.drawable.selected
                    : R.drawable.button_radius_black_transparents);
            tab.setTextColor(selected ? YGOUtil.c(R.color.gold) : YGOUtil.c(R.color.white));
            tab.setAlpha(usable ? 1f : 0.35f);
        }
    }

    /** 指定卡在指定语言是否有对应文本（用户规格：无文本则该语言 tab 隐藏）。
     *  文本随主表初始化缓存在每张 Card 的 6 语言槽位上，直接读槽位 O(1)；
     *  主语言与无展示卡（code<=0）按有文本处理 */
    private boolean hasLangText(int lang, int code) {
        if (code <= 0) return true;
        int main = MultiLangData.resolveMainLangIndex();
        if (lang == main) return true;
        Card mainCard = DataManager.get().getCardManager().getCard(code);
        return mainCard != null && mainCard.hasLangText(lang, main);
    }

    /** 当前卡是否具备多语言文本（除主语言外至少还有一个语言有文本）：用户规格——
     *  只有一种语言文本时整个语言 tab 行 GONE 隐藏，点开有多种语言的卡再重新显示；
     *  无展示卡（code<=0）视为无多语言 */
    private boolean hasMultiLangText(int code) {
        if (code <= 0) return false;
        Card mainCard = DataManager.get().getCardManager().getCard(code);
        if (mainCard == null) return false;
        int main = MultiLangData.resolveMainLangIndex();
        for (int lang = 0; lang < MultiLangData.LANG_COUNT; lang++) {
            if (lang == main) continue;
            if (mainCard.hasLangText(lang, main)) return true;
        }
        return false;
    }

    /** 语言切换/回切后按当前语言重绑正在展示卡的全部文本（非主语言只铺纯文本，无高亮/标记） */
    private void rebindShownLanguageTexts() {
        if (currentDisplayCard == null || currentCardCode <= 0) return;
        Card cardData = currentDisplayCard;
        if (nameByGameCode) bindCardNameByGameCode(cardData);
        else bindCardName(cardData, currentCardCode);
        bindCardSetname(cardData);
        bindCardAttr(cardData);
        bindCardLevel(cardData);
        // 主/非主语言统一走 bindCardDesc：非主语言内部改铺该语言文本并做引号高亮
        //（不叠发动标记/呼吸，偏移按主语言 desc 登记不可复用）
        boolean deckEditing = deckCardListHandler != null;
        ClientCard shown = lastShownClientCard != null
                && lastShownClientCard.displayCode() == currentCardCode ? lastShownClientCard : null;
        List<Integer> none = Collections.emptyList();
        bindCardDesc(cardData,
                deckEditing ? Collections.<EffectRef>emptyList()
                        : collectEffectRefs(currentCardCode, cardData, displayedSide, shown),
                shown != null && !deckEditing
                        ? EffectActivatableHints.offsetsFor(currentCardCode, cardData.Alias, 0) : none,
                shown != null && !deckEditing
                        ? EffectActivatableHints.offsetsFor(currentCardCode, cardData.Alias, 1) : none,
                true);
        if (svCardDesc != null) svCardDesc.fullScroll(ScrollView.FOCUS_UP);
    }

    int getCurrentCardCode() {
        return currentCardCode;
    }

    void setCurrentCardCode(int code) {
        currentCardCode = code;
        updateFavoriteButtonState();
    }

    /** 面板隐藏时由 CardDetailPanel.hide() 调用：收起关键词卡片列表弹窗并清理当前卡引用 */
    void dismissKeywordListDialog() {
        stopGlowBreath();
        clearPendingDescText();
        dismissKeywordDialog();
        currentDisplayCard = null;
        lastShownClientCard = null;
        displayedSide = -1;
        resetRelatedState();
    }

    void showCardInfo(ClientCard card) {
        // 移除 code<=0 检查：对于 CardSelectDialog 中的已知 code 的暗卡（里侧怪兽、卡组表侧等），
        // 只要能读取到卡片图案就应该显示详细信息，而不是当作未知卡处理
        if (card == null) return;
        showCard(card);
    }

    void showDefault() {
        showDefault(false);
    }

    /**
     * 无卡码/未知卡时的详情重置（对齐 game.cpp ClientField 悬停无码分支的
     * {@code Game::ClearCardInfo(mcard->controler)}：图框贴 tCover[控制方]，卡名/字段/攻守/描述均清空）。
     *
     * @param opponentCover 是否按对方半场取卡背（传入该卡的本地 controler!=0）：旧实现无论哪方
     *                      都贴 cover.jpg（我方卡背），导致点对方未公开的里侧卡时卡详显示成我方卡背
     */
    void showDefault(boolean opponentCover) {
        stopGlowBreath();
        clearPendingDescText();
        currentCardCode = -1;
        // 面板清空/无卡状态：语言 tab 回到“资料语言”默认选中（放在清卡码之后，tab 刷新按无卡态处理）
        resetLangToMain();
        currentDisplayCard = null;
        lastShownClientCard = null;
        displayedSide = -1;
        resetRelatedState();
        // 不在此收起关键词卡片列表弹窗：旋转重建流程会先经 onGameUIShown→showDefault 再回显，
        // 若此处 dismiss 会使命中列表在横竖屏切换时消失（用户要求切换方向不隐藏）。
        if (layout != null) {
            layout.setVisibility(View.VISIBLE);
        }
        if (panelRoot != null) panelRoot.setVisibility(View.VISIBLE);
        if (ivCardImage != null) {
            Bitmap cover = getCoverBitmap(opponentCover);
            if (cover != null) {
                ivCardImage.setImageBitmap(cover);
            } else {
                ivCardImage.setImageResource(R.drawable.unknown);
            }
        }
        if (tvCardName != null) {
            tvCardName.setText("");
        }
        if (tvCardSetname != null) {
            tvCardSetname.setText("");
            tvCardSetname.setVisibility(View.GONE);
        }
        if (tvCardAttr != null) {
            tvCardAttr.setText("");
        }
        if (tvCardLevel != null) {
            tvCardLevel.setText("");
        }
        if (tvCardDesc != null) {
            tvCardDesc.setText("");
        }
    }

    void showCard(ClientCard clientCard) {
        showCard(clientCard, null, -1);
    }

    /**
     * 同上，并带上「持续适用中效果」列表行展示的时长语子句（用户新规格：点列表行进详情时，
     * 把列表里那句文本在详情描述中铺上半透明灰色底，玩家能一眼对上号）。
     *
     * @param clause       列表行文本（null/空＝普通点卡，不带高亮）
     * @param clauseOffset 该子句所属段落的文档序（子句取自 cdb 短标签而在描述里找不到原文时，
     *                     退回按整段铺设；无则 -1）
     */
    void showCard(ClientCard clientCard, String clause, int clauseOffset) {
        // 卡码经 displayCode 取：场上里侧卡一旦被公开（POS_REVEAL 解遮蔽 / 泡影类 POS_CHANGE 携码），
        // 后续遮蔽零码查询即便洗回 code 也留有 chain_code 备份，仍按公开码显示详情
        //（对齐 event_handler.cpp L1673 hover 只判 mcard->code 即 ShowCardInfo 的语义）
        // code<=0 视为未知/暗卡：对齐 event_handler.cpp L1130-1133 ClearCardInfo 显示卡背，
        // 而不是走 getCard(0) 失败后误报「???」；unknown 仅保留给 code>0 但卡表查无此卡
        if (clientCard == null) {
            showDefault();
            return;
        }
        int code = clientCard.displayCode();
        if (code <= 0) {
            // 未公开信息的卡（对方手卡/暗盖卡）：卡背按该卡所在半场取，对齐 ClearCardInfo(mcard->controler)
            showDefault(clientCard.controler != 0);
            return;
        }
        // 用户规格：详情正在展示该卡时重复点击不重新绑定（保持滚动位置与现状），
        // 同卡码+同半场即命中；换卡/换码才重走绑定。标记即时刷新走 refreshShownMarks
        // 不经此门，登记簿/账本变化仍能即时落到展示中的卡详
        if (layout != null && layout.getVisibility() == View.VISIBLE
                && currentDisplayCard != null && code == currentCardCode
                && displayedSide == (clientCard.controler == 1 ? 1 : 0)
                && sameApplyingClause(clause, clauseOffset, code)) {
            return;
        }
        // 用户规格：语言 tab 切换只对当前这张卡生效——换卡（卡码变化）时回到“资料语言”
        // 默认显示；同卡重复点卡（上面已早退）与同卡不同子句重绑不重置，保留玩家刚切的语言。
        // 重置放在 currentCardCode 更新之后：tab 显隐刷新要按新卡码判定各语言有无文本
        // 高亮随本次展示写入：卡码一并记下（见 applyingClauseCode），换卡后自动失效，
        // 不靠各入口逐个清除，避免残染到下一张卡
        applyingClause = clause;
        applyingClauseOffset = clauseOffset;
        applyingClauseCode = code;

        Card cardData = DataManager.get().getCardManager().getCard(code);
        if (cardData == null) {
            showUnknownCard();
            return;
        }

        boolean langCardChanged = code != currentCardCode;
        currentCardCode = code;
        updateFavoriteButtonState();
        if (langCardChanged) resetLangToMain();
        if (layout != null) {
            layout.setVisibility(View.VISIBLE);
        }
        if (panelRoot != null) panelRoot.setVisibility(View.VISIBLE);

        bindCardImage(code);
        bindCardName(cardData, code);
        bindCardSetname(cardData);
        bindCardAttr(cardData);
        // 详情面板只显示卡表原始数据（对齐 game.cpp Game::ShowCardInfo(int code) 全部取 cd 原值），
        // 通讯修改后的等级/属性/种族/攻守/刻度一律不进详情，差异在长按标签中显示
        bindCardLevel(cardData);
        // 已发动效果标记（用户规格）：descHints（CHINT 持续提示，仅少数卡有）与决斗级账本
        // 按卡码的发动记录（MSG_CHAINING 登记）合并；半场权威：场卡/列表临时 ClientCard 的
        // controler 已是本地索引，账本按该半场过滤——我方发动绿勾、对手发动红勾，同名卡双方
        // 标记严格区分（用户规格2）；账本维度使手卡/墓地/额外/卡组/怪兽区/魔陷区
        //（含灵摆区/额外怪兽区）列表点卡重建的临时 ClientCard 也能命中
        lastShownClientCard = clientCard;
        displayedSide = clientCard.controler == 1 ? 1 : 0;
        sActiveBinder = this;
        List<Integer> ourGlow = Collections.emptyList();
        List<Integer> oppGlow = Collections.emptyList();
        if (clientCard != null) {
            // 主阶/战斗指令为全桌广播，对方轮的 SELECT 也收得到：登记簿已含对方半场条目，
            // 双半场各取一份，命中段铺同款背景呼吸（新规格：不再按半场分色，
            // 分半场仅作查询隔离）
            ourGlow = EffectActivatableHints.offsetsFor(code, cardData.Alias, 0);
            oppGlow = EffectActivatableHints.offsetsFor(code, cardData.Alias, 1);
        }
        bindCardDesc(cardData, collectEffectRefs(code, cardData, displayedSide, clientCard),
                ourGlow, oppGlow);

        if (svCardDesc != null) {
            svCardDesc.fullScroll(ScrollView.FOCUS_UP);
        }
    }

    void showCard(Card card) {
        if (card == null || card.Code <= 0) {
            showUnknownCard();
            return;
        }

        //卡图使用card.Code对应的文件名id（异画卡显示自己的卡图，不受RealCode影响）
        int imageCode = card.Code;
        // 用户规格：语言 tab 切换只对当前这张卡生效——换卡时回到“资料语言”默认显示
        boolean langCardChanged = imageCode != currentCardCode;
        currentCardCode = imageCode;
        updateFavoriteButtonState();
        if (langCardChanged) resetLangToMain();
        if (layout != null) {
            layout.setVisibility(View.VISIBLE);
        }
        if (panelRoot != null) panelRoot.setVisibility(View.VISIBLE);

        bindCardImage(imageCode);
        bindCardNameByGameCode(card);
        bindCardSetname(card);
        bindCardAttr(card);
        bindCardLevel(card);
        // 卡表卡（关键词查卡/确认弹窗/日志/旋转恢复等）同样按卡码查决斗账本（需求2/4：
        // 旋转后 restoreAfterRebind 走本路径，标记须保留）：与最近展示的场卡同卡码时沿用其
        // 半场（旋转恢复不丢归属），否则双方合并展示（纯查卡无归属信息，我方发动段绿勾、
        // 对方发动段红勾）；卡组编辑态不查账本，避免上一局发动记录脏染卡组编辑器详情；
        // 决斗未开始/回放未发动时账本为空自然短路
        ClientCard shown = lastShownClientCard != null && lastShownClientCard.displayCode() == card.Code
                ? lastShownClientCard : null;
        displayedSide = shown != null ? (shown.controler == 1 ? 1 : 0) : -1;
        sActiveBinder = this;
        // 可发动效果背景呼吸仅走 ClientCard 展示态路径（场卡/列表临时卡）：卡组编辑态与
        // 纯卡表展示（shown==null）不呼吸，防过期询问脏染与无归属误呼吸；双半场各取一份
        List<Integer> ourGlow = Collections.emptyList();
        List<Integer> oppGlow = Collections.emptyList();
        if (shown != null && deckCardListHandler == null) {
            ourGlow = EffectActivatableHints.offsetsFor(card.Code, card.Alias, 0);
            oppGlow = EffectActivatableHints.offsetsFor(card.Code, card.Alias, 1);
        }
        bindCardDesc(card, deckCardListHandler != null ? Collections.<EffectRef>emptyList()
                : collectEffectRefs(card.Code, card, displayedSide, shown), ourGlow, oppGlow);

        if (svCardDesc != null) {
            svCardDesc.fullScroll(ScrollView.FOCUS_UP);
        }
    }

    /**
     * 旋转重建后回显卡片详情（用户规格：横竖屏切换前若详情正在显示，切换后继续显示同一张卡，
     * 不重置为隐藏态）。在 bindViews() 重绑新视图树之后调用；本方法在 onGameUIShown()
     * 之后执行，而其内部的 showDefault() 已把 currentCardCode 清零，故卡码以重建前
     * 快照 savedCode 为准（<=0 时回退到实例字段）。
     *
     * @param wasShowingBeforeRebind 重建前详情栏是否可见（旧视图树上采集）
     * @param savedCode              重建前正在展示的卡码（无则 <=0）
     */
    void restoreAfterRebind(boolean wasShowingBeforeRebind, int savedCode) {
        if (!wasShowingBeforeRebind) return;
        int code = savedCode > 0 ? savedCode : currentCardCode;
        if (code > 0) {
            Card cardData = DataManager.get().getCardManager().getCard(code);
            if (cardData != null) {
                showCard(cardData);
            } else {
                showUnknownCard();
            }
        } else {
            showDefault();
        }
    }

    /** 释放资源 */
    void onDestroy() {
        released = true;
        stopGlowBreath();
        clearPendingDescText();
        MultiLangData.get().removeListener(multiLangListener);
        // 挂起的标记刷新（scheduleMarksRefresh 的 40ms 防抖）不得到销毁后再绑一次描述
        mainHandler.removeCallbacks(marksRefreshTick);
        // 静态登记簿通知（发动登记/视角切换）不再摸到已销毁的实例
        if (sActiveBinder == this) sActiveBinder = null;
        executorService.shutdown();
    }

    void showUnknownCard() {
        stopGlowBreath();
        clearPendingDescText();
        currentCardCode = -1;
        // 无有效卡展示：语言 tab 回到“资料语言”默认选中（放在清卡码之后，tab 刷新按无卡态处理）
        resetLangToMain();
        currentDisplayCard = null;
        lastShownClientCard = null;
        displayedSide = -1;
        resetRelatedState();
        if (layout != null) {
            layout.setVisibility(View.VISIBLE);
        }
        if (panelRoot != null) panelRoot.setVisibility(View.VISIBLE);
        if (ivCardImage != null) {
            ivCardImage.setImageResource(R.drawable.unknown);
        }
        if (tvCardName != null) {
            tvCardName.setText("???");
        }
        if (tvCardSetname != null) {
            tvCardSetname.setText("");
            tvCardSetname.setVisibility(View.GONE);
        }
        if (tvCardAttr != null) {
            tvCardAttr.setText("");
        }
        if (tvCardLevel != null) {
            tvCardLevel.setText("");
            tvCardLevel.setVisibility(View.GONE);
        }
        if (tvCardDesc != null) {
            tvCardDesc.setText(R.string.tip_card_info_diff);
        }
        if (svCardDesc != null) {
            svCardDesc.fullScroll(ScrollView.FOCUS_UP);
        }
    }

    private void bindCardImage(int code) {
        if (imageLoader != null && ivCardImage != null) {
            imageLoader.bindImage(ivCardImage, code, ImageLoader.Type.origin);
        }
    }

    private void bindCardName(Card cardData, int code) {
        if (tvCardName == null) return;
        nameByGameCode = false;
        // 多语言 tab：当前语言取该语言的卡名（Card 上 6 语言缓存槽，缺该语言回退主表卡）
        String name = localizedName(cardData);
        if (name == null) name = cardData.Name;
        if (name == null || name.isEmpty()) name = "Unknown Card";
        // 卡组编辑检索词非空时，卡名里完全匹配的那段也铺灰底（用户新规格，与 CardSearcher 一致）
        tvCardName.setText(paintKeywordMatches(name + "[" + code + "]"));
    }

    //卡名根据getGameCode()判断显示（规则同名卡显示本家卡名），卡图仍使用card.Code
    private void bindCardNameByGameCode(Card cardData) {
        if (tvCardName == null) return;
        nameByGameCode = true;
        // 先行卡与它的正式卡在规则上同名，但显示自己的卡号
        int gameCode = PreReleaseCodes.isTwin(cardData) ? cardData.Code : cardData.getGameCode();
        // 多语言 tab：按目标卡码取当前语言的卡名（主表卡上的 6 语言缓存槽，缺该语言回退主表）
        Card gameCard = DataManager.get().getCardManager().getCard(gameCode);
        String name = null;
        if (gameCard != null) {
            String localizedGameName = gameCard.getNameForLang(displayLang);
            if (localizedGameName != null && !localizedGameName.isEmpty()) name = localizedGameName;
        }
        if (name == null || name.isEmpty()) name = localizedName(cardData);
        if (name == null || name.isEmpty()) name = cardData.Name;
        if (name == null || name.isEmpty()) name = "Unknown Card";
        tvCardName.setText(paintKeywordMatches(name + "[" + gameCode + "]"));
    }

    private void bindCardSetname(Card cardData) {
        if (tvCardSetname == null) return;
        // 多语言 tab：字段名（!setname）取当前语言的 strings.conf
        StringManager stringManager = localizedStringManager();
        long[] setCodes = cardData.getSetCode();
        StringBuilder sb = new StringBuilder();
        boolean hasSet = false;
        for (long sc : setCodes) {
            if (sc == 0) continue;
            if (hasSet) sb.append("|");
            sb.append(stringManager.getSetName(sc));
            hasSet = true;
        }
        if (hasSet) {
            tvCardSetname.setText("字段：" + sb);
            tvCardSetname.setVisibility(View.VISIBLE);
        } else {
            tvCardSetname.setVisibility(View.GONE);
        }
    }

    private void bindCardAttr(Card cardData) {
        if (tvCardAttr == null) return;
        // 多语言 tab：卡片类型/种族/属性的系统串取当前语言的 strings.conf（数值仍取主表卡）
        StringManager stringManager = localizedStringManager();
        StringBuilder sb = new StringBuilder();

        String typeStr = CardUtils.getAllTypeString(cardData, stringManager).replace("/", "|");
        sb.append("[").append(typeStr).append("]");

        if (cardData.isType(CardType.Monster)) {
            String raceStr = stringManager.getRaceString(cardData.Race);
            String attrStr = stringManager.getAttributeString(cardData.Attribute);
            sb.append(" ").append(raceStr).append("/").append(attrStr);
        }

        tvCardAttr.setText(sb.toString());
    }

    private void bindCardLevel(Card cardData) {
        if (tvCardLevel == null) return;

        if (cardData.isType(CardType.Spell) || cardData.isType(CardType.Trap)) {
            tvCardLevel.setText("");
            tvCardLevel.setVisibility(View.GONE);
            return;
        }

        StringBuilder sb = new StringBuilder();

        if (cardData.isLink()) {
            sb.append("LINK-").append(cardData.getLinkNumber());
        } else if (cardData.isType(CardType.Xyz)) {
            sb.append("☆").append(cardData.getStar());
        } else if (cardData.isType(CardType.Monster)) {
            sb.append("★").append(cardData.getStar());
        }

        if (cardData.isType(CardType.Monster)) {
            int atk = cardData.Attack;
            int def = cardData.Defense;
            String atkStr = atk < 0 ? "?" : String.valueOf(atk);
            String defStr = cardData.isLink() ? "-" : (def < 0 ? "?" : String.valueOf(def));
            if (sb.length() > 0) sb.append("  ");
            sb.append(atkStr).append("/").append(defStr);
        }

        if (cardData.LeftScale > 0 || cardData.RightScale > 0) {
            int lsc = cardData.LeftScale;
            int rsc = cardData.RightScale;
            if (sb.length() > 0) sb.append("  ");
            sb.append("灵摆 ").append(lsc).append("/").append(rsc);
        }

        tvCardLevel.setText(sb.toString());
        tvCardLevel.setVisibility(View.VISIBLE);
    }

    private void bindCardDesc(Card cardData, List<EffectRef> effectRefs,
                              List<Integer> ourGlowOffsets, List<Integer> oppGlowOffsets) {
        bindCardDesc(cardData, effectRefs, ourGlowOffsets, oppGlowOffsets, true);
    }

    /** plainFirst：首屏立即铺纯文本可读；标记刷新路径（用户规格3）传 false，
     *  旧标记文本保留到新结果就绪再一次性替换，避免命令到达/登记簿变化时闪白 */
    private void bindCardDesc(Card cardData, List<EffectRef> effectRefs,
                              List<Integer> ourGlowOffsets, List<Integer> oppGlowOffsets,
                              boolean plainFirst) {
        if (tvCardDesc == null || released || executorService.isShutdown()) return;
        // 记录当前展示的卡，供关键词 queryable 判定（唯一命中即当前卡自身则视为不可查）
        currentDisplayCard = cardData;
        updateFavoriteButtonState();
        final int gen = ++bindGen;
        // 关联卡只取决于卡本身（卡名/字段/主语言描述关键词），与发动标记/呼吸/语言 tab 无关：
        // 同一张卡重绑（决斗场变化触发的标记刷新、语言切换）保留原结果与按钮显隐，不清空不重算，避免图标闪动
        final boolean reloadRelated = relatedLoadedCode != cardData.Code;
        if (reloadRelated) {
            spanStringList.clear();
            lastRelatedCards = Collections.emptyList();
            updateRelatedButtonVisibility();
        }
        final String desc = cardData.Desc == null ? "" : cardData.Desc;
        // 发动引用集在 UI 线程快照拷贝：账本由通讯/派发线程写入（内部并发安全集合），
        // 后台遍历快照避免与写入交叉；纯卡表展示传空列表则整段标记逻辑短路
        final List<EffectRef> usedIds = effectRefs == null || effectRefs.isEmpty()
                ? Collections.<EffectRef>emptyList() : new ArrayList<>(effectRefs);
        // 可发动效果段落文档序快照（同不受后台任务期间命令清空影响，空集即不呼吸）；
        // 我方/对方两份分开传递，同款背景呼吸、仅查询与分块归属区分半场
        final List<Integer> ourGlow = ourGlowOffsets == null || ourGlowOffsets.isEmpty()
                ? Collections.<Integer>emptyList() : new ArrayList<>(ourGlowOffsets);
        final List<Integer> oppGlow = oppGlowOffsets == null || oppGlowOffsets.isEmpty()
                ? Collections.<Integer>emptyList() : new ArrayList<>(oppGlowOffsets);
        // 诊断（统一 tag EffectMark）：卡详每次绑定把两份输入原样落盘——上面无论报文、
        // 登记还是记账哪一环断了，在此都能一眼看出（ours/opps 空即可发动没登记，usedIds 空即没记账）
        Log.d(EffectActivatableHints.MARK_TAG, "bind code=" + cardData.Code + " side=" + displayedSide
                + " refs=" + usedIds.size() + " ourGlow=" + ourGlow + " oppGlow=" + oppGlow);
        // 多语言 tab：主语言走原管线（引号高亮+发动标记+呼吸）；非主语言只铺该语言文本并
        // 做引号高亮（用户规格：切语言也要高亮变色；发动标记/呼吸偏移按主语言 desc 登记不可复用）
        final boolean mainAtBind = isMainLang();
        final String langDesc = mainAtBind ? null : localizedDesc(cardData);
        // 纯文本立即显示（描述先可读，不等待任何扫描）；刷新态保留旧标记文本不铺纯文本；
        // 首铺属用户主动换卡，同时清掉选择期间暂存的旧描述，防止旧文本事后覆盖新卡；
        // 多语言 tab 非主语言时先铺该语言的纯文本
        if (plainFirst) {
            clearPendingDescText();
            tvCardDesc.setText(mainAtBind ? desc : langDesc);
        }
        // 关键词解析 + 高亮 spannable 构建 + queryable 判定（缓存未命中为全卡表扫描）+
        // 关联卡片计算一律在后台线程执行：此前在主线程逐关键词做全表扫描，连续点卡时
        // 主线程被反复阻塞（表现为点卡无响应“卡死”），且与后台线程并发读写普通 HashMap
        // 缓存可能死循环。结果按代际回主线程：绑定过期的任务直接丢弃。
        final Card card = cardData;
        // 卡组编辑检索词在 UI 线程现取（后台线程不碰 EditText）：卡名与描述共用同一份
        final List<String> searchTerms = keywordTerms();
        executorService.execute(() -> {
            if (gen != bindGen) return;
            List<String> keywords = new ArrayList<>();
            final CharSequence marked;
            if (mainAtBind) {
                // 关键词高亮构建后再叠加已发动效果标记（命中行灰+绿勾，用户规格），
                // 最后依次铺持续适用列表子句与卡组编辑检索词的半透明灰底（用户新规格，
                // 都只做完全匹配，需在插完打勾前缀的最终文本上定位）
                marked = paintKeywordMatches(
                        applyApplyingClauseHighlight(
                                markUsedEffects(buildStyledDesc(desc, card, keywords), desc,
                                        usedIds, ourGlow, oppGlow)), searchTerms);
            } else {
                // 非主语言：对当前语言 desc 做引号高亮（「」/""/“”，可查询判定走多语言
                // 关键词查询，命中为蓝色可点）；主语言 desc 仍解析一次关键词供关联卡状态复用
                marked = buildStyledDesc(langDesc != null ? langDesc : "", card, new ArrayList<>());
                if (reloadRelated) buildStyledDesc(desc, card, keywords);
            }
            List<Card> related = reloadRelated ? relatedCards(card, keywords) : null;
            mainHandler.post(() -> {
                if (released || gen != bindGen || tvCardDesc == null) return;
                // 多语言 tab 非主语言：描述显示当前语言文本 + 引号高亮（不铺发动标记/呼吸，
                // 其偏移均按主语言 desc 文本登记）；后台结果仍刷新关键词/关联卡状态，
                // 供按钮与后续回切复用；长按选中期间同主语言走暂存落地保护选区
                if (!isMainLang()) {
                    stopGlowBreath();
                    if (tvCardDesc.hasSelection()) {
                        pendingDescText = marked;
                        mainHandler.removeCallbacks(pendingDescApplyTick);
                        mainHandler.postDelayed(pendingDescApplyTick, PENDING_DESC_POLL_MS);
                    } else {
                        pendingDescText = null;
                        tvCardDesc.setText(marked);
                        tvCardDesc.setMovementMethod(LinkMovementMethod.getInstance());
                    }
                    if (reloadRelated) {
                        spanStringList.clear();
                        spanStringList.addAll(keywords);
                        lastRelatedCards = related;
                        relatedLoadedCode = card.Code;
                        updateRelatedButtonVisibility();
                    }
                    return;
                }
                // 标记刷新（plainFirst=false）恰逢长按选中文本：不重设文本（setText 会清空
                // 选区打断复制，用户规格：卡详全部文字可长按选中），暂存到选毕后落地；
                // 新卡绑定（plainFirst=true）是用户主动换卡，照常立即替换
                if (!plainFirst && tvCardDesc.hasSelection()) {
                    pendingDescText = marked;
                    mainHandler.removeCallbacks(pendingDescApplyTick);
                    mainHandler.postDelayed(pendingDescApplyTick, PENDING_DESC_POLL_MS);
                } else {
                    pendingDescText = null;
                    tvCardDesc.setText(marked);
                    tvCardDesc.setMovementMethod(LinkMovementMethod.getInstance());
                }
                // 背景呼吸驱动环（新规格1/2）：EffectBgBreathSpan 的相位按 uptimeMillis 现算，
                // 而 TextView 缓存 Layout、单纯 invalidate 不重跑 updateDrawState，须按帧
                // 重 setText 重建；本文无呼吸段则停环防无谓重绘（showDefault 等入口已各自停）
                if (ourGlow.isEmpty() && oppGlow.isEmpty()) stopGlowBreath();
                else startGlowBreath();
                if (reloadRelated) {
                    spanStringList.clear();
                    spanStringList.addAll(keywords);
                    lastRelatedCards = related;
                    relatedLoadedCode = card.Code;
                    updateRelatedButtonVisibility();
                }
            });
        });
    }

    /** 已发动效果行的显示色（用户规格：用过的效果行改灰色，未用行保持原色）；
     *  grayDark(#A7A7A7) 比正文白字略暗、比旧 chat_color_gray 亮，置灰后文本仍易读 */
    private static final int COLOR_USED_EFFECT = YGOUtil.c(R.color.grayDark);
    /** 行首插入的打勾前缀：首字符（不换行空格）由 ImageSpan 占位绘制绿圆对勾图标，次字符留间隙 */
    private static final String USED_MARK_PREFIX = "\u00A0 ";

    /**
     * 在关键词高亮结果上叠加「已发动效果」标记。refs 为发动引用集（descHints 合成记录 + 账本
     * Activation）：账本条目的 offset 已由 {@code EffectActivationLedger.resolveOffset} 按 desc
     * 文本反查为段落文档序；descHints 路径仍按 desc 低 4 位（CLIENT_HINT 的短标签另行兜底）。
     * 卡码型 id 命中 offset==段落文档序即标整段：
     * <ol>
     * <li>序号文本数组原则（用户规格2）：卡面带序号段落共 n 个、灵摆框段 p 个，文档序
     * 跨框全局连续——下标 0..p-1 为灵摆框段、p..n-1 为怪兽框段，offset 直指对应段。</li>
     * <li>分框分割原则（用户规格3，灵摆怪兽卡）：灵摆框段从第 1 条含「【」或「[」行的
     * 下一行开始，到第 2 条含「【」或「[」行的上一行结束（第 2 条标题行上方出现分隔线时
     * 以分隔线为界再往上一行）；第 2 条标题行及其下方不再属灵摆框，其下一行起为怪兽效果段。
     * 标题行与分隔线自身不归入任何段（邻段置灰不连带），段也不得越过第 2 条标题行上方
     * 的分隔线延续——怪兽框内仅序号行开头的文本参与段落划分，含①②③序号但非序号
     * 开头的行不会因灵摆段渗染被误标。</li>
     * </ol>
     * 段落 = 段首效果标记行（换行符后的第一个 ①②③ 圆圈序号行；全文无圆圈序号的传统卡才认 ● 项目符行）
     * 起、到下一标记行前止，其间的续行/●行等所有行归该段整段置灰。打勾图标只插段首。
     * 段落自末向首逆序处理：插入前缀只影响其后偏移，未处理段的原始
     * 行下标仍有效。在后台线程执行，不触碰视图。
     */
    private CharSequence markUsedEffects(CharSequence styled, String desc, List<EffectRef> refs,
                                         List<Integer> ourGlowOffsets, List<Integer> oppGlowOffsets) {
        boolean hasGlow = (ourGlowOffsets != null && !ourGlowOffsets.isEmpty())
                || (oppGlowOffsets != null && !oppGlowOffsets.isEmpty());
        if ((refs == null || refs.isEmpty()) && !hasGlow || desc.isEmpty()) return styled;
        // 拆行/分段/分框/文档序映射与「决斗中只能使用1次」条款判定统一由 EffectParagraphs 承载
        //（与持续适用效果提示同源，规则详见该类注释），本处只取其只读结果做标记与铺色
        EffectParagraphs model = EffectParagraphs.build(desc);
        Log.d(EffectActivatableHints.MARK_TAG, "mark paras=" + model.paragraphCount
                + " lines=" + model.paraOf.length + " nowTurn=" + EffectActivationLedger.getCurrentTurn());
        List<int[]> lines = model.lines;
        int[] paraOf = model.paraOf;
        int lineCount = paraOf.length;
        // 标记位域：0=未标 1=对方发动(红勾) 2=我方发动(绿勾)，同段落双方命中时绿优先
        int[] mark = new int[lineCount];
        final int nowTurn = EffectActivationLedger.getCurrentTurn();
        for (EffectRef ref : refs) {
            long uid = ref.id & 0xFFFFFFFFL;
            // offset 直指段落文档序：系统字符串 id（≤MAX_STRING_ID）无段序含义不标；
            // 卡码型 id 的低 4 位即段落下标（账本已在登记时按文本反查归轴），
            // 命中 meta.docIdx 即标整段，越界（辅助/适用效果预留的 ≥n 让位槽）自然无命中。
            // 异画卡 Stringid 用原卡号，uid>>>4 天然共享条目
            if (uid <= DataManager.MAX_STRING_ID) continue;
            int offset = (int) (uid & 0xf);
            int head = model.firstLineOf(offset);
            if (head < 0) {
                Log.d(EffectActivatableHints.MARK_TAG, "ref no-para offset=" + offset
                        + " paras=" + model.paragraphCount + " side=" + ref.side + " turn=" + ref.turn);
                continue;
            }
            // 回合门控（用户规格3）：1回合1次类标记随回合轮转过期（MSG_WIN/MSG_START 整账
            // 清空后只剩当回合）；引擎不下发限制类别（MSG_CHAINING 仅 code/loc/desc），
            // 故非当回合记录需命中段落块的「决斗中只能使用1次」类条款才持续显示
            if (ref.turn != nowTurn && !model.isPerDuel(offset)) {
                Log.d(EffectActivatableHints.MARK_TAG, "ref expired offset=" + offset
                        + " turn=" + ref.turn + " now=" + nowTurn + " perDuel=false");
                continue;
            }
            Log.d(EffectActivatableHints.MARK_TAG, "ref mark offset=" + offset
                    + " headLine=" + head + " side=" + ref.side);
            markParagraph(mark, paraOf, head, ref.side == 0 ? 2 : 1);
        }
        // 通讯可发动效果段落（绿/黄呼吸点与 conti_act 动画同源数据：MSG_SELECT_* 选项 desc
        // 已在登记时按文本反查归轴）：双半场各自记录归属（1=对方 2=我方），与已发动置灰互不影响
        int[] glowSide = new int[lineCount];
        markGlowParagraphs(glowSide, paraOf, lineCount, ourGlowOffsets, 2);
        markGlowParagraphs(glowSide, paraOf, lineCount, oppGlowOffsets, 1);
        SpannableStringBuilder sb = new SpannableStringBuilder(styled);
        boolean iconAvailable = context != null;
        // 标记行按段聚成连续块自下而上处理：同段才合并成块（背景文本两相邻标记行不并），
        // 块首插打勾前缀、整块铺灰
        int i = lineCount - 1;
        while (i >= 0) {
            // 可发动背景呼吸块先于 mark==0 短路判定（呼吸段不再写 mark，若放在短路之后将成为
            // 永不执行的死代码——此前「任何模式都不发光」的根因）：整段铺 EffectBgBreathSpan
            // （holo_blue_bright 背景 50%↔20% 透明度呼吸，用户新规格：文字外发光不够明显），
            // 不插前缀不置灰，与已发动块同款自下而上处理互不干扰；glowSide 仅用于同段归属
            // 分块合并（双方同段都可发动时合为一块），不再按半场分色
            // <p>但必须让位给「已发动」（mark!=0）：本卡码的段落被命令/连锁询问登记为可发动后
            // 玩家立刻发动了它，登记簿条目要到下一条命令询问才过期，同一段便同时命中两种状态——
            // 呼吸块在此 continue 会把打勾与置灰整段吞掉，表现为「魔陷发动后①②不打勾」
            //（与发动同时挑效果的永续陷阱尤其明显：候选段落是登记在选项窗那一刻才写入的，
            //  紧接着的 HINT_OPSELECTED 又把它记进账本，两者必然叠在同一段上）
            int gi = paraOf[i];
            if (gi >= 0 && glowSide[i] != 0 && mark[i] == 0) {
                int g = i;
                while (g - 1 >= 0 && glowSide[g - 1] == glowSide[i] && paraOf[g - 1] == gi
                        && mark[g - 1] == 0) g--;
                int gs = lines.get(g)[0], ge = lines.get(i)[1];
                if (gs < ge) {
                    sb.setSpan(new EffectBgBreathSpan(COLOR_ACTIVATABLE_BG), gs, ge,
                            SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                i = g - 1;
                continue;
            }
            if (mark[i] == 0) { i--; continue; }
            int paraId = paraOf[i];
            int j = i;
            while (j - 1 >= 0 && mark[j - 1] != 0 && paraId >= 0 && paraOf[j - 1] == paraId) j--;
            int blockStart = lines.get(j)[0];
            int blockEnd = lines.get(i)[1];
            String prefix = iconAvailable ? USED_MARK_PREFIX : "";
            if (!prefix.isEmpty()) sb.insert(blockStart, prefix);
            int contentStart = blockStart + prefix.length();
            int contentEnd = blockEnd + prefix.length();
            if (contentStart < contentEnd) {
                if (iconAvailable) {
                    // 半场区分（用户规格2）：我方发动绿勾、对手发动红勾，同段双方都发动时绿优先
                    sb.setSpan(new ImageSpan(context,
                                    mark[j] == 1 ? R.drawable.ic_effect_used_check_red
                                            : R.drawable.ic_effect_used_check,
                                    ImageSpan.ALIGN_BASELINE),
                            blockStart, blockStart + 1, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                // 用户规格：已发动段整段铺灰，但高亮词（「」/"" 引用文本）的 ForegroundColorSpan
                // 维持原色（白/蓝）——收集范围内已有的前景 span，只在未被覆盖的空隙段铺灰；
                // ClickableSpan/下划线不受影响，高亮词仍可点击查卡
                List<int[]> keeps = new ArrayList<>();
                for (ForegroundColorSpan old : sb.getSpans(contentStart, contentEnd, ForegroundColorSpan.class)) {
                    int s = Math.max(contentStart, sb.getSpanStart(old));
                    int e = Math.min(contentEnd, sb.getSpanEnd(old));
                    if (s < e) keeps.add(new int[]{s, e});
                }
                keeps.sort((a, b) -> a[0] != b[0] ? a[0] - b[0] : a[1] - b[1]);
                int pos = contentStart;
                for (int[] k : keeps) {
                    if (k[0] > pos) markGray(sb, pos, k[0]);
                    if (k[1] > pos) pos = k[1];
                }
                if (pos < contentEnd) markGray(sb, pos, contentEnd);
            }
            i = j - 1;
        }
        return sb;
    }

    /** 已发动段灰色前景 span（与高亮词前景 span 分段互斥，避免整段覆盖改写原色） */
    private static void markGray(SpannableStringBuilder sb, int start, int end) {
        sb.setSpan(new ForegroundColorSpan(COLOR_USED_EFFECT), start, end,
                SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /**
     * 「持续适用中效果」列表行带过来的子句与其段落序（用户新规格）：列表只展携时长语的
     * 那一句，点行进详情后要在完整描述里把同一句铺半透明灰底。随展示卡码生效（见
     * {@link #applyingClauseCode}）：换卡、回卡表展示、普通点卡都不再命中，不需逐入口清除。
     */
    private String applyingClause;
    private int applyingClauseOffset = -1;
    private int applyingClauseCode;

    /** 本次点卡请求与当前展示态高亮是否一致（同卡码下子句与段落序全等才算一致）：
     *  不一致时必须放行重绑，否则同卡另一条目（同段不同句）点下去什么变化都不发 */
    private boolean sameApplyingClause(String clause, int offset, int code) {
        if (code != applyingClauseCode) return false;
        String cur = applyingClause;
        String want = clause == null ? "" : clause;
        return want.equals(cur == null ? "" : cur) && offset == applyingClauseOffset;
    }

    /** 完全匹配段的背底色（用户新规格：半透明灰色）：取已发动置灰同色降到 30% alpha 压在场
     *  面板深色底上成一条柔和灰带，不损害文字可读性，也不改前景色（与已发动置灰/高亮词蓝白色共存）；
     *  「持续适用中效果」列表子句与卡组编辑检索词两处高亮共用同一色 */
    private static final int COLOR_EXACT_MATCH_BG =
            (0x4D << 24) | (YGOUtil.c(R.color.grayDark) & 0x00FFFFFF);

    /**
     * 把列表那一行展示的时长语子句在卡详描述里铺半透明灰底（用户新规格）：
     * <p><b>只铺完全匹配的文本</b>（与 {@code CardDetailBase.highlightKeywordBackground} 的
     * cardsearcher 同口径）：先按整行原文定位；整行找不到时按空格拆回各句逐个定位——解算器
     * 把同段多个适用句以空格拼成一行（召唤誓约行同款），拼后的整串在描述里不连续，
     * 但每一小句各自都是描述里的原文。两档都不中即不铺（绝不为“至少亮点什么”而把整段
     * 涂上——那会把列表里没有的文字也染上背景，用户反馈的错高亮就是这么来的）。
     * <p>在 {@link #markUsedEffects} 之后执行：那里会插打勾前缀改变偏移，故一律在最终文本上
     * 重新定位，不拿描述下标。后台线程执行，只读写 span 不触视图。
     */
    private CharSequence applyApplyingClauseHighlight(CharSequence styled) {
        String clause = applyingClause;
        if (clause == null || clause.isEmpty() || styled == null
                || currentCardCode != applyingClauseCode) {
            return styled;
        }
        SpannableStringBuilder sb = styled instanceof SpannableStringBuilder
                ? (SpannableStringBuilder) styled : new SpannableStringBuilder(styled);
        String shown = sb.toString();
        int painted = paintSpanAt(sb, shown, clause, Gravity.LEFT);
        if (painted == 0) {
            // 一行可能拼了多句（空格为解算器的拼接符）：逐句各自完全匹配后铺设
            for (String part : clause.split("\\s+")) {
                String sPart = part.trim();
                // 短于 6 字的片段极易命中描述里同形的零碎词，宁可不铺
                if (sPart.length() < 6) continue;
                painted += paintSpanAt(sb, shown, sPart, Gravity.LEFT);
            }
        }
        if (painted == 0) {
            Log.d(EffectActivatableHints.MARK_TAG, "clause-bg miss code=" + currentCardCode
                    + " offset=" + applyingClauseOffset + " clause=" + clause);
            return styled;
        }
        Log.d(EffectActivatableHints.MARK_TAG, "clause-bg code=" + currentCardCode
                + " spans=" + painted + " len=" + clause.length());
        return sb;
    }

    /** 把一段原文在文本里的每一处完全匹配都铺上灰底（不做任何模糊/部分匹配） */
    private static int paintSpanAt(SpannableStringBuilder sb, String shown, String needle,
                                   int horizontalGravity) {
        int n = needle.length();
        if (n == 0) return 0;
        int painted = 0;
        int from = 0, at;
        while ((at = shown.indexOf(needle, from)) >= 0) {
            if (paintClauseSpan(sb, at, at + n, horizontalGravity) == 0) break;
            painted++;
            from = at + n;
        }
        return painted;
    }

    /**
     * 卡组编辑当前的检索分词（UI 线程现取，取不到供体/非卡组编辑态即空表）：切词复用
     * 卡组筛选同一实现 {@code CardSearcherManagerBase.splitKeywordTerms}（已小写归一），
     * 保证铺色的就是筛选真正命中的那些字。
     */
    private List<String> keywordTerms() {
        Supplier<String> src = keywordSource;
        if (src == null) return Collections.emptyList();
        String raw;
        try {
            raw = src.get();
        } catch (RuntimeException bad) {
            return Collections.emptyList();
        }
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String term : CardSearcherManagerBase.splitKeywordTerms(raw)) {
            if (term == null || term.length() < 2) continue;
            // 排除项 -xx 与串名项 @字段 不是要在文本里铺色的字（与 matchesKeywordTerms 同取舍）；
            // 去前缀后仍不够两字的同样不铺，避免单字命中整屏
            if (term.startsWith("-")) continue;
            String body = term.startsWith("@") ? term.substring(1) : term;
            if (body.length() < 2) continue;
            out.add(body);
        }
        return out;
    }

    /**
     * 给文本里与检索词完全匹配的每一段铺半透明灰底（用户新规格：卡组编辑卡名/描述与
     * cardsearcher 同款）：比较不区分大小写（卡组筛选命中也是 lower-case contains）。
     * <p>小写化后长度变了（个别变音符号）时不敢拿小写下标回原句取值，本段文本直接放弃铺色，
     * 以免坐标落在错位的位置上。
     */
    private static CharSequence paintKeywordMatches(CharSequence src, List<String> terms) {
        // 卡详描述恒左对齐（tv_card_desc 未设 gravity）
        return paintKeywordMatches(src, terms, Gravity.LEFT);
    }

    /** 同上的带对齐版本：居中/靠右的 TextView（卡名 gravity=center）要按行盒内对齐偏移铺色 */
    private static CharSequence paintKeywordMatches(CharSequence src, List<String> terms,
                                                    int horizontalGravity) {
        if (src == null || terms == null || terms.isEmpty()) return src;
        String text = src.toString();
        String low = text.toLowerCase(Locale.ROOT);
        if (low.length() != text.length()) return src;
        SpannableStringBuilder sb = src instanceof SpannableStringBuilder
                ? (SpannableStringBuilder) src : new SpannableStringBuilder(src);
        int painted = 0;
        for (String term : terms) {
            painted += paintSpanAt(sb, low, term, horizontalGravity);
        }
        return painted == 0 ? src : sb;
    }

    /** 重载：按当时供体取词后铺色（卡名绑定在主线程同步走本路，描述在后台线程用上面的列表版） */
    private CharSequence paintKeywordMatches(CharSequence src) {
        // 卡名 TextView 居中/靠右对齐时，行盒内文本整体右移，高亮要跟着补对齐偏移
        return paintKeywordMatches(src, keywordTerms(), nameHorizontalGravity());
    }

    /** 卡名 TextView 的水平对齐（gravity 的 HORIZONTAL_GRAVITY_MASK，缺省按左对齐） */
    private int nameHorizontalGravity() {
        if (tvCardName == null) return Gravity.LEFT;
        int h = tvCardName.getGravity() & Gravity.HORIZONTAL_GRAVITY_MASK;
        return h == 0 ? Gravity.LEFT : h;
    }

    /** 给一段完全匹配区间铺灰底（区间非法、越界或空段时计 0，调用方据此退级） */
    private static int paintClauseSpan(SpannableStringBuilder sb, int start, int end,
                                       int horizontalGravity) {
        if (start < 0 || end <= start || end > sb.length()) return 0;
        sb.setSpan(new ClauseBgSpan(COLOR_EXACT_MATCH_BG, horizontalGravity), start, end,
                SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE);
        return 1;
    }

    /** 可发动效果段落背景呼吸基色（用户新规格：柔和向外渐变透明的荧光绿晕染，不再按
     *  半场分色；询问卡是否发动/是否连锁带呼吸点的卡与命令绿点同源登记，
     *  点击同样命中本色呼吸段） */
    private static final int COLOR_ACTIVATABLE_BG = YGOUtil.c(R.color.holo_green_bright);

    /** 把某半场可发动的效果段落文档序整段记入呼吸归属数组（1=对方 2=我方，同段双发取
     *  较大值）；归属值不再决定颜色（双方同款背景呼吸），仅用于呼吸块合并判定；
     *  只认序号段落（paraOf>=0），背景/限制行不参与 */
    private static void markGlowParagraphs(int[] glowSide, int[] paraOf, int lineCount,
                                           List<Integer> offsets, int val) {
        if (offsets == null || offsets.isEmpty()) return;
        for (int off : offsets) {
            for (int li = 0; li < lineCount; li++) {
                if (paraOf[li] == off) glowSide[li] = Math.max(glowSide[li], val);
            }
        }
    }

    /** 背景呼吸角速度：比卡角呼吸绿点
     *  （CardOverlayRenderer.ACT_DOT_BREATH_RAD_PER_MS=0.006）慢 2 倍的正弦，周期≈2.1s */
    private static final double GLOW_BREATH_RAD_PER_MS = 0.003;
    /** 呼吸驱动帧间隔：周期≈2.1s 下 50ms/帧足够平滑，非呼吸期不跑帧 */
    private static final long GLOW_BREATH_FRAME_MS = 50L;

    /** 可发动效果段落背景呼吸 span（用户新规格2：取代硬边 bgColor 矩形——直角背景不好看，
     *  改画柔和向外渐变透明的 holo_green_bright 晕染，透明度 10%(0x1A)↔30%(0x4D) 交替）：
     *  实现 {@link LineBackgroundSpan}，按 span 在行内的子段坐标画两端渐隐的胶囊圆角矩形
     *  （水平 LinearGradient 外缘渐透，圆角半径取行高一半，无直角）。
     *  <p>平台签名差异（看不见的根因）：API 35 起接口只有带 baseline 的 11 参方法且 StaticLayout
     *  传入的 text 为原始文本 CharSequence（不再是旧版的 Layout 自身）；旧运行时（API<35）接口
     *  则只有 10 参抽象方法——只实现其中一个会分别在新版不绘制（instanceof Layout 早退）/旧版
     *  AbstractMethodError，故两个重载都写并共享同一段自适应绘制逻辑（10 参版在 compileSdk 35
     *  下不存在不可标 @Override，靠运行时签名分派）。两条路径都经 {@link #lineSpanSegment} 取
     *  span 在本行内的精确区间（旧版取 Layout 字级坐标，新版用画笔量行首→交点字宽），不再按
     *  整行铺设；相位取 uptimeMillis 现算，由 {@link #glowBreathTick} 周期性重 setText 驱动刷新
     *  （TextView 缓存 Layout，单纯 invalidate 不会重跑绘背景）；与高亮词前景 span/下划线/点击
     *  span 叠加共存 */
    private static final class EffectBgBreathSpan implements LineBackgroundSpan {
        private final int rgb;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        EffectBgBreathSpan(int argb) { this.rgb = argb & 0x00FFFFFF; }

        /** API 35+ 新签名（compileSdk 35 接口中唯一的抽象方法） */
        @Override
        public void drawBackground(Canvas c, Paint p, int left, int right, int top, int bottom,
                                   int baseline, CharSequence text, int start, int end, int lnum) {
            drawBreath(c, p, left, right, top, bottom, text, start, end);
        }

        /** API<35 旧签名：该运行时接口只有这个 10 参抽象方法；在 compileSdk 35 上非接口方法，
         *  故不加 @Override，按方法签名参与虚分派，旧机 StaticLayout 调用时命中本方法 */
        public void drawBackground(Canvas c, Paint p, int left, int right, int top, int bottom,
                                   CharSequence text, int start, int end, int lnum) {
            drawBreath(c, p, left, right, top, bottom, text, start, end);
        }

        private void drawBreath(Canvas c, Paint p, int left, int right, int top, int bottom,
                                CharSequence text, int start, int end) {
            // 呼吸段只用于卡详描述，恒左对齐
            float[] seg = lineSpanSegment(this, left, right, text, start, end, p, Gravity.LEFT);
            if (seg == null) return;
            float sx = seg[2], ex = seg[3];
            float p0 = 0.5f + 0.5f * (float) Math.sin(
                    (double) android.os.SystemClock.uptimeMillis() * GLOW_BREATH_RAD_PER_MS);
            int a = (int) (0x1A + 0x33 * p0); // alpha ≈10%..30% 随相位循环
            float pad = (bottom - top) * 0.10f;
            float y0 = top - pad, y1 = bottom + pad;
            float rad = Math.min((y1 - y0) * 0.5f, (ex - sx) * 0.5f);
            paint.setShader(new LinearGradient(sx, 0f, ex, 0f,
                    new int[]{rgb, (a << 24) | rgb, (a << 24) | rgb, rgb},
                    new float[]{0f, 0.10f, 0.90f, 1f}, Shader.TileMode.CLAMP));
            c.drawRoundRect(sx, y0, ex, y1, rad, rad, paint);
            paint.setShader(null);
        }
    }

    /**
     * LineBackgroundSpan 通用取段（{@link EffectBgBreathSpan} 与 {@link ClauseBgSpan} 共用同一套
     * 平台差异处理）：把本 span 与该行区间的交集换算成水平坐标。
     * <p>旧运行时（API&lt;35）传入的 text 是 Layout 自身，用 getPrimaryHorizontal 取字级坐标；
     * API 35+ 传入原始文本，拿不到 Layout，就用本行 start..end 加上画笔量「行首→交点」的字宽
     * 换算同样的区间（绝不退成整行 left..right：那会把一行里没命中的文字也染上背景）。
     *
     * @return {@code {s, e, sx, ex}}，与本行无有效交集时 null
     */
    private static float[] lineSpanSegment(Object span, int left, int right, CharSequence text,
                                           int start, int end, Paint p, int horizontalGravity) {
        Layout layout = (text instanceof Layout) ? (Layout) text : null;
        CharSequence buf = layout != null ? layout.getText() : text;
        if (!(buf instanceof android.text.Spanned)) return null;
        android.text.Spanned sp = (android.text.Spanned) buf;
        int ss = sp.getSpanStart(span), se = sp.getSpanEnd(span);
        int s, e;
        if (ss >= 0 && se > ss) {
            s = Math.max(start, ss);
            e = Math.min(end, se);
        } else {
            // 查不到自身区间（平台副本异常等边角）：drawBackground 被调到本行本身即说明
            // span 与该行相交，按整行区间铺设，不让定位失败导致整体不可见
            s = start;
            e = end;
        }
        if (s >= e) return null;
        float sx = left, ex = right;
        if (layout != null) {
            try {
                float xs = layout.getPrimaryHorizontal(s);
                float xe = layout.getPrimaryHorizontal(Math.max(s, e - 1));
                if (xe > xs + 0.5f) {
                    // 末字符右缘：再加一个字宽估计，不超出本行右界
                    xe = Math.min(xe + p.measureText(buf.subSequence(Math.max(s, e - 1), e).toString()), right);
                }
                if (xe > xs) { sx = xs; ex = xe; }
            } catch (RuntimeException bad) {
                sx = left;
                ex = right;
            }
        } else {
            // API 35+ 拿不到 Layout，但本行区间 start..end 与原文都在手：用画笔量「行首→交点」
            // 的字宽就能得与旧版字级坐标等价的精确区间。不能退成 left..right——那是整行宽度，
            // 一个词的高亮会把整行/整段都染上背景（用户反馈的错高亮就是这么来的）
            try {
                int cap = Math.min(e, buf.length());
                if (cap > s) {
                    // 新回调给的 left..right 恒为整个布局 0..width（Layout#drawBackground 明确
                    // “LineBackgroundSpans know nothing about the alignment”）：居中/靠右的文本
                    // 实际起点在行盒内整体右移，必须按整行宽度补上对齐偏移，否则卡名这类居中
                    // 行的关键词底色会整体偏左，与字面位置对不上
                    float lineWidth = p.measureText(buf, start, Math.min(end, buf.length()));
                    float alignOffset = horizontalAlignOffset(left, right, lineWidth, horizontalGravity);
                    float offS = s > start ? p.measureText(buf, start, s) : 0f;
                    float offE = p.measureText(buf, start, cap);
                    if (offE > offS) {
                        sx = left + alignOffset + offS;
                        ex = Math.min(right, left + alignOffset + offE);
                    }
                }
            } catch (RuntimeException bad) {
                sx = left;
                ex = right;
            }
        }
        if (ex <= sx) return null;
        return new float[]{s, e, sx, ex};
    }

    /**
     * 行盒内文本起点的水平对齐偏移：Layout 交给 LineBackgroundSpan 的 left..right 是整个布局宽
     * （0..width），文本按 TextView 的 gravity 在行盒内居中/靠右时整体右移这么多。只有新版回调
     * （拿不到 Layout）需要它；旧版回调走 {@code Layout#getPrimaryHorizontal} 本身就是对齐后的
     * 绝对坐标，不得再加。
     */
    private static float horizontalAlignOffset(int left, int right, float lineWidth,
                                               int horizontalGravity) {
        float extra = (right - left) - lineWidth;
        if (extra <= 0f) return 0f;
        if (horizontalGravity == Gravity.CENTER_HORIZONTAL) return extra / 2f;
        if (horizontalGravity == Gravity.RIGHT) return extra;
        return 0f;
    }

    /**
     * 卡详里「完全匹配文本」的静态背景 span（用户新规格：半透明灰色底）——两处使用：
     * 「持续适用中效果」列表子句在描述里的定位，与卡组编辑检索词在卡名/描述里的定位。
     * 与 {@link EffectBgBreathSpan} 共用 {@link #lineSpanSegment} 取段，但不呼吸、不渐变、
     * 固定 alpha，且按用户新规格画**直角**矩形（呼吸背景仍保持胶囊渐隐）。
     * <p>为何单列一类而不复用呼吸 span：呼吸驱动环（{@link #glowBreathTick}）按文本里是否存在
     * {@code EffectBgBreathSpan} 决定是否继续每 50ms 重建 Layout，混用会让一条静态高亮把
     * 重建环永久拖着跑。
     */
    private static final class ClauseBgSpan implements LineBackgroundSpan {
        private final int argb;
        /** 宿主 TextView 的水平对齐（gravity 的 HORIZONTAL_GRAVITY_MASK）：居中/靠右时补对齐偏移 */
        private final int horizontalGravity;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ClauseBgSpan(int argb, int horizontalGravity) {
            this.argb = argb;
            this.horizontalGravity = horizontalGravity;
        }

        /** API 35+ 新签名（compileSdk 35 接口中唯一的抽象方法） */
        @Override
        public void drawBackground(Canvas c, Paint p, int left, int right, int top, int bottom,
                                   int baseline, CharSequence text, int start, int end, int lnum) {
            drawFill(c, p, left, right, top, bottom, text, start, end);
        }

        /** API<35 旧签名：该运行时接口只有这个 10 参抽象方法；在 compileSdk 35 上非接口方法，
         *  故不加 @Override，按方法签名参与虚分派 */
        public void drawBackground(Canvas c, Paint p, int left, int right, int top, int bottom,
                                   CharSequence text, int start, int end, int lnum) {
            drawFill(c, p, left, right, top, bottom, text, start, end);
        }

        private void drawFill(Canvas c, Paint p, int left, int right, int top, int bottom,
                              CharSequence text, int start, int end) {
            float[] seg = lineSpanSegment(this, left, right, text, start, end, p, horizontalGravity);
            if (seg == null) return;
            // 上下与左右各外扩一点留白（用户新规格：不再要求胶囊形，灰底直接直角），
            // 仍夹在本行 left..right 内，不得因为留白而盖到同列前后的其它文字上
            float pad = (bottom - top) * 0.10f;
            float sx = Math.max(left, seg[2] - pad);
            float ex = Math.min(right, seg[3] + pad);
            if (ex <= sx) return;
            paint.setColor(argb);
            paint.setShader(null);
            c.drawRect(sx, top - pad, ex, bottom + pad, paint);
        }
    }

    /** 呼吸驱动环：呼吸段存在时每 50ms 重建一次文本（span 集合原样携带，Layout 重建重跑
     *  绘背景刷新相位）；呼吸段过期（命令清空/换卡/切卡详）时自动停环，
     *  不留持续重绘开销 */
    private final Runnable glowBreathTick = new Runnable() {
        @Override
        public void run() {
            if (tvCardDesc == null) return;
            // 多语言 tab 非主语言：描述为无呼吸 span 的纯文本，不重建（选回主语言后由
            // rebindShownLanguageTexts 重新启环）
            if (!isMainLang()) return;
            CharSequence t = tvCardDesc.getText();
            if (!(t instanceof android.text.Spanned)
                    || ((android.text.Spanned) t).getSpans(0, t.length(), EffectBgBreathSpan.class).length == 0) {
                return;
            }
            // 长按选中文本期间跳过重建（用户规格：卡详全部文字可长按选中；setText 会清空
            // 选区打断复制），选区消失后的下一帧自动恢复呼吸
            if (tvCardDesc.hasSelection()) {
                mainHandler.postDelayed(this, GLOW_BREATH_FRAME_MS);
                return;
            }
            tvCardDesc.setText(new SpannableStringBuilder(t));
            mainHandler.postDelayed(this, GLOW_BREATH_FRAME_MS);
        }
    };

    /** 长按选中描述文本期间暂存的待铺新文本：setText 会清空选区打断复制，
     *  故标记刷新先存下、等选区消失后再落地 */
    private CharSequence pendingDescText;
    /** 暂存文本落地轮询间隔：选择态下复查一次，选毕即铺入并停轮询 */
    private static final long PENDING_DESC_POLL_MS = 100L;
    private final Runnable pendingDescApplyTick = new Runnable() {
        @Override
        public void run() {
            if (tvCardDesc == null || pendingDescText == null) return;
            if (tvCardDesc.hasSelection()) {
                mainHandler.postDelayed(this, PENDING_DESC_POLL_MS);
                return;
            }
            CharSequence text = pendingDescText;
            pendingDescText = null;
            tvCardDesc.setText(text);
            tvCardDesc.setMovementMethod(LinkMovementMethod.getInstance());
        }
    };

    /** 清掉暂存描述文本与落地轮询（换卡/清空面板时调用，防止旧文本事后覆盖新内容） */
    private void clearPendingDescText() {
        pendingDescText = null;
        mainHandler.removeCallbacks(pendingDescApplyTick);
    }

    private void startGlowBreath() {
        mainHandler.removeCallbacks(glowBreathTick);
        mainHandler.post(glowBreathTick);
    }

    private void stopGlowBreath() {
        mainHandler.removeCallbacks(glowBreathTick);
    }

    /** 命中的是效果段内任意行（含续行）则整段标记；背景文本（para -1）仅标记该行。
     *  值语义 1=对方(红勾) 2=我方(绿勾)，双方命中同段时取 max 即绿优先、不降级 */
    private static void markParagraph(int[] mark, int[] paraOf, int lineIdx, int val) {
        if (paraOf[lineIdx] < 0) {
            mark[lineIdx] = Math.max(mark[lineIdx], val);
            return;
        }
        for (int i = 0; i < mark.length; i++) {
            if (paraOf[i] == paraOf[lineIdx]) mark[i] = Math.max(mark[i], val);
        }
    }

    // 「决斗中只能使用1次」条款关键词与判定已随分段规则一并迁入 EffectParagraphs
    //（isPerDuel），此处不再重复维护两套关键词表。

    /** 汇总标记所需的「已发动」段落引用候选：descHints（CHINT 持续提示，属当前展示卡半场，
     *  回合取当前恒可见）与账本按半场过滤的发动记录（side=-1 取双方）合并；每条记录以展示
     *  卡码重建完整字符串 id code*16+offset（供 getDesc 文本匹配与锚点映射） */
    private static List<EffectRef> collectEffectRefs(int code, Card cardData, int side, ClientCard cc) {
        List<EffectRef> refs = new ArrayList<>();
        if (cc != null && !cc.descHints.isEmpty()) {
            int cur = EffectActivationLedger.getCurrentTurn();
            // 半场以展示态 side 为准（视角切换后 cc.controler 对临时卡可能过期）；
            // side=-1（纯卡表无归属）时 descHints 无法判侧，退回卡片自身 controler
            int hintSide = side >= 0 ? side : (cc.controler == 1 ? 1 : 0);
            for (Integer id : cc.descHints.keySet()) {
                long uid = id & 0xFFFFFFFFL;
                if (uid <= 0x7fffffffL) refs.add(new EffectRef(id, hintSide, cur));
            }
        }
        long base = (long) code * 16;
        for (EffectActivationLedger.Activation a : EffectActivationLedger.activationsFor(code, cardData.Alias, side)) {
            long uid = base + a.offset;
            if (uid <= 0x7fffffffL) refs.add(new EffectRef((int) uid, a.side, a.turn));
        }
        return refs;
    }

    /** 标记候选引用：完整字符串 id + 发动半场（0=我方绿勾/1=对方红勾）+ 发动回合（回合门控基准） */
    private static final class EffectRef {
        final int id;
        final int side;
        final int turn;
        EffectRef(int id, int side, int turn) {
            this.id = id;
            this.side = side;
            this.turn = turn;
        }
    }

    /** 引擎派发线程在发动登记/回合轮转/开局胜负清零、可发动登记簿登记/清空后回调
     *  （经 CardDetailPanel.refreshCardDetailMarks 进入）：主线程重绑正在展示卡的描述
     *  标记（用户规格1：本回合发动无需重新点卡即时刷新；新规格3：可发动段落出现/过期
     *  同样即时刷新） */
    static void notifyLedgerChanged() {
        final CardInfoBinder b = sActiveBinder;
        if (b == null) return;
        b.mainHandler.post(b::scheduleMarksRefresh);
    }

    /** 效果发动/登记专用的门控刷新（用户规格2：不同卡码的卡发动不打扰面板）：仅当相关卡码与
     *  正在展示卡同码、或互为异画/同名 alias（两码共用效果段落与账本镜像）时才重绑 */
    static void notifyLedgerChanged(int activatedCode) {
        final CardInfoBinder b = sActiveBinder;
        if (b == null) return;
        b.mainHandler.post(() -> {
            if (b.affectsShownCard(activatedCode)) b.scheduleMarksRefresh();
        });
    }

    /** 视角切换回调（观战/单人自动翻转/回放交换，用户规格3）：账本与登记簿的 side 语义已随视角
     *  整体对调（swapSides）、场卡 controler 已由 swapField 重算，
     *  展示卡半场取绑定态快照翻转后无条件重绑，绿/红勾随双方互换 */
    static void notifyViewpointSwapped() {
        final CardInfoBinder b = sActiveBinder;
        if (b == null) return;
        b.mainHandler.post(() -> {
            if (b.displayedSide >= 0) b.displayedSide = 1 - b.displayedSide;
            b.refreshShownMarks();
        });
    }

    /** 标记刷新防抖：同一引擎消息段内「先清后登」（clearCommandFlags → 命令解析逐段登记）会
     *  多次触发刷新，40ms 内合并为一次——既不以「已清空未登记」的中间态重绑闪断呼吸，
     *  又避免每条命令双份后台重建开销 */
    private final Runnable marksRefreshTick = this::refreshShownMarks;

    private void scheduleMarksRefresh() {
        mainHandler.removeCallbacks(marksRefreshTick);
        mainHandler.postDelayed(marksRefreshTick, 40L);
    }

    /** 发动卡码是否与正在展示卡相关：同码直接相关；异画卡与本卡共用效果段落编号和
     *  账本 alias 镜像，任一方向 alias 指向展示卡码也相关 */
    private boolean affectsShownCard(int code) {
        int cur = currentCardCode;
        if (cur <= 0 || code <= 0) return false;
        if (code == cur) return true;
        Card shown = currentDisplayCard;
        if (shown != null && shown.Alias > 0 && shown.Alias == code) return true;
        Card other = DataManager.get().getCardManager().getCard(code);
        return other != null && other.Alias > 0 && other.Alias == cur;
    }

    /** 重绑当前展示卡描述段落标记（不动其它绑定项与滚动位置）；卡组编辑态/无展示态跳过。
     *  半场取 displayedSide 绑定态快照而非重读 cc.controler：临时卡（列表重建）不在场卡
     *  容器内、swapField 不会翻转其 controler，而 displayedSide 已随视角切换统一翻转，
     *  场卡/临时卡两条路语义一致（用户规格3） */
    private void refreshShownMarks() {
        if (released) return;
        // 多语言 tab 非主语言：卡详显示纯文本无标记可刷（切回主语言时由
        // rebindShownLanguageTexts 按主语言完整重绑并重算标记）
        if (!isMainLang()) return;
        if (deckCardListHandler != null || currentDisplayCard == null || currentCardCode <= 0) return;
        ClientCard cc = lastShownClientCard != null && lastShownClientCard.displayCode() == currentCardCode
                ? lastShownClientCard : null;
        // plainFirst=false（新规格3）：刷新期间保留旧标记文本，新结果就绪后一次性替换，
        // 命令到达/登记簿清空都不闪白；可发动呼吸仍只走 ClientCard 展示态路径（与
        // showCard 首显同款 cc 门控）：纯卡表展示无归属，不过期询问脏染
        bindCardDesc(currentDisplayCard,
                collectEffectRefs(currentCardCode, currentDisplayCard, displayedSide, cc),
                cc != null ? EffectActivatableHints.offsetsFor(currentCardCode, currentDisplayCard.Alias, 0)
                        : Collections.<Integer>emptyList(),
                cc != null ? EffectActivatableHints.offsetsFor(currentCardCode, currentDisplayCard.Alias, 1)
                        : Collections.<Integer>emptyList(),
                false);
    }

    // 分段行分类辅助（分隔线 / 项目符 / 行首圆圈序号）已迁入 EffectParagraphs，
    // 供卡详标记与持续适用效果提示同源复用。

    /**
     * 将描述中「」、"" 与中文弯引号“”之间的文本渲染为高亮可点击文字（对齐 CardDetail.setHighlightTextWithClickableSpans）：
     * 命中卡集合可查（多于一个、或唯一命中非当前卡）→ holo_blue_bright 蓝色带下划线，点击在
     * layout_game_right 最左侧停靠弹出关键词卡片列表；不可查 → 白色带下划线，点击仅提示已到结尾。
     * <p>弯引号“”（中文卡表里视觉上就是英文双引号引述）单独成对时同样高亮（用户规格：
     * 与 carddetail 一致）；外层已有「」包裹时仍由「」分支整段接管，不重复切分。
     * <p>本方法在后台线程执行（queryable 判定含全卡表扫描），只读写入参局部对象与线程安全
     * 的关键词缓存，不触碰任何视图；解析出的关键词经 {@code outKeywords} 带回主线程。
     */
    private CharSequence buildStyledDesc(String text, Card card, List<String> outKeywords) {
        SpannableString spannableString = new SpannableString(text);
        QuoteType currentQuoteType = QuoteType.NONE;
        Stack<Integer> stack = new Stack<>();
        int start = -1;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (currentQuoteType) {
                case NONE:
                    if (c == '「') {
                        currentQuoteType = QuoteType.ANGLE_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    } else if (c == '"') {
                        currentQuoteType = QuoteType.DOUBLE_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    } else if (c == '\u201c') {
                        // “ （中文弯双引号）：中文卡表里的“英文双引号”引述
                        currentQuoteType = QuoteType.CURLY_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    }
                    break;
                case ANGLE_QUOTE:
                    if (c == '「') {
                        stack.push(i);
                    } else if (c == '」' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            applySpan(spannableString, start, i, quotedText,
                                    KeywordCardListDialog.isQueryable(quotedText, card)
                                            ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            outKeywords.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        }
                    }
                    break;
                case DOUBLE_QUOTE:
                    if (c == '"' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            applySpan(spannableString, start, i, quotedText,
                                    KeywordCardListDialog.isQueryable(quotedText, card)
                                            ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            outKeywords.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        } else {
                            stack.push(i);
                        }
                    }
                    break;
                case CURLY_QUOTE:
                    if (c == '\u201d' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            applySpan(spannableString, start, i, quotedText,
                                    KeywordCardListDialog.isQueryable(quotedText, card)
                                            ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            outKeywords.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        } else {
                            stack.push(i);
                        }
                    }
                    break;
            }
        }
        return spannableString;
    }

    /** 为一段引用文本着色并挂点击：蓝色→点击弹出关键词卡片列表，白色→点击提示已到结尾 */
    private void applySpan(SpannableString spannableString, int start, int end, String keyword, int color) {
        spannableString.setSpan(new ForegroundColorSpan(color), start, end, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
        spannableString.setSpan(new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                if (color != Color.WHITE) {
                    openKeywordList(keyword);
                } else if (context != null) {
                    YGOUtil.show(context.getString(R.string.searchresult) + context.getString(R.string.already_end));
                }
            }

            @Override
            public void updateDrawState(TextPaint ds) {
                ds.setUnderlineText(true);
            }
        }, start, end, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** 在 layout_game_right 最左侧停靠显示命中该关键词的卡片纵向列表（复用卡组编辑搜索结果同款 adapter） */
    private void openKeywordList(String keyword) {
        // 卡组编辑模式：点高亮词直接作用到卡组搜索列表（填入检索词并搜索），不弹关键词卡片列表弹窗
        if (deckKeywordNavigator != null) {
            deckKeywordNavigator.onKeywordClick(keyword);
            return;
        }
        if (context == null || anchor == null) return;
        List<Card> cards = KeywordCardListDialog.queryCardsByKeyword(keyword);
        // 排序与卡组编辑搜索结果同源：怪兽(通常→效果→仪式→融合→同调→超量→连接)→魔法→陷阱，
        // 复用 CardSearcherManager 默认比较器，使玩家对两处排序逻辑有一致的亲和力
        Collections.sort(cards, CardSearcherManager.defaultSearchComparator());
        if (keywordDialog != null) keywordDialog.dismiss();
        // 条目点击刷新左侧详情面板（this::showCard），弹窗保持打开以便继续链式点关键词
        keywordDialog = new KeywordCardListDialog(context, imageLoader, anchor, cards, keyword, this::showCard);
        // 用户新规格：本弹窗在展示哪些关键词的结果，点列表卡进详情时就把那些词（多个词空格
        // 分隔）完全一致的卡名/描述文字铺灰底；面板收口即摘除
        attachDialogKeyword(keyword);
        keywordDialog.setOnDismissListener(this::detachDialogKeyword);
        keywordDialog.show();
    }

    /**
     * 停用聊天后决斗内检索的展示入口（聊天输入框转作关键词检索框，输入法点发送触达）：
     * 切词与命中规则与卡组编辑同源（空格分词、{@code @+}字段、{@code -} 排除、卡名/描述/卡码
     * 包含），结果用既有关键词卡片列表弹窗显示，标题为整串查询词，条目点击仍刷新左侧卡详。
     */
    void showKeywordSearchResult(String keywords) {
        final String query = keywords == null ? "" : keywords.trim();
        if (query.isEmpty() || context == null || released || executorService.isShutdown()) return;
        // 全卡表扫描放后台线程（与卡组编辑检索一致），回主线程时按当时的 anchor 建弹窗，
        // 避免旋转重建后拿着旧视图的 window token 弹窗
        executorService.execute(() -> {
            List<Card> cards = CardSearcherManager.searchCardsByKeywords(query);
            mainHandler.post(() -> {
                if (released || context == null || anchor == null) return;
                if (keywordDialog != null) keywordDialog.dismiss();
                keywordDialog = new KeywordCardListDialog(context, imageLoader, anchor, cards, query, this::showCard);
                // 同样把整串查询词（可多个，空格分隔）挂为高亮词源，面板收口即摘
                attachDialogKeyword(query);
                keywordDialog.setOnDismissListener(this::detachDialogKeyword);
                keywordDialog.show();
            });
        });
    }

    /** 关闭关键词卡片列表弹窗（切换/隐藏卡详时调用，避免残留遮挡） */
    private void dismissKeywordDialog() {
        if (keywordDialog != null) {
            keywordDialog.dismiss();
            keywordDialog = null;
        }
        detachDialogKeyword();
    }

    /**
     * 弹窗在展示某个关键词/检索串的结果时挂上词源（用户新规格）：之后的卡详绑定（点列表卡、
     * 链式点高亮词）都在卡名与描述里给完全一致的词铺半透明灰底。
     * <p>卡组编辑态不接手：那里已由 DeckEditorManager 注入实时读搜索框的供体，
     * 盖成定值反而会让玩家改词后高亮停在旧词。
     */
    private void attachDialogKeyword(String query) {
        if (deckKeywordNavigator != null) return;
        final String raw = query == null ? "" : query;
        keywordSource = () -> raw;
        dialogKeywordOwned = true;
    }

    /** 收口摘除：只摘本弹窗挂上去的那份（卡组编辑器的供体不归它管） */
    private void detachDialogKeyword() {
        if (!dialogKeywordOwned) return;
        keywordSource = null;
        dialogKeywordOwned = false;
    }

    /**
     * 同步版本：用于不需要异步处理的场景（如旋转重建时）
     */
    private void checkRelatedCardsSync(Card cardData) {
        lastRelatedCards = relatedCards(cardData);
        updateRelatedButtonVisibility();
    }

    // === 关联卡片（参考 CardDetail.relatedCards / relatable / btn_related） ===

    /** 清理关联卡状态并隐藏关联卡片按钮（无当前卡/默认态/未知卡时） */
    private void resetRelatedState() {
        // 代际自增：作废在途的后台高亮/关联卡任务，防止过期结果覆盖默认态
        bindGen++;
        spanStringList.clear();
        lastRelatedCards = Collections.emptyList();
        relatedLoadedCode = -1;
        updateRelatedButtonVisibility();
        updateFavoriteButtonState();
    }

    /** 仅当前展示卡存在关联卡时显示按钮；无当前卡/未知卡/无关联卡时 INVISIBLE（用户规格：
     *  不再 GONE——按钮居于卡名行最右侧不影响测高，但部分布局变体下显隐切换仍会牵动
     *  下方描述区高度，恒定占位可避免逐卡跳动） */
    private void updateRelatedButtonVisibility() {
        if (btnRelatedCards == null) return;
        boolean show = currentDisplayCard != null && !lastRelatedCards.isEmpty();
        btnRelatedCards.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
    }

    /** 收藏按钮显隐与选中态随当前展示卡刷新：仅有效卡片详情展示中才 VISIBLE；
     *  卡背默认态/未知卡（卡码<=0）/面板清空隐藏时 INVISIBLE 占位（不牵动卡名行布局） */
    private void updateFavoriteButtonState() {
        if (btnFavorite == null) return;
        int code = currentCardCode;
        boolean show = code > 0 && currentDisplayCard != null;
        btnFavorite.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
        btnFavorite.setSelected(show && CardFavorites.get().hasCard(code));
    }

    /** 收藏按钮点击入口：对当前展示卡添加/取消收藏并同步星标选中态（对齐 CardDetail.doMyFavorites） */
    void toggleFavorite() {
        int code = currentCardCode;
        if (code <= 0) return;
        boolean added = CardFavorites.get().toggle(code);
        if (btnFavorite != null) btnFavorite.setSelected(added);
    }

    /** 关联卡片按钮点击入口：按当前卡聚合的关联卡列表分流展示（卡组编辑态→搜索结果列表，决斗态→关键词列表弹窗） */
    void showRelatedCards() {
        if (currentDisplayCard == null) return;
        if (lastRelatedCards.isEmpty()) {
            // 无关联卡：与描述里不可查高亮词点击保持一致的提示，不硬编码文案
            if (context != null) {
                YGOUtil.show(context.getString(R.string.searchresult)
                        + context.getString(R.string.already_end));
            }
            return;
        }
        if (deckCardListHandler != null) {
            // 卡组编辑态：关联卡列表直接呈现到卡组搜索结果列表，不另弹弹窗
            deckCardListHandler.onShowCardList(new ArrayList<>(lastRelatedCards));
            return;
        }
        if (context == null || anchor == null) return;
        List<Card> cards = new ArrayList<>(lastRelatedCards);
        // 排序与卡组编辑搜索结果同源，使两处观感一致
        Collections.sort(cards, CardSearcherManager.defaultSearchComparator());
        if (keywordDialog != null) keywordDialog.dismiss();
        // 关联卡列表的标题是固定文案而不是检索词，不带关键词高亮：摘除上一面板可能挂着的词源
        detachDialogKeyword();
        // 条目点击刷新左侧详情面板（this::showCard），弹窗保持打开以便继续链式查看
        String title = context.getString(R.string.card_related);
        keywordDialog = new KeywordCardListDialog(context, imageLoader, anchor, cards, title, this::showCard);
        keywordDialog.show();
    }

    /**
     * 计算与给定卡片关联的卡片集合（对齐 {@code CardDetail.relatedCards}）：
     * 卡名/描述包含当前卡名、与当前卡同字段、与描述关键词完全一致（卡名或「」/""引文）的卡，
     * 排除与当前卡同名的自身，结果去重。
     * <p>主线程兼容入口：对共享的 spanStringList 先做快照再扫描，避免与后台读并发。
     */
    private List<Card> relatedCards(Card cardInfo) {
        return relatedCards(cardInfo, new ArrayList<>(spanStringList));
    }

    /**
     * 关联卡计算（后台线程入口）：关键词列表以参数快照传入，不再跨线程读写共享的
     * spanStringList（旧实现后台 new ArrayList<>(spanStringList) 与主线程 clear/add
     * 并发，存在 ConcurrentModificationException 与读到半更新列表的问题）。
     */
    private List<Card> relatedCards(Card cardInfo, List<String> highlightedTexts) {
        if (cardInfo == null) return Collections.emptyList();
        SparseArray<Card> cards = DataManager.get().getCardManager().getAllCards();
        if (cards == null) return Collections.emptyList();
        Set<Card> matchingCards = new HashSet<>();
        Set<Long> cardInfoSetCodes = new HashSet<>();
        for (long setCode : cardInfo.getSetCode()) {
            if (setCode != 0) cardInfoSetCodes.add(setCode);
        }
        for (int i = 0; i < cards.size(); i++) {
            Card card = cards.valueAt(i);
            if (card.Name == null || card.Desc == null) continue;
            // 卡名或描述包含当前卡名
            if (!card.Name.equals(cardInfo.Name)) {
                if (card.Name.contains(cardInfo.Name) || card.Desc.contains(cardInfo.Name)) {
                    matchingCards.add(card);
                }
            }
            // 与当前卡有相同字段
            for (long setCode : card.getSetCode()) {
                if (cardInfoSetCodes.contains(setCode) && !card.Name.equals(cardInfo.Name)) {
                    matchingCards.add(card);
                }
            }
            // 与描述关键词完全一致（卡名相等或作为引文出现）视为关联卡
            for (String keyword : highlightedTexts) {
                boolean nameMatch = card.Name.equals(keyword);
                boolean descMatch = card.Desc.contains("\u300c" + keyword + "\u300d")
                        || card.Desc.contains("\"" + keyword + "\"");
                if ((nameMatch || descMatch) && !card.Name.equals(cardInfo.Name)) {
                    matchingCards.add(card);
                }
            }
        }
        return new ArrayList<>(matchingCards);
    }

    // 引用文本解析状态（对齐 CardDetail.QuoteType）
    private enum QuoteType {NONE, DOUBLE_QUOTE, ANGLE_QUOTE, CURLY_QUOTE}

    private Bitmap getCoverBitmap(boolean opponent) {
        // 对齐 TextureLoader.getCardCover(opponent)：tCover[0]=cover.jpg、tCover[1]=cover2.jpg，
        // 对方皮肤缺失时回退我方卡背（与桌面版 ImageManager 加载失败时的同构兼容）
        String skin = AppsSettings.get().getCoreSkinPath();
        if (opponent) {
            if (coverBitmapOpp == null || coverBitmapOpp.isRecycled()) {
                File oppFile = new File(skin, "cover2.jpg");
                if (!oppFile.exists()) oppFile = new File(skin, "cover.jpg");
                if (oppFile.exists()) {
                    coverBitmapOpp = BitmapFactory.decodeFile(oppFile.getAbsolutePath());
                }
            }
            return coverBitmapOpp;
        }
        if (coverBitmap == null || coverBitmap.isRecycled()) {
            File coverFile = new File(skin, "cover.jpg");
            if (coverFile.exists()) {
                coverBitmap = BitmapFactory.decodeFile(coverFile.getAbsolutePath());
            }
        }
        return coverBitmap;
    }
}
