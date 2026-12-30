package cn.garymb.ygomobile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import cn.garymb.ygodata.YGOGameOptions;
import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.core.IrrlichtBridge;
import cn.garymb.ygomobile.engine.NativeScriptBootstrap;
import cn.garymb.ygomobile.game.chat.ChatInputUI;
import cn.garymb.ygomobile.game.deck.DeckEditorManager;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.game.gamefield.GameField;
import cn.garymb.ygomobile.game.gamefield.ClientCard;
import cn.garymb.ygomobile.game.gamefield.GameFieldController;
import cn.garymb.ygomobile.game.gamefield.GameTopInfoManager;
import cn.garymb.ygomobile.game.replay.ReplayPlayer;
import cn.garymb.ygomobile.game.select.ShowDialogUtil;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.render.card.CardDetailPanel;
import cn.garymb.ygomobile.render.gamefieldview.GameFieldView;
import cn.garymb.ygomobile.render.spec.SpecEffectOverlay;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.ui.dialogs.lobby.CreateHostDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.DuelLogDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.EmotionDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.LanModeDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.MainMenuDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.PlayerWaitingDialog;
import cn.garymb.ygomobile.ui.dialogs.replay.ReplayModeDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.SettingsDialog;
import cn.garymb.ygomobile.ui.dialogs.lobby.SingleModeDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;
import cn.garymb.ygomobile.utils.CrashHandler;
import cn.garymb.ygomobile.utils.DraggablePopupHelper;
import cn.garymb.ygomobile.utils.FullScreenUtils;
import cn.garymb.ygomobile.utils.ImePopupAdjuster;
import cn.garymb.ygomobile.utils.RightAlignedTiledDrawable;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.DataManager;
import ocgcore.StringManager;


/**
 * 决斗主界面门面的引擎中间层（继承链第三层）：引擎/音频/图像资源初始化
 * （initEngine/loadData/startWindbotListener/warmUpDuelEngine）、外部直达启动
 * 参数处理（handleDirectIntent/handleArgs/joinFromOptions）与位置名/应答等
 * 工具方法；实现基类声明的部分 abstract 钩子，场景导航钩子由叶子层实现。
 */
abstract class YGOProActivityEngine extends YGOProActivityUi {
    protected void initEngine() {
        AppsSettings appsSettings = AppsSettings.get();
        soundManager = new SoundManager(this);
        // 初始化即按保存的音频设置应用（对齐 gframe game.cpp LoadConfig：
        // enable_sound/sound_volume/enable_music/music_volume/chkSwitchBGM）
        soundManager.init(
                appsSettings.getIntSettings("soundVolume", 50) / 100.0,
                appsSettings.getIntSettings("musicVolume", 50) / 100.0,
                appsSettings.getIntSettings("chkEnableSound", 1) == 1,
                appsSettings.getIntSettings("chkEnableMusic", 1) == 1);
        soundManager.setMusicMode(appsSettings.getIntSettings("chkSwitchBGM", 1) == 1);
        // 召唤主题歌（chants）播完：按当前场景重新选曲恢复 BGM
        soundManager.setOnChantFinishListener(this::updateBGM);

        imageLoader = new ImageLoader(true);

        // 引擎回调与对话框监听分别下沉到同包协作类，经包级私有直连本门面的共享状态/UI 编排
        engineCallback = new EngineCallbackDelegate((YGOProActivity) this);
        menuNav = new MainMenuNavigator((YGOProActivity) this);

        engine = new GameEngine(soundManager);
        engine.setListener(engineCallback);
        engine.setPlayerName(Constants.PlayerName);
        // 提示栏取字符串资源需用本 Activity 上下文（BaseActivity 按各 Activity 的 Resources 覆写
        // 游戏语言，Application 上下文会退回系统语言）
        engine.setUiContext(this);

        TextureLoader.get().init();

        cardDetailPanel.setImageLoader(imageLoader);
        cardDetailPanel.bindSideButtonIcons();
        fieldCtl.init(engine, imageLoader);

        // 初始化时通过 getIntSettings 统一应用全部已保存设置到对应功能
        applySettingsToEngine();
    }

