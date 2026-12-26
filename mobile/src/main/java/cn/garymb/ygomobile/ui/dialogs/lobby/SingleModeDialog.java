package cn.garymb.ygomobile.ui.dialogs.lobby;
import cn.garymb.ygomobile.ui.dialogs.lobby.CreateHostDialog;
import cn.garymb.ygomobile.ui.dialogs.deck.DeckSelectorDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.PlayerWaitingDialog;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.tabs.TabLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.YGOProActivity;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.network.YGOProtocol;
import cn.garymb.ygomobile.ui.adapters.SimpleListAdapter;
import cn.garymb.ygomobile.ui.adapters.SimpleSpinnerAdapter;
import cn.garymb.ygomobile.ui.adapters.SimpleSpinnerItem;
import cn.garymb.ygomobile.utils.BotUtil;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.DialogWindowHost;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.PuzzleUtil;
import cn.garymb.ygomobile.utils.SharedPreferenceUtil;
import cn.garymb.ygomobile.utils.SafeToast;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.DataManager;
import ocgcore.StringManager;

public class SingleModeDialog {

    private Context context;
    /** 窗口外壳：Dialog 承载（可获焦支持输入法，同时吞掉物理返回键/手势返回不关闭本窗） */
    private DialogWindowHost windowHost;
    // dismiss 闩锁：内部跳转（hideForNavigation）关闭时不上报外部 dismiss 回调，
    // 避免误触发 restoreMainMenu（同 PlayerWaitingDialog/LanModeDialog 模式）
    private boolean suppressDismiss = false;
    private PopupWindow.OnDismissListener externalDismissListener;
    private final PopupWindow.OnDismissListener internalDismissListener = () -> {
        if (suppressDismiss) {
            suppressDismiss = false;
            return;
        }
        if (externalDismissListener != null) externalDismissListener.onDismiss();
    };
    private final StringManager mStringManager = DataManager.get().getStringManager();

    public interface OnSingleModeListener {
        /** 人机建主：duelRule/noCheckDeck/noShuffleDeck 取自人机页设置，duelMode 为协议 mode（0 单局 / 1 比赛 / 2 TAG），
         *  startLP/startHand/drawCount 为开局参数（非法输入由面板回落默认值）；
         *  botCommands/deckFiles 按下标一一对应待拉起的人机席位（TAG 为 3 席，顺序即席位顺序） */
        void onStartBotDuel(List<String> botCommands, List<String> deckFiles,
                            int duelRule, boolean noCheckDeck, boolean noShuffleDeck,
                            int duelMode, int startLP, int startHand, int drawCount);

        void onStartSingleMode(String luaFilePath, boolean noShuffleToDeck);

        /** 纯单人模式(左右互搏)：参数对齐 CreateHostDialog，soloMode 由接收方编码到 mode bit4(0x10)；
         *  hideOpponentInfo = 不自动显示对方卡片信息（本局按当前回合方视角下发局面） */
        void onStartSoloHost(int lflist, int cardAllowed, int modeIdx, int duelRule,
                             int startLP, int startHand, int drawCount, int timeLimit,
                             boolean noCheckDeck, boolean noShuffleDeck, boolean hideOpponentInfo);
    }

    private OnSingleModeListener listener;

    private String selectedDeckPath = "";
    private String selectedDeckCategory = "";
    private String selectedDeckName = "";

    /** TAG 需拉起的 AI 席位数（P2/P3/P4）与对应的列表席位标记 */
    private static final int TAG_BOT_SEATS = 3;
    private static final String[] BOT_SEAT_MARKS = {"②", "③", "④"};
    /** 决斗模式联动初始基本分：TAG 两队四人每人 8000→合计 16000，其余赛型 8000 */
    private static final String TAG_START_LP = "16000";
    private static final String NORMAL_START_LP = "8000";
    /** P2 卡组按钮多行文字的最大/最小字号（sp）：按按钮尺寸自适应缩小，避免长卡组名被截断 */
    private static final float BOT_DECK_TEXT_MAX_SP = 10f;
    private static final float BOT_DECK_TEXT_MIN_SP = 5f;
    /** 人机席位（②③④）逐席选定的卡组：同一 AI 占多席时可各选一套 */
    private final String[] botSeatDeckPaths = {"", "", ""};
    private final String[] botSeatDeckNames = {"", "", ""};
    private final String[] botSeatDeckCategories = {"", "", ""};
    /** P2 卡组按钮当前逐席显示文本（用于尺寸变化时重新适配字号） */
    private final List<String> botDeckButtonLines = new ArrayList<>();
    /** TAG 复选顺序：下标即席位序（0→队友席 P2、1/2→对手席 P3/P4），元素为 botList 下标 */
    private final List<Integer> botSelectionOrder = new ArrayList<>();
    /** 人机列表显示顺序：元素为 botList 原始下标（收藏项按原相对顺序置前，其余保持原顺序） */
    private final List<Integer> botDisplayIndices = new ArrayList<>();
    // show() 中注入的人机页引用，供复选态与席位标记刷新使用
    private List<BotUtil.BotInfo> tagBotList;
    private List<String> tagBotBaseNames;
    private SimpleListAdapter tagBotAdapter;
    /** 人机列表视图：reshow 时据此判断当前是否停在人机页并重排收藏 */
    private ListView tagBotListView;
    /** 当前单选人机的 botList 原始下标（-1 未选）：reshow 重排后据此恢复高亮 */
    private int selectedBotIndex = -1;
    private Button tagBtnSelectDeck;
    private Button tagBtnStart;
    /** 人机信息描述区（规则切换后需按 RefreshBot 口径清空/提示） */
    private TextView tagBotDesc;
    /** 人机页当前选中 duel_rule（1..5）：人机列表按 bot.conf 支持位过滤的键 */
    private int tagCurrentDuelRule = 5;
    /** P2 卡组单元（提示文字 + 按钮）：仅在选中支持自选卡组的人机时整块显示 */
    private View tagBotDeckCell;
    /** 人机列表当前是否处于 TAG 复选态 */
    private boolean tagListMode;
    /** P2 卡组按钮打开的卡组选择子窗：它以独立窗口/父窗 overlay 形式呈现，不随本弹窗关闭与切页
     *  自动收起，须由本引用主动关闭 */
    private DeckSelectorDialog botDeckSelectorDialog;
    /** 本次显示（show/reshow 之间算一次）内是否已把首次手工选择的 P2 卡组写入 lastcategory/lastdeck；
     *  同一次显示内再次改选 P2 卡组只改变 AI 席位卡组，不再覆盖玩家最后使用卡组。 */
    private boolean p2DeckLastDeckSaved;

    public SingleModeDialog(Context context, OnSingleModeListener listener) {
        this.context = context;
        this.listener = listener;
    }

