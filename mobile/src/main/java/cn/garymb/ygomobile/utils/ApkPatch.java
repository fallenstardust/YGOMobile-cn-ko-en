package cn.garymb.ygomobile.utils;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.InflaterInputStream;

/**
 * 应用 YGOPATCH 增量补丁：用本机已安装的 APK 与下载的补丁合成完整的新 APK。
 *
 * <p>补丁由 {@code cn.garymb.ygomobile.utils.IncrementalPatchTool} 生成，格式见该文件。补丁记录
 * 「从旧包复制哪些区间」「插入哪些新数据」，以及对 APK 内 stored 的 zip 资产（pics.zip、scripts.zip）
 * 的「成员级差分」——合成结果与新包逐字节相同，官方签名保持有效，不需要在手机上重新签名。
 *
 * <p>全程流式读写，内存占用与包大小无关（固定 64 KB 缓冲；zip 成员级差分会把旧包里的压缩 zip
 * 解压成临时文件做随机访问，随后删除）。合成先写到调用方给的临时文件，失败时不会破坏已缓存的
 * 完整包；sha256 由调用方核对（{@link Header#newSha256} 是补丁里记录的期望值）。
 */
public final class ApkPatch {

    /** 补丁魔数，与生成工具一致 */
    private static final byte[] MAGIC = {'Y', 'G', 'O', 'P', 'A', 'T', 'C', 'H'};
    /** 纯块差分（旧格式，仍可读） */
    private static final int FORMAT_VERSION_COPY = 1;
    /** 增加 zip 成员级差分 */
    private static final int FORMAT_VERSION_ZIP = 2;
    private static final int OP_END = 0;
    private static final int OP_COPY = 1;
    private static final int OP_INSERT = 2;
    private static final int OP_ZIP_REBUILD = 3;
    /** zip 成员级差分：从旧 zip 复制一段 local block */
    private static final int MEMBER_COPY_OLD = 0;
    /** zip 成员级差分：补丁里携带的 local block */
    private static final int MEMBER_RAW = 1;
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MAX_MEMBERS = 1_000_000;
    /** 补丁头长度（字节）：魔数 8 + 格式版本 4 + 旧新大小 8+8 + 两个 sha256 32+32，固定不变 */
    public static final int HEADER_LENGTH = 8 + 4 + 8 + 8 + 32 + 32;

    /** 补丁头：旧包/新包的大小与 sha256 */
    public static final class Header {
        public final int formatVersion;
        public final long oldSize;
        public final long newSize;
        public final String oldSha256;
        public final String newSha256;

