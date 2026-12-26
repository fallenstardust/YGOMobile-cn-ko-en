package cn.garymb.ygomobile;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.BundleCompat;
import androidx.core.content.ContextCompat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import cn.garymb.ygomobile.utils.LogUtil;

/**
 * 对局页面开没开（新 UI 的 {@link YGOProActivity}，或经典界面的 {@link YGOMobileActivity}）：从页面创建到关闭都算，
 * 锁屏、按 Home、来电、切到别的应用时也算；BoX 的换副卡、局间等待都在对局页面里，整场都算。
 *
 * <p>新 UI 的对局页面在主进程，直接数；经典界面的对局页面在 {@code :game} 进程（清单里它声明了 android:process，
 * 这个进程里只有它），由那个进程开/关时广播过来（{@link #reportFromGameProcess}）。它退出时
 * {@link YGOMobileActivity#onGameExit} 直接结束进程、来不及报"关闭"，所以用报"打开"时带来的 Binder 监听进程结束；
 * 再兜底用 {@link YGOStarter#isGameRunning} 核对（{@link #check}）。
 *
 * <p>只在主进程里有结果，读写都在主线程。
 */
public final class DuelPresence {
    private static final String TAG = "DuelPresence";
    private static final String EXTRA_IN_DUEL = "in_duel";
    private static final String EXTRA_GAME_TOKEN = "game_token";
    /** {@code :game} 进程里的 Binder：主进程用它得知这个进程结束 */
    private static final IBinder GAME_TOKEN = new Binder();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 对局开了或关了，在主线程调用 */
    public interface Listener {
        void onDuelChanged(boolean inDuel);
    }

    /** 主进程里开着的对局页面数（新 UI 的 {@link YGOProActivity}，已创建未销毁） */
    private static int localDuels;
    /** {@code :game} 进程报告的经典界面对局页面开着 */
    private static volatile boolean gameDuel;
    /** 最近一次报"打开"的 {@code :game} 进程的 Binder */
    private static IBinder gameToken;
    private static Application mainApp;
    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private DuelPresence() {
    }

    /** 对局页面开着 */
    public static boolean isInDuel() {
        return localDuels > 0 || gameDuel;
    }

    public static void addListener(Listener listener) {
        listeners.add(listener);
    }

    private static boolean isDuel(Activity activity) {
        return activity instanceof YGOMobileActivity || activity instanceof YGOProActivity;
    }

    /** 对局页面计数（创建到销毁之间）；因配置变化（旋转、深色模式等）重建时不算关了又开 */
    private abstract static class DuelCallbacks implements Application.ActivityLifecycleCallbacks {
        private int open;
        private int recreating;

        abstract void onDuel(boolean inDuel);

        @Override
        public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) {
            if (!isDuel(activity)) {
                return;
            }
            if (recreating > 0) {
                recreating--;
            } else if (++open == 1) {
                onDuel(true);
            }
        }

        @Override
        public void onActivityDestroyed(@NonNull Activity activity) {
            if (!isDuel(activity)) {
                return;
            }
            if (activity.isChangingConfigurations()) {
                recreating++;
            } else if (open > 0 && --open == 0) {
                onDuel(false);
            }
        }

        @Override public void onActivityStarted(@NonNull Activity activity) { }
        @Override public void onActivityResumed(@NonNull Activity activity) { }
        @Override public void onActivityPaused(@NonNull Activity activity) { }
        @Override public void onActivityStopped(@NonNull Activity activity) { }
        @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) { }
    }

    /** 主进程启动时调用：开始汇总本进程与 {@code :game} 进程的对局页面 */
    public static void watch(Application app) {
        mainApp = app;
        //主进程在对局中被系统结束过、刚重启：经典界面对局页面还在就是对局还开着
        //（没有它报"打开"时带来的 Binder，结束时靠 check 核对）
        gameDuel = YGOStarter.isGameRunning(app);
        if (gameDuel) {
            LogUtil.i(TAG, "启动时经典界面对局页面还在，按对局中处理");
        }
        app.registerActivityLifecycleCallbacks(new DuelCallbacks() {
            @Override
            void onDuel(boolean inDuel) {
                boolean before = isInDuel();
                localDuels = inDuel ? 1 : 0;
                changed(before);
            }
        });
        ContextCompat.registerReceiver(app, new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                boolean before = isInDuel();
                gameDuel = intent.getBooleanExtra(EXTRA_IN_DUEL, false);
                LogUtil.i(TAG, "经典界面对局页面" + (gameDuel ? "打开" : "关闭"));
                if (gameDuel) {
                    watchGameProcess(intent);
                }
                changed(before);
            }
        }, new IntentFilter(Constants.ACTION_GAME_DUEL), ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private static void watchGameProcess(Intent intent) {
        Bundle extras = intent.getExtras();
        IBinder token = extras == null ? null : BundleCompat.getBinder(extras, EXTRA_GAME_TOKEN);
        if (token == null) {
            return;
        }
        gameToken = token;
        try {
            token.linkToDeath(() -> MAIN.post(() -> {
                //只认当前这一局的进程：上一个 :game 进程的结束通知晚到时，不能清掉新一局
                if (gameDuel && gameToken == token) {
                    LogUtil.i(TAG, "经典界面对局进程已结束");
                    boolean before = isInDuel();
                    gameDuel = false;
                    changed(before);
                }
            }), 0);
        } catch (RemoteException e) {
            //报"打开"之后进程已经没了
            LogUtil.i(TAG, "经典界面对局进程已结束（收到时就已不在）");
            gameDuel = false;
        }
    }

    /** {@code :game} 进程启动时调用：经典界面对局页面开/关时广播给主进程 */
    public static void reportFromGameProcess(Application app) {
        app.registerActivityLifecycleCallbacks(new DuelCallbacks() {
            @Override
            void onDuel(boolean inDuel) {
                Bundle extras = new Bundle();
                extras.putBoolean(EXTRA_IN_DUEL, inDuel);
                BundleCompat.putBinder(extras, EXTRA_GAME_TOKEN, GAME_TOKEN);
                app.sendBroadcast(new Intent(Constants.ACTION_GAME_DUEL).setPackage(app.getPackageName()).putExtras(extras));
            }
        });
    }

    /**
     * 兜底：万一没收到进程结束的通知，会一直当成对局中。核对经典界面对局页面是否还在，不在就清掉。
     * 主线程调用（回到首页时、应用内更新的下载暂停期间定时）。
     */
    public static void check() {
        Application app = mainApp;
        if (!gameDuel || app == null || YGOStarter.isGameRunning(app)) {
            return;
        }
        LogUtil.w(TAG, "没有收到经典界面对局结束，但对局页面已不在，按对局已结束处理");
        boolean before = isInDuel();
        gameDuel = false;
        changed(before);
    }

    private static void changed(boolean before) {
        boolean now = isInDuel();
        if (now != before) {
            for (Listener l : listeners) {
                l.onDuelChanged(now);
            }
        }
    }
}