    public void show(View anchorView, List<BotUtil.BotInfo> botList, List<PuzzleUtil.PuzzleInfo> puzzleList) {
        float density = context.getResources().getDisplayMetrics().density;

        // 本弹窗含 Material TabLayout，必须用 Activity（AppCompat）原始 Context 填充：
        // DialogScale.wrap 走 createConfigurationContext 返回的是脱离 AppCompat delegate 的裸
        // ContextImpl，会丢失委派主题/ViewFactory 导致 TabLayout 构造抛 InflateException。
        // 等比缩放改由下方 popupWidth/Height（density×factor）配合布局根 match_parent+weight 实现，
        // 内容随放大后的窗口按比例填满。
        View customView = LayoutInflater.from(context).inflate(R.layout.popup_window_bot_duel, null);

        TabLayout tabLayoutMode = customView.findViewById(R.id.tab_layout_mode);
        View layoutBotPuzzle = customView.findViewById(R.id.layout_bot_puzzle);
        View layoutSolo = customView.findViewById(R.id.layout_solo);

        // 人机/残局共享控件（修改前结构：单一列表 + 右列信息设置，切 tab 靠换 adapter 与可见性 toggling）
        ListView lvBotList = customView.findViewById(R.id.lv_bot_list);
        TextView tvBotDesc = customView.findViewById(R.id.tv_bot_desc);
        TextView tvBotInfoHeader = customView.findViewById(R.id.tv_bot_info_header);
        Button btnSelectDeck = customView.findViewById(R.id.btn_select_deck);
        Spinner spinnerRule = customView.findViewById(R.id.spinner_rule);
        CheckBox chkAiOnlyScissors = customView.findViewById(R.id.chk_ai_only_scissors);
        CheckBox chkNoCheckDeck = customView.findViewById(R.id.chk_no_check_deck);
        CheckBox chkNoShuffleDeck = customView.findViewById(R.id.chk_no_shuffle_deck);
        CheckBox chkReturnToTop = customView.findViewById(R.id.chk_return_to_top);
        // 人机开局参数（仅人机页显示）：初始基本分与 P2 卡组选择同行，初始手卡数与每回合抽卡同行，
        // 决斗模式与规则选择同走行3（残局页只保留行3 的“回卡顶”复选框）
        View layoutBotStartLp = customView.findViewById(R.id.layout_bot_start_lp);
        View layoutBotHandDraw = customView.findViewById(R.id.layout_bot_hand_draw);
        View layoutBotDuelMode = customView.findViewById(R.id.layout_bot_duel_mode);
        View layoutBotRule = customView.findViewById(R.id.layout_bot_rule);
        View layoutBotP2Deck = customView.findViewById(R.id.layout_bot_p2_deck);
        Spinner spinnerBotDuelMode = customView.findViewById(R.id.bot_spinner_duel_mode);
        EditText botEtStartLp = customView.findViewById(R.id.bot_et_start_lp);
        EditText botEtStartHand = customView.findViewById(R.id.bot_et_start_hand);
        EditText botEtDrawCount = customView.findViewById(R.id.bot_et_draw_count);
        // 人机/残局设置项与按钮文字统一复用 gframe 既有系统字符串（对齐 game.cpp tabBot / wSingle）：
        // 1382 人机信息：(tvBotInfoHeader) / 1384 AI只出剪刀(chkBotHand) / 1229 不检查卡组 / 1230 不洗切卡组
        // / 1238 不洗切时回卡组改为回顶端 / 1211 确定(btnStartBot) / 1210 退出(btnBotCancel)
        if (tvBotInfoHeader != null) tvBotInfoHeader.setText(mStringManager.getSystemString(1382, "人机信息："));
        chkAiOnlyScissors.setText(mStringManager.getSystemString(1384, "AI只出剪刀"));
        chkNoCheckDeck.setText(mStringManager.getSystemString(1229, "不检查卡组"));
        chkNoShuffleDeck.setText(mStringManager.getSystemString(1230, "不洗切卡组"));
        // 设置残局模式的 checkbox 文本
        chkReturnToTop.setText(mStringManager.getSystemString(1238, "不洗切时回卡组改为回顶端"));
        Button btnStartBotDuel = customView.findViewById(R.id.btn_start_bot_duel);
        Button btnExitBot = customView.findViewById(R.id.btn_exit_bot);
        btnStartBotDuel.setText(mStringManager.getSystemString(1211, "确定"));
        btnExitBot.setText(mStringManager.getSystemString(1210, "退出"));
        // 参数标签复用 gframe 建主页系统串：1231 初始基本分 / 1232 初始手卡 / 1233 每回合抽卡 /
        // 1227 决斗模式 / 1236 规则；P2 卡组无对应系统串，改走 Android 资源多语言
        setSysText(customView, R.id.bot_tv_start_lp_label, 1231, "初始基本分：");
        setSysText(customView, R.id.bot_tv_start_hand_label, 1232, "初始手卡数：");
        setSysText(customView, R.id.bot_tv_draw_count_label, 1233, "每回合抽卡：");
        setSysText(customView, R.id.bot_tv_duel_mode_label, 1227, "决斗模式：");
        setSysText(customView, R.id.bot_tv_rule_label, 1236, "规则：");
        View tvP2DeckLabel = customView.findViewById(R.id.bot_tv_p2_deck_label);
        if (tvP2DeckLabel instanceof TextView) ((TextView) tvP2DeckLabel).setText(R.string.bot_p2_deck_label);

        // 纯单人模式(左右互搏)控件：布局对齐 CreateHostDialog，去掉 solo 勾选/主机名/主机密
        Spinner soloSpinnerBanlist = customView.findViewById(R.id.solo_spinner_banlist);
        Spinner soloSpinnerRule = customView.findViewById(R.id.solo_spinner_rule);
        Spinner soloSpinnerCardAllowed = customView.findViewById(R.id.solo_spinner_card_allowed);
        Spinner soloSpinnerDuelMode = customView.findViewById(R.id.solo_spinner_duel_mode);
        EditText soloEtStartLp = customView.findViewById(R.id.solo_et_start_lp);
        EditText soloEtStartHand = customView.findViewById(R.id.solo_et_start_hand);
        EditText soloEtDrawCount = customView.findViewById(R.id.solo_et_draw_count);
        CheckBox soloChkNoCheckDeck = customView.findViewById(R.id.solo_chk_no_check_deck);
        CheckBox soloChkNoShuffleDeck = customView.findViewById(R.id.solo_chk_no_shuffle_deck);
        CheckBox soloChkHideOpponentInfo = customView.findViewById(R.id.solo_chk_hide_opponent_info);
        Button soloBtnConfirm = customView.findViewById(R.id.solo_btn_confirm);
        Button soloBtnCancel = customView.findViewById(R.id.solo_btn_cancel);
        applySoloStrings(customView, soloBtnConfirm, soloBtnCancel);

        // 行3 两个下拉统一走 SimpleSpinnerAdapter 同一配置（颜色/下拉背景/字号），保证并列时观感一致
        // 规则三项与桌面 game.cpp cbBotRule 同口径（bot.conf 只声明 3/4/5 三档的 SUPPORT_* 支持位，
        // 大师规则与大师规则2 无任何人机声明支持，故不列入）；选中项 id 即协议 duel_rule，
        // 切换时按支持位重列人机列表（见下方监听，对齐 game.cpp RefreshBot）
        List<SimpleSpinnerItem> ruleItems = new ArrayList<>();
        ruleItems.add(new SimpleSpinnerItem(5, mStringManager.getSystemString(1264, "大师规则（2020）")));
        ruleItems.add(new SimpleSpinnerItem(4, mStringManager.getSystemString(1263, "新大师规则")));
        ruleItems.add(new SimpleSpinnerItem(3, mStringManager.getSystemString(1262, "大师规则3")));

        SimpleSpinnerAdapter ruleAdapter = newBotSpinnerAdapter();
        ruleAdapter.set(ruleItems);
        spinnerRule.setAdapter(ruleAdapter);
        spinnerRule.setSelection(0);
        tagBotDesc = tvBotDesc;
        // 过滤键先与默认选中项（索引0 = duel_rule 5）对齐：首次列表构建（下方 applyBotListSelectMode）就
        // 要用对档，不能等 setSelection 触发的首次回调（那要到首次布局才跑）；监听本身见下方与决斗模式
        // 监听同处（需引用后面才声明的 currentMode/selectedPosition）
        tagCurrentDuelRule = 5;

        // 决斗模式三项与建主页/纯单人页同口径（系统串 1244/1245/1246），选中值即协议 HostInfo.mode
        List<SimpleSpinnerItem> duelModeItems = new ArrayList<>();
        duelModeItems.add(new SimpleSpinnerItem(0, mStringManager.getSystemString(1244, "单局模式")));
        duelModeItems.add(new SimpleSpinnerItem(1, mStringManager.getSystemString(1245, "比赛模式")));
        duelModeItems.add(new SimpleSpinnerItem(2, mStringManager.getSystemString(1246, "TAG")));
        SimpleSpinnerAdapter duelModeAdapter = newBotSpinnerAdapter();
        duelModeAdapter.set(duelModeItems);
        spinnerBotDuelMode.setAdapter(duelModeAdapter);
        spinnerBotDuelMode.setSelection(0);

        // 纯单人页四个下拉复用 CreateHostDialog 的初始化（禁限卡表/规则/卡片允许/决斗模式）
        CreateHostDialog.configureSpinners(context, soloSpinnerBanlist, soloSpinnerRule,
                soloSpinnerCardAllowed, soloSpinnerDuelMode);

        final int[] currentMode = {0};
        final int[] selectedPosition = {-1};

        List<String> botNames = new ArrayList<>();
        for (BotUtil.BotInfo bot : botList) {
            botNames.add(bot.toString());
        }
        List<String> puzzleNames = new ArrayList<>();
        for (PuzzleUtil.PuzzleInfo puzzle : puzzleList) {
            puzzleNames.add(puzzle.toString());
        }

        final SimpleListAdapter botAdapter = new SimpleListAdapter(context);
        botAdapter.set(botNames);
        // 人机条目左侧收藏星标：收藏记录存 SharedPreference，每次刷新按收藏重排（收藏项置顶、取消后回原位）；
        // 需在首次布局前启用，避免列表复用池里混用两种条目布局
        botAdapter.setFavoriteNames(SharedPreferenceUtil.getFavoriteBotNames());
        botAdapter.setOnFavoriteClickListener((name, displayPosition) -> {
            boolean favorite = !SharedPreferenceUtil.getFavoriteBotNames().contains(name);
            SharedPreferenceUtil.setBotFavorite(name, favorite);
            botAdapter.setFavoriteNames(SharedPreferenceUtil.getFavoriteBotNames());
            // 重排后按原始下标把单选/复选高亮映射回新位置
            refreshBotListDisplay(selectedPosition[0]);
            // 收藏重排会把条目移出当前视口（收藏置顶 / 取消后回原位），而列表视口不跟随：
            // 不提示时用户会以为刚操作的人机“不见了”，故明确告知它去往了哪里
            SafeToast.show(context, context.getString(
                            favorite ? R.string.bot_favorite_added : R.string.bot_favorite_removed, name),
                    Toast.LENGTH_SHORT);
        });
        final SimpleListAdapter puzzleAdapter = new SimpleListAdapter(context);
        puzzleAdapter.set(puzzleNames);

        // TAG 复选时选中项末尾右对齐显示 ②③④ 席位标记（选择顺序即 P2/P3/P4 顺序，
        // 不足 3 席按已选顺序循环补位）；标记列布局须在首次布局前启用
        botSelectionOrder.clear();
        tagBotList = botList;
        tagBotBaseNames = botNames;
        tagBotAdapter = botAdapter;
        tagBotListView = lvBotList;
        tagBtnSelectDeck = btnSelectDeck;
        tagBtnStart = btnStartBotDuel;
        tagBotDeckCell = layoutBotP2Deck;
        // 卡组按钮文字随按钮宽高变化重新适配字号（首次布局、横竖屏切换）
        btnSelectDeck.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitBotDeckButtonTextSize());
        // “上次卡组”基线须先于首次选择结构建立载入：applyBotListSelectMode 会按 ② 席位回写基线，
        // 载入晚于它时基线会被空的席位值冲掉，表现为 P2 卡组按钮不显示 lastdeck、确定时 AI 拿到空卡组
        loadLastDeckInfo();
        p2DeckLastDeckSaved = false;
        applyBotListSelectMode(false, -1);
        // 选 TAG 时初始基本分自动改为 16000（两队四人、每人 8000），选其他赛型回到 8000；
        // 同时切换人机列表的单选/复选态（TAG 需选 1~3 个 AI 填三个席位）
        spinnerBotDuelMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                boolean tag = isTagDuelMode(spinnerBotDuelMode);
                botEtStartLp.setText(tag ? TAG_START_LP : NORMAL_START_LP);
                if (currentMode[0] == 0) {
                    // 切赛制保留已选条目：单选项转为 TAG 的 ② 席位，反之亦然
                    selectedPosition[0] = applyBotListSelectMode(tag, selectedPosition[0]);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // 规则下拉切换：对齐 game.cpp RefreshBot（cbBotRule 变更即重读 bot.conf 并只保留支持该规则的
        // 人机）——按每个人机在 bot.conf 声明的 SUPPORT_MASTER_RULE_3 / SUPPORT_NEW_MASTER_RULE /
        // SUPPORT_MASTER_RULE_2020 重列列表，已选但不支持当前规则的人机随之剔除（TAG 复选序同样剪掉）；
        // 某档下无任何人机声明支持时列表为空并在信息区提示 1385
        spinnerRule.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                int rule = (int) SimpleSpinnerAdapter.getSelect(spinnerRule);
                if (rule == tagCurrentDuelRule) return;
                tagCurrentDuelRule = rule;
                // 规则行只在人机页显示（残局页整块隐藏，纯单人页有自己的规则下拉）
                if (currentMode[0] == 0) {
                    selectedPosition[0] = pruneSelectionsForRule(selectedPosition[0]);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // 半宽三页签文字易溢出：Material 1.12 的 TabView 会在测量时重套文本外观，
        // tabTextAppearance 在自定义视图上不起作用；故用自定义 TextView 作页签，并在 makeTabView 中
        // 显式应用 styles.xml 的 bot_duel_tab_layout（字号/加粗/非全大写由样式统一控制）
        tabLayoutMode.addTab(tabLayoutMode.newTab()
                .setText(mStringManager.getSystemString(1380, "人机模式"))
                .setCustomView(makeTabView(mStringManager.getSystemString(1380, "人机模式"))));
        tabLayoutMode.addTab(tabLayoutMode.newTab()
                .setText(mStringManager.getSystemString(1381, "残局模式"))
                .setCustomView(makeTabView(mStringManager.getSystemString(1381, "残局模式"))));
        tabLayoutMode.addTab(tabLayoutMode.newTab()
                .setText("左右互博")
                .setCustomView(makeTabView("左右互博")));

        lvBotList.setAdapter(botAdapter);
        tvBotDesc.setText(mStringManager.getSystemString(1382, "请选择一个AI查看信息"));
        btnStartBotDuel.setEnabled(false);
        btnStartBotDuel.setTextColor(YGOUtil.c(R.color.grayDark2));
        layoutBotRule.setVisibility(View.VISIBLE);
        layoutBotDuelMode.setVisibility(View.VISIBLE);
        chkAiOnlyScissors.setVisibility(View.VISIBLE);
        chkNoCheckDeck.setVisibility(View.VISIBLE);
        chkNoShuffleDeck.setVisibility(View.VISIBLE);
        // 开局参数只服务人机建主，残局页整块隐藏
        layoutBotStartLp.setVisibility(View.VISIBLE);
        layoutBotHandDraw.setVisibility(View.VISIBLE);
        // 初始即人机模式（首个 tab）：残局专属"不洗切时回卡顶"复选框直接隐藏，
        // 无需等到切到残局再切回人机才触发隐藏逻辑
        chkReturnToTop.setVisibility(View.GONE);
        // 人机/残局共享区显示，纯单人区隐藏（切到第三 tab 才整页切换）
        layoutBotPuzzle.setVisibility(View.VISIBLE);
        layoutSolo.setVisibility(View.GONE);

        btnSelectDeck.setOnClickListener(v -> {
            // 需要卡组的席位（按席位顺序）：单选赛型至多 1 席；TAG 下 P2 可能补位占 2~3 席
            final List<Integer> slots = deckSeatSlots(selectedPosition[0]);
            if (slots.isEmpty()) {
                return;
            }
            dismissBotDeckSelector();
            DeckSelectorDialog deckDialog = new DeckSelectorDialog(context);
            botDeckSelectorDialog = deckDialog;
            deckDialog.setDisableOperationButtons(true);
            if (tagListMode) {
                // TAG（含 P2 只占 1 席的情形）：对话框逐席选择，分类/卡组条目尾部标出席位号；
                // 单局/比赛为普通单选，不加任何席位标记
                String[] marks = new String[slots.size()];
                String[] paths = new String[slots.size()];
                String[] names = new String[slots.size()];
                String[] categories = new String[slots.size()];
                for (int i = 0; i < slots.size(); i++) {
                    int slot = slots.get(i);
                    marks[i] = BOT_SEAT_MARKS[slot];
                    paths[i] = botSeatDeckPaths[slot];
                    names[i] = botSeatDeckNames[slot];
                    categories[i] = botSeatDeckCategories[slot];
                }
                deckDialog.setSeatSelection(marks, paths, names, categories);
            }
            deckDialog.setOnDeckSelectedListener(new DeckSelectorDialog.OnDeckSelectedListener() {

                @Override
                public void onDeckSelected(String deckPath, String deckName, String categoryName) {
                    // 单选：只服务首个（也唯一的）席位
                    int slot = slots.get(0);
                    botSeatDeckPaths[slot] = deckPath;
                    botSeatDeckNames[slot] = deckName;
                    botSeatDeckCategories[slot] = categoryName;
                    selectedDeckPath = deckPath;
                    selectedDeckName = deckName;
                    selectedDeckCategory = categoryName;
                    saveP2DeckAsLastDeckOnce(deckPath);
                    updateBotDeckButton(selectedPosition[0]);
                }

                @Override
                public void onSeatDecksSelected(List<String> deckPaths, List<String> deckNames,
                                                List<String> categoryNames) {
                    // 多席位：三个列表按下标对应 slots 顺序
                    for (int i = 0; i < slots.size() && i < deckPaths.size(); i++) {
                        int slot = slots.get(i);
                        botSeatDeckPaths[slot] = deckPaths.get(i) != null ? deckPaths.get(i) : "";
                        botSeatDeckNames[slot] = i < deckNames.size() && deckNames.get(i) != null ? deckNames.get(i) : "";
                        botSeatDeckCategories[slot] = i < categoryNames.size() && categoryNames.get(i) != null ? categoryNames.get(i) : "";
                    }
                    // 首个席位的卡组作为下次打开时的预填基准
                    if (!deckPaths.isEmpty() && deckPaths.get(0) != null && !deckPaths.get(0).isEmpty()) {
                        selectedDeckPath = deckPaths.get(0);
                        selectedDeckName = deckNames.isEmpty() || deckNames.get(0) == null ? "" : deckNames.get(0);
                        selectedDeckCategory = categoryNames.isEmpty() || categoryNames.get(0) == null ? "" : categoryNames.get(0);
                        saveP2DeckAsLastDeckOnce(deckPaths.get(0));
                    }
                    updateBotDeckButton(selectedPosition[0]);
                }

                @Override
                public void onCancelled() {
                }
            });
            // 父窗不隐藏（用户规格）：本窗改用 Dialog 宿主后，子窗不能再走 PopupWindow（会被
            // 父窗整层盖住），而是作为父窗窗口内的最顶层 overlay 子视图弹出：上层关系由
            // FrameLayout 子序保证，不赌 WMS 层级；父窗未显示时退回普通弹窗路径
            deckDialog.setOnDismissCallback(() -> botDeckSelectorDialog = null);
            if (!deckDialog.showAsOverlay(windowHost)) {
                deckDialog.show(anchorView);
            }
        });

        lvBotList.setOnItemClickListener((parent, view, position, id) -> {
            if (currentMode[0] == 0) {
                // 列表按收藏重排过：显示位置需换算回 botList 原始下标，选择状态一律记原始下标；
                // 适配器的高亮位置仍用显示位置
                int botIndex = botIndexOf(position);
                if (botIndex < 0) return;
                if (tagListMode) {
                    // TAG 复选：点已选项即取消；已选满 3 个时先提示取消方式，不接受新选择
                    if (botSelectionOrder.contains(botIndex)) {
                        botSelectionOrder.remove((Integer) botIndex);
                        botAdapter.setItemSelected(position, false);
                    } else if (botSelectionOrder.size() >= TAG_BOT_SEATS) {
                        SafeToast.show(context, R.string.bot_tag_max_select, Toast.LENGTH_SHORT);
                        return;
                    } else {
                        botSelectionOrder.add(botIndex);
                        botAdapter.setItemSelected(position, true);
                    }
                    // 单选高亮与复选背景互斥：TAG 下只走复选背景，席位号取首个已选项供描述区显示
                    botAdapter.setSelectedPosition(-1);
                    puzzleAdapter.setSelectedPosition(-1);
                    selectedPosition[0] = botSelectionOrder.isEmpty() ? -1 : botSelectionOrder.get(0);
                } else {
                    selectedPosition[0] = botIndex;
                    botAdapter.setSelectedPosition(position);
                    puzzleAdapter.setSelectedPosition(-1);
                }
                if (selectedPosition[0] >= 0 && selectedPosition[0] < botList.size()) {
                    BotUtil.BotInfo bot = botList.get(selectedPosition[0]);
                    tvBotDesc.setText(bot.description != null ? bot.description : "");
                }
                // 选择结构变化（单选换人/复选增减）后按当前席位重新基线填充逐席卡组
                seedBotSeatDecks(selectedPosition[0]);
                refreshBotListDisplay(selectedPosition[0]);
            } else {
                selectedPosition[0] = position;
                btnStartBotDuel.setEnabled(true);
                btnStartBotDuel.setTextColor(YGOUtil.c(R.color.white));
                puzzleAdapter.setSelectedPosition(position);
                botAdapter.setSelectedPosition(-1);
                if (position >= 0 && position < puzzleList.size()) {
                    PuzzleUtil.PuzzleInfo puzzle = puzzleList.get(position);
                    tvBotDesc.setText(puzzle.description != null ? puzzle.description : "无描述");
                }
            }
        });

        tabLayoutMode.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                int position = tab.getPosition();
                // 切页（含切到残局/纯单人）先收起卡组选择子窗，否则会留在新区块上层
                dismissBotDeckSelector();
                // 第三页（纯单人模式）切换到独立整页布局，人机/残局共享区整体隐藏
                if (position == 2) {
                    layoutSolo.setVisibility(View.VISIBLE);
                    layoutBotPuzzle.setVisibility(View.GONE);
                    return;
                }
                layoutSolo.setVisibility(View.GONE);
                layoutBotPuzzle.setVisibility(View.VISIBLE);
                currentMode[0] = position;
                selectedPosition[0] = -1;

                if (position == 0) {
                    lvBotList.setAdapter(botAdapter);
                    botAdapter.setSelectedPosition(-1);
                    puzzleAdapter.setSelectedPosition(-1);
                    tvBotDesc.setText(mStringManager.getSystemString(1382, "请选择一个AI查看信息"));
                    // 人机页：信息标题用 1382 人机信息：
                    if (tvBotInfoHeader != null) tvBotInfoHeader.setText(mStringManager.getSystemString(1382, "人机信息："));
                    btnStartBotDuel.setEnabled(false);
                    btnStartBotDuel.setTextColor(YGOUtil.c(R.color.grayDark2));
                    layoutBotRule.setVisibility(View.VISIBLE);
                    layoutBotDuelMode.setVisibility(View.VISIBLE);
                    chkAiOnlyScissors.setVisibility(View.VISIBLE);
                    chkNoCheckDeck.setVisibility(View.VISIBLE);
                    chkNoShuffleDeck.setVisibility(View.VISIBLE);
                    // 人机页显示开局参数（行3 的决斗模式随本行一同显示）
                    layoutBotStartLp.setVisibility(View.VISIBLE);
                    layoutBotHandDraw.setVisibility(View.VISIBLE);
                    // 切回人机页按当前赛制重设列表选择方式（保留当前单选态，无选中时即清空）
                    selectedPosition[0] = applyBotListSelectMode(isTagDuelMode(spinnerBotDuelMode), selectedPosition[0]);
                    // 残局专属选项在人机模式隐藏
                    chkReturnToTop.setVisibility(View.GONE);
                } else {
                    lvBotList.setAdapter(puzzleAdapter);
                    puzzleAdapter.setSelectedPosition(-1);
                    botAdapter.setSelectedPosition(-1);
                    tvBotDesc.setText("选择一个残局开始挑战。");
                    // 残局页：信息标题改用 1352 主要信息（对齐 game.cpp tabSingle 的 GetSysString(1352)）
                    if (tvBotInfoHeader != null) tvBotInfoHeader.setText(mStringManager.getSystemString(1352, "主要信息："));
                    // 残局页：P2 卡组单元与开局参数一并隐藏
                    btnStartBotDuel.setEnabled(false);
                    btnStartBotDuel.setTextColor(YGOUtil.c(R.color.grayDark2));
                    // 残局模式：行3 的决斗模式与规则整块隐藏（GONE）让“回卡顶”复选框占满整行，
                    // 避免半行留白并保证较长文本完整显示
                    layoutBotRule.setVisibility(View.GONE);
                    layoutBotDuelMode.setVisibility(View.GONE);
                    chkAiOnlyScissors.setVisibility(View.GONE);
                    chkNoCheckDeck.setVisibility(View.GONE);
                    chkNoShuffleDeck.setVisibility(View.GONE);
                    // 残局不经局域网建房，开局参数（基本分/卡组）隐藏；
                    // 行2（手卡/抽卡）用 INVISIBLE 而非 GONE：保留该行权重占位，
                    // 使行4 的确定/退出按钮与人机模式同高同位（三种模式按钮位置一致）
                    layoutBotStartLp.setVisibility(View.GONE);
                    layoutBotHandDraw.setVisibility(View.INVISIBLE);
                    layoutBotP2Deck.setVisibility(View.GONE);
                    chkReturnToTop.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });

        int popupWidth = (int) (Constants.DIALOG_POPUP_WIDTH_DP * density);
        int popupHeight = (int) (Constants.DIALOG_POPUP_HEIGHT_DP * density);

        // 横屏时，根据 Activity 的实际宽度的 2/3 来限制弹窗宽度；竖屏保持正方形样式
        final android.app.Activity act = context instanceof android.app.Activity
                ? (android.app.Activity) context : null;
        if (act != null && act.getWindow() != null && act.getWindow().getAttributes() != null) {
            DisplayMetrics screen = new DisplayMetrics();
            act.getWindowManager().getDefaultDisplay().getRealMetrics(screen);
            // 判断横屏还是竖屏
            boolean isLandscape = screen.widthPixels >= screen.heightPixels;
            if (isLandscape) {
                // 横屏：宽度取屏幕宽度的 2/3
                int maxWidth = (int) (screen.widthPixels * 0.66f);
                int[] fitted = DraggablePopupHelper.fitSizeToScreen(context, popupWidth, popupHeight);
                if (fitted[0] > maxWidth) {
                    // 按比例缩小高度
                    float ratio = (float) maxWidth / fitted[0];
                    fitted[0] = maxWidth;
                    fitted[1] = (int) (fitted[1] * ratio);
                }
                popupWidth = fitted[0];
                popupHeight = fitted[1];
            }
            // 竖屏：保持原有设计尺寸不变（已适配正方形）
        }
        // 本弹窗含初始LP/起手/抽卡三个可编辑 EditText：窗口必须可获焦才能唤起输入法；
        // 而 PopupWindow 的 PopupDecorView 在返回键到达内容层前就自行 dismiss，内容层
        // 拦不住，含输入框的弹窗因此会随返回键/手势返回关闭。改用 Dialog 承载后既可
        // 获焦输入，又能在窗口层把物理返回键与手势返回一并吞掉（关闭只走界面退出键）
        windowHost = new DialogWindowHost(context, customView, popupWidth, popupHeight,
                true, "single_mode_dialog");
        windowHost.setOnDismissListener(internalDismissListener);

        btnStartBotDuel.setOnClickListener(v -> {
            if (currentMode[0] == 0) {
                if (!tagListMode && selectedPosition[0] >= botList.size()) {
                    // TAG 走复选集判定（下方按已选列表循环补位），此处只管单选赛型的未选择拦截
                    SafeToast.show(context, mStringManager.getSystemString(1421, "无效的AI选择"), Toast.LENGTH_SHORT);
                    return;
                }

                int duelRule = (int) SimpleSpinnerAdapter.getSelect(spinnerRule);
                boolean noCheckDeck = chkNoCheckDeck.isChecked();
                boolean noShuffleDeck = chkNoShuffleDeck.isChecked();
                // 开局参数：决斗模式选中值即协议 mode；三项数值非法（空/非数字）时回到默认 8000/5/1
                int duelMode = (int) SimpleSpinnerAdapter.getSelect(spinnerBotDuelMode);
                int startLP = CreateHostDialog.parseIntSafe(botEtStartLp.getText().toString(), 8000);
                int startHand = CreateHostDialog.parseIntSafe(botEtStartHand.getText().toString(), 5);
                int drawCount = CreateHostDialog.parseIntSafe(botEtDrawCount.getText().toString(), 1);

                // 待拉起的人机席位命令与卡组：单局/比赛 1 席，TAG 3 席（复选顺序即席位顺序，
                // 不足 3 个时按已选顺序循环补位，与列表 ②③④ 标记同口径）
                boolean aiOnlyScissors = chkAiOnlyScissors.isChecked();
                List<String> botCommands = new ArrayList<>();
                List<String> deckFiles = new ArrayList<>();
                if (duelMode == YGOProtocol.MODE_TAG) {
                    if (botSelectionOrder.isEmpty()) {
                        SafeToast.show(context, mStringManager.getSystemString(1421, "无效的AI选择"), Toast.LENGTH_SHORT);
                        return;
                    }
                    int selected = botSelectionOrder.size();
                    for (int k = 0; k < TAG_BOT_SEATS; k++) {
                        if (!appendBotSeat(botList.get(botSelectionOrder.get(k % selected)), aiOnlyScissors, k,
                                botCommands, deckFiles)) {
                            return;
                        }
                    }
                } else {
                    if (selectedPosition[0] >= botList.size()) {
                        SafeToast.show(context, mStringManager.getSystemString(1421, "无效的AI选择"), Toast.LENGTH_SHORT);
                        return;
                    }
                    if (!appendBotSeat(botList.get(selectedPosition[0]), aiOnlyScissors, 0, botCommands, deckFiles)) {
                        return;
                    }
                }

                // 人机对战建主：内部跳转关闭本弹窗并抑制 dismiss → restoreMainMenu，
                // 否则主菜单会在玩家等待界面上层误显示
                hideForNavigation();
                if (listener != null) {
                    listener.onStartBotDuel(botCommands, deckFiles, duelRule, noCheckDeck, noShuffleDeck,
                            duelMode, startLP, startHand, drawCount);
                }
            } else {
                if (selectedPosition[0] >= puzzleList.size()) {
                    SafeToast.show(context, mStringManager.getSystemString(1421, "无效的残局选择"), Toast.LENGTH_SHORT);
                    return;
                }

                PuzzleUtil.PuzzleInfo selectedPuzzle = puzzleList.get(selectedPosition[0]);
                // 残局开局属内部跳转：抑制 dismiss → restoreMainMenu，否则主菜单会
                // 叠在残局决斗界面上层再次弹出（与 bot 分支同一处理）
                hideForNavigation();
                if (listener != null) {
                    listener.onStartSingleMode(selectedPuzzle.filePath, chkReturnToTop.isChecked());
                }
            }
        });

        // 纯单人模式确定：解析面板参数后回调外部建立局域网纯单人主机（soloMode 由接收方编码到 mode）
        soloBtnConfirm.setOnClickListener(v -> {
            String banlist = SimpleSpinnerAdapter.getSelectText(soloSpinnerBanlist);
            String rule = SimpleSpinnerAdapter.getSelectText(soloSpinnerRule);
            String duelMode = SimpleSpinnerAdapter.getSelectText(soloSpinnerDuelMode);
            int lflist = CreateHostDialog.parseBanlistIndex(banlist);
            int ruleIdx = CreateHostDialog.parseRuleIndex(rule);
            int modeIdx = CreateHostDialog.parseDuelModeIndex(duelMode);
            int duelRule = ruleIdx + 1;
            // 卡片允许下拉选中索引即协议 HostInfo.rule（对齐 duelclient.cpp cscg.info.rule）
            int cardAllowed = soloSpinnerCardAllowed.getSelectedItemPosition();
            int lp = CreateHostDialog.parseIntSafe(soloEtStartLp.getText().toString(), 8000);
            int hand = CreateHostDialog.parseIntSafe(soloEtStartHand.getText().toString(), 5);
            int draw = CreateHostDialog.parseIntSafe(soloEtDrawCount.getText().toString(), 1);
            // 纯单人模式不提供回合时间选择，固定为无限时间（timeLimit=0，对齐 GameField "0=无限时"）
            int time = 0;
            boolean noCheckDeck = soloChkNoCheckDeck.isChecked();
            boolean noShuffleDeck = soloChkNoShuffleDeck.isChecked();
            boolean hideOpponentInfo = soloChkHideOpponentInfo.isChecked();

            // 纯单人建主属内部跳转：抑制 dismiss → restoreMainMenu
            hideForNavigation();
            if (listener != null) {
                listener.onStartSoloHost(lflist, cardAllowed, modeIdx, duelRule,
                        lp, hand, draw, time, noCheckDeck, noShuffleDeck, hideOpponentInfo);
            }
        });

        btnExitBot.setOnClickListener(v -> {
            dismissBotDeckSelector();
            windowHost.dismiss();
        });
        soloBtnCancel.setOnClickListener(v -> {
            dismissBotDeckSelector();
            windowHost.dismiss();
        });

        anchorView.setVisibility(View.GONE);
        windowHost.show();
    }

