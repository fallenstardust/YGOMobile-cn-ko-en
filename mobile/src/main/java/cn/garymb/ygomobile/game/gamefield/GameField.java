package cn.garymb.ygomobile.game.gamefield;
import cn.garymb.ygomobile.game.replay.ReplayPosSnap;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.enums.CardLocation;
import ocgcore.enums.CardPosition;

public class GameField {
    public static final int MAX_MONSTER_ZONE = 7;
    public static final int MAX_SPELL_ZONE = 8;
    public static final int MAX_FIELD_SIZE = 8;
    public static final int MAX_HAND = 20;
    public static final int MAX_GRAVE = 128;
    public static final int MAX_REMOVED = 128;
    public static final int MAX_EXTRA = 32;
    public static final int MAX_DECK = 128;
    public static final int MAX_LAYER_COUNT = 6;

    public static final int QUERY_CODE = 0x01;
    public static final int QUERY_POSITION = 0x02;
    public static final int QUERY_ALIAS = 0x04;
    public static final int QUERY_TYPE = 0x08;
    public static final int QUERY_LEVEL = 0x10;
    public static final int QUERY_RANK = 0x20;
    public static final int QUERY_ATTRIBUTE = 0x40;
    public static final int QUERY_RACE = 0x80;
    public static final int QUERY_ATTACK = 0x100;
    public static final int QUERY_DEFENSE = 0x200;
    public static final int QUERY_BASE_ATTACK = 0x400;
    public static final int QUERY_BASE_DEFENSE = 0x800;
    public static final int QUERY_REASON = 0x1000;
    public static final int QUERY_REASON_CARD = 0x2000;
    public static final int QUERY_EQUIP_CARD = 0x4000;
    public static final int QUERY_TARGET_CARD = 0x8000;
    public static final int QUERY_OVERLAY_CARD = 0x10000;
    public static final int QUERY_COUNTERS = 0x20000;
    public static final int QUERY_OWNER = 0x40000;
    public static final int QUERY_STATUS = 0x80000;
    public static final int QUERY_IS_PUBLIC = 0x100000;
    public static final int QUERY_LSCALE = 0x200000;
    public static final int QUERY_RSCALE = 0x400000;
    public static final int QUERY_LINK = 0x800000;

    // client_field.cpp / materials.cpp 常量
    public static final float PI = 3.1415926f;
    public static final int POS_FACEUP = 0x5;
    public static final int POS_FACEDOWN = 0xA;
    public static final int POS_ATTACK = 0x3;
    public static final int POS_DEFENSE = 0xC;

    /** client_field.h STATUS_PROC_COMPLETE：以正规程序特殊召唤过的标记 */
    public static final int STATUS_PROC_COMPLETE = 0x0008;
    /** ocgcore common.h STATUS_DISABLED：效果被无效（无限泡影类） */
    public static final int STATUS_DISABLED = 0x0001;
    /** ocgcore common.h STATUS_FORBIDDEN：表示形式/行动被禁止（技能抽取类） */
    public static final int STATUS_FORBIDDEN = 0x04000000;
    /** ocgcore common.h L365 CHINT_TURN：卡片自身的回合计数（终焉倒计时/光之护封剑/波动加农炮一类
     *  {@code Card.SetTurnCounter(n)}），value 即剩余回合数，duelclient.cpp L4116-4130 据此播 showcard=6
     *  的居中数字动画并在气泡里补一行「还剩n个回合」 */
    public static final int CHINT_TURN = 1;
    /** ocgcore common.h L366 CHINT_CARD：提示值为一张卡码（如「以[名]为对象的…」） */
    public static final int CHINT_CARD = 2;
    /** ocgcore common.h L367 CHINT_RACE：提示值为种族掩码 */
    public static final int CHINT_RACE = 3;
    /** ocgcore common.h L368 CHINT_ATTRIBUTE：提示值为属性掩码 */
    public static final int CHINT_ATTRIBUTE = 4;
    /** ocgcore common.h L369 CHINT_NUMBER：提示值为一个数字（指示物上限一类） */
    public static final int CHINT_NUMBER = 5;
    /** duelclient.cpp MSG_CARD_HINT L4104 CHINT_DESC_ADD：为卡片追加一条效果文字提示 */
    public static final int CHINT_DESC_ADD = 6;
    /** duelclient.cpp MSG_CARD_HINT L4106 CHINT_DESC_REMOVE：移除一条提示，计数归零才真正删除 */
    public static final int CHINT_DESC_REMOVE = 7;
    /** ocgcore common.h L379 PHINT_DESC_ADD：MSG_PLAYER_HINT 追加一条玩家级描述提示 */
    public static final int PHINT_DESC_ADD = 6;
    /** ocgcore common.h L380 PHINT_DESC_REMOVE：MSG_PLAYER_HINT 撤回一条玩家级描述提示 */
    public static final int PHINT_DESC_REMOVE = 7;
    /** gframe client_field.h L195 CARD_QUESTION（谜题）：作为 MSG_PLAYER_HINT 的 value 下发时，
     *  本端进入/解除「不可确认墓地」禁止态（对齐 duelclient.cpp MSG_PLAYER_HINT L4139-4150） */
    public static final int CARD_QUESTION = 38723936;

    public static class PlayerField {
        public int lp;
        public final List<ClientCard> deck = new ArrayList<>();
        public final List<ClientCard> hand = new ArrayList<>();
        public final List<ClientCard> monsterZone = new ArrayList<>();
        public final List<ClientCard> spellZone = new ArrayList<>();
        public final List<ClientCard> grave = new ArrayList<>();
        public final List<ClientCard> removed = new ArrayList<>();
        public final List<ClientCard> extra = new ArrayList<>();
        public ClientCard fieldSpell;

        public PlayerField() {
            for (int i = 0; i < MAX_DECK; i++) deck.add(null);
            for (int i = 0; i < MAX_HAND; i++) hand.add(null);
            for (int i = 0; i < MAX_MONSTER_ZONE; i++) monsterZone.add(null);
            for (int i = 0; i < MAX_SPELL_ZONE; i++) spellZone.add(null);
            for (int i = 0; i < MAX_GRAVE; i++) grave.add(null);
            for (int i = 0; i < MAX_REMOVED; i++) removed.add(null);
            for (int i = 0; i < MAX_EXTRA; i++) extra.add(null);
        }

        public void clear() {
            lp = 8000;
            // 堆区列表是「定长 null 填充、头部压实」结构：size() 是容量不是张数。曾被按张数
            // 裁短列表的操作（TAG 换人）削掉的容量必须在此补回，否则下一局 initial 建堆会被
            // 容量静默截断，表现为卡组/额外张数不是 0 但少于服务端声明的实际张数
            restoreCapacity(deck, MAX_DECK);
            restoreCapacity(hand, MAX_HAND);
            restoreCapacity(grave, MAX_GRAVE);
            restoreCapacity(removed, MAX_REMOVED);
            restoreCapacity(extra, MAX_EXTRA);
            for (int i = 0; i < deck.size(); i++) deck.set(i, null);
            for (int i = 0; i < hand.size(); i++) hand.set(i, null);
            for (int i = 0; i < monsterZone.size(); i++) monsterZone.set(i, null);
            for (int i = 0; i < spellZone.size(); i++) spellZone.set(i, null);
            for (int i = 0; i < grave.size(); i++) grave.set(i, null);
            for (int i = 0; i < removed.size(); i++) removed.set(i, null);
            for (int i = 0; i < extra.size(); i++) extra.set(i, null);
            fieldSpell = null;
        }

        /** 把定长堆区列表补回应有容量（只增不减，多出的容量原样保留） */
        private static void restoreCapacity(List<ClientCard> list, int capacity) {
            while (list.size() < capacity) list.add(null);
        }

        public List<ClientCard> getLocationList(int loc) {
            if (loc == CardLocation.Deck.value()) return deck;
            if (loc == CardLocation.Hand.value()) return hand;
            if (loc == CardLocation.MonsterZone.value()) return monsterZone;
            if (loc == CardLocation.SpellZone.value()) return spellZone;
            if (loc == CardLocation.Grave.value()) return grave;
            if (loc == CardLocation.Removed.value()) return removed;
            if (loc == CardLocation.Extra.value()) return extra;
            return null;
        }
    }

