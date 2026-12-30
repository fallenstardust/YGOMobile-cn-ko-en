package cn.garymb.ygomobile.utils;

import java.util.ArrayList;
import java.util.HashMap;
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
    private Map<Integer, Integer> foreign = new HashMap<>();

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
                foreign = cards.foreign();
                return new int[0];
            }
            case "fromServer": {
                // values：收到的对局消息的每个字节 -> 换过卡号的消息，空为不必换
                byte[] message = bytes(values, 0);
                return changed(HostCodes.fromServer(message, foreign), message);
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
                // values：宣言的卡号 -> 要发出的卡号
                return new int[]{codes.declare(values[0])};
            case "declareRefused":
                // values：是否限时 -> 见 DuelCodes.declareRefused
                return new int[]{codes.declareRefused(values[0] != 0)};
            case "declareAsked": {
                // values：是否限时，随后是询问的每个字节 -> 同上
                return new int[]{codes.declareAsked(bytes(values, 1), values[0] != 0)};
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
            // 以下为本机做主机时
            case "sentAs": {
                // values：客户端提交的卡组 -> 对局里的卡号、它的卡号相间，见 HostCodes.sentAs
                List<Integer> result = new ArrayList<>();
                for (Map.Entry<Integer, Integer> e : HostCodes.sentAs(cards, list(values)).entrySet()) {
                    result.add(e.getKey());
                    result.add(e.getValue());
                }
                return array(result);
            }
            case "inDuel": {
                // values：客户端的卡号 -> 对局里的卡号，见 CardCodes.inDuel
                int[] result = new int[values.length];
                for (int i = 0; i < values.length; i++) {
                    result[i] = cards.inDuel(values[i]);
                }
                return result;
            }
            case "toClient": {
                // values：协议号、sentAs 的长度、sentAs，随后是包的每个字节 -> 要发出的包，空为不必翻译
                Map<Integer, Integer> sentAs = new HashMap<>();
                int at = 2 + values[1];
                for (int i = 2; i < at; i += 2) {
                    sentAs.put(values[i], values[i + 1]);
                }
                byte[] payload = bytes(values, at);
                return changed(HostCodes.toClient(values[0], payload, sentAs, cards), payload);
            }
            default:
                return new int[0];
        }
    }

    private static byte[] bytes(int[] values, int from) {
        byte[] result = new byte[values.length - from];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) values[from + i];
        }
        return result;
    }

    /** 没有改动时为空数组 */
    private static int[] changed(byte[] after, byte[] before) {
        if (after == before) {
            return new int[0];
        }
        int[] result = new int[after.length];
        for (int i = 0; i < after.length; i++) {
            result[i] = after[i] & 0xFF;
        }
        return result;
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