    protected void loadData() {
        Thread t = new Thread(() -> {
            if (DataManager.get().load(false)) {
                Log.i(TAG, "DataManager loaded");
            } else {
                Log.e(TAG, "DataManager load failed");
            }
        }, "DataLoad");
        CrashHandler.getInstance().hookThread(t, "游戏-卡片数据加载");
        t.start();
    }

    /**
     * 初始化即后台启动 windbot：提前完成 WindBotNative.initAndroid 与 RUN_WINDBOT 监听注册，
     * 使人机对战不必等到进入 PlayerWaitingDialog 才初始化（原 ResCheckTask 路径在
     * isOnlyGame 直达决斗界面时会被跳过），节约启动等待时间。
     * initAndroid 在 WindBotService 内做了进程级去重：MainActivity 已初始化过时
     * 此处仅确保监听已注册，不会重复重载牌组/数据库注册表。
     */
    protected void startWindbotListener() {
        Thread t = new Thread(() -> {
            WindBotService.startListening(getApplicationContext());
            Log.i(TAG, "WindBot listener ready");
        }, "WindBotInit");
        CrashHandler.getInstance().hookThread(t, "游戏-WindBot初始化");
        t.start();
    }

    /**
     * 启动即在子线程引导 native 决斗引擎：旧版物化残留回收、
     * cards.cdb/卡包 cdb 直读装载（{@code NativeScriptBootstrap#ensureEngineReady} 的全部
     * 环节，即 {@code OcgDuelEngine.init} 的首次一次性开销：扫档案中央目录建索引 + 装载卡数据）
     * 在 Activity 创建的
     * 第一刻就开始后台进行，与主菜单/建房/猜拳/选先后攻全部并行，使首次建立
     * 局域网主机与开局发牌都无需再等待引擎引导。预热进程内最早锚点已在
     * {@code App#onCreate}（AppEngineWarmUp），此处是同幂等方法的重申入口：
     * App 阶段因资源目录尚未就绪等瞬态原因失败时，本处重试链（含延后重试）
     * 继续覆盖；已就绪时 ensureEngineReady 毫秒级返回，不重复清理/加载。
     */
    protected void warmUpDuelEngine() {
        NativeScriptBootstrap.warmUpAsync("EngineWarmUp", "游戏-引擎预热");
    }
    protected boolean handleDirectIntent(Intent intent) {
        if (intent == null) return false;

        // 不带 Class 参数的 getParcelableExtra 在 Android 13 上已进废弃/移除时间表：33+ 走带类型的重载
        YGOGameOptions options = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? intent.getParcelableExtra(YGOGameOptions.YGO_GAME_OPTIONS_BUNDLE_KEY, YGOGameOptions.class)
                : intent.getParcelableExtra(YGOGameOptions.YGO_GAME_OPTIONS_BUNDLE_KEY);
        if (options != null) {
            long time = intent.getLongExtra(YGOGameOptions.YGO_GAME_OPTIONS_BUNDLE_TIME, 0);
            if (System.currentTimeMillis() - time < YGOGameOptions.TIME_OUT) {
                // 用户规格：外部直连同样不得在连接建立当拍就进玩家等待界面——先登记“等回执”，
                // STOC_JOIN_GAME 到达后才由 MainMenuNavigator 弹窗；失败则弹错并落到局域网主界面
                beginDirectRoomJoin(options.mUserName);
                joinFromOptions(options);
                return true;
            }
        }

        String[] args = IrrlichtBridge.getArgs(intent);
        if (args != null && args.length > 0) {
            return handleArgs(args);
        }

        // 模拟起手页的“人机测试”：不洗牌、不检查卡组、悠悠锁剪刀的一键人机局
        if (intent.getBooleanExtra(YGOStarter.EXTRA_OPENING_HAND_BOT_DUEL, false)) {
            startOpeningHandBotDuel(intent);
            return true;
        }

        String host = intent.getStringExtra("host");
        if (!TextUtils.isEmpty(host)) {
            int port = intent.getIntExtra("port", 7911);
            String room = intent.getStringExtra("room");
            saveLastConnectionInfo(Constants.PlayerName, host, port, room, "");
            beginDirectRoomJoin(Constants.PlayerName);
            engine.connectToServer(host, port, false,
                    room != null ? room : "", "",
                    0, 0, 5, 8000, 5, 1, 0, false, false);
            return true;
        }

        if (intent.getBooleanExtra("botMode", false)) {
            engine.setBotMode(true);
            engine.connectToServer("127.0.0.1", 7911, true,
                    "Bot Game", "",
                    5, 0, 5, 8000, 5, 1, 0, true, false);
            engine.startBotDuel("127.0.0.1", 7911, "", "");
            getMainMenuDialog().hideMainMenu();
            return true;
        }

        return false;
    }

