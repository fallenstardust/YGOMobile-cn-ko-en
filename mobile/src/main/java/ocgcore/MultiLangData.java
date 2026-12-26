package ocgcore;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.utils.IOUtils;
import ocgcore.data.Card;

/**
 * === 卡详多语言数据仓库（用户新规格：卡详效果详情下方 6 语言 tab 切换显示）===
 * 负责两件事：
 * <ul>
 * <li>strings.conf：启动时子线程从 assets 解析 6 种语言（中/韩/英/西/日/葡，下标对齐
 *     {@link AppsSettings#languageEnum} 的 code）的系统串（属性/种族/类型码文本）与 !setname
 *     字段名，存进每个语言独立的 {@link StringManager}；</li>
 * <li>cards.cdb 卡名/描述：用户规格（初始化时一次性缓存 6 种语言 cdb 全部数据在每个 Card 里）——
 *     不在本类另存一份卡表，而是由 {@link CardManager#loadCards()} 调
 *     {@link #attachLanguageTexts} 把其余语言的 name/desc 一次性填入主表每张卡的
 *     {@link Card#LangNames}/{@link Card#LangDescs} 槽位（主语言槽位填自身 Name/Desc）；
 *     卡详切语言与关键词多语言命中均 O(1) 取卡上缓存，不再按需扫多语言全表。</li>
 * </ul>
 * 所有就绪状态用原子容器发布，子线程建好后一次性可见，主线程读取不需要加锁。
 */
public class MultiLangData {

    public static final int LANG_COUNT = 6;

    /** 卡详语言 tab 的显示顺序（位置→语言下标，用户规格：中文、日语、韩语、英文、西班牙语、葡萄牙语） */
    public static final int[] TAB_ORDER = {0, 4, 1, 2, 3, 5};

    /**
     * asset 语言前缀，下标对齐 {@link AppsSettings#languageEnum} 的 code：
     * 0 中文（资源根）/ 1 韩 / 2 英 / 3 西 / 4 日 / 5 葡。
     * 实际 asset 路径为 前缀 + "data/cards.cdb" 与 前缀 + "data/conf/strings.conf"。
     */
    private static final String[] ASSET_PREFIX = {
            "", Constants.ASSETS_KOR, Constants.ASSETS_EN, Constants.ASSETS_ES,
            Constants.ASSETS_JP, Constants.ASSETS_PT};

    private static final String TAG = "MultiLangData";
    private static volatile MultiLangData sInstance;
    /** initAsync 幂等闸门：App 主进程只起一次载入线程 */
    private static final AtomicBoolean sInitStarted = new AtomicBoolean();

    /** 语言数据就绪回调（主线程）：卡详据此刻刷新语言 tab 的可用态 */
    public interface Listener {
        void onLangDataReady(int lang);
    }

    public static MultiLangData get() {
        if (sInstance == null) {
            synchronized (MultiLangData.class) {
                if (sInstance == null) {
                    sInstance = new MultiLangData();
                }
            }
        }
        return sInstance;
    }

    /** App 启动（主进程）调用：子线程载入所有非主语言的数据；重复调用幂等 */
    public static void initAsync(Context context) {
        if (context == null || !sInitStarted.compareAndSet(false, true)) {
            return;
        }
        final Context app = context.getApplicationContext();
        Thread thread = new Thread(() -> get().loadAll(app), "MultiLangData");
        thread.start();
    }

    /** 当前资料语言对应的 assets 目录前缀（如 "en/"；中文为空串）：供其它 assets 直读数据源拼路径 */
    public static String assetPrefixForMain() {
        return ASSET_PREFIX[resolveMainLangIndex()];
    }

    /**
     * 当前资料语言主库的 native asset 路径（带 asset: 前缀，与 pics.zip/scripts.zip 同约定），
     * gframe 侧拼接到 mDbList 里传下去，native 剥前缀后交给 IrrFileSystem / AAssetManager
     */
    public static String assetMainDbNativePath() {
        return Constants.ASSET_ARCHIVE_PREFIX + assetPrefixForMain()
                + Constants.ASSETS_PATH + Constants.DATABASE_NAME;
    }

