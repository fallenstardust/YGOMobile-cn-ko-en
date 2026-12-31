package cn.garymb.ygomobile.game.engine;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.EffectActivatableHints;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.replay.ReplayPlayer;

import android.os.Handler;
import android.os.Looper;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.engine.LuaScriptEngine;
import cn.garymb.ygomobile.engine.OcgDuelEngine;
import cn.garymb.ygomobile.network.DuelClient;
import cn.garymb.ygomobile.network.DuelStocHandler;
import cn.garymb.ygomobile.network.YGOProtocol;
import cn.garymb.ygomobile.render.card.CardDetailPanel;

/** 引擎统一门面：对外公共 API 不变；行为逻辑按 // === 分栏拆至同包协作类，构造注入并一行转发：DuelHintManager / SummonAnimationManager / DeckHandMotionManager / ConnectionManager / LobbyActions / GameActions / CommandDataParser / DuelEventHandler / GameMessageParser / ReplayPlayer / DuelStocHandler / UndoClientCoordinator / MsgFrameRecorder / AskWatchdog / MsgDispatchGate（消息串行闸门）/ DuelViewpointManager（对局视角）；本体仅留共享状态、状态机与命令状态。 */
public class GameEngine {
    private static final String TAG = "GameEngine";

    public enum GameState {
        IDLE,
        CONNECTING,
        LOBBY,
        DECK_SELECT,
        HAND_SELECT,
        TP_SELECT,
        DUELING,
        SIDING,
        DUEL_END,
        DISCONNECTED
    }

    public interface EngineListener {
        void onStateChanged(GameState newState);

        void onFieldChanged();

        void onPlayerInfoUpdated(int player);

        void onPhaseChanged(int phase);

        /** MSG_NEW_TURN（duelclient.cpp L2865-2877）：刷新时点按钮，player 为本地视角回合玩家 */
        void onTurnStarted(int player);

        void onChatReceived(int playerType, String message);

        /**
         * 引擎脚本日志（对齐 gframe Game::AddDebugMsg / errorlog）：ocgcore 在 process() 里上报的
         * 脚本错误（Lua 报错、卡数据缺失等），已由 OcgDuelEngine 从 native 拉取并在主线程回调。
         * 宿主要求：写 error.log（带时间戳）并以「[Script Error]」上屏。
         */
        default void onScriptLog(String message) {}

        void onSelectRequired(int selectType, ByteBuffer data);

        /** 应答确实发出（对齐 duelclient.cpp DuelClient::SendResponse L4503-4520 的按钮收起时点）：
         *  UI 侧按当前询问类型即时收起主阶/战斗指令的下一阶段、结束阶段与洗切按钮 */
        default void onResponseSent() {}

        void onDuelResult(int winner, int reason);

        void onHintMessage(String hint);

        /** Android 特有知会通道（连接/错误/撤回/操作反馈等非通讯文本）：文本显示功能已彻底移除，默认空实现，既有调用点不再产生任何展示 */
        default void onNoticeMessage(String msg) {}

        /**
         * 带收口回调的知会（用户新规格：「主机拒绝了连接」要等玩家点「确定」才继续重试）：
         * {@code onDismissed} 在本窗收口时跑一次。
         * <p>默认实现转普通知会后立即放行回调：接手方若不具备“窗→回调”的能力，不能把等回调的
         * 一方（断线重连）永久挂在暂停态，宁可退回“当场就重试”的旧行为。
         */
        default void onNoticeMessage(String msg, Runnable onDismissed) {
            onNoticeMessage(msg);
            if (onDismissed != null) onDismissed.run();
        }

        /** MSG_HINT 居中文本动画（duelclient.cpp L1463-1521）：sys1510/1511/1512，SpecEffectOverlay 串行队列展示 */
        default void onActionMessage(String text) {}

        /** 通讯提示栏（对齐 gframe stHintMsg）：显示后持续，直到下一条消息或显式隐藏 */
        void onDuelHint(String hint);

        /** 通讯提示栏隐藏（对齐 duelclient.cpp ClientAnalyze 开头 stHintMsg->setVisible(false)） */
        void onDuelHintHide();

        void onReplayData(byte[] data);

        void onTimeLimitUpdate(int player, int leftTime);

        void onChainAnimation(int code, int controler, int location, int sequence);

        void onPlayerEnter(String name, int pos);

        void onPlayerChange(int status);

        void onWatchChange(int watchCount);

        void onJoinGame(int lflist, int rule, int mode, int duelRule,
                        int noCheckDeck, int noShuffleDeck,
                        int startLp, int startHand, int drawCount, int timeLimit);

        void onTypeChange(int type);

        void onDeckError(int errorType, int cardCode);

        /** 猜拳结果（STOC_HAND_RESULT），均为本方视角的手势常量（1=剪刀 2=石头 3=布） */
        void onHandResult(int myHand, int oppHand);

        /**
         * MSG_HAND_RES(133)：决斗中脚本猜拳（如「变则齿轮」）的双方手势结果，手势常量同上、
         * 均已按本方视角换算。与握手层的 {@link #onHandResult} 分开：后者携带开局猜拳的状态机
         *（rpsResultShown / handSelectDialog / 平局重挂），把对局内结果写进去会跨阶段串扰。
         */
        default void onDuelRpsResult(int myHand, int oppHand) {}

        /** 召唤居中动画（MSG_SUMMONING/SPSUMMONING/FLIPSUMMONING）：summonType 取 SUMMON_NORMAL/SPECIAL/FLIP */
        void onSummonAnimation(int code, int summonType);

        /** 效果无效居中动画（MSG_CHAIN_NEGATED/DISABLED，showcard=3）：code 为被无效连锁卡码 */
        void onNegatedAnimation(int code);

        /**
         * 回合计数居中动画（MSG_CARD_HINT 的 CHINT_TURN，duelclient.cpp L4116-4130 的 showcard=6）：
         * 终焉倒计时/光之护封剑/波动加农炮一类脚本 {@code Card.SetTurnCounter(n)} 的展示。
         *
         * @param code  计数卡的当前卡码（大图用，与 C++ {@code showcardcode = pcard->code} 一致）
         * @param count 剩余回合数（&gt;=1，对应 number.png 第 count-1 格，即数字 count）
         */
        default void onTurnCounterAnimation(int code, int count) {}

        /**
         * MSG_HINT 的 HINT_EFFECT(5)/HINT_CARD(10)：对齐 duelclient.cpp L1473-1478 / L1522-1527 的
         * showcard=1 卡片大图揭幕动画（showcarddif=0）。
         *
         * @param code 展示卡码
         */
        default void onCardHintAnimation(int code) {}

        /** MSG_START 开局「Duel Start」阶段文字（duelclient.cpp MSG_START L1621-1626，case 101 showcardcode=11） */
        default void onDuelStartAnimation() {}

        /** MSG_NEW_TURN 回合切换「Next Players Turn」阶段文字（duelclient.cpp MSG_NEW_TURN L2887-2894，case 101 showcardcode=10） */
        default void onTurnTextAnimation() {}

        /** SpecEffectOverlay.isBusy()：供统一动画屏障查询 */
        boolean isSpecEffectBusy();

        /** tag 模式：队友请求投降，本方需确认是否同意（对齐 STOC_TEAMMATE_SURRENDER + sysString 1355） */
        default void onTeammateSurrenderRequest() {}

        /** rewind 重排时清空聊天显示防重复 */
        default void onReplayChatReset() {}

        /** 录像打开即全部可见：宿主把聊天时间线内全部 0xF1 帧体（playerType(1)+UTF-8 文本）一次性预载入消息记录·聊天tab */
        default void onReplayChatPreload(List<byte[]> chatBodies) {}

        /** 观战切视角：宿主把双方聊天左右对调 */
        default void onViewpointSwapped() {}

        /** 撤回被服务端接受：关旧询问弹窗与蚂陈线，重同步后服务端重挂询问 */
        default void onUndoResync() {}

