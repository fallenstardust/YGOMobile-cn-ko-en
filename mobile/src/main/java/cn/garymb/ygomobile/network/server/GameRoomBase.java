package cn.garymb.ygomobile.network.server;

import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.network.BufferIO;
import cn.garymb.ygomobile.network.YGOProtocol;
import cn.garymb.ygomobile.utils.CardCodes;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import ocgcore.DataManager;

/**
 * LAN game room state machine, base layer of the split inheritance
 * chain (GameRoomBase <- GameRoomMid <- GameRoom). Owns every room
 * state field, the solo slot helpers, the STOC sending utilities,
 * the payload builders and the HostInfo record. The original
 * package-private constructor body lives here under the base name
 * so the final server / hostInfo fields keep their finality.
 */
abstract class GameRoomBase implements YGOProtocol {

    protected static final String TAG = "GameRoom";

    /** STOC_HS_PLAYER_CHANGE 状态位（network.h PLAYERCHANGE_*）。 */
    static final int PLAYERCHANGE_OBSERVE = 0x8;
    static final int PLAYERCHANGE_READY = 0x9;
    static final int PLAYERCHANGE_NOTREADY = 0xa;
    static final int PLAYERCHANGE_LEAVE = 0xb;

    /** 观战人数上限（对齐 game.h DEFAULT_WATCHER，取一个保守值）。 */
    protected static final int MAX_OBSERVER = 50;

    /**
     * 对局中掉线席位的宽限期（本工程扩展，用户规格 60s）：期间不判负、不释放席位，等其他端
     * 用 CTOS_RESUME_GAME 接回；到时仍未重连则按原有“对手离开”处理。
     */
    static final long RESUME_GRACE_MS = 60000L;

    /** 每席位的掉线时刻（0 = 在线）：与 {@code ServerConnection#linkDetached} 配对，供宽限到期判定。 */
    final long[] detachedAtMs = new long[4];

    /** 最大可用规则号（对齐 game.h CURRENT_RULE / MASTER_RULE）。 */
    static final int CURRENT_RULE = 5;

    final LanGameServer server;

    // —— 房间基本信息 ——
    String roomName = "";
    String roomPass = "";
    final HostInfo hostInfo = new HostInfo();
    ServerConnection hostPlayer;

    // —— 玩家座位（对齐 TagDuel::players/pplayer/ready；TAG 下 0..3 为四个席位，其余只用 0/1）——
    final ServerConnection[] players = new ServerConnection[4];
    final ServerConnection[] pplayer = new ServerConnection[4];
    final boolean[] ready = new boolean[4];
    /** TAG 逐席位投降确认态（对齐 TagDuel::surrender[4]），每回合开始复位。 */
    final boolean[] surrender = new boolean[4];
    /** TAG 每队当前行动席位（对齐 TagDuel::cur_player[2]）：引擎侧只认队伍 0/1，询问发给该队此刻轮到的人。 */
    final ServerConnection[] curPlayer = new ServerConnection[2];
    /** TAG 回合计数（对齐 TagDuel::turn_count）：逐回合在本队两席位间轮转。 */
    int turnCount = 0;
    final Set<ServerConnection> observers = new LinkedHashSet<>();

    // —— 卡组（校验后按 main/extra 拆分，见 ServerDuel 装载）——
    // TAG 赛制需 4 副（4 席位），其余 2 副；统一按 4 槽分配，多余的槽位不使用。
    final PlayerDeck[] decks = new PlayerDeck[]{new PlayerDeck(), new PlayerDeck(), new PlayerDeck(), new PlayerDeck()};
    final int[] deckError = new int[4];
    private volatile CardCodes cardCodes;

    /**
     * 本房间从第一副卡组起始终用同一份对照：对局中途在线对照表或卡库更新时，
     * 宣言的卡号仍要换成与卡组相同的那个。
     */
    final CardCodes cardCodes() {
        CardCodes codes = cardCodes;
        if (codes == null) {
            codes = PreReleaseCodes.get();
            // 卡库还没加载完时不能定下：那时一张卡也没有
            if (DataManager.get().isDataLoaded()) {
                codes = codes.frozen();
                cardCodes = codes;
            }
        }
        return codes;
    }

    // —— 开局前猜拳/先攻 ——
    final int[] handResult = new int[2];
    int tpPlayer = 0;
    int duelStage = DUEL_STAGE_BEGIN;

    // —— match 赛制（MODE_MATCH）——
    boolean matchMode = false;
    int matchKill = 0;
    int duelCount = 0;
    final int[] matchResult = new int[3];

