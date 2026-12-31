package cn.garymb.ygomobile;

import static cn.garymb.ygomobile.Constants.ASSETS_EN;
import static cn.garymb.ygomobile.Constants.ASSETS_ES;
import static cn.garymb.ygomobile.Constants.ASSETS_JP;
import static cn.garymb.ygomobile.Constants.ASSETS_KOR;
import static cn.garymb.ygomobile.Constants.ASSETS_PT;
import static cn.garymb.ygomobile.Constants.BOT_CONF;
import static cn.garymb.ygomobile.Constants.CORE_BOT_CONF_PATH;
import static cn.garymb.ygomobile.Constants.CORE_DECK_PATH;
import static cn.garymb.ygomobile.Constants.CORE_EXPANSIONS;
import static cn.garymb.ygomobile.Constants.CORE_PACK_PATH;
import static cn.garymb.ygomobile.Constants.CORE_REPLAY_PATH;
import static cn.garymb.ygomobile.Constants.CORE_STRING_PATH;
import static cn.garymb.ygomobile.Constants.CORE_SYSTEM_PATH;
import static cn.garymb.ygomobile.Constants.DATABASE_NAME;
import static cn.garymb.ygomobile.Constants.DEF_PREF_FONT_SIZE;
import static cn.garymb.ygomobile.Constants.DEF_PREF_KEEP_SCALE;
import static cn.garymb.ygomobile.Constants.DEF_PREF_NOTCH_HEIGHT;
import static cn.garymb.ygomobile.Constants.DEF_PREF_ONLY_GAME;
import static cn.garymb.ygomobile.Constants.DEF_PREF_READ_EX;
import static cn.garymb.ygomobile.Constants.PREF_DEF_DATA_LANGUAGE;
import static cn.garymb.ygomobile.Constants.PREF_DEF_IMMERSIVE_MODE;
import static cn.garymb.ygomobile.Constants.PREF_DEF_KEY_WORDS_SPLIT;
import static cn.garymb.ygomobile.Constants.PREF_DEF_SENSOR_REFRESH;
import static cn.garymb.ygomobile.Constants.PREF_FONT_SIZE;
import static cn.garymb.ygomobile.Constants.PREF_IMMERSIVE_MODE;
import static cn.garymb.ygomobile.Constants.PREF_KEEP_SCALE;
import static cn.garymb.ygomobile.Constants.PREF_LOCK_PORTRAIT;
import static cn.garymb.ygomobile.Constants.PREF_LOCK_SCREEN;
import static cn.garymb.ygomobile.Constants.PREF_NOTCH_HEIGHT;
import static cn.garymb.ygomobile.Constants.PREF_ONLY_GAME;
import static cn.garymb.ygomobile.Constants.PREF_READ_EX;
import static cn.garymb.ygomobile.Constants.PREF_SENSOR_REFRESH;
import static cn.garymb.ygomobile.Constants.PREF_WINDOW_TOP_BOTTOM;
import static cn.garymb.ygomobile.Constants.YDK_FILE_EX;
import static cn.garymb.ygomobile.ui.home.ResCheckTask.getDatapath;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Point;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;
import android.view.WindowManager;
import android.widget.ImageView;

import androidx.annotation.Nullable;

import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.signature.MediaStoreSignature;

import org.json.JSONArray;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import cn.garymb.ygomobile.core.IrrlichtBridge;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.settings.SharedPreferencesPlus;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.FileUtils;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.utils.SharedStoragePaths;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.utils.glide.GlideCompat;
import ocgcore.DataManager;
import ocgcore.LimitManager;
import ocgcore.MultiLangData;
import ocgcore.data.LimitList;

/**
 * Application settings singleton, base layer of the split inheritance
 * chain (AppsSettingsBase <- AppsSettings). Owns every state field,
 * the singleton holder, the display metrics pipeline, the native
 * init options builders and the whole path / preference accessor
 * surface up to the genesys helpers. The original private constructor
 * body lives here under the base name so the final context and
 * SharedPreferencesPlus fields keep their finality.
 */
abstract class AppsSettingsBase {

    protected static final String TAG = "AppsSettings";
    protected static final String PREF_VERSION = "app_version";
    /** {@link Constants.PREF_BANLIST_NA_CHOICE} 的取值：常规模式 / GeneSys 模式选了 N/A（0 = 没选过或选了真实表） */
    private static final int BANLIST_NA_NORMAL = 1;
    private static final int BANLIST_NA_GENESYS = 2;
    protected static AppsSettings sAppsSettings;
    protected final Point mScreenSize = new Point();
    protected final Point mRealScreenSize = new Point();
    protected final Context context;
    protected final SharedPreferencesPlus mSharedPreferences;
    protected float mDensity;


