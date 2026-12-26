package cn.garymb.ygomobile.ui.dialogs.lobby;

import android.content.Context;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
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
import cn.garymb.ygomobile.utils.DialogLayerHost;
import cn.garymb.ygomobile.utils.DialogScale;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.utils.SafeToast;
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
    /**
     * 大厅宿主窗（{@link DialogLayerHost}）：本弹窗不再独占一个窗口，而是作为宿主窗里的
     * 一层显示。好处是：与后续接入的建主窗/等待窗同窗，层间前后关系由 FrameLayout 子序
     * 保证（不会再现「父窗是独立窗、子窗仍在 Activity DecorView」那种遮挡）；且宿主窗自带
     * 大厅聊天行时，输入法升起会把底部行与本层一起抬高，无需外部测距联动。
     */
    private DialogLayerHost layerHost;
    /** 本弹窗的根视图（作为层面板）与其设计（未限宽）尺寸，供每次显示时按当前方向重解 */
    private View layerView;
    private int layerW;
    private int layerH;
    /** 通过“退出/内部跳转”隐藏（而非销毁）时置位：供原样重显，保留全部视图状态 */
    private boolean hiddenForReuse = false;
    /** 内部跳转（前往建主/玩家等待）时抑制外部 dismiss 回调，避免误触发“回到主菜单” */
    private boolean suppressDismiss = false;
    private PopupWindow.OnDismissListener externalDismissListener;

    private EditText etNickname;
    private EditText etHostIp;
    private EditText etHostPort;
    private EditText etRoomPassword;

    // 需随「连接中」状态锁定/解锁的入口按钮（对齐 gframe wLanWindow 的 btnJoinHost/btnCreateHost/
    // btnJoinCancel 三键）：弹窗实例会被 reshow 复用，故从 show() 局部变量提升为字段
    private boolean p2pJoining;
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
        // 只需存外部回调：宿主层的收起回调固定为下面这个字段，showLayer 每次都传入它，
        // 不需要（也不能）在这里重新显示一次宿主层
        this.externalDismissListener = listener;
    }

    public void show(View anchorView) {
        View customView = LayoutInflater.from(context).inflate(R.layout.popup_window_lan_main, null);

        etNickname = customView.findViewById(R.id.et_nickname);
        etHostIp = customView.findViewById(R.id.et_host_ip);
		etHostIp.setSingleLine(true);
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
        // 本弹窗含昵称/IP/端口/密码输入框，窗口必须可获焦才能唤起输入法；而 PopupWindow 的
        // PopupDecorView 会在返回键到达内容层前自行 dismiss，所以必须走独立窗承载。
        // 不直接建 DialogWindowHost，而是把根视图交给大厅宿主窗作为一层：层尺寸由宿主按
        // 当前方向重解（横屏限宽 2/3 、竖屏正方形），返回键与系统栏仍由宿主窗统一吞掉/对齐
        layerView = customView;
        layerW = popupWidth;
        layerH = popupHeight;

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
                    SafeToast.show(context, message, Toast.LENGTH_SHORT);
                }
            });
        });

        btnJoinGame.setOnClickListener(v -> {
            String ip = etHostIp.getText().toString().trim();
            String port = etHostPort.getText().toString().trim();
            String password = etRoomPassword.getText().toString().trim();
            String nickname = etNickname.getText().toString().trim();

            if (ip.isEmpty()) {
                SafeToast.show(context, mStringManager.getSystemString(1705, "请输入主机IP"), Toast.LENGTH_SHORT);
                return;
            }
            if (port.isEmpty() && !ip.startsWith("p2p://")) {
                SafeToast.show(context, mStringManager.getSystemString(1706, "请输入端口"), Toast.LENGTH_SHORT);
                return;
            }

            if (listener != null) {
                if (ip.startsWith("p2p://")) {
					p2pJoining = true;
				setConnecting(true);
					cn.garymb.ygomobile.network.P2pBridge.join(ip, (address, error) -> {
						p2pJoining = false;
						setConnecting(false);
						if (error != null) {
							SafeToast.show(context, error, Toast.LENGTH_LONG);
							return;
						}
						int separator = address.lastIndexOf(':');
						listener.onJoinGameRequested(address.substring(0, separator),
							address.substring(separator + 1), password, nickname);
					});
				} else {
					cn.garymb.ygomobile.network.P2pBridge.stop();
					listener.onJoinGameRequested(ip, port, password, nickname);
				}
            }
        });

        anchorView.setVisibility(View.GONE);
        showInHost();
    }

    /** 把本弹窗作为一层显示到宿主窗（每次显示都按当时方向重解层尺寸） */
    private void showInHost() {
        if (!(context instanceof android.app.Activity) || layerView == null) return;
        layerHost = DialogLayerHost.get((android.app.Activity) context);
        layerHost.showLayer(layerView, layerW, layerH, true, internalDismissListener);
    }

    /** 收起本层；宿主窗内已无其它层且无底部行时，宿主窗随之关闭 */
    private void hideFromHost() {
        if (layerHost != null && layerView != null) layerHost.hideLayer(layerView);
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
        return layerHost != null && layerHost.isLayerShowing(layerView);
    }

    /** 退出到主菜单：保留实例供复用，并触发外部 dismiss 回调（恢复主菜单） */
    public void hide() {
        if (!isShowing()) return;
        hiddenForReuse = true;
        hideFromHost();
    }

    /** 内部跳转（前往建主/玩家等待）：保留实例供复用，但不触发外部 dismiss 回调；
     * 弹窗退场动画会延迟触发 onDismiss，抑制标志由回调内消费复位，
     * 否则延迟回调会误触发 restoreMainMenu（建主后进等待界面主菜单错误叠出） */
    public void hideForNavigation() {
        if (!isShowing()) return;
        hiddenForReuse = true;
        suppressDismiss = true;
        hideFromHost();
    }

    /** 是否为“隐藏待复用”状态：可被 reshow() 原样重显 */
    public boolean canReshow() {
        return hiddenForReuse && layerView != null;
    }

    /** 重新显示此前隐藏的对话框，保留其原有布局与已填信息 */
    public void reshow(View anchorView) {
        if (isShowing()) return;
        hiddenForReuse = false;
        // 重显走 showInHost：宿主会在每次显示时按当前方向重解层尺寸，不会再沿用另一方向的比例
        showInHost();
    }

    /** 彻底销毁：停止搜索并关闭弹窗（触发外部 dismiss 回调，除非已置空） */
    public void dismiss() {
		if (p2pJoining) {
			cn.garymb.ygomobile.network.P2pBridge.stop();
			p2pJoining = false;
		}
        hiddenForReuse = false;
        if (discoveryManager != null) {
            discoveryManager.stopDiscovery();
        }
        if (isShowing()) {
            hideFromHost();
        }
    }

    // === 静态入口：由 MainMenuDialog / YGOProActivity 调用 ===

	public static void showP2pModeDialog(YGOProActivity activity) {
		showLanModeDialog(activity);
		LanModeDialog dialog = activity.getLanModeDialog();
		if (dialog == null || dialog.layerView == null) return;
		android.widget.TextView label = dialog.layerView.findViewById(R.id.tv_lan_host_info_label);
		if (label != null) label.setText(R.string.p2p_room_code);
		dialog.etHostIp.setHint("p2p://...");
		dialog.etHostIp.requestFocus();
	}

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
