package cn.garymb.ygomobile.utils;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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
 * <p>补丁格式（大端，YGOPATCH v1/v2）：
 * <pre>
 *   magic   8 字节 "YGOPATCH"
 *   int     版本 = 1（纯块差分）或 2（增加 zip 成员级差分）
 *   long    旧文件大小
 *   long    新文件大小
 *   byte[32] 旧文件 sha256
 *   byte[32] 新文件 sha256
 *   指令流（按新文件顺序）：
 *     0x01 COPY   long 旧文件偏移, int 长度
 *     0x02 INSERT int 长度, byte[长度]
 *     0x03 ZIP_REBUILD  zip 资产的成员级差分：
 *            long 旧包中该资产的偏移, int 旧资产长度, byte 旧资产压缩方式(0=stored,8=deflate)
 *            int 新资产长度, int 成员数
 *            每个成员分 local header、data 两段，每段：byte 方式(0=旧 zip 同段复制, 1=补丁携带)
 *              方式 0：int 旧 zip 内偏移, int 长度
 *              方式 1：int 长度, byte[长度]
 *            int 尾部长度, byte[长度]（中央目录 + EOCD）
 *     0x00 END
 * </pre>
 *
 * <p>算法：旧文件按 {@code --block}（默认 8 KB）切块建索引（弱哈希 adler32 + 强哈希 MD5 前 8 字节）；
 * 新文件逐字节滚动弱哈希找匹配，命中输出 COPY（可复用的旧数据），未命中累积成 INSERT（新数据）。
 * 只有「新数据」与「指令」会进补丁，所以未变化的 so、资源、dex 压缩块几乎不占体积。
 *
 * <p>APK 里以 stored 存放的 zip 资产（assets/data/pics.zip、scripts.zip）不按压缩字节整段比对，
 * 而是拆到成员级：图片/脚本没变就引用旧 zip 里同名成员的 local block，只有变化、新增的成员
 * 与中央目录会进补丁，删掉的成员自然消失。生成前要把这两个资产以 stored 打进 APK
 * （mobile/build.gradle 的 noCompress 'zip' + normalizeAssetZips），否则外层压缩流会整体变化。
 *
 * <p>生成后默认立刻用客户端同款应用逻辑（{@link ApkPatch}）还原一遍并核对 sha256
 * （{@code --no-verify} 可跳过），确保补丁可用。
 */
public final class IncrementalPatchTool {

