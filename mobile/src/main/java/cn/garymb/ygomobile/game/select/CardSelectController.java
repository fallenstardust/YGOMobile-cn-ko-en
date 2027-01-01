package cn.garymb.ygomobile.game.select;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.GameFieldController;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.ui.dialogs.duel.CardDisplayDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.CardSelectDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.DuelLogDialog;

/**
 * ShowDialogUtil 的卡片选择协作类（game 包，与门面同包，经包级私有直连 activity / imageLoader /
 * engine / panel / fieldCtl / sendResponseInt / selectTitleText）：忠实移植 duelclient.cpp
 * MSG_SELECT_CARD / MSG_SELECT_TRIBUTE / MSG_SELECT_SUM / MSG_SELECT_UNSELECT_CARD / MSG_SORT_CARD
 * 的解析、场上 / 手牌分流（对齐 duelclient.cpp L1934-1961 / L2404-2405 的可选候选判定）、
 * 有效码解析（对齐 client_field.cpp ShowSelectCard L465-475）、以及响应编码（playerop.cpp）。
 * 分流命中场上模式时转 {@link GameFieldController} 直接点选，否则用现有 {@link CardSelectDialog}
 * 链式 builder 弹窗。{@link ShowDialogUtil} 保留同名 public 方法一行转发至此，对外调用点零改动。
 */
class CardSelectController {

    private final ShowDialogUtil util;

    CardSelectController(ShowDialogUtil util) {
        this.util = util;
    }

    /** 弹窗弹出期间被标记 is_selectable 的场上卡（蚂蚁线高亮同步来源），dismiss 时精确还原 */
    private final List<ClientCard> dialogMarkedCards = new ArrayList<>();

    /**
     * 选择类 CardSelectDialog 弹出时同步高亮场上/手卡候选：弹窗是本端的选择 UI，
     * 但候选卡在对局画面上也应显示黄色蚂蚁线（SelectionOutlineRenderer 按
     * selectableCards + is_selectable 绘制）。仅标记本次新增，dialogMarkedCards
     * 记录供 dismiss 精确还原，不连锁/场上直接选择的既有状态
     */
    private void markFieldCardsForDialog(List<CardSelectDialog.CardItem> items) {
        GameEngine eng = util.engine();
        GameField f = (eng != null) ? eng.getField() : null;
        if (f == null || items == null) return;
        for (CardSelectDialog.CardItem it : items) {
            ClientCard card = f.getCard(eng.localPlayer(it.controler),
                    it.location, it.sequence, it.subSeq);
            if (card == null || card.is_selectable) continue;
            card.is_selectable = true;
            card.is_selected = false;
            f.selectableCards.add(card);
            dialogMarkedCards.add(card);
        }
    }

    /** 对话框关闭：仅撤销 markFieldCardsForDialog 打的标记并从渲染源移除 */
    private void clearFieldCardsForDialog() {
        if (dialogMarkedCards.isEmpty()) return;
        GameEngine eng = util.engine();
        GameField f = (eng != null) ? eng.getField() : null;
        for (ClientCard c : dialogMarkedCards) {
            if (c != null) {
                c.is_selectable = false;
                if (f != null) f.selectableCards.remove(c);
            }
        }
        dialogMarkedCards.clear();
    }

    /**
     * 场上分流诊断日志——候选卡仍在手牌/墓地等以外的区域、或字段解析失败导致回退弹窗时，
     * 每个 return false 分支记录原因与卡片详情（logcat 过滤 "FieldSelect" 可定位失败守卫）
     */
    private static void fsLog(String msg) {
        android.util.Log.i("FieldSelect", msg);
    }

    /**
     * 场上/手牌直接选择模式（对齐 gframe drawing.cpp DrawCard L638-643 的卡片选择轮廓）：
     * 当候选卡全部位于手牌(0x02)/怪兽区(0x04)/魔陷区(0x08)且非超量素材时，不弹 CardSelectDialog，
     * 改由 GameFieldController 在场上高亮虚线框供直接点击选择
     *
     * @return true=已进入场上选择模式，调用方无需再弹窗
     */
    private boolean tryFieldCardSelect(List<CardSelectDialog.CardItem> items,
                                       int min, int max, boolean cancelable) {
        return tryFieldCardSelect(items, min, max, cancelable, false);
    }

    /**
     * @param forceFieldMode 回合结束强制弃牌（HINT_SELECTMSG 501 且候选全在手牌，见
     *                       {@link #isTurnEndDiscard}，ocgcore processor.cpp L1267-1279）：
     *                       豁免手牌拥挤回退，候选全在手牌也走场上蚂蚁线直选
     */
    private boolean tryFieldCardSelect(List<CardSelectDialog.CardItem> items,
                                       int min, int max, boolean cancelable, boolean forceFieldMode) {
        GameFieldController ctl = util.fieldCtl();
        GameEngine eng = util.engine();
        GameField f = (eng != null) ? eng.getField() : null;
        if (ctl == null || eng == null || f == null || items == null || items.isEmpty()) {
            fsLog("tryFieldCardSelect SKIP: ctl=" + ctl + " eng=" + eng + " f=" + f
                    + " items=" + (items == null ? "null" : items.size()));
            return false;
        }
        if (!fieldCandidatesSelectable("tryFieldCardSelect", eng, f, items, forceFieldMode)) return false;
        fsLog("tryFieldCardSelect FIELD MODE: count=" + items.size() + " min=" + min + " max=" + max);
        ctl.beginCardSelect(items, min, max, cancelable);
        // 完成/取消按钮沿用 CardDetailPanel（currentSelectType 已由 YGOProActivity 设为 15/20）
        util.panel().updateCancelOrFinishButton(min == 0, cancelable, false);
        return true;
    }

