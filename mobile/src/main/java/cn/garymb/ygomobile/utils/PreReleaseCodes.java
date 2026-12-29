package cn.garymb.ygomobile.utils;

import android.util.SparseArray;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import cn.garymb.ygomobile.AppsSettings;
import ocgcore.DataManager;
import ocgcore.data.Card;

/**
 * 应用使用的先行号/正式号对照：内置对照表（{@link ComparisonTableUtil}），加上在线对照表里更新的条目。
 */
public final class PreReleaseCodes {

    private static volatile Map<Integer, Integer> sTable;
    private static volatile CardCodes sCodes;

    private PreReleaseCodes() {
    }

    /** 本机卡库对应的对照 */
    public static CardCodes get() {
        CardCodes codes = sCodes;
        if (codes == null) {
            codes = new CardCodes(table(), PreReleaseCodes::isRealCard);
            sCodes = codes;
        }
        return codes;
    }

    /** 在线对照表（ver_code.json 的 pre_release_code）：先行号与正式号，按下标对应 */
    public static void setOnline(List<Integer> temporary, List<Integer> official) {
        synchronized (PreReleaseCodes.class) {
            Map<Integer, Integer> table = new HashMap<>(table());
            for (int i = 0; i < Math.min(temporary.size(), official.size()); i++) {
                table.put(temporary.get(i), official.get(i));
            }
            sTable = table;
            sCodes = null;
            save(table);
        }
        DataManager.get().getCardManager().onPreReleaseCodes();
    }

    /**
     * 在线对照表比内置多出的条目存在本机（先行号=正式号,...）：经典界面在另一个进程里，收不到在线对照表；
     * 重启应用后回到对局时，也要在它下载完之前就能用。
     */
    private static final String KEY_SAVED = "pre_release_codes";

    private static void save(Map<Integer, Integer> table) {
        Map<Integer, Integer> builtIn = builtIn();
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : new TreeMap<>(table).entrySet()) {
            if (!builtIn.containsKey(e.getKey())) {
                sb.append(sb.length() == 0 ? "" : ",").append(e.getKey()).append('=').append(e.getValue());
            }
        }
        AppsSettings.get().saveSettings(KEY_SAVED, sb.toString());
    }

    private static Map<Integer, Integer> saved() {
        Map<Integer, Integer> table = new HashMap<>();
        String saved = AppsSettings.get().getSettings(KEY_SAVED);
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

    public static void knownAll(List<Integer> codes) {
        for (int i = 0; i < codes.size(); i++) {
            codes.set(i, known(codes.get(i)));
        }
    }

    /**
     * 卡库中先行卡与它的正式卡同时存在时，先行卡在规则上视为正式卡的同名卡：
     * 合计投入张数、同受禁限卡表限制，宣言卡名时只列出正式卡。
     */
    public static void nameCards(SparseArray<Card> cards) {
        CardCodes codes = new CardCodes(table(), code -> cards.get(code) != null);
        for (Map.Entry<Integer, Integer> e : codes.both().entrySet()) {
            Card official = cards.get(e.getValue());
            cards.get(e.getKey()).Alias = official.Alias > 0 ? official.Alias : official.Code;
        }
    }

    /** 先行号 -> 正式号，不论本机有没有这些卡 */
    public static Map<Integer, Integer> table() {
        Map<Integer, Integer> table = sTable;
        if (table == null) {
            synchronized (PreReleaseCodes.class) {
                if (sTable == null) {
                    table = saved();
                    table.putAll(builtIn());
                    sTable = table;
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
        Card card = DataManager.get().getCardManager().getAllCards().get(code);
        return card != null && card.Type != 0;
    }
}
