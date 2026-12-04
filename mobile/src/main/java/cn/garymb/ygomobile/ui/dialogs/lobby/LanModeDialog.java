package cn.garymb.ygomobile.ui.dialogs.lobby;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.YGOProActivity;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.network.LanDiscoveryManager;
import cn.garymb.ygomobile.ui.adapters.HostListAdapter;
import cn.garymb.ygomobile.utils.DialogScale;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.ScreenEdgeUtil;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.DataManager;
import ocgcore.StringManager;

/**
 * 局域网联机主界面（layout_lan_main）：昵称/IP/端口/房间密码输入、局域网房间搜索与列表、
 * 建主入口、加入游戏入口、退出。建主与玩家等待界面分别由 {@link CreateHostDialog}
 * 与 {@link PlayerWaitingDialog} 独立承载。
 */
public class LanModeDialog {
    /** 公共字符串管理器：初始化后可供整个类及外部调用 */
    public static final StringManager mStringManager = DataManager.get().getStringManager();

    private final Context context;
    private PopupWindow popupWindow;
    /** 通过“退出/内部跳转”隐藏（而非销毁）时置位：供原样重显，保留全部视图状态 */
    private boolean hiddenForReuse = false;
    /** 内部跳转（前往建主/玩家等待）时抑制外部 dismiss 回调，避免误触发“回到主菜单” */
    private boolean suppressDismiss = false;
    private PopupWindow.OnDismissListener externalDismissListener;
    private DraggablePopupHelper draggableHelper;

    private EditText etNickname;
    private EditText etHostIp;
    private EditText etHostPort;
    private EditText etRoomPassword;

    // 需随「连接中」状态锁定/解锁的入口按钮（对齐 gframe wLanWindow 的 btnJoinHost/btnCreateHost/
    // btnJoinCancel 三键）：弹窗实例会被 reshow 复用，故从 show() 局部变量提升为字段
    private Button btnCreateHost;
    private Button btnJoinGame;
    private Button btnExitLan;

    private LanDiscoveryManager discoveryManager;
    private HostListAdapter hostListAdapter;
    private final List<LanDiscoveryManager.HostEntry> discoveredHosts = new ArrayList<>();

    public interface OnLanModeListener {
        /** 点击“局域网建主”：携带当前昵称，交由外部打开 CreateHostDialog */
        void onCreateHostRequested(String nickname);

        void onJoinGameRequested(String ip, String port, String password, String nickname);
    }

    private final OnLanModeListener listener;

    private final PopupWindow.OnDismissListener internalDismissListener = () -> {
        if (suppressDismiss) {
            suppressDismiss = false;
            return;
        }
        if (externalDismissListener != null) externalDismissListener.onDismiss();
    };

    public LanModeDialog(Context context, OnLanModeListener listener) {
        this.context = context;
        this.listener = listener;
    }

    public void setOnDismissListener(PopupWindow.OnDismissListener listener) {
        this.externalDismissListener = listener;
        if (popupWindow != null) {
            popupWindow.setOnDismissListener(internalDismissListener);
        }
    }

