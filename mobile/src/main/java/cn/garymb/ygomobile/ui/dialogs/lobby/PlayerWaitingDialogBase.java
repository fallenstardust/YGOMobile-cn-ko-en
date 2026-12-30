package cn.garymb.ygomobile.ui.dialogs.lobby;
import cn.garymb.ygomobile.ui.dialogs.deck.DeckSelectorDialog;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import cn.garymb.ygodata.YGOGameOptions;
import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.YGOProActivity;
import cn.garymb.ygomobile.bean.events.DeckFile;
import cn.garymb.ygomobile.engine.NativeScriptBootstrap;
import cn.garymb.ygomobile.engine.ScriptLoadStatus;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.network.YGOProtocol;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.PreReleaseCodes;
import cn.garymb.ygomobile.utils.SafeToast;
import ocgcore.DataManager;
import ocgcore.LimitManager;
import ocgcore.StringManager;

/**
 * Player waiting lobby dialog, base layer of the split inheritance chain
 * (base <- mid <- PlayerWaitingDialog). Holds all state fields, the public
 * listener/resolver callback interfaces and the pure seat/watch/room/deck
 * state helpers that every higher layer shares. Kept under 800 lines per
 * class while preserving the original behavior line for line.
 */
abstract class PlayerWaitingDialogBase {

    public static final StringManager mStringManager = DataManager.get().getStringManager();

    /** 拖拽布局持久化 id：本弹窗是唯一“退出即释放”的对话框，退出时需清除此 key 的位置缓存。 */
    protected static final String DIALOG_ID = "player_waiting_dialog";

    protected final Context context;
    protected PopupWindow popupWindow;
    protected boolean suppressDismiss = false;
    protected PopupWindow.OnDismissListener externalDismissListener;
    protected DraggablePopupHelper draggableHelper;
    protected DeckSelectorDialog deckSelectorDialog;
    /**
     * 卡组校验失败询问窗（handleDeckError 弹出）：需持引用登记，由等待界面退出/隐藏的各路径
     * 统一关闭，避免玩家不点“确定”而直接点“退出”回主菜单后该窗残留遮挡。
     */
    protected YesOrNoDialog deckErrorDialog;

    protected String currentDeckCategory = "";
    protected String currentDeckName = "";
    protected String currentDeckPath = "";

    // Solo mode (LAN 纯单人模式): 房主自己为双方分别选卡，server 依次写入 slot0 与 slot1
    // deckPickTarget: 0 = 正在为“我方”选卡 (写入 currentDeckPath), 1/2/3 = 为其他席位选卡 (写入 soloSeatDeckPaths[1..3])
    // Solo TAG 建房时四席位都需要房主代选，slot1/2/3 各自对应 etPwPlayer2/3/4Name 点击选卡组；
    // 非 TAG solo 只用到 slot1。
    protected boolean soloMode = false;
    protected int deckPickTarget = 0;
    /** slot 1..3 席位卡组路径（solo 模式专用）；index 0 保留未用 */
    protected final String[] soloSeatDeckPaths = new String[]{"", "", "", ""};
    /** slot 1..3 席位卡组名（solo 模式专用），选好后作为玩家名展示在席位与 GameTopInfo 上 */
    protected final String[] soloSeatDeckNames = new String[]{"", "", "", ""};

    protected TextView etPwPlayer1Name, etPwPlayer2Name, etPwPlayer3Name, etPwPlayer4Name;
    /**
     * 四个席位的原始昵称：席位名框只放展示文本（开启「隐藏玩家昵称」时为 {@link #HIDDEN_SEAT_NAME}），
     * 观战登记/踢人/席位占用判定一律读本数组，避免遮蔽后拿不到真名。
     * 对齐 gframe duelclient.cpp STOC_HS_PLAYER_ENTER：setText 走遮蔽名、setToolTipText 保留真名。
     */
    protected final String[] seatRawNames = new String[4];
    /** 隐藏玩家昵称时的席位展示名（对齐 gframe stHostPrepDuelist 的 [********]） */
    protected static final String HIDDEN_SEAT_NAME = "[********]";
    /** 大厅席位表情气泡（用户规格：在 player waiting 发送表情，气泡跟随对应席位名右对齐显示） */
    protected final ImageView[] pwSeatEmoteBubbles = new ImageView[4];
    /** 气泡定时隐藏任务（按席位下标，重复发送时先撤销上一条再重新计时） */
    protected final Runnable[] pwSeatEmoteHiders = new Runnable[4];
    /**
     * 各席位气泡的到期时刻（uptimeMillis）：本玩家切席（→决斗者）时按剩余时长把气泡
     * 搬到新席位继续计时，保证表情总显示时长不变（用户规格）。0 = 该席位无在显气泡。
     */
    protected final long[] pwSeatEmoteExpireAt = new long[4];
    protected final Handler pwEmoteHandler = new Handler(Looper.getMainLooper());
    /** 表情气泡显示时长（毫秒），与决斗态头像气泡一致 */
    protected static final long PW_EMOTE_DURATION_MS = 3000L;
    protected CheckBox chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready;
    protected Button btnPwDuelistMode, btnPwSpectatorMode, btnPwReady, btnPwDeckSelect, btnPwExitWaiting;
    /** “/ai”召唤人机入口，位于→决斗者按钮右侧 */
    protected Button btnAiSummon;
    protected Button btnPwStartGame;
    /**
     * 等待界面自带的聊天功能行（用户规格：等待界面显示期间接管聊天）：设置 / 音乐开关 /
     * 表情 / 聊天开关 4 键 + 聊天输入框，功能与 layout_game_right 底部决斗行同源；
     * 该行在 popup_window_player_waiting.xml 根布局底部居中。
     */
    protected ImageButton btnPwLobbySettings, btnPwLobbySound, btnPwLobbyEmote, btnPwLobbyChat;
    /** 等待弹窗自带的聊天输入框（发送走大厅聊天，与决斗行输入框同语义） */
    protected EditText etPwLobbyChatInput;
    protected ImageButton btnPwKickPlayer1, btnPwKickPlayer2, btnPwKickPlayer3, btnPwKickPlayer4;
    protected TextView tvRoomInfo;
    protected TextView tvWatchCount;
    protected TextView tvDeckSelectLabel;
    protected View layoutTagPlayers;
    /** 脚本/卡数据加载进度区（建主进入等待界面时显示，就绪后隐藏） */
    protected View layoutScriptLoading;
    protected TextView tvScriptLoading;
    protected ProgressBar pbScriptLoading;
    /** 脚本/卡数据是否已就绪：false 时“开始”按钮保持置灰（见 updateStartButtonState） */
    protected boolean scriptLoadReady = true;
    /** 加载进度轮询（250ms 一次，就绪或关窗即停）：复用表情气泡的 Handler */
    private final Runnable scriptLoadPoll = () -> refreshScriptLoadProgress();
    protected int selfPos = 0;
    protected boolean isSelfReady = false;
    protected boolean isHost = false;
    protected boolean isTagMode = false;
    /**
     * 一键人机（模拟起手 → 人机测试）标记：进窗后自动上传当前卡组并准备，
     * 人机席位就绪、开始键首次点亮时自动开局，玩家点一次“人机测试”即可进对局。
     */
    protected boolean autoStartBotDuel = false;
    /** 自动开局只触发一次：开始键会在多条 STOC 回包上反复重估 */
    protected boolean autoStartTriggered = false;
    /** 自动准备的轮询计数（100ms/次，最多 10 秒）：等入房回执落地 */
    private int autoReadyAttempt = 0;
    /** 本局指定我方卡组（一键人机传入）：非空且文件存在时，loadLastDeckInfo 直接采用 */
    protected String preferredDeckPath = "";
    /** 当前房间禁卡表哈希（STOC_JOIN_GAME 的 lflist，0=N/A 无禁限）：供 /ai 人机列表过滤 */
    protected int roomLflist = 0;
    protected int watchCount = 0;
    protected final List<String> observerNames = new ArrayList<>();

