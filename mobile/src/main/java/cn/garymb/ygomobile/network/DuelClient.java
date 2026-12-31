package cn.garymb.ygomobile.network;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.utils.CrashHandler;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.PreReleaseCodes;

public class DuelClient implements YGOProtocol {
    private static final String TAG = "DuelClient";
    private static final int CONNECT_TIMEOUT = 5000;
    private static final int BUFFER_SIZE = 0x20000;

    public interface ClientListener {
        void onConnected();
        void onDisconnected();
        void onError(String message);
        void onPacketReceived(int proto, ByteBuffer data);
        // STOC_CHAT playerType 为发送方座位号：0/1 我方队（队首+tag）、2/3 对方队、8 系统、9 脚本错误、11-19 观战者
        void onChatMessage(int playerType, String message);
        void onPlayerEnter(String name, int pos);
        void onPlayerChange(int status);
        void onWatchChange(int watchCount);
        // STOC_DECK_COUNT 双方卡组/额外/副卡组数量（本地视角 0/1），供猜拳阶段场地堆叠展示
        void onDeckCount(int deck0, int extra0, int side0, int deck1, int extra1, int side1);
        void onDuelStart();
        void onDuelEnd();
        void onReplay(byte[] data);
        void onGameMsg(int msgType, ByteBuffer data);
        void onHandSelect();
        void onTPSelect();
        void onHandResult(int res1, int res2);
        void onChangeSide();
        void onWaitingSide();
        void onTimeLimit(int player, int leftTime);
        void onErrorMsg(int msg, int code);
        void onTypeChange(int type);
        // STOC_TEAMMATE_SURRENDER：tag 模式队友请求投降（对齐 duelclient.cpp STOC_TEAMMATE_SURRENDER / tag_duel.cpp Surrender）
        default void onTeammateSurrender() {}
        /**
         * STOC_UNDO_ACK（本工程扩展）：服务端对 CTOS_UNDO 的结果。
         * result 为 {@code YGOProtocol.UNDO_ACK_*}；turn/currentPlayer/phase 为回退后的回合数、
         * 当前回合玩家（协议侧 0/1）与阶段，随随后的 MSG_RELOAD_FIELD 一同生效；
         * chainEvents 为回退后重放前缀内的「有效效果发动」条数（旧服务端无此字段时 -1），
         *  客户端据此把发动账本超出该条数的后缀条目剪除（撤回连带回退已使用效果标记）；
         *  ackRound 为服务端撤回轮次号（每受理一轮 OK/REBUILT 自增，旧服务端无此字段时 -1）：
         *  超时自愈后迟到的旧轮 ACK 据此拒收，不再回填陈旧局面。
         */
        default void onUndoResult(int result, int turn, int currentPlayer, int phase,
                                   int chainEvents, int ackRound) {}
        /**
         * STOC_UNDO_STATE（本工程扩展）：服务端按本连接身份告知「现在是否还有可撤回的动作」。
         * 1 = 本席位（或房主可代撤范围内）存在动作锚点，客户端据此让撤回图标闪动发光；
         * 0 = 无可撤回动作（刚开局、或本段只有抽卡/连锁等被动应答），图标不亮。
         */
        default void onUndoState(int canUndo) {}
        /**
         * STOC_RESUME_ACK（本工程扩展）：本席位在掉线后被服务端接回原对局。seat 为服务端确认的席位号，
         * turn/currentPlayer/phase 为服务端侧真值（随后一批 MSG_RELOAD_FIELD 不携这三项，由上层回填）。
         */
        default void onResumeAck(int seat, int turn, int currentPlayer, int phase) {}
        /**
         * STOC_PEER_LINK_STATE（本工程扩展）：某席位在对局中的链路状态，state 取
         * {@code YGOProtocol.LINK_STATE_*}（0=掉线重连中、1=已重连、2=宽限耗尽已离开）。
         */
        default void onPeerLinkState(int seat, int state) {}
        /**
         * STOC_WAITING_PLAYER（本工程扩展）：服务端此刻正等该席位应答，其余端处于
         * 「等待行动中」状态。seat 为大厅座位号 0..3，255 = 服务端未记下具体席位。
         */
        default void onWaitingPlayer(int seat) {}
        /**
         * STOC_FIELD_FINISH：服务端给本连接的定向局面快照批次已发完（紧接
         * {@code STOC_DECK_COUNT + MSG_RELOAD_FIELD + 各区刷新} 之后）。中途才接入的观战手上没有
         * 开局帧，据本包判定“局面已齐”，切进决斗界面并回填回合态。
         * turn/currentPlayer（协议侧 0/1）/phase 为服务端真值，viewSwap 为本局是否换过边
         *（相当于开局帧 playertype 高位的 0x11，观战据此把两侧定到与局内真值一致的边上）；
         * 旧实现不带载荷时四项均为 -1。
         */
        default void onFieldFinish(int turn, int currentPlayer, int phase, int viewSwap) {}
        void onJoinGame(int lflist, int rule, int mode, int duelRule,
                        int noCheckDeck, int noShuffleDeck,
                        int startLp, int startHand, int drawCount, int timeLimit,
                        int extCaps, int extFlags);
    }

