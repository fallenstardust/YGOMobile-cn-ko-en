package cn.garymb.ygomobile.network.server;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.engine.OcgDuelEngine;

/**
 * 区域刷新（Refresh*）域实现（自 DuelAnalyzer 平移，逻辑零改）：Mzone/Szone/Hand/Grave/Extra/Single
 * 各区的查询、暗置遮蔽与双视角发送。共享掩码常量与字节工具留在 {@link DuelAnalyzer}（同包 static 复用）。
 */
final class DuelZoneRefresh {

    private final DuelAnalyzer analyzer;

    DuelZoneRefresh(DuelAnalyzer analyzer) {
        this.analyzer = analyzer;
    }

    void refreshMzone(int player) {
        refreshMzone(player, DuelAnalyzer.REFRESH_MZONE_FLAG, 1);
    }

    void refreshMzone(int player, int flag, int useCache) {
        refreshMaskedZone(player, OcgDuelEngine.LOCATION_MZONE, flag, useCache);
    }

    void refreshSzone(int player) {
        refreshSzone(player, DuelAnalyzer.REFRESH_SZONE_FLAG, 1);
    }

    void refreshSzone(int player, int flag, int useCache) {
        refreshMaskedZone(player, OcgDuelEngine.LOCATION_SZONE, flag, useCache);
    }

    /** Mzone/Szone 通用：遍历收集暗置段→先发本人→清零暗置段→发对手+观战。 */
    private void refreshMaskedZone(int player, int location, int flag, int useCache) {
        byte[][] pair = fullAndMaskedZone(player, location, flag, useCache);
        // Mzone/Szone 属队级公开信息：真 TAG 下本队两席位都收全量
        //（对齐 tag_duel.cpp RefreshMzone/RefreshSzone 的 players[pid] 与 players[pid+1]）。
        analyzer.broadcaster.sendTeamPairViewAndRecord(player, pair[0], pair[1]);
    }

    /**
     * 一次查询算出同一区的 [全量, 遮蔽] 两份 MSG_UPDATE_DATA（遮蔽版把应隐去卡码的段整段清零）。
     * 拆出来是给「只发给单条连接」的观战快照复用（见 {@link SpectatorSnapshot}），
     * 实况广播路径与本方法的遮蔽判据、剥除揭示位的位置完全一致。
     */
    byte[][] fullAndMaskedZone(int player, int location, int flag, int useCache) {
        byte[] blocks = OcgDuelEngine.queryFieldCard(analyzer.pduel(), player, location, flag, useCache);
        int len = blocks.length;
        List<int[]> hidden = new ArrayList<>();
        int qpos = 0;
        int qlen = 0;
        while (qlen < len && qpos + 4 <= len) {
            int clen = DuelAnalyzer.readInt32(blocks, qpos);
            qpos += 4;
            qlen += clen;
            if (clen <= EngineMessage.LEN_HEADER) {
                continue;
            }
            int position = EngineMessage.getPosition(blocks, qpos + 8);
            boolean hide = EngineMessage.shouldHideFacedownCode(position);
            EngineMessage.stripRevealFlag(blocks, qpos + 8);
            if (hide) {
                hidden.add(new int[]{qpos, clen});
            }
            qpos += clen - 4;
        }
        byte[] full = updateDataPayload(player, location, blocks, len);
        for (int[] seg : hidden) {
            DuelAnalyzer.zeroRange(blocks, seg[0], seg[1] - 4);
        }
        return new byte[][]{full, updateDataPayload(player, location, blocks, len)};
    }

    void refreshHand(int player) {
        refreshHand(player, DuelAnalyzer.REFRESH_HAND_FLAG, 1);
    }

    void refreshHand(int player, int flag, int useCache) {
        byte[][] pair = fullAndMaskedHand(player, flag, useCache);
        analyzer.broadcaster.sendDualViewAndRecord(player, pair[0], pair[1]);
    }

