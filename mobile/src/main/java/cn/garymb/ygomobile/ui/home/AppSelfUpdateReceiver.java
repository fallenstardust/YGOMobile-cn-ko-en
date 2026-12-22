package cn.garymb.ygomobile.ui.home;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.SystemClock;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.DuelPresence;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.YGOUtil;

/**
 * 接收 {@link AppSelfUpdate} 提交的安装会话的结果。
 *
 * <ul>
 *     <li>需要用户确认：首页在前台、不在对局中时打开系统给的确认界面（未允许"安装未知应用"时，系统会在这一步
 *     引导去设置）；否则不弹，放弃这次会话，改发"已下载完成，点此安装"通知；应用内更新已被关掉就只放弃；</li>
 *     <li>成功：进程随即被系统结束。本类先给自己安排一个延迟的首页 PendingIntent（{@link #scheduleRelaunch}），
 *     到点由系统代发重开首页，用户不用手动点图标。缓存的安装包由启动时的
 *     {@link AppSelfUpdate#cleanUpInstalled} 删掉；</li>
 *     <li>失败或用户取消：提示一句；安装包留在缓存里，再点"应用内更新"直接安装，也可以改用官网下载。</li>
 * </ul>
 * 装的是哪个版本由提交时放进回调的 {@link AppSelfUpdate#EXTRA_VERSION} 给出：提交后进程被结束过也知道。
 */
public class AppSelfUpdateReceiver extends BroadcastReceiver {
    private static final String TAG = AppSelfUpdate.TAG;
    /** 安装完成后重开首页的延迟：给系统留出结束旧进程、安装收尾的时间，又不让用户对黑屏等太久 */
    private static final long RELAUNCH_DELAY_MS = 2000L;
    /** 本应用自己放弃的安装会话：系统随后报"已中止"，那不是用户取消，不提示 */
    private static int abandonedSession = -1;

    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION: {
                // 不带 Class 参数的 getParcelableExtra 在 Android 13 上已进废弃/移除时间表：33+ 走带类型的重载
                Intent confirm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                        : intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm == null) {
                    LogUtil.e(TAG, "安装需要确认，但系统没给确认界面");
                    YGOUtil.show(R.string.self_update_install_failed);
                    return;
                }
                if (!AppsSettings.get().isSelfUpdate()) {
                    //点了"安装"之后、系统回话之前关掉了应用内更新（安装包已删）：放弃这次会话，不弹、不通知
                    LogUtil.i(TAG, "应用内更新已关闭，放弃这次安装");
                    abandon(context, intent);
                    return;
                }
                if (DuelPresence.isInDuel() || !AppSelfUpdate.isHomeInFront()) {
                    //点了"安装"之后、交给系统的这几秒里进了对局或离开了应用（或进程被结束过）：不在对局上面弹，
                    //后台也弹不出来。放弃这次会话，重发"已下载完成，点此安装"，用户回到首页再装
                    LogUtil.i(TAG, "不在首页（或在对局中），不弹系统安装确认，改为通知");
                    abandon(context, intent);
                    String version = intent.getStringExtra(AppSelfUpdate.EXTRA_VERSION);
                    if (version != null) {
                        AppSelfUpdateService.notifyReadyAgain(context, version);
                    }
                    return;
                }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                    LogUtil.i(TAG, "已打开系统安装确认界面");
                } catch (Exception e) {
                    LogUtil.e(TAG, "打不开系统安装确认界面", e);
                    YGOUtil.show(R.string.self_update_install_failed);
                }
                break;
            }
            case PackageInstaller.STATUS_SUCCESS:
                LogUtil.i(TAG, "安装成功，稍后自动重开首页");
                scheduleRelaunch(context);
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) == abandonedSession) {
                    //是上面自己放弃的会话（已改发通知或开关已关），不是用户取消
                    LogUtil.i(TAG, "放弃的安装会话已结束：" + message);
                    break;
                }
                LogUtil.i(TAG, "用户取消了安装：" + message);
                YGOUtil.show(R.string.self_update_install_cancelled);
                break;
            default:
                LogUtil.e(TAG, "安装失败，状态 " + status + "：" + message);
                YGOUtil.show(R.string.self_update_install_failed);
                break;
        }
    }

    /** 放弃这次安装会话，记下会话号：随后系统报的"已中止"不当作用户取消 */
    private static void abandon(Context context, Intent intent) {
        try {
            int session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
            if (session >= 0) {
                abandonedSession = session;
                context.getPackageManager().getPackageInstaller().abandonSession(session);
            }
        } catch (Exception e) {
            LogUtil.w(TAG, "放弃安装会话失败：" + e);
        }
    }

    /**
     * 安排自动重开首页。安装收尾会结束本进程，主线程 postDelayed 与内存里的定时器都活不过那一下，
     * 所以交给 {@link AlarmManager}：闹钟归应用 UID，进程没了照旧会响。
     *
     * <p>用 Activity 型 PendingIntent 而不是"收到广播再 startActivity"：这个 PendingIntent 是在本应用
     * 处于前台时（用户刚点了"安装"）创建的，由系统代发，不受后台启动 Activity 的限制，也不用先拉一个
     * 后台进程起来。首页 {@code MainActivity} 是 singleTop，系统已自行重启过应用时这一条只会把现有
     * 首页带到前台，不会多开一份。{@code setAndAllowWhileIdle} 不要求精确闹钟权限，待机下也不会被无限往后拖。
     */
    private static void scheduleRelaunch(Context context) {
        try {
            AlarmManager alarm = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarm == null) {
                return;
            }
            //与更新通知的点击同一个入口（不走 Logo 启动页），但不带"显示更新对话框"的标记
            Intent open = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pending = PendingIntent.getActivity(context, 0, open,
                    PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_UPDATE_CURRENT | immutable());
            alarm.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + RELAUNCH_DELAY_MS, pending);
            LogUtil.i(TAG, "已安排 " + RELAUNCH_DELAY_MS + "ms 后重开首页");
        } catch (Exception e) {
            //重开安排失败不影响更新本身：新版已装好，用户自己打开就行
            LogUtil.e(TAG, "安排自动重开首页失败", e);
        }
    }

    private static int immutable() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0;
    }
}
