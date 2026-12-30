package cn.garymb.ygomobile.network.server;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import cn.garymb.ygomobile.engine.OcgDuelEngine;
import cn.garymb.ygomobile.network.YGOProtocol;

/**
 * Engine message analyzer, base layer of the split inheritance chain
 * (DuelAnalyzerBase <- DuelAnalyzer). Owns the shared masks / state
 * fields, the collaborator wiring points, the thin delegation surface
 * toward broadcaster, zone refresh and the undo guard, the byte
 * utilities, and the two largest self-contained question cases of the
 * analyze() switch hoisted verbatim as int-returning handlers (they
 * end in "return 1;" only, so extraction is behaviour-preserving).
 */
abstract class DuelAnalyzerBase implements YGOProtocol {

    protected static final String TAG = "DuelAnalyzer";

    static final int REFRESH_MZONE_FLAG = 0x881fff;
    static final int REFRESH_SZONE_FLAG = 0x681fff;
    static final int REFRESH_HAND_FLAG = 0x681fff;
    static final int REFRESH_GRAVE_FLAG = 0x81fff;
    static final int REFRESH_EXTRA_FLAG = 0xe81fff;
    static final int REFRESH_SINGLE_FLAG = 0xf81fff;
    /** 除外区撤回重同步查询掩码：与墓地同档（公开区，无指示物/素材语义），只为客户端补齐占位卡的卡码与姿态。 */
    static final int REFRESH_REMOVED_FLAG = 0x81fff;
    protected static final int SHUFFLE_HAND_FLAG = 0x781fff;
    protected static final int SHUFFLE_SET_FLAG = 0x181fff;

    /**
     * 撤回全量重同步专用 Mzone 掩码：{@link #REFRESH_MZONE_FLAG} 之上追加
     * {@code QUERY_OVERLAY_CARD} 补发素材卡码（对齐 ocgapi.cpp，否则叠放素材渲染成卡背）、
     * {@code QUERY_COUNTERS} 补发指示物整值（用户反馈：撤回后卡上的各种指示物没跟着回退）。
     * <p>指示物在实况链路里只由 {@code MSG_ADD/REMOVE_COUNTER} 逐次增减（客户端
     * {@code ClientCard.counters}），而 {@code query_field_info} 的 reload 载荷只写张数与姿态；重同步批
     * 若不带上本查询位，客户端清场重建出的全新卡片就没有任何来源把回退点的指示物填回去，
     * 表现为「撤回一次，场上所有指示物凭空消失」。ocgcore 的 {@code card::get_infos} 对本查询位
     * 不受 use_cache 影响、恒写该卡当前全部指示物（card.cpp L323-329），故整值即回退点真值。
     */
    static final int RESYNC_MZONE_FLAG = REFRESH_MZONE_FLAG | OcgDuelEngine.QUERY_OVERLAY_CARD
            | OcgDuelEngine.QUERY_COUNTERS;
    /** 撤回全量重同步专用 Szone 掩码：与 {@link #RESYNC_MZONE_FLAG} 同一理由补 {@code QUERY_COUNTERS}
     *  （永续/场地/装备魔陷上的指示物同样只活在增减消息里）；素材卡码本区无，不追加。 */
    static final int RESYNC_SZONE_FLAG = REFRESH_SZONE_FLAG | OcgDuelEngine.QUERY_COUNTERS;

    static final int QUERY_CODE_POSITION = OcgDuelEngine.QUERY_CODE | OcgDuelEngine.QUERY_POSITION;
    static final int MSG_HEADER_LEN = 3; // MSG_UPDATE_DATA + player + location
    static final int CARD_HEADER_LEN = 4; // MSG_UPDATE_CARD + player + location + sequence

    ServerDuel owner;
    GameRoom room;
    boolean soloMode;

    /**
     * 纯单人「不自动显示对方卡片信息」生效中：solo 房间、房主勾选该项且两席位同连接。
     * 出站消息改发「当前回合方视角」版本——属于回合一方的消息发全量，另一方发遮蔽版。
     */
    boolean soloViewerMasked() {
        return soloMode && room.soloHideOpponentInfo
                && room.players[0] != null && room.players[0] == room.players[1];
    }

    /** 当前视角方（= 回合方，协议侧 0/1；-1 = 开局尚未定档，按“双方均不可见”处理） */
    int viewerPlayer() {
        return liveTurnPlayer;
    }

