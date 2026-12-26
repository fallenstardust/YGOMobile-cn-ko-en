package cn.garymb.ygomobile.network.server;

import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;

import cn.garymb.ygomobile.engine.OcgDuelEngine;
import cn.garymb.ygomobile.network.YGOProtocol;

/**
 * 观战中途接入时的定向局面快照：开局堆叠只由 {@code MSG_START}（双方另有 {@code STOC_DECK_COUNT}）
 * 建立，而这两者都只在开局那一刻下发一次，决斗开始后才连入的观战席位收不到，于是场上只剩背景板、
 * 双方卡组与额外一律空堆（用户反馈：中途进房观战看不到开局堆叠）。本类把“当前局面”按观战应见的
 * 遮蔽口径，一次性定向补给那一条连接：
 * <ol>
 * <li>{@code STOC_DECK_COUNT}：双方卡组/额外<b>此刻</b>的张数（{@code sidec} 恒 0——除外区的副卡组
 * 占位只属开局前语境，中途填占位会把真实除外卡的张数顶歪）。先它一发，即使后面的快照批次有任何
 * 一环落空，堆叠也已立起来；</li>
 * <li>{@code MSG_RELOAD_FIELD}（{@code query_field_info}）：双方 LP、场上各区占位与姿态、五堆叠区
 * 张数、额外表侧数与进行中的连锁——与撤回重同步、断线重连用的是同一条通道，客户端
 * {@code ReloadFieldBuilder} 已完整实现；</li>
 * <li>六区 ×两玩家的 {@code MSG_UPDATE_DATA} 遮蔽版：reload 帧只写张数不写卡码与姿态，卡码由这批
 * 刷新补齐（MZONE 用 {@link DuelAnalyzer#RESYNC_MZONE_FLAG} 以带上超量素材卡码；手卡与里侧除外、
 * 里侧额外按实况同一判据清零，观战不得看到任何私有卡码）；</li>
 * <li>卡组翻转态（天变地异）与场地封锁（白 X）：reload 帧同样不携这两项，按 {@code analyze} 一路
 * 维护下来的引擎真值补发，否则中途接入的观战看到是“没翻转、没封锁”的局面；回合计数（既不入 reload
 * 帧也无 {@code QUERY_*} 位）同理由 {@code liveTurnHints} 逐格补发；</li>
 * <li>{@code STOC_FIELD_FINISH} 收尾，载荷 {@code [turn][currentPlayer][phase(u16 LE)][viewSwap]}——
 * reload 帧不携这三项，客户端据此回填回合数/回合方/阶段并切进决斗界面；{@code viewSwap} 是本局
 * 是否换过边（{@code players[0] != pplayer[0]}），相当于开局帧 {@code playertype} 高位的 0x11，
 * 中途接入的观战没收到开局帧，靠它把两侧定到与局内真值一致的边上。</li>
 * </ol>
 * 全部包只经该连接自己的 {@link ServerConnection#send} 出网，不接 {@code DuelViewBroadcaster}：
 * 因此既不会打扰已在对局中的席位（他们收到 reload 会被清场重建、回合数归零），也天然不写录像。
 * <p>两类窗口分别处理：{@code DUELING}（引擎在跑）发上述完整批次；{@code SIDING / FINGER / FIRSTGO}
 *（上一局引擎已 end_duel、下一局还没装载）只发 {@code STOC_DECK_COUNT}，按 {@code room.decks[]}
 * 给出下一局将要装载的卡组尺寸——否则在这段窗口进场的观战整段既无 reload 也无开局帧，
 * 场地上连卡组与额外堆叠都没有（用户反馈：中途进入正在换副卡组的当口，依旧看不到双方卡组）。
 */
final class SpectatorSnapshot implements YGOProtocol {

    // 保持与对局日志同一标识，便于按房间时序串联排查
    private static final String TAG = "DuelAnalyzer";

    private final DuelAnalyzer analyzer;

    SpectatorSnapshot(DuelAnalyzer analyzer) {
        this.analyzer = analyzer;
    }

