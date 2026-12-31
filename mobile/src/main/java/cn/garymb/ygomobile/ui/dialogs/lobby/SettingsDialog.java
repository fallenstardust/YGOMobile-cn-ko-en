package cn.garymb.ygomobile.ui.dialogs.lobby;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.CheckBox;
import android.widget.ImageButton;
import android.widget.PopupWindow;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import com.google.android.material.tabs.TabLayout;

import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.adapters.SimpleSpinnerAdapter;
import cn.garymb.ygomobile.ui.adapters.SimpleSpinnerItem;

import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.YGOProActivity;
import ocgcore.DataManager;
import ocgcore.LimitManager;
import ocgcore.StringManager;
import ocgcore.data.LimitList;

public class SettingsDialog {

    private Context context;
    private PopupWindow popupWindow;
    private DraggablePopupHelper draggableHelper;

    public interface OnSettingsSaveListener {
        void onSettingsSaved();
    }

    public interface OnDismissListener {
        void onDismiss();
    }

    private OnSettingsSaveListener listener;
    private OnDismissListener dismissListener;

    public SettingsDialog(Context context, OnSettingsSaveListener listener) {
        this.context = context;
        this.listener = listener;
    }

    public SettingsDialog setOnDismissListener(OnDismissListener listener) {
        this.dismissListener = listener;
        if (popupWindow != null) {
            popupWindow.setOnDismissListener(this::notifyDismissed);
        }
        return this;
    }

    private void notifyDismissed() {
        if (dismissListener != null) {
            dismissListener.onDismiss();
        }
    }

    private void notifySettingsChanged() {
        if (listener != null) {
            listener.onSettingsSaved();
        }
    }

    //勾选变化时立即保存并立即生效
    private void bindInstantSave(AppsSettings appsSettings, CheckBox chk, String key) {
        chk.setOnCheckedChangeListener((buttonView, isChecked) -> {
            appsSettings.saveIntSettings(key, isChecked ? 1 : 0);
            // 交换按钮位置设置变化时，刷新所有已显示的 YesOrNoDialog
            if ("swapButtonPositions".equals(key)) {
                for (YesOrNoDialog dialog : YesOrNoDialog.snapshotShowingDialogs()) {
                    dialog.refreshSwapButtonPositions();
                }
            }
            notifySettingsChanged();
        });
    }

    /**
     * 保存游戏横/竖屏锁定（互斥、即时生效）：两个开关同读同写，避免互相关闭时
     * 回调顺序造成某一侧旧值残留；任一开关变化后按最终状态重新应用显示方向。
     * 方向入口与启动时一致（YGOProActivity.applyOrientationLock），无需重启。
     */
    private void saveOrientationLocks(AppsSettings appsSettings,
                                      CheckBox landscape, CheckBox portrait) {
        appsSettings.setLockSreenOrientation(landscape.isChecked());
        appsSettings.setLockPortraitOrientation(portrait.isChecked());
        if (context instanceof YGOProActivity) {
            ((YGOProActivity) context).applyOrientationLock();
        }
        notifySettingsChanged();
    }

