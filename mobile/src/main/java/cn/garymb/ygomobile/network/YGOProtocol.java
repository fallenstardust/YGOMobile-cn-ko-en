package cn.garymb.ygomobile.network;

public interface YGOProtocol {
    int NETWORK_SERVER_ID = 0x7428;
    int NETWORK_CLIENT_ID = 0xdef6;

    int NETPLAYER_TYPE_PLAYER1 = 0;
    int NETPLAYER_TYPE_PLAYER2 = 1;
    int NETPLAYER_TYPE_OBSERVER = 7;

    /**
     * STOC_CHAT 载荷首字节 u16（chat_player_type）语义，对齐 gframe duelclient.cpp STOC_CHAT：
     * 0-3=决斗座位、4-6=备用位、7=观战（{@code NETPLAYER_TYPE_OBSERVER}）、8=服务端系统消息、
     * 9=脚本错误、10=隐藏名；除 8 与 11-19 外的非玩家类型在客户端一律归一为 10 显示。
     */
    int CHAT_PLAYER_TYPE_SYSTEM = 8;
    int CHAT_PLAYER_TYPE_SCRIPT_ERROR = 9;
    int CHAT_PLAYER_TYPE_HIDDEN_NAME = 10;

    int CTOS_RESPONSE = 0x1;
    int CTOS_UPDATE_DECK = 0x2;
    int CTOS_HAND_RESULT = 0x3;
    int CTOS_TP_RESULT = 0x4;
    int CTOS_PLAYER_INFO = 0x10;
    int CTOS_CREATE_GAME = 0x11;
    int CTOS_JOIN_GAME = 0x12;
    int CTOS_LEAVE_GAME = 0x13;
    int CTOS_SURRENDER = 0x14;
    int CTOS_TIME_CONFIRM = 0x15;
    int CTOS_CHAT = 0x16;
    int CTOS_EXTERNAL_ADDRESS = 0x17;
    int CTOS_HS_TODUELIST = 0x20;
    int CTOS_HS_TOOBSERVER = 0x21;
    int CTOS_HS_READY = 0x22;
    int CTOS_HS_NOTREADY = 0x23;
    int CTOS_HS_KICK = 0x24;
    int CTOS_HS_START = 0x25;
    /** 撤回上一步操作（本工程扩展包号，gframe 无对应）：局域网房间内由房主或刚应答的一方发起。 */
    int CTOS_UNDO = 0x26;
    /**
     * 索取询问重发（本工程扩展包号）：客户端已经答完上一步、但之后一段时间再没有任何消息进来
     * （既没有新询问也没有等待提示）时发此包，请服务端把引擎此刻挂在它席位上的那条询问
     * 原样重发一次。无载荷、不改引擎、不写录像，仅在服务端声明 {@code HOST_CAP_ASK_RESEND}
     * 时才会发出，因此不会误落在不了解该包号的第三方 gframe 服务器上。
     */
    int CTOS_ASK_RESEND = 0x27;
    /**
     * 断线重连（本工程扩展包号，第三方 gframe 服务器不认识此包会直接忽略）：对局进行中掉线的席位
     * 在宽限期内用同一房间密码重新连入时发本包，请服务端把该席位接回**原对局**而不是重新入大厅。
     * 载荷与 {@code CTOS_JoinGame} 同构以复用读写：{@code [version(u16)][pad(u16)][seat(u16)][pad(u16)][pass(u16[20])]}，
     * 其中原本恒为 0 的 gameid 位置改填请求恢复的席位号。
     */
    int CTOS_RESUME_GAME = 0x28;
    /**
     * 索取当前局面（gframe 已定义但双方从未实现过的保留包号，本工程启用）：观战席位在决斗中途
     * 入房时手上没有开局帧（{@code MSG_START} / {@code STOC_DECK_COUNT} 都不会再发一次），卡组与额外
     * 堆叠无从建立。本端入座为观战后即发本包，实现方服务端回一整批定向快照并以
     * {@link #STOC_FIELD_FINISH} 收尾；不了解该包号的第三方服务器直接丢弃，无副作用。
     */
    int CTOS_REQUEST_FIELD = 0x30;