    /**
     * 模拟起手 → 人机测试（仅新游戏 UI）：按 SingleModeDialog 人机建主的同一套参数直接开本地人机局——
     * 无禁限(lflist=0) / 放开卡池(rule=5) / 单局 / 大师规则2020，不检查卡组、不洗牌，
     * 初始 5 张起手、每回合抽 1，保证“不洗牌”下开局手牌就是玩家刚确认的 5（或 6）张；
     * 拉起悠悠（命令行已带 Hand=1，只出剪刀），等待界面自动准备、人机入座后自动开局。
     */
    private void startOpeningHandBotDuel(Intent intent) {
        startOpeningHandBotDuel(
                intent.getStringExtra(YGOStarter.EXTRA_OPENING_HAND_BOT_COMMAND),
                intent.getStringExtra(YGOStarter.EXTRA_OPENING_HAND_DECK_PATH),
                intent.getIntExtra(YGOStarter.EXTRA_OPENING_HAND_START_HAND, 5));
    }

    /**
     * 一键人机建主（新开一局）：等待界面自动准备、人机入座后自动开局。
     * 外部直达（Intent 分支）与对局内卡组编辑器的“人机测试”（restartAsOpeningHandBotDuel）共用。
     */
    public void startOpeningHandBotDuel(String botCommand, String deckPath) {
        startOpeningHandBotDuel(botCommand, deckPath, 5);
    }

    public void startOpeningHandBotDuel(String botCommand, String deckPath, int startHand) {
        final GameEngine engine = this.engine;
        if (engine == null || TextUtils.isEmpty(botCommand)) return;
        final int handCount = startHand > 0 ? startHand : 5;
        engine.setBotMode(true);
        engine.setPlayerName(Constants.PlayerName);
        // 本局由模拟起手页开启：对局结束/退出等待回单人页（与 SingleModeDialog 入口同口径）
        singleModeSession = true;
        // 1. 建立局域网主机：参数对齐 SingleModeDialog 人机建主（lflist=0 无禁限 / rule=5 放开卡池 /
        //    单局 / duel_rule=5 大师规则2020 / 不检查卡组 / 不洗牌 / 8000 LP / handCount 张起手 / 每回合抽 1）
        engine.startLocalServerWithSettings(0, 5, 0, 5,
                true, true,
                8000, handCount, 1, 0,
                false,
                "Bot Game", "");
        // 房主已掌握全部房间设置：预写入引擎缓存并置 hasJoinRoomInfoCache，
        // 使等待界面就绪即刷新房间信息（与 SingleModeDialog 人机分支同口径）
        engine.gameLflist = 0;
        engine.gameRule = 5;
        engine.gameMode = 0;
        // 走 setDuelRule 而非直写 dInfo：场地底图与卡片落点按 duel_rule 分流
        engine.field.setDuelRule(5);
        engine.gameNoCheckDeck = 1;
        engine.gameNoShuffleDeck = 1;
        engine.gameStartLp = 8000;
        engine.gameStartHand = handCount;
        engine.gameDrawCount = 1;
        engine.gameTimeLimit = 0;
        engine.hasJoinRoomInfoCache = true;
        // 2. 进入玩家等待界面（作为主机，开自动准备 + 人机就绪后自动开局）
        PlayerWaitingDialog.showPlayerWaitingForBotHost((YGOProActivity) this, true, deckPath);
        // 3. 启动 WindBot 连接本地主机并入座（第二参数空串 = 用悠悠命令行里的内置卡组）
        engine.launchWindBot("127.0.0.1", 7911,
                Collections.singletonList(botCommand), Collections.singletonList(""));
        getMainMenuDialog().hideMainMenu();
    }

