package cn.garymb.ygomobile;

import android.util.Log;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;

import cn.garymb.ygomobile.game.deck.DeckEditorManager;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.replay.ReplayMsgMerger;
import cn.garymb.ygomobile.game.select.ShowDialogUtil;
import cn.garymb.ygomobile.render.card.CardChainBadgeHelper;
import cn.garymb.ygomobile.render.spec.SpecEffectOverlay;
import cn.garymb.ygomobile.ui.dialogs.duel.CardDisplayDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;
import cn.garymb.ygomobile.utils.EngineErrorLog;
import ocgcore.enums.DuelPhase;

/** 引擎回调委托类（由 YGOProActivity 按 // === 分栏拆分而来）：承载 GameEngine.EngineListener 全部回调实现，并内聚居中特效覆盖层（SpecEffectOverlay）、阶段文字码与本地玩家显示名解析；决斗结束/录像处理子系统拆入同包 DuelEndReplayHandler。与门面同包，通过包级私有直连 YGOProActivity 的共享状态字段与 UI 编排方法，不引入 Context 对象。 */
class EngineCallbackDelegate implements GameEngine.EngineListener {

    private static final String TAG = "YGONativeGame";

    private final YGOProActivity activity;

    EngineCallbackDelegate(YGOProActivity activity) {
        this.activity = activity;
        this.duelEnd = new DuelEndReplayHandler(activity);
    }

    // === 决斗结束 / 录像处理子系统（拆入 DuelEndReplayHandler，持 activity 反向引用） ===
    final DuelEndReplayHandler duelEnd;

    // === 居中特效覆盖层（随回调内聚于本类） ===
    private SpecEffectOverlay specEffectOverlay;

    // 回合归属（本地视角：0=我方），由 onPhaseChanged/onTurnStarted 维护
    private boolean isMyTurn = false;

    // === EngineListener ===

    @Override
    public void onStateChanged(GameEngine.GameState newState) {
        Log.i(TAG, "State: " + newState);
        switch (newState) {
            case LOBBY:
                duelEnd.duelEndHandling = false;
                // 已通过 PlayerWaitingDialog 显示玩家等待界面时无需处理；否则隐藏主菜单
                if (activity.playerWaitingDialog == null || !activity.playerWaitingDialog.isShowing()) {
                    activity.getMainMenuDialog().hideMainMenu();
                }
                break;
            case DECK_SELECT:
                activity.getDialogUtil().showDeckSelectDialog();
                break;
            case HAND_SELECT:
                activity.enterDuelingUI();
                activity.getDialogUtil().resetRpsResultState();
                activity.getDialogUtil().showHandSelectDialog();
                break;
            case TP_SELECT:
                activity.enterDuelingUI();
                activity.getDialogUtil().showTPSelectDialog();
                break;
            case DUELING:
                // 回放中收到状态切换（防带流录像经实况管线残留路径）：不弹底部行动区/时点按钮，左侧面板保持录像控制条；onStart 已在回放侧拦截 setState，此处为二道防线
                if (activity.engine.replayMode) {
                    duelEnd.pendingReplays.clear();
                    break;
                }
                activity.enterDuelingUI();
                // 新一局开场：上一局残留的居中特效（胜负/投降文字、召唤/发动大图等）与待播队列
                // 一并清掉，不得在新一局里补播上一局的演出（用户反馈：上一局动画未完就投降时，
                // 下一局会先把旧演出播完才开始）
                clearSpecEffectsForNewDuel();
                int selfSeat = activity.engine.getClient().selfType;
                if (selfSeat >= 7) {
                    // 观战者（NETPLAYER_TYPE_OBSERVER）：不显示底部行动区与时点按钮，左侧面板常驻专用观战控制集（跳到当前/切换视角/退出，需求5）（对齐 event_handler.cpp BUTTON_REPLAY_SWAP / BUTTON_LEAVE_GAME 观战分支）
                    activity.cardDetailPanel.showSpectatorControls();
                } else {
                    activity.cardDetailPanel.showBottomActions();
                    // 对齐 duelclient.cpp L912-916：STOC_GAME_START 按 chkDefaultShowChain 初始化时点三态
                    activity.cardDetailPanel.onDuelStarted();
                    // 进入决斗后仅对战玩家显示投降按钮；猜拳/选先后阶段保持隐藏（onGameUIShown 已默认隐藏）；残局恒为我方参战，直接显示
                    activity.cardDetailPanel.setSurrenderVisible(selfSeat >= 0
                            || activity.engine.isSingleMode);
                    // 撤回入口已移到顶部信息条中央回合数下方（iv_undo），进决斗时按当前可撤回状态点亮；能否真的回退由服务端裁决（无锚点 → STOC_UNDO_ACK=DENIED）
                    if (activity.topInfoManager != null) {
                        activity.topInfoManager.setUndoPrompt(activity.engine.isUndoPromptActive());
                    }
                }
                duelEnd.pendingReplays.clear();
                duelEnd.duelEndHandling = false;
                break;
            case SIDING:
                // match 局间进入换 side：上一局仍在显示的局内弹窗（询问/选卡/展示/宣言/选项/知会）是独立窗口，
                // 不随换备卡的卡组编辑器显隐销毁，会浮在编辑器上遮挡操作，故进换 side 界面先全部收口
                if (activity.dialogUtil != null) activity.dialogUtil.dismissOpenGameDialogs();
                YesOrNoDialog.dismissShowingDialogs();
                applySidingScreen();
                break;
            case DUEL_END:
                // 决斗结束：先清除仍在显示的蚂蚁线（选格 mask/选择态列表），再走结算/录像/断开流程，避免结算窗背后残留可选高亮
                activity.fieldCtl.clearSelectionVisuals();
                activity.cardDetailPanel.closeGameButtons();
                duelEnd.duelEndHandling = true;
                if (activity.dialogUtil != null) activity.dialogUtil.dismissOpenGameDialogs();
                // 收尾需要等 MSG 尾段动画播完再弹录像/结算窗：释放可能残留的确认卡片持闸，
                // 否则消息队列永远排不空，等待只能靠 20s 兜底
                if (activity.engine != null) activity.engine.releaseMsgGateForDialog();
                if (duelEnd.resultDialog != null) {
                    duelEnd.resultDialog.dismiss();
                    duelEnd.resultDialog = null;
                }
                // 断开前捕获观战身份（需求4：观战结算前需等所有 msg 对应动画排空）
                duelEnd.duelEndedAsSpectator = activity.engine != null && activity.engine.isSpectator();
                if (activity.engine != null) activity.engine.disconnect();
                // 结算前先置动画排空等待截止（processPendingReplays 轮询至消息队列空闲且无动画在播再弹保存录像 dialog，
                // 超时兜底防卡死；观战积压可刷新截止，对战方按 20s 截止。对齐 gframe：保存流程只在消息队列耗尽后执行）
                duelEnd.animSettleDeadlineMs = System.currentTimeMillis() + DuelEndReplayHandler.ANIM_SETTLE_TIMEOUT_MS;
                // 顺序：先处理通讯发来的录像（保存/取消），全部完成后再弹「决斗结束」对话框
                duelEnd.scheduleReplayProcessing();
                break;
            case DISCONNECTED:
                // 断开通讯同样立即清除残留蚂蚁线（包括早退分支，后续界面切换不依赖选择态高亮）
                activity.fieldCtl.clearSelectionVisuals();
                // 建立连接/入房阶段就失败（尚停在局域网或建主弹窗）：恢复按钮、留在原弹窗并已由
                // 引擎知会弹错，不得再进玩家等待界面、也不得回退到主菜单（用户规格）
                if (activity.onLanJoinAborted()) break;
                if (duelEnd.duelEndHandling) break; // 决斗结束流程已接管返回逻辑，避免重复
                if (duelEnd.suppressDisconnectedReturn) {
                    duelEnd.suppressDisconnectedReturn = false; // 退出入口已接管导航，单次消费
                    break;
                }
                // 重连终止（30s 重连超时；拒绝接入不再走这条路，改为弹知会等点确定后重试）
                // 已由 ConnectionManager#abortResume 送达专属知会（1502）并自行收尾 disconnect()：
                // 本处只做导航，不再叠加同义 toast
                //（单次消费）。导航落到 LanModeDialog 并回显上次的主机/端口/房间密码（用户规格）。
                final boolean lossNotified = activity.engine != null
                        && activity.engine.linkLossNoticeShown;
                if (activity.engine != null) {
                    activity.engine.linkLossNoticeShown = false;
                }
                activity.returnToLanMain(!lossNotified && activity.isGameStarted
                        ? activity.mStringManager.getSystemString(1401, "连接已断开。") : null);
                break;
        }
    }

