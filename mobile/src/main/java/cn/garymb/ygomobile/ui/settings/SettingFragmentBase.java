package cn.garymb.ygomobile.ui.settings;

import static cn.garymb.ygomobile.Constants.CORE_SKIN_AVATAR_SIZE;
import static cn.garymb.ygomobile.Constants.CORE_SKIN_BG_SIZE;
import static cn.garymb.ygomobile.Constants.CORE_SKIN_CARD_COVER_SIZE;
import static cn.garymb.ygomobile.Constants.PREF_CHANGE_LOG;
import static cn.garymb.ygomobile.Constants.PREF_CHECK_UPDATE;
import static cn.garymb.ygomobile.Constants.PREF_DATA_LANGUAGE;
import static cn.garymb.ygomobile.Constants.PREF_FONT_ANTIALIAS;
import static cn.garymb.ygomobile.Constants.PREF_GAME_FONT;
import static cn.garymb.ygomobile.Constants.PREF_IMMERSIVE_MODE;
import static cn.garymb.ygomobile.Constants.PREF_KEEP_SCALE;
import static cn.garymb.ygomobile.Constants.PREF_NATIVE_GAME_MODE;
import static cn.garymb.ygomobile.Constants.PREF_OPENGL_VERSION;
import static cn.garymb.ygomobile.Constants.PREF_PENDULUM_SCALE;
import static cn.garymb.ygomobile.Constants.PREF_READ_EX;
import static cn.garymb.ygomobile.Constants.PREF_START_SERVICEDUELASSISTANT;
import static cn.garymb.ygomobile.Constants.PREF_WINDOW_TOP_BOTTOM;
import static cn.garymb.ygomobile.Constants.REQUEST_CHOOSE_FILE;
import static cn.garymb.ygomobile.Constants.REQUEST_CHOOSE_FOLDER;
import static cn.garymb.ygomobile.Constants.REQUEST_CHOOSE_IMG;
import static cn.garymb.ygomobile.Constants.REQUEST_CUT_IMG;
import static cn.garymb.ygomobile.Constants.URL_BILIBILI_DYNAMIC;
import static cn.garymb.ygomobile.Constants.URL_HOME_VERSION;
import static cn.garymb.ygomobile.ui.home.ResCheckTask.getDatapath;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.provider.MediaStore;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ourygo.lib.duelassistant.service.DuelAssistantService;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.adapter.DialogImageAdapter;
import cn.garymb.ygomobile.base.BaseFragemnt;
import cn.garymb.ygomobile.bean.ImageItem;
import cn.garymb.ygomobile.bean.events.ExCardEvent;
import cn.garymb.ygomobile.engine.OcgDuelEngine;
import cn.garymb.ygomobile.lite.BuildConfig;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.activities.BaseActivity;
import cn.garymb.ygomobile.ui.activities.ImageCropActivity;
import cn.garymb.ygomobile.ui.adapters.SimpleListAdapter;
import cn.garymb.ygomobile.ui.file.FileActivity;
import cn.garymb.ygomobile.ui.file.FileOpenType;
import cn.garymb.ygomobile.ui.home.HomeActivity;
import cn.garymb.ygomobile.ui.plus.DialogPlus;
import cn.garymb.ygomobile.ui.plus.VUiKit;
import cn.garymb.ygomobile.utils.CurImageInfo;
import cn.garymb.ygomobile.utils.FileUtils;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.OkhttpUtil;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import cn.garymb.ygomobile.utils.ServerUtil;
import cn.garymb.ygomobile.utils.SharedPreferenceUtil;
import cn.garymb.ygomobile.utils.SystemUtils;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.DataManager;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;


/**
 * Settings fragment, base layer of the split inheritance chain
 * (SettingFragmentBase <- SettingFragment). Owns all state fields, the
 * preference read/write and UI-sync helpers, the language/quality/scale
 * selection logic, the whole skin image preview & picker subsystem, the
 * activity-result routing of file/image choosers and the nested privacy
 * policy callback/event types shared by the upper layer.
 */