        /** 撤回被拒：点击撤回时即时隐藏了在显询问弹窗，若屏障期间未丢弃过应答（questionRedelivered=false，无重派路径接管）须恢复这批弹窗，否则待答询问永久不可见无法应答；丢弃过应答时询问已按新询问重新派发显示 */
        default void onUndoDenied(boolean questionRedelivered) {}

        /** 可撤回状态变更（STOC_UNDO_STATE）：据此控制顶部撤回图标闪动 */
        default void onUndoStateChanged(boolean available) {}

        /** 回放重排（上一步/从头重放）渲染冻结屏障：hold=true 同时冻结 GL 渲染（重算权威态期间保留当前帧不上屏）并抑制/清空 SpecEffectOverlay 居中特效；hold=false 落点后统一解除（驱动逆向补间与恢复正常特效接收）；默认空实现 */
        default void onReplayRenderHold(boolean hold) {}

        /**
         * 对局内链路状态（断线重连，用户规格）：side 为本地视角（0=我方含 tag 队友、1=对方），
         * lost=true 表示该侧席位与主机的链路已中断、正在重连（服务端宽限期内）。
         * 宿主据此在该侧头像上叠转圈动画 + 半透黑底；lost=false 即收回。
         */
        default void onLinkStateChanged(int side, boolean lost) {}
    }

    // 核心状态与基础设施（协作类经 engine. 引用访问：同包类用包级私有，network 包的 DuelStocHandler 需 public）
    private GameState state = GameState.IDLE;
    public final DuelClient client;
    public final SoundManager soundManager;
    public final GameField field;
    LuaScriptEngine scriptEngine;
    public EngineListener listener;
    public final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** 消息串行闸门（duelclient.cpp ClientAnalyze + WaitFrameSignal）：主线程队列 + 动画闸门，全在主线程执行无需加锁 */
    final ArrayDeque<Runnable> pendingMsgs = new ArrayDeque<>();
    volatile boolean dispatchingMsg = false;    // 正在派发一条消息（防重入；回放投喂线程亦读取）
    boolean animGateClosed = false;    // 动画播放期间关闭闸门，暂缓后续消息
    /** 确认卡片对话框持闸（对齐 C++ MSG_CONFIRM_CARDS 显示面板后 actionSignal.Wait() 阻塞消息线程）：置位期间轮询器/超时兜底/idle 快路径一律不得重开闸门继续派发，直到对话框确认释放 */
    volatile boolean dialogGateHeld = false;
    final Runnable animGateFailsafe = () -> {
        if (dialogGateHeld) return; // 对话框持闸优先于超时兜底，不得提前放行后续消息
        animGateClosed = false;
        drainPendingMsgs();
    };

    /** 定时屏障（MSG_ATTACK 弧光等不产生卡片动画的 WaitFrameSignal）；持有期内 isAnyAnimationBusy() 恒 true */
    static final long ATTACK_HOLD_MS = 700L;
    public volatile long animHoldUntilMs;

    /** 闸门轮询间隔：8ms 检测动画是否播完（轮询而非 GL 捕捉跳变，避免掉帧漏检；高刷屏 90/120/144Hz 下 16ms 会跨 1~2 帧才重开闸门，使后续消息衔接出现可感知停顿） */
    static final long ANIM_GATE_POLL_MS = 8L;
    final Runnable animGatePoller = new Runnable() {
        @Override
        public void run() {
            if (!animGateClosed) return;
            if (isAnyAnimationBusy()) {
                mainHandler.postDelayed(this, ANIM_GATE_POLL_MS);
            } else {
                gate.reopenAnimGate();
            }
        }
    };

    // 对局/会话状态（跨包经 DuelStocHandler 读写，故 public；同包协作类访问的成员见各类注释）
    String playerName = "Player";
    public int duelStage = YGOProtocol.DUEL_STAGE_BEGIN;
    int matchResult = 0;
    int currentMatch = 0;
    public int maxMatch = 1;
    public boolean isHost = false;
	public boolean p2pHostingEnabled = false;
    public boolean isBotMode = false;
    /** 服务端支持 CTOS_UNDO（YGOProtocol.HOST_CAP_UNDO） */
    public boolean serverCapsUndo = false;
    /** 服务端支持 CTOS_ASK_RESEND（YGOProtocol.HOST_CAP_ASK_RESEND） */
    public boolean serverCapsAskResend = false;
    /** 服务端支持 CTOS_RESUME_GAME（YGOProtocol.HOST_CAP_RESUME）：对局中掉线可接回原席位 */
    public boolean serverCapsResume = false;
    /** 服务端会在观战中途入座时主动补发局面快照（YGOProtocol.HOST_CAP_FIELD_SNAPSHOT）：
     *  客户端据此不再多发一次 CTOS_REQUEST_FIELD，避免同一连接收到两批 reload/refresh */
    public boolean serverCapsFieldSnapshot = false;
    /** 本端与主机的链路已中断、正在重连中（用户规格：我方头像转圈 + 半透黑底） */
    public volatile boolean selfLinkLost;
    /** 对局中对方（含 tag 对手队）席位正在重连：下标为本地视角侧，0=我方、1=对方 */
    public final boolean[] peerLinkLost = new boolean[2];
    /**
     * 本次断线反馈已由重连流程自身的知会（sys 1502 重连超时）送达：置位一次供界面在
     * DISCONNECTED 返回流程里消耗，不再叠加同义的“与服务器连接已断开” toast。
     * <p>重连途中被拒（sys 1403/1404/1405）不置本位：那一条知会不伴随收尾，界面不会走返回流程。
     */
    public volatile boolean linkLossNoticeShown;
    /** 服务端确认存在可回退锚点（STOC_UNDO_STATE） */
    public boolean undoAvailable = false;
    /** 撤回一次性闩锁：发出 CTOS_UNDO 置位，「上一次撤回的全量重同步已落地」（UndoClientCoordinator
     *  #applyUndoResync）或撤回被拒时清除；置位期间 isUndoPromptActive() 恒 false。
     *  能不能再发下一条 CTOS_UNDO 的统一准入见 canSendUndo()：闩锁 + 无待消费重同步 + 应答屏障已放行
     *  + 两次撤回最小间隔；服务端可撤状态（STOC_UNDO_STATE）仍是「有没有锚点」的唯一裁判 */
    public volatile boolean undoBlockedUntilNewAction = false;

    /** tag 模式本方是否已发起投降（等待队友回应）：防止对 STOC_TEAMMATE_SURRENDER 自我弹窗与重复发起 */
    public boolean tagSurrenderInitiated = false;
    /**
     * 本局是否已发出投降并进入结算（仅非 tag；tag 需队友一并确认，期间对局照常继续、询问仍要作答）：
     * {@link LobbyActions#sendSurrender()} 置位，STOC_DUEL_START（新一局）/ STOC_DUEL_END 复位。
     * <p>置位期间 {@link GameActions#sendResponse(byte[])} 丢弃一切应答：投降确认瞬间界面已把在显的
     * 询问/选择弹窗全部收口，但延迟排布的自动放弃连锁、命令菜单点击等仍可能带着「上一条已作废询问」
     * 的意志把应答发出去——服务端此刻已按投降判负，迟到应答只会让本端局面被那条效果继续推进，
     * 而胜负通讯落地后不再走收尾（用户反馈：确认投降后抢点旧询问窗的「是」，只见 YOU LOSE、
     * 投降失效且不退出对局）。与撤回应答代次屏障同一处置口径。
     */
    public volatile boolean surrenderSettling;
    public int gameMode = 0;
    public int gameRule = 0;
    public int gameLflist = 0;
    public int gameStartLp = 8000;
    public int gameStartHand = 5;
    public int gameDrawCount = 1;
    public int gameTimeLimit = 0;
    public int gameNoCheckDeck = 0;
    public int gameNoShuffleDeck = 0;
    /** 是否已收到过 STOC_JOIN_GAME 房间信息（gameXxx 字段与 field.dInfo.duelRule 有效），供等待界面就绪后补发 */
    public boolean hasJoinRoomInfoCache = false;

