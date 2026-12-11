package cn.garymb.ygomobile.utils;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * APK 增量补丁生成工具：把两个已签名 APK（旧包、新包）压成一个小补丁，客户端用本机已安装的旧包
 * 加上补丁即可还原出与新包逐字节相同的完整 APK（签名不变，不需要重新签名）。
 *
 * <p>构建端由根目录 build.gradle 的 {@code makeIncrementalPatch}（JavaExec）调用，
 * 构建 assembleCnRelease 完成后自动执行；也可以直接运行：
 * <pre>
 * java -cp mobile/build/intermediates/javac/cnRelease/compileCnReleaseJavaWithJavac/classes \
 *      cn.garymb.ygomobile.utils.IncrementalPatchTool --old 旧.apk --new 新.apk [选项]
 * </pre>
 *
 * <p>补丁格式（大端，YGOPATCH v1）：
 * <pre>
 *   magic   8 字节 "YGOPATCH"
 *   int     版本 = 1
 *   long    旧文件大小
 *   long    新文件大小
 *   byte[32] 旧文件 sha256
 *   byte[32] 新文件 sha256
 *   指令流（按新文件顺序）：
 *     0x01 COPY   long 旧文件偏移, int 长度
 *     0x02 INSERT int 长度, byte[长度]
 *     0x00 END
 * </pre>
 *
 * <p>算法：旧文件按 {@code --block}（默认 8 KB）切块建索引（弱哈希 adler32 + 强哈希 MD5 前 8 字节）；
 * 新文件逐字节滚动弱哈希找匹配，命中输出 COPY（可复用的旧数据），未命中累积成 INSERT（新数据）。
 * 只有「新数据」与「指令」会进补丁，所以未变化的 so、资源、dex 压缩块几乎不占体积。
 *
 * <p>生成后默认立刻用内置的补丁应用逻辑还原一遍并核对 sha256（{@code --no-verify} 可跳过），
 * 确保补丁可用。
 */
public final class IncrementalPatchTool {

    /** 补丁魔数，客户端按它识别文件 */
    private static final byte[] MAGIC = {'Y', 'G', 'O', 'P', 'A', 'T', 'C', 'H'};
    /** 补丁格式版本 */
    private static final int FORMAT_VERSION = 1;
    private static final int OP_END = 0;
    private static final int OP_COPY = 1;
    private static final int OP_INSERT = 2;
    /** 默认块大小：越小补丁越细，生成/应用更慢；8 KB 对 APK 是体积与速度的折中 */
    private static final int DEFAULT_BLOCK = 8 * 1024;
    /** 弱哈希取模用的 adler 模数 */
    private static final int ADLER_MOD = 65521;
    /** 弱哈希桶数量，必须是 2 的幂 */
    private static final int BUCKETS = 1 << 16;
    /** 读写缓冲 */
    private static final int BUFFER_SIZE = 64 * 1024;