    /**
     * 纯单人页静态文字改走 getSystemString，编号对齐 gframe game.cpp wCreateHost（同 CreateHostDialog）：
     * 1226 禁限卡表 / 1236 规则 / 1225 卡片允许 / 1231 初始LP / 1227 决斗模式 /
     * 1232 初始手卡 / 1237 每回合时间 / 1233 每回合抽卡 / 1229 不检查卡组 / 1230 不洗切卡组 /
     * 1211 确定 / 1210 退出（此页无纯单人勾选与房间名/密码行）
     */
    private void applySoloStrings(View root, Button btnConfirm, Button btnCancel) {
        setSysText(root, R.id.solo_tv_banlist_label, 1226, "禁限卡表：");
        setSysText(root, R.id.solo_tv_rule_label, 1236, "规则：");
        setSysText(root, R.id.solo_tv_card_allowed_label, 1225, "卡片允许：");
        setSysText(root, R.id.solo_tv_start_lp_label, 1231, "初始基本分：");
        setSysText(root, R.id.solo_tv_duel_mode_label, 1227, "决斗模式：");
        setSysText(root, R.id.solo_tv_start_hand_label, 1232, "初始手卡数：");
        setSysText(root, R.id.solo_tv_draw_count_label, 1233, "每回合抽卡：");
        setSysText(root, R.id.solo_chk_no_check_deck, 1229, "不检查卡组");
        setSysText(root, R.id.solo_chk_no_shuffle_deck, 1230, "不洗切卡组");
        // 本项无 gframe 系统串，走 Android 资源多语言
        View hideInfoChk = root.findViewById(R.id.solo_chk_hide_opponent_info);
        if (hideInfoChk instanceof TextView)
            ((TextView) hideInfoChk).setText(R.string.solo_hide_opponent_info);
        setSysTextOn(btnConfirm, 1211, "确定");
        setSysTextOn(btnCancel, 1210, "退出");
    }

