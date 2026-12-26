package cn.garymb.ygomobile.utils;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 解析 zip（APK 本身，或 APK 里以 stored 存放的 zip 资产）的中央目录，得到每个成员在
 * 字节流里的连续区间与尾部（中央目录 + EOCD）区间。只读目录，不碰成员内容。
 *
 * <p>成员 local block 的长度按「下一个成员起点 - 本成员起点」计算（最后一个是中央目录起点），
 * 依赖 zip 把每个成员的 local header、数据、数据描述符连续写出——JDK 的 ZipOutputStream、
 * zip -r、aapt2 都是这样输出的。任何结构异常（含 ZIP64）统一返回 null，调用方回退普通差分。
 */
final class ApkZip {

    /** zip 内一个成员在字节流中的位置 */
    static final class Member {
        final String name;
        /** local header 起点 */
        final int offset;
        /** local block 总长度（header + data + 数据描述符） */
        int length;

        Member(String name, int offset) {
            this.name = name;
            this.offset = offset;
        }
    }

    /** 全部成员，按 offset 升序（即 zip 的写出顺序） */
    final List<Member> members;
    /** 名字 → 成员 */
    final Map<String, Member> byName;
    /** 中央目录起点；[tailOffset, size) 是尾部 */
    final int tailOffset;
    /** 字节流总长 */
    final int size;

    private ApkZip(List<Member> members, Map<String, Member> byName, int tailOffset, int size) {
        this.members = members;
        this.byName = byName;
        this.tailOffset = tailOffset;
        this.size = size;
    }

    /**
     * 解析 {@code source} 当前 [position, limit) 区间里的 zip。失败返回 null。
     * 只看目录：EOCD + 中央目录，不读成员数据。
     */
    static ApkZip parse(ByteBuffer source) {
        ByteBuffer zip = source.duplicate();
        zip.order(ByteOrder.LITTLE_ENDIAN);
        zip.position(0);
        int size = zip.limit();
        if (size < 22) {
            return null;
        }
        //EOCD 在文件末尾，最多向后 64 KB 带注释
        int eocd = -1;
        int lowest = Math.max(0, size - 22 - 0xFFFF);
        for (int i = size - 22; i >= lowest; i--) {
            if (zip.getInt(i) == 0x06054b50) {
                eocd = i;
                break;
            }
        }
        if (eocd < 0) {
            return null;
        }
        int count = zip.getShort(eocd + 10) & 0xFFFF;
        int cdSize = zip.getInt(eocd + 12);
        int cdOffset = zip.getInt(eocd + 16);
        //ZIP64 的标记，交给调用方回退
        if (count == 0xFFFF || cdSize == 0xFFFFFFFF || cdOffset == 0xFFFFFFFF || cdSize < 0 || cdOffset < 0) {
            return null;
        }
        if ((long) cdOffset + cdSize > size) {
            return null;
        }
        List<Member> members = new ArrayList<>(count);
        int pos = cdOffset;
        for (int i = 0; i < count; i++) {
            if (pos + 46 > size || zip.getInt(pos) != 0x02014b50) {
                return null;
            }
            int nameLength = zip.getShort(pos + 28) & 0xFFFF;
            int extraLength = zip.getShort(pos + 30) & 0xFFFF;
            int commentLength = zip.getShort(pos + 32) & 0xFFFF;
            int localOffset = zip.getInt(pos + 42);
            if (pos + 46 + nameLength > size || localOffset < 0 || localOffset >= cdOffset) {
                return null;
            }
            byte[] nameBytes = new byte[nameLength];
            ByteBuffer nameView = zip.duplicate();
            nameView.position(pos + 46);
            nameView.get(nameBytes);
            members.add(new Member(new String(nameBytes, StandardCharsets.UTF_8), localOffset));
            pos += 46 + nameLength + extraLength + commentLength;
        }
        members.sort(Comparator.comparingInt(m -> m.offset));
        Map<String, Member> byName = new HashMap<>(members.size() * 2);
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            int end = i + 1 < members.size() ? members.get(i + 1).offset : cdOffset;
            if (end < m.offset || end > cdOffset) {
                return null;
            }
            m.length = end - m.offset;
            byName.put(m.name, m);
        }
        return new ApkZip(members, byName, cdOffset, size);
    }
}