    protected AppsSettingsBase(Context context) {
        this.context = context;
        mSharedPreferences = SharedPreferencesPlus.create(context, context.getPackageName() + ".settings");
        mSharedPreferences.setAutoSave(true);
        Log.e("YGOMobileLog", "初始化类地址:  " + System.identityHashCode(this));
        update(context);
    }

    public File getSystemConfig() {
        return new File(getResourcePath(), CORE_SYSTEM_PATH);
    }

    public void update(Context context) {
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        //应用尺寸
        wm.getDefaultDisplay().getSize(mScreenSize);
        //屏幕尺寸
        wm.getDefaultDisplay().getRealSize(mRealScreenSize);
        mDensity = context.getResources().getDisplayMetrics().density;
    }

    public int getAppVersion() {
        return mSharedPreferences.getInt(PREF_VERSION, 0);
    }

    public void setAppVersion(int ver) {
        mSharedPreferences.putInt(PREF_VERSION, ver);
    }

    public SharedPreferencesPlus getSharedPreferences() {
        return mSharedPreferences;
    }

    public float getSmallerSize() {
        float w = getScreenWidth();
        float h = getScreenHeight();
        return h < w ? h : w;
    }

    public boolean isDialogDelete() {
        return false;// mSharedPreferences.getBoolean(PREF_DECK_DELETE_DILAOG, PREF_DEF_DECK_DELETE_DILAOG);
    }

    public int getNotchHeight() {
        return mSharedPreferences.getInt(PREF_NOTCH_HEIGHT, DEF_PREF_NOTCH_HEIGHT);
    }

    public void setNotchHeight(int height) {
        mSharedPreferences.putInt(PREF_NOTCH_HEIGHT, height);
    }

    public int getFontSize() {
        return mSharedPreferences.getInt(PREF_FONT_SIZE, DEF_PREF_FONT_SIZE);
    }

    public boolean isOnlyGame() {
        return mSharedPreferences.getBoolean(PREF_ONLY_GAME, DEF_PREF_ONLY_GAME);
    }

    /***
     * 是否使用额外卡库
     */
    public boolean isReadExpansions() {
        return mSharedPreferences.getBoolean(PREF_READ_EX, DEF_PREF_READ_EX);
    }

    public float getXScale(int w, int h) {
        //曲面屏
        if (isKeepScale()) {
            float sx = getScreenHeight() / w;
            float sy = getScreenWidth() / h;
            return Math.min(sx, sy);
        }
        return getScreenHeight() / w;
    }

    public float getYScale(int w, int h) {
        if (isKeepScale()) {
            //固定比例，取最小值
            float sx = getScreenHeight() / w;
            float sy = getScreenWidth() / h;
            return Math.min(sx, sy);
        }
        return getScreenWidth() / h;
    }

    public boolean isKeepScale() {
        return mSharedPreferences.getBoolean(PREF_KEEP_SCALE, DEF_PREF_KEEP_SCALE);
    }

    public void setKeepScale(boolean keepScale) {
        mSharedPreferences.putBoolean(PREF_KEEP_SCALE, keepScale);
    }

    public int getScreenPadding() {
        //ListPreference都是string
        String str = mSharedPreferences.getString(PREF_WINDOW_TOP_BOTTOM, null);
        if (!TextUtils.isEmpty(str) && TextUtils.isDigitsOnly(str)) {
            return Integer.parseInt(str);
        }
        return 0;
    }

    public float getScreenWidth() {
        int w, h;
        if (isImmerSiveMode()) {
            w = mRealScreenSize.x;
            h = mRealScreenSize.y;
        } else {
            w = mScreenSize.x;
            h = mScreenSize.y;
        }
        int ret = Math.min(w, h);
        //测试代码，曲面屏左右2变需要留空白，但是游戏画面比例不对，需要修改c那边代码
        int fix_h = YGOUtil.dp2px(getScreenPadding());
        Log.d(IrrlichtBridge.TAG, "screen padding=" + fix_h);
        return ret - fix_h * 2;
    }

    public float getScreenHeight() {
        int w, h;
        if (isImmerSiveMode()) {
            w = mRealScreenSize.x;
            h = mRealScreenSize.y;
        } else {
            w = mScreenSize.x;
            h = mScreenSize.y;
        }
        int ret = Math.max(w, h);
        if (isImmerSiveMode()) {
            //刘海高度
            ret -= getNotchHeight();
        }
        return ret;
    }