    /** 手卡的 [全量, 遮蔽] 两份载荷：里侧表示的手卡段整块清零（观战与对手只能看到张数） */
    byte[][] fullAndMaskedHand(int player, int flag, int useCache) {
        byte[] blocks = OcgDuelEngine.queryFieldCard(analyzer.pduel(), player, OcgDuelEngine.LOCATION_HAND, flag, useCache);
        int len = blocks.length;
        byte[] full = updateDataPayload(player, OcgDuelEngine.LOCATION_HAND, blocks, len);
        int qpos = 0;
        int qlen = 0;
        while (qlen < len && qpos + 4 <= len) {
            int slen = DuelAnalyzer.readInt32(blocks, qpos);
            qpos += 4;
            qlen += slen;
            if (slen <= EngineMessage.LEN_HEADER) {
                continue;
            }
            int position = EngineMessage.getPosition(blocks, qpos + 8);
            if ((position & EngineMessage.POS_FACEUP) == 0) {
                DuelAnalyzer.zeroRange(blocks, qpos, slen - 4);
            }
            qpos += slen - 4;
        }
        return new byte[][]{full, updateDataPayload(player, OcgDuelEngine.LOCATION_HAND, blocks, len)};
    }

    void refreshGrave(int player) {
        refreshGrave(player, DuelAnalyzer.REFRESH_GRAVE_FLAG, 1);
    }

    void refreshGrave(int player, int flag, int useCache) {
        analyzer.broadcastMsg(gravePayload(player, flag, useCache));
    }

    /** 墓地整区载荷（公开信息，无双视角） */
    byte[] gravePayload(int player, int flag, int useCache) {
        byte[] blocks = OcgDuelEngine.queryFieldCard(analyzer.pduel(), player, OcgDuelEngine.LOCATION_GRAVE, flag, useCache);
        return updateDataPayload(player, OcgDuelEngine.LOCATION_GRAVE, blocks, blocks.length);
    }

    void refreshExtra(int player) {
        refreshExtra(player, DuelAnalyzer.REFRESH_EXTRA_FLAG, 1);
    }

    void refreshExtra(int player, int flag, int useCache) {
        if (analyzer.soloViewerMasked()) {
            // 纯单人隐藏对方信息：额外卡组也按视角双版本——视角方拿全量（自己的额外自己看），
            // 对方只拿遮蔽版（里侧额外卡整块清零），否则回合切换后旧视角方的额外卡码会残留在本端
            byte[][] pair = fullAndMaskedZone(player, OcgDuelEngine.LOCATION_EXTRA, flag, useCache);
            analyzer.recordFrame(pair[0]);
            analyzer.emit(analyzer.room.duelPlayer(player),
                    analyzer.viewerOwns(player) ? pair[0] : pair[1]);
            return;
        }
        byte[] blocks = OcgDuelEngine.queryFieldCard(analyzer.pduel(), player, OcgDuelEngine.LOCATION_EXTRA, flag, useCache);
        // 额外卡组只给该队当前行动席位（对齐 tag_duel.cpp RefreshExtra L1703-1708）
        analyzer.sendToPlayer(analyzer.room.duelPlayer(player),
                updateDataPayload(player, OcgDuelEngine.LOCATION_EXTRA, blocks, blocks.length));
    }

    /**
     * 撤回重同步专用的额外卡组刷新：与 {@link #refreshExtra} 的「只发本人」不同，这里走
     * {@link DuelViewBroadcaster#sendDualViewAndRecord} 双视角发送（本人全量、对手与观战收遮蔽版），
     * 里侧段整块清零（含 flag，客户端 updateQuery 见 flag=0 即整块跳过、维持占位卡的里侧态）。
     * <p>必须有这一步：{@code query_field_info} 的 reload 载荷对五个堆叠区只写张数、不写姿态也不写卡码，
     * 客户端重建出的额外占位卡因此既不知哪几张在堆顶表侧、也无卡码；而额外卡组顶的表侧卡
     * （灵摆怪兽等「以表侧表示回到额外卡组」的卡）是双方可见的公开信息，只发本人会让对手侧
     * 在撤回后把它显示成卡背（用户反馈的「撤回上一步使额外卡组顶表侧灵摆变里侧」）。
     * <p>实时流程仍用 {@link #refreshExtra}（遮蔽语义与逐帧录像序列不变），本方法只在重同步里出现。
     */
    void refreshExtraResync(int player, int flag, int useCache) {
        refreshMaskedZone(player, OcgDuelEngine.LOCATION_EXTRA, flag, useCache);
    }