    /** 进入/重入换 side 界面：打开卡组编辑器，按席位载入“当前对局卡组”再进副卡组替换模式；调用点含首次 SIDING（服务端 CHANGE_SIDE）与 solo 后续席位（DeckEditorViewHost.onSideDeckFinished 本地逐席位投递） */
    void applySidingScreen() {
        GameEngine eng = activity.engine;
        boolean solo = eng != null && eng.soloMode;
        int seat = solo ? eng.soloSideSession : 0;
        // 同一席位的换侧界面已打开且尚未提交（重复的 SIDING 派发）：不重复推进席位，
        // 否则会跳过当前席位、载入下一席位卡组（表现为“卡组不是当前使用的卡组”）
        DeckEditorManager cur = activity.deckEditorManager;
        if (cur != null && cur.isSidingMode() && !cur.isSideSubmitting()) return;
        if (solo) {
            int required = eng.gameMode == 2 ? 4 : 2;
            // 会话计数越界（重复驱动的错位）时不再打开编辑器：否则会在已提交换完的席位上
            // 再次换 side，服务端无空槽位可归位而回 ERRMSG_SIDEERROR
            if (seat < 0 || seat >= required) return;
        }
        activity.showDeckEditorViewForSiding();        // 打开卡组编辑器（换侧入口：不重载上次卡组）
        DeckEditorManager mgr = activity.deckEditorManager;
        if (mgr == null || eng == null) return;
        String path = "";
        if (solo && seat < eng.soloSeatDeckPaths.length && eng.soloSeatDeckPaths[seat] != null) {
            path = eng.soloSeatDeckPaths[seat];
        } else if (!solo) {
            // 非 solo：本局提交的卡组即大厅当前选卡（换卡组会同步写回该设置），仅用于标题/重置元信息
            String lobbyPath = AppsSettings.get().getLastDeckPath();
            if (lobbyPath != null) path = lobbyPath;
        }
        // 以“本场对局卡组快照”为编辑起点：磁盘 ydk 在第 2/3 局之间已不是当前使用的卡组
        //（换侧结果只提交给本局、不落盘），从磁盘重读会让玩家在错误的卡组上换备卡
        boolean loaded = false;
        if (seat >= 0 && seat < eng.matchDecks.length && !eng.matchDecks[seat].isEmpty()) {
            loaded = mgr.loadDeckForSideSwap(eng.matchDecks[seat].main,
                    eng.matchDecks[seat].extra, eng.matchDecks[seat].side, path);
        }
        if (!loaded && solo && !path.isEmpty()) {
            // 兜底：快照缺失或本地卡库解析不全时退回按席位路径读盘（第 1 局开局前两者等价）
            mgr.loadDeckForSideSwap(path);
        }
        mgr.ensureSidingDeckLoaded();                  // 前两者都不可用时退回上次卡组，避免空网格
        mgr.enterSideMode();                           // 记录替换前张数并允许编辑
        if (solo) {
            eng.soloSideSession++;
        }
    }

    /** 抑制下一次 DISCONNECTED 自动 returnToLanMain（由退出等待界面入口在 disconnect 前置位） */
    void suppressNextDisconnectedReturn() {
        duelEnd.suppressNextDisconnectedReturn();
    }

    /** 是否正处于「决斗结束 → 待点确定返回主界面」的收尾流程（弹窗期间旋转须保持决斗 UI 显示） */
    boolean isDuelEndHandling() {
        return duelEnd.isDuelEndHandling();
    }

    @Override
    public void onFieldChanged() {
        // 堆叠自愈先于重绘：对局内任何一次场景变更都可能刚被 UI 切换清过场，
        // 按留存张数把卡组/额外堆叠补回来（与「谁清的场」解耦，见 GameEngine）
        if (activity.engine != null) activity.engine.restoreStartPilesIfPending();
        activity.fieldCtl.invalidate();
        activity.runOnUiThread(() -> {
            activity.topInfoManager.updateCardCountDisplay(activity.engine.getField());
            // 回合数随场面变更直接重取，不再只靠 NEW_TURN/NEW_PHASE 两条回调（观战防漏刷）
            activity.topInfoManager.syncTurnCounter(activity.engine.getField());
            // 堆叠区查看列表弹窗（观战/录像）即时刷新：任何 field 变化后重拉 supplier，将宿主区域最新状态同步到已开着的弹窗（如果有）
            CardDisplayDialog.refreshLiveDialogs();
            // 连锁对象/结束等场面变化同步刷所有在显弹窗的连锁/对象角标（BECOME_TARGET 与
            // CHAIN_END 都经本回调；CHAINED/CHAIN_SOLVING 在引擎侧另直接触发，重复刷新幂等）
            CardChainBadgeHelper.refreshAllVisible();
        });
    }

    @Override
    public void onPlayerInfoUpdated(int player) {
        activity.runOnUiThread(() -> {
            // player 为本地视角索引（0=我方）；playerInfos 已按视角绑定（对战方 STOC_DUEL_START bindViewNames，回放 ReplayPlayer.startSession），tag 模式当前行动者为队友时取其昵称（对齐 drawing.cpp L1036-1049 的 hostname/hostname_tag 分支），观战同样走此路径使 topInfo 显示对战双方名字，缺省回退默认名
            GameField.PlayerField pf = activity.engine.getField().players[player];
            String defaultName = (player == 0) ? Constants.PlayerName : "Opponent";
            String engineName = activity.engine.displayName(player);
            String name = (engineName == null || engineName.isEmpty()) ? defaultName : engineName;
            activity.topInfoManager.setPlayerDisplay(player, name, String.valueOf(pf.lp));
            activity.topInfoManager.updateLpBars(activity.engine.getField());
            activity.topInfoManager.updateCardCountDisplay(activity.engine.getField());
            // LP 变化后重算场景 BGM（胜负未定时按双方 LP 差判定 优势/劣势/决斗，对齐 Game::playBGM 的 dInfo.lp 比较分支）
            activity.updateBGM();
        });
    }

