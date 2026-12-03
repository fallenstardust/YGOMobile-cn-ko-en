package cn.garymb.ygomobile.game.gamefield;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

import android.util.Log;

import ocgcore.DataManager;
import ocgcore.data.Card;

/**
 * 指令级「可发动效果」登记簿：登记当前命令询问下发的各可发动选项 desc
 *（MSG_SELECT_IDLE_CMD / MSG_SELECT_BATTLE_CMD / MSG_SELECT_CHAIN 每条可发动项均携带
 * 效果 uid = code*16+str 索引）。登记点与呼吸绿点/conti_act 动画同源：
 * CommandDataParser / ChainSelectController 在置 COMMAND_ACTIVATE 标志、入列
 * GameEngine.activatableCards 的同一时刻即登记，玩家点击带绿点的卡即发光，
 * 无需等到命令菜单出现「发动」按钮。
 * <p>「卡的发动的同时挑选要发动的效果」类（永续陷阱的发动附带场上效果等）另由
 * {@code OptionDialog} 按 {@link #belongsTo} 校验后登记候选段落：这类卡的「卡的发动」effect
 * 常不设 description，命令/连锁选项里的 desc 为 0，被挑选的效果段落只在 MSG_SELECT_OPTION
 * 这条报文里首次出现。
 * <p>段落序不再直接取 desc 低 4 位：低 4 位只是 cdb {@code texts.str{n+1}} 的索引，
 * 脚本 {@code aux.Stringid(id, n)} 的 n 与卡面 ①②③ 圆圈序并不保证一致（超量素材提示等
 * 占用低位是常见情形）。登记时统一经 {@link EffectParagraphLookup#offsetOf} 用 desc 文本
 * 在卡面描述里反查真实段落序，查不到才回退旧口径。
 * <p>与 {@link EffectActivationLedger}（已发动：绿/红勾+置灰，跨回合账本）相对，本登记簿
 * 只描述「此刻可发动」：登记维度为卡码 × 半场（本地索引 0=我方 1=对方，同账本口径），
 * 异画与本卡共用效果脚本，登记时按卡码镜像写入其 alias，查询按 卡码+alias 并集。
 * <p>双方均登记：主阶/战斗指令（MSG_SELECT_IDLE_CMD / MSG_SELECT_BATTLE_CMD）为全桌广播，
 * 对方轮的报文同样经 CommandDataParser 解析入列，其条目落在半场 1；连锁询问按收信方下发，
 * 谁收到谁的条目。卡详据此把对应序号段铺背景色呼吸高亮（用户新规格：双方同用
 * holo_blue_bright 透明度 50%↔20% 循环，不再按半场分前景色；登记半场仅作查询隔离）。
 * <p>生命周期：随命令询问存续——GameEngine.clearCommandFlags（新 idle/battle 询问解析前、
 * 连锁询问进入前、决斗结束清场、撤回重同步）与 ChainSelectController.clearChainSelect
 *（连锁应答/清理，与绿点消失同步）一并清空；<b>单个卡码在本卡效果发动的当下由
 * {@link #removeCode} 单独摘除</b>（MSG_CHAINING 登记账本之后、「卡的发动同时选定效果」
 * 补记之后）——一挂链就不再是「此刻可发动」，留着会让卡详同一段同时命中可发动与已发动；
 * 登记/摘除/清空后均调 {@code CardDetailPanel.refreshCardDetailMarks} 即时刷新展示中的卡详（用户新规格3）。
 * <p>线程模型：引擎派发线程写（命令解析入列）、UI/后台绑定线程读；与账本同款并发安全容器。
 */
public final class EffectActivatableHints {

    private static final ConcurrentHashMap<Integer, Set<Integer>> BY_CODE = new ConcurrentHashMap<>();

    /** 效果段落标记链路的统一诊断 tag（登记/摘除/记账/绑定四点同 tag，一眼看完一条发动） */
    public static final String MARK_TAG = "EffectMark";

    private EffectActivatableHints() {}

    /** 登记 code 卡（半场 side）的一个可发动选项 desc：仅卡码型字符串 id（>MAX_STRING_ID）
     *  有段落含义，desc==0（无效果文字的选项，如召唤/特召段）与系统字符串 id 忽略；
     *  段落序经 {@link EffectParagraphLookup#offsetOf} 按 desc 文本反查卡面圆圈序
     *  （反查失败才回退低 4 位），选项重复下发以幂等集合去重 */
    public static void register(int code, int side, int descRaw) {
        long uid = descRaw & 0xFFFFFFFFL;
        if (code <= 0) return;
        // 系统串区间的 desc 本来无段落含义（如两颗心灵的 desc==0），但脚本拿 1160/1163~1169
        // 「动作分类串」标注发动的那一类（实测 6417578 携 1169「融合召唤」）在卡面只有唯一
        // 效果段落时可确定归轴，不能一律丢弃，否则这类魔陷从命令菜单起就不呼吸
        if (uid <= DataManager.MAX_STRING_ID
                && EffectParagraphLookup.categoryParagraph(code, descRaw) < 0) {
            // 诊断（统一 tag，方便 `adb logcat -s EffectMark` 一条链看完）：命令/连锁选项
            // 本身不携效果段落时此处直接丢弃，卡详永远不可能呼吸
            Log.d(MARK_TAG, "hint-skip code=" + code + " side=" + side
                    + " desc=0x" + Integer.toHexString(descRaw) + " (无段落含义)");
            return;
        }
        int offset = EffectParagraphLookup.offsetOf(code, descRaw);
        Log.d(MARK_TAG, "hint+ code=" + code + " side=" + side + " desc=0x"
                + Integer.toHexString(descRaw) + " -> offset=" + offset);
        add(code, side, offset);
        // alias 镜像：异画卡与其的本卡（或反之）共用同一效果段落编号，两码都要能查到
        Card c = DataManager.get().getCardManager().getCard(code);
        if (c != null && c.Alias > 0 && c.Alias != code) {
            add(c.Alias, side, offset);
        }
    }

