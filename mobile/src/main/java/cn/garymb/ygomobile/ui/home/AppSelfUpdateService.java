package cn.garymb.ygomobile.ui.home;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.text.format.Formatter;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.DuelPresence;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.activities.BaseActivity;
import cn.garymb.ygomobile.utils.LogUtil;

/**
 * 应用内更新的下载服务：用户在更新对话框里点"应用内更新"才启动，下完、失败或取消就停。
 *
 * <ul>
 *     <li>前台服务，通知栏显示有刻度的进度和"取消"按钮；通知低打扰（不响铃、不振动、不弹横幅、
 *     只提醒一次），下载结束后变成可划掉的结果通知（内容记在 {@link AppSelfUpdate#notice}）；</li>
 *     <li>对局页面开着时（{@link DuelPresence#isInDuel}）下载暂停，不和对局抢带宽；</li>
 *     <li>对局页面开着时通知没有点击动作，点了也不会切出对局；"已下载完成"显示为"结束对局后可安装"。
 *     对局页面关了，通知恢复成"点此安装"，点了打开首页显示"安装 / 稍后"；</li>
 *     <li>下完从不自动调起安装；通知显示不了时，回到首页弹一次"安装 / 稍后"。</li>
 * </ul>
 */
public class AppSelfUpdateService extends Service implements AppSelfUpdate.Listener {
    private static final String TAG = AppSelfUpdate.TAG;
    private static final String CHANNEL = "app_self_update";
    /** 下载进度（前台服务）通知 */
    private static final int NOTIFICATION_ID = 0x5e1f;
    /**
     * 下载结束后的结果通知。与进度通知分开编号：撤掉前台通知是异步的，同一个编号会把刚发的结果通知一起撤掉
     */
    private static final int RESULT_ID = NOTIFICATION_ID + 1;
    private static final String ACTION_CANCEL = Constants.ACTION_SELF_UPDATE_CANCEL;
    private static final String EXTRA_VERSION = "version";
    private static final String EXTRA_URL = "url";
    private static final String EXTRA_SHA256 = "sha256";
    private static final String EXTRA_ALLOW_METERED = "allow_metered";
    /** 增量信息（ver_code.json 的 incremental）：走了增量就在 "开始" 指令里带上 */
    private static final String EXTRA_FROM = "from";
    private static final String EXTRA_FROM_SHA256 = "from_sha256";
    private static final String EXTRA_PATCH_URL = "patch_url";
    private static final String EXTRA_PATCH_SHA256 = "patch_sha256";
    private static final String EXTRA_PATCH_SIZE = "patch_size";
    /** 全部候选补丁列表的 JSON：本机可能同 versionName 有多个不同 sha256 的基线，下载线程逐个精确比对 */
    private static final String EXTRA_CANDIDATES_JSON = "incremental_candidates_json";
    /** 点通知打开首页时带上，首页据此显示更新对话框 */
    public static final String EXTRA_OPEN_SELF_UPDATE = "open_self_update";

    /** 正在下载的服务（有进度通知），对局开始/结束时按状态重发 */
    private static AppSelfUpdateService running;
    /** 本进程是否已经问过通知权限：长期不授权后再调 requestPermissions 不会弹框，只会白跑一趟回调 */
    private static boolean sNotificationAsked;

    private String version = "";
    private int lastPercent = -1;
    /** 最近一次 onStartCommand 的编号：停服务时只在没有更新的启动指令时才停 */
    private int lastStartId;
    /** 当前进度通知的文字与进度，对局开始/结束时按状态重发 */
    private String progressText = "";
    private int progressPermille;
    private boolean progressIndeterminate = true;

    /** 用户点"应用内更新"（或确认用手机流量继续）时调用；应用内更新已关时什么都不做 */
    public static void start(Context context, AppSelfUpdate.Offer offer, boolean allowMetered) {
        if (!AppsSettings.get().isSelfUpdate()) {
            return;
        }
        Intent intent = new Intent(context, AppSelfUpdateService.class)
                .putExtra(EXTRA_VERSION, offer.version)
                .putExtra(EXTRA_URL, offer.link)
                .putExtra(EXTRA_SHA256, offer.sha256)
                .putExtra(EXTRA_ALLOW_METERED, allowMetered);
        AppSelfUpdate.Incremental incremental = offer.incremental;
        if (incremental != null) {
            intent.putExtra(EXTRA_FROM, incremental.from)
                    .putExtra(EXTRA_FROM_SHA256, incremental.fromSha256)
                    .putExtra(EXTRA_PATCH_URL, incremental.patchUrl)
                    .putExtra(EXTRA_PATCH_SHA256, incremental.patchSha256)
                    .putExtra(EXTRA_PATCH_SIZE, incremental.patchSize)
                    .putExtra(EXTRA_CANDIDATES_JSON, incremental.candidatesJson());
        }
        ContextCompat.startForegroundService(context, intent);
    }