    // —— 计时 ——
    final int[] timeLimit = new int[2];
    int timeElapsed = 0;
    int lastResponse = 0;

    /** Solo mode flag (decoded from hostInfo.mode & 0x10). */
    boolean soloMode = false;
    /** 纯单人「不自动显示对方卡片信息」（HostInfo pad[2] bit0，仅 SingleModeDialog 纯单人页可置位）：
     *  置位后 DuelAnalyzer 只把「当前回合方视角」版本的场地消息发给本连接（对方私有卡码按遮蔽版）。 */
    boolean soloHideOpponentInfo = false;
    /** 引擎以 TAG 开局（DUEL_TAG_MODE + 4 副卡组）：纯单人 TAG 由房主一条连接操控 4 席位，
     *  其余（人机 TAG、真 LAN TAG）为 4 条连接各占一席位。 */
    boolean tagMode = false;
    /** Track how many decks have been submitted in solo mode (expect 2, or 4 for TAG). */
    int soloDeckCount = 0;
    /** match 换 side 阶段已提交的备牌卡组份数（solo 逐席位引导，非 solo 不使用）。 */
    int soloSideCount = 0;
    /** 本局换 side 会话内各 decks 槽位是否已被写回：solo 按内容归位后占位，
     *  防止同一槽位被重复写回；每局 duelEndProc 复位。 */
    final boolean[] soloSideFilled = new boolean[4];

    /** solo 开局前需收集的卡组份数：TAG 4 份、其余 2 份。 */
    int requiredSoloDecks() {
        return tagMode ? 4 : 2;
    }

    // ==================================================================
    // 席位 / 队伍寻址（TAG 4 席位：引擎侧 player 恒为队伍，席位 2t/2t+1 同队）
    // ==================================================================

    /** 真 4 席位 TAG（每条连接一个席位）；纯单人 TAG 不属本路。 */
    boolean isMultiSeatTag() {
        return tagMode && !soloMode;
    }

    /** 本房间的决斗位数量：TAG 4 席位、其余 2。 */
    int seatCount() {
        return isMultiSeatTag() ? 4 : 2;
    }

    /**
     * 引擎侧 player（TAG 下即队伍：0=A 队、1=B 队）此刻应当应答的连接：
     * 真 TAG 取该队当前行动席位，其余情形即该座位连接。
     */
    ServerConnection duelPlayer(int team) {
        if (!isMultiSeatTag()) {
            return players[team];
        }
        ServerConnection c = curPlayer[team];
        return c != null ? c : players[team * 2];
    }

    /** 队伍首席位（猜拳与先攻选择由两队首席操作）：真 TAG 为 0/2，其余为 0/1。 */
    int teamCaptainSeat(int team) {
        return isMultiSeatTag() ? team * 2 : team;
    }

    /** 席位所属队伍（引擎侧 player）：真 TAG 取 seat&gt;&gt;1，其余席位号即队伍号。 */
    int seatTeam(int seat) {
        return isMultiSeatTag() ? (seat >> 1) : seat;
    }

    /** 某队的全部决斗位连接（真 TAG 两席，其余单席）。 */
    ServerConnection[] teamSeats(int team) {
        if (!isMultiSeatTag()) {
            return new ServerConnection[]{players[team]};
        }
        return new ServerConnection[]{players[team * 2], players[team * 2 + 1]};
    }

    /** 除 keep 之外的全部决斗位连接（遮蔽版发送对象），按连接身份去重避免同连接双收。 */
    ServerConnection[] otherSeats(ServerConnection keep) {
        ArrayList<ServerConnection> out = new ArrayList<>();
        int n = seatCount();
        for (int i = 0; i < n; i++) {
            ServerConnection c = players[i];
            if (c != null && c != keep && !out.contains(c)) {
                out.add(c);
            }
        }
        return out.toArray(new ServerConnection[0]);
    }

    /**
     * solo 换 side：按提交卡组“主+额外+副整体多重集”在未写回的槽位中定位归属，
     * 鲁棒于先后手轮转造成的槽位错位；内容均不匹配（如双方卡组完全一致）时回退首个未写回槽位。
     * 无可用槽位（已全部写回）返回 -1。
     */
    int resolveSoloSideSlot(PlayerDeck nd, int required) {
        for (int i = 0; i < required; i++) {
            if (!soloSideFilled[i] && nd.sameCardUnion(decks[i])) {
                return i;
            }
        }
        for (int i = 0; i < required; i++) {
            if (!soloSideFilled[i]) {
                return i;
            }
        }
        return -1;
    }