    public int getGameMode() { return gameMode; }
    public int getGameRule() { return gameRule; }
    public int getGameLflist() { return gameLflist; }
    public int getGameStartLp() { return gameStartLp; }
    public int getGameStartHand() { return gameStartHand; }
    public int getGameDrawCount() { return gameDrawCount; }
    public int getGameTimeLimit() { return gameTimeLimit; }
    public int getGameNoCheckDeck() { return gameNoCheckDeck; }
    public int getGameNoShuffleDeck() { return gameNoShuffleDeck; }

    public static class PlayerInfo {
        public String name = "";
        /** tag 模式同队队友昵称（对齐 dInfo.hostname_tag / clientname_tag，座位 pos1/pos3） */
        public String nameTag = "";
        public int lp = 8000;
        public int startLp = 8000;
        public int cardCount = 0;
    }

    public final PlayerInfo[] playerInfos = new PlayerInfo[]{new PlayerInfo(), new PlayerInfo()};
    /** 按大厅座位号存储昵称（STOC_HS_PLAYER_ENTER pos 0-3）：0/1 我方队、2/3 对方队，供 STOC_CHAT 显示"昵称: 内容"（对齐 game.cpp AddChatMsg 的 hostname/clientname/hostname_tag/clientname_tag 前缀） */
    public final String[] seatNames = new String[]{"", "", "", ""};

    /** 对齐 dInfo.tag_player[2]：tag 模式该队当前轮到哪位选手行动（true=队友在打，名字按 hostname_tag/clientname_tag 显示，drawing.cpp L1036-1049）；MSG_START 初始化（非先动队置 true）、MSG_NEW_TURN(turn!=1) 逐回合翻转 */
    public final boolean[] tagPlayer = new boolean[2];

    /** 本地视角显示名（实现见 DuelViewpointManager） */
    public String displayName(int localIdx) { return viewpoint.displayName(localIdx); }

    /** 是否观战位（实现见 DuelViewpointManager） */
    public boolean isSpectator() { return viewpoint.isSpectator(); }

    /** 进凋斗前绑定本地视角昵称（实现见 DuelViewpointManager） */
    public void bindViewNames() { viewpoint.bindViewNames(); }

    // ==== 协作类（按 // === 分栏拆分，构造注入本引擎引用） ====

    public final DuelHintManager hintManager;
    public final SummonAnimationManager summonAnim;
    /** 卡组 / 手卡堆动画（洗切、确认卡组顶/确认卡片、堆刷新）：自 DuelEventHandler 拆出，实况与回放共用（回放快进时按 field.instantPlace 同步落位） */
    public final DeckHandMotionManager deckMotion;
    final CommandDataParser dataParser;
    public final DuelEventHandler duelEvents;
    public final MessageUIHandler messageParser;
    final ConnectionManager connection;
    final LobbyActions lobbyActions;
    final GameActions gameActions;
    /** 录像回放播放器（唯一回放入口：消息投喂本引擎实况管线，与联机/观战同一渲染路径） */
    // 撤回/录制/看门狗协作类（同包，持 engine 反向引用）
    final UndoClientCoordinator undoCoord;
    /** MSG_RETRY 重放置位（评审 Minor①）：replayLastGameMsg 重新派发缓存消息期间为 true，
     *  于 DuelEventHandlerBase.onChaining 抑制发动账本登记与卡详刷新——重放只是重建选择 UI
     *  的本地回显，不是新的发动事件，否则客户端 LOG 多于一行、与保留前缀的
     *  silentChainEvents 条数口径偏移，dropBeyond 误清保留中的标记；
     *  与派发链同在主线程，volatile 仅作跨线程可见性兜底 */
    volatile boolean suppressLedgerRecord;
    final MsgFrameRecorder msgRecorder;
    final AskWatchdog askWatchdog;
    /** 消息串行闸门（入队派发/动画持闸/回放排空，实现在 MsgDispatchGate）与对局视角（显示名/切视角，实现在 DuelViewpointManager） */
    final MsgDispatchGate gate;
    final DuelViewpointManager viewpoint;

    public final ReplayPlayer replayPlayer;
    /** 残局播放器（本地引擎直驱残局 lua，消息投喂本引擎实况管线，实现见 {@link SingleModeRunner}） */
    public final SingleModeRunner singleRunner;

    public GameEngine(SoundManager soundManager) {
        this.client = new DuelClient();
        this.soundManager = soundManager;
        this.field = new GameField();
        this.scriptEngine = LuaScriptEngine.get();
        // 装配顺序：hintManager 最早（其余协作类派发链路会用到），最后挂接网络回调
        this.hintManager = new DuelHintManager(this);
        this.summonAnim = new SummonAnimationManager(this);
        this.deckMotion = new DeckHandMotionManager(this);
        this.dataParser = new CommandDataParser(this);
        this.duelEvents = new DuelEventHandler(this);
        this.messageParser = new MessageUIHandler(this);
        this.connection = new ConnectionManager(this);
        this.lobbyActions = new LobbyActions(this);
        this.gameActions = new GameActions(this);
        this.undoCoord = new UndoClientCoordinator(this);
        this.msgRecorder = new MsgFrameRecorder(this);
        this.askWatchdog = new AskWatchdog(this);
        this.gate = new MsgDispatchGate(this);
        this.viewpoint = new DuelViewpointManager(this);
        this.replayPlayer = new ReplayPlayer(this);
        this.singleRunner = new SingleModeRunner(this);
        client.setListener(new DuelStocHandler(this));
        // 引擎脚本日志（errorlog）：native 驱动线程拉到的日志经主线程转给 EngineListener.onScriptLog
        OcgDuelEngine.setEngineLogListener(this::dispatchEngineLog);
    }

    /** 引擎脚本日志转发：native 驱动线程（服务端/残局/回放）→ 主线程 → EngineListener */
    private void dispatchEngineLog(String message) {
        mainHandler.post(() -> {
            if (listener != null) listener.onScriptLog(message);
        });
    }

    public void setListener(EngineListener listener) {
        this.listener = listener;
    }

    /**
     * 决斗界面上下文（建引擎后由 YGOProActivity 注入）：提示栏需要取 Android 字符串资源
     *（gframe 系统串 1390~1392 不带占位符，无法直接填入人名）。
     * 必须用 Activity 而非 Application：{@code BaseActivity} 是按各 Activity 的 Resources
     * 覆写游戏语言的，Application 上下文会退回系统语言。
     */
    private android.content.Context uiContext;

    public void setUiContext(android.content.Context ctx) {
        this.uiContext = ctx;
    }

    /** 界面上下文（未经 YGOProActivity 注入时可能为 null，调用方需自行退回无上下文写法） */
    public android.content.Context uiContext() {
        return uiContext;
    }

    public GameField getField() {
        return field;
    }

    public GameState getState() {
        return state;
    }

    public DuelClient getClient() {
        return client;
    }

    // === 命令状态（多方共享：ShowDialogUtil / GameFieldController / GameFieldView 直接引用） ===

    public static final int COMMAND_ACTIVATE = 0x0001;
    public static final int COMMAND_SUMMON   = 0x0002;
    public static final int COMMAND_SPSUMMON = 0x0004;
    public static final int COMMAND_MSET     = 0x0008;
    public static final int COMMAND_SSET     = 0x0010;
    public static final int COMMAND_REPOS    = 0x0020;
    public static final int COMMAND_ATTACK   = 0x0040;

    // === 召唤动画类型（onSummonAnimation 的 summonType 参数，对齐 duelclient.cpp showcard=5/7）：常量定义已随拆分迁入 SummonAnimationManager，此处保留别名以兼容既有引用点 ===
    public static final int SUMMON_NORMAL = SummonAnimationManager.SUMMON_NORMAL;   // 通常召唤（MSG_SUMMONING，case 7 翻面）
    public static final int SUMMON_SPECIAL = SummonAnimationManager.SUMMON_SPECIAL;  // 特殊召唤（MSG_SPSUMMONING，case 5 放大淡入）
    public static final int SUMMON_FLIP = SummonAnimationManager.SUMMON_FLIP;     // 反转召唤（MSG_FLIPSUMMONING，case 7 翻面）