    public static class ChainInfo {
        public ClientCard chainCard;
        public int code;
        public int desc;
        public int controler;
        public int location;
        public int sequence;
        public boolean solved;
        public boolean needDistinguish;
        /** 该次发动登记进发动账本时的登记序（MSG_CHAINING 里 record 后的
         *  {@link EffectActivationLedger#eventCount()} 快照，0=未知）：效果处理阶段适用的
         *  HINT_ZONE/MSG_FIELD_DISABLED 标注据此落戳，撤回剪除时比较的是「造成者那次发动」
         *  而非标注消息到达时刻（连锁交错时后链先结算、无关发动后登记会误清保留中的标注） */
        public int activationOrdinal;
        /** 本次发动属「须一直待在场上才适用」的魔陷（对齐 ocgcore processor.cpp L4428-4432 给链打
         *  CHAIN_CONTINUOUS_CARD 的判据：卡种为永续/装备/场地/灵摆型的魔法或陷阱，且 MSG_CHAINED
         *  时刻发动卡正表侧在魔陷区）：这类卡在效果适用前被连锁弄离场/变里侧时核心直接跳过本链的
         *  效果处理，故本端也不能把它计入「持续适用中效果」（见 DuelEventHandlerBase.onChainSolving）。
         *  在 MSG_CHAINED 落标志而非 MSG_CHAINING，是因为代价在两步之间扣完：以除外自己为代价的
         *  永续陷阱（D.D. Wave、非再生类）此刻已在除外区，照常适用、不该被打上本标志 */
        public boolean needStayField;
        /** 本链是否被引擎问过「卡的发动的同时要不要使用这张卡的效果」（MSG_SELECT_EFFECTYN 携
         *  系统串 94）：ocgcore {@code add_chain} 的 cteffect 分支（永续陷阱的纯「卡的发动」附带
         *  场上诱发效果，见 processor.cpp L4239-4268）先挂链再问挑哪个效果，候选效果的 description
         *  只在随后的 MSG_SELECT_OPTION / HINT_OPSELECTED 里出现，命令与连锁选项携的是「卡的发动」
         *  本身的 desc（脚本多为 0），故卡详的①②可发动呼吸与已发动打勾只能从这两条报文取。
         *  <p>本标志用于把它们严格限定在该分支：另一条同样发 MSG_SELECT_OPTION 的链路
         *  （{@code chain::required_handorset_effects}，processor.cpp L4312-4368）候选的是
         *  「从手卡/盖放回合发动」这类发动方式许可标记效果，脚本给它们的 SetDescription 复用的
         *  正是 {@code aux.Stringid(id, n)} 同一根序号轴（实测 无限泡影/拮抗胜负 等用 n=1），
         *  不加区分会把从未发动过的效果段落标成可发动/已发动。MSG_CHAINING 重建本对象即归零 */
        public boolean simChoicePending;
        /** 本链 MSG_CHAINING 携的 desc 是否已经指向本卡某个效果段落（判定见
         *  {@code EffectActivationLedger.hasParagraphMeaning}）：两颗心灵一类把「卡的发动」
         *  effect 的 description 留空（desc==0 → false），实际发动哪个序号效果只能在随后的
         *  选项窗（MSG_SELECT_OPTION）里确定；而 无限泡影 一类发动效果自己就带
         *  {@code Stringid(id,0)}（true），选项窗里再出现的同号串是代价替代/发动方式许可标记，
         *  不能再当成另一个已发动效果补记。MSG_CHAINING 重建本对象即归零 */
        public boolean descHasParagraph;
        public List<ClientCard> targets = new ArrayList<>();
        /** 连锁图标（chain 旋转图 / number 序号）位置快照：MSG_CHAINED 时捕捉发动卡 xyz，卡因结算离开原位时图标不跟随，停在原地直到连锁消失。 */
        public boolean iconPosCaptured;
        public float iconX, iconY, iconZ;
    }

    /** 待挂超量素材——素材 MSG_MOVE 先于超量怪兽 MSG_MOVE 到达时暂存，待怪兽入格再补挂 */
    static final class PendingOverlay {
        final ClientCard card;
        final int ctrl;
        final int loc;
        final int seq;
        PendingOverlay(ClientCard card, int ctrl, int loc, int seq) {
            this.card = card;
            this.ctrl = ctrl;
            this.loc = loc;
            this.seq = seq;
        }
    }

    public final PlayerField[] players = new PlayerField[2];
    public int currentPlayer;
    public int currentPhase;
    public int turnCount;
    public boolean isTag;
    /** 回放快进重排期间的即时落位模式：移动/淡入淡出/LP/洗牌动画全部直接到位，不产生 aniFrame——动画闸门天然不阻塞，快进队列可单帧排空（GameEngine.drainReplayQueueNow）；投喂线程置位/复位、主线程派发链读取，volatile 防 JIT 提升旧值使落位门控失效 */
    public volatile boolean instantPlace = false;
    /**
     * 渲染循环心跳：{@code GameFieldView.onDrawFrame}（GL 线程）每帧调 {@code updateCardAnimation}
     * 时写入当前时间。卡片 aniFrame 只由这一条链递减，本值为 0 或长时间不更新即说明渲染根本没在跑
     *（决斗场 UI 被收走 / GL 曲面尚未创建），此时统一动画闸门只会一段一段等满兜底超时，回放表现为
     * 「只剩决斗背景、场上没有卡片、录像卡住」；投喂侧据此判定是否需要强制瞬时落位（ReplayPacer）。
     * GL 线程写、投喂/主线程读，volatile 保证跨线程立即可见。
     */
    public volatile long animBeatMs;
    /** 回放态遮蔽保护（用户规格：不引擎重跑也要对方手卡正面）：合并的客户端视角录像里，对方手卡的 UPDATE_DATA/UPDATE_CARD 块被服务器中继遮蔽（整块清零或 code=0），而同一张卡的真实卡码已由流内 MSG_DRAW/MSG_MOVE 未遮蔽中继写入卡对象；若再让零块覆盖会把对方手卡永远压成背面。置位时手卡区已有卡码的卡忽略零块（ClientCard 为独立类，故本开关也为 static；仅随回放会话置位/复位，实况遮蔽语义不受影响） */
    public static boolean preserveMaskedHandCode = false;
    public List<ChainInfo> chains = new ArrayList<>();

    /** 正在构建中的连锁（对齐 dField.current_chain）：MSG_CHAINING 重建、BECOME_TARGET 追加 target、CHAINED 压入 chains；供生成「在连锁%d发动」等标签。 */
    public ChainInfo currentChain = new ChainInfo();
    public List<ClientCard> overlayCards = new ArrayList<>();
    /** 淡出中的已离场卡片（对齐 MSG_MOVE cl==0 FadeCard 后 RemoveCard）：结构性移除同步完成、卡片暂存本列表继续渲染，动画播完由 updateCardAnimation purge，避免消失卡瞬间掉帧。 */
    public final List<ClientCard> fadingCards = new ArrayList<>();
    /** C++ duelclient.cpp L2958 appear = quick_animation ? 12 : 20（本工程无快动画开关，取 20）：MSG_MOVE pl==0 / cl==0 出现与消失卡片的淡入淡出帧数 */
    public static final int APPEAR_FRAME = 20;
    final List<PendingOverlay> pendingOverlays = new ArrayList<>();
    final int[] keepDeck = new int[2];
    final int[] keepExtra = new int[2];
    boolean pilesWiped;
    public int[] extraPCount = new int[2];
    /**
     * 玩家级持续描述提示（对齐 client_field.h L91 {@code std::map<int,int> player_desc_hints[2]}，
     * 并在 {@code ClientField::Clear()} 一并清空）：MSG_PLAYER_HINT 的 PHINT_DESC_ADD/REMOVE 按
     * desc id 计数（同一提示被多个效果挂上时 >1，撤到 0 才消失）——如「珍珠的加护/限制-A」类
     * 挂在玩家身上而不是某张卡上的持续效果。
     * <p>旧实现只取了 CARD_QUESTION 那一支做「不可确认墓地」，其余提示整条丢弃（本端所没有
     * “玩家级 descHints 通道”的真相）；现已接上，由血条点击的玩家信息气泡列出。
     * 下标为本地视角侧（0=我方）；引擎派发线程写、主线程读（同在串行派发链上）。
     */
    @SuppressWarnings("unchecked")
    public final TreeMap<Integer, Integer>[] playerDescHints =
            new TreeMap[]{new TreeMap<>(), new TreeMap<>()};
    public long disabledField;
    /** 待落地的「禁用区域」选择结果（本地视角，位布局同 disabledField）：
     *  {@code Duel.SelectDisableField} 类脚本在玩家选完格子后立刻 Duel.Hint(HINT_ZONE) 宣告同一列，
     *  而白 X 用的 MSG_FIELD_DISABLED 要等效果处理末尾的 refresh_location_info 才下发（ocgcore
     *  processor.cpp 仅在 disabled_location 变化时发整值）——那一刻白 X 还未落地，同列魔陷格会先
     *  吃进玫红呼吸与无效徽记（用户反馈）。选格会话把选中的格位暂存到这里，供 applyHintZone 事前
     *  跳过同列标注，并在 MSG_FIELD_DISABLED 落地/回合结束/清场时作废。
     *  由 {@code FieldSelectManager.handlePlaceSelection} 经 {@link #setPendingDisfield} 写入。 */
    public int pendingDisfieldMask;
    /** 连锁处理期间缓冲的 HINT_ZONE 掩码与其当时的发动条数戳（见 {@link #applyHintZone}） */
    private int pendingHintZones;
    private int pendingHintStamp;
    /** HINT_ZONE 通讯（duelclient.cpp L1529-1572）展开出的被标注魔陷格集，位布局与 disabledField 同构（本地视角：seat0 MZ bits0-6 / SZ bits8-15，seat1 高 16 位）；仅接受无效类效果的 SZ 位来位——无限泡影类脚本效果处理成功时 Duel.Hint(HINT_ZONE, tp, 0x1<<(seq+8)) 宣告自身所在列的 SZONE 位，本端把它标到同列两张魔陷格——同侧 SZONE 格（同 seq）与对侧镜像 SZONE 格（4-seq，aux.GetColumn 同式）；仅主列 seq 0-4（额外怪兽列无魔陷对应格）。MZ 位（bit0-6/16-22）为封锁格子类卡片（封锁龙/黄金国亡灵 等，效果伴随 MSG_FIELD_DISABLED 白 X）的怪兽纵列宣告，桌面端只对掩码位瞬时高亮 40 帧、从不扩张魔陷格；本端若同样展开会出现「白 X 同纵列魔陷格错误显示泡影标注」的误报，故不产生持久标注。效果携 RESET_PHASE+PHASE_END，故下一个 MSG_NEW_TURN 清除。 */
    public int hintZoneMask;
    /** HINT_OPPO_SELECT_PLACE(12) 位置回报的瞬时高亮（本地视角，位布局同 hintZoneMask）与到期时刻：
     *  对手以 EFFECT_OPPO_SELECT_SPSUMMON_ZONE 代选特召位置后，引擎用独立 HINT 类型回报选中格
     *  （ocgcore operations.cpp move_to_field step1，恰为单一位）。桌面端按 selectable_field 高亮
     *  40 帧（duelclient.cpp），本端同样只做瞬时高亮——绝不并入 hintZoneMask：回报的 SZ 位与
     *  无限泡影类的单 SZ 位标注同形，并入会整回合误标玫红。引擎/Ui 线程写、GL 线程读，volatile 可见性 */
    public volatile int flashZoneMask;
    public volatile long flashZoneUntilMs;
    /** 两个标注掩码逐位的「写入时已登记的发动条数」（{@link EffectActivationLedger#eventCount()} 快照，
     *  位序与各自掩码一致）：撤回把发动账本回退到 kept 条后，条数大于 kept 的标注位即由本次被抹掉的
     *  发动适用，随之取消格子变色/无效徽记与白 X，直到该卡下次适用效果重新标注；0 = 无对应发动 */
    final int[] hintZoneStamp = new int[32];
    final int[] disabledStamp = new int[32];
    /** 标注位布局为双方共 32 格（seat0 低 16 位 / seat1 高 16 位），条数戳与戳位同长 */
    private static final int ZONE_BIT_COUNT = 32;
    /** 正在结算的链的登记序（MSG_CHAIN_SOLVING(ct) 写 chains.get(ct-1).activationOrdinal，
     *  CHAIN_END/reload 复位 0）：applyHintZone/applyDisabledField 优先取本作当前戳，链外
     *  （持续/规则类适用，无结算链）退实时 eventCount()；仅引擎派发线程读写 */
    public int resolvingChainOrdinal;
    /** MSG_SELECT_EFFECTYN 询问中的卡（用户规格：诱发效果被询问是否发动时，该卡矩形角上
     *  显示与可发动同款的绿色呼吸点）：由询问窗展示时置入、dismiss/新询问到达时清除。
     *  不写 cmdFlag——COMMAND_ACTIVATE 置位会让点卡路由（GameFieldController）误弹命令菜单，
     *  而询问期间点该卡应直接出卡详发光；渲染侧（CardOverlayRenderer）按本引用强制绘绿点。
     *  GL 线程读、UI 线程写，volatile 保证可见性 */
    public volatile ClientCard effectYnAsking;
    public boolean deckReversed;
    /** 本次灵摆召唤预演已闪动的两侧刻度卡：同批逐张放置询问（ocgcore special_summon
     *  每张怪兽各发一条 MSG_SELECT_PLACE）只在首次闪动，刻度对象未换期间不重复；
     *  整组特殊召唤结束（MSG_SPSUMMONED）后清空，下次灵摆召唤重新闪动（仅主线程读写） */
    public ClientCard pendulumPreludeL;
    public ClientCard pendulumPreludeR;
    /** 灵摆召唤标记：MSG_SELECT_UNSELECT_CARD 含 LOCATION_HAND 候选且两侧灵摆区有卡时置 true，
     *  MSG_SELECT_PLACE 据此判断是否播放灵摆闪动预演；MSG_SPSUMMONED / IDLECMD / BATTLECMD / CHAIN 时清除 */
    public boolean pendulumSelectPending;
    public boolean cantCheckGrave;
    public boolean tagSurrender;
    public boolean tagTeammateSurrender;