    /**
     * 游戏配置
     */
    public NativeInitOptions getNativeInitOptions() {
        NativeInitOptions options = new NativeInitOptions();
        options.mWorkPath = getResourcePath();
        makeCdbList(options.mDbList);
        makeZipList(options.mArchiveList);
        // 主资料文件改为按当前资料语言直读 APK assets（native 侧剥 asset: 前缀）：
        //   ygo.ttf → asset:data/fonts/ygo.ttf
        //   strings.conf / bot.conf → asset:<lang>/data/conf/...（<lang> 中文为空、其它为 en/ kor/ es/ jp/ pt/）
        //   lflist.conf → asset:data/conf/lflist.conf（禁限表不分语言）
        //   single → 中文 asset:data/single、其他语言 asset:en/data/single
        options.mFontPath = Constants.ASSET_FONT_PATH;
        options.mStringsConfPath = MultiLangData.assetStringsConfNativePath();
        options.mBotConfPath = MultiLangData.assetBotConfNativePath();
        options.mSingleAssetPrefix = MultiLangData.assetSingleNativePrefix();
        options.mLflistConfPath = MultiLangData.assetLflistConfNativePath();
        options.mCardQuality = getCardQuality();
        options.mIsFontAntiAliasEnabled = isFontAntiAlias();
        options.mIsPendulumScaleEnabled = isPendulumScale();
        options.mIsReadExpansionsEnabled = isReadExpansions();
        options.mOpenglVersion = getOpenglVersion();
        if (Constants.DEBUG) {
            Log.i("Irrlicht", "option=" + options);
        }
        return options;
    }

    public File getDatabaseFile() {
        return new File(getDataBasePath(), Constants.DATABASE_NAME);
    }


    /**
     * expansions/ 目录下的扩展卡包档案（zip/ypk），按文件名<b>升序</b>返回。
     * 需要“靠后名包优先”的调用方（{@link #makeZipList} 倒序挂载、ImageLoader
     * 倒序查包、CardManager 升序后读覆盖、native 侧扫档案时同样升序载 cdb/降序查脚本）
     * 统一以此为优先级基准。
     */
    public File[] getExpansionFiles() {
        File[] files = new File(getResourcePath(), Constants.CORE_EXPANSIONS)
                .listFiles((dir, name) -> {
                    File file = new File(dir, name);
                    if (!file.isFile()) {
                        return false;
                    }
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (lower.startsWith(".") || lower.equals(Constants.CORE_PICS_ZIP)
                            || lower.equals(Constants.CORE_SCRIPTS_ZIP)) {
                        return false;
                    }
                    return lower.endsWith(".zip") || lower.endsWith(Constants.YPK_FILE_EX);
                });
        if (files != null) {
            try {
                Arrays.sort(files, (a, b) -> a.getName().toLowerCase(Locale.ROOT)
                        .compareTo(b.getName().toLowerCase(Locale.ROOT)));
            } catch (Exception e) {
                //
            }
        }
        return files;
    }

    /**
     * 主资源档卡片数据库列表（低→高，后加载覆盖同名卡）：只列主 cards.cdb。
     * <p>本次改造后主库不再落地到 files/ygocore，而按当前资料语言直读 APK assets：
     * 本列表里传 "asset:<lang>/data/cards.cdb"，native 侧（game.cpp / ygo_engine_jni.cpp）
     * 统一剥 asset: 前缀后走 AAssetManager / irrlicht IFileSystem。扩展卡数据仍同旧
     * 行为就地读档案（卡包 zip/ypk 内 cdb 与 expansions 散 cdb）：libYGOMobile.so 由
     * {@code game.cpp::LoadExpansions} 扫目录与已挂 FileArchives；libygoengine.so 由
     * {@code ygo_engine_jni.cpp::loadExpansionCardData} 扫同一批档案。两者都在本列表之后
     * 装载，净效果对齐 C++“先 LoadDB(mDbList) 后 LoadExpansions()”：卡包/散 cdb 优先级恒高
     * 于 cards.cdb。
     */
    protected void makeCdbList(List<String> pathList) {
        // 优先级最低：主库最先加载，被后面的扩展覆盖
        pathList.add(MultiLangData.assetMainDbNativePath());
    }

    /**
     * 返回扩展卡路径，在app-specific external storage下
     *
     * @return 扩展卡路径
     */
    public File getExpansionsPath() {
        return new File(getResourcePath(), CORE_EXPANSIONS);
    }