    int STOC_GAME_MSG = 0x1;
    int STOC_ERROR_MSG = 0x2;
    int STOC_SELECT_HAND = 0x3;
    int STOC_SELECT_TP = 0x4;
    int STOC_HAND_RESULT = 0x5;
    int STOC_TP_RESULT = 0x6;
    int STOC_CHANGE_SIDE = 0x7;
    int STOC_WAITING_SIDE = 0x8;
    int STOC_DECK_COUNT = 0x9;
    int STOC_CREATE_GAME = 0x11;
    int STOC_JOIN_GAME = 0x12;
    int STOC_TYPE_CHANGE = 0x13;
    int STOC_LEAVE_GAME = 0x14;
    int STOC_DUEL_START = 0x15;
    int STOC_DUEL_END = 0x16;
    int STOC_REPLAY = 0x17;
    int STOC_TIME_LIMIT = 0x18;
    int STOC_CHAT = 0x19;
    int STOC_HS_PLAYER_ENTER = 0x20;
    int STOC_HS_PLAYER_CHANGE = 0x21;
    int STOC_HS_WATCH_CHANGE = 0x22;
    int STOC_TEAMMATE_SURRENDER = 0x23;
    /**
     * 局面快照批次结束（gframe 保留包号，本工程启用）：紧跟在定向补发的
     * {@code STOC_DECK_COUNT + MSG_RELOAD_FIELD + 各区刷新} 批次末尾下发给那一条连接，
     * 客户端据它判定“中途接入的观战已拿到完整局面”，切进决斗界面并回填回合态。
     * 载荷 {@code [turn(1B)][currentPlayer(1B)][phase(u16 LE)][viewSwap(1B)]}（reload 帧不携前三项，
     * 而开局帧的换边位 0x11 中途接入的观战也没收到，由第四项补上），
     * 旧实现或不带载荷时客户端按 -1 跳过回填。
     */
    int STOC_FIELD_FINISH = 0x30;
    /** 撤回结果（本工程扩展包号）：载荷 [result(1B)][turn(1B)][currentPlayer(1B)][phase(u16 LE)]，
     *  result 为 UNDO_ACK_* 之一；除拒绝外，每种结果之后紧跟一条 MSG_RELOAD_FIELD 全量重同步。 */
    int STOC_UNDO_ACK = 0x24;
    /** 可撤回状态（本工程扩展包号）：1 字节 [0|1]，按连接身份分别下发——1 = 本席位（或房主可
     *  代撤的范围内）存在可回退的动作锚点，客户端据此让撤回图标闪动发光提示「现在可以撤回」。 */
    int STOC_UNDO_STATE = 0x25;
    /**
     * 断线重连受理结果（本工程扩展包号）：服务端已把该席位接回进行中的对局，紧接着一批全量重同步
     *（与撤回同一条 reload/refresh 链）。载荷
     * {@code [seat(1B)][turn(1B)][currentPlayer(1B)][phase(u16 LE)]}：turn/currentPlayer/phase 为服务端
     * 侧真值（{@code MSG_RELOAD_FIELD} 不携回合数与阶段，客户端需在重同步落地时回填）。
     */
    int STOC_RESUME_ACK = 0x26;
    /**
     * 对局内席位链路状态（本工程扩展包号）：载荷 {@code [seat(1B)][state(1B)]}，state 取
     * {@code LINK_STATE_*}。服务端在某决斗位掉线/重连成功/宽限耗尽时发给在场其它端，
     * 客户端据此在对应头像上显示「重连中」（转圈 + 半透黑底）/ 恢复 / 已离开。
     */
    int STOC_PEER_LINK_STATE = 0x27;
    /**
     * 当前正在等待谁应答（本工程扩展包号）：载荷 {@code [seat(1B)]}，seat 为大厅座位号 0..3，
     * 255 = 服务端未记下具体席位（引擎主动要求重答等）。
     * <p>服务端在每次挂出询问后、与 MSG_WAITING 同批发给除应答席位以外的全部端（含观战）。
     * gframe 的 MSG_WAITING 本身不带载荷且系统串 1390~1392 不带占位符，无法从协议里
     * 知道“在等谁”；本包补齐那个信息，客户端据此把提示栏的「等待行动中...」补成
     * 「等待<该席位昵称>行动中...」（用户规格）。
     * <p>只发席位号不发名字：昵称由客户端按自己的 {@code seatNames} 与「隐藏玩家昵称」
     * 开关渲染，与血条/聊天栏同一口径，不会把未脱敏的名字泄到提示栏。
     */
    int STOC_WAITING_PLAYER = 0x28;

