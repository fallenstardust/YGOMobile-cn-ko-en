package cn.garymb.ygomobile.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 本机做主机：对局里只有 B，卡组里用 A 的客户端看到的是 A。先行号 A（以及更早的 A2）、正式号 B；N 只有一个卡号。
 * 消息的布局照 ocgcore 的 write_buffer 逐种拼出。
 */
public class HostCodesTest {
    private static final int A = 101399001, A2 = 101399101, B = 91448779, N = 5000;
    private static final Map<Integer, Integer> TABLE = new HashMap<>();

    static {
        TABLE.put(A, B);
        TABLE.put(A2, B);
    }

    private static CardCodes host(Integer... cards) {
        Set<Integer> have = new HashSet<>(Arrays.asList(cards));
        return new CardCodes(TABLE, have::contains);
    }

    private static final CardCodes HOST = host(A, A2, B, N);
    private static final Map<Integer, Integer> SENT_A = Collections.singletonMap(B, A);

    /** 拼一条消息，同时拼出用 A 的客户端应收到的 */
    private static final class Message {
        final ByteArrayOutputStream inDuel = new ByteArrayOutputStream(), seen = new ByteArrayOutputStream();

        Message(int type) {
            u8(type);
        }

        Message u8(int... values) {
            for (int value : values) {
                inDuel.write(value);
                seen.write(value);
            }
            return this;
        }

        private static void write(ByteArrayOutputStream out, int value) {
            for (int i = 0; i < 4; i++) {
                out.write(value >>> i * 8);
            }
        }

        private Message pair(int before, int after) {
            write(inDuel, before);
            write(seen, after);
            return this;
        }

        /** 卡号：B 应换成 A，最高位与别的卡不变 */
        Message code() {
            return pair(B, A);
        }

        Message faceUp() {
            return pair(B | 0x80000000, A | 0x80000000);
        }

        Message other() {
            return pair(N, N);
        }

        /** 卡片的文本 */
        Message text(int n) {
            return pair(B * 16 + n, A * 16 + n);
        }

        /** 不是卡号的数，恰好与 B 相等：不得改动 */
        Message place() {
            return pair(B, B);
        }

        void check() {
            byte[] payload = inDuel.toByteArray(), before = payload.clone();
            byte[] sent = HostCodes.toClient(HostCodes.STOC_GAME_MSG, payload, SENT_A, HOST);
            assertArrayEquals("message " + (payload[0] & 0xFF), seen.toByteArray(), sent);
            assertArrayEquals("as a client that has only A", seen.toByteArray(), HostCodes.fromServer(payload, SENT_A));
            assertSame("a client that lacks nothing", payload, HostCodes.fromServer(payload, HostCodes.NONE));
            assertArrayEquals("the packet itself is for others too", before, payload);
            assertSame("a client without codes of its own", payload,
                    HostCodes.toClient(HostCodes.STOC_GAME_MSG, payload, HostCodes.NONE, HOST));
            // 截断的消息不得越界
            for (int length = 0; length < payload.length; length++) {
                HostCodes.toClient(HostCodes.STOC_GAME_MSG, Arrays.copyOf(payload, length), SENT_A, HOST);
                HostCodes.fromServer(Arrays.copyOf(payload, length), SENT_A);
            }
        }
    }

    private static Message message(int type) {
        return new Message(type);
    }

    @Test
    public void questions() {
        message(10).u8(0, 2).code().u8(0, 4, 0).text(1).faceUp().u8(0, 4, 1).text(0)
                .u8(2).code().u8(0, 4, 0, 1).other().u8(0, 4, 1, 0).u8(1, 1).check();
        message(11).u8(0).u8(1).code().u8(0, 2, 0).u8(0).u8(2).other().u8(0, 4, 0).code().u8(0, 4, 1)
                .u8(1).code().u8(0, 2, 1).u8(1).code().u8(0, 2, 2).u8(2).code().u8(0, 2, 0).text(3).other().u8(0, 2, 1).text(0)
                .u8(1, 1, 0).check();
        message(12).u8(0).code().place().text(2).check();
        message(13).u8(0).text(4).check();
        message(14).u8(0, 3).text(0).text(15).place().check();
        message(15).u8(0, 0, 1, 1, 2).code().place().other().place().check();
        message(20).u8(0, 0, 1, 2, 2).code().u8(0, 4, 0, 1).code().u8(0, 4, 1, 1).check();
        message(16).u8(0, 2, 0).place().place().u8(0, 1).code().place().text(1).u8(0, 0).other().place().text(0).check();
        message(17).u8(0, 2).code().u8(0, 4, 0).other().u8(0, 4, 1).check();
        message(25).u8(0, 2).code().u8(0, 1, 0).code().u8(0, 1, 1).check();
        message(18).u8(0, 1).place().check();
        message(24).u8(0, 1).place().check();
        message(19).u8(0).code().u8(5).check();
        message(22).u8(0, 1, 0, 2, 0, 2).code().u8(0, 4, 0, 1, 0).code().u8(0, 4, 1, 2, 0).check();
        message(23).u8(0, 0).place().u8(1, 2).u8(1).code().u8(0, 4, 0).place().u8(2).code().u8(0, 4, 1).place().other().u8(0, 4, 2).place().check();
        message(26).u8(0, 1, 0, 1, 1).u8(2).code().place().other().place().u8(1).code().place().check();
        message(143).u8(0, 1).place().check();
    }