    public interface OnPlayerWaitingListener {
        void onPlayerWaitingReady();

        void onPlayerWaitingNotReady();

        void onPlayerWaitingToDuelist();

        void onPlayerWaitingToObserver();

        /** 点击“退出”等待界面：外部执行断线并返回局域网主界面 */
        void onExitWaiting();

        /** 上传一份卡组（CTOS_UPDATE_DECK）。seat 为席位下标：solo 按 0..required-1 依次提交，
         *  非 solo 恒为 0（本客户端自己的席位）；宿主据 seat 登记“当前对局卡组”快照，供换 side 载入 */
        void onPlayerWaitingDeckUpdate(int seat, List<Integer> main, List<Integer> extra, List<Integer> side);

        void onStartGameRequested();

        void onKickPlayerRequested(int pos);

        /** player waiting 界面已显示：Activity 切换到大厅聊天显示 */
        void onPlayerWaitingShown();

        /** Solo 模式下某个席位（slot 0..3）已选定卡组：
         *  seat 为席位下标，deckName 需同步回填到 GameTopInfo 展示；
         *  deckPath 为该席位卡组文件路径，match 换 side 时据此载入对应卡组供编辑 */
        void onSoloSeatDeckUpdated(int seat, String deckName, String deckPath);

        /** “/ai”人机卡组选择弹窗已确定：以聊天消息 /ai &lt;deckName&gt; 请求主机端拉起该人机 */
        void onAiSummonRequested(String deckName);
    }

    protected final OnPlayerWaitingListener listener;

    protected final PopupWindow.OnDismissListener internalDismissListener = () -> {
        if (suppressDismiss) {
            suppressDismiss = false;
            return;
        }
        if (externalDismissListener != null) externalDismissListener.onDismiss();
    };


    public void setOnDismissListener(PopupWindow.OnDismissListener listener) {
        this.externalDismissListener = listener;
        if (popupWindow != null) {
            popupWindow.setOnDismissListener(internalDismissListener);
        }
    }

    /** 一键人机：进窗后自动准备并在人机就绪后自动开局（见 autoStartIfReady / autoReadyForBotDuel） */
    public void setAutoStartBotDuel(boolean autoStart) {
        this.autoStartBotDuel = autoStart;
    }

    /** 一键人机：指定我方本局卡组，须在 show() 前设置（loadLastDeckInfo 读取） */
    public void setPreferredDeckPath(String deckPath) {
        this.preferredDeckPath = deckPath == null ? "" : deckPath;
    }

    /**
     * 一键人机：进窗后模拟点击自己的“准备”（上传卡组 + 置准备态）。
     * 直点勾选框与按钮同一条入口（updateSelfCheckboxInteractivity 里 sendDeckIfLoaded），
     * 不另写一套发卡逻辑；卡组无效时勾选框会被回退并提示，与手动操作一致。
     * <p>入房回执（STOC_JOIN_GAME → 引擎进 LOBBY）未到前不发卡：连上但房间未建好时
     * 服务端会丢掉 CTOS_UPDATE_DECK，本地却已置准备态，开始键就永远等不到对端就绪。
     * 此处以 100ms 间隔轮询等回执（最多 10 秒）。
     */
    protected void autoReadyForBotDuel() {
        if (!autoStartBotDuel || isSelfReady) return;
        if (popupWindow == null || !popupWindow.isShowing()) return;
        if (!isLobbyRoomReady()) {
            if (autoReadyAttempt++ < 100) {
                pwEmoteHandler.postDelayed(this::autoReadyForBotDuel, 100);
            }
            return;
        }
        CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
        if (selfPos < 0 || selfPos >= checkboxes.length) return;
        CheckBox selfBox = checkboxes[selfPos];
        if (selfBox != null && !selfBox.isChecked()) {
            selfBox.setChecked(true);
        }
    }

    /** 一键人机：入房回执/房主回显到达后发起自动准备（两个信号任一到即可，方法内部只做一次） */
    protected void triggerAutoReadyForBotDuel() {
        if (!autoStartBotDuel || isSelfReady) return;
        pwEmoteHandler.post(this::autoReadyForBotDuel);
    }