    public static class CmdCardInfo {
        public ClientCard card;
        public int code;
        public int desc;
        public int flag;
        public int index;
        public CmdCardInfo(ClientCard card, int code, int desc, int flag, int index) {
            this.card = card; this.code = code; this.desc = desc; this.flag = flag; this.index = index;
        }
    }

    public List<CmdCardInfo> activatableCards = new ArrayList<>();
    public List<CmdCardInfo> attackableCards = new ArrayList<>();
    public List<CmdCardInfo> summonableCards = new ArrayList<>();
    public List<CmdCardInfo> spsummonableCards = new ArrayList<>();
    public List<CmdCardInfo> reposableCards = new ArrayList<>();
    public List<CmdCardInfo> msetableCards = new ArrayList<>();
    public List<CmdCardInfo> ssetableCards = new ArrayList<>();
    public boolean showBP, showEP, showM2, showShuffle;

    public int selectFieldMask;
    public int selectFieldPlayer;
    public int selectFieldCount;

    public void clearCommandFlags() {
        clearCommandFlags(false);
    }

    /**
     * 命令态清空（卡片 cmdFlag / 各可执行列表 / 阶段按钮）。
     *
     * @param keepActivatableHints 是否保留「此刻可发动效果段落」登记簿。置 true 的场景是
     *  {@code MSG_SELECT_PLACE / MSG_SELECT_DISFIELD}：这两条询问属于**发动流程的中途询问**
     *（ocgcore 非 AI 玩家无条件发 MSG_SELECT_PLACE，playerop.cpp L396-451；而从手卡发动魔法陷阱
     *  必先进 {@code move_to_field} 选魔陷区，processor.cpp L4110-4137），玩家此时仍盯着这张卡的
     *  详情，登记簿跟着清空会让可发动呼吸在点下「发动」的一刻凭空消失（用户反馈的
     *  与神之假身的接触 6417578 不出呼吸即此——它从手卡发动，而盖放后发动的永续陷阱不走选区，
     *  表现就不同）。登记簿本身仍由新一条 idle/battle/chain 询问、连锁清理、胜负/撤回与
     *  发动卡自己的 MSG_CHAINING（{@link EffectActivatableHints#removeCode}）收口，保留不会残留发光。
     */
    public void clearCommandFlags(boolean keepActivatableHints) {
        activatableCards.clear();
        // 可发动效果段落登记与命令列表同生命周期：新询问到达前清空，防上一询问的发动项发光残留
        if (!keepActivatableHints) EffectActivatableHints.clear();
        // EFFECT_YN 询问卡角呼吸绿点同样随询问/命令段清除（正常由询问窗 dismiss 自清，
        // 此处为撤回重同步/决斗结束等不经 dismiss 路径的兜底）
        field.effectYnAsking = null;
        attackableCards.clear();
        summonableCards.clear();
        spsummonableCards.clear();
        reposableCards.clear();
        msetableCards.clear();
        ssetableCards.clear();
        showBP = false;
        showEP = false;
        showM2 = false;
        showShuffle = false;
        for (int p = 0; p < 2; p++) {
            for (ClientCard c : field.players[p].monsterZone) {
                if (c != null) c.clearCmdFlag();
            }
            for (ClientCard c : field.players[p].spellZone) {
                if (c != null) c.clearCmdFlag();
            }
            for (ClientCard c : field.players[p].hand) {
                if (c != null) c.clearCmdFlag();
            }
            for (ClientCard c : field.players[p].grave) {
                if (c != null) c.clearCmdFlag();
            }
            for (ClientCard c : field.players[p].removed) {
                if (c != null) c.clearCmdFlag();
            }
            for (ClientCard c : field.players[p].extra) {
                if (c != null) c.clearCmdFlag();
            }
            for (ClientCard c : field.players[p].deck) {
                if (c != null) c.clearCmdFlag();
            }
        }
        // 用户新规格3：登记簿清空后展示中的卡详即时收起过期的可发动背景呼吸段
        //（解析型调用方随后登记完成会再触发一次，经 binder 40ms 防抖合并为一次重绑）
        CardDetailPanel.refreshCardDetailMarks();
    }

    /**
     * 攻击宣言进入结算后收掉卡上的「可攻击」提示：只清 COMMAND_ATTACK 位与 {@code attackableCards}。
     * <p>对齐 C++：宣言攻击的应答一发出，{@code DuelClient::SendResponse} 就对 MSG_SELECT_BATTLECMD
     * 调 {@code ClearCommandFlag()}（duelclient.cpp L4511-4515），全部可攻击标志在那一刻归零，因此
     * 绿色攻击弧与其后的伤害步骤里没有任何卡还带着上下晃动的 attack.png；本端旧写法只在询问重发时
     * 才重置标志，弧线播完到下一条战斗指令之间会重新亮出其余怪兽的攻击箭头（用户反馈与 C++ 不一致）。
     * <p>不动发动/召唤/切阶段等其余命令集：那些属于其它询问集，由随后的 MSG_SELECT_BATTLECMD 经
     * {@code CommandDataParser} 重新置位。
     */
    public void clearAttackCommands() {
        attackableCards.clear();
        for (int p = 0; p < 2; p++) {
            for (ClientCard c : field.players[p].monsterZone) {
                if (c != null) c.cmdFlag &= ~COMMAND_ATTACK;
            }
        }
    }

    /** 复位区域发动提示 / conti_act 标志（解析 idle/battle 前清空，防上一选择脏标志；连锁路径不经本方法） */
    void resetFieldCommandHints() {
        for (int p = 0; p < 2; p++) {
            field.deckAct[p] = false;
            field.graveAct[p] = false;
            field.removeAct[p] = false;
            field.extraAct[p] = false;
            field.pzoneAct[p] = false;
        }
        field.contiCards.clear();
        field.contiAct = false;
    }

    public boolean hasIdleCommands() {
        return !summonableCards.isEmpty() || !spsummonableCards.isEmpty()
                || !reposableCards.isEmpty() || !msetableCards.isEmpty()
                || !ssetableCards.isEmpty() || !activatableCards.isEmpty()
                || showBP || showEP || showShuffle;
    }

    public boolean hasBattleCommands() {
        return !attackableCards.isEmpty() || !activatableCards.isEmpty()
                || showM2 || showEP;
    }

    public void setPlayerName(String name) {
        this.playerName = name;
    }

    public void setBotMode(boolean botMode) {
        this.isBotMode = botMode;
    }

    // === Connection（实现见 ConnectionManager） ===

    public void connectToServer(String host, int port, boolean createGame,
                                String roomName, String password,
                                int rule, int mode, int duelRule,
                                int startLp, int startHand, int drawCount, int timeLimit,
                                boolean noCheckDeck, boolean noShuffleDeck) {
        connection.connectToServer(host, port, createGame, roomName, password,
                rule, mode, duelRule, startLp, startHand, drawCount, timeLimit,
                noCheckDeck, noShuffleDeck);
    }

    public void startLocalServer() {
        connection.startLocalServer();
    }

    public void startLocalServerWithSettings(int lflist, int rule, int mode, int duelRule,
                                              boolean noCheckDeck, boolean noShuffleDeck,
                                              int startLp, int startHand, int drawCount, int timeLimit,
                                              boolean hideOpponentInfo,
                                              String roomName, String password) {
        connection.startLocalServerWithSettings(lflist, rule, mode, duelRule,
                noCheckDeck, noShuffleDeck, startLp, startHand, drawCount, timeLimit,
                hideOpponentInfo,
                roomName, password);
    }

    /** 启动残局（对齐 single_mode.cpp SinglePlayThread）：luaPath 为残局脚本路径，noShuffleToDeck 启用「不洗切时回卡组改为回顶端」标志 */
    public void startSingleMode(String luaPath, boolean noShuffleToDeck) {
        connection.startSingleMode(luaPath, noShuffleToDeck);
    }

    public void startBotDuel(String host, int port, String botCommand, String deckFile) {
        connection.startBotDuel(host, port, botCommand, deckFile);
    }

