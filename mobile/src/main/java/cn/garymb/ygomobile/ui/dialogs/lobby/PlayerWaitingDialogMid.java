package cn.garymb.ygomobile.ui.dialogs.lobby;
import cn.garymb.ygomobile.ui.dialogs.deck.DeckSelectorDialog;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygodata.YGOGameOptions;
import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.YGOProActivity;
import cn.garymb.ygomobile.bean.events.DeckFile;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.network.YGOProtocol;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;
import cn.garymb.ygomobile.utils.AiDeckUtil;
import cn.garymb.ygomobile.utils.BotUtil;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.SafeToast;
import cn.garymb.ygomobile.utils.ScreenEdgeUtil;
import ocgcore.StringManager;
import ocgcore.data.LimitList;

/**
 * Player waiting lobby dialog, middle layer of the split inheritance chain.
 * Assembles the popup window (show / view init), deck loading, ready
 * interaction wiring, room/type info rendering and the solo/kick/start
 * button setup on top of the base state helpers.
 */
abstract class PlayerWaitingDialogMid extends PlayerWaitingDialogBase {
	private Button p2pShareButton;

	public void shareP2pRoom() {
		openP2pRoom(true);
	}

	public void enableP2pRoom() {
		openP2pRoom(false);
	}

	private void openP2pRoom(boolean showDialog) {
		if (p2pShareButton == null || !p2pShareButton.isEnabled()) return;
		if (context instanceof YGOProActivity
				&& ((YGOProActivity) context).getEngine() != null
				&& ((YGOProActivity) context).getEngine().p2pHostingEnabled
				&& ((YGOProActivity) context).getEngine().isLocalHostedRoom()) {
			if (showDialog) {
				cn.garymb.ygomobile.network.P2pShare.show(context, p2pShareButton);
			} else {
				cn.garymb.ygomobile.network.P2pShare.enable(context, p2pShareButton);
			}
		}
	}

    /** “/ai”人机卡组选择子窗（与卡组选择子窗一样随口窗展示/关闭） */
    protected AiDeckSelectDialog aiDeckSelectDialog;

    protected PlayerWaitingDialogMid(Context context, OnPlayerWaitingListener listener) {
        super(context, listener);
    }

    public void show(View anchorView) {
        View customView = LayoutInflater.from(context).inflate(R.layout.popup_window_player_waiting, null);

        initPlayerWaitingViews(customView);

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
        // 等待弹窗自带大厅聊天行（输入框在本弹窗窗口内）：窗口必须获焦——只有获焦窗口才会
        // 成为输入法目标，并按 ADJUST_RESIZE 被系统整体压到键盘之上（聊天行贴窗口底缘随之上移、
        // 面板在同一窗口里一起抬高，二者不可能互相遮挡）。outsideTouchable 同步关闭，
        // 避免点外部区域误 dismiss 弹窗触发回主菜单
        popupWindow.setOutsideTouchable(false);
        popupWindow.setFocusable(true);
        popupWindow.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popupWindow.setTouchInterceptor((v, event) -> false);
        popupWindow.setAnimationStyle(R.style.PopupCenterAnimation);
        popupWindow.setOnDismissListener(internalDismissListener);

        // 全屏弹窗窗口不得作为 touch-modal：置为非模态后窗口边界外的触摸仍会派发给其他窗口。
        // 本弹窗已获焦并作为 IME 目标按 ADJUST_RESIZE 让位，键盘自然分层在本窗口之上，
        // 不存在“键盘盖在弹窗下、按键点不动”的问题。
        // PopupWindow#setTouchModal 自 API 29（Q）才公开（此前为 @hide），Android 7/8 直接调用会
        // NoSuchMethodError，故低版本保持默认 touch-modal=true：本弹窗被包装层铺满整屏，屏内
        // 触摸本就全部落在窗口矩形内、照旧派发到本窗口，拖拽（DragFrameLayout.handleDrag）与
        // 点卡/点聊天框（resolveGestureTarget 将事件在进程内转发进 Activity decor 树）都不依赖
        // FLAG_NOT_TOUCH_MODAL，因此默认值不影响这两项行为；唯一受影响的是窗口未铺满屏幕而留在
        // 窗口外的那条窄带（拖拽位被当作窗口偏移回放时才会出现），见下方不回放窗口偏移的处理
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            popupWindow.setTouchModal(false);
        }

        // 输入法分层：本窗口获焦后即为 IME 目标，键盘天然分层在其上方；低版本
        // （Android 11 及以下）键盘恒在所有应用窗口之上，同样无需额外设置。
        // 包装层统一应用的 INPUT_METHOD_NEEDED 在获焦窗口上是空操作，不再手动覆盖

        draggableHelper = new DraggablePopupHelper(context, DIALOG_ID);
        // 竖屏宽铺满屏宽且高与宽相等（正方形），转回横屏恢复设计宽高比（用户规格）
        draggableHelper.setupDraggablePopup(popupWindow, customView, popupWidth, popupHeight, true);
        // 大厅聊天行装进本弹窗自己的窗口（用户规格：聊天行与等待弹窗是同一个布局/同一个窗口）：
        // 行作为包装层（铺满弹窗窗口）的底部子视图贴住窗口底缘，面板让出底部行高；
        // 窗口获焦 + ADJUST_RESIZE，键盘抬起时整个窗口连同聊天行、面板一起被顶到键盘之上
        attachPwChatRow(popupWindow, customView);
        // 用户规格：本 dialog 保持可按住拖动（默认居中，拖到别处后留在原处）；
        // 聊天行钉在窗口底缘不随面板拖动，面板拖到哪都不会把行带离屏幕底部
        draggableHelper.setDragEnabled(popupWindow, true);
        // 聊天行必须恒贴屏幕真实底缘：拖拽记忆位会被 showPopup 回放成全窗窗口的绝对偏移，
        // 把整窗连同聊天行推出屏幕底（低版本还会在窗口外留下 ACTION_OUTSIDE 窄带）。
        // 不一致回放记忆位，一律按整屏居中显示（退出时 releaseOnExit 本就会清位）
        draggableHelper.clearSavedPosition();

        loadLastDeckInfo();

