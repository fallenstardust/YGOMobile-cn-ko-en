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
import static cn.garymb.ygomobile.Constants.CORE_LIMIT_PATH;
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
import android.content.res.AssetManager;
import android.graphics.Point;
import android.text.TextUtils;
import android.util.Log;
import android.view.WindowManager;
import android.widget.ImageView;

import androidx.annotation.Nullable;

import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.signature.MediaStoreSignature;

import org.json.JSONArray;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import cn.garymb.ygomobile.core.IrrlichtBridge;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.settings.SharedPreferencesPlus;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.DuelCodes;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import cn.garymb.ygomobile.utils.PuzzleUtil;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.utils.glide.GlideCompat;
import ocgcore.MultiLangData;

/**
 * 静态类
 */
public class AppsSettings extends AppsSettingsBase {

    /** 旧版自动副本一次性迁移清理完成标记（v2 起按内容比对识别，不删用户改过的文件） */
    private static final String KEY_LEGACY_LOCAL_CLEANED = "pref_legacy_local_cleaned_v2";

    private static final String KEY_SERVER_CARD_CODES = "server_card_codes";

    /** 各服务器认识的卡号（先行号/正式号），两种对局界面共用，见 {@link DuelCodes} */
    public static final DuelCodes.Store SERVER_CARD_CODES = new DuelCodes.Store() {
        @Override
        public String load() {
            return PreReleaseCodes.ON ? get().getSettings(KEY_SERVER_CARD_CODES) : null;
        }

        @Override
        public void save(String codes) {
            if (PreReleaseCodes.ON) {
                get().saveSettings(KEY_SERVER_CARD_CODES, codes);
            }
        }
    };

    /** 编译开关 PRERELEASE_BOTH_CODES 关闭时，清除开着的版本存下的 */
    void removeKeptCardCodes() {
        for (String key : new String[]{KEY_SERVER_CARD_CODES, PreReleaseCodes.KEY_SAVED}) {
            // 不能用 getSettings 判断：没有这一项时它返回文字 "null"
            if (mSharedPreferences.contains(Constants.PREF_START + key)) {
                mSharedPreferences.remove(Constants.PREF_START + key);
            }
        }
    }

    private AppsSettings(Context context) {
        super(context);
    }

    public static void init(Context context) {
        if (sAppsSettings == null) {
            sAppsSettings = new AppsSettings(context);
        }
    }

    public static AppsSettings get() {
        return sAppsSettings;
    }

    /**
     * 获得（最后）上次打开的卡组的绝对路径
     * setCurDeck()方法负责设置上次打开的卡组的路径
     *
     */
    public @Nullable
    String getLastDeckPath() {
        String path;
        if (TextUtils.equals(context.getString(R.string.category_pack), getLastCategory())) {
            // 卡包 ydk 直读 APK assets:data/pack，路径以 DeckUtil 虚拟路径形式返回，
            // 后续 ydkExists/openYdk 会自动命中 asset（不再依赖 files/ygocore/pack）
            path = DeckUtil.assetVirtualPath(Constants.ASSET_PACK_PATH
                    + "/" + getLastDeckName() + YDK_FILE_EX);
        } else if (TextUtils.equals(context.getString(R.string.category_windbot_deck), getLastCategory())) {
            // 人机卡组现直接从 APK assets 读取，最后卡组路径用 assets 虚拟路径表示
            path = DeckUtil.assetVirtualPath(Constants.ASSET_WINDBOT_DECK_PATH
                    + "/" + getLastDeckName() + YDK_FILE_EX);
        } else if (TextUtils.equals(context.getString(R.string.category_Uncategorized), getLastCategory())) {
            path = getResourcePath() + "/" + CORE_DECK_PATH + "/" + getLastDeckName() + YDK_FILE_EX;
        } else {
            path = getResourcePath() + "/" + CORE_DECK_PATH + "/" + getLastCategory() + "/" + getLastDeckName() + YDK_FILE_EX;
        }
        Log.e(TAG, "拼接最后路径" + path);
        return path;
    }

    //保存最后卡组绝对路径、分类、卡组名
    public void setLastDeckPath(String path) {
        Log.e(TAG, "设置最后路径" + path);
        if (TextUtils.equals(path, getLastDeckPath())) {
            //一样
            return;
        }
        //保存最后分类名
        mSharedPreferences.putString(Constants.PREF_LAST_CATEGORY, DeckUtil.getDeckTypeName(path));
        //保存最后卡组名
        File lastDeck = new File(path);
        String lastDeckName = IOUtils.tirmName(lastDeck.getName(), YDK_FILE_EX);
        mSharedPreferences.putString(Constants.PREF_LAST_YDK, lastDeckName);
    }