    /** desc 是否为 code 卡自身的效果提示（脚本 {@code aux.Stringid(code, n) = code*16+n}）：
     *  「卡的发动同时挑选效果」的选项窗与 HINT_OPSELECTED 回报都不带卡码，只有一个字符串 id，
     *  按内嵌卡码与本链发动卡比对才登记/补记，避免别的卡的选项文字点亮本卡段落 */
    public static boolean belongsTo(int code, int descRaw) {
        if (code <= 0) return false;
        long uid = descRaw & 0xFFFFFFFFL;
        if (uid <= DataManager.MAX_STRING_ID) return false;
        return (int) ((uid >>> 4) & 0x0fffffffL) == (code & 0x7fffffff);
    }

    private static void add(int code, int side, int offset) {
        int key = code * 2 + side;
        Set<Integer> s = BY_CODE.get(key);
        if (s == null) {
            s = new CopyOnWriteArraySet<>();
            Set<Integer> prev = BY_CODE.putIfAbsent(key, s);
            if (prev != null) s = prev;
        }
        s.add(offset);
    }

    /** 整体摘除本卡码（含 alias 并集）双半场的可发动段落：效果一挂上连锁就不再是
     *  「此刻可发动」，改由 {@link EffectActivationLedger} 以「已发动」（绿/红勾+置灰）呈现。
     *  <p>不摘除的后果（用户反馈「魔陷发动后①②段不打勾」的直接原因）：登记簿条目随命令
     *  询问存续，发动之后到下一条询问之间同一段既在账本里又在登记簿里，卡详按段渲染时
     *  「可发动呼吸」与「已发动打勾」叠在一起，语义上此时只该显示已发动。
     *  <p>调用时机为 MSG_CHAINING 登记账本之后，以及「卡的发动同时选定效果」补记之后；
     *  下一个命令/连锁询问到达时按当时真正可发动的效果重新登记，摘除不会漏标。 */
    public static void removeCode(int code) {
        if (code <= 0) return;
        Log.d(MARK_TAG, "hint- code=" + code);
        removeSides(code);
        Card c = DataManager.get().getCardManager().getCard(code);
        if (c != null && c.Alias > 0 && c.Alias != code) removeSides(c.Alias);
    }

    /** 同一卡码的两个半场键（code*2+0 / code*2+1）一并移除 */
    private static void removeSides(int code) {
        BY_CODE.remove(code * 2);
        BY_CODE.remove(code * 2 + 1);
    }

    /** 本卡码（含 alias 并集）在指定半场当前可发动的效果段落文档序集合；
     *  side=-1（纯卡表展示无归属）不发光，返回空 */
    public static List<Integer> offsetsFor(int code, int alias, int side) {
        if (code <= 0 || side < 0) return Collections.emptyList();
        List<Integer> out = new ArrayList<>();
        collect(code, side, out);
        if (alias > 0 && alias != code) collect(alias, side, out);
        return out;
    }

    private static void collect(int code, int side, List<Integer> out) {
        Set<Integer> s = BY_CODE.get(code * 2 + side);
        if (s == null) return;
        for (Integer o : s) {
            if (!out.contains(o)) out.add(o);
        }
    }

    /** 新命令询问到达 / 连锁清理 / 决斗结束时的整体清空 */
    public static void clear() {
        BY_CODE.clear();
    }

    /** 视角互换（纯单人逐回合自动翻转/观战切视角/回放交换）：条目键按奇偶编码半场
     *  （code*2+side），与 {@link EffectActivationLedger#swapSides()} 同批次奇偶对调，
     *  否则 swapField 已翻转场卡 controler 而登记半场过期——自己方可发动条目被记到对面，
     *  点自己的卡查不到、点对方卡反而命中（发光颜色绿橙互换） */
    public static void swapSides() {
        for (Map.Entry<Integer, Set<Integer>> e : new ArrayList<>(BY_CODE.entrySet())) {
            int key = e.getKey();
            Set<Integer> offsets = e.getValue();
            if (offsets == null || offsets.isEmpty()) continue;
            int flipped = key ^ 1;
            BY_CODE.remove(key);
            Set<Integer> dst = BY_CODE.get(flipped);
            if (dst == null) {
                dst = new CopyOnWriteArraySet<>();
                Set<Integer> prev = BY_CODE.putIfAbsent(flipped, dst);
                if (prev != null) dst = prev;
            }
            dst.addAll(offsets);
        }
    }
}
