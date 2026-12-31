package cn.garymb.ygomobile.game.engine;

import android.os.Looper;
import android.util.Log;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import cn.garymb.ygomobile.utils.CrashHandler;
import ocgcore.enums.GameMessage;

/** 消息串行闸门（duelclient.cpp ClientAnalyze + WaitFrameSignal）：入队派发、动画/对话框持闸、回放快进排空与观战跳当前；自 GameEngine 拆出，共享状态仍留在引擎，构造注入引擎引用。 */
public class MsgDispatchGate {
    private static final String TAG = "GameEngine";

    /** 闸门兜底超时：万一特效队列因异常未排空，超时后强制重开，避免消息永久卡死 */
    private static final long ANIM_GATE_TIMEOUT_MS = 8000L;

    private final GameEngine engine;

    MsgDispatchGate(GameEngine engine) {
        this.engine = engine;
    }

    /** STOC_GAME_MSG 入队（duelclient.cpp ClientAnalyze 调用点），入队后由闸门串行派发 */
    void enqueueGameMsg(int msgType, ByteBuffer data) {
        data.order(ByteOrder.LITTLE_ENDIAN);
        // 对齐 gframe：C++ 在询问弹窗显示后阻塞整条消息线程（actionSignal.Wait），同一询问不可能被
        // 二次派发；本端消息异步到达，询问未应答期间服务端仍会原样重发同一询问（撤回重挂的保活
        // 心跳、应答被状态门吞掉的自愈重挂、客户端求援 CTOS_ASK_RESEND），照常入队就会为同一询问
        // 叠出多张选择弹窗（用户反馈：合计选择子集校验计算量过大引起 ANR，恢复时连续跳出多张
        // 「请选择(0/N)」）。判据取「本条到达之前该询问仍未应答」：此时界面手上的那张就是它，
        // 副本一律丢弃、玩家只答一次；答完之后服务端合法重问（MSG_RETRY 重挂与迟到的自愈重挂）
        // 不满足判据，照旧重建界面
        if (isPendingQuestionDuplicate(msgType, data)) {
            Log.i(TAG, "duplicate pending question dropped: type=" + msgType);
            if (AskWatchdog.isAskOrWaitingMessage(msgType)) {
                // 副本同样证明链路存活：刷新看门狗时戳但不重复派发
                engine.askWatchdog.notifyAskReceived(msgType);
            }
            return;
        }
        // 询问自愈：收到挂给本席位的询问或「等对方」提示即证明服务端仍在正常推进对局
        if (AskWatchdog.isAskOrWaitingMessage(msgType)) {
            engine.askWatchdog.notifyAskReceived(msgType);
        }
        // 对齐 duelclient.cpp L1298-1303：除 MSG_RETRY 外每条消息均缓存一份快照，供 RETRY（无效应答）后重放重建选择 UI（服务端不会重发原 SELECT）
        if (msgType != GameMessage.Retry.value()) {
            ByteBuffer snapshot = data.duplicate();
            byte[] body = new byte[snapshot.remaining()];
            snapshot.get(body);
            engine.lastGameMsgType = msgType;
            engine.lastGameMsgBody = body;
            engine.retryReplayCount = 0;
            // 单独留存最近一条需本端应答的询问（MSG_SELECT_* = 10..26、宣言类
            // MSG_ANNOUNCE_* = 140..143 与决斗中猜拳 MSG_ROCK_PAPER_SCISSORS = 132）快照：
            // 撤回被拒/超时时据此重派发重建同一张待答弹窗（重派发走的仍是 parse 那一条链，
            // 132 因此无需额外重建代码）。宣言类一并留存是因为它们同样只能靠弹窗应答，
            // 撤回瞬间被收口后若无快照可重建就再也无法应答（与 AskWatchdog.isAnswerableQuestion 同一口径）
            if (AskWatchdog.isAnswerableQuestion(msgType)) {
                engine.undoCoord.lastQuestionType = msgType;
                engine.undoCoord.lastQuestionBody = body;
            }
            engine.recordMsgFrame(msgType, body);
        }
        // 入队后由闸门串行派发：动画消息会关闭闸门，暂缓后续消息（对齐 C++ WaitFrameSignal 阻塞语义）
        // 撤回重同步的 reload 入队即告知协调器挂起超时自愈（评审 Major②）：ACK 后紧接确认卡
        // 对话框/长动画时，reload 可能被无时限的持闸压住超过常规窗口——那并非丢失，
        // 过早复位会使迟到的 reload 因无 latch 只执行 capture+clear 就 return（半落地，标注被永久清掉）
        if (msgType == GameMessage.ReloadField.value() && engine.undoCoord.undoResyncTurn >= 0) {
            engine.undoCoord.noteUndoReloadQueued();
        }
        engine.pendingMsgs.offer(() -> dispatchGameMsg(msgType, data));
        drainPendingMsgs();
    }

