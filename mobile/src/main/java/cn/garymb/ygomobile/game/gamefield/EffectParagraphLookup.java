package cn.garymb.ygomobile.game.gamefield;

import android.util.Log;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import cn.garymb.ygomobile.render.card.EffectParagraphs;
import ocgcore.DataManager;
import ocgcore.data.Card;

/**
 * 效果描述字符串 id（{@code code*16+n}）→ 卡面效果段落文档序 的文本反查入口，
 * 供「可发动效果背景呼吸」（{@link EffectActivatableHints}）与「已发动效果账本」
 * （{@link EffectActivationLedger}）共用。
 * <p>问题背景：{@code desc} 的低 4 位只是 cdb {@code texts.str{n+1}} 的索引，脚本
 * {@code SetDescription(aux.Stringid(id, n))} 的 n 并不保证等于卡面 ①②③ 圆圈序
 * （典型如 53334641：index 0 被超量素材提示占用，①② 用的是 1/2）。此前两处直接取
 * {@code desc & 0xf} 当段落序，导致呼吸高亮错段。现改为：用 {@code DataManager.getDesc}
 * 取出该 desc 的提示文本，在卡面 {@code texts.desc} 的段落模型里按文本反查真实段落序。
 * <p>回退策略：文本取不到（系统字符串/空串）、卡表未加载、卡面无描述、反查无唯一命中、
 * 结果超出低 4 位可表示范围（渲染侧以 {@code code*16+offset} 重建后再 {@code &0xf}）时，
 * 一律退回旧的 {@code desc & 0xf} 口径，保证不改变既有可用场景的行为。
 * <p>例外：脚本用 1160/1163~1169 一类「动作分类系统串」标注发动（如 6417578 的 1169
 * 「融合召唤」）时，本串不携序号，但卡面只有唯一效果段落即可确定归轴（见
 * {@link #categoryParagraph}）——否则这类魔陷的发动在卡详上既不可发动呼吸也不打勾。
 * <p>线程模型：引擎派发线程写（命令解析/连锁登记）、UI 线程读；卡码→段落模型缓存为
 * 并发容器，缓存条目以 {@code Card.Desc} 引用做失效判据——卡表 force 重载/切换语言后
 * 新 Card 实例的描述串引用必变，命中旧引用时自动重建；另提供 {@link #clearCache()} 供
 * 新一局/胜负重同步时主动收口。
 */
final class EffectParagraphLookup {

    private static final String TAG = "EffectParagraphLookup";

    private EffectParagraphLookup() {}

    private static final class Cached {
        /** 建缓存时的 Card.Desc 引用：卡表重载/换语言后引用必变，据此自动失效 */
        final String descSource;
        final EffectParagraphs model;

        Cached(String descSource, EffectParagraphs model) {
            this.descSource = descSource;
            this.model = model;
        }
    }

    private static final ConcurrentHashMap<Integer, Cached> CACHE = new ConcurrentHashMap<>();

    /**
     * 脚本拿系统串而非 {@code aux.Stringid} 标注发动的「动作分类串」集合（strings.conf）：
     * 1160 在灵摆区域发动、1163~1169 灵摆/同调/超量/连接/上级/仪式/融合召唤。
     * <p>为什么必须单独处理（真机日志实锤）：{@code 与神之假身的接触 6417578} 从手卡发动时
     * {@code MSG_SELECT_IDLECMD} 选项与 {@code MSG_CHAINING} 携的 desc 均为 {@code 0x491=1169}
     * 「融合召唤」，不落在 {@code code*16+n} 那根轴上；旧口径一律当无段落含义丢弃，于是该卡的
     * 可发动呼吸与已发动打勾全都不会出现。
     * <p>不把 1161「效果处理」/1162「效果重置」纳入：它们是 conti 待处理项与效果重置的分类串，
     * 不是本卡某个效果段落的发动，归轴会变成误标。
     */
    private static boolean isCategoryDesc(int descRaw) {
        return descRaw == 1160 || (descRaw >= 1163 && descRaw <= 1169);
    }

    /**
     * 动作分类串能否安全归到本卡的效果段落：仅当卡面只有<b>唯一</b>一个带序号效果段落时成立
     *（那一段就是本次发动，实测 6417578 「这个卡名的卡在1回合只能发动1张。①：…融合召唤。」）；
     * 多段卡无从判断是哪一段，返回 -1 让调用方按旧口径丢弃，宁缺不错。
     */
    static int categoryParagraph(int code, int descRaw) {
        if (!isCategoryDesc(descRaw)) return -1;
        return soleParagraphCode(code);
    }

    /**
     * 发动账本专用的「卡面唯一效果段」归轴（用户新规格3）：脚本没给「卡的发动」写
     * {@code SetDescription}（{@code descRaw == 0}，如灵摆呼唤、过度调和、天底的使徒一类只有 ①、
     * 没有 ② 以上的卡）时，本次链上的发动只可能是卡面那唯一一段，否则这笔发动根本不入账、
     * 「持续适用中效果」列表永远看不到它。
     * <p>绝不可复用到可发动登记（{@link EffectActivatableHints#register}）：那里的 desc==0 大量是
     * 召唤/特殊召唤/盖放那类不携效果文字的选项，归轴会把 ① 错标成「此刻可发动」并让它呼吸。
     */
    static int soleParagraphForNoDescActivation(int code) {
        return soleParagraphCode(code);
    }