    /** 启动 WindBot 加入指定主机（人机对战），实现见 ConnectionManager；
     *  botCommands/deckFiles 按下标一一对应待拉起的人机席位（TAG 为 3 席） */
    public void launchWindBot(String host, int port, List<String> botCommands, List<String> deckFiles) {
        connection.launchWindBot(host, port, botCommands, deckFiles);
    }

    /** STOC_JOIN_GAME 已到达（由 {@code DuelStocHandler} 调用）：作废「等待入房回执」看门狗。
     * <p>对齐 gframe：C++ 在 {@code StartClient} 只对加入他人主机布 5s {@code connect_timeout_event}，
     * 而 {@code ConnectTimeout} 以 {@code CONNECT_STATE_JOINED} 为准早退；本处把「已入房」记在
     * 收到 JOIN_GAME 那一刻，连接成功但未入房同样能在限时内报回局域网界面。
     */
    public void notifyJoinAck() {
        connection.notifyJoinAck();
    }

    /**
     * 已连上但未收到 STOC_JOIN_GAME 时链路断开（实现见 ConnectionManager）：按 C++
     * {@code ClientEvent(BEV_EVENT_EOF|ERROR)} 同一分支弹 sys 1402 类文案。
     *
     * @return true 表示本次断开发生在入房阶段（界面停在局域网/建主弹窗，不进等待界面）
     */
    public boolean onJoinLinkLost() {
        return connection.onJoinLinkLost();
    }

    /** 取 gframe 既有系统串作知会文案（实现见 ConnectionManager）：供 network 包构造连接/入房失败文本 */
    public String sysNotice(int sysId, String fallback) {
        return connection.sysNotice(sysId, fallback);
    }

    /** 本房间是否由本机建房者会话承载（局域网建主/人机对战，实现见 ConnectionManager）：
     * 在线游戏与加入他人主机时为假，等待界面据此不显示本地脚本加载进度/失败提示 */
    public boolean isLocalHostedRoom() {
        return connection.isLocalHostedRoom();
    }

    /**
     * 对局中本端与主机的链路中断（读线程报错/写失败，或求援用尽的应答无响应）：
     * 尝试带原席位号接回原对局，实现见 {@code ConnectionManager#beginLinkResume}。
     *
     * @return true 表示已进入重连（调用方不得再按断线退界面）
     */
    public boolean beginLinkResume(String reason) {
        return connection.beginLinkResume(reason);
    }

    /** STOC_RESUME_ACK：服务端已把本席位接回原对局（重同步批紧接在后） */
    public void onResumeAck(int seat, int turn, int currentPlayer, int phase) {
        connection.onServerResumeAck(seat, turn, currentPlayer, phase);
    }

    /** STOC_PEER_LINK_STATE：某席位掉线/重连成功/宽限耗尽 */
    public void onPeerLinkState(int seat, int state) {
        connection.onServerPeerLinkState(seat, state);
    }

    /**
     * STOC_WAITING_PLAYER（本工程扩展）：服务端记下当前正在等应答的席位，并刷新已在显示的
     * 等待提示（提示栏本来就要等下一条通讯才重画，不刷则新席位到了还挂着旧名字）。
     */
    public void onWaitingPlayer(int seat) {
        hintManager.setWaitingSeat(seat);
    }

    /**
     * 重连期间收到 {@code ERRMSG_JOINERROR}（服务端已不再保留本席位）：暂停每 2s 的自动重试，
     * 弹一条知会，等玩家点「确定」后才再试一次（实现见 {@code ConnectionManager#onJoinRefused}）。
     *
     * @return true 表示该错误已被重连流程消费，调用方不再另弹错
     */
    public boolean onJoinRefused(int sysId, String fallback) {
        return connection.onJoinRefused(sysId, fallback);
    }

    /** 作废进行中的重连尝试与各席链路标志（新连接建立/主动断开） */
    public void resetLinkStates() {
        connection.resetLinkStates();
    }

    /**
     * 重连成功后把服务端侧的回合/当前玩家/阶段登记待回填：与撤回共用同一个
     *「下一次 MSG_RELOAD_FIELD 落地时消费」入口（reload 不携这三项）；与撤回不同的是
     * chainEvents 走 -1 分支，即局面并未往回走，发动账本/召唤誓约一律不回退。
     */
    public void applyResumeAckState(int turn, int currentPlayer, int phase) {
        undoCoord.onLinkResumeAck(turn, currentPlayer, phase);
    }

    // ==== 录像回放控制（实现见 ConnectionManager） ====

    public void loadReplay(String replayPath) {
        connection.loadReplay(replayPath);
    }

    public void pauseReplay() {
        connection.pauseReplay();
    }

    public void resumeReplay() {
        connection.resumeReplay();
    }

    public void stopReplay() {
        connection.stopReplay();
    }

    public void skipReplayAhead() {
        connection.skipReplayAhead();
    }

    public void disconnect() {
        connection.disconnect();
    }

    // === Lobby Actions（实现见 LobbyActions） ===

    public void sendReady() {
        lobbyActions.sendReady();
    }

    public void sendNotReady() {
        lobbyActions.sendNotReady();
    }

    public void sendStart() {
        lobbyActions.sendStart();
    }

    public void sendKick(int pos) {
        lobbyActions.sendKick(pos);
    }

    public void sendChat(String message) {
        lobbyActions.sendChat(message);
    }

    public void sendSurrender() {
        lobbyActions.sendSurrender();
    }
    public void sendUndo() { undoCoord.sendUndo(); }

    public boolean canUndo() { return undoCoord.canUndo(); }

    /** 当前是否允许再发一条 CTOS_UNDO（实现见 UndoClientCoordinator）：连续撤回的客户端互斥闸门 */
    public boolean canSendUndo() { return undoCoord.canSendUndo(); }

    public void onUndoAck(int result, int turn, int currentPlayer, int phase, int chainEvents,
                          int ackRound) { undoCoord.onUndoAck(result, turn, currentPlayer, phase, chainEvents, ackRound); }

    public boolean applyUndoResync(GameField field) { return undoCoord.applyUndoResync(field); }

    /** 本次撤回重同步的「保留发动条数」（实现见 UndoClientCoordinator）：场地持续态标注（泡影类变色格/
     *  无效徽记、封区白 X）按此剪除被抹掉那次发动所适用的位；-1 = 旧服务端不报，不回退 */
    public int undoKeptChainEvents() { return undoCoord.undoKeptChainEvents; }

    public void clearUndoResync() { undoCoord.clearUndoResync(); }

    public void onQuestionDispatched() { undoCoord.onQuestionDispatched(); }

    public boolean isResponseBlocked() { return undoCoord.isResponseBlocked(); }

    /** 提示栏此刻是否在显「等待行动中…」（等价 gframe waitFrame>=0，真值在 DuelHintManager）：
     *  为真说明服务端并不在等本端应答，命令菜单只能留「查看列表」（见 CmdMenuDialog） */
    public boolean isWaitingForAction() { return hintManager.isWaitHintShowing(); }

    /** 此刻是否处于撤回/重连重同步的补发窗口（reload 已落地、回退点新询问尚未挂回；实现见
     *  UndoClientCoordinator，纯读不改任何屏障状态）：窗口内补下来的 refresh / 回合计数只落数据、不重播演出 */
    public boolean isUndoResyncQuiet() { return undoCoord.isUndoResyncQuiet(); }

    public long captureQuestionToken() { return undoCoord.captureQuestionToken(); }

    public boolean isQuestionStale(long token) { return undoCoord.isQuestionStale(token); }
    // === 询问丢失自愈看门狗（实现见 AskWatchdog） ===

    public void notifyResponseSent() { askWatchdog.notifyResponseSent(); }

    public void resetAskWatchdog() { askWatchdog.resetAskWatchdog(); }

    public boolean isUndoPromptActive() { return undoCoord.isUndoPromptActive(); }

    /** 撤回最小发出间隔（1s）的剩余 ms（≤0 = 已过）：UI 显示态评估为假且仍在计时时，
     *  据此延时补算一次，保证 ic_undo 在间隔到期时自动重新点亮（显示态与发出闸门解耦配套） */
    public long undoSendIntervalRemainingMs() { return undoCoord.undoSendIntervalRemainingMs(); }