    /**
     * native 档案挂载列表：C++ 侧 CFileSystem::createAndOpenFile 对 FileArchives
     * <b>正序遍历（最先挂载者优先）</b>，后接物理工作目录，故 extensions 卡包（仅
     * expansions/ 下 zip/ypk，根目录旧包不再识别；与 Java CardManager / libygoengine /
     * WindBot 统一）按文件名字典序<b>倒序</b>加入（靠后的包最先挂载=优先），最后加入
     * pics.zip、scripts.zip（主资源优先级最低）——与 cdb/script/pics 统一优先级
     * “expansions 散文件 ＞ 卡包 zip/ypk（后名优先）＞ 主资源 ＞ 主散目录”一致
     *（参考 game.cpp、data_manager.cpp、image_manager.cpp）。
     * 主资源 pics.zip / scripts.zip 的来源已改为 APK assets（data/pics.zip、data/scripts.zip）：
     * 这两条以 {@link Constants#ASSET_ARCHIVE_PREFIX} 标记传给 gframe，game.cpp 经 irrlicht 的
     * AndroidAssetFileArchive 打开 asset 后按 ZIP 挂载（AAsset 对未压缩资产支持随机读，
     * 扫描中央目录与读条目与本地 zip 一致），位置仍在卡包之后，优先级顺序不变。
     * 卡包档案同时带着包内 {@code *.cdb} 与 {@code script/*.lua} 进入 gframe：
     * {@code LoadExpansions} 对档案内 cdb 走 {@code LoadDB}（sqlite3_deserialize 只读内存库），
     * {@code ScriptReaderEx} 对 {@code script/cXXX.lua} 走 {@code ReadScriptFromIrrFS}，
     * 因此卡包不需要任何解压物化，且优先级高于 cards.cdb 与 scripts.zip。
     * libygoengine.so 不读本列表（它自己扫档案直读）；两张档案清单必须同时保留：
     * scripts.zip 不能从本列表拿掉，否则 gframe 取不到主脚本（见
     * {@link cn.garymb.ygomobile.engine.NativeScriptBootstrap}）。
     */
    protected void makeZipList(List<String> pathList) {
        if (isReadExpansions()) {
            File[] files = getExpansionFiles();
            if (files != null) {
                for (int i = files.length - 1; i >= 0; i--) {
                    pathList.add(files[i].getAbsolutePath());
                }
            }
        }
        // 主资源档案：直接读 APK assets（不再读/依赖 files/ygocore 下的本地副本）；
        // asset 标记由 gframe game.cpp 解析后以 asset 流按 ZIP 挂载，顺序仍在卡包之后
        pathList.add(Constants.ASSET_ARCHIVE_PREFIX + Constants.ASSETS_PATH + Constants.CORE_PICS_ZIP);
        pathList.add(Constants.ASSET_ARCHIVE_PREFIX + Constants.ASSETS_PATH + Constants.CORE_SCRIPTS_ZIP);
    }

    /***
     * 决斗助手
     */
    public boolean isServiceDuelAssistant() {
        return mSharedPreferences.getBoolean(Constants.PREF_START_SERVICEDUELASSISTANT, Constants.PREF_DEF_START_SERVICEDUELASSISTANT);
    }

    public void setServiceDuelAssistant(boolean serviceDuelAssiatant) {
        mSharedPreferences.putBoolean(Constants.PREF_START_SERVICEDUELASSISTANT, serviceDuelAssiatant);
    }

    /***
     * 摇摆数字
     */
    public boolean isPendulumScale() {
        return mSharedPreferences.getBoolean(Constants.PREF_PENDULUM_SCALE, Constants.PREF_DEF_PENDULUM_SCALE);
    }

    /***
     * 摇摆数字
     */
    public void setPendulumScale(boolean pendulumScale) {
        mSharedPreferences.putBoolean(Constants.PREF_PENDULUM_SCALE, pendulumScale);
    }

    /***
     * opengl版本
     */
    public int getOpenglVersion() {
        try {
            return Integer.valueOf(mSharedPreferences.getString(Constants.PREF_OPENGL_VERSION, "" + Constants.PREF_DEF_OPENGL_VERSION));
        } catch (Exception e) {
            return Constants.PREF_DEF_OPENGL_VERSION;
        }
    }

    /***
     * opengl版本
     */
    public void setOpenglVersion(int openglVersion) {
        mSharedPreferences.putString(Constants.PREF_OPENGL_VERSION, "" + openglVersion);
    }

    /***
     * 字体抗锯齿
     */
    public boolean isFontAntiAlias() {
        return mSharedPreferences.getBoolean(Constants.PREF_FONT_ANTIALIAS, Constants.PREF_DEF_FONT_ANTIALIAS);
    }

    /***
     * 字体抗锯齿
     */
    public void setFontAntiAlias(boolean fontAntiAlias) {
        mSharedPreferences.putBoolean(Constants.PREF_FONT_ANTIALIAS, fontAntiAlias);
    }

    /***
     * 图片质量
     */
    public int getCardQuality() {
        try {
            return Integer.valueOf(mSharedPreferences.getString(Constants.PREF_IMAGE_QUALITY, "" + Constants.PREF_DEF_IMAGE_QUALITY));
        } catch (Exception e) {
            return Constants.PREF_DEF_IMAGE_QUALITY;
        }
    }

    /***
     * 图片质量
     */
    public void setCardQuality(int quality) {
        mSharedPreferences.putString(Constants.PREF_IMAGE_QUALITY, "" + quality);
    }

