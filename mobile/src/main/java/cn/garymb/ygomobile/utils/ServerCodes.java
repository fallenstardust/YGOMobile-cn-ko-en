package cn.garymb.ygomobile.utils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 最近一次加入的服务器认识哪个卡号。服务器不认识某张卡时，会在拒绝卡组时给出它的卡号；
 * 此时换用同一张卡的另一个卡号重发。保存的卡组不变：别的服务器认识的可能是另一个。
 * 规则与 MDPro3 的 ServerCodes 相同。不依赖 Android，可单独测试。
 */
public final class ServerCodes {

    private final CardCodes cards;
    /** 卡组里的卡号 -> 发给服务器的卡号 */
    private final Map<Integer, Integer> replaced = new TreeMap<>();
    /** 本次提交中服务器已拒绝的卡号 */
    private final Set<Integer> refused = new HashSet<>();
    private String server = "";

    /** @param saved {@link #toString()} 的结果：重启应用后回到对局，发出的卡组须与服务器保存的一致 */
    public ServerCodes(CardCodes cards, String saved) {
        this.cards = cards;
        String[] parts = (saved == null ? "" : saved).split("\\|", -1);
        if (parts.length != 2) {
            return;
        }
        server = parts[0];
        for (String pair : parts[1].split(",")) {
            String[] codes = pair.split("=", -1);
            if (codes.length != 2) {
                continue;
            }
            try {
                replaced.put(Integer.parseInt(codes[0]), Integer.parseInt(codes[1]));
            } catch (NumberFormatException ignored) {
            }
        }
    }

    @Override
    public synchronized String toString() {
        if (replaced.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(server).append('|');
        String separator = "";
        for (Map.Entry<Integer, Integer> e : replaced.entrySet()) {
            sb.append(separator).append(e.getKey()).append('=').append(e.getValue());
            separator = ",";
        }
        return sb.toString();
    }

    /** 玩家向该服务器提交卡组 */
    public synchronized void begin(String address) {
        refused.clear();
        if (!server.equals(address)) {
            server = address;
            replaced.clear();
        }
    }

    /** 卡组中的卡号换成要发给服务器的卡号 */
    public synchronized List<Integer> toSend(List<Integer> codes) {
        List<Integer> result = new ArrayList<>(codes.size());
        for (int code : codes) {
            Integer to = replaced.get(code);
            result.add(to != null && cards.canBe(code, to) ? to : code);
        }
        return result;
    }

    /** 服务器不认识 code。有另一个尚未被拒绝的卡号可换时返回 true，应重发卡组 */
    public synchronized boolean refused(int code) {
        refused.add(code);
        // 先前替换进去的卡号现在被拒绝：服务器更新过了，恢复卡组原来的卡号；原来的也被拒绝过，就换它的另一个
        boolean again = false;
        for (Map.Entry<Integer, Integer> e : new HashMap<>(replaced).entrySet()) {
            if (e.getValue() == code) {
                replaced.remove(e.getKey());
                again |= !refused.contains(e.getKey()) || replace(e.getKey());
            }
        }
        return again || replace(code);
    }

    private boolean replace(int code) {
        int to = cards.other(code);
        if (to == 0 || refused.contains(to)) {
            return false;
        }
        replaced.put(code, to);
        return true;
    }
}
