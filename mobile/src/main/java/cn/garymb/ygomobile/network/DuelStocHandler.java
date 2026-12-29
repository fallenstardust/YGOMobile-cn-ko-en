package cn.garymb.ygomobile.network;

import android.util.Log;

import java.nio.ByteBuffer;

import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.game.gamefield.GameField;

/**
 * STOC 通讯回调处理（自 DuelClient.StocHandler 平移为顶层类，逻辑零改；
 * 原为 DuelClient 静态内部类，故对 YGOProtocol 常量的裸引用统一补 YGOProtocol. 限定）：
 * 共享状态经 GameEngine 访问；游戏消息（onGameMsg）交由 GameEngine 的「消息串行闸门」排队派发。
 */
public class DuelStocHandler implements DuelClient.ClientListener {
    // 保持拆分前日志标识，便于与旧版日志比对
    private static final String TAG = "GameEngine";

    private final GameEngine engine;

    public DuelStocHandler(GameEngine engine) {
        this.engine = engine;
    }

    @Override
    public void onConnected() {
        Log.i(TAG, "Connected to server");
        // 新会话建立时作废上一次连接的房间信息缓存，避免等待界面补发陈旧规则
        engine.hasJoinRoomInfoCache = false;
        // 同理丢弃上一会话的服务端能力位（换成不支持撤回的服务器时不得残留按钮）
        engine.serverCapsUndo = false;
        engine.serverCapsAskResend = false;
        engine.serverCapsResume = false;
        engine.serverCapsFieldSnapshot = false;
        // 新会话作废上一场的重连尝试与两侧头像指示（不拖到下一局的 prepareForDisplay）
        engine.resetLinkStates();
        engine.undoAvailable = false;
        // 新连接同样复位撤回闩锁（onConnected 早于 onDuelStart）：上一局残留的
        // 「已撤回、等待新操作」状态不得带入新会话，否则本局按钮会被永久压住
        engine.undoBlockedUntilNewAction = false;
        // 新一场连接：观战者上一场的「切换视角」选择不带入（默认以服务器先攻方为下方）
        engine.resetSpectatorViewPreference();
    }

    @Override
    public void onDisconnected() {
        Log.i(TAG, "Disconnected from server");
        // 入房阶段（已 CONNECTED、未收到 JOIN_GAME）就断开：按 C++ ClientEvent 同一分支弹 1402
        // 并停在原弹窗，不进等待界面也不走下面的对局重连（本端还没席位可言）
        if (engine.onJoinLinkLost()) {
            return;
        }
        // 对局中本端与主机的链路意外中断（非用户主动退出）：先进入重连，不把界面退回大厅、
        // 也不清场（用户规格：我方头像显示转圈 + 半透黑底并尝试重新请求）；重连期间不得
        // 走下面的状态位复位，否则 tpSwapped/观战视角会被误清带入接回后的局面
        if (!engine.client.wasUserClosed() && engine.beginLinkResume("socket closed")) {
            return;
        }
        // 断线兜底复位：本局 tpSwapped 仅当服务端实际执行了 TPResult 才会置真，连接已
        // 断开时下一场无论复用 GameEngine 与否都不应该带入上一场的 game-index 语义；
        // 非异常断线场景已由 onDuelStart / onChangeSide / onWaitingSide 三处复位，本行
        // 仅覆盖“结算后未开新局就掉线”或“建连失败”等无后续 STOC 包可达的窗口。
        engine.tpSwapped = false;
        // 退出观战/掉线：观战视角选择与排队中的翻转一并作废，不带入下一次连接或回大厅
        engine.resetSpectatorViewPreference();
        if (engine.getState() != GameEngine.GameState.DUEL_END) {
            engine.setEngineState(GameEngine.GameState.DISCONNECTED);
        }
    }

    @Override
    public void onError(String message) {
        Log.e(TAG, "Network error: " + message);
    }

