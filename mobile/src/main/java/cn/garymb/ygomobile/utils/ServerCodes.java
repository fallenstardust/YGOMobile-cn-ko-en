package cn.garymb.ygomobile.utils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 各服务器认识哪个卡号。服务器不认识某张卡时，会在拒绝卡组时给出它的卡号；
 * 此时换用同一张卡的另一个卡号重发。保存的卡组不变：别的服务器认识的可能是另一个。
 * 规则与 MDPro3 的 ServerCodes 相同。不依赖 Android，可单独测试。
 */
public final class ServerCodes {

    /**
     * 最近一次向服务器提交卡组后，它的记录保留多少秒：7 天。从最近一次而非第一次算起，
     * 这样一场比赛中途不会改变：服务器会比对卡组。
     */
    public static final long KEPT = 7 * 24 * 60 * 60;

    private static final class Server {
        long used;
        /** 卡组里的卡号 -> 发给服务器的卡号 */
        final Map<Integer, Integer> replaced = new TreeMap<>();
    }

    private final CardCodes cards;
    private final Map<String, Server> servers = new TreeMap<>();
    /** 本次提交中服务器已拒绝的卡号 */
    private final Set<Integer> refused = new HashSet<>();
    /** 本次提交中已整包替换的卡包 */
    private final Set<Integer> packs = new HashSet<>();
    /** 当前服务器的替换 */
    private Map<Integer, Integer> replaced = new TreeMap<>();

    /** @param saved {@link #toString()} 的结果：重启应用后回到对局，发出的卡组须与服务器保存的一致 */
    public ServerCodes(CardCodes cards, String saved) {
        this.cards = cards;
        // 地址|最近提交时间|卡号=卡号,卡号=卡号;地址|...
        for (String entry : (saved == null ? "" : saved).split(";")) {
            String[] parts = entry.split("\\|", -1);
            if (parts.length != 3) {
                continue;
            }
            Server server = new Server();
            try {
                server.used = Long.parseLong(parts[1]);
            } catch (NumberFormatException e) {
                continue;
            }
            for (String pair : parts[2].split(",")) {
                String[] codes = pair.split("=", -1);
                if (codes.length != 2) {
                    continue;
                }
                try {
                    server.replaced.put(Integer.parseInt(codes[0]), Integer.parseInt(codes[1]));
                } catch (NumberFormatException ignored) {
                }
            }
            servers.put(parts[0], server);
        }
    }

    @Override
    public synchronized String toString() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Server> s : servers.entrySet()) {
            if (s.getValue().replaced.isEmpty()) {
                continue;
            }
            sb.append(sb.length() == 0 ? "" : ";").append(s.getKey()).append('|').append(s.getValue().used);
            char separator = '|';
            for (Map.Entry<Integer, Integer> e : s.getValue().replaced.entrySet()) {
                sb.append(separator).append(e.getKey()).append('=').append(e.getValue());
                separator = ',';
            }
        }
        return sb.toString();
    }

    /**
     * 玩家向该服务器提交卡组
     *
     * @param now 1970 年以来的秒数
     */
    public synchronized void begin(String address, long now) {
        refused.clear();
        packs.clear();
        for (Iterator<Server> it = servers.values().iterator(); it.hasNext(); ) {
            // 绝对值：设备时间往回调过时，记录的时间在将来
            if (Math.abs(now - it.next().used) > KEPT) {
                it.remove();
            }
        }
        Server server = servers.get(address);
        if (server == null) {
            server = new Server();
            servers.put(address, server);
        }
        server.used = now;
        replaced = server.replaced;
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
        // 卡组里也可能本来就有这个卡号
        again |= replace(code);
        if (!again) {
            return false;
        }
        for (int pack : cards.packs(code)) {
            if (packs.add(pack)) {
                replacePack(pack, cards.isTemporary(code));
            }
        }
        return true;
    }

    /**
     * 宣言卡名时服务器拒绝了 code、收下了 taken。只记这张卡，不涉及同卡包的其他卡；
     * 卡组正是以 code 发出时不记：一场比赛中发出的卡组必须不变。
     */
    public synchronized void declared(int code, int taken, List<Integer> deck) {
        if (toSend(deck).contains(code)) {
            return;
        }
        replaced.remove(taken);
        replaced.put(code, taken);
    }

    /**
     * 服务器一次只给出一张不认识的卡，但同一卡包的卡是一起转正的：其中一张不认识，其余的多半也不认识。
     * 实际认识的会再被逐张拒绝，逐张换回。
     */
    private void replacePack(int pack, boolean toOfficial) {
        for (Map.Entry<Integer, Integer> e : cards.inPack(pack, toOfficial).entrySet()) {
            int from = e.getKey(), to = e.getValue();
            if (refused.contains(from) || refused.contains(to)) {
                continue;
            }
            for (Iterator<Integer> it = replaced.values().iterator(); it.hasNext(); ) {
                if (it.next() == from) {
                    it.remove();
                }
            }
            replaced.put(from, to);
        }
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
