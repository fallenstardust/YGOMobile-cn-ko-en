package cn.garymb.ygomobile.windbot;

import android.content.res.AssetManager;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * WindBot 原生库入口。
 *
 * <p>libwindbot.so 由 windbot 的 C# 源码经 .NET NativeAOT 针对 Android bionic 编译而来，
 * 构建与 Android 适配层均在 libcore（libcore/build.gradle 与 libcore/windbot/），
 * windbot 标准库仓库保持零改动；JNI 导出见 {@code libcore/windbot/glue/JniExports.cs}。
 * 旧的 libWindbot.aar（Embeddinator-4000 + Mono 运行时 + JNA）已不再使用。
 *
 * <p>字符串以 UTF-8 字节数组 + 结尾 NUL 传入，避免 JNI Modified UTF-8 对非 BMP
 * 字符（例如 emoji 卡组名）的编码差异。
 *
 * <p>NativeAOT 仅支持 64 位 bionic（linux-bionic-arm64 / linux-bionic-x64），
 * 因此 32 位 ABI 没有对应 .so，加载失败由 {@code WindBotService} 统一捕获记录。
 */
public final class WindBotNative {
    static {
        // windbot 通过 P/Invoke("sqlite3") 读取 cards.cdb，先加载自有 libsqlite3.so，
        // 保证动态链接器按 soname 命中 APK nativeLibraryDir 中的库。
        System.loadLibrary("sqlite3");
        System.loadLibrary("windbot");
    }

    /** 持有 AssetManager 强引用，保证 native 侧缓存的 AAssetManager* 在进程内有效 */
    private static AssetManager sAssetManager;

    private WindBotNative() {
    }

    /**
     * 初始化：资源根目录、cards.cdb、bot.conf，以及直读 APK assets 用的 AssetManager
     * （人机卡组 assets/data/windbot/Decks 与对话 assets/data/windbot/Dialogs）。
     * 有 bot 线程运行中时 native 侧会跳过重建（返回状态 2），由 {@code WindBotService} 留待下次安全时机重试。
     *
     * @param assetManager 用于直读 assets 人机资源（可为 null 时回退本地文件系统）
     * @return true 表示初始化成功；失败原因（含 C# 异常堆栈）见 logcat tag "WindBot"
     */
    public static boolean initAndroid(AssetManager assetManager, String assetPath,
                                      String databasePath, String confPath) {
        return initAndroidWithStatus(assetManager, assetPath, databasePath, confPath) == 0;
    }

    /**
     * 与 {@link #initAndroid} 相同，但返回 native 状态码：0 成功、1 异常失败、2 有 bot 运行中跳过。
     */
    public static int initAndroidWithStatus(AssetManager assetManager, String assetPath,
                                            String databasePath, String confPath) {
        sAssetManager = assetManager;
        return initAndroid0(utf8z(assetPath), utf8z(databasePath), utf8z(confPath),
                assetManager);
    }

    /**
     * 拉起一个人机实例（立即返回，机器人在独立 C# 线程中运行）。
     *
     * @param args Key=Value 形式的参数串，支持单引号包裹含空格的路径，支持 Random=flag
     */
    public static void runAndroid(String args) {
        runAndroid0(utf8z(args));
    }

    private static byte[] utf8z(String value) {
        if (value == null) {
            return new byte[]{0};
        }
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        return Arrays.copyOf(raw, raw.length + 1);
    }

    private static native int initAndroid0(byte[] assetPath, byte[] databasePath, byte[] confPath,
                                           AssetManager assetManager);

    private static native void runAndroid0(byte[] args);
}