    @Override
    public void onPhaseChanged(int phase) {
        activity.runOnUiThread(() -> {
            isMyTurn = (activity.engine.getField().currentPlayer == 0);
            activity.topInfoManager.updateTurn(activity.engine.getField().turnCount, isMyTurn);
            activity.fieldCtl.updateActionButtonsForPhase(phase, isMyTurn);
            // case 101：阶段文字跟随通讯切换（DuelPhase → showcardcode 4~9）；回放快进重排期间丢弃（不入 SpecEffectOverlay 队列，避免占用统一动画屏障）
            int textCode = phaseTextCode(phase);
            if (textCode > 0 && !activity.engine.replaySkip) specEffect().showText(textCode);
        });
    }

    /** MSG_NEW_TURN（对齐 duelclient.cpp L2865-2877）：回合方切换的第一时间同步 LPBarFrame 彩色/灰色（drawing.cpp L996-1003），并显示左侧面板的三个时点按钮、刷新其按下态 */
    @Override
    public void onTurnStarted(int player) {
        activity.runOnUiThread(() -> {
            // player 为本地视角索引（GameEngine.onNewTurn 已做 localPlayer 转换）：0=我方回合
            isMyTurn = (player == 0);
            activity.topInfoManager.updateTurn(activity.engine.getField().turnCount, isMyTurn);
            // 回放：MSG_NEW_TURN 同样经实况管线投递到此处，但时点按钮只属于真实对局；回放左侧面板常驻的是录像控制条（底部行动区未显示时子按钮不可见，此处直接不置 VISIBLE 以免带流回放/后续场景露出时点按钮）
            if (activity.engine.replayMode) return;
            // 观战者：时点三键属于对战玩家（观战控制面板为左侧「切换视角/退出」，见 showSpectatorControls），不点亮；视角交换后本回调重刷回合方高亮亦经此拦截
            if (activity.engine.getClient().selfType >= 7) return;
            if (activity.cardDetailPanel != null) activity.cardDetailPanel.showChainButtons();
        });
    }

    @Override
    public void onChatReceived(int playerType, String message) {
        // 决斗中的聊天/观战发言以 0xF1 伪帧录入当前 MSG 段（回放模式与决斗外场景自动丢弃，见 GameEngine::recordChatFrame），保存录像时随 V2 尾段并入 yrp，无引擎回放按时间线重现；libygo 不读尾段，兼容性不受影响
        GameEngine eng = activity.engine;
        if (eng != null) eng.recordChatFrame(playerType, message);
        // 观战发言（协议 11-19 观战编号，以及观战者本机收到的观战座 7/隐藏名 10 中继）不排动画
        // 消息队列：观战端整条消息链常被动画闸门一段段持住、队列长期积压，聊天消息排到队尾后要等
        // 所有积压消息播完才上屏——观感就是「观战时聊天弹幕从不出现」（用户反馈）。观战发言与
        // 场面时序无关，直接上屏；系统/引擎下发的召唤台词（8/9）仍按下方原逻辑排队，不得抢在
        // 召唤动画前弹出。
        boolean observerChat = (playerType >= 11 && playerType <= 19)
                || ((playerType == 7 || playerType == 10)
                && eng != null && eng.isSpectator());
        // 串行化判据不能只看 inDuel：它要到 MSG_START 真正「派发」时才置真（STOC_DUEL_START 反而先把它写假），
        // 而观战端整条消息链常被动画闸门一段段持住、开局与局间的队列里常存积压——这段窗口内到达的聊天
        //（含服务端下发的召唤/特召系统弹幕）会绕过串行链在主线程即时上屏，抢在尚未派发的召唤动画
        // 前面出现，看上去就是「还没上场的怪兽的召唤词提前弹了」（用户反馈）。
        // 补的条件只取「队列里还有存量」这一条：队列空时即时与排队等价，而积压中的窗口靠 hasPendingMsgs
        // 兜住（开局那一串消息里 duelStarted 已为真、inDuel 未真的那一拍队列也必然非空）。刻意不把
        // duelStarted/siding 也纳进来：局间队列已排空时本就该即时显示，而新一局的 STOC_DUEL_START 会经
        // prepareNewDuel 把 pendingMsgs 整段丢掉——把一条局间聊天压进那条会被硬清的队列，
        // 会让它从此永不显示（聊天没有重放机会，不同于可重建的场面消息）。
        if (eng != null && !eng.replayMode && !observerChat && (eng.inDuel || eng.hasPendingMsgs())) {
            // 对齐 C++：StocChat 与引擎消息在同一条“被动画阻塞”的串行链上（duelclient.cpp ClientAnalyze
            // 在 WaitFrameSignal 期间阻塞整条消息线程，STOC_CHAT 自然排在当前动画之后上屏）。
            // 原先在主线程即时 append，没有积压时（如人机先攻首回合）台词会抢在对应操作动画前面
            // 出现；改走消息队列后，队列里的动作消息播完动画才轮到聊天，观感与 C++ 一致。
            eng.postOnMsgQueue(() -> activity.fieldCtl.appendChat(playerType, message));
            return;
        }
        activity.runOnUiThread(() -> activity.fieldCtl.appendChat(playerType, message));
    }

    /** 回放 rewind 重排（上一步/从头重放）：聊天随消息流重新流入，先清空现有显示防重复 */
    @Override
    public void onReplayChatReset() {
        activity.runOnUiThread(() -> activity.fieldCtl.clearChatMessages());
    }

    /**
     * 引擎脚本日志（对齐 gframe Game::AddDebugMsg / errorlog，gameConf.enable_log = 3）：
     * ① 追加写 error.log（带时间戳，与崩溃日志同目录的 ygocore/log/error.log）；
     * ② 以「[Script Error]」上屏（chat type 9，绕过通讯侧「停用聊天/屏蔽观战」门控）。
     * 来源为 ocgcore 在 process() 中的脚本报错回调（如 Lua 运行时错误、卡数据缺失）。
     */
    @Override
    public void onScriptLog(String message) {
        EngineErrorLog.append(message);
        activity.runOnUiThread(() -> {
            if (activity.fieldCtl != null) activity.fieldCtl.appendScriptLog(message);
        });
    }

    /** 录像打开即全部可见：聊天时间线全部帧体一次性预载入消息记录·聊天tab（解析/格式化在 FieldChatBoard 主线程完成） */
    @Override
    public void onReplayChatPreload(List<byte[]> chatBodies) {
        activity.runOnUiThread(() -> activity.fieldCtl.preloadReplayChat(chatBodies));
    }