    private void setSysText(View root, int viewId, int sysIdx, String def) {
        View v = root.findViewById(viewId);
        if (v instanceof TextView) setSysTextOn((TextView) v, sysIdx, def);
    }

    private void setSysTextOn(TextView tv, int sysIdx, String def) {
        if (tv != null) tv.setText(mStringManager.getSystemString(sysIdx, def));
    }

    /** 行3 两个下拉（决斗模式/规则）的统一适配器配置：白字 + 列表背景下拉 + 同一字号 */
    private SimpleSpinnerAdapter newBotSpinnerAdapter() {
        SimpleSpinnerAdapter adapter = new SimpleSpinnerAdapter(context);
        adapter.setColor(Color.WHITE);
        adapter.setDropDownBackgroundColor(YGOUtil.c(R.color.ygopro_list_background));
        adapter.setTextSize(10f);
        return adapter;
    }

    /** 决斗模式是否为 TAG：决定人机列表进入复选态与初始基本分默认值 */
    private static boolean isTagDuelMode(Spinner spinnerDuelMode) {
        return (int) SimpleSpinnerAdapter.getSelect(spinnerDuelMode) == YGOProtocol.MODE_TAG;
    }

    /** 参考 menu_handler.cpp BUTTON_BOT_START：勾选"AI只出剪刀"时为 WindBot 追加 Hand=1 参数 */
    private static String botCommandOf(BotUtil.BotInfo bot, boolean aiOnlyScissors) {
        String command = bot.command != null ? bot.command : "";
        return aiOnlyScissors ? command + " Hand=1" : command;
    }