    /**
     * 撤回重同步专用的除外区刷新：与 {@link #refreshExtraResync} 同法走
     * {@link DuelViewBroadcaster#sendDualViewAndRecord} 双视角发送（本人全量、对手与观战收遮蔽版，
     * 里侧除外段整块清零），遮蔽判据 {@link EngineMessage#shouldHideFacedownCode} 与
     * {@link #refreshSingle} 对非场上区的口径一致。
     * <p>必须有这一步：{@code query_field_info} 的 reload 载荷对五个堆叠区只写张数、不写姿态也不写卡码，
     * 客户端重建出的除外占位卡因此既无卡码也无表侧姿态；而 ocgcore 从不为除外区发区域刷新消息
     *（实况里卡片只靠进出除外区的 MSG_MOVE 逐张携带卡码与姿态），其余四区在重同步批里都有对应的
     * refresh，唯独本区漏掉——于是撤回后我方表侧除外的卡一律退回卡背且点不出详情（用户反馈的
     *「人机/单人局我方表侧除外显示成卡背」）。表侧除外是双方可见的公开信息，本包让双方都拿到
     * 卡码与姿态，卡片随之恢复正面并可点开卡详。
     */
    void refreshRemovedResync(int player, int flag, int useCache) {
        refreshMaskedZone(player, OcgDuelEngine.LOCATION_REMOVED, flag, useCache);
    }

    void refreshSingle(int player, int location, int sequence) {
        refreshSingle(player, location, sequence, DuelAnalyzer.REFRESH_SINGLE_FLAG);
    }

    void refreshSingle(int player, int location, int sequence, int flag) {
        byte[] blocks = OcgDuelEngine.queryCard(analyzer.pduel(), player, location, sequence, flag, 0);
        int len = blocks.length;
        if (len <= EngineMessage.LEN_HEADER) {
            // 空查询：只给所属队的席位（真 TAG 两席），不发另一队与观战（对齐 tag_duel.cpp RefreshSingle L1719-1723）
            byte[] payload = updateCardPayload(player, location, sequence, blocks, len);
            for (ServerConnection c : analyzer.room.teamSeats(player)) {
                analyzer.sendToPlayer(c, payload);
            }
            return;
        }
        int position = EngineMessage.getPosition(blocks, 12);
        // 对齐 single_duel.cpp RefreshSingle L1600：非场上位置只要里侧表示一律遮蔽卡码（含手卡）。
        // 手卡不能豁免：效果从卡组抽卡/随机入手的卡由 MSG_MOVE 清零后，若这里仍按全量下发，
        // 对手会凭这次刷新拿到真实卡码并把该手卡画成正面（信息泄露）；
        // 真正应公开的入手（检索确认、表侧加入手）由 MSG_CONFIRM_CARDS 或表侧姿态自然通过。
        boolean hide = (position & EngineMessage.POS_FACEDOWN) != 0;
        if ((location & EngineMessage.LOCATION_ONFIELD) != 0) {
            hide = EngineMessage.shouldHideFacedownCode(position);
            EngineMessage.stripRevealFlag(blocks, 12);
        }
        byte[] full = updateCardPayload(player, location, sequence, blocks, len);
        int sendLen = len;
        if (hide) {
            DuelAnalyzer.writeInt32(blocks, 0, 16);
            DuelAnalyzer.writeInt32(blocks, 4, DuelAnalyzer.QUERY_CODE_POSITION);
            DuelAnalyzer.writeInt32(blocks, 8, 0); // 清零 code，保留 12..15 姿态
            sendLen = 16;
        }
        byte[] masked = updateCardPayload(player, location, sequence, blocks, sendLen);
        // 场上/非场上单卡刷新同样属队级公开：本队两席位收全量（对齐 tag_duel.cpp L1730-1743）
        analyzer.broadcaster.sendTeamPairViewAndRecord(player, full, masked);
    }

