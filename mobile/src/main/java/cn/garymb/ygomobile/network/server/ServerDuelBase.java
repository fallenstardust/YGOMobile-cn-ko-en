package cn.garymb.ygomobile.network.server;

import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.engine.OcgDuelEngine;
import cn.garymb.ygomobile.engine.ScriptLoadStatus;
import cn.garymb.ygomobile.network.YGOProtocol;
import cn.garymb.ygomobile.utils.CardCodes;
import cn.garymb.ygomobile.utils.PreReleaseCodes;


/**
 * Duel engine lifecycle server-side, base layer of the split
 * inheritance chain (ServerDuelBase <- ServerDuel). Owns every state
 * field, the UndoStep snapshot model, the duel start / message
 * pump / end pipeline, response handling, the undo state probes and
 * the round timer plumbing. The room and analyzer references lose
 * their finality here because the leaf constructor (locked to the
 * concrete ServerDuel type by DuelAnalyzer) assigns them.
 */
abstract class ServerDuelBase implements YGOProtocol {

    protected static final String TAG = "ServerDuel";

    /** 开局时等待脚本/卡数据加载完成的上限（与等待界面进度同源，只兼底） */
    protected static final long ENGINE_GATE_TIMEOUT_MS = 180_000L;

    GameRoom room;
    DuelAnalyzer analyzer;
    long pduel = 0L;
    YrpWriter replay;
    int lastReplayResponseSize = 0;
    /** 本局交给引擎的卡组（已洗牌），见 {@link #decksForEngine()} */
    private PlayerDeck[] duelDecks;

    // === 撤回（undo）状态：本局开局的确定性要素与已应用的玩家应答历史 ===

    /** 开局 seed 副本：撤回靠它重建引擎并重放历史应答（ocgcore 在同一 seed 下是确定的）。 */
    protected int[] undoSeed;
    /** 开局 start_duel 的 option（duelRule 位移 + PSEUDO_SHUFFLE / TAG 位）。 */
    protected int undoOpt;
    /** 开局写入录像的 MSG_START 帧副本（19 字节，与 gframe 同长），重建重放时按原顺序补回消息流。 */
    protected byte[] undoStartFrame;
    /** 重放装载卡组时冻结录像 base 段写入（卡组名/卡码已在首次开局录好，不可重复写）。 */
    protected boolean baseRecordFrozen;
    /** 已应用的玩家应答快照栈（栈顶 = 最近一步；撤回以其中的「动作锚点」为单位整段回退）。 */
    protected final ArrayList<UndoStep> undoSteps = new ArrayList<>();

    /**
     * 一次玩家应答的可回退快照：应答字节 + 应答方 + 应答前的计时三元组 + 该应答所属的询问类型。
     * {@code anchorType} 非 0（{@code MSG_SELECT_IDLECMD} / {@code MSG_SELECT_BATTLECMD}）即表明这一步
     * 是玩家主动的一次动作宣言（召唤/反转召唤/特殊召唤/盖卡/发动效果/攻击宣言/切换阶段），
     * 也就是撤回的目标点；其余应答都是该动作的处理过程，不单独构成可撤回单位。
     * 录像不需要在此存锚点——撤回靠 {@link YrpWriter#resetRecordStream()} + 静默重放整段重录。
     */
    protected static final class UndoStep {
        final byte[] resb;
        final int len;
        final int responder;
        final int timeLimit0;
        final int timeLimit1;
        final int timeElapsed;
        /** 本步应答所属的行动宣言询问类型；0 = 普通处理步骤（连锁/选格/表示形式等）。 */
        final int anchorType;

        UndoStep(byte[] resb, int len, int responder, int timeLimit0, int timeLimit1,
                 int timeElapsed, int anchorType) {
            this.resb = resb;
            this.len = len;
            this.responder = responder;
            this.timeLimit0 = timeLimit0;
            this.timeLimit1 = timeLimit1;
            this.timeElapsed = timeElapsed;
            this.anchorType = anchorType;
        }
    }

    protected ScheduledExecutorService timer;
    protected ScheduledFuture<?> timerTask;

    // ==================================================================
    // 开局：TPResult → 建决斗 → 装载 → start_duel → process
    // ==================================================================

