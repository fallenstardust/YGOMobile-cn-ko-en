package cn.garymb.ygomobile.game.engine;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.MoveEventApplier;
import cn.garymb.ygomobile.game.gamefield.ReloadFieldBuilder;
import cn.garymb.ygomobile.game.gamefield.TagSwapApplier;
import cn.garymb.ygomobile.game.gamefield.GameTopInfoManager;

import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.dialogs.duel.DuelLogDialog;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.DataManager;
import ocgcore.StringManager;
import ocgcore.enums.CardLocation;

/**
 * === 场地事件消息处理（MSG_* 场地/连锁/LP/攻击等事件，对齐 gframe duelclient.cpp ClientAnalyze） ===
 * 自 GameEngine 拆分而来。实现 GameMessageParser.MessageHandler：
 * - 场地事件类方法在此直接实现；
 * - 选择/提示类方法（实现已合并至 GameMessageParser）转发 engine.messageParser；
 * - 召唤动画类方法（拆入 SummonAnimationManager）转发 engine.summonAnim。
 * - 卡组/手卡堆动画方法（拆入 DeckHandMotionManager）转发 engine.deckMotion。
 */
public class DuelEventHandler extends DuelEventHandlerBase {

    /** duelclient.cpp MSG_CARD_HINT L4127 的 WaitFrameSignal(30)：回合计数居中动画的持帧时长，
     *  也是该卡 is_highlighting 青框的收回时长（17ms/帧，与 counterAction 同一换算）；
     *  与 SpecEffectOverlay.showCounter 的 16 帧放大 + 14 帧定格同长 */
    private static final long TURN_COUNTER_FRAMES = 30L;
    /** duelclient.cpp MSG_ADD/REMOVE_COUNTER 的 WaitFrameSignal(40)：指示物增减青框时长，
     *  与 showActionMessage 的 40 帧屏障同长 */
    private static final long COUNTER_FRAMES = 40L;
    /** duelclient.cpp MSG_RANDOM_SELECTED L3484-3486 的 WaitFrameSignal(30)：随机选卡青框时长 */
    private static final long RANDOM_SELECTED_FRAMES = 30L;
    /**
     * 青框高亮的到期登记（指示物增减 / 随机选卡 / 回合计数 / 场上确认揭示 / 灵摆刻度闪动共用）：
     * C++ 靠消息线程 {@code WaitFrameSignal(N)} 阻塞把「高亮 + 表现」一起收口，本端表现是异步的，
     * 高亮只能挂 postDelayed。不留句柄就有两类残留：同一张卡被连续点亮时前一个定时器提前熄掉后一个；
     * 新局开场/屏幕旋转重建覆盖层后旧定时器照样到期（对已作废的卡与视图再发一次
     * onFieldChanged，并持有旧 ClientCard 引用）。键即卡实例（ClientCard 从不池化复用、也未
     * 覆写 equals/hashCode，身份语义天然唯一）。仅主线程读写（消息派发链与各处排程都在主线程）。
     */
    private final HashMap<ClientCard, Runnable> highlightClosers = new HashMap<>();

    /**
     * Constructor (public entry of the split chain; the assignment lives
     * in the base layer).
     */
    public DuelEventHandler(GameEngine engine) {
        super(engine);
    }