    /** 入房回执是否已落地（引擎进 LOBBY）：此时发卡才会被服务端在建好的房间里接收 */
    private boolean isLobbyRoomReady() {
        if (!(context instanceof YGOProActivity)) return true;
        GameEngine engine = ((YGOProActivity) context).getEngine();
        return engine != null && engine.getState() == GameEngine.GameState.LOBBY;
    }

    /** 一键人机：开始键首次可用时自动点一次（内部跳转由点击开始的处理自己收起等待界面） */
    protected void autoStartIfReady() {
        if (!autoStartBotDuel || autoStartTriggered) return;
        if (!btnPwStartGame.isEnabled()) return;
        autoStartTriggered = true;
        btnPwStartGame.post(() -> {
            if (autoStartBotDuel && btnPwStartGame != null && btnPwStartGame.isEnabled()) {
                btnPwStartGame.performClick();
            }
        });
    }

    /**
     * 绑定 4 个席位表情气泡视图与其定时隐藏任务（每次 show 重建视图树后重新绑定）：
     * 隐藏任务运行时按席位下标取当前视图，故重绑后旧 post 延时任务作废、不会误隐新视图。
     */
    protected void bindSeatEmoteBubbles(View root) {
        int[] ids = {R.id.iv_pw_emote_1, R.id.iv_pw_emote_2, R.id.iv_pw_emote_3, R.id.iv_pw_emote_4};
        for (int i = 0; i < 4; i++) {
            final int pos = i;
            pwSeatEmoteBubbles[i] = root.findViewById(ids[i]);
            pwSeatEmoteExpireAt[i] = 0L;
            if (pwSeatEmoteHiders[i] != null) pwEmoteHandler.removeCallbacks(pwSeatEmoteHiders[i]);
            pwSeatEmoteHiders[i] = () -> {
                ImageView iv = pwSeatEmoteBubbles[pos];
                if (iv != null) iv.setVisibility(View.GONE);
                pwSeatEmoteExpireAt[pos] = 0L;
            };
        }
    }

    /**
     * 在指定席位（pos 0..3）名字右对齐处显示表情气泡（用户规格）：
     * 大厅收到该席位的表情聊天时由 FieldChatBoard 调用，定时自动隐藏。
     */
    public void showSeatEmote(int pos, String code) {
        if (pos < 0 || pos >= 4) return;
        ImageView iv = pwSeatEmoteBubbles[pos];
        if (iv == null) return;
        Bitmap bmp = TextureLoader.get() != null ? TextureLoader.get().getEmoticon(code) : null;
        if (bmp == null || bmp.isRecycled()) return;
        iv.setImageBitmap(bmp);
        iv.setVisibility(View.VISIBLE);
        pwSeatEmoteExpireAt[pos] = SystemClock.uptimeMillis() + PW_EMOTE_DURATION_MS;
        if (pwSeatEmoteHiders[pos] != null) {
            pwEmoteHandler.removeCallbacks(pwSeatEmoteHiders[pos]);
            pwEmoteHandler.postDelayed(pwSeatEmoteHiders[pos], PW_EMOTE_DURATION_MS);
        }
    }

    /**
     * 把某席位正在显示的表情气泡搬到新席位继续显示（用户规格：TAG 切席时表情立刻跟随到
     * 新席位，总显示时长保持 {@link #PW_EMOTE_DURATION_MS} 不变）：按到期时刻计算剩余时长
     * 后在新席位上重新计时；已到期的气泡只做收起，不再跟随。目标席位若正显示自己的气泡，
     * 由本次搬移接管其计时（以被搬走那条的剩余时长为准）。
     */
    protected void moveSeatEmote(int fromPos, int toPos) {
        if (fromPos < 0 || fromPos >= 4 || toPos < 0 || toPos >= 4 || fromPos == toPos) return;
        ImageView src = pwSeatEmoteBubbles[fromPos];
        ImageView dst = pwSeatEmoteBubbles[toPos];
        if (src == null || dst == null || src.getVisibility() != View.VISIBLE) return;
        long now = SystemClock.uptimeMillis();
        long remain = pwSeatEmoteExpireAt[fromPos] - now;
        if (pwSeatEmoteHiders[fromPos] != null) {
            pwEmoteHandler.removeCallbacks(pwSeatEmoteHiders[fromPos]);
        }
        pwSeatEmoteExpireAt[fromPos] = 0L;
        Drawable frame = src.getDrawable();
        src.setImageDrawable(null);
        src.setVisibility(View.GONE);
        if (frame == null || remain <= 0L) return;
        if (pwSeatEmoteHiders[toPos] != null) {
            pwEmoteHandler.removeCallbacks(pwSeatEmoteHiders[toPos]);
        }
        dst.setImageDrawable(frame);
        dst.setVisibility(View.VISIBLE);
        pwSeatEmoteExpireAt[toPos] = now + remain;
        if (pwSeatEmoteHiders[toPos] != null) {
            pwEmoteHandler.postDelayed(pwSeatEmoteHiders[toPos], remain);
        }
    }

    /** 撤销全部席位气泡及其延时隐藏（dismiss/重置/释放时调用，避免残留与泄漏） */
    protected void hideAllSeatEmotes() {
        for (int i = 0; i < 4; i++) {
            if (pwSeatEmoteHiders[i] != null) pwEmoteHandler.removeCallbacks(pwSeatEmoteHiders[i]);
            if (pwSeatEmoteBubbles[i] != null) pwSeatEmoteBubbles[i].setVisibility(View.GONE);
            pwSeatEmoteExpireAt[i] = 0L;
        }
    }

    protected void showWatchersToast() {
        if (observerNames.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < observerNames.size(); i++) {
            if (i > 0) sb.append("\n");
            sb.append(observerNames.get(i));
        }
        Toast toast = Toast.makeText(context, sb.toString(), Toast.LENGTH_SHORT);
        toast.setGravity(Gravity.END | Gravity.CENTER_VERTICAL, 0, 0);
        SafeToast.show(toast);
    }
    public void setTagPlayersVisible(boolean visible) {
        if (layoutTagPlayers != null) {
            layoutTagPlayers.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
        }
    }

