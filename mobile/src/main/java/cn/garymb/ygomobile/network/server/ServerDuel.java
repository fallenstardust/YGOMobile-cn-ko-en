package cn.garymb.ygomobile.network.server;

import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.engine.NativeScriptBootstrap;
import cn.garymb.ygomobile.engine.OcgDuelEngine;
import cn.garymb.ygomobile.network.YGOProtocol;

/**
 * 决斗引擎生命周期，移植 {@code Classes/gframe/single_duel.cpp} 的开局/应答/计时/结束
 * （TPResult 起 → create_duel_v2/set_player_info/new_card/start_duel → Process 循环 →
 * GetResponse/TimeConfirm/TimerTick/Surrender/EndDuel/DuelEndProc）。
 *
 * <p>引擎消息解析（Analyze）与区域刷新（Refresh*）遮蔽逻辑委托给 {@link DuelAnalyzer}；房间共享状态
 * （players/pplayer/observers/hostInfo/decks/duelStage/match 系列/timeLimit）读写自 {@link GameRoom}。
 * 引擎非线程安全，本类所有方法均在 {@link LanGameServer} 的单线程房间执行器上串行调用；
 * {@link #startDuel} 内联运行 {@link #process} 直到引擎等待玩家应答。
 */
final class ServerDuel extends ServerDuelBase {

    ServerDuel(GameRoom room) {
        this.room = room;
        this.analyzer = new DuelAnalyzer(this);
    }

    // ==================================================================
    // 撤回操作（undo）：本工程扩展——局域网房间内回退「最近一个完整动作」
    // ==================================================================

    /** 已发出的撤回 ACK 轮次号（评审 Minor②）：每受理一轮撤回（进入回退流程，无论
     *  OK 还是 REBUILT 结局）自增一次，随 ACK 下发供客户端拒收超时自愈后迟到的旧轮
     *  ACK；DENIED 不消耗轮次（携带当前值，客户端不参与轮次判定）；方法均在单线程
     *  房间执行器上串行，无需同步；新一局重建 ServerDuel 时从 1 重新计数 */
    private int undoAckRound;