    /**
     * 追加一个待拉起的人机席位：仅支持自选卡组(SELECT_DECKFILE)的 AI 带走该席位卡组，其余用
     * bot.conf 内置卡组（空串）。需要卡组却拿不到可用 ydk 时直接失败并提示：这类 AI 没有卡组
     * 会连入房间又随即退出，建出一个空房间。
     *
     * @return 席位可用返回 true；缺卡组返回 false（已提示，调用方中止建主）
     */
    private boolean appendBotSeat(BotUtil.BotInfo bot, boolean aiOnlyScissors, int seatSlot,
                                  List<String> botCommands, List<String> deckFiles) {
        String deckPath = "";
        if (bot.supportsDeckSelection && seatSlot >= 0 && seatSlot < botSeatDeckPaths.length) {
            deckPath = seatDeckPath(seatSlot);
            if (deckPath.isEmpty()) {
                SafeToast.show(context, mStringManager.getSystemString(1301, "请先选择卡组"), Toast.LENGTH_SHORT);
                return false;
            }
        }
        botCommands.add(botCommandOf(bot, aiOnlyScissors));
        deckFiles.add(deckPath);
        return true;
    }

    /** 席位最终生效的卡组路径：席位上点选过的优先，为空或已失效时回退“上次卡组”基线，仍不可用返回空串 */
    private String seatDeckPath(int seatSlot) {
        String path = botSeatDeckPaths[seatSlot];
        if (isBotUsableDeck(path)) return path;
        return isBotUsableDeck(selectedDeckPath) ? selectedDeckPath : "";
    }

