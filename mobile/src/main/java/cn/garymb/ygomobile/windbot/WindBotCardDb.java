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
 * <p>路径顺序（与 {@code ocgcore.CardManager.loadCards} 优先级口径一致）：
 * <ol>
 *   <li>assets 语言主库（物化到 cacheDir 临时文件，最低优先级基座）；</li>
 *   <li>{@code files/ygocore/cards.cdb}（本地主库，用户手动覆盖）；</li>
 *   <li>根目录与 {@code expansions/} 下 zip/ypk 档案内 cdb（按包名升序，靠后名包覆盖靠前）；</li>
 *   <li>{@code expansions/*.cdb} 散库（最高优先级；根目录散 cdb 不扫，避免覆盖卡包）。</li>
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

        // 2. 本地主库（files/ygocore/cards.cdb），覆盖 assets 同 ID 卡片
        File localDb = settings.getDatabaseFile();
        if (localDb != null && localDb.isFile()) {
            paths.add(localDb.getAbsolutePath());
            Log.i(TAG, "local main cdb: " + localDb);
        }

        if (settings.isReadExpansions()) {
            File root = new File(settings.getResourcePath());
            File expansions = new File(root, Constants.CORE_EXPANSIONS);

            // 3. 卡包档案（根目录与 expansions 的 zip/ypk）：按包名升序统一处理，
            //    包内 cdb 物化到 externalCacheDir，加入 outTempFiles 供 initAndroid 返回后删除
            List<File> archives = new ArrayList<>();
            addPackArchives(root, archives);
            addPackArchives(expansions, archives);
            sortByNameAsc(archives);
            Log.i(TAG, "pack archives found: " + archives.size());
            for (File archive : archives) {
                try {
                    List<File> extracted = CardManager.readZipCdb(archive.getAbsolutePath());
                    for (File cdb : extracted) {
                        paths.add(cdb.getAbsolutePath());
                        outTempFiles.add(cdb);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "extract cdb from pack failed: " + archive, t);
                }
            }

            // 4. expansions/ 下散 cdb（最高优先级）；根目录散 cdb 有意不扫，
            //    避免本地主库（已在步骤 2 并入）反过来覆盖卡包同 ID 卡片
            List<File> looseCdbs = new ArrayList<>();
            addLooseCdbs(expansions, looseCdbs);
            sortByNameAsc(looseCdbs);
            Log.i(TAG, "loose cdbs found: " + looseCdbs.size());
            for (File cdb : looseCdbs) {
                paths.add(cdb.getAbsolutePath());
            }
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
            files.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        } catch (Exception ignored) {
        }
    }
}