    @Test
    public void whatHappens() {
        message(30).u8(0, 2).code().u8(0, 1, 0).other().u8(0, 1, 1).check();
        message(42).u8(0, 1).code().u8(0, 64, 0).check();
        message(31).u8(0, 0, 2).code().u8(0, 2, 0).code().u8(0, 2, 1).check();
        message(33).u8(0, 2).code().other().check();
        message(39).u8(0, 2).faceUp().code().check();
        message(90).u8(0, 3).code().faceUp().other().check();
        message(38).u8(0, 0).code().check();
        message(36).u8(4, 1).place().place().check();
        message(50).code().place().place().place().check();
        message(53).code().u8(0, 4, 0, 1, 4).check();
        message(54).code().place().check();
        message(55).code().place().code().place().check();
        message(60).code().place().check();
        message(62).code().place().check();
        message(64).code().place().check();
        message(70).code().place().u8(0, 4, 0).text(1).u8(1).check();
        message(81).u8(0, 1).place().check();
        message(83).u8(1).place().check();
        message(91).u8(0).place().check();
        message(110).place().place().check();
        message(120).place().code().check();
        message(170).code().check();
        message(161).u8(0, 30, 2, 0, 2).code().code().other().faceUp().code().check();
    }

    @Test
    public void hints() {
        for (int type : new int[]{1, 2, 3, 4}) {
            message(2).u8(type, 0).text(2).check();
        }
        for (int type : new int[]{3, 5, 8, 10}) {
            message(2).u8(type, 0).code().check();
        }
        for (int type : new int[]{6, 7, 9, 11}) {
            message(2).u8(type, 0).place().check();
        }
        message(160).place().u8(2).code().check();
        message(160).place().u8(6).text(1).check();
        message(160).place().u8(7).text(1).check();
        message(160).place().u8(1).place().check();
        message(165).u8(0, 6).text(1).check();
        message(165).u8(0, 7).text(1).check();
        message(165).u8(0, 1).place().check();
    }

    private static Message u32(Message m, int value) {
        return m.pair(value, value);
    }

    @Test
    public void theStateOfCards() {
        // CODE POSITION ALIAS ATTACK TARGET_CARD OVERLAY_CARD COUNTERS
        int flags = 0x1 | 0x2 | 0x4 | 0x100 | 0x8000 | 0x10000 | 0x20000;
        Message m = message(6).u8(0, 4);
        u32(m, 4);
        u32(m, 8 + 4 * 4 + 12 + 12 + 8);
        u32(m, flags).code().place().code().place();
        u32(m, 2).place().place();
        u32(m, 2).code().other();
        u32(m, 1).place();
        u32(m, 12);
        u32(m, 0x1).code();
        u32(m, 12);
        u32(m, 0x100).place();
        m.check();
        m = message(7).u8(0, 4, 0);
        u32(m, 16);
        u32(m, 0x5).code().code().check();
    }

    @Test
    public void theFieldAfterAReconnection() {
        Message m = message(162).u8(5);
        for (int player = 0; player < 2; player++) {
            m.place().u8(1, 1, 0, 0, 0, 0, 0, 1, 5, 2, 0).u8(1, 10, 0, 0, 0, 0, 0, 0, 1, 5).u8(35, 5, 0, 0, 0, 0);
        }
        m.u8(2).code().place().u8(0, 4, 0).text(1).other().place().u8(0, 4, 1).text(0).check();
    }

    @Test
    public void aRefusedDeckNamesTheCardAsTheClientKnowsIt() {
        Message m = new Message(2).u8(0, 0, 0);
        m.pair(4 << 28 | B, 4 << 28 | A);
        assertArrayEquals(m.seen.toByteArray(), HostCodes.toClient(HostCodes.STOC_ERROR_MSG, m.inDuel.toByteArray(), SENT_A, HOST));
        byte[] side = new Message(3).u8(0, 0, 0).place().inDuel.toByteArray();
        assertSame("another error", side, HostCodes.toClient(HostCodes.STOC_ERROR_MSG, side, SENT_A, HOST));
        byte[] chat = {10, 0, 65, 0};
        assertSame("other packets", chat, HostCodes.toClient(0x19, chat, SENT_A, HOST));
        assertEquals(null, HostCodes.toClient(0x3, null, SENT_A, HOST));
    }

    private static final int IS_CODE = 0x40000100, OR = 0x40000005, NOT = 0x40000007, IS_TYPE = 0x40000102;

    private static byte[] announce(int... opcodes) {
        Message m = message(142).u8(0, opcodes.length);
        for (int opcode : opcodes) {
            u32(m, opcode);
        }
        return m.inDuel.toByteArray();
    }