    /** 该协议侧玩家是否即当前视角方 */
    boolean viewerOwns(int player) {
        return viewerPlayer() >= 0 && player == viewerPlayer();
    }

    // 撤回（undo）支持：静默重放与重同步

    /** 静默重放态：{@link ServerDuel} 为撤回重建引擎并逐条重放历史应答时置真——出站被压制但录制/遮蔽语义不变。 */
    boolean silent;
    /** 只发不录态：撤回后全量重同步属传输层补偿，不写进录像。 */
    boolean recordSuppressed;
    /** 静默重放期间捕获的终端询问消息原字节（撤回后原样重发给待应答方）。 */
    byte[] silentTerminal;

    /**
     * 可见卡片动作消息的序号（每次发出一张真正看得见的动作消息 +1，见 {@link #isVisibleActionMsg}）。
     * 仅供人机聊天闸门使用：{@code ServerDuelBase#getResponse} 用它判断“这一步到底有没有做出实际动作”，
     * 只有真产生了动作才放行一条台词，避免「是否发动=否」/纯选择类应答把整轮计划提前放出去。
     */
    int actionMsgSeq;

    /** 该引擎消息是否构成玩家能看到的卡片动作（召唤/发动/攻击/移动/攻守变化/伤害与 LP 变动等）。 */
    static boolean isVisibleActionMsg(int type) {
        switch (type) {
            case EngineMessage.MSG_MOVE:
            case EngineMessage.MSG_SET:
            case EngineMessage.MSG_POS_CHANGE:
            case EngineMessage.MSG_SUMMONING:
            case EngineMessage.MSG_SUMMONED:
            case EngineMessage.MSG_SPSUMMONING:
            case EngineMessage.MSG_SPSUMMONED:
            case EngineMessage.MSG_FLIPSUMMONING:
            case EngineMessage.MSG_FLIPSUMMONED:
            case EngineMessage.MSG_CHAINING:
            case EngineMessage.MSG_CHAIN_SOLVED:
            case EngineMessage.MSG_CHAIN_END:
            case EngineMessage.MSG_ATTACK:
            case EngineMessage.MSG_BATTLE:
            case EngineMessage.MSG_DRAW:
            case EngineMessage.MSG_DAMAGE:
            case EngineMessage.MSG_RECOVER:
            case EngineMessage.MSG_PAY_LPCOST:
            case EngineMessage.MSG_LPUPDATE:
            case EngineMessage.MSG_EQUIP:
            case EngineMessage.MSG_CARD_TARGET:
            case EngineMessage.MSG_SHUFFLE_HAND:
            case EngineMessage.MSG_ADD_COUNTER:
            case EngineMessage.MSG_REMOVE_COUNTER:
                return true;
            default:
                return false;
        }
    }
    /**
     * 撤回整局重放的接收连接（本机拉起的人机席位，见 {@code GameRoomBase#peerNeedsReplayResync}；
     * TAG 下可多席）。非空时静默重放不再只录不发，而是把整段消息流按原屏蔽语义发给它们，使它们的
     * 本地局面跟着回到回退点；仅在 {@code ServerDuel#undoLastResponse} 的「重建重放 + reload 重同步」
     * 窗口内非空，窗口结束即清空。
     */
    final List<ServerConnection> undoReplaySinks = new ArrayList<>();

