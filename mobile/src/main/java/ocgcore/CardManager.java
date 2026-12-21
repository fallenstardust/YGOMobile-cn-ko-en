package ocgcore;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;

import androidx.annotation.WorkerThread;

import com.file.zip.ZipEntry;
import com.file.zip.ZipFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.utils.IOUtils;
import ocgcore.data.Card;


public class CardManager {
    /** 卡表引用：loadCards 重建时整表替换（volatile 发布），并发读者要么看到完整旧表、
     *  要么看到完整新表，不会读到 clear+逐项put 半途的空表/脏表（SparseArray 本身非线程安全） */
    private volatile SparseArray<Card> cardDataHashMap = new SparseArray<>();
    private final String dbDir;
    private final String exDbPath;
    private static final String TAG = String.valueOf(CardManager.class);

    /** texts 表脚本提示文字列（str1~str16），对齐 C++ data_manager.cpp SELECT_STMT；
     * 供 MSG_SELECT_OPTION 按 卡号*16+n 解析卡片脚本提示文字 */
    private static final String STR_COLUMNS =
            ", str1, str2, str3, str4, str5, str6, str7, str8" +
            ", str9, str10, str11, str12, str13, str14, str15, str16";

    /**
     * @see DataManager#getCardManager()
     * @param dbDir
     * @param exPath
     */
    CardManager(String dbDir, String exPath) {
        this.dbDir = dbDir;
        this.exDbPath = exPath;
    }

    private static SQLiteDatabase openDatabase(String file) {
        return SQLiteDatabase.openDatabase(file, null,
                SQLiteDatabase.NO_LOCALIZED_COLLATORS | SQLiteDatabase.OPEN_READONLY);
    }

    public static boolean checkDataBase(File file) {
        if (!file.exists()) {
            return false;
        }
        Cursor reader = null;
        SQLiteDatabase db = null;
        boolean rs = false;
        try {
            db = openDatabase(file.getPath());
            reader = db.rawQuery("select datas.id, ot, alias, setcode, type, level, race, attribute, atk, def,category,name,\"desc\" from datas,texts  where datas.id = texts.id limit 1;", null);
            rs = reader != null;
        } catch (Throwable e) {
            //ignore
        } finally {
            IOUtils.close(reader);
        }
        if (!rs) {
            try {
                reader = db.rawQuery("select datas._id, ot, alias, setcode, type, level, race, attribute, atk, def,category,name,\"desc\" from datas,texts where datas._id = texts._id  limit 1;", null);
                rs = reader != null;
            } catch (Throwable e) {
                //ignore
            } finally {
                IOUtils.close(reader);
            }
        }
        IOUtils.close(db);
        return rs;
    }

    /**
     * 把 zip/ypk 卡包里的 *.cdb 解到临时文件供 SQLite 读取。
     * 调用方负责在读取完成后删除返回的临时文件（见 {@link #deleteTempFiles(List)}）。
     * 使用 {@link File#createTempFile} 避免多线程/多次加载重名，档案与条目流均在 finally/try-with-resources 关闭。
     */
    public static List<File> readZipCdb(String zipPath) throws IOException {
        File saveDir = App.get().getExternalCacheDir();
        if (saveDir == null) {
            saveDir = App.get().getCacheDir();
        }
        if (saveDir != null && !saveDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            saveDir.mkdirs();
        }
        List<File> fileList = new ArrayList<>();
        ZipFile zf = null;
        boolean success = false;
        try {
            zf = new ZipFile(zipPath, "GBK");
            Enumeration<ZipEntry> entries = zf.getEntries();
            while (entries.hasMoreElements()) {
                ZipEntry ze = entries.nextElement();
                if (ze.isDirectory() || !ze.getName().endsWith(".cdb")) {
                    continue;
                }
                File file = saveDir != null
                        ? File.createTempFile("cards_", ".cdb", saveDir)
                        : File.createTempFile("cards_", ".cdb");
                boolean copied = false;
                try {
                    try (InputStream inputStream = zf.getInputStream(ze);
                         OutputStream os = new FileOutputStream(file)) {
                        byte[] buffer = new byte[8192];
                        int bytesRead;
                        while ((bytesRead = inputStream.read(buffer, 0, buffer.length)) != -1) {
                            os.write(buffer, 0, bytesRead);
                        }
                    }
                    copied = true;
                    fileList.add(file);
                } finally {
                    if (!copied && file.exists() && !file.delete()) {
                        Log.w(TAG, "delete incomplete tmp cdb failed: " + file);
                    }
                }
            }
            success = true;
            return fileList;
        } finally {
            IOUtils.closeZip(zf);
            if (!success) {
                deleteTempFiles(fileList);
            }
        }
    }