    public List<ClientCard> activatableCards = new ArrayList<>();
    public List<ClientCard> summonableCards = new ArrayList<>();
    public List<ClientCard> spsummonableCards = new ArrayList<>();
    public List<ClientCard> msetableCards = new ArrayList<>();
    public List<ClientCard> ssetableCards = new ArrayList<>();
    public List<ClientCard> reposableCards = new ArrayList<>();
    public List<ClientCard> attackableCards = new ArrayList<>();
    public List<ClientCard> contiCards = new ArrayList<>();
    public boolean[] deckAct = new boolean[2];
    public boolean[] graveAct = new boolean[2];
    public boolean[] removeAct = new boolean[2];
    public boolean[] extraAct = new boolean[2];
    public boolean[] pzoneAct = new boolean[2];
    public boolean contiAct;

    /** 攻击宣言绿色弧形流动动画状态（对齐 MSG_ATTACK L3817-3866 + GenArrow/drawing attack_sv）：onAttack 写入攻击者/目标卡与时间戳，drawAttackArc 在约 0.9s 内绘制；arcTarget==null 表示直接攻击。 */
    public volatile ClientCard arcAttacker;
    public volatile ClientCard arcTarget;
    public volatile long arcStartMs;

    /** 战斗阶段点击「攻击宣言」选中的怪兽：cmdFlag 已清空但尚未进入 arcAttacker 前需隐藏其 attack 箭头；该卡通讯中还有剩余攻击次数时会重新显示（见 CardOverlayRenderer.drawFieldCardOverlays）。 */
    public volatile ClientCard selectAttacking;

    public List<ClientCard> selectableCards = new ArrayList<>();
    /**
     * 当前点击选中的卡（移动端语义对应 client_field.h 的 {@code hovered_card}）：点卡时由渲染层
     * 经 {@code SetShowMark} 联动点亮其装备/对象/连锁对象图标，下次点别的卡前先据本引用清除。
     * 存在场地上而非视图上，因视图实例会随横竖屏重建（rebindAfterRotation），
     * 若引用随视图丢失则只会点亮不会清除，表现为旧关系卡与新关系卡同时带图标。
     */
    public ClientCard showMarkedCard;
    public List<ClientCard> selectedCards = new ArrayList<>();
    /** client_field.h L82-83 select_counter_count / select_counter_type：MSG_SELECT_COUNTER 询问中
     *  还需取除的指示物个数与指示物类型。候选卡按消息顺序存 {@link #selectableCards}，其当前/初始
     *  指示物数分别存 {@code ClientCard.opParam} 的低/高 16 位（对齐 duelclient.cpp L2362），
     *  场上点卡逐个递减低位，取满后按 {@code (opParam>>16)-(opParam&0xffff)} 组应答。 */
    public int selectCounterCount;
    public int selectCounterType;
    /** 正在「揭示」展示的手牌卡——由 applyMoveToHandReveal 加入，SelectionOutlineRenderer 对其绘行进蚂蚁线（不受 is_selectable 门控）；展示结束/洗切时清空，亦复用为灵摆召唤两张刻度卡。 */
    public final List<ClientCard> revealHighlightCards = new ArrayList<>();
    public List<ClientCard> selectsumCards = new ArrayList<>();
    public List<ClientCard> selectsumAll = new ArrayList<>();
    public List<ClientCard> displayCards = new ArrayList<>();
    public int[] sortList;
    public int selectMin, selectMax, mustSelectCount;
    public int selectSumval, selectMode;
    public int selectHint;
    /** 对齐 duelclient.cpp L40 event_string：由 HINT_EVENT 及召唤/抽卡/伤害/攻击/连锁等事件消息写入，在 MSG_SELECT_CHAIN / MSG_SELECT_EFFECTYN 询问前作为「触发时点」前缀拼接（L2176/2178） */
    public String eventString = "";
    public boolean selectCancelable;
    public boolean selectReady;
    public int selectCurvalL, selectCurvalH;

    /** DuelInfo 等价物（game.h dInfo 中 HUD 相关字段） */
    public static class DuelInfo {
        public int startLp = 8000;
        public int duelRule;                       // 通讯下发的 master rule（1-5），场地贴图按 >=4 分流
        public int[] lp = {8000, 8000};          // 显示值（LP 动画的中间值）
        public int timeLimit;// 秒，0=无限时
        public int[] timeLeft = new int[2];
        public int timePlayer = -1;
        public int[] timeColor = {YGOUtil.c(R.color.white), YGOUtil.c(R.color.white)};
        public int[] cardCount = new int[2];
        public int[] cardCountColor = {YGOUtil.c(R.color.white), YGOUtil.c(R.color.white)};
        public int[] totalAttack = new int[2];
        public int[] totalAttackColor = {YGOUtil.c(R.color.white), YGOUtil.c(R.color.white)};
    }

    public final DuelInfo dInfo = new DuelInfo();

    /** dInfo.duelRule 的静态镜像：几何门面入口（getZoneRect/getPileRect）为 static，需按 master rule 选 materials.cpp 的 rule0(field2)/rule1(field3) 格子布局；经 {@link #setDuelRule(int)} 统一写入（GameMessageParser/ReloadFieldBuilder/ReplayPlayer），默认 4（当前环境恒 New Master Rule） */
    public static volatile int sDuelRule = 4;

    /** 设置本局 master rule：同时写实例 dInfo 与静态镜像，几何分支单一入口 */
    public void setDuelRule(int rule) {
        dInfo.duelRule = rule;
        sDuelRule = rule;
    }

    /**
     * 本局场地布局档（对齐 materials.cpp 的 rule 维：duel_rule>=4 为 rule1/field3，否则 rule0/field2，
     * 即大师规则、大师规则2、大师规则3 与桌面同口径共用 field2 一套格位与底图）：
     * 随档重算的预计算表（如 FieldCamera 的取景矩形）以此为键，避开把 static final 快照固定在
     * 类加载当时的默认档上。
     */
    public static boolean isFieldRule1() {
        return sDuelRule >= 4;
    }

    /**
     * 竖屏我方手卡绘制尺寸倍率的静态镜像（由 FieldCamera 每次重建相机时写入，横屏/未解算时 1）：
     * 卡面尺寸在渲染层（FieldCardRenderer.handScale）、手卡落点在几何层，两层必须用同一个倍率——
     * 间距与最小露出量按同倍放大，才能使「相邻两卡之间露出的间隔」与横屏等像素；整排带宽封顶
     * 也按放大后的卡宽计算，手卡多到触及时仍收在两侧列格之间的净空带内（见
     * {@link GameFieldGeometry} 的 LOCATION_HAND 分支）。
     */
    public static volatile float sSelfHandScale = 1f;