    /** 回放 rewind 重排（上一步/从头重放）渲染冻结屏障：hold=true 冻结 GL 渲染（从 MSG_START 重算落点权威态期间保留当前帧不上屏，避免中间态闪烁）并同步抑制居中特效覆盖层——覆盖层是独立 PopupWindow 不受 GL 冻结影响，置位即停当前大图/文字、清待播队列并拒新入队（弹幕/聊天行不受影响）；hold=false 解除冻结恢复逐帧驱动，并通知引擎特效已空闲，避免统一动画屏障继续等待被掐掉的动画而拖住落点排空。转主线程透传到渲染视图与覆盖层。 */
    @Override
    public void onReplayRenderHold(boolean hold) {
        activity.runOnUiThread(() -> {
            if (activity.fieldCtl != null) activity.fieldCtl.setRenderHold(hold);
            if (specEffectOverlay != null) {
                specEffectOverlay.setSuppressed(hold);
                if (!hold && activity.engine != null) activity.engine.notifySpecEffectIdle();
            }
        });
    }

    /** 观战/录像切换视角：与 gametopinfo 昵称左右对调同步，把双方聊天内容也左右对调 */
    @Override
    public void onViewpointSwapped() {
        activity.runOnUiThread(() -> activity.fieldCtl.swapChatSides());
    }

    /** 服务端可撤回状态变更（STOC_UNDO_STATE）：驱动顶部回合数下方 ic_undo 的闪动发光，与房间能力（isHost / serverCapsUndo）、非残局、非回放一并判定，避免观战与回放误亮 */
    @Override
    public void onUndoStateChanged(boolean available) {
        activity.runOnUiThread(() -> {
            if (activity.topInfoManager != null)
                activity.topInfoManager.setUndoPrompt(available
                        && activity.engine != null && activity.engine.isUndoPromptActive());
        });
    }

    /** 局域网撤回被服务端接受（STOC_UNDO_ACK = OK/REBUILT）：被撤回的那条询问已不存在，服务端接下来会下发 MSG_RELOAD_FIELD + 各区域 refresh + 重新挂回回退点的询问；本方法由 GameEngine.onUndoAck 在主线程同步调用（严格早于重同步那一批包的派发），此处先把仍在显示的询问/选择弹窗、选择态蚂蚁线与进行中的交互会话关掉，避免旧询问的应答（点击、选格、连锁索引）打到回退后的新局面上 */
    @Override
    public void onUndoResync() {
        // 撤回被接受：点击撤回时即时隐藏的询问弹窗快照作废——被撤销的询问已不存在，服务端重同步后会重新挂回回退点的询问并弹窗，旧窗不得再恢复
        activity.clearUndoHiddenDialogs();
        activity.runOnUiThread(activity::closeDuelUiForUndo);
    }

    /** 撤回被服务端拒绝（STOC_UNDO_ACK = DENIED）：待答询问仍是回退前那一条；屏障期间丢弃过应答时询问已按新询问重新派发显示（restorePendingQuestionUi），旧快照必须作废，未丢弃时恢复点击撤回瞬间隐藏的询问弹窗，否则询问永久不可见无法应答 */
    @Override
    public void onUndoDenied(boolean questionRedelivered) {
        activity.runOnUiThread(() -> {
            if (questionRedelivered) {
                activity.clearUndoHiddenDialogs();
                return;
            }
            // 点击撤回瞬间已把询问窗之外的选卡/确认/选项/宣言/表示形式窗按同一口径收口
            //（用户规格：这些窗的按钮已被应答屏障吞掉，留着只会遮挡回退后的新局面）；这类窗
            // 没有可原地恢复的实例快照，被拒时只能按留存的最近询问快照重派发，由同一组静态
            // 工厂重建那张待答窗；重派发成功即作废询问窗旧快照（否则同一条询问叠出两个窗），
            // 无快照可重派发时退回恢复询问窗旧实例，避免待答询问永久不可见。
            // isQuestionPending 为双重闸门：收口过应答窗却已无待答询问（罕见的交错时序）时
            // 不重派发，以免把已答完的旧询问弹回界面造成误答
            if (activity.consumeUndoClosedQuestionDialog()
                    && activity.engine != null && activity.engine.isQuestionPending()
                    && activity.engine.restorePendingQuestionUi()) {
                activity.clearUndoHiddenDialogs();
                return;
            }
            activity.restoreUndoHiddenDialogs();
        });
    }

    /** 撤回入口显示态的延时补算（评审 Critical 配套）：显示态已与 1s 发出闸门解耦，若补算
     *  重算仍为假（其余判定未落定）且最小发出间隔仍在计时，按剩余时间到点后再算一次，
     *  保证 ic_undo 不会因窗口内评估为假而熄灭后无人点亮（INVISIBLE 图标不吃触摸）。
     *  用方法引用而非 lambda 作字段初始化：activity 是构造器才赋值的 blank final，
     *  初始化器里 lambda 体内直接读取会触发「might not have been initialized」确定赋值告警，
     *  方法引用只绑定 this，字段读取推迟到运行期 */
    private final Runnable undoPromptRecheck = this::recheckUndoPrompt;

    /** {@link #undoPromptRecheck} 的实体：到点重算 ic_undo 显示态（引擎已销毁/非可撤场景静默跳过） */
    private void recheckUndoPrompt() {
        if (activity.engine == null || !activity.engine.canUndo()
                || activity.topInfoManager == null) return;
        activity.topInfoManager.setUndoPrompt(activity.engine.isUndoPromptActive());
    }

