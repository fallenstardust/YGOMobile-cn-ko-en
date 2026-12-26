package cn.garymb.ygomobile.ui.dialogs.replay;
import cn.garymb.ygomobile.ui.dialogs.common.EditTextDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputFilter;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.YGOProActivity;
import cn.garymb.ygomobile.core.IrrlichtBridge;
import cn.garymb.ygomobile.game.replay.ReplayPlayer;
import cn.garymb.ygomobile.game.replay.ReplayReader;
import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.activities.ShareFileActivity;
import cn.garymb.ygomobile.ui.adapters.SimpleListAdapter;
import cn.garymb.ygomobile.utils.DialogScale;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.SafeToast;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.Constants;
import ocgcore.DataManager;
import ocgcore.StringManager;

public class ReplayModeDialog {

    /**
     * 进入回放前选中的录像绝对路径：退出回放重新打开本界面时用于还原列表选中
     * （一次性消费：还原后置空，避免下次从主菜单进入时也预选中）
     */
    private static String lastSelectedReplayPath;

    private Context context;
    private PopupWindow popupWindow;
    private File selectedReplayFile;
    private int startTurn = 1;
    /**
     * 当前选中录像的总回合数（选录像时按消息流里的 MSG_NEW_TURN 条数数出）；
     * -1 = 数不出（旧格式无逐帧消息流），此时不做“起始回合超出”提示
     */
    private int replayTotalTurns = -1;
    /** ocgcore common.h 的 MSG_NEW_TURN（与 EngineMessage/ReplayMessageSlicer 同值） */
    private static final int MSG_NEW_TURN = 40;
    /**
     * 起始回合输入过滤：只放过数字（进而是正整数），非数字字符直接丢弃；位数与单行另由
     * 布局的 {@code android:maxLength}/{@code android:maxLines}/{@code android:digits} 卡住。
     */
    private static final InputFilter START_TURN_FILTER = (source, start, end, dest, dstart, dend) -> {
        StringBuilder kept = new StringBuilder();
        for (int i = start; i < end; i++) {
            char c = source.charAt(i);
            if (c >= '0' && c <= '9') kept.append(c);
        }
        if (kept.length() == end - start) return null;
        return kept.toString();
    };
    private File replayDir;
    private SimpleListAdapter replayAdapter;
    private DraggablePopupHelper draggableHelper;
    
    private Button btnShareReplay;
    private Button btnExtractDeck;
    private Button btnDeleteReplay;
    private Button btnLoadReplay;
    private Button btnRenameReplay;
    private Button btnExitReplay;
    private EditText etStartTurn;
    // 列表/信息栏字段化：reshow 复用实例时刷新文件列表需引用同一视图
    private ListView lvReplayListView;
    private TextView tvReplayInfoView;
    // 多选模式头行（空心圆/红勾 + 全选）
    private View llReplaySelectAll;
    private ImageView ivReplaySelectAll;

    public interface OnReplaySelectedListener {
        void onReplaySelected(String replayFilePath, int startTurn);
    }

    private OnReplaySelectedListener listener;

    public ReplayModeDialog(Context context, OnReplaySelectedListener listener) {
        this.context = context;
        this.listener = listener;
    }

