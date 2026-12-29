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

/**
 * native 决斗引擎（libygoengine.so）的启动引导：档案直读下的引擎初始化。
 *
 * <p>本类不再解压任何东西。两套 C++ 读取通道都直接从档案里取数据（对齐
 * {@code Classes/gframe/game.cpp::LoadExpansions} 与
 * {@code Classes/gframe/data_manager.cpp::ScriptReaderEx}/{@code LoadDB}）：
 * <ul>
 *   <li>libygoengine.so（本类引导）：{@code ygo_engine_jni.cpp} 自己扫
 *       {@code <root>/expansions/*.zip|*.ypk} 的中央目录建索引（根目录旧包不再识别，与 Java /
 *       gframe / WindBot 统一为仅 expansions/），按需 pread+inflate 就地读包内
 *       卡包 {@code script/*.lua} 与 {@code *.cdb}；主脚本走
 *       {@code assets/data/scripts.zip}（经 assetManager 直读）与主散目录 {@code script/}；</li>
 *   <li>libYGOMobile.so（gframe）：靠 {@code AppsSettings#makeZipList} 把同一批档案挂进
 *       irrlicht FileArchives，脚本与 cdb 由 gframe 就地读。</li>
 * </ul>
 *
 * <p>读取优先级（高→低）与 cdb/pics 统一口径一致：
 * {@code <expansions>/script|*.cdb} 散调试文件 ＞ 卡包 zip/ypk（按包名字典序，靠后的包优先）
 * ＞ 主资源档案（{@code cards.cdb} / {@code scripts.zip}）＞ 主散目录。
 * 因此卡包档案内 cdb 与 script 的效力恒高于 {@code ygocore/cards.cdb} 与
 * {@code scripts.zip}，且都不需要落地解压。
 *
 * <p>主资源档案 {@code scripts.zip} 的主源改为 APK assets（{@code data/scripts.zip}）：
 * Java 侧已不再把它拷到资源根目录，两套 C++ 均直读 asset（libygoengine.so 由 JNI 传入的
 * AssetManager 通过 {@code AAssetManager_open} 直读；gframe 由 {@code makeZipList} 的
 * asset 标记经 irrlicht AndroidAssetFileArchive 挂载）。
 *
 * <p>Java 侧只负责两件事：① 一次性清掉旧版“卡包物化”落地的残留
 *（{@link #pruneLegacyMaterialized}，残留副本会盖住档案里的新内容，必须清）；
 * ② 引导与热重载：卡包增删/覆写不改变 cdb 列表，故用
 *{@link #packsFingerprint} 单独判定并触发 {@code reloadCards}（native 侧重扫档案），
 * 无需重启应用。
 */
public final class NativeScriptBootstrap {
    private static final String TAG = "NativeScriptBootstrap";

