package cn.garymb.ygomobile.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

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
        chat("[Server]: 你的操作不符合规则。");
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
    }

    @Test
    public void withoutATimeLimitNothingWaits() {
        codes.ask("deck", "s:1", new int[]{N});
        assertEquals(0, one("declareAsked", UNTIMED_QUESTION));
        assertEquals(A, one("declare", B, 0));
        codes.ask("answering", "", NONE);
        assertEquals(B, one("declareRefused", 0));
    }

    private void chat(String message) {
        codes.ask("chat", "", message.chars().toArray());
    }

    /** 「マアト」用同一询问连问，其间旁观者说话或服务器有别的提示 */
    @Test
    public void otherChatIsNotARefusal() {
        codes.ask("deck", "s:1", new int[]{N});
        String before = saved[0];
        for (String message : new String[]{"你的操作不符合规则。", "[Server]: bob 加入了观战", "hello", ""}) {
            codes.ask("newDuel", "", NONE);
            assertEquals(0, one("declareAsked", QUESTION));
            assertEquals(A, one("declare", B, 0));
            codes.ask("answering", "", NONE);
            chat(message);
            assertEquals(message, 0, one("declareAsked", QUESTION));
            assertEquals(before, saved[0]);
        }
        for (String message : new String[]{"你的操作第2次不符合规则。若违规操作5次，将被请出房间。",
                "You have performed an illegal operation.", "貴方は不正行為を 2 回行っています。 "}) {
            assertTrue(message, DeclaredCard.isRefusal("[Server]: " + message));
        }
    }

    @Test
    public void anAnswerWithoutResultTeachesNothing() {
        codes.ask("deck", "s:1", new int[]{N});
        codes.ask("newDuel", "", NONE);
        one("declareAsked", QUESTION);
        one("declare", B, 0);
        assertEquals(B, one("declareRefused", 0));
        codes.ask("deck", "s:2", new int[]{N});
        String before = saved[0];
        codes.ask("newDuel", "", NONE);
        assertEquals(before, saved[0]);
        assertEquals(A, one("declare", B, 0));
    }

    @Test
    public void afterADeckRefusalTheOfficialCodeIsDeclaredFirst() {
        codes.ask("deck", "s:1", new int[]{X});
        codes.ask("deckRefused", "", new int[]{X});
        codes.ask("newDuel", "", NONE);
        assertEquals("the same pack", B, one("declare", A, 0));
    }

    @Test
    public void notReadyStopsTheResend() {
        codes.ask("deck", "s:1", new int[]{A});
        codes.ask("notReady", "", NONE);
        assertArrayEquals(NONE, codes.ask("deckRefused", "", new int[]{A}));
    }

    /** 新游戏 UI 与经典界面在两个进程里 */
    @Test
    public void bothScreensKeepEachOthersRecords() {
        ClassicCodes other = start();
        codes.ask("deck", "s:1", new int[]{N});
        other.ask("deck", "s:2", new int[]{A});
        other.ask("deckRefused", "", new int[]{A});
        codes.ask("deck", "s:1", new int[]{N});
        assertArrayEquals(new int[]{B}, codes.ask("deck", "s:2", new int[]{A}));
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

    /** 房主的席位；每个席位：张数、卡组 */
    private int[] decks(int... values) {
        return codes.ask("oneCodeEach", "", values);
    }

    /** 本机主持的对局：房主的卡组跟着客人用的卡号 */
    @Test
    public void theHostsDeckUsesTheCodeOfTheGuest() {
        assertArrayEquals("guest official", new int[]{N, B, B, B, N}, decks(0, 3, N, A, A, 2, B, N));
        assertArrayEquals("guest pre-release", new int[]{A, N, A}, decks(1, 2, A, N, 1, B));
        assertArrayEquals("each card by itself", new int[]{B, X, B, X}, decks(0, 2, A, Y, 2, B, X));
        assertArrayEquals("the guest does not use the card", new int[]{A, Y, N}, decks(0, 2, A, Y, 1, N));
        assertArrayEquals("one code already", new int[]{A, A}, decks(0, 1, A, 1, A));
        assertArrayEquals("no cards", NONE, decks(0, 0, 0));
    }

    @Test
    public void aDeckWithBothCodesCanBeChangedToo() {
        assertArrayEquals("the guest's own two", new int[]{N, B, B}, decks(0, 1, N, 2, A, B));
        assertArrayEquals("the host's own two", new int[]{B, B, N}, decks(0, 2, A, B, 1, N));
        assertArrayEquals("host watches", new int[]{A, A, A}, decks(-1, 2, A, B, 1, A));
    }

    /** 两位客人各用一个，设备可能只认识自己的那个：不换他们的 */
    @Test
    public void guestsWithDifferentCodesKeepTheirs() {
        assertArrayEquals("host watches", new int[]{A, B}, decks(-1, 1, A, 1, B));
        assertArrayEquals("tag", new int[]{B, A, B, N}, decks(0, 1, A, 1, A, 1, B, 1, N));
    }

    /** 本机主持的对局：引擎两个卡号都有，要用卡组里的那个 */
    @Test
    public void aRoomOnThisDeviceUsesTheCodeInTheDecks() {
        assertEquals("only the official code", B, one("inDuel", A, N, B, B));
        assertEquals("only the pre-release code", A, one("inDuel", B, N, A));
        assertEquals("both: as declared", A, one("inDuel", A, B, A));
        assertEquals("both: as declared", B, one("inDuel", B, B, A));
        assertEquals("neither", A, one("inDuel", A, N, X));
        assertEquals("empty decks", A, one("inDuel", A));
        assertEquals("a card with one code", N, one("inDuel", N, A, B));
    }
}