    @Override
    public void onSelectRequired(int selectType, ByteBuffer data) {
        // 询问代次推进（撤回应答屏障的唯一放行点）：必须在投给 UI 之前同步执行；撤回布防记下的是「被撤销的那次询问」的代次，唯有本次新询问把代次推过屏障下界，界面上的选择/命令应答才会重新发往服务端；屏障只压住新询问到达之前那一段
        if (activity.engine != null) activity.engine.onQuestionDispatched();
        // 本行就是撤回应答屏障的放行点，而服务端把 STOC_UNDO_STATE 发在重挂询问之前——那一波
        // 评估时重同步尚未落地，准入必为假；此处补一次重算，撤回成功后的「再撤一次」入口
        // 才会亮出来（连续撤回的可见入口）
        if (activity.engine != null && activity.engine.canUndo()) {
            activity.runOnUiThread(() -> {
                if (activity.topInfoManager != null) {
                    boolean undoActive = activity.engine.isUndoPromptActive();
                    activity.topInfoManager.setUndoPrompt(undoActive);
                    // 评审 Critical：若仍为假且 1s 最小间隔仍在计时，按剩余时间调度一次补算
                    activity.engine.mainHandler.removeCallbacks(undoPromptRecheck);
                    if (!undoActive) {
                        long wait = activity.engine.undoSendIntervalRemainingMs();
                        if (wait > 0L) {
                            activity.engine.mainHandler.postDelayed(undoPromptRecheck, wait + 50L);
                        }
                    }
                }
            });
        }
        activity.runOnUiThread(() -> {
            // 结束阶段按钮仅在通讯允许进入 EP 时点亮：空闲指令(11)/战斗指令(10) 且通讯 toEP 字节为真
            // （强制攻击/禁止EP 时 core.to_ep=0）；其余请求一律隐藏。不按 toEP 收口会使强制攻击时
            // EP 仍显示，点击发出非法应答并被 MSG_RETRY 重问，频繁点击会耗尽快照重放次数致指令按钮不再重建
            boolean epAllowed = (selectType == 10 || selectType == 11)
                    && activity.engine != null && activity.engine.showEP;
            activity.fieldCtl.setEpButtonAllowed(epAllowed);
            activity.cardDetailPanel.setSelectType(selectType);
            ShowDialogUtil showDialogUtil = activity.getDialogUtil();
            switch (selectType) {
                case 0:
                    showDialogUtil.showHandSelectDialog();
                    break;
                case 1:
                    showDialogUtil.showTPSelectDialog();
                    break;
                case 10:
                    showDialogUtil.showBattleCmdDialog(data);
                    break;
                case 11:
                    showDialogUtil.showIdleCmdDialog(data);
                    break;
                case 12:
                    showDialogUtil.showEffectYnDialog(data);
                    break;
                case 13:
                    showDialogUtil.showYesNoDialog(data);
                    break;
                case 14:
                    showDialogUtil.showOptionDialog(data);
                    break;
                case 15:
                    showDialogUtil.showCardSelectDialog(data);
                    break;
                case 16:
                    showDialogUtil.showChainSelectDialog(data);
                    break;
                case 18:
                    // 对齐 gframe MSG_SELECT_PLACE：先按 chkMAutoPos/chkSTAutoPos 尝试自动放置，失败再弹选择框
                    if (!activity.fieldCtl.tryAutoPlaceSelect()) {
                        showDialogUtil.showPlaceSelectDialog(false);
                    }
                    break;
                case 19:
                    showDialogUtil.showPositionSelectDialog(data);
                    break;
                case 20:
                    showDialogUtil.showTributeSelectDialog(data);
                    break;
                case 21:
                    showDialogUtil.showSortChainDialog(data);
                    break;
                case 22:
                    showDialogUtil.showCounterSelectDialog(data);
                    break;
                case 23:
                    showDialogUtil.showSumSelectDialog(data);
                    break;
                case 24:
                    showDialogUtil.showPlaceSelectDialog(true);
                    break;
                case 25:
                    showDialogUtil.showSortCardDialog(data);
                    break;
                case 26:
                    showDialogUtil.showUnselectCardDialog(data);
                    break;
                case 27:
                    showDialogUtil.showConfirmCardsDialog(data);
                    break;
                case 132:
                    // MSG_ROCK_PAPER_SCISSORS：决斗中脚本猜拳（duelclient.cpp L3973-3980 弹 wHand），
                    // 应答为 CTOS_RESPONSE int32；与 switch 开头的两个握手层入口（0=STOC_SELECT_HAND、
                    // 1=STOC_SELECT_TP）走的是不同弹窗与不同协议，不可归并
                    showDialogUtil.showInDuelRpsDialog();
                    break;
                case 140:
                    showDialogUtil.showAnnounceRaceDialog(data);
                    break;
                case 141:
                    showDialogUtil.showAnnounceAttribDialog(data);
                    break;
                case 142:
                    showDialogUtil.showAnnounceCardDialog(data);
                    break;
                case 143:
                    showDialogUtil.showAnnounceNumberDialog(data);
                    break;
                default:
                    Log.w(TAG, "Unhandled select type: " + selectType);
                    break;
            }
        });
    }

    @Override
    public void onResponseSent() {
        // 对齐 duelclient.cpp DuelClient::SendResponse L4507-4520：主阶(11)/战斗(10)指令的
        // 应答一发出即收起 BP/M2、EP 与洗切按钮，发动效果/连锁期间不再残留显示；
        // 询问类型在发出应答的当前时刻读取（与 C++ 按 curMsg 同步判定同构），后续
        // 按钮重点亮只能由下一条指令通讯或阶段切换触发
        final int selectType = activity.getCurrentSelectType();
        if (selectType != 10 && selectType != 11) return;
        activity.runOnUiThread(() -> {
            if (activity.fieldCtl != null) activity.fieldCtl.onCommandResponded(selectType);
        });
    }

    @Override
    public void onDuelResult(int winner, int reason) {
        activity.topInfoManager.stopTimer();
        // MSG_WIN 结算即清除场上所有蚂蚁线高亮（选择态列表 + 格子 mask），胜负文字/结算窗照常展示；多局制下一局结束时也不残留上局高亮
        activity.runOnUiThread(() -> activity.fieldCtl.clearSelectionVisuals());
        // 观战「跳到当前」瞬间排空期间：丢弃各局胜负文字覆盖与胜负 BGM 覆盖（对齐其他动画回调的 replaySkip 抑制），多局制下不逐局回显 you win/you lose，直接落位到当前最终局面
        if (activity.engine != null && activity.engine.replaySkip) return;
        activity.runOnUiThread(() -> {
            // 纯单人（solo）下胜负归属按“当前视角的我方”算，不能走 isSelfSide 的 solo 恒真短路：
            // 该短路是为“两侧都是同一人、卡片恒可点”设计的，用在胜负文字上会把任何一局都说成
            // YOU WIN，且把败者名字写成非行动侧（displayName(1)）——而投降判定的败方正是当回合方
            //（服务端 ServerDuelBase.surrender 按 liveTurnPlayer 取席位）。solo 每回合都把当回合方
            // 翻到视角下方（localPlayer==0，见 DuelEventHandlerBase.onNewTurn 的 solo 分支），
            // 故按胜者席位换算视角即可：行动侧胜=YOU WIN、行动侧负=YOU LOSE，败者名取视角下方那侧
            boolean selfWon = winner != 2 && (activity.engine.soloMode
                    ? activity.engine.localPlayer(winner & 1) == 0
                    : activity.engine.isSelfSide(winner));
            int code = winner == 2 ? SpecEffectOverlay.TEXT_DRAW_GAME
                    : (selfWon ? SpecEffectOverlay.TEXT_YOU_WIN
                       : SpecEffectOverlay.TEXT_YOU_LOSE);
            // 对齐 duelclient.cpp MSG_WIN："[X] 原因" 前缀里的 X 是【败方】昵称（duelclient.cpp STOC_DUEL_START：hostname=我方 self、clientname=对方；LocalPlayer(winner)==0 即我方胜 → 用 clientname(对方=败者)；否则我方负 → 用 hostname(我方=败者)）；之前误传胜者名，后攻时表现为一胜一负名字对调，playerDisplayName(0)=我方、(1)=对方
            String vicName = (winner == 2) ? null
                    : playerDisplayName(selfWon ? 1 : 0);
            specEffect().showWinText(code, reason, vicName);

            // BGM 切至胜负场景（对齐 Game::playBGM 的 dInfo.isFinished && showcardcode==1/2/3）；平局（winner==2）不改场景，仍按决斗处理；观战不设胜负覆盖：观战者无「我方胜/负」语义，BGM 继续按 LP 差切优势/劣势/决斗曲（是否随场景切歌由 chkSwitchBGM 在 SoundManager 层控制）
            if (winner != 2 && !activity.engine.isSpectator()) activity.setBgmDuelResult(selfWon);
        });
    }

