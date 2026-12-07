package cn.garymb.ygomobile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygodata.YGOGameOptions;
import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.engine.NativeScriptBootstrap;
import cn.garymb.ygomobile.game.chat.ChatInputUI;
import cn.garymb.ygomobile.game.deck.DeckEditorManager;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.GameFieldController;
import cn.garymb.ygomobile.game.gamefield.GameTopInfoManager;
import cn.garymb.ygomobile.game.replay.ReplayPlayer;
import cn.garymb.ygomobile.game.select.ShowDialogUtil;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.render.card.CardDetailPanel;
import cn.garymb.ygomobile.render.gamefieldview.GameFieldView;
import cn.garymb.ygomobile.render.spec.SpecEffectOverlay;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.ui.dialogs.lobby.CreateHostDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.DuelLogDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.EmotionDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.LanModeDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.MainMenuDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.PlayerWaitingDialog;
import cn.garymb.ygomobile.ui.dialogs.replay.ReplayModeDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.SettingsDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.SingleModeDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;
import cn.garymb.ygomobile.utils.CrashHandler;
import cn.garymb.ygomobile.utils.DialogLayerHost;
import cn.garymb.ygomobile.utils.DialogWindowHost;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.FullScreenUtils;
import cn.garymb.ygomobile.utils.ImePopupAdjuster;
import cn.garymb.ygomobile.utils.RightAlignedTiledDrawable;
import cn.garymb.ygomobile.utils.ScreenEdgeUtil;
import ocgcore.data.Card;
import ocgcore.DataManager;
import ocgcore.StringManager;


/**
 * 决斗主界面门面的抽象基类（自原 YGOProActivity 拆分的继承链顶层）：
 * 集中承载全部共享字段/常量、视图装配（setupFullScreen/initViews）、状态查询与
 * 对话框持有等核心成员；同包协作类（EngineCallbackDelegate / MainMenuNavigator /
 * BgmSceneController / GameSettingsApplier / DeckEditorViewHost）经包级私有直连本类共享状态。
 * 跨层调用经文末 abstract 钩子由链上下游类实现（拆分工艺与 DraggablePopupHelper 链一致）。
 */
public abstract class YGOProActivityBase extends AppCompatActivity {

    protected static final String TAG = "YGONativeGame";

    /**
     * 公共字符串管理器：初始化后可供整个类调用（对齐 CardDetailPanel.mStringManager 惯例）
     */
    public final StringManager mStringManager = DataManager.get().getStringManager();

    // 以下共享字段被同包协作类（EngineCallbackDelegate / MainMenuNavigator / BgmSceneController /
    // GameSettingsApplier / DeckEditorViewHost）经包级私有直连访问
    GameEngine engine;
    SoundManager soundManager;
    ImageLoader imageLoader;
    final Handler mainHandler = new Handler(Looper.getMainLooper());

    EngineCallbackDelegate engineCallback;
    protected MainMenuNavigator menuNav;

    // 自本门面拆出的同包协作件（构造仅需 this，均为被动委托，无初始化顺序依赖）
    final BgmSceneController bgmCtl = new BgmSceneController((YGOProActivity) this);
    final GameSettingsApplier settingsCtl = new GameSettingsApplier((YGOProActivity) this);
    final DeckEditorViewHost deckEditorHost = new DeckEditorViewHost((YGOProActivity) this);

    DeckEditorManager deckEditorManager;
    View layoutDeckEditor;

    LinearLayout layoutDeckControl;
    // layout_game_right 横竖屏根节点均为 LinearLayout（横屏内部再分决斗场层与底部功能行，
    // 六按钮与聊天输入框同在一行），消费点只用 View 级 API（可见性/背景/居中锚），
    // 声明为 View 兼容布局演进
    View layoutGameRight;
    /**
     * 竖屏顶部面板（卡片详情+时点/录像/卡组按钮行，占屏高 1/3）；横屏无此节点，全程空保护
     */
    View layoutGameTopPanel;
    View layoutGameContent;

    FrameLayout dialogContainer;
    protected MainMenuDialog mainMenuDialog;
    LanModeDialog lanModeDialog;
    CreateHostDialog createHostDialog;
    // 单机/录像选择窗同样持实例跨关闭复用：首次 show 初始化后关闭仅隐藏，重新打开走
    // reshow 回到关闭前的选择状态（用户规格，与 LanModeDialog/CreateHostDialog 同模式）
    SingleModeDialog singleModeDialog;
    ReplayModeDialog replayModeDialog;
    PlayerWaitingDialog playerWaitingDialog;

    EditText etChatInput;
    protected EmotionDialog emotionDialog;
    protected DuelLogDialog duelLogDialog;
    /**
     * 当前设置弹窗实例：显示中再次点击设置按钮应隐藏它而非叠开新的（横竖屏同一入口）
     */
    protected SettingsDialog settingsDialog;

    /**
     * 点击撤回上一步时被即时隐藏的询问弹窗快照（YesOrNoDialog）：撤回被拒且询问未被
     * 屏障路径重派时逐个恢复显示；撤回被接受（onUndoResync）时询问已被撤销，快照作废
     */
    protected final List<YesOrNoDialog> undoHiddenDialogs = new ArrayList<>();

    /**
     * 点击撤回瞬间是否除询问窗外还收口了其它应答类弹窗（选卡/确认/选项/宣言/表示形式）：
     * 这类窗没有可原地恢复的实例快照（弹完即只留静态 current 引用），被拒时只能按最近询问
     * 快照重派发重建；未被收口时维持旧的「恢复询问窗实例」路径，不重派发以免把已答完的旧询问
     * 弹回。标志随 clearUndoHiddenDialogs 一并作废，consumeUndoClosedQuestionDialog 读后复位。
     */
    protected boolean undoClosedQuestionDialog;

    /**
     * 点击撤回瞬间被作废的连锁询问现场备份：连锁窗静态引用（handleChainCancel 据此重新弹出）
     * 与强制连锁标志（决定「取消操作」是否允许）。撤回被拒恢复询问窗时必须一并回灌，否则
     * 连锁询问窗虽然重新可见，却因静态引用为空而使「取消操作」认不到自己那张窗。
     */
    protected YesOrNoDialog undoChainQueryBackup;
    protected boolean undoChainForcedBackup;

    /** 取用并复位「撤回瞬间收口过其它应答弹窗」标志（撤回被拒的恢复路径判定用） */
    public boolean consumeUndoClosedQuestionDialog() {
        boolean closed = undoClosedQuestionDialog;
        undoClosedQuestionDialog = false;
        return closed;
    }