    /**
     * 未应答询问的重复副本判定（内容与手上待答询问逐字节相同）：录像不参与（回放本就不弹询问）；
     * 单机也不参与（应答不刷新 notifyResponseSent，待答时戳恒真，且残局消息流本就无询问重发）；
     * 只看「本条到达前是否仍待答」，不比对已答完的旧询问——那类重挂是自愈/重问，必须重建界面
     */
    private boolean isPendingQuestionDuplicate(int msgType, ByteBuffer data) {
        if (engine.replayMode || engine.isSingleMode || !AskWatchdog.isAnswerableQuestion(msgType)) {
            return false;
        }
        if (msgType != engine.undoCoord.lastQuestionType
                || engine.undoCoord.lastQuestionBody == null
                || !engine.askWatchdog.isQuestionPending()) {
            return false;
        }
        ByteBuffer dup = data.duplicate();
        byte[] body = new byte[dup.remaining()];
        dup.get(body);
        return Arrays.equals(body, engine.undoCoord.lastQuestionBody);
    }

    /** MSG_RETRY 后重放上一条消息（duelclient.cpp L1351-1404）：重建被无效应答打断的选择 UI；连续重放上限 3 次 */
    void replayLastGameMsg() {
        if (engine.lastGameMsgType < 0 || engine.lastGameMsgBody == null) {
            // 服务端现在会直接重发询问（见 DuelAnalyzer 的 MSG_RETRY 分支），本方法仅剩兜底作用；兜底也拿不到任何快照时界面将再也等不到询问，此处必须落盘现场而非静默 return
            if (engine.undoCoord.lastQuestionType >= 0 && engine.undoCoord.lastQuestionBody != null) {
                engine.undoCoord.restorePendingQuestionUi();
                return;
            }
            Log.w(TAG, "retry: no cached message to replay (undo cleared it and no question snapshot)");
            return;
        }
        if (++engine.retryReplayCount > 3) {
            Log.e(TAG, "replayLastGameMsg: retry replay limit exceeded, give up (msgType="
                    + engine.lastGameMsgType + ")");
            return;
        }
        ByteBuffer buf = ByteBuffer.wrap(engine.lastGameMsgBody);
        buf.order(ByteOrder.LITTLE_ENDIAN);
        // 直接入队但不刷新缓存（保留原快照以便再次重放），故不经 enqueueGameMsg 的缓存分支；
        // 重放派发全程置抑制标志（评审 Minor①）：重放的 MSG_CHAINING 只重建 UI/动画，
        // 不得再次登记发动账本——同一笔发动在原始派发已计数，重放再计会使客户端 LOG 条数
        // 超过服务端保留前缀计数，撤回 dropBeyond 误清保留中的标记
        engine.pendingMsgs.offer(() -> {
            engine.suppressLedgerRecord = true;
            try {
                dispatchGameMsg(engine.lastGameMsgType, buf);
            } finally {
                engine.suppressLedgerRecord = false;
            }
        });
        drainPendingMsgs();
    }

    /** 实际派发单条通讯消息（对齐 duelclient.cpp ClientAnalyze 主体） */
    void dispatchGameMsg(int msgType, ByteBuffer data) {
        // 对齐 duelclient.cpp L1307-1311：仅非回放时，除 MSG_WAITING/MSG_CARD_SELECTED 外每条通讯消息开始先停止等待动画并隐藏 stHintMsg（提示栏随通讯推进实时显隐；回放链路与 Java 回放均不显示决斗提示，保持一致）
        if (!engine.replayMode && msgType != GameMessage.Waiting.value() && msgType != GameMessage.CardSelected.value()) {
            engine.hintManager.stopWaitHint();
            engine.hintManager.postDuelHintHide();
        }
        if (!engine.replayMode) {
            engine.gameActions.onDuelMessage(msgType);
        }
        try {
            // 场地事件 handler = DuelEventHandler（实现 MessageHandler；选择/提示类转发 messageParser，召唤动画类转发 summonAnim）
            GameMessageParser.parse(msgType, data, engine.duelEvents);
        } catch (BufferUnderflowException e) {
            Log.e(TAG, "Failed to parse game message type=" + msgType + ", remaining=" + data.remaining(), e);
        } catch (RuntimeException | Error e) {
            // 崩溃挂钩：主线程派发链路（含回放投喂的每条消息、观战与联机对局）异常先带消息号落盘 ygocore/log，再原样抛出交给全局 CrashHandler，既不改变崩溃行为又留下现场
            CrashHandler.getInstance().report("dispatchGameMsg type=" + msgType
                    + (engine.replayMode ? " (replay step)" : " (live)"), e);
            throw e;
        }
    }