    protected boolean handleArgs(String[] args) {
        boolean keepOnReturn = false;
        boolean showReplayDialog = false;
        boolean showSingleDialog = false;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("-k".equals(arg)) {
                keepOnReturn = true;
                exitOnReturn = false;
			} else if ("-p2p".equals(arg) || "-p2p-host".equals(arg)) {
				if (isDuelSessionBusy() || isReplaySessionActive()) {
					return true;
				}
				if ("-p2p-host".equals(arg)) {
					dialogContainer.post(() -> {
						getMainMenuDialog().hideMainMenu();
						menuNav.onCreateHostRequested(cn.garymb.ygomobile.network.P2pSettings.nickname(), true);
					});
				} else {
					dialogContainer.post(() -> LanModeDialog.showP2pModeDialog((YGOProActivity) YGOProActivityEngine.this));
				}
				return true;
            } else if ("-r".equals(arg)) {
                // 正在游戏（局域网对战/人机/残局/观战，含房间等待与结算收尾）时不得从外部强行切去
                // 播录像：startReplayPlayback 会 hideMainMenu + hideLanDialogsForDuel + enterReplayUI
                // + resetField 整层接管决斗界面，正在进行的对局会被盖掉且询问弹窗/场面丢失。
                // 故只提示不动界面（返回 false 走默认分支）；录像回放本身不算对局，回放中
                // 从外部点播下一个录像仍正常接管（见 isDuelSessionBusy）
                if (isDuelSessionBusy()) {
                    Log.i(TAG, "external replay open ignored: duel in progress");
                    YGOUtil.show(getString(R.string.replay_blocked_in_duel), Toast.LENGTH_LONG);
                    return false;
                }
                exitOnReturn = !keepOnReturn;
                String replayName = null;
                if (i + 1 < args.length && !args[i + 1].startsWith("-")) {
                    replayName = args[i + 1];
                    i++;
                }
                if (replayName != null) {
                    File replayFile = new File(AppsSettings.get().getResourcePath() + "/" + Constants.CORE_REPLAY_PATH, replayName);
                    if (replayFile.exists()) {
                        getMainMenuDialog().hideMainMenu();
                        ReplayModeDialog.startReplayPlayback((YGOProActivity) this, replayFile.getAbsolutePath(), 1);
                        return true;
                    }
                } else {
                    showReplayDialog = true;
                }
            } else if ("-s".equals(arg)) {
                // 与外部打开 .yrp 同一闸门，但多拦一层“正在播录像”：残局是另一场本地引擎会话，
                // 与回放共用同一条实况管线与同一个 GameField，并行会互相写坏场面（判据差异见
                // {@code YGOProActivityBase.isDuelOrReplayBusy}）。被拦时同样只提示不动界面。
                if (isDuelSessionBusy() || isReplaySessionActive()) {
                    Log.i(TAG, "external single-mode open ignored: session in progress");
                    YGOUtil.show(getString(R.string.single_blocked_in_duel), Toast.LENGTH_LONG);
                    return false;
                }
                exitOnReturn = !keepOnReturn;
                String singleName = null;
                if (i + 1 < args.length && !args[i + 1].startsWith("-")) {
                    singleName = args[i + 1];
                    i++;
                }
                if (singleName != null) {
                    // 用户确认：files/ygocore/single 不再从 assets 拷贝；残局 lua 优先看
                    // 当前资料语言对应的 asset 目录（中文 data/single、其他 en/data/single），
                    // asset 不存在时才回退到本地实体文件（兼容用户自行下载的 lua）。
                    // 实际脚本内容仍由 native scriptReader 按 "./single/xxx.lua" 取，
                    // 此处只需保证“名字在 asset 或本地能命中一项”即可拉起
                    String assetVirtual = cn.garymb.ygomobile.utils.DeckUtil.assetVirtualPath(
                            ocgcore.MultiLangData.assetSinglePrefix() + "/" + singleName);
                    File local = new File(AppsSettings.get().getResourcePath()
                            + "/" + Constants.CORE_SINGLE_PATH, singleName);
                    boolean assetHit = cn.garymb.ygomobile.utils.DeckUtil.isAssetVirtualPath(assetVirtual)
                            && cn.garymb.ygomobile.utils.DeckUtil.openAssetForRead(
                                    cn.garymb.ygomobile.utils.DeckUtil.assetPathOf(assetVirtual));
                    if (assetHit || local.exists()) {
                        getMainMenuDialog().hideMainMenu();
                        // 优先传 asset 虚拟路径，回退本地绝对路径；SingleModeRunner 只用文件名
                        String luaPath = assetHit ? assetVirtual : local.getAbsolutePath();
                        engine.startSingleMode(luaPath, false); // 默认不使用顶端返回
                        return true;
                    }
                } else {
                    showSingleDialog = true;
                }
            } else if ("-j".equals(arg) || "-c".equals(arg)) {
                exitOnReturn = !keepOnReturn;
            }
        }