abstract class SettingFragmentBase extends BaseFragemnt {

    protected static final int TYPE_SETTING_GET_VERSION_OK = 0;
    protected static final int TYPE_SETTING_GET_VERSION_FAILED = 1;
    public static String Version;
    public static String Cache_link;

    //皮肤图片预览类型
    protected static final int KIND_AVATAR_ME = 0;
    protected static final int KIND_AVATAR_OPPONENT = 1;
    protected static final int KIND_COVER1 = 2;
    protected static final int KIND_COVER2 = 3;
    protected static final int KIND_BG_GAME = 4;
    protected static final int KIND_BG_MENU = 5;
    protected static final int KIND_BG_DECK = 6;
    //字体文件选择用途
    protected static final int PURPOSE_FONT = 100;

    protected AppsSettings mSettings;
    protected HomeActivity activity;
    protected SharedPreferences mSharedPreferences;
    protected int FailedCount;
    protected PrivacyPolicyCallback privacyPolicyCallback;
    protected boolean updatingUi = false;

    protected View rootView;
    protected View llYgoproJniSettings;
    protected Switch swReadEx, swDuelAssistant, swImmersive, swLockScreen, swAntiAlias, swPendulum, swNativeGame, swSelfUpdate;
    protected TextView tvVersionInfo, tvOpenGLValue, tvPaddingValue;
    protected TextView btnQualityLow, btnQualityHigh;
    protected final TextView[] langViews = new TextView[6];
    protected ImageView imgAvatarMe, imgAvatarOpponent, imgCover1, imgCover2, imgBgGame, imgBgMenu, imgBgDeck;
    protected ImageView imgScaleOriginal, imgScaleFull;

    //文件/图片选择状态（替代原curPreference机制）
    protected CurImageInfo mCurImageInfo;
    protected int mPendingPurpose = -1;//REQUEST_CHOOSE_IMG选中后要刷新的预览类型
    protected int mFileChoosePurpose = -1;//REQUEST_CHOOSE_FILE的用途（字体选择）
    /***
     * 从偏好设置读取全部状态并刷新UI
     */
    protected void syncUiState() {
        updatingUi = true;
        //版本信息与作者显示在检查更新宫格
        tvVersionInfo.setText(SystemUtils.getVersionName(getContext()) + "(" + SystemUtils.getVersion(getContext()) + ")\n"
                + YGOUtil.s(R.string.settings_about_author_pref) + " : " + YGOUtil.s(R.string.settings_author));
        setSwitch(swReadEx, getPrefBool(PREF_READ_EX, Constants.DEF_PREF_READ_EX));
        setSwitch(swDuelAssistant, mSettings.isServiceDuelAssistant());
        updateScaleSelection(mSettings.isKeepScale());
        setSwitch(swImmersive, mSettings.isImmerSiveMode());
        updateQualitySelection(mSettings.getCardQuality() != 0);
        setSwitch(swLockScreen, mSettings.isLockSreenOrientation());
        setSwitch(swAntiAlias, mSettings.isFontAntiAlias());
        setSwitch(swPendulum, mSettings.isPendulumScale());
        setSwitch(swNativeGame, mSettings.isNativeGameMode());
        setSwitch(swSelfUpdate, mSettings.isSelfUpdate());
        updateJniSettingsVisibility();
        //OpenGL 与瀑布屏边距
        String[] oglEntries = getResources().getStringArray(R.array.opengl_version);
        int ogl = Constants.PREF_DEF_OPENGL_VERSION;
        try {
            ogl = Integer.parseInt(mSharedPreferences.getString(PREF_OPENGL_VERSION, "" + ogl));
        } catch (Exception e) {
            //忽略
        }
        tvOpenGLValue.setText(oglEntries.length > ogl ? oglEntries[ogl] : String.valueOf(ogl));
        String[] padEntries = getResources().getStringArray(R.array.screen_top_bottom_desc);
        String[] padValues = getResources().getStringArray(R.array.screen_top_bottom_value);
        String padValue = mSharedPreferences.getString(PREF_WINDOW_TOP_BOTTOM, "" + Constants.DEF_PREF_WINDOW_TOP_BOTTOM);
        int padIndex = 0;
        for (int i = 0; i < padValues.length; i++) {
            if (padValues[i].equals(padValue)) {
                padIndex = i;
                break;
            }
        }
        tvPaddingValue.setText(padEntries.length > padIndex ? padEntries[padIndex] : padValue);
        //语言选中态
        updateLangSelection(mSettings.getDataLanguage());
        updatingUi = false;
    }