    /**
     * 新一局开场的硬复位（对齐 C++ {@code duelclient.cpp} STOC_DUEL_START 的 {@code dField.Clear()}：
     * 残留动画立即作废，不等上一局播完）：
     * <ol>
     *   <li>同步丢弃上一局遗留的全部待派发消息——本方法在通信读取线程上执行，而读取线程
     *       「处理完本包才读下一包」，故此刻队列里的条目一定属于上一局，新一局的
     *       MSG_START 尚未入队；</li>
     *   <li>复位动画闸门/确认弹窗持闸/定时屏障并取消轮询与兜底，避免闸门仍闭把新一局的消息挂住；</li>
     *   <li>把「清场」作为新一局的第一条串行动作重新入队再排空：它必定先于新一局的任何 MSG
     *       执行（旧实现把清场排到队列尾部，局尾动画会先播完，且存在擦掉新局堆叠的竞态）。</li>
     * </ol>
     */
    void prepareNewDuel() {
        engine.pendingMsgs.clear();
        // 上一局排到主线程的延时演出（逐张抽卡、顶卡揭示、洗切抖动…）随代次推进一并作废，
        // 不得拿旧局消息的卡码去改新一局的区域列表（见 GameEngine::sessionEpoch）
        engine.advanceSessionEpoch();
        // 上一局排队而未消费的视角翻转随硬复位一并作废（新局的视角由本局 MSG_START 重新推断）
        engine.clearPendingSpectatorSwap();
        engine.animGateClosed = false;
        engine.dialogGateHeld = false;
        engine.animHoldUntilMs = 0L;
        // 不取消轮询/兜底回调：若上一局还有一条已取出的消息正在派发、又把闸门关上，
        // 轮询器会照常把它缝完并重开闸门，保证下面这条清场动作一定能执行（避免永久挂起）
        engine.pendingMsgs.offer(() -> {
            engine.field.clear();
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
        drainPendingMsgs();
    }

    /**
     * 会话作废：丢弃仍压在派发链上的待派发消息，并复位动画闸门/对话框持闸/定时屏障与轮询、兜底回调。
     * <p>回放半途退出/换片必须走本入口。回放投喂是「投喂线程 post 主线程 → {@code enqueueGameMsg}
     * 入 {@code pendingMsgs} → 闸门逐条派发」的三段链，退出那一刻队列里必然还压着已投喂未派发的消息：
     * 动画/确认卡片持闸时整批挂起，快进重排一段更可堆积数百条（{@code ReplayPacer.pumpGuard} 到 512
     * 条才强制排空一次）。旧写法在 {@code stop()} 里只作废投喂线程与回放标志、不动这条链，那些消息
     * 随后照常派发，把上一场录像的卡片（含随之入队的召唤/发动大图、青框、持闸时间）写进下一场录像
     * 的场地——即用户反馈的「上一个录像的卡片在新录像里残留并混在一起」。
     * <p>与 {@link #prepareNewDuel} 的分工：那一路是「新一局开场」硬复位，要把 {@code field.clear()}
     * 作为新局第一条串行动作排入队列；本方法只丢弃＋放行复位，不排任何东西——回放的建场由它自己的
     * {@code MSG_START}（{@code MessageUIHandler.onStart} 内 {@code field.clear()}）与 UI 侧
     * {@code resetField()} 负责，此处再排一次清场只会插在新会话已投喂的消息之后把刚建好的堆叠抹掉。
     * <p>线程：{@code pendingMsgs} 是主线程态的 {@code ArrayDeque}，非主线程调用时改为 post 到主线程
     * 执行；借 mainHandler 的 FIFO，该清理必然早于其后投来的新会话消息。{@code dispatchingMsg} 不在
     * 此处强改：若本方法恰好运行在一条正在派发的消息之内（弹窗按钮回调等），把它抹成 false 会让后续
     * {@code drainPendingMsgs} 重入外层那条正在迭代的队列；正常退出路径它本就是 false。
     */
    void abandonPendingMsgs() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            abandonPendingMsgsOnUiThread();
        } else {
            engine.mainHandler.post(this::abandonPendingMsgsOnUiThread);
        }
    }