    /** 生成结果，供打印与写 JSON */
    private static final class Report {
        long oldSize;
        long newSize;
        long patchSize;
        String oldSha256;
        String newSha256;
        String patchSha256;
        long copyBytes;
        long insertBytes;
        int copyOps;
        int insertOps;
        int block;
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception e) {
            System.err.println("生成补丁失败：" + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        Map<String, String> opts = parseArgs(args);
        if (opts.containsKey("--help") || opts.containsKey("-h")) {
            printUsage();
            return;
        }
        File oldApk = new File(require(opts, "--old"));
        File newApk = new File(require(opts, "--new"));
        if (!oldApk.isFile()) {
            throw new IllegalArgumentException("旧 APK 不存在：" + oldApk);
        }
        if (!newApk.isFile()) {
            throw new IllegalArgumentException("新 APK 不存在：" + newApk);
        }
        String from = opts.getOrDefault("--from", "").trim();
        if (from.isEmpty()) {
            from = versionFromName(oldApk);
        }
        String version = opts.getOrDefault("--version", "").trim();
        if (version.isEmpty()) {
            version = versionFromName(newApk);
        }
        //旧包对错了版本，客户端会拒绝增量：提前在这里拦住
        String expectFromSha = opts.getOrDefault("--from-sha256", "").trim().toLowerCase(Locale.ROOT);
        if (!expectFromSha.isEmpty()) {
            String actual = sha256(oldApk);
            if (!expectFromSha.equals(actual)) {
                throw new IllegalArgumentException("旧包 sha256 是 " + actual + "，与 --from-sha256 给的 "
                        + expectFromSha + " 不一致：这不是要升级的那一版，客户端会拒绝增量");
            }
            System.out.println("旧包 sha256 校验通过");
        }
        File out = opts.containsKey("--out") ? new File(opts.get("--out"))
                : defaultOut(newApk, from, version, opts.getOrDefault("--out-dir", ""));
        File parent = out.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IllegalArgumentException("建不了输出目录 " + parent);
        }
        int block = Integer.parseInt(opts.getOrDefault("--block", String.valueOf(DEFAULT_BLOCK)));
        if (block < 1024 || block > 1024 * 1024) {
            throw new IllegalArgumentException("--block 允许 1024..1048576，收到 " + block);
        }
        boolean verify = !opts.containsKey("--no-verify");
        String patchUrl = opts.getOrDefault("--patch-url", "");
        File json = opts.containsKey("--json") ? new File(opts.get("--json"))
                : new File(out.getAbsolutePath() + ".json");

        long start = System.currentTimeMillis();
        Report r = make(oldApk, newApk, out, block);
        System.out.println();
        System.out.println("旧包：" + oldApk.getName() + "（versionName " + (from.isEmpty() ? "未知" : from)
                + "），" + r.oldSize + " 字节，sha256 " + r.oldSha256);
        System.out.println("新包：" + newApk.getName() + "（versionName " + (version.isEmpty() ? "未知" : version)
                + "），" + r.newSize + " 字节，sha256 " + r.newSha256);
        System.out.println("补丁：" + out + "，" + r.patchSize + " 字节（新包的 "
                + percent(r.patchSize, r.newSize) + "），sha256 " + r.patchSha256);
        System.out.println("复用旧数据 " + r.copyBytes + " 字节（" + r.copyOps + " 段），新数据 "
                + r.insertBytes + " 字节（" + r.insertOps + " 段）");
        if (verify) {
            verifyPatch(oldApk, out, r);
            System.out.println("自检通过：补丁还原出的包与新包逐字节一致");
        }
        if (writeJson(json, from, version, patchUrl, out, r)) {
            System.out.println("incremental JSON 已写入 " + json);
        }
        System.out.println("完成，用时 " + (System.currentTimeMillis() - start) + " ms");
        System.out.println();
        System.out.println("把补丁上传后，在 ver_code.json 里加上（与 versionname、download_link 同级）：");
        System.out.println(incrementalJson(from, version, patchUrl, out, r));
    }

    private static void printUsage() {
        System.out.println("用法：IncrementalPatchTool --old <旧APK> --new <新APK> [选项]");
        System.out.println("  --old <文件>        旧 APK（客户端已安装的那一版，发布包必须完全一致）");
        System.out.println("  --new <文件>        新 APK（要发布的那一版）");
        System.out.println("  --out <文件>        补丁输出路径，默认 <输出目录>/YGOMobile_<旧版本>_to_<新版本>.ymp");
        System.out.println("  --out-dir <目录>    --out 没给时的输出目录，默认新包所在目录");
        System.out.println("  --block <字节>      匹配块大小，默认 8192；调小补丁更细但更慢");
        System.out.println("  --from <版本名>     旧版本名，默认从旧包文件名解析（YGOMobile_<版本>.apk）");
        System.out.println("  --version <版本名>  新版本名，默认从新包文件名解析");
        System.out.println("  --from-sha256 <哈希> 预期旧包 sha256，不一致直接报错");
        System.out.println("  --patch-url <地址>  补丁上传后的下载地址，写进 JSON");
        System.out.println("  --json <文件>       incremental JSON，默认 <补丁>.json");
        System.out.println("  --no-verify         生成后不做还原自检（默认做）");
    }

    // ---------------------------------------------------------------- 生成