    public void updateWatchCount(int count) {
        watchCount = count;
        if (count == 0) {
            observerNames.clear();
        }
        refreshWatchCountDisplay();
    }

    public void addObserver(String name) {
        if (name != null && !name.isEmpty() && !observerNames.contains(name)) {
            observerNames.add(name);
            watchCount++;
            refreshWatchCountDisplay();
        }
    }

    public void removeObserver(String name) {
        if (observerNames.remove(name)) {
            watchCount--;
            if (watchCount < 0) watchCount = 0;
            refreshWatchCountDisplay();
        }
    }

    public void clearObservers() {
        observerNames.clear();
        watchCount = 0;
        refreshWatchCountDisplay();
    }

    protected void refreshWatchCountDisplay() {
        if (tvWatchCount != null) {
            tvWatchCount.setText(mStringManager.getSystemString(1253, "当前观战人数: ") + watchCount);
            if (watchCount > 0 || selfPos >= 4) {
                tvWatchCount.setVisibility(View.VISIBLE);
            } else {
                tvWatchCount.setVisibility(View.INVISIBLE);
            }
        }
    }

    public void resetPlayerWaitingState() {
        hideAllSeatEmotes();
        stopScriptLoadMonitor();
        if (etPwLobbyChatInput != null) etPwLobbyChatInput.setText("");
        for (int i = 0; i < seatRawNames.length; i++) seatRawNames[i] = "";
        refreshSeatNames();
        if (chkPwPlayer1Ready != null) {
            chkPwPlayer1Ready.setChecked(false);
            chkPwPlayer1Ready.setOnCheckedChangeListener(null);
        }
        if (chkPwPlayer2Ready != null) {
            chkPwPlayer2Ready.setChecked(false);
            chkPwPlayer2Ready.setOnCheckedChangeListener(null);
        }
        if (chkPwPlayer3Ready != null) {
            chkPwPlayer3Ready.setChecked(false);
            chkPwPlayer3Ready.setOnCheckedChangeListener(null);
        }
        if (chkPwPlayer4Ready != null) {
            chkPwPlayer4Ready.setChecked(false);
            chkPwPlayer4Ready.setOnCheckedChangeListener(null);
        }
        isSelfReady = false;
        updateDeckSelectButtonState();
        selfPos = 0;
        if (btnPwReady != null) {
            btnPwReady.setEnabled(true);
            btnPwReady.setText(mStringManager.getSystemString(1218, "点击准备"));
            btnPwReady.setPressed(false);
        }
        if (btnPwSpectatorMode != null) btnPwSpectatorMode.setEnabled(true);

        if (btnPwStartGame != null) btnPwStartGame.setVisibility(View.INVISIBLE);
        if (layoutTagPlayers != null) layoutTagPlayers.setVisibility(View.INVISIBLE);

        watchCount = 0;
        observerNames.clear();
        if (tvWatchCount != null) tvWatchCount.setVisibility(View.INVISIBLE);
        if (tvWatchCount != null)
            tvWatchCount.setText(mStringManager.getSystemString(1253, "当前观战人数: ") + 0);

        updateSelfCheckboxInteractivity();
        updateDuelistModeButtonState();
    }

    /** 按席位下标取席位名框视图，未创建/越界返回 null */
    protected TextView seatNameView(int pos) {
        switch (pos) {
            case 0:
                return etPwPlayer1Name;
            case 1:
                return etPwPlayer2Name;
            case 2:
                return etPwPlayer3Name;
            case 3:
                return etPwPlayer4Name;
            default:
                return null;
        }
    }

    /** 当前是否开启「隐藏玩家昵称」（设置页 chkHideNickName，对齐 gframe hide_player_name） */
    protected static boolean isHideNickName() {
        return AppsSettings.get().getIntSettings("chkHideNickName", 0) == 1;
    }

    /**
     * 席位展示文本：空位为空串，开启隐藏昵称时以 [********] 代替真名。
     * <p>纯单人（左右互搏）建主例外：该模式下房主一人代控全部席位，席位上展示的是房主
     * 自己代选的卡组名而非他人昵称，遮蔽后会无法分辨哪席位挂了哪套卡组，故 solo 不遮蔽。
     */
    protected String seatDisplayName(int pos) {
        String name = getPlayerName(pos);
        if (name.isEmpty()) return "";
        if (soloMode || !isHideNickName()) return name;
        return HIDDEN_SEAT_NAME;
    }

    /**
     * 隐藏玩家昵称开关切换后即时重渲染四个席位名（由 {@code GameSettingsApplier.apply} 调用）：
     * 真名留在 {@link #seatRawNames}，此处只按新设置重写展示文本。
     */
    public void refreshSeatNames() {
        for (int i = 0; i < seatRawNames.length; i++) {
            TextView seat = seatNameView(i);
            if (seat != null) seat.setText(seatDisplayName(i));
        }
    }

    public void setPlayerName(int pos, String name) {
        if (pos < 0 || pos >= seatRawNames.length) return;
        seatRawNames[pos] = name == null ? "" : name;
        TextView seat = seatNameView(pos);
        if (seat == null) return;
        seat.setText(seatDisplayName(pos));
        // 玩家加入(名字非空)时叠加半透明色提醒该席位已被占据，离开/清空时恢复透明
        seat.setBackground(TextUtils.isEmpty(seatRawNames[pos]) ? context.getDrawable(R.drawable.ygopro_selected_background) : context.getDrawable(R.drawable.ygopro_base_background));
        // 席位占用/释放即时重估“/ai”按钮：玩家进入/离开/换席都会经过这里
        updateAiSummonButtonState();
    }

    /** 席位原始昵称（非展示名）：遮蔽只作用于席位文本，观战登记与踢人判定需真名 */
    public String getPlayerName(int pos) {
        return (pos >= 0 && pos < seatRawNames.length) ? seatRawNames[pos] : "";
    }