    protected void setSwitch(Switch sw, boolean checked) {
        boolean old = updatingUi;
        updatingUi = true;
        sw.setChecked(checked);
        updatingUi = old;
    }

    protected boolean getPrefBool(String key, boolean def) {
        return mSharedPreferences.getBoolean(key, def);
    }

    protected void putPrefBool(String key, boolean value) {
        mSharedPreferences.edit().putBoolean(key, value).apply();
    }

    protected void putPrefString(String key, String value) {
        mSharedPreferences.edit().putString(key, value).apply();
    }
    /**
     * 根据原生 UI 游戏模式开关状态，显示/隐藏 JNI 设置项
     */
    protected void updateJniSettingsVisibility() {
        if (llYgoproJniSettings != null) {
            boolean nativeGameMode = mSettings.isNativeGameMode();
            llYgoproJniSettings.setVisibility(nativeGameMode ? View.GONE : View.VISIBLE);
        }
        //未打包对应 libygomobile.so 的 ABI 强制开启实验室新游戏UI：隐藏开关卡片，同行沉浸式设置自动填补空位
        if (swNativeGame != null && swNativeGame.getParent() instanceof View) {
            ((View) swNativeGame.getParent()).setVisibility(
                    AppsSettings.isForceNativeGameModeAbi() ? View.GONE : View.VISIBLE);
        }
    }

    protected void setSwitchChecked(Switch sw, boolean checked) {
        if (sw == null) return;
        setSwitch(sw, checked);
    }

    /**
     * 原始比例开关：点击两张示意图切换，写入与原CheckBoxPreference相同的键
     */
    protected void setKeepScale(boolean keepScale) {
        mSettings.setKeepScale(keepScale);
        updateScaleSelection(keepScale);
    }

    protected void updateScaleSelection(boolean keepScale) {
        if (imgScaleOriginal == null || imgScaleFull == null) return;
        imgScaleOriginal.setSelected(keepScale);
        imgScaleFull.setSelected(!keepScale);
        imgScaleOriginal.setAlpha(keepScale ? 1f : 0.35f);
        imgScaleFull.setAlpha(keepScale ? 0.35f : 1f);
    }

    /**
     * 游戏图片质量：点击高/低按钮切换，写入与原ListPreference相同的int值（0=低 1=高）
     */
    protected void setCardQuality(boolean high) {
        mSettings.setCardQuality(high ? 1 : 0);
        updateQualitySelection(high);
    }

    protected void updateQualitySelection(boolean high) {
        if (btnQualityLow == null || btnQualityHigh == null) return;
        btnQualityLow.setBackgroundResource(high ? R.drawable.radius_p : R.drawable.radius);
        btnQualityHigh.setBackgroundResource(high ? R.drawable.radius : R.drawable.radius_p);
    }
    /***
     * 统一处理隐私政策拒绝的操作：取消服务决斗助手勾选并停止相关服务
     */
    protected void handlePrivacyPolicyRejected() {
        setSwitchChecked(swDuelAssistant, false);
        // 更新共享偏好设置
        AppsSettings.get().setServiceDuelAssistant(false);
        // 停止服务
        getContext().stopService(new Intent(getContext(), DuelAssistantService.class));
    }
    // ==================== 资料语言 ====================

    protected void updateLangSelection(int code) {
        if (rootView == null) return;
        for (int i = 0; i < langViews.length; i++) {
            if (langViews[i] != null) {
                langViews[i].setBackgroundResource(i == code ? R.drawable.radius : R.drawable.radius_p);
            }
        }
    }