    //获得最后分类名
    public String getLastCategory() {
        return mSharedPreferences.getString(Constants.PREF_LAST_CATEGORY, Constants.PREF_DEF_LAST_CATEGORY);
    }

    //获得最后卡组名
    public String getLastDeckName() {
        return mSharedPreferences.getString(Constants.PREF_LAST_YDK, Constants.PREF_DEF_LAST_YDK);
    }

    public void saveIntSettings(String key, int value) {
        mSharedPreferences.putInt(Constants.PREF_START + key, value);
    }

    public int getIntSettings(String key, int def) {
        int v = mSharedPreferences.getInt(Constants.PREF_START + key, def);
        if (v == def) {
            Log.d("kk", "default " + key + "=" + getVersionString(v));
        }
        return v;
    }
    /* public int resetGameVersion() {
   *   int version = GameConfig.getVersion();
   *    if (getIntSettings(Constants.PREF_GAME_VERSION, 0) == 0) {
   *        //用户没设置过版本号
   *        return version;
   *    }
   *    saveIntSettings(Constants.PREF_GAME_VERSION, GameConfig.getVersion());
   *    return version;
   * }
   *
   *  public int getGameVersion() {
   *     return getIntSettings(Constants.PREF_GAME_VERSION, GameConfig.getVersion());
   *}
   *
   * public void setGameVersion(int v) {
   *    saveIntSettings(Constants.PREF_GAME_VERSION, v);
    }*/

    public String getVersionString(int value) {
        int last = (value & 0xf);
        int m = ((value >> 4) & 0xff);
        int b = ((value >> 12) & 0xff);
        return String.format("%X.%03X.%X", b, m, last);
    }

   /* public int getVersionValue(String str) {
        str = str.trim().toLowerCase(Locale.US);
        int v = -1;
        if(str.contains(".")){
            String[] vas = str.split("\\.");
            if(vas.length<3){
                return -1;
            }
            try {
                int last = Integer.parseInt(vas[2]);
                int m = Integer.parseInt(vas[1])<<4;
                int b = Integer.parseInt(vas[0])<<12;
                v = last+m+b;
            }catch (Exception e){

            }
        }else{
            try {
                if (str.startsWith("0x")) {
                    str = str.substring(2);
                }
                v = Integer.parseInt(str, 16);
            } catch (Exception e) {
            }
        }
        return v;
    }*/

    public void saveSettings(String key, String value) {
        if ("lastdeck".equals(key)) mSharedPreferences.putString(Constants.PREF_LAST_YDK, value);
        if ("lastcategory".equals(key))
            mSharedPreferences.putString(Constants.PREF_LAST_CATEGORY, value);
        if ("lastLimit".equals(key)) setLastLimit(value);
        mSharedPreferences.putString(Constants.PREF_START + key, value);
    }

    public String getSettings(String key) {
        if ("lastdeck".equals(key)) return getLastDeckName();
        if ("lastcategory".equals(key)) return getLastCategory();
        if ("lastLimit".equals(key)) return getLastLimit();
        return mSharedPreferences.getString(Constants.PREF_START + key, null);
    }