    /***
     * 关键字分隔方法
     */
    public void setKeyWordsSplit(int split) {
        mSharedPreferences.putString(Constants.PREF_KEY_WORDS_SPLIT, "" + split);
    }

    /***
     * 关键字分隔方法
     */
    public int getKeyWordsSplit() {
        try {
            return Integer.valueOf(mSharedPreferences.getString(Constants.PREF_KEY_WORDS_SPLIT, "" + PREF_DEF_KEY_WORDS_SPLIT));
        } catch (Exception e) {
            return PREF_DEF_KEY_WORDS_SPLIT;
        }
    }

    /***
     * 资料语言
     */
    public void setDataLanguage(int language) {
        mSharedPreferences.putString(Constants.PREF_DATA_LANGUAGE, "" + language);
    }

    /***
     * 资料语言
     */
    public int getDataLanguage() {
        try {
            return Integer.valueOf(mSharedPreferences.getString(Constants.PREF_DATA_LANGUAGE, "" + PREF_DEF_DATA_LANGUAGE));
        } catch (Exception e) {
            return PREF_DEF_DATA_LANGUAGE;
        }
    }

    /**
     * 根据卡密获取卡图的路径
     *
     * @param code 卡密
     * @return
     */
    public String getCardImagePath(int code) {
        return new File(getCardImagePath(), code + ".jpg").getAbsolutePath();
    }

    /**
     * 根据卡密获取扩展卡卡图的路径
     *
     * @param code 卡密
     * @return
     */
    public String getCardExpansionsImagePath(int code) {
        return new File(getExpansionCardImagePath(), code + ".jpg").getAbsolutePath();
    }
    /***
     * 图片文件夹
     */
    public String getCardImagePath() {
        return new File(getResourcePath(), Constants.CORE_IMAGE_PATH).getAbsolutePath();
    }

    /***
     * 扩展图片文件夹
     */
    public String getExpansionCardImagePath() {
        return new File(getResourcePath(), Constants.CORE_EXPANSIONS_IMAGE_PATH).getAbsolutePath();
    }

    /***
     * log文件夹
     */
    public String getMobileLogPath() {
        return new File(getResourcePath(), Constants.MOBILE_LOG).getAbsolutePath();
    }

    /***
     * 卡组分享图片文件夹
     */
    public String getDeckSharePath() {
        return new File(getResourcePath(), Constants.MOBILE_DECK_SHARE).getAbsolutePath();
    }

    /***
     * 当前数据库文件夹
     */
    public String getDataBasePath() {
        if (isUseExtraCards()) {
            return getResourcePath();
        } else {
            //返回游戏根目录，即ygocore文件夹
            return getResourcePath();
            // return getDataBaseDefault();
        }
    }

    public boolean isLockSreenOrientation() {
        return mSharedPreferences.getBoolean(PREF_LOCK_SCREEN, Constants.PREF_DEF_LOCK_SCREEN);
    }

    public void setLockSreenOrientation(boolean lockSreenOrientation) {
        mSharedPreferences.putBoolean(PREF_LOCK_SCREEN, lockSreenOrientation);
    }

    /** 游戏竖屏锁定是否开启（与横屏锁定互斥，同时开启时以橫屏优先，见各方向应用入口） */
    public boolean isLockPortraitOrientation() {
        return mSharedPreferences.getBoolean(PREF_LOCK_PORTRAIT, Constants.PREF_DEF_LOCK_PORTRAIT);
    }

    public void setLockPortraitOrientation(boolean lockPortraitOrientation) {
        mSharedPreferences.putBoolean(PREF_LOCK_PORTRAIT, lockPortraitOrientation);
    }

    /***
     * 内置数据库文件夹
     */
    @SuppressLint("WrongConstant")
    public String getDataBaseDefault() {
        return context.getDir("game", Context.MODE_MULTI_PROCESS).getPath();
    }

    /***
     * 是否优先使用外置数据
     */
    public boolean isUseExtraCards() {
        return mSharedPreferences.getBoolean(Constants.PREF_USE_EXTRA_CARD_CARDS, Constants.PREF_DEF_USE_EXTRA_CARD_CARDS);
    }

    /***
     * 设置是否优先使用外置数据
     */
    public void setUseExtraCards(boolean useExtraCards) {
        mSharedPreferences.putBoolean(Constants.PREF_USE_EXTRA_CARD_CARDS, useExtraCards);
    }

    public String getSoundPath() {
        return new File(getResourcePath(), Constants.CORE_SOUND_PATH).getAbsolutePath();
    }

    public String getCoreSkinPath() {
        return new File(getResourcePath(), Constants.CORE_SKIN_PATH).getAbsolutePath();
    }

    public String getAvatarPath() {
        return new File(getResourcePath(), Constants.CORE_AVATAR_PATH).getAbsolutePath();
    }