    protected void changeDataLanguage(int code) {
        if (mSettings.getDataLanguage() == code) return;
        final int oldCode = mSettings.getDataLanguage();
        //选中背景立即响应点击，不等后台卡库重载完成
        updateLangSelection(code);
        VUiKit.defer().when(() -> {
            // 不再将 cards.cdb / strings.conf / bot.conf / fonts 拷贝到 files/ygocore，
            // 而按当前资料语言直读 APK assets。切语言只写 pref，旧副本回收由升级后的资源检查
            // 一次性完成；残局 asset 前缀在下方同步即可生效，无需重启。
            // 卡库全量重载放后台线程，禁止在 UI 回调主线程执行。
            putPrefString(PREF_DATA_LANGUAGE, String.valueOf(code));
            mSettings.setDataLanguage(code);
            if (!DataManager.get().load(true)) {
                throw new IllegalStateException("load card database failed after language change");
            }
            OcgDuelEngine.syncSingleAssetPrefix();
        }).fail((e) -> {
            // 重载失败：恢复旧语言设置，保持与当前仍可用的卡表/串表一致
            putPrefString(PREF_DATA_LANGUAGE, String.valueOf(oldCode));
            mSettings.setDataLanguage(oldCode);
            Log.e(Constants.TAG, "change language failed " + e);
            YGOUtil.show(R.string.loading_failed);
            updateLangSelection(oldCode);
        }).done((rs) -> {
            updateLangSelection(mSettings.getDataLanguage());
        });
    }
    // ==================== 皮肤图片（头像/卡背/背景） ====================

    protected void refreshSkinPreviews() {
        String skin = mSettings.getCoreSkinPath();
        mSettings.setImage(skin + "/" + Constants.CORE_SKIN_AVATAR_ME, CORE_SKIN_AVATAR_SIZE[0], CORE_SKIN_AVATAR_SIZE[1], imgAvatarMe);
        mSettings.setImage(skin + "/" + Constants.CORE_SKIN_AVATAR_OPPONENT, CORE_SKIN_AVATAR_SIZE[0], CORE_SKIN_AVATAR_SIZE[1], imgAvatarOpponent);
        mSettings.setImage(skin + "/" + Constants.CORE_SKIN_COVER, CORE_SKIN_CARD_COVER_SIZE[0], CORE_SKIN_CARD_COVER_SIZE[1], imgCover1);
        mSettings.setImage(skin + "/" + Constants.CORE_SKIN_COVER2, CORE_SKIN_CARD_COVER_SIZE[0], CORE_SKIN_CARD_COVER_SIZE[1], imgCover2);
        mSettings.setImage(skin + "/" + Constants.CORE_SKIN_BG, CORE_SKIN_BG_SIZE[0], CORE_SKIN_BG_SIZE[1], imgBgGame);
        mSettings.setImage(skin + "/" + Constants.CORE_SKIN_BG_MENU, CORE_SKIN_BG_SIZE[0], CORE_SKIN_BG_SIZE[1], imgBgMenu);
        mSettings.setImage(skin + "/" + Constants.CORE_SKIN_BG_DECK, CORE_SKIN_BG_SIZE[0], CORE_SKIN_BG_SIZE[1], imgBgDeck);
    }