    public void show(View anchorView) {
        View customView = LayoutInflater.from(context).inflate(R.layout.popup_window_lan_main, null);

        etNickname = customView.findViewById(R.id.et_nickname);
        etHostIp = customView.findViewById(R.id.et_host_ip);
        etHostPort = customView.findViewById(R.id.et_host_port);
        etRoomPassword = customView.findViewById(R.id.et_room_password);
        btnCreateHost = customView.findViewById(R.id.btn_create_host);
        Button btnRefreshLan = customView.findViewById(R.id.btn_refresh_lan);
        btnJoinGame = customView.findViewById(R.id.btn_join_game);
        btnExitLan = customView.findViewById(R.id.btn_exit_lan);
        ListView lvHostList = customView.findViewById(R.id.lv_host_list);

        // 行内标签与“加入游戏”按钮文字统一复用 gframe 既有系统字符串（对齐 game.cpp wLanWindow），
        // XML 中的 @string 与中文仅作兵底：
        // 昵称： 1220 / 主机信息： 1221 / 房间密码： 1222 / 加入游戏 1223
        android.widget.TextView tvNickLabel = customView.findViewById(R.id.tv_lan_nickname_label);
        android.widget.TextView tvHostInfoLabel = customView.findViewById(R.id.tv_lan_host_info_label);
        android.widget.TextView tvRoomPwdLabel = customView.findViewById(R.id.tv_lan_room_password_label);
        if (tvNickLabel != null) tvNickLabel.setText(mStringManager.getSystemString(1220, "昵称："));
        if (tvHostInfoLabel != null) tvHostInfoLabel.setText(mStringManager.getSystemString(1221, "主机信息："));
        if (tvRoomPwdLabel != null) tvRoomPwdLabel.setText(mStringManager.getSystemString(1222, "房间密码："));
        if (btnJoinGame != null) btnJoinGame.setText(mStringManager.getSystemString(1223, "加入游戏"));

        discoveryManager = new LanDiscoveryManager();
        hostListAdapter = new HostListAdapter(context);
        lvHostList.setAdapter(hostListAdapter);

        lvHostList.setOnItemClickListener((parent, view, position, id) -> {
            hostListAdapter.setSelectedPosition(position);
            LanDiscoveryManager.HostEntry entry = hostListAdapter.getDataItem(position);
            if (entry != null) {
                etHostIp.setText(entry.ip);
                etHostPort.setText(String.valueOf(entry.port));
                // 点选房间不自动填充密码：清空残留并等玩家自行输入
                etRoomPassword.setText("");
            }
        });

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
        popupWindow.setOutsideTouchable(true);
        popupWindow.setFocusable(true);
        popupWindow.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popupWindow.setTouchInterceptor((v, event) -> false);
        popupWindow.setAnimationStyle(R.style.PopupCenterAnimation);
        popupWindow.setOnDismissListener(internalDismissListener);

        customView.setFocusableInTouchMode(true);
        customView.requestFocus();

        draggableHelper = new DraggablePopupHelper(context, "lan_mode_dialog");
        // 竖屏交换宽高比为高大于宽（与横屏宽大于高对称），旋转自动恢复（用户规格）
        draggableHelper.setupDraggablePopup(popupWindow, customView, popupWidth, popupHeight, true);
        // 用户规格：本 dialog 横竖屏均不可拖动（对齐 C++ 定位弹窗），其他 dialog 仍可拖动
        draggableHelper.setDragEnabled(popupWindow, false);

        btnCreateHost.setOnClickListener(v -> {
            if (listener != null) {
                listener.onCreateHostRequested(etNickname.getText().toString().trim());
            }
        });

        // 建主/退出按钮文本复用 gframe 既有系统字符串（1224 局域网建主、1210 退出）
        btnCreateHost.setText(mStringManager.getSystemString(1224, "局域网建主"));
        btnExitLan.setText(mStringManager.getSystemString(1210, "退出"));

        btnExitLan.setOnClickListener(v -> hide());

        btnRefreshLan.setOnClickListener(v -> {
            if (discoveryManager == null || discoveryManager.isDiscovering()) return;

            btnRefreshLan.setEnabled(false);
            btnRefreshLan.setText(mStringManager.getSystemString(1703, "搜索中..."));
            discoveredHosts.clear();
            hostListAdapter.clear();
            hostListAdapter.notifyDataSetChanged();

            discoveryManager.startDiscovery(new LanDiscoveryManager.DiscoveryListener() {
                @Override
                public void onDiscoveryStarted() {
                    Log.i("LanModeDialog", "LAN discovery started");
                }

                @Override
                public void onHostFound(LanDiscoveryManager.HostEntry host) {
                    discoveredHosts.add(host);
                    hostListAdapter.add(host);
                    hostListAdapter.notifyDataSetChanged();
                }

                @Override
                public void onDiscoveryFinished() {
                    btnRefreshLan.setEnabled(true);
                    btnRefreshLan.setText(mStringManager.getSystemString(1217, "刷新局域网"));
                    if (discoveredHosts.isEmpty()) {
                        YGOUtil.show("未发现局域网房间");
                    }
                }

                @Override
                public void onDiscoveryError(String message) {
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
                }
            });
        });

        btnJoinGame.setOnClickListener(v -> {
            String ip = etHostIp.getText().toString().trim();
            String port = etHostPort.getText().toString().trim();
            String password = etRoomPassword.getText().toString().trim();
            String nickname = etNickname.getText().toString().trim();

            if (ip.isEmpty()) {
                Toast.makeText(context, mStringManager.getSystemString(1705, "请输入主机IP"), Toast.LENGTH_SHORT).show();
                return;
            }
            if (port.isEmpty()) {
                Toast.makeText(context, mStringManager.getSystemString(1706, "请输入端口"), Toast.LENGTH_SHORT).show();
                return;
            }

            if (listener != null) {
                listener.onJoinGameRequested(ip, port, password, nickname);
            }
        });

        anchorView.setVisibility(View.GONE);
        draggableHelper.showPopup(popupWindow, anchorView);
        // 本弹窗含昵称/IP/端口/密码输入框须保持可获焦：返回手势会落到弹窗自己的窗口并按
        // 它的排除带判定，Activity 上的排除带盖不住，须在弹窗窗口上同样屏蔽左右边缘手势返回
        ScreenEdgeUtil.blockEdgeBackGesture(popupWindow);
    }