    /** 补丁魔数，客户端按它识别文件 */
    private static final byte[] MAGIC = {'Y', 'G', 'O', 'P', 'A', 'T', 'C', 'H'};
    /** 补丁格式版本：纯块差分，旧版客户端也支持 */
    private static final int FORMAT_VERSION_COPY = 1;
    /** 补丁格式版本：增加 zip 成员级差分，新版客户端才支持 */
    private static final int FORMAT_VERSION_ZIP = 2;
    private static final int OP_END = 0;
    private static final int OP_COPY = 1;
    private static final int OP_INSERT = 2;
    private static final int OP_ZIP_REBUILD = 3;
    /** zip 成员：从旧 zip 复制同名 local block */
    private static final int MEMBER_COPY = 0;
    /** zip 成员：补丁携带 local block */
    private static final int MEMBER_RAW = 1;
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
        /** zip 成员级差分：复用的字节与成员数 */
        long zipCopyBytes;
        /** zip 成员级差分：补丁携带的字节（含中央目录） */
        long zipRawBytes;
        /** zip 成员级差分：处理的成员数 */
        long zipMembers;
    }

    /** APK 内一个条目的数据区（压缩数据）位置 */
    private static final class EntryData {
        int method;
        long dataStart;
        int dataLength;

        EntryData(int method, long dataStart, int dataLength) {
            this.method = method;
            this.dataStart = dataStart;
            this.dataLength = dataLength;
        }
    }

    /** zip 成员级差分里一个成员的计划：local header 与 data 分两段各自决定复用还是携带 */
    private static final class MemberPlan {
        int headerMode;
        int headerOldOffset;
        int headerLength;
        long headerNewOffset;
        int dataMode;
        int dataOldOffset;
        int dataLength;
        long dataNewOffset;
    }

    /** 一个 stored zip 资产的成员级差分计划 */
    private static final class ZipPlan {
        /** 新 APK 里该资产数据区的起点与长度 */
        long start;
        int length;
        /** 旧 APK 里同名资产的数据区 */
        long oldEntryOffset;
        int oldEntryLength;
        int oldMethod;
        List<MemberPlan> members;
        /** 尾部（中央目录 + EOCD）在新 zip 字节流里的位置与长度 */
        long tailOffset;
        int tailLength;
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
        //从 APK 二进制 AndroidManifest.xml 读真实版本：只看文件名会把同版本包配成 _to_ 同名补丁
        ApkVersion oldInfo = readApkVersion(oldApk);
        ApkVersion newInfo = readApkVersion(newApk);
        if (newInfo.versionCode <= oldInfo.versionCode) {
            throw new IllegalArgumentException("新包 versionCode（" + newInfo.versionCode + "，versionName "
                    + newInfo.versionName + "）必须大于旧包 versionCode（" + oldInfo.versionCode + "，versionName "
                    + oldInfo.versionName + "）：客户端会拒绝安装 versionCode 不递增的包");
        }
        String from = opts.getOrDefault("--from", "").trim();
        if (from.isEmpty()) {
            from = !oldInfo.versionName.isEmpty() ? oldInfo.versionName : versionFromName(oldApk);
        }
        String version = opts.getOrDefault("--version", "").trim();
        if (version.isEmpty()) {
            version = !newInfo.versionName.isEmpty() ? newInfo.versionName : versionFromName(newApk);
        }
        String oldFileVersion = versionFromName(oldApk);
        if (!oldFileVersion.isEmpty() && !oldFileVersion.equals(oldInfo.versionName)) {
            System.out.println("提示：旧包文件名版本 " + oldFileVersion + " 与 manifest versionName "
                    + oldInfo.versionName + " 不同，JSON 的 from 取 " + from);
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
        int formatVersion = Integer.parseInt(opts.getOrDefault("--format-version", String.valueOf(FORMAT_VERSION_ZIP)));
        if (formatVersion != FORMAT_VERSION_COPY && formatVersion != FORMAT_VERSION_ZIP) {
            throw new IllegalArgumentException("--format-version 允许 1 或 2，收到 " + formatVersion);
        }
        boolean verify = !opts.containsKey("--no-verify");
        String patchUrl = opts.getOrDefault("--patch-url", "").trim();
        String downloadUrl = opts.getOrDefault("--download-url", "").trim();
        File json = opts.containsKey("--json") ? new File(opts.get("--json"))
                : new File(out.getAbsolutePath() + ".json");

        long start = System.currentTimeMillis();
        Report r = make(oldApk, newApk, out, block, formatVersion);
        System.out.println();
        System.out.println("旧包：" + oldApk.getName() + "（versionName " + (from.isEmpty() ? "未知" : from)
                + "，versionCode " + oldInfo.versionCode + "），" + r.oldSize + " 字节，sha256 " + r.oldSha256);
        System.out.println("新包：" + newApk.getName() + "（versionName " + (version.isEmpty() ? "未知" : version)
                + "，versionCode " + newInfo.versionCode + "），" + r.newSize + " 字节，sha256 " + r.newSha256);
        System.out.println("补丁：" + out + "，" + r.patchSize + " 字节（新包的 "
                + percent(r.patchSize, r.newSize) + "），sha256 " + r.patchSha256
                + "，格式版本 " + formatVersion + (formatVersion == FORMAT_VERSION_COPY ? "（旧版兼容，无 zip 成员级差分）" : ""));
        System.out.println("复用旧数据 " + r.copyBytes + " 字节（" + r.copyOps + " 段），新数据 "
                + r.insertBytes + " 字节（" + r.insertOps + " 段）");
        if (r.zipMembers > 0) {
            System.out.println("其中 zip 成员级差分：" + r.zipMembers + " 个成员，复用 " + r.zipCopyBytes
                    + " 字节，新数据 " + r.zipRawBytes + " 字节（含中央目录）");
        }
        if (verify) {
            verifyPatch(oldApk, out, r);
            System.out.println("自检通过：补丁还原出的包与新包逐字节一致");
        }
        if (patchUrl.isEmpty()) {
            System.out.println("警告：未指定 --patch-url，JSON 里的 patch 为空，客户端会忽略增量直接下完整包；"
                    + "补丁上传后请填上地址，或生成时加 -PpatchUrl=<补丁下载地址>");
        }
        String jsonText = verCodeJson(from, version, patchUrl, downloadUrl, r);
        if (writeJson(json, jsonText)) {
            System.out.println("增量 JSON 已写入 " + json);
        }
        System.out.println("完成，用时 " + (System.currentTimeMillis() - start) + " ms");
        System.out.println();
        System.out.println("下面是 ver_code.json 的增量相关字段（应用内更新弹窗要求 versionname 比本机新、"
                + "download_link 数组非空；并入现有 ver_code.json 时请保留/合并原有字段）：");
        System.out.println(jsonText);
    }

    private static void printUsage() {
        System.out.println("用法：IncrementalPatchTool --old <旧APK> --new <新APK> [选项]");
        System.out.println("  --old <文件>        旧 APK（必须是对外发布的最终签名包，客户端安装包与它逐字节一致才能增量）");
        System.out.println("  --new <文件>        新 APK（要发布的那一版，必须是对外发布的最终签名包）");
        System.out.println("  --out <文件>        补丁输出路径，默认 <输出目录>/YGOMobile_<旧版本>_to_<新版本>.ymp");
        System.out.println("  --out-dir <目录>    --out 没给时的输出目录，默认新包所在目录");
        System.out.println("  --block <字节>      匹配块大小，默认 8192；调小补丁更细但更慢");
        System.out.println("  --from <版本名>     旧版本名，默认取旧包 manifest versionName（其次文件名）");
        System.out.println("  --version <版本名>  新版本名，默认取新包 manifest versionName（其次文件名）");
        System.out.println("  --format-version <1|2>  补丁格式版本，默认 2。");
        System.out.println("                      1=纯块差分（旧版 APP 也能应用）；2=zip 成员级差分（更小，仅新版 APP 支持）");
        System.out.println("  --from-sha256 <哈希> 预期旧包 sha256，不一致直接报错");
        System.out.println("  --patch-url <地址>  补丁上传后的下载地址，写进 JSON 的 incremental.patch");
        System.out.println("  --download-url <地址> 新完整包下载地址，写进 JSON 的 download_link 数组");
        System.out.println("  --json <文件>       ver_code.json 片段 JSON，默认 <补丁>.json");
        System.out.println("  --no-verify         生成后不做还原自检（默认做）");
        System.out.println();
        System.out.println("APK 里 stored 存放的 zip 资产（pics.zip、scripts.zip）会按成员级差分：");
        System.out.println("只携带变化/新增的成员与中央目录，未变化的成员直接引用旧 zip。");
        System.out.println();
        System.out.println("注意：如果目标用户当前安装的是旧版 APP（补丁格式版本 1），需要用");
        System.out.println("      --format-version 1 生成兼容补丁；新版 APP 后续更新可用默认格式 2。");
    }

    // ---------------------------------------------------------------- 生成

    private static Report make(File oldApk, File newApk, File out, int block, int formatVersion) throws Exception {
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
        if (r.oldSha256.equals(r.newSha256)) {
            throw new IllegalArgumentException("新旧 APK 的 sha256 完全相同（同一个包），无需生成增量补丁");
        }

        try (FileChannel oldChannel = new RandomAccessFile(oldApk, "r").getChannel();
             FileChannel newChannel = new RandomAccessFile(newApk, "r").getChannel()) {
            MappedByteBuffer oldBuf = oldChannel.map(FileChannel.MapMode.READ_ONLY, 0, r.oldSize);
            MappedByteBuffer newBuf = newChannel.map(FileChannel.MapMode.READ_ONLY, 0, r.newSize);

            //先规划 store 的 zip 资产：这些区间走成员级差分，其余仍按块匹配
            cleanStaleTempFiles(out.getAbsoluteFile().getParentFile());
            List<File> tempZips = new ArrayList<>();
            // formatVersion == 1 时跳过 zip 成员级差分，全走块匹配，保证旧版客户端可应用
            List<ZipPlan> plans = formatVersion >= FORMAT_VERSION_ZIP
                    ? planZips(oldBuf, newBuf, tempZips)
                    : Collections.emptyList();

            try (DataOutputStream dos = new DataOutputStream(
                    new BufferedOutputStream(new FileOutputStream(out), BUFFER_SIZE))) {
                dos.write(MAGIC);
                dos.writeInt(formatVersion);
                dos.writeLong(r.oldSize);
                dos.writeLong(r.newSize);
                dos.write(hexToBytes(r.oldSha256));
                dos.write(hexToBytes(r.newSha256));

                Matcher matcher = new Matcher(oldBuf, newBuf, block, dos, r);
                long pos = 0;
                for (ZipPlan plan : plans) {
                    if (plan.start < pos) {
                        continue;
                    }
                    matcher.match((int) pos, (int) plan.start);
                    writeZipRebuild(dos, plan, newBuf, r);
                    pos = plan.start + plan.length;
                }
                matcher.match((int) pos, (int) r.newSize);
                dos.writeByte(OP_END);
            }

            //写完立即清理解压旧 zip 留下的临时文件（planZips 栈已弹出，映射不可达，GC 后能删）
            for (File tempZip : tempZips) {
                ApkPatch.deleteTempFile(tempZip);
            }
        }
        r.patchSize = out.length();
        r.patchSha256 = sha256(out);
        return r;
    }

    /**
     * 找出新 APK 里 stored 且结构可解析的 zip 资产（pics.zip、scripts.zip 等），
     * 与旧包里同名资产做成员级差分。解析不了、旧包没有、成员为空的条目跳过（回退整段块匹配）。
     */
    private static List<ZipPlan> planZips(MappedByteBuffer oldBuf, MappedByteBuffer newBuf, List<File> tempZips)
            throws IOException {
        ApkZip oldApk = ApkZip.parse(oldBuf);
        ApkZip newApk = ApkZip.parse(newBuf);
        if (oldApk == null || newApk == null) {
            return Collections.emptyList();
        }
        Map<String, EntryData> oldEntries = new HashMap<>();
        for (ApkZip.Member m : oldApk.members) {
            EntryData data = entryDataOf(oldBuf, m);
            if (data != null) {
                oldEntries.put(m.name, data);
            }
        }
        List<ZipPlan> plans = new ArrayList<>();
        for (ApkZip.Member newMember : newApk.members) {
            EntryData newEntry = entryDataOf(newBuf, newMember);
            if (newEntry == null || newEntry.method != 0 || newEntry.dataLength < 22) {
                continue;
            }
            ByteBuffer newZip = slice(newBuf, newEntry.dataStart, newEntry.dataLength);
            ApkZip newLayout = ApkZip.parse(newZip);
            if (newLayout == null || newLayout.members.isEmpty()) {
                continue;
            }
            EntryData oldEntry = oldEntries.get(newMember.name);
            if (oldEntry == null) {
                continue;
            }
            File tempZip = null;
            try {
                ByteBuffer oldZip;
                if (oldEntry.method == 0) {
                    oldZip = slice(oldBuf, oldEntry.dataStart, oldEntry.dataLength);
                } else if (oldEntry.method == 8) {
                    //旧包的 zip 资产是压缩存放的，先解压成临时文件再随机访问
                    tempZip = decompressToFile(oldBuf, oldEntry.dataStart, oldEntry.dataLength);
                    if (tempZip == null) {
                        continue;
                    }
                    oldZip = mapFile(tempZip);
                } else {
                    continue;
                }
                ApkZip oldLayout = ApkZip.parse(oldZip);
                if (oldLayout == null) {
                    continue;
                }
                ZipPlan plan = buildZipPlan(newEntry, newZip, newLayout, oldEntry, oldZip, oldLayout);
                if (plan != null) {
                    plans.add(plan);
                }
            } finally {
                if (tempZip != null && !tempZip.delete()) {
                    //映射还活着时删不掉，交给 make 收尾时 GC 后重试
                    tempZips.add(tempZip);
                }
            }
        }
        plans.sort(Comparator.comparingLong(p -> p.start));
        return plans;
    }

    /** 逐个成员比对：local header 与 data 分两段，哪段字节相同就引用旧 zip，否则由补丁携带 */
    private static ZipPlan buildZipPlan(EntryData newEntry, ByteBuffer newZip, ApkZip newLayout,
                                        EntryData oldEntry, ByteBuffer oldZip, ApkZip oldLayout) {
        List<MemberPlan> members = new ArrayList<>(newLayout.members.size());
        for (ApkZip.Member newMember : newLayout.members) {
            ApkZip.Member oldMember = oldLayout.byName.get(newMember.name);
            int newHeader = localHeaderLength(newZip, newMember.offset);
            int oldHeader = oldMember == null ? -1 : localHeaderLength(oldZip, oldMember.offset);
            MemberPlan plan = new MemberPlan();
            if (oldMember == null || newHeader <= 0 || oldHeader <= 0
                    || newHeader > newMember.length || oldHeader > oldMember.length) {
                //头解析不了：整块携带，data 段为空
                plan.headerMode = MEMBER_RAW;
                plan.headerLength = newMember.length;
                plan.headerNewOffset = newEntry.dataStart + newMember.offset;
                plan.dataMode = MEMBER_RAW;
                members.add(plan);
                continue;
            }
            int newData = newMember.length - newHeader;
            int oldData = oldMember.length - oldHeader;
            boolean headerSame = newHeader == oldHeader
                    && sameBytes(newZip, newMember.offset, oldZip, oldMember.offset, newHeader);
            if (headerSame) {
                plan.headerMode = MEMBER_COPY;
                plan.headerOldOffset = oldMember.offset;
                plan.headerLength = newHeader;
            } else {
                plan.headerMode = MEMBER_RAW;
                plan.headerLength = newHeader;
                plan.headerNewOffset = newEntry.dataStart + newMember.offset;
            }
            boolean dataSame = newData == oldData
                    && sameBytes(newZip, newMember.offset + newHeader, oldZip, oldMember.offset + oldHeader, newData);
            if (dataSame) {
                plan.dataMode = MEMBER_COPY;
                plan.dataOldOffset = oldMember.offset + oldHeader;
                plan.dataLength = newData;
            } else {
                plan.dataMode = MEMBER_RAW;
                plan.dataLength = newData;
                plan.dataNewOffset = newEntry.dataStart + newMember.offset + newHeader;
            }
            members.add(plan);
        }
        ZipPlan plan = new ZipPlan();
        plan.start = newEntry.dataStart;
        plan.length = newEntry.dataLength;
        plan.oldEntryOffset = oldEntry.dataStart;
        plan.oldEntryLength = oldEntry.dataLength;
        plan.oldMethod = oldEntry.method;
        plan.members = members;
        plan.tailOffset = newEntry.dataStart + newLayout.tailOffset;
        plan.tailLength = newLayout.size - newLayout.tailOffset;
        return plan;
    }

    /** 写一条 zip 成员级差分指令 */
    private static void writeZipRebuild(DataOutputStream dos, ZipPlan plan, ByteBuffer newBuf, Report r)
            throws IOException {
        dos.writeByte(OP_ZIP_REBUILD);
        dos.writeLong(plan.oldEntryOffset);
        dos.writeInt(plan.oldEntryLength);
        dos.writeByte(plan.oldMethod);
        dos.writeInt(plan.length);
        dos.writeInt(plan.members.size());
        for (MemberPlan member : plan.members) {
            writeSegment(dos, member.headerMode, member.headerOldOffset, member.headerLength,
                    member.headerNewOffset, newBuf, r);
            writeSegment(dos, member.dataMode, member.dataOldOffset, member.dataLength,
                    member.dataNewOffset, newBuf, r);
        }
        dos.writeInt(plan.tailLength);
        copyFromBuffer(dos, newBuf, plan.tailOffset, plan.tailLength);
        r.insertBytes += plan.tailLength;
        r.zipRawBytes += plan.tailLength;
        r.zipMembers += plan.members.size();
    }

    /** 写成员的一段（local header 或 data）：COPY 引用旧 zip，RAW 携带新字节 */
    private static void writeSegment(DataOutputStream dos, int mode, int oldOffset, int length, long newOffset,
                                     ByteBuffer newBuf, Report r) throws IOException {
        dos.writeByte(mode);
        if (mode == MEMBER_COPY) {
            dos.writeInt(oldOffset);
            dos.writeInt(length);
            r.copyBytes += length;
            r.zipCopyBytes += length;
        } else {
            dos.writeInt(length);
            if (length > 0) {
                copyFromBuffer(dos, newBuf, newOffset, length);
            }
            r.insertBytes += length;
            r.zipRawBytes += length;
        }
    }

    /** local header 长度（30 + 文件名 + extra）；不是合法 local header 返回 -1 */
    private static int localHeaderLength(ByteBuffer zip, int offset) {
        if (offset < 0 || offset + 30L > zip.limit()) {
            return -1;
        }
        ByteBuffer view = zip.duplicate();
        view.order(ByteOrder.LITTLE_ENDIAN);
        view.position(offset);
        if (view.getInt() != 0x04034b50) {
            return -1;
        }
        view.position(offset + 26);
        int nameLength = view.getShort() & 0xFFFF;
        int extraLength = view.getShort() & 0xFFFF;
        return 30 + nameLength + extraLength;
    }

    /** 读 APK 里一个成员条目的数据区（local header 之后、压缩数据） */
    private static EntryData entryDataOf(ByteBuffer buf, ApkZip.Member member) {
        if (member.offset < 0 || member.offset + 30L > buf.limit()) {
            return null;
        }
        ByteBuffer view = buf.duplicate();
        view.order(ByteOrder.LITTLE_ENDIAN);
        view.position(member.offset);
        if (view.getInt() != 0x04034b50) {
            return null;
        }
        view.getShort();               //version needed
        view.getShort();               //flags
        int method = view.getShort() & 0xFFFF;
        view.getInt();                 //time + date
        view.getInt();                 //crc32
        int compressedSize = view.getInt();
        int uncompressedSize = view.getInt();
        int nameLength = view.getShort() & 0xFFFF;
        int extraLength = view.getShort() & 0xFFFF;
        long dataStart = member.offset + 30L + nameLength + extraLength;
        int dataLength = method == 0 ? uncompressedSize : compressedSize;
        if (dataLength < 0 || dataStart + dataLength > buf.limit()) {
            return null;
        }
        return new EntryData(method, dataStart, dataLength);
    }

    // ---------------------------------------------------------------- 块匹配

    /** 旧文件按块建索引，新文件滚动弱哈希找匹配；只在 [from, to) 区间内工作 */
    private static final class Matcher {
        private final MappedByteBuffer newBuf;
        private final int block;
        private final int[] head;
        private final int[] next;
        private final int[] offsets;
        private final int[] weaks;
        private final long[] strongs;
        private final MessageDigest md5 = newMd5();
        private final DataOutputStream dos;
        private final Report r;
        private final byte[] scratch = new byte[BUFFER_SIZE];

        Matcher(MappedByteBuffer oldBuf, MappedByteBuffer newBuf, int block, DataOutputStream dos, Report r) {
            this.newBuf = newBuf;
            this.block = block;
            this.dos = dos;
            this.r = r;
            int blockCount = (int) (oldBuf.limit() / block);
            next = new int[blockCount];
            offsets = new int[blockCount];
            weaks = new int[blockCount];
            strongs = new long[blockCount];
            head = new int[BUCKETS];
            Arrays.fill(head, -1);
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
        }

        void match(int from, int to) throws IOException {
            int pos = from;
            int insertStart = from;
            long pendingCopyOffset = -1;
            int pendingCopyLength = 0;
            int weak = pos + block <= to ? weakOf(newBuf, pos, block) : 0;
            while (pos + block <= to) {
                int match = findMatch(newBuf, pos, block, weak, md5, head, next, offsets, weaks, strongs);
                if (match >= 0) {
                    int matchOffset = offsets[match];
                    boolean contiguous = pendingCopyOffset >= 0
                            && pendingCopyOffset + pendingCopyLength == matchOffset
                            && insertStart == pos; //中间没有新数据才能把两段复制接起来
                    if (contiguous) {
                        pendingCopyLength += block;
                    } else {
                        flushPendingCopy(pendingCopyOffset, pendingCopyLength);
                        pendingCopyOffset = -1;
                        if (pos > insertStart) {
                            writeInsertRange(insertStart, pos);
                        }
                        pendingCopyOffset = matchOffset;
                        pendingCopyLength = block;
                    }
                    pos += block;
                    insertStart = pos;
                    if (pos + block <= to) {
                        weak = weakOf(newBuf, pos, block);
                    }
                } else {
                    if (pos + block >= to) {
                        //最后一个完整窗口也没命中：剩下的都是新数据，再往前滚会越界
                        break;
                    }
                    int outByte = newBuf.get(pos) & 0xFF;
                    int inByte = newBuf.get(pos + block) & 0xFF;
                    weak = rollWeak(weak, outByte, inByte, block);
                    pos++;
                }
            }
            flushPendingCopy(pendingCopyOffset, pendingCopyLength);
            if (to > insertStart) {
                writeInsertRange(insertStart, to);
            }
        }

        private void flushPendingCopy(long offset, int length) throws IOException {
            if (offset < 0 || length <= 0) {
                return;
            }
            r.copyBytes += length;
            r.copyOps++;
            writeCopy(dos, offset, length);
        }

        private void writeInsertRange(int from, int to) throws IOException {
            int length = to - from;
            if (length <= 0) {
                return;
            }
            r.insertBytes += length;
            r.insertOps++;
            writeInsert(dos, newBuf, from, length, scratch);
        }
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

    // ---------------------------------------------------------------- zip 辅助

    private static ByteBuffer slice(ByteBuffer buf, long offset, int length) {
        ByteBuffer view = buf.duplicate();
        view.position((int) offset).limit((int) offset + length);
        //再切一层，让返回缓冲的 position=0 对应区间起点（其余解析都按 0 起算的绝对索引）
        return view.slice();
    }

    private static void copyFromBuffer(DataOutputStream out, ByteBuffer buf, long offset, int length)
            throws IOException {
        ByteBuffer view = slice(buf, offset, length);
        byte[] chunk = new byte[BUFFER_SIZE];
        while (view.hasRemaining()) {
            int n = Math.min(chunk.length, view.remaining());
            view.get(chunk, 0, n);
            out.write(chunk, 0, n);
        }
    }

    /** 比较两段字节是否完全相同（成员级差分的复用判定） */
    private static boolean sameBytes(ByteBuffer a, int aOffset, ByteBuffer b, int bOffset, int length) {
        if (length <= 0) {
            return true;
        }
        ByteBuffer x = a.duplicate();
        x.position(aOffset).limit(aOffset + length);
        ByteBuffer y = b.duplicate();
        y.position(bOffset).limit(bOffset + length);
        byte[] bx = new byte[8192];
        byte[] by = new byte[8192];
        while (x.hasRemaining()) {
            int n = Math.min(bx.length, x.remaining());
            x.get(bx, 0, n);
            y.get(by, 0, n);
            for (int i = 0; i < n; i++) {
                if (bx[i] != by[i]) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 把映射里的 deflate 数据解压成临时文件（旧包的 zip 资产是压缩存放时用）；临时文件放系统临时目录 */
    private static File decompressToFile(ByteBuffer src, long dataStart, int dataLength) {
        File tmp = null;
        try {
            tmp = File.createTempFile("windiff", ".zip");
            ByteBuffer view = slice(src, dataStart, dataLength);
            byte[] in = new byte[BUFFER_SIZE];
            byte[] out = new byte[BUFFER_SIZE];
            //zip 条目里是 raw deflate（无 zlib 包头），nowrap 必须为 true
            Inflater inflater = new Inflater(true);
            try (OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp), BUFFER_SIZE)) {
                while (!inflater.finished()) {
                    if (inflater.needsInput()) {
                        int n = Math.min(in.length, view.remaining());
                        if (n <= 0) {
                            break;
                        }
                        view.get(in, 0, n);
                        inflater.setInput(in, 0, n);
                    }
                    int n = inflater.inflate(out);
                    if (n > 0) {
                        os.write(out, 0, n);
                    } else if (inflater.needsDictionary() || view.remaining() == 0) {
                        break;
                    }
                }
            } finally {
                inflater.end();
            }
            return tmp;
        } catch (IOException | java.util.zip.DataFormatException e) {
            System.err.println("解压旧包 zip 资产失败：" + e.getMessage());
            if (tmp != null) {
                tmp.delete();
            }
            return null;
        }
    }

    private static ByteBuffer mapFile(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            return raf.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, raf.length());
        }
    }

    /**
     * 清理临时 zip：输出目录里的是旧版本遗留（新版已改放系统临时目录，Windows 上映射后删不掉），
     * 见到就清；系统临时目录里的只清超过 1 小时的，避免误删其他进程正在用的文件。
     */
    private static void cleanStaleTempFiles(File outDir) {
        deleteTempZips(outDir, 0L);
        deleteTempZips(new File(System.getProperty("java.io.tmpdir", ".")), System.currentTimeMillis() - 3600_000L);
    }

    private static void deleteTempZips(File dir, long expireBefore) {
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            String name = file.getName();
            boolean temp = (name.startsWith("windiff") || name.startsWith("apkpatch"))
                    && (name.endsWith(".zip") || name.endsWith(".tmp"));
            if (!temp || file.lastModified() > expireBefore) {
                continue;
            }
            if (!file.delete()) {
                file.deleteOnExit();
            }
        }
    }

    // ---------------------------------------------------------------- 自检

    /** 用客户端同款应用逻辑（{@link ApkPatch}）把补丁应用到旧包，核对结果与新包 sha256 相同 */
    private static void verifyPatch(File oldApk, File patch, Report r) throws IOException {
        File restored = new File(patch.getParentFile(), patch.getName() + ".verify");
        try {
            ApkPatch.Header header = ApkPatch.apply(oldApk, patch, restored);
            if (!r.newSha256.equalsIgnoreCase(header.newSha256)) {
                throw new IllegalStateException("补丁头记录的新包 sha256 是 " + header.newSha256
                        + "，生成时是 " + r.newSha256);
            }
            String sha = sha256(restored);
            if (!r.newSha256.equalsIgnoreCase(sha)) {
                throw new IllegalStateException("补丁还原出的包 sha256 是 " + sha
                        + "，新包是 " + r.newSha256 + "（补丁与生成逻辑不一致）");
            }
        } finally {
            restored.delete();
        }
    }

    // ---------------------------------------------------------------- 输出与参数

    private static boolean writeJson(File json, String content) throws IOException {
        File parent = json.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            System.err.println("建不了 " + parent + "，不写 JSON");
            return false;
        }
        try (OutputStream out = new FileOutputStream(json)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return true;
    }

    /** 输出可直接对照并入 ver_code.json 的 JSON：versionname、新包整包 sha256、incremental，给了下载地址时附 download_link */
    private static String verCodeJson(String from, String version, String patchUrl, String downloadUrl, Report r) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("    \"versionname\": \"").append(escape(version)).append("\",\n");
        sb.append("    \"sha256\": \"").append(r.newSha256).append("\",\n");
        if (!downloadUrl.isEmpty()) {
            sb.append("    \"download_link\": [\"").append(escape(downloadUrl)).append("\"],\n");
        }
        sb.append("    \"incremental\": {\n");
        sb.append("        \"from\": \"").append(escape(from)).append("\",\n");
        sb.append("        \"from_sha256\": \"").append(r.oldSha256).append("\",\n");
        sb.append("        \"patch\": \"").append(escape(patchUrl)).append("\",\n");
        sb.append("        \"patch_sha256\": \"").append(r.patchSha256).append("\",\n");
        sb.append("        \"patch_size\": ").append(r.patchSize).append("\n");
        sb.append("    }\n");
        sb.append("}");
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

    // ---------------------------------------------------------------- APK manifest 版本读取

    private static final int RES_XML_TYPE = 0x0003;
    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int RES_XML_RESOURCE_MAP_TYPE = 0x0180;
    private static final int RES_XML_START_ELEMENT_TYPE = 0x0102;
    private static final int STRING_POOL_UTF8_FLAG = 0x100;
    private static final int TYPE_STRING = 0x03;
    private static final int TYPE_INT_DEC = 0x10;
    private static final int TYPE_INT_HEX = 0x11;
    /** android:versionCode / android:versionName 的资源 ID */
    private static final int RES_ID_VERSION_CODE = 0x0101021B;
    private static final int RES_ID_VERSION_NAME = 0x0101021C;

    private static final class ApkVersion {
        long versionCode = -1;
        String versionName = "";
    }

    /** 纯 Java 解析 APK 里二进制 AndroidManifest.xml 的 versionCode / versionName（不依赖 aapt） */
    private static ApkVersion readApkVersion(File apk) throws IOException {
        byte[] xml;
        try (ZipFile zip = new ZipFile(apk)) {
            ZipEntry entry = zip.getEntry("AndroidManifest.xml");
            if (entry == null) {
                throw new IllegalArgumentException(apk.getName() + " 里没有 AndroidManifest.xml");
            }
            long declared = entry.getSize();
            if (declared > 32 * 1024 * 1024) {
                throw new IllegalArgumentException("AndroidManifest.xml 异常大：" + declared);
            }
            try (InputStream in = new BufferedInputStream(zip.getInputStream(entry))) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(declared > 0 ? (int) declared : 65536);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                }
                xml = bos.toByteArray();
            }
        }
        try {
            return parseManifestVersion(xml);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("解析 " + apk.getName() + " 的 AndroidManifest.xml 失败：" + e.getMessage());
        }
    }

    private static ApkVersion parseManifestVersion(byte[] b) {
        ByteBuffer buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        if (buf.capacity() < 8 || u16(buf, 0) != RES_XML_TYPE) {
            throw new IllegalArgumentException("不是二进制 AndroidManifest.xml");
        }
        int fileEnd = (int) Math.min(u32(buf, 4), buf.capacity());
        String[] strings = new String[0];
        int[] resourceMap = new int[0];
        for (int pos = u16(buf, 2); pos + 8 <= fileEnd; ) {
            int type = u16(buf, pos);
            int headerSize = u16(buf, pos + 2);
            int chunkSize = (int) u32(buf, pos + 4);
            if (headerSize < 8 || chunkSize < headerSize || pos + chunkSize > fileEnd) {
                break;
            }
            if (type == RES_STRING_POOL_TYPE) {
                strings = readStringPool(buf, pos, headerSize, chunkSize);
            } else if (type == RES_XML_RESOURCE_MAP_TYPE) {
                int count = (chunkSize - headerSize) / 4;
                resourceMap = new int[count];
                for (int i = 0; i < count; i++) {
                    resourceMap[i] = (int) u32(buf, pos + headerSize + i * 4);
                }
            } else if (type == RES_XML_START_ELEMENT_TYPE) {
                String element = stringAt(strings, (int) u32(buf, pos + 20));
                if ("manifest".equals(element)) {
                    int attrExt = pos + 16;
                    int attrStart = u16(buf, attrExt + 8);
                    int attrSize = u16(buf, attrExt + 10);
                    int attrCount = u16(buf, attrExt + 12);
                    ApkVersion out = new ApkVersion();
                    if (attrSize >= 20) {
                        int attrPos = attrExt + attrStart;
                        for (int i = 0; i < attrCount && attrPos + 20 <= pos + chunkSize; i++, attrPos += attrSize) {
                            int nameIdx = (int) u32(buf, attrPos + 4);
                            long resId = nameIdx >= 0 && nameIdx < resourceMap.length
                                    ? (resourceMap[nameIdx] & 0xFFFFFFFFL) : 0L;
                            String attrName = stringAt(strings, nameIdx);
                            int rawValue = (int) u32(buf, attrPos + 8);
                            int dataType = u8(buf, attrPos + 15);
                            int data = (int) u32(buf, attrPos + 16);
                            if (resId == RES_ID_VERSION_CODE || "versionCode".equals(attrName)) {
                                out.versionCode = attrLong(buf, strings, rawValue, dataType, data);
                            } else if (resId == RES_ID_VERSION_NAME || "versionName".equals(attrName)) {
                                out.versionName = attrString(strings, rawValue, dataType, data);
                            }
                        }
                    }
                    if (out.versionCode < 0) {
                        throw new IllegalArgumentException("manifest 里没有找到有效的 versionCode");
                    }
                    return out;
                }
            }
            pos += chunkSize;
        }
        throw new IllegalArgumentException("没找到 <manifest> 标签");
    }

    private static long attrLong(ByteBuffer buf, String[] strings, int rawValue, int dataType, int data) {
        if (dataType == TYPE_INT_DEC || dataType == TYPE_INT_HEX) {
            return data & 0xFFFFFFFFL;
        }
        String text = rawValue >= 0 ? stringAt(strings, rawValue)
                : dataType == TYPE_STRING ? stringAt(strings, data) : null;
        if (text != null) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    private static String attrString(String[] strings, int rawValue, int dataType, int data) {
        if (rawValue >= 0) {
            return stringAt(strings, rawValue);
        }
        if (dataType == TYPE_STRING) {
            return stringAt(strings, data);
        }
        return Long.toString(data & 0xFFFFFFFFL);
    }

    private static String[] readStringPool(ByteBuffer buf, int pos, int headerSize, int chunkSize) {
        int count = (int) u32(buf, pos + 8);
        boolean utf8 = (u32(buf, pos + 16) & STRING_POOL_UTF8_FLAG) != 0;
        int stringsStart = (int) u32(buf, pos + 20);
        int stringsBase = pos + stringsStart;
        int offsetsBase = pos + headerSize;
        if (count < 0 || offsetsBase + (long) count * 4 > pos + chunkSize || stringsBase > pos + chunkSize) {
            throw new IllegalArgumentException("字符串池结构越界");
        }
        String[] out = new String[count];
        for (int i = 0; i < count; i++) {
            int off = stringsBase + (int) u32(buf, offsetsBase + i * 4);
            if (off >= pos + chunkSize) {
                throw new IllegalArgumentException("字符串偏移越界");
            }
            if (utf8) {
                //先跳过 u16 字符数（1~2 字节），再读 u8 字节数（1~2 字节）
                int p = off + (u8(buf, off) >= 0x80 ? 2 : 1);
                int first = u8(buf, p);
                int byteLen;
                int dataOff;
                if ((first & 0x80) != 0) {
                    byteLen = ((first & 0x7F) << 8) | u8(buf, p + 1);
                    dataOff = p + 2;
                } else {
                    byteLen = first;
                    dataOff = p + 1;
                }
                if (dataOff + byteLen > pos + chunkSize) {
                    throw new IllegalArgumentException("UTF-8 字符串长度越界");
                }
                out[i] = new String(buf.array(), dataOff, byteLen, StandardCharsets.UTF_8);
            } else {
                int first = u16(buf, off);
                int charCount;
                int dataOff;
                if ((first & 0x8000) != 0) {
                    charCount = ((first & 0x7FFF) << 16) | u16(buf, off + 2);
                    dataOff = off + 4;
                } else {
                    charCount = first;
                    dataOff = off + 2;
                }
                if (dataOff + (long) charCount * 2 > pos + chunkSize) {
                    throw new IllegalArgumentException("UTF-16 字符串长度越界");
                }
                out[i] = new String(buf.array(), dataOff, charCount * 2, StandardCharsets.UTF_16LE);
            }
        }
        return out;
    }

    private static String stringAt(String[] strings, int index) {
        return index >= 0 && index < strings.length && strings[index] != null ? strings[index] : "";
    }

    private static int u8(ByteBuffer buf, int off) {
        if (off < 0 || off >= buf.capacity()) {
            throw new IndexOutOfBoundsException("off=" + off);
        }
        return buf.get(off) & 0xFF;
    }

    private static int u16(ByteBuffer buf, int off) {
        if (off < 0 || off + 2 > buf.capacity()) {
            throw new IndexOutOfBoundsException("off=" + off);
        }
        return buf.getShort(off) & 0xFFFF;
    }

    private static long u32(ByteBuffer buf, int off) {
        if (off < 0 || off + 4 > buf.capacity()) {
            throw new IndexOutOfBoundsException("off=" + off);
        }
        return buf.getInt(off) & 0xFFFFFFFFL;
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