    /** dp 是否属于撤回整局重放的接收席位集合。 */
    boolean isUndoReplaySink(ServerConnection dp) {
        return dp != null && undoReplaySinks.contains(dp);
    }
    /** 此刻正处于 {@link UndoQuestionGuard#resyncAfterUndo} 的 reload/refresh 批内：{@link #undoReplaySinks} 整批跳过（它们已由重放同步）。 */
    boolean undoResyncBurst;
    /** waitforResponse 已置位、等待下一条 sendToPlayer 作为终端询问的标记。 */
    boolean silentWaitPending;
    /** 最近一次下发给某席位的询问报文原字节（MSG_SELECT_*，首字节 10..26）；询问权威源在服务端，RETRY 时靠它原样重发。 */
    byte[] liveQuestion;
    /** {@link #liveQuestion} 挂给的协议席位（-1=无），由 {@link #waitforResponse(int)} 随每次挂起一并记下。 */
    int liveQuestionResponder = -1;
    /** 本次询问挂出的时刻（毫秒），询问保活据此判断「挂了但迟迟没有答复」。 */
    long liveQuestionAtMs;
    /** 本询问已被原样重发的次数（上限由调用方给定，防止与客户端的坏应答形成乒乓）。 */
    int liveQuestionRedeliveries;
    /** 本询问是否来自撤回的延后重挂；保活心跳只复查这一路（撤回是唯一会抹掉再重挂已挂询问的操作）。 */
    boolean liveQuestionFromUndo;
    /** 询问代次：每挂起一次自增，与 {@link #liveQuestionGeneration} 配对才判定 liveQuestion 是否为引擎当前在等的那条。 */
    int askGeneration;
    /** {@link #liveQuestion} 所属的等待代次（-1 = 无）。 */
    int liveQuestionGeneration = -1;
    /** 同一条询问被连续判非法的次数（只在 MSG_RETRY 累加），用于识别「对端已答不出这道题」的死局。 */
    int retryStreak;
    /** {@link #retryStreak} 对应的那一条询问字节（用于判断「还是同一道题」）。 */
    byte[] lastRetryAsk;
    /** 本次 {@link #sendToPlayer} 是否为 RETRY / 自愈之后的原样重发（重发不该把重试计数清零）。 */
    boolean resendingAfterRetry;
    /** 已施过熔断重答的询问代次：同一条询问至多代替它答一次，绝不反复代答。 */
    int deadlockBreakGeneration = -1;
    /** 连续非法应答达到这个次数即启动熔断重答（正常的客户端不会连续三次答错同一道题）。 */
    protected static final int RETRY_STREAK_LIMIT = 3;
    /** 撤回重同步待重挂询问的席位（-1 = 无待重挂）；见 {@link #hangUndoTerminalQuestion()}。 */
    int undoAskResponder = -1;
    /** 静默重放期间统计的回合数（客户端 field.turnCount 需与之对齐，MSG_RELOAD_FIELD 不带回合号）。 */
    int silentTurnCount;
    /** 最后一条 MSG_NEW_TURN 的协议侧玩家索引 / 最后一条 MSG_NEW_PHASE 的阶段值。 */
    int silentTurnPlayer;
    int silentPhase;
    /** 静默重放期间统计的「有效效果发动」条数（MSG_CHAINING 且 code>0、desc>MAX_STRING_ID，
     *  与客户端 EffectActivationLedger.record 的登记判据同口径）：STOC_UNDO_ACK 携回，
     *  客户端据此把回退后缀之外的发动账本条目剪除（被本次撤回抹掉的使用过的效果恢复未使用）。
     *  由 {@link UndoQuestionGuard#beginSilentReplay()} 复位。 */
    int silentChainEvents;

    /** 当前挂起询问是否为「行动宣言」询问（IDLECMD/BATTLECMD）：撤回以此为锚点整段回退，由 {@link ServerDuel#getResponse} 消费后清零。 */
    int pendingActionQuestion;
    /** 引擎在等玩家宣言卡片：应答是卡号，须换成对局里的（见 {@link ServerDuelBase#getResponse}）。被拒后的重答也算 */
    boolean cardAsked;
    /** 最近一条 MSG_NEW_PHASE 的阶段值（协议侧位掩码），live 与重放均更新；供 {@link #isPhaseActivationAnchor} 判定 DP/SP。 */
    int livePhase;
    /**
     * 已走过的回合数（MSG_NEW_TURN 逐条 +1；{@link #beginSilentReplay} 先归零，重放到回退点停下
     * 即回退点的回合数）。{@code MSG_RELOAD_FIELD} 不携回合数，现仅供断线重连的 STOC_RESUME_ACK
     * 把客户端 {@code field.turnCount} 回填到服务端真值（与撤回靠 STOC_UNDO_ACK 补齐同源）。
     */
    int liveTurnCount;
    /** 最近一条 MSG_NEW_TURN 的当前回合玩家（协议侧，-1=未定）。live 与重放均更新。 */
    int liveTurnPlayer = -1;
    /** 是否正处于连锁结算中（MSG_CHAINING 置真、CHAIN_END/新回合/新阶段复位）；DP/SP 发动询问仅在不在连锁中才计为锚点。 */
    boolean liveChainActive;
    /** 引擎当前是否处于「整个卡组翻转正面朝上」状态（core.deck_reversed）。MSG_REVERSE_DECK 取反、
     *  静默重放开始复位；live 与重放共用 analyze，故重放后其值即回退点该有的真实状态，
     *  供 {@link UndoQuestionGuard#resyncAfterUndo} 在 reload 之后补发翻转与顶卡卡码。 */
    boolean liveDeckReversed;

