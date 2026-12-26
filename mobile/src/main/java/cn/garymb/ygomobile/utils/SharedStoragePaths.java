package cn.garymb.ygomobile.utils;

import android.os.Environment;
import android.text.TextUtils;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;

/**
 * 公共外部目录（{@code /storage/emulated/0/ygocore/}，即 {@code Constants.ORI_*}）与应用私有目录
 * 之间的落点选择。
 *
 * <p>分区存储是否生效，判据是<b>被装包的 targetSdk</b>（清单里的 {@code requestLegacyExternalStorage}
 * 只对 targetSdk &lt;= 29 有效），不是设备版本；但包 targetSdk 达标也不保证公共目录真能读写（厂商 ROM
 * 收紧、用户撤销授权）。所以这里一律<b>实测</b>：建目录 + 写探针文件 + 删探针，失败就认为该位置不可用，
 * 不按系统版本猜。
 *
 * <p>两条约定，目的是不丢老玩家的数据：
 * <ul>
 *     <li>写入按能力降级：公共目录可写就落公共目录（玩家用文件管理器直接能看到备份和日志），
 *     否则落应用私有外部目录；</li>
 *     <li>读取遍历候选（公共老位置在前、私有位置在后），任一处有内容就用；绝不删除任何一侧。</li>
 * </ul>
 */
public final class SharedStoragePaths {
    private static final String TAG = "SharedStoragePaths";
    /** 探针文件名（隐藏文件，写完即删，不参与任何列表展示） */
    private static final String PROBE = ".wprobe";
    /** 私有目录下的卡组备份目录名（必须与 deck 本身不同名，否则复制会自己套自己） */
    private static final String PRIVATE_BACKUP = "deckBackup";
    /** 进程内缓存：路径 -&gt; 是否可建可写。授权变化很少，进程内只探一次，避免每次落盘都试 */
    private static final Map<String, Boolean> sUsable = new HashMap<>();

    private SharedStoragePaths() {
    }

    /** 目录能建能写吗（按路径缓存结果） */
    public static boolean usableDir(String path) {
        if (TextUtils.isEmpty(path)) {
            return false;
        }
        boolean ok;
        synchronized (sUsable) {
            Boolean cached = sUsable.get(path);
            if (cached != null) {
                return cached;
            }
            ok = probe(path);
            sUsable.put(path, ok);
        }
        Log.i(TAG, (ok ? "可写：" : "不可写（分区存储或授权限制）：") + path);
        return ok;
    }

    private static boolean probe(String path) {
        File dir = new File(path);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            return false;
        }
        File probe = new File(dir, PROBE);
        try (FileOutputStream out = new FileOutputStream(probe)) {
            out.write(1);
            return probe.isFile();
        } catch (Throwable t) {
            return false;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            probe.delete();
        }
    }

    /** 丢掉缓存：改了游戏目录、或拿到/撤销了存储授权之后重新探测 */
    public static void clearCache() {
        synchronized (sUsable) {
            sUsable.clear();
        }
    }

    /** 外部存储根还能直写吗（决定备份、日志要不要继续落公共目录） */
    public static boolean publicRootWritable() {
        try {
            return usableDir(Environment.getExternalStorageDirectory().getAbsolutePath());
        } catch (Throwable t) {
            Log.w(TAG, "探测外部存储根失败", t);
            return false;
        }
    }

    /** 卡组备份的写入落点：公共老目录优先（便于自查），否则落私有目录 */
    public static File deckBackupDir() {
        if (publicRootWritable()) {
            return new File(Constants.ORI_DECK);
        }
        return new File(privateRoot(), PRIVATE_BACKUP);
    }

    /**
     * 还原时要找的卡组备份位置（老备份留在公共目录，迁到私有目录后也必须仍能还原）：
     * 公共老位置在前，私有位置在后，只列出真实存在且非空的目录。
     */
    public static List<File> deckBackupCandidates() {
        List<File> out = new ArrayList<>(2);
        addIfNotEmpty(out, new File(Constants.ORI_DECK));
        addIfNotEmpty(out, new File(privateRoot(), PRIVATE_BACKUP));
        return out;
    }

    /** 崩溃日志的首选公共落点；公共根不可写时返回 null，交给调用方的候选链继续降级 */
    public static String legacyLogDir() {
        return publicRootWritable() ? Constants.ORI_LOG : null;
    }

    /** 某个公共老位置（如 {@code Constants.ORI_REPLAY}）现在还能读吗——读不到时调用方应跳过而不是报错 */
    public static boolean legacyDirReadable(String legacyPath) {
        File dir = new File(legacyPath);
        if (!dir.isDirectory()) {
            return false;
        }
        String[] names = dir.list();
        return names != null;
    }

    /** 游戏资源根（应用私有外部目录下的 ygocore，或用户自定义且仍可用的路径） */
    private static File privateRoot() {
        return new File(AppsSettings.get().getResourcePath());
    }

    private static void addIfNotEmpty(List<File> out, File dir) {
        if (!dir.isDirectory()) {
            return;
        }
        File[] files = dir.listFiles();
        if (files != null && files.length > 0) {
            out.add(dir);
        }
    }
}