    void startDuel(ServerConnection dp, int tp) {
        // 引擎就绪闸门：LanGameServer.start 为了握手即时，把扫档案/加载 cdb 的引导
        // 改到了监听就绪后的后台线程；开局是引擎真正的首个使用时点，在此同步幂等引导
        // 兜底——已就绪立即返回，预热/后台引导仍在进行时阻塞至完成，失败则重试一次，
        // 仍失败终止开局（本方法在单线程房间执行器上串行，短暂阻塞不影响已建立连接）
        //
        // 同时等待资源检查（scripts.zip / cards.cdb 拷贝）完成：带着半套脚本/卡数据开局时，
        // ocgcore 会把缺脚本的卡以空表永久缓存，之后补齐也不会再加载（“有的卡只能盖放”的
        // 病灶）。玩家等待界面（PlayerWaitingDialog）会同步显示这段加载进度，本闸门只兼底。
        long gateStart = SystemClock.uptimeMillis();
        boolean engineReady = ScriptLoadStatus.awaitDuelReady(ENGINE_GATE_TIMEOUT_MS);
        long gateWait = SystemClock.uptimeMillis() - gateStart;
        if (gateWait > 300) {
            // 预热未完成：猜拳后同步跑了完整引导（扫档案建索引/加载），分段耗时见
            // NativeScriptBootstrap 的「engine bootstrap 耗时」/「引擎 init 完成」日志
            Log.w(TAG, "startDuel：等待脚本/卡数据加载 " + gateWait + "ms（等待界面进度未集满，已阻塞至就绪）");
        }
        if (!engineReady) {
            Log.e(TAG, "startDuel：脚本/卡数据加载失败或超时，终止开局");
            room.duelStage = DUEL_STAGE_END;
            return;
        }
        GameRoom.HostInfo hi = room.hostInfo;
        boolean tag = room.tagMode;
        room.duelStage = DUEL_STAGE_DUELING;
        boolean swapped = false;
        room.pplayer[0] = room.players[0];
        room.pplayer[1] = room.players[1];
        if (room.isMultiSeatTag()) {
            room.pplayer[2] = room.players[2];
            room.pplayer[3] = room.players[3];
        }
        // 选对方先攻时交换座位（含各自卡组）；TAG 下整队交换（席位连接 + 卡组槽位）
        boolean chooseFirst = tp != 0;
        boolean dpIsTeam1 = room.isMultiSeatTag() ? dp.type >= 2 : dp.type == 1;
        if ((chooseFirst && dpIsTeam1) || (!chooseFirst && !dpIsTeam1)) {
            if (tag) {
                swapTagDecks();
            } else {
                swapPlayersAndDecks();
            }
            swapped = true;
        }
        // TAG：初始化两队当前行动席位（A 队首席、B 队次席），之后的逐回合轮转在分析器里做
        //（对齐 tag_duel.cpp L380-382）；本局回合数与逐席投降态一并复位
        room.turnCount = 0;
        Arrays.fill(room.surrender, false);
        // 人机聊天闸门的“刚在行动”痕迹也随新一局复位
        room.lastActingSeat = -1;
        room.lastActingAtMs = 0L;
        // 上一局/等待阶段压住的人机播报不得带入本局（对应动作已不属于当前对局）
        for (int i = 0; i < room.seatCount(); i++) {
            room.clearPendingAiChat(room.players[i]);
        }
        if (room.isMultiSeatTag()) {
            room.curPlayer[0] = room.players[0];
            room.curPlayer[1] = room.players[3];
        }
        dp.state = CTOS_RESPONSE;

        int[] seed = new int[8];
        Random rnd = new Random();
        for (int i = 0; i < 8; i++) {
            seed[i] = rnd.nextInt();
        }
        int startTime = (int) (System.currentTimeMillis() / 1000L);
        int replayFlag = YrpWriter.REPLAY_UNIFORM | (tag ? YrpWriter.REPLAY_TAG : 0);
        replay = new YrpWriter(seed, Constants.PRO_VERSION, replayFlag, startTime);
        if (tag) {
            // TAG 录像头需 4 个席位名：真 4 席位取各席连接昵称；
            // solo 下协议不上传席位卡组名、服务器不可知，四席统一写房主名
            for (int i = 0; i < 4; i++) {
                ServerConnection p = room.players[i];
                replay.writeName(p != null ? p.name : room.players[0].name);
            }
        } else {
            replay.writeName(room.players[0].name);
            replay.writeName(room.players[1].name);
        }

        // no_shuffle 时保持卡组原序（引擎以 DUEL_PSEUDO_SHUFFLE 处理），否则服务端洗牌
        if (hi.noShuffleDeck == 0) {
            Collections.shuffle(room.decks[0].main);
            Collections.shuffle(room.decks[1].main);
            if (tag) {
                Collections.shuffle(room.decks[2].main);
                Collections.shuffle(room.decks[3].main);
            }
        }
        room.timeLimit[0] = hi.timeLimit;
        room.timeLimit[1] = hi.timeLimit;
        room.timeElapsed = 0;

        pduel = OcgDuelEngine.createDuelV2(seed);
        if (pduel == 0L) {
            Log.e(TAG, "createDuelV2 失败：引擎不可用或卡数据未加载");
            room.duelStage = DUEL_STAGE_END;
            return;
        }
        OcgDuelEngine.setPlayerInfo(pduel, 0, hi.startLp, hi.startHand, hi.drawCount);
        OcgDuelEngine.setPlayerInfo(pduel, 1, hi.startLp, hi.startHand, hi.drawCount);
        int opt = (hi.duelRule << 16);
        if (hi.noShuffleDeck != 0) {
            opt |= OcgDuelEngine.DUEL_PSEUDO_SHUFFLE;
        }
        if (tag) {
            opt |= OcgDuelEngine.DUEL_TAG_MODE;
        }
        // 撤回要素快照：seed / option 定稿后即锁定，重建时须与首跑完全一致
        undoSeed = Arrays.copyOf(seed, seed.length);
        undoOpt = opt;
        undoStartFrame = null;
        undoSteps.clear();
        // 新一局开局：上一局撤回重放欠下的旧答复计数不再适用，清零以免吞掉本局人机的正常应答
        for (ServerConnection pl : room.players) {
            if (pl != null) {
                pl.replayAnswerDebt = 0;
            }
        }
        replay.writeInt32(hi.startLp);
        replay.writeInt32(hi.startHand);
        replay.writeInt32(hi.drawCount);
        replay.writeInt32(opt);

        duelDecks = decksForEngine();
        loadDecks();

        // MSG_START（19 字节，与 single_duel.cpp L462-481 逐字节同构）：帧内已带双方卡组/额外张数，
        // 观战的堆叠就靠它建立。本端不给观战席位补任何私有字段——开局发牌属隐私，引擎不给观战下发
        // 手卡的 MSG_MOVE，观战端因此看不到双方手卡堆叠，与桌面 gframe 表现一致（用户规格：观战
        // 完全对齐 C++，不要多余的补发）。
        final int startLen = 19;
        byte[] startBuf = new byte[startLen];
        ByteBuffer sb = ByteBuffer.wrap(startBuf).order(ByteOrder.LITTLE_ENDIAN);
        sb.put((byte) EngineMessage.MSG_START);
        sb.put((byte) 0); // player（对 players[0] 而言）
        sb.put((byte) hi.duelRule);
        sb.putInt(hi.startLp);
        sb.putInt(hi.startLp);
        sb.putShort((short) OcgDuelEngine.queryFieldCount(pduel, 0, OcgDuelEngine.LOCATION_DECK));
        sb.putShort((short) OcgDuelEngine.queryFieldCount(pduel, 0, OcgDuelEngine.LOCATION_EXTRA));
        sb.putShort((short) OcgDuelEngine.queryFieldCount(pduel, 1, OcgDuelEngine.LOCATION_DECK));
        sb.putShort((short) OcgDuelEngine.queryFieldCount(pduel, 1, OcgDuelEngine.LOCATION_EXTRA));
        // 录像：手工 MSG_START 不经 DuelAnalyzer.sendToPlayer，主机视角变体单独入消息流
        replay.writeMessage(startBuf, startLen);
        // 撤回重建需按原顺序补回这一帧（此后 startBuf[1] 会被改写，故在此处取副本）
        undoStartFrame = Arrays.copyOf(startBuf, startLen);
        if (room.soloMode) {
            // Solo mode: players[0] == players[1] (same connection). Send only the player=0
            // variant once so client's onStart runs exactly once and duelIsFirst stays true.
            // Perspective will auto-flip on turn changes via solo branch in DuelEventHandler.
            room.sendGameMsg(room.players[0], Arrays.copyOf(startBuf, startLen));
            startBuf[1] = (byte) (swapped ? 0x11 : 0x10);
        } else if (room.isMultiSeatTag()) {
            // 真 4 席位 TAG：A 队两席位收 player=0、B 队两席位收 player=1
            //（对齐 tag_duel.cpp L457-461），观战再收 0x10/0x11 变体
            byte[] teamA = Arrays.copyOf(startBuf, startLen);
            room.players[0].send(STOC_GAME_MSG, teamA);
            room.players[1].send(STOC_GAME_MSG, teamA);
            startBuf[1] = 1;
            byte[] teamB = Arrays.copyOf(startBuf, startLen);
            room.players[2].send(STOC_GAME_MSG, teamB);
            room.players[3].send(STOC_GAME_MSG, teamB);
            startBuf[1] = (byte) (swapped ? 0x11 : 0x10);
        } else {
            room.sendGameMsg(room.players[0], Arrays.copyOf(startBuf, startLen));
            startBuf[1] = 1;
            room.sendGameMsg(room.players[1], Arrays.copyOf(startBuf, startLen));
            startBuf[1] = (byte) (swapped ? 0x11 : 0x10);
        }
        // 观战只收这一条 MSG_START（对齐 single_duel.cpp L480-481 的 observers 循环）：不再补发
        // STOC_DECK_COUNT，三局两胜与单局/TAG 因此走的是同一条建堆通道。
        for (ServerConnection o : room.observers) {
            o.send(STOC_GAME_MSG, Arrays.copyOf(startBuf, startLen));
        }

        // 引擎开局首回合恒为先攻方（= 引擎玩家 0）：先把视角方定档，
        // 纯单人「不自动显示对方卡片信息」下紧接着的开局额外刷新才能给先攻方发全量版本
        analyzer.liveTurnPlayer = 0;
        analyzer.refreshExtra(0);
        analyzer.refreshExtra(1);
        OcgDuelEngine.startDuel(pduel, opt);
        if (hi.timeLimit != 0) {
            startTimer();
        }
        process();
        // 新开局无任何已录动作，撤回提示初始为「不可撤回」
        sendUndoStateToAll();
    }