    public String getCoverPath() {
        return new File(getResourcePath(), Constants.CORE_COVER_PATH).getAbsolutePath();
    }

    public String getBgPath() {
        return new File(getResourcePath(), Constants.CORE_BG_PATH).getAbsolutePath();
    }

    /***
     * 字体路径。用户确认不再支持自定义字体，本项固定返回 asset 内 ygo.ttf（带 asset:
     * 前缀，native 侧 stripAsset 后交给 irrlicht IFileSystem 命中 AndroidAssetFileArchive）。
     * 旧 PREF_GAME_FONT 写入仍保留在 preference 里，但不参与取值
     */
    public String getFontPath() {
        return Constants.ASSET_FONT_PATH;
    }

    /***
     * 返回存储游戏资源的根目录，为app-specific external storage
     * 优先返回sharedPreference中存储的设置值，该值为空时返回context.getExternalFilesDir()
     */
    public String getResourcePath() {
        String defPath;
        /* 注意，调用的函数context.getExternalFilesDir()获取的是外部存储目录，只是安卓系统会将一部分内部存储模拟
        外部存储，此时返回的/storage/emulated/0其实是指向内部存储的一部分的链接，但在语义上它是external storage。
         context.getExternalFilesDir()的部分注释：If a shared storage device is emulated (as determined
          by Environment.isExternalStorageEmulated(File)),
          it's contents are backed by a private user data partition, which means there is little benefit
           to storing data here instead of the private directories returned by getFilesDir(), etc.
           可以用 Environment.isExternalStorageEmulated() 验证，nova10 实测返回值为 true
        To put it simply, the Android storage/emulated/0 folder is the full name of the root directory that you access all your files from in the file explorer on your Android device.
        However, as its name suggets, this folder is emulated storage, which means that it is merely a link to the actual internal storage of your device's operating system. This is done for security reasons.
        */

        defPath = new File(String.valueOf(context.getExternalFilesDir(Constants.PREF_DEF_GAME_DIR))).getAbsolutePath();
        String saved;
        try {
            saved = mSharedPreferences.getString(Constants.PREF_GAME_PATH, defPath);
        } catch (Exception e) {
            Log.e(TAG, "Failed to get resource path from SharedPreferences, using default path", e);
            return defPath;
        }
        if (TextUtils.isEmpty(saved) || saved.equals(defPath)) {
            return defPath;
        }
        // 游戏资源目录可手动指到任意路径，旧版本还允许选公共外部存储。分区存储生效后那条路
        // 会整体读不到也建不了目录（native 与 Java 都拿不到卡组/录像/卡包，表现为“资源全丢”），
        // 所以这里实测一次：暂时不可用仅回落默认位置，保留原路径配置，恢复权限/挂载后重启仍生效。
        if (!SharedStoragePaths.usableDir(saved)) {
            Log.w(TAG, "PREF_GAME_PATH 指向的目录暂不可用，本次回落默认位置：" + saved);
            return defPath;
        }
        return saved;
    }

    public void setResourcePath(String path) {
        if (TextUtils.equals(path, getResourcePath())) return;
        mSharedPreferences.putString(Constants.PREF_GAME_PATH, path);
        //换了目录要重探可用性
        SharedStoragePaths.clearCache();
    }

    /**
     * @return 录像文件夹
     */
    public String getReplayDir() {
        return new File(getResourcePath(), CORE_REPLAY_PATH).getAbsolutePath();
    }

    //获取卡组文件夹
    public String getDeckDir() {
        return new File(getResourcePath(), CORE_DECK_PATH).getAbsolutePath();
    }

    //获取人机卡组目录（APK assets 虚拟目录，不再从 files/ygocore/windbot/Decks 读取）
    public String getAiDeckDir() {
        return DeckUtil.aiDeckAssetDir();
    }

    //获取新卡卡包文件夹（用户确认：卡包 ydk 不再拷贝到 files/ygocore，
    //Java UI 直接列 asset:data/pack 下的 ydk；返回值为 DeckUtil 的 assets 虚拟路径，
    //与人机卡组同一机制，读取一律走 DeckUtil.openYdk / ydkExists / listAssetFiles）
    public String getPackDeckDir() {
        return DeckUtil.assetVirtualPath(Constants.ASSET_PACK_PATH);
    }

    //获取临时存放卡组的目录
    public String getCacheDeckDir() {
        return context.getExternalFilesDir("cacheDeck").getAbsolutePath();
    }

    //获取残局文件夹（本地）：仅作为用户下载/分享 lua 的写入目标，新 UI 与 native
    //残局脚本读取一律优先看 asset；旧版本拷到本地的副本由 cleanupLegacyLocalResources 回收
    public String getSingleDir() {
        return new File(getResourcePath(), Constants.CORE_SINGLE_PATH).getAbsolutePath();
    }

