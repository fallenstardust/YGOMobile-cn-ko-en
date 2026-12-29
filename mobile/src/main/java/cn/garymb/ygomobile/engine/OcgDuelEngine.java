package cn.garymb.ygomobile.engine;

import android.content.res.AssetManager;
import android.util.Log;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.NativeInitOptions;
import cn.garymb.ygomobile.utils.CrashHandler;

/**
 * 薄 JNI 决斗引擎门面（libygoengine.so）。
 *
 * <p>本类是 ocgcore 引擎全部 native 方法的<b>唯一</b>声明处，调用方（局域网服务器的
 * ServerDuel、残局、人机）只通过它访问引擎，不直接接触 JNI。
 *
 * <p>库缺失（未打包 / 非 ARM ABI）时 {@link #isAvailable()} 返回 false，
 * 所有 native 包装方法在未加载时安全返回默认值，避免 {@link UnsatisfiedLinkError}
 * 令调用线程静默崩溃。
 *
 * <p>典型驱动顺序（无状态转发，与 gframe single_duel.cpp 对偶）：
 * <pre>
 *   OcgDuelEngine.init(rootPath, cdbPaths, readExpansions[, assets]);
 *   long duel = OcgDuelEngine.createDuelV2(seed8);
 *   OcgDuelEngine.setPlayerInfo(duel, 0, lp, hand, draw);
 *   OcgDuelEngine.setPlayerInfo(duel, 1, lp, hand, draw);
 *   for (code : deckMain)  OcgDuelEngine.newCard(duel, code, p, p, LOCATION_DECK, 0, POS_FACEDOWN_DEFENSE);
 *   for (code : deckExtra) OcgDuelEngine.newCard(duel, code, p, p, LOCATION_EXTRA, 0, POS_FACEDOWN_DEFENSE);
 *   OcgDuelEngine.startDuel(duel, options);
 *   while (running) {
 *       int r = OcgDuelEngine.process(duel);
 *       int len = r &amp; PROCESSOR_BUFFER_LEN;
 *       if (len &gt; 0) handleMessage(OcgDuelEngine.getMessage(duel));
 *       ...
 *   }
 *   OcgDuelEngine.endDuel(duel);
 * </pre>
 */
public final class OcgDuelEngine {
    private static final String TAG = "OcgDuelEngine";

    private static final boolean LOADED = loadLibraryQuietly();

    // ===== process() 返回值解码（对齐 common.h） =====
    public static final int PROCESSOR_BUFFER_LEN = 0x0fffffff;
    public static final int PROCESSOR_FLAG = 0xf0000000;
    public static final int PROCESSOR_NONE = 0;
    public static final int PROCESSOR_WAITING = 0x10000000;
    public static final int PROCESSOR_END = 0x20000000;

    // ===== 卡片位置（对齐 common.h LOCATION_*） =====
    public static final int LOCATION_DECK = 0x01;
    public static final int LOCATION_HAND = 0x02;
    public static final int LOCATION_MZONE = 0x04;
    public static final int LOCATION_SZONE = 0x08;
    public static final int LOCATION_GRAVE = 0x10;
    public static final int LOCATION_REMOVED = 0x20;
    public static final int LOCATION_EXTRA = 0x40;

    // ===== 布阵姿态（对齐 common.h POS_*） =====
    public static final int POS_FACEUP_ATTACK = 0x1;
    public static final int POS_FACEDOWN_ATTACK = 0x2;
    public static final int POS_FACEUP_DEFENSE = 0x4;
    public static final int POS_FACEDOWN_DEFENSE = 0x8;

    // ===== 决斗规则位（对齐 common.h DUEL_*） =====
    public static final int DUEL_PSEUDO_SHUFFLE = 0x10;
    public static final int DUEL_TAG_MODE = 0x20;
    /** common.h L426：残局/单机结束把场上卡送回卡组顶（gframe chkSinglePlayReturnDeckTop） */
    public static final int DUEL_RETURN_DECK_TOP = 0x80;