    public void setPlayerReady(int pos, boolean ready) {
        if (pos >= 4) return;
        CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
        if (pos >= 0 && pos < checkboxes.length && checkboxes[pos] != null) {
            if (pos == selfPos) {
                isSelfReady = ready;
                if (btnPwReady != null) {
                    btnPwReady.setText(ready ? mStringManager.getSystemString(1219, "取消准备")
                            : mStringManager.getSystemString(1218, "点击准备"));
                    btnPwReady.setPressed(ready);
                    btnPwReady.setBackground(ready ? context.getDrawable(R.drawable.sbutton_p) : context.getDrawable(R.drawable.sbutton));
                }
                updateDeckSelectButtonState();
                // 自身准备态变化：TAG 切席键可用性随之重估（已准备不可切席）
                updateDuelistModeButtonState();
                // 服务器告知的状态不是玩家的点击，不得触发监听再发一次准备/取消准备：
                // 卡组被拒绝后自动换号重发时，两者会互相触发，没完没了
                if (PreReleaseCodes.ON) {
                    syncSelfCheckboxAndStartState(checkboxes);
                    return;
                }
            }
            checkboxes[pos].setChecked(ready);
        }
        updateStartButtonState();
    }

    /**
     * 静默复位自身准备态（不触发监听、不发 CTOS_HS_NOTREADY）：清自己席位的准备勾选、
     * 按钮回到“点击准备”、恢复卡组选择。用于 STOC_TYPE_CHANGE 后与 C++ 对齐的状态复位
     * （原房主退房、自己被选为新房主等）：服务端此时已把新房主准备重置回未准备，本地若继续
     * 保留勾选会与服务端错位——勾着却开不了局，必须手动取消再勾选一次才能把 READY 重新发出。
     */
    protected void resetSelfReadySilently() {
        isSelfReady = false;
        if (btnPwReady != null) {
            btnPwReady.setText(mStringManager.getSystemString(1218, "点击准备"));
            btnPwReady.setPressed(false);
            btnPwReady.setBackground(context.getDrawable(R.drawable.sbutton));
        }
        CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
        if (selfPos >= 0 && selfPos < checkboxes.length && checkboxes[selfPos] != null) {
            checkboxes[selfPos].setOnCheckedChangeListener(null);
            checkboxes[selfPos].setChecked(false);
        }
        updateDeckSelectButtonState();
    }

    public void clearPlayerPos(int pos) {
        setPlayerName(pos, "");
        setPlayerReady(pos, false);
    }

    public void movePlayer(int fromPos, int toPos) {
        // 取真名而非席位文本：开启隐藏昵称后席位框里是 [********]，直接读会把遮蔽名搬进目标席位
        String name = getPlayerName(fromPos);

        boolean wasReady = false;
        CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
        if (fromPos >= 0 && fromPos < checkboxes.length && checkboxes[fromPos] != null) {
            wasReady = checkboxes[fromPos].isChecked();
        }

        setPlayerName(toPos, name);
        setPlayerReady(toPos, wasReady);
        clearPlayerPos(fromPos);
    }

    public void refreshPlayerDisplay() {
        refreshSeatNames();

        if (selfPos < 4) {
            if (btnPwReady != null) {
                btnPwReady.setText(isSelfReady ? mStringManager.getSystemString(1219, "取消准备")
                        : mStringManager.getSystemString(1218, "点击准备"));
                btnPwReady.setPressed(isSelfReady);
                btnPwReady.setBackground(isSelfReady
                        ? context.getDrawable(R.drawable.sbutton_p)
                        : context.getDrawable(R.drawable.sbutton));
            }
            CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
            if (selfPos >= 0 && selfPos < checkboxes.length && checkboxes[selfPos] != null) {
                checkboxes[selfPos].setChecked(isSelfReady);
            }
        }

        if (tvWatchCount != null) {
            tvWatchCount.setText(mStringManager.getSystemString(1253, "当前观战人数: ") + watchCount);
            if (watchCount > 0 || selfPos >= 4) {
                tvWatchCount.setVisibility(View.VISIBLE);
            } else {
                tvWatchCount.setVisibility(View.INVISIBLE);
            }
        }

        updateSelfCheckboxInteractivity();
        updateStartButtonState();
        updateDuelistModeButtonState();
    }

    protected int findNextEmptyPos(int currentPos) {
        for (int i = currentPos + 1; i < 4; i++) {
            if (getPlayerName(i).isEmpty()) return i;
        }
        for (int i = 0; i < currentPos; i++) {
            if (getPlayerName(i).isEmpty()) return i;
        }
        return -1;
    }

    protected int findFirstEmptyPos() {
        for (int i = 0; i < 4; i++) {
            if (getPlayerName(i).isEmpty()) return i;
        }
        return -1;
    }
    protected void resetRoomInfo() {
        if (tvRoomInfo != null) {
            String dash = "----";
            String info = mStringManager.getSystemString(1226, "禁限卡表：") + dash + "\n"
                    + mStringManager.getSystemString(1225, "卡片允许：") + dash + "\n"
                    + mStringManager.getSystemString(1227, "决斗模式：") + dash + "\n"
                    + mStringManager.getSystemString(1237, "回合时间：") + dash + "\n"
                    + "==========\n"
                    + mStringManager.getSystemString(1231, "初始基本分：") + dash + "\n"
                    + mStringManager.getSystemString(1232, "初始手卡数：") + dash + "\n"
                    + mStringManager.getSystemString(1233, "每回合抽卡：") + dash;
            tvRoomInfo.setText(info);
        }
    }

    protected String getDuelRuleName(int duelRule) {
        switch (duelRule) {
            case 1:
                return mStringManager.getSystemString(1260, "大师规则");
            case 2:
                return mStringManager.getSystemString(1261, "大师规则２");
            case 3:
                return mStringManager.getSystemString(1262, "大师规则３");
            case 4:
                return mStringManager.getSystemString(1263, "新大师规则（2017）");
            case 5:
                return mStringManager.getSystemString(1264, "大师规则(2020)");
            default:
                return mStringManager.getSystemString(1264, "大师规则(2020)");
        }
    }