    /** 当前资料语言 strings.conf 的 native asset 路径（带 asset: 前缀） */
    public static String assetStringsConfNativePath() {
        return Constants.ASSET_ARCHIVE_PREFIX + assetPrefixForMain()
                + Constants.ASSETS_PATH + "conf/" + Constants.CORE_STRING_PATH;
    }

    /** 当前资料语言 bot.conf 的 native asset 路径（带 asset: 前缀） */
    public static String assetBotConfNativePath() {
        return Constants.ASSET_ARCHIVE_PREFIX + assetPrefixForMain()
                + Constants.ASSETS_PATH + "conf/" + Constants.CORE_BOT_CONF_PATH;
    }

    /**
     * 内置禁限卡表在 assets 内的路径（不带前缀，供 AssetManager 直读）：禁限表不分资料
     * 语言（只有中资源根的 data/conf/lflist.conf），用户导入/下载的更新表落 expansions/，不走本路径
     */
    public static String assetLflistConfPath() {
        return Constants.ASSETS_PATH + "conf/" + Constants.CORE_LIMIT_PATH;
    }

    /** 内置禁限卡表的 native asset 路径（带 asset: 前缀，gframe 侧剥前缀后走 IFileSystem 直读） */
    public static String assetLflistConfNativePath() {
        return Constants.ASSET_ARCHIVE_PREFIX + assetLflistConfPath();
    }

    /**
     * 当前资料语言残局目录在 assets 内的前缀（不带 asset: 前缀，供 Java UI / native scriptReader）：
     * <ul>
     *   <li>中文 (index 0) → {@code data/single}（即 asset/data/single）</li>
     *   <li>其他语言 → {@code en/data/single}（用户确认：残局只区分中英文两份，
     *       kor/es/jp/pt 均退回 en 目录）</li>
     * </ul>
     */
    public static String assetSinglePrefix() {
        return resolveMainLangIndex() == 0
                ? Constants.ASSETS_PATH + Constants.CORE_SINGLE_PATH
                : Constants.ASSETS_EN + Constants.ASSETS_PATH + Constants.CORE_SINGLE_PATH;
    }

    /** 当前资料语言残局目录的 native asset 路径（带 asset: 前缀，与 cdb/strings/bot 同一约定） */
    public static String assetSingleNativePrefix() {
        return Constants.ASSET_ARCHIVE_PREFIX + assetSinglePrefix();
    }

    /**
     * 当前主数据语言下标（0..5）。设置里尚未选定（-1，首次启动资源检查前）时按系统
     * 语言推断，与资源检查的默认分支同口径（系统日文 locale 是 "ja"，不是 "jp"）。
     */
    public static int resolveMainLangIndex() {
        int lang = AppsSettings.get().getDataLanguage();
        if (lang >= 0 && lang < LANG_COUNT) {
            return lang;
        }
        String locale = Locale.getDefault().getLanguage();
        if ("zh".equals(locale)) return 0;
        if ("ko".equals(locale)) return 1;
        if ("es".equals(locale)) return 3;
        if ("ja".equals(locale)) return 4;
        if ("pt".equals(locale)) return 5;
        return 2;
    }

    private final AtomicReferenceArray<StringManager> mStringManagers = new AtomicReferenceArray<>(LANG_COUNT);
    private final AtomicIntegerArray mReady = new AtomicIntegerArray(LANG_COUNT);
    private final CopyOnWriteArrayList<Listener> mListeners = new CopyOnWriteArrayList<>();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    /** 关键词多语言命中的缓存（keyword 已小写 → 命中的卡码集合）：各搜索器共用 O(1) 判定 */
    private final ConcurrentHashMap<String, Set<Integer>> mKeywordHitCache = new ConcurrentHashMap<>();

    private MultiLangData() {
    }

    /** 该语言 strings.conf 是否已可用：以解析完成标记为准（六种语言均独立加载） */
    public boolean isReady(int lang) {
        if (lang < 0 || lang >= LANG_COUNT) return false;
        return mReady.get(lang) == 1;
    }

    /** 该语言 strings.conf 的解析结果（属性/种族/类型/字段名），未就绪时 null */
    public StringManager getStringManager(int lang) {
        if (lang < 0 || lang >= LANG_COUNT) return null;
        return mStringManagers.get(lang);
    }