    /**
     * MSG_SELECT_TRIBUTE 场上分流：候选全在场/手时直接点卡选解放（对齐 duelclient.cpp
     * L2302-2343 不弹窗），候选带 t 点解放值交由 FieldSelectManager 按 C++ CheckSelectTribute
     * 判定就绪与可行候选
     */
    private boolean tryFieldTributeSelect(List<CardSelectDialog.CardItem> items,
                                          int min, int max, boolean cancelable) {
        GameFieldController ctl = util.fieldCtl();
        GameEngine eng = util.engine();
        GameField f = (eng != null) ? eng.getField() : null;
        if (ctl == null || eng == null || f == null || items == null || items.isEmpty()) {
            fsLog("tryFieldTributeSelect SKIP: ctl=" + ctl + " eng=" + eng + " f=" + f
                    + " items=" + (items == null ? "null" : items.size()));
            return false;
        }
        if (!fieldCandidatesSelectable("tryFieldTributeSelect", eng, f, items, false)) return false;
        fsLog("tryFieldTributeSelect FIELD MODE: count=" + items.size() + " min=" + min + " max=" + max);
        ctl.beginTributeSelect(items, min, max, cancelable);
        // 对齐 duelclient.cpp L2339-2341：初始仅 select_cancelable 时显示「取消」，完成按钮由判定就绪后出现
        util.panel().updateCancelOrFinishButton(false, cancelable, false);
        return true;
    }

    /**
     * 场上/手牌直接选择候选合法性检查（MSG_SELECT_CARD 与 MSG_SELECT_UNSELECT_CARD 共用，
     * 对齐 duelclient.cpp L1945-1961 / L2009-2051 的 panelmode 判定）：任一候选为超量素材、
     * 场地外（卡组/墓地/除外/额外，即 (loc&0xf1)!=0 等价判定 loc&0xe==0）、场上解析不到，
     * 或手牌拥挤（该方手牌≥10 张且手牌内候选超过 1 张）→ false 回退弹窗；
     * forceFieldMode=true（回合结束弃牌 501 且候选全在手牌）时拥挤回退豁免，强制场选
     */
    private boolean fieldCandidatesSelectable(String tag, GameEngine eng, GameField f,
                                              List<CardSelectDialog.CardItem> items) {
        return fieldCandidatesSelectable(tag, eng, f, items, false);
    }

    private boolean fieldCandidatesSelectable(String tag, GameEngine eng, GameField f,
                                              List<CardSelectDialog.CardItem> items,
                                              boolean forceFieldMode) {
        // duelclient.cpp L1934：手牌数以消息解析前的实时张数为基准
        int[] handCount = { f.getCardCount(0, 0x02), f.getCardCount(1, 0x02) };
        int[] selectInHand = new int[2];
        for (CardSelectDialog.CardItem it : items) {
            int loc = it.location;
            if ((loc & 0x80) != 0) {
                fsLog(tag + " SKIP: overlay material code=" + it.code
                        + " ctrl=" + it.controler + " loc=0x" + Integer.toHexString(loc) + " seq=" + it.sequence);
                return false;
            }
            if ((loc & 0xe) == 0) {
                fsLog(tag + " SKIP: out-of-field code=" + it.code
                        + " ctrl=" + it.controler + " loc=0x" + Integer.toHexString(loc) + " seq=" + it.sequence);
                return false;
            }
            int lp = eng.localPlayer(it.controler);
            if (f.getCard(lp, loc & 0x7f, it.sequence) == null) {
                fsLog(tag + " SKIP: getCard null code=" + it.code
                        + " ctrl=" + it.controler + "->" + lp + " loc=0x" + Integer.toHexString(loc & 0x7f)
                        + " seq=" + it.sequence);
                return false;
            }
            // duelclient.cpp L1957-1961：该方手牌≥ 10 张且候选在手牌内超过 1 张 → 拥挤，回退弹窗；
            // 回合结束强制弃牌(501)按用户要求豁免：候选即全部手牌，必须走场上直选不弹窗
            if (!forceFieldMode && (loc & 0x02) != 0 && handCount[lp] >= 10 && ++selectInHand[lp] > 1) {
                fsLog(tag + " SKIP: hand crowded player=" + lp + " handCount=" + handCount[lp]);
                return false;
            }
        }
        return true;
    }