    public List<String> getLastRoomList() {
        List<String> names = new ArrayList<>();
        String json = mSharedPreferences.getString(Constants.PREF_LAST_ROOM_LIST, null);
        if (!TextUtils.isEmpty(json)) {
            try {
                JSONArray array = new JSONArray(json);
                int count = array.length();
                for (int i = 0; i < count; i++) {
                    names.add(array.optString(i));
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
//        Log.i("kk", "read:" + names);
        return names;
    }

    public void setLastRoomList(List<String> _names) {
        JSONArray array = new JSONArray();
        if (_names != null) {
            int count = _names.size();
            int max = Math.min(count, Constants.LAST_ROOM_MAX);
            for (int i = 0; i < max; i++) {
                array.put(_names.get(i));
            }
        }
//        Log.i("kk", "saveTemp:" + array);
        mSharedPreferences.putString(Constants.PREF_LAST_ROOM_LIST, array.toString());
    }

    public void setImage(String outFile, int outWidth, int outHeight, ImageView imageView) {
        File img = new File(outFile);
        if (img.exists()) {
            GlideCompat.with(context).load(img)
                    .signature(new MediaStoreSignature("image/*", img.lastModified(), 0))
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
                    .override(outWidth, outHeight)
                    .into(imageView);
        }
    }

    public enum keyWordsSplitEnum {
        Percent(0, "%%"),
        Space(1, "Space");

        public Integer code;
        public String name;

        keyWordsSplitEnum(Integer code, String name) {
            this.code = code;
            this.name = name;
        }
    }

    public enum languageEnum {
        //todo 逐步将设置语言的代码都更改为languageEnum
        Chinese(0, "zh"),
        Korean(1, "ko"),
        English(2, "en"),
        Spanish(3, "es"),
        Japanese(4, "jp"),
        Portuguese(5, "pt");

        public Integer code;
        public String name;

        languageEnum(Integer code, String name) {
            this.code = code;
            this.name = name;
        }
    }

    public boolean isLegacyLocalResourcesCleaned() {
        return mSharedPreferences.getBoolean(KEY_LEGACY_LOCAL_CLEANED, false);
    }

    /**
     * 一次性迁移清理旧版自动生成的落地副本，不改动用户自行修改或放置的资源：根目录
     * cards.cdb / strings.conf / bot.conf / lflist.conf / pack 内 ydk 仅在与内置 asset 内容
     * 签名一致时删除；pics.zip / scripts.zip 仅在与 .sig 记录或内置 asset 一致时删除；
     * script/ 内仅删与内置 scripts.zip 条目内容一致的 lua；pics/ 永不搬运。
     */
    public void cleanupLegacyLocalResources() {
        String root = getResourcePath();
        AssetManager assets = context.getAssets();
        Map<String, String> assetSigs = new HashMap<>();
        String[] langPrefixes = {"", ASSETS_EN, ASSETS_ES, ASSETS_JP, ASSETS_KOR, ASSETS_PT};

        List<String> cdbAssets = new ArrayList<>();
        List<String> stringsAssets = new ArrayList<>();
        List<String> botAssets = new ArrayList<>();
        for (String prefix : langPrefixes) {
            String base = prefix + Constants.ASSETS_PATH;
            cdbAssets.add(base + DATABASE_NAME);
            stringsAssets.add(base + "conf/" + CORE_STRING_PATH);
            botAssets.add(base + "conf/" + BOT_CONF);
        }
        deleteIfMatchesAssets(new File(root, DATABASE_NAME), cdbAssets, assets, assetSigs);
        deleteIfMatchesAssets(new File(root, CORE_STRING_PATH), stringsAssets, assets, assetSigs);
        deleteIfMatchesAssets(new File(root, BOT_CONF), botAssets, assets, assetSigs);
        deleteIfMatchesAssets(new File(root, CORE_LIMIT_PATH),
                Arrays.asList(MultiLangData.assetLflistConfPath()), assets, assetSigs);

        for (String zipName : new String[]{Constants.CORE_PICS_ZIP, Constants.CORE_SCRIPTS_ZIP}) {
            File zip = new File(root, zipName);
            if (isLegacyCopiedArchive(zip, assets, assetSigs) && zip.delete()) {
                Log.i(TAG, "回收旧版自动拷贝的压缩包副本: " + zip.getAbsolutePath());
                new File(root, "." + zipName + ".sig").delete();
            }
        }

        cleanupLegacyScriptsDir(new File(root, Constants.CORE_SCRIPT_PATH), assets);

        //字体已改为 asset 直读，不再无条件删除用户 fonts 目录，避免误删用户自备字体
        File pack = new File(root, Constants.CORE_PACK_PATH);
        if (pack.isDirectory()) {
            String[] names = pack.list();
            if (names != null) {
                for (String name : names) {
                    File f = new File(pack, name);
                    if (f.isFile()) {
                        String[] paths = {Constants.ASSET_PACK_PATH + "/" + name};
                        deleteIfMatchesAssets(f, Arrays.asList(paths), assets, assetSigs);
                    }
                }
            }
            String[] left = pack.list();
            if (left != null && left.length == 0) {
                pack.delete();
            }
        }
        PuzzleUtil.cleanupLegacyBuiltInCopies(new File(root, Constants.CORE_SINGLE_PATH));
        mSharedPreferences.putBoolean(KEY_LEGACY_LOCAL_CLEANED, true);
    }

    private static void deleteIfMatchesAssets(File local, List<String> assetPaths,
                                              AssetManager assets, Map<String, String> cache) {
        if (!local.isFile()) {
            return;
        }
        String localSig = fileSignature(local);
        if (localSig == null) {
            return;
        }
        for (String path : assetPaths) {
            if (localSig.equals(assetSignature(path, assets, cache))) {
                if (local.delete()) {
                    Log.i(TAG, "回收与内置资源一致的旧副本: " + local.getAbsolutePath());
                }
                return;
            }
        }
    }

    private static boolean isLegacyCopiedArchive(File zip, AssetManager assets,
                                                 Map<String, String> cache) {
        if (!zip.isFile()) {
            return false;
        }
        String localSig = fileSignature(zip);
        if (localSig == null) {
            return false;
        }
        File sigFile = new File(zip.getParentFile(), "." + zip.getName() + ".sig");
        String recorded = readSigFile(sigFile);
        if (localSig.equals(recorded)) {
            return true;
        }
        String assetPath = Constants.ASSETS_PATH + zip.getName();
        return localSig.equals(assetSignature(assetPath, assets, cache));
    }

    private static String readSigFile(File sigFile) {
        if (!sigFile.isFile()) {
            return null;
        }
        try (InputStream in = new FileInputStream(sigFile)) {
            byte[] buf = new byte[64];
            int n = in.read(buf);
            return n > 0 ? new String(buf, 0, n, "UTF-8").trim() : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** 只删 {@code script/} 下与内置 scripts.zip 对应条目内容一致的 lua，其余用户脚本保留 */
    private static void cleanupLegacyScriptsDir(File scriptDir, AssetManager assets) {
        if (!scriptDir.isDirectory()) {
            return;
        }
        Map<String, String> builtin = new HashMap<>();
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(
                assets.open(Constants.ASSETS_PATH + Constants.CORE_SCRIPTS_ZIP)))) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zin.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("script/")) {
                    name = name.substring("script/".length());
                }
                if (entry.isDirectory() || !name.endsWith(".lua") || name.isEmpty()) {
                    continue;
                }
                CRC32 crc = new CRC32();
                long len = 0;
                int n;
                while ((n = zin.read(buf)) != -1) {
                    crc.update(buf, 0, n);
                    len += n;
                }
                builtin.put(name, len + ":" + Long.toHexString(crc.getValue()));
            }
        } catch (IOException e) {
            Log.w(TAG, "读取内置 scripts.zip 失败，跳过 script 目录清理", e);
            return;
        }
        cleanScriptFilesRecursive(scriptDir, "", builtin);
    }

