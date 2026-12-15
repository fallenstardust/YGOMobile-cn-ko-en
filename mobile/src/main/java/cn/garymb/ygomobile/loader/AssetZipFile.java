package cn.garymb.ygomobile.loader;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;

import androidx.annotation.Nullable;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.Inflater;

/**
 * APK assets 内的 ZIP 档案直读器（不落地复制）：用于主资源 {@code assets/data/pics.zip}。
 *
 * <p>APK 中 zip 资产以 stored（未压缩）打包（见 mobile/build.gradle 的
 * {@code noCompress 'zip'}），故可用 {@link AssetFileDescriptor} 拿到 fd + 起始偏移 +
 * 长度，再用 {@link Os#pread} 直接从 APK 文件里按偏移读 zip 的中央目录与条目数据，
 * 无需拷贝到内部存储。解析规则与 native（ygo_engine_jni.cpp::ZipArchive）一致：
 * EOCD（含 zip64 入口）→ 中央目录建索引；条目数据按本地头算偏移，stored 直接读取、
 * deflate 用 raw inflate 解压。索引只构建一次，之后的读取线程安全（pread 无共享位置）。
 */
public final class AssetZipFile implements Closeable {

    private static final int EOCD_SIG = 0x06054b50;
    private static final int EOCD64_SIG = 0x06064b50;
    private static final int EOCD64_LOC_SIG = 0x07064b50;
    private static final int CD_SIG = 0x02014b50;
    private static final int LF_SIG = 0x04034b50;
    private static final int ZIP_STORED = 0;
    private static final int ZIP_DEFLATED = 8;
    /** 中央目录上限（防御恶意/损坏档案的异常尺寸） */
    private static final int MAX_CD_SIZE = 64 * 1024 * 1024;
    /** 单条目原始大小上限（卡图/场地图都很小，防止异常解压撑爆内存） */
    private static final int MAX_ENTRY_SIZE = 32 * 1024 * 1024;
    private static final int MAX_ENTRY_COUNT = 1_000_000;

    private static final class Entry {
        final long localHeaderOffset;
        final long compSize;
        final long rawSize;
        final int method;

        Entry(long localHeaderOffset, long compSize, long rawSize, int method) {
            this.localHeaderOffset = localHeaderOffset;
            this.compSize = compSize;
            this.rawSize = rawSize;
            this.method = method;
        }
    }

    private final AssetFileDescriptor mAssetFd;
    private final FileDescriptor mFd;
    /** 该 asset 在 APK 文件内的起始偏移 */
    private final long mStartOffset;
    /** 该 asset 的长度 */
    private final long mLength;
    private final Map<String, Entry> mEntries = new HashMap<>();
    private volatile boolean mClosed;

    private AssetZipFile(AssetFileDescriptor afd, FileDescriptor fd, long startOffset, long length) {
        mAssetFd = afd;
        mFd = fd;
        mStartOffset = startOffset;
        mLength = length;
    }

    /**
     * 打开 assets 内的 stored ZIP 档案并扫描中央目录建索引。
     *
     * @return 成功返回实例；asset 不存在/不是未压缩存储/档案损坏时返回 null
     */
    @Nullable
    public static AssetZipFile open(Context context, String assetPath) {
        if (context == null || assetPath == null) {
            return null;
        }
        AssetFileDescriptor afd = null;
        try {
            afd = context.getAssets().openFd(assetPath);
            ParcelFileDescriptor pfd = afd.getParcelFileDescriptor();
            long start = afd.getStartOffset();
            long len = afd.getLength();
            if (pfd == null || len <= 0) {
                closeQuietly(afd);
                return null;
            }
            AssetZipFile zip = new AssetZipFile(afd, pfd.getFileDescriptor(), start, len);
            zip.buildIndex();
            return zip;
        } catch (Throwable t) {
            closeQuietly(afd);
            return null;
        }
    }

    /** 从 APK 文件的绝对 offset 起读满 len 字节（pread 不改变 fd 共享位置，可并发） */
    private void readAt(byte[] buf, int off, int len, long zipPos) throws IOException {
        if (mClosed) {
            throw new IOException("closed");
        }
        if (zipPos < 0 || zipPos + len > mLength) {
            throw new IOException("out of range: " + zipPos + "+" + len + " > " + mLength);
        }
        long pos = mStartOffset + zipPos;
        int done = 0;
        while (done < len) {
            final int n;
            try {
                n = Os.pread(mFd, buf, off + done, len - done, pos + done);
            } catch (ErrnoException e) {
                throw new IOException("pread failed", e);
            }
            if (n <= 0) {
                throw new IOException("pread EOF");
            }
            done += n;
        }
    }