    /**
     * MSG_SELECT_UNSELECT_CARD 场上分流（连接召唤手续逐步选素材的所在消息）：
     * gframe L1985-2079 对其套用与 MSG_SELECT_CARD 相同的 panelmode 判定，
     * 候选（count1 可选 + count2 已确认素材）全在场/手时不弹窗——场上可选卡画行进虚线、
     * 预选素材画实线框，点击任意可选卡立即应答
     */
    private boolean tryFieldUnselectCardSelect(List<CardSelectDialog.CardItem> items, int selectableCount,
                                               int min, int max, boolean finishable, boolean cancelable) {
        GameFieldController ctl = util.fieldCtl();
        GameEngine eng = util.engine();
        GameField f = (eng != null) ? eng.getField() : null;
        if (ctl == null || eng == null || f == null || items == null || items.isEmpty()) {
            fsLog("tryFieldUnselect SKIP: ctl=" + ctl + " eng=" + eng + " f=" + f
                    + " items=" + (items == null ? "null" : items.size()));
            return false;
        }
        if (!fieldCandidatesSelectable("tryFieldUnselect", eng, f, items, false)) return false;
        fsLog("tryFieldUnselect FIELD MODE: count=" + items.size() + " selectable=" + selectableCount
                + " min=" + min + " max=" + max);
        ctl.beginUnselectCardSelect(items, selectableCount, min, max, finishable, cancelable);
        return true;
    }

    /**
     * 合计选择（MSG_SELECT_SUM，召唤手续常用：同调/仪式等按等级合计解放）场上分流：
     * 对齐 duelclient.cpp L2404-2405 可选候选 `(l & 0xe) == 0 → 弹窗`（手牌参与不弹窗），
     * 叠加保守约束：must 候选与超量素材也需场上可解析才走场上模式
     *
     * @return true=已进入场上合计选择模式，调用方无需再弹窗
     */
    private boolean tryFieldSumSelect(List<CardSelectDialog.CardItem> mustCards,
                                      List<CardSelectDialog.CardItem> items,
                                      int selectMode, int sumVal, int min, int max) {
        GameFieldController ctl = util.fieldCtl();
        GameEngine eng = util.engine();
        GameField f = (eng != null) ? eng.getField() : null;
        if (ctl == null || eng == null || f == null || items == null || items.isEmpty()) {
            fsLog("tryFieldSumSelect SKIP: ctl=" + ctl + " eng=" + eng + " f=" + f
                    + " items=" + (items == null ? "null" : items.size()));
            return false;
        }
        for (CardSelectDialog.CardItem it : items) {
            int loc = it.location;
            if ((loc & 0x80) != 0) {
                fsLog("tryFieldSumSelect SKIP: overlay material code=" + it.code
                        + " ctrl=" + it.controler + " loc=0x" + Integer.toHexString(loc) + " seq=" + it.sequence);
                return false;   // 超量素材场上无法直接点击 → 弹窗
            }
            if ((loc & 0xe) == 0) {
                fsLog("tryFieldSumSelect SKIP: out-of-field code=" + it.code
                        + " ctrl=" + it.controler + " loc=0x" + Integer.toHexString(loc) + " seq=" + it.sequence);
                return false;   // 卡组/墓地/额外/除外等 → 弹窗
            }
            if (f.getCard(eng.localPlayer(it.controler), loc & 0x7f, it.sequence) == null) {
                fsLog("tryFieldSumSelect SKIP: getCard null code=" + it.code
                        + " ctrl=" + it.controler + " loc=0x" + Integer.toHexString(loc & 0x7f) + " seq=" + it.sequence);
                return false;
            }
        }
        if (mustCards != null) {
            for (CardSelectDialog.CardItem it : mustCards) {
                int loc = it.location;
                if ((loc & 0xe) == 0) {
                    fsLog("tryFieldSumSelect SKIP: must out-of-field code=" + it.code
                            + " ctrl=" + it.controler + " loc=0x" + Integer.toHexString(loc) + " seq=" + it.sequence);
                    return false;
                }
                if (f.getCard(eng.localPlayer(it.controler), loc & 0x7f, it.sequence) == null) {
                    fsLog("tryFieldSumSelect SKIP: must getCard null code=" + it.code
                            + " ctrl=" + it.controler + " loc=0x" + Integer.toHexString(loc & 0x7f) + " seq=" + it.sequence);
                    return false;
                }
            }
        }
        fsLog("tryFieldSumSelect FIELD MODE: must=" + (mustCards == null ? 0 : mustCards.size())
                + " opt=" + items.size() + " mode=" + selectMode + " sum=" + sumVal + " min=" + min + " max=" + max);
        ctl.beginSumSelect(mustCards, items, selectMode, sumVal, min, max);
        return true;
    }