    static byte[] updateDataPayload(int player, int location, byte[] blocks, int len) {
        byte[] d = new byte[len + DuelAnalyzer.MSG_HEADER_LEN];
        d[0] = (byte) EngineMessage.MSG_UPDATE_DATA;
        d[1] = (byte) player;
        d[2] = (byte) location;
        System.arraycopy(blocks, 0, d, DuelAnalyzer.MSG_HEADER_LEN, len);
        return d;
    }

    static byte[] updateCardPayload(int player, int location, int sequence, byte[] blocks, int len) {
        byte[] d = new byte[len + DuelAnalyzer.CARD_HEADER_LEN];
        d[0] = (byte) EngineMessage.MSG_UPDATE_CARD;
        d[1] = (byte) player;
        d[2] = (byte) location;
        d[3] = (byte) sequence;
        System.arraycopy(blocks, 0, d, DuelAnalyzer.CARD_HEADER_LEN, len);
        return d;
    }

    /**
     * 合成一条 MSG_DECK_TOP（player(1) seq(1)=0 code(4)）：code 取卡组顶（sequence = 张数-1）卡码，
     * 高位置口径与 {@code processor.cpp} case 13 一致——顶卡姿态为 POS_FACEUP_DEFENSE（以里侧守备
     * 表示回到卡组、翻转后仍该朝下）时置 bit31，其余情形清 bit31。卡组为空或查询失败返回 null。
     * <p>撤回重同步（{@link UndoQuestionGuard}）与观战中途接入快照（{@link SpectatorSnapshot}）共用。
     */
    static byte[] deckTopPayload(long pduel, int player) {
        int count = OcgDuelEngine.queryFieldCount(pduel, player, OcgDuelEngine.LOCATION_DECK);
        if (count <= 0) {
            return null;
        }
        byte[] blocks = OcgDuelEngine.queryCard(pduel, player, OcgDuelEngine.LOCATION_DECK,
                count - 1, DuelAnalyzer.QUERY_CODE_POSITION, 0);
        // 块布局 [clen(4)][flag(4)][code(4)][position(4)]，与 refreshSingle 同一口径
        if (blocks.length < 16) {
            return null;
        }
        int code = DuelAnalyzer.readInt32(blocks, 8) & 0x7fffffff;
        if (EngineMessage.getPosition(blocks, 12) == OcgDuelEngine.POS_FACEUP_DEFENSE) {
            code |= 0x80000000;
        }
        return ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) EngineMessage.MSG_DECK_TOP)
                .put((byte) player)
                .put((byte) 0)
                .putInt(code)
                .array();
    }

    /**
     * 合成一条 MSG_FIELD_DISABLED（{@code type(1B) + 完整封锁掩码(int32 LE)}）：引擎只在
     * disabled_location 变化时下发且携的是累计整值，重同步/快照末尾重发真值即可让客户端整值落位。
     */
    static byte[] disabledFieldPayload(int mask) {
        return ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) EngineMessage.MSG_FIELD_DISABLED)
                .putInt(mask)
                .array();
    }

    /**
     * 合成一条 MSG_CARD_HINT（{@code infoLocation(int32 LE) hintType(1B) value(int32 LE)}）：字节与
     * ocgcore {@code card::count_turn}（card.cpp L2225-2231）写的完全同构，客户端走的也是实况那一条
     * {@code GameFieldCards.applyCardHint} 落库路径，不需任何新增解析分支。{@code infoLocation} 直接用
     * 引擎原报文里的四字节（前三字节定位卡片，第 4 字节客户端读而不问），供撤回重同步与
     * 观战中途接入快照补发回退点的回合计数（见 {@code UndoQuestionGuard#resyncAfterUndo}）。
     */
    static byte[] cardHintPayload(int infoLocation, int hintType, int value) {
        return ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) EngineMessage.MSG_CARD_HINT)
                .putInt(infoLocation)
                .put((byte) hintType)
                .putInt(value)
                .array();
    }
}
