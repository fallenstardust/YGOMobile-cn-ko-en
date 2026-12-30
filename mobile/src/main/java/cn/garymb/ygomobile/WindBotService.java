package cn.garymb.ygomobile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.io.File;

import cn.garymb.ygomobile.utils.BotUtil;
import cn.garymb.ygomobile.windbot.WindBotNative;
import ocgcore.DataManager;
import ocgcore.MultiLangData;

// windbot 全局监听：RUN_WINDBOT 接收器进程级注册一次；initAndroid 仅初始化牌组注册表/bot.conf/资源根，
// 卡表由 Java 读库后经快照代次立即推送；资源指纹仅在资源根或 bot.conf 资产路径变化或 forceReinit 时触发重初始化。
public final class WindBotService {
    private static final String TAG = "WindBotService";
    public static final String ACTION_RUN_WINDBOT = "RUN_WINDBOT";
    public static final String EXTRA_ARGS = "args";

    /** 进程级接收器：注册一次后常驻，随进程结束释放 */
    private static BroadcastReceiver sReceiver;
    /** initAndroid 是否已在当前进程成功执行 */
    private static boolean sInitialized = false;
    /** 上次成功 initAndroid 对应的资源指纹 */
    private static String sInitedFp = "";

    private WindBotService() {
    }

    public static void startListening(Context context) {
        startListening(context, false);
    }

    /** 初始化 WindBot 并确保最新卡表快照已推送（可在后台线程调用）；注册逻辑幂等。 */
    public static synchronized void startListening(Context context, boolean forceReinit) {
        if (!WindBotNative.isAvailable()) {
            Log.w(TAG, "libwindbot.so unavailable on this ABI, skip windbot init");
            return;
        }
        AppsSettings settings = AppsSettings.get();
        String fp = windBotFingerprint(settings);
        if (!sInitialized || forceReinit || !fp.equals(sInitedFp)) {
            Log.i(TAG, "init windbot: " + settings.getResourcePath()
                    + (forceReinit ? " (force reinit)" : ""));
            try {
                // bot.conf 读 assets 物化文件；人机卡组与对话由 libwindbot.so 经 AssetManager 直读 APK assets
                File botConf = BotUtil.getAssetBotConfFile();
                int status = WindBotNative.initAndroidWithStatus(context.getAssets(),
                        settings.getResourcePath(),
                        botConf.getAbsolutePath());
                if (status == 0) {
                    sInitialized = true;
                    sInitedFp = fp;
                } else if (status == 2) {
                    Log.i(TAG, "windbot reinit deferred: bot threads running");
                } else {
                    Log.e(TAG, "init windbot failed(status=" + status + "), see logcat tag WindBot for the C# exception");
                }
            } catch (Throwable e) {
                Log.e(TAG, "init windbot error " + e.getMessage(), e);
            }
        } else {
            Log.i(TAG, "windbot already initialized and unchanged, skip initAndroid");
        }
        if (sInitialized) {
            try {
                DataManager.get().ensureWindBotCardsPushed();
            } catch (Throwable e) {
                Log.w(TAG, "push windbot cards failed: " + e.getMessage(), e);
            }
        }
        if (sReceiver == null) {
            sReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (ACTION_RUN_WINDBOT.equals(intent.getAction())) {
                        String args = intent.getStringExtra(EXTRA_ARGS);
                        synchronized (WindBotService.class) {
                            if (!sInitialized) {
                                Log.e(TAG, "WindBot not initialized, skip launching (see logcat tag WindBot)");
                                return;
                            }
                            try {
                                // 运行中换表安全（C# 侧原子替换字典引用），拉起前确保卡表为最新代次
                                DataManager.get().ensureWindBotCardsPushed();
                                WindBotNative.runAndroid(args);
                            } catch (Throwable e) {
                                Log.e(TAG, "WindBot.runAndroid error: " + e.getMessage(), e);
                            }
                        }
                    }
                }
            };
            // Android 14 起运行时注册的接收器必须显式声明导出性；本接收器只收本包广播
            ContextCompat.registerReceiver(context.getApplicationContext(), sReceiver,
                    new IntentFilter(ACTION_RUN_WINDBOT), ContextCompat.RECEIVER_NOT_EXPORTED);
            Log.i(TAG, "RUN_WINDBOT listener registered");
        }
    }

    // 卡表更新改由快照代次推送，资源指纹只需跟踪资源根与 bot.conf 路径
    private static String windBotFingerprint(AppsSettings settings) {
        return settings.getResourcePath() + ';' + MultiLangData.assetBotConfNativePath();
    }

    /** 投递一次人机启动请求（显式限定本包，配合 NOT_EXPORTED 接收器）。 */
    public static void broadcastRun(Context context, String args) {
        if (context == null) {
            return;
        }
        context.sendBroadcast(new Intent(ACTION_RUN_WINDBOT)
                .setPackage(context.getPackageName())
                .putExtra(EXTRA_ARGS, args));
    }
}