    protected String getBanlistName(int lflist) {
        if (lflist == 0) return "N/A";
        LimitManager limitManager = DataManager.get().getLimitManager();
        boolean isGenesysMode = AppsSettings.get().getGenesysMode() == 1;
        String name = isGenesysMode
                ? limitManager.getGenesysLimitNameByHash(lflist)
                : limitManager.getLimitNameByHash(lflist);
        return name != null ? name : "N/A";
    }

    /** 卡片允许：协议 HostInfo.rule 0..5，对齐 game.cpp cbRule 六项（1481-1486） */
    protected String getCardAllowedName(int rule) {
        switch (rule) {
            case 0:
                return mStringManager.getSystemString(1481, "ＯＣＧ");
            case 1:
                return mStringManager.getSystemString(1482, "ＴＣＧ");
            case 2:
                return mStringManager.getSystemString(1483, "简体中文");
            case 3:
                return mStringManager.getSystemString(1484, "自定义卡片");
            case 4:
                return mStringManager.getSystemString(1485, "无独有卡");
            case 5:
            default:
                return mStringManager.getSystemString(1486, "所有卡片");
        }
    }
    public boolean isShowing() {
        return popupWindow != null && popupWindow.isShowing();
    }
    protected void updateDeckButtonText() {
        if (btnPwDeckSelect == null) return;
        if (currentDeckName != null && !currentDeckName.isEmpty()) {
            String uncatName = context.getString(R.string.category_Uncategorized);
            if (currentDeckCategory != null && !currentDeckCategory.isEmpty()
                    && !currentDeckCategory.equals(uncatName)) {
                btnPwDeckSelect.setText("[" + currentDeckCategory + "]" + currentDeckName);
            } else {
                btnPwDeckSelect.setText(currentDeckName);
            }
        } else {
            btnPwDeckSelect.setText(mStringManager.getSystemString(1707, "请选择卡组"));
        }
    }

    protected void updateDeckSelectButtonState() {
        if (btnPwDeckSelect != null) {
            btnPwDeckSelect.setEnabled(!isSelfReady);
            btnPwDeckSelect.setTextColor(isSelfReady ? Color.GRAY : Color.WHITE);
        }
    }

    /**
     * “→决斗者”按钮可用性（用户规格）：TAG 模式下未勾选准备才能切席（已准备时服务端
     * TagDuel::ToDuelist 直接拒绝切席），取消准备后恢复可用；非 TAG 模式只有观战者可
     * →决斗者入座（决斗者不允许再切席）。观战席位恒可入座。
     */
    protected void updateDuelistModeButtonState() {
        if (btnPwDuelistMode == null) return;
        boolean spectator = selfPos >= 4;
        boolean enabled = spectator || (isTagMode && !isSelfReady);
        btnPwDuelistMode.setEnabled(enabled);
        btnPwDuelistMode.setTextColor(enabled ? Color.WHITE : Color.GRAY);
    }
    /** 静默同步自身 ready checkbox 并重新评估开始按钮可用状态（不触发重发卡组的监听回调） */
    protected void syncSelfCheckboxAndStartState(CheckBox[] checkboxes) {
        if (selfPos < 0 || selfPos >= checkboxes.length) return;
        CheckBox self = checkboxes[selfPos];
        if (self == null) return;
        if (self.isChecked() != isSelfReady) {
            self.setOnCheckedChangeListener(null);
            self.setChecked(isSelfReady);
            // 重挂原监听（updateSelfCheckboxInteractivity 内按 selfPos 重新绑定）
            updateSelfCheckboxInteractivity();
        }
        updateStartButtonState();
    }

    /**
     * 自身位置/状态变更时更新 checkbox 交互态与就绪指示。
     *
     * 关键修正：对房主而言，点击准备 (isChecked == true) 时应立即上传卡组到通讯
     * (sendDeckIfLoaded())，而非延迟到后续某次 STOC_PLAYER_CHANGE 回显时才触发。
     * 否则当房主在其他玩家进入前就勾选准备，卡组永远不会被同步，导致所有玩家准备好后
     * 开始按钮仍无法点击。
     */
    protected void updateSelfCheckboxInteractivity() {
        CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
        for (int i = 0; i < checkboxes.length; i++) {
            if (checkboxes[i] == null) continue;
            if (i == selfPos) {
                checkboxes[i].setEnabled(true);
                checkboxes[i].setClickable(true);
                final int pos = i;
                checkboxes[i].setOnCheckedChangeListener((buttonView, isChecked) -> {
                    if (pos != selfPos) return;
                    if (isChecked) {
                        // 房主随时准备都要立即上传卡组
                        if (!sendDeckIfLoaded()) {
                            SafeToast.show(context, mStringManager.getSystemString(1406, "无效卡组。"), Toast.LENGTH_SHORT);
                            buttonView.setChecked(false);
                            isSelfReady = false;
                            btnPwReady.setText(mStringManager.getSystemString(1218, "点击准备"));
                            btnPwReady.setPressed(false);
                            updateDeckSelectButtonState();
                            return;
                        }
                        // 发送卡组后立即同步自身状态（避免后续 STOC_PLAYER_CHANGE 回显丢失）
                        isSelfReady = true;
                        btnPwReady.setText(mStringManager.getSystemString(1219, "取消准备"));
                        btnPwReady.setPressed(true);
        

                        if (listener != null) listener.onPlayerWaitingReady();
                    } else {
                        isSelfReady = false;
                        btnPwReady.setText(mStringManager.getSystemString(1218, "点击准备"));
                        btnPwReady.setPressed(false);
                        updateDeckSelectButtonState();
                        if (listener != null) listener.onPlayerWaitingNotReady();
                    }
                    // 直点自身 checkbox 是与 btnPwReady 平行的独立准备入口：
                    // 主机无 STOC_PLAYER_CHANGE 回环，必须在此重估开始按钮可用状态，
                    // 否则最后一名玩家（主机）经勾选框准备后开始按钮永远停留灰色
                    updateStartButtonState();
                    // TAG 切席键随准备勾选即时点亮/置灰（已准备不可切席）
                    updateDuelistModeButtonState();
                });
            } else {
                checkboxes[i].setEnabled(false);
                checkboxes[i].setClickable(false);
                checkboxes[i].setOnCheckedChangeListener(null);
            }
        }
    }