    // ===== 查询字段掩码（对齐 common.h QUERY_*） =====
    public static final int QUERY_CODE = 0x1;
    public static final int QUERY_POSITION = 0x2;
    public static final int QUERY_ALIAS = 0x4;
    public static final int QUERY_TYPE = 0x8;
    public static final int QUERY_LEVEL = 0x10;
    public static final int QUERY_RANK = 0x20;
    public static final int QUERY_ATTRIBUTE = 0x40;
    public static final int QUERY_RACE = 0x80;
    public static final int QUERY_ATTACK = 0x100;
    public static final int QUERY_DEFENSE = 0x200;
    public static final int QUERY_BASE_ATTACK = 0x400;
    public static final int QUERY_BASE_DEFENSE = 0x800;
    public static final int QUERY_REASON = 0x1000;
    public static final int QUERY_REASON_CARD = 0x2000;
    public static final int QUERY_EQUIP_CARD = 0x4000;
    public static final int QUERY_TARGET_CARD = 0x8000;
    public static final int QUERY_OVERLAY_CARD = 0x10000;
    public static final int QUERY_COUNTERS = 0x20000;
    public static final int QUERY_OWNER = 0x40000;
    public static final int QUERY_STATUS = 0x80000;
    public static final int QUERY_LSCALE = 0x200000;
    public static final int QUERY_RSCALE = 0x400000;
    public static final int QUERY_LINK = 0x800000;

    private OcgDuelEngine() {
    }