    /** 只有 A 的客户端也要能选到这张卡；观战者以外的客户端都一样 */
    @Test
    public void aCardThatMayBeDeclaredIsNamedByAllItsCodes() {
        for (Map<Integer, Integer> sentAs : Arrays.asList(SENT_A, HostCodes.NONE)) {
            assertArrayEquals(announce(B, IS_CODE, A, IS_CODE, OR, A2, IS_CODE, OR, NOT),
                    HostCodes.toClient(1, announce(B, IS_CODE, NOT), sentAs, HOST));
            assertArrayEquals(announce(N, IS_CODE, B, IS_CODE, A, IS_CODE, OR, A2, IS_CODE, OR, OR),
                    HostCodes.toClient(1, announce(N, IS_CODE, B, IS_CODE, OR), sentAs, HOST));
            byte[] types = announce(1, IS_TYPE);
            assertSame("nothing to add", types, HostCodes.toClient(1, types, sentAs, HOST));
        }
        int[] full = new int[254];
        Arrays.fill(full, IS_TYPE);
        full[0] = B;
        full[1] = IS_CODE;
        byte[] packet = announce(full);
        assertSame("no room", packet, HostCodes.toClient(1, packet, SENT_A, HOST));
        for (int length = 0; length < 11; length++) {
            HostCodes.toClient(1, Arrays.copyOf(announce(B, IS_CODE), length), SENT_A, HOST);
        }
    }

    /** 宣言的询问是条件，不是要显示的卡 */
    @Test
    public void aQuestionKeepsItsCodes() {
        byte[] question = announce(B, IS_CODE);
        assertSame(question, HostCodes.fromServer(question, SENT_A));
    }

    /** 选择卡片的提示既可能是卡号，也可能是某张卡的文本 */
    @Test
    public void theHintToSelect() {
        assertEquals(N, HostCodes.hintedCard(message(2).u8(3, 0).pair(N * 16 + 5, 0).inDuel.toByteArray()));
        assertEquals("another hint", 0, HostCodes.hintedCard(message(2).u8(5, 0).code().inDuel.toByteArray()));
        assertEquals("another message", 0, HostCodes.hintedCard(message(50).code().place().inDuel.toByteArray()));
        assertEquals(0, HostCodes.hintedCard(new byte[]{2, 3, 0}));
    }

    private static Map<Integer, Integer> pairs(int... codes) {
        Map<Integer, Integer> result = new HashMap<>();
        for (int i = 0; i < codes.length; i += 2) {
            result.put(codes[i], codes[i + 1]);
        }
        return result;
    }

    @Test
    public void howAClientKnowsTheCards() {
        List<Integer> none = Collections.emptyList();
        assertEquals(pairs(B, A), HostCodes.sentAs(HOST, Arrays.asList(A, A, N)));
        assertEquals(pairs(), HostCodes.sentAs(HOST, Arrays.asList(B, N)));
        assertEquals("it has both", pairs(), HostCodes.sentAs(HOST, Arrays.asList(A, B)));
        assertEquals("two temporary codes: the first", pairs(B, A2), HostCodes.sentAs(HOST, Arrays.asList(A2, A)));
        assertEquals(pairs(), HostCodes.sentAs(HOST, none));
        assertEquals("a host with only A, a client with B", pairs(A, B), HostCodes.sentAs(host(A, N), Arrays.asList(B)));
        assertEquals("a host with only B, a client with A", pairs(B, A), HostCodes.sentAs(host(B, N), Arrays.asList(A)));
    }

    @Test
    public void aDuelHasEachCardByOneCode() {
        for (int code : new int[]{A, A2, B}) {
            assertEquals("official when it is here", B, HOST.inDuel(code));
            assertEquals(B, host(B).inDuel(code));
            assertEquals("the first of those here", A, host(A, A2).inDuel(code));
            assertEquals(A2, host(A2).inDuel(code));
        }
        assertEquals("not here at all", A, host(N).inDuel(A));
        assertEquals(N, HOST.inDuel(N));
    }

    /** 对局中途下载好卡包：卡组是按 A 进的引擎，宣言也要仍是 A */
    @Test
    public void aRoomKeepsItsCodes() {
        Set<Integer> have = new HashSet<>(Arrays.asList(A, N));
        CardCodes device = new CardCodes(TABLE, have::contains), room = device.frozen();
        have.add(B);
        for (int code : new int[]{A, B}) {
            assertEquals(B, device.inDuel(code));
            assertEquals(A, room.inDuel(code));
        }
        assertEquals(N, room.inDuel(N));
        assertEquals(device.otherCodes(A), room.otherCodes(A));
    }

    @Test
    public void codesTheDeviceLacks() {
        assertEquals("both here", pairs(), HOST.foreign());
        assertEquals(pairs(A, B, A2, B), host(B).foreign());
        assertEquals(pairs(B, A, A2, A), host(A, N).foreign());
        assertEquals("nothing to show it by", pairs(), host(N).foreign());
    }
}