    @Override
    public void onCancelTarget(int c1ctrl, int c1loc, int c1seq, int c2ctrl, int c2loc, int c2seq) {
        // duelclient.cpp MSG_CANCEL_TARGET L3718-3743：双向摘除，并对位清理悬停态图标标记
        ClientCard c1 = engine.field.getCard(engine.localPlayer(c1ctrl & 1), c1loc, c1seq);
        ClientCard c2 = engine.field.getCard(engine.localPlayer(c2ctrl & 1), c2loc, c2seq);
        if (c1 != null && c2 != null) {
            c1.targetCards.remove(c2);
            c2.ownerTarget.remove(c1);
            c2.is_showtarget = false;
        }
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    @Override
    public void onPayLpCost(int player, int cost) {
        int p = engine.localPlayer(player & 1);
        int fin = Math.max(0, engine.field.players[p].lp - cost);
        engine.field.players[p].lp = fin;
        // 对齐 duelclient.cpp MSG_PAY_LPCOST L3755-3763：SFX.DAMAGE + lpccolor=0xff0000ff（蓝）、lpcstring="-cost"、
        // WaitFrameSignal(30)+lpframe=10+WaitFrameSignal(11)——支付基本分同样先浮字再扣减；startLpChange(showText=true)
        // 同步置 lpPending，统一动画屏障据此暂缓后续消息（如随后场上怪兽被破坏离场的 MSG_MOVE）
        engine.soundManager.playSoundEffect(SoundManager.SFX.DAMAGE);
        engine.field.startLpChange(p, fin, LP_COST_BLUE, "-" + cost, true);
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onPlayerInfoUpdated(p);
        });
    }

    @Override
    public void onAddCounter(int type, int ctrl, int loc, int seq, int count) {
        // duelclient.cpp MSG_ADD_COUNTER L3774-3795：控制方先经 LocalPlayer 转本地视角索引（旧实现
        // 直用协议索引，后攻方与观战切视角后指示物会落到对面半场），同类型计数为累加而非覆盖
        int localCtrl = engine.localPlayer(ctrl & 1);
        ClientCard card = engine.field.getCard(localCtrl, loc, seq);
        if (card == null)
            return;
        Integer cur = card.counters.get(type);
        card.counters.put(type, (cur == null ? 0 : cur) + count);
        counterAction(type, card, 1617, "[%s]获得了%d个指示物[%s]", count);
    }

    @Override
    public void onRemoveCounter(int type, int ctrl, int loc, int seq, int count) {
        // duelclient.cpp MSG_REMOVE_COUNTER L3797-3818：同样先转本地视角索引，并按本次取除量
        // 递减（旧实现直接 remove 整个类型，部分取除会把剩下的指示物一并抹掉）
        int localCtrl = engine.localPlayer(ctrl & 1);
        ClientCard card = engine.field.getCard(localCtrl, loc, seq);
        if (card == null)
            return;
        Integer cur = card.counters.get(type);
        int left = (cur == null ? 0 : cur) - count;
        if (left <= 0)
            card.counters.remove(type);
        else
            card.counters.put(type, left);
        counterAction(type, card, 1618, "[%s]失去了%d个指示物[%s]", count);
    }

    /**
     * 指示物增减的同步表现（对齐 duelclient.cpp L3784-3794 / L3807-3817）：音效 +
     * 居中动作文本（GetSysString(1617/1618)，携带卡名与指示物名）+ 该卡 is_highlighting 青框
     * 持续 WaitFrameSignal(40) 后自动清除；回放快进（instantPlace）与纯消息回放只落数据不跑动画。
     */
    private void counterAction(int type, ClientCard card, int sysIndex, String defText, int count) {
        // 回放快进/上一步重算（instantPlace）：与 duelclient.cpp 的 isReplaySkiping 分支同构，
        // 只落计数不跑音效/居中文本/青框，避免每次重算刷一叠指示物动画
        if (engine.field.instantPlace) {
            engine.mainHandler.post(() -> {
                if (engine.listener != null) engine.listener.onFieldChanged();
            });
            return;
        }
        engine.soundManager.playSoundEffect(sysIndex == 1617
                ? SoundManager.SFX.COUNTER_ADD : SoundManager.SFX.COUNTER_REMOVE);
        String name = DataManager.get().getName(card.code);
        engine.messageParser.showActionMessage(DataManager.get().formatSystemString(sysIndex, defText,
                name, count, DataManager.get().getCounterName(type)));
        // 与 showActionMessage 的 40 帧屏障同时长，到点收青框（高亮不参与闸门判定，必须自带收尾）；
        // 统一经 lightCard 登记：同一张卡连续增减指示物时，前一次定时器不会误熄后一次的青框，
        // 且新局/转屏可由 cancelPendingHighlights 一并撤下
        lightCard(card, COUNTER_FRAMES);
    }

    @Override
    public void onAttack(int aCtrl, int aLoc, int aSeq, int dCtrl, int dLoc, int dSeq) {
        // 对齐 duelclient.cpp MSG_ATTACK L3830-3860：有目标攻怪音效 ATTACK，直接攻击音效 DIRECT_ATTACK
        ClientCard atkCard = engine.field.getCard(engine.localPlayer(aCtrl & 1), aLoc & 0x7f, aSeq);
        if (atkCard == null) {
            // Fallback: try raw controler (in case localPlayer mapping edge case)
            atkCard = engine.field.getCard(aCtrl & 1, aLoc & 0x7f, aSeq);
        }
        if (atkCard == null) {
            Log.w(TAG, "onAttack: attacker card not found ctrl=" + aCtrl + " loc=" + aLoc + " seq=" + aSeq);
        }
        String atkName = atkCard != null ? DataManager.get().getName(atkCard.code) : "";
        boolean skipArc = engine.field.instantPlace; // 回放快进重排：不写弧线、不持闸
        /** 战斗阶段点击「攻击宣言」选中的怪兽：cmdFlag 已清空但尚未进入 arcAttacker 前需隐藏其 attack 箭头；
         *   该卡通讯中还有剩余攻击次数时会重新显示（见 CardOverlayRenderer.drawFieldCardOverlays 对 selectAttacking 的判断）。 */
        engine.field.selectAttacking = atkCard;
        // 本端已走到攻击结算：按 C++ 口径收掉卡上的「可攻击」标志（duelclient.cpp SendResponse 对
        // BATTLECMD 应答调 ClearCommandFlag），否则绿色弧播完到下一条战斗指令之间，其余仍可攻击
        // 怪兽的 attack.png 上下浮动箭头会重新出现（用户反馈：弧动画开始时浮动攻击贴图应立刻消失）。
        // 只碰攻击集，发动/召唤/切阶段等其余标志保持原样，下一条询问重设
        engine.clearAttackCommands();
        if (dLoc != 0) {
            engine.soundManager.playSoundEffect(SoundManager.SFX.ATTACK);
            ClientCard defCard = engine.field.getCard(engine.localPlayer(dCtrl & 1), dLoc & 0x7f, dSeq);
            String defName = defCard != null ? DataManager.get().getName(defCard.code) : "";
            engine.hintManager.setEventString(1619, "[%s]攻击[%s]", atkName, defName);
            // 记录绿色攻击弧端点（攻击者→目标），GameFieldView 在约 0.9s 内绘制流动弧
            if (!skipArc) {
                engine.field.arcAttacker = atkCard;
                engine.field.arcTarget = defCard;
                engine.field.arcStartMs = System.currentTimeMillis();
                // selectAttacking 已移入 arcAttacker，立即清零
                engine.field.selectAttacking = null;
            }
        } else {
            engine.soundManager.playSoundEffect(SoundManager.SFX.DIRECT_ATTACK);
            engine.hintManager.setEventString(1620, "[%s]直接攻击", atkName);
            // 直接攻击：无目标卡，弧落到对方手牌行一侧（duelclient.cpp L3850-3853）
            if (!skipArc) {
                engine.field.arcAttacker = atkCard;
                engine.field.arcTarget = null;
                engine.field.arcStartMs = System.currentTimeMillis();
                // selectAttacking 已移入 arcAttacker，立即清零
                engine.field.selectAttacking = null;
            }
        }
        // 对齐 duelclient.cpp MSG_ATTACK L3864 WaitFrameSignal(40)：弧光展示期内关闭闸门，
        // 后续伤害步骤/询问弹窗不得抢先于弧线展示（直接攻击无卡片动画屏障，旧实现弧被弹窗
        // 遮挡几乎不可见；攻怪因伴随 MSG_MOVE 动画而受影响较小）
        if (!skipArc) {
            engine.animHoldUntilMs = System.currentTimeMillis() + GameEngine.ATTACK_HOLD_MS;
        }
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    @Override
    public void onBattle(int atkAtk, boolean atkPos, int defAtk, boolean defPos) {
        Log.d(TAG, "Battle: " + atkAtk + " vs " + defAtk);
    }

    @Override
    public void onAttackDisabled() {
        // 对齐 duelclient.cpp MSG_ATTACK_DISABLED L3910：sys1621「攻击被无效」（无占位符，C++ 传入的卡名参数被忽略）
        engine.hintManager.setEventString(1621, "攻击被无效");
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    @Override
    public void onDamageStepStart() {
        Log.d(TAG, "Damage step start");
    }

    @Override
    public void onDamageStepEnd() {
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    @Override
    public void onMissedEffect(int code, int ctrl, int loc, int seq, int effectId) {
        Log.w(TAG, "Missed effect: code=" + code + " effectId=" + effectId);
        // 对齐 duelclient.cpp MSG_MISSED_EFFECT L3919-3924：sys1622「[%ls]错过时点」用 GetName(code) 填充，携带卡代码
        DuelLogDialog.addLog(DuelLogDialog.sysFormat(1622, "[%s]错过时点", DataManager.get().getName(code)), code);
    }

    @Override
    public void onTossCoin(int player, int count, ByteBuffer results) {
        engine.soundManager.playSoundEffect(SoundManager.SFX.COIN);
        // 对齐 duelclient.cpp MSG_TOSS_COIN L3926-3946：掷硬币结果记入日志
        StringManager sm = DataManager.get().getStringManager();
        StringBuilder sb = new StringBuilder(sm.getSystemString(1623, "掷硬币："));
        for (int i = 0; i < count && results.remaining() >= 1; i++) {
            int res = results.get() & 0xFF;
            sb.append('[')
                    .append(res != 0 ? sm.getSystemString(60, "正面") : sm.getSystemString(61, "反面"))
                    .append(']');
        }
        DuelLogDialog.addLog(sb.toString());
    }

    @Override
    public void onTossDice(int player, int count, ByteBuffer results) {
        engine.soundManager.playSoundEffect(SoundManager.SFX.DICE);
        // 对齐 duelclient.cpp MSG_TOSS_DICE L3948-3968：掷骰子结果记入日志
        StringBuilder sb = new StringBuilder(
                DataManager.get().getStringManager().getSystemString(1624, "掷骰子："));
        for (int i = 0; i < count && results.remaining() >= 1; i++) {
            sb.append('[').append(results.get() & 0xFF).append(']');
        }
        DuelLogDialog.addLog(sb.toString());
    }

    @Override
    public void onRockPaperScissors(int player) {
        // duelclient.cpp MSG_ROCK_PAPER_SCISSORS L3973-3980：席位号在 C++ 侧读入即弃并弹 wHand，
        // 本端同样一律弹猜拳窗（内置服务端只把该询问发给被问席位，见 DuelAnalyzer L731-737）；
        // 应答是 CTOS_RESPONSE 的 int32 1/2/3，不是开局握手层的 CTOS_HAND_RESULT
        //（区分源 event_handler.cpp BUTTON_HAND L42-58：curMsg==MSG_ROCK_PAPER_SCISSORS 走 SetResponseI，
        // 否则才 SendPacketToServer(CTOS_HAND_RESULT)）。
        // 回放无需在此早退：isSelectable(132) 已为真→ isNoFeed 拦在投喂层，由录制响应直接喂回引擎
        //（对齐 replay_mode.cpp L758-761 的 ReadReplayResponse 而非 ClientAnalyze）
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(132, null);
        });
    }

    @Override
    public void onHandRes(int res) {
        // duelclient.cpp MSG_HAND_RES L3982-3997：低 2bit 为引擎 P0 手势、其后 2bit 为引擎 P1 手势
        //（各取 1=剪刀 2=石头 3=布，与 RPSDialog.HAND_* 常量同值），C++ 按 dInfo.isFirst 定出「我方」
        // 再塞进 showcardcode 低/高 16 位走 showcard=100 绘制；此处同构换算为本方/对方手势后交 UI 播动画
        if (engine.field.instantPlace || engine.replaySkip) return; // C++ 的 isReplaySkiping 分支只吃包不演
        int hand0 = res & 0x3;
        int hand1 = (res >> 2) & 0x3;
        final boolean first = engine.isDuelFirst();
        final int myHand = first ? hand0 : hand1;
        final int oppHand = first ? hand1 : hand0;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onDuelRpsResult(myHand, oppHand);
        });
    }

    @Override
    public void onRandomSelected(int count, ByteBuffer data) {
        // duelclient.cpp MSG_RANDOM_SELECTED L3462-3486：逐条 (c,l,s,ss) 取被选卡（overlay 取素材），
        // 非回放快进时响 DICE 并 is_highlighting 青框 30 帧后收回——旧实现连消息都未解析，
        // 随机选卡（如随机丢弃/随机除外/轮盘类效果）既无声也无高亮，与桌面版不一致
        if (data == null || count <= 0) return;
        final List<ClientCard> lit = new ArrayList<>();
        for (int i = 0; i < count && data.remaining() >= 4; i++) {
            int ctrl = engine.localPlayer(data.get() & 1);
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            int sub = data.get() & 0xFF;
            ClientCard c = (loc & CardLocation.Overlay.value()) != 0
                    ? engine.field.getCard(ctrl, loc & 0x7f, seq, sub)
                    : engine.field.getCard(ctrl, loc, seq);
            if (c != null && !lit.contains(c)) lit.add(c);
        }
        // C++ 的 isReplay && isReplaySkiping 分支只吃包不演：本端由 instantPlace/replaySkip 同义把握，
        // 快进重算只取卡不响也不亮框
        if (lit.isEmpty() || engine.field.instantPlace || engine.replaySkip) return;
        engine.soundManager.playSoundEffect(SoundManager.SFX.DICE);
        // L3484-3486 WaitFrameSignal(30) 后逐张取消高亮（青框不参与闸门判定，必须自带收尾）：
        // 逐张经 lightCard 登记，同一张卡在 510ms 内被再次点亮（连续多次随机选卡）时旧任务先撤再挂
        for (ClientCard c : lit) lightCard(c, RANDOM_SELECTED_FRAMES);
    }

    @Override
    public void onAnnounceRace(int player, int count, int availableRaces) {
        // duelclient.cpp MSG_ANNOUNCE_RACE L3996-4014：player 已消费，打包 count+available 转发
        ByteBuffer buf = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) count);
        buf.putInt(availableRaces);
        buf.flip();
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(140, buf);
        });
    }

    @Override
    public void onAnnounceAttrib(int player, int count, int availableAttribs) {
        // duelclient.cpp MSG_ANNOUNCE_ATTRIB L4015-4033：同上，打包 count+available 转发
        ByteBuffer buf = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) count);
        buf.putInt(availableAttribs);
        buf.flip();
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(141, buf);
        });
    }

    @Override
    public void onAnnounceCard(int player, ByteBuffer data) {
        if (!engine.replayMode) {
            ByteBuffer question = data.duplicate();
            byte[] body = new byte[question.remaining()];
            question.get(body);
            if (engine.gameActions.redeclareAsked(body)) return;
        }
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(142, data);
        });
    }

    @Override
    public void onAnnounceNumber(int player, ByteBuffer data) {
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onSelectRequired(143, data);
        });
    }

    @Override
    public void onCardHint(int player, int location, int sequence, int hintType, int value) {
        // duelclient.cpp MSG_CARD_HINT L4094-4115：CHINT_DESC_ADD/REMOVE 维护卡片 desc_hints，
        // CHINT_TURN/CARD/RACE/ATTRIBUTE/NUMBER 写入 cHint/chValue
        ClientCard pcard = engine.field.applyCardHint(engine.localPlayer(player & 1),
                location, sequence, hintType, value);
        // 持续适用中效果的引擎权威来源（用户新规格）：desc_hints 的加/删即代表某段持续效果“开始/停止
        // 在场适用”，与 MSG_CHAINING/新回合/胜负等其它权威触发点同源刷徽标与列表（refreshApplyingEffects
        // 自带 remove+post 合批，多次连投不重复重解）
        if (hintType == GameField.CHINT_DESC_ADD || hintType == GameField.CHINT_DESC_REMOVE) {
            GameTopInfoManager.refreshApplyingEffects();
            return;
        }
        if (hintType == GameField.CHINT_TURN) {
            // 撤回重同步批里服务端按回退点真值补发的那几条（见 DuelAnalyzer 的 liveTurnHints 留存）只落数据、
            // 不重播居中大图与青框：回退后的计数不是“刚发生的一次计数动作”，把它当新事件播会把重同步
            // 演成一叠倒计时长图（且每条持闸 30 帧，拖慢回退后询问的到达）；窗口终点就是回退点询问挂回
            //（见 UndoClientCoordinator#isUndoResyncQuiet），实况新计数照常演出。
            // 状态（cHint/chValue）已由上面的 applyCardHint 写入，长按气泡与卡面立即可读
            if (!engine.isUndoResyncQuiet()) {
                showTurnCounterAnimation(pcard, value);
            }
        }
    }

    /**
     * 回合计数表现（对齐 duelclient.cpp MSG_CARD_HINT L4116-4130 的 showcard=6）：
     * 终焉倒计时 / 光之护封剑 / 波动加农炮一类脚本调 {@code Card.SetTurnCounter(n)}，
     * 核心 {@code card::count_turn}（card.cpp L2225-2231）发本消息；value==0 计数已尽→不播；
     * 回放快进重算（{@code instantPlace}）与 C++ {@code isReplaySkiping} 同构只落数据；
     * 在场卡加 {@code is_highlighting} 青框，到 WaitFrameSignal(30) 时长收回（高亮不参与闸门
     * 判定，必须自带收尾，与 {@link #counterAction} 同一处置）；居中大图在屏满 30 帧后同步收回，
     * 消息闸由覆盖层精确持 30 帧（不再排队串行连播）。
     */
    private void showTurnCounterAnimation(ClientCard pcard, int value) {
        if (pcard == null || value == 0 || engine.field.instantPlace) return;
        final int code = pcard.code;
        // C++ L4121：仅 LOCATION_ONFIELD 的卡加青框（手卡/墓地等只跑居中动画）；
        // 同一张卡连续两次计数时 lightCard 会先撤旧任务再挂，不会把后一次的青框提前熄掉
        if ((pcard.location & CardLocation.Onfield.value()) != 0) lightCard(pcard, TURN_COUNTER_FRAMES);
        // 无可绘卡码（遮蔽/里侧表示卡）时 C++ 不查 code，照旧 showcard=6 + WaitFrameSignal(30)：
        // 图不画但消息线程照等 30 帧（drawing.cpp L1326-1327 showimg==NULL 即 return）。
        // 本端若因无卡面而直接放行，就等于少等 30 帧、后续询问会抢跑——改用定时屏障把这段
        // 时间原样补上（与 MSG_ATTACK 弧光同一机制，isAnyAnimationBusy 持有期内恒视为忙）
        if (code == 0 || value < 0) {
            engine.animHoldUntilMs = System.currentTimeMillis() + TURN_COUNTER_FRAMES * 17L;
            return;
        }
        // 主线程同步回调：当拍建立 30 帧持闸，drainPendingMsgs 立即关闸，不经 mainHandler.post 二次投递
        if (engine.listener != null) engine.listener.onTurnCounterAnimation(code, value);
    }

    /**
     * 点亮一张卡的青框并在 {@code frames} 帧后自动收回（各处表现共用，见
     * {@link #highlightClosers} 的说明）。17ms/帧与 {@code showActionMessage} 同一换算；
     * 高亮不计入统一动画闸门，因此必须自带到期收尾。同一张卡重复点亮以最后一次时长为准
     *（先撤旧任务再挂，不会留下两个到期时刻互相干扰）。主线程调用。
     * <p>调用方另有自己的收口排程时（如场上确认揭示的盖回、灵摆刻度的脉冲 ticker），
     * {@code frames} 按「本处点亮到那一步收口」的帧数给定，到期与显式
     * {@link #cancelHighlight} 重合时只会多一次无效化，结果不变；到点前局面已作废则走
     * {@link #cancelPendingHighlights} 一并撤下。
     */
    public void lightCard(ClientCard card, long frames) {
        if (card == null) return;
        cancelHighlight(card);
        card.is_highlighting = true;
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
        Runnable closer = () -> {
            highlightClosers.remove(card);
            card.is_highlighting = false;
            if (engine.listener != null) engine.listener.onFieldChanged();
        };
        highlightClosers.put(card, closer);
        engine.mainHandler.postDelayed(closer, frames * 17L);
    }

    /**
     * 立即收回某卡的青框并撤下其到期任务（重复点亮、各处显式收口与全量收口共用同一入口）。
     * 无论高亮由哪一处点亮，本方法都一定置 false——与 duelclient.cpp L2606/L3523 的无条件
     * 取消同口径，同时防残留任务稍后再把框翻回来。主线程调用。
     */
    public void cancelHighlight(ClientCard card) {
        if (card == null) return;
        Runnable closer = highlightClosers.remove(card);
        if (closer != null) engine.mainHandler.removeCallbacks(closer);
        card.is_highlighting = false;
    }

    /**
     * 青框到期任务的收口点：撤下全部未执行的收回定时器并灭掉在亮的青框。新局开场
     *（{@code clearSpecEffectsForNewDuel}）与屏幕旋转重建覆盖层（{@code releaseSpecOverlayForRebuild}）
     * 都要走这里：覆盖层的动画会被立即中止，而已排队的定时器不会跟着停，不到 510ms 就会
     * 对新局视图再发一次 onFieldChanged（并持有旧 ClientCard 引用）。主线程调用。
     */
    public void cancelPendingHighlights() {
        for (Map.Entry<ClientCard, Runnable> e : new ArrayList<>(highlightClosers.entrySet())) {
            engine.mainHandler.removeCallbacks(e.getValue());
            if (e.getKey() != null) e.getKey().is_highlighting = false;
        }
        highlightClosers.clear();
    }

    @Override
    public void onPlayerHint(int player, int hintType, int value) {
        // duelclient.cpp MSG_PLAYER_HINT L4135-4166：本地座位的 CARD_QUESTION(谜题)描述提示
        // 置/清「不可确认墓地」态，使谜题发动到效果处理完毕期间本端不能点击墓地弹 cmdmenudialog
        engine.field.applyPlayerHint(engine.localPlayer(player & 1), hintType, value);
    }

    @Override
    public void onBecomeTarget(int count, ByteBuffer data) {
        if (data == null || count <= 0) return;
        // duelclient.cpp MSG_BECOME_TARGET L3493-3500：每条 4 字节，第 4 字节（subseq）读入即弃，
        // 三参 GetCard 后写入 current_chain.target
        for (int i = 0; i < count && data.remaining() >= 4; i++) {
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            data.get();
            int localCtrl = engine.localPlayer(ctrl & 1);
            engine.field.addChainTarget(localCtrl, loc, seq);
            // 对齐 duelclient.cpp MSG_BECOME_TARGET L3511-3519：墓地/除外（location & 0x30）的卡被选为效果
            // 对象时卡片同样不移动、核心只发本消息，故滑出动画必须挂在这里（与 onChaining 同源，上一版误挂
            // onMove 永不触发）。场上目标（L & 0xc）C++ 做 FadeCard 闪烁，已由蚂蚁线高亮承担，此处只补堆叠区
            // 滑出；±0.15/帧两阶段轨迹、方向随控制方（同 C++ 的 c==1 取 +0.15）。
            ClientCard tcard = engine.field.getCard(localCtrl, loc, seq);
            if (tcard != null && (tcard.location & 0x30) != 0) {
                float shift = (localCtrl == 1) ? 0.15f : -0.15f;
                engine.field.moveCardAnimated(tcard, 10, 0, shift);
            }
            // duelclient.cpp MSG_BECOME_TARGET L3522-3523：动画段后逐条记 sys1610
            // "[%ls](%ls,%d)成为对象或目标"，卡名取实时卡码（取不到卡按 GetName(0) 回退未知），
            // 区域名/序号用协议侧原值（C++ 的 l/s 未经 LocalPlayer 换算），携卡码供点击查卡
            int logCode = tcard != null ? tcard.code : 0;
            DuelLogDialog.addLog(DuelLogDialog.sysFormat(1610, "[%s](%s,%d)成为对象或目标",
                    DataManager.get().getName(logCode),
                    DataManager.get().formatLocation(loc, seq), seq + 1), logCode);
        }
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onFieldChanged();
        });
    }

    @Override
    public void onTagSwap(ByteBuffer data) {
        tagSwapApplier.apply(data);
    }

    @Override
    public void onReloadField(ByteBuffer data) {
        reloadBuilder.apply(data);
    }

    @Override
    public void onAiName(String name) {
        Log.i(TAG, "AI name: " + name);
    }

    @Override
    public void onShowHint(String hint) {
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onNoticeMessage(hint);
        });
    }

    @Override
    public void onMatchKill(int code) {
        engine.matchResult = 3;
    }

    @Override
    public void onCustomMsg(String msg) {
        engine.mainHandler.post(() -> {
            if (engine.listener != null) engine.listener.onNoticeMessage(msg);
        });
    }

    @Override
    public void onDuelWinner(int player, int reason) {
        engine.messageParser.onWin(player, reason);
    }
}