    /** 删除 readZipCdb 产生的临时 cdb，失败时记录日志 */
    public static void deleteTempFiles(List<File> files) {
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file != null && file.exists() && !file.delete()) {
                Log.w(TAG, "delete tmp cdb failed: " + file);
            }
        }
    }

    public synchronized Card getCard(int code) {
        Card card = cardDataHashMap.get(code);
        if (card == null) {
            // 未知卡缓存空壳（修复旧实现 new 两次导致返回对象与缓存对象不是同一个）；
            // 下次 loadCards 整表替换时空壳自然被弃，不会永久污染真实卡数据
            card = new Card(code);
            cardDataHashMap.put(code, card);
            return card;
        }
        return card;
    }

    public int getCount() {
        return cardDataHashMap.size();
    }

    public SparseArray<Card> getAllCards() {
        return cardDataHashMap;
    }

    /**
     * 清空cardDataHashMap，之后从cdb文件读取卡牌，到cardDataHashMap
     * 如果开启了先行卡，
     *
     * <p>主库优先级（低→高，后读取覆盖同名卡）与 {@link cn.garymb.ygomobile.AppsSettings#makeCdbList}
     * 对齐：默认从 APK assets 直读当前资料语言的 cards.cdb（临时物化到 cacheDir，读完即删），
     * 仅当高级用户在 {@code files/ygocore/cards.cdb} 手动放置了本地主库时才作为覆盖项先读；
     * 然后读卡包 zip/ypk（文件名升序，靠后名包覆盖靠前），最后 expansions 散 cdb（最高）。
     * 卡包物化目录 {@code expansions/cdb/} 已废除：包内 cdb 现由两套 C++ 直接从档案里读，
     * 再读一份落地副本只会让旧副本盖住新包内容。
     */
    @WorkerThread
    public void loadCards() {
        //先在全新表上完整构建，最后一次性发布：消除外部线程读到空表/半表的窗口
        SparseArray<Card> map = new SparseArray<>();
        // 默认从 APK assets 直读主 cards.cdb（与 native gframe / ygo_engine 同口径）
        int count = readCardsFromAssets(map);
        Log.i(TAG, "load asset cdb:" + count);
        // 高级用户本地覆盖：仅当 files/ygocore/cards.cdb 存在时才作为二次主库，
        // 后读会覆盖 asset 主库同名卡（与“本地 ＞ asset”旧行为一致）
        File localMain = AppsSettings.get().getDatabaseFile();
        if (localMain.isFile()) {
            int local = readAllCards(localMain, map);
            if (local > 0) {
                Log.i(TAG, "load local override cdb:" + local);
                count = local;
            }
        }
        if (!TextUtils.isEmpty(exDbPath)) {
            if (AppsSettings.get().isReadExpansions()) {
                File dir = new File(exDbPath);
                if (dir.exists()) {
                    File[] files = dir.listFiles(new FilenameFilter() {
                        @Override
                        public boolean accept(File dir, String name) {
                            File file = new File(dir, name);
                            return file.isFile() && ((name.endsWith(".cdb") || (name.endsWith(".zip") || name.endsWith(Constants.YPK_FILE_EX))));
                        }
                    });
                    if (files != null) {
                        //按文件名升序，与 getExpansionFiles/makeCdbList 同一基准
                        try {
                            Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                        } catch (Exception e) {
                            //
                        }
                        //1.先读卡包压缩包（升序=靠后名包后读覆盖靠前名包）
                        for (File file : files) {
                            if (file.getName().endsWith(".zip") || file.getName().endsWith(Constants.YPK_FILE_EX)) {
                                Log.e("CardManager", "读取压缩包");
                                try {
                                    for (File file1 : readZipCdb(file.getAbsolutePath())) {
                                        count = readAllCards(file1, map);
                                    }
                                } catch (IOException e) {
                                    Log.e("CardManager", "读取压缩包错误" + e);
                                }
                            }
                            Log.i(TAG, "load " + count + " cdb:" + file);
                        }
                        //2.最后读 expansions 散 cdb（最高优先级，覆盖全部同名卡）
                        for (File file : files) {
                            if (file.getName().endsWith(".cdb")) {
                                count = readAllCards(file, map);
                                Log.i(TAG, "load " + count + " cdb:" + file);
                            }
                        }
                    }
                }
            }
        }
        // 用户规格：初始化时一次性把 6 种语言 cdb 的卡名/描述缓存到每张主表卡上（多语言
        // 卡详切语言与关键词多语言命中都直接取卡上槽位，不再按需扫描多语言全表）
        attachMultiLangCardTexts(map);
        synchronized (this) {
            cardDataHashMap = map;   // volatile 整表发布（与 getCard 同一把锁，发布后别名计算期间无并发写）
            buildAliasCards();
        }
    }

    /**
     * 把其余 5 种语言 assets cards.cdb 的卡名/描述回填到主表每张卡的
     * {@link Card#LangNames}/{@link Card#LangDescs} 槽位（主语言槽位填卡自身 Name/Desc）：
     * 5 个语言并行读取缩短初始化耗时；全部 join 后才发布主表，读取端无竞态。
     */
    @WorkerThread
    private void attachMultiLangCardTexts(SparseArray<Card> map) {
        int mainLang = MultiLangData.resolveMainLangIndex();
        App app = App.get();
        int count = map.size();
        for (int i = 0; i < count; i++) {
            Card card = map.valueAt(i);
            if (card == null) continue;
            card.LangNames = new String[MultiLangData.LANG_COUNT];
            card.LangDescs = new String[MultiLangData.LANG_COUNT];
            card.LangNames[mainLang] = card.Name;
            card.LangDescs[mainLang] = card.Desc;
        }
        if (app != null && count > 0) {
            List<Thread> workers = new ArrayList<>();
            for (int lang = 0; lang < MultiLangData.LANG_COUNT; lang++) {
                if (lang == mainLang) continue;
                final int attachLang = lang;
                Thread worker = new Thread(() -> {
                    long begin = android.os.SystemClock.uptimeMillis();
                    try {
                        int filled = MultiLangData.attachLanguageTexts(app, attachLang, map);
                        Log.i(TAG, "attach lang=" + attachLang + " cards=" + filled
                                + " cost=" + (android.os.SystemClock.uptimeMillis() - begin) + "ms");
                    } catch (Throwable e) {
                        // 单语言失败不拖垮主表：该语言槽位保持 null，读取回退主语言
                        Log.e(TAG, "attach lang=" + attachLang + " failed", e);
                    }
                }, "AttachLang-" + lang);
                workers.add(worker);
                worker.start();
            }
            for (Thread worker : workers) {
                try {
                    worker.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        // 主表即将重建：多语言关键词命中缓存基于旧卡对象，清空
        MultiLangData.clearKeywordHitCache();
    }

    /**
     * 从 assets 读取当前资料语言的 cards.cdb（用户规格：新游戏UI 的卡库直接可读 assets）：
     * asset 内 SQLite 为压缩存储无法直接打开，先临时物化到 cache 再整表读取，读完立即删临时文件。
     */
    @WorkerThread
    private int readCardsFromAssets(SparseArray<Card> map) {
        App app = App.get();
        if (app == null) {
            return 0;
        }
        String assetPath = MultiLangData.assetPrefixForMain()
                + Constants.ASSETS_PATH + Constants.DATABASE_NAME;
        File tmp = null;
        try {
            tmp = File.createTempFile("cards_main_", ".cdb", app.getCacheDir());
            MultiLangData.copyAssetToFile(app, assetPath, tmp);
            return readAllCards(tmp, map);
        } catch (Throwable e) {
            Log.e(TAG, "read asset cdb failed:" + assetPath, e);
            return 0;
        } finally {
            if (tmp != null && tmp.exists() && !tmp.delete()) {
                Log.w(TAG, "delete tmp asset cdb failed:" + tmp);
            }
        }
    }

    private void buildAliasCards() {
        int N = getCount();
        for (int i = 0; i < N; i++) {
            Card c = cardDataHashMap.valueAt(i);
            if (c.Alias == 0) {
                continue;
            }
            //规则同名，或者多图同名
            Card alias = getCard(c.Alias);
            if (alias != null) {
                if (c.isSame(alias)) {
                    //多图同名，它们属性必定是一致
                    c.setRealCode(alias.Code);
                } else if (Math.abs(c.Alias - c.Code) <= 17) {
                    Log.w(TAG, c.Name + ":" + c.Code + " is same card " + c.Alias);
                }
            }
        }
    }

    @WorkerThread
    protected int readAllCards(File file, SparseArray<Card> cardMap) {
        if (!file.exists()) {
            return 0;
        }
        int i = 0;
        Cursor reader = null;
        SQLiteDatabase db = null;
        boolean hasStrs = false;
        try {
            db = openDatabase(file.getPath());
            try {
                reader = db.rawQuery("select datas.id, ot, alias, setcode, type, level, race, attribute, atk, def,category,name,\"desc\"" + STR_COLUMNS + " from datas,texts where datas.id = texts.id;", null);
                hasStrs = true;
            } catch (Throwable e) {
                try {
                    reader = db.rawQuery("select datas._id, ot, alias, setcode, type, level, race, attribute, atk, def,category,name,\"desc\"" + STR_COLUMNS + " from datas,texts where datas._id = texts._id;", null);
                    hasStrs = true;
                } catch (Throwable e2) {
                    //ignore
                    // 旧版无 str1~str16 的 cdb：退化为原查询，不缓存脚本提示文字
                    try {
                        reader = db.rawQuery("select datas.id, ot, alias, setcode, type, level, race, attribute, atk, def,category,name,\"desc\" from datas,texts where datas.id = texts.id;", null);
                    } catch (Throwable e3) {
                        reader = db.rawQuery("select datas._id, ot, alias, setcode, type, level, race, attribute, atk, def,category,name,\"desc\" from datas,texts where datas._id = texts._id;", null);
                    }
                }
            }
            if (reader != null && reader.moveToFirst()) {
                do {
                    Card cardData = new Card();
                    cardData.Code = reader.getInt(0);
                    cardData.Ot = reader.getInt(1);
                    cardData.Alias = reader.getInt(2);
                    cardData.SetCode = reader.getLong(3);
                    cardData.Type = reader.getLong(4);
                    int levelInfo = reader.getInt(5);
                    cardData.Level = levelInfo & 0xff;
                    cardData.LeftScale = (levelInfo >> 24) & 0xff;
                    cardData.RightScale = (levelInfo >> 16) & 0xff;
                    cardData.Race = reader.getLong(6);
                    cardData.Attribute = reader.getInt(7);
                    cardData.Attack = reader.getInt(8);
                    cardData.Defense = reader.getInt(9);
                    cardData.Category = reader.getLong(10);
                    cardData.Name = reader.getString(11);
                    cardData.Desc = reader.getString(12);
                    if (hasStrs) {
                        String[] strs = new String[16];
                        boolean any = false;
                        for (int s = 0; s < 16; s++) {
                            String str = reader.getString(13 + s);
                            strs[s] = str;
                            if (!TextUtils.isEmpty(str)) {
                                any = true;
                            }
                        }
                        // 仅在存在非空脚本提示文字时缓存，避免全空卡占用空数组内存
                        cardData.Strs = any ? strs : null;
                    }
                    //put
                    i++;
                    cardMap.put(cardData.Code, cardData);
                } while (reader.moveToNext());
            }
        } catch (Throwable e) {
            e.printStackTrace();
            Log.e(TAG, "read cards " + file, e);
        } finally {
            IOUtils.close(reader);
            IOUtils.close(db);
        }
        return i;
    }
}