    /**
     * 按留存的最近询问快照重派发待答询问（实现见 UndoClientCoordinator）：界面侧撤回被拒时，
     * 点击撤回瞬间被收口的选择/宣言/选项类弹窗没有实例快照可原地恢复，只能靠本路重建。
     *
     * @return 是否真的重派发了（无快照时 false，调用方需改走恢复旧窗实例的路径）
     */
    public boolean restorePendingQuestionUi() { return undoCoord.restorePendingQuestionUi(); }

    /** 本端是否仍有一条尚未应答的询问（实现见 AskWatchdog）：撤回被拒时据此判断可否重派发 */
    public boolean isQuestionPending() { return askWatchdog.isQuestionPending(); }

    /** 是否 tag 双人模式（gameMode == MODE_TAG） */
    public boolean isTagMode() {
        return lobbyActions.isTagMode();
    }

    /** tag 模式：本方已发起投降、正在等待队友回应 */
    public boolean isSurrenderPending() {
        return lobbyActions.isSurrenderPending();
    }

    /** 本局是否已发出投降并进入结算（此期间不再发出任何应答，实现见 GameActions） */
    public boolean isSurrenderSettling() {
        return surrenderSettling;
    }

    public void sendToDuelist() {
        lobbyActions.sendToDuelist();
    }

    public void sendToObserver() {
        lobbyActions.sendToObserver();
    }

    // === Game Actions（实现见 GameActions） ===

    public void sendHandResult(int result) {
        gameActions.sendHandResult(result);
    }

    public void sendTPResult(boolean chooseFirst) {
        gameActions.sendTPResult(chooseFirst);
    }

    public void sendDeckUpdate(List<Integer> main, List<Integer> extra, List<Integer> side) {
        gameActions.sendDeckUpdate(main, extra, side);
    }

    public boolean resendRefusedDeck(int code) {
        return gameActions.resendRefusedDeck(code);
    }

    public void sendDeclaredCard(int code) {
        gameActions.sendDeclaredCard(code);
    }

    public void onChat(String message) {
        gameActions.onChat(message);
    }

    public void sendResponse(byte[] responseData) {
        gameActions.sendResponse(responseData);
    }

    public void sendTimeConfirm() {
        gameActions.sendTimeConfirm();
    }

    public int getSelfType() {
        return gameActions.getSelfType();
    }

    public String getPlayerName() {
        return playerName;
    }

    // === State Management ===

    void setState(GameState newState) {
        if (this.state == newState) return;
        this.state = newState;
        mainHandler.post(() -> {
            if (listener != null) listener.onStateChanged(newState);
        });
    }

    /** setState 的公开出口（供 network 包的 DuelStocHandler 跨包驱动状态机） */
    public void setEngineState(GameState newState) {
        setState(newState);
    }

    /** 强制重派状态回调（不去重）：solo 连续换 side 等「状态未变但需重建界面」场景。
     *  与 setState 一致 post 到主线程：回调链会直接重开卡组编辑器等 UI，不得在通讯读取线程执行 */
    public void redispatchState(GameState state) {
        mainHandler.post(() -> {
            if (listener != null) listener.onStateChanged(state);
        });
    }

    // === 游戏消息串行闸门（原 DuelClient.ClientListener.onGameMsg 投递口，实现见 StocHandler） ===

    /** STOC_GAME_MSG 入队（duelclient.cpp ClientAnalyze 调用点），入队后由闸门串行派发；实现见 MsgDispatchGate */
    public void enqueueGameMsg(int msgType, ByteBuffer data) { gate.enqueueGameMsg(msgType, data); }

    /** 上一条非 RETRY 游戏消息缓存（对齐 duelclient.cpp last_successful_msg）与重放次数守卫 */
    int lastGameMsgType = -1;
    byte[] lastGameMsgBody;
    int retryReplayCount = 0;

    // === 逐局 MSG 录制（实现见 MsgFrameRecorder） ===

    void recordMsgFrame(int msgType, byte[] body) { msgRecorder.record(msgType, body); }

    public List<byte[]> takeRecordedMsgSegment() { return msgRecorder.takeRecordedMsgSegment(); }

    public void resetMsgRecording() { msgRecorder.resetMsgRecording(); }

    void invalidateCurrentMsgSegment() { msgRecorder.invalidateCurrentMsgSegment(); }

    public void recordChatFrame(int playerType, String message) { msgRecorder.recordChatFrame(playerType, message); }

    /** 回放聊天伪帧消息号（对齐 MsgFrameRecorder，保留 GameEngine 层引用兼容） */
    public static final int REPLAY_CHAT_FRAME = MsgFrameRecorder.REPLAY_CHAT_FRAME;

    /** MSG_RETRY 后重放上一条消息（duelclient.cpp L1351-1404）：重建被无效应答打断的选择 UI；实现见 MsgDispatchGate */
    public void replayLastGameMsg() { gate.replayLastGameMsg(); }

    /** 实际派发单条通讯消息（对齐 duelclient.cpp ClientAnalyze 主体）；实现见 MsgDispatchGate */
    void dispatchGameMsg(int msgType, ByteBuffer data) { gate.dispatchGameMsg(msgType, data); }

    /** 串行派发待处理消息：闸门开启时逐条处理，某条触发动画则停止循环；实现见 MsgDispatchGate */
    void drainPendingMsgs() { gate.drainPendingMsgs(); }

    /** 新一局开场硬复位：丢弃上一局遗留的待派发消息与动画/持闸状态，并把清场作为新一局第一条串行动作（实现见 MsgDispatchGate） */
    public void prepareNewDuel() { gate.prepareNewDuel(); }

    /**
     * 会话作废：丢弃仍压在派发链上的待派发消息并复位动画闸门/持闸/定时屏障（实现见 MsgDispatchGate）。
     * <p>与 {@link #prepareNewDuel} 的区别是本方法不排入清场动作：回放的建场自有 {@code MSG_START} 与
     * UI 侧 {@code resetField()} 负责。录像回放退出/换片时必须走本入口，否则上一场已投喂但未派发的
     * 消息会在下一场里继续落地，场面与居中特效双双串片（实现见 {@code ReplayPlayer.clearReplayFlags}）。
     */
    public void abandonPendingMsgs() { gate.abandonPendingMsgs(); }

    /**
     * 对局内堆叠自愈：场地被清（决斗中切卡组编辑、界面切换触达 hideGameUI 等）抹掉卡组与额外
     * 堆叠后，按 {@code GameField} 在抹除前留存的张数重建一次。
     * <p>为何必须与「谁清的场」解耦：开局堆叠只由那一条 {@code MSG_START}（观战席位不收
     * {@code STOC_DECK_COUNT}）建立，消息流不会重发，清掉就再也建不回来，表现为双方卡组/额外
     * 不显示或打开卡组编辑返回后消失。只在真正对局中回填：局间清场与新一局的
     * {@code MSG_START} 各自会重建，抢先回填只会多一次无效建堆。回放由 ReplayPlayer 自建初始场。
     */
    public void restoreStartPilesIfPending() {
        if (replayMode || !inDuel || field == null) return;
        field.repairWipedPiles();
    }

    /**
     * 把一次性动作排到通讯队列尾部执行，使其与 {@code MSG_*} 同序（对齐 C++ ClientAnalyze 的单条串行链）。
     * 供会清空/重建场地的 {@code STOC_*}（STOC_DUEL_START / STOC_CHANGE_SIDE / STOC_WAITING_SIDE）使用，
     * 避免观战积压时清场插到「下一局 MSG_START 已建好的堆叠」之后；实现见 MsgDispatchGate。
     */
    public void postOnMsgQueue(Runnable action) { gate.postSerialized(action); }

    // === 会话代次（主线程延时演出的作废闸门） ===