    @Override
    public void onResumeAck(int seat, int turn, int currentPlayer, int phase) {
        // 重连成功：本端已接回原席位，服务端紧接着一批 reload/refresh 全量重同步
        engine.onResumeAck(seat, turn, currentPlayer, phase);
    }

    @Override
    public void onPeerLinkState(int seat, int state) {
        // 某席位掉线重连中 / 已重连 / 宽限耗尽离开：由 ConnectionManager 按本方队/对方队分侧上报
        engine.onPeerLinkState(seat, state);
    }

    @Override
    public void onWaitingPlayer(int seat) {
        // STOC_WAITING_PLAYER（本工程扩展）：记下「此刻在等哪个席位」，由等待提示拼成
        // 「等待<昵称>行动中...」；连上第三方 gframe 主机时收不到本包，seat 保持 -1，提示退回原文
        engine.onWaitingPlayer(seat);
    }

    @Override
    public void onPacketReceived(int proto, ByteBuffer data) {
        Log.d(TAG, "Unhandled packet: " + String.format("0x%02X", proto));
    }

    @Override
    public void onChatMessage(int playerType, String message) {
        // srvpro 的有色提示（11 起）；8、9 是本应用主机的召唤台词与脚本错误
        if (playerType >= 11) engine.onServerNotice();
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onChatReceived(playerType, message);
        });
        engine.soundManager.playSoundEffect(SoundManager.SFX.CHAT);
    }

    @Override
    public void onPlayerEnter(String name, int pos) {
        Log.i(TAG, "Player entered: " + name + " at pos " + pos);
        if (pos < engine.playerInfos.length) {
            engine.playerInfos[pos].name = name;
        }
        // 座位 0-3 全量记录：tag 模式下 pos1/pos3 为双方 tag 同伴，聊天昵称需要
        if (pos >= 0 && pos < engine.seatNames.length) {
            engine.seatNames[pos] = name;
        }
        engine.soundManager.playSoundEffect(SoundManager.SFX.PLAYER_ENTER);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onPlayerEnter(name, pos);
        });
    }

    @Override
    public void onPlayerChange(int status) {
        Log.i(TAG, "Player change: " + String.format("0x%02X", status));
        // 对齐 duelclient.cpp STOC_HS_PLAYER_CHANGE L1189-1191：低 4 位状态 < 8（即新人入座引起的席位重排；
        // OBSERVE=8/READY=9/NOTREADY=a/LEAVE=b 不响）时播玩家进入音效，与 STOC_HS_PLAYER_ENTER 同响——
        // 旧实现只在 ENTER 包响，换位时无声
        if ((status & 0xf) < 8) {
            engine.soundManager.playSoundEffect(SoundManager.SFX.PLAYER_ENTER);
        }
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onPlayerChange(status);
        });
    }

    @Override
    public void onWatchChange(int watchCount) {
        Log.i(TAG, "Watch count changed: " + watchCount);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onWatchChange(watchCount);
        });
    }

    @Override
    public void onDeckCount(int deck0, int extra0, int side0, int deck1, int extra1, int side1) {
        // STOC_DECK_COUNT 在 STOC_DUEL_START 之后、MSG_START 之前下发双方卡组/额外/副卡组数量，
        // 供猜拳阶段在场地展示「卡组堆叠 / 额外卡组堆叠 / 除外区堆叠(显示副卡组数量)」。
        // 对齐 duelclient.cpp STOC_DECK_COUNT L584-598：C++ 用字面量 Initial(0)/Initial(1)（本地视角），
        // 故此处不经 localPlayer 映射；initial 自身就是把三个堆区按声明张数重建（不累加），
        // 并把张数记入 GameField 自愈留存。
        engine.field.initial(0, deck0, extra0, side0);
        engine.field.initial(1, deck1, extra1, side1);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    @Override
    public void onDuelStart() {
        // 先落 inDuel 再硬清场：prepareNewDuel 把 field.clear() 作为队列首条动作同步排空，
        // 排空尾又回调 onFieldChanged，而堆叠自愈只在真正对局中回填（见
        // GameEngine.restoreStartPilesIfPending）——不先置假就会把上一局的卡组/额外堆叠
        // 原地复活一次，新一局的 MSG_START 尚未落地时看上去就是残留旧局面
        engine.inDuel = false;
        // 新一局开场硬复位（对齐 C++ STOC_DUEL_START 的 dField.Clear()）：同步丢弃上一局遗留的
        // 待派发消息与动画/持闸状态，并把清场作为新一局的第一条串行动作——旧实现把清场排到队列
        // 尾，若上一局在对方动画播完前投降，会先把旧动画（含投降演出）全部播完才开始新一局。
        engine.prepareNewDuel();
        // 新一场决斗（含 match 三局的开场包）：丢弃上一场未与录像配对的残留 MSG 段
        engine.resetMsgRecording();
        // 作废上一局可能残留的撤回 latch（ACK 先到、reload 因断线未落地），
        // 否则下一局的普通 MSG_RELOAD_FIELD 会把陈旧的回合数回填进去
        engine.clearUndoResync();
        // 新一局：服务端会在 startDuel 末尾重新下发可撤回状态，此处先复位避免带入上一局
        engine.undoAvailable = false;
        // 新一局重新开始：作废上一局的应答/询问时戳与求援计数，避免局间残留误发 CTOS_ASK_RESEND
        engine.resetAskWatchdog();
        // 对齐 STOC_JOIN_GAME 的 dInfo.isTag = (mode==2)：field.isTag 此前无实况侧赋值点，
        // 进决斗时按已缓存的房间 gameMode 显式置位（tag 名字/手卡切换与 LP 减半显示的前提），
        // 并复位上一局的 tag_player（对齐 replay_mode.cpp 的 tag_player 复位），
        // 再按大厅座位绑定本地视角昵称（对齐 STOC_DUEL_START 填 hostname/clientname）
        engine.field.isTag = engine.gameMode == 2;
        engine.tagPlayer[0] = false;
        engine.tagPlayer[1] = false;
        // 新一局开始复位 solo 换 side 席位会话计数（match 每局之间的换 side 从席位 0 重新引导）
        engine.soloSideSession = 0;
        engine.bindViewNames();
        engine.duelStarted = true;
        engine.siding = false;
        // 新一局开球前重置先攻交换标志，避免上一局的交换状态泄漏到本局“等待先攻结果”窗口
        // 使同阵营聊天错分到右侧。
        engine.tpSwapped = false;
        engine.tagSurrenderInitiated = false;
        // 新一局开球：上一局的投降结算闸门作废，否则本局应答会被当成已作废应答丢弃
        engine.surrenderSettling = false;
        engine.duelStage = YGOProtocol.DUEL_STAGE_DUELING;
        engine.setEngineState(GameEngine.GameState.DUELING);
        // 不在此直接切决斗曲：STOC_DUEL_START 时仍停留在玩家等待界面（猜拳前），
        // 紧接的 DUELING 状态回调 enterDuelingUI→showGameUI 显示 layout_game_right 时
        // 经 updateBGM 按 DUEL 场景起播
        // 对局开场清理残留提示（对齐 game.cpp CloseGameWindow L2426 stHintMsg->setVisible(false)）
        engine.hintManager.stopWaitHint();
        // 新一局作废上一局的「在等谁」席位（服务端会在本局首次挂询问时重新下发）
        engine.hintManager.setWaitingSeat(-1);
        engine.hintManager.postDuelHintHide();
    }

    @Override
    public void onDuelEnd() {
        engine.duelStarted = false;
        engine.inDuel = false;
        engine.siding = false;
        // 有意不在此复位 tpSwapped：服务端 DuelEndProc 在“非 match”与“match 已分胜负”两条
        // 分支上只下发 STOC_DUEL_END，不会把 dp->type 回写到 pplayer，本局 game-index
        // 语义一直延续到连接断开；此处提前置 false 会把结束后对手 “gg” 类聊天的
        // chat_player_type=0（先手方）误归为我方、把我方 chat_player_type=1 误归为对手，
        // 导致结算弹窗未关闭时同阵营聊天错分到另一侧。真正的复位点在 onChangeSide /
        // onWaitingSide（服务端 DuelEndProc 换边分支已把 dp->type 写回 seat-index）以及
        // 下一局 onDuelStart（新一局未交换前默认假设为 false）。
        engine.tagSurrenderInitiated = false;
        // 本局已按投降/胜负结算完毕，应答闸门随之一并作废（下一局 onDuelStart 重新判定）
        engine.surrenderSettling = false;
        engine.duelStage = YGOProtocol.DUEL_STAGE_END;
        engine.setEngineState(GameEngine.GameState.DUEL_END);
        engine.soundManager.stopBGM();
        engine.hintManager.stopWaitHint();
        engine.hintManager.setWaitingSeat(-1);
        engine.hintManager.postDuelHintHide();
    }

    @Override
    public void onReplay(byte[] data) {
        Log.i(TAG, "Replay data received from server, size=" + data.length);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onReplayData(data);
        });
    }

    @Override
    public void onGameMsg(int msgType, ByteBuffer data) {
        // 入队后由 GameEngine 闸门串行派发：动画消息会关闭闸门，暂缓后续消息
        // （对齐 C++ WaitFrameSignal 阻塞语义，队列/闸门逻辑在 GameEngine）
        engine.enqueueGameMsg(msgType, data);
    }

    @Override
    public void onHandSelect() {
        engine.setEngineState(GameEngine.GameState.HAND_SELECT);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(0, null);
        });
    }

    @Override
    public void onTPSelect() {
        engine.setEngineState(GameEngine.GameState.TP_SELECT);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(1, null);
        });
    }

    @Override
    public void onHandResult(int res1, int res2) {
        Log.i(TAG, "Hand result: " + res1 + " vs " + res2);
        // 对齐 duelclient.cpp L528：STOC_HAND_RESULT 公布猜拳结果时隐藏提示
        engine.hintManager.postDuelHintHide();
        // STOC_HAND_RESULT 已是「接收方视角」：服务器对每个玩家各下发一份，res1 恒为该接收方自己的手势、
        // res2 为对方手势（本地服务端 single_duel.cpp L369-376：players[0] 收 res1=hand_result[0]、
        // players[1] 收 res1=hand_result[1]；Java LAN 端 GameRoom.handResult 同构）。
        // C++ 客户端 drawing.cpp L1424-1425 亦无任何 player_type 交换：res1（低 16 位）画在场地下方、
        // res2（高 16 位）画在上方。故此处绝不能再按 selfType 交换——旧实现 (self==1)?res2:res1 会让
        // 处于玩家2位置的本方把自己的手势错误地当成对手手势，导致本方手势跑到屏幕上半部下降。
        final int myHand = res1;
        final int oppHand = res2;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onHandResult(myHand, oppHand);
        });
    }

    @Override
    public void onChangeSide() {
        engine.duelStarted = false;
        engine.inDuel = false;
        engine.siding = true;
        // match 局间换 side：上一局的投降结算闸门在此彻底作废（本局已结束，
        // 下一局的询问与命令应答必须恢复放行）
        engine.surrenderSettling = false;
        // 换边阶段服务端 DuelEndProc 已将 dp->type 重置为 lobby 座位（pplayer 回写），
        // 同步重置先攻交换标志，避免下一局“等待先攻结果”阶段聊天错分侧。
        engine.tpSwapped = false;
        engine.duelStage = YGOProtocol.DUEL_STAGE_SIDING;
        // 对齐 duelclient.cpp STOC_CHANGE_SIDE L543：进入换 side 前 dField.Clear()。
        // match 局间上一局的场上卡片、LP 增减动画必须在此彻底清除，否则换完备卡回到
        // 决斗场时仍会残留上一局的卡片与最后一次伤害动画。clear() 已复位 LP 动画状态机。
        // 排到通讯队列尾部执行（与 MSG_* 同序），避免插到下一局已建好的堆叠之后。
        clearFieldAfterPendingMsgs();
        // Solo 连续换 side：上一份 side 提交后编辑器已隐藏但引擎状态仍停留在 SIDING，
        // 服务端随即下发第二条 CHANGE_SIDE。setEngineState 因状态未变会去重、不回调，
        // 导致下一席位换 side 界面无法重新载入（表现为编辑器消失后不再出现）。
        // 此处识别重入，强制重新派发 SIDING 回调以重建界面；首次进入（状态非 SIDING）仍走状态回调。
        if (engine.getState() == GameEngine.GameState.SIDING) {
            engine.redispatchState(GameEngine.GameState.SIDING);
        } else {
            engine.setEngineState(GameEngine.GameState.SIDING);
        }
    }

    @Override
    public void onWaitingSide() {
        engine.inDuel = false;
        // 观战无 TPResult 交换语义，服务端重置 pplayer 后下发本包——同步重置先攻交换标志，
        // 保证观战侧聊天与下一局开局的 seat-index 语义重新对齐。
        engine.tpSwapped = false;
        Log.i(TAG, "Waiting for side change");
        // 对齐 duelclient.cpp STOC_WAITING_SIDE L578：等待对方换备卡时 dField.Clear()，
        // 清除本局换 side 前可能残留的场上卡片与 LP 动画，保证下一局开场是干净空场。
        // 排到通讯队列尾部执行（与 MSG_* 同序）：match 局间本包与下一局的 MSG_START 几乎同批
        // 到达，观战积压时即时 clear 会插到「下一局已建好的卡组/额外堆叠」之后，把堆叠抹成
        // 空场且再不重建（用户反馈的三局两胜中途观战「突然重置」）。
        clearFieldAfterPendingMsgs();
        // 对齐 duelclient.cpp L575-580：STOC_WAITING_SIDE 显示"等待换备卡"
        engine.hintManager.stopWaitHint();
        engine.hintManager.postDuelHint(engine.hintManager.sysString(1409, "等待对方换备卡..."));
    }

    /**
     * 把「清空场地」排到待派发通讯队列的尾部执行（与 {@code MSG_*} 同序，对齐 C++
     * {@code duelclient.cpp ClientAnalyze} 只有一条按到达顺序的链：动画期用 WaitFrameSignal
     * 阻塞消息线程，STOC 不可能插到队列中间），清完再通知视图刷新。供三处会抹掉卡组/额外堆叠的
     * STOC（STOC_DUEL_START / STOC_CHANGE_SIDE / STOC_WAITING_SIDE）使用；队列已空（正常实况）
     * 时等价于立即执行，行为不变。
     */
    private void clearFieldAfterPendingMsgs() {
        engine.postOnMsgQueue(() -> {
            engine.field.clear();
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    @Override
    public void onTimeLimit(int player, int leftTime) {
        // 协议侧玩家索引统一转本地视角（0=我方），我方为后攻时倒计时也落入我方布局
        final int p = engine.localPlayer(player & 1);
        // 对齐 duelclient.cpp L1091-1093：限时局收到 STOC_TIME_LIMIT 且轮到我方时立即回
        // CTOS_TIME_CONFIRM——服务端 WaitforResponse 在限时把 state 置 CTOS_TIME_CONFIRM
        // （single_duel.cpp L1480），包门控（netserver.cpp L417）会静默丢弃此后我方的一切
        // CTOS_RESPONSE，直到 TimeConfirm 把 state 改回 CTOS_RESPONSE；漏发即表现为
        // “操作一两个发动后卡死、无断线提示”（233 等开限时的服务器必现）
        if (p == 0) engine.sendTimeConfirm();
        if (engine.field.dInfo.timeLimit <= 0) {
            engine.field.dInfo.timeLimit = Math.max(engine.gameTimeLimit, leftTime);
        }
        engine.field.dInfo.timePlayer = p;
        engine.field.dInfo.timeLeft[p] = leftTime;
        engine.field.resetTimeTick();
        engine.field.refreshTimeDisplay();
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onTimeLimitUpdate(p, leftTime);
        });
    }

    @Override
    public void onErrorMsg(int msg, int code) {
        String errorMsg;
        switch (msg) {
            case YGOProtocol.ERRMSG_JOINERROR:
                // 对齐 duelclient.cpp ERRMSG_JOINERROR 的码值→串号：0=人满(1403)、1=密码错误(1404)、
                // 2=其余拒绝(1405)；服务端发完本包即关连，界面据 DISCONNECTED 停在局域网界面
                errorMsg = code == 0 ? "无法加入主机。" : (code == 1 ? "密码错误。" : "主机拒绝了连接。");
                int joinErrSys = code == 0 ? 1403 : (code == 1 ? 1404 : 1405);
                // 重连期间的拒绝＝服务端已不再保留本席位（宽限期耗尽/房间已散）：交给重连流程
                // 暂停自动重试并弹唯一一条知会（用户新规格：点「确定」之后才再试一次，
                // 不拦就会「拒绝→重试→拒绝」按秒刷屏）
                if (engine.onJoinRefused(joinErrSys, errorMsg)) {
                    return;
                }
                errorMsg = engine.sysNotice(joinErrSys, errorMsg);
                break;
            case YGOProtocol.ERRMSG_DECKERROR: {
                int errorType = (code >> 28) & 0xF;
                int cardCode = code & 0x0FFFFFFF;
                if (errorType == YGOProtocol.DECKERROR_UNKNOWNCARD && engine.resendRefusedDeck(cardCode)) {
                    return;
                }
                engine.mainHandler.post(() -> {
                    if (engine.listener != null) engine.listener.onDeckError(errorType, cardCode);
                });
                return;
            }
            case YGOProtocol.ERRMSG_SIDEERROR:
                // 对齐 duelclient.cpp ERRMSG_SIDEERROR → sys 1408（更换副卡组失败。）
                errorMsg = engine.sysNotice(1408, "更换副卡组失败。");
                break;
            case YGOProtocol.ERRMSG_VERERROR:
                // 对齐 duelclient.cpp ERRMSG_VERERROR L502：sys 1411「版本不匹配(%X.0%X.%X)。」
                // 按 code>>12 / (code>>4)&0xff / code&0xf 三段十六进制填充
                errorMsg = engine.sysNotice(1411, "版本不匹配(%X.0%X.%X)。")
                        .replaceFirst("%X", versionHex(code >> 12))
                        .replaceFirst("%X", versionHex((code >> 4) & 0xFF))
                        .replaceFirst("%X", versionHex(code & 0x0F));
                break;
            default:
                errorMsg = "未知错误: " + msg;
                break;
        }
        Log.e(TAG, "Server error: " + errorMsg);
        final String finalMsg = errorMsg;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onNoticeMessage(finalMsg);
        });
    }

    /** sys 1411 的 %X 占位值：C++ {@code %X} 为大写十六进制。 */
    private static String versionHex(int v) {
        return Integer.toHexString(v & 0xFFFF).toUpperCase();
    }

    @Override
    public void onTypeChange(int type) {
        Log.i(TAG, "Type changed to: " + type);
        // 决斗中途才连入的观战：开局帧早已发完，本端手上只有往后的消息流，场上会是空堆——
        // 主动向服务端索取一份当前局面快照（张数 + reload + 各区遮蔽刷新 + FIELD_FINISH）。
        // 服务端已声明会在 joinGame 落观战席时自行推一次（HOST_CAP_FIELD_SNAPSHOT）时不再重复
        // 索取，免得两批 reload 把场面重建两次；不实现该包号的第三方服务器直接丢弃本包。
        // 席位阈值按房间模式：TAG 席位 0..3、其余 0..1。
        if (engine.client.selfType > (engine.gameMode == 2 ? 3 : 1)
                && !engine.serverCapsFieldSnapshot) {
            engine.requestField();
        }
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onTypeChange(type);
        });
        engine.setEngineState(GameEngine.GameState.LOBBY);
    }

    /**
     * STOC_FIELD_FINISH：服务端给本连接的定向局面快照批次已发完（观战中途接入）。
     * 本包在主线程即时到达，而它前面那批 {@code MSG_RELOAD_FIELD}/各区刷新还排在通讯串行
     * 队列里，直接回填会被随后落地的 reload 把回合数归零——故同样排到队列尾部，
     * 与快照同序生效（同 {@link #clearFieldAfterPendingMsgs()} 的理由）。
     */
    @Override
    public void onFieldFinish(int turn, int currentPlayer, int phase, int viewSwap) {
        engine.postOnMsgQueue(() -> applySpectatorSnapshot(turn, currentPlayer, phase, viewSwap));
    }

    /** {@link #onFieldFinish} 的队列内落地：补对局语境，并回填 reload 帧不携的回合数/回合方/阶段。 */
    private void applySpectatorSnapshot(int turn, int currentPlayer, int phase, int viewSwap) {
        // 只处理观战席位收到的补发（内置服务端也只对观战下发本批）：TAG 席位 0..3、其余 0..1
        if (engine.client.selfType <= (engine.gameMode == 2 ? 3 : 1)) {
            return;
        }
        GameField field = engine.field;
        if (turn >= 0) {
            field.turnCount = turn;
        }
        if (currentPlayer >= 0 && currentPlayer < 2) {
            // 载荷是协议侧索引：统一转本地视角后再写，与 reload 落地的两侧归属同口径
            field.currentPlayer = engine.localPlayer(currentPlayer);
        }
        if (phase >= 0) {
            field.currentPhase = phase;
        }
        // 首次进入时才按快照的换边位整场翻一次：中途接入的观战没收到开局帧（0x10/0x11），
        // 整批快照只能先按默认边建好，换过边的局靠这一步把两侧定到真值边上
        if (engine.enterSpectatorDuelFromSnapshot() && viewSwap >= 0) {
            engine.applySnapshotViewSwap(viewSwap != 0);
        }
        if (engine.listener != null) {
            engine.listener.onFieldChanged();
            engine.listener.onTurnStarted(field.currentPlayer);
            engine.listener.onPhaseChanged(field.currentPhase);
        }
    }

    @Override
    public void onTeammateSurrender() {
        // tag_duel.cpp Surrender 会把 STOC_TEAMMATE_SURRENDER 同时发给发起方与队友；
        // 发起方只是知会（已在等待队友，不再弹窗），未发起的队友才弹出“是否同意投降”确认框
        if (engine.tagSurrenderInitiated) return;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onTeammateSurrenderRequest();
        });
    }

    @Override
    public void onUndoResult(int result, int turn, int currentPlayer, int phase, int chainEvents,
                             int ackRound) {
        // ACK 不进动画闸门（它不是对局消息），直接把回退后的回合/阶段、重放前缀内的
        // 有效发动条数与撤回轮次号 latch 到引擎，由随后的 MSG_RELOAD_FIELD 落地时消费
        //（reload 不带回合号，也不重发 MSG_START）；chainEvents 供发动账本回退、
        // ackRound 供陈旧 ACK 拒收，旧服务端短载荷均为 -1
        Log.i(TAG, "Undo ack: result=" + result + " turn=" + turn + " player=" + currentPlayer
                + " phase=0x" + Integer.toHexString(phase) + " chainEvents=" + chainEvents
                + " round=" + ackRound);
        engine.onUndoAck(result, turn, currentPlayer, phase, chainEvents, ackRound);
    }

    @Override
    public void onUndoState(int canUndo) {
        // 不进动画闸门：它只是提示状态，不改变局面。落到引擎后由宿主驱动撤回图标的闪动，
        // 使「能点」与「点了可能被拒绝」不再靠猜（服务端只在本席位确有动作锚点时才回 1）
        engine.undoAvailable = canUndo != 0;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onUndoStateChanged(engine.undoAvailable);
        });
    }

    @Override
    public void onJoinGame(int lflist, int rule, int mode, int duelRule,
                           int noCheckDeck, int noShuffleDeck,
                           int startLp, int startHand, int drawCount, int timeLimit,
                           int extCaps, int extFlags) {
        // 真正入房成功（对齐 C++ 置 CONNECT_STATE_JOINED）：撤回连接阶段的回执看门狗，此后
        // 宿主据本包才弹出玩家等待界面（连接建好但未入房不得进等待界面）
        engine.notifyJoinAck();
        // 服务端能力位（HostInfo pad 扩展）：支持撤回时在连入方也点亮撤回按钮，
        // 让“谁操作谁撤回”在两台设备对局时同样成立（房主端另经 isHost 保证）
        engine.serverCapsUndo = (extCaps & YGOProtocol.HOST_CAP_UNDO) != 0;
        // bit1：服务端会在询问可能被丢掉时重发（CTOS_ASK_RESEND），看门狗仅在它为真时布防
        engine.serverCapsAskResend = (extCaps & YGOProtocol.HOST_CAP_ASK_RESEND) != 0;
        // bit2：服务端允许对局中掉线的席位带原席位号接回（CTOS_RESUME_GAME），
        // 第三方 gframe 主机不置位，本端对其重连只会重试到超时后按断线收尾
        engine.serverCapsResume = (extCaps & YGOProtocol.HOST_CAP_RESUME) != 0;
        // bit3：服务端会在观战中途入座时主动补发快照，本端无需再索取（onTypeChange 里的闸门）
        engine.serverCapsFieldSnapshot = (extCaps & YGOProtocol.HOST_CAP_FIELD_SNAPSHOT) != 0;
        // Solo mode is encoded in mode bit 4 (0x10). Strip it before storing gameMode so
        // existing comparisons (gameMode==2 for tag / ==MODE_MATCH etc.) keep working.
        engine.soloMode = (mode & 0x10) != 0;
        // pad[2] bit0：纯单人「不自动显示对方卡片信息」（建主方写入、服务端原样回显）：
        // 本局不再两侧手卡恒公开，且服务端已按当前回合方视角下发了遮蔽版消息
        engine.setSoloHideOpponentInfo(
                (extFlags & YGOProtocol.HOST_EXT_FLAG_HIDE_OPPONENT_INFO) != 0);
        int duelModeOnly = mode & 0x0F;
        engine.playerInfos[0].startLp = startLp;
        engine.playerInfos[1].startLp = startLp;
        engine.playerInfos[0].lp = startLp;
        engine.playerInfos[1].lp = startLp;
        engine.maxMatch = (duelModeOnly == YGOProtocol.MODE_MATCH) ? 3 : 1;
        engine.gameMode = duelModeOnly;
        engine.gameRule = rule;
        engine.gameLflist = lflist;
        engine.gameStartLp = startLp;
        engine.gameStartHand = startHand;
        engine.gameDrawCount = drawCount;
        engine.gameTimeLimit = timeLimit;
        engine.gameNoCheckDeck = noCheckDeck;
        engine.gameNoShuffleDeck = noShuffleDeck;
        engine.field.dInfo.timeLimit = timeLimit;
        engine.field.dInfo.startLp = startLp;
        engine.field.dInfo.lp[0] = startLp;
        engine.field.dInfo.lp[1] = startLp;
        // 缓存完整房间信息（含 duelRule 已写入 dInfo），供 PlayerWaitingDialog 就绪后补发
        engine.hasJoinRoomInfoCache = true;
        final int fwdMode = duelModeOnly;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onJoinGame(lflist, rule, fwdMode, duelRule,
                    noCheckDeck, noShuffleDeck,
                    startLp, startHand, drawCount, timeLimit);
        });
        engine.setEngineState(GameEngine.GameState.LOBBY);
    }
}
