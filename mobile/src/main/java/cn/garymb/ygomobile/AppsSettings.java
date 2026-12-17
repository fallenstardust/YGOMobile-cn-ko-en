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
import android.graphics.Point;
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
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.utils.glide.GlideCompat;

/**
 * 静态类
 */
public class AppsSettings extends AppsSettingsBase {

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

    public void copyCnData() throws IOException {
        // 用户确认：cards.cdb / strings.conf / bot.conf / fonts 不再拷贝到 files/ygocore，
        // 而按当前资料语言直读 APK assets。本方法只负责设置语言与回收旧版落地副本
        cleanupLegacyLocalResources();
        //设置语言为0=中文
        setDataLanguage(languageEnum.Chinese.code);
    }

    public void copyKorData() throws IOException {
        cleanupLegacyLocalResources();
        //设置语言为1=Korean
        setDataLanguage(languageEnum.Korean.code);
    }

    public void copyEnData() throws IOException {
        cleanupLegacyLocalResources();
        //设置语言为2=English
        setDataLanguage(languageEnum.English.code);
    }

    public void copyEsData() throws IOException {
        cleanupLegacyLocalResources();
        //设置语言为3=Spanish
        setDataLanguage(languageEnum.Spanish.code);
    }

    public void copyJpData() throws IOException {
        cleanupLegacyLocalResources();
        //设置语言为4=Japanese
        setDataLanguage(languageEnum.Japanese.code);
    }

    public void copyPtData() throws IOException {
        cleanupLegacyLocalResources();
        //设置语言为5=Portuguese
        setDataLanguage(languageEnum.Portuguese.code);
    }

    /**
     * 回收旧版落地到 files/ygocore 的主资料副本：cards.cdb、strings.conf、bot.conf、内置禁限
     * 卡表 lflist.conf、整个 fonts/ 目录，以及卡包 ydk 目录 pack/（Java UI 已改为直接列
     * asset:data/pack）。single/ 不回收：用户可能自行下载 lua 到该目录。新版一律直读 APK assets，
     * 本方法在首次资源检查与“重置资源”里都会执行一次；文件不存在时静默。
     * 日志风格与 {@code SettingFragment.deleteLegacyCoreArchive} 对齐（info 级，带绝对路径）
     */
    public void cleanupLegacyLocalResources() {
        String root = getResourcePath();
        String[] files = new String[]{
                DATABASE_NAME,
                CORE_STRING_PATH,
                BOT_CONF,
                CORE_LIMIT_PATH
        };
        for (String name : files) {
            File f = new File(root, name);
            if (f.isFile() && f.delete()) {
                Log.i(TAG, "回收旧版主资料文件（已改为直读 assets）: " + f.getAbsolutePath());
            }
        }
        File fonts = new File(root, Constants.FONT_DIRECTORY);
        if (fonts.isDirectory()) {
            FileUtils.delFile(fonts.getAbsolutePath());
            Log.i(TAG, "回收旧版字体目录（已改为直读 assets）: " + fonts.getAbsolutePath());
        }
        File pack = new File(root, Constants.CORE_PACK_PATH);
        if (pack.isDirectory()) {
            FileUtils.delFile(pack.getAbsolutePath());
            Log.i(TAG, "回收旧版卡包目录（已改为直读 assets）: " + pack.getAbsolutePath());
        }
    }
}