    /** 是否正处于撤回的静默重放窗口：重放期间 AI 会对重放的旧询问重复回话，这些台词不得再中继给玩家。 */
    boolean isSilentReplay() {
        return analyzer.silent;
    }

    /** 当前回合玩家（TAG 即队伍，0/1；-1 = 尚未定档）：TAG 下用来限定只有本回合队伍的人机可以发操作播报。 */
    int currentTurnPlayer() {
        return analyzer.liveTurnPlayer;
    }

    protected void swapPlayersAndDecks() {
        ServerConnection t = room.players[0];
        room.players[0] = room.players[1];
        room.players[1] = t;
        room.players[0].type = 0;
        room.players[1].type = 1;
        PlayerDeck d = room.decks[0];
        room.decks[0] = room.decks[1];
        room.decks[1] = d;
    }

    /**
     * TAG 选后攻时整队交换（对齐 tag_duel.cpp TPResult L370-378）：席位 0↔2、1↔3 连同卡组槽位一起对调。
     * solo TAG 下四席位共用房主一条连接，只需交换两队卡组槽位（连接不动）。
     */
    protected void swapTagDecks() {
        if (room.isMultiSeatTag()) {
            ServerConnection a = room.players[0];
            room.players[0] = room.players[2];
            room.players[2] = a;
            ServerConnection b = room.players[1];
            room.players[1] = room.players[3];
            room.players[3] = b;
            room.players[0].type = 0;
            room.players[1].type = 1;
            room.players[2].type = 2;
            room.players[3].type = 3;
        }
        PlayerDeck x = room.decks[0];
        room.decks[0] = room.decks[2];
        room.decks[2] = x;
        PlayerDeck y = room.decks[1];
        room.decks[1] = room.decks[3];
        room.decks[3] = y;
    }