    protected void refreshPreviewByKind(int kind) {
        String skin = mSettings.getCoreSkinPath();
        switch (kind) {
            case KIND_AVATAR_ME:
                mSettings.setImage(skin + "/" + Constants.CORE_SKIN_AVATAR_ME, CORE_SKIN_AVATAR_SIZE[0], CORE_SKIN_AVATAR_SIZE[1], imgAvatarMe);
                break;
            case KIND_AVATAR_OPPONENT:
                mSettings.setImage(skin + "/" + Constants.CORE_SKIN_AVATAR_OPPONENT, CORE_SKIN_AVATAR_SIZE[0], CORE_SKIN_AVATAR_SIZE[1], imgAvatarOpponent);
                break;
            case KIND_COVER1:
                mSettings.setImage(skin + "/" + Constants.CORE_SKIN_COVER, CORE_SKIN_CARD_COVER_SIZE[0], CORE_SKIN_CARD_COVER_SIZE[1], imgCover1);
                break;
            case KIND_COVER2:
                mSettings.setImage(skin + "/" + Constants.CORE_SKIN_COVER2, CORE_SKIN_CARD_COVER_SIZE[0], CORE_SKIN_CARD_COVER_SIZE[1], imgCover2);
                break;
            case KIND_BG_GAME:
                mSettings.setImage(skin + "/" + Constants.CORE_SKIN_BG, CORE_SKIN_BG_SIZE[0], CORE_SKIN_BG_SIZE[1], imgBgGame);
                break;
            case KIND_BG_MENU:
                mSettings.setImage(skin + "/" + Constants.CORE_SKIN_BG_MENU, CORE_SKIN_BG_SIZE[0], CORE_SKIN_BG_SIZE[1], imgBgMenu);
                break;
            case KIND_BG_DECK:
                mSettings.setImage(skin + "/" + Constants.CORE_SKIN_BG_DECK, CORE_SKIN_BG_SIZE[0], CORE_SKIN_BG_SIZE[1], imgBgDeck);
                break;
            default:
                break;
        }
    }

    protected String outFileOfKind(int kind) {
        String skin = mSettings.getCoreSkinPath();
        switch (kind) {
            case KIND_AVATAR_ME:
                return new File(skin, Constants.CORE_SKIN_AVATAR_ME).getAbsolutePath();
            case KIND_AVATAR_OPPONENT:
                return new File(skin, Constants.CORE_SKIN_AVATAR_OPPONENT).getAbsolutePath();
            case KIND_COVER1:
                return new File(skin, Constants.CORE_SKIN_COVER).getAbsolutePath();
            case KIND_COVER2:
                return new File(skin, Constants.CORE_SKIN_COVER2).getAbsolutePath();
            case KIND_BG_GAME:
                return new File(skin, Constants.CORE_SKIN_BG).getAbsolutePath();
            case KIND_BG_MENU:
                return new File(skin, Constants.CORE_SKIN_BG_MENU).getAbsolutePath();
            case KIND_BG_DECK:
                return new File(skin, Constants.CORE_SKIN_BG_DECK).getAbsolutePath();
            default:
                return null;
        }
    }

    protected ImageView imageViewOfKind(int kind) {
        switch (kind) {
            case KIND_AVATAR_ME:
                return imgAvatarMe;
            case KIND_AVATAR_OPPONENT:
                return imgAvatarOpponent;
            case KIND_COVER1:
                return imgCover1;
            case KIND_COVER2:
                return imgCover2;
            case KIND_BG_GAME:
                return imgBgGame;
            case KIND_BG_MENU:
                return imgBgMenu;
            case KIND_BG_DECK:
                return imgBgDeck;
            default:
                return null;
        }
    }

    protected void openImagePicker(int kind) {
        // 「请选择一张图片」对话框只列应用私有目录（avatars/covers/bgs）里已存的图片，
        // 打开它本身不需要存储权限；权限改到对话框左上角第一个「打开本地文件/相册」
        // 按钮点击时再申请（见 DialogloadImages 的相册入口）
        doOpenImagePicker(kind);
    }

    private void doOpenImagePicker(int kind) {
        String imagePath;
        int[] size;
        switch (kind) {
            case KIND_AVATAR_ME:
            case KIND_AVATAR_OPPONENT:
                imagePath = mSettings.getAvatarPath();
                size = CORE_SKIN_AVATAR_SIZE;
                break;
            case KIND_COVER1:
            case KIND_COVER2:
                imagePath = mSettings.getCoverPath();
                size = CORE_SKIN_CARD_COVER_SIZE;
                break;
            default:
                imagePath = mSettings.getBgPath();
                size = CORE_SKIN_BG_SIZE;
                break;
        }
        DialogloadImages(imageViewOfKind(kind), imagePath, size, outFileOfKind(kind), kind);
    }

