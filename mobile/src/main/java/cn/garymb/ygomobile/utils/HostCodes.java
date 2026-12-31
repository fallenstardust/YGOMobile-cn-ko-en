package cn.garymb.ygomobile.utils;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 本机做主机时：对局里每张卡只有一个卡号（{@link CardCodes#inDuel}），引擎、卡组检查、换备牌、撤回与录像都只见到它；
 * 只在与各客户端收发时翻译成客户端自己卡组里用的那个。规则与 srvpro2 的 client-codes.ts 相同。
 * 作为客户端时用同一份消息布局把本机没有的卡号换成有的，见 {@link #fromServer}。
 * 两种对局界面共用。不依赖 Android，可单独测试。
 */
public final class HostCodes {

    public static final int STOC_GAME_MSG = 0x1, STOC_ERROR_MSG = 0x2;
    private static final int ERRMSG_DECKERROR = 2;
    /** 卡号列表里最高位表示表侧 */
    private static final int FACE_UP = 0x80000000;
    private static final int OPCODE_ISCODE = 0x40000100, OPCODE_OR = 0x40000005;
    private static final int MSG_ANNOUNCE_CARD = 142;

    private HostCodes() {
    }

    /**
     * 提交这副卡组的客户端怎样认识对局里的卡：对局里的卡号 -> 它提交的卡号。
     * 对局里的那个它也提交了时不必翻译：它有那张卡。
     */
    public static Map<Integer, Integer> sentAs(CardCodes cards, List<Integer> deck) {
        Set<Integer> sent = new HashSet<>(deck);
        Map<Integer, Integer> result = new LinkedHashMap<>();
        for (int code : deck) {
            int inDuel = cards.inDuel(code);
            if (inDuel != code && !sent.contains(inDuel) && !result.containsKey(inDuel)) {
                result.put(inDuel, code);
            }
        }
        return result;
    }

    /**
     * 发给客户端的一个包
     *
     * @param sentAs {@link #sentAs} 的结果，观战者为空
     * @return 没有要翻译的则为 payload 本身；payload 不会被改动，别的客户端与录像还要用
     */
    public static byte[] toClient(int proto, byte[] payload, Map<Integer, Integer> sentAs, CardCodes cards) {
        if (payload == null || payload.length == 0) {
            return payload;
        }
        if (proto == STOC_GAME_MSG && (payload[0] & 0xFF) == MSG_ANNOUNCE_CARD) {
            return announceCard(payload, cards);
        }
        if (sentAs.isEmpty()) {
            return payload;
        }
        Writer w;
        if (proto == STOC_GAME_MSG) {
            w = new Writer(payload, sentAs);
            w.message(payload[0] & 0xFF);
        } else if (proto == STOC_ERROR_MSG && payload.length >= 8 && payload[0] == ERRMSG_DECKERROR) {
            // msg(1) 填充(3) code(4)：高 4 位为原因，其余为卡号
            w = new Writer(payload, sentAs);
            int code = w.buf.getInt(4);
            Integer to = sentAs.get(code & 0x0FFFFFFF);
            if (to != null) {
                w.put(4, code & 0xF0000000 | to);
            }
        } else {
            return payload;
        }
        return w.changed ? w.buf.array() : payload;
    }

    /**
     * 作为客户端收到的一条对局消息：本机没有的卡号换成同一张卡在本机有的那个，对手的卡才能显示。
     * 宣言卡片的询问保持原样：那是条件，由 {@link DeclaredCard} 处理。
     *
     * @param foreign {@link CardCodes#foreign} 的结果
     * @return 没有要换的则为 message 本身，长度不变
     */
    public static byte[] fromServer(byte[] message, Map<Integer, Integer> foreign) {
        if (message.length == 0 || foreign.isEmpty()) {
            return message;
        }
        Writer w = new Writer(message, foreign);
        w.message(message[0] & 0xFF);
        return w.changed ? w.buf.array() : message;
    }

    /** 选择卡片的提示（HINT_SELECTMSG）若是某张卡的文本，则为那张卡的卡号，否则为 0。它也可能是卡号本身，两者只能靠有没有那张卡区分 */
    public static int hintedCard(byte[] message) {
        return message.length < 7 || message[0] != 2 || message[1] != 3 ? 0
                : ByteBuffer.wrap(message).order(ByteOrder.LITTLE_ENDIAN).getInt(3) >>> 4;
    }

    /** 可宣言的卡按卡号指定时，把它的其他卡号也列上：客户端可能只有其中一个。放不下（条目数是一个字节）的保持原样 */
    private static byte[] announceCard(byte[] payload, CardCodes cards) {
        ByteBuffer in = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int count = payload.length < 3 ? 0 : payload[2] & 0xFF;
        if (count == 0 || payload.length < 3 + count * 4) {
            return payload;
        }
        int[] out = new int[0xFF];
        int n = 0, room = 0xFF - count;
        for (int i = 0; i < count; i++) {
            int op = in.getInt(3 + i * 4);
            out[n++] = op;
            if (i + 1 == count || in.getInt(3 + (i + 1) * 4) != OPCODE_ISCODE) {
                continue;
            }
            out[n++] = OPCODE_ISCODE;
            i++;
            List<Integer> others = cards.otherCodes(op);
            if (others.size() * 3 > room) {
                continue;
            }
            room -= others.size() * 3;
            for (int code : others) {
                out[n++] = code;
                out[n++] = OPCODE_ISCODE;
                out[n++] = OPCODE_OR;
            }
        }
        if (n == count) {
            return payload;
        }
        ByteBuffer result = ByteBuffer.allocate(3 + n * 4).order(ByteOrder.LITTLE_ENDIAN);
        result.put(payload[0]).put(payload[1]).put((byte) n);
        for (int i = 0; i < n; i++) {
            result.putInt(out[i]);
        }
        return result.array();
    }

    /** 只在要改时才复制一份。位置都从消息号（第 0 字节）算起，布局见 ocgcore 的 write_buffer */
    private static final class Writer {
        ByteBuffer buf;
        boolean changed;
        private final Map<Integer, Integer> codes;

        Writer(byte[] payload, Map<Integer, Integer> codes) {
            this.buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
            this.codes = codes;
        }

        void put(int at, int value) {
            if (!changed) {
                buf = ByteBuffer.wrap(buf.array().clone()).order(ByteOrder.LITTLE_ENDIAN);
                changed = true;
            }
            buf.putInt(at, value);
        }

        private boolean has(int at) {
            return at + 4 <= buf.limit();
        }

        private int u8(int at) {
            return at < buf.limit() ? buf.get(at) & 0xFF : 0;
        }

        private boolean code(int at) {
            if (!has(at)) {
                return false;
            }
            int value = buf.getInt(at);
            Integer to = codes.get(value & ~FACE_UP);
            if (to != null) {
                put(at, to | value & FACE_UP);
            }
            return to != null;
        }

        /** 卡片的文本：卡号 * 16 + 第几条 */
        private void text(int at) {
            if (!has(at)) {
                return;
            }
            int value = buf.getInt(at);
            Integer to = codes.get(value >>> 4);
            if (to != null) {
                put(at, to << 4 | value & 0xF);
            }
        }

        /** @return 列表之后的位置 */
        private int codes(int from, int step, int count) {
            for (int i = 0; i < count; i++) {
                code(from + i * step);
            }
            return from + count * step;
        }

        private int codesAndTexts(int from, int step, int count, int codeAt, int textAt) {
            for (int i = 0; i < count; i++) {
                code(from + i * step + codeAt);
                text(from + i * step + textAt);
            }
            return from + count * step;
        }

        void message(int type) {
            int p;
            switch (type) {
                case 2: // HINT：type player value
                    switch (u8(1)) {
                        case 1: // EVENT
                        case 2: // MESSAGE
                        case 4: // OPSELECTED
                            text(3);
                            break;
                        case 3: // SELECTMSG：选择卡片的区域时是卡号本身，其余为文本
                            if (!code(3)) {
                                text(3);
                            }
                            break;
                        case 5: // EFFECT
                        case 8: // CODE
                        case 10: // CARD
                            code(3);
                            break;
                        default:
                            break;
                    }
                    break;
                case 6: // UPDATE_DATA：player location 块...
                    blocks(3);
                    break;
                case 7: // UPDATE_CARD：player location sequence 块
                    blocks(4);
                    break;
                case 10: // SELECT_BATTLECMD
                    p = codesAndTexts(3, 11, u8(2), 0, 7);
                    codes(p + 1, 8, u8(p));
                    break;
                case 11: // SELECT_IDLECMD：五组卡片，再一组可发动的效果
                    p = 2;
                    for (int i = 0; i < 5; i++) {
                        p = codes(p + 1, 7, u8(p));
                    }
                    codesAndTexts(p + 1, 11, u8(p), 0, 7);
                    break;
                case 12: // SELECT_EFFECTYN：player code info desc
                    code(2);
                    text(10);
                    break;
                case 13: // SELECT_YESNO：player desc
                    text(2);
                    break;
                case 14: // SELECT_OPTION
                    for (int i = 0; i < u8(2); i++) {
                        text(3 + i * 4);
                    }
                    break;
                case 15: // SELECT_CARD：player cancelable min max
                case 20: // SELECT_TRIBUTE
                    codes(6, 8, u8(5));
                    break;
                case 16: // SELECT_CHAIN：player count spe hint hint，每项 edesc forced code info desc
                    codesAndTexts(12, 14, u8(2), 2, 10);
                    break;
                case 17: // SORT_CHAIN
                case 25: // SORT_CARD
                case 30: // CONFIRM_DECKTOP
                case 42: // CONFIRM_EXTRATOP
                    codes(3, 7, u8(2));
                    break;
                case 19: // SELECT_POSITION
                    code(2);
                    break;
                case 22: // SELECT_COUNTER：player type(2) count(2)
                    codes(7, 9, u8(6));
                    break;
                case 23: // SELECT_SUM：mode player acc(4) min max
                    p = codes(10, 11, u8(9));
                    codes(p + 1, 11, u8(p));
                    break;
                case 26: // SELECT_UNSELECT_CARD：player finishable cancelable min max
                    p = codes(7, 8, u8(6));
                    codes(p + 1, 8, u8(p));
                    break;
                case 31: // CONFIRM_CARDS：player skip
                    codes(4, 7, u8(3));
                    break;
                case 33: // SHUFFLE_HAND
                case 39: // SHUFFLE_EXTRA
                case 90: // DRAW
                    codes(3, 4, u8(2));
                    break;
                case 38: // DECK_TOP：player seq code
                    code(3);
                    break;
                case 50: // MOVE
                case 53: // POS_CHANGE
                case 54: // SET
                case 60: // SUMMONING
                case 62: // SPSUMMONING
                case 64: // FLIPSUMMONING
                case 170: // MATCH_KILL
                    code(1);
                    break;
                case 55: // SWAP
                    code(1);
                    code(9);
                    break;
                case 70: // CHAINING：code info cc cl cs desc ct
                    code(1);
                    text(12);
                    break;
                case 120: // MISSED_EFFECT：info code
                    code(5);
                    break;
                case 160: // CARD_HINT：info type value
                    if (u8(5) == 2) {
                        code(6);
                    } else if (u8(5) == 6 || u8(5) == 7) {
                        text(6);
                    }
                    break;
                case 161: // TAG_SWAP：player main extra pcount hand 顶端的卡 手卡... 额外...
                    code(6);
                    codes(10, 4, u8(5) + u8(3));
                    break;
                case 162: // RELOAD_FIELD：每张卡只有表示形式，卡号只在连锁里
                    chains();
                    break;
                case 165: // PLAYER_HINT：player type value
                    if (u8(2) == 6 || u8(2) == 7) {
                        text(3);
                    }
                    break;
                default:
                    break;
            }
        }

        private void chains() {
            int p = 2; // duel_rule 之后
            for (int player = 0; player < 2; player++) {
                p += 4;
                for (int i = 0; i < 7; i++) {
                    p += u8(p) != 0 ? 3 : 1;
                }
                for (int i = 0; i < 8; i++) {
                    p += u8(p) != 0 ? 2 : 1;
                }
                p += 6;
            }
            codesAndTexts(p + 1, 15, u8(p), 0, 11);
        }

        /** 每张卡一块：长度（含自身） 标志 各字段（按标志位从低到高） */
        private void blocks(int from) {
            for (int p = from; has(p); ) {
                int length = buf.getInt(p);
                if (length < 4 || p + length > buf.limit()) {
                    return;
                }
                if (length >= 8) {
                    block(p + 8, buf.getInt(p + 4));
                }
                p += length;
            }
        }

        private void block(int p, int flags) {
            for (int flag = 1; flag <= 0x4000; flag <<= 1) {
                if ((flags & flag) == 0) {
                    continue;
                }
                if (flag == 0x1 || flag == 0x4) { // CODE、ALIAS
                    code(p);
                }
                p += 4;
            }
            if ((flags & 0x8000) != 0 && has(p)) { // TARGET_CARD：位置
                p += 4 + buf.getInt(p) * 4;
            }
            if ((flags & 0x10000) != 0 && p >= 0 && has(p)) { // OVERLAY_CARD：素材的卡号
                codes(p + 4, 4, Math.min(buf.getInt(p), (buf.limit() - p) / 4));
            }
        }
    }

    /** 没有卡组的客户端（观战者） */
    public static final Map<Integer, Integer> NONE = Collections.emptyMap();
}