    /** 设置页签专用页签视图：Material 1.12 的 TabView 会在测量时重套文本外观，
     *  tabTextAppearance 在自定义视图上不起作用，故显式应用 bot_duel_tab_layout，
     *  颜色仍随选中态切换白/grayDark2 */
    private TextView makeSettingsTabView(CharSequence label) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextAppearance(context, R.style.bot_duel_tab_layout);
        // 设置弹窗明显宽于人机页，复用 8sp 会偏小，统一提到 10sp（仍加粗、非全大写）
        tv.setTextSize(10f);
        tv.setGravity(Gravity.CENTER);
        int[][] states = new int[][]{{android.R.attr.state_selected}, new int[]{}};
        int[] colors = new int[]{YGOUtil.c(R.color.white), YGOUtil.c(R.color.grayDark2)};
        tv.setTextColor(new ColorStateList(states, colors));
        return tv;
    }

    public void show(View anchorView) {
        AppsSettings appsSettings = AppsSettings.get();
        float density = context.getResources().getDisplayMetrics().density;
        View rootLayout = LayoutInflater.from(context).inflate(R.layout.popup_window_settings, null);

        // 基础尺寸与 SingleModeDialog 等同类弹窗一致（420dp × 280dp）；
        // 选项拆成两页后每页最多 6 行，不再需要专用加高
        int popupWidth = (int) (Constants.DIALOG_POPUP_WIDTH_DP * density);
        int popupHeight = (int) (Constants.DIALOG_POPUP_HEIGHT_DP * density);

        // 横屏时，根据 Activity 的实际宽度的 2/3 来限制弹窗宽度；竖屏保持正方形样式
        final android.app.Activity act = context instanceof android.app.Activity
                ? (android.app.Activity) context : null;
        if (act != null && act.getWindow() != null && act.getWindow().getAttributes() != null) {
            DisplayMetrics screen = new DisplayMetrics();
            act.getWindowManager().getDefaultDisplay().getRealMetrics(screen);
            // 判断横屏还是竖屏
            boolean isLandscape = screen.widthPixels >= screen.heightPixels;
            if (isLandscape) {
                // 横屏：宽度取屏幕宽度的 2/3
                int maxWidth = (int) (screen.widthPixels * 0.66f);
                int[] fitted = DraggablePopupHelper.fitSizeToScreen(context, popupWidth, popupHeight);
                if (fitted[0] > maxWidth) {
                    // 按比例缩小高度
                    float ratio = (float) maxWidth / fitted[0];
                    fitted[0] = maxWidth;
                    fitted[1] = (int) (fitted[1] * ratio);
                }
                popupWidth = fitted[0];
                popupHeight = fitted[1];
            }
            // 竖屏：保持原有设计尺寸不变（已适配正方形，由 setupDraggablePopup 按屏宽重排）
        }

        StringManager stringManager = DataManager.get().getStringManager();

        // 顶部两页签：辅助功能（系统串 1298）/ 系统设定（系统串 1273），
        // 下方 FrameLayout 在两套双列内容间整页切换
        TabLayout tabLayout = rootLayout.findViewById(R.id.tab_layout_settings);
        View pageAux = rootLayout.findViewById(R.id.page_settings_aux);
        View pageSystem = rootLayout.findViewById(R.id.page_settings_system);
        String auxTitle = stringManager.getSystemString(1298, "辅助功能");
        String systemTitle = stringManager.getSystemString(1273, "系统设定");
        tabLayout.addTab(tabLayout.newTab().setText(auxTitle)
                .setCustomView(makeSettingsTabView(auxTitle)));
        tabLayout.addTab(tabLayout.newTab().setText(systemTitle)
                .setCustomView(makeSettingsTabView(systemTitle)));
        tabLayout.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                boolean system = tab.getPosition() == 1;
                pageAux.setVisibility(system ? View.GONE : View.VISIBLE);
                pageSystem.setVisibility(system ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });

        CheckBox chkMAutoPos = rootLayout.findViewById(R.id.chkMAutoPos);
        chkMAutoPos.setText(stringManager.getSystemString(1274, ""));
        CheckBox chkSTAutoPos = rootLayout.findViewById(R.id.chkSTAutoPos);
        chkSTAutoPos.setText(stringManager.getSystemString(1278, ""));
        CheckBox chkAskIdleCmd = rootLayout.findViewById(R.id.chkAskIdleCmd);
        // 不用 strings.conf 1268/1368：本机各语言包里 1368 是「分享录像」，1268 只有部分语言收录且含义不一，
        // 主阶段命令确认的文案一律走 app 资源（七份 strings.xml 同步），避免随外部卡表包漂移
        chkAskIdleCmd.setText(context.getString(R.string.ask_idle_cmd_label));
        CheckBox chkRandomPos = rootLayout.findViewById(R.id.chkRandomPos);
        chkRandomPos.setText(stringManager.getSystemString(1275, ""));
        // 单独灵摆刻度发动按钮：手卡灵摆怪兽的命令菜单把「刻度放置」拆成独立按钮（键 chkPendulumActivateBtn，
        // CmdMenuDialogBase 按同一键名读取），文案同样走 app 资源以免随外部卡表包漂移
        CheckBox chkPendulumActivateBtn = rootLayout.findViewById(R.id.chkPendulumActivateBtn);
        chkPendulumActivateBtn.setText(context.getString(R.string.settings_pendulum_activate_btn));
        CheckBox chkAutoChain = rootLayout.findViewById(R.id.chkAutoChain);
        chkAutoChain.setText(stringManager.getSystemString(1276, ""));
        CheckBox chkWaitChain = rootLayout.findViewById(R.id.chkWaitChain);
        chkWaitChain.setText(stringManager.getSystemString(1277, ""));
        CheckBox chkDefaultShowChain = rootLayout.findViewById(R.id.chkDefaultShowChain);
        chkDefaultShowChain.setText(stringManager.getSystemString(1354, ""));
        CheckBox chkHideNickName = rootLayout.findViewById(R.id.chkHideNickName);
        chkHideNickName.setText(stringManager.getSystemString(1289, ""));
        CheckBox chkDrawFieldSpell = rootLayout.findViewById(R.id.chkDrawFieldSpell);
        chkDrawFieldSpell.setText(stringManager.getSystemString(1283, ""));
        CheckBox chkQuickAnimation = rootLayout.findViewById(R.id.chkQuickAnimation);
        chkQuickAnimation.setText(stringManager.getSystemString(1299, ""));
        CheckBox chkDrawSingleChain = rootLayout.findViewById(R.id.chkDrawSingleChain);
        chkDrawSingleChain.setText(stringManager.getSystemString(1287, ""));
        CheckBox chkGenesysMode = rootLayout.findViewById(R.id.chkGenesysMode);
        chkGenesysMode.setText(stringManager.getSystemString(1698, ""));
        CheckBox chkBanList = rootLayout.findViewById(R.id.chkBanList);
        chkBanList.setText(stringManager.getSystemString(1288, ""));
        Spinner spinnerBanList = rootLayout.findViewById(R.id.spinner_banlist);
        CheckBox chkMuteSpectators = rootLayout.findViewById(R.id.chkMuteSpectators);
        chkMuteSpectators.setText(stringManager.getSystemString(1291, ""));
        CheckBox chkDisableChatting = rootLayout.findViewById(R.id.chkDisableChatting);
        chkDisableChatting.setText(stringManager.getSystemString(1290, ""));
        CheckBox chkSwapYesNoButtons = rootLayout.findViewById(R.id.chkSwapYesNoButtons);
        chkSwapYesNoButtons.setText(stringManager.getSystemString(1388, ""));
        CheckBox chkAutoSaveReplay = rootLayout.findViewById(R.id.chkAutoSaveReplay);
        chkAutoSaveReplay.setText(stringManager.getSystemString(1366, ""));
        CheckBox chkSwitchBGM = rootLayout.findViewById(R.id.chkSwitchBGM);
        chkSwitchBGM.setText(stringManager.getSystemString(1281, ""));
        CheckBox chkEnableSound = rootLayout.findViewById(R.id.chkEnableSound);
        chkEnableSound.setText(stringManager.getSystemString(1279, ""));
        SeekBar seekbarSound = rootLayout.findViewById(R.id.seekbar_sound);
        CheckBox chkEnableMusic = rootLayout.findViewById(R.id.chkEnableMusic);
        chkEnableMusic.setText(stringManager.getSystemString(1280, ""));
        SeekBar seekbarMusic = rootLayout.findViewById(R.id.seekbar_music);
        // 游戏方向锁定（第二页）：横/竖屏互斥开关，文案走 app 多语言资源
        CheckBox chkLockLandscape = rootLayout.findViewById(R.id.chkLockLandscape);
        chkLockLandscape.setText(R.string.settings_game_screen_orientation);
        CheckBox chkLockPortrait = rootLayout.findViewById(R.id.chkLockPortrait);
        chkLockPortrait.setText(R.string.settings_game_portrait_orientation);
        ImageButton btnCancel = rootLayout.findViewById(R.id.btn_cancel);

        // 交换正负按钮位置：Yes/No Dialog 左边显示"否"右边显示"是"
        String swapButtonText = stringManager.getSystemString(1388, "Swap Yes/No button positions");
        
        chkMAutoPos.setChecked(appsSettings.getIntSettings("chkMAutoPos", 0) == 1);
        chkSTAutoPos.setChecked(appsSettings.getIntSettings("chkSTAutoPos", 0) == 1);
        // 开关覆盖面由「仅盖放」拓宽到「召唤/盖放/灵摆发动」，键名随之改叫 chkAskIdleCmd；
        // 老键 chkAskMSet 仅作初值继承一次，内测里已勾过的用户不会被静默关掉
        chkAskIdleCmd.setChecked(appsSettings.getIntSettings("chkAskIdleCmd",
                appsSettings.getIntSettings("chkAskMSet", 0)) == 1);
        chkRandomPos.setChecked(appsSettings.getIntSettings("chkRandomPos", 0) == 1);
        chkPendulumActivateBtn.setChecked(appsSettings.getIntSettings("chkPendulumActivateBtn", 0) == 1);
        chkAutoChain.setChecked(appsSettings.getIntSettings("chkAutoChain", 0) == 1);
        chkWaitChain.setChecked(appsSettings.getIntSettings("chkWaitChain", 0) == 1);
        chkDefaultShowChain.setChecked(appsSettings.getIntSettings("chkDefaultShowChain", 0) == 1);
        chkHideNickName.setChecked(appsSettings.getIntSettings("chkHideNickName", 0) == 1);
        // 默认开启（对齐 gframe gameConf.draw_field_spell 默认值 1 与渲染侧默认显示）：旧默认 0 会让
        // 首装用户看到「未勾选但场地背景照常显示」，勾选/取消都无法关闭（用户反馈）
        chkDrawFieldSpell.setChecked(appsSettings.getIntSettings("chkDrawFieldSpell", 1) == 1);
        chkQuickAnimation.setChecked(appsSettings.getIntSettings("chkQuickAnimation", 0) == 1);
        chkDrawSingleChain.setChecked(appsSettings.getIntSettings("draw_single_chain", 0) == 1);
        chkGenesysMode.setChecked(appsSettings.getGenesysMode() == 1);
        chkMuteSpectators.setChecked(appsSettings.getIntSettings("chkMuteSpectators", 0) == 1);
        chkDisableChatting.setChecked(appsSettings.getIntSettings("chkDisableChatting", 0) == 1);
        chkSwapYesNoButtons.setChecked(appsSettings.getIntSettings("swapButtonPositions", 0) == 1);
        chkAutoSaveReplay.setChecked(appsSettings.getIntSettings("chkAutoSaveReplay", 0) == 1);
        chkSwitchBGM.setChecked(appsSettings.getIntSettings("chkSwitchBGM", 1) == 1);
        chkEnableSound.setChecked(appsSettings.getIntSettings("chkEnableSound", 1) == 1);
        seekbarSound.setProgress(appsSettings.getIntSettings("soundVolume", 50));
        chkEnableMusic.setChecked(appsSettings.getIntSettings("chkEnableMusic", 1) == 1);
        seekbarMusic.setProgress(appsSettings.getIntSettings("musicVolume", 50));
        chkLockLandscape.setChecked(appsSettings.isLockSreenOrientation());
        chkLockPortrait.setChecked(appsSettings.isLockPortraitOrientation());
        // 禁卡表开关按当前模式读取 use_lflist/use_genesys_lflist，默认值为 1
        chkBanList.setChecked(appsSettings.getIntSettings(
                appsSettings.getGenesysMode() == 1 ? "use_genesys_lflist" : "use_lflist", 1) == 1);

        // 勾选状态变化时立即保存
        bindInstantSave(appsSettings, chkMAutoPos, "chkMAutoPos");
        bindInstantSave(appsSettings, chkSTAutoPos, "chkSTAutoPos");
        bindInstantSave(appsSettings, chkAskIdleCmd, "chkAskIdleCmd");
        bindInstantSave(appsSettings, chkRandomPos, "chkRandomPos");
        bindInstantSave(appsSettings, chkPendulumActivateBtn, "chkPendulumActivateBtn");
        bindInstantSave(appsSettings, chkAutoChain, "chkAutoChain");
        bindInstantSave(appsSettings, chkWaitChain, "chkWaitChain");
        bindInstantSave(appsSettings, chkDefaultShowChain, "chkDefaultShowChain");
        bindInstantSave(appsSettings, chkHideNickName, "chkHideNickName");
        bindInstantSave(appsSettings, chkDrawFieldSpell, "chkDrawFieldSpell");
        bindInstantSave(appsSettings, chkQuickAnimation, "chkQuickAnimation");
        bindInstantSave(appsSettings, chkDrawSingleChain, "draw_single_chain");
        bindInstantSave(appsSettings, chkMuteSpectators, "chkMuteSpectators");
        bindInstantSave(appsSettings, chkDisableChatting, "chkDisableChatting");
        bindInstantSave(appsSettings, chkSwapYesNoButtons, "swapButtonPositions");
        bindInstantSave(appsSettings, chkAutoSaveReplay, "chkAutoSaveReplay");
        bindInstantSave(appsSettings, chkSwitchBGM, "chkSwitchBGM");
        bindInstantSave(appsSettings, chkEnableSound, "chkEnableSound");
        bindInstantSave(appsSettings, chkEnableMusic, "chkEnableMusic");
        seekbarSound.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                appsSettings.saveIntSettings("soundVolume", seekBar.getProgress());
                notifySettingsChanged();
            }
        });
        seekbarMusic.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                appsSettings.saveIntSettings("musicVolume", seekBar.getProgress());
                notifySettingsChanged();
            }
        });

        // 游戏横屏/竖屏锁定互斥：开启一个即自动关闭另一个（另一个复选框的监听回调
        // 会在 setChecked(false) 时同拍触发，saveOrientationLocks 按两个控件最终状态
        // 一次写入，互相关闭的顺序不会遗留旧值），并立即按新状态应用显示方向
        chkLockLandscape.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isChecked && chkLockPortrait.isChecked()) {
                chkLockPortrait.setChecked(false);
            }
            saveOrientationLocks(appsSettings, chkLockLandscape, chkLockPortrait);
        });
        chkLockPortrait.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isChecked && chkLockLandscape.isChecked()) {
                chkLockLandscape.setChecked(false);
            }
            saveOrientationLocks(appsSettings, chkLockLandscape, chkLockPortrait);
        });
        
        // 监听器注册完毕后再添加到布局容器中：swapButtonPositions 默认值 0（不互换）

        LimitManager limitManager = DataManager.get().getLimitManager();
        List<String> currentBanListNames = new ArrayList<>();
        boolean isGenesysMode = appsSettings.getGenesysMode() == 1;
        
        if (limitManager != null) {
            if (isGenesysMode) {
                currentBanListNames.addAll(limitManager.getGenesysLimitNames());
            } else {
                currentBanListNames.addAll(limitManager.getLimitNames());
            }
        }
        
        // 程序化 setAdapter/setSelection 也会异步回调 onItemSelected：记录预期选中下标，
        // 回调命中（或仍处于该次程序化选中未消费完）时不按“用户主动选表”写盘
        final int[] banListProgrammaticPos = {0};
        final boolean[] switchingBanListMode = {false};

        SimpleSpinnerAdapter banListAdapter = createBanListAdapter(currentBanListNames);
        spinnerBanList.setAdapter(banListAdapter);

        //初始化时只读取保存值，不写入
        boolean isBanListEnabled = chkBanList.isChecked();
        if (!isBanListEnabled) {
            int naIndex = currentBanListNames.indexOf("N/A");
            int target = naIndex >= 0 ? naIndex : 0;
            banListProgrammaticPos[0] = target;
            spinnerBanList.setSelection(target);
        } else {
            // 跟随最新时显示当前最新表名；手动固定时显示固定表名
            LimitList effective = limitManager != null ? limitManager.effectiveLimit(isGenesysMode) : null;
            String wantName = effective != null ? effective.getName() : null;
            int wantIndex = currentBanListNames.indexOf(wantName);
            banListProgrammaticPos[0] = wantIndex >= 0 ? wantIndex : 0;
            spinnerBanList.setSelection(banListProgrammaticPos[0]);
        }
        setBanListSpinnerColor(spinnerBanList, isBanListEnabled);

        final List<String>[] banListData = new List[]{currentBanListNames};
        final boolean[] isCurrentlyGenesys = new boolean[]{isGenesysMode};
        spinnerBanList.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                // 主线程 Looper 先进先出：此刻之前投递的程序化回调均已执行完，清掉残留标记即可
                banListProgrammaticPos[0] = -1;
            }
            return false;
        });

        chkGenesysMode.setOnCheckedChangeListener((buttonView, isChecked) -> {
            switchingBanListMode[0] = true;
            try {
                isCurrentlyGenesys[0] = isChecked;
                appsSettings.setGenesysMode(isChecked ? 1 : 0);

                List<String> newBanListNames = new ArrayList<>();
                if (limitManager != null) {
                    if (isChecked) {
                        newBanListNames.addAll(limitManager.getGenesysLimitNames());
                    } else {
                        newBanListNames.addAll(limitManager.getLimitNames());
                    }
                }

                banListData[0] = newBanListNames;
                SimpleSpinnerAdapter newAdapter = createBanListAdapter(newBanListNames);
                banListProgrammaticPos[0] = 0;
                spinnerBanList.setAdapter(newAdapter);

                //切换模式后按对应键重新读取禁卡表开关状态（对齐game.cpp两个独立开关）
                boolean banEnabled = appsSettings.getIntSettings(
                        isChecked ? "use_genesys_lflist" : "use_lflist", 1) == 1;
                if (chkBanList.isChecked() != banEnabled) {
                    //状态不同时通过setChecked触发chkBanList监听器完成spinner联动
                    chkBanList.setChecked(banEnabled);
                } else if (!banEnabled) {
                    int naIndex = newBanListNames.indexOf("N/A");
                    int target = naIndex >= 0 ? naIndex : 0;
                    banListProgrammaticPos[0] = target;
                    spinnerBanList.setSelection(target);
                    spinnerBanList.setEnabled(false);
                    setBanListSpinnerColor(spinnerBanList, false);
                } else {
                    LimitList effective = limitManager != null ? limitManager.effectiveLimit(isChecked) : null;
                    int newIndex = effective != null ? newBanListNames.indexOf(effective.getName()) : -1;
                    if (newIndex < 0) {
                        newIndex = 0;
                    }
                    banListProgrammaticPos[0] = newIndex;
                    spinnerBanList.setSelection(newIndex);
                    spinnerBanList.setEnabled(true);
                    setBanListSpinnerColor(spinnerBanList, true);
                }
            } finally {
                switchingBanListMode[0] = false;
            }
            notifySettingsChanged();
        });
        
        spinnerBanList.setEnabled(chkBanList.isChecked());
        chkBanList.setEnabled(true);

        chkBanList.setOnCheckedChangeListener((buttonView, isChecked) -> {
            //对齐game.cpp：按当前模式保存到use_lflist/use_genesys_lflist
            appsSettings.saveIntSettings(
                    isCurrentlyGenesys[0] ? "use_genesys_lflist" : "use_lflist", isChecked ? 1 : 0);
            spinnerBanList.setEnabled(isChecked);
            setBanListSpinnerColor(spinnerBanList, isChecked);
            if (!isChecked) {
                //仅显示N/A，不覆盖已保存的禁卡表名（对齐game.cpp关闭时不写last_limit_list_name）
                //但“关掉禁限”本身就是用户意图，必须单独记账：否则对端/下次解析会拿保存的
                //真实表名把禁限角标与限制规则又套回来（同 cardsearcher 选 N/A）
                appsSettings.setBanListChosenNa(isCurrentlyGenesys[0], true);
                int naIndex = banListData[0].indexOf("N/A");
                if (naIndex >= 0) {
                    banListProgrammaticPos[0] = naIndex;
                    spinnerBanList.setSelection(naIndex);
                }
            } else {
                //重新启用：手动固定过的恢复固定表；未锁定的恢复当前最新表，不拿残留旧表名当默认
                String savedLimit = isCurrentlyGenesys[0] ? appsSettings.getLastGenesysLimit() : appsSettings.getLastLimit();
                int targetIndex = -1;
                if (appsSettings.isLastLimitLocked(isCurrentlyGenesys[0])
                        && savedLimit != null && !"N/A".equals(savedLimit)) {
                    targetIndex = banListData[0].indexOf(savedLimit);
                }
                if (targetIndex < 0) {
                    for (int i = 0; i < banListData[0].size(); i++) {
                        if (!"N/A".equals(banListData[0].get(i))) {
                            targetIndex = i;
                            break;
                        }
                    }
                }
                if (targetIndex >= 0) {
                    banListProgrammaticPos[0] = targetIndex;
                    spinnerBanList.setSelection(targetIndex);
                    if (!switchingBanListMode[0]) {
                        appsSettings.setLastLimitByUser(banListData[0].get(targetIndex), isCurrentlyGenesys[0]);
                    }
                } else {
                    int naIndex = banListData[0].indexOf("N/A");
                    if (naIndex >= 0) {
                        banListProgrammaticPos[0] = naIndex;
                        spinnerBanList.setSelection(naIndex);
                    }
                }
            }
            notifySettingsChanged();
        });

        spinnerBanList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                boolean programmatic = switchingBanListMode[0] || banListProgrammaticPos[0] != -1;
                if (banListProgrammaticPos[0] != -1 && position == banListProgrammaticPos[0]) {
                    banListProgrammaticPos[0] = -1;
                }
                if (programmatic || !chkBanList.isChecked()) {
                    return;
                }
                Object item = parent.getItemAtPosition(position);
                String selectedLimit = (item instanceof SimpleSpinnerItem)
                        ? ((SimpleSpinnerItem) item).text : null;
                if (selectedLimit != null && !selectedLimit.isEmpty()) {
                    appsSettings.setLastLimitByUser(selectedLimit, isCurrentlyGenesys[0]);
                    notifySettingsChanged();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // 传设计尺寸给 setupDraggablePopup：由其按当前屏宽统一限宽，并在屏幕旋转后按新屏宽重新解算
        popupWindow = new PopupWindow(rootLayout, popupWidth, popupHeight, true);
        popupWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popupWindow.setOutsideTouchable(false);
        popupWindow.setFocusable(false);
        // 输入法弹出时让本弹窗窗口被压缩、内容随之上移露出输入框（ADJUST_NOTHING 会把键盘压在全屏弹窗
        // 后面导致无法输入，用户反馈）；键盘收起后由 DragFrameLayout.onSizeChanged 按区域重新解算 topMargin
        // 定位，使 dialog 回到原位，不再出现「顶起后冲出屏幕且不回位」。
        popupWindow.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popupWindow.setTouchInterceptor((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                return true;
            }
            return false;
        });
        popupWindow.setAnimationStyle(R.style.PopupCenterAnimation);
        popupWindow.setOnDismissListener(this::notifyDismissed);

        draggableHelper = new DraggablePopupHelper(context, "settings_dialog");
        // 竖屏交换宽高比为高大于宽（与横屏宽大于高对称），旋转自动恢复（与 SingleModeDialog 相同规格）
        draggableHelper.setupDraggablePopup(popupWindow, rootLayout, popupWidth, popupHeight, true);

        btnCancel.setOnClickListener(v -> {
            popupWindow.dismiss();
        });

        anchorView.setVisibility(View.GONE);
        // 竖屏：设置弹窗居中到 layout_game_right（下方 2/3 决斗场区域）而非整个 Activity（用户规格）
        DraggablePopupHelper.centerPopupInRegion(popupWindow,
                context instanceof YGOProActivity
                        ? ((YGOProActivity) context).findViewById(R.id.layout_game_right) : null);
        draggableHelper.showPopup(popupWindow, anchorView);
    }

    public void dismiss() {
        if (popupWindow != null && popupWindow.isShowing()) {
            popupWindow.dismiss();
        }
    }

    /** 弹窗当前是否正在显示（供设置按钮“显示中→再次点击隐藏”切换判定） */
    public boolean isShowing() {
        return popupWindow != null && popupWindow.isShowing();
    }

    private SimpleSpinnerAdapter createBanListAdapter(List<String> names) {
        SimpleSpinnerAdapter adapter = new SimpleSpinnerAdapter(context);
        adapter.setColor(Color.WHITE);
        adapter.setTextSize(9f);
        adapter.setDropDownBackgroundColor(YGOUtil.c(R.color.ygopro_list_background));
        List<SimpleSpinnerItem> items = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            items.add(new SimpleSpinnerItem(i, names.get(i)));
        }
        adapter.set(items);
        return adapter;
    }

    private void setBanListSpinnerColor(Spinner spinner, boolean enabled) {
        if (spinner.getAdapter() instanceof SimpleSpinnerAdapter) {
            SimpleSpinnerAdapter adapter = (SimpleSpinnerAdapter) spinner.getAdapter();
            adapter.setColor(enabled ? Color.WHITE : Color.GRAY);
            adapter.notifyDataSetChanged();
        }
    }
}
