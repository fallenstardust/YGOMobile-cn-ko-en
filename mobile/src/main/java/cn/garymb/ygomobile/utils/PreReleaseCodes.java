package cn.garymb.ygomobile.utils;

import static cn.garymb.ygomobile.ui.home.HomeActivity.pre_code_list;
import static cn.garymb.ygomobile.ui.home.HomeActivity.released_code_list;
import static cn.garymb.ygomobile.utils.ComparisonTableUtil.newIDsArray;
import static cn.garymb.ygomobile.utils.ComparisonTableUtil.oldIDsArray;

import android.util.SparseArray;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.lite.BuildConfig;
import cn.hutool.core.util.ArrayUtil;
import ocgcore.CardManager;
import ocgcore.DataManager;
import ocgcore.data.Card;

/**
 * 应用使用的先行号/正式号对照：内置对照表（{@link ComparisonTableUtil}），加上在线对照表里更新的条目。
 */
public final class PreReleaseCodes {

    /**
     * 编译开关（mobile/build.gradle）。关闭时对照表为空，所有卡号原样进出；
     * 读取卡组与收藏改用 {@link #fromFile} 里原来的单向换号，录像用内置对照表。
     */
    public static final boolean ON = BuildConfig.PRERELEASE_BOTH_CODES;

    private static volatile Map<Integer, Integer> sTable;
    private static volatile CardCodes sCodes;

    private PreReleaseCodes() {
    }

    /** 本机卡库对应的对照 */
    public static CardCodes get() {
        CardCodes codes = sCodes;
        if (codes == null) {
            // 与 setOnline 同一把锁：否则它换表的同时，这里会把按旧表建的又存回去
            synchronized (PreReleaseCodes.class) {
                codes = sCodes;
                if (codes == null) {
                    codes = new CardCodes(table(), PreReleaseCodes::isRealCard);
                    sCodes = codes;
                }
            }
        }
        return codes;
    }

    /** 在线对照表（ver_code.json 的 pre_release_code）：先行号与正式号，按下标对应。上一次的在线条目全部由它取代 */
    public static void setOnline(List<Integer> temporary, List<Integer> official) {
        if (!ON) {
            return;
        }
        synchronized (PreReleaseCodes.class) {
            Map<Integer, Integer> online = new HashMap<>();
            for (int i = 0; i < Math.min(temporary.size(), official.size()); i++) {
                online.put(temporary.get(i), official.get(i));
            }
            Map<Integer, Integer> builtIn = builtIn();
            String saved = toSave(builtIn, online);
            AppsSettings.get().saveSettings(KEY_SAVED, saved);
            sTable = withSaved(builtIn, saved);
            sCodes = null;
        }
        DataManager.get().getCardManager().onPreReleaseCodes();
    }

    /**
     * 在线对照表与内置不同的条目存在本机（先行号=正式号,...）：经典界面在另一个进程里，收不到在线对照表；
     * 重启应用后回到对局时，也要在它下载完之前就能用。
     */
    public static final String KEY_SAVED = "pre_release_codes";