    private void abandonPendingMsgsOnUiThread() {
        final int dropped = engine.pendingMsgs.size();
        engine.pendingMsgs.clear();
        // 代次推进：旧会话已排到主线程 Handler 的延时演出（不在 pendingMsgs 里，本方法碰不到）
        // 执行时比对代次自行作废，否则它会拿旧消息的卡码去改新建的卡组/手卡
        engine.advanceSessionEpoch();
        engine.animGateClosed = false;
        engine.dialogGateHeld = false;
        engine.animHoldUntilMs = 0L;
        engine.mainHandler.removeCallbacks(engine.animGatePoller);
        engine.mainHandler.removeCallbacks(engine.animGateFailsafe);
        if (dropped > 0) {
            Log.i(TAG, "abandonPendingMsgs: dropped " + dropped
                    + " queued message(s), sessionEpoch=" + engine.sessionEpoch());
        }
    }

    /**
     * 把一个一次性动作排到待派发通讯队列的尾部执行：与 {@code MSG_*} 走同一条串行链，
     * 因此它一定排在当前已入队（含被动画/确认弹窗闸门持住）的消息之后。用于会清空/重建场地的
     * {@code STOC_*}（见 {@code DuelStocHandler}）——C++ 的 {@code duelclient.cpp ClientAnalyze}
     * 对 STOC 与 MSG 只有单条按到达顺序的链（动画期用 WaitFrameSignal 阻塞消息线程），STOC 不可能
     * 插到队列中间；本端 STOC 原先在主线程即时执行，观战积压时局间的 {@code field.clear()} 会插到
     * 「下一局 MSG_START 已建好的卡组/额外堆叠」之后，把堆叠抹成空场且再不重建（用户反馈的 match 重置）。
     */
    void postSerialized(Runnable action) {
        engine.pendingMsgs.offer(action);
        drainPendingMsgs();
    }

    /** 串行派发待处理消息：闸门开启时逐条处理，某条触发动画（closeAnimGate）则停止循环 */
    void drainPendingMsgs() {
        if (engine.dispatchingMsg || engine.animGateClosed) return;
        engine.dispatchingMsg = true;
        try {
            while (true) {
                // 观战「切换视角」：延迟到消息消费点执行（对齐 duelclient.cpp is_swapping → ClientAnalyze 内 ReplaySwap），与消息处理同在主线程派发链上，不与字段读写竞争
                if (engine.pendingSpectatorSwap) {
                    engine.pendingSpectatorSwap = false;
                    engine.viewpoint.performSpectatorSwap();
                }
                Runnable task = engine.pendingMsgs.poll();
                if (task == null) break;
                task.run();
                // 泛化动画屏障：本条消息若同步触发了场地卡片移动/淡入淡出（moveCardAnimated 立即置 aniFrame）或居中特效（startCard→startLoop 立即置 running），随即关闭闸门暂缓后续消息，待动画播完（轮询器或 idle 快路径重开）再继续——对齐 C++ 每条动画消息后的 WaitFrameSignal；回放快进（replaySkip）中无视残留动画持续排空：落点即终态、instantPlace 已把旧动画掐掉，若此处关闸会让投喂线程的 awaitDispatchDrain 陪动画节奏爬行，undo 呈现为「从头重播动画」
                if (!engine.replaySkip && isAnyAnimationBusy()) {
                    closeAnimGate();
                    break;
                }
                // 确认卡片对话框持闸（MSG_CONFIRM_CARDS 在派发链上同步 holdMsgGateForDialog）：闸门已关但无卡片动画在播，循环不会经上面分支退出，此处据 animGateClosed 断链——对齐 C++ panel_confirm 显示后 actionSignal.Wait() 阻塞消息线程，不点确定后续 msg 一律不派发
                if (engine.animGateClosed) break;
            }
        } finally {
            engine.dispatchingMsg = false;
        }
    }

