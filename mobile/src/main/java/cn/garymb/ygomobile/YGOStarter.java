package cn.garymb.ygomobile;


import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;

import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.bumptech.glide.signature.MediaStoreSignature;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.HashMap;

import cn.garymb.ygodata.YGOGameOptions;
import cn.garymb.ygomobile.core.IrrlichtBridge;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.home.ResCheckTask;
import cn.garymb.ygomobile.ui.plus.ViewTargetPlus;
import cn.garymb.ygomobile.utils.ComponentUtils;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.utils.glide.GlideCompat;


public class YGOStarter {
    private static final String TAG = "YGOStarter";
    private static Bitmap mLogo;

    // === 模拟起手 → 人机测试的直达参数（仅新游戏 UI 的 YGOProActivity 受理） ===
    /** 标记本次启动为一键人机局（不洗牌、不检查卡组、悠悠锁剪刀） */
    public static final String EXTRA_OPENING_HAND_BOT_DUEL = "openingHandBotDuel";
    /** 待拉起人机（悠悠）的命令行；须已追加 Hand=1（AI 只出剪刀） */
    public static final String EXTRA_OPENING_HAND_BOT_COMMAND = "openingHandBotCommand";
    /** 我方本局使用的卡组（模拟起手改序并保存后的当前卡组） */
    public static final String EXTRA_OPENING_HAND_DECK_PATH = "openingHandDeckPath";
    /** 我方初始起手张数（默认 5；多选「指定起手」为主卡组被勾卡数） */
    public static final String EXTRA_OPENING_HAND_START_HAND = "openingHandStartHand";

    private static void setFullScreen(Activity activity, ActivityShowInfo activityShowInfo) {
        activity.getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (activity instanceof AppCompatActivity) {
            ActionBar actionBar = ((AppCompatActivity) activity).getSupportActionBar();
            if (actionBar != null) {
                actionBar.hide();
            }
        } else {
            android.app.ActionBar actionBar = activity.getActionBar();
            if (actionBar != null) {
                actionBar.hide();
            }
        }
    }

    private static void quitFullScreen(Activity activity, ActivityShowInfo activityShowInfo) {
        if (activity instanceof AppCompatActivity) {
            ActionBar actionBar = ((AppCompatActivity) activity).getSupportActionBar();
            if (activityShowInfo.hasSupperbar && actionBar != null) {
                actionBar.show();
            }
        } else {
            android.app.ActionBar actionBar = activity.getActionBar();
            if (activityShowInfo.hasBar && actionBar != null) {
                actionBar.show();
            }
        }
        final WindowManager.LayoutParams attrs = activity.getWindow().getAttributes();
        attrs.flags &= (~WindowManager.LayoutParams.FLAG_FULLSCREEN);
        activity.getWindow().setAttributes(attrs);
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
    }

    @SuppressLint("SourceLockedOrientationActivity")
    private static void showLoadingBg(Activity activity) {
        ActivityShowInfo activityShowInfo = Infos.get(activity);
        if (activityShowInfo == null) {
            return;
        }
        activityShowInfo.isRunning = true;
        activityShowInfo.rootOld = activityShowInfo.mRoot.getBackground();
        activityShowInfo.mContentView.setVisibility(View.INVISIBLE);
        //读取当前的背景图，如果卡的话，可以考虑缓存bitmap
        File bgfile = new File(AppsSettings.get().getCoreSkinPath(), Constants.CORE_SKIN_BG);
        if (bgfile.exists()) {
//            .getApplicationContext()
            GlideCompat.with(activity).load(bgfile)
                    .signature(new MediaStoreSignature("image/*", bgfile.lastModified(), 0))
                    .transition(DrawableTransitionOptions.withCrossFade())
                    .diskCacheStrategy(DiskCacheStrategy.NONE)
                    .into(activityShowInfo.mViewTarget);
        } else {
            GlideCompat.with(activity.getApplicationContext()).load(R.drawable.bg).into(activityShowInfo.mViewTarget);
        }
        // 仅当“游戏横屏锁定/竖屏锁定”启用时强制对应方向（与 YGOProActivity 启动方向逻辑一致）；
        // 用 LANDSCAPE/PORTRAIT 而非 SENSOR_*：锁定档下不允许同轴 180° 翻转（用户规格）；
        // 两者均未开启则不强制，保持当前启动页方向，使游戏按系统当前竖/横屏方向直接启动
        if (AppsSettings.get().isLockSreenOrientation()) {
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        } else if (AppsSettings.get().isLockPortraitOrientation()) {
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }
        // 记下这次被改了方向请求的宿主首页：决斗界面退出时要把它还回竖屏（见 restoreHostOrientation）
        sHostActivity = new WeakReference<>(activity);
        setFullScreen(activity, activityShowInfo);
    }

