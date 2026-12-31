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
import static cn.garymb.ygomobile.Constants.PREF_LOCK_PORTRAIT;
import static cn.garymb.ygomobile.Constants.PREF_LOCK_SCREEN;
import static cn.garymb.ygomobile.Constants.PREF_OPENGL_VERSION;
import static cn.garymb.ygomobile.Constants.PREF_PENDULUM_SCALE;
import static cn.garymb.ygomobile.Constants.PREF_READ_EX;
import static cn.garymb.ygomobile.Constants.PREF_START_SERVICEDUELASSISTANT;
import static cn.garymb.ygomobile.Constants.PREF_WINDOW_TOP_BOTTOM;
import static cn.garymb.ygomobile.Constants.REQUEST_CHOOSE_FILE;
import static cn.garymb.ygomobile.Constants.REQUEST_CHOOSE_FOLDER;
import static cn.garymb.ygomobile.Constants.REQUEST_CHOOSE_IMG;
import static cn.garymb.ygomobile.Constants.URL_BILIBILI_DYNAMIC;
import static cn.garymb.ygomobile.Constants.URL_HOME_VERSION;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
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
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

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
import cn.garymb.ygomobile.bean.events.NativeGameModeChangedEvent;
import cn.garymb.ygomobile.adapter.DialogImageAdapter;
import cn.garymb.ygomobile.base.BaseFragemnt;
import cn.garymb.ygomobile.bean.ImageItem;
import cn.garymb.ygomobile.bean.events.ExCardEvent;
import cn.garymb.ygomobile.lite.BuildConfig;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.ui.adapters.SimpleListAdapter;
import cn.garymb.ygomobile.ui.file.FileActivity;
import cn.garymb.ygomobile.ui.file.FileOpenType;
import cn.garymb.ygomobile.ui.home.AppSelfUpdate;
import cn.garymb.ygomobile.ui.home.AppSelfUpdateDialog;
import cn.garymb.ygomobile.ui.home.AppSelfUpdateService;
import cn.garymb.ygomobile.ui.home.HomeActivity;
import cn.garymb.ygomobile.ui.plus.DialogPlus;
import cn.garymb.ygomobile.utils.FileUtils;
import cn.garymb.ygomobile.utils.OkhttpUtil;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import cn.garymb.ygomobile.utils.ServerUtil;
import cn.garymb.ygomobile.utils.SharedPreferenceUtil;
import cn.garymb.ygomobile.utils.SystemUtils;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.hutool.core.util.StrUtil;
import ocgcore.DataManager;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;


/**
 * Public entry of the split inheritance chain (SettingFragmentBase <- this).
 * Keeps the original class name and public API: view creation/wiring,
 * click & switch event handling, delete-expansion dialog, OpenGL/screen
 * padding dialogs, the version upgrade check subsystem (handler,
 * checkUpgrade, parseVersionJson, showBilibiliDialog), QQ group join
 * and the fragment lifecycle callbacks.
 */
public class SettingFragment extends SettingFragmentBase implements View.OnClickListener {

    public SettingFragment() {

    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        super.onCreateView(inflater, container, savedInstanceState);
        View view;
        if (isHorizontal)
            view = inflater.inflate(R.layout.fragment_settings_grid_horizontal, container, false);
        else
            view = inflater.inflate(R.layout.fragment_settings_grid, container, false);
        rootView = view;
        activity = (HomeActivity) getActivity();
        mSettings = AppsSettings.get();
        mSharedPreferences = mSettings.getSharedPreferences();
        if (!EventBus.getDefault().isRegistered(this)) {
            EventBus.getDefault().register(this);
        }
        initViews(view);
        syncUiState();
        refreshSkinPreviews();
        mSharedPreferences.registerOnSharedPreferenceChangeListener(selfUpdatePrefListener);
        return view;
    }