    /**
     * 决斗/回放会话代次：一次会话内不变，会话切换点（新一局硬复位 {@code prepareNewDuel}、
     * 派发链作废 {@code abandonPendingMsgs}）递增。
     * <p>为何需要：场地演出相当一部分是派发链上再往主线程 Handler 排的延时任务（逐张抽卡入手、
     * 顶卡揭示、洗卡组抖动、额外洗切……），它们不在 {@code pendingMsgs} 里，闸门排空/队列丢弃都碰不到，
     * 而 {@code PlayerField} 的各区域列表是跨会话复用的同一实例（{@code clear()} 只把元素置 null）——
     * 旧会话排下的任务一旦逃逸到新会话，就会拿旧消息的卡码/张数去动新建的卡组与手卡（回放里即
     *「上一个录像的卡片混进正在播的新录像」）。凡经 {@code postDelayedOnSession} 投递的任务在执行时
     * 比对代次，不一致即静默丢弃；同会话内行为完全不变。
     */
    private final AtomicLong sessionEpoch = new AtomicLong();

    /** 当前会话代次（诊断用） */
    public long sessionEpoch() { return sessionEpoch.get(); }

    /** 推进会话代次：作废旧会话一切已排到主线程的延时演出（实现见 MsgDispatchGate 的各硬复位入口） */
    void advanceSessionEpoch() { sessionEpoch.incrementAndGet(); }

    /**
     * 排一次属于当前会话的主线程延时演出（见 {@code sessionEpoch}）：投递时捕获代次，
     * 执行时代次已变（新一局开场 / 上一场回放被退出作废）即不跑任务体。
     * <p>只用于会改写 {@code GameField} 局面/卡片动画的演出排程；纯 UI 显隐、超时兜底、
     * 轮询器一类不得走本入口（它们不属于任何一场决斗）。
     */
    public void postDelayedOnSession(long delayMs, Runnable task) {
        final long epoch = sessionEpoch.get();
        mainHandler.postDelayed(() -> {
            if (sessionEpoch.get() != epoch) return;
            task.run();
        }, delayMs);
    }

    /** 确认卡片对话框显示时持有消息闸门（对齐 C++ MSG_CONFIRM_CARDS 显示面板后 actionSignal.Wait()）；实现见 MsgDispatchGate */
    public void holdMsgGateForDialog() { gate.holdMsgGateForDialog(); }

    /** 确认卡片对话框点确定后释放闸门；实现见 MsgDispatchGate */
    public void releaseMsgGateForDialog() { gate.releaseMsgGateForDialog(); }

    /** 统一动画屏障：场地卡片动画、LP 变化动画与居中特效任一在播即 true（实现见 MsgDispatchGate） */
    public boolean isAnyAnimationBusy() { return gate.isAnyAnimationBusy(); }

    /** 待派发消息队列是否仍有存量（回放投喂线程据此等待实况管线消化完再喂下一条） */
    public boolean hasPendingMsgs() { return gate.hasPendingMsgs(); }

    /** 队列已空且主线程未处于派发中：实况侧场地数据已追上游标位置（回放切片前对齐卡数用） */
    public boolean isMsgQueueIdle() { return gate.isMsgQueueIdle(); }

    /** 回放快进专用：强制重开闸门并在主线程一次性排空 pendingMsgs（忽略动画占用）；实现见 MsgDispatchGate */
    public void drainReplayQueueNow() { gate.drainReplayQueueNow(); }

    /** 回放快进落点专用同步屏障：与 drainReplayQueueNow 同体但额外阻塞投喂线程直到排空 Runnable 真正在主线程执行完（借助 mainHandler FIFO 保证快进期每条消息都在 instantPlace=true 下瞬时落位，避免解冻后错现「回放起手抽卡动画」）；实现见 MsgDispatchGate */
    public boolean drainReplayQueueSync(long timeoutMs) { return gate.drainReplayQueueSync(timeoutMs); }

    /** 特效队列排空回调（SpecEffectOverlay idle）：重开闸门快路径（实现见 MsgDispatchGate） */
    public void notifySpecEffectIdle() { gate.notifySpecEffectIdle(); }

    /** 观战「跳到当前」：无视动画一次性即时落位到最新局面（复用回放快进语义，实现见 MsgDispatchGate） */
    public void spectatorSkipToCurrent() { gate.spectatorSkipToCurrent(); }

    // === 对局状态标志与视角换算 ===

    /** Game::LocalPlayer：dInfo.isFirst ? player : 1 - player */
    public boolean duelIsFirst = true;

    /** 对局状态标志，对齐 gframe dInfo.isStarted / dInfo.isInDuel / Game.is_siding，供聊天 ChatLocalPlayer 的分边与昵称判定使用；转换点（对齐 duelclient.cpp）：STOC_DUEL_START→started、MSG_START→inDuel、STOC_CHANGE_SIDE→siding 且 started=false、STOC_WAITING_SIDE/STOC_DUEL_END→复位 */
    public boolean duelStarted = false;
    public boolean inDuel = false;
    public boolean siding = false;

    /**
     * 服务端在 SingleDuel::TPResult / TagDuel::TPResult 是否已完成 players 数组与 dp->type 的
     * 重映射：1v1 交换两个座位、tag 同时交换 (0↔2) 与 (1↔3)。此后 STOC_CHAT 携带的
     * chat_player_type 不再是 lobby 座位号，而是 game-index（先攻方=0）。
     * 客户端 selfType 不随之变更（保持大厅座位语义），因此在 duelStarted=true、inDuel=false
     * 的“等待先攻结果”窗口内，需要依靠本标志将 chat_player_type 先转回 lobby 语义，
     * 否则同阵营（本人或 tag 队友）的聊天会被错分到右侧对手头像下。
     *
     * 写入点：MSG_START（与 inDuel=true 同一 Runnable 内，依据 duelIsFirst 与自身 lobby
     * team bit 的异或；观战则从 playertype 0x10/0x11 高位直接读出）。
     * 复位点：STOC_DUEL_START（新一局开球前的安全默认）、STOC_CHANGE_SIDE 与
     * STOC_WAITING_SIDE（服务端 DuelEndProc 已在这些包前将 dp->type 回写到 pplayer）。
     * 特别注意：STOC_DUEL_END 一定不能复位——服务端 DuelEndProc 的“非 match”与“match
     * 已分胜负”分支只下发 STOC_DUEL_END、不会将 dp->type 回写 lobby，本局 game-index
     * 语义延续到连接断开；提前置 false 会把结算后对手发的“gg”归到我方头像下。
     */
    public boolean tpSwapped = false;

    /** 回放模式：录像消息经 ReplayPlayer 切片后投入本引擎实况管线渲染；SELECT 询问/胜负结算在 GameMessageParser 侧抑制（应答已录制在文件里，弹选择窗会悬挂流程） */
    public boolean replayMode = false;
    /** 残局（single mode）模式：本地引擎直驱残局 lua，消息投喂本引擎实况管线；与 replayMode 互斥 */
    public boolean isSingleMode = false;

    /** 局域网纯单人模式（房主同控双方，HostInfo.mode bit4=0x10）：回合切换自动翻转视角，isSelfSide 恒 true；由 EngineCallbackDelegate.onJoinGame 置位 */
    public boolean soloMode = false;
    /**
     * 纯单人「不自动显示对方卡片信息」（HostInfo pad[2] bit0，仅 SingleModeDialog 纯单人页可选）：
     * 本局只按当前回合方视角展示局面——对方手卡保持卡背、对方里侧卡（场上盖放/额外/卡组/除外）
     * 不卡片码与详情；回合切换时旧回合方的非公开信息随视角翻转失去可见性，规则上已公开的
     * （效果展示的手卡/翻开过的卡/曾经表侧后再盖回的卡/里侧表示特殊召唤的怪）保持可见。
     * 同时控制 {@link #revealsBothHands()}（勾选后不再「两侧手卡恒公开」）。
     */
    public boolean soloHideOpponentInfo = false;

