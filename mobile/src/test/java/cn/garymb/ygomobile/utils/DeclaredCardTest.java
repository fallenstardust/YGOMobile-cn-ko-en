package cn.garymb.ygomobile.utils;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 先行号 A、正式号 B；X、Y 是同一卡包的另一张卡；N 只有一个卡号 */
public class DeclaredCardTest {
    private static final int A = 101399001, B = 91448779, X = 101399002, Y = 27937428, N = 5000;
    private static final byte[] QUESTION = {1, 2}, ANOTHER = {1, 3};

    private static CardCodes client(Integer... cards) {
        Map<Integer, Integer> table = new HashMap<>();
        table.put(A, B);
        table.put(X, Y);
        Set<Integer> have = new HashSet<>(Arrays.asList(cards));
        return new CardCodes(table, have::contains);
    }

    /** 同「マアト」用同一询问连问三次，玩家每次都选这张卡：{ 询问玩家的次数, 服务器拒绝的次数 } */
    private static int[] threeNames(boolean srvpro, List<Integer> server) {
        DeclaredCard card = new DeclaredCard(client(A, B, N), null);
        int asked = 0, refusals = 0;
        for (int name = 0; name < 3; name++) {
            int answer = card.asked(QUESTION);
            assertEquals("a new question is the player's", 0, answer);
            while (true) {
                if (answer == 0) {
                    if (++asked > 5) {
                        return new int[]{asked, refusals};
                    }
                    answer = card.toSend(B, false);
                }
                if (server.contains(answer)) {
                    break;
                }
                refusals++;
                if (srvpro) {
                    card.notice();
                    answer = card.asked(QUESTION);
                } else {
                    answer = card.refused();
                    if (answer == 0) {
                        card.asked(QUESTION);
                    }
                }
            }
        }
        return new int[]{asked, refusals};
    }

    @Test
    public void threeNamesByOneQuestion() {
        for (boolean srvpro : new boolean[]{false, true}) {
            assertEquals("[3, 0]", Arrays.toString(threeNames(srvpro, Arrays.asList(A))));
            assertEquals("[3, 1]", Arrays.toString(threeNames(srvpro, Arrays.asList(B))));
            assertEquals("[3, 0]", Arrays.toString(threeNames(srvpro, Arrays.asList(A, B))));
        }
        assertEquals("[6, 10]", Arrays.toString(threeNames(false, Arrays.asList(N))));
        assertEquals("[6, 6]", Arrays.toString(threeNames(true, Arrays.asList(N))));
    }

    @Test
    public void whichCodeGoesFirst() {
        assertEquals(A, new DeclaredCard(client(A, B), null).toSend(B, false));
        assertEquals(B, new DeclaredCard(client(A, B), null).toSend(A, true));
        assertEquals(B, new DeclaredCard(client(B), null).toSend(B, false));
        assertEquals(A, new DeclaredCard(client(A), null).toSend(A, true));
        assertEquals(N, new DeclaredCard(client(A, B, N), null).toSend(N, false));
    }

    @Test
    public void onlyTheSameQuestionAfterANoticeIsARefusal() {
        DeclaredCard card = new DeclaredCard(client(A, B, N), null);
        card.asked(QUESTION);
        card.toSend(B, false);
        assertEquals("no notice", 0, card.asked(QUESTION));
        card.toSend(B, false);
        card.notice();
        assertEquals("another question", 0, card.asked(ANOTHER));
        card.toSend(B, false);
        card.notice();
        assertEquals(B, card.asked(ANOTHER));
        assertEquals("both refused", 0, card.refused());
        assertEquals("nothing sent", 0, new DeclaredCard(client(A, B), null).refused());
    }

    /** srvpro 重发的询问先于计时到达，直接开服的 ygopro 则是计时先到 */
    @Test
    public void theOtherCodeWaitsForTheTimer() {
        for (boolean timerFirst : new boolean[]{false, true}) {
            DeclaredCard card = new DeclaredCard(client(A, B), null);
            card.timerConfirmed();
            card.asked(QUESTION);
            card.toSend(B, false);
            card.answering();
            if (timerFirst) {
                assertEquals("nothing waits", 0, card.timerConfirmed());
            }
            card.notice();
            int code = card.asked(QUESTION);
            assertEquals(B, code);
            assertEquals(timerFirst ? B : 0, card.whenServerListens(code, true));
            assertEquals(timerFirst ? 0 : B, card.timerConfirmed());
            assertEquals("sent once", 0, card.timerConfirmed());
        }
        DeclaredCard card = new DeclaredCard(client(A, B), null);
        card.answering();
        assertEquals("no time limit", B, card.whenServerListens(B, false));
        assertEquals(0, card.whenServerListens(B, true));
        card.clear();
        assertEquals("the duel went on", 0, card.timerConfirmed());
    }

    @Test
    public void whatARefusalTaughtIsKeptForTheServer() {
        for (boolean inDeck : new boolean[]{false, true}) {
            ServerCodes kept = new ServerCodes(client(A, B, X, Y, N), "");
            kept.begin("s", 0);
            List<Integer> deck = inDeck ? Arrays.asList(A) : Arrays.asList(X, N);
            DeclaredCard card = new DeclaredCard(client(A, B, X, Y, N), (no, yes) -> kept.declared(no, yes, deck));
            card.asked(QUESTION);
            card.toSend(B, false);
            card.refused();
            assertEquals("not before the other code is taken", "", kept.toString());
            card.clear();
            assertEquals("X of the same pack stays", inDeck ? "" : "s|0|" + A + "=" + B, kept.toString());
        }
    }
}