    /**
     * 只在“引擎正在跑这一局”时补发全量快照；引擎尚未装载的当口（换 side / 猜拳 / 选先攻）
     * 退而补一份卡组与额外的张数包；未开局与已收尾阶段不发。
     */
    void sendTo(ServerConnection sink) {
        if (sink == null) {
            return;
        }
        GameRoom room = analyzer.room;
        long pduel = analyzer.pduel();
        if (pduel == 0L) {
            // 换 side 当口进场的观战：上一局的引擎已随 endDuel 销毁，而下一局还没装载，既没有
            // reload 也没有开局帧可建堆（旧闸门只在 DUELING 才补发，于是这一整段场地上连卡组与
            // 额外都没有）——先按房间已装载的卡组给一份张数包，真正的场面由新一局的开局帧覆盖重建
            if (room.duelStage == DUEL_STAGE_SIDING || room.duelStage == DUEL_STAGE_FINGER
                    || room.duelStage == DUEL_STAGE_FIRSTGO) {
                sink.send(STOC_DECK_COUNT, pendingDeckCountPayload(room));
            }
            return;
        }
        if (room.duelStage != DUEL_STAGE_DUELING) {
            return;
        }
        byte[] reload = OcgDuelEngine.queryFieldInfo(pduel);
        // 帧头 = MSG_RELOAD_FIELD + duel_rule，再两玩家各一段，至少 3 字节
        if (reload == null || reload.length < 3) {
            Log.w(TAG, "spectator snapshot: queryFieldInfo empty, deck count only");
            sink.send(STOC_DECK_COUNT, deckCountPayload(pduel));
            return;
        }
        sink.send(STOC_DECK_COUNT, deckCountPayload(pduel));
        sink.send(STOC_GAME_MSG, reload);
        for (int p = 0; p < 2; p++) {
            sink.send(STOC_GAME_MSG,
                    analyzer.zoneRefresh.fullAndMaskedZone(p, OcgDuelEngine.LOCATION_MZONE,
                            DuelAnalyzer.RESYNC_MZONE_FLAG, 0)[1]);
            sink.send(STOC_GAME_MSG,
                    analyzer.zoneRefresh.fullAndMaskedZone(p, OcgDuelEngine.LOCATION_SZONE,
                            DuelAnalyzer.RESYNC_SZONE_FLAG, 0)[1]);
            sink.send(STOC_GAME_MSG,
                    analyzer.zoneRefresh.fullAndMaskedHand(p, DuelAnalyzer.REFRESH_HAND_FLAG, 0)[1]);
            sink.send(STOC_GAME_MSG,
                    analyzer.zoneRefresh.gravePayload(p, DuelAnalyzer.REFRESH_GRAVE_FLAG, 0));
            sink.send(STOC_GAME_MSG,
                    analyzer.zoneRefresh.fullAndMaskedZone(p, OcgDuelEngine.LOCATION_REMOVED,
                            DuelAnalyzer.REFRESH_REMOVED_FLAG, 0)[1]);
            sink.send(STOC_GAME_MSG,
                    analyzer.zoneRefresh.fullAndMaskedZone(p, OcgDuelEngine.LOCATION_EXTRA,
                            DuelAnalyzer.REFRESH_EXTRA_FLAG, 0)[1]);
        }
        if (analyzer.liveDeckReversed) {
            sink.send(STOC_GAME_MSG, new byte[]{(byte) EngineMessage.MSG_REVERSE_DECK});
            for (int p = 0; p < 2; p++) {
                byte[] top = DuelZoneRefresh.deckTopPayload(pduel, p);
                if (top != null) {
                    sink.send(STOC_GAME_MSG, top);
                }
            }
        }
        if (analyzer.liveDisabledField != 0) {
            sink.send(STOC_GAME_MSG, DuelZoneRefresh.disabledFieldPayload(analyzer.liveDisabledField));
        }
        // 回合计数（CHINT_TURN）同样不在 reload 与查询载荷里，中途接入的观战从未见过实况那几条
        // MSG_CARD_HINT，按服务端逐格留存的当前真值补发一次，否则他看到的卡永远不带「还剩 n 个回合」
        for (Map.Entry<Integer, int[]> hint : analyzer.liveTurnHints.entrySet()) {
            int[] stored = hint.getValue();
            if (stored == null || stored[1] == 0) {
                continue;
            }
            sink.send(STOC_GAME_MSG,
                    DuelZoneRefresh.cardHintPayload(stored[0], EngineMessage.CHINT_TURN, stored[1]));
        }
        sink.send(STOC_FIELD_FINISH, finishPayload());
    }