        deckSelectorDialog = new DeckSelectorDialog(context);
        deckSelectorDialog.setDisableOperationButtons(true);
        deckSelectorDialog.setOnDeckSelectedListener(new DeckSelectorDialog.OnDeckSelectedListener() {
            @Override
            public void onDeckSelected(String deckPath, String deckName, String categoryName) {
                if (deckPickTarget >= 1) {
                    // Solo mode: 当前正在为席位 1/2/3 选卡，写入 soloSeatDeckPaths/Names；
                    // slot1 同步旧字段以保持旧有 sendDeckIfLoaded 逻辑兼容；
                    // 不污染本地默认卡组与 AppsSettings.lastDeckPath
                    int seat = deckPickTarget;
                    soloSeatDeckPaths[seat] = deckPath;
                    soloSeatDeckNames[seat] = deckName;
                    // 将卡组名作为玩家名展示在席位上（代替默认玩家名，对齐需求描述）
                    setPlayerName(seat, deckName);
                    // 席位已选定卡组 → 其后的准备勾选框自动打勾（solo 席位“准备”=已选卡组）；
                    // 重估开始按钮：所有所需席位选齐即可开始
                    setSoloSeatChecked(seat, true);
                    updateStartButtonState();
                    if (listener != null) listener.onSoloSeatDeckUpdated(seat, deckName, deckPath);
                    return;
                }
                currentDeckPath = deckPath;
                currentDeckName = deckName;
                currentDeckCategory = categoryName;
                AppsSettings.get().setLastDeckPath(deckPath);
                updateDeckButtonText();
                // Solo 下我方卡组名同步射向 engine.soloSeatDeckNames[0]，enterDuelingUI 时同对方选完的
                // slot1 一并写回 GameTopInfo（非 solo 不写，不影响协议回显昵称）
                if (soloMode) {
                    soloSeatDeckNames[0] = deckName;
                    soloSeatDeckPaths[0] = deckPath;
                    updateStartButtonState();
                    if (listener != null) listener.onSoloSeatDeckUpdated(0, deckName, deckPath);
                }
                // 选择卡组仅更新本地状态，不再自动发卡/进入准备流程；
                // 发卡（准备第一步）推迟到点击"准备"(btnPwReady) 或勾选自选框时由 sendDeckIfLoaded() 统一触发

            }

            @Override
            public void onCancelled() {
            }
        });

        // 再次点击"选择卡组"按钮收起已展开的卡组选择窗（切换式交互）
        btnPwDeckSelect.setOnClickListener(v -> {
            if (deckSelectorDialog == null) return;
            if (aiDeckSelectDialog != null) aiDeckSelectDialog.dismiss();
            if (deckSelectorDialog.isShowing()) {
                deckSelectorDialog.dismiss();
            } else {
                deckPickTarget = 0;
                showDeckSelectorOverlay(deckSelectorDialog);
            }
        });

        btnPwExitWaiting.setOnClickListener(v -> {
            if (listener != null) listener.onExitWaiting();
        });

        setupSelfReadyInteraction();

        btnPwDuelistMode.setOnClickListener(v -> {
            boolean isSpectator = (selfPos >= 4);
            // TAG：已勾选准备时不可切席（服务端 TagDuel::ToDuelist 对已准备席位直接拒绝，
            // 按钮同态已置灰，此处兜底防误触）；非 TAG：决斗者不可切席，只有观战者可入座
            if (!isSpectator && (isSelfReady || !isTagMode)) return;
            int targetPos;
            if (isSpectator) {
                targetPos = findFirstEmptyPos();
            } else {
                targetPos = findNextEmptyPos(selfPos);
            }
            if (targetPos >= 0) {
                boolean wasReady = isSelfReady;
                String selfName;
                final int fromPos = selfPos;
                if (isSpectator) {
                    selfName = getPlayerName(targetPos);
                } else {
                    selfName = getPlayerName(selfPos);
                    // 在显的表情气泡随本玩家跟到新席位继续显示（用户规格：总显示时长不变）
                    if (isTagMode) moveSeatEmote(fromPos, targetPos);
                    setPlayerName(targetPos, selfName);
                    setPlayerReady(targetPos, wasReady);
                }
                selfPos = targetPos;
                isSelfReady = wasReady;
                // TAG 切席：原位置清空玩家 ID、背景随空名还原为未占位态；必须放在 selfPos 更新后，否则 setPlayerReady 会把 isSelfReady 改回未准备
                if (!isSpectator && isTagMode) {
                    setPlayerName(fromPos, "");
                    setPlayerReady(fromPos, false);
                }
                updateSelfCheckboxInteractivity();
                if (listener != null) listener.onPlayerWaitingToDuelist();
                btnPwSpectatorMode.setEnabled(true);
                if (btnPwReady != null) btnPwReady.setVisibility(View.VISIBLE);
                refreshPlayerDisplay();
            }
        });

        btnAiSummon.setOnClickListener(v -> showAiDeckSelect());

        btnPwSpectatorMode.setOnClickListener(v -> {
            String selfName = "";
            if (selfPos < 4) {
                selfName = getPlayerName(selfPos);
                setPlayerName(selfPos, "");
                setPlayerReady(selfPos, false);
                isSelfReady = false;
            }
            CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
            for (CheckBox checkbox : checkboxes) {
                if (checkbox != null) {
                    checkbox.setEnabled(false);
                    checkbox.setClickable(false);
                    checkbox.setOnCheckedChangeListener(null);
                }
            }
            selfPos = 7;
            if (!selfName.isEmpty()) {
                addObserver(selfName);
            }
            if (listener != null) listener.onPlayerWaitingToObserver();
            btnPwSpectatorMode.setEnabled(false);
            if (btnPwReady != null) btnPwReady.setVisibility(View.INVISIBLE);
            // →决斗者键的可用态（观战席位恒可入座）由 refreshPlayerDisplay 统一重估
            refreshPlayerDisplay();
        });

        resetRoomInfo();
        resetPlayerWaitingState();
        setupKickButtons();
        setupStartButton();
        // 脚本/卡数据加载进度（用户规格）：建主进入等待界面即拉起引擎预热并在界面内
        // 显示加载百分比；就绪前“开始”按钮保持置灰
        startScriptLoadMonitor();

