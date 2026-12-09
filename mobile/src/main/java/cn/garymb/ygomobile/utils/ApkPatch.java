package cn.garymb.ygomobile.utils;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.Arrays;

/**
 * 应用 YGOPATCH 增量补丁：用本机已安装的 APK 与下载的补丁合成完整的新 APK。
 *
 * <p>补丁由 {@code tools/incremental/IncrementalPatchTool} 生成，格式见该文件：补丁只记录
 * 「从旧包复制哪些区间」与「插入哪些新数据」，合成结果与新包逐字节相同，因此官方签名保持有效，
 * 不需要在手机上重新签名。
 *
 * <p>全程流式读写，内存占用与包大小无关（固定 64 KB 缓冲）。合成先写到调用方给的临时文件，
 * 失败时不会破坏已缓存的完整包；sha256 由调用方核对（{@link Header#newSha256} 是补丁里记录的期望值）。
 */
public final class ApkPatch {

    /** 补丁魔数，与生成工具一致 */
    private static final byte[] MAGIC = {'Y', 'G', 'O', 'P', 'A', 'T', 'C', 'H'};
    /** 补丁格式版本，与生成工具一致 */
    private static final int FORMAT_VERSION = 1;
    private static final int OP_END = 0;
    private static final int OP_COPY = 1;
    private static final int OP_INSERT = 2;
    private static final int BUFFER_SIZE = 64 * 1024;

    /** 补丁头：旧包/新包的大小与 sha256 */
    public static final class Header {
        public final long oldSize;
        public final long newSize;
        public final String oldSha256;
        public final String newSha256;

        Header(long oldSize, long newSize, String oldSha256, String newSha256) {
            this.oldSize = oldSize;
            this.newSize = newSize;
            this.oldSha256 = oldSha256;
            this.newSha256 = newSha256;
        }
    }

    private ApkPatch() {
    }

    /**
     * 把 {@code patch} 应用到 {@code base}（本机已安装 APK），结果写到 {@code out}。
     * {@code out} 不能与 {@code base} 是同一个文件。调用方应在成功后核对结果 sha256，再替换正式缓存。
     *
     * @return 补丁头（含新包大小与期望的 sha256）
     * @throws IOException 补丁损坏、与旧包对不上、读写失败（磁盘满会原样抛出）
     */
    public static Header apply(File base, File patch, File out) throws IOException {
        try (RandomAccessFile baseFile = new RandomAccessFile(base, "r");
             DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(patch), BUFFER_SIZE));
             OutputStream os = new BufferedOutputStream(new FileOutputStream(out), BUFFER_SIZE)) {
            Header header = readHeader(in);
            long baseSize = baseFile.length();
            if (header.oldSize != baseSize) {
                throw new IOException("补丁对应的旧包是 " + header.oldSize + " 字节，本机已安装的是 "
                        + baseSize + " 字节");
            }
            byte[] buf = new byte[BUFFER_SIZE];
            long written = 0;
            while (true) {
                int op = in.readUnsignedByte();
                if (op == OP_END) {
                    break;
                }
                if (op == OP_COPY) {
                    long offset = in.readLong();
                    int length = in.readInt();
                    if (offset < 0 || length <= 0 || offset > header.oldSize - length) {
                        throw new IOException("补丁的复制区间越界：" + offset + "+" + length);
                    }
                    baseFile.seek(offset);
                    int left = length;
                    while (left > 0) {
                        int n = baseFile.read(buf, 0, Math.min(buf.length, left));
                        if (n < 0) {
                            throw new IOException("补丁要求的数据超出旧包末尾");
                        }
                        os.write(buf, 0, n);
                        left -= n;
                        written += n;
                    }
                } else if (op == OP_INSERT) {
                    int length = in.readInt();
                    if (length <= 0 || length > header.newSize - written) {
                        throw new IOException("补丁的新数据长度不合法：" + length);
                    }
                    int left = length;
                    while (left > 0) {
                        int n = in.read(buf, 0, Math.min(buf.length, left));
                        if (n < 0) {
                            throw new IOException("补丁被截断");
                        }
                        os.write(buf, 0, n);
                        left -= n;
                        written += n;
                    }
                } else {
                    throw new IOException("补丁里有不认识的指令：" + op);
                }
            }
            if (written != header.newSize) {
                throw new IOException("合成出 " + written + " 字节，补丁头写的是 " + header.newSize);
            }
            return header;
        }
    }

    private static Header readHeader(DataInputStream in) throws IOException {
        byte[] magic = new byte[MAGIC.length];
        in.readFully(magic);
        if (!Arrays.equals(magic, MAGIC)) {
            throw new IOException("不是 YGOPATCH 补丁");
        }
        int version = in.readInt();
        if (version != FORMAT_VERSION) {
            throw new IOException("补丁格式版本 " + version + " 不支持");
        }
        long oldSize = in.readLong();
        long newSize = in.readLong();
        if (oldSize <= 0 || newSize <= 0) {
            throw new IOException("补丁头的大小不合法：" + oldSize + " → " + newSize);
        }
        byte[] oldSha = new byte[32];
        byte[] newSha = new byte[32];
        in.readFully(oldSha);
        in.readFully(newSha);
        return new Header(oldSize, newSize, MD5Util.toHexString(oldSha), MD5Util.toHexString(newSha));
    }
}