    /**
     * 当前资料语言残局目录在 assets 内的虚拟路径（DeckUtil.ASSET_PATH_PREFIX 开头），
     * 中文为 /assets/data/single，其他语言 /assets/en/data/single
     */
    public String getSingleAssetDir() {
        return DeckUtil.assetVirtualPath(MultiLangData.assetSinglePrefix());
    }

    /**
     * 隐藏底部导航栏
     */
    public boolean isImmerSiveMode() {
        return mSharedPreferences.getBoolean(PREF_IMMERSIVE_MODE, PREF_DEF_IMMERSIVE_MODE);
    }

    public void setImmerSiveMode(boolean immersive) {
        mSharedPreferences.putBoolean(PREF_IMMERSIVE_MODE, immersive);
    }

    /**
     * 未编译 x86 / armeabi-v7a / x86_64 的 libYGOMobile.so，这些主架构设备必须开启实验室新游戏UI。
     * 只看 SUPPORTED_ABIS[0]（设备主 ABI），避免 arm64 手机因子列表含 armeabi-v7a 被误判。
     */
    public static boolean isForceNativeGameModeAbi() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis == null || abis.length == 0) {
            return false;
        }
        String primary = abis[0];
        return "x86".equals(primary) || "armeabi-v7a".equals(primary) || "x86_64".equals(primary);
    }

    public boolean isNativeGameMode() {
        return isForceNativeGameModeAbi()
                || mSharedPreferences.getBoolean(Constants.PREF_NATIVE_GAME_MODE, Constants.PREF_DEF_NATIVE_GAME_MODE);
    }

    public void setNativeGameMode(boolean enabled) {
        if (!enabled && isForceNativeGameModeAbi()) {
            return;
        }
        mSharedPreferences.putBoolean(Constants.PREF_NATIVE_GAME_MODE, enabled);
    }

    /** 用户是否打开了应用内更新 */
    public boolean isSelfUpdate() {
        return mSharedPreferences.getBoolean(Constants.PREF_SELF_UPDATE, Constants.PREF_DEF_SELF_UPDATE);
    }

    public void setSelfUpdate(boolean enabled) {
        mSharedPreferences.putBoolean(Constants.PREF_SELF_UPDATE, enabled);
    }

    /** 去系统设置授权"安装未知应用"了，还没回到首页 */
    public boolean isSelfUpdatePendingOptIn() {
        return mSharedPreferences.getBoolean(Constants.PREF_SELF_UPDATE_PENDING_OPT_IN, false);
    }

    public void setSelfUpdatePendingOptIn(boolean pending) {
        mSharedPreferences.putBoolean(Constants.PREF_SELF_UPDATE_PENDING_OPT_IN, pending);
    }

    /**
     * 点了"安装"、但系统里的"安装未知应用"授权已被撤销：记下待安装版本，
     * 去系统设置补授权，回到首页授权已给就立即接着安装这个版本（进程被结束过也认得）。
     */
    public String getSelfUpdatePendingInstall() {
        return mSharedPreferences.getString(Constants.PREF_SELF_UPDATE_PENDING_INSTALL, "");
    }

    public void setSelfUpdatePendingInstall(String version) {
        mSharedPreferences.putString(Constants.PREF_SELF_UPDATE_PENDING_INSTALL,
                version == null ? "" : version);
    }

    public boolean isSensorRefresh() {
        return mSharedPreferences.getBoolean(PREF_SENSOR_REFRESH, PREF_DEF_SENSOR_REFRESH);
    }

    /**
     * 保存最后禁卡表名
     *
     */
    public void setLastLimit(String limitName) {
        App.get().saveSetting("lastlimit", limitName);
        mSharedPreferences.putString(Constants.PREF_LAST_LIMIT, limitName);
        recordBanListNaChoice(false, limitName);
    }

    /**
     * 获取最后选择的限制条件
     *
     * @return 返回存储的限制条件字符串，如果未找到则返回默认限制条件
     */
    public String getLastLimit() {
        String limitName = App.get().getSetting("lastlimit");
        return limitName == null || TextUtils.isEmpty(limitName) ?
                mSharedPreferences.getString(Constants.PREF_LAST_LIMIT, Constants.PREF_DEF_LAST_LIMIT) : limitName;
    }

    public void setLastGenesysLimit(String limitName) {
        App.get().saveSetting("lastGenesysLimit", limitName);
        mSharedPreferences.putString(Constants.PREF_LAST_GENESYS_LIMIT, limitName);
        recordBanListNaChoice(true, limitName);
    }

    public String getLastGenesysLimit() {
        String limitName = App.get().getSetting("lastGenesysLimit");
        return limitName == null || TextUtils.isEmpty(limitName) ?
                mSharedPreferences.getString(Constants.PREF_LAST_GENESYS_LIMIT, Constants.PREF_DEF_LAST_GENESYS_LIMIT) : limitName;
    }

    /** 该模式是否手动固定在了某期非最新禁卡表上（默认 0：跟随最新表；老版本存的 lastlimit 也按跟随最新处理） */
    public boolean isLastLimitLocked(boolean genesys) {
        String key = genesys ? Constants.PREF_GENESYS_LFLIST_LOCKED : Constants.PREF_LFLIST_LOCKED;
        return mSharedPreferences.getInt(Constants.PREF_START + key, 0) == 1;
    }

    /**
     * 用户主动选择禁卡表的统一持久化入口（供主进程 Java 界面调用）：
     * 选 N/A 或当前最新表时不锁定（N/A 单独记账，最新表保持跟随下期）；
     * 只有主动选历史旧表/自定义表（非当前 topLimit）才写入锁定标记。
     */
    public void setLastLimitByUser(String limitName, boolean genesys) {
        boolean locked = false;
        if (!LimitManager.isNaLimitName(limitName)) {
            LimitManager lm = DataManager.get().getLimitManager();
            LimitList top = genesys ? lm.getGenesysTopLimit() : lm.getTopLimit();
            locked = top != null && !TextUtils.equals(top.getName(), limitName);
        }
        setLastLimitByUser(limitName, genesys, locked);
    }

    /**
     * 主动选表落盘完整实现：locked 由调用方给定（C++ :game 进程未加载 Java LimitManager，
     * 由原生侧按下拉选中项是否首位的最新表判定后传入），这里统一写表名、锁定标记与 N/A 记账。
     */
    public void setLastLimitByUser(String limitName, boolean genesys, boolean locked) {
        if (limitName == null) {
            return;
        }
        boolean lock = locked && !LimitManager.isNaLimitName(limitName);
        if (genesys) {
            setLastGenesysLimit(limitName);
        } else {
            setLastLimit(limitName);
        }
        String key = genesys ? Constants.PREF_GENESYS_LFLIST_LOCKED : Constants.PREF_LFLIST_LOCKED;
        mSharedPreferences.putInt(Constants.PREF_START + key, lock ? 1 : 0);
    }

    /**
     * 记下“用户把某模式的禁卡表选成了 N/A”（选了真实表则解除）。
     * <p>
     * 不能只看 lastlimit 表名：那张表名是跟 C++ 共用的，其它入口回写可能会把它写成当下
     * 列表里那张真实表；一旦回写，
     * 卡组管理页在 onResume / 切卡组时按表名重新解析就会把禁限套回去（用户反馈：
     * 选了 N/A，退后台再回来限制角标又出现）。这份记录只由 Java 侧的选表动作修改，
     * 用户意图不会被对端回写冲掉。
     */
    private void recordBanListNaChoice(boolean genesys, String limitName) {
        setBanListChosenNa(genesys, LimitManager.isNaLimitName(limitName));
    }

    /**
     * 直接记下“本模式适用不适用禁限”：供不写表名的入口用（设置弹窗把禁限开关关掉时只把下拉
     * 显示成 N/A，对齐 game.cpp 不覆盖 last_limit_list_name，但意图就是不适用禁限）。
     */
    public void setBanListChosenNa(boolean genesys, boolean chosen) {
        int mine = genesys ? BANLIST_NA_GENESYS : BANLIST_NA_NORMAL;
        int current = readBanListNaChoice();
        int next = chosen ? mine : (current == mine ? 0 : current);
        if (next != current) {
            saveBanListNaChoice(next);
        }
    }

    /** 该模式下用户最后一次选的是不是 N/A（另一模式的记录不会误伤本模式） */
    public boolean isBanListChosenNa(boolean genesys) {
        return readBanListNaChoice() == (genesys ? BANLIST_NA_GENESYS : BANLIST_NA_NORMAL);
    }

    /**
     * 本类直接用 mSharedPreferences 读写而不是子类的 getIntSettings/saveIntSettings：
     * 那两个方法定义在 AppsSettings 上，父类看不到；这里按同样的 PREF_START 前缀规则读写。
     */
    private int readBanListNaChoice() {
        return mSharedPreferences.getInt(Constants.PREF_START + Constants.PREF_BANLIST_NA_CHOICE, 0);
    }

    private void saveBanListNaChoice(int value) {
        mSharedPreferences.putInt(Constants.PREF_START + Constants.PREF_BANLIST_NA_CHOICE, value);
    }

    public void setGenesysMode(int value) {
        App.get().saveIntSetting("enable_genesys_mode", value);
        mSharedPreferences.putInt(Constants.PREF_LAST_GENESYS_MODE, value);
    }

    public int getGenesysMode() {
        return App.get().getIntSetting("enable_genesys_mode", Constants.PREF_DEF_LAST_GENESYS_MODE);
    }
}
