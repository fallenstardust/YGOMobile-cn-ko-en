package cn.garymb.ygomobile.utils;

import android.util.SparseArray;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    public static synchronized void setOnline(List<Integer> temporary, List<Integer> official) {
        Map<Integer, Integer> table = builtIn();
        for (int i = 0; i < Math.min(temporary.size(), official.size()); i++) {
            table.put(temporary.get(i), official.get(i));
        }
        sTable = table;
        sCodes = null;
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
            table = builtIn();
            sTable = table;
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