    /** 引擎当前的场地封锁掩码（协议侧位布局：p0 低 16 位、p1 高 16 位，与客户端 disabledField 同构）：
     *  ocgcore 的 MSG_FIELD_DISABLED 携的是 {@code player[].disabled_location} 的完整累计值而非常量位
     *  （processor.cpp refresh_location_info：仅在值变化时下发整值），所以本字段只需赋值不需或运算；
     *  live 与静默重放共用 analyze，且重放从开局重建引擎（开局无封锁，{@link #beginSilentReplay} 归零），
     *  故重放到回退点停下后本字段即回退点的真值，供 {@link UndoQuestionGuard#resyncAfterUndo} 在重同步批
     *  末尾补发一条 MSG_FIELD_DISABLED——query_field_info 的 reload 载荷不携禁用态，不补发则客户端只能
     *  靠发动条数戳剪除白 X，链外适用的封区（戳为 0）永远剪不掉（用户反馈：撤回后白 X 不消失）。 */
    int liveDisabledField;

    /**
     * 场上各格当前的「回合计数」（ocgcore {@code card::count_turn} 发的 {@code MSG_CARD_HINT}/CHINT_TURN）：
     * key = 协议侧 {@code controler | location<<8 | sequence<<16}（与 {@code get_info_location()} 前三字节同构，
     * 第 4 字节在素材位上是子序号、在场卡上是姿态，客户端本来就读而不用，故不入键），
     * value = {@code [原始 info_location 四字节, 计数值]}，用 {@link LinkedHashMap} 保持首次登记的先后。
     *
     * <p>为什么只能服务端留：{@code card::turn_counter}（card.h L181）在 ocgcore 里没有任何
     * {@code QUERY_*} 位可查，{@code query_field_info} 的 reload 载荷也不携；而撤回/重连的重同步会让客户端
     * {@code field.clear()} 后重建全新 {@code ClientCard}，不补发就没有任何来源把回退点的计数写回去
     *（用户反馈：撤回后「还剩 n 个回合」一类计数没跟着回退）。
     *
     * <p>口径与 {@link #liveDisabledField} 一致：live 与静默重放共用同一解析主循环（{@code DuelAnalyzer#analyze}），
     * {@link UndoQuestionGuard#beginSilentReplay()} 先清空、重放里的本消息逐条重写，停下即回退点的真值。
     * 客户端在 {@code MSG_MOVE} 里一律清掉该卡的 cHint/chValue（duelclient.cpp L2999-3000），所以卡一
     * 移动就必须作废本格条目（见 {@link #forgetTurnHint}），否则补发会把旧账挂到占了同一格的新卡上。
     */
    final Map<Integer, int[]> liveTurnHints = new LinkedHashMap<>();

    /** 回合计数留存格的键（协议侧控制者/区域/序号三元组，与 {@code get_info_location()} 低 24 位同构）。 */
    static int turnHintKey(int cc, int cl, int cs) {
        return (cc & 0xFF) | ((cl & 0xFF) << 8) | ((cs & 0xFF) << 16);
    }

    /**
     * 记下（或覆盖）一格的回合计数：只处理 {@code CHINT_TURN}，其余 chtype（选卡/种族/属性/数字
     * 属询问途中的临时通报，desc 类另有留存）一律忽略；计数归零即删条目，与客户端「value==0 不显示」
     * 同口径，免得重同步批为空计数白发包。
     */
    void noteTurnHint(int infoLocation, int hintType, int value) {
        if (hintType != EngineMessage.CHINT_TURN) {
            return;
        }
        int cc = infoLocation & 0xFF;
        int cl = (infoLocation >> 8) & 0xFF;
        int cs = (infoLocation >> 16) & 0xFF;
        if (value == 0) {
            liveTurnHints.remove(turnHintKey(cc, cl, cs));
            return;
        }
        liveTurnHints.put(turnHintKey(cc, cl, cs), new int[]{infoLocation, value});
    }

    /** 某格上的卡移动/换位/离场：该格的回合计数随本次位移作废（与客户端 MSG_MOVE 清 cHint 同步）。 */
    void forgetTurnHint(int cc, int cl, int cs) {
        liveTurnHints.remove(turnHintKey(cc, cl, cs));
    }

