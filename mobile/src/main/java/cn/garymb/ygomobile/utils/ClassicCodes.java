package cn.garymb.ygomobile.utils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 经典界面（C++，gframe/card_codes.cpp）使用 {@link DuelCodes} 的入口。
 * 全部经由一个方法，C++ 一侧只需一处 JNI 调用。不依赖 Android，可单独测试。
 */
public final class ClassicCodes {

    private final Map<Integer, Integer> table;
    private final DuelCodes codes;
    private CardCodes cards;

    /** @param table 先行号 -> 正式号 */
    public ClassicCodes(Map<Integer, Integer> table, DuelCodes.Store store) {
        this.table = table;
        this.cards = new CardCodes(table, code -> false);
        this.codes = new DuelCodes(() -> cards, store);
    }

    /**
     * @param request 见各分支
     * @param server  服务器地址，仅 deck 使用
     * @return 没有内容时为空数组
     */
    public synchronized int[] ask(String request, String server, int[] values) {
        switch (request) {
            case "table": {
                // 对照表：先行号、正式号相间
                List<Integer> result = new ArrayList<>(table.size() * 2);
                for (Map.Entry<Integer, Integer> e : table.entrySet()) {
                    result.add(e.getKey());
                    result.add(e.getValue());
                }
                return array(result);
            }
            case "here": {
                // values：对照表里的卡号中，经典界面的卡库有的
                Set<Integer> here = new HashSet<>(list(values));
                cards = new CardCodes(table, here::contains);
                return new int[0];
            }
            case "deck":
                // values：玩家的卡组 -> 要发出的卡组
                return array(codes.deck(server, System.currentTimeMillis() / 1000, list(values)));
            case "deckRefused":
                // values：不认识的卡号 -> 要重发的卡组，空为没有可换的
                return array(codes.deckRefused(values[0]));
            case "notReady":
                codes.notReady();
                return new int[0];
            case "newDuel":
                codes.newDuel();
                return new int[0];
            case "declare":
                // values：宣言的卡号、是否残局或人机 -> 要发出的卡号
                return new int[]{codes.declare(values[0], values[1] != 0)};
            case "declareRefused":
                // values：是否限时 -> 见 DuelCodes.declareRefused
                return new int[]{codes.declareRefused(values[0] != 0)};
            case "declareAsked": {
                // values：是否限时，随后是询问的每个字节 -> 同上
                byte[] question = new byte[values.length - 1];
                for (int i = 0; i < question.length; i++) {
                    question[i] = (byte) values[i + 1];
                }
                return new int[]{codes.declareAsked(question, values[0] != 0)};
            }
            case "chat": {
                // values：聊天内容的每个字符
                StringBuilder message = new StringBuilder(values.length);
                for (int c : values) {
                    message.append((char) c);
                }
                codes.chat(message.toString());
                return new int[0];
            }
            case "answering":
                codes.answering();
                return new int[0];
            case "timerConfirmed":
                // -> 现在要发的卡号，没有则为 0
                return new int[]{codes.timerConfirmed()};
            case "wentOn":
                codes.wentOn();
                return new int[0];
            case "oneCodeEach": {
                // values：房主的席位，随后每个席位是卡组张数与卡组 -> 各席位的卡组，见 CardCodes.oneCodeEach
                List<Integer> all = list(values);
                List<List<Integer>> decks = new ArrayList<>();
                for (int i = 1; i < values.length; i += 1 + values[i]) {
                    decks.add(all.subList(i + 1, i + 1 + values[i]));
                }
                List<Integer> result = new ArrayList<>();
                for (List<Integer> deck : cards.oneCodeEach(decks, values[0])) {
                    result.addAll(deck);
                }
                return array(result);
            }
            case "inDuel": {
                // values：宣言的卡号，随后是双方卡组 -> 见 CardCodes.inDuel
                List<Integer> decks = list(values);
                return new int[]{cards.inDuel(values[0], decks.subList(1, decks.size()))};
            }
            default:
                return new int[0];
        }
    }

    private static List<Integer> list(int[] values) {
        List<Integer> result = new ArrayList<>(values.length);
        for (int value : values) {
            result.add(value);
        }
        return result;
    }

    private static int[] array(List<Integer> values) {
        int[] result = new int[values == null ? 0 : values.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = values.get(i);
        }
        return result;
    }
}