    /** 交给引擎的卡组：同一张卡的先行号与正式号尽量只用一个，见 {@link CardCodes#oneCodeEach}。room.decks 本身不变 */
    private PlayerDeck[] decksForEngine() {
        int seats = room.tagMode ? 4 : 2;
        int host = -1;
        List<List<Integer>> decks = new ArrayList<>();
        for (int i = 0; i < seats; i++) {
            List<Integer> deck = new ArrayList<>(room.decks[i].main);
            deck.addAll(room.decks[i].extra);
            decks.add(deck);
            if (room.hostPlayer != null && room.players[i] == room.hostPlayer) {
                host = i;
            }
        }
        decks = PreReleaseCodes.get().oneCodeEach(decks, host);
        PlayerDeck[] result = new PlayerDeck[seats];
        for (int i = 0; i < seats; i++) {
            int mainCount = room.decks[i].main.size();
            result[i] = new PlayerDeck();
            result[i].main.addAll(decks.get(i).subList(0, mainCount));
            result[i].extra.addAll(decks.get(i).subList(mainCount, decks.get(i).size()));
        }
        return result;
    }

    /** 把 {@link #duelDecks} 装入引擎：开局与撤回重建用同一份、同一顺序 */
    protected void loadDecks() {
        if (room.tagMode) {
            // 装载顺序对齐 TagDuel::TPResult：引擎玩家 0 = decks[0](single)+decks[1](tag)，
            // 引擎玩家 1 = decks[3](single)+decks[2](tag)。
            loadDeckToEngine(duelDecks[0], 0);
            loadOneZoneTag(duelDecks[1].main, 0, OcgDuelEngine.LOCATION_DECK);
            loadOneZoneTag(duelDecks[1].extra, 0, OcgDuelEngine.LOCATION_EXTRA);
            loadDeckToEngine(duelDecks[3], 1);
            loadOneZoneTag(duelDecks[2].main, 1, OcgDuelEngine.LOCATION_DECK);
            loadOneZoneTag(duelDecks[2].extra, 1, OcgDuelEngine.LOCATION_EXTRA);
        } else {
            loadDeckToEngine(duelDecks[0], 0);
            loadDeckToEngine(duelDecks[1], 1);
        }
    }

    protected void loadDeckToEngine(PlayerDeck deck, int player) {
        loadOneZone(deck.main, player, OcgDuelEngine.LOCATION_DECK);
        loadOneZone(deck.extra, player, OcgDuelEngine.LOCATION_EXTRA);
    }

    protected void loadOneZone(List<Integer> cards, int player, int location) {
        if (!baseRecordFrozen) {
            replay.writeInt32(cards.size());
        }
        // 逆序装载并写录像（对齐 single_duel.cpp load 的 rbegin→rend）
        for (int i = cards.size() - 1; i >= 0; i--) {
            int code = cards.get(i);
            OcgDuelEngine.newCard(pduel, code, player, player, location, 0,
                    OcgDuelEngine.POS_FACEDOWN_DEFENSE);
            if (!baseRecordFrozen) {
                replay.writeInt32(code);
            }
        }
    }

    /** TAG 队友共享卡组装载：new_tag_card(duel, code, owner, location)，逆序并写录像。 */
    protected void loadOneZoneTag(List<Integer> cards, int owner, int location) {
        if (!baseRecordFrozen) {
            replay.writeInt32(cards.size());
        }
        for (int i = cards.size() - 1; i >= 0; i--) {
            int code = cards.get(i);
            OcgDuelEngine.newTagCard(pduel, code, owner, location);
            if (!baseRecordFrozen) {
                replay.writeInt32(code);
            }
        }
    }

    // ==================================================================
    // 引擎消息主循环
    // ==================================================================

    void process() {
        if (pduel == 0L) {
            return;
        }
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
        if (stop == 2) {
            duelEndProc();
        }
    }

