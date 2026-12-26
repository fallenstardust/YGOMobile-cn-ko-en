package cn.garymb.ygomobile;

import static cn.garymb.ygomobile.Constants.DATABASE_NAME;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.utils.BotUtil;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.windbot.WindBotCardDb;
import cn.garymb.ygomobile.windbot.WindBotNative;

/**
 * windbot 全局监听：
 * RUN_WINDBOT 接收器进程级只注册一次；WindBotNative.initAndroid 每个进程只成功执行一次
 * （重复 init 会在上一轮 bot 线程仍存活时重建牌组/数据库注册表，产生竞态），
 * 仅资源更新后（ResCheckTask 资源检查完成后）以 forceReinit=true 强制重初始化。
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
     * 可在任意线程调用：initAndroid 较耗时（加载 cards.cdb），应在后台线程执行；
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
            // initAndroid 同步读取全部 cdb；无论成功/抛异常都在 finally 删除本次物化的临时文件
            List<File> tempCdbs = new ArrayList<>();
            try {
                // bot.conf 直接读 assets（物化到缓存的路径）
                File botConf = BotUtil.getAssetBotConfFile();
                // 收集各 cdb 路径列表（低→高优先级），交给 WindBot C# 层按顺序加载覆盖。
                String dbPaths = WindBotCardDb.buildDbPaths(context, tempCdbs);
                if (dbPaths == null || dbPaths.isEmpty()) {
                    // 路径列表为空：退回物化 assets 主库
                    File fallback = new File(context.getCacheDir(), "cards_windbot_asset.cdb");
                    try {
                        IOUtils.copyAssetToFile(context,
                                Constants.ASSETS_PATH + DATABASE_NAME, fallback);
                        tempCdbs.add(fallback);
                        dbPaths = fallback.getAbsolutePath();
                    } catch (Throwable ignored) {
                    }
                    Log.w(TAG, "windbot cdb: fallback single path " + dbPaths);
                }
                // 人机卡组（Decks）与对话（Dialogs）由 libwindbot.so 通过 AssetManager 直读 APK assets，
                // 不再复制到 files/ygocore/windbot
                boolean initOk = WindBotNative.initAndroid(context.getAssets(),
                        settings.getResourcePath(),
                        dbPaths,
                        botConf.getAbsolutePath());
                sInitialized = initOk;
                if (!sInitialized) {
                    Log.e(TAG, "init windbot failed, see logcat tag WindBot for the C# exception");
                }
            } catch (Throwable e) {
                sInitialized = false;
                Log.e(TAG, "init windbot error " + e.getMessage(), e);
            } finally {
                for (File f : tempCdbs) {
                    if (f == null) continue;
                    try {
                        if (f.exists() && !f.delete()) {
                            f.deleteOnExit();
                            Log.w(TAG, "delete temp windbot cdb failed: " + f);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "delete temp windbot cdb error: " + f, t);
                    }
                }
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
            // 接收器只收本包广播（配合 broadcastRun 里的 setPackage 限定到本包）
            context.getApplicationContext().registerReceiver(sReceiver,
                    new IntentFilter(ACTION_RUN_WINDBOT));
            Log.i(TAG, "RUN_WINDBOT listener registered");
        }
    }

    /**
     * 投递一次人机启动请求（给 {@link #startListening} 注册的常驻接收器）。
     *
     * <p>广播显式限定到本包：隐式广播在部分 ROM 上不保证能送达自己。调用方不自己拼 Intent，
     * 避免漏了包限定。
     */
    public static void broadcastRun(Context context, String args) {
        if (context == null) {
            return;
        }
        context.sendBroadcast(new Intent(ACTION_RUN_WINDBOT)
                .setPackage(context.getPackageName())
                .putExtra(EXTRA_ARGS, args));
    }
}