    int ERRMSG_JOINERROR = 0x1;
    int ERRMSG_DECKERROR = 0x2;
    int ERRMSG_SIDEERROR = 0x3;
    int ERRMSG_VERERROR = 0x4;

    int DECKERROR_LFLIST      = 0x1;
    int DECKERROR_OCGONLY     = 0x2;
    int DECKERROR_TCGONLY     = 0x3;
    int DECKERROR_UNKNOWNCARD = 0x4;
    int DECKERROR_CARDCOUNT   = 0x5;
    int DECKERROR_MAINCOUNT   = 0x6;
    int DECKERROR_EXTRACOUNT  = 0x7;
    int DECKERROR_SIDECOUNT   = 0x8;
    int DECKERROR_NOTAVAIL    = 0x9;

    int MODE_SINGLE = 0x0;
    int MODE_MATCH = 0x1;
    int MODE_TAG = 0x2;

    /** STOC_UNDO_ACK.result：撤回成功，随后是全场重载重同步（回合号/阶段随载荷回填）。 */
    int UNDO_ACK_OK = 0;
    /** STOC_UNDO_ACK.result：回退重建失败，已按撤回前的局面整体重建并重同步（界面不变、告知失败）。 */
    int UNDO_ACK_REBUILT = 1;
    /** STOC_UNDO_ACK.result：拒绝撤回（无记录/无权限/观战者），无后续重同步。 */
    int UNDO_ACK_DENIED = 2;

    /**
     * HostInfo pad[0] 的本工程私有扩展魔术字节（gframe 侧该 3 字节为未定义填充，
     * 第三方服务器不会写出此值）：只有等于该值时 pad[1] 才被当作服务器能力位。
     */
    int HOST_EXT_MAGIC = 0x55;
    /** HostInfo pad[1] 能力位：bit0 = 本机服务端实现了 CTOS_UNDO（撤回上一步操作）。 */
    int HOST_CAP_UNDO = 0x1;
    /** HostInfo pad[1] 能力位：bit1 = 本机服务端实现了 CTOS_ASK_RESEND（询问丢失自愈重挂）。 */
    int HOST_CAP_ASK_RESEND = 0x2;
    /**
     * HostInfo pad[1] 能力位：bit2 = 本机服务端实现了 CTOS_RESUME_GAME（对局中掉线的席位可在宽限期内
     * 接回原对局）。第三方 gframe 主机不置位，客户端对其不再反复重发恢复包。
     */
    int HOST_CAP_RESUME = 0x4;
    /**
     * HostInfo pad[1] 能力位：bit3 = 本机服务端在观战中途入座时已主动补发局面快照
     *（{@link #CTOS_REQUEST_FIELD} 的同一条批次）。客户端据此不再多发一次索取包，
     * 避免同一连接收到两批 reload/refresh 把场面重建两次。
     */
    int HOST_CAP_FIELD_SNAPSHOT = 0x8;

    /**
     * HostInfo pad[2] 标志位（建主方写入、服务端经 STOC_JOIN_GAME 原样回显；仅在 pad[0]=={@link #HOST_EXT_MAGIC}
     * 时有效）：bit0 = 纯单人「不自动显示对方卡片信息」——本局按当前回合方视角下发局面，
     * 对方手卡/里侧卡不携卡码，客户端同时关闭「两侧手卡恒公开」。
     */
    int HOST_EXT_FLAG_HIDE_OPPONENT_INFO = 0x1;

    /** {@code STOC_PEER_LINK_STATE.state}：该席位已掉线，正在等待重连（头像转圈 + 半透黑底）。 */
    int LINK_STATE_RECONNECTING = 0;
    /** {@code STOC_PEER_LINK_STATE.state}：该席位已重连成功，指示解除。 */
    int LINK_STATE_RESUMED = 1;
    /** {@code STOC_PEER_LINK_STATE.state}：宽限期耗尽仍未重连，该席位彻底离开（本局按现有规则结算）。 */
    int LINK_STATE_GONE = 2;

    int DUEL_STAGE_BEGIN = 0;
    int DUEL_STAGE_FINGER = 1;
    int DUEL_STAGE_FIRSTGO = 2;
    int DUEL_STAGE_DUELING = 3;
    int DUEL_STAGE_SIDING = 4;
    int DUEL_STAGE_END = 5;
}