    /**
     * 手卡 billboard 视觉参数静态镜像（由 FieldCamera.updateCamera 每次解算相机后写入）：
     * 手卡离手/入场动画需要从「屏幕上真实绘制的手卡姿态」起步，而 GameFieldMotion 位于
     * game 包、无法直接读取渲染层相机矩阵。故把以下等价量发布到场地模型侧：
     * <ul>
     *   <li>{@link #sSelfHandShift}：我方手卡行沿 Y 的视觉后移量（billboard 分支在 curY 上减去的量）；</li>
     *   <li>{@link #sHandBillboardRotX}/{@code Y}/{@code Z}：手卡 billboard 矩阵（mCamRot·Rz(π)）
     *       在场地欧拉角约定 R=Ry(-rotY)·Rx(rotX)·Rz(-rotZ) 下的等价角，可直接作为 3D 动画端点线性插值；</li>
     *   <li>{@link #sHandUpY}/{@code Z}：相机 up 轴在世界 Y/Z 分量（手卡选中抬升沿相机 up 轴）。</li>
     * </ul>
     */
    public static volatile float sSelfHandShift = 0f;
    public static volatile float sHandBillboardRotX = -0.6632251f;
    public static volatile float sHandBillboardRotY = 0f;
    public static volatile float sHandBillboardRotZ = 0f;
    public static volatile float sHandUpY = 0f;
    public static volatile float sHandUpZ = 1f;
    /** 手卡选中抬高高度（与 FieldCardRenderer.handLift 同一真值，供离手起点还原屏幕上真实位置） */
    public static final float HAND_VISUAL_LIFT = 0.3f;

    /** 同包协作类：坐标几何 / 卡片增删改 / 动画与 HUD。构造注入门面引用，经包级私有直连共享状态。 */
    final GameFieldGeometry geometry;
    final GameFieldCards cards;
    final GameFieldMotion motion;

    // === Game::lpframe/lpplayer/lpd/lpccolor/lpcstring LP 动画状态机（推进逻辑在 GameFieldMotion）===
    public int lpframe;
    public int lpplayer;
    public int lpd;
    public int lpccolor;
    public String lpcstring = "";
    int lpFinal;
    int lpDelay;        // 等价 WaitFrameSignal(30)：浮字先全亮展示 30 帧
    boolean lpPending;
    long lastTimeTickMs;

    // === 区域规格 / 场地底板 / 格子与堆叠尺寸真值（materials.cpp）；落点计算在 GameFieldGeometry ===
    /** 区域规格：怪兽/魔陷区宽 290px、高 254px，格子间 2px 间隔 → 横向间距 292px；X 坐标以场地中心 3.95 为轴按 (292px世界长)/1.1 放大，决斗场更宽且与 field3.png 拉伸适配 */
    static final float X_SCALE = (292f * 0.8f / 177f) / 1.1f;

    /** C++ materials.cpp vField：底板贴图 uv(0,0)-(1,1) 覆盖的世界矩形；底板、格子、卡片落点共用 fx()/恒等 Y 这同一仿射映射，故贴图网格与格子必然完美重叠 */
    public static final float FIELD_TEX_X_MIN = -1f;
    public static final float FIELD_TEX_X_MAX = 9f;
    public static final float FIELD_TEX_Y_MIN = -4f;
    public static final float FIELD_TEX_Y_MAX = 4f;
    /** C++ materials.cpp vFieldSpell：场地魔法背景图矩形（z=-0.01，绘于底板之下） */
    public static final float FIELD_SPELL_X_MIN = 1.2f;
    public static final float FIELD_SPELL_X_MAX = 6.7f;
    public static final float FIELD_SPELL_Y_MIN = -3.2f;
    public static final float FIELD_SPELL_Y_MAX = 3.2f;

    /** 格子尺寸：materials.cpp 怪兽/魔陷格 1.1×1.2、堆叠区 0.8×1.2（X 经 fx 缩放） */
    public static final float ZONE_W = 1.1f * X_SCALE;
    public static final float ZONE_H = 1.2f;
    public static final float PILE_W = 0.8f * X_SCALE;
    public static final float PILE_H = 1.2f;

    // 每帧动画步长（GL 线程每帧写 dt*60*speedMultiplier）：updateOneCardAnimation 直接以它扣减 aniFrame
    public float animationSpeed = 1f;
    /** 纯动画倍率（1=标准原速、2=2 倍加速）：供非 GL 帧驱动的状态机（如主线程 LP 动画）按倍率换算 */
    public volatile float speedMultiplier = 1f;
    /**
     * 卡片动画状态锁：GL 线程逐帧推进动画（updateCardAnimation）与主线程启动/重定向动画
     * （moveCardAnimated/moveCardFromHand/moveCardEnterHand/洗牌/揭示/落定等）互斥。
     * 动画由十数个字段（animFrom/animTo/curX/curY/curZ 与各标志）协同构成，主线程写入期间若与渲染线程
     * 并发读取，会短暂读到半新半旧的端点（卡片一帧抖动）；与 C++ 在 MoveCard 外层持
     * gMutex 保护一致。锁内只做纯字段/几何计算，不调用任何阻塞或跨线程等待操作。
     */
    public final Object animLock = new Object();

    public GameField() {
        players[0] = new PlayerField();
        players[1] = new PlayerField();
        geometry = new GameFieldGeometry(this);
        cards = new GameFieldCards(this);
        motion = new GameFieldMotion(this);
    }

    public void clear() {
        // 抹除前先留存双方卡组/额外当时的真实张数并登记待自愈：对局内的清场（切卡组编辑、
        // 局间切换、断开前后）会把 MSG_START 建好的堆叠一并抹掉，而消息流不会重发开局帧，
        // 无留存就再也建不回来（观战席位唯一来源就是那一条 MSG_START，表现为堆叠不显示或消失）
        capturePiles();
        for (int i = 0; i < 2; i++) {
            players[i].clear();
            deckAct[i] = false;
            graveAct[i] = false;
            removeAct[i] = false;
            extraAct[i] = false;
            pzoneAct[i] = false;
        }
        overlayCards.clear();
        fadingCards.clear();
        pendingOverlays.clear();
        chains.clear();
        currentChain = new ChainInfo();
        activatableCards.clear();
        summonableCards.clear();
        spsummonableCards.clear();
        msetableCards.clear();
        ssetableCards.clear();
        reposableCards.clear();
        attackableCards.clear();
        contiCards.clear();
        revealHighlightCards.clear();
        // 断线/结束/新开一局时选择态列表必须随场一并清空，旧实现漏清致残留 is_selectable 蚂蚁线（SelectionOutlineRenderer 仍绘线）
        selectableCards.clear();
        // 联动图标引用随场复位（对齐 client_field.cpp Clear 的 hovered_card = 0）：
        // 旧卡对象已不属本局场面，留着引用会使新一局首次点卡去清一个无关旧对象
        showMarkedCard = null;
        selectedCards.clear();
        selectsumCards.clear();
        selectsumAll.clear();
        displayCards.clear();
        contiAct = false;
        disabledField = 0;
        pendingDisfieldMask = 0;
        pendingHintZones = 0;
        pendingHintStamp = 0;
        hintZoneMask = 0;
        flashZoneMask = 0;
        flashZoneUntilMs = 0;
        resolvingChainOrdinal = 0;
        Arrays.fill(hintZoneStamp, 0);
        Arrays.fill(disabledStamp, 0);
        effectYnAsking = null;
        deckReversed = false;
        pendulumPreludeL = null;
        pendulumPreludeR = null;
        pendulumSelectPending = false;
        cantCheckGrave = false;
        // 玩家级持续提示随场清零（对齐 client_field.cpp Clear 的 player_desc_hints[].clear()），
        // 否则上一局的「谁身上挂着哪些提示」会带到下一局的气泡里
        playerDescHints[0].clear();
        playerDescHints[1].clear();
        tagSurrender = false;
        tagTeammateSurrender = false;
        currentPlayer = 0;
        currentPhase = 0;
        turnCount = 0;
        extraPCount[0] = 0;
        extraPCount[1] = 0;
        eventString = "";
        // LP 增减动画状态机必须随场一并复位，旧实现漏清致残留到下一局、局间重显决斗场时重播上一局最后一次伤害的浮字/扣血动画（复位后 lpcstring 为空，浮字自动隐藏）
        lpPending = false;
        lpDelay = 0;
        lpframe = 0;
        lpplayer = 0;
        lpd = 0;
        lpFinal = 0;
        lpccolor = 0;
        lpcstring = "";
    }

    /** 标注当前戳（用户反馈连锁交错误清修正，评审 Major①）：优先取正在结算链的登记序
     *  （造成该标注的那次发动），链外适用退实时登记条数 */
    private int currentStamp() {
        return resolvingChainOrdinal > 0 ? resolvingChainOrdinal : EffectActivationLedger.eventCount();
    }

