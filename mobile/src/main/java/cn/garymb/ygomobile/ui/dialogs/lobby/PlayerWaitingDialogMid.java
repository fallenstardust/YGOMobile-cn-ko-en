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
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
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
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.network.YGOProtocol;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;
import cn.garymb.ygomobile.utils.AiDeckUtil;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.SafeToast;
import ocgcore.StringManager;
import ocgcore.data.LimitList;

/**
 * Player waiting lobby dialog, middle layer of the split inheritance chain.
 * Assembles the popup window (show / view init), deck loading, ready
 * interaction wiring, room/type info rendering and the solo/kick/start
 * button setup on top of the base state helpers.
 */
abstract class PlayerWaitingDialogMid extends PlayerWaitingDialogBase {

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
        // 等待界面自身无输入控件：改为非获焦弹窗（同 MainMenuDialog），把窗口焦点留给 Activity，
        // 否则大厅聊天输入框 et_chat_input 无法获得窗口焦点弹起输入法；
        // outsideTouchable 同步关闭，避免点外部区域误 dismiss 弹窗触发回主菜单
        popupWindow.setOutsideTouchable(false);
        popupWindow.setFocusable(false);
        // 用户新规格：本弹窗不跟随输入法抬高。早前它经 ImePopupAdjuster 整窗抬高（见 show() 末尾
        // 注释），同时 ADJUST_RESIZE 又让 WMS 在键盘升起时压缩铺满窗口的包装层，使 Gravity.CENTER
        // 的内容随之上移、键盘收起再落回——两个控制器叠在一起就是反复上下闪动且仍遮挡输入框的
        // 根源。改 ADJUST_NOTHING 后窗口矩形与内容位置完全不动，需要让位时由玩家自己按住拖到一旁
        // （见下方 setDragEnabled）；键盘可见可点靠下面的 INPUT_METHOD_NEEDED 分层，与位置无关
        popupWindow.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        popupWindow.setTouchInterceptor((v, event) -> false);
        popupWindow.setAnimationStyle(R.style.PopupCenterAnimation);
        popupWindow.setOnDismissListener(internalDismissListener);