    static String toSave(Map<Integer, Integer> builtIn, Map<Integer, Integer> online) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : new TreeMap<>(online).entrySet()) {
            if (!e.getValue().equals(builtIn.get(e.getKey()))) {
                sb.append(sb.length() == 0 ? "" : ",").append(e.getKey()).append('=').append(e.getValue());
            }
        }
        return sb.toString();
    }

    static Map<Integer, Integer> withSaved(Map<Integer, Integer> builtIn, String saved) {
        Map<Integer, Integer> table = new HashMap<>(builtIn);
        for (String pair : (saved == null ? "" : saved).split(",")) {
            String[] codes = pair.split("=", -1);
            try {
                if (codes.length == 2) {
                    table.put(Integer.parseInt(codes[0]), Integer.parseInt(codes[1]));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return table;
    }

    /** 本机认识的卡号，见 {@link CardCodes#known(int)} */
    public static int known(int code) {
        return get().known(code);
    }

    /** 从卡组、收藏文件读出的卡号 */
    public static int fromFile(int id) {
        if (ON) {
            return known(id);
        }
        if (released_code_list.contains(id)) {//先查看id对应的卡片密码是否在正式数组中存在
            id = pre_code_list.get(released_code_list.indexOf(id));//替换成对应先行数组里的code
        }//执行完后变成先行密码，如果constants对照表里存在该密码，则如下又转换一次，所以发布app后必须及时更新在线对照表
        if (ArrayUtil.contains(oldIDsArray, id)) {
            id = ArrayUtil.get(newIDsArray, ArrayUtil.indexOf(oldIDsArray, id));
        }
        return id;
    }

    /** 导入的卡组 */
    public static void imported(List<Integer> codes) {
        if (ON) {
            for (int i = 0; i < codes.size(); i++) {
                codes.set(i, known(codes.get(i)));
            }
            return;
        }
        for (Integer id : codes) {
            if (released_code_list.contains(id)) {//先查看id对应的卡片密码是否在正式数组中存在
                codes.set(codes.indexOf(id), pre_code_list.get(released_code_list.indexOf(id)));//使用set而不是用remove和add为了避免Arraylist的ConcurrentModificationException异常
            }
            //执行完后变成先行密码，如果constants对照表里存在该密码，则如下又转换一次，确保正式更新后不会出错，最好发布app后必须及时更新在线对照表
            if (ArrayUtil.contains(oldIDsArray, id)) {
                codes.set(codes.indexOf(id), ArrayUtil.get(newIDsArray, ArrayUtil.indexOf(oldIDsArray, id)));
            }
        }
    }

    /**
     * 卡库中先行卡与它的正式卡同时存在时，先行卡在规则上视为正式卡的同名卡：
     * 合计投入张数、同受禁限卡表限制，宣言卡名时只列出正式卡。
     * 只在 CardManager 的锁内调用。
     */
    public static void nameCards(SparseArray<Card> cards) {
        // 换了卡表时，旧表的卡可能还显示着，保持原样
        Map<Card, Integer> before = cards == sNamedIn ? sNamed : new IdentityHashMap<>();
        Map<Card, Integer> named = new IdentityHashMap<>();
        // Type 为 0 的是查不到的卡号留下的存根卡，不算有这张卡
        CardCodes codes = new CardCodes(table(), code -> cards.get(code) != null && cards.get(code).Type != 0);
        for (Map.Entry<Integer, Integer> e : codes.both().entrySet()) {
            Card official = cards.get(e.getValue());
            Card temporary = cards.get(e.getKey());
            Integer original = before.remove(temporary);
            named.put(temporary, original == null ? temporary.Alias : original);
            temporary.Alias = official.Alias > 0 ? official.Alias : official.Code;
        }
        // 在线对照表撤回或改正了的条目
        for (Map.Entry<Card, Integer> e : before.entrySet()) {
            e.getKey().Alias = e.getValue();
        }
        sNamed = named;
        sNamedIn = cards;
    }

    /** {@link #nameCards} 在哪张卡表里改过哪些先行卡 -> 它原来的 Alias */
    private static Map<Card, Integer> sNamed = new IdentityHashMap<>();
    private static SparseArray<Card> sNamedIn;

    /** 作为客户端收到的一条对局消息，见 {@link HostCodes#fromServer} */
    public static byte[] fromServer(byte[] message) {
        if (!ON) {
            return message;
        }
        CardCodes codes = get();
        SparseArray<Card> cards = DataManager.get().getCardManager().getAllCards();
        Foreign foreign = sForeign;
        if (foreign == null || foreign.codes != codes || foreign.cards != cards) {
            foreign = new Foreign(codes, cards);
            sForeign = foreign;
        }
        int hinted = HostCodes.hintedCard(message);
        return hinted != 0 && isRealCard(hinted) ? message : HostCodes.fromServer(message, foreign.map);
    }

    private static volatile Foreign sForeign;

    /** {@link CardCodes#foreign}：对照表与卡表都没有换时不必重算 */
    private static final class Foreign {
        final CardCodes codes;
        final SparseArray<Card> cards;
        final Map<Integer, Integer> map;

        Foreign(CardCodes codes, SparseArray<Card> cards) {
            this.codes = codes;
            this.cards = cards;
            this.map = codes.foreign();
        }
    }

    /** 该先行卡的正式卡也在卡库中，被 {@link #nameCards} 视为它的同名卡 */
    public static boolean isTwin(Card card) {
        return card.Alias != 0 && get().officialHere(card.Code) == card.Alias;
    }

    /** 先行号 -> 正式号，不论本机有没有这些卡 */
    public static Map<Integer, Integer> table() {
        Map<Integer, Integer> table = sTable;
        if (table == null) {
            synchronized (PreReleaseCodes.class) {
                if (sTable == null) {
                    sTable = ON ? withSaved(builtIn(), AppsSettings.get().getSettings(KEY_SAVED)) : new HashMap<>();
                }
                table = sTable;
            }
        }
        return table;
    }

    private static Map<Integer, Integer> builtIn() {
        int[] temporary = ComparisonTableUtil.oldIDsArray;
        int[] official = ComparisonTableUtil.newIDsArray;
        Map<Integer, Integer> table = new HashMap<>();
        for (int i = 0; i < Math.min(temporary.length, official.length); i++) {
            if (temporary[i] != 0 && official[i] != 0) {
                table.put(temporary[i], official[i]);
            }
        }
        return table;
    }

    /** CardManager.getCard 对查不到的卡号会缓存 Type 为 0 的存根卡，不算有这张卡 */
    private static boolean isRealCard(int code) {
        CardManager cardManager = DataManager.get().getCardManager();
        // 网络线程也会问，而 getCard 会往同一张表里添存根卡
        synchronized (cardManager) {
            Card card = cardManager.getAllCards().get(code);
            return card != null && card.Type != 0;
        }
    }
}