    /**
     * 在非主语言的卡名/描述中按关键词（需已转小写）检索命中的卡码集合（结果带缓存）：
     * 用户规格——搜索卡片（卡查/卡组管理/卡组编辑）与高亮词可查询判定支持用其他语言关键词
     * 命中包含该文本的卡片。直接遍历主表每张卡上的 6 语言缓存槽（{@link Card#LangNames}/
     * {@link Card#LangDescs}，初始化时一次性填充），大小写不敏感比较不分配小写副本。
     */
    public Set<Integer> findOtherLangCodesByKeyword(String keywordLower) {
        if (keywordLower == null || keywordLower.isEmpty()) return Collections.emptySet();
        Set<Integer> cached = mKeywordHitCache.get(keywordLower);
        if (cached != null) return cached;
        Set<Integer> hits = new HashSet<>();
        SparseArray<Card> allCards = DataManager.get().getCardManager().getAllCards();
        int main = resolveMainLangIndex();
        if (allCards != null) {
            for (int i = 0; i < allCards.size(); i++) {
                Card card = allCards.valueAt(i);
                if (card == null || card.LangNames == null || card.LangDescs == null) continue;
                for (int lang = 0; lang < LANG_COUNT; lang++) {
                    if (lang == main) continue;
                    if (containsIgnoreCase(card.LangNames[lang], keywordLower)
                            || containsIgnoreCase(card.LangDescs[lang], keywordLower)) {
                        hits.add(card.Code);
                        break;
                    }
                }
            }
        }
        // 主表未加载（空表）时不写缓存，避免空结果被钉子；卡表重载后由 clearKeywordHitCache 清
        if (allCards != null && allCards.size() > 0) {
            if (mKeywordHitCache.size() >= 128) {
                mKeywordHitCache.clear();
            }
            mKeywordHitCache.put(keywordLower, hits);
        }
        return hits;
    }

    /** 卡表重载后清空关键词多语言命中缓存（旧卡上的语言槽可能已变） */
    public static void clearKeywordHitCache() {
        MultiLangData instance = sInstance;
        if (instance != null) {
            instance.mKeywordHitCache.clear();
        }
    }

    /** 大小写不敏感包含匹配（不分配小写副本，供多语言关键词全表匹配使用） */
    private static boolean containsIgnoreCase(String text, String needle) {
        if (text == null || needle == null) return false;
        final int len = needle.length();
        if (len == 0) return true;
        if (text.length() < len) return false;
        final char firstLo = Character.toLowerCase(needle.charAt(0));
        final char firstUp = Character.toUpperCase(needle.charAt(0));
        for (int i = text.length() - len; i >= 0; i--) {
            final char ch = text.charAt(i);
            if (ch != firstLo && ch != firstUp) continue;
            if (text.regionMatches(true, i, needle, 0, len)) return true;
        }
        return false;
    }

    /**
     * 读取指定语言的 assets cards.cdb，把该语言的卡名/描述一次性回填到主表卡的多语言槽位
     * （用户规格：卡库初始化时缓存 6 语言 cdb 到每个 Card；由 CardManager.loadCards() 调用）。
     * asset 内 SQLite 为压缩存储，先临时物化到 cache 目录再整表读取，读完立即删临时文件。
     *
     * @return 回填命中的主表卡数
     */
    /** 仅中文发行：某语言的 strings.conf 不存在时跳过该语言加载，避免刷 FileNotFoundException */
    private static boolean hasLangAssets(Context context, int lang) {
        return IOUtils.hasAssets(context,
                ASSET_PREFIX[lang] + Constants.ASSETS_PATH + "conf/" + Constants.CORE_STRING_PATH);
    }