    /** 取本地视角玩家（0=我方，1=对方）的显示名，复用 onPlayerInfoUpdated 的座位映射逻辑，用于 MSG_WIN 胜利说明的 "[败者名] 原因" 前缀（对齐 duelclient.cpp L1586-1599） */
    private String playerDisplayName(int localIndex) {
        String defaultName = (localIndex == 0) ? Constants.PlayerName : "Opponent";
        // 统一走视角绑定的显示名（含 tag 队友切换与观战名字），空回退默认
        String name = activity.engine.displayName(localIndex);
        return (name == null || name.isEmpty()) ? defaultName : name;
    }

    /** tag 模式队友请求投降（对齐 STOC_TEAMMATE_SURRENDER + sysString 1355）：弹出询问框，本方同意后再次发送 CTOS_SURRENDER，服务器（tag_duel.cpp Surrender）检测到双方均投降才会判定 MSG_WIN */
    @Override
    public void onTeammateSurrenderRequest() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        YesOrNoDialog dialog = new YesOrNoDialog(activity);
        dialog.setMessage(activity.mStringManager.getSystemString(1355, "投降(1/2)"))
                .setType(YesOrNoDialog.TYPE_YES_NO)
                .setPositiveButtonText(activity.mStringManager.getSystemString(1213, "是"))
                .setNegativeButtonText(activity.mStringManager.getSystemString(1214, "否"))
                .setPositiveButton(v -> {
                    if (activity.engine != null) activity.engine.sendSurrender();
                })
                .setNegativeButton(v -> { /* 拒绝：保持对局，双方未全部同意，服务器不会判定投降 */ })
                .setCenterInView(activity.layoutGameRight)
                .setCancelable(false);
        dialog.show();
    }

    @Override
    public void onHintMessage(String hint) {
        activity.runOnUiThread(() -> activity.fieldCtl.showHint(hint, 2000));
    }

    /** MSG_HINT 居中消息文本动画（对齐 duelclient.cpp L1463-1521 的 wACMessage 弹出）：将宣言文本交 SpecEffectOverlay.showActionMessage 在 layout_game_right 中央以 12sp 小字 + 展开动画展示 40 帧（不再走阶段文字 EFFECT_TEXT 的大字横向划过）；回放快进重排期间丢弃（不占用统一动画屏障） */
    @Override
    public void onActionMessage(String text) {
        if (activity.engine != null && activity.engine.replaySkip) return; // 回放快进：丢弃居中消息文本
        if (text == null || text.isEmpty()) return;
        activity.runOnUiThread(() -> specEffect().showActionMessage(text));
    }

    @Override
    public void onDuelHint(String hint) {
        activity.runOnUiThread(() -> activity.fieldCtl.showDuelHint(hint));
    }

    @Override
    public void onDuelHintHide() {
        activity.runOnUiThread(() -> activity.fieldCtl.hideDuelHint());
    }

    /**
     * 知会消息（对齐 C++ Game::addMessageBox 与 HINT_MESSAGE 弹的 wMessage：正文 + 「确定」键，
     * 弹出时响 INFO 音效）：MSG_SHOW_HINT、自定义消息与连接/卡组错误等经引擎 listener 送达；
     * 旧实现在本层无接手方（GameEngine.EngineListener 的默认空实现），知会整条丢失。
     */
    @Override
    public void onNoticeMessage(String msg) {
        activity.runOnUiThread(() -> YesOrNoDialog.showMessageDialog(activity, msg));
    }

    /**
     * 带收口回调的知会（用户新规格：主机拒绝接入后，重试要等玩家点「确定」关掉本窗才做）：
     * 回调由 {@link YesOrNoDialog#showMessageDialog} 在 dismiss 时统一跑（覆盖点确定与窗被顶替
     * 收口两条路径，不会把重连挂在暂停态）。
     */
    @Override
    public void onNoticeMessage(String msg, Runnable onDismissed) {
        activity.runOnUiThread(() -> YesOrNoDialog.showMessageDialog(activity, msg, onDismissed));
    }

    @Override
    public void onReplayData(byte[] data) {
        Log.i(TAG, "Replay data received, size=" + data.length);
        // 双兼容合并（读包线程顺序保证：本局全部 MSG 帧先于 STOC_REPLAY 入队）：取最早已完结的逐局录制段 FIFO 配对，把引擎 MSG 尾段并入原录像字节，产物 libygo（ocgcore+script 重跑）与 MsgStreamReplaySource（无引擎）均可播放；无本地段/已是 V2/合并失败时原样返回（见 ReplayMsgMerger）；客机/观战身份下逐局段是服务端遮蔽视角（对方暗区零码），置 GUEST_VIEW 位使回放侧优先引擎重跑恢复全量信息（公开双方手卡），无引擎时退回按流播放
        final byte[] merged = ReplayMsgMerger.appendMsgFrames(data,
                activity.engine != null ? activity.engine.takeRecordedMsgSegment()
                        : Collections.emptyList(),
                activity.engine != null && !activity.engine.isHost);
        activity.runOnUiThread(() -> {
            duelEnd.pendingReplays.add(merged);
            // 决斗结束流程中通讯仍在补发录像：重置等待窗口，确保队列收全后再开始处理
            if (duelEnd.duelEndHandling) {
                duelEnd.scheduleReplayProcessing();
            }
        });
    }

    @Override
    public void onTimeLimitUpdate(int player, int leftTime) {
        activity.runOnUiThread(() -> activity.topInfoManager.onTimeLimitUpdate(player, leftTime, activity.engine.getGameTimeLimit()));
    }

    /**
     * 对局内链路状态（断线重连，用户规格）：该侧席位正在重连时在其头像上叠转圈 + 半透黑底。
     * side 已由 {@code ConnectionManager} 按本地视角换算（0=我方含 tag 队友、1=对方），
     * 本端只负责把指示送到顶部信息条。
     */
    @Override
    public void onLinkStateChanged(int side, boolean lost) {
        activity.runOnUiThread(() -> {
            if (activity.topInfoManager != null) activity.topInfoManager.setLinkState(side, lost);
        });
    }

    @Override
    public void onChainAnimation(int code, int controler, int location, int sequence) {
        if (activity.engine != null && activity.engine.replaySkip) return; // 回放快进：丢弃发动大图
        activity.runOnUiThread(() -> {
            activity.fieldCtl.selectCardWithAutoClear(controler, location, sequence, 1500);
            specEffect().showActivate(code);          // case 1：发动卡片大图
        });
    }

    @Override
    public void onSummonAnimation(int code, int summonType) {
        if (activity.engine != null && activity.engine.replaySkip) return; // 回放快进：丢弃召唤大图
        activity.runOnUiThread(() -> {
            if (summonType == GameEngine.SUMMON_SPECIAL) {
                specEffect().showSpecialSummon(code); // case 5：特殊召唤，放大 + 淡入
            } else if (summonType == GameEngine.SUMMON_FLIP) {
                specEffect().showFlipSummon(code);    // case 7：反转召唤，先场地翻面 11 帧再大图 30 帧 + 净场 11 帧
            } else {
                specEffect().showSummon(code);        // case 7：通常召唤，大图 30 帧 + 净场 11 帧
            }
        });
    }

    @Override
    public void onNegatedAnimation(int code) {
        if (activity.engine != null && activity.engine.replaySkip) return; // 回放快进：丢弃无效大图
        // case 3：效果无效（破坏被无效即"不会被破坏"），居中卡片 + 无效图标
        activity.runOnUiThread(() -> specEffect().showNegated(code));
    }

    /**
     * case 6：回合计数（MSG_CARD_HINT CHINT_TURN，对齐 duelclient.cpp L4116-4130）。
     * 渲染器早就存在但一直没人接得上：旧 onCardHint 只处理 CHINT_DESC_*，导致终焉倒计时、
     * 光之护封剑、波动加农炮一类卡的计数完全没有表现。数字格序 = 回合数-1
     *（number.png 为 1~20 的 5×4 图集，drawing.cpp L1399 直接以 showcardp 取格）；开播即由
     * 覆盖层精确持 30 帧消息闸，大图 16 帧放大 + 定格至第 30 帧同步收回，与 C++ WaitFrameSignal(30) 同长。
     * <p>code/count 的早退只是防御兼重复：无卡面（遮蔽/里侧卡）与计数非正的情形已由
     * {@code DuelEventHandler.showTurnCounterAnimation} 改走定时屏障——C++ 不查 code，
     * 无图也照等 30 帧（drawing.cpp showimg==NULL 即 return），本端相应地不丢这段时间。
     */
    @Override
    public void onTurnCounterAnimation(int code, int count) {
        if (activity.engine != null && activity.engine.replaySkip) return; // 回放快进：丢弃计数大图
        if (code == 0 || count <= 0) return;
        activity.runOnUiThread(() -> specEffect().showCounter(code, count - 1));
    }

    /** MSG_HINT 的 HINT_EFFECT/HINT_CARD（duelclient.cpp L1473-1478 / L1522-1527）：showcard=1 卡片大图揭幕（showActivate），回放快进期间丢弃 */
    @Override
    public void onCardHintAnimation(int code) {
        if (activity.engine != null && activity.engine.replaySkip) return;
        if (code <= 0) return;
        activity.runOnUiThread(() -> specEffect().showActivate(code));
    }

    /** MSG_START 开局「Duel Start」阶段文字（duelclient.cpp L1621-1626，case 101 showcardcode=11）；回放快进期间丢弃 */
    @Override
    public void onDuelStartAnimation() {
        if (activity.engine != null && activity.engine.replaySkip) return;
        activity.runOnUiThread(() -> specEffect().showText(SpecEffectOverlay.TEXT_DUEL_START));
    }

    /** MSG_NEW_TURN 回合切换「Next Players Turn」阶段文字（duelclient.cpp L2887-2894，case 101 showcardcode=10）；回放快进期间丢弃 */
    @Override
    public void onTurnTextAnimation() {
        if (activity.engine != null && activity.engine.replaySkip) return;
        activity.runOnUiThread(() -> specEffect().showText(SpecEffectOverlay.TEXT_NEXT_TURN));
    }

    @Override
    public boolean isSpecEffectBusy() {
        // 统一动画屏障的特效侧查询：直接读字段（不用 specEffect() 以免按需创建），覆盖层未创建即视为空闲，供 GameEngine 判断居中特效是否仍在播放
        return specEffectOverlay != null && specEffectOverlay.isBusy();
    }

    @Override
    public void onHandResult(int myHand, int oppHand) {
        activity.runOnUiThread(() -> activity.getDialogUtil().onHandResult(myHand, oppHand));
    }

    @Override
    public void onDuelRpsResult(int myHand, int oppHand) {
        // MSG_HAND_RES(133)：走居中特效层的 drawspec case 100 渲染器（与 C++ drawing.cpp L1423-1433
        // 同一入口）。不另起一套 RPSDialog 动画：开播即由覆盖层持 60 帧消息闸，复现 C++ WaitFrameSignal(60)
        // 的消息等待，而手势视觉在屏 60 帧播完；回放渲染冻结期的 setSuppressed(true) 会直接拒新请求，
        // 与 C++ 的 isReplaySkiping 早退同一效果。手势取本方视角的 1/2/3（与 RPSDialog.HAND_* 同值）。
        activity.runOnUiThread(() -> specEffect().showRpsResult(myHand, oppHand));
    }

    // === 玩家等待界面转发（引擎回调 → playerWaitingDialog.handleXxx） ===

    @Override
    public void onPlayerEnter(String name, int pos) {
        activity.runOnUiThread(() -> {
            if (activity.playerWaitingDialog != null) activity.playerWaitingDialog.handlePlayerEnter(name, pos);
        });
    }

    @Override
    public void onPlayerChange(int status) {
        activity.runOnUiThread(() -> {
            if (activity.playerWaitingDialog != null) activity.playerWaitingDialog.handlePlayerChange(status);
        });
    }

    @Override
    public void onWatchChange(int watchCount) {
        activity.runOnUiThread(() -> {
            if (activity.playerWaitingDialog != null) activity.playerWaitingDialog.handleWatchChange(watchCount);
        });
    }

    @Override
    public void onJoinGame(int lflist, int rule, int mode, int duelRule,
                           int noCheckDeck, int noShuffleDeck,
                           int startLp, int startHand, int drawCount, int timeLimit) {
        // 用户规格（对齐 gframe Handle_STOC_JOIN_GAME 才 ShowElement(wHostPrepare)）：收到服务端
        // 入房回执才弹出玩家等待界面；发起连接当拍不再预弹，失败时因此也不会闪现等待界面
        activity.onRoomJoinAck();
        // 对齐 gframe duelclient.cpp L737：STOC_JOIN_GAME 到达即写入 duel_rule/start_lp，早于 MSG_START（猜拳之前），
        // 让场地底图（field2/field3）与格子布局按 rule 提前分流。必须走 setDuelRule：
        // 卡片落点取的是静态镜像 GameField.sDuelRule，直接写 dInfo 会让底图与落点分叉到 MSG_START 才一致
        activity.engine.field.setDuelRule(duelRule);
        activity.engine.field.dInfo.startLp = startLp;
        activity.runOnUiThread(() -> {
            if (activity.playerWaitingDialog != null)
                activity.playerWaitingDialog.handleJoinGame(lflist, rule, mode, duelRule,
                        noCheckDeck, noShuffleDeck, startLp, startHand, drawCount, timeLimit);
        });
    }

    @Override
    public void onTypeChange(int type) {
        activity.runOnUiThread(() -> {
            if (activity.playerWaitingDialog != null) {
                boolean isTag = activity.engine.getGameMode() == 2;
                activity.playerWaitingDialog.handleTypeChange(type, isTag);
            }
        });
    }

    @Override
    public void onDeckError(int errorType, int cardCode) {
        activity.runOnUiThread(() -> {
            if (activity.playerWaitingDialog != null)
                activity.playerWaitingDialog.handleDeckError(errorType, cardCode);
        });
    }

    /**
     * 回放结束：用阶段文字（case 101）显示胜负 + 胜利原因（供门面 public showReplayResult 转发）。
     * <p>胜负归属按「当前视角的我方」判定，与 duelclient.cpp MSG_WIN 的 {@code LocalPlayer(player) == 0}
     * 同构，也与正常决斗/观战的 {@link #onDuelResult} 同口径：录像默认以录制者为视角 0
     *（ReplayPlayer.startSession 恒置 duelIsFirst=true），但界面「切换视角」按钮会翻转视角侧
     *（ReplayPlayer.performSwapField 翻 duelIsFirst 并对调名字/LP），此时胜者席位与视角侧不再相等。
     * 旧写法按 {@code winner == 0} 恒判 YOU WIN，于是切换视角后「视角下方那侧输了」也被说成
     * YOU WIN（用户反馈：录像里 YOU LOSE 经常不显示，总是只显示 YOU WIN）。
     * winner==2 为平局（ocgcore PLAYER_NONE），winner&lt;0 表示回放自然播毕（无 MSG_WIN 判定）不显示胜负文字。
     * <p>胜利说明的「[X] 原因」前缀取【败方】昵称（对齐 duelclient.cpp L1593-1600：我方胜时取
     * clientname=对方=败者，我方负时取 hostname=我方=败者），不再由调用方传入胜者名。
     */
    void showReplayResult(int winner, int reason) {
        // 引擎已释放（Activity 销毁中）时无视角可换算，也不再弹胜负文字
        if (winner < 0 || activity.engine == null) return;
        boolean selfWon = winner != 2 && activity.engine.localPlayer(winner & 1) == 0;
        int code = winner == 2 ? SpecEffectOverlay.TEXT_DRAW_GAME
                : (selfWon ? SpecEffectOverlay.TEXT_YOU_WIN
                   : SpecEffectOverlay.TEXT_YOU_LOSE);
        String vicName = winner == 2 ? null : playerDisplayName(selfWon ? 1 : 0);
        specEffect().showWinText(code, reason, vicName);
    }

    // === 门面生命周期 / 返回流程对录像状态的复位 ===

    /** returnToLanMain：断线/决斗结束返回时清空待处理录像与相关标志 */
    void resetDuelEndState() {
        duelEnd.resetDuelEndState();
    }

    /** onDestroy：取消尚未触发的录像处理调度 */
    void cancelReplayProcessing() {
        duelEnd.cancelReplayProcessing();
    }

    // === 居中特效覆盖层 / 阶段文字码 ===

    private SpecEffectOverlay specEffect() {
        if (specEffectOverlay == null) {
            specEffectOverlay = new SpecEffectOverlay(activity);
            // 特效队列排空 → 通知引擎重开消息闸门，实现「召唤/发动动画播完后再弹询问框」的串行序列
            specEffectOverlay.setOnIdleListener(() -> {
                if (activity.engine != null) activity.engine.notifySpecEffectIdle();
            });
        }
        return specEffectOverlay;
    }

    /**
     * 新一局开场 / 回放会话切换：丢弃上一场残留的居中特效与待播队列（不新建实例），并告知引擎特效已空闲以重开消息闸门。
     * <p>录像路径必须单独有人调用本方法：回放 {@code MSG_START} 故意不切 {@code DUELING} 状态（见
     * {@code MessageUIHandler.onStart}，否则底部行动区会盖掉录像控制条），于是状态机里那个清理点在整个
     * 回放生命周期内都不会触发——上一场录像排队的召唤/发动大图与胜负文字会一路播进下一场录像（与
     * 场地卡片残留同时发生，即用户反馈的“上一个录像的卡片在新录像里混在一起”）。
     */
    void clearSpecEffectsForNewDuel() {
        // 青框高亮的到期定时器不在覆盖层队列里（hide 停不了它），随同一时机一并取消：
        // 指示物增减 / 随机选卡 / 回合计数三处共用同一登记（DuelEventHandler.cancelPendingHighlights）
        cancelPendingHighlights();
        if (specEffectOverlay == null) {
            return;
        }
        specEffectOverlay.hide();
        // 队列被中断不会自然排空 idle 回调：显式通知引擎解除特效侧动画屏障
        if (activity.engine != null) {
            activity.engine.notifySpecEffectIdle();
        }
    }

    /** 青框高亮定时器收口：覆盖层动画被中止时，已排队的 postDelayed 不会跟着停（指示物增减/随机选卡/回合计数） */
    private void cancelPendingHighlights() {
        if (activity.engine != null && activity.engine.duelEvents != null) {
            activity.engine.duelEvents.cancelPendingHighlights();
        }
    }

    /** drawspec 覆盖层按需创建（供 YGOProActivity 弹幕入口转发；与特效回调共用同一实例与 idle 闸门接线） */
    SpecEffectOverlay ensureSpecOverlay() {
        return specEffect();
    }

    /** 已存在的覆盖层实例（不创建）：弹幕移除后的空闲收口用 */
    SpecEffectOverlay peekSpecOverlay() {
        return specEffectOverlay;
    }

    /** 屏幕旋转重建前释放 drawspec 覆盖层：其 PopupWindow 锚在旧视图树上，setContentView 后必须整层释放并置空，下一次特效/弹幕经 specEffect() 懒建新实例；特效队列被中断不会排空 idle 回调，同步通知引擎解除动画闸门防卡死；青框高亮的到期定时器同理需随本层取消 */
    void releaseSpecOverlayForRebuild() {
        cancelPendingHighlights();
        if (specEffectOverlay != null) {
            specEffectOverlay.release();
            specEffectOverlay = null;
        }
        if (activity.engine != null) activity.engine.notifySpecEffectIdle();
    }

    /** 动画速度倍率（对齐 quick_animation）：居中特效（召唤/发动/阶段文字）时长同倍缩放；specEffect() 仅创建实例不弹窗，启动时预置速度无副作用 */
    void setAnimationSpeed(float multiplier) {
        specEffect().setAnimationSpeed(multiplier);
    }

    /** 录像回放的召唤/连锁/无效大图与阶段文字走实况管线（onSummonAnimation/onChainAnimation/onNegatedAnimation/onPhaseChanged 直接派发），无需为回放单独开入口（旧 ReplayListener 的四个 showReplay*Animation 转发已删） */

    /** MSG_NEW_PHASE 的 phase 值 → DrawSpec case 101 的 showcardcode（对齐 duelclient.cpp L2905-2929）：Draw→4, Standby→5, Main1→6, BattleStart→7, Main2→8, End→9；战斗子阶段等无独立提示文字的相位返回 0（不显示阶段文字） */
    private int phaseTextCode(int phase) {
        DuelPhase dp = DuelPhase.valueOf(phase);
        if (dp == null) return 0;
        switch (dp) {
            case Draw:
                return SpecEffectOverlay.TEXT_DRAW_PHASE;
            case Standby:
                return SpecEffectOverlay.TEXT_STANDBY_PHASE;
            case Main1:
                return SpecEffectOverlay.TEXT_MAIN_PHASE_1;
            case BattleStart:
                return SpecEffectOverlay.TEXT_BATTLE_PHASE;
            case Main2:
                return SpecEffectOverlay.TEXT_MAIN_PHASE_2;
            case End:
                return SpecEffectOverlay.TEXT_END_PHASE;
            default:
                return 0;
        }
    }
}