    /**
     * 连接进行中（已发出 CTOS_JOIN_GAME，正在等 STOC_JOIN_GAME 回执）：锁定建主/加入/退出三键，
     * 「加入游戏」改写为“连接中…”，并把弹窗改为不可点外关闭，避免在等回执期间被误关。
     * <p>对齐 gframe：{@code BUTTON_JOIN_HOST}/{@code BUTTON_HOST_CONFIRM} 成功 StartClient 后把
     * {@code btnCreateHost/btnJoinHost/btnJoinCancel} 置不可用，而 {@code ConnectTimeout}/
     * {@code ClientEvent(BEV_EVENT_EOF)} 失败分支里重新启用并把窗口留在 wLanWindow。
     */
    public void setConnecting(boolean connecting) {
        if (btnJoinGame != null) {
            btnJoinGame.setEnabled(!connecting);
            btnJoinGame.setText(connecting
                    ? mStringManager.getSystemString(1707, "连接中…")
                    : mStringManager.getSystemString(1223, "加入游戏"));
        }
        if (btnCreateHost != null) btnCreateHost.setEnabled(!connecting);
        if (btnExitLan != null) btnExitLan.setEnabled(!connecting);
        if (popupWindow != null) {
            // PopupWindow 没有 Dialog 的 setCancelable，改用关掉「点外触摸关闭」避免等回执期间被误点关
            //（返回键仍可关，但失败收尾只会恢复按钮与弹错，不会串到其它界面）
            popupWindow.setOutsideTouchable(!connecting);
        }
    }

    /**
     * 回显上次连接信息：昵称/主机/端口，并回填上一局主机密码（用户规格：决斗结束或
     * 退出玩家等待重新显示时保留上一局密码于房间密码输入框，不清空）。
     */
    public void preFillConnectionFields(String nickname, String hostIp, String port, String password) {
        if (nickname != null && !nickname.isEmpty() && etNickname != null) etNickname.setText(nickname);
        if (hostIp != null && !hostIp.isEmpty() && etHostIp != null) etHostIp.setText(hostIp);
        if (port != null && !port.isEmpty() && etHostPort != null) etHostPort.setText(port);
        if (etRoomPassword != null) etRoomPassword.setText(password != null ? password : "");
    }

    public boolean isShowing() {
        return popupWindow != null && popupWindow.isShowing();
    }

    /** 退出到主菜单：保留实例供复用，并触发外部 dismiss 回调（恢复主菜单） */
    public void hide() {
        if (popupWindow == null) return;
        hiddenForReuse = true;
        if (popupWindow.isShowing()) {
            popupWindow.dismiss();
        }
    }

    /** 内部跳转（前往建主/玩家等待）：保留实例供复用，但不触发外部 dismiss 回调；
     * 弹窗退场动画会延迟触发 onDismiss，抑制标志由回调内消费复位，
     * 否则延迟回调会误触发 restoreMainMenu（建主后进等待界面主菜单错误叠出） */
    public void hideForNavigation() {
        if (popupWindow == null) return;
        hiddenForReuse = true;
        if (popupWindow.isShowing()) {
            suppressDismiss = true;
            popupWindow.dismiss();
        }
    }

    /** 是否为“隐藏待复用”状态：可被 reshow() 原样重显 */
    public boolean canReshow() {
        return hiddenForReuse && popupWindow != null;
    }

    /** 重新显示此前隐藏的对话框，保留其原有布局与已填信息 */
    public void reshow(View anchorView) {
        if (popupWindow == null || draggableHelper == null) return;
        if (popupWindow.isShowing()) return;
        hiddenForReuse = false;
        draggableHelper.showPopup(popupWindow, anchorView);
        // 重新显示后的窗口可能已重建：再次补齐弹窗窗口的边缘手势排除带（幂等）
        ScreenEdgeUtil.blockEdgeBackGesture(popupWindow);
    }

    /** 彻底销毁：停止搜索并关闭弹窗（触发外部 dismiss 回调，除非已置空） */
    public void dismiss() {
        hiddenForReuse = false;
        if (discoveryManager != null) {
            discoveryManager.stopDiscovery();
        }
        if (popupWindow != null && popupWindow.isShowing()) {
            popupWindow.dismiss();
        }
    }

    // === 静态入口：由 MainMenuDialog / YGOProActivity 调用 ===

    public static void showLanModeDialog(YGOProActivity activity) {
        LanModeDialog existing = activity.getLanModeDialog();
        // 已在显示中：忽略重复点击
        if (existing != null && existing.isShowing()) return;
        activity.getMainMenuDialog().hideMainMenu();
        // 之前隐藏的对话框：原样重显，保留其布局与已填信息，不再重新创建
        if (existing != null && existing.canReshow()) {
            existing.reshow(activity.getDialogContainer());
            return;
        }
        LanModeDialog dialog = new LanModeDialog(activity, activity.getDialogNavListener());
        activity.setLanModeDialog(dialog);
        dialog.show(activity.getDialogContainer());
        dialog.setOnDismissListener(() -> activity.getMainMenuDialog().restoreMainMenu());
    }
}