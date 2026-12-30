package cn.garymb.ygomobile.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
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

    /** 本机做主机的对局里这张卡唯一的卡号：本机有正式卡就用正式号，否则用本机有的先行号；都没有则为 code 本身 */
    public int inDuel(int code) {
        int o = officialOf(code);
        if (has.test(o)) {
            return o;
        }
        List<Integer> codes = here(code);
        return codes.isEmpty() ? code : codes.get(0);
    }

    /** 同一张卡的其他所有卡号，不论本机有没有 */
    public List<Integer> otherCodes(int code) {
        List<Integer> result = new ArrayList<>();
        int o = officialOf(code);
        if (o != code) {
            result.add(o);
        }
        List<Integer> codes = temporary.get(o);
        if (codes != null) {
            for (int t : codes) {
                if (t != code) {
                    result.add(t);
                }
            }
        }
        return result;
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

    /** 本机没有、但有同一张卡的另一个卡号的：该卡号 -> 本机有的那个，见 {@link #known} */
    public Map<Integer, Integer> foreign() {
        Map<Integer, Integer> result = new HashMap<>();
        for (Map.Entry<Integer, Integer> e : official.entrySet()) {
            for (int code : new int[]{e.getKey(), e.getValue()}) {
                int known = known(code);
                if (known != code) {
                    result.put(code, known);
                }
            }
        }
        return result;
    }

    /** 此刻的对照：之后本机卡库或对照表再变也不受影响 */
    public CardCodes frozen() {
        Set<Integer> have = new HashSet<>();
        for (Map.Entry<Integer, Integer> e : official.entrySet()) {
            for (int code : new int[]{e.getKey(), e.getValue()}) {
                if (has.test(code)) {
                    have.add(code);
                }
            }
        }
        return new CardCodes(official, have::contains);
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