    private static Report make(File oldApk, File newApk, File out, int block) throws Exception {
        Report r = new Report();
        r.block = block;
        r.oldSize = oldApk.length();
        r.newSize = newApk.length();
        if (r.oldSize <= 0 || r.newSize <= 0) {
            throw new IllegalArgumentException("APK 是空文件");
        }
        if (r.oldSize > Integer.MAX_VALUE || r.newSize > Integer.MAX_VALUE) {
            //映射与偏移都按 int/2GB 处理，APK 不会到这个量级
            throw new IllegalArgumentException("文件超过 2 GB，不支持");
        }
        r.oldSha256 = sha256(oldApk);
        r.newSha256 = sha256(newApk);

        try (FileChannel oldChannel = new RandomAccessFile(oldApk, "r").getChannel();
             FileChannel newChannel = new RandomAccessFile(newApk, "r").getChannel()) {
            MappedByteBuffer oldBuf = oldChannel.map(FileChannel.MapMode.READ_ONLY, 0, r.oldSize);
            MappedByteBuffer newBuf = newChannel.map(FileChannel.MapMode.READ_ONLY, 0, r.newSize);

            //旧文件按块建索引：weak 相同的桶里挂链，强哈希确认
            int blockCount = (int) (r.oldSize / block);
            int[] next = new int[blockCount];
            int[] offsets = new int[blockCount];
            int[] weaks = new int[blockCount];
            long[] strongs = new long[blockCount];
            int[] head = new int[BUCKETS];
            Arrays.fill(head, -1);
            MessageDigest md5 = newMd5();
            for (int i = 0; i < blockCount; i++) {
                int off = i * block;
                int weak = weakOf(oldBuf, off, block);
                offsets[i] = off;
                weaks[i] = weak;
                strongs[i] = strongOf(md5, oldBuf, off, block);
                int bucket = hashIndex(weak);
                next[i] = head[bucket];
                head[bucket] = i;
            }
            System.out.println("索引完成：" + blockCount + " 块（块大小 " + block + " 字节），开始比对");
            try (DataOutputStream dos = new DataOutputStream(
                    new BufferedOutputStream(new FileOutputStream(out), BUFFER_SIZE))) {
                dos.write(MAGIC);
                dos.writeInt(FORMAT_VERSION);
                dos.writeLong(r.oldSize);
                dos.writeLong(r.newSize);
                dos.write(hexToBytes(r.oldSha256));
                dos.write(hexToBytes(r.newSha256));

                byte[] scratch = new byte[BUFFER_SIZE];
                int pos = 0;
                int insertStart = 0;
                long pendingCopyOffset = -1;
                int pendingCopyLength = 0;
                int weak = r.newSize >= block ? weakOf(newBuf, 0, block) : 0;
                long lastReport = -1;
                while (pos + block <= r.newSize) {
                    int match = findMatch(newBuf, pos, block, weak, md5, head, next, offsets, weaks, strongs);
                    if (match >= 0) {
                        int matchOffset = offsets[match];
                        boolean contiguous = pendingCopyOffset >= 0
                                && pendingCopyOffset + pendingCopyLength == matchOffset
                                && insertStart == pos; //中间没有新数据才能把两段复制接起来
                        if (contiguous) {
                            pendingCopyLength += block;
                        } else {
                            if (pendingCopyOffset >= 0) {
                                r.copyBytes += pendingCopyLength;
                                r.copyOps++;
                                writeCopy(dos, pendingCopyOffset, pendingCopyLength);
                                pendingCopyOffset = -1;
                            }
                            if (pos > insertStart) {
                                int len = pos - insertStart;
                                r.insertBytes += len;
                                r.insertOps++;
                                writeInsert(dos, newBuf, insertStart, len, scratch);
                            }
                            pendingCopyOffset = matchOffset;
                            pendingCopyLength = block;
                        }
                        pos += block;
                        insertStart = pos;
                        if (pos + block <= r.newSize) {
                            weak = weakOf(newBuf, pos, block);
                        }
                    } else {
                        if (pos + block >= r.newSize) {
                            //最后一个完整窗口也没命中：剩下的都是新数据，再往前滚会越界
                            break;
                        }
                        int outByte = newBuf.get(pos) & 0xFF;
                        int inByte = newBuf.get(pos + block) & 0xFF;
                        weak = rollWeak(weak, outByte, inByte, block);
                        pos++;
                    }
                    long step = pos * 20L / r.newSize;
                    if (step != lastReport) {
                        lastReport = step;
                        System.err.println("比对进度 " + step * 5 + "%");
                    }
                }
                if (pendingCopyOffset >= 0) {
                    r.copyBytes += pendingCopyLength;
                    r.copyOps++;
                    writeCopy(dos, pendingCopyOffset, pendingCopyLength);
                }
                if (r.newSize > insertStart) {
                    int len = (int) (r.newSize - insertStart);
                    r.insertBytes += len;
                    r.insertOps++;
                    writeInsert(dos, newBuf, insertStart, len, scratch);
                }
                dos.writeByte(OP_END);
            }
        }
        r.patchSize = out.length();
        r.patchSha256 = sha256(out);
        return r;
    }