    /** 进行中的决斗引擎，TPResult 时创建，EndDuel 后置空。 */
    ServerDuel duel;

    /**
     * 本局是否已经开始且尚未收尾：猜拳、选先攻、决斗中与局间换 side。用于拒绝对局中占用
     * 空闲决斗位（中途连入的一律落观战席），也用作定向补发局面快照的前置判定。
     */
    boolean duelInProgress() {
        return duelStage == DUEL_STAGE_FINGER || duelStage == DUEL_STAGE_FIRSTGO
                || duelStage == DUEL_STAGE_DUELING || duelStage == DUEL_STAGE_SIDING;
    }

    /**
     * 最近一次「某席位正在行动」的落点与时刻（挂出询问或收到应答时刷新）。仅供人机聊天闸门使用：
     * 人机在别人回合发动卡片效果（连锁/手坑等）属于「正在行动」，其操作播报应放行；带时间窗，
     * 避免长时间放行导致回刷屏。非人机房间不读这两个字段。
     */
    int lastActingSeat = -1;
    long lastActingAtMs = 0L;

    /** 记录某席位刚在行动（挂询问/收应答），供聊天闸门判断“它刚发动了效果”。 */
    void noteSeatActing(int seat) {
        if (seat < 0) {
            return;
        }
        lastActingSeat = seat;
        lastActingAtMs = System.currentTimeMillis();
    }

    /**
     * 本房间的对席由本机拉起（WindBot 人机），不接受撤回的全量重同步：WindBot 的引擎消息注册表
     * 里没有 {@code MSG_RELOAD_FIELD}(162)，其 {@code OnPacket} 对未注册消息整条静默丢弃，于是 reload 之后
     * 它的场面模型仍停在「被撤掉的那个动作之后」，随后按回退后的区/序号取卡会直接抛异常并弄死它的收包
     * 线程（socket 却不关，症状是人机不再行动而投降仍可用）。置真后服务端改用「整局重放」把它带回回退点，
     * 见 {@code ServerDuel#replayResyncPeer}。双人局域网对局不置真，照旧走 reload 重同步。
     */
    boolean peerNeedsReplayResync = false;

    /**
     * 「上一条 /ai 已请求拉起、人机尚未入座」的截止时刻（{@link System#currentTimeMillis()} 基准，
     * 0=无等待中的人机，见 {@code GameRoomMid#handleAiChatCommand}）：同一操作被重复递达时，
     * 两条 /ai 会各拉起一个人机，加入播报与台词在等待界面整组翻倍（用户反馈）；
     * 在该时刻前到达的重复 /ai 一律忽略，人机入座即清零，拉起失败超时后允许重新呼叫。
     */
    long chatBotJoinDeadline = 0L;


    GameRoomBase(LanGameServer server) {
        this.server = server;
    }

    // ==================================================================
    // 发送工具
    // ==================================================================

