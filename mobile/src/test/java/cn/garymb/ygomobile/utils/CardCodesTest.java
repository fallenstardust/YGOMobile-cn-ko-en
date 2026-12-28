package cn.garymb.ygomobile.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** 先行号 A（以及更早的 A2）、正式号 B；X、Y 是另一张卡；N 只有一个卡号 */
public class CardCodesTest {
    private static final int A = 101399001, A2 = 101399101, B = 91448779, X = 101399002, Y = 27937428, N = 5000;
    private static final Map<Integer, Integer> TABLE = new HashMap<>();

    static {
        TABLE.put(A, B);
        TABLE.put(A2, B);
        TABLE.put(X, Y);
    }

    private static CardCodes client(Integer... cards) {
        Set<Integer> have = new HashSet<>(Arrays.asList(cards));
        return new CardCodes(TABLE, have::contains);
    }

    private int refusals;

    /** 提交卡组；被拒绝就换号重发。返回服务器收下的卡组，换不了时为 null */
    private List<Integer> ready(ServerCodes codes, String server, List<Integer> deck, Set<Integer> known) {
        codes.begin(server);
        for (refusals = 0; refusals < 100; ) {
            List<Integer> sent = codes.toSend(deck);
            int unknown = 0;
            for (int code : sent) {
                if (!known.contains(code)) {
                    unknown = code;
                }
            }
            if (unknown == 0) {
                return sent;
            }
            refusals++;
            if (!codes.refused(unknown)) {
                return null;
            }
        }
        throw new AssertionError("never ends");
    }

    private static Set<Integer> set(Integer... codes) {
        return new HashSet<>(Arrays.asList(codes));
    }

    @Test
    public void knownKeepsWhatIsHere() {
        assertEquals(A, client(A, B).known(A));
        assertEquals(B, client(A, B).known(B));
        assertEquals("only the official card is here", B, client(B).known(A));
        assertEquals("only the pre-release card is here", A, client(A).known(B));
        assertEquals("neither is here", A, client(N).known(A));
        assertEquals(777, client(A, B).known(777));
    }

    @Test
    public void bothIsOneCardByTwoCodes() {
        assertEquals(Collections.singletonMap(A, B), client(A, B, X).both());
        assertEquals(0, client(A).other(A));
        assertEquals(A2, client(A2).other(A));
        assertEquals(0, client(A, B, N).other(N));
    }

    @Test
    public void refusedDeckGoesOutWithTheOtherCode() {
        CardCodes both = client(A, B, X, Y, N);
        ServerCodes codes = new ServerCodes(both, null);
        List<Integer> deck = Arrays.asList(A, X, N);
        Set<Integer> known = set(B, Y, N);
        assertEquals(Arrays.asList(B, Y, N), ready(codes, "s:1", deck, known));
        assertEquals(2, refusals);
        assertEquals(Arrays.asList(B, Y, N), ready(codes, "s:1", deck, known));
        assertEquals("not refused again", 0, refusals);

        ServerCodes restarted = new ServerCodes(both, codes.toString());
        assertEquals(Arrays.asList(B, Y, N), ready(restarted, "s:1", deck, known));
        assertEquals("nor after a new start", 0, refusals);
        assertEquals("another server gets the deck as it is", deck, ready(restarted, "t:1", deck, set(A, X, N)));
        assertEquals(0, refusals);
    }

    @Test
    public void refusedForGood() {
        assertNull(ready(new ServerCodes(client(A, B), ""), "s", Collections.singletonList(A), set(N)));
        assertEquals("each code once", 2, refusals);
        assertNull("B is not here", ready(new ServerCodes(client(A), ""), "s", Collections.singletonList(A), set(B)));
        assertNull(ready(new ServerCodes(client(A, B, N), ""), "s", Collections.singletonList(777), set(N)));
        assertEquals(1, refusals);
    }