        Header(int formatVersion, long oldSize, long newSize, String oldSha256, String newSha256) {
            this.formatVersion = formatVersion;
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
        List<File> tempZips = new ArrayList<>();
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
                } else if (op == OP_ZIP_REBUILD && header.formatVersion >= FORMAT_VERSION_ZIP) {
                    written += applyZipRebuild(baseFile, in, os, buf, header.newSize - written, tempZips);
                } else {
                    throw new IOException("补丁里有不认识的指令：" + op);
                }
            }
            if (written != header.newSize) {
                throw new IOException("合成出 " + written + " 字节，补丁头写的是 " + header.newSize);
            }
            return header;
        } finally {
            //此时 applyZipRebuild 的栈帧已弹出，旧 zip 映射不可达，GC 后能删掉临时文件
            for (File tempZip : tempZips) {
                deleteTempFile(tempZip);
            }
        }
    }

    /**
     * 应用一条 zip 成员级差分：按补丁给出的成员顺序拼出新的 zip 资产字节，
     * 成员数据要么来自旧包里的同名 local block，要么直接由补丁携带，尾部（中央目录 + EOCD）整体携带。
     *
     * @return 本次写入的字节数（等于新 zip 资产的长度）
     */
    private static long applyZipRebuild(RandomAccessFile baseFile, DataInputStream in, OutputStream os,
                                        byte[] buf, long remaining, List<File> tempZips) throws IOException {
        long oldEntryOffset = in.readLong();
        int oldEntryLength = in.readInt();
        int oldMethod = in.readUnsignedByte();
        int newEntryLength = in.readInt();
        int memberCount = in.readInt();
        if (oldEntryOffset < 0 || oldEntryLength <= 0 || newEntryLength <= 0
                || memberCount < 0 || memberCount > MAX_MEMBERS
                || newEntryLength > remaining) {
            throw new IOException("zip 成员级差分头不合法");
        }
        File tempZip = null;
        RandomAccessFile tempFile = null;
        try {
            ByteBuffer oldZip;
            if (oldMethod == 0) {
                if (oldEntryOffset > baseFile.length() - oldEntryLength) {
                    throw new IOException("旧包里的 zip 资产越界");
                }
                oldZip = baseFile.getChannel().map(FileChannel.MapMode.READ_ONLY, oldEntryOffset, oldEntryLength);
            } else if (oldMethod == 8) {
                //旧包的 zip 资产是压缩存放的：先解压成临时文件，再按随机偏移访问
                tempZip = File.createTempFile("apkpatch", ".zip");
                baseFile.seek(oldEntryOffset);
                RandomAccessSlice raw = new RandomAccessSlice(baseFile, oldEntryLength);
                try (InflaterInputStream inflater = new InflaterInputStream(raw, new java.util.zip.Inflater(true));
                     OutputStream tmpOut = new BufferedOutputStream(new FileOutputStream(tempZip), BUFFER_SIZE)) {
                    int n;
                    while ((n = inflater.read(buf)) != -1) {
                        tmpOut.write(buf, 0, n);
                    }
                }
                tempFile = new RandomAccessFile(tempZip, "r");
                oldZip = tempFile.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, tempFile.length());
            } else {
                throw new IOException("旧包 zip 资产的压缩方式不支持：" + oldMethod);
            }
            ApkZip layout = ApkZip.parse(oldZip);
            if (layout == null) {
                throw new IOException("旧包里的 zip 资产结构无法解析");
            }
            long written = 0;
            for (int i = 0; i < memberCount; i++) {
                //每个成员分 local header 与 data 两段，各自可以是“旧包引用”或“补丁携带”
                written += copySegment(in, os, oldZip, layout, buf, newEntryLength - written);
                written += copySegment(in, os, oldZip, layout, buf, newEntryLength - written);
            }
            int tailLength = in.readInt();
            if (tailLength <= 0 || tailLength > newEntryLength - written) {
                throw new IOException("zip 尾部长度不合法：" + tailLength);
            }
            copyFromPatch(in, os, buf, tailLength);
            written += tailLength;
            if (written != newEntryLength) {
                throw new IOException("zip 成员级差分拼出 " + written + " 字节，头部写的是 " + newEntryLength);
            }
            return written;
        } finally {
            if (tempFile != null) {
                try {
                    tempFile.close();
                } catch (IOException ignored) {
                    //只读临时文件，关不掉不影响结果
                }
            }
            if (tempZip != null && !tempZip.delete()) {
                //映射还活着时删不掉，交给 apply 收尾时 GC 后重试
                tempZips.add(tempZip);
            }
        }
    }

    /**
     * 删除临时文件：映射过的文件需要等 GC 释放映射，这里重试几轮；仍失败则退出时再删。
     * 客户端（Android/Linux）上通常第一次就能删掉。
     */
    static void deleteTempFile(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.delete()) {
            return;
        }
        for (int i = 0; i < 8; i++) {
            System.gc();
            try {
                Thread.sleep(50L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (file.delete()) {
                return;
            }
        }
        file.deleteOnExit();
    }

    private static void copyFromPatch(DataInputStream in, OutputStream os, byte[] buf, int length) throws IOException {
        int left = length;
        while (left > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, left));
            if (n < 0) {
                throw new IOException("补丁被截断");
            }
            os.write(buf, 0, n);
            left -= n;
        }
    }

    /** 复制成员的一段：旧 zip 区间或补丁数据，返回本段长度 */
    private static long copySegment(DataInputStream in, OutputStream os, ByteBuffer oldZip, ApkZip layout,
                                    byte[] buf, long remaining) throws IOException {
        int mode = in.readUnsignedByte();
        if (mode == MEMBER_COPY_OLD) {
            int offset = in.readInt();
            int length = in.readInt();
            if (offset < 0 || length < 0 || offset > layout.size - length) {
                throw new IOException("zip 成员区间越界：" + offset + "+" + length);
            }
            ByteBuffer view = oldZip.duplicate();
            view.position(offset).limit(offset + length);
            while (view.hasRemaining()) {
                int n = Math.min(buf.length, view.remaining());
                view.get(buf, 0, n);
                os.write(buf, 0, n);
            }
            return length;
        }
        if (mode == MEMBER_RAW) {
            int length = in.readInt();
            if (length < 0 || length > remaining) {
                throw new IOException("zip 新成员长度不合法：" + length);
            }
            copyFromPatch(in, os, buf, length);
            return length;
        }
        throw new IOException("zip 成员级差分里有不认识的成员指令：" + mode);
    }

    /**
     * 从流的开头读补丁头：客户端下整块补丁前先按 {@code Range: bytes=0-91} 只取 {@link #HEADER_LENGTH} 字节
     * 比对 {@link Header#oldSize} 与 {@link Header#oldSha256}，对不上就不再下几十 MB 的补丁。
     * 流里不足 {@link #HEADER_LENGTH} 字节时抛 {@link EOFException}。
     */
    public static Header readHeader(InputStream patch) throws IOException {
        DataInputStream in = patch instanceof DataInputStream
                ? (DataInputStream) patch
                : new DataInputStream(patch instanceof BufferedInputStream ? patch : new BufferedInputStream(patch));
        return readHeader(in);
    }

    /**
     * 只读补丁头、不做合成：调用方用 {@link Header#newSize} 在动手之前判断空间够不够。
     *
     * @throws IOException 不是 YGOPATCH 补丁、格式版本不支持或文件太短
     */
    public static Header readHeader(File patch) throws IOException {
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new FileInputStream(patch), BUFFER_SIZE))) {
            return readHeader(in);
        }
    }

    private static Header readHeader(DataInputStream in) throws IOException {
        byte[] magic = new byte[MAGIC.length];
        in.readFully(magic);
        if (!Arrays.equals(magic, MAGIC)) {
            throw new IOException("不是 YGOPATCH 补丁");
        }
        int version = in.readInt();
        if (version != FORMAT_VERSION_COPY && version != FORMAT_VERSION_ZIP) {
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
        return new Header(version, oldSize, newSize, MD5Util.toHexString(oldSha), MD5Util.toHexString(newSha));
    }

    /** 限定长度的随机访问流：只让读取器从旧 APK 的某一段里读，读到末尾返回 -1 */
    private static final class RandomAccessSlice extends InputStream {
        private final RandomAccessFile file;
        private int left;

        RandomAccessSlice(RandomAccessFile file, int length) {
            this.file = file;
            this.left = length;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) {
                return -1;
            }
            int n = file.read(b, off, Math.min(len, left));
            if (n < 0) {
                throw new EOFException("旧包里的 zip 资产被截断");
            }
            left -= n;
            return n;
        }
    }
}