    public void show(View anchorView, File replayDir) {
        this.replayDir = replayDir;
        View customView = LayoutInflater.from(DialogScale.wrap(context)).inflate(R.layout.popup_window_replay_mode, null);

        ListView lvReplayList = customView.findViewById(R.id.lv_replay_list);
        TextView tvReplayInfo = customView.findViewById(R.id.tv_replay_info);
        this.lvReplayListView = lvReplayList;
        this.tvReplayInfoView = tvReplayInfo;
        etStartTurn = customView.findViewById(R.id.et_start_turn);
        btnShareReplay = customView.findViewById(R.id.btn_share_replay);
        btnExtractDeck = customView.findViewById(R.id.btn_extract_deck);
        btnDeleteReplay = customView.findViewById(R.id.btn_delete_replay);
        btnLoadReplay = customView.findViewById(R.id.btn_load_replay);
        btnRenameReplay = customView.findViewById(R.id.btn_rename_replay);
        btnExitReplay = customView.findViewById(R.id.btn_exit_replay);
        llReplaySelectAll = customView.findViewById(R.id.ll_replay_select_all);
        ivReplaySelectAll = customView.findViewById(R.id.iv_replay_select_all);

        setupLabels(customView);

        replayAdapter = new SimpleListAdapter(context);
        // 多选选中项在名称前显示红色打勾
        replayAdapter.setMultiSelectCheckMark(true);
        refreshReplayList();
        lvReplayList.setAdapter(replayAdapter);
        llReplaySelectAll.setOnClickListener(v -> toggleSelectAll());

        float density = context.getResources().getDisplayMetrics().density;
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
            // 竖屏：保持原有设计尺寸不变（已适配正方形）
        }
        // 传设计尺寸给 setupDraggablePopup：由其按当前屏宽统一限宽，并在屏幕旋转后按新屏宽重新解算
        popupWindow = new PopupWindow(customView, popupWidth, popupHeight, true);
        popupWindow.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popupWindow.setOutsideTouchable(false);
        // 本窗含「播放起始于回合」输入框：PopupWindow 必须 focusable=true 才能拿到输入焦点并
        // 唤起输入法（旧写法显式 setFocusable(false) 覆盖了构造参数，点 EditText 永远弹不出键盘、
        // 文字也改不了，即用户反馈的“起始回合无法输入”）。返回键仍由 setupDraggablePopup 的
        // ignoreBackKey 处理，而该方法对含输入框的弹窗有意不置 not-focusable（否则无法输入）
        popupWindow.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popupWindow.setTouchInterceptor((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                return true;
            }
            return false;
        });
        popupWindow.setAnimationStyle(R.style.PopupCenterAnimation);

        draggableHelper = new DraggablePopupHelper(context, "replay_mode_dialog");
        // 竖屏宽铺满屏宽（与 Activity 同宽，按钮文字不被挤换行）并按高大于宽比例解算，转回横屏恢复（用户规格）
        draggableHelper.setupDraggablePopup(popupWindow, customView, popupWidth, popupHeight, true);
        // 用户规格：本 dialog 横竖屏均不可拖动（对齐 C++ 定位弹窗），其他 dialog 仍可拖动
        draggableHelper.setDragEnabled(popupWindow, false);

        // 初始状态下禁用所有按钮（除了退出按钮）和EditText
        refreshControls();

        lvReplayList.setOnItemClickListener((parent, view, position, id) -> {
            File[] files = getReplayFiles();
            if (files == null || position >= files.length) return;
            if (replayAdapter.isMultiSelectMode()) {
                // 多选模式：单击切换该项的选中状态
                replayAdapter.toggleSelection(position);
                onMultiSelectionChanged();
                return;
            }
            selectedReplayFile = files[position];
            replayAdapter.setSelectedPosition(position);
            updateReplayInfo(tvReplayInfo, selectedReplayFile);
            // 选中录像后启用控件
            refreshControls();
        });
        // 长按进入多选模式（长按项默认选中）
        lvReplayList.setOnItemLongClickListener((parent, view, position, id) -> {
            File[] files = getReplayFiles();
            if (files == null || position >= files.length) return true;
            if (!replayAdapter.isMultiSelectMode()) {
                enterMultiSelectMode(position);
            } else {
                replayAdapter.toggleSelection(position);
                onMultiSelectionChanged();
            }
            return true;
        });

        etStartTurn.setOnEditorActionListener((v, actionId, event) -> {
            applyStartTurnInput();
            return false;
        });
        // 逐字过滤 + 逐字同步：窗口不可获焦时只能靠 editorAction 落值，改为可获焦后输入
        // 即时生效，避免玩家改完直接点「载入录像」而 startTurn 还停在旧值
        etStartTurn.setFilters(new InputFilter[]{START_TURN_FILTER});

        btnShareReplay.setOnClickListener(v -> {
            if (replayAdapter.isMultiSelectMode()) {
                List<File> selected = getSelectedReplayFiles();
                if (selected.isEmpty()) {
                    SafeToast.show(context, "请先选择录像", Toast.LENGTH_SHORT);
                    return;
                }
                // 分享属本窗的完成动作：先退出多选恢复默认按钮态，再拉起分享
                exitMultiSelectMode();
                shareReplays(selected);
                return;
            }
            if (selectedReplayFile == null) {
                SafeToast.show(context, "请先选择录像", Toast.LENGTH_SHORT);
                return;
            }
            shareReplay(selectedReplayFile);
        });

        btnExtractDeck.setOnClickListener(v -> {
            if (selectedReplayFile == null) {
                SafeToast.show(context, "请先选择录像", Toast.LENGTH_SHORT);
                return;
            }
            extractDeck(selectedReplayFile);
        });

        btnDeleteReplay.setOnClickListener(v -> {
            if (replayAdapter.isMultiSelectMode()) {
                List<File> selected = getSelectedReplayFiles();
                if (!selected.isEmpty()) confirmDeleteReplays(selected);
                return;
            }
            if (selectedReplayFile == null) {
                SafeToast.show(context, "请先选择录像", Toast.LENGTH_SHORT);
                return;
            }
            confirmDeleteReplay(selectedReplayFile, lvReplayList);
        });

        btnLoadReplay.setOnClickListener(v -> {
            if (selectedReplayFile == null) {
                SafeToast.show(context, "请先选择录像", Toast.LENGTH_SHORT);
                return;
            }
            loadReplay(selectedReplayFile);
        });

        btnRenameReplay.setOnClickListener(v -> {
            if (selectedReplayFile == null) {
                SafeToast.show(context, "请先选择录像", Toast.LENGTH_SHORT);
                return;
            }
            showRenameDialog(selectedReplayFile, lvReplayList);
        });

        // 退出回放重新进入时还原上一次播放的录像选中状态（对应桌面版回放窗口关闭回到录像选择界面）
        restoreLastSelectedReplay(lvReplayList, tvReplayInfo);

        btnExitReplay.setOnClickListener(v -> popupWindow.dismiss());

        anchorView.setVisibility(View.GONE);
        draggableHelper.showPopup(popupWindow, anchorView);
    }

    /** 界面文字统一复用 gframe 既有系统字符串（对齐 game.cpp wReplay），XML 中的中文仅作兜底 */
    private void setupLabels(View root) {
        StringManager sm = DataManager.get().getStringManager();
        TextView tvInfoTitle = root.findViewById(R.id.tv_replay_info_title);
        if (tvInfoTitle != null) tvInfoTitle.setText(sm.getSystemString(1349, "录像信息："));
        TextView tvStartTurn = root.findViewById(R.id.tv_start_turn_label);
        if (tvStartTurn != null) tvStartTurn.setText(sm.getSystemString(1353, "播放起始于回合："));
        if (btnShareReplay != null) btnShareReplay.setText(sm.getSystemString(1368, "分享录像"));
        if (btnExtractDeck != null) btnExtractDeck.setText(sm.getSystemString(1369, "提取卡组"));
        if (btnDeleteReplay != null) btnDeleteReplay.setText(sm.getSystemString(1361, "删除录像"));
        if (btnLoadReplay != null) btnLoadReplay.setText(sm.getSystemString(1348, "载入录像"));
        if (btnRenameReplay != null) btnRenameReplay.setText(sm.getSystemString(1362, "重命名"));
        if (btnExitReplay != null) btnExitReplay.setText(sm.getSystemString(1347, "退出"));
    }

    /** 若存在退出回放前播放过的录像且文件仍在列表中，则还原其选中与信息展示 */
    private void restoreLastSelectedReplay(ListView lvReplayList, TextView tvReplayInfo) {
        if (lastSelectedReplayPath == null) {
            return;
        }
        String path = lastSelectedReplayPath;
        lastSelectedReplayPath = null;
        File[] files = getReplayFiles();
        if (files == null) {
            return;
        }
        for (int i = 0; i < files.length; i++) {
            if (path.equals(files[i].getAbsolutePath())) {
                selectedReplayFile = files[i];
                replayAdapter.setSelectedPosition(i);
                updateReplayInfo(tvReplayInfo, selectedReplayFile);
                refreshControls();
                lvReplayList.setSelection(i);
                break;
            }
        }
    }

    /**
     * 按当前选中态（单选/多选）统一刷新按钮与输入框可用性：
     * 多选时只留「分享录像」「删除录像」可用，其余（提取卡组/载入/重命名/起始回合）禁用。
     */
    private void refreshControls() {
        boolean multi = replayAdapter != null && replayAdapter.isMultiSelectMode();
        if (multi) {
            boolean any = !replayAdapter.getMultiSelectedPositions().isEmpty();
            setButtonEnabled(btnShareReplay, any);
            setButtonEnabled(btnDeleteReplay, any);
            setButtonEnabled(btnExtractDeck, false);
            setButtonEnabled(btnLoadReplay, false);
            setButtonEnabled(btnRenameReplay, false);
            setStartTurnEnabled(false);
            return;
        }
        boolean enabled = selectedReplayFile != null;
        setButtonEnabled(btnShareReplay, enabled);
        setButtonEnabled(btnDeleteReplay, enabled);
        setButtonEnabled(btnExtractDeck, enabled);
        setButtonEnabled(btnLoadReplay, enabled);
        setButtonEnabled(btnRenameReplay, enabled);
        setStartTurnEnabled(enabled);
    }

    private void setButtonEnabled(Button button, boolean enabled) {
        if (button == null) return;
        button.setEnabled(enabled);
        button.setTextColor(enabled ? YGOUtil.c(R.color.white) : YGOUtil.c(R.color.white_88));
    }

    private void setStartTurnEnabled(boolean enabled) {
        if (etStartTurn == null) return;
        etStartTurn.setEnabled(enabled);
        etStartTurn.setTextColor(enabled ? YGOUtil.c(R.color.white) : YGOUtil.c(R.color.white_88));
        etStartTurn.setHintTextColor(YGOUtil.c(R.color.white_88));
    }

    /**
     * 把输入框文本落回 {@link #startTurn}：空/非数字/小于 1 一律回到 1 并把文本同步回写，
     * 保证面板上看到的与实际起播用的是同一个值。
     */
    private void applyStartTurnInput() {
        if (etStartTurn == null) return;
        String text = etStartTurn.getText().toString().trim();
        int value = 1;
        try {
            if (!text.isEmpty()) value = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            value = 1;
        }
        if (value < 1) value = 1;
        startTurn = value;
        if (!String.valueOf(value).equals(text)) etStartTurn.setText(String.valueOf(value));
    }

    /**
     * 数出录像的总回合数：V2 逐帧消息流里每条 MSG_NEW_TURN 即一个回合（与
     * {@code ReplayPlayer.skipTurn} 按 MSG_NEW_TURN 递减快进同一口径）。无逐帧流（旧格式/
     * 引擎重跑）时返回 -1，调用方据此跳过超出判定。
     */
    private static int countReplayTurns(ReplayReader.ReplayData data) {
        if (data == null || data.msgFrames == null || data.msgFrames.isEmpty()) return -1;
        int turns = 0;
        for (byte[] frame : data.msgFrames) {
            if (frame != null && frame.length > 0 && (frame[0] & 0xFF) == MSG_NEW_TURN) turns++;
        }
        return turns > 0 ? turns : -1;
    }

    private File[] getReplayFiles() {
        if (replayDir == null || !replayDir.exists()) return null;
        File[] files = replayDir.listFiles((dir, name) -> name.endsWith(".yrp"));
        if (files != null) {
            Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        }
        return files;
    }

    private void refreshReplayList() {
        // 列表重建（删除/重命名后）：多选态一并退出
        resetMultiSelectState();
        File[] files = getReplayFiles();
        List<String> nameList = new ArrayList<>();
        if (files != null && files.length > 0) {
            for (File f : files) {
                nameList.add(f.getName());
            }
        } else {
            nameList.add("（暂无录像文件）");
        }
        replayAdapter.set(nameList);
        replayAdapter.setSelectedPosition(-1);
        // 刷新列表时重置选中状态并禁用控件
        selectedReplayFile = null;
        refreshControls();
    }

    // === 录像列表多选 ===

    /** 长按进入多选：选中长按项并显示全选头行 */
    private void enterMultiSelectMode(int position) {
        replayAdapter.setMultiSelectMode(true);
        replayAdapter.setItemSelected(position, true);
        if (llReplaySelectAll != null) llReplaySelectAll.setVisibility(View.VISIBLE);
        updateSelectAllHeader();
        refreshControls();
    }

    /** 多选集合变化：清空即退出多选，否则同步全选图标与按钮态 */
    private void onMultiSelectionChanged() {
        if (replayAdapter == null || !replayAdapter.isMultiSelectMode()) return;
        if (replayAdapter.getMultiSelectedPositions().isEmpty()) {
            exitMultiSelectMode();
            return;
        }
        updateSelectAllHeader();
        refreshControls();
    }

    /** 全选键：未全选则全选，已全选则清空（清空后自动退出多选） */
    private void toggleSelectAll() {
        if (replayAdapter == null || !replayAdapter.isMultiSelectMode()) return;
        File[] files = getReplayFiles();
        int total = files == null ? 0 : files.length;
        if (total == 0) return;
        if (replayAdapter.getMultiSelectedPositions().size() >= total) {
            replayAdapter.setMultiSelection(null);
            onMultiSelectionChanged();
        } else {
            List<Integer> all = new ArrayList<>(total);
            for (int i = 0; i < total; i++) all.add(i);
            replayAdapter.setMultiSelection(all);
            updateSelectAllHeader();
            refreshControls();
        }
    }

    /** 全选头行图标：全部选中显示红色打勾，否则空心圆 */
    private void updateSelectAllHeader() {
        if (ivReplaySelectAll == null || replayAdapter == null) return;
        File[] files = getReplayFiles();
        int total = files == null ? 0 : files.length;
        boolean all = total > 0
                && replayAdapter.getMultiSelectedPositions().size() >= total;
        ivReplaySelectAll.setImageResource(all
                ? R.drawable.ic_effect_used_check_red : R.drawable.ic_select_circle);
    }

    /** 退出多选：清空多选集合并隐藏全选头行，按钮回到单选默认态 */
    private void exitMultiSelectMode() {
        resetMultiSelectState();
        refreshControls();
    }

    private void resetMultiSelectState() {
        if (replayAdapter != null && replayAdapter.isMultiSelectMode()) {
            replayAdapter.setMultiSelectMode(false);
        }
        if (llReplaySelectAll != null) llReplaySelectAll.setVisibility(View.GONE);
    }

    /** 当前多选中的录像文件（按列表顺序） */
    private List<File> getSelectedReplayFiles() {
        List<File> result = new ArrayList<>();
        File[] files = getReplayFiles();
        if (files == null || replayAdapter == null) return result;
        Set<Integer> positions = replayAdapter.getMultiSelectedPositions();
        for (int i = 0; i < files.length; i++) {
            if (positions.contains(i)) result.add(files[i]);
        }
        return result;
    }

    /** 批量分享：多文件走 ShareFileActivity 的列表 extras（ACTION_SEND_MULTIPLE） */
    private void shareReplays(List<File> replayFiles) {
        ArrayList<String> names = new ArrayList<>();
        for (File f : replayFiles) names.add(f.getName());
        Intent intent = new Intent(context, ShareFileActivity.class);
        intent.putExtra(IrrlichtBridge.EXTRA_SHARE_TYPE, "yrp");
        intent.putStringArrayListExtra(IrrlichtBridge.EXTRA_SHARE_FILE_LIST, names);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    /** 批量删除：确认后逐个删除并刷新列表（刷新即退出多选） */
    private void confirmDeleteReplays(List<File> replayFiles) {
        if (replayFiles.isEmpty()) return;
        YesOrNoDialog dialog = new YesOrNoDialog(context);
        dialog.setTitle("确认删除")
                .setMessage(context.getString(R.string.replay_delete_selected_message, replayFiles.size()))
                .setType(YesOrNoDialog.TYPE_YES_NO)
                .setPositiveButtonText("删除")
                .setNegativeButtonText("取消")
                .setCenterInView(windowCenterRegion())
                .setPositiveButton(v -> {
                    int count = 0;
                    for (File file : replayFiles) {
                        if (ReplayReader.deleteReplay(file.getAbsolutePath())) count++;
                    }
                    if (count > 0) {
                        SafeToast.show(context,
                                context.getString(R.string.replay_deleted_count, count),
                                Toast.LENGTH_SHORT);
                    } else {
                        SafeToast.show(context, "删除失败", Toast.LENGTH_SHORT);
                    }
                    refreshReplayList();
                });
        dialog.show();
    }

    private void shareReplay(File replayFile) {
        Intent intent = new Intent(context, ShareFileActivity.class);
        intent.putExtra(IrrlichtBridge.EXTRA_SHARE_TYPE, "yrp");
        intent.putExtra(IrrlichtBridge.EXTRA_SHARE_FILE, replayFile.getName());
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    private void extractDeck(File replayFile) {
        ReplayReader.ReplayData replayData = ReplayReader.loadReplay(replayFile.getAbsolutePath());
        if (replayData == null) {
            SafeToast.show(context, "无法加载录像", Toast.LENGTH_SHORT);
            return;
        }

        int playerCount = ReplayReader.getPlayerCount(replayData);
        List<String> playerNames = new ArrayList<>();
        for (int i = 0; i < playerCount; i++) {
            playerNames.add(ReplayReader.getPlayerName(replayData, i));
        }

        float density = context.getResources().getDisplayMetrics().density * DialogScale.factor(context);
        SimpleListAdapter adapter = new SimpleListAdapter(context);
        adapter.set(playerNames);
        adapter.setMultiSelectMode(true);

        ListView listView = new ListView(context);
        listView.setAdapter(adapter);
        listView.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        listView.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (int) (200 * density)));
        listView.setOnItemClickListener((parent, view, position, id) -> adapter.toggleSelection(position));

        // 外层容器承载 ListView 的固定高度：YesOrNoDialog 会把直接内容视图的 LayoutParams 覆盖为
        // MATCH_PARENT，用容器保留 200dp 多选列表高度，避免被撑满整屏
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(listView);

        YesOrNoDialog dialog = new YesOrNoDialog(context);
        dialog.setTitle("选择要提取的卡组（可多选）")
                .setContentView(box)
                .setType(YesOrNoDialog.TYPE_YES_NO)
                .setPositiveButtonText("确定")
                .setNegativeButtonText("取消")
                .setCenterInView(windowCenterRegion())
                .setPositiveButton(v -> {
                    Set<Integer> selectedPositions = adapter.getMultiSelectedPositions();
                    if (selectedPositions.isEmpty()) {
                        SafeToast.show(context, "未选择要提取的卡组", Toast.LENGTH_SHORT);
                        return;
                    }
                    int successCount = 0;
                    for (int pos : selectedPositions) {
                        String deckFileName = replayFile.getName().replace(".yrp", "") + "_" + playerNames.get(pos) + ".ydk";
                        File deckFile = new File(replayDir.getParentFile(), "deck/" + deckFileName);
                        deckFile.getParentFile().mkdirs();
                        if (ReplayReader.saveDeck(replayData, pos, deckFile.getAbsolutePath())) {
                            successCount++;
                        }
                    }
                    SafeToast.show(context, successCount > 0
                            ? "成功提取 " + successCount + " 个卡组" : "提取失败",
                            Toast.LENGTH_SHORT);
                });
        dialog.show();
    }

    private void confirmDeleteReplay(File replayFile, ListView listView) {
        YesOrNoDialog dialog = new YesOrNoDialog(context);
        dialog.setTitle("确认删除")
                .setMessage("确定要删除录像 \"" + replayFile.getName() + "\" 吗？")
                .setType(YesOrNoDialog.TYPE_YES_NO)
                .setPositiveButtonText("删除")
                .setNegativeButtonText("取消")
                .setCenterInView(windowCenterRegion())
                .setPositiveButton(v -> {
                    boolean deleted = ReplayReader.deleteReplay(replayFile.getAbsolutePath());
                    if (deleted) {
                        SafeToast.show(context, "已删除: " + replayFile.getName(), Toast.LENGTH_SHORT);
                        selectedReplayFile = null;
                        refreshReplayList();
                    } else {
                        SafeToast.show(context, "删除失败", Toast.LENGTH_SHORT);
                    }
                });
        dialog.show();
    }

    /**
     * 录像选择处于菜单语境（layout_game_right 隐藏），YesOrNoDialog 默认居中到该区域会错位，
     * 故取 Activity 内容根视图作为居中区域，使提取/删除/重命名子弹窗按整屏居中（对齐原 DialogPlus）
     */
    private View windowCenterRegion() {
        if (context instanceof Activity) {
            View content = ((Activity) context).findViewById(android.R.id.content);
            if (content != null) return content;
        }
        return null;
    }

    private void loadReplay(File replayFile) {
        // 起始回合取输入框当前值（不依赖键盘的“确定”动作已触发过）
        applyStartTurnInput();
        // 超出录像实际回合数：快进目标永远不会命中（skipTurn 减不到 0），起播只会直接跳到结尾，
        // 故不静默降级而是 toast 提示并留在本窗，让玩家改数再播
        if (replayTotalTurns > 0 && startTurn > replayTotalTurns) {
            SafeToast.show(context, "该录像只有 " + replayTotalTurns + " 个回合，无法从第 "
                    + startTurn + " 回合开始播放", Toast.LENGTH_SHORT);
            return;
        }
        // 记录本次播放的录像，供退出回放后重新打开本界面时还原选中
        lastSelectedReplayPath = replayFile.getAbsolutePath();
        if (popupWindow != null) {
            // 载入回放属内部跳转：先摘除 dismiss 回调，避免退场动画延迟触发 restoreMainMenu
            // 把主菜单叠在回放画面上
            popupWindow.setOnDismissListener(null);
            popupWindow.dismiss();
        }
        if (listener != null) {
            listener.onReplaySelected(replayFile.getAbsolutePath(), startTurn);
        }
    }

    /** 重命名录像：单行输入框预填去掉 .yrp 的当前名（整段选中，打字即覆盖）；
     *  空名与重名不关窗，玩家就地改字重输 */
    private void showRenameDialog(File replayFile, ListView listView) {
        EditTextDialog dialog = new EditTextDialog(context);
        dialog.setTitle(DataManager.get().getStringManager().getSystemString(1362, "重命名"))
                .setText(replayFile.getName().replace(".yrp", ""))
                .setCenterInView(windowCenterRegion())
                .setOnInputActionListener(new EditTextDialog.OnInputActionListener() {
                    @Override
                    public boolean onConfirm(String newName) {
                        if (newName.isEmpty()) {
                            SafeToast.show(context, "名称不能为空", Toast.LENGTH_SHORT);
                            return false;
                        }
                        if (!ReplayReader.renameReplay(replayFile.getAbsolutePath(), newName)) {
                            SafeToast.show(context, "重命名失败", Toast.LENGTH_SHORT);
                            return false;
                        }
                        SafeToast.show(context, "重命名成功", Toast.LENGTH_SHORT);
                        selectedReplayFile = null;
                        refreshReplayList();
                        return true;
                    }

                    @Override
                    public void onCancel() {
                        // 取消重命名：保留原录像名与当前选中
                    }
                });
        dialog.show();
    }

    private void updateReplayInfo(TextView tvReplayInfo, File replayFile) {
        ReplayReader.ReplayData data = ReplayReader.loadReplay(replayFile.getAbsolutePath());
        // 顺带数出本录像的总回合数，供“载入录像”校验起始回合是否越界
        replayTotalTurns = countReplayTurns(data);
        if (data == null) {
            tvReplayInfo.setText("无法读取录像信息");
            return;
        }

        StringBuilder sb = new StringBuilder();
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        String dateStr = sdf.format(new Date(replayFile.lastModified()));
        sb.append(dateStr).append("\n");

        if (!data.playerNames.isEmpty()) {
            if (data.isTag && data.playerNames.size() >= 4) {
                // Tag模式：两两组队显示
                sb.append(data.playerNames.get(0)).append("\n");
                sb.append(data.playerNames.get(1)).append("\n");
                sb.append("===VS===\n");
                sb.append(data.playerNames.get(2)).append("\n");
                sb.append(data.playerNames.get(3)).append("\n");
            } else {
                // 普通模式
                for (int i = 0; i < data.playerNames.size(); i++) {
                    if (i > 0) sb.append("\n===VS===\n");
                    sb.append(data.playerNames.get(i));
                }
                sb.append("\n");
            }
        }
        /*TODO: 解析出来的其他信息暂时先不显示
        if (data.isTag) sb.append("[双打模式] ");
        if (data.isSingleMode) sb.append("[残局模式] ");
        if (!data.isTag && !data.isSingleMode) sb.append("[普通模式] ");
        sb.append("LP: ").append(data.params.startLp);
        sb.append(" | 手牌: ").append(data.params.startHand);
        sb.append(" | 抽卡: ").append(data.params.drawCount).append("\n");
        if (!data.decks.isEmpty()) {
            sb.append("\n主卡组: ");
            for (int i = 0; i < data.decks.size(); i++) {
                if (i > 0) sb.append(" / ");
                sb.append(data.decks.get(i).main.size()).append("张");
            }
        }*/

        tvReplayInfo.setText(sb.toString());
    }

    public void dismiss() {
        if (popupWindow != null && popupWindow.isShowing()) {
            popupWindow.dismiss();
        }
    }

    public boolean isShowing() {
        return popupWindow != null && popupWindow.isShowing();
    }

    /** 弹窗已创建且当前未显示即视为“隐藏待复用”（彻底销毁只在 onDestroy，那里紧接置空） */
    public boolean canReshow() {
        return popupWindow != null && !popupWindow.isShowing();
    }

    /**
     * 重新显示此前隐藏的对话框：不重新 inflate，保留起始回合输入与选中状态；
     * 仅刷新录像文件列表（决斗保存的新录像需可见）并按路径回配选中项
     */
    public void reshow(View anchorView) {
        if (popupWindow == null || draggableHelper == null || popupWindow.isShowing()) return;
        refreshListPreservingSelection();
        // 本窗按用户规格隐掉复用而不是重建，而面板尺寸只在首次 show 时按当时方向解算过一次；
        // 旋转又不会重建本窗（Activity 声明了 configChanges），不重解就会沿用另一方向的比例
        //（与 SingleMode/Lan 同一类问题，用户反馈的横屏下显示不完）
        DraggablePopupHelper.refitPopupForOrientation(popupWindow);
        draggableHelper.showPopup(popupWindow, anchorView);
    }

    private void refreshListPreservingSelection() {
        if (replayAdapter == null) return;
        // 重显本窗时整体回到单选默认态（多选不跨窗口保留）
        resetMultiSelectState();
        String selPath = selectedReplayFile != null ? selectedReplayFile.getAbsolutePath() : null;
        File[] files = getReplayFiles();
        List<String> nameList = new ArrayList<>();
        if (files != null && files.length > 0) {
            for (File f : files) {
                nameList.add(f.getName());
            }
        } else {
            nameList.add("（暂无录像文件）");
        }
        replayAdapter.set(nameList);
        int idx = -1;
        if (selPath != null && files != null) {
            for (int i = 0; i < files.length; i++) {
                if (selPath.equals(files[i].getAbsolutePath())) {
                    idx = i;
                    break;
                }
            }
        }
        if (idx >= 0) {
            selectedReplayFile = files[idx];
            replayAdapter.setSelectedPosition(idx);
            if (tvReplayInfoView != null) updateReplayInfo(tvReplayInfoView, selectedReplayFile);
            refreshControls();
            if (lvReplayListView != null) lvReplayListView.setSelection(idx);
        } else {
            selectedReplayFile = null;
            replayAdapter.setSelectedPosition(-1);
            refreshControls();
        }
    }

    public void setOnDismissListener(PopupWindow.OnDismissListener listener) {
        if (popupWindow != null) {
            popupWindow.setOnDismissListener(listener);
        }
    }

    // === 静态入口：由 YGOProActivity 调用 ===

    public static void showReplayModeDialog(YGOProActivity activity) {
        ReplayModeDialog existing = activity.getReplayModeDialog();
        // 已在显示中：忽略重复点击
        if (existing != null && existing.isShowing()) return;
        activity.getMainMenuDialog().hideMainMenu();
        // 此前初始化过：原样重显，保留关闭前的选中/起始回合状态；只起播时 loadReplay
        // 曾摘除 dismiss 回调，重显需重新挂上（关闭本窗后才能恢复主菜单）
        if (existing != null && existing.canReshow()) {
            existing.setOnDismissListener(() -> activity.getMainMenuDialog().restoreMainMenu());
            existing.reshow(activity.getDialogContainer());
            return;
        }
        File replayDir = new File(AppsSettings.get().getResourcePath(), Constants.CORE_REPLAY_PATH);
        ReplayModeDialog dialog = new ReplayModeDialog(activity, (replayPath, startTurn) -> {
            ReplayModeDialog.startReplayPlayback(activity, replayPath, startTurn);
        });
        dialog.show(activity.getDialogContainer(), replayDir);
        dialog.setOnDismissListener(() -> activity.getMainMenuDialog().restoreMainMenu());
        activity.setReplayModeDialog(dialog);
    }

    /**
     * 起播录像：交给 {@link ReplayPlayer}（GameEngine 常驻协作件），本方法只负责
     * 切入决斗场 UI、挂 UI 回调与异常/结束弹窗。
     *
     * <p>不再新建回放专用引擎：回放的场地刷新、玩家信息、回合/阶段文字、召唤与连锁大图
     * 全部经实况管线（GameEngine → EngineCallbackDelegate）派发，与联机对局、观战同一条路径。
     */
    public static void startReplayPlayback(YGOProActivity activity, String replayPath, int startTurn) {
        final ReplayPlayer player = activity.getReplayPlayer();
        if (player == null) return;
        /**
         * 外部再次打开 yrp（singleTop 走 onNewIntent 直接起播，不经本窗的 loadReplay）时录像选择窗
         * 可能仍在显示，且其 PopupWindow 挂着 dismiss → restoreMainMenu 回调：该回调会在焦点变化或
         * 退场动画之后才补触发，restoreMainMenu 尾部的 hideGameUI() 把刚由 enterReplayUI 切过去的决斗场
         * UI 整层收起（layout_game_right 与其内 GL 曲面一起 GONE），于是只剩窗口背景、场上没有卡片和
         * 决斗场，卡片移动动画因渲染缺位不再推进，观感即「录像卡住」（用户反馈）。
         * 按选择窗内点「播放」的内部跳转语义先摘回调再收窗（与本方法下方 loadReplay 的做法同构）。
         */
        ReplayModeDialog showing = activity.getReplayModeDialog();
        if (showing != null && showing.isShowing()) {
            showing.setOnDismissListener(null);
            showing.dismiss();
        }
        // 重复进入回放（外部再次打开 .yrp / 录像选择窗连续点播）：先摘掉旧回调，
        // loadAndPlay 内部会停掉旧投喂线程，剩余回调静默丢弃
        player.detachListener();
        // 进入回放先释放上一局残留的场上卡片局面：清 GameField + 重绘空场，
        // 避免异步加载窗口期 GameFieldView 仍显示上次决斗/回放的最后一帧（MSG_START 前的空白）
        activity.getFieldCtl().resetField();
        // 对齐 game.cpp Main::Replay → showFieldWindow：先切入决斗场 UI（隐藏主菜单/局域网弹窗），
        // 否则回放开始后主菜单仍覆盖在画面上
        activity.enterReplayUI();
        // 结束/错误弹窗只弹一次；quitReplay 触发的二次 FINISHED 状态被此标志拦截
        final AtomicBoolean endDlgShown = new AtomicBoolean(false);

        player.setListener(new ReplayPlayer.Listener() {
            @Override
            public void onReplayStateChanged(ReplayPlayer.State state) {
                activity.runOnUiThread(() -> {
                    switch (state) {
                        case PLAYING:
                            // 不再覆盖阶段按钮文字（原 setPhaseText("▶") 会把最左侧当前
                            // 阶段格变为播放图标，与“阶段格严格反映当前阶段”的语义相左）；
                            // 阶段文字由 setPhaseByValue 根据回放内实际 phase 驱动
                            activity.getCardDetailPanel().showReplayControls();
                            activity.getCardDetailPanel().updateReplayButtonStates(false);
                            // 回放会话直到本回调才真正建立（startSession 置 replayMode 在
                            // 加载线程，晚于 enterReplayUI 的聊天 UI 核算）：起播后重算，
                            // 录像观看属抑制场景隐藏聊天输入框与开关（对齐 gframe）
                            activity.updateChatUIVisibility();
                            break;
                        case PAUSED:
                            // 同 PLAYING：保持最左阶段格当前阶段文字，不再换为“⏸”图标
                            activity.getCardDetailPanel().updateReplayButtonStates(true);
                            break;
                        case FINISHED:
                            // 同 PLAYING：阶段格保留最后一次的真实阶段文字，不用“⏹”图标覆盖
                            // 回放自然结束：即时隐藏录像控制条与残留时点/洗切按钮，
                            // 再弹结束提示框（确认后才 quitReplay 回录像选择窗）
                            activity.getCardDetailPanel().hideReplayControls();
                            activity.getCardDetailPanel().closeGameButtons();
                            // 播完即收口仍在显示的决斗内弹窗（堆叠区展示列表/确认窗等），
                            // 不让它们盖在结束提示框或随后重开的录像选择界面上
                            activity.dismissDuelDialogsForExit();
                            showReplayEndDialog(activity, player, endDlgShown, false);
                            break;
                        case ERROR:
                            // 同 PLAYING：阶段格不用“⏹”图标覆盖，保持当前阶段语义
                            // 对齐 MSG_RETRY 分支 L311-316："Error occurs." 提示后等待确认
                            activity.dismissDuelDialogsForExit();
                            showReplayEndDialog(activity, player, endDlgShown, true);
                            break;
                        default:
                            break;
                    }
                });
            }

            @Override
            public void onReplayHintMessage(String hint) {
                // 回放不显示顶部消息提示（对齐实况无 hint 浮层），仅保留日志便于排查
                Log.d("ReplayModeDialog", "replay hint: " + hint);
            }

            @Override
            public void onReplayFinished(int winner, int reason) {
                activity.runOnUiThread(() -> {
                    // 不再在此处隐藏控制条：胜负文字先显示，结束提示弹窗由 FINISHED 状态统一弹出，
                    // 用户确认后经 quitReplay 退出回放回录像选择窗（对齐 C++ EndDuel 流程）。
                    // 胜负归属（YOU WIN / YOU LOSE / DRAW）与说明里的【败方】昵称不再在本处按录像头部的
                    // 胜者名算：改由 showReplayResult 按当前视角换算（对齐 duelclient.cpp MSG_WIN 的
                    // LocalPlayer(player)），旧写法按 winner==0 恒判 YOU WIN，切换视角后我方输了也说
                    // 「YOU WIN」，即用户反馈的「录像里 YOU LOSE 经常不显示，总是只显示 YOU WIN」
                    activity.showReplayResult(winner, reason);
                });
            }
        });
        // 起播前收口上一场仍在播/排队的居中特效（召唤、发动、胜负大图与阶段文字），且紧贴在
        // loadAndPlay（内含 stop() 作废旧会话）之前：本方法全程在主线程，两者之间不会插入任何派发，
        // 旧会话的投喂又已被会话代次丢弃，收口后的队列不会被旧消息重新填回。
        // 为何需要本处：外部直接起播（onNewIntent / -r 参数）不经 quitReplay，没有那个退出点可清；
        // 而回放不进 DUELING 状态，状态机里的新一局清特效永远不触发，旧大图会一路播到新录像中央
        activity.clearReplaySpecEffects();
        player.loadAndPlay(replayPath, startTurn);
    }

    /**
     * 回放结束提示框（对齐 replay_mode.cpp：EndDuel L228-232 弹系统串 1501、
     * MSG_RETRY L311-316 弹 "Error occurs."）：确认后退出回放回录像选择界面。
     * 为便于 debug，结束弹窗始终附带总步数与执行到的步数（旧格式重跑无法预知
     * 总步数时标注未知）；提前结束（重跑失步响应耗尽、截断转码产物等）另附原因
     */
    private static void showReplayEndDialog(YGOProActivity activity, ReplayPlayer player,
                                            AtomicBoolean shown, boolean forceError) {
        if (player == null || !shown.compareAndSet(false, true)) return;
        String err = player.getLastErrorMessage();
        if (forceError && err == null) err = "回放未能启动";
        // 步数描述：总步数不可知（旧格式重跑/V1 流）时标注未知；另附本会话跳过不播的 MSG_RETRY 条数
        int step = player.getCurrentStep();
        int total = player.getTotalSteps();
        int retries = player.getSkippedRetryCount();
        String totalText = total >= 0 ? String.valueOf(total) : "未知";
        String stepInfo = "总步数 " + totalText + "，执行到第 " + step + " 步"
                + (retries > 0 ? "，已跳过 " + retries + " 个 MSG_RETRY 步" : "");
        YesOrNoDialog dialog = new YesOrNoDialog(activity);
        if (err != null) {
            // 真正开始投喂过（步数大于0或总步数已知）才附带步数定位；加载失败不提示
            dialog.setTitle("回放异常")
                    .setMessage("Error occurs.\n" + err
                            + (step > 0 || total >= 0 ? "\n" + stepInfo + "结束" : ""));
        } else {
            String endText = DataManager.get().getStringManager().getSystemString(1501, "录像播放结束");
            if (player.isPlaybackCompleted()) {
                dialog.setMessage(endText + "\n" + stepInfo);
            } else {
                String note = player.getEarlyEndNote();
                dialog.setMessage(endText + "：录像未播完，" + stepInfo + "结束"
                        + (note == null ? "" : "（" + note + "）"));
            }
        }
        dialog.setType(YesOrNoDialog.TYPE_MESSAGE)
                .setPositiveButtonText("确定")
                .setPositiveButton(v -> quitReplay(activity))
                .setCenterInView(activity.findViewById(R.id.layout_game_right))
                .setCancelable(false)
                .show();
    }

    public static void hideReplayControls(YGOProActivity activity) {
        activity.getCardDetailPanel().hideReplayControls();
    }

    public static void quitReplay(YGOProActivity activity) {
        ReplayPlayer player = activity.getReplayPlayer();
        if (player != null) {
            player.detachListener();
            player.stop();
        }
        // stop() 已丢弃派发链上的旧会话消息与投喂投递，此刻再收口居中特效才不会被随后落地的
        // 旧消息重新排入队列；两者缺一都会把上一场录像的卡片/大图带进下一个录像（用户反馈）
        activity.clearReplaySpecEffects();
        // 与观战退出（returnToLanMain → dismissOpenGameDialogs）同口径：先把仍挂在窗口上的
        // 决斗内弹窗收口，再收决斗场 UI——PopupWindow 不随 layout 隐藏而消失，否则会浮在
        // 录像选择界面上
        activity.dismissDuelDialogsForExit();
        hideReplayControls(activity);
        // 退出回放不再直接回主菜单，而是重新打开录像选择界面并还原上次选中的录像：
        // 先做与主菜单显示等价的界面清理（隐藏决斗场/恢复菜单背景/菜单 BGM），
        // 但不弹出主菜单——主菜单留待本录像界面 dismiss 时再恢复
        activity.hideGameUI();
        activity.setWindowBackground(Constants.CORE_SKIN_PATH + "/" + Constants.CORE_SKIN_BG_MENU);
        activity.getSoundManager().playBGM(SoundManager.BGM.MENU);
        showReplayModeDialog(activity);
    }
}