    /** 接收 HINT_ZONE 掩码（本地视角）展开为魔陷格标注集存 hintZoneMask：仅 SZONE 位标注同纵列两格（同侧 seq 与对侧镜像 4-seq），MZ 位为封区类宣告不做持久标注。来位落在「已被封区（白 X）、已选定待封（pendingDisfieldMask）或本条掩码自带同列 MZ 位」的视觉纵列时同样跳过：区域不能使用的效果（封锁龙/黄金国亡灵 等）只封格、不含「无效魔法陷阱区」，但这类脚本常沿用无限泡影的写法把同一列的 SZONE 位一并宣告，不拦住就会出现用户反馈的误报（白 X 同列魔陷格玫红呼吸 + 格上无效徽记）；仅主列 seq 0-4。不含 HINT_OPPO_SELECT_PLACE(12)：位置回报只走 {@link #flashZones} 瞬时高亮（单 SZ 位与泡影标注同形，不可并入本标注集） */
    public void applyHintZone(int zones) {
        if (zones == 0) return;
        //连锁效果处理期间的区域宣告先缓冲，整段连锁结束（MSG_CHAIN_END，此时本链的
        // refresh_location_info 已跑完、白 X 已落地）再按当时的场地态落标：封区类脚本在选完
        // 格子后立刻 Duel.Hint(HINT_ZONE) 宣告同列 SZONE 位，白 X 的 MSG_FIELD_DISABLED 要晚得多，
        // 当场就标会出现用户反馈的误报；而对手选格的场合本端根本没有选格会话可拦，只能缓到
        // 链尾再判。戳位随掩码一同缓下，避免补落时 resolvingChainOrdinal 已被链尾处理置回 0。
        if (resolvingChainOrdinal > 0) {
            pendingHintZones |= zones;
            if (pendingHintStamp == 0) pendingHintStamp = currentStamp();
            return;
        }
        applyHintZoneNow(zones, currentStamp());
    }

    /** 整段连锁结束：把期间缓冲的区域宣告按当前（已含白 X）场地态补落一次，同列被封的仍被剔除 */
    public void flushPendingHintZones() {
        int zones = pendingHintZones;
        int stamp = pendingHintStamp;
        pendingHintZones = 0;
        pendingHintStamp = 0;
        if (zones != 0) applyHintZoneNow(zones, stamp);
    }

    /** HINT_ZONE 落标的本体（同列已封区则跳过）：链外即时应用与链尾缓冲补落共用 */
    private void applyHintZoneNow(int zones, int stamp) {
        for (int bit = 0; bit < ZONE_BIT_COUNT; bit++) {
            if ((zones & (1 << bit)) == 0) continue;
            if ((bit & 8) == 0) continue;                       // MZ 位：封区宣告，跳过
            if ((disabledField & (1L << bit)) != 0) continue;   // 该格已带白 X：不叠加标注
            //同列已被封区/刚被选为封区对象（另一侧的怪兽格也算）：属封区类宣告而非无效魔陷区
            if (isColumnLocked(zoneColumnKey(bit >= 16 ? 1 : 0, bit & 7), zones)) continue;
            markSpellColumn(bit >= 16 ? 1 : 0, bit & 7, stamp);
        }
    }

    /** 记录本次「禁用区域」选格会话选中的格位（仅 MSG_SELECT_DISFIELD 会话应答时调用）：
     *  随后的 HINT_ZONE 不得把同列魔陷格标成无限泡影样式，白 X 落地即作废本暂存 */
    public void setPendingDisfield(int bits) {
        pendingDisfieldMask = bits;
    }

    /** 记录一条位置回报的瞬时高亮（本地视角）：只影响渲染帧，不写 hintZoneMask/条数戳，
     *  到期自然失效（SelectionOutlineRenderer 按 flashZoneUntilMs 门控），不跨回合残留 */
    public void flashZones(int zones, long durationMs) {
        flashZoneUntilMs = System.currentTimeMillis() + Math.max(0L, durationMs);
        flashZoneMask = zones;
    }

    private void markSpellColumn(int seat, int seq, int stamp) {
        if (seq < 0 || seq > 4) return;
        markZoneBit(seat * 16 + 8 + seq, stamp);
        markZoneBit((1 - seat) * 16 + 8 + (4 - seq), stamp);
    }

    /** 置位变色格/无效徽记标注并记入发动条数：已标注的格保留更早的条数（同格被多次标注时，
     *  回退判据取最早那次发动，后续发动被撤回不得误清仍生效中的标注） */
    private void markZoneBit(int bit, int stamp) {
        if ((hintZoneMask & (1 << bit)) != 0) return;
        hintZoneMask |= 1 << bit;
        hintZoneStamp[bit] = stamp;
    }

    /** 主列 0-4 的视觉纵列键（与 {@link #markSpellColumn} 同镜像口径：一侧第 seq 列即另一侧第
     *  4-seq 列）；额外怪兽区(5/6)与 MR<4 的额外魔陷列(6/7)不参与列级判定，返回 -1 */
    private static int zoneColumnKey(int seat, int seq) {
        if (seat < 0 || seat > 1 || seq < 0 || seq > 4) return -1;
        return seat == 0 ? seq : 4 - seq;
    }

    /** 某视觉纵列在标注/封区位图里占的位下标：两侧 MZ 主列与两侧 SZ 主列共 4 位（位布局同 disabledField） */
    private static int[] columnBitIndices(int key) {
        return new int[]{key, 8 + key, 16 + (4 - key), 16 + 8 + (4 - key)};
    }

    /** 该视觉纵列是否已属封区效果：已落地的白 X、待落地的禁区选择结果命中该列任一格（两侧怪兽/魔陷），
     *  或本条 HINT_ZONE 掩码自带该列的<b>怪兽格</b>位（封锁龙/黄金国亡灵 等封区类脚本宣告的是怪兽纵列）。
     *  {@code extraMask} 只比 MZ 位（{@link #columnMonsterBitIndices}）不比 SZ 位：无限泡影类脚本宣告的
     *  掩码本身就是单个 SZ 位，把同列 SZ 位纳入比对等于自撞上本次来位，泡影的变色格与无效徽记会被整条
     *  吞掉（用户反馈的失效）；封区类自带的同列 SZ 位仍由白 X／待落暂存两路拦住，判定强度不变 */
    private boolean isColumnLocked(int key, int extraMask) {
        if (key < 0) return false;
        for (int bit : columnBitIndices(key)) {
            if ((disabledField & (1L << bit)) != 0) return true;
            if ((pendingDisfieldMask & (1 << bit)) != 0) return true;
        }
        for (int bit : columnMonsterBitIndices(key)) {
            if ((extraMask & (1 << bit)) != 0) return true;
        }
        return false;
    }

    /** 某视觉纵列两侧的怪兽格位下标（{@link #columnBitIndices} 的前后两个 MZ 位） */
    private static int[] columnMonsterBitIndices(int key) {
        return new int[]{key, 16 + (4 - key)};
    }

    /** 新落位的封区格清除同视觉纵列已有的 HINT_ZONE 标注（变色格与无效徽记，值同戳一并清）：
     *  封区效果常沿用无限泡影写法先/后宣告同列 SZONE 位，两条消息到达次序不一，故除
     *  {@link #applyHintZone} 的事前拦住外，这里再做事后回收（用户反馈的误报根因） */
    private void clearColumnMarksAt(int bit) {
        int seat = bit >= 16 ? 1 : 0;
        int seq = (bit & 8) == 0 ? (bit & 7) : ((bit & 15) - 8);
        int key = zoneColumnKey(seat, seq);
        if (key < 0) return;
        for (int b : columnBitIndices(key)) {
            if ((hintZoneMask & (1 << b)) == 0) continue;
            hintZoneMask &= ~(1 << b);
            hintZoneStamp[b] = 0;
        }
    }

    /** MSG_FIELD_DISABLED 下发的完整禁用掩码（本地视角）整值落位：新增格记当前发动条数，
     *  仍禁的格沿用更早一次发动的条数（同一掩码被后续效果重发时不得把条数戳推到后来那次发动上），
     *  解禁的格同时清位与戳；新增封区位同时回收同列的 HINT_ZONE 变色/无效徽记标注
     * （封区不含无效魔陷区，用户反馈的误报） */
    public void applyDisabledField(int mask) {
        long prev = disabledField;
        final int stamp = currentStamp();
        disabledField = mask & 0xFFFFFFFFL;
        //白 X 已落地：禁区选择暂存位失去意义，作废以免继续压制后续无关 HINT_ZONE 的标注
        pendingDisfieldMask = 0;
        for (int bit = 0; bit < ZONE_BIT_COUNT; bit++) {
            if ((mask & (1 << bit)) != 0) {
                if ((prev & (1L << bit)) == 0) disabledStamp[bit] = stamp;
                clearColumnMarksAt(bit);
            } else {
                disabledStamp[bit] = 0;
            }
        }
    }

    /** 回合结束（MSG_NEW_TURN）清除 HINT_ZONE 纵列标注：颜色与无效徽记连同条数戳一并归零；
     *  待落地的禁区选择暂存位同样作废（跨回合未落地即视为该次选择已失效） */
    public void clearHintZoneMarks() {
        hintZoneMask = 0;
        pendingDisfieldMask = 0;
        pendingHintZones = 0;
        pendingHintStamp = 0;
        Arrays.fill(hintZoneStamp, 0);
    }

    /** 当回合持续态场地标注的撤回前快照（变色格/无效徽记掩码与白 X 掩码及各自的发动条数戳） */
    public static final class ZoneMarks {
        public final int hintZoneMask;
        public final long disabledField;
        final int[] hintZoneStamps;
        final int[] disabledStamps;

        private ZoneMarks(int hintZoneMask, long disabledField, int[] hintZoneStamps, int[] disabledStamps) {
            this.hintZoneMask = hintZoneMask;
            this.disabledField = disabledField;
            this.hintZoneStamps = hintZoneStamps;
            this.disabledStamps = disabledStamps;
        }
    }

    /** 取标注快照：撤回重同步的 field.clear() 会把它们抹掉，同回合回退时用 {@link #restoreZoneMarks} 恢复 */
    public ZoneMarks captureZoneMarks() {
        return new ZoneMarks(hintZoneMask, disabledField,
                Arrays.copyOf(hintZoneStamp, ZONE_BIT_COUNT),
                Arrays.copyOf(disabledStamp, ZONE_BIT_COUNT));
    }