    private static boolean loadLibraryQuietly() {
        try {
            System.loadLibrary("ygoengine");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "libygoengine.so 未加载，决斗引擎不可用", t);
            return false;
        }
    }

    /** 引擎是否可用（native 库是否成功加载）。 */
    public static boolean isAvailable() {
        return LOADED;
    }

    /** 不可用时抛异常前统一走此判断，返回 false 表示调用方应放弃并给出用户反馈。 */
    private static boolean notReady(String op) {
        if (LOADED) {
            return false;
        }
        Log.w(TAG, "引擎不可用，忽略调用: " + op);
        return true;
    }

    // ==================== 引擎脚本日志（errorlog） ====================

    /** 引擎脚本日志监听（对齐 gframe Game::AddDebugMsg）：在驱动 process() 的线程上回调 */
    public interface EngineLogListener {
        void onEngineLog(String message);
    }

    /** 进程内同一时刻只有一个引擎宿主（单个 Activity），故用静态登记；由 GameEngine 挂接/注销 */
    private static volatile EngineLogListener sEngineLogListener;

    public static void setEngineLogListener(EngineLogListener listener) {
        sEngineLogListener = listener;
    }

    // ==================== native 方法（唯一声明处） ====================

    private static native boolean nativeInit(String rootPath, String[] cdbPaths,
            boolean readExpansions);

    /** 传入 APK AssetManager：native 主脚本档案改直读 assets/data/scripts.zip */
    private static native void nativeSetAssetManager(AssetManager assetManager);

    /**
     * 告知当前资料语言的残局 asset 前缀（中文 data/single、其他 en/data/single），
     * engineScriptReader 处理 ./single/* 时先拼该前缀走 AAsset，未命中再回落实体目录
     */
    private static native void nativeSetSingleAssetPrefix(String prefix);

    /** 安装原生崩溃信号处理器（信号处理器会落盘日志并回调 {@link CrashHandler#onNativeCrash()}） */
    private static native void nativeInstallCrashHandler(String[] logDirs);

    private static native void nativeReloadCards(String[] cdbPaths, boolean readExpansions);

    private static native long nativeCreateDuelV2(int[] seedSequence);

    private static native long nativeCreateDuel(int seed);

    private static native void nativeSetPlayerInfo(long duel, int playerid, int lp, int startCount,
            int drawCount);

    private static native void nativeNewCard(long duel, int code, int owner, int controller,
            int location, int sequence, int position);

    private static native void nativeNewTagCard(long duel, int code, int owner, int location);

    private static native void nativeStartDuel(long duel, int options);

    private static native void nativeEndDuel(long duel);

    private static native int nativeProcess(long duel);

    private static native byte[] nativeGetMessage(long duel);

    /** 拉取本驱动线程自上次 process() 以来累积的脚本日志（UTF-8，多条以 '\0' 分隔） */
    private static native byte[] nativePollEngineLog();

    private static native void nativeSetResponseI(long duel, int value);

    private static native void nativeSetResponseB(long duel, byte[] resp);

    private static native int nativeQueryFieldCount(long duel, int player, int location);

    private static native byte[] nativeQueryFieldCard(long duel, int player, int location, int flag,
            int useCache);

    private static native byte[] nativeQueryCard(long duel, int player, int location, int sequence,
            int flag, int useCache);

    private static native byte[] nativeQueryFieldInfo(long duel);

    private static native int nativePreloadScript(long duel, String scriptName);

    // ==================== 安全包装 ====================

    /** 原生崩溃信号处理器是否已安装（进程内一次即可） */
    private static volatile boolean sNativeCrashHandlerInstalled;

    /**
     * 安装原生崩溃信号处理器（幂等）：决斗引擎在 JNI 层崩溃（SIGSEGV/SIGABRT 等）不会产生
     * Java 未捕获异常，全局 CrashHandler 完全收不到。这里把 CrashHandler 的日志候选目录
     * 交给 native：往后引擎原生崩溃时先落盘一份 native-crash 日志，再回调
     * {@link CrashHandler#onNativeCrash()} 弹“软件错误退出”，进程随后照常退出。
     * libygoengine 未加载（非 ARM ABI/未打包）时静默跳过。
     */
    public static void installNativeCrashHandler() {
        if (!LOADED || sNativeCrashHandlerInstalled) {
            return;
        }
        sNativeCrashHandlerInstalled = true;
        try {
            nativeInstallCrashHandler(CrashHandler.getInstance().getLogDirPaths());
        } catch (Throwable t) {
            Log.e(TAG, "nativeInstallCrashHandler 失败", t);
        }
    }

    /**
     * 初始化引擎（不传 AssetManager：主脚本档案读 {@code <root>/scripts.zip}）。
     * 兼容旧调用的重载，等价于 {@link #init(String, String[], boolean, AssetManager)} 传 null。
     */
    public static boolean init(String rootPath, String[] cdbPaths, boolean readExpansions) {
        return init(rootPath, cdbPaths, readExpansions, null);
    }

    /**
     * 初始化引擎。
     *
     * @param rootPath        资源根目录（ygocore/，其下含 single/、可选 expansions/ 与卡包
     *                        zip/ypk、以及 asset 不可用时回落的本地 scripts.zip）
     * @param cdbPaths        主资源档卡片数据库绝对路径，按优先级从低到高（主 cards.cdb 等）；
     *                        扩展卡数据（卡包档案内 cdb 与 expansions 散 cdb）由 native 自己
     *                        扫档案就地加载，均在本列表之后装载，故优先级恒高于主库
     * @param readExpansions  是否读取扩展卡包（用户开关 {@code isReadExpansions}）；
     *                        false 时 native 不扫任何卡包档案、也不读包内 cdb
     * @param assetManager    APK 资产管理器（App#getAssets）：传入后 native 主脚本档案
     *                        （scripts.zip）改直读 {@code assets/data/scripts.zip}（卡包
     *                        ＞ scripts.zip ＞ 主散目录的优先级不变）；null 或 asset
     *                        不可用时回落本地 {@code <root>/scripts.zip}
     * @return 成功返回 true；库不可用或加载失败返回 false
     */
    public static boolean init(String rootPath, String[] cdbPaths, boolean readExpansions,
            AssetManager assetManager) {
        if (notReady("init") || rootPath == null) {
            return false;
        }
        // 先装原生崩溃捕获再进 native：init 本身到后续所有 process/query 崩溃都能落盘+弹错
        installNativeCrashHandler();
        try {
            if (assetManager != null) {
                nativeSetAssetManager(assetManager);
            }
            // 先告知残局 asset 前缀，保证首次 init 后 script reader 就能优先看 asset
            syncSingleAssetPrefix();
            return nativeInit(rootPath, cdbPaths == null ? new String[0] : cdbPaths,
                    readExpansions);
        } catch (Throwable t) {
            Log.e(TAG, "nativeInit 失败", t);
            return false;
        }
    }

    /**
     * 同步当前资料语言对应的残局 asset 前缀；语言切换后调用即可生效，无需重启新引擎。
     * NativeInitOptions.mSingleAssetPrefix 由 AppsSettingsBase 拼当前语言写入，带 "asset:" 前缀时 native 侧自动剥掉。
     */
    public static void syncSingleAssetPrefix() {
        if (notReady("syncSingleAssetPrefix")) {
            return;
        }
        try {
            NativeInitOptions opts = AppsSettings.get().getNativeInitOptions();
            nativeSetSingleAssetPrefix(opts.mSingleAssetPrefix);
        } catch (Throwable t) {
            Log.w(TAG, "nativeSetSingleAssetPrefix failed, single lua will only use local dir", t);
        }
    }

    /**
     * 重新装载卡片数据（卡组/卡包变更后）：沿用已设置的 rootPath，并强制 native 重扫卡包
     * 档案，因此包的新增/删除/覆写无需重启应用即可生效。
     */
    public static void reloadCards(String[] cdbPaths, boolean readExpansions) {
        if (notReady("reloadCards")) {
            return;
        }
        try {
            syncSingleAssetPrefix();
            nativeReloadCards(cdbPaths == null ? new String[0] : cdbPaths, readExpansions);
        } catch (Throwable t) {
            Log.e(TAG, "nativeReloadCards 失败", t);
        }
    }

    /** 以 8×32 位种子序列创建决斗（v2 随机源，对齐 create_duel_v2）。返回句柄，失败返回 0。 */
    public static long createDuelV2(int[] seedSequence) {
        if (notReady("createDuelV2")) {
            return 0L;
        }
        return nativeCreateDuelV2(seedSequence);
    }

    /** 以单一种子创建决斗（v1 随机源，兼容旧回放/残局）。返回句柄，失败返回 0。 */
    public static long createDuel(int seed) {
        if (notReady("createDuel")) {
            return 0L;
        }
        return nativeCreateDuel(seed);
    }

    public static void setPlayerInfo(long duel, int playerid, int lp, int startCount, int drawCount) {
        if (notReady("setPlayerInfo") || duel == 0L) {
            return;
        }
        nativeSetPlayerInfo(duel, playerid, lp, startCount, drawCount);
    }

    public static void newCard(long duel, int code, int owner, int controller, int location,
            int sequence, int position) {
        if (notReady("newCard") || duel == 0L) {
            return;
        }
        nativeNewCard(duel, code, owner, controller, location, sequence, position);
    }

    public static void newTagCard(long duel, int code, int owner, int location) {
        if (notReady("newTagCard") || duel == 0L) {
            return;
        }
        nativeNewTagCard(duel, code, owner, location);
    }

    public static void startDuel(long duel, int options) {
        if (notReady("startDuel") || duel == 0L) {
            return;
        }
        nativeStartDuel(duel, options);
    }

    public static void endDuel(long duel) {
        if (notReady("endDuel") || duel == 0L) {
            return;
        }
        nativeEndDuel(duel);
    }

    /** 推进引擎，返回 process 结果（用 {@link #PROCESSOR_FLAG}/{@link #PROCESSOR_BUFFER_LEN} 解码）。 */
    public static int process(long duel) {
        if (notReady("process") || duel == 0L) {
            return PROCESSOR_END;
        }
        int result = nativeProcess(duel);
        drainEngineLog();
        return result;
    }

    /**
     * 派发本线程在刚才那次 process() 里产生的脚本日志（对齐 gframe single_duel.cpp::MessageHandler
     * → Game::AddDebugMsg）：脚本错误不在 get_message 的消息流里，只能在这里拉取。
     * <p>旧版 libygoengine.so 未导出 nativePollEngineLog 时静默跳过（UnsatisfiedLinkError 兜住），
     * 不影响对局本身；无监听方时也照常拉走，避免 native 缓冲无限累积。
     */
    private static void drainEngineLog() {
        byte[] data;
        try {
            data = nativePollEngineLog();
        } catch (Throwable t) {
            return;
        }
        EngineLogListener listener = sEngineLogListener;
        if (listener == null || data == null || data.length == 0) {
            return;
        }
        String all = new String(data, java.nio.charset.StandardCharsets.UTF_8);
        for (String msg : all.split("\u0000")) {
            if (!msg.isEmpty()) {
                listener.onEngineLog(msg);
            }
        }
    }

    /** 取出一条引擎消息；无消息或不可用时返回空数组。 */
    public static byte[] getMessage(long duel) {
        if (notReady("getMessage") || duel == 0L) {
            return new byte[0];
        }
        byte[] msg = nativeGetMessage(duel);
        return msg == null ? new byte[0] : msg;
    }

    public static void setResponseI(long duel, int value) {
        if (notReady("setResponseI") || duel == 0L) {
            return;
        }
        nativeSetResponseI(duel, value);
    }

    public static void setResponseB(long duel, byte[] resp) {
        if (notReady("setResponseB") || duel == 0L) {
            return;
        }
        nativeSetResponseB(duel, resp);
    }

    public static int queryFieldCount(long duel, int player, int location) {
        if (notReady("queryFieldCount") || duel == 0L) {
            return 0;
        }
        return nativeQueryFieldCount(duel, player, location);
    }

    /**
     * 查询某玩家某区域全部卡片数据（对齐 query_field_card）。
     * 返回字段数据块序列（不含头部），每块 {@code [int32 clen(含自身)][int32 flag][code][position]...}。
     * flag 会自动并入 QUERY_CODE|QUERY_POSITION；useCache：1=用缓存（默认），0=强制刷新（洗牌等）。
     */
    public static byte[] queryFieldCard(long duel, int player, int location, int flag, int useCache) {
        if (notReady("queryFieldCard") || duel == 0L) {
            return new byte[0];
        }
        byte[] buf = nativeQueryFieldCard(duel, player, location, flag | (QUERY_CODE | QUERY_POSITION), useCache);
        return buf == null ? new byte[0] : buf;
    }

    /**
     * 查询单张卡片数据（对齐 query_card）。返回字段数据块（不含头部）。
     * flag 自动并入 QUERY_CODE|QUERY_POSITION；RefreshSingle 需 useCache=0。
     */
    public static byte[] queryCard(long duel, int player, int location, int sequence, int flag, int useCache) {
        if (notReady("queryCard") || duel == 0L) {
            return new byte[0];
        }
        byte[] buf = nativeQueryCard(duel, player, location, sequence, flag | (QUERY_CODE | QUERY_POSITION), useCache);
        return buf == null ? new byte[0] : buf;
    }

    public static byte[] queryFieldInfo(long duel) {
        if (notReady("queryFieldInfo") || duel == 0L) {
            return new byte[0];
        }
        byte[] buf = nativeQueryFieldInfo(duel);
        return buf == null ? new byte[0] : buf;
    }

    /** 残局模式：预加载脚本（如 "./single/xxx.lua"），返回非 0 表示成功。 */
    public static int preloadScript(long duel, String scriptName) {
        if (notReady("preloadScript") || duel == 0L) {
            return 0;
        }
        return nativePreloadScript(duel, scriptName);
    }
}