    protected void duelEndProc() {
        if (!room.matchMode) {
            room.broadcastToEmpty(STOC_DUEL_END, null);
            room.duelStage = DUEL_STAGE_END;
        } else {
            int[] winc = {0, 0, 0};
            for (int i = 0; i < room.duelCount; i++) {
                winc[room.matchResult[i]]++;
            }
            if (room.matchKill != 0
                    || winc[0] == 2 || (winc[0] == 1 && winc[2] == 2)
                    || winc[1] == 2 || (winc[1] == 1 && winc[2] == 2)
                    || winc[2] == 3 || (winc[0] == 1 && winc[1] == 1 && winc[2] == 1)) {
                room.broadcastToEmpty(STOC_DUEL_END, null);
                room.duelStage = DUEL_STAGE_END;
            } else {
                if (room.players[0] != room.pplayer[0]) {
                    swapPlayersAndDecks();
                }
                room.ready[0] = false;
                room.ready[1] = false;
                room.players[0].state = CTOS_UPDATE_DECK;
                room.players[1].state = CTOS_UPDATE_DECK;
                room.soloSideCount = 0;
                Arrays.fill(room.soloSideFilled, false);
                room.players[0].send(STOC_CHANGE_SIDE, null);
                // solo：同一连接不能一次叠两个换 side 编辑器，第二份由 updateDeck 提交后逐份引导
                if (room.players[1] != room.players[0]) {
                    room.players[1].send(STOC_CHANGE_SIDE, null);
                }
                for (ServerConnection o : room.observers) {
                    o.send(STOC_WAITING_SIDE, null);
                }
                room.duelStage = DUEL_STAGE_SIDING;
            }
        }
    }

    /** match 换边后两个席位都已完成换备卡：直接以当前先攻方进入下一局（复用 first-go 选择）。 */
    void startNextDuelFromSide() {
        // 本路径不另发 STOC_DECK_COUNT：新一局的两侧卡组/额外堆叠由紧接的 MSG_START 自己建立
        //（帧内带 deckc/extrac 且按观战视角的 playertype 定席），而张数包会按字面席位建堆，
        // 先攻选择尚未定档时与观战本地视角相反，并且它一到达客户端就把堆叠建出来、随后
        // MSG_START 又 field.clear() 重建，观战看上去就是“先出堆叠→又空场→像重新开局”。
        room.players[room.tpPlayer].send(STOC_SELECT_TP, null);
        room.players[1 - room.tpPlayer].state = ServerConnection.STATE_NONE;
        room.players[room.tpPlayer].state = CTOS_TP_RESULT;
        room.duelStage = DUEL_STAGE_FIRSTGO;
    }

    /**
     * 决斗中途连入的观战席位索取当前局面（{@code CTOS_REQUEST_FIELD}，或 {@code joinGame} 落观战席时
     * 服务端主动补发）：转交 {@link DuelAnalyzer#sendSpectatorSnapshot} 按观战遮蔽口径定向下发。
     * <p>本处不再预先判 {@code pduel}：引擎还没装载的窗口（换 side / 猜拳 / 选先攻）也要能把
     * 下一局的卡组与额外张数递过去，具体发哪几包由 {@link SpectatorSnapshot#sendTo} 按阶段定。
     */
    void sendSpectatorSnapshot(ServerConnection sink) {
        if (analyzer == null) {
            return;
        }
        analyzer.sendSpectatorSnapshot(sink);
    }

    // ==================================================================
    // 玩家应答 / 计时 / 投降 / 结束
    // ==================================================================