    /**
     * CTOS_UNDO：把局面回退到本席位最近一个动作宣言之前（引擎按开局 seed 重建 + 重放更早应答）；可连续多次，直到 {@link #undoSteps} 再无动作锚点（不越过本局首个动作，match 换边每局新栈天然隔离）。
     * <p>撤回单位是一个完整动作：栈中仅 IDLECMD/BATTLECMD 应答及回合玩家在 DP/SP 以 CHAIN/EFFECTYN 挂出的几步是「动作锚点」，锚点后的连锁/选格/表示形式/对方应答均属该动作处理过程，一次撤回连带丢弃多步。
     * <p>权限：最近锚点由请求者宣言才回退（谁操作谁撤回；对方连锁应答非锚点不关本方窗口，但对方一旦新宣言则本方窗口即关）；solo 任意锚点算本方；观战（type&gt;1）拒绝。
     * <p>同步：不重发 MSG_START（客户端会 field.clear 归零回合），改先 STOC_UNDO_ACK（带回合/玩家/阶段）再 MSG_RELOAD_FIELD 全量重载 + 各区域 refresh + 重挂待答询问；重同步不写录像。
     * <p>录像：清空已录应答/消息帧，由静默重放整段重录，产物与“那一步从未做过”逐帧等价。
     */
    void undoLastResponse(ServerConnection requester) {
        if (requester == null || requester.type >= room.seatCount() || pduel == 0L
                || room.duelStage != DUEL_STAGE_DUELING || undoSteps.isEmpty()) {
            Log.i(TAG, "undo 拒绝：duelStage=" + room.duelStage + " pduel=" + pduel
                    + " steps=" + undoSteps.size() + " requesterType="
                    + (requester == null ? -1 : requester.type));
            denyUndo(requester);
            return;
        }
        // 回退目标 = 栈中最近一个动作锚点，且必须由本席位宣言（该锚点及其之后的全部步骤一并丢弃）；
        // 最近锚点属对方（单纯对方操作）或栈中根本无锚点（只有抽卡/连锁应答等非宣言步骤）时拒绝。
        int target = lastIndexOfOwnAnchor(requester);
        if (target < 0) {
            Log.i(TAG, "undo 不受理：最近锚点非本方宣言或栈中无动作锚点（steps=" + undoSteps.size()
                    + ", requester=" + requester.type + "）");
            denyUndo(requester);
            return;
        }
        // 对方席位此刻正握着待应答询问（AI 算连锁 / 对方选卡）时原则上不受理撤回：回退点落在本方行动询问上、对方询问不在重挂范围会被凭空抹掉，
        // 其错拍应答使引擎喂入非法值引发 retry 风暴或直接走偏；solo 与本方自己被询问不受此限。
        // 例外（防御性放行）：待答席位正是本次回退锚点的应答方且该锚点是栈中最后一步时，重挂询问与其手上逐字节相同，放行不会错拍。
        UndoStep targetStep = undoSteps.get(target);
        boolean askIsRollbackTarget = target == undoSteps.size() - 1
                && room.lastResponse == targetStep.responder;
        // lastResponse 是引擎侧 player（TAG 即队伍）：待答席位经 duelPlayer 解析
        ServerConnection asking = room.lastResponse >= 0 && room.lastResponse <= 1
                ? room.duelPlayer(room.lastResponse) : null;
        if (asking != null && asking != requester && !askIsRollbackTarget
                && (asking.state == CTOS_RESPONSE || asking.state == CTOS_TIME_CONFIRM)) {
            Log.i(TAG, "undo 拒绝：对方席位 " + room.lastResponse + " 正在待应答，不得打断其询问");
            denyUndo(requester);
            return;
        }
        UndoStep step = targetStep;
        // 本轮撤回轮次号（受理即消耗）：OK/REBUILT 两分支同一轮同值，重挂不改变轮次
        final int ackRound = ++undoAckRound;
        // 计时快照：回退到 step 应答之前的值；重建失败时恢复回现值
        int tl0 = room.timeLimit[0];
        int tl1 = room.timeLimit[1];
        int te = room.timeElapsed;
        ArrayList<UndoStep> before = new ArrayList<>(undoSteps);
        undoSteps.subList(target, undoSteps.size()).clear();
        // 被撤掉那一段里的人机操作播报不得在撤回后补发
        for (int i = 0; i < room.seatCount(); i++) {
            room.clearPendingAiChat(room.players[i]);
        }
        int keep = undoSteps.size();
        replay.resetRecordStream();
        room.timeLimit[0] = step.timeLimit0;
        room.timeLimit[1] = step.timeLimit1;
        room.timeElapsed = step.timeElapsed;
        // 不接受 reload 重同步的席位（本机拉起的人机，TAG 下可多席）：整局重放与重同步批跳过只在本次撤回期间生效，
        // 窗口一结束立即清空，以免影响后续实况消息的正常下发
        analyzer.undoReplaySinks.clear();
        analyzer.undoReplaySinks.addAll(replayResyncPeers(requester));
        final List<ServerConnection> replaySinks = new ArrayList<>(analyzer.undoReplaySinks);
        try {
            for (ServerConnection sink : replaySinks) {
                Log.i(TAG, "undo 整局重放：席位 " + sink.type
                        + " 先收开局帧、再重放回退点前 " + keep + " 步应答的消息流");
            }
            if (rebuildAndReplay(keep)) {
                Log.i(TAG, "undo 成功：回退 " + (before.size() - keep) + " 步（重放到第 " + keep
                        + " 步为止），回合="
                        + analyzer.silentTurnCount + " player=" + analyzer.silentTurnPlayer
                        + " phase=" + Integer.toHexString(analyzer.silentPhase));
                sendUndoAckToAll(UNDO_ACK_OK, analyzer.silentTurnCount,
                        analyzer.silentTurnPlayer, analyzer.silentPhase,
                        analyzer.silentChainEvents, ackRound);
                analyzer.resyncAfterUndo(OcgDuelEngine.queryFieldInfo(pduel));
                scheduleUndoQuestionHang(replaySinks);
                sendUndoStateToAll();
                return;
            }
            // 回退重建失败（理论上不应发生）：把弹掉的步骤全部加回去，按撤回前的局面整体重建，局面不丢
            Log.e(TAG, "undo 回退重建失败，按撤回前局面重建");
            undoSteps.clear();
            undoSteps.addAll(before);
            replay.resetRecordStream();
            room.timeLimit[0] = tl0;
            room.timeLimit[1] = tl1;
            room.timeElapsed = te;
            if (rebuildAndReplay(undoSteps.size())) {
                sendUndoAckToAll(UNDO_ACK_REBUILT, analyzer.silentTurnCount,
                        analyzer.silentTurnPlayer, analyzer.silentPhase,
                        analyzer.silentChainEvents, ackRound);
                analyzer.resyncAfterUndo(OcgDuelEngine.queryFieldInfo(pduel));
                scheduleUndoQuestionHang(replaySinks);
                sendUndoStateToAll();
            } else {
                // 两次重建均失败：引擎句柄已不可用，只能告知客户端撤回无效
                Log.e(TAG, "undo 兜底重建也失败：引擎重建异常，本局不可继续");
                denyUndo(requester);
            }
        } finally {
            analyzer.undoReplaySinks.clear();
        }
    }

