package cn.garymb.ygomobile.ui.dialogs.duel;

import java.util.List;
import java.util.Random;

import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.GameField;

/**
 * 卡片列表排序判据：移植 gframe {@code ClientCard::client_card_sort}（client_card.cpp L228-261）。
 * CardSelectDialog（选卡窗，对应 duelclient.cpp MSG_SELECT_CARD L1966 / MSG_SELECT_UNSELECT_CARD
 * L2055 / MSG_SELECT_SUM L2410、event_handler.cpp 发动列表 L583）与 CardDisplayDialog
 * （查看/发动/确认窗，对应 duelclient.cpp MSG_CONFIRM_CARDS L2611、event_handler.cpp
 * BUTTON_CMD_SHOWLIST L725-754 与 F1~F8 的 display_cards 逆序填充）共用本判据，
 * 使同一片卡在两扇窗里给出同一种左右顺序。
 */
abstract class CardListSort {

    static final int LOC_DECK = 0x01;
    static final int LOC_HAND = 0x02;
    static final int LOC_MZONE = 0x04;
    static final int LOC_SZONE = 0x08;
    static final int LOC_GRAVE = 0x10;
    static final int LOC_REMOVED = 0x20;
    static final int LOC_EXTRA = 0x40;
    static final int LOC_OVERLAY = 0x80;

    /** 排序用位置值：带 0x80 叠加位的一律按 OVERLAY 参与比较（gframe 比的是 pcard->location） */
    static int sortLocation(int location) {
        return (location & LOC_OVERLAY) != 0 ? LOC_OVERLAY : location & 0x7f;
    }

    /** 该位置是否墓地/除外/额外：这三区先比连锁归属再比序号（client_card_sort L246） */
    static boolean isChainAwareLocation(int location) {
        int loc = sortLocation(location);
        return (loc & (LOC_GRAVE | LOC_REMOVED | LOC_EXTRA)) != 0;
    }

    /** 该位置是否墓地：不可查墓打乱的触发判据（C++ 比的是 location == LOCATION_GRAVE） */
    static boolean isGraveLocation(int location) {
        return sortLocation(location) == LOC_GRAVE;
    }

    /** 按 order 指向的位置键判列表里是否有墓地卡（order 与 loc 同一索引空间） */
    static boolean containsGrave(int[] loc, int[] order) {
        if (loc == null || order == null) return false;
        for (int value : order) {
            if (value >= 0 && value < loc.length && isGraveLocation(loc[value])) return true;
        }
        return false;
    }

    /**
     * 比较两张卡的展示先后（负数 = 前者排在左），判据逐条对齐 client_card_sort：
     * 控制者（己方在前）→ 位置值升序（DECK&lt;HAND&lt;MZONE&lt;SZONE&lt;GRAVE&lt;REMOVED&lt;EXTRA&lt;OVERLAY）
     * → 位置内序号方向：超量素材按宿主格升序再按叠放序升序（等价 overlayed.begin→end）；
     * 卡组/墓地/除外/额外按序号<b>降序</b>（引擎各区都是 push_back，序号大=顶卡/最后进入，
     * 故降序即「卡组顶在左、新进墓地的卡在左」，等价查看列表的 rbegin→rend）；
     * 手卡/怪兽区/魔陷区按序号升序。墓地/除外/额外还先比连锁归属（见 {@link #chainRank}）。
     * <p>{@code is_selected}（已选卡挪到末尾）是本函数的第一判据，由两扇窗各自的
     * 两段式排布承担（选卡窗见 CardSelectDialogBase#buildDisplayOrder），故此处不再参与比较。
     */
    static int compare(int ctrl1, int location1, int seq1, int subSeq1, int rank1,
                       int ctrl2, int location2, int seq2, int subSeq2, int rank2) {
        if (ctrl1 != ctrl2) return ctrl1 - ctrl2;
        int loc1 = sortLocation(location1);
        int loc2 = sortLocation(location2);
        if (loc1 != loc2) return loc1 - loc2;
        if (loc1 == LOC_OVERLAY) {
            if (seq1 != seq2) return seq1 - seq2;
            return subSeq1 - subSeq2;
        }
        if ((loc1 & (LOC_GRAVE | LOC_REMOVED | LOC_EXTRA)) != 0) {
            if (rank1 != rank2) return rank1 - rank2;
            return seq2 - seq1;
        }
        if (loc1 == LOC_DECK) return seq2 - seq1;
        return seq1 - seq2;
    }

