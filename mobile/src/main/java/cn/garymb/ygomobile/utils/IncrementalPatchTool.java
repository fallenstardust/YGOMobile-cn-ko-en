package cn.garymb.ygomobile.utils;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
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
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * APK 增量补丁生成工具：把两个已签名 APK（旧包、新包）压成一个小补丁，客户端用本机已安装的旧包
 * 加上补丁即可还原出与新包逐字节相同的完整 APK（签名不变，不需要重新签名）。
 *
 * <p>构建端由根目录 build.gradle 的 {@code makeIncrementalPatch}（JavaExec）调用，
 * 构建 assembleCnRelease 完成后自动执行；也可以直接运行（单基线用 --old，多基线用 --bases-dir
 * 扫 previous 目录里的多个历史 APK，按各自 sha256 各出一份补丁并写合并 JSON）：
 * <pre>
 * java -cp mobile/build/intermediates/javac/cnRelease/compileCnReleaseJavaWithJavac/classes \
 *      cn.garymb.ygomobile.utils.IncrementalPatchTool (--old 旧.apk | --bases-dir previous) --new 新.apk [选项]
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
 * <p>生成前会核对新旧包包名一致、versionCode 递增、签名证书一致（客户端合成后同样校验这三项，
 * 证书不同例如 debug 旧包配 release 新包必然无法覆盖安装；仅测算体积可加 {@code --allow-cert-mismatch} 跳过）。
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

    /** 一条基线的出包计划与结果 */
    private static final class BaselineJob {
        File oldApk;
        ApkVersion oldInfo;
        String from;
        String oldSha256;
        int formatVersion;
        File out;
        String patchUrl;
        Report report;
    }

    private static void run(String[] args) throws Exception {
        Map<String, String> opts = parseArgs(args);
        if (opts.containsKey("--help") || opts.containsKey("-h")) {
            printUsage();
            return;
        }
        File newApk = new File(require(opts, "--new"));
        if (!newApk.isFile()) {
            throw new IllegalArgumentException("新 APK 不存在：" + newApk);
        }
        ApkVersion newInfo = readApkVersion(newApk);
        String version = opts.getOrDefault("--version", "").trim();
        if (version.isEmpty()) {
            version = !newInfo.versionName.isEmpty() ? newInfo.versionName : versionFromName(newApk);
        }

        String oldArg = opts.getOrDefault("--old", "").trim();
        String basesDirArg = opts.getOrDefault("--bases-dir", "").trim();
        boolean single = !oldArg.isEmpty();
        List<File> candidateFiles = new ArrayList<>();
        if (single) {
            File oldApk = new File(oldArg);
            if (!oldApk.isFile()) {
                throw new IllegalArgumentException("旧 APK 不存在：" + oldApk);
            }
            candidateFiles.add(oldApk);
        } else {
            if (basesDirArg.isEmpty()) {
                throw new IllegalArgumentException("缺少 --old 或 --bases-dir（--help 看用法）");
            }
            File basesDir = new File(basesDirArg);
            if (!basesDir.isDirectory()) {
                throw new IllegalArgumentException("基线目录不存在：" + basesDir);
            }
            File[] all = basesDir.listFiles();
            if (all != null) {
                for (File f : all) {
                    if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        candidateFiles.add(f);
                    }
                }
            }
            //新放进 previous 的包优先；修改时间相同按文件名排序保证多次构建顺序稳定
            candidateFiles.sort((a, b) -> {
                int c = Long.compare(b.lastModified(), a.lastModified());
                return c != 0 ? c : a.getName().compareTo(b.getName());
            });
        }

        int block = Integer.parseInt(opts.getOrDefault("--block", String.valueOf(DEFAULT_BLOCK)));
        if (block < 1024 || block > 1024 * 1024) {
            throw new IllegalArgumentException("--block 允许 1024..1048576，收到 " + block);
        }
        int formatVersion = Integer.parseInt(opts.getOrDefault("--format-version", String.valueOf(FORMAT_VERSION_ZIP)));
        if (formatVersion != FORMAT_VERSION_COPY && formatVersion != FORMAT_VERSION_ZIP) {
            throw new IllegalArgumentException("--format-version 允许 1 或 2，收到 " + formatVersion);
        }
        Set<String> legacyBases = new HashSet<>();
        for (String s : opts.getOrDefault("--legacy-bases", "").split(",")) {
            if (!s.trim().isEmpty()) {
                legacyBases.add(s.trim().toLowerCase(Locale.ROOT));
            }
        }
        int maxBases = Integer.parseInt(opts.getOrDefault("--max-bases", "16"));
        if (maxBases < 1 || maxBases > 64) {
            throw new IllegalArgumentException("--max-bases 允许 1..64，收到 " + maxBases);
        }
        boolean verify = !opts.containsKey("--no-verify");
        boolean allowCertMismatch = opts.containsKey("--allow-cert-mismatch");
        String patchUrlOpt = opts.getOrDefault("--patch-url", "").trim();
        String urlBase = opts.getOrDefault("--url-base", "").trim();
        String downloadUrl = opts.getOrDefault("--download-url", "").trim();
        String fromOverride = single ? opts.getOrDefault("--from", "").trim() : "";
        String expectFromSha = single ? opts.getOrDefault("--from-sha256", "").trim().toLowerCase(Locale.ROOT) : "";
        String outDirOpt = opts.getOrDefault("--out-dir", "").trim();
        File outDir = outDirOpt.isEmpty() ? new File(newApk.getAbsolutePath()).getParentFile() : new File(outDirOpt);

        //逐个筛基线：按 sha256 去重（同一个包只出一份）；versionCode、包名、签名不符的在目录模式下跳过并明说原因，
        //不拖累其他可用基线；显式 --old 单包模式保持严格报错
        String newSha = sha256(newApk);
        Set<String> newCerts = signingCertSha256(newApk);
        List<BaselineJob> jobs = new ArrayList<>();
        Set<String> seenSha = new HashSet<>();
        for (File oldApk : candidateFiles) {
            if (!single && jobs.size() >= maxBases) {
                System.out.println("已达到 --max-bases=" + maxBases + " 上限，其余候选 APK 不再处理");
                break;
            }
            try {
                ApkVersion oldInfo = readApkVersion(oldApk);
                String oldSha = sha256(oldApk);
                if (oldSha.equals(newSha)) {
                    throw new IllegalArgumentException("与本次新包 sha256 完全相同（同一个包）");
                }
                if (newInfo.versionCode <= oldInfo.versionCode) {
                    throw new IllegalArgumentException("新包 versionCode（" + newInfo.versionCode + "）未大于旧包 versionCode（"
                            + oldInfo.versionCode + "），客户端会拒绝安装");
                }
                if (!oldInfo.packageName.isEmpty() && !oldInfo.packageName.equals(newInfo.packageName)) {
                    throw new IllegalArgumentException("旧包包名（" + oldInfo.packageName + "）与新包包名（"
                            + newInfo.packageName + "）不一致");
                }
                Set<String> oldCerts = signingCertSha256(oldApk);
                if (oldCerts.isEmpty() || newCerts.isEmpty()) {
                    System.out.println("警告：" + oldApk.getName() + " 有 APK 未读到签名证书，无法自动核对签名是否一致");
                } else if (!oldCerts.equals(newCerts)) {
                    if (!allowCertMismatch) {
                        throw new IllegalArgumentException("签名证书不一致（旧包 " + oldCerts + "，新包 " + newCerts
                                + "）：旧包若是本机 debug 包，请换成同签名渠道的新包或正式旧包");
                    }
                    System.out.println("警告：按 --allow-cert-mismatch 跳过签名检查：" + oldApk.getName());
                }
                if (!expectFromSha.isEmpty() && !expectFromSha.equals(oldSha)) {
                    throw new IllegalArgumentException("旧包 sha256 是 " + oldSha + "，与 --from-sha256 给的 "
                            + expectFromSha + " 不一致");
                }
                if (!seenSha.add(oldSha)) {
                    System.out.println("跳过 " + oldApk.getName() + "：sha256 " + oldSha + " 与已选基线完全相同（同一份包只出一个补丁）");
                    continue;
                }
                String from = !fromOverride.isEmpty() ? fromOverride
                        : (!oldInfo.versionName.isEmpty() ? oldInfo.versionName : versionFromName(oldApk));
                BaselineJob job = new BaselineJob();
                job.oldApk = oldApk;
                job.oldInfo = oldInfo;
                job.from = from;
                job.oldSha256 = oldSha;
                job.formatVersion = legacyBases.contains(from.toLowerCase(Locale.ROOT))
                        ? FORMAT_VERSION_COPY : formatVersion;
                jobs.add(job);
            } catch (Exception e) {
                if (single) {
                    throw e;
                }
                System.out.println("[跳过] " + oldApk.getName() + "：" + e.getMessage());
            }
        }

        File combinedFile = opts.containsKey("--json") ? new File(opts.get("--json"))
                : new File(outDir, "YGOMobile_" + version + "_incrementals.json");
        if (jobs.isEmpty()) {
            if (single) {
                throw new IllegalArgumentException("没有可用的基线 APK");
            }
            cleanStaleTargetPatches(outDir, version, Collections.<String>emptySet());
            if (combinedFile.isFile() && !combinedFile.delete()) {
                combinedFile.deleteOnExit();
            }
            System.out.println("提示：基线目录里没有可用于本次 " + version + " 的旧包（需 versionCode 更小、包名与签名一致），"
                    + "未生成增量补丁（不影响 release 构建）。把历史发布包放进 " + outDirName(candidateFiles, basesDirArg) + " 后重新构建即可。");
            return;
        }

        //命名：同一 versionName 只有一个 sha256 时用标准名（老客户端也能按文件名命中）；
        //同名但 sha256 不同（同名重发包）时带 sha256 前 12 位后缀防互相覆盖，客户端按 incrementals 的 from_sha256 精确选
        Map<String, Integer> fromCounts = new HashMap<>();
        for (BaselineJob j : jobs) {
            String key = j.from.toLowerCase(Locale.ROOT);
            Integer n = fromCounts.get(key);
            fromCounts.put(key, n == null ? 1 : n + 1);
        }
        Set<String> usedNames = new HashSet<>();
        for (BaselineJob j : jobs) {
            if (single && opts.containsKey("--out")) {
                j.out = new File(opts.get("--out"));
            } else {
                boolean dupName = fromCounts.get(j.from.toLowerCase(Locale.ROOT)) > 1;
                int shaLen = 12;
                String name;
                while (true) {
                    name = dupName
                            ? "YGOMobile_" + j.from + "_" + j.oldSha256.substring(0, shaLen) + "_to_" + version + ".ymp"
                            : "YGOMobile_" + j.from + "_to_" + version + ".ymp";
                    if (!usedNames.contains(name)) {
                        break;
                    }
                    if (shaLen >= 64) {
                        throw new IllegalArgumentException("补丁输出文件名冲突：" + name);
                    }
                    shaLen += 4;
                }
                usedNames.add(name);
                j.out = new File(outDir, name);
            }
            File parent = j.out.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IllegalArgumentException("建不了输出目录 " + parent);
            }
            if (!patchUrlOpt.isEmpty() && jobs.size() == 1) {
                j.patchUrl = patchUrlOpt;
            } else if (!urlBase.isEmpty()) {
                j.patchUrl = (urlBase.endsWith("/") ? urlBase : urlBase + "/") + j.out.getName();
            } else {
                j.patchUrl = "";
            }
            if (!patchUrlOpt.isEmpty() && jobs.size() > 1) {
                System.out.println("提示：多基线模式下 --patch-url 不逐条套用，补丁地址按 --url-base（" + urlBase + "）+ 文件名生成");
            }
        }

        long start = System.currentTimeMillis();
        System.out.println("新包：" + newApk.getAbsolutePath() + "（versionName " + version + "，versionCode "
                + newInfo.versionCode + "），" + newApk.length() + " 字节，sha256 " + newSha);
        System.out.println("有效基线 " + jobs.size() + " 个，开始逐个生成增量补丁");
        List<BaselineJob> done = new ArrayList<>();
        for (BaselineJob job : jobs) {
            long oneStart = System.currentTimeMillis();
            System.out.println();
            System.out.println("基线旧包：" + job.oldApk.getName() + "（versionName " + job.from + "，versionCode "
                    + job.oldInfo.versionCode + "），" + job.oldApk.length() + " 字节，sha256 " + job.oldSha256);
            Report r;
            try {
                r = make(job.oldApk, newApk, job.out, block, job.formatVersion);
                if (verify) {
                    verifyPatch(job.oldApk, job.out, r);
                }
            } catch (Exception e) {
                job.out.delete();
                if (single) {
                    throw e;
                }
                System.err.println("[失败] 该基线补丁生成/自检未通过，已删除残留文件：" + e.getMessage());
                continue;
            }
            job.report = r;
            done.add(job);
            System.out.println("补丁：" + job.out.getName() + "，" + r.patchSize + " 字节（新包的 "
                    + percent(r.patchSize, r.newSize) + "），sha256 " + r.patchSha256
                    + "，格式版本 " + job.formatVersion
                    + (job.formatVersion == FORMAT_VERSION_COPY ? "（纯块差分）" : ""));
            if (r.zipMembers > 0) {
                System.out.println("其中 zip 成员级差分：" + r.zipMembers + " 个成员，复用 " + r.zipCopyBytes
                        + " 字节，新数据 " + r.zipRawBytes + " 字节");
            }
            System.out.println(verify ? "自检通过：还原出的包与新包逐字节一致" : "已按 --no-verify 跳过还原自检");
            System.out.println("补丁下载地址：" + (job.patchUrl.isEmpty() ? "（未配置，JSON 的 patch 为空）" : job.patchUrl)
                    + "，用时 " + (System.currentTimeMillis() - oneStart) + " ms");
        }

        if (done.isEmpty()) {
            if (!single && combinedFile.isFile()) {
                combinedFile.delete();
            }
            throw new IllegalStateException("基线筛选出了 " + jobs.size() + " 个旧包，但补丁全部生成/自检失败（详见上方日志）");
        }

        if (!single) {
            Set<String> keep = new HashSet<>();
            for (BaselineJob j : done) {
                keep.add(j.out.getName());
            }
            cleanStaleTargetPatches(outDir, version, keep);
        }

        if (single) {
            BaselineJob j = done.get(0);
            File json = opts.containsKey("--json") ? new File(opts.get("--json"))
                    : new File(j.out.getAbsolutePath() + ".json");
            String jsonText = verCodeJson(Collections.singletonList(j), j, version, downloadUrl);
            writeJson(json, jsonText);
            System.out.println();
            System.out.println("完成，用时 " + (System.currentTimeMillis() - start) + " ms，JSON 已写入 " + json);
            System.out.println(jsonText);
            return;
        }

        for (BaselineJob j : done) {
            writeJson(new File(j.out.getAbsolutePath() + ".json"),
                    verCodeJson(Collections.singletonList(j), j, version, downloadUrl));
        }
        String combined = verCodeJson(done, representative(done), version, downloadUrl);
        writeJson(combinedFile, combined);
        boolean anyEmptyUrl = false;
        for (BaselineJob j : done) {
            if (j.patchUrl.isEmpty()) {
                anyEmptyUrl = true;
            }
        }
        System.out.println();
        System.out.println("全部完成：生成 " + done.size() + " 份补丁，用时 " + (System.currentTimeMillis() - start) + " ms");
        System.out.println("合并增量 JSON 已写入：" + combinedFile);
        if (anyEmptyUrl) {
            System.out.println("警告：有补丁地址为空（未配 --url-base），对应条目客户端会忽略并走全量；"
                    + "默认 --url-base 应为补丁上传后的目录地址（如 https://apk.ygom.top/）");
        }
        System.out.println("下面是合并后的增量 JSON（含 incrementals / incremental / ymp_link，并入 ver_code.json 时保留原有 download_link、pre_release_code 等字段）：");
        System.out.println(combined);
    }

    private static String outDirName(List<File> candidates, String basesDirArg) {
        return basesDirArg.isEmpty() ? (candidates.isEmpty() ? "--bases-dir 目录" : candidates.get(0).getParent()) : basesDirArg;
    }

    private static void printUsage() {
        System.out.println("用法：IncrementalPatchTool (--old <旧APK> | --bases-dir <基线目录>) --new <新APK> [选项]");
        System.out.println("  --old <文件>        单基线：旧 APK（严格校验，有问题直接报错退出非 0）");
        System.out.println("  --bases-dir <目录>  多基线：扫目录内全部 .apk，按 sha256 去重、过滤不可用的旧包后各出一份补丁");
        System.out.println("  --max-bases <N>     多基线最多出几份补丁（按 mtime 从新到旧，默认 16，允许 1..64）");
        System.out.println("  --new <文件>        新 APK（要发布的那一版，必须是对外发布的最终签名包）");
        System.out.println("  --out <文件>        仅单基线：指定 .ymp 输出路径，默认 <输出目录>/YGOMobile_<旧版本>_to_<新版本>.ymp");
        System.out.println("                      多基线默认同 versionName 唯一用标准名、同名多 sha256 用带 sha256 前 12 位后缀的文件名");
        System.out.println("  --out-dir <目录>    .ymp 与合并 JSON 输出目录，默认新包所在目录");
        System.out.println("  --block <字节>      匹配块大小，默认 8192；调小补丁更细但更慢");
        System.out.println("  --from <版本名>     仅单基线：旧版本名，默认取旧包 manifest versionName（其次文件名）");
        System.out.println("  --version <版本名>  新版本名，默认取新包 manifest versionName（其次文件名）");
        System.out.println("  --format-version <1|2>  默认补丁格式版本 2：1=纯块差分（旧版 APP 也能应用）；2=zip 成员级差分");
        System.out.println("  --legacy-bases <列表>  逗号分隔的旧版本名：这些基线强制用格式 1，其余用 --format-version");
        System.out.println("  --from-sha256 <哈希> 仅单基线：预期旧包 sha256，不一致直接报错");
        System.out.println("  --patch-url <地址>  单补丁地址覆盖（仅生成 1 份补丁时生效）");
        System.out.println("  --url-base <前缀>   补丁上传后的 URL 前缀，如 https://apk.ygom.top/，JSON 的 patch 取 前缀+文件名");
        System.out.println("  --download-url <地址> 新完整包下载地址，写进 JSON 的 download_link 数组");
        System.out.println("  --json <文件>       合并 JSON 路径；默认单基线 <补丁>.json，多基线 <输出目录>/YGOMobile_<新版本>_incrementals.json");
        System.out.println("  --no-verify         生成后不做还原自检（默认做）");
        System.out.println("  --allow-cert-mismatch 跳过新旧包签名证书一致性检查（仅测算体积用，客户端仍拒绝跨签名安装）");
        System.out.println();
        System.out.println("合并 JSON 同时给三种写法：incrementals（新客户端按 from_sha256 + 92 字节头预检精确选，不匹配不下补丁）、");
        System.out.println("incremental（老客户端单条，带 from_sha256 预检）、ymp_link（只列 versionName 唯一的标准名补丁，防老客户端下错同名包）。");
        System.out.println("注意：如果目标用户当前安装的是旧版 APP（补丁格式版本 1），需要用 --format-version 1 或 --legacy-bases 指定。");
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
        //还原自检产物放系统临时目录，避免在补丁输出目录留下几百 MB 的 .verify 残留
        File restored = File.createTempFile("ymp-verify", ".apk");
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

    /**
     * 合并增量 JSON：同时给三种写法，让新老客户端各取所需且都不会白下不匹配的补丁——
     * {@code incrementals}（新客户端按 from_sha256 精确选）、{@code incremental}（老客户端单条，带 from_sha256 下载前比对）、
     * {@code ymp_link}（只放 versionName 唯一且标准命名的补丁地址，避免老客户端在同名异包间乱挑一个下载后合不上）。
     */
    private static String verCodeJson(List<BaselineJob> done, BaselineJob rep, String version, String downloadUrl) {
        Map<String, Integer> counts = new HashMap<>();
        for (BaselineJob j : done) {
            String k = j.from.toLowerCase(Locale.ROOT);
            Integer n = counts.get(k);
            counts.put(k, n == null ? 1 : n + 1);
        }
        List<BaselineJob> linkJobs = new ArrayList<>();
        for (BaselineJob j : done) {
            if (counts.get(j.from.toLowerCase(Locale.ROOT)) == 1 && !j.patchUrl.isEmpty()) {
                linkJobs.add(j);
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("    \"versionname\": \"").append(escape(version)).append("\",\n");
        sb.append("    \"sha256\": \"").append(done.get(0).report.newSha256).append("\",\n");
        if (!downloadUrl.isEmpty()) {
            sb.append("    \"download_link\": [\"").append(escape(downloadUrl)).append("\"],\n");
        }
        sb.append("    \"incrementals\": [\n");
        for (int i = 0; i < done.size(); i++) {
            sb.append("        ");
            appendEntryJson(sb, done.get(i), version, "        ");
            sb.append(i + 1 < done.size() ? ",\n" : "\n");
        }
        sb.append("    ],\n");
        sb.append("    \"incremental\": ");
        appendEntryJson(sb, rep, version, "    ");
        sb.append(",\n");
        if (linkJobs.isEmpty()) {
            sb.append("    \"ymp_link\": []\n");
        } else {
            sb.append("    \"ymp_link\": [\n");
            for (int i = 0; i < linkJobs.size(); i++) {
                sb.append("        \"").append(escape(linkJobs.get(i).patchUrl)).append("\"")
                        .append(i + 1 < linkJobs.size() ? ",\n" : "\n");
            }
            sb.append("    ]\n");
        }
        sb.append("}");
        return sb.toString();
    }

    private static void appendEntryJson(StringBuilder sb, BaselineJob j, String version, String indent) {
        sb.append("{\n");
        sb.append(indent).append("    \"from\": \"").append(escape(j.from)).append("\",\n");
        sb.append(indent).append("    \"to\": \"").append(escape(version)).append("\",\n");
        sb.append(indent).append("    \"from_sha256\": \"").append(j.oldSha256).append("\",\n");
        sb.append(indent).append("    \"patch\": \"").append(escape(j.patchUrl)).append("\",\n");
        sb.append(indent).append("    \"patch_sha256\": \"").append(j.report.patchSha256).append("\",\n");
        sb.append(indent).append("    \"patch_size\": ").append(j.report.patchSize).append("\n");
        sb.append(indent).append("}");
    }

    /** 老客户端单条 incremental 的代表：优先选 versionName 唯一、URL 非空且 versionCode 最大的基线 */
    private static BaselineJob representative(List<BaselineJob> done) {
        Map<String, Integer> counts = new HashMap<>();
        for (BaselineJob j : done) {
            String k = j.from.toLowerCase(Locale.ROOT);
            Integer n = counts.get(k);
            counts.put(k, n == null ? 1 : n + 1);
        }
        BaselineJob best = null;
        for (BaselineJob j : done) {
            if (counts.get(j.from.toLowerCase(Locale.ROOT)) != 1 || j.patchUrl.isEmpty()) {
                continue;
            }
            if (best == null || j.oldInfo.versionCode > best.oldInfo.versionCode) {
                best = j;
            }
        }
        if (best != null) {
            return best;
        }
        for (BaselineJob j : done) {
            if (!j.patchUrl.isEmpty()) {
                return j;
            }
        }
        return done.get(0);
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
        String packageName = "";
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
                            if ("package".equals(attrName)) {
                                out.packageName = attrString(strings, rawValue, dataType, data);
                            } else if (resId == RES_ID_VERSION_CODE || "versionCode".equals(attrName)) {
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

    /** 清掉输出目录里指向本目标版本、但本次已不在基线列表里的旧 .ymp（及其 .json），防止误传/误粘旧补丁 */
    private static void cleanStaleTargetPatches(File outDir, String version, Set<String> keepNames) {
        File[] files = outDir.listFiles();
        if (files == null) {
            return;
        }
        String suffix = "_to_" + version + ".ymp";
        for (File f : files) {
            if (!f.isFile()) {
                continue;
            }
            String name = f.getName();
            if (name.startsWith("YGOMobile_") && name.endsWith(suffix) && !keepNames.contains(name)) {
                if (f.delete()) {
                    new File(f.getAbsolutePath() + ".json").delete();
                    System.out.println("清理本次不再对应的旧补丁：" + name);
                } else {
                    System.out.println("提示：旧补丁删不掉（可能被占用）：" + f.getAbsolutePath());
                }
            }
        }
    }

    // ---------------------------------------------------------------- APK 签名证书读取

    private static final int APK_SIG_BLOCK_V2_ID = 0x7109871a;
    private static final int APK_SIG_BLOCK_V3_ID = 0xf05368c0;
    private static final byte[] APK_SIG_BLOCK_MAGIC = new byte[]{
            'A', 'P', 'K', ' ', 'S', 'i', 'g', ' ', 'B', 'l', 'o', 'c', 'k', ' ', '4', '2'
    };

    /** 读取 APK 签名证书的 SHA-256（与客户端 signatureHashes 口径一致）：优先 v2/v3 签名块，退回 v1 META-INF */
    private static Set<String> signingCertSha256(File apk) throws IOException {
        Set<String> out = signingBlockCertSha256(apk);
        if (!out.isEmpty()) {
            return out;
        }
        CertificateFactory cf;
        try {
            cf = CertificateFactory.getInstance("X.509");
        } catch (CertificateException e) {
            throw new IOException("初始化 X.509 CertificateFactory 失败：" + e.getMessage(), e);
        }
        try (ZipFile zip = new ZipFile(apk)) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                String name = e.getName().toUpperCase(Locale.ROOT);
                if (!name.startsWith("META-INF/") || e.isDirectory()) {
                    continue;
                }
                if (!name.endsWith(".RSA") && !name.endsWith(".DSA") && !name.endsWith(".EC")) {
                    continue;
                }
                byte[] bytes;
                try (InputStream in = new BufferedInputStream(zip.getInputStream(e))) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        bos.write(buf, 0, n);
                    }
                    bytes = bos.toByteArray();
                }
                try {
                    for (Certificate c : cf.generateCertificates(new ByteArrayInputStream(bytes))) {
                        out.add(bytesToHex(sha256Bytes(c.getEncoded())));
                    }
                } catch (CertificateException ignored) {
                    //不是有效的 PKCS7 签名块时跳过该条目
                }
            }
        }
        return out;
    }

    /** 解析 ZIP 中央目录前的 APK Signing Block（v2 优先，其次 v3），取 signer 证书 DER 的 SHA-256 */
    private static Set<String> signingBlockCertSha256(File apk) throws IOException {
        Set<String> out = new TreeSet<>();
        try (RandomAccessFile raf = new RandomAccessFile(apk, "r")) {
            long fileLen = raf.length();
            if (fileLen < 22 + 32) {
                return out;
            }
            int tailLen = (int) Math.min(fileLen, 65536L + 22L);
            byte[] tail = new byte[tailLen];
            raf.seek(fileLen - tailLen);
            raf.readFully(tail);
            ByteBuffer tailBuf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN);
            int eocd = -1;
            for (int i = tailLen - 22; i >= 0; i--) {
                if (tailBuf.getInt(i) == 0x06054b50) {
                    int commentLen = tailBuf.getShort(i + 20) & 0xFFFF;
                    if (i + 22 + commentLen == tailLen) {
                        eocd = i;
                        break;
                    }
                }
            }
            if (eocd < 0) {
                return out;
            }
            long cdOffset = u32(tailBuf, eocd + 16);
            if (cdOffset < 32 || cdOffset > fileLen) {
                return out;
            }
            byte[] footer = new byte[24];
            raf.seek(cdOffset - 24);
            raf.readFully(footer);
            ByteBuffer fb = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN);
            long blockSize = fb.getLong(0);
            for (int i = 0; i < APK_SIG_BLOCK_MAGIC.length; i++) {
                if (footer[8 + i] != APK_SIG_BLOCK_MAGIC[i]) {
                    return out;
                }
            }
            long blockStart = cdOffset - (blockSize + 8);
            long pairsLen = blockSize - 24;
            if (pairsLen < 0 || pairsLen > 64L * 1024 * 1024 || blockStart < 0
                    || blockStart + blockSize + 8 != cdOffset) {
                throw new IOException("APK 签名块长度不合法：" + blockSize);
            }
            byte[] pairs = new byte[(int) pairsLen];
            raf.seek(blockStart + 8);
            raf.readFully(pairs);
            ByteBuffer pb = ByteBuffer.wrap(pairs).order(ByteOrder.LITTLE_ENDIAN);
            byte[] v3Value = null;
            for (int pos = 0; pos < pairs.length; ) {
                if (pos + 12 > pairs.length) {
                    throw new IOException("APK 签名块条目越界");
                }
                long len = pb.getLong(pos);
                if (len < 4 || pos + 8L + len > pairs.length) {
                    throw new IOException("APK 签名块条目长度越界");
                }
                int id = pb.getInt(pos + 8);
                int valueLen = (int) len - 4;
                if (id == APK_SIG_BLOCK_V2_ID) {
                    parseBlockSigners(Arrays.copyOfRange(pairs, pos + 12, pos + 12 + valueLen), out);
                    return out;
                }
                if (id == APK_SIG_BLOCK_V3_ID && v3Value == null) {
                    v3Value = Arrays.copyOfRange(pairs, pos + 12, pos + 12 + valueLen);
                }
                pos += (int) len + 8;
            }
            if (v3Value != null) {
                parseBlockSigners(v3Value, out);
            }
        }
        return out;
    }

    /** v2/v3 signers 序列的外层 framing 相同：lp(signers) -> 每个 lp(signer) -> lp(signedData) -> lp(digests), lp(certs) */
    private static void parseBlockSigners(byte[] value, Set<String> out) throws IOException {
        int[] p = {0};
        byte[] signers = readLp(value, p);
        int[] sp = {0};
        while (sp[0] < signers.length) {
            byte[] signer = readLp(signers, sp);
            int[] vp = {0};
            byte[] signedData = readLp(signer, vp);
            int[] dp = {0};
            readLp(signedData, dp);
            byte[] certs = readLp(signedData, dp);
            int[] cp = {0};
            while (cp[0] < certs.length) {
                byte[] der = readLp(certs, cp);
                out.add(bytesToHex(sha256Bytes(der)));
            }
        }
    }

    /** 读 uint32 小端长度前缀字段并前进游标；越界抛 IOException */
    private static byte[] readLp(byte[] data, int[] pos) throws IOException {
        int p = pos[0];
        if (p < 0 || p + 4 > data.length) {
            throw new IOException("APK 签名数据长度越界");
        }
        int n = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(p);
        if (n < 0 || p + 4L + n > data.length) {
            throw new IOException("APK 签名字段长度越界：" + n);
        }
        byte[] out = Arrays.copyOfRange(data, p + 4, p + 4 + n);
        pos[0] = p + 4 + n;
        return out;
    }

    private static byte[] sha256Bytes(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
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