    private static void hideLoadingBg(Activity activity, ActivityShowInfo activityShowInfo) {
        mLogo = null;
        activityShowInfo.mContentView.setVisibility(View.VISIBLE);
        if (Build.VERSION.SDK_INT >= 16) {
            activityShowInfo.mRoot.setBackground(activityShowInfo.rootOld);
        } else {
            activityShowInfo.mRoot.setBackgroundDrawable(activityShowInfo.rootOld);
        }
        activity.setRequestedOrientation(activityShowInfo.oldRequestedOrientation);
        quitFullScreen(activity, activityShowInfo);
    }

    /**
     * 对添加用于展示的相关信息
     *
     * @param activity
     * @return
     */
    public static ActivityShowInfo onCreated(Activity activity) {
        ActivityShowInfo activityShowInfo = Infos.get(activity);
        if (activityShowInfo == null) {
            activityShowInfo = new ActivityShowInfo();
            Infos.put(activity, activityShowInfo);
//            Log.i("checker", "init:" + activity);
        }
        activityShowInfo.oldRequestedOrientation = activity.getRequestedOrientation();
//        Log.w("checker", "activityShowInfo.oldRequestedOrientation=" + activityShowInfo.oldRequestedOrientation);
        if (activityShowInfo.oldRequestedOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
            activityShowInfo.oldRequestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        }
        activityShowInfo.mRoot = activity.getWindow().getDecorView();
        activityShowInfo.mViewTarget = new ViewTargetPlus(activityShowInfo.mRoot);
        activityShowInfo.mContentView = activityShowInfo.mRoot.findViewById(android.R.id.content);
        activityShowInfo.rootOld = activityShowInfo.mRoot.getBackground();
        if (activity instanceof AppCompatActivity) {
            ActionBar actionBar = ((AppCompatActivity) activity).getSupportActionBar();
            if (actionBar != null) {
                activityShowInfo.hasSupperbar = actionBar.isShowing();
            }
        } else {
            android.app.ActionBar actionBar = activity.getActionBar();
            if (actionBar != null) {
                activityShowInfo.hasBar = actionBar.isShowing();
            }
        }
        return activityShowInfo;
    }

    public static void onDestroy(Activity activity) {
        Infos.remove(activity);
    }

    public static void onResumed(Activity activity) {
        ActivityShowInfo activityShowInfo = Infos.get(activity);
//        Log.i("checker", "resume:" + activity);
        if (activityShowInfo == null) {
            return;
        }
        if (!activityShowInfo.isFirst) {
            hideLoadingBg(activity, activityShowInfo);
        }
        activityShowInfo.isFirst = false;
        activityShowInfo.isRunning = false;
    }

    /**
     * 退出决斗界面时把「加载背景」期间改过的宿主首页方向请求还回去（由 YGOProActivity 在
     * onPause（finishing）与 onDestroy 各调一次，幂等）：横屏锁定开启时 {@link #showLoadingBg}
     * 把宿主改成了 LANDSCAPE/PORTRAIT，
     * 正常返回靠 {@link #onResumed}→{@link #hideLoadingBg} 恢复；但若首页此刻已被系统重建
     * （进程内重新 onCreate，Infos 里是新条目、isFirst 仍为真）或加载背景根本没铺上，
     * 就没有任何一层把方向请求改回来，屏幕会停在横屏——此处按当前宿主实例兜一层。
     */
    public static void restoreHostOrientation() {
        Activity host = sHostActivity.get();
        if (host == null || host.isFinishing() || host.isDestroyed()) return;
        ActivityShowInfo info = Infos.get(host);
        int target = info != null && info.oldRequestedOrientation
                != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                ? info.oldRequestedOrientation : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        if (host.getRequestedOrientation() != target) {
            host.setRequestedOrientation(target);
        }
    }