    /** 卡面恰只有一个带序号效果段落时返回该段文档序 0，否则 -1（多段卡宁缺不错） */
    private static int soleParagraphCode(int code) {
        Card card = DataManager.get().getCardManager().getCard(code);
        if (card == null || card.Desc == null || card.Desc.isEmpty()) return -1;
        EffectParagraphs model = modelFor(code, card.Desc);
        return model.paragraphCount == 1 ? 0 : -1;
    }

    /** 已告警过的 (卡码, desc)：同一笔失败只报一次，避免每个命令/连锁反复刷屏 */
    private static final Set<Long> WARNED = ConcurrentHashMap.newKeySet();

    /**
     * 把 desc 整数解析为卡面段落文档序；无法可靠反查时回退 {@code desc & 0xf}。
     *
     * @param code    效果归属卡码（报文里的卡码，异画镜像由调用方各自处理）
     * @param descRaw 效果描述整数（{@code code*16+n} 或系统字符串 id）
     */
    static int offsetOf(int code, int descRaw) {
        final int fallback = (int) (descRaw & 0xf);
        final long uid = descRaw & 0xFFFFFFFFL;
        if (code <= 0) return fallback;
        // 系统串区间：能归轴的只有「动作分类串 + 卡面唯一效果段」这一种情形，其余仍按旧口径
        if (uid <= DataManager.MAX_STRING_ID) {
            int sole = categoryParagraph(code, descRaw);
            if (sole >= 0) {
                Log.d(EffectActivatableHints.MARK_TAG, "sys-desc code=" + code + " desc=" + descRaw
                        + " (动作分类串) -> 唯一效果段 offset=" + sole);
                return sole;
            }
            return fallback;
        }
        DataManager dm = DataManager.get();
        // 启动期/重载期卡表未就绪属正常态：静默回退，不当成反查失败告警
        if (!dm.isDataLoaded()) return fallback;
        String text = dm.getDesc(descRaw, null);
        if (text == null || text.isEmpty()) {
            warnFallback(code, descRaw, text, fallback, -1, "cdb str 为空");
            return fallback;
        }
        Card card = dm.getCardManager().getCard(code);
        if (card == null || card.Desc == null || card.Desc.isEmpty()) {
            warnFallback(code, descRaw, text, fallback, -1, "卡面描述为空");
            return fallback;
        }
        int offset = modelFor(code, card.Desc).indexOfText(text);
        if (offset < 0 || offset > 0xf) {
            warnFallback(code, descRaw, text, fallback, offset,
                    offset < 0 ? "无唯一匹配" : "匹配段落超出 0..15");
            return fallback;
        }
        return offset;
    }

    /** 本 desc 是否已指向本卡某个效果段落（给「发动同时挑效果」的补记做门槛）：
     *  {@code desc==0}（脚本没给「卡的发动」设 description，如两颗心灵的 e1）无段落含义；
     *  卡码型串（{@code code*16+n}）恒有；系统串仅「动作分类串且卡面唯一效果段」算有——
     *  已指向段落的链（如 无限泡影 的 MSG_CHAINING desc=Stringid(id,0)）不应再把选项窗里
     *  供选的其它串当成另一个已发动效果 */
    static boolean hasParagraphMeaning(int code, int descRaw) {
        long uid = descRaw & 0xFFFFFFFFL;
        if (code <= 0 || uid == 0) return false;
        if (uid <= DataManager.MAX_STRING_ID) return categoryParagraph(code, descRaw) >= 0;
        return ((uid >>> 4) & 0x0fffffffL) == code;
    }

    /** 文本反查失败回退 desc 低 4 位时的告警：按 (卡码, desc) 进程内只报一次。
     *  日志保留完整 desc（含十六进制）与 cdb str 文本，供发现「str 不是卡面段落原文」的
     *  cdb 治理点；修复 cdb 后 {@link #clearCache()} 会连同已告警集合一并清空，便于重新诊断 */
    private static void warnFallback(int code, int descRaw, String text, int fallback, int matched, String reason) {
        long key = ((long) code << 32) | (descRaw & 0xFFFFFFFFL);
        if (!WARNED.add(key)) return;
        Log.w(TAG, "effect paragraph fallback(" + reason + "): code=" + code
                + " desc=" + descRaw + "(0x" + Integer.toHexString(descRaw) + ")"
                + " str=\"" + brief(text) + "\" match=" + matched + " -> offset=" + fallback);
    }

    /** 日志文本截断：段落文本可能很长，logcat 单条有长度上限，保留开头足以识别 cdb 条目 */
    private static String brief(String text) {
        if (text == null) return "null";
        return text.length() <= 200 ? text : text.substring(0, 200) + "...";
    }

    /** 卡码 → 段落模型：Card.Desc 引用未变直接命中；变了（重载/换语言）就地重建 */
    private static EffectParagraphs modelFor(int code, String desc) {
        Cached cached = CACHE.get(code);
        if (cached != null && cached.descSource == desc) return cached.model;
        EffectParagraphs built = EffectParagraphs.build(desc);
        CACHE.put(code, new Cached(desc, built));
        return built;
    }

    /** 新一局/胜负/撤回重同步时清缓存（卡表本身不变，仅防长期驻留与热更卡包后过期）；
     *  已告警集合一并清空：卡包修复后同一笔失败能重新输出诊断日志 */
    static void clearCache() {
        CACHE.clear();
        WARNED.clear();
    }
}
