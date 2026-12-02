package cn.garymb.ygomobile.game.gamefield;
import cn.garymb.ygomobile.game.engine.GameEngine;

import android.util.Log;

import java.nio.ByteBuffer;

import ocgcore.DataManager;
import ocgcore.enums.CardLocation;

/**
 * MSG_RELOAD_FIELD 全场快照重建实现（自 DuelEventHandler 平移，逻辑零改；
 * 对齐 duelclient.cpp L4287-4441）。日志沿用门面 TAG 便于与旧版比对。
 */
public class ReloadFieldBuilder {

    private static final String TAG = "GameEngine";

    private final GameEngine engine;

    public ReloadFieldBuilder(GameEngine engine) {
        this.engine = engine;
    }

    public void apply(ByteBuffer data) {
        // duelclient.cpp MSG_RELOAD_FIELD L4287-4441：断线重连时服务端下发全场快照，
        // 重建双方 场/手/卡组/墓地/除外/额外(含里侧与表侧个数) 全部卡片与连锁信息。
        // 隐藏卡不下发卡码（新建 ClientCard code=0 背面占位，与 C++ CreateCard 一致）。
        if (data == null) return;
        final GameField field = engine.field;
        // 撤回（undo）重同步前快照当回合持续态标注：HINT_ZONE 无效格玫瑰呼吸（hintZoneMask，无限泡影类的
        // 格子变色与格上无效徽记）与 MSG_FIELD_DISABLED 白 X（disabledField）本应存活到回合结束（仅 MSG_NEW_TURN 清），
        // 而撤回链路无通讯重放，field.clear() 会把它们抹掉——同回合撤回后在下面恢复；
        // 快照同时携带逐位的「适用时已登记的发动条数」戳，供恢复时剪除本次被抹掉那次发动所标注的位；
        // 回合数变化（跨回合 reload）则不恢复，保持回合结束的既有清除语义
        final GameField.ZoneMarks prevMarks = field.captureZoneMarks();
        final int prevTurn = field.turnCount;
        field.clear();
        if (data.remaining() < 1) {
            Log.w(TAG, "onReloadField: truncated payload");
            return;
        }
        field.setDuelRule(data.get() & 0xFF);
        for (int i = 0; i < 2; i++) {
            int p = engine.localPlayer(i);
            if (data.remaining() < 4) {
                Log.w(TAG, "onReloadField: truncated at player " + i);
                break;
            }
            int lp = data.getInt();
            field.dInfo.lp[p] = lp;
            field.players[p].lp = lp;
            engine.playerInfos[p].lp = lp;
            // 怪兽区 7 格：present(1) → [position(1) + overlayCnt(1) + 素材占位]
            for (int seq = 0; seq < GameField.MAX_MONSTER_ZONE; seq++) {
                if (data.remaining() < 1) return;
                int present = data.get() & 0xFF;
                if (present == 0) continue;
                if (data.remaining() < 2) return;
                ClientCard card = new ClientCard();
                field.addCard(p, CardLocation.MonsterZone.value(), seq, card);
                card.position = data.get() & 0xFF;
                int ovc = data.get() & 0xFF;
                for (int xyz = 0; xyz < ovc; xyz++) {
                    // C++ L4316-4328：素材仅作占位（reload 载荷不携卡码），sequence 为 overlayed 内索引；
                    // 卡码由紧随其后的 refreshMzone（服务端携 QUERY_OVERLAY_CARD）填入同一占位对象
                    ClientCard x = new ClientCard();
                    card.overlayed.add(x);
                    field.overlayCards.add(x);
                    x.overlayTarget = card;
                    x.location = CardLocation.Overlay.value();
                    x.sequence = card.overlayed.size() - 1;
                    x.owner = p;
                    x.controler = p;
                    // 超量素材恒为表侧公开信息，而 query_field_info 不写素材姿态：留 position=0 会被
                    // 渲染层 isFaceUp() 判为里侧而统一画成卡背（同 onMove 叠放分支对新建素材的
                    // position==0 兼容处理）；叠放层序与旋转由 getCardLocation 的 OVERLAY 分支单独求出，
                    // 此处只影响正/背面贴图的选择
                    x.position = GameField.POS_FACEUP;
                }
            }
            // 魔法陷阱区 8 格：present(1) → [position(1)]（无叠放字段）
            for (int seq = 0; seq < GameField.MAX_SPELL_ZONE; seq++) {
                if (data.remaining() < 1) return;
                int present = data.get() & 0xFF;
                if (present == 0) continue;
                if (data.remaining() < 1) return;
                ClientCard card = new ClientCard();
                field.addCard(p, CardLocation.SpellZone.value(), seq, card);
                card.position = data.get() & 0xFF;
                // 发动方式地证的 reload 版（用户新规格：消掉重同步/观战接入窗口）：
                // MSG_RELOAD_FIELD 每格只写 present+position（field.cpp L91-98）、不写 status，
                // 而核心的 STATUS_ACT_FROM_HAND 本就不下发（card.cpp L335 只放行三位），所以
                // 里侧格＝这张卡是盖放在场的，它下次发动只可能是「盖放发动」：直接预置 actFromSet，
                // 不再依赖后续那条 MSG_POS_CHANGE（撤回重同步与观战中途接入时看不到它，
                // 只能退回协议值而把无限泡影这类卡「盖放的这张卡发动的场合」判错）
                card.actFromSet = (card.position & GameField.POS_FACEDOWN) != 0;
            }
            // deck/hand/grave/removed/extra 五区：各 cnt(1) + cnt 张占位卡（C++ 不读卡详情与 position）
            int[] zoneLocs = {CardLocation.Deck.value(), CardLocation.Hand.value(),
                    CardLocation.Grave.value(), CardLocation.Removed.value(), CardLocation.Extra.value()};
            for (int zone = 0; zone < zoneLocs.length; zone++) {
                if (data.remaining() < 1) return;
                int cnt = data.get() & 0xFF;
                for (int seq = 0; seq < cnt; seq++) {
                    ClientCard card = new ClientCard();
                    card.owner = p;
                    card.controler = p;
                    field.addCard(p, zoneLocs[zone], seq, card);
                }
            }
            // 额外卡组表侧张数（在上方 extra 占位卡全部入堆后赋值，避免 addCard 自增干扰）
            if (data.remaining() < 1) return;
            field.extraPCount[p] = data.get() & 0xFF;
            // 额外卡组顶的表侧卡（灵摆怪兽等「以表侧表示回到额外卡组」的卡）朝向补齐：
            // query_field_info 对五个堆叠区只写张数、不写姿态，上面的占位循环因此把每张额外卡都建成
            // position=0（里侧）；而 client_field.cpp AddCard 的层序不变量是「里侧在下方、表侧连续集中在
            // 堆顶」，extra_p_count 正是堆顶那连续几张的张数，故按它把末尾 pcount 张钉成表侧。
            // 不补就会在撤回重同步后把堆顶本该表侧的灵摆画成卡背（用户反馈的问题2）。
            // 精确姿态与其卡码由紧随其后的 refreshExtraResync（服务器双视角下发）校正。
            int pcount = field.extraPCount[p];
            if (pcount > 0) {
                int extraCnt = field.getCardCount(p, CardLocation.Extra.value());
                for (int seq = Math.max(0, extraCnt - pcount); seq < extraCnt; seq++) {
                    ClientCard x = field.getCard(p, CardLocation.Extra.value(), seq);
                    if (x != null) x.position = GameField.POS_FACEUP;
                }
            }
        }
        // C++ L4378：RefreshAllCards 重算全场落点（场上/手卡/墓地/除外/额外摆放位置即此恢复）
        field.refreshAllCards();
        // 堆叠已按快照张数全量重建：刷新自愈留存，否则上面 clear() 登记的待自愈标记
        // 会在下一次场景变更时把刚重建好的卡组/额外再按重载前的旧张数抹平重建一次
        field.syncStartPiles();
        // 链信息：cnt(1) + cnt×[code(4) pcc pcl pcs subs cc cl cs(各1) desc(4)]
        int chainCnt = 0;
        if (data.remaining() >= 1) {
            chainCnt = data.get() & 0xFF;
        }
        GameField.ChainInfo lastChain = null;
        for (int i = 0; i < chainCnt; i++) {
            if (data.remaining() < 15) {
                Log.w(TAG, "onReloadField: truncated chain " + i);
                break;
            }
            int code = data.getInt();
            int pcc = engine.localPlayer(data.get() & 1);
            int pcl = data.get() & 0xFF;
            int pcs = data.get() & 0xFF;
            int subs = data.get() & 0xFF;
            int cc = engine.localPlayer(data.get() & 1);
            int cl = data.get() & 0xFF;
            int cs = data.get() & 0xFF;
            int desc = data.getInt();
            GameField.ChainInfo ci = new GameField.ChainInfo();
            ci.chainCard = field.getCard(pcc, pcl, pcs, subs);
            ci.code = code;
            ci.desc = desc;
            ci.controler = cc;
            ci.location = cl;
            ci.sequence = cs;
            ci.solved = false;
            field.chains.add(ci);
            lastChain = ci;
        }
        // C++ L4433-4436：存在链时写入事件提示串（sys 1609 + 最后一条链卡名）
        if (lastChain != null) {
            field.eventString = DataManager.get().formatSystemString(1609,
                    "【%s】的连锁发动", DataManager.get().getName(lastChain.code));
        }
        // 撤回（CTOS_UNDO）重同步：field.clear() 已把回合数/阶段归零，而 MSG_RELOAD_FIELD 本身
        // 不携这两项，故从 STOC_UNDO_ACK 暂存值回填（非撤回触发的 reload 不会有 latch，行为不变）
        final boolean undoResync = engine.applyUndoResync(field);
        if (undoResync && prevTurn > 0) {
            final int kept = engine.undoKeptChainEvents();
            if (field.turnCount == prevTurn) {
                // 同回合撤回：恢复被 clear() 抹掉的无效格标注与变色，FieldBoardRenderer 的
                // 玫瑰呼吸/白 X 动画随即继续显示（animTime 相位连续，无需额外重建）；
                // 本次被回退的那一段里才适用的标注（条数戳 > 保留条数）不恢复：无限泡影变回未使用
                // 效果时格子恢复常规颜色并去掉无效徽记，封区效果变回未使用时去掉白 X，
                // 直到该效果下次适用时由新的 HINT_ZONE / MSG_FIELD_DISABLED 重新标注
                field.restoreZoneMarks(prevMarks, kept);
            } else {
                // 跨回合撤回（评审 Minor）：hintZoneMask 是回合级，随回合推进维持「新回合清除」
                // 既有语义不复活；disabledField 是决斗级持续态且重同步不重发 MSG_FIELD_DISABLED，
                // 无条件回填后同样按戳剪除，否则仍在封区的格子白 X 凭空消失
                field.restoreDisabledMarks(prevMarks, kept);
            }
        }
        // 为本端补发全场快照的客户端如果不是对局参与者（决斗中途才接入的观战），它从未收过
        // STOC_DUEL_START/MSG_START，不在此补齐语境就会一直停在等待界面（方法内部按席位与
        // duelStarted 自行闸门，正常对局的 reload 走到这里是空操作）。
        engine.enterSpectatorDuelFromSnapshot();
        engine.mainHandler.post(() -> {
            if (engine.listener != null) {
                engine.listener.onFieldChanged();
                engine.listener.onPlayerInfoUpdated(0);
                engine.listener.onPlayerInfoUpdated(1);
                if (undoResync) {
                    // 回合方高亮与阶段文本随回退后的值重刷（同 performSpectatorSwap 的收尾三连）
                    engine.listener.onTurnStarted(field.currentPlayer);
                    engine.listener.onPhaseChanged(field.currentPhase);
                }
            }
        });
    }
}