        // 全屏弹窗窗口不得作为 touch-modal：置为非模态后窗口边界外的触摸仍会派发给其他窗口。
        // 但软键盘落在全屏窗口的边界“内”，单靠本设置挡不住键盘区域触摸被全屏层吞掉——
        // Android 12+ 的分层修复见下方 setInputMethodMode 块。
        // PopupWindow#setTouchModal 自 API 29（Q）才公开（此前为 @hide），Android 7/8 直接调用会
        // NoSuchMethodError，故低版本保持默认 touch-modal=true：本弹窗被包装层铺满整屏，屏内
        // 触摸本就全部落在窗口矩形内、照旧派发到本窗口，拖拽（DragFrameLayout.handleDrag）与
        // 点卡/点聊天框（resolveGestureTarget 将事件在进程内转发进 Activity decor 树）都不依赖
        // FLAG_NOT_TOUCH_MODAL，因此默认值不影响这两项行为；唯一受影响的是窗口未铺满屏幕而留在
        // 窗口外的那条窄带（拖拽位被当作窗口偏移回放时才会出现），见下方不回放窗口偏移的处理
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            popupWindow.setTouchModal(false);
        }

        // 输入法分层修复（用户反馈：等待对话框显示时点大厅聊天输入框，输入法弹在 dialog
        // 下方且按键点不动）：
        // Android 12(S) 起系统把软键盘改为相对“IME 目标窗口”分层——键盘只垫在目标窗口之上，
        // 普通非获焦 PopupWindow 不被视为目标，反而压在键盘之上；本弹窗又被 DraggablePopupHelper
        // 铺成全屏，键盘区域触摸落在全屏层界内、被包装层转发给 Activity decor，IME 收不到事件，
        // 表现为按键点不动。Android 11 及以下键盘恒在所有应用窗口之上，无此问题亦无需本设置
        // （旧系统里同组合语义相反：自动补全下拉压键盘）。
        // 非获焦弹窗置 INPUT_METHOD_NEEDED 使 PopupWindow.computeFlags() 为本窗口加
        // FLAG_ALT_FOCUSABLE_IM，其官方语义（见 WindowManager.LayoutParams 注释）为
        // “不可获焦但按输入法目标对待，分层在输入法窗口之下”：键盘显示在 dialog 上方、
        // 按键直达 IME 窗口；窗口焦点仍留给 Activity，et_chat_input 获焦与输入链路不受影响。
        // 本块只管分层（键盘可见可点），不再改 softInputMode：位置一律由玩家拖动决定
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            popupWindow.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        }

        draggableHelper = new DraggablePopupHelper(context, DIALOG_ID);
        // 竖屏宽铺满屏宽且高与宽相等（正方形），转回横屏恢复设计宽高比（用户规格）
        draggableHelper.setupDraggablePopup(popupWindow, customView, popupWidth, popupHeight, true);
        // 用户新规格：本 dialog 恢复可随意按住拖动（早前按「对齐 C++ 定位弹窗」禁掉，
        // 而今它不再跟随输入法抬高，遮挡聊天输入框时必须能手动拖开）；拖拽偏移由包装层
        // 记忆并在下次显示时回放（仅 API >= 29，原因见下方低版本清位）
        draggableHelper.setDragEnabled(popupWindow, true);
        // API < 29 保持 touch-modal（无 setTouchModal 可调）：那种情况下一旦把拖拽位以
        // showAtLocation 的 x/y 回放成窗口偏移，屏上会留一条落在窗口矩形外的窄带，窄带内的触摸
        // 会被本弹窗按 ACTION_OUTSIDE 吞掉（包装层拿不到 DOWN，也就不会转发给 Activity）而不再
        // 穿透——表现为贴屏边的卡与聊天框点不动。低版本一律不回放窗口偏移，使窗口恒铺满整屏，
        // 缝隙从根上消失；本会话内的拖拽平移与点卡转发均不受影响（退出口本来也会清位）
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
            draggableHelper.clearSavedPosition();
        }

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
                deckSelectorDialog.show(btnPwDeckSelect);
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
        // 不再向 ImePopupAdjuster 登记（用户新规格：本弹窗不参与输入法抬升联动）。它是铺满窗口
        // 的包装层弹窗且按 autoMinimize=false 登记（内容无 EditText，席位名只是 et_ 前缀的
        // TextView），于是落在 followChatLift 方式：登记即冻结本窗 softInputMode，再按「输入框
        // 实测被抬高」逐轮测—改地收缩窗口并把内容贴底整体抬高、落定后还原——两个定位控制器
        // 在真机上仍然互相拉扯（上下闪动），且抬高结果仍压住聊天输入框。不登记后工具类不再
        // 写它的窗口矩形与内容重力，弹窗停在玩家拖到的位置
        if (listener != null) listener.onPlayerWaitingShown();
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
        decks.addAll(AiDeckUtil.loadNamedCompliantDecks(
                new File(AppsSettings.get().getAiDeckDir()),
                new File(AppsSettings.get().getResourcePath(), Constants.CORE_BOT_CONF_PATH),
                resolveRoomLimitList()));
        if (aiDeckSelectDialog == null) {
            aiDeckSelectDialog = new AiDeckSelectDialog(context);
            aiDeckSelectDialog.setOnDeckSelectedListener(deckName -> {
                if (listener != null) listener.onAiSummonRequested(deckName);
            });
        }
        aiDeckSelectDialog.show(btnAiSummon, decks, getBanlistName(roomLflist));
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

        // 进入等待界面时，需要保证选中的是一个可用于对战的卡组。以下情形视为“无有效最后卡组”，
        // 需默认选中一个可用卡组：
        //   1) 最后分类是“卡包展示”（其卡组不可用于对战）；
        //   2) 首次安装/无 last category & last deck：分类仍是默认值、或按路径拼出的卡组文件不存在。
        // 默认选取顺序：未分类卡组第一个 → 未分类无卡组则人机卡组第一个 → 均无则清空回退“请选择卡组”。
        // 选中后写回 setLastDeckPath，使随后展开的 DeckSelectorDialog 默认停在该分类并加载其卡组。
        // 此逻辑仅在 PlayerWaitingDialog 生效，不影响其他入口的卡组选择。
        boolean packCategory = TextUtils.equals(context.getString(R.string.category_pack), currentDeckCategory);
        boolean invalidDeck = currentDeckPath == null || currentDeckPath.isEmpty()
                || !new File(currentDeckPath).exists();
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
            View anchor = (seat == 1) ? etPwPlayer2Name : (seat == 2) ? etPwPlayer3Name : etPwPlayer4Name;
            deckSelectorDialog.show(anchor);
        }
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
    /** 内部跳转（决斗开始/返回主界面）：抑制外部 dismiss 回调后关闭；
     * 弹窗退场动画会延迟触发 onDismiss，抑制标志由回调内消费复位 */
    public void hideForNavigation() {
        stopScriptLoadMonitor();
        dismissDeckErrorDialog();
        if (aiDeckSelectDialog != null) aiDeckSelectDialog.dismiss();
        if (popupWindow == null) return;
        if (popupWindow.isShowing()) {
            suppressDismiss = true;
            popupWindow.dismiss();
        }
    }

    // 输入法抬升/还原已抽取到 cn.garymb.ygomobile.utils.ImePopupAdjuster，供决斗中的是/否询问、
    // 宣言类、录像保存等 dialog 登记使用；本弹窗按用户新规格不再登记（抬升路径在真机上
    // 反复闪动且仍遮挡聊天输入框），改为 ADJUST_NOTHING + 自由拖动，详见 show() 内注释。
    // 拖拽位仅在本次等待会话内回放，退出界面由 releaseOnExit 清除，下次进入回默认居中。

    public void dismiss() {
        stopScriptLoadMonitor();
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