    /**
     * 本局需要靠「整局重放」回到回退点的席位：人机房（{@code GameRoomBase#peerNeedsReplayResync}）里
     * 除房主（本机客户端）与发起撤回者以外的全部决斗位；TAG 4 席位下即为其余 2~3 个人机席位。
     *
     * <p>为什么必需：WindBot 的引擎消息注册表里没有 {@code MSG_RELOAD_FIELD}(162)，它的 {@code OnPacket} 对未注册
     * 消息整条丢弃，所以撤回的全量重同步对它等于什么都没发生——它的本地场面仍停在被撤掉的那个动作之后；
     * 而重放后的每条询问都按回退后的 {@code (区, 序号)} 引用卡，它的 {@code Duel.GetCard} 取空后被直接解引用，
     * 整个收包链路又没有任何 try/catch，异常抛出 {@code runAndroid} 后它的循环就结束、socket 却不关——
     * 服务端此后每次挂询问都在等一个永远不会来的答复（界面一直「等待行动中...」，但投降仍能用）。
     *
     * <p>双人局域网对局不受影响：连入的真人客户端实现了 reload，照旧走全量重同步；观战连接不重放。
     *
     * @param requester 本次发起撤回的连接（即本机客户端自己的席位，绝不能被当成重放目标）
     * @return 需要整局重放的连接（可为空表 = 本局不需要为任何连接重放）
     */
    private List<ServerConnection> replayResyncPeers(ServerConnection requester) {
        List<ServerConnection> peers = new ArrayList<>();
        if (!room.peerNeedsReplayResync) {
            return peers;
        }
        for (int i = 0; i < room.seatCount(); i++) {
            ServerConnection conn = room.players[i];
            // 房主连接就是本机自己的客户端（实现了 reload，不得当成重放目标）；先攻选边会交换席位，
            // 故按连接身份而不是席位号判定（玩家也可能坐在 seats[1]）
            if (conn == null || conn == requester || conn == room.hostPlayer) {
                continue;
            }
            if (!peers.contains(conn)) {
                peers.add(conn);
            }
        }
        return peers;
    }