    void sendError(ServerConnection dp, int msgType, long code) {
        if (dp == null) {
            return;
        }
        ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) msgType);
        b.put(new byte[3]); // padding
        b.putInt((int) code);
        dp.send(STOC_ERROR_MSG, b.array());
    }

    /** 广播一条 STOC_GAME_MSG（引擎消息）给 players[who] 与观战，或指定单个玩家。 */
    void sendGameMsg(ServerConnection dp, byte[] data) {
        if (dp != null) {
            dp.send(STOC_GAME_MSG, data);
        }
    }

    /** 向全体决斗位与观战广播同一条 GAME_MSG（对齐 SendBufferToPlayer + ReSendToPlayer）。 */
    void broadcastGameMsg(byte[] data) {
        ServerConnection p0 = players[0];
        for (int i = 0; i < seatCount(); i++) {
            ServerConnection p = players[i];
            // Solo mode / 同连接重入：按身份去重，避免同一条消息（如 MSG_WIN）双发
            if (p != null && (i == 0 || p != p0)) {
                p.send(STOC_GAME_MSG, data);
            }
        }
        for (ServerConnection o : observers) {
            o.send(STOC_GAME_MSG, data);
        }
    }

    void broadcastToEmpty(int proto, byte[] data) {
        for (int i = 0; i < seatCount(); i++) {
            if (players[i] != null) {
                players[i].send(proto, data);
            }
        }
        for (ServerConnection o : observers) {
            o.send(proto, data);
        }
    }

    protected void sendToAllPresent(int proto, byte[] payload) {
        // 按连接身份去重后逐个投递：solo 下两席共用同一连接，或连接同时出现在
        // 席位/观战集合时，同一条广播只送达一次，避免客户端收到重复包
        Set<ServerConnection> targets = new LinkedHashSet<>();
        for (int i = 0; i < seatCount(); i++) {
            if (players[i] != null) {
                targets.add(players[i]);
            }
        }
        targets.addAll(observers);
        for (ServerConnection p : targets) {
            p.send(proto, payload);
        }
    }

    protected void broadcastPlayersAndObservers(int proto, byte[] payload) {
        sendToAllPresent(proto, payload);
    }

    /**
     * 组装 STOC_CHAT 载荷：[u16 LE chat_player_type][UTF-16LE 文本码元 + 结尾 NUL]
     * （对齐 netserver.cpp CreateChatPacket 与 gframe 客户端 STOC_CHAT 解析）。
     */
    static byte[] chatPayload(int playerType, byte[] utf16WithNul) {
        byte[] payload = new byte[2 + utf16WithNul.length];
        payload[0] = (byte) (playerType & 0xFF);
        payload[1] = (byte) ((playerType >> 8) & 0xFF);
        System.arraycopy(utf16WithNul, 0, payload, 2, utf16WithNul.length);
        return payload;
    }

    /** 文本版 {@link #chatPayload(int, byte[])}：自动转 UTF-16LE 并补结尾 NUL，长文本按 LEN_CHAT_MSG 截断。 */
    static byte[] chatPayload(int playerType, String text) {
        String s = text == null ? "" : text;
        // 载荷上限：LEN_CHAT_MSG 个 u16（含结尾 NUL），逐字编码后补两字节 NUL
        int maxUnits = 256 - 1;
        if (s.length() > maxUnits) {
            s = s.substring(0, maxUnits);
        }
        byte[] payload = new byte[2 + (s.length() + 1) * 2];
        payload[0] = (byte) (playerType & 0xFF);
        payload[1] = (byte) ((playerType >> 8) & 0xFF);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            payload[2 + i * 2] = (byte) (c & 0xFF);
            payload[3 + i * 2] = (byte) ((c >> 8) & 0xFF);
        }
        // 末尾两字节保持 0：新 byte[] 默认即 NUL 终止符
        return payload;
    }

    /** 显示名：连接未携昵称时兜底，避免系统消息里出现空白主语。 */
    static String displayName(ServerConnection dp) {
        if (dp == null || dp.name == null || dp.name.isEmpty()) {
            return "Player";
        }
        return dp.name;
    }

    /**
     * 广播一条服务端系统消息（chat_player_type=8）给在场决斗位与观战：
     * 客户端在等待界面与对局中均以「[System]: 内容」弹幕展示。
     */
    void broadcastSystemChat(String text) {
        broadcastChat(chatPayload(CHAT_PLAYER_TYPE_SYSTEM, text));
    }

    /**
     * 广播一条服务端错误提示（chat_player_type=9）给在场决斗位与观战：
     * 客户端按脚本错误口径显示为红色，不归一为隐藏观战名。
     */
    void broadcastErrorChat(String text) {
        broadcastChat(chatPayload(CHAT_PLAYER_TYPE_SCRIPT_ERROR, text));
    }

    /** 观战发言的 chat_player_type 起始编号与可用槽数（gframe/官方服务端约定 11..19）：
     *  客户端对 11-19 不给昵称前缀、按编号取观战弹幕色，且不受「屏蔽观战」开关管辖——
     *  这正是观战者发言在聊天里的专属编号。 */
    static final int CHAT_PLAYER_TYPE_OBSERVER_BASE = 11;
    static final int CHAT_PLAYER_TYPE_OBSERVER_SLOTS = 9;

    /**
     * 一条聊天消息应以哪个 chat_player_type 中继：决斗位/系统消息原样（0..3 / 8），
     * 观战席位按 {@link #observers} 入场序映射到 11..19（超过 9 人循环复用）。
     * <p>为什么不直接发观战座的 {@code dp.type=7}：客户端对齐 duelclient.cpp 会把 4-7 归一为 10
     * 显示成「[********]」并受「屏蔽观战」开关屏蔽——观战者自己发的消息看上去就是「发了但看不到」；
     * 11..19 是 gframe 客户端专为观战发言保留的编号（无前缀、专属配色），官方服务端同口径。
     */
    int chatPlayerType(ServerConnection dp) {
        if (dp == null) {
            return NETPLAYER_TYPE_OBSERVER;
        }
        if (dp.type != NETPLAYER_TYPE_OBSERVER) {
            return dp.type;
        }
        int index = 0;
        for (ServerConnection o : observers) {
            if (o == dp) {
                break;
            }
            index++;
        }
        return CHAT_PLAYER_TYPE_OBSERVER_BASE + (index % CHAT_PLAYER_TYPE_OBSERVER_SLOTS);
    }

    /**
     * 聊天/系统消息广播口：人机房间（peerNeedsReplayResync）只发给房主（玩家本人）与观战，
     * AI 席位一律不收——AI 收到聊天会按自己的对话脚本回话，TAG 下三个 AI 互相回话会把
     * 不属于它回合的动作台词刷满聊天框（用户反馈）；单人机房间同步生效，人机只播报自己的操作。
     */
    void broadcastChat(byte[] payload) {
        if (!peerNeedsReplayResync) {
            sendToAllPresent(STOC_CHAT, payload);
            return;
        }
        ServerConnection host = hostPlayer;
        // 同一条聊天广播对同一连接只投递一次（防止 host 同时出现在席位/观战集合时重复送达）
        Set<ServerConnection> targets = new LinkedHashSet<>();
        if (host != null) {
            targets.add(host);
        }
        targets.addAll(observers);
        for (ServerConnection o : targets) {
            o.send(STOC_CHAT, payload);
        }
    }

    static byte[] playerEnterPayload(String name, int pos) {
        ByteBuffer b = ByteBuffer.allocate(41).order(ByteOrder.LITTLE_ENDIAN);
        BufferIO.writeUTF16(b, name == null ? "" : name, 20);
        b.put((byte) pos);
        return b.array();
    }

    static byte[] watchChangePayload(int count) {
        ByteBuffer b = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) count);
        return b.array();
    }

    static byte[] remaining(ByteBuffer body) {
        byte[] out = new byte[body.remaining()];
        body.get(out);
        return out;
    }

    /** 是否处于决斗中（players/pplayer 已就位、引擎在跑）。 */
    boolean isDueling() {
        return duelStage == DUEL_STAGE_DUELING || duelStage == DUEL_STAGE_SIDING;
    }

    // ==================================================================
    // HostInfo（20 字节，对齐 network.h HostInfo）
    // ==================================================================

    static final class HostInfo {
        int lflist;
        int rule;
        int mode;
        int duelRule;
        int noCheckDeck;
        int noShuffleDeck;
        int startLp;
        int startHand;
        int drawCount;
        int timeLimit;
        /** HostInfo pad[0]：本工程私有扩展魔术字节（见 {@code YGOProtocol.HOST_EXT_MAGIC}），
         *  服务端建房时强制置位，用于向连入方声明“本房间服务端为本工程内置服务端”。 */
        int extMagic;
        /** HostInfo pad[1]：服务端能力位掩码（见 {@code YGOProtocol.HOST_CAP_*}）。 */
        int extCaps;
        /** HostInfo pad[2]：建主方标志位（见 {@code YGOProtocol.HOST_EXT_FLAG_*}）：
         *  bit0 = 纯单人「不自动显示对方卡片信息」（仅 SingleModeDialog 纯单人页可置位）。 */
        int extFlags;

        /** Solo mode is encoded in mode bit 4 (0x10); original mode values 0/1/2 use lower bits only. */
        boolean soloMode() { return (mode & 0x10) != 0; }
        /** Duel mode without the solo bit (0=Single, 1=Match, 2=Tag). */
        int duelMode() { return mode & 0x0F; }

        void read(ByteBuffer b) {
            lflist = b.getInt();
            rule = b.get() & 0xFF;
            mode = b.get() & 0xFF;
            duelRule = b.get() & 0xFF;
            noCheckDeck = b.get() & 0xFF;
            noShuffleDeck = b.get() & 0xFF;
            extMagic = b.get() & 0xFF;
            extCaps = b.get() & 0xFF;
            extFlags = b.get() & 0xFF;
            startLp = b.getInt();
            startHand = b.get() & 0xFF;
            drawCount = b.get() & 0xFF;
            timeLimit = b.getShort() & 0xFFFF;
        }

        byte[] toBytes() {
            ByteBuffer b = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(lflist);
            b.put((byte) rule);
            b.put((byte) mode);
            b.put((byte) duelRule);
            b.put((byte) noCheckDeck);
            b.put((byte) noShuffleDeck);
            b.put((byte) extMagic);
            b.put((byte) extCaps);
            b.put((byte) extFlags);
            b.putInt(startLp);
            b.put((byte) startHand);
            b.put((byte) drawCount);
            b.putShort((short) timeLimit);
            return b.array();
        }
    }
}