    /**
     * STOC_DECK_COUNT 载荷（12 字节 int16[6]）：按引擎侧 player 原序 {@code [m0,e0,0,m1,e1,0]}。
     * 客户端 {@code onDeckCount} 用字面 0/1 建堆（对齐 duelclient.cpp STOC_DECK_COUNT），而中途接入
     * 的观战没有开局帧可供推断视角，{@code duelIsFirst} 恒为默认值（先攻方在本地 0 号位），
     * 故这里不需要像发给 players[1] 那样交换前后半。
     */
    private static byte[] deckCountPayload(long pduel) {
        ByteBuffer b = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        for (int p = 0; p < 2; p++) {
            b.putShort((short) OcgDuelEngine.queryFieldCount(pduel, p, OcgDuelEngine.LOCATION_DECK));
            b.putShort((short) OcgDuelEngine.queryFieldCount(pduel, p, OcgDuelEngine.LOCATION_EXTRA));
            b.putShort((short) 0);
        }
        return b.array();
    }

    /**
     * 引擎未跑时的堆叠张数（换 side / 猜拳 / 选先攻窗口）：口径与 {@code ServerDuelBase.startDuel}
     * 的装载顺序一致——非 TAG 为 decks[0]/decks[1]，TAG 的引擎 p0=decks[0]、p1=decks[3]
     *（队友卡组走 new_tag_card 不进 list_main，因此不计入），sidec 恒 0。
     * 换 side 还没提交的席位读到的是上一局的卡组，尺寸可能不同，由新一局开局帧自行纠正。
     */
    private static byte[] pendingDeckCountPayload(GameRoom room) {
        PlayerDeck d0 = room.decks[0];
        PlayerDeck d1 = room.decks[room.tagMode ? 3 : 1];
        ByteBuffer b = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) d0.mainCount());
        b.putShort((short) d0.extraCount());
        b.putShort((short) 0);
        b.putShort((short) d1.mainCount());
        b.putShort((short) d1.extraCount());
        b.putShort((short) 0);
        return b.array();
    }

    /**
     * STOC_FIELD_FINISH 载荷：回合数 / 回合方（协议侧索引，未知填 0xFF）/ 阶段位掩码 / 本局是否换过边。
     * <p>换边真值取 {@code players[0] != pplayer[0]}：{@code pplayer} 存猜拳前的 Lobby 座位序，
     * TPResult 选后攻时会整队交换 {@code players[]}（单局换 0↔1，TAG 换 0↔2 与 1↔3），两数不等即
     * 本局换过边——与 {@code duelEndProc} 判“要不要换回来”用的是同一个谓词。
     */
    private byte[] finishPayload() {
        int turn = analyzer.liveTurnCount;
        if (turn < 0) {
            turn = 0;
        } else if (turn > 0xFF) {
            turn = 0xFF;
        }
        int cur = analyzer.liveTurnPlayer < 0 ? 0xFF : analyzer.liveTurnPlayer;
        GameRoom room = analyzer.room;
        int viewSwap = room.players[0] != null && room.pplayer[0] != null
                && room.players[0] != room.pplayer[0] ? 1 : 0;
        return ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) turn)
                .put((byte) cur)
                .putShort((short) analyzer.livePhase)
                .put((byte) viewSwap)
                .array();
    }
}