    /**
     * 非 solo：点击准备即上传房主自身卡组（单一 currentDeckPath）。
     * solo：卡组在点击“开始”时由 {@code soloCommitDecksForStart()}（子类 PlayerWaitingDialogMid 实现）
     * 按席位顺序统一上传，
     * 此处不发卡（避免“先上传席位0、其余席位未选→return false”造成的服务端部分上传脏状态），
     * 准备仅作为本地标记，返回 true。
     */
    protected boolean sendDeckIfLoaded() {
        if (soloMode) return true;
        List<List<Integer>> sec = parseDeckSections(currentDeckPath);
        if (sec == null) {
            SafeToast.show(context, mStringManager.getSystemString(1406, "无效卡组"), Toast.LENGTH_SHORT);
            return false;
        }
        if (listener != null) listener.onPlayerWaitingDeckUpdate(0, sec.get(0), sec.get(1), sec.get(2));
        return true;
    }

    /**
     * 解析 ydk 卡组文件为 [主卡组, 额外卡组, 副卡组] 三列表；路径为空/文件不可读/主卡组为空
     * 时返回 null。支持磁盘实体 ydk、卡包档案与 assets 人机卡组虚拟路径，供准备上传与 solo 开始时统一上传共用。
     */
    protected List<List<Integer>> parseDeckSections(String path) {
        if (path == null || path.isEmpty()) return null;
        if (!DeckUtil.ydkExists(path)) return null;
        List<Integer> main = new ArrayList<>();
        List<Integer> extra = new ArrayList<>();
        List<Integer> side = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                DeckUtil.openYdk(path), StandardCharsets.UTF_8))) {
            String line;
            int section = 0;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                if (line.equalsIgnoreCase("#main")) { section = 1; continue; }
                if (line.equalsIgnoreCase("#extra")) { section = 2; continue; }
                if (line.equalsIgnoreCase("!side")) { section = 3; continue; }
                if (line.startsWith("#")) continue;
                try {
                    // 本机没有的卡号换成同一张卡的另一个，与组卡界面读出的一致：换副卡组时要能显示，也要能按它重置
                    int code = PreReleaseCodes.known(Integer.parseInt(line));
                    switch (section) {
                        case 1: main.add(code); break;
                        case 2: extra.add(code); break;
                        case 3: side.add(code); break;
                    }
                } catch (NumberFormatException e) { /* skip */ }
            }
        } catch (Exception e) {
            return null;
        }
        if (main.isEmpty()) return null;
        List<List<Integer>> out = new ArrayList<>(3);
        out.add(main);
        out.add(extra);
        out.add(side);
        return out;
    }

    /** solo：席位 seat（0..required-1）是否已选定卡组。 */
    protected boolean soloSeatHasDeck(int seat) {
        return seat >= 0 && seat < soloSeatDeckPaths.length
                && soloSeatDeckPaths[seat] != null && !soloSeatDeckPaths[seat].isEmpty();
    }

    /** solo：开局所需的全部席位（0..requiredSoloSeats()-1）是否都已选定卡组。 */
    protected boolean soloAllSeatsHaveDeck() {
        int required = requiredSoloSeats();
        for (int seat = 0; seat < required; seat++) {
            if (!soloSeatHasDeck(seat)) return false;
        }
        return true;
    }
    /** 非 TAG solo 只展设 slot 1；TAG solo 展设 slot 1/2/3；无卡组时 GONE 多余席位。 */
    protected int requiredSoloSeats() {
        return isTagMode ? 4 : 2;
    }
    /** solo：设置某席位“准备”勾选框的勾选态（席位“准备”=已选卡组）；先摘监听避免触发上传回调。 */
    protected void setSoloSeatChecked(int seat, boolean checked) {
        if (seat < 0) return;
        CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
        if (seat >= checkboxes.length) return;
        CheckBox cb = checkboxes[seat];
        if (cb == null) return;
        cb.setOnCheckedChangeListener(null);
        cb.setChecked(checked);
        updateSelfCheckboxInteractivity();
    }
    /**
     * “/ai”呼叫 Bot 按钮可用性：仅当本房间决斗席位仍有空缺时可用（判定口径与服务端
     * {@code GameRoomMid#firstFreeSeat} 一致：TAG 4 席、其余 2 席，席位名非空即视为有人）；
     * 所有席位都有人时置灰不可点。纯单人(solo)模式服务端不接受 /ai，同样保持置灰。
     */
    protected void updateAiSummonButtonState() {
        if (btnAiSummon == null) return;
        int duelistCount = isTagMode ? 4 : 2;
        boolean hasFreeSeat = false;
        for (int i = 0; i < duelistCount; i++) {
            if (TextUtils.isEmpty(getPlayerName(i))) {
                hasFreeSeat = true;
                break;
            }
        }
        boolean enabled = hasFreeSeat && !soloMode;
        btnAiSummon.setEnabled(enabled);
        btnAiSummon.setTextColor(enabled ? Color.WHITE : Color.GRAY);
    }

    protected void updateStartButtonState() {
        // “/ai”按钮与开始按钮同源刷新：房主变更、TAG 模式回显、solo 开关、席位出入
        // （经 setPlayerReady/refreshPlayerDisplay）都会走到这里
        updateAiSummonButtonState();
        if (btnPwStartGame == null) return;
        if (!isHost) {
            btnPwStartGame.setEnabled(false);
            btnPwStartGame.setTextColor(Color.GRAY);
            return;
        }
        // 脚本/卡数据未加载完时不允许开局：半套脚本/卡数据会被 ocgcore 以空表永久缓存，
        // 缺脚本的卡之后也不会再加载（表现为只能盖放）。等待界面进度条就绪后解锁
        if (!scriptLoadReady) {
            btnPwStartGame.setEnabled(false);
            btnPwStartGame.setTextColor(Color.GRAY);
            return;
        }
        int duelistCount = isTagMode ? 4 : 2;
        // Solo 模式：房主一人代控全部席位，开始按钮以“开局所需的全部席位都已选定卡组”为准，
        // 与房主自身的“准备”解耦（solo 准备不再上传卡组，卡组在开始时按席位顺序统一上传），
        // 避免“未选齐就先点准备→上传失败/部分脏状态→之后选齐仍无法开始”。
        if (soloMode) {
            boolean ok = soloAllSeatsHaveDeck();
            btnPwStartGame.setEnabled(ok);
            btnPwStartGame.setTextColor(ok ? Color.WHITE : Color.GRAY);
            return;
        }
        CheckBox[] checkboxes = {chkPwPlayer1Ready, chkPwPlayer2Ready, chkPwPlayer3Ready, chkPwPlayer4Ready};
        // 对齐 duelclient.cpp STOC_HS_PLAYER_CHANGE L1238-1243：开始按钮仅以各座位准备勾选判定，
        // 不附加玩家名非空门槛——名字回显缺失/时序异常时曾导致全员准备后按钮仍永久置灰
        for (int i = 0; i < duelistCount; i++) {
            if (checkboxes[i] == null || !checkboxes[i].isChecked()) {
                btnPwStartGame.setEnabled(false);
                btnPwStartGame.setTextColor(Color.GRAY);
                return;
            }
        }
        btnPwStartGame.setEnabled(true);
        btnPwStartGame.setTextColor(Color.WHITE);
        // 一键人机：本键首次点亮即自动开局（人机席位已准备、脚本也已就绪）
        autoStartIfReady();
    }
    public interface CardNameResolver {
        String resolve(int cardCode);
    }

    protected CardNameResolver cardNameResolver;

    public void setCardNameResolver(CardNameResolver resolver) {
        this.cardNameResolver = resolver;
    }

    // ==================================================================
    // 脚本 / 卡数据加载进度（进等待界面即开始，就绪前“开始”置灰）
    // ==================================================================

    protected void bindScriptLoadingViews(View root) {
        layoutScriptLoading = root.findViewById(R.id.layout_script_loading);
        tvScriptLoading = root.findViewById(R.id.tv_script_loading);
        pbScriptLoading = root.findViewById(R.id.pb_script_loading);
    }

    /**
     * 开始监控脚本/卡数据加载进度（show() 内调用）：立即刷新一次，随后 250ms 轮询到就绪。
     * 同时拉起引擎预热（幂等）——等待界面一出现就开始引导，进度才有内容可显示；
     * 就绪前“开始”保持置灰，避免带半套脚本/卡数据开局（缺脚本的卡会被 ocgcore
     * 永久缓存为空表，之后补齐也不再加载，表现为只能盖放）。
     */
    protected void startScriptLoadMonitor() {
        NativeScriptBootstrap.warmUpAsync("WaitingScriptLoad", "等待界面-脚本加载");
        refreshScriptLoadProgress();
    }

    protected void stopScriptLoadMonitor() {
        pwEmoteHandler.removeCallbacks(scriptLoadPoll);
    }

    /** 刷新一次进度并安排下一轮轮询；就绪时隐藏进度区、解锁开始按钮 */
    private void refreshScriptLoadProgress() {
        pwEmoteHandler.removeCallbacks(scriptLoadPoll);
        // 用户规格：在线游戏（连接外部服务器）加入/建房时，本局脚本与卡数据由远端
        // 服务端加载，本地引擎引导状态与本房间无关——不显示进度区与「卡片脚本加载失败，
        // 请退出后重试」，停止轮询也不据此置灰开始按钮（引擎预热照常后台进行，录像回放仍需要）
        if (!isLocalHostedRoom()) {
            scriptLoadReady = true;
            if (layoutScriptLoading != null) layoutScriptLoading.setVisibility(View.GONE);
            return;
        }
        ScriptLoadStatus.Snapshot s = ScriptLoadStatus.snapshot();
        boolean wasReady = scriptLoadReady;
        scriptLoadReady = s.ready;
        if (layoutScriptLoading != null) {
            layoutScriptLoading.setVisibility(s.ready ? View.GONE : View.VISIBLE);
        }
        if (wasReady != s.ready) {
            // 就绪态翻转：重评开始按钮（未就绪→置灰；就绪→按席位/准备态恢复）
            updateStartButtonState();
        }
        if (!s.ready) {
            if (tvScriptLoading != null) {
                tvScriptLoading.setText(s.failed
                        ? context.getString(R.string.script_loading_failed)
                        : context.getString(R.string.script_loading_progress,
                                context.getString(stageLabelRes(s.stage)), s.percent));
            }
            if (pbScriptLoading != null) {
                pbScriptLoading.setProgress(s.percent);
            }
        }
        // 持续轮询：期间若又起了新的资源检查（如 ACTION_RELOAD）也能重新显示进度并锁开始；
        // 就绪后降为 500ms 一次，开销只是一次静态字段读取
        pwEmoteHandler.postDelayed(scriptLoadPoll, s.ready ? 500L : 250L);
    }

    /** 当前房间是否由本机建房者会话承载（局域网建主/人机对战）：在线游戏与加入
     *  他人主机时为假（判定实现在 GameEngine#isLocalHostedRoom） */
    private boolean isLocalHostedRoom() {
        if (!(context instanceof YGOProActivity)) return false;
        GameEngine engine = ((YGOProActivity) context).getEngine();
        return engine != null && engine.isLocalHostedRoom();
    }

    /** 当前最拖后腿的加载阶段对应的文案资源 */
    private static int stageLabelRes(int stage) {
        switch (stage) {
            case ScriptLoadStatus.STAGE_SCRIPT:
                return R.string.script_loading_stage_script;
            case ScriptLoadStatus.STAGE_CDB:
                return R.string.script_loading_stage_cdb;
            default:
                return R.string.script_loading_stage_engine;
        }
    }

    protected PlayerWaitingDialogBase(Context context, OnPlayerWaitingListener listener) {
        this.context = context;
        this.listener = listener;
    }
}