    public static int attachLanguageTexts(Context context, int lang, SparseArray<Card> mainCards) {
        if (context == null || mainCards == null || lang < 0 || lang >= LANG_COUNT) return 0;
        if (!hasLangAssets(context, lang)) return 0;
        File tmpCdb = null;
        int filled = 0;
        SQLiteDatabase db = null;
        Cursor cursor = null;
        try {
            tmpCdb = File.createTempFile("cards_lang_" + lang + "_", ".cdb", context.getCacheDir());
            copyAssetToFile(context, ASSET_PREFIX[lang] + Constants.ASSETS_PATH + Constants.DATABASE_NAME, tmpCdb);
            db = SQLiteDatabase.openDatabase(tmpCdb.getPath(), null,
                    SQLiteDatabase.NO_LOCALIZED_COLLATORS | SQLiteDatabase.OPEN_READONLY);
            try {
                cursor = db.rawQuery("select datas.id, name, \"desc\""
                        + " from datas, texts where datas.id = texts.id", null);
            } catch (Throwable legacy) {
                cursor = db.rawQuery("select datas._id, name, \"desc\""
                        + " from datas, texts where datas._id = texts._id", null);
            }
            if (cursor != null && cursor.moveToFirst()) {
                do {
                    int code = cursor.getInt(0);
                    Card mainCard = mainCards.get(code);
                    if (mainCard == null || mainCard.LangNames == null || mainCard.LangDescs == null) {
                        continue;
                    }
                    mainCard.LangNames[lang] = cursor.getString(1);
                    mainCard.LangDescs[lang] = cursor.getString(2);
                    filled++;
                } while (cursor.moveToNext());
            }
        } catch (Throwable e) {
            Log.e(TAG, "attach lang=" + lang + " failed", e);
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignore) {
                }
            }
            if (db != null) {
                try {
                    db.close();
                } catch (Throwable ignore) {
                }
            }
            if (tmpCdb != null && tmpCdb.exists() && !tmpCdb.delete()) {
                Log.w(TAG, "delete tmp cdb failed: " + tmpCdb);
            }
        }
        return filled;
    }

    public void addListener(Listener listener) {
        if (listener != null && !mListeners.contains(listener)) {
            mListeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        if (listener != null) {
            mListeners.remove(listener);
        }
    }

    /**
     * 后台线程：六种语言的 strings.conf 全部独立解析并建立 StringManager（卡文本已随
     * CardManager 缓存）。主语言也需加载：切换资料语言后原主语言会作为卡详 tab 使用，
     * 否则该语言属性/种族/类型/字段名缺失只能回退当前主语言造成中英混用。
     */
    private void loadAll(Context context) {
        for (int lang = 0; lang < LANG_COUNT; lang++) {
            if (!hasLangAssets(context, lang)) {
                // 当前发行未打包该语言资源（仅中文），直接跳过
                continue;
            }
            long begin = SystemClock.uptimeMillis();
            try {
                loadLanguageStrings(context, lang);
                Log.i(TAG, "lang=" + lang + " strings ready cost="
                        + (SystemClock.uptimeMillis() - begin) + "ms");
                publish(lang);
            } catch (Throwable e) {
                // 单语言失败不拖垮其余语言：该 tab 保持半透明不可点，卡详回退主表
                Log.e(TAG, "load lang=" + lang + " failed", e);
            }
        }
    }

    /** 发布单语言就绪并主线程通知（listener 只碰视图，不能在后台上调） */
    private void publish(int lang) {
        mReady.set(lang, 1);
        mMainHandler.post(() -> {
            for (Listener listener : mListeners) {
                listener.onLangDataReady(lang);
            }
        });
    }

    /** 载入单个语言的 strings.conf（卡名/描述已由 CardManager.loadCards 缓存到每张 Card 的 6 语言槽位） */
    private void loadLanguageStrings(Context context, int lang) throws Exception {
        String prefix = ASSET_PREFIX[lang];
        // strings.conf：!system（属性/种族/类型码文本）与 !setname（字段名）都在这
        StringManager stringManager = new StringManager();
        try (InputStream in = context.getAssets().open(
                prefix + Constants.ASSETS_PATH + "conf/" + Constants.CORE_STRING_PATH)) {
            stringManager.loadFile(in);
        }
        mStringManagers.set(lang, stringManager);
    }

    /** asset → 本地临时文件（流式拷贝，64KB 缓冲；目标不存在或被覆盖）：
     *  物化 SQLite cdb 及需要真实路径的配置读取共用（用户规格：新游戏UI 的内置数据直读 assets） */
    public static void copyAssetToFile(Context context, String assetPath, File out) throws Exception {
        try (InputStream in = context.getAssets().open(assetPath);
             OutputStream os = new FileOutputStream(out)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                os.write(buffer, 0, read);
            }
        }
    }
}