    @Test
    public void serverChanged() {
        ServerCodes codes = new ServerCodes(client(A, B), "");
        assertEquals(Collections.singletonList(A), ready(codes, "s", Collections.singletonList(B), set(A)));
        assertEquals(Collections.singletonList(B), ready(codes, "s", Collections.singletonList(B), set(B)));
        assertEquals("", codes.toString());
    }

    /** 一张卡有过两个先行号：服务器原先认识 A2，现在只认识 A */
    @Test
    public void serverChangedToTheOtherTemporaryCode() {
        ServerCodes codes = new ServerCodes(client(A, A2, B), "s|" + B + "=" + A2 + "," + A + "=" + B);
        assertEquals(Arrays.asList(A, A), ready(codes, "s", Arrays.asList(B, A), set(A)));
    }

    @Test
    public void savedJunkIsNothing() {
        for (String junk : new String[]{null, "", "x", "a|b", "s|1=", "s|=2,3", "s|1=2=3", "|"}) {
            assertEquals(junk, "", new ServerCodes(client(A, B), junk).toString());
        }
    }

    /** 任意卡组、本机卡库、服务器卡库与旧记录：总会结束；换号后能被接受时一定被接受，且仍是同一张卡 */
    @Test
    public void anyCase() {
        Random random = new Random(20261228);
        List<Integer> all = Arrays.asList(A, A2, B, X, Y, N);
        int taken = 0;
        for (int i = 0; i < 100000; i++) {
            Set<Integer> cards = some(random, all);
            CardCodes client = new CardCodes(TABLE, cards::contains);
            StringBuilder saved = new StringBuilder("s|");
            for (int k = random.nextInt(4); k > 0; k--) {
                saved.append(all.get(random.nextInt(6))).append('=').append(all.get(random.nextInt(6))).append(',');
            }
            ServerCodes codes = new ServerCodes(client, saved.toString());
            List<Integer> deck = new ArrayList<>();
            for (int k = random.nextInt(4); k >= 0; k--) {
                deck.add(all.get(random.nextInt(6)));
            }
            for (int visit = 0; visit < 2; visit++) {
                Set<Integer> known = some(random, all);
                List<Integer> sent = ready(codes, "s", deck, known);
                boolean can = true;
                for (int code : deck) {
                    int other = client.other(code);
                    can &= known.contains(code) || other != 0 && known.contains(other);
                }
                if (can) {
                    assertNotNull("case " + i + "." + visit + ": deck " + deck + " client " + cards + " server " + known
                            + " saved " + saved + " now " + codes, sent);
                }
                if (sent == null) {
                    continue;
                }
                taken++;
                for (int k = 0; k < deck.size(); k++) {
                    assertEquals(name(deck.get(k)), name(sent.get(k)));
                }
                assertEquals(sent, ready(codes, "s", deck, known));
                assertEquals(0, refusals);
            }
        }
        assertTrue(taken > 10000);
    }

    private static int name(int code) {
        Integer official = TABLE.get(code);
        return official == null ? code : official;
    }

    private static Set<Integer> some(Random random, List<Integer> all) {
        int percent = random.nextInt(101);
        Set<Integer> result = new HashSet<>();
        for (int code : all) {
            if (random.nextInt(100) < percent) {
                result.add(code);
            }
        }
        return result;
    }

    /** 内置对照表：两列等长、先行号不重复；曾经写反的两张 M∀LICE */
    @Test
    public void builtInTable() {
        int[] temporary = ComparisonTableUtil.oldIDsArray, official = ComparisonTableUtil.newIDsArray;
        assertEquals(temporary.length, official.length);
        Map<Integer, Integer> table = new HashMap<>();
        for (int i = 0; i < temporary.length; i++) {
            assertFalse("twice: " + temporary[i], table.containsKey(temporary[i]));
            table.put(temporary[i], official[i]);
        }
        assertEquals("M∀LICE＜Q＞RED RANSOM", 68059897, (int) table.get(100223018));
        assertEquals("M∀LICE＜Q＞HEARTS OF CRYPTER", 21848500, (int) table.get(100223020));
    }
}
