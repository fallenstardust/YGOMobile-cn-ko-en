package cn.garymb.ygomobile.network.server;

import android.util.Log;

import java.util.Arrays;

import cn.garymb.ygomobile.engine.OcgDuelEngine;
import ocgcore.DataManager;

/**
 * 引擎消息解析器，移植 {@code gframe/single_duel.cpp}：逐条消费 ocgcore 消息流，按 is_host 遮蔽后广播 {@code STOC_GAME_MSG}；不持有决斗状态，均读写自宿主 {@link ServerDuel}。
 */
final class DuelAnalyzer extends DuelAnalyzerBase {

    DuelAnalyzer(ServerDuel owner) {
        this.owner = owner;
        this.room = owner.room;
        this.soloMode = room.soloMode;
        this.broadcaster = new DuelViewBroadcaster(this);
        this.zoneRefresh = new DuelZoneRefresh(this);
        this.undoGuard = new UndoQuestionGuard(this);
        this.spectatorSnapshot = new SpectatorSnapshot(this);
    }

    // 引擎消息解析主循环

    /** @return 0=继续取消息；1=已挂起等待玩家应答；2=决斗结束（WIN）。 */
    int analyze(byte[] msg, int len) {
        int cursor = 0;
        while (cursor < len) {
            int start = cursor;
            int engType = msg[cursor] & 0xFF;
            cursor++;
            // 可见卡片动作计数：人机台词只在这一步真产生了看得见的动作后才放行（静默重放不计）
            if (!silent && isVisibleActionMsg(engType)) {
                actionMsgSeq++;
            }
            if (engType != EngineMessage.MSG_RETRY) {
                cardAsked = engType == EngineMessage.MSG_ANNOUNCE_CARD;
            }
            int player;
            int count;
            switch (engType) {
                case EngineMessage.MSG_RETRY: {
                    if (silent) {
                        // 同 seed + 同应答序列是决定性的，静默重放不应出现 RETRY；
                        // 一旦推出则说明重建偏离首跑，按“重建失败”交调用方回滚到撤回前局面
                        silentTerminal = null;
                        return 2;
                    }
                    if (owner.lastReplayResponseSize != 0) {
                        owner.replay.removeData(owner.lastReplayResponseSize);
                        owner.lastReplayResponseSize = 0;
                    }
                    // 应答不合法（引擎重问）：它不构成可撤回的一步，弹出刚压入的快照
                    owner.discardPendingUndoStep();
                    // 刚被拒的这席位刚发的操作播报同样作废：它描述的非法动作并未发生，不得稍后被放行
                    if (room.lastResponse >= 0 && room.lastResponse <= 1) {
                        room.clearPendingAiChat(room.duelPlayer(room.lastResponse));
                    }
                    // 询问权威源在服务端：直接把当前询问重发给应答方使界面必定重挂可应答项；仅无留存询问时才退回 C++ 语义（1 字节 MSG_RETRY）。
                    // 须在 waitforResponse 之前取：它会推进代次，取晚了配对判断恒为否
                    byte[] ask = hasLiveAsk() ? liveQuestion : null;
                    int rseat = room.lastResponse;
                    retryStreak = (ask != null && Arrays.equals(ask, lastRetryAsk)) ? retryStreak + 1 : 1;
                    lastRetryAsk = ask;
                    Log.w(TAG, "MSG_RETRY: invalid answer from seat " + rseat
                            + " for question type=" + (ask == null ? -1 : (ask[0] & 0xFF))
                            + " streak=" + retryStreak);
                    // 熔断：同一道题连续 RETRY_STREAK_LIMIT 次非法答复——只代非本方席位答「放弃也合法」的那几类询问，代答后引擎继续推进
                    if (retryStreak >= RETRY_STREAK_LIMIT && ask != null && !room.soloMode
                            && deadlockBreakGeneration != askGeneration
                            && rseat > 0 && rseat <= 1
                            && room.duelPlayer(rseat) != null) {
                        byte[] pass = defaultPassAnswer(ask[0] & 0xFF);
                        if (pass != null) {
                            deadlockBreakGeneration = askGeneration;
                            retryStreak = 0;
                            lastRetryAsk = null;
                            Log.e(TAG, "deadlock breaker: seat " + rseat
                                    + " answered the same question invalidly " + RETRY_STREAK_LIMIT
                                    + " times, feeding a default pass (type=" + (ask[0] & 0xFF) + ")");
                            owner.applyForcedPass(rseat, pass);
                            // 返回 0：交调用方的引擎循环接着把这份应答吃掉并继续处理
                            return 0;
                        }
                    }
                    waitforResponse(rseat);
                    resendingAfterRetry = true;
                    // 重发询问给该队当前行动席位（真 TAG 下 player 是队伍，不能直接当席位号用）
                    if (ask != null) {
                        sendToPlayer(room.duelPlayer(rseat), ask);
                    } else {
                        // 无留存询问才退回 1 字节 MSG_RETRY；WindBot 收到 MSG_RETRY 会直接关连接，
                        // 本机拉起的人机席位不发（正常询问均已缓存进 liveQuestion，走不到这里）
                        ServerConnection target = room.duelPlayer(rseat);
                        if (!room.peerNeedsReplayResync || target == room.hostPlayer) {
                            sendToPlayer(target, range(msg, start, cursor));
                        }
                    }
                    return 1;
                }
                case EngineMessage.MSG_HINT: {
                    int type = msg[cursor] & 0xFF;
                    cursor++;
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 4;
                    byte[] slice = range(msg, start, cursor);
                    switch (type) {
                        case 1:
                        case 2:
                        case 3:
                        case 5:
                            // 事件/信息/选卡提示只给应当行动的那一席
                            sendToPlayer(room.duelPlayer(player), slice);
                            break;
                        case 4:
                        case 6:
                        case 7:
                        case 8:
                        case 9:
                            // 对方已选/属性/种族/卡码/数字：除应答席位以外的全部席位与观战（对齐 tag_duel.cpp L561-573）
                            for (ServerConnection other : room.otherSeats(room.duelPlayer(player))) {
                                sendToPlayer(other, slice);
                            }
                            sendToObservers(slice);
                            break;
                        // HINT_ZONE(11)：掩码自带双方座位列位，标注须双方与观战同见；
                        // 旧规则只发 players[1-player] 使人机局发动方本人收不到格色标注
                        //（纯单人 players[1]==players[0] 同连接才碰巧可见）。case 0 为兼容：
                        // 服务端 constant.lua 缺 HINT_ZONE 常量时 lua_tointeger(nil) 降级
                        // 以 type=0 下发（旧规则落 default 被整体丢弃）。broadcastMsg 对
                        // solo 同连接按身份去重，并经 sendToPlayer(players[0]) 录入录像帧
                        // HINT_OPPO_SELECT_PLACE(12)：对手代选特召位置的选中格回报，与 HINT_ZONE
                        // 同为区域宣告，须双方与观战同见（不丢则选中格高亮对发起方/观战完全缺失）
                        case 0:
                        case 11:
                        case 12:
                        case 10:
                            broadcastMsg(slice);
                            break;
                        default:
                            break;
                    }
                    break;
                }
                case EngineMessage.MSG_WIN: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor++; // reason type
                    if (silent) {
                        // 静默重放中不应跑到终局（回退点一定在 WIN 之前）：
                        // 不做任何 match 副作用、不结束录像，交调用方判定重建失败
                        silentTerminal = null;
                        return 2;
                    }
                    broadcastMsg(range(msg, start, cursor));
                    if (player > 1) {
                        room.matchResult[room.duelCount++] = 2;
                        room.tpPlayer = 1 - room.tpPlayer;
                    } else if (room.duelPlayer(player) == room.pplayer[player]) {
                        room.matchResult[room.duelCount++] = player;
                        room.tpPlayer = 1 - player;
                    } else {
                        room.matchResult[room.duelCount++] = 1 - player;
                        room.tpPlayer = player;
                    }
                    owner.endDuel();
                    return 2;
                }
                case EngineMessage.MSG_SELECT_BATTLECMD: return selectBattleCmd(msg, start, cursor);
                case EngineMessage.MSG_SELECT_IDLECMD: return selectIdleCmd(msg, start, cursor);
                case EngineMessage.MSG_SELECT_EFFECTYN: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 12;
                    waitforResponse(player);
                    // DP/SP 本方主动发动的是/否询问：预挂锚点属性（应答为「发动」才真正记锚，见 ServerDuel.getResponse）
                    if (isPhaseActivationAnchor(player, EngineMessage.MSG_SELECT_EFFECTYN)) {
                        pendingActionQuestion = EngineMessage.MSG_SELECT_EFFECTYN;
                    }
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SELECT_YESNO: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 4;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SELECT_OPTION: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 4;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SELECT_CARD:
                case EngineMessage.MSG_SELECT_TRIBUTE: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 3;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor = maskCodesForOpponent(msg, cursor, count, player);
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SELECT_UNSELECT_CARD: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 4;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor = maskCodesForOpponent(msg, cursor, count, player);
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor = maskCodesForOpponent(msg, cursor, count, player);
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SELECT_CHAIN: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 9 + count * 14;
                    waitforResponse(player);
                    // DP/SP 本方主动发动的连锁列表询问：预挂锚点属性（选中连锁项才真正记锚，见 ServerDuel.getResponse）
                    if (isPhaseActivationAnchor(player, EngineMessage.MSG_SELECT_CHAIN)) {
                        pendingActionQuestion = EngineMessage.MSG_SELECT_CHAIN;
                    }
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SELECT_PLACE:
                case EngineMessage.MSG_SELECT_DISFIELD: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 5;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SELECT_POSITION: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 5;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SELECT_COUNTER: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 4;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 9;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SELECT_SUM: {
                    cursor++; // skip leading byte
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 6;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 11;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 11;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_SORT_CARD: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 7;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_CONFIRM_DECKTOP:
                case EngineMessage.MSG_CONFIRM_EXTRATOP: {
                    cursor++; // player
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 7;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_CONFIRM_CARDS: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor++; // op byte
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    int locByte = msg[cursor + 5] & 0xFF;
                    cursor += count * 7;
                    byte[] slice = range(msg, start, cursor);
                    if (locByte != OcgDuelEngine.LOCATION_DECK) {
                        // 非卡组确认（含手卡/墓地的公开确认）：全部席位与观战同收（对齐 tag_duel.cpp L786-790）
                        for (ServerConnection other : room.otherSeats(null)) {
                            sendToPlayer(other, slice);
                        }
                        sendToObservers(slice);
                    } else {
                        // 卡组顶确认属私有信息：只给该队当前行动席位（对齐 tag_duel.cpp L792）
                        sendToPlayer(room.duelPlayer(player), slice);
                    }
                    break;
                }
                case EngineMessage.MSG_SHUFFLE_DECK: {
                    cursor++; // player
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_SHUFFLE_HAND: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    int codeBase = cursor;
                    cursor += count * 4;
                    byte[] full = range(msg, start, cursor);
                    for (int i = 0; i < count; i++) {
                        writeInt32(msg, codeBase + i * 4, 0);
                    }
                    byte[] masked = range(msg, start, cursor);
                    sendDualViewAndRecord(player, full, masked);
                    refreshHand(player, SHUFFLE_HAND_FLAG, 0);
                    break;
                }
                case EngineMessage.MSG_SHUFFLE_EXTRA: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    int codeBase = cursor;
                    cursor += count * 4;
                    byte[] full = range(msg, start, cursor);
                    for (int i = 0; i < count; i++) {
                        writeInt32(msg, codeBase + i * 4, 0);
                    }
                    byte[] masked = range(msg, start, cursor);
                    sendDualViewAndRecord(player, full, masked);
                    refreshExtra(player);
                    break;
                }
                case EngineMessage.MSG_REFRESH_DECK: {
                    cursor++;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_SWAP_GRAVE_DECK: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    broadcastMsg(range(msg, start, cursor));
                    refreshGrave(player);
                    break;
                }
                case EngineMessage.MSG_REVERSE_DECK: {
                    // 引擎只在 core.deck_reversed 真值变化时发本消息（processor.cpp case 13），故跟着取反
                    // 即为引擎当前状态；live 与静默重放共用本方法，重放后其值就是回退点该有的状态，
                    // 供撤回重同步补发翻转（见 UndoQuestionGuard.resyncAfterUndo）
                    liveDeckReversed = !liveDeckReversed;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_DECK_TOP: {
                    cursor += 6;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_SHUFFLE_SET_CARD: {
                    int loc = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 8;
                    // 里侧表示的卡整区重排：本消息不发 MSG_MOVE，客户端靠它重排格上卡，
                    // 旧账归属已不可靠，整个区域的回合计数一律作废（宁可少显，不可错挂别张卡）
                    forgetTurnHintsIn(loc);
                    broadcastMsg(range(msg, start, cursor));
                    if (loc == OcgDuelEngine.LOCATION_MZONE) {
                        refreshMzone(0, SHUFFLE_SET_FLAG, 0);
                        refreshMzone(1, SHUFFLE_SET_FLAG, 0);
                    } else {
                        refreshSzone(0, SHUFFLE_SET_FLAG, 0);
                        refreshSzone(1, SHUFFLE_SET_FLAG, 0);
                    }
                    break;
                }
                case EngineMessage.MSG_NEW_TURN: {
                    // 回合边界：人机上一回合尚未放行的操作播报一律作废（多为未执行到的计划尾句，
                    // 不得拖到下一回合的某个动作后面才冒出）。静默重放不涉队列（已被闸门丢弃）
                    if (!silent) {
                        for (int i = 0; i < room.seatCount(); i++) {
                            room.clearPendingAiChat(room.players[i]);
                        }
                    }
                    // TAG：先把本队行动席位轮转到下一位，再做区域刷新——手卡/额外区刷新
                    // 必须落到即将行动的那一席（对齐 tag_duel.cpp L896-919 的 cur_player 轮转）
                    rotateTagCurPlayer();
                    // 视角方（= 回合方）先落定再做区域刷新：纯单人「不自动显示对方卡片信息」时，
                    // 下面各区 refresh 要按新的回合方选全量/遮蔽版（置晚一步就会按旧回合方发错版本）
                    liveTurnPlayer = msg[start + 1] & 0xFF;
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    refreshHand(0);
                    refreshHand(1);
                    if (soloViewerMasked()) {
                        // 额外/除外堆不随常规回合刷新：旧视角方的里侧卡码必须在换边时按新视角重发一次
                        // （视角方拿全量、对方拿遮蔽版），否则其身份会残留在本端页面上
                        refreshExtraResync(0, REFRESH_EXTRA_FLAG, 1);
                        refreshExtraResync(1, REFRESH_EXTRA_FLAG, 1);
                        refreshRemovedResync(0, REFRESH_REMOVED_FLAG, 1);
                        refreshRemovedResync(1, REFRESH_REMOVED_FLAG, 1);
                    }
                    cursor++;
                    // 回合数同样 live/重放共用计数（beginSilentReplay 先归零，重放到回退点停下即回退点回合数）：
                    // 供断线重连的 STOC_RESUME_ACK 回填客户端 field.turnCount
                    liveTurnCount++;
                    liveChainActive = false;
                    if (silent) {
                        // 重放只统计回合数与回合方，不重置限时（由 ServerDuel 从弹出步的快照回填）
                        silentTurnCount++;
                        silentTurnPlayer = msg[start + 1] & 0xFF;
                    } else {
                        room.timeLimit[0] = room.hostInfo.timeLimit;
                        room.timeLimit[1] = room.hostInfo.timeLimit;
                    }
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_NEW_PHASE: {
                    cursor += 2;
                    int ph = (msg[start + 1] & 0xFF) | ((msg[start + 2] & 0xFF) << 8);
                    livePhase = ph;
                    // 连锁不跨阶段：阶段切换复位连锁进行标志（防漏收 MSG_CHAIN_END 的防御）
                    liveChainActive = false;
                    if (silent) {
                        silentPhase = ph;
                    }
                    broadcastMsg(range(msg, start, cursor));
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    refreshHand(0);
                    refreshHand(1);
                    break;
                }
                case EngineMessage.MSG_MOVE: {
                    int body = cursor;
                    int pc = msg[body + 4] & 0xFF;
                    int pl = msg[body + 5] & 0xFF;
                    int ps = msg[body + 6] & 0xFF;
                    int cc = msg[body + 8] & 0xFF;
                    int cl = msg[body + 9] & 0xFF;
                    int cs = msg[body + 10] & 0xFF;
                    int cp = msg[body + 11] & 0xFF;
                    int pp = msg[body + 7] & 0xFF;
                    boolean hide = EngineMessage.shouldHideFacedownCode(cp);
                    if ((cl & EngineMessage.LOCATION_ONFIELD) != 0) {
                        cp = EngineMessage.stripRevealFlag(msg, body + 8);
                    }
                    // 遮蔽基准对齐 single_duel.cpp L969-971：目标是卡组/手卡（非墓地/超量素材）的
                    // 移动一律对对手清零卡码。「用卡的效果从卡组抽卡/随机堆顶入手」属私有信息，
                    // 只有脚本显式公开的检索才由 MSG_CONFIRM_CARDS 通道把卡码送达双方；旧实现按
                    // 「任意非手卡→手卡」豁免入手方向，使整个卡组入手都 broadcast 了真实卡码
                    //（用户反馈的信息泄露）。
                    // 例外（本端主机相对 C++ 的有意增强，不造成泄露）：来源已是公开区（墓地/除外/
                    // 场上表侧/超量素材）的入手保留卡码，供对手端播「卡背→正面」确认动画——
                    // 这些卡的身份本来就可查，隐藏它们只会丢失动画而换不到任何保密收益。
                    boolean fromPublicZone = (pl & (OcgDuelEngine.LOCATION_GRAVE
                            | OcgDuelEngine.LOCATION_REMOVED | EngineMessage.LOCATION_OVERLAY)) != 0
                            || ((pl & EngineMessage.LOCATION_ONFIELD) != 0
                            && (pp & EngineMessage.POS_FACEUP) != 0);
                    boolean revealPublicToHand = (cl & EngineMessage.LOCATION_HAND) != 0 && fromPublicZone;
                    cursor = body + 16;
                    byte[] full = range(msg, start, cursor);
                    if (!revealPublicToHand
                            && (cl & (OcgDuelEngine.LOCATION_GRAVE | EngineMessage.LOCATION_OVERLAY)) == 0
                            && (((cl & (OcgDuelEngine.LOCATION_DECK | OcgDuelEngine.LOCATION_HAND)) != 0) || hide)) {
                        writeInt32(msg, body, 0);
                    }
                    byte[] masked = range(msg, start, cursor);
                    sendDualViewAndRecord(cc, full, masked);
                    // 旧格上的卡已离开：它的回合计数随本次移动作废（客户端同口径清 cHint/chValue），
                    // 否则重同步按旧格补发会把计数挂到占了同一格的另一张卡上
                    forgetTurnHint(pc, pl, ps);
                    if (cl != 0 && (cl & EngineMessage.LOCATION_OVERLAY) == 0 && (cl != pl || pc != cc)) {
                        refreshSingle(cc, cl, cs);
                    }
                    break;
                }
                case EngineMessage.MSG_POS_CHANGE: {
                    int body = cursor;
                    int cc = msg[body + 4] & 0xFF;
                    int cl = msg[body + 5] & 0xFF;
                    int cs = msg[body + 6] & 0xFF;
                    int pp = msg[body + 7] & 0xFF;
                    int cp = msg[body + 8] & 0xFF;
                    cursor = body + 9;
                    broadcastMsg(range(msg, start, cursor));
                    if ((pp & EngineMessage.POS_FACEDOWN) != 0 && (cp & EngineMessage.POS_FACEUP) != 0) {
                        refreshSingle(cc, cl, cs);
                    }
                    break;
                }
                case EngineMessage.MSG_SET: {
                    // 对齐 single_duel.cpp L994-996：Java writeInt32 不推游标，此处必须 cursor += 8（旧值 +=4 会错位致后续消息误解析→卡死）。
                    byte[] full = range(msg, start, cursor + 8);
                    recordFrame(full);
                    writeInt32(msg, cursor, 0);
                    cursor += 8;
                    byte[] masked = range(msg, start, cursor);
                    ServerConnection p0 = room.players[0];
                    for (int i = 0; i < room.seatCount(); i++) {
                        // solo 下两席位同一连接，按身份去重（与旧实现 players[1] != players[0] 同一口径）
                        if (room.players[i] != null && (i == 0 || room.players[i] != p0)) {
                            emit(room.players[i], masked);
                        }
                    }
                    emitObservers(masked);
                    break;
                }
                case EngineMessage.MSG_SWAP: {
                    int body = cursor;
                    int c1 = msg[body + 4] & 0xFF;
                    int l1 = msg[body + 5] & 0xFF;
                    int s1 = msg[body + 6] & 0xFF;
                    int c2 = msg[body + 12] & 0xFF;
                    int l2 = msg[body + 13] & 0xFF;
                    int s2 = msg[body + 14] & 0xFF;
                    cursor = body + 16;
                    // 两格互换了卡：两边的回合计数都不再属于原来那张，随本次交换一并作废
                    forgetTurnHint(c1, l1, s1);
                    forgetTurnHint(c2, l2, s2);
                    broadcastMsg(range(msg, start, cursor));
                    refreshSingle(c1, l1, s1);
                    refreshSingle(c2, l2, s2);
                    break;
                }
                case EngineMessage.MSG_FIELD_DISABLED: {
                    // 掩码是引擎的完整累计封锁态（processor.cpp 仅在变化时下发整值），直接记下：
                    // 静默重放同样经过这里，重放到回退点停下后即回退点的真值，供撤回重同步补发。
                    // cursor 指向消息类型字节之后的载荷首字节（与上面 MSG_CHAINING 的 code@cursor 同口径）
                    liveDisabledField = readInt32(msg, cursor);
                    cursor += 4;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_SUMMONING: {
                    cursor += 8;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_SUMMONED: {
                    broadcastMsg(range(msg, start, cursor));
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    break;
                }
                case EngineMessage.MSG_SPSUMMONING: {
                    int body = cursor;
                    int cc = msg[body + 4] & 0xFF;
                    int cp = msg[body + 7] & 0xFF;
                    boolean hide = EngineMessage.shouldHideFacedownCode(cp);
                    EngineMessage.stripRevealFlag(msg, body + 4);
                    cursor = body + 8;
                    byte[] full = range(msg, start, cursor);
                    if (hide) {
                        writeInt32(msg, body, 0);
                    }
                    byte[] masked = range(msg, start, cursor);
                    sendDualViewAndRecord(cc, full, masked);
                    break;
                }
                case EngineMessage.MSG_SPSUMMONED: {
                    broadcastMsg(range(msg, start, cursor));
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    break;
                }
                case EngineMessage.MSG_FLIPSUMMONING: {
                    int body = cursor;
                    refreshSingle(msg[body + 4] & 0xFF, msg[body + 5] & 0xFF, msg[body + 6] & 0xFF);
                    cursor = body + 8;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_FLIPSUMMONED: {
                    broadcastMsg(range(msg, start, cursor));
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    break;
                }
                case EngineMessage.MSG_CHAINING: {
                    // 静默重放同步统计「有效效果发动」条数（判据与客户端 EffectActivationLedger.record
                    // 一致：code>0 且 desc>MAX_STRING_ID 才登记账本），撤回 ACK 携回供客户端把回退
                    // 后缀之外的发动账本条目剪除——被撤回抹掉的「使用过的效果」即时恢复未使用态。
                    // 体布局（GameMessageParser.Chaining）：code(4)@body，pcc/pcl/pcs/subs/cc/cl/cs(各1)，
                    // desc(4)@body+11，ct(1)；body = start+1（msg[start] 为消息类型字节）
                    if (silent) {
                        int chCode = readInt32(msg, cursor);
                        int chDesc = readInt32(msg, cursor + 11);
                        if (chCode > 0 && (chDesc & 0xFFFFFFFFL) > DataManager.MAX_STRING_ID) {
                            silentChainEvents++;
                        }
                    }
                    cursor += 16;
                    liveChainActive = true;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_CHAINED: {
                    cursor++;
                    broadcastMsg(range(msg, start, cursor));
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    refreshHand(0);
                    refreshHand(1);
                    break;
                }
                case EngineMessage.MSG_CHAIN_SOLVING: {
                    cursor++;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_CHAIN_SOLVED: {
                    cursor++;
                    broadcastMsg(range(msg, start, cursor));
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    refreshHand(0);
                    refreshHand(1);
                    break;
                }
                case EngineMessage.MSG_CHAIN_END: {
                    liveChainActive = false;
                    broadcastMsg(range(msg, start, cursor));
                    refreshMzone(0);
                    refreshMzone(1);
                    refreshSzone(0);
                    refreshSzone(1);
                    refreshHand(0);
                    refreshHand(1);
                    break;
                }
                case EngineMessage.MSG_CHAIN_NEGATED:
                case EngineMessage.MSG_CHAIN_DISABLED: {
                    cursor++;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_CARD_SELECTED: {
                    cursor++; // player
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 4;
                    break;
                }
                case EngineMessage.MSG_RANDOM_SELECTED: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 4;
                    byte[] slice = range(msg, start, cursor);
                    if (soloMode) {
                        // Single connection: send once
                        sendToPlayer(room.players[player], slice);
                    } else {
                        // 随机选出对所有席位公开（对齐 tag_duel.cpp L1198-1208：players[player] + 其余席位）
                        ServerConnection first = room.duelPlayer(player);
                        sendToPlayer(first, slice);
                        for (ServerConnection other : room.otherSeats(first)) {
                            sendToPlayer(other, slice);
                        }
                    }
                    sendToObservers(slice);
                    break;
                }
                case EngineMessage.MSG_BECOME_TARGET: {
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 4;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_DRAW: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    int codeBase = cursor;
                    cursor += count * 4;
                    byte[] full = range(msg, start, cursor);
                    int p = codeBase;
                    for (int i = 0; i < count; i++) {
                        if ((msg[p + 3] & 0x80) == 0) {
                            writeInt32(msg, p, 0);
                        }
                        p += 4;
                    }
                    byte[] masked = range(msg, start, cursor);
                    sendDualViewAndRecord(player, full, masked);
                    break;
                }
                case EngineMessage.MSG_DAMAGE:
                case EngineMessage.MSG_RECOVER:
                case EngineMessage.MSG_PAY_LPCOST:
                case EngineMessage.MSG_LPUPDATE: {
                    cursor += 5;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_EQUIP:
                case EngineMessage.MSG_CARD_TARGET:
                case EngineMessage.MSG_CANCEL_TARGET:
                case EngineMessage.MSG_ATTACK: {
                    cursor += 8;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_UNEQUIP: {
                    cursor += 4;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_ADD_COUNTER:
                case EngineMessage.MSG_REMOVE_COUNTER: {
                    cursor += 7;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_BATTLE: {
                    cursor += 26;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_ATTACK_DISABLED: {
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_DAMAGE_STEP_START:
                case EngineMessage.MSG_DAMAGE_STEP_END: {
                    broadcastMsg(range(msg, start, cursor));
                    refreshMzone(0);
                    refreshMzone(1);
                    break;
                }
                case EngineMessage.MSG_MISSED_EFFECT: {
                    player = msg[cursor] & 0xFF;
                    cursor += 8;
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_TOSS_COIN:
                case EngineMessage.MSG_TOSS_DICE: {
                    cursor++; // player
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_ROCK_PAPER_SCISSORS: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_HAND_RES: {
                    cursor++;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_ANNOUNCE_RACE:
                case EngineMessage.MSG_ANNOUNCE_ATTRIB: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += 5;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_ANNOUNCE_CARD:
                case EngineMessage.MSG_ANNOUNCE_NUMBER: {
                    player = msg[cursor] & 0xFF;
                    cursor++;
                    count = msg[cursor] & 0xFF;
                    cursor++;
                    cursor += count * 4;
                    waitforResponse(player);
                    sendToPlayer(room.duelPlayer(player), range(msg, start, cursor));
                    return 1;
                }
                case EngineMessage.MSG_CARD_HINT: {
                    // 回合计数（CHINT_TURN）逐格留存：ocgcore 的 card::turn_counter 没有任何 QUERY_* 位
                    // 可查，reload 载荷也不携，而撤回/重连的重同步会把客户端场地清场重建——不补发就再也
                    // 看不到「还剩 n 个回合」。live 与静默重放共用本分支，重放到回退点停下即回退点真值
                    //（与 liveDisabledField / liveDeckReversed 同一套口径），补发见 UndoQuestionGuard。
                    if (cursor + 9 <= msg.length) {
                        noteTurnHint(readInt32(msg, cursor), msg[cursor + 4] & 0xFF, readInt32(msg, cursor + 5));
                    }
                    cursor += 9;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_PLAYER_HINT: {
                    cursor += 6;
                    broadcastMsg(range(msg, start, cursor));
                    break;
                }
                case EngineMessage.MSG_TAG_SWAP: {
                    // 头 5×u8 = player, mcount, ecount, pcount, hcount；
                    // 载荷 = top card(4B) + hand(hcount×4B) + extra(ecount×4B)（对齐 field::tag_swap 写入序）。
                    int swapPlayer = msg[cursor] & 0xFF;
                    int tsEcount = msg[cursor + 2] & 0xFF;
                    int tsHcount = msg[cursor + 4] & 0xFF;
                    cursor += 5 + 4 + tsHcount * 4 + tsEcount * 4;
                    // TAG 换人把该位场上怪兽/魔陷整区收回去再上新卡：旧计数归属失效，整位作废
                    forgetTurnHintsOf(swapPlayer & 1);
                    byte[] full = range(msg, start, cursor);
                    // 手卡与额外逐张里侧段在遮蔽版中清零：非 TAG solo 全量下发，
                    // 纯单人隐藏对方信息时由 sendDualViewAndRecord 按当前视角方选版本
                    byte[] masked = Arrays.copyOf(full, full.length);
                    maskTagSwapHiddenCodes(masked, tsHcount, tsEcount);
                    sendDualViewAndRecord(swapPlayer & 1, full, masked);
                    refreshExtra(swapPlayer & 1);
                    refreshMzone(0, 0x81fff, 0);
                    refreshMzone(1, 0x81fff, 0);
                    refreshSzone(0, 0x681fff, 0);
                    refreshSzone(1, 0x681fff, 0);
                    refreshHand(0, 0x781fff, 0);
                    refreshHand(1, 0x781fff, 0);
                    break;
                }
                case EngineMessage.MSG_MATCH_KILL: {
                    int code = readInt32(msg, cursor);
                    cursor += 4;
                    if (room.matchMode) {
                        room.matchKill = code;
                        broadcastMsg(range(msg, start, cursor));
                    }
                    break;
                }
                case EngineMessage.MSG_AI_NAME:
                case EngineMessage.MSG_SHOW_HINT: {
                    // libdebug.cpp debug_set_ai_name / debug_show_hint：u16 len + len 字节文本 + 1 字节 NUL。
                    // 只消费消息号会让游标落进字符串字节里，后续字节被误当消息号解析（甚至误切出询问/RETRY）
                    if (cursor + 2 <= len) {
                        int textLen = (msg[cursor] & 0xFF) | ((msg[cursor + 1] & 0xFF) << 8);
                        cursor += 3 + textLen;
                        if (cursor > len) cursor = len;
                    } else {
                        cursor = len;
                    }
                    break;
                }
                default:
                    // 未知消息：engType 已消费 1 字节，游标已前进，不会死循环
                    break;
            }
        }
        return 0;
    }

    /**
     * TAG 每回合把当前行动席位在本队两席位间轮转（对齐 tag_duel.cpp MSG_NEW_TURN）：
     * 开局 cur_player[0]=players[0]、cur_player[1]=players[3]，之后偶数回合（本轮前的 turn_count）
     * 翻 A 队、奇数回合翻 B 队，形成 A1→B1→A2→B2 的标准行动序。非真 4 席位 TAG 什么也不做。
     * 静默重放（撤回重建）同样逐回合轮转：rebuildAndReplay 已把 turnCount/curPlayer 复位到开局，
     * 重放里的 MSG_NEW_TURN 会把它们推到回退点，撤回后追问才能挂对席位。
     */
    private void rotateTagCurPlayer() {
        GameRoom r = room;
        if (!r.isMultiSeatTag()) {
            return;
        }
        if (r.turnCount > 0) {
            if (r.turnCount % 2 == 0) {
                r.curPlayer[0] = r.players[0] == r.curPlayer[0] ? r.players[1] : r.players[0];
            } else {
                r.curPlayer[1] = r.players[2] == r.curPlayer[1] ? r.players[3] : r.players[2];
            }
        }
        r.turnCount++;
        Arrays.fill(r.surrender, false);
    }

    /**
     * MSG_TAG_SWAP 遮蔽版：手卡与额外卡组逐张里侧（姿态字节无 0x80）的卡码清零，
     * 牌顶那张（偏移 6..9）按 C++ 口径保留公开（对齐 tag_duel.cpp L1489-1500）。
     */
    private static void maskTagSwapHiddenCodes(byte[] slice, int handCount, int extraCount) {
        final int handBase = 10; // [0]消息号 [1]player [2]mcount [3]ecount [4]pcount [5]hcount [6..9]牌顶
        final int extraBase = handBase + handCount * 4;
        for (int i = 0; i < handCount; i++) {
            int off = handBase + i * 4;
            if (off + 4 <= slice.length && (slice[off + 3] & 0x80) == 0) {
                writeInt32(slice, off, 0);
            }
        }
        for (int i = 0; i < extraCount; i++) {
            int off = extraBase + i * 4;
            if (off + 4 <= slice.length && (slice[off + 3] & 0x80) == 0) {
                writeInt32(slice, off, 0);
            }
        }
    }
}