        draggableHelper.showPopup(popupWindow, anchorView);
        // 弹窗与大厅聊天行同窗：键盘抬起/收起由本窗口 ADJUST_RESIZE 原生处理，
        // 不做任何额外抬升/还原下发（单一控制器，不闪动）
        if (listener != null) listener.onPlayerWaitingShown();
        // 一键人机（模拟起手 → 人机测试）：界面就绪后自动上传卡组并准备（内部会等入房回执先落地），
        // 人机席位就绪、开始键首次点亮时由 updateStartButtonState 里的 autoStartIfReady 自动开局
        if (autoStartBotDuel) {
            customView.post(this::triggerAutoReadyForBotDuel);
        }
    }

    protected void initPlayerWaitingViews(View root) {
        etPwPlayer1Name = root.findViewById(R.id.et_player1_name);
        etPwPlayer2Name = root.findViewById(R.id.et_player2_name);
        etPwPlayer3Name = root.findViewById(R.id.et_player3_name);
        etPwPlayer4Name = root.findViewById(R.id.et_player4_name);
        bindSeatEmoteBubbles(root);
        chkPwPlayer1Ready = root.findViewById(R.id.chk_player1_ready);
        chkPwPlayer2Ready = root.findViewById(R.id.chk_player2_ready);
        chkPwPlayer3Ready = root.findViewById(R.id.chk_player3_ready);
        chkPwPlayer4Ready = root.findViewById(R.id.chk_player4_ready);
        btnPwDuelistMode = root.findViewById(R.id.btn_duelist_mode);
        btnAiSummon = root.findViewById(R.id.btn_ai_summon);
        btnPwSpectatorMode = root.findViewById(R.id.btn_spectator_mode);
        btnPwReady = root.findViewById(R.id.btn_ready);
        btnPwDeckSelect = root.findViewById(R.id.btn_deck_select);
        btnPwExitWaiting = root.findViewById(R.id.btn_exit_waiting);
		p2pShareButton = root.findViewById(R.id.btn_p2p_share);
		p2pShareButton.setOnClickListener(v -> shareP2pRoom());
        btnPwStartGame = root.findViewById(R.id.btn_start_game);
        btnPwKickPlayer1 = root.findViewById(R.id.btn_kick_player1);
        btnPwKickPlayer2 = root.findViewById(R.id.btn_kick_player2);
        btnPwKickPlayer3 = root.findViewById(R.id.btn_kick_player3);
        btnPwKickPlayer4 = root.findViewById(R.id.btn_kick_player4);
        tvRoomInfo = root.findViewById(R.id.tv_room_info);
        tvWatchCount = root.findViewById(R.id.tv_watch_count);
        tvDeckSelectLabel = root.findViewById(R.id.tv_deck_select_label);
        layoutTagPlayers = root.findViewById(R.id.layout_tag_players);
        bindScriptLoadingViews(root);

        // 界面文字统一复用 gframe 既有系统字符串（1251 →决斗者、1252 →观战、
        // 1215 开始、1210 退出、1254 卡组选择），XML 中的中文仅作兜底
        if (btnPwDuelistMode != null)
            btnPwDuelistMode.setText(mStringManager.getSystemString(1251, "→决斗者"));
        // 初态先按当前席位/准备态推算（房间信息与 TYPE_CHANGE 到达后会再刷）
        updateDuelistModeButtonState();
        if (btnAiSummon != null) {
            btnAiSummon.setText(R.string.btn_ai_summon);
            // 用户规格：/ai 呼叫 Bot 仅房主可见；TYPE_CHANGE 可能早于本窗创建，先按当前房主态初始化
            btnAiSummon.setVisibility(isHost ? View.VISIBLE : View.GONE);
            // 可用性：仅席位有空缺时可用，满员置灰（状态可能早于本窗到达，先按当前席位初始化）
            updateAiSummonButtonState();
        }
        if (btnPwSpectatorMode != null)
            btnPwSpectatorMode.setText(mStringManager.getSystemString(1252, "→观战"));
        if (btnPwStartGame != null)
            btnPwStartGame.setText(mStringManager.getSystemString(1215, "开始"));
        if (btnPwExitWaiting != null)
            btnPwExitWaiting.setText(mStringManager.getSystemString(1210, "退出"));
        if (tvDeckSelectLabel != null)
            tvDeckSelectLabel.setText(mStringManager.getSystemString(1254, "卡组选择："));

        if (tvWatchCount != null) {
            tvWatchCount.setOnClickListener(v -> showWatchersToast());
        }
    }
    /** 点击“/ai”：首项为“随机-不指定”，其余为符合房间禁卡表且在 bot.conf 有人机名的卡组；确定后由宿主发送 /ai [卡组名]。 */
    protected void showAiDeckSelect() {
        // 席位已满（按钮已置灰）时不再展开：避免选择窗先展开、期间席位被填满后仍发出无效 /ai
        if (btnAiSummon != null && !btnAiSummon.isEnabled()) return;
        if (deckSelectorDialog != null && deckSelectorDialog.isShowing()) deckSelectorDialog.dismiss();
        List<AiDeckUtil.AiDeckOption> decks = new ArrayList<>();
        decks.add(new AiDeckUtil.AiDeckOption(context.getString(R.string.ai_deck_random), ""));
        // 用户规格：新游戏UI 的 bot.conf 直接读 assets（物化到缓存后的文件，本地缺失不影响）
        decks.addAll(AiDeckUtil.loadNamedCompliantDecks(
                BotUtil.getAssetBotConfFile(),
                resolveRoomLimitList()));
        if (aiDeckSelectDialog == null) {
            aiDeckSelectDialog = new AiDeckSelectDialog(context);
            aiDeckSelectDialog.setOnDeckSelectedListener(deckName -> {
                if (listener != null) listener.onAiSummonRequested(deckName);
            });
        }
        // 与 P2 选卡组窗同口径：同窗 overlay 恒在等待面板/聊天行之上，显示期间父窗控件不可点，
        // 可拖动且每次打开回默认居中；模态期间先收键盘，避免按键继续写进背后的聊天框
        hidePwLobbyKeyboard();
        aiDeckSelectDialog.showAsOverlay(DraggablePopupHelper.popupOverlayHost(popupWindow),
                btnAiSummon, decks, getBanlistName(roomLflist));
    }

    /** 当前房间禁卡表限制表（与服务器 DeckChecker 同口径两表反查）；N/A、未收录或空表返回 null（无禁限）。 */
    protected LimitList resolveRoomLimitList() {
        return AiDeckUtil.resolveLimitList(roomLflist);
    }

    public void updateRoomInfo(int lflist, int rule, int mode, int duelRule,
                               int noCheckDeck, int noShuffleDeck,
                               int startLp, int startHand, int drawCount, int timeLimit) {
        roomLflist = lflist;
        StringBuilder sb = new StringBuilder();
        sb.append(mStringManager.getSystemString(1226, "禁限卡表：")).append(getBanlistName(lflist)).append("\n");
        sb.append(mStringManager.getSystemString(1225, "卡片允许：")).append(getCardAllowedName(rule)).append("\n");

        String duelModeText;
        switch (mode) {
            case 0:
                duelModeText = mStringManager.getSystemString(1244, "单局模式");
                break;
            case 1:
                duelModeText = mStringManager.getSystemString(1245, "比赛模式");
                break;
            case 2:
                duelModeText = mStringManager.getSystemString(1246, "TAG");
                break;
            default:
                duelModeText = "unknown mode";
        }
        sb.append(mStringManager.getSystemString(1227, "决斗模式：")).append(duelModeText).append("\n");

        if (timeLimit > 0) {
            sb.append(mStringManager.getSystemString(1237, "回合时间：")).append(timeLimit).append("\n");
        }

        sb.append("==========\n");
        sb.append(mStringManager.getSystemString(1231, "初始基本分：")).append(startLp).append("\n");
        sb.append(mStringManager.getSystemString(1232, "初始手卡数：")).append(startHand).append("\n");
        sb.append(mStringManager.getSystemString(1233, "每回合抽卡：")).append(drawCount).append("\n");

        if (duelRule != 5) {
            sb.append("*").append(getDuelRuleName(duelRule)).append("\n");
        }
        if (noCheckDeck != 0) {
            sb.append("*").append(mStringManager.getSystemString(1229, "不检查卡组")).append("\n");
        }
        if (noShuffleDeck != 0) {
            sb.append("*").append(mStringManager.getSystemString(1230, "不洗切卡组")).append("\n");
        }

        if (tvRoomInfo != null) tvRoomInfo.setText(sb.toString());

        isTagMode = (mode == 2);

        if (layoutTagPlayers != null) {
            layoutTagPlayers.setVisibility(mode == 2 ? View.VISIBLE : View.INVISIBLE);
        }
        // 决斗模式变化决定→决斗者键是否允许切席（TAG 未准备可切，非 TAG 仅观战者可入座）
        updateDuelistModeButtonState();
        updateStartButtonState();
    }
    public void updateTypeChange(int selfType, boolean isTag, boolean isHost) {
        selfPos = selfType;
        this.isHost = isHost;
		if (btnPwExitWaiting != null) {
			View share = ((View) btnPwExitWaiting.getParent()).findViewById(R.id.btn_p2p_share);
			GameEngine engine = context instanceof YGOProActivity ? ((YGOProActivity) context).getEngine() : null;
			if (share != null) share.setVisibility(isHost && engine != null
					&& engine.isLocalHostedRoom() && engine.p2pHostingEnabled ? View.VISIBLE : View.GONE);
		}
        this.isTagMode = isTag;
        updateSelfCheckboxInteractivity();

        if (selfType < 4) {
            if (btnPwReady != null) btnPwReady.setEnabled(true);
        } else {
            if (btnPwReady != null) btnPwReady.setEnabled(false);
        }

        if (selfType >= 4) {
            if (btnPwReady != null) btnPwReady.setVisibility(View.INVISIBLE);
            if (btnPwSpectatorMode != null) {
                btnPwSpectatorMode.setEnabled(false);
                btnPwSpectatorMode.setTextColor(Color.GRAY);
            }
        } else {
            if (btnPwReady != null) btnPwReady.setVisibility(View.VISIBLE);
            if (btnPwSpectatorMode != null) {
                btnPwSpectatorMode.setEnabled(true);
                btnPwSpectatorMode.setTextColor(Color.WHITE);
            }
        }
        // “→决斗者”可用性统一由席位/准备态推算（用户规格：TAG 已准备不可切席，取消准备恢复；
        // 非 TAG 决斗者不可切席，观战者可入座）
        updateDuelistModeButtonState();

        if (selfType >= 4 && tvWatchCount != null) {
            tvWatchCount.setVisibility(View.VISIBLE);
        }

        if (btnPwStartGame != null) {
            btnPwStartGame.setVisibility(isHost ? View.VISIBLE : View.INVISIBLE);
        }
        // 用户规格：/ai 呼叫 Bot 仅房主可用（非房主隐藏；转让房主时随 STOC_TYPE_CHANGE 回显即时显示/隐藏）
        if (btnAiSummon != null) {
            btnAiSummon.setVisibility(isHost ? View.VISIBLE : View.GONE);
        }
        updateStartButtonState();

        if (isHost) {
            if (btnPwKickPlayer1 != null) btnPwKickPlayer1.setVisibility(View.VISIBLE);
            if (btnPwKickPlayer2 != null) btnPwKickPlayer2.setVisibility(View.VISIBLE);
            if (btnPwKickPlayer3 != null) btnPwKickPlayer3.setVisibility(View.VISIBLE);
            if (btnPwKickPlayer4 != null) btnPwKickPlayer4.setVisibility(View.VISIBLE);
        } else {
            if (btnPwKickPlayer1 != null) btnPwKickPlayer1.setVisibility(View.INVISIBLE);
            if (btnPwKickPlayer2 != null) btnPwKickPlayer2.setVisibility(View.INVISIBLE);
            if (btnPwKickPlayer3 != null) btnPwKickPlayer3.setVisibility(View.INVISIBLE);
            if (btnPwKickPlayer4 != null) btnPwKickPlayer4.setVisibility(View.INVISIBLE);
        }
    }
    protected void loadLastDeckInfo() {
        AppsSettings settings = AppsSettings.get();
        currentDeckCategory = settings.getLastCategory();
        currentDeckName = settings.getLastDeckName();
        currentDeckPath = settings.getLastDeckPath();
        // 一键人机（模拟起手 → 人机测试）：本局我方卡组取宿主显式传入的那份，不按
        // “上次分类 + 上次卡组名”重拼路径（预加载/缓存目录的卡组拼不回原路径，
        // 会被下面的默认选卡逻辑换成另一份卡组）
        if (!TextUtils.isEmpty(preferredDeckPath) && DeckUtil.ydkExists(preferredDeckPath)) {
            currentDeckPath = preferredDeckPath;
            currentDeckName = DeckUtil.ydkDisplayName(preferredDeckPath);
            currentDeckCategory = DeckUtil.getDeckTypeName(preferredDeckPath);
            updateDeckButtonText();
            return;
        }

        // 进入等待界面时，需要保证选中的是一个可用于对战的卡组。以下情形视为“无有效最后卡组”，
        // 需默认选中一个可用卡组：
        //   1) 最后分类是“卡包展示”（其卡组不可用于对战）；
        //   2) 首次安装/无 last category & last deck：分类仍是默认值、或按路径拼出的卡组文件不存在。
        // 默认选取顺序：未分类卡组第一个 → 未分类无卡组则人机卡组第一个 → 均无则清空回退“请选择卡组”。
        // 选中后写回 setLastDeckPath，使随后展开的 DeckSelectorDialog 默认停在该分类并加载其卡组。
        // 此逻辑仅在 PlayerWaitingDialog 生效，不影响其他入口的卡组选择。
        boolean packCategory = TextUtils.equals(context.getString(R.string.category_pack), currentDeckCategory);
        boolean invalidDeck = currentDeckPath == null || currentDeckPath.isEmpty()
                || !DeckUtil.ydkExists(currentDeckPath);
        if (packCategory || invalidDeck) {
            DeckFile defaultDeck = pickDefaultDeck(settings);
            if (defaultDeck != null) {
                currentDeckPath = defaultDeck.getPath();
                currentDeckName = defaultDeck.getName();
                currentDeckCategory = defaultDeck.getTypeName();
                // setLastDeckPath 依据卡组路径重新写入最后分类与最后卡组名，
                // 使随后展开的 DeckSelectorDialog 默认选中该分类并加载其卡组
                settings.setLastDeckPath(currentDeckPath);
            } else {
                // 未分类与人机卡组均无卡组：清空选择，等待界面回退到"请选择卡组"
                currentDeckPath = "";
                currentDeckName = "";
                currentDeckCategory = "";
            }
        }

        updateDeckButtonText();
    }

    /** 默认卡组选取：未分类卡组第一个优先，未分类无卡组时回退人机卡组第一个；均无返回 null。 */
    protected DeckFile pickDefaultDeck(AppsSettings settings) {
        List<DeckFile> uncatDecks = DeckUtil.getDeckList(settings.getDeckDir());
        if (uncatDecks != null && !uncatDecks.isEmpty()) {
            return uncatDecks.get(0);
        }
        List<DeckFile> aiDecks = DeckUtil.getDeckList(settings.getAiDeckDir());
        if (aiDecks != null && !aiDecks.isEmpty()) {
            return aiDecks.get(0);
        }
        return null;
    }
    protected void setupSelfReadyInteraction() {
        CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
        for (CheckBox checkbox : checkboxes) {
            if (checkbox == null) continue;
            checkbox.setEnabled(false);
            checkbox.setClickable(false);
        }

        if (btnPwReady != null) {
            btnPwReady.setOnClickListener(v -> {
                if (!isSelfReady) {
                    if (!sendDeckIfLoaded()) {
                        SafeToast.show(context, mStringManager.getSystemString(1406, "无效卡组。"), Toast.LENGTH_SHORT);
                        return;
                    }
                    isSelfReady = true;
                    btnPwReady.setText(mStringManager.getSystemString(1219, "取消准备"));
                    btnPwReady.setPressed(true);
                    updateDeckSelectButtonState();
                    if (listener != null) listener.onPlayerWaitingReady();
                } else {
                    isSelfReady = false;
                    btnPwReady.setText(mStringManager.getSystemString(1218, "点击准备"));
                    btnPwReady.setPressed(false);
                    updateDeckSelectButtonState();
                    if (listener != null) listener.onPlayerWaitingNotReady();
                }
                // 修复：主机自身没有 STOC_PLAYER_CHANGE 回显回路，点准备按钮后必须静默同步
                // 自身 checkbox，否则 updateStartButtonState 判定主机位永远未勾选，
                // 开始按钮永远无法恢复可用（远端玩家经 handlePlayerChange 回显无此问题）
                syncSelfCheckboxAndStartState(checkboxes);
                // 准备态变化后重估→决斗者键：TAG 已准备不可切席，取消准备后恢复
                updateDuelistModeButtonState();
            });
        }
    }
    /**
     * solo：点击开始时按席位顺序 0..required-1 原子上传全部卡组。
     * 先全部解析校验（任一无效即整体失败、不发送任何一份），再依序发送，确保服务端
     * decks[targetSlot=soloDeckCount++] 按席位顺序落位并在收齐 required 份后自动 ready。
     */
    protected boolean soloCommitDecksForStart() {
        int required = requiredSoloSeats();
        List<List<List<Integer>>> parsed = new ArrayList<>(required);
        for (int seat = 0; seat < required; seat++) {
            List<List<Integer>> sec = parseDeckSections(soloSeatDeckPaths[seat]);
            if (sec == null) {
                SafeToast.show(context, soloSeatHasDeck(seat)
                        ? mStringManager.getSystemString(1406, "无效卡组")
                        : mStringManager.getSystemString(1301, "请先选择卡组"), Toast.LENGTH_SHORT);
                return false;
            }
            parsed.add(sec);
        }
        for (int seat = 0; seat < required; seat++) {
            List<List<Integer>> sec = parsed.get(seat);
            if (listener != null) listener.onPlayerWaitingDeckUpdate(seat, sec.get(0), sec.get(1), sec.get(2));
        }
        return true;
    }

    /** 由外部（MainMenuNavigator.showPlayerWaiting）在建主完成后同步开/关 solo UI */
    public void setSoloMode(boolean solo) {
        this.soloMode = solo;
        // solo 开关直接决定席位是否遮蔽（见 seatDisplayName 的 solo 例外），而建主入口都是先
        // setPlayerName 再本方法，早写入的席位文本是按非 solo 算的，需按新模式重渲染一次
        refreshSeatNames();
        // 子标签与对方选卡按钮在 initPlayerWaitingViews 中已统一置为 GONE，此处不再恢复；
        // solo 时席位自行接收选卡交互，非 solo 时则当任何玩家自己发送 STC_DECK_UPDATE。
        if (solo) {
            setupSoloSeatClickHandlers();
            // 席位 0（房主自身）的卡组路径此前只在 onDeckSelected 且当时 soloMode 已为 true 时
            // 写入；而本方法由建主流程在 show()（含 loadLastDeckInfo）之后才调用，沿用“上次卡组”
            // 开局时房主不会再点一次选卡，soloSeatDeckPaths[0] 便恒为空 → soloAllSeatsHaveDeck()
            // 永假 → 全部席位准备后开始按钮仍永久置灰。故在此把已加载的 currentDeck* 回填到席位 0。
            if (!soloSeatHasDeck(0) && currentDeckPath != null && !currentDeckPath.isEmpty()) {
                soloSeatDeckPaths[0] = currentDeckPath;
                soloSeatDeckNames[0] = currentDeckName == null ? "" : currentDeckName;
                // 席位“准备”= 已选卡组：回填后同步打勾，避免视觉上“席位 0 没准备”
                setSoloSeatChecked(0, true);
                if (listener != null)
                    listener.onSoloSeatDeckUpdated(0, soloSeatDeckNames[0], soloSeatDeckPaths[0]);
            }
        } else {
            clearSoloSeatClickHandlers();
        }
        // 无论回填是否发生都要重估：非 solo→solo 的切换本身就会改变判定分支
        updateStartButtonState();
    }

    /** Solo 模式下给 etPwPlayer2/3/4Name 三个席位名字框安装点击选卡回调：
     *  点击后以对应席位为 deckPickTarget 开 DeckSelectorDialog；选中后 onDeckSelected
     *  将卡组名写回席位，并把路径缓存到 soloSeatDeckPaths[seat]。 */
    protected void setupSoloSeatClickHandlers() {
        if (etPwPlayer2Name != null) {
            etPwPlayer2Name.setClickable(true);
            etPwPlayer2Name.setHint(R.string.select_deck);
            etPwPlayer2Name.setOnClickListener(v -> openDeckSelectorForSeat(1));
        }
        if (etPwPlayer3Name != null) {
            etPwPlayer3Name.setClickable(true);
            etPwPlayer3Name.setHint(R.string.select_deck);
            etPwPlayer3Name.setOnClickListener(v -> openDeckSelectorForSeat(2));
        }
        if (etPwPlayer4Name != null) {
            etPwPlayer4Name.setClickable(true);
            etPwPlayer4Name.setHint(R.string.select_deck);
            etPwPlayer4Name.setOnClickListener(v -> openDeckSelectorForSeat(3));
        }
    }

    protected void clearSoloSeatClickHandlers() {
        if (etPwPlayer2Name != null) { etPwPlayer2Name.setOnClickListener(null); etPwPlayer2Name.setClickable(false); etPwPlayer2Name.setHint((CharSequence) null); }
        if (etPwPlayer3Name != null) { etPwPlayer3Name.setOnClickListener(null); etPwPlayer3Name.setClickable(false); etPwPlayer3Name.setHint((CharSequence) null); }
        if (etPwPlayer4Name != null) { etPwPlayer4Name.setOnClickListener(null); etPwPlayer4Name.setClickable(false); etPwPlayer4Name.setHint((CharSequence) null); }
    }

    protected void openDeckSelectorForSeat(int seat) {
        if (deckSelectorDialog == null) return;
        if (aiDeckSelectDialog != null) aiDeckSelectDialog.dismiss();
        if (deckSelectorDialog.isShowing() && deckPickTarget == seat) {
            deckSelectorDialog.dismiss();
        } else {
            if (deckSelectorDialog.isShowing()) deckSelectorDialog.dismiss();
            deckPickTarget = seat;
            showDeckSelectorOverlay(deckSelectorDialog);
        }
    }

    /**
     * 卡组选择子窗以本弹窗窗口内的同窗 overlay 显示（与 P2 选卡组窗同一套口径）：恒在等待面板
     * 与聊天行之上，显示期间面板外点击被全屏容器拦住，仍可拖动，每次打开回默认居中；父窗未在显/
     * 包装层不可用时内部退回独立 PopupWindow 路径。模态期间先收键盘，避免按键继续写进背后的聊天框。
     */
    private void showDeckSelectorOverlay(DeckSelectorDialog dialog) {
        hidePwLobbyKeyboard();
        dialog.showAsOverlay(DraggablePopupHelper.popupOverlayHost(popupWindow));
    }
    protected void setupKickButtons() {
        if (btnPwKickPlayer1 != null) btnPwKickPlayer1.setOnClickListener(v -> sendKickPacket(0));
        if (btnPwKickPlayer2 != null) btnPwKickPlayer2.setOnClickListener(v -> sendKickPacket(1));
        if (btnPwKickPlayer3 != null) btnPwKickPlayer3.setOnClickListener(v -> sendKickPacket(2));
        if (btnPwKickPlayer4 != null) btnPwKickPlayer4.setOnClickListener(v -> sendKickPacket(3));
    }

    protected void sendKickPacket(int pos) {
        if (!isHost) return;
        if (soloMode) {
            // solo 虚拟席位无真实玩家可踢：kick 按钮 = 清除该席位已选卡组与展示名、
            // 取消打勾，并重估开始按钮（不再发送网络踢人包）
            clearSoloSeatDeck(pos);
            return;
        }
        String playerName = getPlayerName(pos);
        if (playerName.isEmpty()) return;
        if (pos == selfPos) return;
        if (listener != null) listener.onKickPlayerRequested(pos);
    }

    /** solo：清除席位 seat 的卡组选择（路径/名称置空、席位名清空恢复 hint、取消勾选）并重估开始按钮。 */
    protected void clearSoloSeatDeck(int seat) {
        if (seat < 0 || seat >= soloSeatDeckPaths.length) return;
        if (seat == 0) {
            // 房主自身席位：清空本地卡组选择（卡组选择按钮回到“请选择卡组”）
            soloSeatDeckPaths[0] = "";
            soloSeatDeckNames[0] = "";
            currentDeckPath = "";
            currentDeckName = "";
            currentDeckCategory = "";
            updateDeckButtonText();
        } else {
            soloSeatDeckPaths[seat] = "";
            soloSeatDeckNames[seat] = "";
            setPlayerName(seat, "");
        }
        setSoloSeatChecked(seat, false);
        updateStartButtonState();
        // 同步引擎侧席位名/路径缓存（换 side 载入、GameTopInfo 展示）一并清空
        if (listener != null) listener.onSoloSeatDeckUpdated(seat, "", "");
    }
    protected void setupStartButton() {
        if (btnPwStartGame != null) {
            btnPwStartGame.setOnClickListener(v -> {
                // Solo：开始即按席位顺序原子上传全部所需卡组（服务端收齐后自动 ready），
                // 再发开始；任一席位缺卡/无效则中止并不发送，保持按钮可再次点击。
                if (soloMode && !soloCommitDecksForStart()) {
                    return;
                }
                if (listener != null) listener.onStartGameRequested();
            });
            btnPwStartGame.setEnabled(false);
            btnPwStartGame.setTextColor(Color.GRAY);
        }
    }

    // === 大厅聊天行（等待界面显示期间接管聊天；装在本弹窗自己的窗口里，与面板同窗同帧抬高） ===

    /** 输入框当前是否为检索态（停用聊天）：发送走关键词卡片列表、保留查询词，与决斗行同源 */
    private boolean pwChatSearchMode;
    /** 本弹窗当前绑定的大厅聊天行实例：重复绑定同一行时只重刷图标/形态，不清草稿 */
    private View pwChatRowView;

    /**
     * 把大厅聊天行装进等待弹窗自己的窗口（用户规格：聊天行与等待弹窗是同一个布局/同一个
     * 窗口，键盘抬起时一起抬高，弹窗不会遮住聊天行）：
     * <ul>
     *   <li>行作为包装层（DragFrameLayout，铺满弹窗窗口）的底部子视图、gravity=BOTTOM
     *       钉在窗口底缘——无键盘时即屏幕最底缘，与决斗底部行同位；</li>
     *   <li>面板（包装层 child 0）底部外边距让出整条行高：键盘抬起窗口变矮时面板居中
     *       区域排除行带，底边不会压到行上；</li>
     *   <li>行登记为包装层「钉底子视图」：拖拽平移只作用于面板，行始终贴住窗口底缘；</li>
     *   <li>窗口获焦 + ADJUST_RESIZE：输入框在本窗口，键盘抬起时 WMS 把整个弹窗窗口
     *       压到键盘之上，行随底边上移、面板在剩余区域居中——同窗同帧抬高，绝无互相遮挡。</li>
     * </ul>
     */
    private void attachPwChatRow(PopupWindow popup, View panel) {
        View root = popup == null ? null : popup.getContentView();
        if (!(root instanceof ViewGroup)) return;
        ViewGroup wrapper = (ViewGroup) root;
        View row = wrapper.findViewById(R.id.layout_pw_chat_row);
        if (row == null) {
            row = LayoutInflater.from(context).inflate(R.layout.layout_lobby_chat_row, wrapper, false);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            wrapper.addView(row, lp);
        }
        // 面板让出底部行高：居中区域排除聊天行，窗口再矮面板底边也不会压到行上
        if (panel != null && panel.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams plp = (FrameLayout.LayoutParams) panel.getLayoutParams();
            int rowH = context.getResources().getDimensionPixelSize(R.dimen.lobby_chat_row_height);
            if (plp.bottomMargin != rowH) {
                plp.bottomMargin = rowH;
                panel.setLayoutParams(plp);
            }
        }
        // 行钉在窗口底缘：拖拽只移动面板，行不动
        DraggablePopupHelper.setPinnedChild(popup, row);
        // 包装层初始化时按「面板无输入框」把窗口置为非获焦：行已入窗，改回获焦，
        // 输入法才会以本窗口为目标并按 ADJUST_RESIZE 压缩它
        popup.setFocusable(true);
        // 点面板空白处收键盘（按钮/输入框自己消费触摸，不受影响）
        if (panel != null) {
            panel.setOnTouchListener((v, e) -> {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) hidePwLobbyKeyboard();
                return false;
            });
        }
        setupPwChatRow();
    }

    /**
     * 绑定大厅聊天行（layout_lobby_chat_row，已装在本弹窗窗口的包装层底缘）：
     * 设置 / 音乐开关 / 表情 / 聊天开关 四键与决斗底部行同源，输入框发送走大厅聊天。
     * <p>输入框在本弹窗窗口内（窗口获焦）：点按即由系统正常聚焦并唤起输入法，
     * 下面显式唤起只作偶发不弹时的兜底；键盘抬起由 ADJUST_RESIZE 整窗让位。
     */
    void setupPwChatRow() {
        if (!(context instanceof YGOProActivity)) return;
        final YGOProActivity act = (YGOProActivity) context;
        View root = popupWindow == null ? null : popupWindow.getContentView();
        View row = root == null ? null : root.findViewById(R.id.layout_pw_chat_row);
        if (row == null) return;
        // 重复绑定同一行（如显示后补同步）：只重刷图标/形态，不清草稿
        boolean sameRow = row == pwChatRowView;
        pwChatRowView = row;
        // 竖屏时整行按屏幕底部实际显示范围左右内缩（外边距：行布局区一起让开圆角屏切口）；
        // 横屏由适配工具清空外边距（侧栏布局不属本适配范围）
        ScreenEdgeUtil.applyBottomRowMarginInset(row);
        btnPwLobbySettings = row.findViewById(R.id.btn_pw_lobby_settings);
        btnPwLobbySound = row.findViewById(R.id.btn_pw_lobby_sound);
        btnPwLobbyEmote = row.findViewById(R.id.btn_pw_lobby_emote);
        btnPwLobbyChat = row.findViewById(R.id.btn_pw_lobby_chat);
        etPwLobbyChatInput = row.findViewById(R.id.et_pw_lobby_chat_input);
        if (btnPwLobbySettings != null) {
            btnPwLobbySettings.setOnClickListener(v -> act.showSettingsDialog());
        }
        if (btnPwLobbySound != null) {
            btnPwLobbySound.setOnClickListener(v -> {
                act.toggleSoundMute();
                updatePwLobbySoundIcon();
            });
        }
        if (btnPwLobbyEmote != null) {
            btnPwLobbyEmote.setOnClickListener(v -> act.toggleEmotionDialog(btnPwLobbyEmote));
        }
        if (btnPwLobbyChat != null) {
            btnPwLobbyChat.setOnClickListener(v -> {
                act.toggleChatInput();
                updatePwLobbyChatIcon();
                updatePwChatInputMode();
            });
        }
        updatePwLobbySoundIcon();
        updatePwLobbyChatIcon();
        if (etPwLobbyChatInput == null) return;
        if (!sameRow) etPwLobbyChatInput.setText("");
        // 初始形态按当前聊天开关直接贴上（不触发检索→聊天的清词逻辑）
        pwChatSearchMode = AppsSettings.get().getIntSettings("chkDisableChatting", 0) == 1;
        applyPwChatInputMode();
        etPwLobbyChatInput.setOnClickListener(v -> showPwLobbyKeyboard());
        etPwLobbyChatInput.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) showPwLobbyKeyboard();
            return false;
        });
        etPwLobbyChatInput.setOnEditorActionListener((v, actionId, event) -> {
            boolean isSend = actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN);
            if (isSend) {
                sendPwChatMessage();
                return true;
            }
            return false;
        });
    }

    /** 显式唤起输入法：本窗口已获焦时系统一般自行弹出，此处只作兜底（点按/按下都调） */
    private void showPwLobbyKeyboard() {
        if (etPwLobbyChatInput == null) return;
        etPwLobbyChatInput.post(() -> {
            if (etPwLobbyChatInput == null) return;
            etPwLobbyChatInput.requestFocus();
            InputMethodManager imm = (InputMethodManager)
                    context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm == null) return;
            try {
                if (!imm.showSoftInput(etPwLobbyChatInput, InputMethodManager.SHOW_IMPLICIT)) {
                    imm.showSoftInput(etPwLobbyChatInput, InputMethodManager.SHOW_FORCED);
                }
            } catch (Exception e) {
                android.util.Log.e("PlayerWaitingDialog", "show lobby chat IME error: " + e.getMessage(), e);
            }
        });
    }

    /** 收起大厅输入法并清焦点（退出大厅/释放等待界面时调用） */
    private void hidePwLobbyKeyboard() {
        if (etPwLobbyChatInput == null) return;
        etPwLobbyChatInput.clearFocus();
        InputMethodManager imm = (InputMethodManager)
                context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && etPwLobbyChatInput.getWindowToken() != null) {
            imm.hideSoftInputFromWindow(etPwLobbyChatInput.getWindowToken(), 0);
        }
    }

    /**
     * 按当前聊天开关重贴输入框形态（用户规格：关掉聊天后输入框立刻转为检索态）：
     * 检索态 = 背景下横线 + 文字阴影 + 搜索动作键，聊天态 = 四周描边 + 发送键；与决斗行
     * ChatInputUI#applySearchStyle 同款。检索→聊天的真实翻转时清掉遗留查询词。
     */
    private void updatePwChatInputMode() {
        if (etPwLobbyChatInput == null) return;
        boolean search = AppsSettings.get().getIntSettings("chkDisableChatting", 0) == 1;
        if (pwChatSearchMode && !search) {
            etPwLobbyChatInput.setText("");
        }
        pwChatSearchMode = search;
        applyPwChatInputMode();
    }

    /** 贴输入框形态样式（不动字号/高度：尺寸由 XML 与决斗行同一基准决定） */
    private void applyPwChatInputMode() {
        if (etPwLobbyChatInput == null) return;
        boolean search = pwChatSearchMode;
        // 换背景会带出档案自带内边距，先记后还，两态切换不跳尺寸
        int pl = etPwLobbyChatInput.getPaddingLeft();
        int pt = etPwLobbyChatInput.getPaddingTop();
        int pr = etPwLobbyChatInput.getPaddingRight();
        int pb = etPwLobbyChatInput.getPaddingBottom();
        etPwLobbyChatInput.setBackgroundResource(search
                ? R.drawable.ygopro_search_underline : R.drawable.ygopro_base_background);
        etPwLobbyChatInput.setPadding(pl, pt, pr, pb);
        etPwLobbyChatInput.setShadowLayer(search ? 2f : 0f, 1f, 1f, Color.BLACK);
        etPwLobbyChatInput.setImeOptions(search
                ? EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                : EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        // imeOptions 变更对已连接的输入法不自动生效，持焦时补一次 restartInput 重报键名
        if (etPwLobbyChatInput.hasFocus()) {
            InputMethodManager imm = (InputMethodManager)
                    context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.restartInput(etPwLobbyChatInput);
        }
    }

    /** 发送：聊天态经 CTOS_CHAT（清空并收键盘）；检索态弹关键词卡片列表，保留查询词 */
    private void sendPwChatMessage() {
        if (etPwLobbyChatInput == null) return;
        String message = etPwLobbyChatInput.getText().toString().trim();
        if (message.isEmpty()) return;
        final YGOProActivity act = context instanceof YGOProActivity ? (YGOProActivity) context : null;
        if (pwChatSearchMode) {
            if (act != null && act.getCardDetailPanel() != null) {
                act.getCardDetailPanel().showKeywordSearchResult(message);
            }
            return;
        }
        etPwLobbyChatInput.setText("");
        if (act != null) {
            GameEngine engine = act.getEngine();
            if (engine != null && engine.getClient() != null) {
                engine.sendChat(message);
            }
        }
        hidePwLobbyKeyboard();
    }

    /** 音乐图标：与决斗行同源（开=tPlay、静音=tMute；皮肤纹理缺失回落矢量图） */
    private void updatePwLobbySoundIcon() {
        if (btnPwLobbySound == null) return;
        boolean soundOn = AppsSettings.get().getIntSettings("chkEnableSound", 1) == 1
                || AppsSettings.get().getIntSettings("chkEnableMusic", 1) == 1;
        Bitmap bmp = soundOn ? TextureLoader.get().getPlayTexture() : TextureLoader.get().getMuteTexture();
        if (bmp != null) {
            btnPwLobbySound.setImageBitmap(bmp);
        } else {
            btnPwLobbySound.setImageResource(soundOn ? R.drawable.ic_volume_on : R.drawable.ic_volume_off);
        }
    }

    /** 聊天开关图标：启用聊天=tTalk、停用聊天=搜索图标（对齐决斗行 updateChatIcon 两态） */
    private void updatePwLobbyChatIcon() {
        if (btnPwLobbyChat == null) return;
        boolean disabled = AppsSettings.get().getIntSettings("chkDisableChatting", 0) == 1;
        Bitmap bmp = disabled ? null : TextureLoader.get().getTalkTexture();
        if (bmp != null) {
            btnPwLobbyChat.setImageBitmap(bmp);
        } else {
            btnPwLobbyChat.setImageResource(disabled ? R.drawable.ic_search : R.drawable.rename);
        }
    }

    /**
     * 屏幕旋转重建后按新方向/新圆角重新应用聊天行左右让位（供 Activity 旋转回显调用）：
     * 行在弹窗窗口内、不随 Activity 视图树重建，需主动重算一次外边距。
     */
    void refreshPwChatRowInsets() {
        setupPwChatRow();
    }

    /** 设置变更（声音/聊天开关）后重刷图标与输入框形态（供 GameSettingsApplier 经顶类调用） */
    void refreshPwLobbyIcons() {
        updatePwLobbySoundIcon();
        updatePwLobbyChatIcon();
        updatePwChatInputMode();
    }

    /** 退出等待界面时摘掉大厅聊天行上的监听（行随弹窗窗口一同释放，先摘监听避免残留持有） */
    private void releasePwChatRow() {
        hidePwLobbyKeyboard();
        if (btnPwLobbySettings != null) btnPwLobbySettings.setOnClickListener(null);
        if (btnPwLobbySound != null) btnPwLobbySound.setOnClickListener(null);
        if (btnPwLobbyEmote != null) btnPwLobbyEmote.setOnClickListener(null);
        if (btnPwLobbyChat != null) btnPwLobbyChat.setOnClickListener(null);
        if (etPwLobbyChatInput != null) {
            etPwLobbyChatInput.setText("");
            etPwLobbyChatInput.setOnClickListener(null);
            etPwLobbyChatInput.setOnTouchListener(null);
            etPwLobbyChatInput.setOnEditorActionListener(null);
        }
        btnPwLobbySettings = null;
        btnPwLobbySound = null;
        btnPwLobbyEmote = null;
        btnPwLobbyChat = null;
        etPwLobbyChatInput = null;
        pwChatRowView = null;
    }

    /** 内部跳转（决斗开始/返回主界面）：抑制外部 dismiss 回调后关闭；
     * 弹窗退场动画会延迟触发 onDismiss，抑制标志由回调内消费复位 */
    public void hideForNavigation() {
        stopScriptLoadMonitor();
        hidePwLobbyKeyboard();
        dismissDeckErrorDialog();
        if (aiDeckSelectDialog != null) aiDeckSelectDialog.dismiss();
        if (popupWindow == null) return;
        if (popupWindow.isShowing()) {
            suppressDismiss = true;
            popupWindow.dismiss();
        }
    }

    // 聊天行与面板同窗：键盘抬升/还原完全由窗口 ADJUST_RESIZE 完成，不向 ImePopupAdjuster
    // 登记，也就无需在关闭前撤销抬升。
    // 拖拽位仅在本次等待会话内回放，退出界面由 releaseOnExit 清除，下次进入回默认居中。

    public void dismiss() {
        stopScriptLoadMonitor();
        hidePwLobbyKeyboard();
        hideAllSeatEmotes();
        dismissDeckErrorDialog();
        if (aiDeckSelectDialog != null) aiDeckSelectDialog.dismiss();
        if (popupWindow != null && popupWindow.isShowing()) {
            popupWindow.dismiss();
        }
        if (deckSelectorDialog != null) {
            deckSelectorDialog.dismiss();
        }
    }

    /**
     * 关闭卡组校验失败询问窗：该窗不响应窗外点击，只能由“确定”关闭，故等待界面每次
     * 隐藏/释放（点“退出”回主菜单、进决斗、断线返回）都需主动收口，否则会停留在新界面上。
     */
    protected void dismissDeckErrorDialog() {
        if (deckErrorDialog != null) {
            deckErrorDialog.dismiss();
            deckErrorDialog = null;
        }
    }

    /**
     * 退出等待界面时彻底释放本弹窗：区别于其他“仅隐藏、下次复用保留布局”的对话框，
     * PlayerWaitingDialog 每次都新建实例，故退出时须清除其持久化的拖拽布局位置，
     * 使下次进入回到默认居中布局；同时收起卡组选择子窗、置空引用以释放视图。
     * 抑制 dismiss→restoreMainMenu 兜底回调，返回导航由调用方（onExitWaiting）独占。
     */
    public void releaseOnExit() {
        stopScriptLoadMonitor();
        releasePwChatRow();
        hideAllSeatEmotes();
        dismissDeckErrorDialog();
        if (aiDeckSelectDialog != null) {
            aiDeckSelectDialog.dismiss();
            aiDeckSelectDialog = null;
        }
        if (deckSelectorDialog != null) {
            deckSelectorDialog.dismiss();
            deckSelectorDialog = null;
        }
        if (popupWindow != null) {
            if (popupWindow.isShowing()) {
                suppressDismiss = true;
                popupWindow.setOnDismissListener(null);
                popupWindow.dismiss();
            }
            popupWindow = null;
        }
        draggableHelper = null;
        externalDismissListener = null;
        DraggablePopupHelper.clearPosition(context, DIALOG_ID);
    }
}