    private static long lasttime = 0;

    /**
     * 模拟起手弹窗的“人机测试”门控：资源检查未完成、或已有决斗界面占着对局时不允许再开新局。
     * 被拦下时给出提示（已在游戏中则把新 UI 的决斗界面拉回前台），调用方据此不要
     * 提前改序/保存卡组，避免“没开成局却把卡组改了”。
     */
    public static boolean canStartOpeningHandBotDuel(Context context) {
        if (ResCheckTask.isCheckRunning()) {
            Log.w(TAG, "一键人机被拒：资源检查尚未完成");
            YGOUtil.show(R.string.dont_start_game);
            return false;
        }
        if (YGOProActivityBase.isGameDuelBusy() || isGameRunning(context)) {
            YGOUtil.show(R.string.tip_return_to_duel);
            if (YGOProActivityBase.isGameDuelBusy()) {
                bringDuelToFront(context);
            }
            return false;
        }
        return true;
    }

    /**
     * 模拟起手 → 人机测试：以「不洗牌、不检查卡组、悠悠锁剪刀」的参数直接开一局人机，
     * 我方卡组用 {@code deckPath}（已改序并保存的当前卡组）。
     * <p>
     * 仅新游戏 UI 受理：经典界面没有这套本地人机建主/等待界面流程，调用前应先经
     * OpeningHandBotDuel#ensureNativeGameUi 确认并打开“实验室：新游戏UI”。
     */
    public static boolean startOpeningHandBotDuel(Activity activity, String botCommand, String deckPath) {
        return startOpeningHandBotDuel(activity, botCommand, deckPath, 5);
    }

    public static boolean startOpeningHandBotDuel(Activity activity, String botCommand, String deckPath, int startHand) {
        if (ResCheckTask.isCheckRunning()) {
            YGOUtil.show(R.string.dont_start_game);
            return false;
        }
        if (!AppsSettings.get().isNativeGameMode()) {
            return false;
        }
        // 与 startGame 同策略：距上次启动超过 1 秒才铺加载背景，避免连点把背景反复切走
        if (System.currentTimeMillis() - lasttime >= 1000) {
            lasttime = System.currentTimeMillis();
            showLoadingBg(activity);
        }
        Intent intent = new Intent(activity, YGOProActivity.class);
        intent.putExtra(EXTRA_OPENING_HAND_BOT_DUEL, true);
        intent.putExtra(EXTRA_OPENING_HAND_BOT_COMMAND, botCommand);
        intent.putExtra(EXTRA_OPENING_HAND_DECK_PATH, deckPath);
        intent.putExtra(EXTRA_OPENING_HAND_START_HAND, startHand);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(intent);
        return true;
    }

    /**
     * @param activity
     * @param options
     * @param args     例如(播放完退出游戏)：-r 1111.yrp
     *                 或者(播放完不退出游戏)：-k -r 1111.yrp
     */
    public static void startGame(Activity activity, YGOGameOptions options, String... args) {
        // 首次资源检查还在进行中：cards.cdb / 卡包 / 脚本可能尚未落地，此时进对局会拿到
        // 空卡池或半套脚本（卡无法召唤/效果不生效），故不进对局并给出提示。这道闸门只拦对局
        // 入口（服务器列表加入/单机/录像/残局/外部 uri 等全部经本方法），界面其它操作照常；
        // 检查完成前无法操作的旧行为，已由顶部的进度条浮窗代替
        if (ResCheckTask.isCheckRunning()) {
            Log.w(TAG, "startGame 被拒：资源检查尚未完成");
            YGOUtil.show(R.string.dont_start_game);
            return;
        }
        //如果距离上次加入游戏的时间大于1秒才处理
        if (System.currentTimeMillis() - lasttime >= 1000) {
            lasttime = System.currentTimeMillis();
            Log.e(TAG, "设置背景前" + System.currentTimeMillis());
            //显示加载背景
            showLoadingBg(activity);
            Log.e(TAG, "设置背景后" + System.currentTimeMillis());
        }
        Class<?> targetActivity;
        if (AppsSettings.get().isNativeGameMode() || java.util.Arrays.asList(args).contains("-p2p")
				|| java.util.Arrays.asList(args).contains("-p2p-host")) {
            targetActivity = YGOProActivity.class;
        } else {
            targetActivity = YGOMobileActivity.class;
        }
        Intent intent = new Intent(activity, targetActivity);
        if (options != null) {
            intent.putExtra(YGOGameOptions.YGO_GAME_OPTIONS_BUNDLE_KEY, options);
            intent.putExtra(YGOGameOptions.YGO_GAME_OPTIONS_BUNDLE_TIME, System.currentTimeMillis());
        }
        IrrlichtBridge.setArgs(intent, args);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Log.e(TAG, "跳转前" + System.currentTimeMillis());
        activity.startActivity(intent);
        Log.e(TAG, "跳转后" + System.currentTimeMillis());
    }