    /** 整个区域（里侧魔陷洗牌一类）的回合计数条目一律作废。 */
    void forgetTurnHintsIn(int location) {
        for (Iterator<Map.Entry<Integer, int[]>> it = liveTurnHints.entrySet().iterator(); it.hasNext(); ) {
            if (((it.next().getKey() >> 8) & 0xFF) == (location & 0xFF)) {
                it.remove();
            }
        }
    }

    /** TAG 换人（MSG_TAG_SWAP）：该位场上怪兽/魔陷区的格全部换了一批卡，计数随之一律作废。 */
    void forgetTurnHintsOf(int player) {
        for (Iterator<Map.Entry<Integer, int[]>> it = liveTurnHints.entrySet().iterator(); it.hasNext(); ) {
            int key = it.next().getKey();
            int cl = (key >> 8) & 0xFF;
            if ((key & 0xFF) == (player & 0xFF)
                    && (cl == EngineMessage.LOCATION_MZONE || cl == EngineMessage.LOCATION_SZONE)) {
                it.remove();
            }
        }
    }

    // 协作类（同包，持 analyzer 反向引用，共享状态读写本体）
    DuelViewBroadcaster broadcaster;
    DuelZoneRefresh zoneRefresh;
    UndoQuestionGuard undoGuard;
    SpectatorSnapshot spectatorSnapshot;

    /**
     * 决斗中途接入的观战席位：定向补发当前局面快照（张数 + reload + 各区遮蔽刷新 +
     * STOC_FIELD_FINISH），实现见 {@link SpectatorSnapshot}；不在对局中时为空操作。
     */
    void sendSpectatorSnapshot(ServerConnection sink) { spectatorSnapshot.sendTo(sink); }

    /** 进入/退出静默重放：清零捕获槽，后续 analyze 只录不发（实现见 UndoQuestionGuard）。 */
    void beginSilentReplay() { undoGuard.beginSilentReplay(); }
    void endSilentReplay() { undoGuard.endSilentReplay(); }

    long pduel() { return owner.pduel; }

    /**
     * MSG_SELECT_BATTLECMD payload walk, zone refresh and question
     * hang. Body moved verbatim from the analyze() switch case.
     */
    int selectBattleCmd(byte[] msg, int start, int cursor) {
        int player;
        int count;
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 11;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 8 + 2;
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    refreshHand(0);
                    refreshHand(1);
                    waitforResponse(player);
                    // 战斗指令的应答 = 攻击宣言 / 切 M2 / 结束阶段，是撤回的动作锚点
                    pendingActionQuestion = EngineMessage.MSG_SELECT_BATTLECMD;
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
    }

    /**
     * MSG_SELECT_IDLECMD payload walk, zone refresh and question
     * hang. Body moved verbatim from the analyze() switch case.
     */
    int selectIdleCmd(byte[] msg, int start, int cursor) {
        int player;
        int count;
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    for (int g = 0; g < 5; g++) {
                        count = msg[cursor] & 0xFF;
                        cursor++;
                        cursor += count * 7;
                    }
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 11 + 3;
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    refreshHand(0);
                    refreshHand(1);
                    waitforResponse(player);
                    // 空闲指令的应答 = 召唤/特召/盖卡/发动/切阶段，是撤回的动作锚点
                    pendingActionQuestion = EngineMessage.MSG_SELECT_IDLECMD;
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
    }

    // === 等待应答（实现见 DuelViewBroadcaster） ===
    void waitforResponse(int playerid) { broadcaster.waitforResponse(playerid); }