    protected void initViews(View view) {
        //宫格按钮
        view.findViewById(R.id.cell_check_update).setOnClickListener(this);
        // 自定义字体入口已删除：native 与 Java 均固定直读 APK assets 里的 data/fonts/ygo.ttf
        view.findViewById(R.id.cell_change_log).setOnClickListener(this);
        view.findViewById(R.id.cell_join_qq).setOnClickListener(this);
        view.findViewById(R.id.cell_bilibili).setOnClickListener(this);
        view.findViewById(R.id.cell_opengl).setOnClickListener(this);
        view.findViewById(R.id.cell_screen_padding).setOnClickListener(this);
        view.findViewById(R.id.cell_delete_ex).setOnClickListener(this);
        view.findViewById(R.id.cell_privacy_policy).setOnClickListener(this);
        tvVersionInfo = view.findViewById(R.id.tv_version_info);
        tvOpenGLValue = view.findViewById(R.id.tv_opengl_value);
        tvPaddingValue = view.findViewById(R.id.tv_padding_value);

        //皮肤图片预览
        imgAvatarMe = view.findViewById(R.id.img_avatar_me);
        imgAvatarOpponent = view.findViewById(R.id.img_avatar_opponent);
        imgCover1 = view.findViewById(R.id.img_cover1);
        imgCover2 = view.findViewById(R.id.img_cover2);
        imgBgGame = view.findViewById(R.id.img_bg_game);
        imgBgMenu = view.findViewById(R.id.img_bg_menu);
        imgBgDeck = view.findViewById(R.id.img_bg_deck);
        imgAvatarMe.setOnClickListener(this);
        imgAvatarOpponent.setOnClickListener(this);
        imgCover1.setOnClickListener(this);
        imgCover2.setOnClickListener(this);
        imgBgGame.setOnClickListener(this);
        imgBgMenu.setOnClickListener(this);
        imgBgDeck.setOnClickListener(this);

        //原始比例示意图（点击切换）
        imgScaleOriginal = view.findViewById(R.id.img_scale_original);
        imgScaleFull = view.findViewById(R.id.img_scale_full);
        imgScaleOriginal.setOnClickListener(this);
        imgScaleFull.setOnClickListener(this);

        //开关
        swReadEx = view.findViewById(R.id.switch_read_ex);
        swDuelAssistant = view.findViewById(R.id.switch_duel_assistant);
        swImmersive = view.findViewById(R.id.switch_immersive);
        swLockScreen = view.findViewById(R.id.switch_lock_screen);
        swAntiAlias = view.findViewById(R.id.switch_font_antialias);
        swPendulum = view.findViewById(R.id.switch_pendulum);
        swNativeGame = view.findViewById(R.id.switch_native_game);
        swSelfUpdate = view.findViewById(R.id.switch_self_update);
        llYgoproJniSettings = view.findViewById(R.id.ll_ygopro_jni_settings);
        swReadEx.setOnCheckedChangeListener(this::onSwitchChanged);
        swDuelAssistant.setOnCheckedChangeListener(this::onSwitchChanged);
        swImmersive.setOnCheckedChangeListener(this::onSwitchChanged);
        swLockScreen.setOnCheckedChangeListener(this::onSwitchChanged);
        swAntiAlias.setOnCheckedChangeListener(this::onSwitchChanged);
        swPendulum.setOnCheckedChangeListener(this::onSwitchChanged);
        swNativeGame.setOnCheckedChangeListener(this::onSwitchChanged);
        swSelfUpdate.setOnCheckedChangeListener(this::onSwitchChanged);

        //游戏图片质量：高/低两个按钮切换
        btnQualityLow = view.findViewById(R.id.btn_quality_low);
        btnQualityHigh = view.findViewById(R.id.btn_quality_high);
        btnQualityLow.setOnClickListener(this);
        btnQualityHigh.setOnClickListener(this);

        //语言圆形单选
        int[] langIds = new int[]{R.id.lang_0, R.id.lang_1, R.id.lang_2, R.id.lang_3, R.id.lang_4, R.id.lang_5};
        for (int i = 0; i < langIds.length; i++) {
            langViews[i] = view.findViewById(langIds[i]);
            final int code = i;
            langViews[i].setOnClickListener(v -> changeDataLanguage(code));
        }
    }
    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.cell_check_update) {
            FailedCount = 0;
            checkUpgrade(URL_HOME_VERSION);
        } else if (id == R.id.cell_change_log) {
            new DialogPlus(getContext())
                    .setTitleText(getString(R.string.settings_about_change_log))
                    .loadUrl("file:///android_asset/changelog.html", Color.TRANSPARENT)
                    .show();
        } else if (id == R.id.cell_join_qq) {
            String groupkey = "7yPZyvF3VmNgZe3Lt6Ai9WlQOCFyhChS";
            joinQQGroup(groupkey);
        } else if (id == R.id.cell_bilibili) {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setData(Uri.parse(URL_BILIBILI_DYNAMIC));
            startActivity(intent);
        } else if (id == R.id.cell_opengl) {
            showOpenGLDialog();
        } else if (id == R.id.cell_screen_padding) {
            showScreenPaddingDialog();
        } else if (id == R.id.cell_privacy_policy) {
            // 为隐私政策条目点击也设置回调处理
            PrivacyPolicyCallback policyCallback = new PrivacyPolicyCallback() {
                @Override
                public void onPrivacyPolicyResult(boolean agreed) {
                    if (agreed) {
                        // 用户同意隐私政策时，自动勾选服务决斗助手
                        setSwitchChecked(swDuelAssistant, true);
                    } else {
                        // 用户拒绝隐私政策时的特殊处理
                        handlePrivacyPolicyRejected();
                    }
                }
            };
            activity.showPrivacyPolicyDialogWithCallback(policyCallback);
        } else if (id == R.id.img_avatar_me) {
            openImagePicker(KIND_AVATAR_ME);
        } else if (id == R.id.img_avatar_opponent) {
            openImagePicker(KIND_AVATAR_OPPONENT);
        } else if (id == R.id.img_cover1) {
            openImagePicker(KIND_COVER1);
        } else if (id == R.id.img_cover2) {
            openImagePicker(KIND_COVER2);
        } else if (id == R.id.img_bg_game) {
            openImagePicker(KIND_BG_GAME);
        } else if (id == R.id.img_bg_menu) {
            openImagePicker(KIND_BG_MENU);
        } else if (id == R.id.img_bg_deck) {
            openImagePicker(KIND_BG_DECK);
        } else if (id == R.id.img_scale_original) {
            setKeepScale(true);
        } else if (id == R.id.img_scale_full) {
            setKeepScale(false);
        } else if (id == R.id.btn_quality_low) {
            setCardQuality(false);
        } else if (id == R.id.btn_quality_high) {
            setCardQuality(true);
        } else if (id == R.id.cell_delete_ex) {
            showDeleteExpDialog();
        }
    }

    /**
     * 统一开关处理，写入与旧CheckBoxPreference完全相同的键与类型
     */
    public void onSwitchChanged(CompoundButton button, boolean checked) {
        if (updatingUi) return;
        int id = button.getId();
        if (id == R.id.switch_read_ex) {
            putPrefBool(PREF_READ_EX, checked);
            ImageLoader.notifyCardImageResourcesChanged();
            //设置使用额外卡库后后台重新加载卡片数据，避免在主线程全量重载六语言卡库
            DataManager.get().loadAsync(true);
            EventBus.getDefault().postSticky(new ExCardEvent(ExCardEvent.EventType.exCardPrefChange));
        } else if (id == R.id.switch_duel_assistant) {
            //开关决斗助手
            if (checked) {
                if (!SharedPreferenceUtil.isPrivacyPolicyAgreed()) {
                    // 设置回调来处理隐私政策结果
                    privacyPolicyCallback = new PrivacyPolicyCallback() {
                        @Override
                        public void onPrivacyPolicyResult(boolean agreed) {
                            if (agreed) {
                                // 用户同意隐私政策，自动勾选并启动服务
                                AppsSettings.get().setServiceDuelAssistant(true);
                                setSwitchChecked(swDuelAssistant, true);
                                getContext().startService(new Intent(getContext(), DuelAssistantService.class));
                            } else {
                                // 用户拒绝隐私政策，统一处理拒绝操作
                                handlePrivacyPolicyRejected();
                            }
                            privacyPolicyCallback = null; // 清除回调引用
                        }
                    };
                    activity.showPrivacyPolicyDialogWithCallback(privacyPolicyCallback);
                } else {
                    // 已经同意隐私政策，直接启动服务
                    putPrefBool(PREF_START_SERVICEDUELASSISTANT, true);
                    AppsSettings.get().setServiceDuelAssistant(true);
                    getContext().startService(new Intent(getContext(), DuelAssistantService.class));
                }
            } else {
                // 取消勾选，停止服务
                getContext().stopService(new Intent(getContext(), DuelAssistantService.class));
                AppsSettings.get().setServiceDuelAssistant(false);
            }
        } else if (id == R.id.switch_immersive) {
            mSettings.setImmerSiveMode(checked);
        } else if (id == R.id.switch_lock_screen) {
            // 游戏横屏锁定：与图片质量同行、随原生UI游戏模式隐藏；
            // 与游戏内设置弹窗的竖屏锁定互斥，开启横屏锁定时关闭竖屏锁定
            putPrefBool(PREF_LOCK_SCREEN, checked);
            if (checked) {
                putPrefBool(PREF_LOCK_PORTRAIT, false);
            }
        } else if (id == R.id.switch_font_antialias) {
            putPrefBool(PREF_FONT_ANTIALIAS, checked);
        } else if (id == R.id.switch_pendulum) {
            putPrefBool(PREF_PENDULUM_SCALE, checked);
            setPendlumScale(checked);
        } else if (id == R.id.switch_native_game) {
            if (!checked && AppsSettings.isForceNativeGameModeAbi()) {
                YGOUtil.show(R.string.native_game_mode_cannot_disable);
                setSwitchChecked(swNativeGame, true);
                return;
            }
			mSettings.setNativeGameMode(checked);
            updateJniSettingsVisibility();
			EventBus.getDefault().post(new NativeGameModeChangedEvent(checked));
        } else if (id == R.id.switch_self_update) {
            onSelfUpdateSwitched(checked);
        }
    }

    /**
     * 应用内更新开关：打开时需要"安装未知应用"授权，没授权就去系统设置开；回来时由首页
     * （{@link AppSelfUpdateDialog#onHomeResumed}）按授权结果打开开关或提示，本页在 onResume 里按偏好同步，
     * 去授权期间进程被结束过也一样。关掉时停止下载并删掉缓存的安装包，之后发现新版本照旧跳转浏览器。
     */
    private void onSelfUpdateSwitched(boolean checked) {
        if (!checked) {
            mSettings.setSelfUpdate(false);
            AppSelfUpdate.disable(getContext());
            //应用收不回系统里的授权：告诉用户可以去系统设置里关
            AppSelfUpdateDialog.showRevokeHint(getContext());
            return;
        }
        if (AppSelfUpdate.canInstall(getContext())) {
            mSettings.setSelfUpdate(true);
            AppSelfUpdateService.ensureChannel(getContext());
            return;
        }
        AppSelfUpdateDialog.askInstallPermission(getContext(), null, () -> setSwitchChecked(swSelfUpdate, false));
    }

    @Override
    public void onResume() {
        super.onResume();
        //去授权回来（首页的 onResume 已按授权结果改了偏好）或别处改了开关：按偏好同步
        setSwitchChecked(swSelfUpdate, mSettings.isSelfUpdate());
    }
    /**
     * 删除扩展卡包：弹窗列出已安装的ypk文件，长按对应名称删除（沿用原实现逻辑）
     */
    protected void showDeleteExpDialog() {
        File dir = mSettings.getExpansionsPath();
        File[] ypks = dir.listFiles();
        List<String> list = new ArrayList<>();
        if (ypks != null) {
            for (File file : ypks) {
                list.add(file.getName());
            }
        }
        SimpleListAdapter simpleListAdapter = new SimpleListAdapter(getContext());
        simpleListAdapter.set(list);
        final DialogPlus dialog = new DialogPlus(getContext());
        dialog.setTitle(R.string.ypk_delete);
        dialog.setContentView(R.layout.dialog_edit_and_list);
        EditText editText = dialog.bind(R.id.room_name);
        editText.setVisibility(View.GONE);//不显示输入框
        ListView listView = dialog.bind(R.id.room_list);
        listView.setAdapter(simpleListAdapter);
        listView.setOnItemLongClickListener((a, v, i, index) -> {
            /* 删除先行卡 */
            String name = simpleListAdapter.getItemById(index);
            int pos = simpleListAdapter.findItem(name);
            if (pos >= 0) {
                simpleListAdapter.remove(pos);
                simpleListAdapter.notifyDataSetChanged();
                FileUtils.delFile(mSettings.getExpansionsPath().getAbsolutePath() + "/" + name);
                ImageLoader.notifyCardImageResourcesChanged();
                DataManager.get().loadAsync(true);
                YGOUtil.show(getString(R.string.done), Toast.LENGTH_LONG);
                if (name.contains(Constants.officialExCardPackageName)) {//如果删除的是官方先行卡ypk，则更新其相关UI状态
                    SharedPreferenceUtil.setExpansionDataVer(null);//删除先行卡后，更新版本状态
                    ServerUtil.exCardState = ServerUtil.ExCardState.NEED_UPDATE;
                    EventBus.getDefault().postSticky(new ExCardEvent(ExCardEvent.EventType.exCardPackageChange));//删除后，通知UI做更新
                }
            }
            return true;
        });
        dialog.show();
    }
    // ==================== OpenGL / 屏幕边距 ====================

    protected void showOpenGLDialog() {
        String[] entries = getResources().getStringArray(R.array.opengl_version);
        String[] values = getResources().getStringArray(R.array.opengl_version_value);
        int current = mSettings.getOpenglVersion();
        new AlertDialog.Builder(getContext())
                .setTitle(R.string.settings_game_opengl)
                .setSingleChoiceItems(entries, current, (dlg, which) -> {
                    putPrefString(PREF_OPENGL_VERSION, values[which]);
                    syncUiState();
                    dlg.dismiss();
                })
                .setNegativeButton(R.string.Cancel, null)
                .show();
    }

    protected void showScreenPaddingDialog() {
        String[] entries = getResources().getStringArray(R.array.screen_top_bottom_desc);
        String[] values = getResources().getStringArray(R.array.screen_top_bottom_value);
        String padValue = mSharedPreferences.getString(PREF_WINDOW_TOP_BOTTOM, "" + Constants.DEF_PREF_WINDOW_TOP_BOTTOM);
        int current = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(padValue)) {
                current = i;
                break;
            }
        }
        new AlertDialog.Builder(getContext())
                .setTitle(R.string.settings_screen_padding)
                .setSingleChoiceItems(entries, current, (dlg, which) -> {
                    putPrefString(PREF_WINDOW_TOP_BOTTOM, values[which]);
                    syncUiState();
                    dlg.dismiss();
                })
                .setNegativeButton(R.string.Cancel, null)
                .show();
    }
    // ==================== 以下功能自旧实现平移 ====================

    @SuppressLint("HandlerLeak")
    Handler handler = new Handler() {
        @Override
        public void handleMessage(Message msg) {
            super.handleMessage(msg);
            switch (msg.what) {
                case TYPE_SETTING_GET_VERSION_OK:
                    parseVersionJson(msg.obj.toString());
                    break;
                case TYPE_SETTING_GET_VERSION_FAILED:
                    ++FailedCount;
                    if (FailedCount <= 2) {
                        checkUpgrade(URL_HOME_VERSION);
                    } else {
                        showBilibiliDialog();
                    }
                    break;
            }

        }
    };

    public boolean joinQQGroup(String key) {
        Intent intent = new Intent();
        intent.setData(Uri.parse("mqqopensdkapi://bizAgent/qm/qr?url=http%3A%2F%2Fqm.qq.com%2Fcgi-bin%2Fqm%2Fqr%3Ffrom%3Dapp%26p%3Dandroid%26k%3D" + key));
        // 此Flag可根据具体产品需要自定义，如设置，则在加群界面按返回，返回手Q主界面，不设置，按返回会返回到呼起产品界面    //intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent);
            return true;
        } catch (Exception e) {
            // 未安装手Q或安装的版本不支持
            return false;
        }
    }

    public void checkUpgrade(String url) {
        OkhttpUtil.get(url, new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                Message message = new Message();
                message.what = TYPE_SETTING_GET_VERSION_FAILED;
                message.obj = e;
                handler.sendMessage(message);
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                String json = response.body().string();
                Message message = new Message();
                message.what = TYPE_SETTING_GET_VERSION_OK;
                message.obj = json;
                handler.sendMessage(message);
            }
        });
    }
    protected void parseVersionJson(String jsonStr) {
        try {
            JSONObject json = new JSONObject(jsonStr);
            Version = json.optString("versionname").trim();
            HomeActivity.Update_time = json.optString("update_time");
            JSONArray downloadLink = json.optJSONArray("download_link");
            if (downloadLink != null && downloadLink.length() > 0) {
                Cache_link = downloadLink.optString(0);
            }
            JSONObject preReleaseCode = json.optJSONObject("pre_release_code");
            if (preReleaseCode != null && preReleaseCode.length() > 0) {
                StringBuilder sb = new StringBuilder();
                Iterator<String> keys = preReleaseCode.keys();
                while (keys.hasNext()) {
                    String preCode = keys.next();
                    sb.append(preCode).append(" ").append(preReleaseCode.optString(preCode)).append("\n");
                }
                activity.Cache_pre_release_code = sb.toString();
            } else if (PreReleaseCodes.ON && preReleaseCode != null) {
                // 在线对照表已清空：存在本机的条目也随之清除
                activity.Cache_pre_release_code = "";
                activity.pre_code_list.clear();
                activity.released_code_list.clear();
                PreReleaseCodes.setOnline(activity.pre_code_list, activity.released_code_list);
            }
            if (activity.Cache_pre_release_code != null && !activity.Cache_pre_release_code.isEmpty()) {
                activity.pre_code_list.clear();
                activity.released_code_list.clear();
                arrangeCodeList(activity.Cache_pre_release_code);
            }
            if (Version != null && !Version.isEmpty() && Cache_link != null && !Cache_link.isEmpty()
                    && StrUtil.compareVersion(Version, BuildConfig.VERSION_NAME) > 0) {
                AppSelfUpdateDialog.offer(getContext(), Version, Cache_link, json.optString("sha256"),
                        AppSelfUpdate.Incremental.fromVerCode(json));
            } else {
                AppSelfUpdate.pruneCache(getContext(), null);
                showBilibiliDialog();
            }
        } catch (JSONException e) {
            Log.e(Constants.TAG, "parse version json error: " + e);
            YGOUtil.show(R.string.Checking_Update_Failed);
        }
    }

    protected void showBilibiliDialog() {
        DialogPlus dialog = new DialogPlus(getContext());
        Intent intent = new Intent(Intent.ACTION_VIEW);
        dialog.setMessage(R.string.Already_Lastest);
        dialog.setLeftButtonText(R.string.Cancel);
        dialog.setLeftButtonListener((dlg, s) -> {
            dialog.dismiss();
        });
        dialog.setRightButtonText(R.string.OK);
        dialog.setRightButtonListener((dlg, s) -> {
            intent.setData(Uri.parse(URL_BILIBILI_DYNAMIC));
            startActivity(intent);
            dialog.dismiss();
        });
        dialog.show();
    }
    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPrivacyPolicyAgreed(PrivacyPolicyAgreedEvent event) {
        if (event.agreed) {
            // 更新开关的显示状态
            setSwitchChecked(swDuelAssistant, true);
        }
    }

    /**
     * 在本页"检查更新"弹出的对话框里点"应用内更新"会打开开关，而本页一直在前台、不经过 onResume：
     * 偏好一变就同步开关。须是字段（SharedPreferences 只弱引用监听器）。
     */
    private final SharedPreferences.OnSharedPreferenceChangeListener selfUpdatePrefListener = (prefs, key) -> {
        if (Constants.PREF_SELF_UPDATE.equals(key) && swSelfUpdate != null) {
            setSwitchChecked(swSelfUpdate, mSettings.isSelfUpdate());
        }
    };

    @Override
    public void onDestroyView() {
        if (mSharedPreferences != null) {
            mSharedPreferences.unregisterOnSharedPreferenceChangeListener(selfUpdatePrefListener);
        }
        if (EventBus.getDefault().isRegistered(this)) {
            EventBus.getDefault().unregister(this);
        }
        rootView = null;
        super.onDestroyView();
    }

    // ==================== BaseFragemnt 生命周期 ====================

    @Override
    public void onFirstUserVisible() {

    }

    @Override
    public void onUserVisible() {
        //页面重新可见时同步最新设置状态
        if (rootView != null) {
            syncUiState();
            refreshSkinPreviews();
        }
    }

    @Override
    public void onFirstUserInvisible() {

    }

    @Override
    public void onUserInvisible() {

    }

    @Override
    public void onBackHome() {

    }

    @Override
    public boolean onBackPressed() {
        return false;
    }
}