    private static void cleanScriptFilesRecursive(File dir, String relPrefix, Map<String, String> builtin) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            String rel = relPrefix.isEmpty() ? child.getName() : relPrefix + "/" + child.getName();
            if (child.isDirectory()) {
                cleanScriptFilesRecursive(child, rel, builtin);
            } else if (".scripts_copy_mark".equals(child.getName())) {
                child.delete();
            } else if (child.getName().endsWith(".lua")) {
                String expected = builtin.get(rel);
                if (expected != null && expected.equals(fileSignature(child))) {
                    child.delete();
                }
            }
            if (child.isDirectory()) {
                String[] left = child.list();
                if (left != null && left.length == 0) {
                    child.delete();
                }
            }
        }
        String[] left = dir.list();
        if (left != null && left.length == 0) {
            dir.delete();
        }
    }

    private static String assetSignature(String path, AssetManager assets, Map<String, String> cache) {
        if (cache.containsKey(path)) {
            return cache.get(path);
        }
        String sig = null;
        try (InputStream in = new BufferedInputStream(assets.open(path))) {
            sig = streamSignature(in);
        } catch (IOException e) {
            // asset 不存在或不可读按不匹配处理
        }
        cache.put(path, sig);
        return sig;
    }

    private static String fileSignature(File file) {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            return streamSignature(in);
        } catch (IOException e) {
            return null;
        }
    }

    private static String streamSignature(InputStream in) throws IOException {
        CRC32 crc = new CRC32();
        byte[] buf = new byte[8192];
        long len = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            crc.update(buf, 0, n);
            len += n;
        }
        return len + ":" + Long.toHexString(crc.getValue());
    }
}