    /**
     * 建通知渠道，并按需申请通知权限。在用户打开"应用内更新"时调用（共三处入口：更新对话框确认、
     * 授权回来、设置页的开关），所以授权框只会在用户主动要更新的时候出现，不在启动时抢弹。
     */
    public static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = notificationManager(context);
            if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
                //渠道名用功能名"应用内更新"（设置页的开关标题是"允许应用内更新"，不合适作通知类别名）
                NotificationChannel channel = new NotificationChannel(CHANNEL,
                        context.getString(R.string.self_update_now), NotificationManager.IMPORTANCE_LOW);
                channel.setSound(null, null);
                channel.enableVibration(false);
                channel.setShowBadge(false);
                nm.createNotificationChannel(channel);
            }
        }
        askNotificationPermission(context);
    }

    /**
     * Android 13 起通知是运行时权限，且只对 targetSdk 33+ 的包要：本包 targetSdk 33，所以从这一版开始
     * 不申请就看不到下载进度与“点此安装”通知（targetSdk 32 及以下系统才按兼容行为当作已允许）。
     * 所以设备与包 targetSdk 都到 33 才问。
     *
     * <p>只在能弹框的上下文（首页 Activity）问一次，本进程的 {@link #sNotificationAsked} 保证不反复骚扰。
     * 未授权不拦下载、也不另提示：通知发不出去时 {@code notificationsVisible()} 会把进度与结果
     * 降级成首页提示（见 {@link #onReady} 与 {@code AppSelfUpdateDialog.markPrompt}）。
     */
    private static void askNotificationPermission(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        // 服务自己 onCreate 里也调 ensureChannel，那一次弹不了框：提前返回，别把"已经问过"的标记吃掉
        if (!(context instanceof Activity)) {
            return;
        }
        if (context.getApplicationInfo().targetSdkVersion < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        if (NotificationManagerCompat.from(context).areNotificationsEnabled() || sNotificationAsked) {
            return;
        }
        sNotificationAsked = true;
        BaseActivity.requestPermissionsOnly(context, new String[]{Manifest.permission.POST_NOTIFICATIONS});
        LogUtil.i(TAG, "已请求通知权限（Android 13+），未授权则降级为首页提示");
    }

    /** 对局页面开了或关了（{@link DuelPresence}，经 {@link AppSelfUpdate#init}）：按新状态重发还在通知栏里的通知 */
    static void onDuelChanged(Context context) {
        AppSelfUpdateService service = running;
        if (service != null) {
            service.notifyProgress();
        } else if (isShowing(context)) {
            if (AppSelfUpdate.notice() != null) {
                notifyResult(context);
            } else if (DuelPresence.isInDuel()) {
                //进程被结束过，内容已不知道：这条旧通知还带着点击动作，进对局时撤掉，免得点了切出对局
                LogUtil.i(TAG, "撤掉进程结束前留下的结果通知");
                notificationManager(context).cancel(RESULT_ID);
            }
        }
    }

    /**
     * 取消下载。经服务转一道：与"开始"的指令按顺序处理，刚点了"应用内更新"、服务还没开始时取消也能生效。
     */
    static void cancel(Context context) {
        AppSelfUpdate.cancelCurrentTask();
        try {
            context.startService(new Intent(context, AppSelfUpdateService.class).setAction(ACTION_CANCEL));
        } catch (Exception e) {
            //应用在后台时可能不让启动服务：此时也没有刚点了还没开始的下载
            LogUtil.w(TAG, "转给服务取消失败：" + e);
        }
    }

    /** 关掉应用内更新时撤掉所有通知 */
    static void clearNotifications(Context context) {
        NotificationManager nm = notificationManager(context);
        nm.cancel(NOTIFICATION_ID);
        nm.cancel(RESULT_ID);
    }

    /** 系统安装确认没能弹出（应用不在前台或在对局中）：重新发"已下载完成，点此安装" */
    static void notifyReadyAgain(Context context, String version) {
        AppSelfUpdate.setNotice(new AppSelfUpdate.Notice(version, context.getString(R.string.self_update_ready_notify), true));
        notifyResult(context);
    }

    private static NotificationManager notificationManager(Context context) {
        return (NotificationManager) context.getSystemService(NOTIFICATION_SERVICE);
    }

    // ---------------------------------------------------------------- 服务

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            LogUtil.i(TAG, "取消下载");
            AppSelfUpdate.cancelCurrentTask();
            if (running == null && !AppSelfUpdate.isRunning()) {
                //没有下载在跑（取消到得晚了，或只是为取消才启动）：不留一个空转的服务
                stopSelfResult(startId);
            }
            return START_NOT_STICKY;
        }
        if (intent == null) {
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if (!AppsSettings.get().isSelfUpdate()) {
            //发出"开始"之后、轮到这里之前关掉了应用内更新：不开始。前台启动的服务必须进入一次前台，进了马上退
            LogUtil.i(TAG, "应用内更新已关闭，不开始下载");
            startForeground(NOTIFICATION_ID, buildProgress());
            finish(null, false);
            return START_NOT_STICKY;
        }
        running = this;
        String v = intent.getStringExtra(EXTRA_VERSION);
        String from = intent.getStringExtra(EXTRA_FROM);
        AppSelfUpdate.Incremental incremental = AppSelfUpdate.Incremental
                .fromCandidatesJson(intent.getStringExtra(EXTRA_CANDIDATES_JSON));
        if (incremental == null && !TextUtils.isEmpty(from)) {
            incremental = new AppSelfUpdate.Incremental(from,
                    intent.getStringExtra(EXTRA_FROM_SHA256),
                    intent.getStringExtra(EXTRA_PATCH_URL),
                    intent.getStringExtra(EXTRA_PATCH_SHA256),
                    intent.getLongExtra(EXTRA_PATCH_SIZE, -1));
        }
        if (AppSelfUpdate.start(this, v, intent.getStringExtra(EXTRA_URL), intent.getStringExtra(EXTRA_SHA256),
                incremental, intent.getBooleanExtra(EXTRA_ALLOW_METERED, false), this)) {
            //新任务：从"正在连接"开始；任务已在跑时进度通知照旧
            version = v;
            lastPercent = -1;
            AppSelfUpdate.setNotice(null);
            notificationManager(this).cancel(RESULT_ID);
            setProgress(getString(R.string.self_update_checking), 0, true);
        }
        //前台启动的服务必须在几秒内进入前台，任务已在跑时也一样
        startForeground(NOTIFICATION_ID, buildProgress());
        //被系统杀掉不自己重启：已下的部分留着，用户下次点"应用内更新"接着下
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (running == this) {
            running = null;
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------------------------------------------------------- 通知

    private static int immutable() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0;
    }

    /**
     * 对局页面开着时不设点击动作（点了不会切出对局）；否则点了打开首页，首页看到标记就显示更新对话框。
     * 首页上面压着别的页面（如卡组编辑）时，那些页面会被关掉回到首页（{@code CLEAR_TOP}），不另开一个首页。
     */
    private static NotificationCompat.Builder base(Context context, String version, String text) {
        NotificationCompat.Builder b = new NotificationCompat.Builder(context, CHANNEL)
                .setContentTitle(context.getString(R.string.app_name) + " " + version)
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setSilent(true);
        if (!DuelPresence.isInDuel()) {
            Intent open = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_OPEN_SELF_UPDATE, true);
            b.setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | immutable()));
        }
        return b;
    }

    private void setProgress(String text, int permille, boolean indeterminate) {
        progressText = text;
        progressPermille = permille;
        progressIndeterminate = indeterminate;
    }

    private Notification buildProgress() {
        PendingIntent cancel = PendingIntent.getService(this, 1,
                new Intent(this, AppSelfUpdateService.class).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_UPDATE_CURRENT | immutable());
        return base(this, version, progressText)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .setProgress(AppSelfUpdateDialog.PROGRESS_MAX, progressPermille, progressIndeterminate)
                .addAction(0, getString(R.string.Cancel), cancel)
                .build();
    }

    private void notifyProgress() {
        notificationManager(this).notify(NOTIFICATION_ID, buildProgress());
    }

    private static void notifyResult(Context context) {
        AppSelfUpdate.Notice n = AppSelfUpdate.notice();
        if (n == null) {
            return;
        }
        String text = n.ready && DuelPresence.isInDuel() ? context.getString(R.string.self_update_ready_after_duel) : n.text;
        notificationManager(context).notify(RESULT_ID, base(context, n.version, text)
                .setSmallIcon(n.ready ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_notify_error)
                .setAutoCancel(true)
                .build());
    }

    /** 结果通知还在通知栏里（用户没划掉、没点过） */
    private static boolean isShowing(Context context) {
        for (StatusBarNotification n : notificationManager(context).getActiveNotifications()) {
            if (n.getId() == RESULT_ID) {
                return true;
            }
        }
        return false;
    }

    /** 下载结束：撤掉前台状态，留一条可以划掉的结果通知（{@code text} 为空则什么都不留），停服务 */
    private void finish(String text, boolean ready) {
        //先撤掉"进行中"：停服务到 onDestroy 之间若有对局开关，不能再把进度通知发回去
        if (running == this) {
            running = null;
        }
        stopForeground(true);
        if (text != null) {
            AppSelfUpdate.setNotice(new AppSelfUpdate.Notice(version, text, ready));
            notifyResult(this);
        }
        //这之后又来了启动指令（新的下载）就不停：那条指令会让服务重新进入前台
        stopSelfResult(lastStartId);
    }

    /** 用户有没有关掉本应用的通知或这个渠道 */
    private boolean notificationsVisible() {
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = notificationManager(this).getNotificationChannel(CHANNEL);
            return channel != null && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
        }
        return true;
    }

    private String size(long bytes) {
        return Formatter.formatShortFileSize(this, bytes);
    }

    // ---------------------------------------------------------------- 下载回调

    @Override
    public void onProgress(long done, long total) {
        int permille = total > 0 ? (int) (done * AppSelfUpdateDialog.PROGRESS_MAX / total) : 0;
        int percent = permille / 10;
        if (percent == lastPercent) {
            return;//每 1% 更新一次通知
        }
        lastPercent = percent;
        setProgress(getString(R.string.self_update_downloading, percent, size(done), size(total)), permille, false);
        notifyProgress();
    }

    @Override
    public void onRetry() {
        lastPercent = -1;
        setProgress(getString(R.string.self_update_retrying), progressPermille, progressIndeterminate);
        notifyProgress();
    }

    @Override
    public void onPaused() {
        lastPercent = -1;
        setProgress(getString(R.string.self_update_paused_duel), progressPermille, progressIndeterminate);
        notifyProgress();
    }

    @Override
    public void onVerifying() {
        setProgress(getString(R.string.self_update_verifying), 0, true);
        notifyProgress();
    }

    @Override
    public void onMerging() {
        setProgress(getString(R.string.self_update_merging), 0, true);
        notifyProgress();
    }

    @Override
    public void onReady() {
        if (!AppSelfUpdate.hasUi() && !notificationsVisible()) {
            //没有通知可点：回到首页时弹一次"安装 / 稍后"
            LogUtil.i(TAG, "通知显示不了，回到首页时提示安装");
            AppSelfUpdateDialog.markPrompt(AppSelfUpdate.PROMPT_READY);
        }
        finish(getString(R.string.self_update_ready_notify), true);
    }

    @Override
    public void onMetered(long remainingBytes) {
        if (AppSelfUpdate.hasUi()) {
            //对话框里问用户（回调随后送到对话框），确认后会重新启动服务
            finish(null, false);
            return;
        }
        //对话框没开（点了"后台下载"），中途切到了流量：通知一句，点了打开应用再问
        if (!notificationsVisible()) {
            AppSelfUpdateDialog.markPrompt(AppSelfUpdate.PROMPT_METERED);
        }
        finish(getString(R.string.self_update_metered_paused), false);
    }

    @Override
    public void onNetworkFailure(long keptBytes) {
        finish(keptBytes > 0 ? getString(R.string.self_update_network_failed, size(keptBytes))
                : getString(R.string.self_update_network_failed_nothing_kept), false);
    }

    @Override
    public void onNoSpace(long neededBytes) {
        finish(getString(R.string.self_update_no_space, size(neededBytes)), false);
    }

    @Override
    public void onFailed(String reason) {
        finish(getString(R.string.self_update_failed), false);
    }

    @Override
    public void onCancelled(long keptBytes) {
        finish(null, false);
    }
}