    /** 已成功 init 的资源根目录；相同路径重复调用直接放行（引擎全局状态幂等）。 */
    private static volatile String sInitedRootPath;
    /** 上次 init/reloadCards 实际使用的主资源 cdb 列表，用于检测数据库变化。 */
    private static volatile String[] sInitedCdbPaths = new String[0];
    /** 上次 init/reloadCards 实际使用的卡包档案指纹，用于检测卡包增删/覆写。 */
    private static volatile String sInitedPacksFp = "";
    /** 上次 init/reloadCards 实际使用的主 cdb / scripts.zip 资源指纹（大小+mtime）：
     *  资源检查“删旧→拷新”完成后据此热重载，避免半套卡数据被永久缓存。 */
    private static volatile String sInitedResFp = "";
    /** 上次 init/reloadCards 使用的扩展开关状态，切换后需热重载。 */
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
            String[] cdbPaths = options.mDbList.toArray(new String[0]);
            // 卡包列表变化不会改变 mDbList，单独算指纹才能触发热重载
            final String packs = packsFingerprint(rootPath);
            // 资源指纹（主 cdb/scripts.zip 的大小+mtime）：资源检查删除旧库再拷新的窗口内
            // 初始化只能读到半套数据，指纹变化后热重载自愈，不必重启应用
            final String resFp = resourcesFingerprint(rootPath, cdbPaths);
            final boolean readExpansions = AppsSettings.get().isReadExpansions();
            long t2 = SystemClock.uptimeMillis();
            // 诊断：档案直读三段来源的当前态（主 cdb 列表直接打原值：asset: 虚路径与本地路径同列）
            Log.i(TAG, "engine bootstrap root=" + rootPath
                    + " scripts.zip=" + assetScriptsSize()
                    + " 主cdb=" + Arrays.toString(cdbPaths)
                    + " 卡包=" + countOf(collectPacks(rootPath))
                    + " readExpansions=" + readExpansions
                    + " 主cdb数=" + cdbPaths.length);
            // 分段耗时：开局卡顿定位用（预热未完成时 startDuel 闸门会同步等到这里全部结束）
            Log.i(TAG, "engine bootstrap 耗时(ms) 旧物化清理=" + (t1 - t0)
                    + " 选项解算=" + (t2 - t1));
            if (rootPath.equals(sInitedRootPath)) {
                // 已初始化：主 cdb 内容变化、卡包增删/覆写或资源检查重写过 scripts.zip 时
                // 热重载引擎卡数据（native reloadCards 会重扫档案，故包内容变了也不必重启应用）
                if (!Arrays.equals(sInitedCdbPaths, cdbPaths) || !packs.equals(sInitedPacksFp)
                        || !resFp.equals(sInitedResFp)
                        || readExpansions != sInitedReadExpansions) {
                    long r0 = SystemClock.uptimeMillis();
                    ScriptLoadStatus.engineProgress(0.20d, 0.90d);
                    OcgDuelEngine.reloadCards(cdbPaths, readExpansions);
                    sInitedCdbPaths = cdbPaths;
                    sInitedPacksFp = packs;
                    sInitedResFp = resFp;
                    sInitedReadExpansions = readExpansions;
                    Log.i(TAG, "卡片数据库/卡包档案/扩展开关变化，热重载引擎卡数据，耗时="
                            + (SystemClock.uptimeMillis() - r0) + "ms");
                }
                ScriptLoadStatus.engineLoadSucceeded();
                return true;
            }
            // 主 cdb 尚不齐全（资源检查“删旧→拷新”的窗口）：不得以半套数据初始化，
            // 否则 sInitedRootPath 会把半套卡数据缓存到进程结束，后续补齐也拿不到脚本
            if (!cdbPathsPresent(cdbPaths)) {
                Log.w(TAG, "主卡片数据库尚未就绪（资源检查拷贝中），稍后重试");
                ScriptLoadStatus.engineLoadFailed();
                return false;
            }
            ScriptLoadStatus.engineProgress(0.20d, 0.90d);
            long i0 = SystemClock.uptimeMillis();
            if (OcgDuelEngine.init(rootPath, cdbPaths, readExpansions, assetManager())) {
                Log.i(TAG, "引擎 init 完成，耗时=" + (SystemClock.uptimeMillis() - i0)
                        + "ms cdb数=" + cdbPaths.length + " 卡包数=" + countOf(collectPacks(rootPath)));
                sInitedRootPath = rootPath;
                sInitedCdbPaths = cdbPaths;
                sInitedPacksFp = packs;
                sInitedResFp = resFp;
                sInitedReadExpansions = readExpansions;
                ScriptLoadStatus.engineLoadSucceeded();
                return true;
            }
            Log.e(TAG, "OcgDuelEngine.init 失败: " + rootPath);
            ScriptLoadStatus.engineLoadFailed();
            return false;
        } catch (Throwable t) {
            Log.e(TAG, "引擎引导异常", t);
            ScriptLoadStatus.engineLoadFailed();
            return false;
        }
    }

    /** 主 cdb 是否都已就绪：资源检查“删旧→拷新”的窗口内不得以半套数据初始化。
     * <p>直读 assets 改造后 makeCdbList 传的是 {@code asset:<lang>/data/cards.cdb} 虚拟路径
     *（native loadCdbAny 剥前缀走 AAssetManager）——这类路径不能用 new File().isFile() 判存在
     *（永远为假，会把本机会话永久卡在“卡片脚本加载失败”），改按 AssetManager 能否打开判定；
     * 无前置标记的本地路径（老布局/手工覆盖）仍按实体文件存在判定。 */
    private static boolean cdbPathsPresent(String[] cdbPaths) {
        App app = App.get();
        for (String path : cdbPaths) {
            if (path == null || path.isEmpty()) {
                return false;
            }
            if (path.startsWith(Constants.ASSET_ARCHIVE_PREFIX)) {
                if (app == null) {
                    return false;
                }
                try (InputStream is = app.getAssets().open(
                        path.substring(Constants.ASSET_ARCHIVE_PREFIX.length()))) {
                    if (is == null) {
                        return false;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "asset cdb not readable: " + path, t);
                    return false;
                }
            } else if (!new File(path).isFile()) {
                return false;
            }
        }
        return true;
    }

    /** 资源指纹：主 cdb 列表、scripts.zip 与 expansions 散 cdb 的大小+mtime；变化即需热重载引擎卡数据。
     *  scripts.zip 与 asset: 前缀的主库均直读 APK assets：进程内 asset 不可变（升级会重启
     *  进程），asset 路径拼其长度/标记常量即可，不会因 File 读不到而假报“变化”。 */
    private static String resourcesFingerprint(String rootPath, String[] cdbPaths) {
        StringBuilder sb = new StringBuilder(128);
        for (String path : cdbPaths) {
            if (path != null && path.startsWith(Constants.ASSET_ARCHIVE_PREFIX)) {
                // asset 虚拟路径：进程内恒定，按路径本身计入指纹
                sb.append(path).append(":asset;");
                continue;
            }
            File f = path == null ? new File("") : new File(path);
            sb.append(path).append(':').append(f.isFile() ? f.length() : -1)
                    .append(':').append(f.isFile() ? f.lastModified() : 0).append(';');
        }
        sb.append("scripts:").append(assetScriptsLength());
        File expDir = new File(rootPath, Constants.CORE_EXPANSIONS);
        File[] looseCdbs = expDir.listFiles(f -> f.isFile() && !f.getName().startsWith(".")
                && f.getName().toLowerCase(Locale.ROOT).endsWith(".cdb"));
        if (looseCdbs != null && looseCdbs.length > 0) {
            Arrays.sort(looseCdbs, (a, b) -> a.getName().toLowerCase(Locale.ROOT)
                    .compareTo(b.getName().toLowerCase(Locale.ROOT)));
            for (File f : looseCdbs) {
                sb.append("cdb:").append(f.getName()).append(':').append(f.length())
                        .append(':').append(f.lastModified()).append(';');
            }
        }
        return sb.toString();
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
     * 卡包档案指纹：包名 + 大小 + mtime 串接。任一个包被新增、删除或就地覆写都会变化，
     * 用于触发 {@code reloadCards}（native 重扫档案）。
     */
    private static String packsFingerprint(String resourcePath) {
        StringBuilder sb = new StringBuilder(128);
        for (File f : collectPacks(resourcePath)) {
            sb.append(f.getName()).append(':').append(f.length())
                    .append(':').append(f.lastModified()).append(';');
        }
        return sb.toString();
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
