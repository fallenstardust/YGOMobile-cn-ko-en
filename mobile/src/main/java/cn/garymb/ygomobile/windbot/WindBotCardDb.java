package cn.garymb.ygomobile.windbot;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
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
 * windbot 合并卡库（用户规格）：libwindbot.so 的 NamedCardsManager 只认单一 SQLite 文件，
 * 而人机（P2 等 AI 席位）与人机测试用到的卡池必须与主程序一致——以 assets 内对应资料语言的
 * cards.cdb 为基座，再并入 files/ygocore 的本地主库与 expansions 的散 cdb，
 * 以及根目录/expansions 下 zip、ypk 档案内的 cdb。同名卡「后并入覆盖先并入」，并入次序与
 * 主程序卡池优先级一致（低→高）：assets 语言主库（基座）→ 本地主库覆盖 → 卡包档案
 * （包名升序，靠后名包覆盖靠前）→ expansions 散 cdb（最高），与 CardManager.loadCards 同口径。
 *
 * <p>并库不用 ATTACH：Android SQLiteDatabase 对 ATTACH DATABASE 的支持随版本/ROM 不稳定
 * （部分构建直接抛异常），一旦全部源被静默跳过，windbot 侧 Deck.AddNewCard 会把查不到的
 * 卡整批丢弃、主卡组不足 40 张，服务器报 MAINCOUNT 后 bot 回一句
 * "Deck illegal. Please check the database of YGOPro and WindBot"（用户反馈）。
 * 故改为逐行 SELECT+INSERT OR REPLACE（单源一个事务），每源落行数日志，可核对。
 *
 * <p>产物是 cacheDir 下的单个实体文件，仅在 WindBotService 初始化（进程内一次、资源更新后
 * forceReinit 重建）时生成，C# 侧不做任何改动。
 */
public final class WindBotCardDb {

    private static final String TAG = "WindBotCardDb";
    /** 合并库文件名（cacheDir 下）：每次初始化前重建，随资料语言与卡包增删即时生效 */
    public static final String MERGED_FILE_NAME = "cards_windbot_merged.cdb";

    /** NamedCardsManager 只联查 datas 与 texts 两表；列名在新旧 cdb 间一致（更旧的 _id 库开不了
     *  与基座同构的连接，跳过该源）。texts 只取 id/name/desc：str1~16 是主程序脚本提示文字用的，
     *  windbot 不读，基座自带的照常保留。 */
    private static final String[] DATAS_COLUMNS =
            {"id", "ot", "alias", "setcode", "type", "level", "race", "attribute", "atk", "def", "category"};
    private static final String DATAS_INSERT = "INSERT OR REPLACE INTO main.datas"
            + " (id, ot, alias, setcode, type, level, race, attribute, atk, def, category)"
            + " VALUES (?,?,?,?,?,?,?,?,?,?,?)";
    private static final String TEXTS_SELECT = "SELECT id, name, \"desc\" FROM texts";
    private static final String TEXTS_INSERT = "INSERT OR REPLACE INTO main.texts (id, name, \"desc\")"
            + " VALUES (?,?,?)";
    private static final String DATAS_SELECT;
    static {
        StringBuilder sb = new StringBuilder("SELECT ");
        for (int i = 0; i < DATAS_COLUMNS.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(DATAS_COLUMNS[i]);
        }
        sb.append(" FROM datas");
        DATAS_SELECT = sb.toString();
    }

    private WindBotCardDb() {
    }

    /** 合并库产物文件（不触发生成）。 */
    public static File getMergedDbFile(Context context) {
        return new File(context.getCacheDir(), MERGED_FILE_NAME);
    }