    protected void DialogloadImages(ImageView imageView, String imagePath, int[] itemWidth_itemHeight, String outFile, int kind) {
        final DialogPlus dlg = new DialogPlus(getContext());
        dlg.setContentView(R.layout.dialog_image_select);
        dlg.setTitle(R.string.dialog_select_image);
        dlg.show();
        GridView vImgSel = dlg.bind(R.id.gridView);
        ArrayList<ImageItem> items = new ArrayList<>();
        // 先添加相册选择item，保证对话框即时弹出
        items.add(new ImageItem("album_item", true));

        // 设置适配器
        DialogImageAdapter dialogImageAdapter = new DialogImageAdapter(dlg, getContext(), imageView, items, itemWidth_itemHeight, outFile,
                (srcPath, outFilePath, width, height) -> {
                    if (srcPath != null) {
                        // 本目录已有的图：直接进裁剪页，与相册选图走完全同一条链
                        cropLocalImage(srcPath, outFilePath, width, height, kind);
                        return;
                    }
                    // 左上角第一个「打开相册」：走系统图片选择器，由系统进程读相册，本应用不需要
                    // 任何存储/媒体权限——旧实现用 ImageSelector 库自己扫 MediaStore，在 Android 13+
                    // 上只会卡在“请打开存储权限”上
                    pickSystemImage(outFilePath, width, height, kind);
                });
        vImgSel.setAdapter(dialogImageAdapter);

        // 本地图片过多时，目录扫描(listFiles)会阻塞主线程导致弹窗卡顿，改到后台线程执行，扫描完再回填
        final ArrayList<ImageItem> scanned = new ArrayList<>();
        VUiKit.defer().when(() -> {
            File directory = new File(imagePath);
            if (directory.isDirectory()) {
                File[] files = directory.listFiles();
                if (files != null) {
                    for (File file : files) {
                        String name = file.getName();
                        if (file.isFile() && (name.endsWith(".jpg") || name.endsWith(".png"))) {
                            scanned.add(new ImageItem(file.getAbsolutePath(), false));
                        }
                    }
                }
            }
        }).done((re) -> dialogImageAdapter.addItems(scanned));
    }

    // ==================== 文件/图片选择（原PreferenceFragmentPlus逻辑） ====================

    protected void showFileChooser(int purpose, String type, String defPath, String title) {
        // 自带文件浏览器可能要翻公共目录：权限表按「设备 + 包 targetSdk」分流，
        // 分区存储真生效时不再申请拿不到授权的存储权限
        Runnable action = () -> doShowFileChooser(purpose, type, defPath, title);
        if (activity != null) {
            activity.runWithPermissions(action, BaseActivity.sharedStoragePermissions(activity));
        } else {
            action.run();
        }
    }

    private void doShowFileChooser(int purpose, String type, String defPath, String title) {
        mFileChoosePurpose = purpose;
        Intent intent = FileActivity.getIntent(getActivity(), title, type, defPath, false, FileOpenType.SelectFile);
        startActivityForResult(intent, REQUEST_CHOOSE_FILE);
    }

    protected void showFolderChooser(String defPath, String title) {
        // 与选文件同一套分流（选目录同样可能翻到公共目录）
        Runnable action = () -> doShowFolderChooser(defPath, title);
        if (activity != null) {
            activity.runWithPermissions(action, BaseActivity.sharedStoragePermissions(activity));
        } else {
            action.run();
        }
    }

    private void doShowFolderChooser(String defPath, String title) {
        mFileChoosePurpose = -1;
        Intent intent = FileActivity.getIntent(getActivity(), title, null, defPath, false, FileOpenType.SelectFolder);
        startActivityForResult(intent, REQUEST_CHOOSE_FOLDER);
    }