    /**
     * 解析用于显示的卡片有效代码（逐行对齐 duelclient.cpp MSG_SELECT_CARD L1995-2009 与
     * client_field.cpp ShowSelectCard L469-477：卡图/卡背只看场地 ClientCard 的 code，不看 position）：
     * ①先按 (LocalPlayer(ctrl), loc, seq, subSeq) 在场地模型定位候选 ClientCard（超量素材取宿主
     *   overlayed[subSeq]，其余取该区域 sequence 处卡，与 C++ GetCard 同构）；
     * ②通讯 code 非零（掩码 0x7fffffff 后）时，像 C++ `if(code != 0 && pcard->code != code)
     *   pcard->SetCode(code)` 一样写回该卡对象并返回该码；
     * ③通讯 code 为 0 时返回场地 ClientCard 现有的 code，为 null 才回退 0。
     * <p>通讯协议背景：ocgcore（playerop.cpp select_card）原本写入真实 code，但服务端（single_duel.cpp
     * L728 / DuelAnalyzerBase.maskCodesForOpponent）对 {@code c != selecting_player} 的候选一律把
     * code 改写为 0——所以选择「对方卡组/额外卡组」的卡时 rawCode 恒为 0，弹窗必须回退到场地模型
     * ClientCard 上已知的 code（表侧额外卡、公开揭示写入的码、先前公开携带的码），C++ 正是靠这个
     * code 在 ShowSelectCard 里亮出表侧卡图，仅 code==0（本端确实未知的暗卡）才显示卡背。
     * 注意不可回退 chain_code（C++ 仅 select_continuous 才用 chain_code，普通选卡拿它猜暗卡会泄露遮蔽信息）。
     */
    private int resolveCardCode(int msgCode, int ctrl, int loc, int seq, int subSeq) {
        int code = msgCode & 0x7fffffff;
        GameEngine eng = util.engine();
        GameField f = (eng != null) ? eng.getField() : null;
        ClientCard pcard = (f != null && eng != null)
                ? f.getCard(eng.localPlayer(ctrl & 1), loc, seq, subSeq)
                : null;
        if (code != 0) {
            if (pcard != null && pcard.code != code) pcard.setCode(code);
            return code;
        }
        return pcard != null ? pcard.code : 0;
    }

    public void showCardSelectDialog(ByteBuffer data) {
        // duelclient.cpp L1923-1984：player(1) cancelable(1) min(1) max(1) count(1) + n×[code4 ctrl1 loc1 seq1 subseq1]
        if (data == null || data.remaining() < 5) {
            util.sendResponseInt(0);
            return;
        }
        int player = data.get() & 0xFF;
        int cancelable = data.get() & 0xFF;
        int min = data.get() & 0xFF;
        int max = data.get() & 0xFF;
        int count = data.get() & 0xFF;
        List<CardSelectDialog.CardItem> items = new ArrayList<>();
        for (int i = 0; i < count && data.remaining() >= 8; i++) {
            int rawCode = data.getInt();
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            int subSeq = data.get() & 0xFF;
            int code = resolveCardCode(rawCode, ctrl, loc, seq, subSeq);
            items.add(new CardSelectDialog.CardItem(code, ctrl, loc, seq, subSeq, i));
        }
        if (items.isEmpty()) {
            util.sendResponseInt(0);
            return;
        }
        // 回合结束弃牌判据：MSG_HINT(HINT_SELECTMSG, tp, 501) 紧随 MSG_SELECT_CARD
        //（ocgcore processor.cpp L1267-1279：hd>limit 时置 hint 501 且候选＝该方全部手牌，
        // min=max=hd-limit）。此时无论手牌多拥挤都不弹 CardSelectDialog：血条下已显示
        // getSystemString(501) 提示，候选手牌画蚂蚁线直选，达数自动丢弃。
        // 形状判据见 isTurnEndDiscard：HINTMSG_DISCARD 常量同样是 501。
        GameField selField = (util.engine() != null) ? util.engine().getField() : null;
        final boolean discardByRule = isTurnEndDiscard(selField, items);
        if (tryFieldCardSelect(items, min, max, cancelable != 0, discardByRule)) {
            // 场选模式不经过 selectTitleText，此处消费并清零 selectHint
            if (selField != null) selField.selectHint = 0;
            return;
        }
        if (discardByRule) {
            // 回合结束弃牌且候选算不出场选（手卡未回填等异常）：仍把弹窗补上，绝不静默吞掉询问
            //（无界面 = 通讯永久挂起，表现为点了没反应）；本会话不再进入 selectTitleText 前
            // 已消费并清零 selectHint。
            if (selField != null) selField.selectHint = 0;
            fsLog("turn-end discard(501) field-select unavailable, fallback to dialog: count="
                    + items.size() + " min=" + min + " max=" + max);
        }
        markFieldCardsForDialog(items);
        final List<CardSelectDialog.CardItem> cardInfos = items;
        CardSelectDialog dialog = new CardSelectDialog(util.activity, util.imageLoader);
        util.panel().setCardSelectDialog(dialog);
        dialog.setMode(CardSelectDialog.MODE_SELECT)
                .setTitle(util.selectTitleText(560, "选择卡片"))
                .setCards(items)
                .setSelectRange(min, max)
                .setCancelable(cancelable != 0)
                // 我方协议索引：localPlayer 为对合映射，localPlayer(0) = 我方对应的协议玩家（先攻=0/后攻=1）
                .setLocalPlayer(util.engine().localPlayer(0))
                .setListener(new CardSelectDialog.OnCardSelectListener() {
                    @Override
                    public void onCardClicked(int index) {
                        util.panel().updateCancelOrFinishButton(dialog.isReady(),
                                dialog.isCancelable(), dialog.getSelectedCount() > 0);
                    }

                    @Override
                    public void onCardsSelected(List<Integer> selectedIndices) {
                        sendCardSelectResponse(cardInfos, selectedIndices);
                    }

                    @Override
                    public void onCancel() {
                        util.sendResponseInt(-1);
                    }
                })
                .setOnDismissListener(() -> {
                    clearFieldCardsForDialog();
                    util.panel().hideCancelOrFinishButton();
                    util.panel().setCardSelectDialog(null);
                })
                .show();
        // 关闭统一由 cardDetailPanel 的 cancel/finish 按钮承担（对齐 gframe ShowCancelOrFinishButton）
        util.panel().updateCancelOrFinishButton(min == 0, cancelable != 0, false);
    }

