package cn.garymb.ygomobile;

import static cn.garymb.ygomobile.Constants.DATABASE_NAME;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.Log;

import java.io.File;

import cn.garymb.ygomobile.utils.BotUtil;
import cn.garymb.ygomobile.windbot.WindBotCardDb;
import cn.garymb.ygomobile.windbot.WindBotNative;
import ocgcore.MultiLangData;

/**
 * windbot 全局监听：
 * RUN_WINDBOT 接收器进程级只注册一次；WindBotNative.initAndroid 每个进程只成功执行一次
 * （重复 init 会在上一轮 bot 线程仍存活时重建牌组/数据库注册表，产生竞态），
 * 仅资源更新后（ResCheckTask han case 0）以 forceReinit=true 强制重初始化。
 * YGOProActivity 启动时即后台线程调用 {@link #startListening(Context)}，
 * 使人机对战无需等到进入 PlayerWaitingDialog 才初始化，节约时间；
 * 该路径在 MainActivity 已初始化过时会直接跳过 initAndroid。
 *
 * <p>libwindbot.so 由 windbot C# 源码经 .NET NativeAOT 编译（不再依赖 libWindBot.aar），
 * 日志统一输出到 logcat，tag 为 "WindBot"，可按需过滤调试。
 */
public final class WindBotService {
    private static final String TAG = "WindBotService";
    public static final String ACTION_RUN_WINDBOT = "RUN_WINDBOT";
    public static final String EXTRA_ARGS = "args";

    /** 进程级接收器：注册一次后常驻，随进程结束释放 */
    private static BroadcastReceiver sReceiver;
    /** initAndroid 是否已在当前进程成功执行，成功后仅 forceReinit 可再次执行 */
    private static boolean sInitialized = false;

    private WindBotService() {
    }

    /**
     * 初始化 WindBot（进程内仅一次）并（仅首次）注册 RUN_WINDBOT 监听。
     * 可在任意线程调用：initAndroid 较耗时（加载 cards.cdb），YGOProActivity 路径应在后台线程执行；
     * registerReceiver 使用 applicationContext，与注册线程无关，回调仍在主线程。
     */
    public static void startListening(Context context) {
        startListening(context, false);
    }

    /**
     * @param forceReinit true 时强制重新执行 initAndroid（资源更新后按最新
     *                    bot.conf / cards.cdb 重初始化）；false 时若本进程已成功
     *                    初始化则跳过。
     */
    public static synchronized void startListening(Context context, boolean forceReinit) {
        AppsSettings settings = AppsSettings.get();
        if (!sInitialized || forceReinit) {
            Log.i(TAG, "init windbot: " + settings.getResourcePath()
                    + (forceReinit ? " (force reinit)" : ""));
            try {
                // 用户规格：新游戏UI 的 bot.conf 直接读 assets（物化到缓存的路径）；
                File botConf = BotUtil.getAssetBotConfFile();
                // 用户规格：windbot（P2 等 AI 席位）的卡库与主程序卡池同源——以 assets 对应语言的
                // cards.cdb 为基座，并入 files/ygocore 本地主库与根目录散 cdb、expansions 散 cdb，
                // 以及 zip、ypk 档案内的 cdb；合并失败才退回旧的单库通道
                String dbPath = null;
                File mergedDb = WindBotCardDb.buildMergedDb(context);
                if (mergedDb != null && mergedDb.isFile()) {
                    dbPath = mergedDb.getAbsolutePath();
                    Log.i(TAG, "windbot card db: merged " + dbPath);
                } else {
                    File localDb = new File(settings.getDataBasePath(), DATABASE_NAME);
                    dbPath = localDb.getAbsolutePath();
                    if (!localDb.isFile()) {
                        File assetDb = new File(context.getCacheDir(), "cards_asset_windbot.cdb");
                        try {
                            MultiLangData.copyAssetToFile(context,
                                    MultiLangData.assetPrefixForMain() + Constants.ASSETS_PATH + DATABASE_NAME,
                                    assetDb);
                            dbPath = assetDb.getAbsolutePath();
                        } catch (Throwable e) {
                            Log.w(TAG, "materialize asset cdb for windbot failed", e);
                        }
                    }
                    // 合并失败只退单库：卡包卡会查不到（自选卡组含包内卡时被 bot 丢卡报
                    // Deck illegal），醒目提醒这不是正常通道
                    Log.w(TAG, "windbot card db: fallback single cdb " + dbPath + "（扩展卡包不可用）");
                }
                // 人机卡组（Decks）与对话（Dialogs）由 libwindbot.so 通过 AssetManager 直读 APK assets，
                // 不再复制到 files/ygocore/windbot
                sInitialized = WindBotNative.initAndroid(context.getAssets(),
                        settings.getResourcePath(),
                        dbPath,
                        botConf.getAbsolutePath(),
                        context.getCacheDir().getAbsolutePath());
                if (!sInitialized) {
                    Log.e(TAG, "init windbot failed, see logcat tag WindBot for the C# exception");
                }
            } catch (Throwable e) {
                sInitialized = false;
                Log.e(TAG, "init windbot error " + e.getMessage(), e);
            }
        } else {
            Log.i(TAG, "windbot already initialized, skip initAndroid");
        }
        if (sReceiver == null) {
            sReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (ACTION_RUN_WINDBOT.equals(intent.getAction())) {
                        String args = intent.getStringExtra(EXTRA_ARGS);
                        // 与 initAndroid 共用类监视器：禁止 runAndroid 与后台线程
                        // 正在执行的 initAndroid 并发操作牌组/数据库注册表
                        synchronized (WindBotService.class) {
                            if (!sInitialized) {
                                // 初始化失败时不再拉起机器人，避免后续以半初始化状态崩溃
                                Log.e(TAG, "WindBot not initialized, skip launching (see logcat tag WindBot)");
                                return;
                            }
                            try {
                                WindBotNative.runAndroid(args);
                            } catch (Throwable e) {
                                Log.e(TAG, "WindBot.runAndroid error: " + e.getMessage(), e);
                            }
                        }
                    }
                }
            };
            context.getApplicationContext()
                    .registerReceiver(sReceiver, new IntentFilter(ACTION_RUN_WINDBOT));
            Log.i(TAG, "RUN_WINDBOT listener registered");
        }
    }
}