    /**
     * 按开局 seed 重建引擎，静默（只录不发）重放前 {@code keep} 条应答，回到“做过 keep 步”的局面。
     * 重放过程逐条重新写录像，与首跑序列一致（同 seed + 同应答的决定性引擎）。
     *
     * @return true = 重建并重放成功，且已回到“等待应答”状态
     *         （{@link DuelAnalyzer#silentTerminal} 已捕获待重发的询问消息）
     */
    protected boolean rebuildAndReplay(int keep) {
        if (undoSeed == null || undoStartFrame == null || replay == null) {
            return false;
        }
        OcgDuelEngine.endDuel(pduel);
        pduel = 0L;
        long fresh = OcgDuelEngine.createDuelV2(undoSeed);
        if (fresh == 0L) {
            return false;
        }
        pduel = fresh;
        GameRoom.HostInfo hi = room.hostInfo;
        analyzer.beginSilentReplay();
        boolean ok;
        try {
            OcgDuelEngine.setPlayerInfo(pduel, 0, hi.startLp, hi.startHand, hi.drawCount);
            OcgDuelEngine.setPlayerInfo(pduel, 1, hi.startLp, hi.startHand, hi.drawCount);
            // 卡组装载：录像 base 段（双方卡组名与卡码）已在首次开局写好，只喂引擎不再写
            baseRecordFrozen = true;
            try {
                if (room.tagMode) {
                    // 装载顺序与 {@link #startDuel} 严格一致（洗牌后的 room.decks 序未变）
                    loadOneZone(room.decks[0].main, 0, OcgDuelEngine.LOCATION_DECK);
                    loadOneZone(room.decks[0].extra, 0, OcgDuelEngine.LOCATION_EXTRA);
                    loadOneZoneTag(room.decks[1].main, 0, OcgDuelEngine.LOCATION_DECK);
                    loadOneZoneTag(room.decks[1].extra, 0, OcgDuelEngine.LOCATION_EXTRA);
                    loadOneZone(room.decks[3].main, 1, OcgDuelEngine.LOCATION_DECK);
                    loadOneZone(room.decks[3].extra, 1, OcgDuelEngine.LOCATION_EXTRA);
                    loadOneZoneTag(room.decks[2].main, 1, OcgDuelEngine.LOCATION_DECK);
                    loadOneZoneTag(room.decks[2].extra, 1, OcgDuelEngine.LOCATION_EXTRA);
                } else {
                    loadDeckToEngine(room.decks[0], 0);
                    loadDeckToEngine(room.decks[1], 1);
                }
            } finally {
                baseRecordFrozen = false;
            }
            // 消息流：开局的 MSG_START 帧与两次 extra 刷新在原录像中存在，清流后需按原序补回
            replay.writeMessage(undoStartFrame, undoStartFrame.length);
            sendReplayStartFrame();
            analyzer.refreshExtra(0);
            analyzer.refreshExtra(1);
            // TAG：重建后行动席位轮转与投降态必须回到开局初始值，再由重放的消息流（MSG_NEW_TURN）
            // 自然推到回退点，否则撤回后的 curPlayer/turnCount 会停在撤回前的值、后续追问挂错席位
            room.turnCount = 0;
            Arrays.fill(room.surrender, false);
            if (room.isMultiSeatTag()) {
                room.curPlayer[0] = room.players[0];
                room.curPlayer[1] = room.players[3];
            }
            OcgDuelEngine.startDuel(pduel, undoOpt);
            ok = processSilent();
            for (int i = 0; ok && i < keep; i++) {
                UndoStep s = undoSteps.get(i);
                replay.writeResponse(s.resb, s.len);
                OcgDuelEngine.setResponseB(pduel, s.resb);
                ok = processSilent();
            }
            // 回退点必须是“引擎在等应答”，否则无询问可重挂，客户端会挂在无操作局面
            ok = ok && analyzer.silentTerminal != null;
        } finally {
            analyzer.endSilentReplay();
        }
        return ok;
    }

    /**
     * 整局重放的复位帧：把开局那条 MSG_START 按重放席位当前视角单独发给它，让它像实况开局一样先清空并重建
     * 本地场面（走 WindBot 已实现的 {@code OnStart} 路径），随后的静默重放会把每一条消息原样送达，它的局面
     * 因此逐帧跟着回到回退点。不经 sendToPlayer（那会连带进录像与终端询问留存），也不写录像。
     */
    private void sendReplayStartFrame() {
        if (undoStartFrame == null || analyzer.undoReplaySinks.isEmpty()) {
            return;
        }
        for (ServerConnection sink : analyzer.undoReplaySinks) {
            if (sink == null) continue;
            byte[] frame = Arrays.copyOf(undoStartFrame, undoStartFrame.length);
            // 视角字节与实况开局一致：本队席位收 player=队伍号（TAG 下 A 队 0、B 队 1；非 TAG 即席位号）
            frame[1] = (byte) room.seatTeam(sink.type);
            sink.send(STOC_GAME_MSG, frame);
        }
    }

    /**
     * 静默版 {@link #process()}：取消息循环完全同构，但跑到终局（MSG_WIN，回退点不应在终局之后）
     * 则返回 false 交调用方判定重建失败。调用前必须已处于静默态。
     */
    protected boolean processSilent() {
        int engFlag = 0;
        int stop = 0;
        while (stop == 0) {
            if (engFlag == OcgDuelEngine.PROCESSOR_END) {
                break;
            }
            int result = OcgDuelEngine.process(pduel);
            int engLen = result & OcgDuelEngine.PROCESSOR_BUFFER_LEN;
            engFlag = result & OcgDuelEngine.PROCESSOR_FLAG;
            if (engLen > 0) {
                byte[] msg = OcgDuelEngine.getMessage(pduel);
                stop = analyzer.analyze(msg, msg.length);
            }
        }
        return stop != 2;
    }