    /**
     * 是否为「回合结束弃牌」而不是普通的丢弃类选卡（决斗末尾超手牌上限）。
     * <p>C++ 客户端把这两者视为同一形状：ocgcore 只在回合结束超上限时置 hint 501 且候选
     * 就是该方全部手牌（processor.cpp L1267-1279），而 {@code HINTMSG_DISCARD} 的常量值
     * 同样是 501（script/constant.lua L776）——大量「丢弃手牌」类脚本（cost、效果）在
     * {@code Duel.SelectMatchingCard} 前都会置 501。旧写法只看 selectHint==501 就把整个
     * 选卡界面当成「回合结束弃牌」吞掉（不弹窗、靠手牌蚂蚁线直选）；一旦候选里混入卡组/
     * 墓地等区域（场选不可行）就一个界面都不出，通讯挂起，玩家要再点一次卡才继续——
     * 典型触发：魔女的聖夜行（32353566）的②适用时，ウィッチクラフト 怪兽的弃卡 cost
     * 候选会带上卡组里的魔法/陷阱卡。故追加「候选全在手牌」这一形状判据。
     */
    private static boolean isTurnEndDiscard(GameField field, List<CardSelectDialog.CardItem> items) {
        if (field == null || field.selectHint != 501) return false;
        if (items == null || items.isEmpty()) return false;
        for (CardSelectDialog.CardItem it : items) {
            if ((it.location & 0x7f) != 0x02) return false;   // 0x02 = LOCATION_HAND
        }
        return true;
    }

    public void showTributeSelectDialog(ByteBuffer data) {
        // duelclient.cpp L2300-2342：player(1) cancelable(1) min(1) max(1) count(1) + n×[code4 ctrl1 loc1 seq1 t1]
        if (data == null || data.remaining() < 5) {
            util.sendResponseInt(0);
            return;
        }
        int player = data.get() & 0xFF;
        int cancelable = data.get() & 0xFF;
        int min = data.get() & 0xFF;
        int max = data.get() & 0xFF;
        int count = data.get() & 0xFF;
        List<CardSelectDialog.CardItem> items = new ArrayList<>();
        for (int i = 0; i < count && data.remaining() >= 8; i++) {
            int rawCode = data.getInt();
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            int tributeValue = data.get() & 0xFF;
            int code = resolveCardCode(rawCode, ctrl, loc, seq, 0);
            // CardItem.opParam 存当解放数 t（解放选择判定按每卡贡献 1 或 t，见 FieldSelectManagerBase.beginTributeSelect）
            items.add(new CardSelectDialog.CardItem(code, ctrl, loc, seq, 0, i, tributeValue));
        }
        if (items.isEmpty()) {
            util.sendResponseInt(0);
            return;
        }
        if (tryFieldTributeSelect(items, min, max, cancelable != 0)) return;
        markFieldCardsForDialog(items);
        final List<CardSelectDialog.CardItem> cardInfos = items;
        CardSelectDialog dialog = new CardSelectDialog(util.activity, util.imageLoader);
        util.panel().setCardSelectDialog(dialog);
        dialog.setMode(CardSelectDialog.MODE_SELECT)
                // 对齐 duelclient.cpp MSG_SELECT_TRIBUTE L2302-2343：该消息只 push 不 sort，保持协议序
                .setUseClientCardSort(false)
                .setTributeMode(true)
                .setTitle(util.selectTitleText(531, "解放选择"))
                .setCards(items)
                .setSelectRange(min, max)
                .setCancelable(cancelable != 0)
                .setValueVisible(true)
                .setLocalPlayer(util.engine().localPlayer(0))
                .setListener(new CardSelectDialog.OnCardSelectListener() {
                    @Override
                    public void onCardClicked(int index) {
                        util.panel().updateCancelOrFinishButton(dialog.isReady(),
                                dialog.isCancelable(), dialog.getSelectedCount() > 0);
                    }

                    @Override
                    public void onCardsSelected(List<Integer> selectedIndices) {
                        sendCardSelectResponse(cardInfos, selectedIndices);
                    }

                    @Override
                    public void onCancel() {
                        util.sendResponseInt(-1);
                    }
                })
                .setOnDismissListener(() -> {
                    clearFieldCardsForDialog();
                    util.panel().hideCancelOrFinishButton();
                    util.panel().setCardSelectDialog(null);
                })
                .show();
        util.panel().updateCancelOrFinishButton(false, cancelable != 0, false);
    }