    private Socket socket;
    private InputStream input;
    private OutputStream output;
    /** 当前那条接收线程（每次 connect 换一条）：volatile 使旧线程退出时能看到新引用，
     *  据此不再代新链路收尾（见 {@link #readLoop} 的 finally） */
    private volatile Thread readThread;
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ClientListener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService sendExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DuelClient-Send");
        t.setDaemon(true);
        // 发送线程内的未捕获异常（如 ByteBuffer 越界）会直接弄死进程，挂上后先落盘 ygocore/log
        CrashHandler.getInstance().hookThread(t, "网络-发送线程");
        return t;
    });

    public int selfType = -1;

    /**
     * 本次断开是否由本机主动 {@link #disconnect()} 触发（对齐 C++ {@code close_reason}）：
     * 读线程因异常收尾或写失败时保持 false，上层据此区分「用户退出」与「链路中断需重连」。
     */
    private volatile boolean userClosed;

    /**
     * 最后一次 {@link #connect} 失败是否卡在地址解析（主机名写错/内网 DNS 不可达）：
     * 对齐 C++ {@code menu_handler.cpp BUTTON_JOIN_HOST} 先 {@code ResolveHostName} 失败弹 sys 1412、
     * 而 {@code StartClient} 失败才弹 sys 1400 的两步区分。
     */
    private volatile boolean lastResolveFailed;

    public void setListener(ClientListener listener) {
        this.listener = listener;
    }

    public boolean isConnected() {
        return connected.get();
    }

    /** 最后一次断开是否本机主动发起（false = 链路异常中断，可能需要重连） */
    public boolean wasUserClosed() {
        return userClosed;
    }

    /** 最后一次连接失败是否为地址解析失败（供上层在 sys 1412 与 1400 之间取舍） */
    public boolean wasLastConnectResolveFailure() {
        return lastResolveFailed;
    }

    public boolean connect(String host, int port) {
        userClosed = false;
        lastResolveFailed = false;
        if (connected.get()) {
            disconnect();
            userClosed = false;
        }
        // 主机地址缺失时不能交给 InetSocketAddress：构造即抛 IllegalArgumentException
        // （hostname can't be null），连接工作线程会当场崩溃。外部 intent/WebView 未带 host、
        // 服务器列表项地址为空都会走到这里，按“地址解析失败”收口（上层据此弹 sys 1412）
        if (host == null || host.trim().isEmpty()) {
            lastResolveFailed = true;
            Log.e(TAG, "Connect aborted: empty host");
            mainHandler.post(() -> {
                if (listener != null) listener.onError("无法解析主机地址: 主机地址为空");
            });
            return false;
        }
        final String targetHost = host.trim();
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(targetHost, port), CONNECT_TIMEOUT);
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            input = socket.getInputStream();
            output = socket.getOutputStream();
            connected.set(true);
            running.set(true);

            readThread = new Thread(this::readLoop, "DuelClient-Read");
            readThread.setDaemon(true);
            CrashHandler.getInstance().hookThread(readThread, "网络-接收线程");
            readThread.start();

            mainHandler.post(() -> {
                if (listener != null) listener.onConnected();
            });
            return true;
        } catch (IllegalArgumentException e) {
            // 端口越界（手填 70000 等）同样会让 InetSocketAddress 抛参：按解析失败收口，不让线程崩掉
            lastResolveFailed = true;
            Log.e(TAG, "Connect aborted: invalid host/port " + targetHost + ":" + port, e);
            mainHandler.post(() -> {
                if (listener != null) listener.onError("无法解析主机地址: " + e.getMessage());
            });
            return false;
        } catch (UnknownHostException e) {
            // 主机名解析不出地址：与 C++ ResolveHostName 失败同一处理（上层报 sys 1412）
            lastResolveFailed = true;
            Log.e(TAG, "Resolve/connect failed: " + host, e);
            mainHandler.post(() -> {
                if (listener != null) listener.onError("无法解析主机地址: " + e.getMessage());
            });
            return false;
        } catch (SocketTimeoutException e) {
            Log.e(TAG, "Connect timeout", e);
            mainHandler.post(() -> {
                if (listener != null) listener.onError("连接超时: " + e.getMessage());
            });
            return false;
        } catch (IOException e) {
            Log.e(TAG, "Connect failed", e);
            mainHandler.post(() -> {
                if (listener != null) listener.onError("连接失败: " + e.getMessage());
            });
            return false;
        }
    }

    public void disconnect() {
        userClosed = true;
        closeLink();
    }

    /**
     * 链路因异常中断（读线程报错/写失败）：与主动断开走同一套收尾，但不置 {@code userClosed}，
     * 使上层能把本次 {@code onDisconnected} 识别为「掉线」并进入重连而不是退界面。
     */
    private void closeLinkByError() {
        closeLink();
    }

    private void closeLink() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        connected.set(false);
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException e) {
            // ignore
        }
        socket = null;
        input = null;
        output = null;
        mainHandler.post(() -> {
            if (listener != null) listener.onDisconnected();
        });
    }

    private void readLoop() {
        byte[] headerBuf = new byte[2];
        try {
            while (running.get()) {
                int read = readFully(input, headerBuf, 0, 2);
                if (read < 2) break;

                int packetLen = (headerBuf[0] & 0xFF) | ((headerBuf[1] & 0xFF) << 8);
                if (packetLen <= 0 || packetLen > BUFFER_SIZE) {
                    Log.e(TAG, "Invalid packet length: " + packetLen);
                    break;
                }

                byte[] data = new byte[packetLen];
                read = readFully(input, data, 0, packetLen);
                if (read < packetLen) break;

                handlePacket(data);
            }
        } catch (SocketException e) {
            if (running.get()) {
                Log.w(TAG, "Connection aborted by remote: " + e.getMessage());
            }
        } catch (EOFException e) {
            if (running.get()) {
                Log.w(TAG, "Connection closed by remote (EOF)");
            }
        } catch (Exception e) {
            if (running.get()) {
                Log.e(TAG, "Read loop error", e);
            }
        } finally {
            // 只有「仍是当前那条读线程」时才由本线程收尾链路：重连每拍 connect() 都会换掉
            // readThread 并把 running 重新置真，旧线程因 socket 被关闭而退出时若照常 closeLink，
            // 会把刚建好的新链路一并掐掉（running 置假 + 多一次 onDisconnected），两条线程还会
            // 同读一条输入流把包体读错位（同一 ERRMSG_JOINERROR 被送达多次、拒绝弹窗按秒刷屏）。
            // 旧线程到此直接退出即可，新链路的生死由它自己的读线程负责。
            if (Thread.currentThread() == readThread && running.get()) {
                closeLinkByError();
            }
        }
    }

    private int readFully(InputStream is, byte[] buf, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int r = is.read(buf, off + total, len - total);
            if (r < 0) {
                if (total == 0) return -1;
                return total;
            }
            total += r;
        }
        return total;
    }

    private void handlePacket(byte[] data) {
        ByteBuffer buf = ByteBuffer.wrap(data);
        buf.order(ByteOrder.LITTLE_ENDIAN);
        int proto = buf.get() & 0xFF;

        if (Constants.DEBUG) {
            LogUtil.d(TAG, "◀ RECV [" + stocName(proto) + " 0x" + Integer.toHexString(proto) + "] len=" + data.length + " data=" + bytesToHex(data));
        }

        if (proto == STOC_GAME_MSG) {
            // 只在这里换：之后见到的都是本机认识的卡号
            byte[] message = Arrays.copyOfRange(data, 1, data.length);
            byte[] known = PreReleaseCodes.fromServer(message);
            if (known != message) {
                System.arraycopy(known, 0, data, 1, known.length);
            }
        }

        mainHandler.post(() -> {
            if (listener == null) return;
            switch (proto) {
                case STOC_GAME_MSG:
                    handleGameMsg(buf);
                    break;
                case STOC_ERROR_MSG:
                    handleErrorMsg(buf);
                    break;
                case STOC_SELECT_HAND:
                    listener.onHandSelect();
                    break;
                case STOC_SELECT_TP:
                    listener.onTPSelect();
                    break;
                case STOC_HAND_RESULT:
                    listener.onHandResult(buf.get() & 0xFF, buf.get() & 0xFF);
                    break;
                case STOC_TYPE_CHANGE:
                    handleTypeChange(buf);
                    break;
                case STOC_JOIN_GAME:
                    handleJoinGame(buf);
                    break;
                case STOC_DUEL_START:
                    listener.onDuelStart();
                    break;
                case STOC_DUEL_END:
                    listener.onDuelEnd();
                    break;
                case STOC_REPLAY: {
                    // 包体即完整的 .yrp 录像文件字节流（ExtendedReplayHeader + 数据）
                    if (buf.remaining() < 24) break;
                    byte[] replayData = new byte[buf.remaining()];
                    buf.get(replayData);
                    listener.onReplay(replayData);
                    break;
                }
                case STOC_CHANGE_SIDE:
                    listener.onChangeSide();
                    break;
                case STOC_WAITING_SIDE:
                    listener.onWaitingSide();
                    break;
                case STOC_TIME_LIMIT:
                    handleTimeLimit(buf);
                    break;
                case STOC_CHAT:
                    handleChat(buf);
                    break;
                case STOC_HS_PLAYER_ENTER:
                    handlePlayerEnter(buf);
                    break;
                case STOC_HS_PLAYER_CHANGE:
                    listener.onPlayerChange(buf.get() & 0xFF);
                    break;
                case STOC_HS_WATCH_CHANGE:
                    handleWatchChange(buf);
                    break;
                case STOC_DECK_COUNT:
                    handleDeckCount(buf);
                    break;
                case STOC_TEAMMATE_SURRENDER:
                    listener.onTeammateSurrender();
                    break;
                case STOC_UNDO_ACK:
                    handleUndoAck(buf);
                    break;
                case STOC_UNDO_STATE:
                    handleUndoState(buf);
                    break;
                case STOC_RESUME_ACK:
                    handleResumeAck(buf);
                    break;
                case STOC_PEER_LINK_STATE:
                    handlePeerLinkState(buf);
                    break;
                case STOC_WAITING_PLAYER:
                    handleWaitingPlayer(buf);
                    break;
                case STOC_TP_RESULT:
                case STOC_LEAVE_GAME:
                    break;
                case STOC_FIELD_FINISH:
                    handleFieldFinish(buf);
                    break;
                default:
                    listener.onPacketReceived(proto, buf);
                    break;
            }
        });
    }

    private void handleGameMsg(ByteBuffer buf) {
        if (buf.remaining() < 1) return;
        int msgType = buf.get() & 0xFF;
        if (listener != null) {
            listener.onGameMsg(msgType, buf);
        }
    }

    private void handleErrorMsg(ByteBuffer buf) {
        if (buf.remaining() < 5) return;
        int msg = buf.get() & 0xFF;
        buf.position(buf.position() + 3);
        int code = buf.getInt();
        if (listener != null) {
            listener.onErrorMsg(msg, code);
        }
    }

    private void handleTypeChange(ByteBuffer buf) {
        if (buf.remaining() < 1) return;
        int typeVal = buf.get() & 0xFF;
        selfType = typeVal & 0xf;
        if (listener != null) {
            listener.onTypeChange(typeVal);
        }
    }

    private void handleJoinGame(ByteBuffer buf) {
        if (buf.remaining() < 20) return;
        int lflist = buf.getInt();
        int rule = buf.get() & 0xFF;
        int mode = buf.get() & 0xFF;
        int duelRule = buf.get() & 0xFF;
        int noCheckDeck = buf.get() & 0xFF;
        int noShuffleDeck = buf.get() & 0xFF;
        // HostInfo pad[0..1]（本工程私有扩展）：pad[0] 命中魔术字节时，pad[1] 为服务端能力位
        //（bit0 = 支持 CTOS_UNDO）；gframe 等第三方服务端此处为未定义填充，不命中则一律视为无扩展
        int extMagic = buf.get() & 0xFF;
        int extCaps = (buf.get() & 0xFF);
        int extFlags = buf.get() & 0xFF; // pad[2]（本工程私有标志位，见 YGOProtocol.HOST_EXT_FLAG_*）
        if (extMagic != HOST_EXT_MAGIC) {
            // gframe 等第三方服务端此处为未定义填充：不命中魔术字节则一律视为无扩展
            extCaps = 0;
            extFlags = 0;
        }
        int startLp = buf.getInt();
        int startHand = buf.get() & 0xFF;
        int drawCount = buf.get() & 0xFF;
        int timeLimit = buf.getShort() & 0xFFFF;
        if (listener != null) {
            listener.onJoinGame(lflist, rule, mode, duelRule,
                    noCheckDeck, noShuffleDeck,
                    startLp, startHand, drawCount, timeLimit, extCaps, extFlags);
        }
    }

    private void handleTimeLimit(ByteBuffer buf) {
        if (buf.remaining() < 4) return;
        int player = buf.get() & 0xFF;
        buf.position(buf.position() + 1);
        int leftTime = buf.getShort() & 0xFFFF;
        if (listener != null) {
            listener.onTimeLimit(player, leftTime);
        }
    }

    /** STOC_FIELD_FINISH 载荷：{@code [turn(1B)][currentPlayer(1B)][phase(u16 LE)][viewSwap(1B)]}，短载荷时缺位填 -1。 */
    private void handleFieldFinish(ByteBuffer buf) {
        int turn = -1;
        int currentPlayer = -1;
        int phase = -1;
        int viewSwap = -1;
        if (buf.remaining() >= 4) {
            turn = buf.get() & 0xFF;
            currentPlayer = buf.get() & 0xFF;
            phase = buf.getShort() & 0xFFFF;
        }
        if (buf.remaining() >= 1) {
            viewSwap = buf.get() & 0xFF;
        }
        if (listener != null) {
            listener.onFieldFinish(turn, currentPlayer, phase, viewSwap);
        }
    }

    /** STOC_UNDO_ACK 载荷：{@code [result(1B)][turn(1B)][currentPlayer(1B)][phase(u16 LE)][chainEvents(i32 LE)][ackRound(i32 LE)]}；
     *  末尾两个可选字段为本工程逐版新增：旧服务端 5/9 字节短载荷时解析为 -1（账本回退/轮次校验均跳过）。 */
    private void handleUndoAck(ByteBuffer buf) {
        if (buf.remaining() < 5) return;
        int result = buf.get() & 0xFF;
        int turn = buf.get() & 0xFF;
        int currentPlayer = buf.get() & 0xFF;
        int phase = buf.getShort() & 0xFFFF;
        int chainEvents = buf.remaining() >= 4 ? buf.getInt() : -1;
        int ackRound = buf.remaining() >= 4 ? buf.getInt() : -1;
        if (listener != null) {
            listener.onUndoResult(result, turn, currentPlayer, phase, chainEvents, ackRound);
        }
    }

    /** STOC_UNDO_STATE 载荷：[canUndo(1B)]，1 = 本席位当前有可撤回的动作锚点。 */
    private void handleUndoState(ByteBuffer buf) {
        int canUndo = buf.remaining() > 0 ? (buf.get() & 0xFF) : 0;
        if (listener != null) {
            listener.onUndoState(canUndo);
        }
    }

    /** STOC_RESUME_ACK 载荷：{@code [seat][turn][currentPlayer][phase(u16 LE)]}（本工程扩展）。 */
    private void handleResumeAck(ByteBuffer buf) {
        if (buf.remaining() < 5 || listener == null) return;
        int seat = buf.get() & 0xFF;
        int turn = buf.get() & 0xFF;
        int currentPlayer = buf.get() & 0xFF;
        int phase = buf.getShort() & 0xFFFF;
        listener.onResumeAck(seat, turn, currentPlayer, phase);
    }

    /** STOC_PEER_LINK_STATE 载荷：{@code [seat][state]}（本工程扩展）。 */
    private void handlePeerLinkState(ByteBuffer buf) {
        if (buf.remaining() < 2 || listener == null) return;
        listener.onPeerLinkState(buf.get() & 0xFF, buf.get() & 0xFF);
    }

    /** STOC_WAITING_PLAYER 载荷：{@code [seat]}（本工程扩展）；空载荷按未知席位上报。 */
    private void handleWaitingPlayer(ByteBuffer buf) {
        if (listener == null) return;
        int seat = buf.remaining() >= 1 ? (buf.get() & 0xFF) : 0xFF;
        listener.onWaitingPlayer(seat);
    }

    private void handleChat(ByteBuffer buf) {
        if (buf.remaining() < 2) return;
        int playerType = buf.getShort() & 0xFFFF;
        int remaining = buf.remaining();
        if (remaining < 2) return;
        int charCount = remaining / 2;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < charCount && buf.remaining() >= 2; i++) {
            char c = buf.getChar();
            if (c == 0) break;
            sb.append(c);
        }
        // 原样下发座位号（对齐 gframe duelclient.cpp STOC_CHAT：chat_player_type 即发送方座位），
        // 由 UI 层按 game.cpp AddChatMsg 的 player 规则区分我方/对方/系统/观战
        if (listener != null) {
            listener.onChatMessage(playerType, sb.toString());
        }
    }

    private void handlePlayerEnter(ByteBuffer buf) {
        if (buf.remaining() < 41) return;
        StringBuilder nameBuilder = new StringBuilder();
        for (int i = 0; i < 20 && buf.remaining() >= 2; i++) {
            char c = buf.getChar();
            if (c == 0) {
                buf.position(buf.position() + (19 - i) * 2);
                break;
            }
            nameBuilder.append(c);
        }
        int pos = buf.get() & 0xFF;
        if (listener != null) {
            listener.onPlayerEnter(nameBuilder.toString(), pos);
        }
    }

    private void handleWatchChange(ByteBuffer buf) {
        if (buf.remaining() < 2) return;
        int watchCount = buf.getShort() & 0xFFFF;
        if (listener != null) {
            listener.onWatchChange(watchCount);
        }
    }

    private void handleDeckCount(ByteBuffer buf) {
        if (buf.remaining() < 12) return;
        int deck0 = buf.getShort() & 0xFFFF;
        int extra0 = buf.getShort() & 0xFFFF;
        int side0 = buf.getShort() & 0xFFFF;
        int deck1 = buf.getShort() & 0xFFFF;
        int extra1 = buf.getShort() & 0xFFFF;
        int side1 = buf.getShort() & 0xFFFF;
        if (listener != null) {
            // 原实现把游标已越过的 buf 交给 onPacketReceived，6 个数量被丢弃；
            // 改为直接回调解析结果（对齐 duelclient.cpp STOC_DECK_COUNT L584-598）。
            listener.onDeckCount(deck0, extra0, side0, deck1, extra1, side1);
        }
    }

    // === Send methods ===

    public void sendExternalAddress(String address) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_EXTERNAL_ADDRESS);
        buf.position(buf.position() + 4);
        BufferIO.writeUTF16(buf, address, address.length());
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendPlayerInfo(String playerName) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_PLAYER_INFO);
        BufferIO.writeUTF16(buf, playerName, 20);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendCreateGame(int lflist, int rule, int mode, int duelRule,
                                boolean noCheckDeck, boolean noShuffleDeck,
                                int startLp, int startHand, int drawCount, int timeLimit,
                                boolean hideOpponentInfo,
                                String name, String pass) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_CREATE_GAME);
        buf.putInt(lflist);
        buf.put((byte) rule);
        buf.put((byte) mode);
        buf.put((byte) duelRule);
        buf.put((byte) (noCheckDeck ? 1 : 0));
        buf.put((byte) (noShuffleDeck ? 1 : 0));
        buf.put((byte) 0);
        buf.put((byte) 0);
        // pad[2]：本工程私有标志位（见 YGOProtocol.HOST_EXT_FLAG_*），服务端经 STOC_JOIN_GAME 原样回显
        buf.put((byte) (hideOpponentInfo ? HOST_EXT_FLAG_HIDE_OPPONENT_INFO : 0));
        buf.putInt(startLp);
        buf.put((byte) startHand);
        buf.put((byte) drawCount);
        buf.putShort((short) timeLimit);
        BufferIO.writeUTF16(buf, name, 20);
        BufferIO.writeUTF16(buf, pass, 20);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendJoinGame(int version, String pass) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_JOIN_GAME);
        buf.putShort((short) version);
        buf.putShort((short) 0);
        buf.putInt(0);
        BufferIO.writeUTF16(buf, pass, 20);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    /**
     * CTOS_RESUME_GAME（本工程扩展）：对局中掉线后带原席位号与房间密码请求接回原对局。
     * 载荷与 {@link #sendJoinGame} 同构，只把原本恒为 0 的 gameid 低 16 位填成请求席位号，
     * 服务端据此把新连接替下已断的那条。
     */
    public void sendResumeGame(int seat, String pass) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_RESUME_GAME);
        buf.putShort((short) Constants.PRO_VERSION);
        buf.putShort((short) 0);
        buf.putShort((short) seat);
        buf.putShort((short) 0);
        BufferIO.writeUTF16(buf, pass == null ? "" : pass, 20);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendHandResult(int result) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_HAND_RESULT);
        buf.put((byte) result);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendTPResult(boolean chooseFirst) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_TP_RESULT);
        buf.put((byte) (chooseFirst ? 1 : 0));
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendUpdateDeck(List<Integer> main, List<Integer> extra, List<Integer> side) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_UPDATE_DECK);
        buf.putInt(main.size() + extra.size());
        buf.putInt(side.size());
        for (int code : main) buf.putInt(code);
        for (int code : extra) buf.putInt(code);
        for (int code : side) buf.putInt(code);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendResponse(byte[] responseData) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_RESPONSE);
        buf.put(responseData);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendSurrender() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_SURRENDER);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    /**
     * CTOS_UNDO：请求服务端回退最近一次玩家操作（局域网房主房间与人机房间可用）。
     * 无载荷；结果以 STOC_UNDO_ACK + MSG_RELOAD_FIELD 全量重同步返回。
     */
    public void sendUndo() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_UNDO);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    /**
     * CTOS_REQUEST_FIELD（gframe 保留包号，本工程启用）：观战席位在决斗中途入房时请服务端把
     * 当前局面定向补发一份（张数 + reload + 各区遮蔽刷新，以 STOC_FIELD_FINISH 收尾）。
     * 无载荷；不实现该包的服务端（如第三方 gframe 主机）会直接丢弃，无副作用。
     */
    public void sendRequestField() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_REQUEST_FIELD);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    /**
     * CTOS_ASK_RESEND：请服务端重发它此刻挂在本席位上的那条询问（询问丢失自愈）。
     * 无载荷；只在服务端声明 {@code HOST_CAP_ASK_RESEND} 且本机确实「答完之后什么也没收到」时
     * 由 {@code GameEngine} 的看门狗发出，服务端只会原样重发当前询问，不改引擎、不写录像。
     */
    public void sendAskResend() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_ASK_RESEND);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendLeaveGame() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_LEAVE_GAME);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendChat(String message) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_CHAT);
        byte[] bytes = message.getBytes(StandardCharsets.UTF_16LE);
        int charCount = Math.min(message.length(), 255);
        for (int i = 0; i < charCount; i++) {
            buf.putChar(message.charAt(i));
        }
        buf.putChar('\0');
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendReady() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_HS_READY);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendNotReady() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_HS_NOTREADY);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendToDuelist() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_HS_TODUELIST);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendToObserver() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_HS_TOOBSERVER);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendKick(int pos) {
        ByteBuffer buf = BufferIO.createPacket(CTOS_HS_KICK);
        buf.put((byte) pos);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendStart() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_HS_START);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    public void sendTimeConfirm() {
        ByteBuffer buf = BufferIO.createPacket(CTOS_TIME_CONFIRM);
        sendRaw(BufferIO.finalizePacket(buf));
    }

    private void sendRaw(byte[] data) {
        if (!connected.get() || output == null) return;

        if (Constants.DEBUG) {
            int proto = (data.length > 0) ? (data[0] & 0xFF) : -1;
            LogUtil.d(TAG, "▶ SEND [" + ctosName(proto) + " 0x" + Integer.toHexString(proto >= 0 ? proto : 0) + "] len=" + data.length + " data=" + bytesToHex(data));
        }

        sendExecutor.execute(() -> {
            try {
                synchronized (this) {
                    output.write(data);
                    output.flush();
                }
            } catch (IOException e) {
                Log.e(TAG, "Send failed", e);
                closeLinkByError();
            }
        });
    }

    private static String bytesToHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(bytes.length, 128);
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format("%02X", bytes[i] & 0xFF));
        }
        if (bytes.length > 128) sb.append("...");
        return sb.toString();
    }

    private static String stocName(int proto) {
        switch (proto) {
            case STOC_GAME_MSG: return "STOC_GAME_MSG";
            case STOC_ERROR_MSG: return "STOC_ERROR_MSG";
            case STOC_SELECT_HAND: return "STOC_SELECT_HAND";
            case STOC_SELECT_TP: return "STOC_SELECT_TP";
            case STOC_HAND_RESULT: return "STOC_HAND_RESULT";
            case STOC_CHANGE_SIDE: return "STOC_CHANGE_SIDE";
            case STOC_WAITING_SIDE: return "STOC_WAITING_SIDE";
            case STOC_CREATE_GAME: return "STOC_CREATE_GAME";
            case STOC_JOIN_GAME: return "STOC_JOIN_GAME";
            case STOC_TYPE_CHANGE: return "STOC_TYPE_CHANGE";
            case STOC_DUEL_START: return "STOC_DUEL_START";
            case STOC_DUEL_END: return "STOC_DUEL_END";
            case STOC_REPLAY: return "STOC_REPLAY";
            case STOC_TIME_LIMIT: return "STOC_TIME_LIMIT";
            case STOC_CHAT: return "STOC_CHAT";
            case STOC_HS_PLAYER_ENTER: return "STOC_HS_PLAYER_ENTER";
            case STOC_HS_PLAYER_CHANGE: return "STOC_HS_PLAYER_CHANGE";
            case STOC_HS_WATCH_CHANGE: return "STOC_HS_WATCH_CHANGE";
            case STOC_TEAMMATE_SURRENDER: return "STOC_TEAMMATE_SURRENDER";
            case STOC_UNDO_ACK: return "STOC_UNDO_ACK";
            case STOC_UNDO_STATE: return "STOC_UNDO_STATE";
            case STOC_RESUME_ACK: return "STOC_RESUME_ACK";
            case STOC_PEER_LINK_STATE: return "STOC_PEER_LINK_STATE";
            case STOC_WAITING_PLAYER: return "STOC_WAITING_PLAYER";
            case STOC_FIELD_FINISH: return "STOC_FIELD_FINISH";
            default: return "UNKNOWN_STOC";
        }
    }

    private static String ctosName(int proto) {
        switch (proto) {
            case CTOS_RESPONSE: return "CTOS_RESPONSE";
            case CTOS_UPDATE_DECK: return "CTOS_UPDATE_DECK";
            case CTOS_HAND_RESULT: return "CTOS_HAND_RESULT";
            case CTOS_TP_RESULT: return "CTOS_TP_RESULT";
            case CTOS_PLAYER_INFO: return "CTOS_PLAYER_INFO";
            case CTOS_CREATE_GAME: return "CTOS_CREATE_GAME";
            case CTOS_JOIN_GAME: return "CTOS_JOIN_GAME";
            case CTOS_LEAVE_GAME: return "CTOS_LEAVE_GAME";
            case CTOS_SURRENDER: return "CTOS_SURRENDER";
            case CTOS_TIME_CONFIRM: return "CTOS_TIME_CONFIRM";
            case CTOS_CHAT: return "CTOS_CHAT";
            case CTOS_EXTERNAL_ADDRESS: return "CTOS_EXTERNAL_ADDRESS";
            case CTOS_HS_TODUELIST: return "CTOS_HS_TODUELIST";
            case CTOS_HS_TOOBSERVER: return "CTOS_HS_TOOBSERVER";
            case CTOS_HS_READY: return "CTOS_HS_READY";
            case CTOS_HS_NOTREADY: return "CTOS_HS_NOTREADY";
            case CTOS_HS_KICK: return "CTOS_HS_KICK";
            case CTOS_HS_START: return "CTOS_HS_START";
            case CTOS_UNDO: return "CTOS_UNDO";
            case CTOS_ASK_RESEND: return "CTOS_ASK_RESEND";
            case CTOS_REQUEST_FIELD: return "CTOS_REQUEST_FIELD";
            default: return "UNKNOWN_CTOS";
        }
    }

    // === LAN Discovery（实现已平移至 HostDiscovery，保留委托签名使调用点零改动） ===

    public static void discoverHosts(int port, int timeoutMs, HostDiscovery.HostDiscoveryListener listener) {
        HostDiscovery.discoverHosts(port, timeoutMs, listener);
    }
}
