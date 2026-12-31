package cn.garymb.ygomobile.utils;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 宣言卡名时发给服务器的卡号。玩家看到的是一张卡，但只有其中一个卡号的服务器会拒绝另一个。
 * 本机还有先行卡时服务器多半也有（先行卡从两边同时移除），故先发先行号，被拒绝后再发正式号。
 * 规则与 MDPro3 的 DeclaredCard 相同。不依赖 Android，可单独测试。
 */
public final class DeclaredCard {

    /** 服务器拒绝了 refused，收下了同一张卡的 taken */
    public interface Learned {
        void learned(int refused, int taken);
    }

    private final CardCodes cards;
    private final Learned learned;
    /** 本次询问中已被拒绝的卡号 */
    private final Set<Integer> refused = new HashSet<>();
    /** 最近发出的卡号，0 为没有 */
    private int last;
    private byte[] question;
    private boolean notice;
    /** 本局被拒绝后得知服务器收哪一种卡号：正式号为 true，未知为 null */
    private Boolean official;
    /** 最近一次应答之后是否已确认过计时 */
    private boolean timerConfirmed;
    /** 等计时确认后才发的卡号，0 为没有 */
    private int waiting;

    public DeclaredCard(CardCodes cards, Learned learned) {
        this.cards = cards;
        this.learned = learned;
    }

    /** @param officialFirst 已知对方使用正式号 */
    public synchronized int toSend(int code, boolean officialFirst) {
        List<Integer> codes = cards.here(code);
        if (official != null ? official : officialFirst) {
            Collections.reverse(codes);
        }
        last = codes.isEmpty() ? code : codes.get(0);
        for (int c : codes) {
            if (!refused.contains(c)) {
                last = c;
                break;
            }
        }
        notice = false;
        return last;
    }

    /** 应答被拒绝：返回可改发的同一张卡的另一个卡号，没有则为 0 */
    public synchronized int refused() {
        if (last == 0) {
            return 0;
        }
        refused.add(last);
        int next = 0;
        for (int c : cards.here(last)) {
            if (!refused.contains(c)) {
                next = c;
                break;
            }
        }
        last = next;
        if (next != 0) {
            official = !cards.isTemporary(next);
        }
        notice = false;
        return next;
    }

    /**
     * 自动改发 code 之前。限时的对局中，服务器丢弃确认计时之前收到的应答；srvpro 重发的询问先于计时到达，
     * 此时先不发，等 {@link #timerConfirmed()}。
     *
     * @return 现在就发的卡号；须等待时为 0
     */
    public synchronized int whenServerListens(int code, boolean timed) {
        waiting = timed && !timerConfirmed ? code : 0;
        return waiting == 0 ? code : 0;
    }

    /** 已向服务器确认计时：返回等待中的卡号，没有则为 0 */
    public synchronized int timerConfirmed() {
        timerConfirmed = true;
        int code = waiting;
        waiting = 0;
        return code;
    }

    /** 即将发出应答（不限于宣言）：服务器收下或拒绝后都会重新计时 */
    public synchronized void answering() {
        timerConfirmed = false;
        waiting = 0;
    }

    /** srvpro 拒绝应答时的提示，各语言（data/i18n.json 的 retry_not_counted、retry_part1） */
    private static final String[] REFUSALS = {
            "You have performed an illegal operation",
            "Tu operación es ilegal",
            "你的操作不符合规则", "你的操作第",
            "당신은 불법적인 조작을 시도했습니다",
            "貴方は一度、不正行為を行っています", "貴方は不正行為を ",
    };

    /** 聊天是否为 srvpro 拒绝应答的提示。不能只看聊天的类型：服务器的其他提示与旁观者的发言类型相同 */
    public static boolean isRefusal(String chat) {
        String prefix = "[Server]: ";
        if (chat == null || !chat.startsWith(prefix)) {
            return false;
        }
        for (String refusal : REFUSALS) {
            if (chat.startsWith(refusal, prefix.length())) {
                return true;
            }
        }
        return false;
    }

    /** 收到服务器拒绝应答的提示，见 {@link #isRefusal} */
    public synchronized void notice() {
        notice = true;
    }

    /**
     * 收到宣言询问。srvpro 不转发拒绝，而是发一条聊天提示并重发同一询问；没有提示的同一询问是新的一次：
     * 「マアト」用同一询问连问三个卡名。
     *
     * @return 同 {@link #refused()}：应直接改发的卡号；为 0 时由玩家选择
     */
    public synchronized int asked(byte[] message) {
        if (last != 0 && notice && question != null && Arrays.equals(question, message)) {
            return refused();
        }
        clear();
        question = message;
        return 0;
    }

    /** 决斗继续进行：最近一次应答已被收下 */
    public synchronized void clear() {
        if (last != 0 && learned != null) {
            for (int code : refused) {
                if (cards.canBe(code, last)) {
                    learned.learned(code, last);
                }
            }
        }
        refused.clear();
        last = 0;
        question = null;
        notice = false;
        waiting = 0;
    }
}