    /** 恢复快照并按保留条数回退：本次撤回把「适用该标注的那次效果发动」抹掉时（戳 > keptEvents），
     *  该位的变色/无效徽记与白 X 一并取消（用户规格：效果回退为未使用，格子恢复常规颜色）。
     *  keptEvents < 0（旧服务端不报条数）时整份恢复、不做回退。 */
    public void restoreZoneMarks(ZoneMarks marks, int keptEvents) {
        hintZoneMask = marks.hintZoneMask;
        disabledField = marks.disabledField;
        System.arraycopy(marks.hintZoneStamps, 0, hintZoneStamp, 0, ZONE_BIT_COUNT);
        System.arraycopy(marks.disabledStamps, 0, disabledStamp, 0, ZONE_BIT_COUNT);
        trimZoneMarksByKeptEvents(keptEvents);
    }

    /** 跨回合撤回只回填决斗级封区标注（评审 Minor）：disabledField 是决斗级持续态，而撤回
     *  重同步的 reload/各区 refresh 不重发 MSG_FIELD_DISABLED（query_field_info 亦不携禁用态），
     *  若不回填则仍在生效的封区白 X 直到该效果下次适用才会重现——无条件恢复后同样按戳剪除；
     *  hintZoneMask 是回合级（本就随 MSG_NEW_TURN 边界清除），跨回合不复活 */
    public void restoreDisabledMarks(ZoneMarks marks, int keptEvents) {
        disabledField = marks.disabledField;
        System.arraycopy(marks.disabledStamps, 0, disabledStamp, 0, ZONE_BIT_COUNT);
        if (keptEvents >= 0) trimZoneMarksByKeptEvents(keptEvents);
    }

    /** 按保留发动条数逐位剪除戳超新的标注：保留前缀内的标注（戳≤kept）连同更早戳原样留下，
     *  被抹掉那次发动所标的位清值同清戳（下次适用重新落戳） */
    private void trimZoneMarksByKeptEvents(int keptEvents) {
        if (keptEvents < 0) return;
        for (int bit = 0; bit < ZONE_BIT_COUNT; bit++) {
            if (((hintZoneMask >>> bit) & 1) != 0 && hintZoneStamp[bit] > keptEvents) {
                hintZoneMask &= ~(1 << bit);
                hintZoneStamp[bit] = 0;
            }
            if (((disabledField >>> bit) & 1L) != 0 && disabledStamp[bit] > keptEvents) {
                disabledField &= ~(1L << bit);
                disabledStamp[bit] = 0;
            }
        }
    }

    /** 视角互换（swapField）：条数戳与高低 16 位掩码同步换位，保证剪除时戳与位仍同序 */
    public void swapZoneMarkStamps() {
        for (int i = 0; i < 16; i++) {
            int t = hintZoneStamp[i];
            hintZoneStamp[i] = hintZoneStamp[i + 16];
            hintZoneStamp[i + 16] = t;
            t = disabledStamp[i];
            disabledStamp[i] = disabledStamp[i + 16];
            disabledStamp[i + 16] = t;
        }
    }

    /** 该本地座位的场上格子是否被 HINT_ZONE 纵列标注（location 为已去叠加位的 0x04/0x08） */
    public boolean isZoneColumnMarked(int seat, int location, int sequence) {
        if (seat < 0 || seat > 1) return false;
        boolean mz = location == CardLocation.MonsterZone.value();
        if (!mz && location != CardLocation.SpellZone.value()) return false;
        return (hintZoneMask & (1 << (seat * 16 + (mz ? sequence : 8 + sequence)))) != 0;
    }

    /** 决斗结束（MSG_WIN/STOC_DUEL_END）与断开连接时清除全部选择态蚂蚁线显示：不清场仅复位选择标记并清空轮廓渲染器读取的各列表，视图侧格子高亮 mask 由 GameFieldController.clearSelectionVisuals 归零 */
    public void clearSelectionVisuals() {
        resetSelectFlags(selectableCards);
        resetSelectFlags(activatableCards);
        resetSelectFlags(selectedCards);
        resetSelectFlags(selectsumCards);
        resetSelectFlags(selectsumAll);
        revealHighlightCards.clear();
        selectableCards.clear();
        activatableCards.clear();
        selectedCards.clear();
        selectsumCards.clear();
        selectsumAll.clear();
        displayCards.clear();
    }

    private static void resetSelectFlags(List<ClientCard> list) {
        if (list == null) return;
        for (ClientCard c : list) {
            if (c == null) continue;
            c.is_selectable = false;
            c.is_selected = false;
        }
    }

    /**
     * 开局堆叠建立（对齐 ClientField::Initial）：服务端声明多少张就建多少张背面占位卡。
     * <p>旧实现以 {@code i < 列表.size()} 为上限追加，而定长列表的 size() 是容量不是张数，
     * 容量一旦被 TAG 换人裁短就静默截断；本方法改为先腾空该三个堆区再按张数重建（与 C++
     * 只在 Clear 之后调用 Initial 的口径等价，且重复调用不会叠卡），容量不足时自动补长。
     */
    public void initial(int player, int deckc, int extrac, int sidec) {
        buildPile(players[player].deck, player, CardLocation.Deck.value(), deckc, MAX_DECK);
        buildPile(players[player].extra, player, CardLocation.Extra.value(), extrac, MAX_EXTRA);
        buildPile(players[player].removed, player, CardLocation.Removed.value(), sidec, MAX_REMOVED);
        noteStartPiles(player, deckc, extrac);
    }

    /**
     * 按张数重建单个堆区（定长 null 填充列表内覆盖，容量不够则增长）。
     * 张数按堆区上限封顶：帧内值只到 uint16，脏报文或异构服务端可能给出离谱张数，
     * 不封顶就会一次性建出数万张占位卡（旧写法被定长容量意外挡住）。
     */
    private void buildPile(List<ClientCard> list, int player, int location, int count, int cap) {
        for (int i = 0; i < list.size(); i++) list.set(i, null);
        int total = Math.min(count, cap);
        for (int i = 0; i < total; i++) {
            while (list.size() <= i) list.add(null);
            ClientCard pcard = new ClientCard();
            pcard.owner = player;
            pcard.controler = player;
            pcard.location = location;
            pcard.sequence = i;
            pcard.position = CardPosition.FaceDownDefence.value();
            list.set(i, pcard);
            setCardPos(pcard);
        }
    }

    /** 抹除前留存双方卡组/额外当时的真实张数，并只在确有待回填的堆叠时登记待自愈 */
    private void capturePiles() {
        int deckLoc = CardLocation.Deck.value();
        int extraLoc = CardLocation.Extra.value();
        keepDeck[0] = getCardCount(0, deckLoc);
        keepExtra[0] = getCardCount(0, extraLoc);
        keepDeck[1] = getCardCount(1, deckLoc);
        keepExtra[1] = getCardCount(1, extraLoc);
        pilesWiped = keepDeck[0] + keepExtra[0] + keepDeck[1] + keepExtra[1] > 0;
    }

    /** 开局帧按张数建好堆叠（MSG_START / STOC_DECK_COUNT）：刷新留存并撤销待自愈登记 */
    private void noteStartPiles(int player, int deckc, int extrac) {
        keepDeck[player] = deckc;
        keepExtra[player] = extrac;
        pilesWiped = false;
    }

    /** 堆叠已由消息流自行重建（MSG_RELOAD_FIELD 全量重载、TAG 换人）：按场上真实张数刷新留存 */
    public void syncStartPiles() {
        int deckLoc = CardLocation.Deck.value();
        int extraLoc = CardLocation.Extra.value();
        for (int p = 0; p < 2; p++) {
            keepDeck[p] = getCardCount(p, deckLoc);
            keepExtra[p] = getCardCount(p, extraLoc);
        }
        pilesWiped = false;
    }

    /** 视角互换：留存按本地视角索引存放，随 players 两席一并换位 */
    public void swapStartPiles() {
        int t = keepDeck[0];
        keepDeck[0] = keepDeck[1];
        keepDeck[1] = t;
        t = keepExtra[0];
        keepExtra[0] = keepExtra[1];
        keepExtra[1] = t;
    }

    /**
     * 清场后堆叠自愈：把被抹掉的卡组/额外堆叠按留存张数重建，回填一次即撤销登记。
     * 只重建卡组与额外两区——除外区可能正放着本局真实的除外卡，开局副卡组占位不参与自愈。
     *
     * @return true 表示确实重建了堆叠（调用方需重刷场景）
     */
    public boolean repairWipedPiles() {
        if (!pilesWiped) return false;
        pilesWiped = false;
        int deckLoc = CardLocation.Deck.value();
        int extraLoc = CardLocation.Extra.value();
        for (int p = 0; p < 2; p++) {
            buildPile(players[p].deck, p, deckLoc, keepDeck[p], MAX_DECK);
            buildPile(players[p].extra, p, extraLoc, keepExtra[p], MAX_EXTRA);
        }
        return keepDeck[0] + keepExtra[0] + keepDeck[1] + keepExtra[1] > 0;
    }

    /**
     * 序号与列表下标对齐（getCard 三参/四参寻卡依赖），可选同时把堆叠高度归回 0.01 一层。
     */
    public void resetSequence(List<ClientCard> list, boolean resetHeight) {
        int seq = 0;
        for (ClientCard pcard : list) {
            if (pcard != null) {
                pcard.sequence = seq++;
                if (resetHeight) {
                    pcard.curZ = 0.01f + 0.01f * pcard.sequence;
                }
            }
        }
    }