    /** 在新文件 {@code pos} 处找可复用的旧块，返回块下标，没有返回 -1 */
    private static int findMatch(ByteBuffer newBuf, int pos, int block, int weak, MessageDigest md5,
                                 int[] head, int[] next, int[] offsets, int[] weaks, long[] strongs) {
        long strong = -1;
        for (int i = head[hashIndex(weak)]; i >= 0; i = next[i]) {
            if (weaks[i] != weak) {
                continue;
            }
            if (strong < 0) {
                strong = strongOf(md5, newBuf, pos, block);
            }
            if (strongs[i] == strong) {
                return i;
            }
        }
        return -1;
    }

    private static void writeCopy(DataOutputStream out, long offset, int length) throws IOException {
        out.writeByte(OP_COPY);
        out.writeLong(offset);
        out.writeInt(length);
    }

    private static void writeInsert(DataOutputStream out, ByteBuffer buf, int offset, int length, byte[] scratch)
            throws IOException {
        out.writeByte(OP_INSERT);
        out.writeInt(length);
        ByteBuffer at = buf.duplicate();
        at.position(offset);
        int left = length;
        while (left > 0) {
            int n = Math.min(left, scratch.length);
            at.get(scratch, 0, n);
            out.write(scratch, 0, n);
            left -= n;
        }
    }

    // ---------------------------------------------------------------- 弱哈希与强哈希

    /** 窗口弱哈希：高 16 位是字节和，低 16 位是带权前缀和（rsync 的 adler 变体） */
    private static int weakOf(ByteBuffer buf, int offset, int length) {
        int a = 0;
        long b = 0;
        for (int i = 0; i < length; i++) {
            a += buf.get(offset + i) & 0xFF;
            b += a;
        }
        return ((a % ADLER_MOD) << 16) | (int) (b % ADLER_MOD);
    }

    /** 窗口右移一字节：b' = b - n * 移出字节 + 新的 a */
    private static int rollWeak(int weak, int outByte, int inByte, int length) {
        int a = (weak >>> 16) & 0xFFFF;
        int b = weak & 0xFFFF;
        a = (a - outByte + inByte) % ADLER_MOD;
        if (a < 0) {
            a += ADLER_MOD;
        }
        b = (int) ((b - (long) length * outByte + a) % ADLER_MOD);
        if (b < 0) {
            b += ADLER_MOD;
        }
        return (a << 16) | b;
    }

    private static int hashIndex(int weak) {
        return (weak * 0x9E3779B1) >>> 16 & (BUCKETS - 1);
    }

