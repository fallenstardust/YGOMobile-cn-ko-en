package cn.garymb.ygomobile.windbot;

import android.content.res.AssetManager;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

// WindBot NativeAOT 库入口（libwindbot.so，仅 64 位 bionic）；卡表由 Java 读库后以快照推送，不再加载 sqlite3。
public final class WindBotNative {
    private static final String TAG = "WindBotNative";
    private static final boolean LOADED = loadNativeLibrary();

    /** 持有 AssetManager 强引用，保证 native 侧缓存的 AAssetManager* 在进程内有效 */
    private static AssetManager sAssetManager;

    private WindBotNative() {
    }

    private static boolean loadNativeLibrary() {
        try {
            System.loadLibrary("windbot");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "libwindbot.so unavailable: " + t.getMessage());
            return false;
        }
    }

    /** libwindbot.so 是否加载成功（32 位 ABI 无该库时返回 false） */
    public static boolean isAvailable() {
        return LOADED;
    }

    /** 初始化资源根、bot.conf 与直读 APK assets 的 AssetManager；返回 0 成功、2 有 bot 运行跳过，未加载库返回 -1。 */
    public static boolean initAndroid(AssetManager assetManager, String assetPath, String confPath) {
        return initAndroidWithStatus(assetManager, assetPath, confPath) == 0;
    }

    public static int initAndroidWithStatus(AssetManager assetManager, String assetPath,
                                            String confPath) {
        if (!LOADED) {
            return -1;
        }
        sAssetManager = assetManager;
        return initAndroid0(utf8z(assetPath), utf8z(confPath), assetManager);
    }

    /** 立即原子替换 WindBot 卡表（允许 bot 运行中换表）；返回 true 表示推送成功。 */
    public static boolean updateCards(byte[] snapshot) {
        return LOADED && snapshot != null && updateCards0(snapshot) == 0;
    }

    /** WindBot 当前已应用的快照代次，未加载库时返回 -1。 */
    public static int getCardGeneration() {
        return LOADED ? getCardGeneration0() : -1;
    }

    /** 拉起一个人机实例（立即返回，机器人在独立 C# 线程中运行）。 */
    public static void runAndroid(String args) {
        if (LOADED) {
            runAndroid0(utf8z(args));
        }
    }

    private static byte[] utf8z(String value) {
        if (value == null) {
            return new byte[]{0};
        }
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        return Arrays.copyOf(raw, raw.length + 1);
    }

    private static native int initAndroid0(byte[] assetPath, byte[] confPath,
                                           AssetManager assetManager);

    private static native int updateCards0(byte[] snapshot);

    private static native int getCardGeneration0();

    private static native void runAndroid0(byte[] args);
}