    public void showSumSelectDialog(ByteBuffer data) {
        // duelclient.cpp L2370-2414 + playerop.cpp L661-688：
        // select_mode(1) player(1) sumval(4) min(1) max(1) must_count(1)
        // + must×[code4 ctrl1 loc1 seq1 opParam4]（11字节/条，无subSeq）
        // + count(1) + n×[code4 ctrl1 loc1 seq1 opParam4]
        if (data == null || data.remaining() < 9) {
            util.sendResponseInt(0);
            return;
        }
        int selectMode = data.get() & 0xFF;
        int player = data.get() & 0xFF;
        int sumVal = data.getInt();
        int min = data.get() & 0xFF;
        int max = data.get() & 0xFF;
        int mustCount = data.get() & 0xFF;
        List<CardSelectDialog.CardItem> mustCards = new ArrayList<>();
        for (int i = 0; i < mustCount && data.remaining() >= 11; i++) {
            int rawCode = data.getInt();
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            int opParam = data.getInt();
            int code = resolveCardCode(rawCode, ctrl, loc, seq, 0);
            mustCards.add(new CardSelectDialog.CardItem(code, ctrl, loc, seq, 0, 0, opParam));
        }
        int count = data.remaining() >= 1 ? (data.get() & 0xFF) : 0;
        List<CardSelectDialog.CardItem> items = new ArrayList<>();
        for (int i = 0; i < count && data.remaining() >= 11; i++) {
            int rawCode = data.getInt();
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            int opParam = data.getInt();
            int code = resolveCardCode(rawCode, ctrl, loc, seq, 0);
            items.add(new CardSelectDialog.CardItem(code, ctrl, loc, seq, 0, i, opParam));
        }
        if (items.isEmpty()) {
            // 无可选卡：直接发送 must 占位（对齐 C++ ShowSelectSum 自动提交）
            byte[] resp = new byte[1 + mustCount];
            resp[0] = (byte) mustCount;
            util.engine().sendResponse(resp);
            return;
        }
        // 候选全在场/手卡：不弹窗，场上蚂蚁线直接选择（duelclient.cpp L2404-2405 分流真值）
        if (tryFieldSumSelect(mustCards, items, selectMode, sumVal, min, max)) return;
        markFieldCardsForDialog(mustCards);
        markFieldCardsForDialog(items);
        final List<CardSelectDialog.CardItem> cardInfos = items;
        final int fMustCount = mustCount;
        CardSelectDialog dialog = new CardSelectDialog(util.activity, util.imageLoader);
        util.panel().setCardSelectDialog(dialog);
        dialog.setMode(CardSelectDialog.MODE_SUM)
                .setTitle(util.selectTitleText(560, "选择卡片"))
                .setCards(items)
                .setMustCards(mustCards)
                .setSelectRange(min, max)
                .setSumValue(sumVal, selectMode)
                .setValueVisible(true)
                .setLocalPlayer(util.engine().localPlayer(0))
                .setListener(new CardSelectDialog.OnCardSelectListener() {
                    @Override
                    public void onCardClicked(int index) {
                        util.panel().updateCancelOrFinishButton(dialog.isReady(), false,
                                dialog.getSelectedCount() > 0);
                    }

                    @Override
                    public void onCardsSelected(List<Integer> selectedIndices) {
                        sendSumResponse(selectedIndices, fMustCount);
                    }

                    @Override
                    public void onCancel() {
                        util.sendResponseInt(-1);
                    }
                })
                .setOnDismissListener(() -> {
                    clearFieldCardsForDialog();
                    util.panel().hideCancelOrFinishButton();
                    util.panel().setCardSelectDialog(null);
                })
                .show();
        util.panel().updateCancelOrFinishButton(dialog.isReady(), false, false);
    }

    public void showSortCardDialog(ByteBuffer data) {
        // duelclient.cpp L2416-2442：player(1) count(1) + n×[code4 ctrl1 loc1 seq1]（7字节/条，无subSeq）
        if (data == null || data.remaining() < 2) {
            return;
        }
        int player = data.get() & 0xFF;
        int count = data.get() & 0xFF;
        if (count <= 1) {
            byte[] resp = new byte[count];
            for (int i = 0; i < count; i++) resp[i] = (byte) i;
            util.engine().sendResponse(resp);
            return;
        }
        List<CardSelectDialog.CardItem> items = new ArrayList<>();
        for (int i = 0; i < count && data.remaining() >= 7; i++) {
            int rawCode = data.getInt();
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            int code = resolveCardCode(rawCode, ctrl, loc, seq, 0);
            items.add(new CardSelectDialog.CardItem(code, ctrl, loc, seq, 0, i));
        }
        if (items.size() < count) {
            byte[] resp = new byte[items.size()];
            for (int i = 0; i < resp.length; i++) resp[i] = (byte) i;
            util.engine().sendResponse(resp);
            return;
        }
        CardSelectDialog dialog = new CardSelectDialog(util.activity, util.imageLoader);
        util.panel().setCardSelectDialog(dialog);
        dialog.setMode(CardSelectDialog.MODE_SORT)
                .setTitle(util.selectTitleText(205, "卡片排序"))
                .setCards(items)
                .setListener(new CardSelectDialog.OnCardSelectListener() {
                    @Override
                    public void onSorted(int[] respBuf) {
                        // playerop.cpp L776-788：响应 = 排列（0..n-1 无重复）
                        byte[] resp = new byte[respBuf.length];
                        for (int i = 0; i < respBuf.length; i++) {
                            resp[i] = (byte) respBuf[i];
                        }
                        util.engine().sendResponse(resp);
                    }
                })
                .setOnDismissListener(() -> {
                    util.panel().hideCancelOrFinishButton();
                    util.panel().setCardSelectDialog(null);
                })
                .show();
    }