    void getResponse(ServerConnection dp, byte[] resp) {
        if (pduel == 0L) {
            return;
        }
        // 非决斗位（观战/未入座）的应答一律不收：seatTeam 对越界席位号会解出越界队伍下标
        if (dp.type < 0 || dp.type >= room.seatCount()) {
            return;
        }
        // Solo mode: dp.type is always 0 (same connection), but engine may wait for player 1's response
        // 真 TAG：席位先归队（引擎侧只认队伍 0/1），且只接受该队当前行动席位的答复
        int team = room.soloMode ? room.lastResponse : room.seatTeam(dp.type);
        if (!room.soloMode && dp != room.duelPlayer(team)) {
            ServerConnection asked = room.duelPlayer(team);
            Log.i(TAG, "CTOS_RESPONSE dropped: seat " + dp.type + " is not the acting seat of team " + team
                    + " (asked=" + (asked == null ? -1 : asked.type) + ")");
            return;
        }
        int responder = team;
        int len = Math.min(resp.length, EngineMessage.SIZE_RETURN_VALUE - 1);
        byte[] resb = new byte[EngineMessage.SIZE_RETURN_VALUE];
        System.arraycopy(resp, 0, resb, 0, len);
        if (analyzer.cardAsked) {
            analyzer.cardAsked = false;
            List<Integer> decks = new ArrayList<>();
            for (PlayerDeck deck : duelDecks) {
                decks.addAll(deck.main);
                decks.addAll(deck.extra);
            }
            ByteBuffer answer = ByteBuffer.wrap(resb).order(ByteOrder.LITTLE_ENDIAN);
            answer.putInt(0, PreReleaseCodes.get().inDuel(answer.getInt(0), decks));
        }
        // 撤回快照：在写录像与扣减计时之前记下这一步（应答字节 + 应答方 + 计时回滚点 +
        // 是否行动宣言锚点）；引擎若回以 MSG_RETRY（应答不合法重问）则由 discardPendingUndoStep() 弹出
        int anchorType = analyzer.pendingActionQuestion;
        analyzer.pendingActionQuestion = 0;
        // DP/SP 的发动询问（EFFECTYN/CHAIN）只有答出「肯定发动」才算行动锚点：EFFECTYN 答 1、
        // CHAIN 答 ≥0（选中连锁项）才是本方发起的新动作；答「否」(0)/「不连锁」(-1) 是被动放弃，
        // 不构成可重做的动作、不记锚点——保证本方 DP/SP/M1 没有任何发动/召唤操作时撤回按钮不显示。
        // 主要/战斗阶段的 IDLECMD/BATTLECMD 应答（含切阶段按钮）不受此限：切阶段正是
        // BP/M2/EP「回退到前一阶段」的锚点。
        if (anchorType == EngineMessage.MSG_SELECT_EFFECTYN
                || anchorType == EngineMessage.MSG_SELECT_CHAIN) {
            int choice = ByteBuffer.wrap(resb, 0, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (anchorType == EngineMessage.MSG_SELECT_EFFECTYN ? choice != 1 : choice < 0) {
                anchorType = 0;
            }
        }
        undoSteps.add(new UndoStep(resb, len, responder,
                room.timeLimit[0], room.timeLimit[1], room.timeElapsed, anchorType));
        lastReplayResponseSize = replay.writeResponse(resb, len);
        OcgDuelEngine.setResponseB(pduel, resb);
        dp.state = ServerConnection.STATE_NONE;
        // 供人机聊天闸门：该席位刚完成一次行动（含对手回合的连锁/效果发动），其操作播报应放行
        room.noteSeatActing(dp.type);
        if (room.hostInfo.timeLimit != 0) {
            if (room.timeLimit[responder] >= room.timeElapsed) {
                room.timeLimit[responder] -= room.timeElapsed;
            } else {
                room.timeLimit[responder] = 0;
            }
            room.timeElapsed = 0;
        }
        // 本步是否真的产生了可见卡片动作（召唤/发动/攻击/移动等）：人机台词只在这种步子里放行一条，
        // 否则「是否发动=否」、选位置/选格这类不产生动作的应答会把整轮计划提前放出去
        final int actionSeqBefore = analyzer.actionMsgSeq;
        process();
        lastReplayResponseSize = 0;
        // 人机操作播报的放行点：应答已被引擎接受、动作相关的消息也已下发给客户端，此刻补发一条台词
        // 才能保证「先看到卡片操作、再看到对应聊天」（WindBot 自身是先发聊天后发应答）
        if (analyzer.actionMsgSeq != actionSeqBefore) {
            room.flushPendingAiChat(dp);
        }
        // 本步（或其后的处理）可能新增了可撤回的动作锚点，刷新各席位的撤回提示状态
        sendUndoStateToAll();
    }

    /**
     * 重试熔断落地（{@link DuelAnalyzer} 在 MSG_RETRY 调用）：向那个对同一询问连续非法应答的席位向引擎喂「放弃」，使决斗继续而非永久互等。
     * 回退只倒退服务端引擎、对端客户端局面无法倒退，回退后重发同名效果的旧答复恒非法——本席位手上无询问、点卡无菜单，故须代答。
     * 代答在录像与撤回栈各占一步（与真实答复逐字节同形、非行动锚点）；若引擎判非法，{@link ServerDuel#discardPendingUndoStep()}
     * 与录像回退会一并弹掉。
     */
    void applyForcedPass(int seat, byte[] resb) {
        // 传入的是引擎侧 player（TAG 即队伍）：统一经 duelPlayer 解为此刻应答复务的连接
        ServerConnection target = room.duelPlayer(seat);
        if (pduel == 0L || seat < 0 || seat > 1 || target == null) {
            return;
        }
        int len = 4;
        undoSteps.add(new UndoStep(resb, len, seat,
                room.timeLimit[0], room.timeLimit[1], room.timeElapsed, 0));
        lastReplayResponseSize = replay.writeResponse(resb, len);
        OcgDuelEngine.setResponseB(pduel, resb);
        target.state = ServerConnection.STATE_NONE;
        if (room.hostInfo.timeLimit != 0) {
            if (room.timeLimit[seat] >= room.timeElapsed) {
                room.timeLimit[seat] -= room.timeElapsed;
            } else {
                room.timeLimit[seat] = 0;
            }
            room.timeElapsed = 0;
        }
    }

    void timeConfirm(ServerConnection dp) {
        if (room.hostInfo.timeLimit == 0) {
            return;
        }
        // 限时确认只接受引擎此刻等待的那一席（TAG 下 dp.type 是席位、lastResponse 是队伍）
        ServerConnection asked = room.duelPlayer(room.lastResponse);
        if (asked == null || dp != asked) {
            return;
        }
        asked.state = CTOS_RESPONSE;
        if (room.timeElapsed < 10) {
            room.timeElapsed = 0;
        }
    }

    /**
     * 栈中最近动作锚点（不分席位）的下标，须由请求者宣言才返回否则 -1；solo 下任意锚点算本方。
     * 人机局 AI 以独立连接(type=1)入座按应答席位严格区分，不把 AI 召唤当本方可撤回；对方在我方锚点后再新宣言时不越过对方翻出我方旧锚点——窗口只认「最后动手的是不是我」。
     */
    protected int lastIndexOfOwnAnchor(ServerConnection requester) {
        int anchor = lastIndexOfAnyAnchor();
        if (anchor < 0) {
            return -1;
        }
        // responder 存的是引擎侧 player（TAG 即队伍），请求者按席位归队后比对：TAG 下同队两席位
        // （本人与 AI 队友）的最近动作都可撤回，与纯单人 TAG 的“整队任意锚点算本方”口径一致
        if (room.soloMode || undoSteps.get(anchor).responder == room.seatTeam(requester.type)) {
            return anchor;
        }
        return -1;
    }

    /** 栈中最近一个动作锚点下标（不分席位），没有则 -1。 */
    protected int lastIndexOfAnyAnchor() {
        for (int i = undoSteps.size() - 1; i >= 0; i--) {
            if (undoSteps.get(i).anchorType != 0) {
                return i;
            }
        }
        return -1;
    }

    /** 本连接当前是否有可撤回的动作（决定客户端撤回图标是否闪动发光提示）：仅当最近一个动作锚点由本方宣言。 */
    protected boolean canUndoFor(ServerConnection conn) {
        if (conn == null || conn.type >= room.seatCount()) {
            return false;
        }
        return lastIndexOfOwnAnchor(conn) >= 0;
    }

    /**
     * 按连接身份下发 STOC_UNDO_STATE（solo 下一条连接占两席位，去重只发一份）。
     * 观战连接不显示撤回入口，故不下发；TAG 四席位则各席各收一份。
     */
    protected void sendUndoStateToAll() {
        ServerConnection p0 = room.players[0];
        for (int i = 0; i < room.seatCount(); i++) {
            ServerConnection p = room.players[i];
            if (p != null && (i == 0 || p != p0)) {
                p.send(STOC_UNDO_STATE, new byte[]{(byte) (canUndoFor(p) ? 1 : 0)});
            }
        }
    }

    void surrender(ServerConnection dp) {
        if (dp.type >= room.seatCount() || pduel == 0L) {
            return;
        }
        if (room.isMultiSeatTag()) {
            // TAG：同队两席位都确认才判负（对齐 tag_duel.cpp Surrender L505-532）：
            // 首个确认只逐席下发 STOC_TEAMMATE_SURRENDER，队友也投降后才真正结束本局
            surrenderTagTeam(dp);
            return;
        }
        int player = dp.type;
        // solo（纯单人）一条连接同时占两个席位，dp.type 只是开局先攻选择归位后的固定席位号，
        // 用它判投降方会出现「回合在 A 侧、投降的却是 B 侧」（客户端每回合把当回合方翻到自己
        // 视角的下方，见 DuelEventHandlerBase.onNewTurn 的 solo 分支），故按服务端从消息流导出的
        // 当前回合玩家判定席位；liveTurnPlayer 在实况与撤回静默重放里都会重写，-1=尚未定档时退回席位号
        if (room.soloMode) {
            int tp = analyzer.liveTurnPlayer;
            if (tp >= 0 && tp <= 1) {
                player = tp;
            }
            Log.i(TAG, "solo surrender: turnPlayer=" + player + " connSeat=" + dp.type
                    + " winner=" + (1 - player));
        }
        byte[] wbuf = new byte[]{(byte) EngineMessage.MSG_WIN, (byte) (1 - player), (byte) 0};
        room.broadcastGameMsg(wbuf);
        if (replay != null) {
            replay.writeMessage(wbuf, wbuf.length);
        }
        if (room.players[player] == room.pplayer[player]) {
            room.matchResult[room.duelCount++] = 1 - player;
            room.tpPlayer = player;
        } else {
            room.matchResult[room.duelCount++] = player;
            room.tpPlayer = 1 - player;
        }
        endDuel();
        duelEndProc();
    }

    /** TAG 逐队投降确认：本席先记账并请队友回应，队友已确认后同队两人一起判负。 */
    private void surrenderTagTeam(ServerConnection dp) {
        int seat = dp.type;
        if (room.surrender[seat]) {
            return;
        }
        int teammate = (seat & 1) == 0 ? seat + 1 : seat - 1;
        if (!room.surrender[teammate]) {
            room.surrender[seat] = true;
            if (room.players[seat] != null) {
                room.players[seat].send(STOC_TEAMMATE_SURRENDER, null);
            }
            if (room.players[teammate] != null) {
                room.players[teammate].send(STOC_TEAMMATE_SURRENDER, null);
            }
            return;
        }
        // winplayermap: 席位 0/1 投降→胜方 1，席位 2/3 投降→胜方 0（引擎侧队伍号）
        int winner = (seat >= 2) ? 0 : 1;
        byte[] wbuf = new byte[]{(byte) EngineMessage.MSG_WIN, (byte) winner, (byte) 0};
        room.broadcastGameMsg(wbuf);
        if (replay != null) {
            replay.writeMessage(wbuf, wbuf.length);
        }
        endDuel();
        duelEndProc();
    }

    /** 计时到点（由 {@link LanGameServer} 的单线程执行器每秒投递一次）。 */
    void timerTick() {
        if (pduel == 0L) {
            return;
        }
        room.timeElapsed++;
        if (room.timeElapsed >= room.timeLimit[room.lastResponse]) {
            int player = room.lastResponse;
            byte[] wbuf = new byte[]{(byte) EngineMessage.MSG_WIN, (byte) (1 - player), (byte) 0x3};
            room.broadcastGameMsg(wbuf);
            if (replay != null) {
                replay.writeMessage(wbuf, wbuf.length);
            }
            if (room.players[player] == room.pplayer[player]) {
                room.matchResult[room.duelCount++] = 1 - player;
                room.tpPlayer = player;
            } else {
                room.matchResult[room.duelCount++] = player;
                room.tpPlayer = 1 - player;
            }
            endDuel();
            duelEndProc();
        }
    }

    void onOpponentLeft(ServerConnection dp) {
        if (room.hostPlayer == dp) {
            room.hostPlayer = null;
        }
        // 对齐 TagDuel::OnPlayerDisconnected：席位表、开局前席位、当前行动席位与投降态一并清理
        for (int i = 0; i < room.players.length; i++) {
            if (room.players[i] == dp) {
                room.players[i] = null;
                room.ready[i] = false;
                room.surrender[i] = false;
            }
            if (room.pplayer[i] == dp) {
                room.pplayer[i] = null;
            }
        }
        for (int i = 0; i < room.curPlayer.length; i++) {
            if (room.curPlayer[i] == dp) {
                room.curPlayer[i] = null;
            }
        }
        room.observers.remove(dp);
        if (pduel != 0L) {
            endDuel();
            room.duelStage = DUEL_STAGE_END;
        }
    }

    void endDuel() {
        if (pduel == 0L) {
            return;
        }
        byte[] yrp = replay.build();
        ServerConnection p0 = room.players[0];
        for (int i = 0; i < room.seatCount(); i++) {
            ServerConnection p = room.players[i];
            // Solo mode: 席位可能共享同一连接，按身份去重只发一份录像（TAG 四席位则各收一份）
            if (p != null && (i == 0 || p != p0)) {
                p.send(STOC_REPLAY, yrp);
            }
        }
        for (ServerConnection o : room.observers) {
            o.send(STOC_REPLAY, yrp);
        }
        stopTimer();
        OcgDuelEngine.endDuel(pduel);
        pduel = 0L;
        // 本局结束：尚未放行的人机播报一并作废
        for (int i = 0; i < room.seatCount(); i++) {
            room.clearPendingAiChat(room.players[i]);
        }
    }

    protected void startTimer() {
        stopTimer();
        timer = Executors.newSingleThreadScheduledExecutor();
        timerTask = timer.scheduleWithFixedDelay(
                () -> room.server.post(this::timerTick), 1000L, 1000L, TimeUnit.MILLISECONDS);
    }

    // === 撤回后的询问延后重挂 ===

    /** 询问重挂前的留白：足够覆盖一次局域网往返，使被丢弃那段的在路上的应答先落地并被状态门吞掉。 */
    protected static final long UNDO_HANG_DELAY_MS = 400L;
    /** 整局重放后等人机把旧答复欠账发完的时限与复查周期：超时则照常挂询问，宁慢不卡（欠账继续由闸门吞）。 */
    protected static final long REPLAY_DEBT_DRAIN_TIMEOUT_MS = 5000L;
    protected static final long REPLAY_DEBT_POLL_MS = 100L;
    /** 保活心跳周期。 */
    protected static final long QUESTION_KEEPALIVE_TICK_MS = 1000L;
    /**
     * 重挂后多久没有任何答复即视为落空。取得比“人看一眼牌再点”略长，避免把正常询问重发一遍；
     * 它只对撤回重挂的那条询问生效，所以不会干扰其它对局节奏。
     */
    protected static final long QUESTION_KEEPALIVE_GRACE_MS = 3000L;
    /** 同一条询问最多重发几份（重发后仍无答复则交给日志与下一轮玩家操作，不再刷盘）。 */
    protected static final int QUESTION_KEEPALIVE_MAX_REDELIVERIES = 3;
    /**
     * 客户端主动索取重发（{@link ServerDuel#onAskResendRequest(ServerConnection)}）时的份数上限：取得比保活心跳略高，
     * 因为它是「客户端确实已经答完并且什么也没等到」的直接证据，而非心跳的超时推测。
     */
    protected static final int ASK_RESEND_MAX_REDELIVERIES = 5;
    /** 撤回重挂询问用的单次定时器（限时为 0 时 {@link #timer} 不存在，不能复用）。 */
    protected ScheduledExecutorService undoHangTimer;
    /** 撤回重挂询问的保活任务（与重挂共用同一个单次定时器，随撤回代次作废）。 */
    protected ScheduledFuture<?> questionKeepAliveTask;
    /** 重挂代次：连续多次撤回时旧任务自动作废，只会挂出最后一次撤回的询问。 */
    protected volatile int undoHangGen;

    protected void stopTimer() {
        if (timerTask != null) {
            timerTask.cancel(false);
            timerTask = null;
        }
        if (timer != null) {
            timer.shutdownNow();
            timer = null;
        }
        // 撤回的延后重挂同理作废（局面已不存在，不得再向客户端挂出询问）
        undoHangGen++;
        if (questionKeepAliveTask != null) {
            questionKeepAliveTask.cancel(false);
            questionKeepAliveTask = null;
        }
        if (undoHangTimer != null) {
            undoHangTimer.shutdownNow();
            undoHangTimer = null;
        }
    }
}