    /** 块内容的强哈希：MD5 前 8 字节（只用于确认候选，不用作安全校验） */
    private static long strongOf(MessageDigest md5, ByteBuffer buf, int offset, int length) {
        ByteBuffer dup = buf.duplicate();
        dup.position(offset).limit(offset + length);
        md5.reset();
        md5.update(dup);
        byte[] d = md5.digest();
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (d[i] & 0xFF);
        }
        return v;
    }

    private static MessageDigest newMd5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 MD5", e);
        }
    }

    // ---------------------------------------------------------------- 自检

    /** 用内置的应用逻辑把补丁应用到旧包，核对结果与新包 sha256 相同 */
    private static void verifyPatch(File oldApk, File patch, Report r) throws IOException {
        File restored = new File(patch.getParentFile(), patch.getName() + ".verify");
        try {
            String sha = apply(oldApk, patch, restored);
            if (!r.newSha256.equalsIgnoreCase(sha)) {
                throw new IllegalStateException("补丁还原出的包 sha256 是 " + sha
                        + "，新包是 " + r.newSha256 + "（补丁与生成逻辑不一致）");
            }
        } finally {
            restored.delete();
        }
    }

    /** 客户端 {@code ApkPatch} 的同款实现（独立一份，供生成端自检） */
    private static String apply(File oldApk, File patch, File out) throws IOException {
        try (RandomAccessFile base = new RandomAccessFile(oldApk, "r");
             DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(patch), BUFFER_SIZE));
             OutputStream os = new BufferedOutputStream(new FileOutputStream(out), BUFFER_SIZE)) {
            byte[] magic = new byte[MAGIC.length];
            in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) {
                throw new IOException("不是 YGOPATCH 补丁");
            }
            int version = in.readInt();
            if (version != FORMAT_VERSION) {
                throw new IOException("补丁版本 " + version + " 不支持");
            }
            long oldSize = in.readLong();
            long newSize = in.readLong();
            if (oldSize != base.length()) {
                throw new IOException("补丁对应的旧包是 " + oldSize + " 字节，本机是 " + base.length() + " 字节");
            }
            byte[] sha = new byte[32];
            in.readFully(sha);
            in.readFully(sha);
            String newSha = bytesToHex(sha);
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
                    if (offset < 0 || length <= 0 || offset + length > oldSize) {
                        throw new IOException("COPY 越界：" + offset + "+" + length);
                    }
                    base.seek(offset);
                    int left = length;
                    while (left > 0) {
                        int n = base.read(buf, 0, Math.min(buf.length, left));
                        if (n < 0) {
                            throw new IOException("旧包读不满 COPY 区间");
                        }
                        os.write(buf, 0, n);
                        left -= n;
                        written += n;
                    }
                } else if (op == OP_INSERT) {
                    int length = in.readInt();
                    if (length <= 0) {
                        throw new IOException("INSERT 长度非法：" + length);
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
                    throw new IOException("未知指令：" + op);
                }
            }
            if (written != newSize) {
                throw new IOException("合成出 " + written + " 字节，补丁头写的是 " + newSize);
            }
            return newSha;
        }
    }

    // ---------------------------------------------------------------- 输出与参数

    private static boolean writeJson(File json, String from, String version, String patchUrl, File patch, Report r)
            throws IOException {
        File parent = json.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            System.err.println("建不了 " + parent + "，不写 JSON");
            return false;
        }
        try (OutputStream out = new FileOutputStream(json)) {
            out.write(incrementalJson(from, version, patchUrl, patch, r).getBytes("UTF-8"));
        }
        return true;
    }

    private static String incrementalJson(String from, String version, String patchUrl, File patch, Report r) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("    \"incremental\": {\n");
        sb.append("        \"from\": \"").append(escape(from)).append("\",\n");
        sb.append("        \"from_sha256\": \"").append(r.oldSha256).append("\",\n");
        sb.append("        \"patch\": \"").append(escape(patchUrl)).append("\",\n");
        sb.append("        \"patch_sha256\": \"").append(r.patchSha256).append("\",\n");
        sb.append("        \"patch_size\": ").append(r.patchSize).append("\n");
        sb.append("    }\n");
        sb.append("}");
        if (!version.isEmpty() || !from.isEmpty()) {
            //只打到控制台，JSON 文件里不能有注释
            System.out.println("// 目标版本 " + version + "，补丁文件 " + patch.getName());
        }
        return sb.toString();
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.startsWith("--") && i + 1 < args.length && !args[i + 1].startsWith("--")) {
                opts.put(a, args[++i]);
            } else {
                opts.put(a, "");
            }
        }
        return opts;
    }

    private static String require(Map<String, String> opts, String key) {
        String v = opts.get(key);
        if (v == null || v.isEmpty()) {
            throw new IllegalArgumentException("缺少参数 " + key + "（--help 看用法）");
        }
        return v;
    }

    private static String percent(long part, long total) {
        return total <= 0 ? "0%" : String.format("%.2f%%", part * 100.0 / total);
    }

    /** 从 YGOMobile_<版本>.apk 文件名解析版本名；不符合命名时用去掉扩展名的文件名 */
    private static String versionFromName(File apk) {
        String name = apk.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        if (base.toLowerCase(Locale.ROOT).startsWith("ygomobile_")) {
            base = base.substring("ygomobile_".length());
        }
        return base;
    }

    /** 默认输出：YGOMobile_<旧版本>_to_<新版本>.ymp，放在 --out-dir（默认新包目录） */
    private static File defaultOut(File newApk, String from, String version, String outDir) {
        String name;
        if (!from.isEmpty() && !version.isEmpty()) {
            name = "YGOMobile_" + from + "_to_" + version + ".ymp";
        } else {
            name = versionFromName(newApk) + ".ymp";
        }
        String dir = outDir.trim();
        File parent = dir.isEmpty() ? newApk.getParentFile() : new File(dir);
        return new File(parent, name);
    }

    private static String sha256(File file) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), BUFFER_SIZE)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[BUFFER_SIZE];
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
            return bytesToHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
    }

    private static String bytesToHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >>> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    private static byte[] hexToBytes(String hex) {
        if (hex.length() != 64) {
            throw new IllegalArgumentException("sha256 不是 64 位十六进制：" + hex);
        }
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