    /**
     * 重建合并卡库并返回其文件；基座（assets 语言主库）都无法物化时返回 null，
     * 调用方退回「本地主库 / 单独物化 assets 主库」的旧行为。
     * 单个扩展源失败只跳过该源（与主程序读不到坏包时的降级一致），不影响其余来源，
     * 但每个源的并入行数都会落日志，最终总行数一并输出，便于核对卡池完整性。
     */
    public static File buildMergedDb(Context context) {
        AppsSettings settings = AppsSettings.get();
        File merged = getMergedDbFile(context);
        SQLiteDatabase db = null;
        try {
            // 1) 基座：assets 内对应资料语言的 cards.cdb（连同完整 schema 与 str1~16 提示文字）
            MultiLangData.copyAssetToFile(context,
                    MultiLangData.assetPrefixForMain() + Constants.ASSETS_PATH + Constants.DATABASE_NAME,
                    merged);
            db = SQLiteDatabase.openDatabase(merged.getAbsolutePath(), null,
                    SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            long base = countRows(db);
            Log.i(TAG, "merged db seeded from asset cdb: " + base + " 行 datas");
            // 2) 本地主库覆盖：files/ygocore/cards.cdb（用户手动放置/补丁落地时优先于 asset）
            mergeSource(db, settings.getDatabaseFile());
            if (settings.isReadExpansions()) {
                File root = new File(settings.getResourcePath());
                File expansions = new File(root, Constants.CORE_EXPANSIONS);
                // 3) 卡包档案（根目录与 expansions 的 zip/ypk，含包内 cdb）：按包名升序统一并入，
                //    靠后名包后读覆盖靠前——与 native ensurePacksScanned 的两目录合并升序同一基准
                List<File> archives = new ArrayList<>();
                addPackArchives(root, archives);
                addPackArchives(expansions, archives);
                sortByNameAsc(archives);
                // 扫到的档案数一并落日志：若少于预期（如设备实装了多个 zip/ypk），
                // 据此区分“档案没被扫到”还是“包内没有 cdb”
                Log.i(TAG, "pack archives found: " + archives.size());
                for (File archive : archives) {
                    List<File> extracted = null;
                    try {
                        // Android 框架 SQLite 只能按路径打开，包内 cdb 沿用 CardManager.readZipCdb
                        // 的临时物化通道，用完即删不留垃圾
                        extracted = CardManager.readZipCdb(archive.getAbsolutePath());
                        for (File cdb : extracted) {
                            mergeSource(db, cdb);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "merge cdb in pack failed: " + archive, t);
                    } finally {
                        if (extracted != null) {
                            for (File cdb : extracted) {
                                if (!cdb.delete()) {
                                    cdb.deleteOnExit();
                                }
                            }
                        }
                    }
                }
                // 4) 散 cdb（仅 expansions 下的 *.cdb）：最后并入，优先级最高；
                //    本地主库 files/ygocore/cards.cdb 已在第 2 步并入，不得再作根目录散 cdb 扫一遍，
                //    否则会反过来覆盖卡包里的同 ID 卡片
                List<File> looseCdbs = new ArrayList<>();
                addLooseCdbs(expansions, looseCdbs);
                sortByNameAsc(looseCdbs);
                Log.i(TAG, "loose cdbs found: " + looseCdbs.size());
                for (File cdb : looseCdbs) {
                    mergeSource(db, cdb);
                }
            }
            long total = countRows(db);
            // 交还前落回 DELETE 日志模式并干净关闭：Mono.Data.Sqlite 只需读到无 -wal 的自包含文件
            try {
                db.execSQL("PRAGMA journal_mode=DELETE");
            } catch (Throwable ignored) {
            }
            db.close();
            db = null;
            Log.i(TAG, "windbot merged cdb built: " + merged + " datas=" + total
                    + " 行（基座 " + base + " 行）");
            return merged;
        } catch (Throwable t) {
            Log.e(TAG, "build windbot merged cdb failed", t);
            if (merged.exists() && !merged.delete()) {
                merged.deleteOnExit();
            }
            return null;
        } finally {
            if (db != null) {
                try {
                    db.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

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

    /** 目录下的散 cdb（排除合并库自身与隐藏文件） */
    private static void addLooseCdbs(File dir, List<File> out) {
        forEachFile(dir, file -> {
            String name = file.getName().toLowerCase(Locale.US);
            if (name.endsWith(".cdb") && !file.getAbsolutePath().endsWith(MERGED_FILE_NAME)) {
                out.add(file);
            }
        });
    }

    private interface FileVisitor {
        void visit(File file);
    }

    private static void forEachFile(File dir, FileVisitor visitor) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] files = dir.listFiles(f -> f.isFile() && !f.getName().startsWith("."));
        if (files == null) {
            return;
        }
        for (File file : files) {
            visitor.visit(file);
        }
    }

    private static void sortByNameAsc(List<File> files) {
        try {
            files.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        } catch (Exception ignored) {
            // 排序异常仅影响并列优先级，不致整体失败
        }
    }

    /**
     * 把一个 cdb 源的 datas/texts 行逐行复制进合并库（INSERT OR REPLACE，同名 id 后读覆盖）：
     * 单源一个事务；源库不可开、缺表缺列（极旧 _id schema）等一律跳过该源并留日志，
     * 不中断整体合并。
     */
    private static void mergeSource(SQLiteDatabase main, File src) {
        if (src == null || !src.isFile()) {
            return;
        }
        SQLiteDatabase srcDb = null;
        try {
            srcDb = SQLiteDatabase.openDatabase(src.getAbsolutePath(), null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            main.beginTransaction();
            try {
                long datas = copyRows(srcDb, main, DATAS_SELECT, DATAS_INSERT, DATAS_COLUMNS.length, false);
                long texts = copyRows(srcDb, main, TEXTS_SELECT, TEXTS_INSERT, 3, true);
                Log.i(TAG, "merge cdb: " + src.getName() + " datas=" + datas + " texts=" + texts);
                main.setTransactionSuccessful();
            } finally {
                main.endTransaction();
            }
        } catch (Throwable t) {
            Log.w(TAG, "skip cdb source: " + src + " — " + t);
        } finally {
            if (srcDb != null) {
                try {
                    srcDb.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 按列序把源查询结果逐行绑定写入目标表；NULL 不能原样写入合并库：
     * WindBot 的 Mono.Data.Sqlite 用例按强类型读取（GetInt32/GetInt64/GetString），
     * 个别扩展库字段为 NULL 会导致整个 WindBot 初始化失败，故 datas 的 NULL 归 0、
     * texts 的 NULL 归 ""
     */
    private static long copyRows(SQLiteDatabase src, SQLiteDatabase main,
                                 String select, String insert, int columns, boolean textValues) {
        SQLiteStatement stmt = main.compileStatement(insert);
        long n = 0;
        try (Cursor c = src.rawQuery(select, null)) {
            if (c == null) {
                return 0;
            }
            while (c.moveToNext()) {
                // id 为空的行无法构成卡牌记录，跳过
                if (c.isNull(0)) {
                    continue;
                }
                stmt.clearBindings();
                for (int i = 0; i < columns; i++) {
                    int slot = i + 1;
                    if (c.isNull(i)) {
                        if (textValues && i > 0) {
                            stmt.bindString(slot, "");
                        } else {
                            stmt.bindLong(slot, 0);
                        }
                        continue;
                    }
                    switch (c.getType(i)) {
                        case Cursor.FIELD_TYPE_INTEGER:
                            stmt.bindLong(slot, c.getLong(i));
                            break;
                        case Cursor.FIELD_TYPE_FLOAT:
                            stmt.bindDouble(slot, c.getDouble(i));
                            break;
                        case Cursor.FIELD_TYPE_STRING:
                            stmt.bindString(slot, c.getString(i));
                            break;
                        default:
                            stmt.bindBlob(slot, c.getBlob(i));
                            break;
                    }
                }
                stmt.executeInsert();
                n++;
            }
        }
        return n;
    }

    private static long countRows(SQLiteDatabase db) {
        try {
            Long n = db.compileStatement("SELECT COUNT(*) FROM main.datas").simpleQueryForLong();
            return n == null ? -1 : n;
        } catch (Throwable t) {
            return -1;
        }
    }
}