    /**
     * 该 ydk 能否直接交给人机作为 DeckFile：需读得到，且不是压缩包内引用路径
     *（{@code xxx.zip!/pack/x.ydk} 只有 Java 侧能解，WindBot 拿到只会卡组加载失败而退房）。
     */
    private static boolean isBotUsableDeck(String path) {
        return !TextUtils.isEmpty(path) && !DeckUtil.isArchiveYdk(path) && DeckUtil.ydkExists(path);
    }

    /**
     * 切换人机列表选择方式（单选 ⇄ TAG 复选），切换时**保留已选条目**：
     * 进入 TAG 时把当前单选项作为复选首位（即 ② 席位）；离开 TAG 时把原 ② 席位（复选序首位）
     * 保留为单选，且 ② 席位已有卡组时单选卡组随之改为它（没有则沿用“上次卡组”基线）。
     *
     * @param selectedPosition 当前单选位置（botList 原始下标；TAG 复选下传首个已选项或 -1）
     * @return 切换后应使用的单选位置（botList 原始下标）
     */
    private int applyBotListSelectMode(boolean tagMode, int selectedPosition) {
        tagListMode = tagMode;
        int keep;
        if (tagMode) {
            // 单选 → 复选：已选项占据 ② 席位，其余人机席位按循环补位规则自动填
            keep = selectedPosition;
            botSelectionOrder.clear();
            if (keep >= 0) {
                botSelectionOrder.add(keep);
            }
        } else {
            // 复选 → 单选：保留 ② 席位，单选卡组同步改为 ② 席位已选的卡组；
            // ② 席位还没有卡组时保留“上次卡组”基线——切页签与切决斗模式的下拉回调都走这里，
            // 无条件用空席位值覆盖会把刚载入的 lastdeck 抹掉（按钮回到“选择卡组”）
            keep = botSelectionOrder.isEmpty() ? -1 : botSelectionOrder.get(0);
            botSelectionOrder.clear();
            if (!TextUtils.isEmpty(botSeatDeckPaths[0])) {
                selectedDeckPath = botSeatDeckPaths[0];
                selectedDeckName = botSeatDeckNames[0];
                selectedDeckCategory = botSeatDeckCategories[0];
            }
        }
        // 清一次复选集合再按需开启，避免上一轮复选高亮残留；高亮位置由 refreshBotListDisplay
        // 按原始下标统一映射（收藏重排后原位置已失效）
        tagBotAdapter.setMultiSelectMode(false);
        tagBotAdapter.clearMultiSelection();
        tagBotAdapter.setMultiSelectMode(tagMode);
        seedBotSeatDecks(keep);
        refreshBotListDisplay(keep);
        return keep;
    }

    /**
     * 当前选择下需要卡组的席位槽（0=②、1=③、2=④）：单选赛型只有选中的人机支持自选卡组时
     * 才需一席；TAG 下 P2 被复选并因补位占多席时，它要落的每个席位各需一份卡组。
     */
    private List<Integer> deckSeatSlots(int selectedPosition) {
        List<Integer> slots = new ArrayList<>();
        if (tagBotList == null) return slots;
        if (!tagListMode) {
            if (selectedPosition >= 0 && selectedPosition < tagBotList.size()
                    && tagBotList.get(selectedPosition).supportsDeckSelection) {
                slots.add(0);
            }
            return slots;
        }
        int n = botSelectionOrder.size();
        if (n == 0) return slots;
        for (int k = 0; k < TAG_BOT_SEATS; k++) {
            int idx = botSelectionOrder.get(k % n);
            if (idx >= 0 && idx < tagBotList.size() && tagBotList.get(idx).supportsDeckSelection) {
                slots.add(k);
            }
        }
        return slots;
    }

    /**
     * 按当前选择重填逐席卡组：需要卡组的席位用上一次选定/最后使用的卡组作基线，其余席位清空。
     * 仅在「选择结构发生变化」时调用（选人机条目、切赛制/切页签），避免冲掉玩家刚逐席选好的卡组。
     */
    private void seedBotSeatDecks(int selectedPosition) {
        List<Integer> slots = deckSeatSlots(selectedPosition);
        for (int k = 0; k < TAG_BOT_SEATS; k++) {
            boolean need = slots.contains(k);
            botSeatDeckPaths[k] = need ? selectedDeckPath : "";
            botSeatDeckNames[k] = need ? selectedDeckName : "";
            botSeatDeckCategories[k] = need ? selectedDeckCategory : "";
        }
    }

    /**
     * 刷新 P2 卡组单元：没选中支持自选卡组的人机时整块（提示文字 + 按钮）隐藏；
     * 否则逐席位一行显示（仅 TAG 下带 ②/③/④ 席位号，单局/比赛不加标记），并自适应字号。
     */
    private void updateBotDeckButton(int selectedPosition) {
        if (tagBotDeckCell == null || tagBtnSelectDeck == null) return;
        List<Integer> slots = deckSeatSlots(selectedPosition);
        tagBotDeckCell.setVisibility(slots.isEmpty() ? View.GONE : View.VISIBLE);
        botDeckButtonLines.clear();
        String uncatName = context.getString(R.string.category_Uncategorized);
        for (int slot : slots) {
            String name = botSeatDeckNames[slot];
            String text;
            if (name == null || name.isEmpty()) {
                text = mStringManager.getSystemString(1254, "选择卡组");
            } else {
                String category = botSeatDeckCategories[slot];
                text = (category != null && !category.isEmpty() && !category.equals(uncatName))
                        ? category + "/" + name : name;
            }
            botDeckButtonLines.add((tagListMode ? BOT_SEAT_MARKS[slot] + " " : "") + text);
        }
        tagBtnSelectDeck.setText(TextUtils.join("\n", botDeckButtonLines));
        tagBtnSelectDeck.setSingleLine(false);
        fitBotDeckButtonTextSize();
    }