    public ClientCard getCard(int controler, int location, int sequence) {
        if (controler < 0 || controler > 1) return null;
        boolean isXyz = (location & CardLocation.Overlay.value()) != 0;
        location &= 0x7f;
        List<ClientCard> list = players[controler].getLocationList(location);
        if (list == null || sequence < 0 || sequence >= list.size()) return null;
        ClientCard card = list.get(sequence);
        if (isXyz && card != null) {
            return null;
        }
        return card;
    }

    public ClientCard getCard(int controler, int location, int sequence, int subSeq) {
        if (controler < 0 || controler > 1) return null;
        boolean isXyz = (location & CardLocation.Overlay.value()) != 0;
        location &= 0x7f;
        List<ClientCard> list = players[controler].getLocationList(location);
        if (list == null || sequence < 0 || sequence >= list.size()) return null;
        ClientCard card = list.get(sequence);
        if (isXyz && card != null) {
            if (subSeq >= 0 && subSeq < card.overlayed.size()) {
                return card.overlayed.get(subSeq);
            }
            return null;
        }
        return card;
    }

    public int getCardCount(int controler, int location) {
        if (controler < 0 || controler > 1) return 0;
        List<ClientCard> list = players[controler].getLocationList(location);
        if (list == null) return 0;
        int count = 0;
        for (ClientCard card : list) {
            if (card != null) count++;
        }
        return count;
    }

    // === 转发桩：行为实现逐行等价移植至同包协作类，对外契约（签名/可见性）不变；增删改·超量·命令选择清理→GameFieldCards(cards)，坐标几何/格子·堆叠矩形→GameFieldGeometry(geometry)，LP 动画·HUD·卡片动画·布局→GameFieldMotion(motion) ===========

    // === LP 变化动画 / HUD 时间·计数显示（GameFieldMotion）===

    public void startLpChange(int player, int finalLp, int color, String text, boolean showText) {
        motion.startLpChange(player, finalLp, color, text, showText);
    }

    public void updateLpAnimation() {
        motion.updateLpAnimation();
    }

    public boolean isLpAnimating() {
        return motion.isLpAnimating();
    }

    public void refreshTimeDisplay() {
        motion.refreshTimeDisplay();
    }

    public void resetTimeTick() {
        motion.resetTimeTick();
    }

    public void tickTime(long nowMs) {
        motion.tickTime(nowMs);
    }

    public void refreshCardCountDisplay() {
        motion.refreshCardCountDisplay();
    }

    // === 卡片增删改 / 超量素材 / 提示（GameFieldCards）===

    /** MSG_CARD_HINT 落地（实现见 {@link GameFieldCards#applyCardHint}）：返回命中的在场卡供调用方跑动画 */
    public ClientCard applyCardHint(int localControler, int location, int sequence, int hintType, int value) {
        return cards.applyCardHint(localControler, location, sequence, hintType, value);
    }

    /**
     * 采集该侧场上卡当前「引擎权威上报为正在适用」的持续效果（用户新规格：黑点子效果按引擎信号取句）：
     * 遍历本地该侧怪兽区/魔陷区在场卡（含灵摆区，与魔陷同区）的 {@code descHints}——这些提示由服务器
     * 在带 {@code EFFECT_FLAG_CLIENT_HINT} 的持续效果注册/注销时经 {@code MSG_CARD_HINT} 的
     * CHINT_DESC_ADD / CHINT_DESC_REMOVE 逐条加减（见 duelclient.cpp L4094-4109 与本类 applyCardHint），
     * 提示值即 {@code peffect->description}＝该效果段落锚点的 {@code code*16+offset}，其存在本身就代表
     * “该段落对应的效果此刻在场并适用”，无需回合/无效门控（离场或到期时服务器必发 REMOVE 摘除）。
     * <p>只收卡码型提示（{@code value > MAX_STRING_ID}，即 &gt;0x7ff，系统字符串提示无段落序含义、丢弃）；
     * 每项以 {@code {在场卡卡码, offset=value&0xf}} 返回，{@code side} 为本地索引（解算器据此归一 alias）。
     * 与 {@link CardInfoBinder} 的已发动标记共用同一 descHints 通道，口径不分叉。
     * <p>主线程解算时调用，而引擎派发线程会并发改写 descHints（TreeMap 非并发容器）：先把 keySet 快照
     * 成数组再遍历，避免与 CHINT_DESC_ADD/REMOVE 的写入竞态致 ConcurrentModificationException。
     */
    public List<int[]> collectApplyingHints(int side) {
        List<int[]> out = new ArrayList<>();
        if (side < 0 || side > 1) return out;
        PlayerField pf = players[side];
        if (pf == null) return out;
        collectZoneHints(pf.monsterZone, out);
        collectZoneHints(pf.spellZone, out);
        return out;
    }

    private static void collectZoneHints(List<ClientCard> zone, List<int[]> out) {
        if (zone == null) return;
        for (ClientCard c : zone) {
            if (c == null || c.code <= 0 || c.descHints.isEmpty()) continue;
            for (Integer key : new ArrayList<>(c.descHints.keySet())) {
                long uid = key & 0xFFFFFFFFL;
                //仅卡码型字符串 id（>MAX_STRING_ID）携段落序含义，系统字符串/0 一律丢弃
                if (uid <= ocgcore.DataManager.MAX_STRING_ID) continue;
                out.add(new int[]{c.code, (int) (uid & 0xf)});
            }
        }
    }

    /**
     * 采集该侧场上此刻<b>效果被无效</b>的卡码（用户规律 6/7：『…召唤成功的回合，○○』『这个方法
     * 特殊召唤（成功）过的回合，○○』『…召唤时适用』这族誓约是召唤成功后<b>在场上适用</b>的效果，
     * 卡被无效即不适用，不该再列进「持续适用中效果」）。
     * <p>判据与卡面无效角标完全同源（{@code CardOverlayRenderer.overlayCardStatus}：在场 + 表侧 +
     * {@code STATUS_DISABLED|STATUS_FORBIDDEN}，即无限泡影类与技能抽取类），覆盖怪兽区与魔陷区
     *（含灵摆区/场地区，同区）；异画卡连同其 alias 一并入集，使按物理卡码登记的召唤账本条目能对上。
     * <p>主线程解算时调用（与 {@link #collectApplyingHints} 同一时机），无效态由引擎派发线程经
     * {@code MSG_UPDATE_CARD/MSG_UPDATE_DATA} 写入，本方法只读一次当前快照。
     */
    public Set<Integer> collectNegatedCodes(int side) {
        Set<Integer> out = new HashSet<>();
        if (side < 0 || side > 1) return out;
        PlayerField pf = players[side];
        if (pf == null) return out;
        collectZoneNegated(pf.monsterZone, out);
        collectZoneNegated(pf.spellZone, out);
        return out;
    }

    private static void collectZoneNegated(List<ClientCard> zone, Set<Integer> out) {
        if (zone == null) return;
        for (ClientCard c : zone) {
            if (c == null || c.code <= 0) continue;
            if ((c.status & (STATUS_DISABLED | STATUS_FORBIDDEN)) == 0) continue;
            if (!c.isFaceUp()) continue;
            out.add(c.code);
            if (c.alias > 0 && c.alias != c.code) out.add(c.alias);
        }
    }

    /**
     * 玩家级描述提示（对齐 duelclient.cpp MSG_PLAYER_HINT L4135-4166）：CARD_QUESTION（谜题）提示挂在
     * 本地玩家（localPlayer==0）时只切 cantCheckGrave「不可确认墓地」禁止态、不记进提示表（与 C++ 同一
     * if/else 分支），由本端点击墓地处（GameFieldControllerBase.showCardCommandMenu）拦截弹 cmdmenudialog；
     * 其余提示按 desc id 计数记进 {@link #playerDescHints}，由血条信息气泡列出让玩家看到身上挂着的
     * 持续效果（用户新规格）。对方座位（localPlayer==1）挂同类提示由其各自客户端自行禁止，
     * 本端墓地不受影响，但两侧的玩家级提示都要记（气泡两侧都得能查到）。
     */
    public void applyPlayerHint(int localPlayer, int hintType, int value) {
        if (value == CARD_QUESTION && localPlayer == 0) {
            cantCheckGrave = (hintType == PHINT_DESC_ADD);
            return;
        }
        if (localPlayer < 0 || localPlayer >= playerDescHints.length) return;
        TreeMap<Integer, Integer> hints = playerDescHints[localPlayer];
        if (hintType == PHINT_DESC_ADD) {
            Integer cur = hints.get(value);
            hints.put(value, cur == null ? 1 : cur + 1);
        } else if (hintType == PHINT_DESC_REMOVE) {
            // 只减已存在的键：C++ 的 map::operator[] 会凭空造出一个 -1 条目并永远挂在提示里
            // （remove 比 add 多时即此），本端遇不到就不记，同计数归零一样删除
            Integer cur = hints.get(value);
            if (cur == null) return;
            if (cur - 1 <= 0) hints.remove(value);
            else hints.put(value, cur - 1);
        }
    }

    /**
     * 该侧此刻挂着的玩家级提示 desc id（按 id 升序，与 C++ {@code std::map} 迭代序一致）：
     * 取快照返回，调用方（主线程以外的渲染/文本组装）不会与后续 ADD/REMOVE 交叉。
     */
    public List<Integer> playerHintIds(int localSide) {
        if (localSide < 0 || localSide >= playerDescHints.length) return Collections.emptyList();
        TreeMap<Integer, Integer> hints = playerDescHints[localSide];
        if (hints.isEmpty()) return Collections.emptyList();
        return new ArrayList<>(hints.keySet());
    }