    /** MSG_RETRY：本次应答未被引擎接受（重问），它不构成可撤回的一步，弹出快照。 */
    void discardPendingUndoStep() {
        // 静默重放（撤回重建）中的 RETRY 不得动快照栈：那一步早已定格，弹了会错位
        if (analyzer.silent) {
            return;
        }
        int n = undoSteps.size();
        if (n > 0) {
            UndoStep popped = undoSteps.remove(n - 1);
            // 重问的仍是同一个询问：它若是行动宣言（IDLE/BATTLE CMD），锚点属性须随被弹掉的
            // 那一步一并回填，否则玩家改口后的正确应答会被记成普通步骤而撤不回
            analyzer.pendingActionQuestion = popped.anchorType;
        }
    }

    protected void denyUndo(ServerConnection requester) {
        if (requester != null) {
            // DENIED 不消耗轮次：携带当前值，客户端 DENIED 分支不做轮次判定（拒绝无重同步回填，晚到无害）
            requester.send(STOC_UNDO_ACK, undoAckPayload(UNDO_ACK_DENIED, 0, 0, 0, 0, undoAckRound));
        }
    }

    /** 把撤回结果推给全体在场连接（solo 一条连接占两席位，按连接身份去重）。 */
    protected void sendUndoAckToAll(int result, int turn, int player, int phase, int chainEvents,
                                    int ackRound) {
        byte[] ack = undoAckPayload(result, turn, player, phase, chainEvents, ackRound);
        ServerConnection p0 = room.players[0];
        for (int i = 0; i < room.seatCount(); i++) {
            ServerConnection p = room.players[i];
            if (p != null && (i == 0 || p != p0)) {
                p.send(STOC_UNDO_ACK, ack);
            }
        }
        for (ServerConnection o : room.observers) {
            o.send(STOC_UNDO_ACK, ack);
        }
    }