    public void showUnselectCardDialog(ByteBuffer data) {
        // duelclient.cpp L1986-2080：player(1) finishable(1) cancelable(1) min(1) max(1)
        // count1(1) + count1×[code4 ctrl1 loc1 seq1 subseq1] + count2(1) + count2×[code4 ctrl1 loc1 seq1 subseq1]
        // 点击任意卡立即提交 [1, seq]；finishable 时 OK=发送-1；cancelable 时取消=发送-1
        if (data == null || data.remaining() < 6) {
            util.sendResponseInt(-1);
            return;
        }
        int player = data.get() & 0xFF;
        boolean finishable = (data.get() & 0xFF) != 0;
        boolean cancelable = (data.get() & 0xFF) != 0;
        int min = data.get() & 0xFF;
        int max = data.get() & 0xFF;
        int count1 = data.get() & 0xFF;
        List<CardSelectDialog.CardItem> items = new ArrayList<>();
        int seqIndex = 0;
        for (int i = 0; i < count1 && data.remaining() >= 8; i++) {
            int rawCode = data.getInt();
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            int subSeq = data.get() & 0xFF;
            int code = resolveCardCode(rawCode, ctrl, loc, seq, subSeq);
            items.add(new CardSelectDialog.CardItem(code, ctrl, loc, seq, subSeq, seqIndex++));
        }
        int count2 = data.remaining() >= 1 ? (data.get() & 0xFF) : 0;
        for (int i = 0; i < count2 && data.remaining() >= 8; i++) {
            int rawCode = data.getInt();
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            int subSeq = data.get() & 0xFF;
            int code = resolveCardCode(rawCode, ctrl, loc, seq, subSeq);
            items.add(new CardSelectDialog.CardItem(code, ctrl, loc, seq, subSeq, seqIndex++));
        }
        if (items.isEmpty()) {
            util.sendResponseInt(-1);
            return;
        }
        // 候选全在场/手：不弹窗，场上虚线/实线直接点选（duelclient.cpp L1985-2079 同 SELECT_CARD 分流）
        if (tryFieldUnselectCardSelect(items, count1, min, max, finishable, cancelable)) return;
        // 仅可选段（count1）画蚂蚁线；已确认素材段（count2）在弹窗里预选中，场上不重复标记
        markFieldCardsForDialog(items.subList(0, Math.min(count1, items.size())));
        boolean[] preSelected = new boolean[items.size()];
        for (int i = count1; i < items.size(); i++) {
            preSelected[i] = true;
        }
        final List<CardSelectDialog.CardItem> cardInfos = items;
        CardSelectDialog dialog = new CardSelectDialog(util.activity, util.imageLoader);
        util.panel().setCardSelectDialog(dialog);
        dialog.setMode(CardSelectDialog.MODE_UNSELECT)
                .setTitle(util.selectTitleText(560, "选择卡片"))
                .setCards(items)
                .setPreSelected(preSelected)
                .setSelectRange(min, max)
                .setCancelable(cancelable)
                .setFinishable(finishable)
                .setLocalPlayer(util.engine().localPlayer(0))
                .setListener(new CardSelectDialog.OnCardSelectListener() {
                    @Override
                    public void onCardClicked(int index) {
                        // event_handler.cpp L882-896：点击即提交 [1, select_seq]
                        ByteBuffer buf = ByteBuffer.allocate(2);
                        buf.order(ByteOrder.LITTLE_ENDIAN);
                        buf.put((byte) 1);
                        if (index >= 0 && index < cardInfos.size()) {
                            buf.put((byte) cardInfos.get(index).selectSeq);
                        }
                        util.engine().sendResponse(buf.array());
                    }

                    @Override
                    public void onCancel() {
                        util.sendResponseInt(-1);
                    }
                })
                .setOnDismissListener(() -> {
                    clearFieldCardsForDialog();
                    util.panel().hideCancelOrFinishButton();
                    util.panel().setCardSelectDialog(null);
                })
                .show();
        // 关闭统一由 cardDetailPanel 的 cancel/finish 按钮承担（对齐 gframe ShowCancelOrFinishButton）
        if (finishable) {
            util.panel().showCancelOrFinishButton("完成");
        } else if (cancelable) {
            util.panel().showCancelOrFinishButton("取消");
        } else {
            util.panel().hideCancelOrFinishButton();
        }
    }