    /**
     * 按按钮实际宽高把逐席位文本缩到能完整显示（不再截断）：行宽与总行高两方向取更严的那个缩放，
     * 字号限制在 [BOT_DECK_TEXT_MIN_SP, BOT_DECK_TEXT_MAX_SP]；布局未完成时先按最大字号，等布局回调再适配。
     */
    private void fitBotDeckButtonTextSize() {
        if (tagBtnSelectDeck == null) return;
        int availW = tagBtnSelectDeck.getWidth()
                - tagBtnSelectDeck.getPaddingLeft() - tagBtnSelectDeck.getPaddingRight();
        int availH = tagBtnSelectDeck.getHeight()
                - tagBtnSelectDeck.getPaddingTop() - tagBtnSelectDeck.getPaddingBottom();
        int lines = botDeckButtonLines.size();
        if (availW <= 0 || availH <= 0 || lines == 0) {
            tagBtnSelectDeck.setTextSize(TypedValue.COMPLEX_UNIT_SP, BOT_DECK_TEXT_MAX_SP);
            return;
        }
        TextPaint paint = tagBtnSelectDeck.getPaint();
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                BOT_DECK_TEXT_MAX_SP, context.getResources().getDisplayMetrics()));
        float maxLineWidth = 0f;
        for (String line : botDeckButtonLines) {
            maxLineWidth = Math.max(maxLineWidth, paint.measureText(line));
        }
        float lineHeight = paint.getFontMetrics().bottom - paint.getFontMetrics().top;
        float byWidth = maxLineWidth <= 0f ? 1f : availW / maxLineWidth;
        float byHeight = availH / (lineHeight * lines);
        float scale = Math.min(1f, Math.min(byWidth, byHeight));
        float sizeSp = Math.max(BOT_DECK_TEXT_MIN_SP, BOT_DECK_TEXT_MAX_SP * scale);
        tagBtnSelectDeck.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
    }

    /**
     * 刷新人机列表与按钮态：先按收藏重排（收藏项置顶，取消后回原位）；TAG 下选中项末尾右对齐
     * 显示 ②③④ 席位标记（不足 3 席按已选顺序循环补位，故只选 1 个时它同时带 ②③④）；
     * P2 卡组单元仅当选中支持自选卡组的人机时整块（提示文字 + 按钮）显示；
     * 确定按钮按“TAG 已选 1~3 个 / 其余赛型已单选 1 个”点亮。
     */
    private void refreshBotListDisplay(int selectedPosition) {
        selectedBotIndex = selectedPosition;
        // 收藏重排：收藏项按原相对顺序置前，其余保持 bot.conf 原顺序（取消收藏即回到原位置）
        rebuildBotDisplayOrder();
        int selected = botSelectionOrder.size();
        int count = botDisplayIndices.size();
        // 条目文本按显示顺序排列；席位标记仍按原始下标计算再落到对应显示位置（单选赛型下全为空串）
        List<String> names = new ArrayList<>(count);
        List<String> marks = new ArrayList<>(count);
        for (int botIndex : botDisplayIndices) {
            names.add(tagBotBaseNames.get(botIndex));
            marks.add(tagListMode ? botSeatMarks(botIndex, selected) : "");
        }
        // 单选位置与复选集合均记原始下标，重排后需换算成新的显示位置
        List<Integer> selectedPositions = new ArrayList<>(selected);
        if (tagListMode) {
            for (int botIndex : botSelectionOrder) {
                int display = botDisplayPositionOf(botIndex);
                if (display >= 0) selectedPositions.add(display);
            }
        }
        tagBotAdapter.setDisplayState(names, marks,
                tagListMode ? -1 : botDisplayPositionOf(selectedPosition), selectedPositions);

        // P2 卡组单元：与所选人机是否支持自选卡组联动，并逐席位刷新按钮文字
        updateBotDeckButton(selectedPosition);

        boolean canStart = tagListMode ? selected > 0 : selectedPosition >= 0;
        tagBtnStart.setEnabled(canStart);
        tagBtnStart.setTextColor(YGOUtil.c(canStart ? R.color.white : R.color.grayDark2));
        // 当前规则下没有任何人机声明支持（bot.conf 未给该档置位）：对齐 game.cpp RefreshBot 的
        // botInfo.size()==0 分支，在信息区提示 1385，不让列表默默空着让人以为没加载出来
        if (count == 0 && tagBotDesc != null)
            tagBotDesc.setText(mStringManager.getSystemString(1385, "此模式人机尚未实装"));
    }

    /** 该人机在当前规则档下是否可列入列表（bot.conf 的 SUPPORT_* 标志位） */
    private boolean isBotVisibleForRule(int botIndex) {
        if (tagBotList == null || botIndex < 0 || botIndex >= tagBotList.size()) return false;
        BotUtil.BotInfo bot = tagBotList.get(botIndex);
        return bot != null && bot.supportsDuelRule(tagCurrentDuelRule);
    }

    /**
     * 规则档切换后重列人机：已单选/已复选但不再支持新规则的人机先剔除（对齐 game.cpp RefreshBot
     * 重读 bot.conf 后重建 lstBotList 并清空 stBotInfo 的做法），再刷新列表与按钮态。
     *
     * @return 剔除后的单选原始下标（无人可选时 -1）
     */
    private int pruneSelectionsForRule(int selectedPosition) {
        if (selectedPosition >= 0 && !isBotVisibleForRule(selectedPosition)) selectedPosition = -1;
        for (int i = botSelectionOrder.size() - 1; i >= 0; i--) {
            if (!isBotVisibleForRule(botSelectionOrder.get(i))) botSelectionOrder.remove(i);
        }
        refreshBotListDisplay(selectedPosition);
        // 选中被剔除时信息区清空（描述仍属于上一个规则的人机，留着会误导）
        if (selectedPosition < 0 && tagBotDesc != null
                && botDisplayIndices.size() > 0) tagBotDesc.setText("");
        return selectedPosition;
    }

    /** 该 AI 因复选顺序将占据的人机席位号标记（P2→②、P3→③、P4→④），未被选中返回空串 */
    private String botSeatMarks(int listIndex, int selectionSize) {
        if (selectionSize <= 0 || !botSelectionOrder.contains(listIndex)) return "";
        StringBuilder marks = new StringBuilder();
        for (int k = 0; k < TAG_BOT_SEATS; k++) {
            if (botSelectionOrder.get(k % selectionSize) == listIndex) {
                marks.append(BOT_SEAT_MARKS[k]);
            }
        }
        return marks.toString();
    }

    /**
     * 按收藏状态重建人机列表显示顺序：先按当前规则档的 bot.conf 支持位过滤（对齐 game.cpp
     * RefreshBot 把不支持 cbBotRule 的人机排除在 botInfo 外），再收藏项按原相对顺序置前，
     * 其余保持原顺序；取消收藏后条目自然回到它在 bot.conf 中的原本位置。
     */
    private void rebuildBotDisplayOrder() {
        botDisplayIndices.clear();
        if (tagBotBaseNames == null) return;
        Set<String> favorites = SharedPreferenceUtil.getFavoriteBotNames();
        for (int pass = 0; pass < 2; pass++) {
            // pass0 只收收藏项、pass1 只收其余，两趟均按 botList 原序遍历，故相对顺序不变
            boolean wantFavorite = pass == 0;
            for (int i = 0; i < tagBotBaseNames.size(); i++) {
                if (!isBotVisibleForRule(i)) continue;
                if (favorites.contains(tagBotBaseNames.get(i)) == wantFavorite) {
                    botDisplayIndices.add(i);
                }
            }
        }
    }

    /** 列表显示位置 → botList 原始下标（越界返回 -1） */
    private int botIndexOf(int displayPosition) {
        return displayPosition >= 0 && displayPosition < botDisplayIndices.size()
                ? botDisplayIndices.get(displayPosition) : -1;
    }

    /** botList 原始下标 → 列表显示位置（收藏重排后位置会变；-1 或不存在返回 -1） */
    private int botDisplayPositionOf(int botIndex) {
        return botIndex < 0 ? -1 : botDisplayIndices.indexOf(botIndex);
    }

    /** 半宽三页签专用页签视图：显式应用 styles.xml 的 bot_duel_tab_layout 文字外观
     * （字号/加粗/非全大写均由该样式决定），颜色仍随选中态切换白/grayDark2 */
    private TextView makeTabView(CharSequence label) {
        TextView tv = new TextView(context);
        tv.setText(label);
        // 自定义页签视图绕开了 Material 的 tabTextAppearance 机制，故在此显式把样式应用到 TextView，
        // 使 bot_duel_tab_layout 真正生效（改样式即可统一调字号，无需再动本代码）
        tv.setTextAppearance(context, R.style.bot_duel_tab_layout);
        tv.setGravity(Gravity.CENTER);
        int[][] states = new int[][]{{android.R.attr.state_selected}, new int[]{}};
        int[] colors = new int[]{YGOUtil.c(R.color.white), YGOUtil.c(R.color.grayDark2)};
        tv.setTextColor(new ColorStateList(states, colors));
        return tv;
    }

    /**
     * 载入“上次卡组”作为 P2 默认卡组基线：lastdeck 指向的 ydk 读不到（被改名/删除、或卡在
     * 压缩包内）时按未选处理，避免按钮显示一个用不了的卡组名、确定后 AI 拿到无效 DeckFile
     * 而连入房间又随即退出。
     */
    private void loadLastDeckInfo() {
        AppsSettings settings = AppsSettings.get();
        String category = settings.getLastCategory();
        String name = settings.getLastDeckName();
        String path = settings.getLastDeckPath();
        if (TextUtils.isEmpty(name) || !isBotUsableDeck(path)) {
            category = "";
            name = "";
            path = "";
        }
        selectedDeckCategory = category;
        selectedDeckName = name;
        selectedDeckPath = path;
    }

    /**
     * 首次手工选择 P2 卡组时写入 lastcategory/lastdeck，使人机模式默认卡组与该 P2 卡组一致；
     * 同一次显示内再次改选 P2 卡组不再覆盖玩家最后使用卡组（下次显示重新计首次）。
     */
    private void saveP2DeckAsLastDeckOnce(String deckPath) {
        if (p2DeckLastDeckSaved || !isBotUsableDeck(deckPath)) return;
        AppsSettings.get().setLastDeckPath(deckPath);
        p2DeckLastDeckSaved = true;
    }

    /**
     * 收起 P2 卡组选择子窗：子窗与本弹窗是各自独立的窗口/视图，父窗关闭或切页不会带着它
     * 一起消失，故需主动收起（overlay 形式下从父窗包装层摘除，弹窗形式下 dismiss）。
     */
    private void dismissBotDeckSelector() {
        if (botDeckSelectorDialog != null) {
            botDeckSelectorDialog.dismiss();
            botDeckSelectorDialog = null;
        }
    }

    public void dismiss() {
        dismissBotDeckSelector();
        if (windowHost != null && windowHost.isShowing()) {
            windowHost.dismiss();
        }
    }

    public boolean isShowing() {
        return windowHost != null && windowHost.isShowing();
    }

    /**
     * 是否可原样重显：弹窗已创建且当前未显示即视为“隐藏待复用”——本窗唯一持有者是
     * Activity 字段，彻底销毁只在 onDestroy（那里紧接置空引用），无需额外隐藏标志；
     * 关闭（退出按钮）仅 dismiss 弹窗，视图与选择状态全部保留在 contentView 上
     */
    public boolean canReshow() {
        return windowHost != null && !windowHost.isShowing();
    }

    /** 重新显示此前隐藏的对话框：不重新 inflate/不重读 bot、残局列表，回到关闭前选择状态 */
    public void reshow(View anchorView) {
        if (windowHost == null || windowHost.isShowing()) return;
        // 每次显示都重读“上次卡组”并重新计首次写入闸门：本窗实例跨关闭长期复用，只在 show()
        // 里载入的话，lastdeck 在选卡组窗/等待界面被改写后本窗永远看不到，P2 按钮也不回显 lastdeck
        loadLastDeckInfo();
        p2DeckLastDeckSaved = false;
        // 收藏记录可能在关闭期间由其他入口（如 /ai 呼叫弹窗）变更：停在人机页时重排一次，
        // 保证每次显示收藏项都置顶；残局页不动，避免误把 P2 卡组单元重新显示出来
        if (tagBotListView != null && tagBotListView.getAdapter() == tagBotAdapter) {
            fillEmptyBotSeatDecks(selectedBotIndex);
            refreshBotListDisplay(selectedBotIndex);
        }
        windowHost.show();
    }

    /** 把当前需要卡组但还空着的席位按“上次卡组”基线补齐（已在席位上点选过的保留） */
    private void fillEmptyBotSeatDecks(int selectedPosition) {
        for (int slot : deckSeatSlots(selectedPosition)) {
            if (!TextUtils.isEmpty(botSeatDeckPaths[slot])) continue;
            botSeatDeckPaths[slot] = selectedDeckPath;
            botSeatDeckNames[slot] = selectedDeckName;
            botSeatDeckCategories[slot] = selectedDeckCategory;
        }
    }

    /** 内部跳转（人机对战建主进入玩家等待界面）：抑制外部 dismiss 回调后关闭，
     * 避免误触发 restoreMainMenu 在等待界面上层弹出主菜单 */
    public void hideForNavigation() {
        dismissBotDeckSelector();
        if (windowHost == null || !windowHost.isShowing()) return;
        suppressDismiss = true;
        windowHost.dismiss();
    }

    public void setOnDismissListener(PopupWindow.OnDismissListener listener) {
        this.externalDismissListener = listener;
        if (windowHost != null) {
            windowHost.setOnDismissListener(internalDismissListener);
        }
    }

    // === 静态入口：由 YGOProActivity 调用 ===

    public static void showSingleModeDialog(YGOProActivity activity) {
        SingleModeDialog existing = activity.getSingleModeDialog();
        // 已在显示中：忽略重复点击
        if (existing != null && existing.isShowing()) return;
        activity.getMainMenuDialog().hideMainMenu();
        // 此前初始化过：原样重显，保留关闭前的 tab/列表选中/复选框/卡组选择状态
        if (existing != null && existing.canReshow()) {
            existing.reshow(activity.getDialogContainer());
            return;
        }
        // 用户规格：新游戏UI 的 bot.conf 直接读 assets（当前资料语言内置版本）
        List<BotUtil.BotInfo> botList = BotUtil.parseBotConfigFromAssets();

        // 残局列表同时保留 APK assets 内置残局（当前资料语言 data/single / en/data/single）
        // 与 files/ygocore/single 中玩家自行放入的 lua；同名项以 asset 为准
        File singleDir = new File(AppsSettings.get().getResourcePath(), Constants.CORE_SINGLE_PATH);
        List<PuzzleUtil.PuzzleInfo> puzzleList = PuzzleUtil.loadAllPuzzleFiles(
                ocgcore.MultiLangData.assetSinglePrefix(), singleDir);

        SingleModeDialog dialog = new SingleModeDialog(activity, new SingleModeDialog.OnSingleModeListener() {
            @Override
            public void onStartBotDuel(List<String> botCommands, List<String> deckFiles,
                                       int duelRule, boolean noCheckDeck, boolean noShuffleDeck,
                                       int duelMode, int startLP, int startHand, int drawCount) {
                GameEngine engine = activity.getEngine();
                engine.setBotMode(true);
                engine.setPlayerName(Constants.PlayerName);
                // 记下本局来源：对局已开始后退出走 returnToLanMain，那里据此回到单人页而非主菜单
                activity.singleModeSession = true;
                // 1. 建立局域网主机：参数对齐 duelclient.cpp 中 bot_mode 的 CTOS_CreateGame，
                //    lflist=0（无禁限）/ rule=5(放开卡池) / 时限固定 0（人机页不提供回合时间）；
                //    duel_rule / no_check_deck / no_shuffle_deck / mode / LP / 起手 / 抽卡 均取自人机页面板
                engine.startLocalServerWithSettings(0, 5, duelMode, duelRule,
                        noCheckDeck, noShuffleDeck,
                        startLP, startHand, drawCount, 0,
                        false,
                        "Bot Game", "");
                // 房主建主时已掌握全部房间设置：预写入引擎缓存并置 hasJoinRoomInfoCache，
                // 使等待界面就绪即刷新房间信息，并据 duelMode 打开 TAG 的 4 席位 UI
                engine.gameLflist = 0;
                engine.gameRule = 5;
                engine.gameMode = duelMode;
                // 走 setDuelRule 而非直写 dInfo：场地底图与卡片落点按 duel_rule 分流，而落点读的是
                // 静态镜像 sDuelRule，猜拳前的等待界面就要看到正确布局
                engine.field.setDuelRule(duelRule);
                engine.gameNoCheckDeck = noCheckDeck ? 1 : 0;
                engine.gameNoShuffleDeck = noShuffleDeck ? 1 : 0;
                engine.gameStartLp = startLP;
                engine.gameStartHand = startHand;
                engine.gameDrawCount = drawCount;
                engine.gameTimeLimit = 0;
                engine.hasJoinRoomInfoCache = true;
                // 2. 切换进入 LAN 界面的 player waiting 页面（作为主机）
                PlayerWaitingDialog.showPlayerWaitingForBotHost(activity);
                // 3. 启动 WindBot 连接本地主机并依次入座；两个列表按下标一一对应，
                //    单局/比赛 1 个、TAG 3 个（队友席 + 对手两席）
                engine.launchWindBot("127.0.0.1", 7911, botCommands, deckFiles);
            }

            @Override
            public void onStartSingleMode(String luaFilePath, boolean noShuffleToDeck) {
                // 残局同样属于单人页开启的会话（退出经 returnToLanMain 回单人页）
                activity.singleModeSession = true;
                activity.getEngine().startSingleMode(luaFilePath, noShuffleToDeck);
            }

            @Override
            public void onStartSoloHost(int lflist, int cardAllowed, int modeIdx, int duelRule,
                                        int startLP, int startHand, int drawCount, int timeLimit,
                                        boolean noCheckDeck, boolean noShuffleDeck, boolean hideOpponentInfo) {
                GameEngine engine = activity.getEngine();
                engine.setPlayerName(Constants.PlayerName);
                // 记下本局来源：对局已开始后退出走 returnToLanMain，那里据此回到单人页而非主菜单
                activity.singleModeSession = true;
                // soloMode 编码到 mode bit4(0x10)，服务端 GameRoom.createGame 从 hostInfo.soloMode() 读取，
                // 同一连接归位 players[0]==players[1]（对齐 MainMenuNavigator.onCreateHostConfirmed 纯单人分支）
                engine.soloMode = true;
                // 「不自动显示对方卡片信息」：客户端标志与 HostInfo pad[2] 同时下发——
                // 客户端侧决定手卡公开语义（revealsBothHands），服务端据同一标志按当前回合方视角发包
                engine.setSoloHideOpponentInfo(hideOpponentInfo);
                int modeWithSolo = modeIdx | 0x10;
                engine.startLocalServerWithSettings(lflist, cardAllowed, modeWithSolo, duelRule,
                        noCheckDeck, noShuffleDeck,
                        startLP, startHand, drawCount, timeLimit,
                        hideOpponentInfo,
                        "Solo Game", "");
                // 房主已掌握全部房间设置：预写入引擎缓存并置 hasJoinRoomInfoCache，
                // 使等待界面就绪即刷新房间设置显示（无需等后台引导环回）
                engine.gameLflist = lflist;
                engine.gameRule = cardAllowed;
                engine.gameMode = modeIdx;
                // 纯单人房主同样已掌握 duel_rule：提前写入，使等待/开局前的场地布局档与所选规则一致
                engine.field.setDuelRule(duelRule);
                engine.gameNoCheckDeck = noCheckDeck ? 1 : 0;
                engine.gameNoShuffleDeck = noShuffleDeck ? 1 : 0;
                engine.gameStartLp = startLP;
                engine.gameStartHand = startHand;
                engine.gameDrawCount = drawCount;
                engine.gameTimeLimit = timeLimit;
                engine.hasJoinRoomInfoCache = true;
                // 标记本次纯单人建主来自 SingleModeDialog 纯单人页（区别于 LanMode→CreateHostDialog 勾选纯单人）：
                // 退出等待时依此路由 → MainMenuDialog；LAN 建主入口会主动置回 false 保证不串道
                activity.soloLaunchedFromSingleMode = true;
                // 进入玩家等待界面（房主 + solo UI 开）
                PlayerWaitingDialog.showPlayerWaitingForSoloHost(activity);
            }
        });
        dialog.show(activity.getDialogContainer(), botList, puzzleList);
        dialog.setOnDismissListener(() -> activity.getMainMenuDialog().restoreMainMenu());
        activity.setSingleModeDialog(dialog);
    }
}