    /** STOC_UNDO_ACK 载荷：{@code [result(1B)][turn(1B)][currentPlayer(1B)][phase(u16 LE)][chainEvents(i32 LE)][ackRound(i32 LE)]}。
     *  chainEvents = 回退后重放前缀内的「有效效果发动」条数（与客户端 EffectActivationLedger
     *  登记同口径），客户端把账本超出该条数的后缀条目剪除（撤回连带回退已使用效果标记）；
     *  ackRound = 撤回轮次号（评审 Minor②），客户端据此拒收超时自愈后迟到的旧轮 OK/REBUILT，
     *  不再把陈旧回合/条数回填进已推进的新局面；旧客户端截断消费同无害。 */
    protected static byte[] undoAckPayload(int result, int turn, int player, int phase,
                                           int chainEvents, int ackRound) {
        ByteBuffer b = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) result);
        b.put((byte) turn);
        b.put((byte) player);
        b.putShort((short) phase);
        b.putInt(chainEvents);
        b.putInt(ackRound);
        return b.array();
    }

    /**
     * 延后把回退点的待应答询问挂回席位（重载与刷新已在 {@link DuelAnalyzer#resyncAfterUndo}
     * 里发完，两席位状态也已复位）。不立刻重挂的理由：
     * <ul>
     *   <li>被丢弃那一段里可能已有应答在路上——人机局的 AI 作为独立进程，它针对旧连锁询问算完的
     *       答复不受本机应答屏障约束，晚到一步就会被当成对新询问的应答喂进引擎；</li>
     *   <li>客户端刚收到全量重载，旧弹窗的关闭与自动应答的取消都在主线程队列上排队，先挂询问
     *       会让这些残留在新询问到达前后抢发出去。</li>
     * </ul>
     * 留白期间两席位都是 STATE_NONE，任何应答都被状态门丢弃；留白结束后才挂出询问，
     * 此时界面上只可能存在本次新局面派下来的弹窗与命令列表，应答链路重新干净。
     * 重挂任务回投到单线程房间执行器上，与应答/撤回串行；代次比较使连续撤回时旧任务作废。
     */
    protected void scheduleUndoQuestionHang(final List<ServerConnection> replaySinks) {
        if (analyzer.undoAskResponder < 0) {
            return;
        }
        final int gen = ++undoHangGen;
        ScheduledExecutorService exec = undoHangTimer;
        if (exec == null || exec.isShutdown()) {
            exec = Executors.newSingleThreadScheduledExecutor();
            undoHangTimer = exec;
        }
        hangUndoQuestionWhenDrained(exec, gen, replaySinks,
                SystemClock.uptimeMillis() + REPLAY_DEBT_DRAIN_TIMEOUT_MS, UNDO_HANG_DELAY_MS);
        // 重挂之后开一路保活：延后重挂跑在另一个线程上（回投房间执行器），它可能因执行器已关、
        // 代次作废、或客户端把询问包吞在动画闸门里而落空；落空就是永久卡死（界面无询问、点卡弹不
        // 出发动/召唤/盖放菜单，但墓地/除外区这类本地列表照旧可看）
        startUndoQuestionKeepAlive(exec, gen);
    }

    /**
     * 把回退点的询问挂回席位，先等整局重放的旧答复欠账排空：人机消化整段重放需要时间，它对这些旧询问的
     * 答复可能恰好在用户重新操作、引擎转回来问它之后才到，届时会被当成对新询问的应答喂进引擎
     * （{@code GameRoom#handlePacket} 的欠账闸门负责吞掉，先等干净就免了那一轮重挂）。
     * TAG 下重放席位可能不止一个，须等全部席位的欠账都排空。
     * 超过时限不再等（欠账保留、闸门继续吞），宁慢不卡。
     */
    private void hangUndoQuestionWhenDrained(final ScheduledExecutorService exec, final int gen,
                                            final List<ServerConnection> replaySinks,
                                            final long drainDeadline, final long delayMs) {
        exec.schedule(() -> room.server.post(() -> {
            if (gen != undoHangGen || pduel == 0L || room.duelStage != DUEL_STAGE_DUELING) {
                return;
            }
            int debt = replayDebtOf(replaySinks);
            if (debt > 0) {
                if (SystemClock.uptimeMillis() < drainDeadline) {
                    hangUndoQuestionWhenDrained(exec, gen, replaySinks, drainDeadline, REPLAY_DEBT_POLL_MS);
                    return;
                }
                Log.w(TAG, "undo 重挂不再等人机重放欠账（剩 " + debt + " 笔），照常挂出");
            }
            analyzer.hangUndoTerminalQuestion();
        }), delayMs, TimeUnit.MILLISECONDS);
    }

    /** 重放席位集合尚未消化的旧询问总数（非重放席位的欠账不计）。 */
    private static int replayDebtOf(List<ServerConnection> replaySinks) {
        int debt = 0;
        for (ServerConnection sink : replaySinks) {
            if (sink != null) {
                debt += sink.replayAnswerDebt;
            }
        }
        return debt;
    }

    /**
     * 撤回重挂询问的保活：每秒复查一次，仅对「撤回重挂出去且仍无人应答」那一条询问生效，
     * 超过 {@link #QUESTION_KEEPALIVE_GRACE_MS} 即原样重发（最多
     * {@link #QUESTION_KEEPALIVE_MAX_REDELIVERIES} 次）。留白期（{@code undoAskResponder} 仍待重挂）
     * 跳过，以免把属于被撤销那一段的旧询问抢先挂回。
     */
    protected void startUndoQuestionKeepAlive(ScheduledExecutorService exec, final int gen) {
        if (questionKeepAliveTask != null) {
            questionKeepAliveTask.cancel(false);
        }
        questionKeepAliveTask = exec.scheduleWithFixedDelay(() -> room.server.post(() -> {
            if (gen != undoHangGen || pduel == 0L || room.duelStage != DUEL_STAGE_DUELING) {
                return;
            }
            if (analyzer.undoAskResponder >= 0) {
                return;
            }
            analyzer.beatPendingQuestion(System.currentTimeMillis(),
                    QUESTION_KEEPALIVE_GRACE_MS, QUESTION_KEEPALIVE_MAX_REDELIVERIES);
        }), UNDO_HANG_DELAY_MS + QUESTION_KEEPALIVE_TICK_MS,
                QUESTION_KEEPALIVE_TICK_MS, TimeUnit.MILLISECONDS);
    }

    /**
     * 待答席位的应答被状态门吞掉时由 {@link GameRoom#handlePacket} 回调（自愈入口）。
     *
     * <p>这是“撤回后再发动一次就推不下去”的真正形状：客户端认为自己已经把那个询问答了（弹窗已收、
     * 命令列表已清），而服务端引擎那一问并未答掉——于是界面不再挂任何询问，点卡弹不出发动/召唤/盖放，
     * 而墓地/除外/额外属于本地列表所以照旧能看，双方永久互等。把当前询问连等待态一并重挂即可恢复；
     * 本方法不改写引擎、不写录像，只重发一份询问字节。
     */
    void onResponseDropped(ServerConnection conn) {
        if (pduel == 0L || room.duelStage != DUEL_STAGE_DUELING
                || conn == null || conn.type < 0 || conn.type >= room.seatCount()) {
            return;
        }
        // 撤回的延后重挂仍在路上：此刻被吞的应答本就由那次重挂接管，不可拿撤回前的旧询问抢先挂回
        if (analyzer.undoAskResponder >= 0) {
            return;
        }
        // 只修“引擎此刻等的正是这个席位”：lastResponse 为队伍时先把席位归队再比对（TAG 下席位≠队伍）
        if (room.lastResponse != (room.soloMode ? room.lastResponse : room.seatTeam(conn.type))
                || conn != room.duelPlayer(room.lastResponse)) {
            return;
        }
        if (!analyzer.canRedeliverQuestion(QUESTION_KEEPALIVE_MAX_REDELIVERIES)) {
            return;
        }
        Log.w(TAG, "awaited seat " + conn.type
                + " response swallowed by state gate: re-hang its question");
        // 被吞掉的应答对应的操作播报同样作废（动作未生效），避免它在重挂后的下一次应答里被误放行
        room.clearPendingAiChat(conn);
        analyzer.rehangPendingQuestion("dropped response");
    }

    /**
     * CTOS_ASK_RESEND：客户端索取「引擎此刻挂在我这个席位上的那条询问」的重发
     * （本工程扩展，仅在服务端声明 {@code HOST_CAP_ASK_RESEND} 时客户端才会发）。
     *
     * <p>它补掉了保活心跳与状态门自愈都管不到的那一类：询问确实被服务端挂出、席位状态也正常，
     * 但那一条报文没能到达客户端（或到了客户端被吞），于是客户端界面手上没有询问、服务端引擎
     * 在等一个永远不会来的答复——双方永久互等，症状是点卡片弹不出发动/召唤/盖放菜单，而墓地、
     * 除外区、额外卡组这类本地列表照旧可看。心跳只管撤回重挂那一条询问（怕打扰长考的玩家），
     * 而客户端自己知道「我刚答完、之后一个字也没收到」，由它来触发这一步既精确又不会误伤正常节奏。
     *
     * <p>与应答、撤回同在这条单线程房间执行器上串行，故不会与 {@code getResponse} 抢引擎；
     * 询问是否仍是「当前这一条」由 {@link DuelAnalyzer#hasLiveAsk()} 的代次配对把关，过期的旧询问
     * 绝不会被挂回。
     */
    void onAskResendRequest(ServerConnection conn) {
        if (pduel == 0L || room.duelStage != DUEL_STAGE_DUELING) {
            return;
        }
        if (conn == null || conn.type < 0 || conn.type >= room.seatCount()) {
            return;
        }
        // solo 一条连接占两席位，引擎等待方按 room.lastResponse 计（与 getResponse 同一套换算）；
        // 真 TAG 先把请求席位归队，并只接受该队当前行动席位的求援
        int responder = room.soloMode ? room.lastResponse : room.seatTeam(conn.type);
        if (responder != room.lastResponse || conn != room.duelPlayer(responder)) {
            // 非当前应答席位（正停在「等待…」的一方）求援：对方询问可能丢失在人机收包异常/闸门里。
            // 仅在引擎确实仍挂着一条未答询问时，把该询问原样补发给原应答席位（rehangPendingQuestion
            // 在待应答态只重发询问本身给 dp，不重发 MSG_WAITING、不推进代次），同样共用重发上限。
            ServerConnection asked = room.duelPlayer(room.lastResponse);
            if (analyzer.silent || room.soloMode || asked == null || conn == asked
                    || analyzer.undoAskResponder >= 0
                    || (asked.state != CTOS_RESPONSE && asked.state != CTOS_TIME_CONFIRM)
                    || !analyzer.canRedeliverQuestion(ASK_RESEND_MAX_REDELIVERIES)) {
                Log.i(TAG, "ask-resend from seat " + conn.type
                        + " ignored: engine is waiting on " + room.lastResponse);
                return;
            }
            boolean seated = false;
            for (ServerConnection other : room.otherSeats(asked)) {
                if (other == conn) {
                    seated = true;
                    break;
                }
            }
            if (!seated) {
                return;
            }
            analyzer.rehangPendingQuestion("peer ask-resend");
            return;
        }
        if (analyzer.undoAskResponder >= 0) {
            // 撤回的延后重挂已在路上，那次重挂本就负责把询问挂出来
            return;
        }
        if (!analyzer.canRedeliverQuestion(ASK_RESEND_MAX_REDELIVERIES)) {
            Log.w(TAG, "ask-resend denied: no live question cached for seat " + responder
                    + " (or redelivery limit reached)");
            return;
        }
        analyzer.rehangPendingQuestion("client ask-resend");
    }

    // ==================================================================
    // 断线重连（本工程扩展：STOC_RESUME_ACK / 重同步）
    // ==================================================================

    /**
     * STOC_RESUME_ACK 载荷 {@code [seat(1B)][turn(1B)][currentPlayer(1B)][phase(u16 LE)]}。
     * <p>回合数/当前回合玩家/阶段取分析器从实况消息持续跟踪的真值：{@code MSG_RELOAD_FIELD} 本身
     * 不携这三项（客户端 reload 会 clear 场地），不回填则重连后回合数显示归零、阶段停在旧值，
     * 与撤回靠 STOC_UNDO_ACK 补齐同理。
     */
    byte[] resumeAckPayload(int seat) {
        int ph = analyzer.livePhase & 0xFFFF;
        return new byte[]{(byte) seat, (byte) analyzer.liveTurnCount,
                (byte) Math.max(analyzer.liveTurnPlayer, 0),
                (byte) (ph & 0xFF), (byte) ((ph >> 8) & 0xFF)};
    }

    /**
     * 重连席位接回对局后的场面重同步：复用撤回那一条全量重同步链（reload + 六个区域 refresh
     * + 卡组翻转/封锁补齐 + 询问重挂）。不回退发动账本（不走 STOC_UNDO_ACK）、不写录像
     *（{@code resyncAfterUndo} 全程 recordSuppressed）。
     *
     * <p><b>只发给重连席位</b>：其余端（含观战）的局面本来就没断，广播 reload 反而会把它们打回
     * 零——客户端的 reload 处理先 {@code field.clear()}（回合数/阶段/区域标注归零），而
     * {@code MSG_RELOAD_FIELD} 不携回合数，只有拿到 STOC_RESUME_ACK/STOC_UNDO_ACK 暂存值的那一端
     * 能回填（{@code ReloadFieldBuilder} 的 undoResync 分支），没拿到的一直要等下一个
     * MSG_NEW_TURN 才能恢复回合数。这里复用撤回为“已靠整局重放回到回退点的席位”准备的
     * {@code undoReplaySinks}+{@code undoResyncBurst} 跳过闸门，不另写一套单席位发送路径。
     */
    void resyncResumedPeer(ServerConnection resumed) {
        if (pduel == 0L) {
            return;
        }
        analyzer.undoReplaySinks.clear();
        for (int i = 0; i < room.seatCount(); i++) {
            ServerConnection c = room.players[i];
            // solo 下一个席位可能对应房主自己那条连接，按身份去重且绝不能跳过重连者本人
            if (c == null || c == resumed || analyzer.undoReplaySinks.contains(c)) {
                continue;
            }
            analyzer.undoReplaySinks.add(c);
        }
        for (ServerConnection o : room.observers) {
            if (o != resumed && !analyzer.undoReplaySinks.contains(o)) {
                analyzer.undoReplaySinks.add(o);
            }
        }
        final List<ServerConnection> skipped = new ArrayList<>(analyzer.undoReplaySinks);
        try {
            analyzer.resyncAfterUndo(OcgDuelEngine.queryFieldInfo(pduel));
            // 没有整局重放席位：仍按撤回同样延后一小段再挂询问，使重连方在路上的旧应答先落地被状态门吞掉
            scheduleUndoQuestionHang(skipped);
        } finally {
            analyzer.undoReplaySinks.clear();
        }
    }
}