        if (showReplayDialog) {
            directEnterMode = 1;
            dialogContainer.post(() -> ReplayModeDialog.showReplayModeDialog((YGOProActivity) YGOProActivityEngine.this));
            return true;
        }

        if (showSingleDialog) {
            directEnterMode = 2;
            dialogContainer.post(() -> SingleModeDialog.showSingleModeDialog((YGOProActivity) YGOProActivityEngine.this));
            return true;
        }

        return false;
    }

    protected void joinFromOptions(YGOGameOptions options) {
        String host = options.mServerAddr;
        int port = options.mPort;
        String room = options.mRoomName != null ? options.mRoomName : "";
        String user = options.mUserName != null ? options.mUserName : Constants.PlayerName;
        String password = options.mRoomName != null ? options.mRoomName : "";
        saveLastConnectionInfo(user, host, port, room, password);
        engine.setPlayerName(user);
        engine.connectToServer(host, port, false, room, password,
                0, 0, 5, 8000, 5, 1, 0, false, false);
    }
    protected String getLocationName(int location) {
        switch (location) {
            case 0x01:
                return "卡组";
            case 0x02:
                return "手牌";
            case 0x04:
                return "怪兽区";
            case 0x08:
                return "魔陷区";
            case 0x10:
                return "墓地";
            case 0x20:
                return "除外";
            case 0x40:
                return "额外";
            case 0x80:
                return "超量素材";
            default:
                return "区域" + location;
        }
    }

    public void showCardInfoPanel(ClientCard card) {
        cardDetailPanel.showCardInfo(card);
    }

    /**
     * 回放结束：用阶段文字（case 101）显示胜负 + 胜利原因，委托 EngineCallbackDelegate 的居中特效层。
     * 胜负归属（YOU WIN / YOU LOSE / DRAW）与说明里的【败方】昵称都由 delegate 按当前视角换算
     *（对齐 duelclient.cpp MSG_WIN 的 LocalPlayer(player)），调用方不再传胜者名。
     */
    public void showReplayResult(int winner, int reason) {
        if (engineCallback != null) engineCallback.showReplayResult(winner, reason);
    }

    // 录像回放的召唤/连锁/无效大图与阶段文字已由实况管线（EngineCallbackDelegate 的消息回调）
    // 直接派发，回放不再需要一套专用转发入口

    // === Response helpers ===

    public void sendResponseInt(int value) {
        ByteBuffer buf = ByteBuffer.allocate(4);
        buf.order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(value);
        engine.sendResponse(buf.array());
    }
}

