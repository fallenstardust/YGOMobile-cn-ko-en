package cn.garymb.ygomobile.utils;

import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 引擎错误日志落盘（对齐 gframe Game::ErrorLog）：每条一行
 * {@code [yyyy-MM-dd HH:mm:ss]消息}，追加写入 {@code error.log}。
 * <p>目录与崩溃日志同源（{@link CrashHandler#getLogDirPaths()}：已授权时优先外部根目录的
 * {@code ygocore/log}，否则应用资源目录/外部私有目录/内部缓存），逐候选尝试追加；全部
 * 不可写时只保留 logcat——与 C++ 的 {@code myfopen("error.log","a")} 同语义（相对路径
 * 写不进去时静默放弃）。
 * <p>调用方：{@code EngineCallbackDelegate#onScriptLog}（ocgcore 脚本报错，日志来源见
 * {@code OcgDuelEngine} 的 EngineLogListener）；写入可能发生在引擎驱动线程，故加锁。
 */
public final class EngineErrorLog {

    private static final String TAG = "EngineErrorLog";
    private static final String FILE_NAME = "error.log";
    private static final SimpleDateFormat TIME_FORMAT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    private EngineErrorLog() {
    }

    /** 追加一条引擎错误日志（自动带时间戳与换行）；无可用目录时仅写 logcat */
    public static synchronized void append(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        String line = "[" + TIME_FORMAT.format(new Date()) + "]" + message + "\n";
        Log.w(TAG, line.trim());
        String[] dirs;
        try {
            dirs = CrashHandler.getInstance().getLogDirPaths();
        } catch (Throwable t) {
            // CrashHandler 尚未初始化等极端情况：只进 logcat
            return;
        }
        if (dirs == null || dirs.length == 0) {
            return;
        }
        for (String dirPath : dirs) {
            File file = new File(dirPath, FILE_NAME);
            try (FileOutputStream fos = new FileOutputStream(file, true)) {
                fos.write(line.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                return;
            } catch (Throwable t) {
                // 该候选目录不可写：继续下一个（与崩溃日志的候选链路同语义）
            }
        }
    }
}