    /** 扫描 EOCD（含 zip64）与中央目录，只收录可读条目（stored/deflate 且大小合理） */
    private void buildIndex() throws IOException {
        // EOCD 在文件末尾 22 字节起，可能带注释；与 native 一致取尾部最多 0x11000 字节搜索
        int tailLen = (int) Math.min(mLength, 0x11000L);
        byte[] tail = new byte[tailLen];
        readAt(tail, 0, tailLen, mLength - tailLen);
        int eocdPos = -1;
        for (int i = tailLen - 22; i >= 0; i--) {
            if (rd32(tail, i) == EOCD_SIG) {
                eocdPos = i;
                break;
            }
        }
        if (eocdPos < 0) {
            throw new IOException("EOCD not found");
        }
        long eocdAbs = (mLength - tailLen) + eocdPos;
        long entries = rd16(tail, eocdPos + 10);
        long cdSize = rd32u(tail, eocdPos + 12);
        long cdOffset = rd32u(tail, eocdPos + 16);
        if (entries == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
            // zip64：EOCD 前 20 字节的 locator 指向 zip64 EOCD 记录
            if (eocdAbs < 20) {
                throw new IOException("bad zip64 locator");
            }
            byte[] loc = new byte[20];
            readAt(loc, 0, 20, eocdAbs - 20);
            if (rd32(loc, 0) != EOCD64_LOC_SIG) {
                throw new IOException("bad zip64 locator sig");
            }
            long z64Off = rd64(loc, 8);
            byte[] z64 = new byte[56];
            readAt(z64, 0, 56, z64Off);
            if (rd32(z64, 0) != EOCD64_SIG) {
                throw new IOException("bad zip64 eocd sig");
            }
            entries = rd64(z64, 32);
            cdSize = rd64(z64, 40);
            cdOffset = rd64(z64, 48);
        }
        if (entries <= 0 || entries > MAX_ENTRY_COUNT || cdSize <= 0 || cdSize > MAX_CD_SIZE
                || cdOffset < 0 || cdOffset + cdSize > mLength) {
            throw new IOException("bad central directory");
        }
        byte[] cd = new byte[(int) cdSize];
        readAt(cd, 0, cd.length, cdOffset);
        int pos = 0;
        for (long i = 0; i < entries; i++) {
            // 与 native 一样：碰到意外结构时用已解出的部分而非整本作废
            if (pos + 46 > cd.length || rd32(cd, pos) != CD_SIG) {
                break;
            }
            int method = rd16(cd, pos + 10);
            long compSize = rd32u(cd, pos + 20);
            long rawSize = rd32u(cd, pos + 24);
            int nameLen = rd16(cd, pos + 28);
            int extraLen = rd16(cd, pos + 30);
            int commentLen = rd16(cd, pos + 32);
            long localOff = rd32u(cd, pos + 42);
            if (pos + 46 + nameLen > cd.length) {
                break;
            }
            String name = new String(cd, pos + 46, nameLen, StandardCharsets.UTF_8);
            pos += 46 + nameLen + extraLen + commentLen;
            if (name.isEmpty() || name.endsWith("/")) {
                continue;
            }
            if ((method == ZIP_STORED || method == ZIP_DEFLATED)
                    && rawSize <= MAX_ENTRY_SIZE && compSize <= MAX_ENTRY_SIZE) {
                mEntries.put(name, new Entry(localOff, compSize, rawSize, method));
            }
        }
        if (mEntries.isEmpty()) {
            throw new IOException("empty index");
        }
    }

    /** 按条目全名（如 "pics/123.jpg"）读取字节；不存在/读取失败返回 null */
    @Nullable
    public byte[] readEntry(String name) {
        if (name == null || mClosed) {
            return null;
        }
        Entry e = mEntries.get(name);
        if (e == null) {
            return null;
        }
        try {
            byte[] lh = new byte[30];
            readAt(lh, 0, 30, e.localHeaderOffset);
            if (rd32(lh, 0) != LF_SIG) {
                return null;
            }
            // 数据起点按本地头的 name/extra 长度计算（可与中央目录不同）
            long dataOff = e.localHeaderOffset + 30 + rd16(lh, 26) + rd16(lh, 28);
            if (dataOff < 0 || dataOff + e.compSize > mLength) {
                return null;
            }
            byte[] comp = new byte[(int) e.compSize];
            readAt(comp, 0, comp.length, dataOff);
            if (e.method == ZIP_STORED) {
                if (e.rawSize >= 0 && e.rawSize < comp.length) {
                    return Arrays.copyOf(comp, (int) e.rawSize);
                }
                return comp;
            }
            // deflate：zip 条目是 raw deflate（无 zlib 头）
            Inflater inflater = new Inflater(true);
            try {
                inflater.setInput(comp);
                int cap = (int) Math.max(1, Math.min(e.rawSize, MAX_ENTRY_SIZE));
                byte[] out = new byte[cap];
                int total = 0;
                while (!inflater.finished()) {
                    if (total >= out.length) {
                        if (out.length >= MAX_ENTRY_SIZE) {
                            return null;
                        }
                        out = Arrays.copyOf(out, Math.min(MAX_ENTRY_SIZE, out.length * 2));
                    }
                    int n = inflater.inflate(out, total, out.length - total);
                    if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                        break;
                    }
                    total += n;
                }
                if (!inflater.finished()) {
                    return null;
                }
                return total == out.length ? out : Arrays.copyOf(out, total);
            } finally {
                inflater.end();
            }
        } catch (Throwable t) {
            // 按未找到处理（由调用方走回退/显示占位图）
            return null;
        }
    }

    @Override
    public void close() {
        mClosed = true;
        closeQuietly(mAssetFd);
        mEntries.clear();
    }

    private static void closeQuietly(AssetFileDescriptor afd) {
        if (afd != null) {
            try {
                afd.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }

    private static int rd16(byte[] p, int off) {
        return (p[off] & 0xFF) | ((p[off + 1] & 0xFF) << 8);
    }

    private static int rd32(byte[] p, int off) {
        return (p[off] & 0xFF) | ((p[off + 1] & 0xFF) << 8)
                | ((p[off + 2] & 0xFF) << 16) | ((p[off + 3] & 0xFF) << 24);
    }

    private static long rd32u(byte[] p, int off) {
        return rd32(p, off) & 0xFFFFFFFFL;
    }

    private static long rd64(byte[] p, int off) {
        return rd32u(p, off) | (rd32u(p, off + 4) << 32);
    }
}