    /**
     * 用本目录已有的图进裁剪页：与相册选图共用 {@link ImageCropActivity} 这一套裁剪与落盘，
     * 避免“一个裁、一个不裁”导致尺寸不一致。
     */
    protected void cropLocalImage(String srcPath, String outFile, int width, int height, int kind) {
        mCurImageInfo = new CurImageInfo();
        mCurImageInfo.mOutFile = outFile;
        mCurImageInfo.width = width;
        mCurImageInfo.height = height;
        mPendingPurpose = kind;
        startCropForResult(srcPath);
    }

    /** 拉起裁剪页；前提是 mCurImageInfo/mPendingPurpose 已设好，输出参数都从那里取 */
    private void startCropForResult(String srcPath) {
        Context ctx = getContext();
        CurImageInfo info = mCurImageInfo;
        if (ctx == null || info == null) {
            clearPendingImage();
            return;
        }
        try {
            startActivityForResult(ImageCropActivity.getIntent(ctx, srcPath, info.mOutFile,
                    info.width, info.height), REQUEST_CUT_IMG);
        } catch (Exception e) {
            LogUtil.w(Constants.TAG, "打不开裁剪页：" + e);
            clearPendingImage();
            YGOUtil.show(R.string.image_pick_failed);
        }
    }

    /**
     * 打开系统图片选择器：Android 13+ 用 Photo Picker（{@code ACTION_PICK_IMAGES}），拿不起来时
     * 依次回退到 {@code ACTION_GET_CONTENT} 与 {@code ACTION_PICK}。
     *
     * <p>这三条路都不需要任何运行时权限：相册由系统进程展示，返回的 content uri 自带读授权。
     * 拿回来后先拷成缓存文件，再交给 {@link ImageCropActivity} 让用户框选并裁成目标尺寸
     * （旧实现的相册与裁剪都靠 ImageSelector 库，那条链路在 Android 13+ 上权限模型已不适用）。
     */
    protected void pickSystemImage(String outFile, int width, int height, int kind) {
        mCurImageInfo = new CurImageInfo();
        mCurImageInfo.mOutFile = outFile;
        mCurImageInfo.width = width;
        mCurImageInfo.height = height;
        mPendingPurpose = kind;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && startImagePicker(new Intent(MediaStore.ACTION_PICK_IMAGES))) {
            return;
        }
        if (startImagePicker(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*"))) {
            return;
        }
        // 来头不明或没有 SAF 组件的设备：试最老牌的图库 PICK（从 API 早期就普遍可用）
        if (startImagePicker(new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI))) {
            return;
        }
        // 三种都起不来（精简 ROM）：复位待处理状态并提示，不要把用户留在空结果上
        LogUtil.w(Constants.TAG, "系统图片选择器均不可用");
        clearPendingImage();
        YGOUtil.show(R.string.image_pick_failed);
    }

    /** 拉起一个系统选择器；设备上没有对应组件时返回 false，由调用方换下一种 */
    private boolean startImagePicker(Intent intent) {
        try {
            startActivityForResult(intent, REQUEST_CHOOSE_IMG);
            return true;
        } catch (Exception e) {
            LogUtil.w(Constants.TAG, "这种图片选择方式不可用：" + e);
            return false;
        }
    }

    /** 选图→裁剪→落盘整条链的待处理状态；任一环节取消或失败都要清掉，否则会回填到错误的预览位 */
    private void clearPendingImage() {
        mCurImageInfo = null;
        mPendingPurpose = -1;
    }

    /** 选择器的结果 uri：单选在 getData()，个别实现把它放在 clipData 里 */
    private static Uri pickedImageUri(Intent data) {
        ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            Uri first = clip.getItemAt(0).getUri();
            if (first != null) {
                return first;
            }
        }
        return data.getData();
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CHOOSE_IMG) {
            final CurImageInfo info = mCurImageInfo;
            final Context ctx = getContext();
            final Uri picked = resultCode == Activity.RESULT_OK && data != null ? pickedImageUri(data) : null;
            if (picked == null || info == null || ctx == null) {
                // 用户取消或页面已detach：只清状态，不报错
                clearPendingImage();
                return;
            }
            // 系统选择器的 uri 读权只覆盖本次结果，先后台拷成缓存文件再交给裁剪页
            final File cache = new File(ctx.getCacheDir(), "crop_src.tmp");
            final boolean[] copied = new boolean[1];
            VUiKit.defer().when(() -> {
                copied[0] = FileUtils.copyUriToFile(ctx, picked, cache);
            }).done((rs) -> {
                if (!copied[0]) {
                    clearPendingImage();
                    YGOUtil.show(R.string.image_pick_failed);
                    return;
                }
                startCropForResult(cache.getAbsolutePath());
            }).fail((e) -> {
                clearPendingImage();
                YGOUtil.show(R.string.image_pick_failed);
            });
            return;
        } else if (requestCode == REQUEST_CUT_IMG) {
            // 裁剪页自己写好了目标文件，这里只负责回填预览；取消则什么都不改
            final int kind = mPendingPurpose;
            final boolean ok = resultCode == Activity.RESULT_OK;
            clearPendingImage();
            if (ok) {
                refreshPreviewByKind(kind);
            }
        } else if (requestCode == REQUEST_CHOOSE_FILE) {
            //选择文件
            if (data != null) {
                Uri uri = data.getData();
                if (uri != null) {
                    File file = new File(uri.getPath());
                    if (file.exists()) {
                        onChooseFileOk(file.getAbsolutePath());
                        return;
                    }
                }
            }
            mFileChoosePurpose = -1;
        } else if (requestCode == REQUEST_CHOOSE_FOLDER) {
            //选择文件夹
            if (data != null) {
                Uri uri = data.getData();
                if (uri != null) {
                    File file = new File(uri.getPath());
                    if (file.exists()) {
                        onChooseFolderOk(file.getAbsolutePath());
                        return;
                    }
                }
            }
            mFileChoosePurpose = -1;
        }
    }

    protected void onChooseFileOk(String file) {
        // 自定义字体入口已删除：PREF_GAME_FONT 不再写入，getFontPath() 固定返回 asset 内 ygo.ttf
        mFileChoosePurpose = -1;
    }

    protected void onChooseFolderOk(String folder) {
        //预留：游戏资源目录选择（当前界面无入口，与原注释掉的PREF_GAME_PATH项一致）
        mFileChoosePurpose = -1;
    }
    protected void setPendlumScale(boolean ok) {
        if (Constants.DEBUG)
            Log.i("kk", "setPendlumScale " + ok);
        File dir = new File(mSettings.getResourcePath(), Constants.CORE_SKIN_PENDULUM_PATH);
        if (ok) {
            //rename
            Dialog dlg = DialogPlus.show(getContext(), null, getString(R.string.coping_pendulum_image));
            VUiKit.defer().when(() -> {
                try {
                    IOUtils.createFolder(dir);
                    IOUtils.copyFilesFromAssets(getContext(), getDatapath(Constants.CORE_SKIN_PENDULUM_PATH),
                            dir.getAbsolutePath(), false);
                } catch (IOException e) {
                }
            }).done((re) -> {
                dlg.dismiss();
            });
        } else {
            IOUtils.delete(dir);
        }
    }
    protected void arrangeCodeList(String code) {
        BufferedReader br = new BufferedReader(new StringReader(code));
        try {
            String line;
            while ((line = br.readLine()) != null) {
                String[] words = line.trim().split("[ ]+");
                activity.pre_code_list.add(Integer.valueOf(words[0]));
                activity.released_code_list.add(Integer.valueOf(words[1]));

            }
        } catch (Exception e) {
            Log.e(Constants.TAG, e + "");
        } finally {
            PreReleaseCodes.setOnline(HomeActivity.pre_code_list, HomeActivity.released_code_list);
        }
    }
    // 添加隐私政策回调接口
    public interface PrivacyPolicyCallback {
        void onPrivacyPolicyResult(boolean agreed);
    }

    // 添加事件监听类
    public static class PrivacyPolicyAgreedEvent {
        public boolean agreed;

        public PrivacyPolicyAgreedEvent(boolean agreed) {
            this.agreed = agreed;
        }
    }
}