    /** 未参与连锁的卡的权重：排在所有在链的卡之后（等价 C++ 里比较 rend 迭代器） */
    static final int RANK_NOT_IN_CHAIN = Integer.MAX_VALUE;

    /**
     * 卡片在连锁中的排序权重：从最新链往回找（等价 {@code find_if(chains.rbegin(), chains.rend())}，
     * 判据同为「是该链的发动卡或链对象」），返回值 = 距链尾的距离，越新的链值越小、排得越前；
     * 不在任何链上（或卡已离场解析不到实体）返回 {@link #RANK_NOT_IN_CHAIN}。
     */
    static int chainRank(GameField field, ClientCard card) {
        if (field == null || card == null) return RANK_NOT_IN_CHAIN;
        List<GameField.ChainInfo> chains = field.chains;
        if (chains == null || chains.isEmpty()) return RANK_NOT_IN_CHAIN;
        for (int i = chains.size() - 1; i >= 0; i--) {
            GameField.ChainInfo chain = chains.get(i);
            if (chain == null) continue;
            if (chain.chainCard == card) return chains.size() - 1 - i;
            List<ClientCard> targets = chain.targets;
            if (targets != null && targets.contains(card)) return chains.size() - 1 - i;
        }
        return RANK_NOT_IN_CHAIN;
    }

    /**
     * 按 {@link #compare} 判据对 order 的 [from, to) 区段做稳定插入排序（同键保持原相对序）。
     * 排序键按索引预取自各 dialog 自己的卡片列表（两窗 CardItem 为各自嵌套类型，无公共接口），
     * 列表长度十至数十，插入排序已足够且无需额外容器。
     */
    static void insertionSort(int[] order, int from, int to,
                              int[] ctrl, int[] loc, int[] seq, int[] sub, int[] rank) {
        for (int i = from + 1; i < to; i++) {
            int cur = order[i];
            int j = i - 1;
            while (j >= from && compare(ctrl[order[j]], loc[order[j]], seq[order[j]],
                    sub[order[j]], rank[order[j]], ctrl[cur], loc[cur], seq[cur], sub[cur], rank[cur]) > 0) {
                order[j + 1] = order[j];
                j--;
            }
            order[j + 1] = cur;
        }
    }

    /** 等价 C++ 的 {@code thread_local std::mt19937 rnd}：两窗共用一个随机源即可 */
    private static final Random RNG = new Random();

    /**
     * 不可查墓时的整表打乱：完本移植 client_field.cpp {@code ShowSelectCard} L450-461——
     * 本端处于 {@code cant_check_grave}（谜题 CARD_QUESTION 期间不可确认墓地）且列表里存在墓地卡时，
     * 把<b>整张</b>列表随机洗乱（不是只洗墓地卡，也不再看 client_card_sort 的结果），
     * 避免玩家从列表顺序反推墓地次序。C++ 的 wCardSelect（选卡/查看/发动/确认卡片）皆走本函数，
     * 故两扇窗同一时机、同一条件应用。
     */
    static void shuffleIfGraveHidden(GameField field, boolean hasGraveCard, int[] order) {
        if (field == null || !field.cantCheckGrave || !hasGraveCard) return;
        if (order == null || order.length < 2) return;
        for (int i = order.length - 1; i > 0; i--) {
            int j = RNG.nextInt(i + 1);
            int tmp = order[i];
            order[i] = order[j];
            order[j] = tmp;
        }
    }
}