    /**
     * 回到已在运行的决斗界面（{@link YGOProActivity}）：外部打开 .yrp 被「正在进行游戏」拦下时
     * 用，让用户直接回到对局，而不是停在刚被系统拉起的首页（需再手点「点此返回决斗」）。
     * <p>调起时本方法所在页通常正压在决斗界面之上（外部 VIEW intent 命中 MainActivity，而
     * singleTop 只救栈顶，于是系统在同一个 task 里新建了一个首页实例），故必须带 CLEAR_TOP：
     * 只给 NEW_TASK 会在决斗界面之上再开一个<b>新的</b> {@link YGOProActivity} 实例，旧实例连同
     * 正在进行的对局就此作废。CLEAR_TOP 配合清单里的 singleTop 令已有实例回到栈顶、收掉压在其
     * 上面的页面并回调 onNewIntent；本 intent 不带 -r 等直达参数，onNewIntent 取不到内容即
     * 原样停在当前对局，既不起播录像也不重建引擎。
     * <p>不走 {@link #startGame}：那会先铺一层加载背景（本来就没有在启动），且经典界面的
     * {@link YGOMobileActivity} 未声明 singleTop，CLEAR_TOP 会把它摧毁重建丢掉当前对局，
     * 因此本方法只服务于新 UI 的 {@link YGOProActivity}。
     */
    public static void bringDuelToFront(Context context) {
        if (context == null) {
            return;
        }
        try {
            context.startActivity(new Intent(context, YGOProActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (Exception e) {
            Log.w(TAG, "bringDuelToFront failed", e);
        }
    }

    /* 维护activity的用于展示的相关信息 */
    private static final HashMap<Activity, ActivityShowInfo> Infos = new HashMap<>();
    /** 最近一次被 {@link #showLoadingBg} 改了方向请求的宿主首页（弱引用，不阻止回收）：
     *  决斗界面退出时经 {@link #restoreHostOrientation()} 把方向还回竖屏 */
    private static WeakReference<Activity> sHostActivity = new WeakReference<>(null);

    private static class ActivityShowInfo {
        //根布局
        View mRoot;
        ViewTargetPlus mViewTarget;
        //是否显示了标题栏
        boolean hasSupperbar;
        //是否显示了标题栏
        boolean hasBar;
        View mContentView;
        //activity背景
        Drawable rootOld;
        boolean isFirst = true;
        //屏幕方向
//        screenOrientations属性共有7中可选值(常量定义在 android.content.pm.ActivityInfo类中)：
//1.landscape：横屏(风景照)，显示时宽度大于高度；
//2.portrait：竖屏(肖像照)， 显示时高度大于宽度；
//3.user：用户当前的首选方向；
//4.behind：继承Activity堆栈中当前Activity下面的那个Activity的方向；
//5.sensor：由物理感应器决定显示方向，它取决于用户如何持有设备，当设备被旋转时方向会随之变化——在横屏与竖屏之间；
//6.nosensor：忽略物理感应器——即显示方向与物理感应器无关，不管用户如何旋转设备显示方向都不会随着改变("unspecified"设置除外)；
//7.unspecified：未指定，此为默认值，由Android系统自己选择适当的方向，选择策略视具体设备的配置情况而定，因此不同的设备会有不同的方向选择；
        int oldRequestedOrientation;
        boolean isRunning = false;
    }

    public static boolean isGameRunning(Context context) {
        return ComponentUtils.isProcessRunning(context, context.getPackageName() + ":game")
                && ComponentUtils.isActivityRunning(context, new ComponentName(context, YGOMobileActivity.class));
    }
}
