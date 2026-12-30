package cn.garymb.ygomobile.engine;

import android.content.res.AssetFileDescriptor;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.NativeInitOptions;
import cn.garymb.ygomobile.utils.CrashHandler;
import ocgcore.DataManager;

// native 决斗引擎（libygoengine.so）引导：脚本环境在此初始化，卡表由 DataManager 读库后以快照推送并在本类就绪闸门前核验一致。
public final class NativeScriptBootstrap {
    private static final String TAG = "NativeScriptBootstrap";

    /** 已成功 init 的资源根目录；相同路径重复调用直接放行（引擎全局状态幂等）。 */
    private static volatile String sInitedRootPath;
    /** 上次 init/setReadExpansions 使用的扩展开关状态（影响脚本读取范围）。 */
    private static volatile boolean sInitedReadExpansions = true;
    /** 旧版物化残留清理只做一次（进程内首次引导时）。 */
    private static volatile boolean sLegacyPruned;

    /** 旧版卡包物化标记文件名前缀，仅用于按清单回收历史产物。 */
    private static final String MARK_PREFIX = ".mark_";

    private NativeScriptBootstrap() {
    }

    /**
     * 引导引擎：全部档案直读（无解压），调用 {@link OcgDuelEngine#init}。
     *
     * @return 引擎可用且初始化成功返回 true
     */
    public static synchronized boolean ensureEngineReady() {
        if (!OcgDuelEngine.isAvailable()) {
            Log.e(TAG, "libygoengine.so 不可用");
            ScriptLoadStatus.engineLoadFailed();
            return false;
        }
        // 进度上报：等待界面（PlayerWaitingDialog）据此显示加载进度，开局闸门据
        // ScriptLoadStatus 等到就绪；未就绪就开局会把缺脚本/卡数据的卡永久缓存
        ScriptLoadStatus.engineLoadStarted();
        try {
            long t0 = SystemClock.uptimeMillis();
            // 旧版把卡包 script/*.lua 与包内 cdb 解压落地到 expansions/script、expansions/cdb。
            // 现在两套 C++ 都能就地读档案，落地不仅白占空间，残留旧副本还会以最高优先级盖住
            // 档案里的新内容，因此首轮一次性回收
            ScriptLoadStatus.engineProgress(0.02d, 0.05d);
            pruneLegacyMaterialized(AppsSettings.get().getResourcePath());
            long t1 = SystemClock.uptimeMillis();
            ScriptLoadStatus.engineProgress(0.08d, 0.12d);
            NativeInitOptions options = AppsSettings.get().getNativeInitOptions();
            final String rootPath = options.mWorkPath;
            final boolean readExpansions = AppsSettings.get().isReadExpansions();
            Log.i(TAG, "engine bootstrap root=" + rootPath
                    + " scripts.zip=" + assetScriptsSize()
                    + " 卡包=" + countOf(collectPacks(rootPath))
                    + " readExpansions=" + readExpansions);
            Log.i(TAG, "engine bootstrap 旧物化清理耗时(ms)=" + (t1 - t0));
            if (!rootPath.equals(sInitedRootPath)) {
                if (!OcgDuelEngine.init(rootPath, readExpansions, assetManager())) {
                    Log.e(TAG, "OcgDuelEngine.init 失败: " + rootPath);
                    ScriptLoadStatus.engineLoadFailed();
                    return false;
                }
                sInitedRootPath = rootPath;
                sInitedReadExpansions = readExpansions;
                Log.i(TAG, "引擎脚本环境 init 完成");
            } else if (readExpansions != sInitedReadExpansions) {
                OcgDuelEngine.setReadExpansions(readExpansions);
                sInitedReadExpansions = readExpansions;
            }
            ScriptLoadStatus.engineProgress(0.20d, 0.90d);
            // 卡表唯一来源为 Java DataManager：确保当前最新快照已推入引擎后才放行开局
            if (!DataManager.get().ensureCardSnapshotPushed()) {
                Log.w(TAG, "Java 卡快照尚未就绪，稍后重试");
                ScriptLoadStatus.engineLoadFailed();
                return false;
            }
            ScriptLoadStatus.engineLoadSucceeded();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "引擎引导异常", t);
            ScriptLoadStatus.engineLoadFailed();
            return false;
        }
    }

    /** APK assets 中主脚本档案（data/scripts.zip）的长度；不可用返回 -1 */
    private static long assetScriptsLength() {
        App app = App.get();
        if (app == null) {
            return -1;
        }
        try (AssetFileDescriptor afd = app.getAssets().openFd(
                Constants.ASSETS_PATH + Constants.CORE_SCRIPTS_ZIP)) {
            return afd.getLength();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 诊断用：assets 主脚本档案大小描述；缺失返回"缺失" */
    private static String assetScriptsSize() {
        long len = assetScriptsLength();
        return len > 0 ? "asset(" + len + "B)" : "缺失";
    }

    /** APK AssetManager（供 native 直读 assets/data/scripts.zip）；拿不到返回 null */
    private static android.content.res.AssetManager assetManager() {
        App app = App.get();
        return app != null ? app.getAssets() : null;
    }

    /**
     * 后台预热入口：在创建时刻立即起子线程执行 {@link #ensureEngineReady()}
     *（旧残留清理 → cdb 装载），把开局闸门需要等待的引导全量提前到进程/界面创建时刻，
     * 用后续全部自然操作耗时（资源检查/导航/建房/猜拳/选先后攻）覆盖引导总时长。瞬态失败
     *（如首次安装时资源目录尚未就绪）每 3 秒重试一次、至多 3 次；native 库缺失（非 ARM
     * ABI/未打包）属永久不可用不重试。ensureEngineReady 同步幂等，多个预热点（App 创建/
     * YGOProActivity 创建/建主引导）并发时串行合并互不重复；失败不阻断任何流程，开局闸门
     * 仍会作最后一次同步引导。
     *
     * @param threadName 子线程名（logcat 定位用）
     * @param scene      崩溃诊断场景锚点（CrashHandler.hookThread）与日志标识
     */
    public static void warmUpAsync(String threadName, String scene) {
        Thread t = new Thread(() -> {
            Log.i(TAG, "引擎预热开始（" + scene + "，进程启动后 "
                    + (SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis())
                    + "ms）");
            for (int attempt = 1; attempt <= 4; attempt++) {
                if (ensureEngineReady()) {
                    Log.i(TAG, "引擎预热完成（" + scene + "，第 " + attempt + " 次尝试）");
                    return;
                }
                if (!OcgDuelEngine.isAvailable()) {
                    Log.e(TAG, "引擎预热取消（" + scene + "）：libygoengine.so 不可用");
                    return;
                }
                Log.w(TAG, "引擎预热第 " + attempt + "/4 次失败（" + scene + "），3 秒后重试");
                try {
                    Thread.sleep(3000L);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, threadName);
        t.setDaemon(true);
        CrashHandler.getInstance().hookThread(t, scene);
        t.start();
    }

    /**
     * {@code expansions/} 下的全部卡包档案（.zip/.ypk，ypk 只是换了扩展名的 zip），按包
     * 文件名升序返回；排除主资源档案 pics.zip / scripts.zip 与隐藏临时档案，口径与 native 侧
     * {@code collectPacksIn} 一致。用户扩展/覆盖资源统一放 expansions/，根目录旧包不再扫描。
     */
    public static List<File> collectPacks(String resourcePath) {
        List<File> out = new ArrayList<>();
        if (resourcePath == null || resourcePath.isEmpty()) {
            return out;
        }
        File dir = new File(resourcePath, Constants.CORE_EXPANSIONS);
        File[] files = dir.listFiles(f -> f.isFile() && isPackName(f.getName()));
        if (files != null) {
            out.addAll(Arrays.asList(files));
        }
        out.sort((a, b) -> a.getName().toLowerCase(Locale.ROOT)
                .compareTo(b.getName().toLowerCase(Locale.ROOT)));
        return out;
    }

    /** 是否卡包档案：zip/ypk，且不是主资源档案 pics.zip / scripts.zip，也不是隐藏临时档。 */
    private static boolean isPackName(String name) {
        if (name.startsWith(".")) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals(Constants.CORE_PICS_ZIP) || lower.equals(Constants.CORE_SCRIPTS_ZIP)) {
            return false;
        }
        return lower.endsWith(".zip") || lower.endsWith(Constants.YPK_FILE_EX);
    }

    /**
     * 一次性回收旧版“卡包物化”落地产物（native 现已就地读档案，残留副本会以最高优先级
     * 盖住档案里的新内容）：
     * <ol>
     *   <li>按 {@code <expansions>/script/.mark_<包名>} 清单删除当初解出的脚本与 cdb
     *      ——包已被删除的孤儿标记也照清单回收；</li>
     *   <li>再补一轮“内容逐字节等同包内同名条目”的清扫，覆盖更早期无清单标记的残留；
     *      手工调试用的差异文件一律保留；</li>
     *   <li>删除标记文件本身；{@code <expansions>/cdb/} 是物化专用目录（散 cdb 档落在
     *      {@code expansions/} 根），整体清空。</li>
     * </ol>
     * 仅在进程内首次引导时执行，失败只记日志，不阻断任何流程。
     */
    private static synchronized void pruneLegacyMaterialized(String resourcePath) {
        if (sLegacyPruned || resourcePath == null || resourcePath.isEmpty()) {
            return;
        }
        sLegacyPruned = true;
        try {
            File expDir = new File(resourcePath, Constants.CORE_EXPANSIONS);
            File scriptDir = new File(expDir, Constants.CORE_SCRIPT_PATH);
            File cdbDir = new File(expDir, Constants.CORE_PACK_CDB_DIR);
            File[] marks = scriptDir.listFiles(f -> f.isFile()
                    && f.getName().startsWith(MARK_PREFIX));
            int deleted = 0;
            if (marks != null && marks.length > 0) {
                for (File mark : marks) {
                    // v2 标记带 s:/d: 清单；v1 标记只有单行指纹，无清单可依
                    for (String line : readMarkerLines(mark)) {
                        File f = resolveMarkerEntry(line, scriptDir, cdbDir);
                        if (f != null && f.isFile() && f.delete()) {
                            deleted++;
                        }
                    }
                    if (mark.delete()) {
                        deleted++;
                    }
                }
            }
            deleted += pruneMaterializedCopies(scriptDir);
            deleted += pruneDirContents(cdbDir);
            if (deleted > 0) {
                Log.i(TAG, "已回收旧版卡包物化残留 " + deleted + " 项（现改为档案直读）");
            }
        } catch (Throwable t) {
            Log.w(TAG, "清理旧版卡包物化残留失败（不影响档案直读）", t);
        }
    }

    /**
     * 无清单可依的历史残留兜底：删除 {@code <expansions>/script/} 下与任一存活卡包内同名
     * 条目<b>逐字节相同</b>的散 lua（相同⇒必然是当初物化出来的副本）；内容有差异的文件
     * 视为手工调试覆写，保留。返回删除数。
     */
    private static int pruneMaterializedCopies(File scriptDir) {
        File[] loose = scriptDir.listFiles(f -> f.isFile()
                && !f.getName().startsWith(MARK_PREFIX)
                && f.getName().toLowerCase(Locale.ROOT).endsWith(".lua"));
        if (loose == null || loose.length == 0) {
            return 0;
        }
        // 包名升序遍历、后包覆写前包，与物化当年的覆写次序一致
        List<File> packs = collectPacks(scriptDir.getParentFile().getParent());
        Map<String, long[]> baseline = new HashMap<>();
        for (File pack : packs) {
            ZipFile zf = null;
            try {
                zf = new ZipFile(pack);
                Enumeration<? extends ZipEntry> entries = zf.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    if (e.isDirectory()) {
                        continue;
                    }
                    String rel = scriptRelOf(e.getName());
                    if (rel == null) {
                        continue;
                    }
                    baseline.put(rel, new long[]{e.getSize(), e.getCrc()});
                }
            } catch (IOException ex) {
                // 档案读不到就不据此判定，保守跳过该包
            } finally {
                if (zf != null) {
                    try {
                        zf.close();
                    } catch (IOException ignored) {
                        // ignore
                    }
                }
            }
        }
        int deleted = 0;
        for (File f : loose) {
            long[] ref = baseline.get(f.getName());
            if (ref == null || f.length() != ref[0]) {
                continue;   // 大小都不等，必然不是物化副本
            }
            if (crc32Equals(f, ref[1])) {
                if (f.delete()) {
                    deleted++;
                }
            }
        }
        return deleted;
    }

    /** 逐个读文件算 CRC32 与档案条目比对（一次性迁移，代价可接受）。 */
    private static boolean crc32Equals(File f, long expectedCrc) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        try (InputStream is = new FileInputStream(f)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) > 0) {
                crc.update(buf, 0, n);
            }
        } catch (IOException e) {
            return false;
        }
        return crc.getValue() == expectedCrc;
    }

    /** 清空目录内全部文件（不删目录本身，避免权限/并发问题）；返回删除数。 */
    private static int pruneDirContents(File dir) {
        File[] files = dir.listFiles();
        if (files == null) {
            return 0;
        }
        int n = 0;
        for (File f : files) {
            if (f.isDirectory()) {
                n += pruneDirContents(f);
                if (f.delete()) {
                    n++;
                }
            } else if (f.delete()) {
                n++;
            }
        }
        return n;
    }

    /**
     * 档案条目布局归一：大小写不敏感查找 "script/" 段取尾段（兼容 script/、./script/、
     * 任意前缀 script/ 布局），顶层散 lua（无目录段）直取；其余目录下的文件返回 null。
     */
    private static String scriptRelOf(String name) {
        String path = name.replace('\\', '/');
        while (path.startsWith("./")) {
            path = path.substring(2);
        }
        int idx = indexOfIgnoreCase(path, "script/");
        if (idx >= 0) {
            return path.substring(idx + "script/".length());
        }
        if (path.indexOf('/') < 0 && path.toLowerCase(Locale.ROOT).endsWith(".lua")) {
            return path;
        }
        return null;
    }

    private static int indexOfIgnoreCase(String s, String needle) {
        for (int i = 0; i + needle.length() <= s.length(); i++) {
            if (s.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    /** 把清单行（s:脚本相对路径 / d:物化 cdb 文件名）解析为物化产物文件。 */
    private static File resolveMarkerEntry(String line, File scriptDir, File cdbDir) {
        if (line.startsWith("s:")) {
            return new File(scriptDir, line.substring(2));
        }
        if (line.startsWith("d:")) {
            return new File(cdbDir, line.substring(2));
        }
        return null;
    }

    /** 读标记全部行（UTF-8，逐行 trim、跳过空行）；缺失/异常返回空列表。 */
    private static List<String> readMarkerLines(File marker) {
        if (!marker.isFile()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(marker), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty()) {
                    out.add(line);
                }
            }
        } catch (IOException e) {
            return Collections.emptyList();
        }
        return out;
    }

    private static int countOf(List<?> list) {
        return list == null ? 0 : list.size();
    }
}