    /**
     * 当前正在显示的投降确认对话框：显示期间（直至其消失）忽略投降按钮的重复点击，
     * 避免玩家多次点击弹出多个投降确认对话框（用户规格，竖屏/横屏按钮共用本入口）
     */
    protected YesOrNoDialog surrenderDialog;

    volatile boolean isGameStarted = false;

    CardDetailPanel cardDetailPanel;
    protected ChatInputUI chatInputUI;
    GameTopInfoManager topInfoManager;
    GameFieldController fieldCtl;
    ShowDialogUtil dialogUtil;
    protected boolean exitOnReturn = true;
    protected int directEnterMode = 0; // 0=normal, 1=replay dialog, 2=single dialog
    protected FullScreenUtils mFullScreenUtils;

    /**
     * 输入法遮挡补偿是否已挂到内容容器（Activity 实例内只挂一次：setContentView 只换
     * android.R.id.content 的子节点，容器本体跨旋转重建存活）
     */
    private boolean imeBottomCoverHooked;
    /** 键盘升降动画/窗口重排的中间帧不可信，insets 下发后再延迟复查一次 */
    private final Runnable imeBottomCoverRecheck = this::applyImeBottomCover;
    /**
     * 息屏→亮屏周期内冻结显示方向：息屏即锁定当前方向，重新亮屏时保持息屏前布局，
     * 不切换横竖屏（用户规格）；冻结经 wakeRotationWatcher 在亮屏后物理姿态跨轴变化时
     * 解除，才按“游戏横屏锁定/竖屏锁定”设置决定是否允许旋转
     */
    protected boolean wakeRotationFrozen = false;
    /** 息屏时刻的显示方向（ORIENTATION_LANDSCAPE/PORTRAIT），供亮屏后姿态比对 */
    protected int frozenOrientation = Configuration.ORIENTATION_UNDEFINED;
    /** 亮屏后的物理姿态监听：姿态轴与息屏前不同时解除冻结并按设置恢复旋转 */
    protected OrientationEventListener wakeRotationWatcher;
    /** 前台可交互状态（onResume→onPause 区间）：息屏广播在 onPause 之前送达，时序可靠 */
    protected boolean uiResumed = false;