    // === 区域刷新（实现见 DuelZoneRefresh） ===
    void refreshMzone(int player) { zoneRefresh.refreshMzone(player); }
    void refreshMzone(int player, int flag, int useCache) { zoneRefresh.refreshMzone(player, flag, useCache); }
    void refreshSzone(int player) { zoneRefresh.refreshSzone(player); }
    void refreshSzone(int player, int flag, int useCache) { zoneRefresh.refreshSzone(player, flag, useCache); }
    void refreshHand(int player) { zoneRefresh.refreshHand(player); }
    void refreshHand(int player, int flag, int useCache) { zoneRefresh.refreshHand(player, flag, useCache); }
    void refreshGrave(int player) { zoneRefresh.refreshGrave(player); }
    void refreshGrave(int player, int flag, int useCache) { zoneRefresh.refreshGrave(player, flag, useCache); }
    void refreshExtra(int player) { zoneRefresh.refreshExtra(player); }
    void refreshExtra(int player, int flag, int useCache) { zoneRefresh.refreshExtra(player, flag, useCache); }
    /** 撤回重同步专用：额外卡组按双视角发送（本人全量、对手/观战遮蔽里侧），见 {@link DuelZoneRefresh#refreshExtraResync}。 */
    void refreshExtraResync(int player, int flag, int useCache) { zoneRefresh.refreshExtraResync(player, flag, useCache); }
    /** 撤回重同步专用：除外区按双视角发送（本人全量、对手/观战遮蔽里侧），见 {@link DuelZoneRefresh#refreshRemovedResync}。 */
    void refreshRemovedResync(int player, int flag, int useCache) { zoneRefresh.refreshRemovedResync(player, flag, useCache); }
    void refreshSingle(int player, int location, int sequence) { zoneRefresh.refreshSingle(player, location, sequence); }
    void refreshSingle(int player, int location, int sequence, int flag) { zoneRefresh.refreshSingle(player, location, sequence, flag); }

    // === 发送 / 录制（实现见 DuelViewBroadcaster） ===
    protected void recordFrame(byte[] full) { broadcaster.recordFrame(full); }
    protected void sendDualViewAndRecord(int ownerPlayer, byte[] full, byte[] masked) { broadcaster.sendDualViewAndRecord(ownerPlayer, full, masked); }
    void sendToPlayer(ServerConnection dp, byte[] data) { broadcaster.sendToPlayer(dp, data); }
    void sendToObservers(byte[] data) { broadcaster.sendToObservers(data); }
    void broadcastMsg(byte[] data) { broadcaster.broadcastMsg(data); }
    protected void emit(ServerConnection dp, byte[] data) { broadcaster.emit(dp, data); }
    protected void emitObservers(byte[] data) { broadcaster.emitObservers(data); }

    // === 撤回后的全量重同步（实现见 UndoQuestionGuard） ===
    void resyncAfterUndo(byte[] reloadField) { undoGuard.resyncAfterUndo(reloadField); }
    void hangUndoTerminalQuestion() { undoGuard.hangUndoTerminalQuestion(); }
    boolean hasLiveAsk() { return undoGuard.hasLiveAsk(); }
    boolean rehangPendingQuestion(String reason) { return undoGuard.rehangPendingQuestion(reason); }
    boolean canRedeliverQuestion(int maxRedeliveries) { return undoGuard.canRedeliverQuestion(maxRedeliveries); }
    void beatPendingQuestion(long nowMs, long graceMs, int maxRedeliveries) { undoGuard.beatPendingQuestion(nowMs, graceMs, maxRedeliveries); }
    /** DP/SP 发动询问是否为可整段撤回的动作锚点（实现见 UndoQuestionGuard）。 */
    boolean isPhaseActivationAnchor(int responderPlayer, int questionType) {
        return undoGuard.isPhaseActivationAnchor(responderPlayer, questionType);
    }
    protected static byte[] defaultPassAnswer(int qtype) { return UndoQuestionGuard.defaultPassAnswer(qtype); }

    protected static byte[] range(byte[] msg, int from, int to) {
        return Arrays.copyOfRange(msg, from, Math.min(to, msg.length));
    }

    /** 遍历 count 个选卡项，逐个把非应答方可见的卡码清零（SELECT_CARD/UNSELECT/SUM 共用），返回新游标。 */
    protected static int maskCodesForOpponent(byte[] msg, int cursor, int count, int player) {
        for (int i = 0; i < count; i++) {
            int codeOff = cursor;
            cursor += 4;
            int c = msg[cursor] & 0xFF;
            cursor++;
            cursor += 3;
            if (c != player) {
                writeInt32(msg, codeOff, 0);
            }
        }
        return cursor;
    }

    static int readInt32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    static void writeInt32(byte[] b, int o, int v) {
        b[o] = (byte) (v & 0xFF);
        b[o + 1] = (byte) ((v >> 8) & 0xFF);
        b[o + 2] = (byte) ((v >> 16) & 0xFF);
        b[o + 3] = (byte) ((v >> 24) & 0xFF);
    }

    static void zeroRange(byte[] b, int off, int count) {
        if (count > 0) {
            Arrays.fill(b, off, off + count, (byte) 0);
        }
    }
}
