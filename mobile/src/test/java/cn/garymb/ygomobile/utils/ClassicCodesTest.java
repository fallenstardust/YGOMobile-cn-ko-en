package cn.garymb.ygomobile.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Before;
import org.junit.Test;

import java.util.Map;
import java.util.TreeMap;

/** 按经典界面（gframe）的调用顺序。先行号 A、正式号 B；X、Y 是同一卡包的另一张卡；N 只有一个卡号 */
public class ClassicCodesTest {
    private static final int A = 101399001, B = 91448779, X = 101399002, Y = 27937428, N = 5000;
    private static final int[] NONE = {}, QUESTION = {1, 0, 0}, UNTIMED_QUESTION = {0, 0, 0};

    private final String[] saved = {null};
    private ClassicCodes codes;

    private ClassicCodes start() {
        Map<Integer, Integer> table = new TreeMap<>();
        table.put(A, B);
        table.put(X, Y);
        ClassicCodes result = new ClassicCodes(table, new DuelCodes.Store() {
            @Override
            public String load() {
                return saved[0];
            }

            @Override
            public void save(String codes) {
                saved[0] = codes;
            }
        });
        assertArrayEquals(new int[]{A, B, X, Y}, result.ask("table", "", NONE));
        result.ask("here", "", new int[]{A, B, X, Y});
        return result;
    }

    @Before
    public void setUp() {
        codes = start();
    }

    private int one(String request, int... values) {
        int[] result = codes.ask(request, "", values);
        assertEquals(request, 1, result.length);
        return result[0];
    }

    @Test
    public void aRefusedDeckGoesOutWithTheOtherCodes() {
        assertArrayEquals("no deck yet", NONE, codes.ask("deckRefused", "", new int[]{A}));
        assertArrayEquals(new int[]{A, N, X}, codes.ask("deck", "s:1", new int[]{A, N, X}));
        assertArrayEquals(new int[]{B, N, Y}, codes.ask("deckRefused", "", new int[]{A}));
        assertArrayEquals("nothing else to try", NONE, codes.ask("deckRefused", "", new int[]{N}));
        codes = start();
        assertArrayEquals("kept for the server", new int[]{B, N, Y}, codes.ask("deck", "s:1", new int[]{A, N, X}));
        assertArrayEquals("not for another", new int[]{A, N, X}, codes.ask("deck", "s:2", new int[]{A, N, X}));
    }

    @Test
    public void aCardThisClientDoesNotHaveIsNotSent() {
        codes.ask("here", "", new int[]{A, X});
        codes.ask("deck", "s:1", new int[]{A});
        assertArrayEquals(NONE, codes.ask("deckRefused", "", new int[]{A}));
    }

    /** srvpro：提示、重发询问，然后才是计时 */
    @Test
    public void declaringOnSrvpro() {
        codes.ask("deck", "s:1", new int[]{N});
        codes.ask("newDuel", "", NONE);
        assertEquals("a new question is the player's", 0, one("declareAsked", QUESTION));
        assertEquals(A, one("declare", B, 0));
        codes.ask("answering", "", NONE);
        codes.ask("notice", "", NONE);
        assertEquals(DuelCodes.WAIT, one("declareAsked", QUESTION));
        assertEquals(B, one("timerConfirmed"));
        codes.ask("answering", "", NONE);
        codes.ask("wentOn", "", NONE);
        assertEquals("the same question again is the player's", 0, one("declareAsked", QUESTION));
        assertEquals("this server takes B", B, one("declare", B, 0));
        codes.ask("wentOn", "", NONE);
        codes.ask("newDuel", "", NONE);
        assertEquals("in the next duel too", B, one("declare", B, 0));
    }

    /** ygopro：计时，然后是 MSG_RETRY */
    @Test
    public void declaringOnYgopro() {
        codes.ask("deck", "s:1", new int[]{N});
        codes.ask("newDuel", "", NONE);
        assertEquals(0, one("declareAsked", QUESTION));
        assertEquals(A, one("declare", A, 0));
        codes.ask("answering", "", NONE);
        assertEquals(0, one("timerConfirmed"));
        assertEquals(B, one("declareRefused", 1));
        codes.ask("answering", "", NONE);
        assertEquals("both refused", 0, one("declareRefused", 1));

        assertEquals(0, one("declareAsked", UNTIMED_QUESTION));
        assertEquals("no time limit", B, one("declare", B, 0) == A ? one("declareRefused", 0) : B);
    }

    @Test
    public void aPuzzleRunsOnThisClientsCards() {
        codes.ask("deck", "s:1", new int[]{N});
        codes.ask("newDuel", "", NONE);
        String before = saved[0];
        assertEquals(B, one("declare", A, 1));
        assertEquals(A, one("declareRefused", 0));
        codes.ask("wentOn", "", NONE);
        assertEquals("nothing learned about a server", before, saved[0]);
    }
}
