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
        assertEquals(A, one("declare", B));
        codes.ask("answering", "", NONE);
        chat("[Server]: 你的操作不符合规则。");
        assertEquals(DuelCodes.WAIT, one("declareAsked", QUESTION));
        assertEquals(B, one("timerConfirmed"));
        codes.ask("answering", "", NONE);
        codes.ask("wentOn", "", NONE);
        assertEquals("the same question again is the player's", 0, one("declareAsked", QUESTION));
        assertEquals("this server takes B", B, one("declare", B));
        codes.ask("wentOn", "", NONE);
        codes.ask("newDuel", "", NONE);
        assertEquals("in the next duel too", B, one("declare", B));
    }

    /** ygopro：计时，然后是 MSG_RETRY */
    @Test
    public void declaringOnYgopro() {
        codes.ask("deck", "s:1", new int[]{N});
        codes.ask("newDuel", "", NONE);
        assertEquals(0, one("declareAsked", QUESTION));
        assertEquals(A, one("declare", A));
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
        assertEquals(A, one("declare", B));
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
            assertEquals(A, one("declare", B));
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
        one("declare", B);
        assertEquals(B, one("declareRefused", 0));
        codes.ask("deck", "s:2", new int[]{N});
        String before = saved[0];
        codes.ask("newDuel", "", NONE);
        assertEquals(before, saved[0]);
        assertEquals(A, one("declare", B));
    }

    @Test
    public void afterADeckRefusalTheOfficialCodeIsDeclaredFirst() {
        codes.ask("deck", "s:1", new int[]{X});
        codes.ask("deckRefused", "", new int[]{X});
        codes.ask("newDuel", "", NONE);
        assertEquals("the same pack", B, one("declare", A));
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

    /** 经典界面做主机：规则见 HostCodesTest，这里只看经过入口后不变 */
    @Test
    public void theClassicHostTranslates() {
        assertArrayEquals(new int[]{B, N, Y}, codes.ask("inDuel", "", new int[]{A, N, X}));
        assertArrayEquals(new int[]{B, A}, codes.ask("sentAs", "", new int[]{A, N, Y}));
        assertArrayEquals(NONE, codes.ask("inDuel", "", NONE));
        // STOC_GAME_MSG、[B -> A]、MSG_SELECT_POSITION player code positions
        int[] sent = codes.ask("toClient", "", new int[]{1, 2, B, A, 19, 1, B & 0xFF, B >> 8 & 0xFF, B >> 16 & 0xFF, B >>> 24, 5});
        assertArrayEquals(new int[]{19, 1, A & 0xFF, A >> 8 & 0xFF, A >> 16 & 0xFF, A >>> 24, 5}, sent);
        assertArrayEquals("nothing to translate", NONE, codes.ask("toClient", "", new int[]{1, 2, B, A, 40, 0}));
        assertArrayEquals("no codes of its own", NONE,
                codes.ask("toClient", "", new int[]{1, 0, 19, 1, B & 0xFF, B >> 8 & 0xFF, B >> 16 & 0xFF, B >>> 24, 5}));
    }

    /** 经典界面作为客户端：对手的卡用了本机没有的卡号 */
    @Test
    public void anOpponentsCardIsShownByTheCodeHere() {
        int[] byA = {19, 1, A & 0xFF, A >> 8 & 0xFF, A >> 16 & 0xFF, A >>> 24, 5};
        int[] byB = {19, 1, B & 0xFF, B >> 8 & 0xFF, B >> 16 & 0xFF, B >>> 24, 5};
        assertArrayEquals("both are here", NONE, codes.ask("fromServer", "", byA));
        codes.ask("here", "", new int[]{B, Y});
        assertArrayEquals(byB, codes.ask("fromServer", "", byA));
        assertArrayEquals(NONE, codes.ask("fromServer", "", byB));
    }
}