    /** 关闭动画闸门：启动 16ms 轮询器检测动画是否播完，idle 回调为快路径，另设超时兜底 */
    private void closeAnimGate() {
        if (engine.animGateClosed) return;
        engine.animGateClosed = true;
        engine.mainHandler.removeCallbacks(engine.animGateFailsafe);
        engine.mainHandler.postDelayed(engine.animGateFailsafe, ANIM_GATE_TIMEOUT_MS);
        engine.mainHandler.removeCallbacks(engine.animGatePoller);
        engine.mainHandler.postDelayed(engine.animGatePoller, GameEngine.ANIM_GATE_POLL_MS);
    }

    /** 重开动画闸门：清轮询器与超时兜底，继续派发被暂缓的后续消息 */
    void reopenAnimGate() {
        if (!engine.animGateClosed) return;
        if (engine.dialogGateHeld) return; // 对话框持闸期间不得因动画空闲/特效 idle 回调而重开
        engine.animGateClosed = false;
        engine.mainHandler.removeCallbacks(engine.animGatePoller);
        engine.mainHandler.removeCallbacks(engine.animGateFailsafe);
        drainPendingMsgs();
    }

    /** 确认卡片对话框显示时持有消息闸门：对齐 C++ MSG_CONFIRM_CARDS（player_type!=7 显示面板后 actionSignal.Reset(); actionSignal.Wait();）——不点确定则后续通讯一律挂起，关闭轮询器/超时兜底避免动画播完后自动重开 */
    void holdMsgGateForDialog() {
        engine.dialogGateHeld = true;
        engine.mainHandler.removeCallbacks(engine.animGatePoller);
        engine.mainHandler.removeCallbacks(engine.animGateFailsafe);
        engine.animGateClosed = true;
    }

    /** 确认卡片对话框点确定后释放闸门：解除持闸标志并重开，继续派发被暂缓的后续消息 */
    void releaseMsgGateForDialog() {
        if (!engine.dialogGateHeld) return;
        engine.dialogGateHeld = false;
        engine.animGateClosed = false;
        engine.mainHandler.removeCallbacks(engine.animGatePoller);
        engine.mainHandler.removeCallbacks(engine.animGateFailsafe);
        drainPendingMsgs();
    }

    /** 统一动画屏障：场地卡片动画、LP 变化动画与居中特效任一在播即 true */
    boolean isAnyAnimationBusy() {
        // 定时屏障持有期（MSG_ATTACK 弧光展示等）：未到期一律视为忙，串行化后续消息
        if (System.currentTimeMillis() < engine.animHoldUntilMs) return true;
        boolean fieldBusy = false;
        try {
            // isAnimating()=卡片移动；isLpAnimating()=LP 浮字/血条动画（对齐 duelclient.cpp MSG_DAMAGE/RECOVER/PAY_LPCOST 的 WaitFrameSignal(30)+(11)、MSG_LPUPDATE 的 WaitFrameSignal(11)）
            fieldBusy = engine.field != null && (engine.field.isAnimating() || engine.field.isLpAnimating());
        } catch (Throwable ignored) {
        }
        boolean overlayBusy = false;
        try {
            overlayBusy = engine.listener != null && engine.listener.isSpecEffectBusy();
        } catch (Throwable ignored) {
        }
        return fieldBusy || overlayBusy;
    }

    /** 待派发消息队列是否仍有存量（回放投喂线程据此等待实况管线消化完再喂下一条） */
    boolean hasPendingMsgs() {
        return !engine.pendingMsgs.isEmpty();
    }

    /** 队列已空且主线程未处于派发中：实况侧场地数据已追上游标位置（回放切片前对齐卡数用） */
    boolean isMsgQueueIdle() {
        return engine.pendingMsgs.isEmpty() && !engine.dispatchingMsg;
    }

    /** 回放快进专用：强制重开闸门并在主线程一次性排空 pendingMsgs（忽略动画占用） */
    void drainReplayQueueNow() {
        engine.mainHandler.post(() -> {
            engine.animGateClosed = false;
            engine.animHoldUntilMs = 0;
            engine.mainHandler.removeCallbacks(engine.animGatePoller);
            engine.mainHandler.removeCallbacks(engine.animGateFailsafe);
            engine.dispatchingMsg = true;
            try {
                Runnable r;
                while ((r = engine.pendingMsgs.poll()) != null) {
                    r.run();
                }
            } finally {
                engine.dispatchingMsg = false;
            }
        });
    }