    /** 写入本局「不自动显示对方卡片信息」标志（入房回执/建主预写两条路径共用） */
    public void setSoloHideOpponentInfo(boolean enabled) {
        soloHideOpponentInfo = enabled;
    }
    /** Solo 模式下四个席位展示的卡组名（index 0..3）：由 PlayerWaitingDialog 在房主为席位 1/2/3 选卡时回填，enterDuelingUI 会优先用 slot0/slot1 名称写回 GameTopInfo 代替默认玩家昵称；非 solo 模式不写入 */
    public final String[] soloSeatDeckNames = new String[]{"", "", "", ""};
    /** Solo 模式下四个席位选定的卡组文件路径（index 0..3）：与 soloSeatDeckNames 同源，由 PlayerWaitingDialog 回填；match 换 side 时按席位顺序载入对应卡组供编辑；非 solo 不写入 */
    public final String[] soloSeatDeckPaths = new String[]{"", "", "", ""};
    /** Solo match 换 side 会话内已弹出的换 side 界面计数：每次进入 SIDING 载入 soloSeatDeckPaths 的下一席位卡组并自增，新局开局（onDuelStart）复位为 0 */
    public int soloSideSession = 0;
    /** 本场 match 各席位“当前对局卡组”快照（主/额外/副卡码，0..3）：大厅提交卡组时登记、
     *  换 side 提交后按席位回写；换 side 编辑器据此载入，而不是从磁盘 ydk 重读（见 MatchDeckSnapshot） */
    public final MatchDeckSnapshot[] matchDecks = new MatchDeckSnapshot[]{
            new MatchDeckSnapshot(), new MatchDeckSnapshot(), new MatchDeckSnapshot(), new MatchDeckSnapshot()};

    /** 登记某席位当前对局卡组（solo：0..required-1 按席位；非 solo：恒为我方 0） */
    public void updateMatchDeck(int seat, List<Integer> main, List<Integer> extra, List<Integer> side) {
        if (seat < 0 || seat >= matchDecks.length) return;
        matchDecks[seat].update(main, extra, side);
    }
    /** 回放快进重排中（undo/restart/跳回合）：drawspec 覆盖层与长动画派发丢弃，配合 GameField.instantPlace 即时落位与音效静默，令闸门不阻塞、队列单帧排空；置位/复位在投喂线程而判读在主线程派发链，volatile 保证跨线程立即可见、防 JIT 提升旧值使抑制形同虚设 */
    public volatile boolean replaySkip = false;

    public boolean isStarted() { return duelStarted; }
    public boolean isInDuel() { return inDuel; }
    public boolean isSiding() { return siding; }
    /** 本局我方是否先攻（对齐 dInfo.isFirst） */
    public boolean isDuelFirst() { return duelIsFirst; }

    public int localPlayer(int player) {
        return duelIsFirst ? player : 1 - player;
    }

    /** 回放态：从录像头部卡码直取卡组/额外卡表，供堆叠区弹窗展开全面；其余模式返回 null */
    public List<Integer> getReplayZoneCodes(int viewPlayer, int location) {
        if (!replayMode || replayPlayer == null) return null;
        return replayPlayer.getReplayZoneCodes(viewPlayer, location);
    }

    /** 观战切视角请求（event_handler.cpp BUTTON_REPLAY_SWAP 观战分支 → is_swapping；手动为即时、自动延迟到消息消费点，实现见 DuelViewpointManager） */
    volatile boolean pendingSpectatorSwap;

    /**
     * 观战者手动「切换视角」的选择（true = 与服务器默认边相反）：跨局保持。
     * <p>为何必须粘性保存：{@code MSG_START} 在 {@code MessageUIHandler.onStart} 里按报文
     * {@code playerType} 重新推断 {@link #duelIsFirst}（对齐 duelclient.cpp）。观战端整条消息链
     * 被动画闸门一段段持住、队列常存积压（日志实证：点击时 {@code inDuel=false} 而本局已接近
     * 结束、结算时 {@code backlog=true}）——观战者刚点完切换，随后落地的积压 {@code MSG_START}
     * 就把视角静默还原并把新一局按默认边重建，观感就是「点了完全没反应」，只有先
     * 「跳到当前」把队列一次性落地、旧 MSG_START 不再在后头等着，之后的切换才能看见。
     * <p>复位点：新连接建立/断开（换服务器或退出观战回大厅）；新一局不重置，由
     * {@code onStart} 按其重新叠加视角。
     */
    public boolean spectatorViewSwapped;

    public void requestSpectatorSwap() { viewpoint.requestSpectatorSwap(); }

    /** 视角自动翻转（solo 逐回合把当回合方转到下方、撤回重同步落位）：仍排到下一个消息消费点，让上一回合的在途动画先播完 */
    public void requestAutoSpectatorSwap() { viewpoint.requestAutoSpectatorSwap(); }

    /** 作废尚未被消费的视角翻转请求（会话切换点：新一局开场、回放起停），防跨会话残留把当时场地镜像一次 */
    public void clearPendingSpectatorSwap() { viewpoint.clearPendingSpectatorSwap(); }

    /** 复位观战者的视角选择（新连接建立/断开）：不与下一场服务器的默认边叠加 */
    public void resetSpectatorViewPreference() {
        spectatorViewSwapped = false;
        viewpoint.clearPendingSpectatorSwap();
    }

    /** 按 MSG_START 的先攻方设定本局视角，观战席位叠加其自身视角选择（实现在 DuelViewpointManager） */
    public void applyDuelFirstFromPlayerType(int playerType) {
        viewpoint.applyDuelFirstFromPlayerType(playerType);
    }

    /** 开局重绑昵称后补一次观战视角对调，使左右昵称与已交换的场面一致（实现在 DuelViewpointManager） */
    public void applySpectatorViewNames() {
        viewpoint.applySpectatorViewNames();
    }

    /**
     * 观战中途接入且服务端已把当前局面补发到本端：补齐对局语境并切进决斗界面
     *（实现在 DuelViewpointManager，不在观战席位或已在对局中时空转）。
     *
     * @return true 表示本次为首次进入，调用方需再按快照的换边位定档视角
     */
    public boolean enterSpectatorDuelFromSnapshot() {
        return viewpoint.enterSpectatorDuelFromSnapshot();
    }

    /** 快照观战按服务端换边真值定档视角（仅首次进入后调，实现在 DuelViewpointManager）。 */
    public void applySnapshotViewSwap(boolean swapped) {
        viewpoint.applySnapshotViewSwap(swapped);
    }

    /** 请服务端补发当前局面（{@code CTOS_REQUEST_FIELD}，观战中途入房时用）：服务端未实现时本包被丢弃。 */
    public void requestField() {
        if (client != null) {
            client.sendRequestField();
        }
    }

    /** 给定协议侧玩家索引（0/1）是否代表我方（2=平局返回 false）；单人模式下双方均为我方 */
    public boolean isSelfSide(int player) {
        if (soloMode) return player != 2;
        return player != 2 && localPlayer(player & 1) == 0;
    }

    /**
     * 本端是否两侧手卡全公开（用户规格：只有录像回放与局域网纯单人这两类「观战自己」的场景；
     * 纯单人勾选「不自动显示对方卡片信息」时不再算公开）：
     * 两种场景下双方手卡卡码都由全量消息流/本机引擎给出，手卡一直是正面公开态，因此「从卡组抽卡」
     * （通常抽卡与卡的效果抽卡）应直接正面入手，不再走「里侧入手→翻到正面」的两步确认——那两步
     * 只属于联机对局里向对手揭示私有入手的语义，在公开态下反而与桌面版 gframe 不一致（gframe 手卡
     * 只按卡码贴图，卡码在手即正面）。正常决斗与观战不属本态：对方暗手卡到手仍须保持卡背遮蔽。
     */
    public boolean revealsBothHands() {
        // 纯单人勾选「不自动显示对方卡片信息」后不再两侧手卡恒公开：手卡朝向回落到常规卡码判据
        return replayMode || (soloMode && !soloHideOpponentInfo);
    }

    public void release() {
        // 注销引擎日志监听，避免 native 线程继续向已销毁的引擎派发
        OcgDuelEngine.setEngineLogListener(null);
        replayPlayer.stop();
        singleRunner.stop();
        disconnect();
        scriptEngine.release();
    }
}
