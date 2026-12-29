package cn.garymb.ygomobile.utils;

import java.util.ArrayList;
import java.util.List;

/**
 * 联机对局中发给服务器的卡号：卡组（{@link ServerCodes}）与宣言（{@link DeclaredCard}）。
 * 新游戏 UI 与经典界面共用。不依赖 Android，可单独测试。
 */
public final class DuelCodes {

    /** 已决定改发，但要等确认计时后才发 */
    public static final int WAIT = -1;

    /** 各服务器记录的存取，见 {@link ServerCodes#toString()} */
    public interface Store {
        String load();

        void save(String codes);
    }

    /** 本机卡库对应的对照，卡库更新后会变 */
    public interface Cards {
        CardCodes get();
    }

    private final Cards cards;
    private final Store store;
    private ServerCodes server;
    /** 最近提交的卡组，卡号为玩家卡组里的原样 */
    private List<Integer> deck;
    /** 每局一份 */
    private DeclaredCard declared;
    /** 本次宣言由本机引擎处理，见 {@link #declare} */
    private boolean local;

    public DuelCodes(Cards cards, Store store) {
        this.cards = cards;
        this.store = store;
    }

    /**
     * 玩家向该服务器提交卡组
     *
     * @param now 1970 年以来的秒数
     * @return 要发出的卡组，顺序不变
     */
    public synchronized List<Integer> deck(String address, long now, List<Integer> codes) {
        // 每次重新读取：两种对局界面在不同进程里，另一个可能已写入新的记录；对照表也可能更新过
        server = new ServerCodes(cards.get(), store.load());
        server.begin(address, now);
        // 重启应用后回到对局时，发出的卡组须与服务器保存的一致；下次提交卡组也用得上
        store.save(server.toString());
        deck = new ArrayList<>(codes);
        return server.toSend(deck);
    }

    /** 服务器不认识卡组中的 code：返回换号后应重发的卡组，没有可换的则为 null */
    public synchronized List<Integer> deckRefused(int code) {
        if (deck == null) {
            return null;
        }
        boolean again = server.refused(code);
        store.save(server.toString());
        return again ? server.toSend(deck) : null;
    }

    /** 玩家取消了准备：之后才到的拒绝不再自动重发，否则又变回已准备 */
    public synchronized void notReady() {
        deck = null;
    }

    /** 一局开始或结束：可能换了服务器，尚无结果的宣言不算被收下 */
    public synchronized void newDuel() {
        declared = null;
    }

    private DeclaredCard declared() {
        if (declared == null) {
            declared = new DeclaredCard(cards.get(), this::learned);
        }
        return declared;
    }

    private void learned(int refused, int taken) {
        if (local || deck == null) {
            return;
        }
        server.declared(refused, taken, deck);
        store.save(server.toString());
    }

    /** 该服务器是否拒绝过这张卡（或同卡包的卡）的先行号 */
    private boolean serverTakesOfficial(int code) {
        if (server == null) {
            return false;
        }
        CardCodes codes = cards.get();
        List<Integer> here = codes.here(code);
        List<Integer> sent = server.toSend(here);
        for (int i = 0; i < here.size(); i++) {
            if (codes.isTemporary(here.get(i)) && !codes.isTemporary(sent.get(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 玩家宣言了这张卡
     *
     * @param local 残局、人机与纯单人：在本机引擎中进行，两个卡号都有，用的是正式号
     * @return 要发出的卡号
     */
    public synchronized int declare(int code, boolean local) {
        this.local = local;
        return declared().toSend(code, local || serverTakesOfficial(code));
    }

    /**
     * 收到 MSG_RETRY
     *
     * @param timed 对局限时
     * @return 要改发的卡号；{@link #WAIT} 为稍后由 {@link #timerConfirmed()} 给出；0 为由玩家重选
     */
    public synchronized int declareRefused(boolean timed) {
        return again(declared().refused(), timed);
    }

    /** 收到宣言卡片的询问，返回值同上 */
    public synchronized int declareAsked(byte[] question, boolean timed) {
        return again(declared().asked(question), timed);
    }

    private int again(int code, boolean timed) {
        if (code == 0) {
            return 0;
        }
        int now = declared().whenServerListens(code, timed);
        return now == 0 ? WAIT : now;
    }

    /** 收到聊天 */
    public synchronized void chat(String message) {
        if (DeclaredCard.isRefusal(message)) {
            declared().notice();
        }
    }

    /** 即将发出应答（不限于宣言） */
    public synchronized void answering() {
        declared().answering();
    }

    /** 已向服务器确认计时：返回现在要发的卡号，没有则为 0 */
    public synchronized int timerConfirmed() {
        return declared().timerConfirmed();
    }

    /** 决斗继续进行：最近一次宣言已被收下 */
    public synchronized void wentOn() {
        declared().clear();
    }
}