    /** 息屏/亮屏系统广播：游戏在前台时息屏冻结旋转；亮屏补处息屏广播未收到的快速开关屏 */
    protected final BroadcastReceiver screenStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                if (!isFinishing() && uiResumed) freezeWakeRotation();
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                if (!isFinishing() && uiResumed && !wakeRotationFrozen) freezeWakeRotation();
            }
        }
    };
    protected String currentBgPath;
    /**
     * 最近一次解码成功的背景图（竖屏下另挂到 layout_game_right 区域平铺背景，旋转重建后据此重贴）
     */
    protected Bitmap lastBgBitmap;

    // 最近一次加入/创建房间的连接信息：断线或决斗结束返回局域网主界面时回显
    String lastJoinNickname = "";
    String lastJoinHost = "";
    int lastJoinPort = 0;
    String lastJoinRoomName = "";
    // 上一局主机/加入密码：决斗结束或退出玩家等待重新显示 LanModeDialog 时回填房间密码（用户规格，不清空）
    String lastJoinPassword = "";
    // 纯单人建主来源区分：仅当由 SingleModeDialog 纯单人页确定时置 true（退出等待应回 MainMenuDialog），
    // 由 LanMode→CreateHostDialog 勾选纯单人时保持 false（退出等待仍回 LanModeDialog）
    public boolean soloLaunchedFromSingleMode = false;

    /**
     * 本次会话是否由 SingleModeDialog 开启（人机建主 / 纯单人建主 / 残局开局时置真）。
     * <p>{@code MainMenuNavigator.onExitWaiting} 只处理「退出等待界面」（对局尚未开始）的
     * bot→SingleModeDialog 导航；一旦对局已开始并进入决斗界面，退出走
     * {@code YGOProActivity.returnToLanMain}，那里只按 lastJoinHost 在 LanModeDialog 与
     * MainMenuDialog 之间选路，不知道本局来自单人页，于是直接落到主菜单（用户反馈）。
     * 本位就是补上这段缺失的来源记录，由 returnToLanMain 消费后立即清零。
     */
    public boolean singleModeSession = false;

    /**
     * 主进程内当前存活的决斗界面实例（{@code YGOProActivity} 为 singleTop 且与 MainActivity 同
     * task/同进程，故至多一个）：外部入口（{@code GameUriManager} 打开 .yrp/.lua）据此判「是否正在
     * 进行游戏」。{@code YGOStarter.isGameRunning} 只认经典界面的 {@code :game} 进程，认不到本 UI，
     * 不能拿它代替。
     */
    private static volatile YGOProActivityBase liveInstance;

    /** 决斗界面存活实例登记（onCreate 末尾写入，onDestroy 仅在仍是自己时清除，避免踩掉重建后的新实例） */
    protected void publishLiveInstance() {
        liveInstance = this;
    }

    protected void revokeLiveInstance() {
        if (liveInstance == this) liveInstance = null;
    }

    /**
     * 当前是否正在进行一场游戏（局域网对战/人机/残局/观战，含房间等待与结算收尾）：
     * 外部打开 .yrp 一类「整界面接管」的入口据此让位并提示，不得把玩家从对局里拽去播录像。
     * 无存活实例（尚未进过决斗界面/已销毁）同样为假。
     */
    public static boolean isGameDuelBusy() {
        YGOProActivityBase act = liveInstance;
        return act != null && act.isDuelSessionBusy();
    }

    /**
     * 静态查询：决斗界面是否被一场会话占住—对局进行中，或正在播放录像。外部打开 .lua 起残局
     * 用本判据（外部打开 .yrp 用 {@link #isGameDuelBusy}）。
     * <p>为何两者判据不同：录像之间可以互相切（上一个录像的残留已由 {@code ReplayPlayer} 的会话
     * 作废链路收干）；而残局是另一场本地引擎会话，与回放共用同一条实况管线与同一个
     * {@code GameField}，回放投喂线程还活着时起残局，两路消息会并行写同一张场（即用户反馈的
     * 卡片互相串片），必须一并拦下。
     */
    public static boolean isDuelOrReplayBusy() {
        YGOProActivityBase act = liveInstance;
        return act != null && (act.isDuelSessionBusy() || act.isReplaySessionActive());
    }

    /**
     * 本实例是否处于对局语境：状态机在连接/入房/开局/猜拳/换side/结算任一节点，或结算收尾待点
     * 确定（{@code duelEndHandling}），或残局/纯单人会话进行中、与主机链路仍连着。
     * <p>不用 {@code isGameStarted} 当判据：它只在 returnToLanMain 落下，残局加载失败这类
     * “引擎已回 IDLE、界面还停在决斗页”的残影会把它变成永久误拦。
     * <p>录像回放不算对局：回放中再从外部点播 yrp 属「换片」，由 {@code ReplayPlayer} 的会话作废
     * 链路正常接管（不在此拦，否则用户再也无法从外部切录像）。
     * <p>主菜单/局域网设置/卡组编辑/资源检查阶段均为假，外部打开照常播放。
     */
    public boolean isDuelSessionBusy() {
        GameEngine eng = engine;
        if (eng == null) return false;
        ReplayPlayer rp = eng.replayPlayer;
        if (eng.replayMode || (rp != null && rp.isUiSessionAlive())) return false;
        if (engineCallback != null && engineCallback.isDuelEndHandling()) return true;
        switch (eng.getState()) {
            case CONNECTING:
            case LOBBY:
            case DECK_SELECT:
            case HAND_SELECT:
            case TP_SELECT:
            case DUELING:
            case SIDING:
            case DUEL_END:
                return true;
            default:
                break;
        }
        // 状态机之外再按会话真实信号兜一层（残局/纯单人不保证走满上面每个节点）
        return eng.isSingleMode || eng.soloMode || eng.isStarted() || eng.isInDuel()
                || eng.isSiding() || eng.isSpectator()
                || (eng.getClient() != null && eng.getClient().isConnected());
    }

    protected void setupFullScreen() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (getSupportActionBar() != null) {
            getSupportActionBar().hide();
        }
        if (mFullScreenUtils == null) {
            mFullScreenUtils = new FullScreenUtils(this, AppsSettings.get().isImmerSiveMode());
            mFullScreenUtils.onCreate();
        }
        mFullScreenUtils.fullscreen();
        // Dialog 宿主窗（单人/局域网 lobby 窗）跟随本 Activity 重下一次窗口尺寸：WMS 在窗口首次
        // 添加时把 MATCH_PARENT 解析成当时的屏幕像素值，旋转后不重下就停在旧方向大小——新方向
        // 多出的半屏无人绘制（下半屏变黑）且旧边界外的触摸不会送达（看似界面卡死）。
        // 放在 fullscreen() 之后，是为了让宿主窗同步到刚下发的沉浸标志（含 HIDE_NAVIGATION）；
        // 否则本窗只隐状态栏不隐导航栏，横屏会重新露出手势托盘。
        // 本入口覆盖 onCreate / 旋转重建 / onResume / 亮屏解冻全部四条路径。
        DialogWindowHost.refreshAllForOrientation(this);
        // 大厅宿主窗（LanMode 等层）：窗口按新屏幕重解后，窗内每一层的面板尺寸也要按新方向
        // 重算，否则横屏限宽 2/3 的层重显到竖屏（或反向）会沿用旧比例而显示不完
        DialogLayerHost.refreshAllForOrientation(this);
        // 输入法遮挡补偿监听挂在内容容器（android.R.id.content）上：视图树重建后补一次
        // insets 下发，让新 layout_game_right 立即按当前键盘覆盖高度让位（键盘未开时为 0，无副作用）
        View content = findViewById(android.R.id.content);
        if (content != null) content.requestApplyInsets();
    }

    protected void initViews() {
        dialogContainer = findViewById(R.id.dialog_container);
        layoutDeckControl = findViewById(R.id.layout_deck_control);
        layoutGameRight = findViewById(R.id.layout_game_right);
        layoutGameTopPanel = findViewById(R.id.layout_game_top_panel);
        layoutGameContent = findViewById(R.id.layout_game_content);
        if (layoutGameContent != null) layoutGameContent.setVisibility(View.GONE);
        etChatInput = findViewById(R.id.et_chat_input);

        // 初始化聊天输入框 UI 管理器
        chatInputUI = new ChatInputUI(this, null);
        chatInputUI.bindChatInput(etChatInput);

        // 设置聊天消息监听器
        chatInputUI.setOnChatMessageListener(message -> {
            if (engine != null && engine.getClient() != null) {
                engine.sendChat(message);
            }
        });

        // 停用聊天后输入框转卡片关键词检索：输入法点发送即用卡组编辑同源规则检索并弹结果列表
        chatInputUI.setOnKeywordSearchListener(keywords -> {
            if (cardDetailPanel != null) {
                cardDetailPanel.showKeywordSearchResult(keywords);
            }
        });

        // 聊天：输入法把输入框抬高时，所有在显弹窗（决斗中的是/否询问、宣言类、
        // 猜拳、先后攻、位置选择、卡片选择/显示、决斗记录、文本输入等，各 dialog 自行向
        // ImePopupAdjuster 登记）统一抬成「底边紧贴输入框上沿」，不再与输入框/键盘互相遮挡；
        // 输入法收起后各弹窗回到 layout_game_right 中央（区域锚定由工具类还原时补做）。
        // 例外：玩家等待弹窗按用户新规格不再登记（它铺满窗口且含席位名输入框，抬升路径
        // 反复闪动仍遮挡输入框），改为 ADJUST_NOTHING 原位不动 + 可自由拖动让位
        chatInputUI.setImeVisibilityListener(new ChatInputUI.ImeVisibilityListener() {
            @Override
            public void onImeShown() {
                ImePopupAdjuster.notifyImeShown(etChatInput);
            }

            @Override
            public void onImeHidden() {
                ImePopupAdjuster.notifyImeHidden();
                // 输入法收起：把血条下方各带（双方聊天行/弹幕带/提示带）重锚回正在落定的血条位置
                //（未落定时由本调用自行按轮等待，不采压缩中间态），消除抬键盘期间发出的记录
                // 顶在屏幕顶部、降回后不回位的问题（用户反馈）
                if (fieldCtl != null) fieldCtl.repinHudBands();
            }
        });
        // 提早把聊天输入框登记进联动工具：静置期采样其屏幕上沿基准，供联动弹窗
        // （如决斗记录）按「输入框是否真被抬高」的几何判定抬升/回位（不随输入法显隐事件翻转闪动）
        ImePopupAdjuster.bindChatInput(etChatInput);

        cardDetailPanel = new CardDetailPanel((YGOProActivity) this);
        cardDetailPanel.bindViews();
        // 聊天输入框/聊天开关初始可见性：停用聊天设置与抑制场景（卡组编辑/录像/残局）
        // 统一核算（对齐 gframe wChat：停用聊天与无聊天对象场景均隐藏）
        updateChatUIVisibility();
        topInfoManager = new GameTopInfoManager((YGOProActivity) this, mainHandler);
        topInfoManager.initViews();
        // 聊天输入框随 gameTopInfo 同一 HUD 系数等比例缩放（平板上固定 dp 输入框极细难点）
        if (chatInputUI != null) chatInputUI.bindHudScale(topInfoManager);
        fieldCtl = new GameFieldController((YGOProActivity) this, mainHandler, topInfoManager);
        fieldCtl.create();

        // 左上角 FPS 实时显示——GameFieldView 每秒回调帧率到主线程刷新 tv_fps
        final TextView tvFps = findViewById(R.id.tv_fps);
        if (tvFps != null) {
            View gv = findViewById(R.id.game_field_view);
            if (gv instanceof GameFieldView) {
                ((GameFieldView) gv).setOnFpsListener(fps -> tvFps.setText("FPS " + fps));
            }
        }

        setWindowBackground(Constants.CORE_SKIN_PATH + "/" + Constants.CORE_SKIN_BG_MENU);
        // 竖屏贴屏底的两行按钮按屏幕底部实际显示范围左右内缩（圆角屏避让）
        applyPortraitBottomEdgeInsets();
        // 新版系统输入法不再压缩 Activity 窗口：手动补偿决斗区底部让位（见方法注释）
        installImeBottomCover();
    }

    /**
     * 新版系统输入法遮挡补偿（用户规格：与 Android 11 一致——点聊天输入框时输入框与 6 按钮
     * 一起抬高、GameFieldView 临时缩小，收起键盘后 6 按钮回到紧贴屏幕底边）：
     * Android 15+ 强制边缘到边 / 部分新 ROM 已不再因输入法压缩 Activity 窗口，键盘直接盖在
     * layout_game_right 底部的聊天行上，玩家看不见正在输入的文字（用户反馈：Android 11 正常，
     * 最新 Android 异常）。此处监听内容容器的 window insets，把「窗口未被系统压缩、但键盘
     * 盖在窗口上」的高度补给 layout_game_right 的底部内边距：整块决斗区按键盘高度上收，
     * 底部行随之上移、GameFieldView 相应临时缩小；键盘收起后内边距清零，6 按钮回到贴底。
     * <p>只在「窗口仍占满整屏（未被 WMS 压缩）且 ime inset > 0」或「可视帧被侵占超过屏高
     * 15%」时才补——Android 11 的 adjustResize 已把窗口压到键盘上方，两个判据都不成立，
     * 不会双重抬高。监听挂在 android.R.id.content（旋转重建只换其子节点）上跨重建存活，
     * layout_game_right 每次按 id 现取。
     */
    private void installImeBottomCover() {
        if (imeBottomCoverHooked) return;
        View content = findViewById(android.R.id.content);
        if (content == null) return;
        imeBottomCoverHooked = true;
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            applyImeBottomCover(insets);
            // 键盘升降带动画、窗口重排也有延迟：落定后再补一次（中间帧不可信）
            v.removeCallbacks(imeBottomCoverRecheck);
            v.postDelayed(imeBottomCoverRecheck, 120L);
            return insets;
        });
        content.requestApplyInsets();
    }

    /** 按当前窗口 insets 重算底部补偿（延迟复查入口） */
    private void applyImeBottomCover() {
        View content = findViewById(android.R.id.content);
        if (content == null || !content.isAttachedToWindow()) return;
        applyImeBottomCover(content.getRootWindowInsets());
    }

    /** 按 insets/可视帧计算键盘覆盖高度并下发到 layout_game_right 的底部内边距（幂等） */
    private void applyImeBottomCover(WindowInsets insets) {
        View right = findViewById(R.id.layout_game_right);
        View decor = getWindow() == null ? null : getWindow().getDecorView();
        if (right == null || decor == null) return;
        int height = decor.getHeight();
        if (height <= 0) return;
        int cover = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && insets != null) {
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            int screenHeight = getResources().getDisplayMetrics().heightPixels;
            // 窗口仍占满整屏（未被系统压缩）时键盘才是「盖在窗口上」，需自行让位；
            // adjustResize 生效的旧系统窗口高度已减掉键盘，不会走到这里
            int tolerance = Math.max(1, Math.round(
                    2 * getResources().getDisplayMetrics().density));
            if (ime > 0 && height >= screenHeight - tolerance) {
                cover = ime;
            }
        }
        if (cover == 0) {
            // 旧系统/个别 ROM 的 insets 不可靠时，按可视帧被输入法侵占的高度兜底
            Rect frame = new Rect();
            decor.getWindowVisibleDisplayFrame(frame);
            int occluded = height - frame.bottom;
            if (occluded > height * 0.15f) cover = occluded;
        }
        if (cover < 0) cover = 0;
        if (right.getPaddingBottom() == cover) return;
        right.setPadding(right.getPaddingLeft(), right.getPaddingTop(),
                right.getPaddingRight(), cover);
    }

    /**
     * 竖屏两处贴屏幕底缘的横向按钮行（决斗底部 6 按钮 + 聊天输入框、卡组编辑器底部
     * 设置/音乐按钮行）按屏幕底部实际显示范围设置左右内缩，避开圆角屏的物理裁切；
     * 横屏走各自侧栏布局不受影响，卡组编辑器行此刻仍为 GONE 但内缩只依赖窗口 insets，
     * 显示后无需再算（旋转重建后视图树换新，由 rebuildUiForOrientation 重新应用）
     */
    protected void applyPortraitBottomEdgeInsets() {
        ScreenEdgeUtil.applyBottomRowInset(findViewById(R.id.layout_bottom_action_row));
        ScreenEdgeUtil.applyBottomRowInset(findViewById(R.id.layout_deck_side_buttons));
    }
    // === 供三个UI管理类回调的桥接方法 ===

    public GameEngine getEngine() {
        return engine;
    }

    public int getCurrentSelectType() {
        return cardDetailPanel.getSelectType();
    }

    /**
     * 当前回放播放器（{@link GameEngine} 的常驻协作件，与实况管线共用同一个 GameField /
     * GameFieldView，故不再需要「当前回放引擎」这种可空引用；未就绪时返回 null）
     */
    public ReplayPlayer getReplayPlayer() {
        return engine != null ? engine.replayPlayer : null;
    }

    public void quitReplay() {
        ReplayModeDialog.quitReplay((YGOProActivity) this);
    }

    /**
     * 回放会话切换点（退出与起播）的居中特效收口：丢弃上一场在播/排队的召唤、发动、胜负大图与
     * 阶段文字，并取消青框高亮的到期定时器（委托 {@code EngineCallbackDelegate}）。
     * <p>为何需要单独入口：该收口原本只挂在 {@code GameState.DUELING} 的回调里，而回放刻意不进
     * DUELING，整个回放周期里无人调用；不收口则上一场排队的卡片大图会在新录像中央继续播。
     * <p>必须在主线程调用（覆盖层是 PopupWindow）。必须在 {@code ReplayPlayer.stop()} 之后调用，
     * 否则被丢弃队列里的旧消息入队动作会把特效重新排回来。
     */
    public void clearReplaySpecEffects() {
        if (engineCallback != null) engineCallback.clearSpecEffectsForNewDuel();
    }

    /**
     * 声音 / 音乐静音切换（实现见 {@link GameSettingsApplier}）
     */
    public void toggleSoundMute() {
        settingsCtl.toggleSoundMute();
    }

    /**
     * 决斗速度开关（对齐 gframe imgQuickAnimation 点击切换 quick_animation 并保存）
     */
    public void toggleQuickAnimation() {
        settingsCtl.toggleQuickAnimation();
    }
    // === Main Menu ===

    public MainMenuDialog getMainMenuDialog() {
        if (mainMenuDialog == null) {
            mainMenuDialog = new MainMenuDialog((YGOProActivity) this);
        }
        return mainMenuDialog;
    }

    public GameFieldController getFieldCtl() {
        return fieldCtl;
    }
    /**
     * 模态对话框（是/否、卡片选择/确认、命令菜单）显示——禁用决斗场三个阶段按钮
     */
    public void notifyGameDialogShown(Object dialog) {
        if (fieldCtl != null) fieldCtl.onModalDialogShown(dialog);
    }

    /**
     * 模态对话框隐藏——恢复决斗场三个阶段按钮
     */
    public void notifyGameDialogHidden(Object dialog) {
        if (fieldCtl != null) fieldCtl.onModalDialogHidden(dialog);
    }

    public GameTopInfoManager getTopInfoManager() {
        return topInfoManager;
    }

    // === drawspec 特效覆盖层（居中动作文本 / 观战与系统消息弹幕宿主，委托 EngineCallbackDelegate 持有） ===

    /**
     * drawspec 覆盖层按需创建（弹幕入场用；与特效回调共用同一实例）
     */
    public SpecEffectOverlay obtainSpecOverlay() {
        return engineCallback != null ? engineCallback.ensureSpecOverlay() : null;
    }

    /**
     * 已存在的 drawspec 覆盖层（不创建）：弹幕全部移除后的空闲收口用
     */
    public SpecEffectOverlay getSpecOverlay() {
        return engineCallback != null ? engineCallback.peekSpecOverlay() : null;
    }
    public ShowDialogUtil getDialogUtil() {
        if (dialogUtil == null) {
            dialogUtil = new ShowDialogUtil((YGOProActivity) this, imageLoader, mainHandler);
        }
        return dialogUtil;
    }

    public CardDetailPanel getCardDetailPanel() {
        return cardDetailPanel;
    }

    public ImageLoader getImageLoader() {
        return imageLoader;
    }

    public View getDialogContainer() {
        return dialogContainer;
    }

    public void setLanModeDialog(LanModeDialog dialog) {
        lanModeDialog = dialog;
    }

    public LanModeDialog getLanModeDialog() {
        return lanModeDialog;
    }

    public void setSingleModeDialog(SingleModeDialog dialog) {
        singleModeDialog = dialog;
    }

    public SingleModeDialog getSingleModeDialog() {
        return singleModeDialog;
    }

    public void setReplayModeDialog(ReplayModeDialog dialog) {
        replayModeDialog = dialog;
    }

    public ReplayModeDialog getReplayModeDialog() {
        return replayModeDialog;
    }

    public void setPlayerWaitingDialog(PlayerWaitingDialog dialog) {
        playerWaitingDialog = dialog;
        if (playerWaitingDialog != null) {
            playerWaitingDialog.setCardNameResolver(this::getCardDisplayName);
        }
    }

    public PlayerWaitingDialog getPlayerWaitingDialog() {
        return playerWaitingDialog;
    }

    public SoundManager getSoundManager() {
        return soundManager;
    }

    /**
     * 供 LanModeDialog 静态入口构造时接线：返回承载 OnLanModeListener 的协作实例
     */
    public LanModeDialog.OnLanModeListener getDialogNavListener() {
        return menuNav;
    }

    /**
     * 供 PlayerWaitingDialog 静态入口构造时接线：返回承载 OnPlayerWaitingListener 的协作实例
     */
    public PlayerWaitingDialog.OnPlayerWaitingListener getPlayerWaitingListener() {
        return menuNav;
    }

    /**
     * STOC_JOIN_GAME 已到达：由 {@code EngineCallbackDelegate.onJoinGame} 转发。只有真正入房后
     * 才隐去来源弹窗并弹出玩家等待界面（对齐 gframe：wHostPrepare 随 Handle_STOC_JOIN_GAME 出现）。
     */
    void onRoomJoinAck() {
        if (menuNav != null) menuNav.onRoomJoined();
    }

    /**
     * 建立连接/入房失败（等待回执期间收到 DISCONNECTED）：恢复局域网/建主弹窗按钮并留在原界面。
     *
     * @return true 表示本次失败已由弹窗入口收尾，调用方不再走 {@code returnToLanMain} 换界面
     */
    boolean onLanJoinAborted() {
        return menuNav != null && menuNav.onRoomJoinAborted();
    }

    /**
     * 外部 uri / 卡商页直连入口：登记“等到 STOC_JOIN_GAME 才进等待界面”后再后台连接
     */
    void beginDirectRoomJoin(String nickname) {
        if (menuNav != null) menuNav.beginDirectRoomJoin(nickname);
    }

    /**
     * 集中决策当前场景 BGM 并交 SoundManager 播放（实现见 {@link BgmSceneController}），
     * 必须在主线程调用。
     */
    public void updateBGM() {
        bgmCtl.update();
    }

    /**
     * 决斗判定胜负时设置 BGM 胜负覆盖并刷新场景
     * （对齐 Game::playBGM 的 dInfo.isFinished && showcardcode==1/2/3 分支）
     */
    public void setBgmDuelResult(boolean selfWon) {
        bgmCtl.setDuelResult(selfWon);
    }

    /**
     * 崩溃诊断场景名（{@link CrashHandler#setScene}）集中核算：决斗内卡组编辑器在显示 →
     * {@code 游戏-决斗内卡组编辑}（处于批量勾选时再带一级子态）；决斗真正进行中 →
     * {@code 游戏-横屏决斗场}；其余（主菜单 / 建主 / 等待大厅）→ {@code 游戏-菜单与大厅}。
     * <p>决斗判据取 {@link BgmSceneController#isDuelActive()} 而非 layout_game_right 可见性：
     * 玩家等待/大厅聊天同样会让 game_right 可见，据其判定会把大厅误报成决斗场（与 BGM 同一口径）。
     * <p>调用点：卡组编辑器的显示/隐藏收口（{@link DeckEditorViewHost}）与批量勾选模式进出
     * （{@code DeckBatchSelectionManager}）；{@code showGameUI} / {@code hideGameUI} 仍自报各自场景。
     * 目的：让「栈里没有应用帧」的框架层崩溃（如安卓 7.x 的 Toast BadTokenException）也能定位到页面。
     */
    public void updateCrashScene() {
        String scene;
        if (layoutDeckEditor != null && layoutDeckEditor.getVisibility() == View.VISIBLE) {
            scene = "游戏-决斗内卡组编辑";
            if (deckEditorManager != null && deckEditorManager.isBatchSelectionMode()) {
                scene = scene + "-批量勾选";
            }
        } else if (bgmCtl.isDuelActive()) {
            scene = "游戏-横屏决斗场";
        } else {
            scene = "游戏-菜单与大厅";
        }
        CrashHandler.getInstance().setScene(scene);
    }

    public void hideGameUI() {
        // 离开决斗场即切出对局/回放语境，崩溃诊断场景跟着回退
        CrashHandler.getInstance().setScene("游戏-菜单与大厅");
        // 退出对战（layout_game_right 隐藏）即离开决斗语境：清除 BGM 决斗进行标志与
        // 上一局残留的胜负覆盖（对齐 dInfo.isStarted / isFinished 复位），末尾 updateBGM 切回 MENU/DECK
        bgmCtl.leaveDuel();
        fieldCtl.hide();
        cardDetailPanel.onGameUIHidden();
        // 退出对战（layout_game_right 隐藏）时，一并关闭正在显示的表情面板
        if (emotionDialog != null) emotionDialog.dismiss();
        // 退出对战时关闭正在显示的宣言类对话框（属性/数字/种族），避免残留弹窗遮挡返回界面
        if (dialogUtil != null) dialogUtil.dismissAnnounceDialogs();
        // 关闭日志面板并清空记录（对齐桌面版 CloseDuelWindow 的 lstLog->clear）；聊天tab 同生命周期一并清空
        if (duelLogDialog != null) duelLogDialog.dismiss();
        DuelLogDialog.clearLogs();
        DuelLogDialog.clearChats();
        if (dialogContainer != null) dialogContainer.setVisibility(View.GONE);
        if (layoutGameRight != null) layoutGameRight.setVisibility(View.GONE);
        setGameTopPanelVisible(false);
        if (layoutGameContent != null) layoutGameContent.setVisibility(View.GONE);
        // 决斗场已隐藏：FPS 角标同步隐藏（用户规格：仅决斗进行中显示）
        updateFpsVisibility();
        // 离开决斗场后重算聊天 UI：layoutDeckEditor 显隐此时已定型，输入框/开关按场景归位
        updateChatUIVisibility();
        // 离开决斗场后重算场景：duelActive 已置假 → 非卡组编辑则回 MENU（修正结束一局后
        // WIN/LOSE 音乐残留不回菜单的问题）
        updateBGM();
    }

    protected void showGameUI() {
        CrashHandler.getInstance().setScene("游戏-横屏决斗场");
        // 新开一局/回放：置决斗进行标志并清除上一局残留的 BGM 胜负覆盖（刚开局按 DUEL 走）
        bgmCtl.enterDuel();
        setWindowBackground(Constants.CORE_SKIN_PATH + "/" + Constants.CORE_SKIN_BG);
        getMainMenuDialog().hideMainMenu();
        if (layoutGameContent != null) layoutGameContent.setVisibility(View.VISIBLE);
        if (layoutGameRight != null) layoutGameRight.setVisibility(View.VISIBLE);
        // 竖屏顶部面板（卡片详情 + 时点/录像/卡组按钮行）与决斗场同进同退
        setGameTopPanelVisible(true);

        // layout_game_right 显示第一时间初始化顶部信息：头像/玩家名称/房间血量（猜拳前可见）
        if (topInfoManager != null) topInfoManager.prepareForDisplay();

        fieldCtl.show();
        cardDetailPanel.onGameUIShown();
        if (dialogContainer != null) dialogContainer.setVisibility(View.VISIBLE);
        // 决斗场开始显示：点亮 FPS 角标
        updateFpsVisibility();
        // 进入决斗场重算聊天 UI（对齐 gframe：回放/残局这些无聊天对象的场景显示 GameUI 时
        // 隐藏 wChat；正常决斗/观战显示），覆盖退出录像后残留的隐藏态
        updateChatUIVisibility();
        updateBGM();
    }
    void saveLastConnectionInfo(String nickname, String host, int port, String roomName, String password) {
        lastJoinNickname = nickname != null ? nickname : "";
        lastJoinHost = host != null ? host : "";
        lastJoinPort = port;
        lastJoinRoomName = roomName != null ? roomName : "";
        lastJoinPassword = password != null ? password : "";
    }
    public void setWindowBackground(String relativePath) {
        String path = AppsSettings.get().getResourcePath() + "/" + relativePath;
        if (TextUtils.equals(path, currentBgPath)) {
            // 命中缓存也要重贴区域背景：旋转重建后 layout_game_right 是新视图树实例，背景已丢
            updateFieldRegionBackground();
            return;
        }
        File file = new File(path);
        if (file.exists()) {
            try {
                Bitmap bitmap = BitmapFactory.decodeFile(path);
                if (bitmap != null) {
                    currentBgPath = path;
                    // 存原始解码位图（不预旋转）；窗口/区域背景的实际朝向由
                    // updateFieldRegionBackground 按当前屏幕方向派生，旋转切换时自动重算
                    lastBgBitmap = bitmap;
                    // 按当前方向应用背景（竖屏旋转为纵向，横屏用原图）
                    updateFieldRegionBackground();
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to load background: " + relativePath, e);
            }
        }
    }

    /**
     * 按当前屏幕方向应用背景图（用户规格）：
     * <ul>
     * <li>横屏：直接用原始横向图作窗口背景，layout_game_right 不设区域背景（透出窗口原图）；</li>
     * <li>竖屏：不再把横向图旋转 90° 后按高等比 REPEAT 平铺——旋转得到的纵向图窄于屏宽，
     * 平铺补边会在屏幕正中留下可见的图片拼贴边（历史 PlayerWaitingDialog 竖屏背景“正中显示
     * 图片边缘”根因）。改为保持原本横向图，用 {@link RightAlignedTiledDrawable} 以<b>基准区</b>
     * （顶部面板底缘以下，即 layout_game_right 那一段；顶部面板未显示时退回整窗口）为基准做
     * cover 缩放并右对齐（只显示图片最右侧的部分，左侧超出屏幕的部分被裁掉，X 方向
     * CLAMP 不再平铺补边）：窗口背景与 layout_game_right 区域背景共用同一映射，区域显示的就是
     * 它实机宽度所处位置的那一片图，两者逐像素连续、无拼接缝——决斗(bg.jpg)/卡组编辑(bg_deck.jpg)/
     * 大厅等待界面同规格。基准区之上（卡片详情那一段）按用户规格不得透出背景图：窗口背景的宿主是
     * 整个 DecorView，若不做处理会把图铺到顶部面板区域、且 cover 会按整屏高把图放大，故同一
     * drawable 传入顶部面板作锚视图并把该段重涂为与面板同色——背景高度止于 layout_game_right 顶部。</li>
     * </ul>
     * 原始解码位图不改动，故旋转切换（rebuildUiForOrientation）与缓存命中（setWindowBackground）都会重算。
     */
    void updateFieldRegionBackground() {
        if (lastBgBitmap == null || lastBgBitmap.isRecycled()) {
            if (layoutGameRight != null) layoutGameRight.setBackground(null);
            // 背景被清空同样改变了输入框所在处的明暗：一并重取检索态对比色
            if (chatInputUI != null) chatInputUI.refreshSearchContrast();
            return;
        }
        boolean portrait = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_PORTRAIT;
        if (portrait) {
            // 竖屏：保持原本横向图，右对齐裁剪左侧超出（每张单独实例，避免窗口背景与区域背景共享）。
            // 基准区取顶部面板底缘以下（用户规格：背景高度只到 layout_game_right 顶部，不得延伸到
            // 卡片详情区）；面板未显示（大厅聊天/主菜单，决斗场区升为整屏）时锚视图 isShown() 为假，
            // drawable 内部自行退回整窗口基准，与旧行为一致
            View anchor = topPanelForBackground();
            int aboveRegionColor = ContextCompat.getColor(this, R.color.ygopro_list_background);
            getWindow().setBackgroundDrawable(
                    new RightAlignedTiledDrawable(lastBgBitmap, anchor, aboveRegionColor));
            if (layoutGameRight != null) {
                layoutGameRight.setBackground(
                        new RightAlignedTiledDrawable(lastBgBitmap, anchor, aboveRegionColor));
            }
        } else {
            getWindow().setBackgroundDrawable(new BitmapDrawable(getResources(), lastBgBitmap));
            if (layoutGameRight != null) layoutGameRight.setBackground(null);
        }
        // 换肤/旋转重贴背景后输入框所在位置的实际背景已变：重取检索态的下划线与文字色
        if (chatInputUI != null) chatInputUI.refreshSearchContrast();
    }

    /**
     * 竖屏决斗背景基准区锚视图（顶部面板 layout_game_top_panel）：本字段在 initViews 与旋转重建
     * 里绑定，而首次 setWindowBackground 可能早于视图装配，故为空时按 ID 兜底再取一次；
     * 横屏布局无该节点，取不到就返回 null（调用处据此退回整窗口基准）。
     */
    private View topPanelForBackground() {
        if (layoutGameTopPanel == null) {
            layoutGameTopPanel = findViewById(R.id.layout_game_top_panel);
        }
        return layoutGameTopPanel;
    }

    /**
     * 竖屏顶部面板显隐（与 layout_game_right 的决斗/卡组编辑器生命周期同步）：
     * 决斗场显示/卡组编辑器（需卡片详情+卡组按钮）→ VISIBLE（占屏高 1/3，
     * layout_game_right 余 2/3）；菜单/大厅聊天 → GONE（不占位，区域升为整屏）。
     * 横屏布局无该节点，findViewById 为 null 时静默跳过。
     * <p>
     * 面板底缘就是竖屏背景图的基准区上边界（见 {@link #updateFieldRegionBackground}），切换后
     * 必须让窗口背景按新边界重画一次：否则“决斗结束回菜单”这类面板收起的过渡里，
     * 上一帧的背景仍按旧边界只铺下部 2/3，上方露出纯色空窗。
     * <p>
     * 顶部同时按刘海/挖孔安全区内缩：本界面用 {@code AppTheme.NativeGame}（windowFullscreen=true），
     * 窗口画到屏幕物理顶边，而面板第一行就是卡片名称，不避开就会被前置摄像头压住
     *（见 {@link ScreenEdgeUtil#applyTopCutoutInset}，幂等且只改 padding 不改面板底缘，背景区准不变）。
     */
    void setGameTopPanelVisible(boolean visible) {
        if (layoutGameTopPanel == null)
            layoutGameTopPanel = findViewById(R.id.layout_game_top_panel);
        if (layoutGameTopPanel != null) {
            layoutGameTopPanel.setVisibility(visible ? View.VISIBLE : View.GONE);
            ScreenEdgeUtil.applyTopCutoutInset(layoutGameTopPanel);
        }
        getWindow().getDecorView().invalidate();
    }

    /**
     * FPS 角标显隐集中核算（用户规格：仅决斗开始时、即 game_field_view 显示时展示，
     * 决斗结束后继续隐藏）：以 {@link View#isShown()} 为准——自身与全部祖先（
     * layout_game_content/layout_game_right）均可见才显示；大厅聊天期间决斗场被显式
     * GONE 也随之隐藏。isShown() 读可见性标志链，setVisibility 后立即可判不依赖布局帧。
     * 各决斗场显隐切换点（showGameUI/hideGameUI/进退大厅/旋转回显尾部）统一调用本方法。
     */
    void updateFpsVisibility() {
        TextView tvFps = findViewById(R.id.tv_fps);
        if (tvFps == null) return;
        View gv = findViewById(R.id.game_field_view);
        tvFps.setVisibility(gv != null && gv.isShown() ? View.VISIBLE : View.GONE);
    }
    /**
     * 按 AppsSettings 当前值统一应用已保存设置（音频 / 侧栏图标 / 动画速度 / 禁限表，
     * 实现见 {@link GameSettingsApplier}）
     */
    public void applySettingsToEngine() {
        settingsCtl.apply();
    }
    // === 决斗场内联交互（保留在门面：由卡片详情面板/聊天 UI 等直接调用的公共入口） ===

    /**
     * 聊天开关（对齐 gframe event_handler.cpp BUTTON_CHATTING）：
     * 停用状态（chkIgnore1=1）→ 启用：图标 tTalk、输入框恢复聊天态；
     * 启用状态 → 停用：图标改搜索 ic_search、输入框转卡片关键词检索态并清空已显示的聊天消息
     */
    public void toggleChatInput() {
        if (chatInputUI != null) {
            boolean enable = !chatInputUI.isChatEnabled();
            chatInputUI.toggleChatInput(enable, () -> {
                if (fieldCtl != null) {
                    fieldCtl.clearChatMessages();
                }
            });
            // 点击切换后立即同步图标（对齐 event_handler.cpp BUTTON_CHATTING）：
            // 停用聊天显示搜索图标、启用显示 tTalk，不再依赖设置对话框路径的 applySettingsToEngine
            if (cardDetailPanel != null) {
                cardDetailPanel.updateChatIcon(!enable);
            }
            // 切换后走统一场景核算重置输入框形态与可见性（ChatInputUI 内的直接显隐不感知抑制场景）
            updateChatUIVisibility();
        }
    }

    /**
     * 聊天 UI 抑制场景（用户规格对齐 gframe：这些场景不显示 wChat 聊天框）：
     * 卡组/副卡组编辑器、残局（single mode）、录像回放观看。观战不抑制（仍有聊天/弹幕对象）。
     */
    protected boolean isChatUiSuppressedScene() {
        if (layoutDeckEditor != null && layoutDeckEditor.getVisibility() == View.VISIBLE)
            return true;
        GameEngine eng = engine;
        if (eng == null) return false;
        if (eng.isSingleMode) return true;
        return isReplaySessionActive();
    }

    /**
     * 回放会话是否进行中或正在等加载（{@link ReplayPlayer#isUiSessionAlive()}：LOADING 或已在投喂）：
     * 与旋转回显的决斗语境快照、聊天 UI 抑制共用同一判据。
     * <p>主菜单重显入口（{@code MainMenuDialog.showMainMenu}）据此拦截：录像选择窗/设置窗的
     * {@code dismiss} 回调常在焦点变化或退场动画之后才触发 {@code restoreMainMenu}，而它尾部的
     * {@code hideGameUI()} 会把刚由 {@code enterReplayUI} 切过去的决斗场 UI 整层收起（layout_game_right
     * GONE → GL 曲面销毁 → 卡片动画不再推进，只剩窗口背景图），即用户反馈的「外部打开 yrp 后只有
     * 决斗背景、不显示场上卡片和决斗场、录像卡住」。
     * <p>判据取会话状态而非 {@code replayMode && isRunning}：外部打开时等卡数据/解析录像的 LOADING
     * 窗口可长达数十秒，该窗口内 {@code replayMode/isRunning} 均未置起，旧写法在窗口里到来的旋转重建
     * 会误判为非决斗语境而收起决斗场区，同一机制把回放变成「只有背景的静帧」。
     */
    public boolean isReplaySessionActive() {
        return engine != null && engine.replayPlayer != null
                && engine.replayPlayer.isUiSessionAlive();
    }

    /**
     * 聊天输入框与聊天开关按钮形态/可见性统一核算：停用聊天时输入框不再隐藏，而是就地
     * 转为卡片关键词检索框（背景下横线、发送走检索）；卡组编辑/录像/残局这些无聊天对象
     * 的抑制场景连检索框一并隐藏（卡组编辑自带自己的检索框），大厅保持聊天态。
     * 开关按钮（用户规格）不受停用聊天设置影响、仅抑制场景隐藏——停用后必须留着入口才能点回启用。
     * 卡组编辑/录像/残局进入与退出、旋转重建、设置变更均经此刷新（用户规格）。
     */
    public void updateChatUIVisibility() {
        boolean settingAllow = AppsSettings.get().getIntSettings("chkDisableChatting", 0) != 1;
        boolean suppressed = isChatUiSuppressedScene();
        if (etChatInput != null) {
            boolean lobby = playerWaitingDialog != null && playerWaitingDialog.isShowing();
            // 检索态仅在决斗场（含观战）生效：大厅仍是聊天主入口，不转检索
            boolean searchMode = !lobby && !settingAllow && !suppressed;
            if (chatInputUI != null) chatInputUI.setSearchMode(searchMode);
            // 输入框不再因「停用聊天」而被藏起（用户规格）：大厅也保持聊天态常驻，
            // 只有卡组编辑/录像/残局这些无聊天对象的抑制场景才隐藏（一律用 INVISIBLE 而非 GONE，
            // 竖屏底部聊天输入框为 weight 布局，GONE 会让左侧按钮组宽度跳变，INVISIBLE 保持占位稳定）
            boolean visible = !suppressed;
            etChatInput.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
        }
        if (cardDetailPanel != null) {
            // 停用聊天只清空已显示的聊天信息、输入框转检索态，开关恒可见（非抑制场景）
            cardDetailPanel.setChatToggleVisible(!suppressed);
        }
    }
    public String getCardDisplayName(int code) {
        if (code <= 0) return "???";
        Card card = DataManager.get().getCardManager().getCard(code);
        if (card != null && card.Name != null) return card.Name;
        return "Card#" + code;
    }

    // cross-layer hooks: implemented by downstream classes of the chain
    abstract void warmUpDuelEngine();

    abstract void initEngine();

    abstract void loadData();

    abstract void startWindbotListener();

    abstract boolean handleDirectIntent(Intent intent);

    abstract void enterLobbyChatUI();

    abstract void freezeWakeRotation();
}