    private void sendCardSelectResponse(List<CardSelectDialog.CardItem> cardInfos, List<Integer> selectedIndices) {
        // C++ SetResponseSelectedCards：respbuf[0]=len，其后按点击顺序填充 select_seq
        ByteBuffer buf = ByteBuffer.allocate(1 + selectedIndices.size());
        buf.order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) selectedIndices.size());
        for (int idx : selectedIndices) {
            if (idx >= 0 && idx < cardInfos.size()) {
                buf.put((byte) cardInfos.get(idx).selectSeq);
            }
        }
        util.engine().sendResponse(buf.array());
    }

    private void sendSumResponse(List<Integer> selectedIndices, int mustCount) {
        // playerop.cpp L697-712：总数 ∈ [min+mcount, max+mcount]；
        // 前 mcount 个值核心忽略（must 占位），其后为可选卡在可选列表中的 index
        ByteBuffer buf = ByteBuffer.allocate(1 + mustCount + selectedIndices.size());
        buf.order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) (mustCount + selectedIndices.size()));
        for (int i = 0; i < mustCount; i++) {
            buf.put((byte) 0);
        }
        for (int idx : selectedIndices) {
            buf.put((byte) idx);
        }
        util.engine().sendResponse(buf.array());
    }

    public void showConfirmCardsDialog(ByteBuffer data) {
        // duelclient.cpp L2518-2617：GameEngine 转发 skipPanel(1) + n×[code4 ctrl1 loc1 seq1]
        // 纯展示：OK 仅关闭（无响应数据），对齐 C++ BUTTON_CARD_SEL_OK 的 actionSignal.Set()
        // duelclient.cpp L2563-2564：录像（isReplay）时面板确认卡根本不进 panel_confirm，
        // 不弹确认面板——直接跳过此环节继续播放，不持闸也不等点确定
        if (util.engine().replayMode) {
            util.panel().hideCancelOrFinishButton();
            util.engine().releaseMsgGateForDialog(); // 弹不出：释放可能持有的闸门（applyConfirmCards 已按录像不持闸）
            return;
        }
        if (data == null || data.remaining() < 1) {
            util.panel().hideCancelOrFinishButton();
            util.engine().releaseMsgGateForDialog(); // 弹不出：释放 applyConfirmCards 的同步持闸
            return;
        }
        int skipPanel = data.get() & 0xFF;
        List<CardDisplayDialog.CardItem> items = new ArrayList<>();
        int total = 0; // 整条确认的条目数（含非卡组/额外的项）
        while (data.remaining() >= 7) {
            int rawCode = data.getInt();
            int ctrl = data.get() & 0xFF;
            int loc = data.get() & 0xFF;
            int seq = data.get() & 0xFF;
            total++;
            // duelclient.cpp L2546-2566：仅卡组/额外（l & 0x41）的卡进入面板确认
            if ((loc & 0x41) != 0) {
                int code = resolveCardCode(rawCode, ctrl, loc, seq, 0);
                items.add(new CardDisplayDialog.CardItem(code, ctrl, loc, seq, 0));
            }
        }
        // skip_panel、整条确认为单卡（count==1，C++ L2549-2561 走卡组/额外单卡翻卡动画、不进
        // panel_confirm）或无卡组/额外卡时不弹面板；多卡确认时哪怕只有 1 张卡组/额外卡也要列（同 C++
        // panel_confirm.size() 非零即弹）
        if (skipPanel != 0 || total <= 1 || items.isEmpty()) {
            util.panel().hideCancelOrFinishButton();
            util.engine().releaseMsgGateForDialog(); // 弹不出：释放 applyConfirmCards 的同步持闸
            return;
        }
        // 对齐 duelclient.cpp L2610：观战者（player_type==7）不弹确认卡片面板，
        // 也不持闸阻塞消息线程——观战只跟随实况动画推进
        if (util.engine().isSpectator()) {
            util.panel().hideCancelOrFinishButton();
            util.engine().releaseMsgGateForDialog(); // 观战不弹：防御性释放（applyConfirmCards 已按观战不持闸）
            return;
        }
        CardDisplayDialog dialog = new CardDisplayDialog(util.activity, util.imageLoader);
        util.panel().setCardDisplayDialog(dialog);
        // duelclient.cpp L2611：标题取系统字符串 208（"确认%d张卡"）
        dialog.setTitle(DuelLogDialog.sysFormat(208, "确认%d张卡", items.size()))
                .setCards(items)
                .setLocalPlayer(util.engine().localPlayer(0))
                .setCardClickListener(this::showCardInfoFromItem)
                .setOnDismissListener(() -> {
                    util.panel().hideCancelOrFinishButton();
                    util.panel().setCardDisplayDialog(null);
                    // 对齐 C++ BUTTON_CARD_SEL_OK → actionSignal.Set()：确认后释放闸门继续派发后续消息
                    util.engine().releaseMsgGateForDialog();
                })
                .show();
        // CardDisplayDialog.show 内部吞异常/窗口 token 未就绪时会静默不弹：没弹出来绝不能持闸，
        // 否则不会有任何 onDismiss 来放闸（该弹窗持闸无超时兜底），整条消息链永久卡死
        if (!dialog.isShowing()) {
            util.panel().hideCancelOrFinishButton();
            util.panel().setCardDisplayDialog(null);
            util.engine().releaseMsgGateForDialog();
            return;
        }
        // 对齐 C++ MSG_CONFIRM_CARDS 显示面板后 actionSignal.Wait()：持闸暂停决斗进度，直到点确定
        util.engine().holdMsgGateForDialog();
    }

    public void showCardInfoFromItem(CardDisplayDialog.CardItem item) {
        ClientCard card = new ClientCard();
        // code 可能带 0x80000000 翻面标志位，掩码后再使用（对齐 duelclient.cpp code & 0x7fffffff）
        card.code = item.code & 0x7fffffff;
        card.controler = (item.controler == util.engine().localPlayer(0)) ? 0 : 1;
        card.location = item.location;
        card.sequence = item.sequence;
        card.position = 0x1;
        util.activity.showCardInfoPanel(card);
    }
}
