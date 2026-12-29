package cn.garymb.ygomobile.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.IntPredicate;

/**
 * 先行卡转为正式卡后的两个卡号：先行号与正式号。两者会并存一段时间，本机与服务器可能只有其中一个，也可能都有。
 * 规则与 MDPro3 的 CardCodes.cs 相同。不依赖 Android，可单独测试。
 */
public final class CardCodes {

    /** 先行号 -> 正式号 */
    private final Map<Integer, Integer> official;
    /** 正式号 -> 先行号（升序；一张卡可能有过多个先行号） */
    private final Map<Integer, List<Integer>> temporary = new HashMap<>();
    /** 本机卡库是否有这个卡号的卡 */
    private final IntPredicate has;

    public CardCodes(Map<Integer, Integer> table, IntPredicate has) {
        this.official = new HashMap<>(table);
        this.has = has;
        for (Map.Entry<Integer, Integer> e : table.entrySet()) {
            List<Integer> codes = temporary.get(e.getValue());
            if (codes == null) {
                codes = new ArrayList<>();
                temporary.put(e.getValue(), codes);
            }
            codes.add(e.getKey());
        }
        for (List<Integer> codes : temporary.values()) {
            Collections.sort(codes);
        }
    }

    public boolean isTemporary(int code) {
        return official.containsKey(code);
    }

    private int officialOf(int code) {
        Integer o = official.get(code);
        return o == null ? code : o;
    }

    /** 同一张卡的、本机有的另一个卡号；没有则为 0 */
    public int other(int code) {
        int o = officialOf(code);
        if (o != code && has.test(o)) {
            return o;
        }
        List<Integer> codes = temporary.get(o);
        if (codes != null) {
            for (int t : codes) {
                if (t != code && has.test(t)) {
                    return t;
                }
            }
        }
        return 0;
    }

    /** 卡号 code 能否改用 to：同一张卡，且本机有 to */
    public boolean canBe(int code, int to) {
        return code != to && has.test(to) && officialOf(code) == officialOf(to);
    }

    /** 同一张卡在本机有的所有卡号，先行号在前 */
    public List<Integer> here(int code) {
        List<Integer> result = new ArrayList<>();
        int o = officialOf(code);
        List<Integer> codes = temporary.get(o);
        if (codes != null) {
            for (int t : codes) {
                if (has.test(t)) {
                    result.add(t);
                }
            }
        }
        if (has.test(o)) {
            result.add(o);
        }
        return result;
    }

    /** 先行卡的正式卡也在本机时为正式号，否则为 code 本身 */
    public int officialHere(int code) {
        int o = officialOf(code);
        return o != code && has.test(o) ? o : code;
    }

    /**
     * 本机主持的对局：各席位的卡组中，同一张卡尽量只用一个卡号。只换肯定认识两个卡号的席位——
     * 房主（卡库就是本机的），以及自己的卡组里两个卡号都有的玩家；其余玩家的设备可能只有卡组里的那个，不换，
     * 由前者跟着他们用。都能换时用正式号。
     *
     * @param decks 各席位的卡组
     * @param host  房主的席位，-1 为房主不参战
     * @return 交给引擎的卡组，席位与顺序不变
     */
    public List<List<Integer>> oneCodeEach(List<List<Integer>> decks, int host) {
        // 正式号 -> 各席位用到的卡号
        List<Map<Integer, Set<Integer>>> used = new ArrayList<>();
        for (List<Integer> deck : decks) {
            Map<Integer, Set<Integer>> codes = new HashMap<>();
            for (int code : deck) {
                int o = officialOf(code);
                Set<Integer> same = codes.get(o);
                if (same == null) {
                    same = new LinkedHashSet<>();
                    codes.put(o, same);
                }
                same.add(code);
            }
            used.add(codes);
        }
        List<List<Integer>> result = new ArrayList<>();
        for (int seat = 0; seat < decks.size(); seat++) {
            List<Integer> deck = new ArrayList<>();
            for (int code : decks.get(seat)) {
                int o = officialOf(code);
                boolean canChange = seat == host || used.get(seat).get(o).size() > 1;
                deck.add(canChange ? codeOfAll(o, code, used, host) : code);
            }
            result.add(deck);
        }
        return result;
    }

    /** 各席位应共用的卡号 */
    private int codeOfAll(int official, int code, List<Map<Integer, Set<Integer>>> used, int host) {
        Set<Integer> all = new LinkedHashSet<>();
        Set<Integer> fixed = new LinkedHashSet<>();
        for (int seat = 0; seat < used.size(); seat++) {
            Set<Integer> codes = used.get(seat).get(official);
            if (codes != null) {
                all.addAll(codes);
                if (seat != host && codes.size() == 1) {
                    fixed.addAll(codes);
                }
            }
        }
        if (all.size() == 1) {
            return code;
        }
        return fixed.size() == 1 ? fixed.iterator().next() : officialHere(code);
    }

    /**
     * 本机主持的对局中宣言了 code：交给引擎的卡号。引擎把两个卡号视为两张卡，哪个都不会拒绝，
     * 所以要用双方卡组里实际有的那个；都没有或都有时为 code 本身。
     */
    public int inDuel(int code, Collection<Integer> decks) {
        if (!decks.contains(code)) {
            for (int c : here(code)) {
                if (decks.contains(c)) {
                    return c;
                }
            }
        }
        return code;
    }

    /** 这张卡所属的卡包：先行号的前六位（101307001 与 101307080 同属一个卡包）。从未有过先行号时为空 */
    public Set<Integer> packs(int code) {
        Set<Integer> result = new LinkedHashSet<>();
        List<Integer> codes = temporary.get(officialOf(code));
        if (codes != null) {
            for (int t : codes) {
                result.add(t / 1000);
            }
        }
        return result;
    }

    /** 卡包中本机两个卡号都有的卡：先行号 -> 正式号，toOfficial 为 false 时反过来 */
    public Map<Integer, Integer> inPack(int pack, boolean toOfficial) {
        Map<Integer, Integer> result = new TreeMap<>();
        for (Map.Entry<Integer, Integer> e : new TreeMap<>(both()).entrySet()) {
            if (e.getKey() / 1000 == pack) {
                result.put(toOfficial ? e.getKey() : e.getValue(), toOfficial ? e.getValue() : e.getKey());
            }
        }
        return result;
    }

    /** 本机认识的卡号：本机有这张卡就原样保留，没有才换成它的另一个卡号 */
    public int known(int code) {
        if (has.test(code)) {
            return code;
        }
        int o = other(code);
        return o == 0 ? code : o;
    }

    /** 先行号 -> 正式号，只含本机两者都有的卡：规则上是同一张卡 */
    public Map<Integer, Integer> both() {
        Map<Integer, Integer> result = new HashMap<>();
        for (Map.Entry<Integer, Integer> e : official.entrySet()) {
            if (has.test(e.getKey()) && has.test(e.getValue())) {
                result.put(e.getKey(), e.getValue());
            }
        }
        return result;
    }
}
