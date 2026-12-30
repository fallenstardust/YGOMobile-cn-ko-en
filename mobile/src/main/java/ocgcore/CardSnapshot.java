package ocgcore;

import android.util.SparseArray;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import ocgcore.data.Card;

// Java 卡表的不可变快照（供 libygoengine 与 WindBot 消费）：小端 28B 头（'YGCD'、ver=1、headerSize、generation、count、recordSize=64、poolOffset、poolBytes）+ count×64B 定长记录（原始 alias/def）+ UTF-8 字符串池。
public final class CardSnapshot {
    public static final int MAGIC = 0x44434759; // 字节序 'Y','G','C','D'
    public static final int VERSION = 1;
    public static final int HEADER_SIZE = 28;
    public static final int RECORD_SIZE = 64;

    private static final AtomicInteger sNextGeneration = new AtomicInteger();

    public final int generation;
    public final byte[] data;

    private CardSnapshot(int generation, byte[] data) {
        this.generation = generation;
        this.data = data;
    }

    /** 从干净主表编码快照（须在 buildAliasCards 之前调用，避免 getCard 塞入的 Unknown 空壳卡混入）。 */
    public static CardSnapshot fromCards(SparseArray<Card> cards) {
        int count = cards.size();
        ByteArrayOutputStream pool = new ByteArrayOutputStream(Math.max(1024, count * 200));
        int[] nameOff = new int[count];
        int[] nameLen = new int[count];
        int[] descOff = new int[count];
        int[] descLen = new int[count];
        for (int i = 0; i < count; i++) {
            Card c = cards.valueAt(i);
            byte[] nameBytes = c != null && c.Name != null
                    ? c.Name.getBytes(StandardCharsets.UTF_8) : new byte[0];
            byte[] descBytes = c != null && c.Desc != null
                    ? c.Desc.getBytes(StandardCharsets.UTF_8) : new byte[0];
            nameOff[i] = pool.size();
            nameLen[i] = nameBytes.length;
            pool.write(nameBytes, 0, nameBytes.length);
            descOff[i] = pool.size();
            descLen[i] = descBytes.length;
            pool.write(descBytes, 0, descBytes.length);
        }
        int generation = sNextGeneration.incrementAndGet();
        int poolOffset = HEADER_SIZE + count * RECORD_SIZE;
        int poolBytes = pool.size();
        ByteBuffer buf = ByteBuffer.allocate(poolOffset + poolBytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC);
        buf.putShort((short) VERSION);
        buf.putShort((short) HEADER_SIZE);
        buf.putInt(generation);
        buf.putInt(count);
        buf.putInt(RECORD_SIZE);
        buf.putInt(poolOffset);
        buf.putInt(poolBytes);
        for (int i = 0; i < count; i++) {
            Card c = cards.valueAt(i);
            int p = HEADER_SIZE + i * RECORD_SIZE;
            buf.putInt(p, cards.keyAt(i));
            if (c == null) {
                continue;
            }
            buf.putInt(p + 4, c.Ot);
            buf.putInt(p + 8, c.Alias);
            buf.putInt(p + 12, (int) c.Type);
            buf.putLong(p + 16, c.SetCode);
            int levelInfo = (c.Level & 0xff) | ((c.LeftScale & 0xff) << 24) | ((c.RightScale & 0xff) << 16);
            buf.putInt(p + 24, levelInfo);
            buf.putInt(p + 28, (int) c.Race);
            buf.putInt(p + 32, (int) c.Attribute);
            buf.putInt(p + 36, c.Attack);
            buf.putInt(p + 40, c.Defense);
            buf.putInt(p + 44, (int) c.Category);
            buf.putInt(p + 48, nameOff[i]);
            buf.putInt(p + 52, nameLen[i]);
            buf.putInt(p + 56, descOff[i]);
            buf.putInt(p + 60, descLen[i]);
        }
        buf.position(poolOffset);
        buf.put(pool.toByteArray());
        return new CardSnapshot(generation, buf.array());
    }
}