    /** 回放快进落点专用同步屏障：与 drainReplayQueueNow 同体但额外阻塞投喂线程直到该排空 Runnable 真正在主线程执行完才返回——投喂侧每条 feedMessage 都是 post 到 mainHandler FIFO 的 Runnable，主线程处理进度可能落后于 post 进度，仅轮询 hasPendingMsgs() 会在「feedMessage Runnable 尚在队列、pendingMsgs 瞬时为空」时提前返回，使调用方在其后 endInstantSkip 复位 instantPlace 前未能派发完全部快进消息，起手 MSG_DRAW 遂在 instantPlace=false 时走动画分支、解冻后呈现错误的「回放起手抽卡动画」；本屏障借助 FIFO 保证排空 Runnable 必然晚于此前 post 的全部 feedMessage 执行完，即快进期每条消息都在 instantPlace=true 下瞬时落位；@param timeoutMs 兜底超时防主线程异常时投喂线程永久阻塞，true=派发追平，false=超时/中断按尽力排空处理 */
    boolean drainReplayQueueSync(long timeoutMs) {
        final CountDownLatch done = new CountDownLatch(1);
        engine.mainHandler.post(() -> {
            try {
                engine.animGateClosed = false;
                engine.animHoldUntilMs = 0;
                engine.dialogGateHeld = false; // 快进重排不受确认卡片对话框持闸影响
                engine.mainHandler.removeCallbacks(engine.animGatePoller);
                engine.mainHandler.removeCallbacks(engine.animGateFailsafe);
                engine.dispatchingMsg = true;
                try {
                    Runnable r;
                    while ((r = engine.pendingMsgs.poll()) != null) {
                        r.run();
                    }
                } finally {
                    engine.dispatchingMsg = false;
                }
            } finally {
                done.countDown();
            }
        });
        try {
            return done.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 特效队列排空回调（SpecEffectOverlay idle）：重开闸门快路径，仍需 isAnyAnimationBusy() 复核 */
    void notifySpecEffectIdle() {
        if (!engine.animGateClosed) return;
        if (isAnyAnimationBusy()) return;
        reopenAnimGate();
    }

    /** 观战「跳到当前」：无视动画，把当前已收到的全部 pendingMsgs 一次性即时落位到最后一条 msg 的局面令观战者无需再看前面动画；复用回放快进语义（replaySkip + field.instantPlace + 音效静默）与 ReplayPlayer.beginInstantSkip/endInstantSkip 同构，仅观战生效，排空后恢复常规节奏后续新到消息仍按正常动画播放 */
    void spectatorSkipToCurrent() {
        if (!engine.isSpectator()) return;
        engine.mainHandler.post(() -> {
            engine.dialogGateHeld = false; // 观战本就不持确认卡片闸门，防御性复位
            engine.replaySkip = true;
            engine.field.instantPlace = true;
            if (engine.soundManager != null) engine.soundManager.setEffectsSuppressed(true);
            engine.animGateClosed = false;
            engine.animHoldUntilMs = 0;
            engine.mainHandler.removeCallbacks(engine.animGatePoller);
            engine.mainHandler.removeCallbacks(engine.animGateFailsafe);
            // 一次性排空当前队列（忽略动画占用），落到最新局面
            engine.dispatchingMsg = true;
            try {
                Runnable r;
                while ((r = engine.pendingMsgs.poll()) != null) r.run();
            } finally {
                engine.dispatchingMsg = false;
            }
            // 还原正常播放节奏
            engine.replaySkip = false;
            engine.field.instantPlace = false;
            if (engine.soundManager != null) engine.soundManager.setEffectsSuppressed(false);
            engine.animHoldUntilMs = 0;
            // 排队中尚未生效的视角翻转随本次落位一并消费（一次性排空走的是内联循环，不经过
            // drainPendingMsgs 的循环顶消费点，不把残留的翻转在这里补上就会被静默积压）；
            // 放在重刷卡面之前，使最终局面直接以交换后的视角落位
            if (engine.pendingSpectatorSwap) {
                engine.pendingSpectatorSwap = false;
                engine.viewpoint.performSpectatorSwap();
            }
            // 按最终局面的坐标强制对齐所有卡面（instantPlace 已直接落位，此处重刷避免残留插值坐标）
            engine.field.refreshAllCards();
            if (engine.listener != null) {
                engine.listener.onFieldChanged();
                engine.listener.onPlayerInfoUpdated(0);
                engine.listener.onPlayerInfoUpdated(1);
            }
        });
    }
}