    public void addChainTarget(int localControler, int location, int sequence) {
        cards.addChainTarget(localControler, location, sequence);
    }

    public void addCard(int controler, int location, int sequence, ClientCard card) {
        cards.addCard(controler, location, sequence, card);
    }

    public ClientCard removeCard(int controler, int location, int sequence) {
        return cards.removeCard(controler, location, sequence);
    }

    public ClientCard attachOverlayMaterial(ClientCard pcard, int oldCtrl, int oldLoc, int oldSeq,
                                            int newCtrl, int newLocBase, int xyzSeq) {
        return cards.attachOverlayMaterial(pcard, oldCtrl, oldLoc, oldSeq, newCtrl, newLocBase, xyzSeq);
    }

    public ClientCard detachOverlayMaterial(int oldCtrl, int oldLocBase, int xyzSeq, int subSeq,
                                            int newCtrl, int newLoc, int newSeq, int newPos) {
        return cards.detachOverlayMaterial(oldCtrl, oldLocBase, xyzSeq, subSeq, newCtrl, newLoc, newSeq, newPos);
    }

    public void moveOverlayMaterials(ClientCard monster, int frame) {
        cards.moveOverlayMaterials(monster, frame);
    }

    public void updateCard(int controler, int location, int sequence, ByteBuffer data) {
        cards.updateCard(controler, location, sequence, data);
    }

    public void moveCard(ClientCard pcard, int frame) {
        cards.moveCard(pcard, frame);
    }

    public void fadeCard(ClientCard pcard, int alpha, int frame) {
        cards.fadeCard(pcard, alpha, frame);
    }

    // === 坐标几何（GameFieldGeometry）：render 包静态入口 + 落点真值，方法体转发 ===

    public static float fx(float x) {
        return GameFieldGeometry.fx(x);
    }

    public static float fieldBoardMinX() {
        return GameFieldGeometry.fieldBoardMinX();
    }

    public static float fieldBoardMaxX() {
        return GameFieldGeometry.fieldBoardMaxX();
    }

    public static float[] getZoneRect(int controler, int location, int sequence) {
        return GameFieldGeometry.getZoneRect(controler, location, sequence);
    }

    public static float[] getPileRect(int controler, int location) {
        return GameFieldGeometry.getPileRect(controler, location);
    }

    /** 返回 {x, y, z, rotX, rotY, rotZ}，与 ClientField::GetCardLocation 一致 */
    public float[] getCardLocation(ClientCard pcard) {
        return geometry.getCardLocation(pcard);
    }

    /** 连锁图标锚点（移植 ClientField::GetChainLocation）：手卡固定于魔陷区后中央不随卡离场，无对应锚点（OVERLAY 等）返回 null 由调用方回退用卡片当前坐标 */
    public float[] getChainLocation(int controler, int location, int sequence) {
        return geometry.getChainLocation(controler, location, sequence);
    }

    // === 卡片动画更新 / 落点归位 / 手卡布局（GameFieldMotion）===

    public void updateCardAnimation(int frame) {
        motion.updateCardAnimation(frame);
    }

    public boolean isAnimating() {
        return motion.isAnimating();
    }

    public void refreshAllCards() {
        motion.refreshAllCards();
    }

    /** 回放「上一步」逆向倒放：重算前抓取当前各显示卡的渲染位置快照（步骤 N 显示态），供投喂线程记录后于落点交主线程 applyReverseAnimation 逆向补间；委托 motion */
    public List<ReplayPosSnap> collectDisplayPositions() {
        return motion.collectDisplayPositions();
    }

    /** 回放「上一步」逆向倒放：重算落定后把发生位移的卡从步骤 N 显示位逆向补间回 N-1 落定位（仅改渲染层 cur*，不动模型字段），须在主线程调用；委托 motion */
    public void applyReverseAnimation(List<ReplayPosSnap> snapN) {
        motion.applyReverseAnimation(snapN);
    }

    void setCardPos(ClientCard pcard) {
        motion.setCardPos(pcard);
    }

    /** 供跨包调用：把卡片瞬吸到其当前 c/l/s 对应的几何位（不产生动画），常用于兜底定位保证飞行起点正确 */
    public void snapCardPos(ClientCard pcard) {
        motion.setCardPos(pcard);
    }

    /** 飞行起点兜底落位（仅供从未定位过的卡使用）：临时回写旧 c/l/s 求旧区域几何位置再恢复 addCard 已写入的新值，使后续 moveCardAnimated 从旧位置飞向新位置，正常链路不会触达此路径 */
    public void setCardPosForMove(ClientCard pcard, int oldCtrl, int oldLocBase, int oldSeq) {
        if (pcard == null || oldLocBase == 0) return;
        int keepCtrl = pcard.controler;
        int keepLoc = pcard.location;
        int keepSeq = pcard.sequence;
        pcard.controler = oldCtrl;
        pcard.location = oldLocBase;
        pcard.sequence = oldSeq;
        motion.setCardPos(pcard);
        pcard.controler = keepCtrl;
        pcard.location = keepLoc;
        pcard.sequence = keepSeq;
    }

    public void moveCardAnimated(ClientCard pcard, int frame) {
        motion.moveCardAnimated(pcard, frame);
    }

    public void moveCardAnimated(ClientCard pcard, int frame, int delay) {
        motion.moveCardAnimated(pcard, frame, delay);
    }

    /** 带同区滑出抖动（±0.3/帧，对齐 duelclient.cpp MSG_MOVE L3025-3033）的移动动画，jitterX 与动画启动原子设置，消除渲染线程抢先以 jitter=0 收敛的竞态 */
    public void moveCardAnimated(ClientCard pcard, int frame, int delay, float jitterX) {
        motion.moveCardAnimated(pcard, frame, delay, jitterX);
    }

    /** 手卡→其他区域移动：起点取手卡 billboard 在屏幕上的真实位置/朝向/倍率，并平滑过渡到场地 3D 姿态 */
    public void moveCardFromHand(ClientCard pcard, int frame) {
        motion.moveCardFromHand(pcard, frame);
    }

    /** 其他区域→手卡移动（抽卡/检索入手）：以 3D 姿态飞行并平滑过渡到手卡 billboard，落定切换零跳变 */
    public void moveCardEnterHand(ClientCard pcard, int frame) {
        motion.moveCardEnterHand(pcard, frame);
    }

    /** 发动效果抬跳小动画（用户规格：卡片矩形明显抬高后落回原高度，幅度见
     *  GameFieldMotion.BOUNCE_LIFT_Z），供玩家视觉确认怪兽区/额外怪兽区/魔陷区是哪张卡
     *  在发动效果；独立计数器不持动画闸门；委托 motion */
    public void bounceCard(ClientCard pcard) {
        motion.bounceCard(pcard);
    }

    /** 卡组抖动单动画（duelclient.cpp MSG_SHUFFLE_DECK L2637-2650：5 轮 × (3 帧抖开 + 3 帧回位)） */
    public void startDeckShake(ClientCard pcard) {
        motion.startDeckShake(pcard);
    }

    /** 洗手卡聚拢单动画（duelclient.cpp MSG_SHUFFLE_HAND L2662-2699） */
    public void startHandShuffle(ClientCard pcard) {
        motion.startHandShuffle(pcard);
    }

    /** 盖放卡洗牌的中场聚拢单动画（duelclient.cpp MSG_SHUFFLE_SET_CARD L2828-2831）：
     *  10 帧移到场地中线并逐帧抬高 Z，停留后由调用方 moveCardAnimated 回到交换后的新格 */
    public void startSetCardGather(ClientCard pcard) {
        motion.startSetCardGather(pcard);
    }

    /** 卡片经效果入手的揭示：对方手卡从卡背翻到正面供对手确认，己方卡仅亮出不翻面 */
    public void startHandReveal(ClientCard pcard, boolean flip) {
        motion.startHandReveal(pcard, flip);
    }

    /** 卡组 / 额外卡组顶卡揭示翻开（duelclient.cpp MSG_CONFIRM_DECKTOP / MSG_CONFIRM_EXTRATOP）：顶卡横向滑出堆叠并旋转面朝相机露出卡面，停留段亮面，调用方随后 moveCardAnimated 转回原位盖回 */
    public void revealTopCardOut(ClientCard pcard, float shiftX, int frame) {
        motion.revealTopCardOut(pcard, shiftX, frame);
    }

    /** 场上里侧卡确认揭示（duelclient.cpp MSG_CONFIRM_CARDS field_confirm）：盖放到场上格子的里侧卡
     *  收到携真实卡码的确认消息后，在本格原地翻到面朝相机露出卡面，停留段后调用方 moveCardAnimated 盖回 */
    public void revealFieldCard(ClientCard pcard, int frame) {
        motion.revealFieldCard(pcard, frame);
    }

    public void setAnimationSpeed(float speed) {
        motion.setAnimationSpeed(speed);
    }

    public void updateHandLayout(int controler, int frame) {
        motion.updateHandLayout(controler, frame);
    }

    // === 命令标记 / 选择状态清理 / 交换场地（GameFieldCards）===

    /** client_field.cpp ClientField::SetShowMark：点击卡片（移动端悬停语义）时联动开关其装备/对象/连锁对象标记 */
    public void setShowMark(ClientCard pcard, boolean enable) {
        cards.setShowMark(pcard, enable);
    }

    public void clearCommandFlag() {
        cards.clearCommandFlag();
    }

    public void clearSelect() {
        cards.clearSelect();
    }

    public void clearChainSelect() {
        cards.clearChainSelect();
    }

    public void swapField() {
        cards.swapField();
    }

    public static boolean clientCardSort(ClientCard c1, ClientCard c2) {
        return GameFieldCards.clientCardSort(c1, c2);
    }
}
