package cn.garymb.ygomobile.windbot;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import ocgcore.CardManager;
import ocgcore.MultiLangData;

/**
 * WindBot 卡库路径收集器（替代旧的 Java 侧预合并方案）。
 *
 * <p>按优先级从低到高依次收集各 cdb 的绝对路径，返回分号（;）分隔的字符串，
 * 交给 libwindbot.so 的 {@code NamedCardsManager.Init(string[])} 按顺序加载，
 * 后入库同 ID 卡片自动覆盖先入库，无需在 Java 层预先合并成单一文件。
 *
 * <p>路径顺序（与 {@code ocgcore.CardManager.loadCards} 及两套 C++ 优先级口径一致）：
 * <ol>
 *   <li>assets 语言主库（物化到 cacheDir 临时文件，最低优先级基座）；</li>
 *   <li>{@code expansions/} 下 zip/ypk 档案内 cdb（按包名升序，靠后名包覆盖靠前；根目录旧包不再识别）；</li>
 *   <li>{@code expansions/*.cdb} 散库（最高优先级；用户扩展/覆盖统一放 expansions/，
 *       根目录旧版 cards.cdb 由资源检查作为遗留副本回收）。</li>
 * </ol>
 *
 * <p>调用方须在 {@code WindBotNative.initAndroid} 返回后删除 {@code outTempFiles} 里
 * 全部临时文件（assets 物化文件与档案提取文件），避免堆积。
 */
public final class WindBotCardDb {

    private static final String TAG = "WindBotCardDb";

    private WindBotCardDb() {
    }

    /**
     * 收集各 cdb 绝对路径，返回分号分隔字符串（可直接传给 WindBotNative.initAndroid）。
     * 若无任何有效来源则返回 null，调用方须自行兜底。
     *
     * @param context     Android Context（用于获取 cacheDir / AssetManager）
     * @param outTempFiles 输出参数：方法结束后调用方负责删除的临时文件列表
     *                     （assets 物化主库 + 档案内提取的 cdb）
     */
    public static String buildDbPaths(Context context, List<File> outTempFiles) {
        AppsSettings settings = AppsSettings.get();
        List<String> paths = new ArrayList<>();

        // 1. 基座：assets 内对应资料语言的 cards.cdb，物化到 cacheDir 临时文件
        File assetDb = new File(context.getCacheDir(), "cards_windbot_asset.cdb");
        try {
            MultiLangData.copyAssetToFile(context,
                    MultiLangData.assetPrefixForMain() + Constants.ASSETS_PATH + Constants.DATABASE_NAME,
                    assetDb);
            if (assetDb.isFile()) {
                paths.add(assetDb.getAbsolutePath());
                outTempFiles.add(assetDb);
                Log.i(TAG, "asset cdb materialized: " + assetDb);
            }
        } catch (Throwable t) {
            Log.w(TAG, "materialize asset cdb failed", t);
        }

        if (settings.isReadExpansions()) {
            File expansions = settings.getExpansionsPath();

            // 2. 卡包档案（仅 expansions/ 的 zip/ypk，按包名升序）：包内 cdb 物化到 cache，
            //    加入 outTempFiles 供 initAndroid 返回后删除
            List<File> archives = new ArrayList<>();
            addPackArchives(expansions, archives);
            sortByNameAsc(archives);
            Log.i(TAG, "pack archives found: " + archives.size());
            for (File archive : archives) {
                try {
                    List<File> extracted = CardManager.readZipCdb(archive.getAbsolutePath());
                    paths.addAll(toPathList(extracted));
                    outTempFiles.addAll(extracted);
                } catch (Throwable t) {
                    Log.w(TAG, "extract cdb from pack failed: " + archive, t);
                }
            }

            // 3. expansions/ 下散 cdb（最高优先级）
            List<File> looseCdbs = new ArrayList<>();
            addLooseCdbs(expansions, looseCdbs);
            sortByNameAsc(looseCdbs);
            Log.i(TAG, "loose cdbs found: " + looseCdbs.size());
            paths.addAll(toPathList(looseCdbs));
        }

        if (paths.isEmpty()) return null;
        Log.i(TAG, "windbot cdb path list (" + paths.size() + " sources): " + TextUtils.join(" | ", paths));
        return TextUtils.join(";", paths);
    }

    // === 路径收集辅助 ===

    /** 目录下的卡包档案（zip/ypk，排除主资源档与隐藏文件） */
    private static void addPackArchives(File dir, List<File> out) {
        forEachFile(dir, file -> {
            String name = file.getName().toLowerCase(Locale.US);
            if (name.equals(Constants.CORE_PICS_ZIP) || name.equals(Constants.CORE_SCRIPTS_ZIP)) {
                return;
            }
            if (name.endsWith(".zip") || name.endsWith(Constants.YPK_FILE_EX)) {
                out.add(file);
            }
        });
    }

    /** 目录下的散 cdb（排除隐藏文件） */
    private static void addLooseCdbs(File dir, List<File> out) {
        forEachFile(dir, file -> {
            if (file.getName().toLowerCase(Locale.US).endsWith(".cdb")) {
                out.add(file);
            }
        });
    }

    private interface FileVisitor {
        void visit(File file);
    }

    private static void forEachFile(File dir, FileVisitor visitor) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles(f -> f.isFile() && !f.getName().startsWith("."));
        if (files == null) return;
        for (File file : files) {
            visitor.visit(file);
        }
    }

    private static void sortByNameAsc(List<File> files) {
        try {
            files.sort((a, b) -> a.getName().toLowerCase(Locale.ROOT)
                    .compareTo(b.getName().toLowerCase(Locale.ROOT)));
        } catch (Exception ignored) {
        }
    }

    private static List<String> toPathList(List<File> files) {
        List<String> paths = new ArrayList<>(files.size());
        for (File file : files) {
            paths.add(file.getAbsolutePath());
        }
        return paths;
    }
}
