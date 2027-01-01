package cn.garymb.ygomobile.ui.home;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;

import androidx.annotation.Nullable;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.LifecycleOwner;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.DuelPresence;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.plus.DialogPlus;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.YGOUtil;

/**
 * 应用内更新的界面：发现新版本时的对话框（首页、设置页与通知共用），以及授权"安装未知应用"的说明。
 * 状态都在 {@link AppSelfUpdate}，这里只按它显示。
 *
 * <p>应用内更新没打开时是原来的"官网下载"加一个"应用内更新"（{@link #showOptIn}，点了先授权、打开开关）；
 * 打开后是下面这些：
 * <ul>
 *     <li>"应用内更新"启动 {@link AppSelfUpdateService} 下载，对话框里是有刻度的进度条；可以点"后台下载"
 *     或关掉对话框，进度在通知栏继续；</li>
 *     <li>用手机流量时先问用户（显示还要下多少），确认后才下；</li>
 *     <li>下完只显示"安装 / 稍后"，用户点"安装"才调起系统安装，从不自动弹出；</li>
 *     <li>"官网下载"仍是原来的跳转浏览器，应用内更新出任何问题都可以改走这条路。</li>
 * </ul>
 */
public final class AppSelfUpdateDialog implements AppSelfUpdate.Listener {
    private static final String TAG = AppSelfUpdate.TAG;
    /** 进度条刻度：千分之一（通知栏的进度条同一刻度） */
    static final int PROGRESS_MAX = 1000;
    /** 权限被拒后引导玩家从系统选择器重选 .ymp 的请求码（避开 REQUEST_SETTINGS_CODE 与 WebActivity.FILE_CHOOSER_REQUEST） */
    private static final int REQUEST_PICK_IMPORT_YMP = 0x59F1;

    private final Context context;
    private final DialogPlus dialog;
    private final TextView message;
    private final ProgressBar progress;
    private final AppSelfUpdate.Offer offer;

    private AppSelfUpdateDialog(Context context, AppSelfUpdate.Offer offer) {
        this.context = context;
        this.offer = offer;
        this.dialog = new DialogPlus(context);
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_self_update, null);
        message = content.findViewById(R.id.self_update_message);
        progress = content.findViewById(R.id.self_update_progress);
        progress.setMax(PROGRESS_MAX);
        dialog.setContentView(content);
        //页面被系统重建（如切换深色模式）或关掉时，对话框跟着关掉并断开，不留着已销毁的页面
        Lifecycle lifecycle = context instanceof LifecycleOwner ? ((LifecycleOwner) context).getLifecycle() : null;
        LifecycleEventObserver ownerGone = (source, event) -> {
            if (event == Lifecycle.Event.ON_DESTROY) {
                AppSelfUpdate.clearUi(this);
                if (dialog.isShowing()) {
                    dialog.dismiss();
                }
            }
        };
        if (lifecycle != null) {
            lifecycle.addObserver(ownerGone);
        }
        //关掉对话框只是不看进度，下载照常继续（通知栏有进度）
        dialog.setOnDismissListener(d -> {
            AppSelfUpdate.clearUi(this);
            if (lifecycle != null) {
                lifecycle.removeObserver(ownerGone);
            }
        });
    }

    // ---------------------------------------------------------------- 入口

    /**
     * 检查更新发现了新版本（首页与设置页共用）：记下这个版本，缓存里只留它的安装包；应用内更新开着就显示
     * 本对话框，没开（或"安装未知应用"授权已被用户在系统里收回）就显示"应用内更新 / 官网下载"，
     * 点"应用内更新"时再去授权。
     *
     * @param version {@code ver_code.json} 的 versionname
     * @param link    安装包地址（{@code download_link} 第一个）
     * @param sha256  {@code ver_code.json} 的 sha256，没有时传空
     * @param incremental {@code ver_code.json} 的增量信息，没有时传 null
     */
    public static void offer(Context context, String version, String link, @Nullable String sha256,
                             @Nullable AppSelfUpdate.Incremental incremental) {
        AppSelfUpdate.Offer o = new AppSelfUpdate.Offer(version, link, sha256, incremental);
        AppSelfUpdate.setOffer(o);
        AppSelfUpdate.pruneCache(context, version);
        if (AppsSettings.get().isSelfUpdate() && AppSelfUpdate.canInstall(context)) {
            show(context, o);
        } else {
            showOptIn(context, o);
        }
    }

    /** 显示更新对话框；已经开着一个就用那个。返回开着的那个 */
    private static AppSelfUpdateDialog show(Context context, AppSelfUpdate.Offer o) {
        AppSelfUpdate.Listener open = AppSelfUpdate.ui();
        if (open instanceof AppSelfUpdateDialog) {
            return (AppSelfUpdateDialog) open;
        }
        AppSelfUpdateDialog d = new AppSelfUpdateDialog(context, o);
        AppSelfUpdate.setUi(d);
        if (AppSelfUpdate.isRunning()) {
            d.showRunning();
        } else {
            d.showChoice(context.getString(R.string.Found_Update), R.string.self_update_now, () -> d.startUpdate(false));
        }
        d.dialog.show();
        return d;
    }

    /**
     * 首页回到前台时调用：处理去授权回来的情况（授权了就打开开关；从更新对话框来的再开始下载，没授权就提示一句）；
     * 从"安装"按钮去补"安装未知应用"授权的，授权已给就立即接着安装；
     * 有待弹的提示就弹一次（对局中不弹）。设置页的开关在其后的 onResume 里按偏好同步。
     */
    public static void onHomeResumed(Context home) {
        if (AppSelfUpdate.isPendingInstall()) {
            // 点了"安装"时发现系统里没有"安装未知应用"授权：去了系统设置，现在回来了
            String version = AppSelfUpdate.pendingInstallVersion();
            AppSelfUpdate.clearPendingInstall();
            if (!AppSelfUpdate.canInstall(home)) {
                YGOUtil.show(R.string.self_update_permission_denied);
            } else if (version != null) {
                // 授权已给：立刻把已校验的安装包交给系统（系统会紧接着弹安装确认）
                LogUtil.i(TAG, "安装未知应用已授权，继续安装 " + version);
                AppSelfUpdate.install(home, version);
            }
            return;
        }
        if (AppSelfUpdate.isPendingOptIn()) {
            AppSelfUpdate.Offer optIn = AppSelfUpdate.pendingOptIn();
            AppSelfUpdate.clearPendingOptIn();
            if (!AppSelfUpdate.canInstall(home)) {
                YGOUtil.show(R.string.self_update_permission_denied);
            } else if (optIn != null) {
                enableAndStart(home, optIn);
            } else {
                //从设置页的开关去授权的，或去授权期间进程被系统结束过（版本信息已丢）：只打开开关，
                //有新版本时启动的检查更新会显示更新对话框
                LogUtil.i(TAG, "授权已给，打开应用内更新");
                AppsSettings.get().setSelfUpdate(true);
                AppSelfUpdateService.ensureChannel(home);
            }
            return;
        }
        showPendingPrompt(home);
    }

    /**
     * 点了更新通知打开首页：这次运行里发现过新版本就显示对话框——正在下载就显示进度，没在下载就走一遍
     * （包已下完时不连服务器，只本机校验），完成后显示"安装 / 稍后"。应用被杀过（没有记录）就什么都不做，
     * 启动时的检查更新会再提示。
     */
    public static void showFromNotification(Context context) {
        AppSelfUpdate.Offer o = AppSelfUpdate.offer();
        if (o == null || !AppsSettings.get().isSelfUpdate()) {
            //开关已关：旧通知点了不再开始下载
            return;
        }
        AppSelfUpdate.setPendingPrompt(AppSelfUpdate.PROMPT_NONE);
        boolean running = AppSelfUpdate.isRunning();
        AppSelfUpdateDialog d = show(context, o);
        if (!running) {
            d.startUpdate(false);
        }
    }

    /**
     * 对局页面关了（{@link AppSelfUpdate#init}）：首页在前台就补弹待弹的提示。对局页面关掉时系统先恢复首页、
     * 后销毁对局页面，首页恢复那一刻还算对局中，{@link #onHomeResumed} 那时没弹
     */
    static void onDuelEnded() {
        Context home = AppSelfUpdate.resumedHome();
        if (home != null) {
            showPendingPrompt(home);
        }
    }

    /** 服务停下来要用户处理、而通知显示不了时调用：首页正在前台就马上弹，否则等回到首页 */
    static void markPrompt(int prompt) {
        AppSelfUpdate.setPendingPrompt(prompt);
        Context home = AppSelfUpdate.resumedHome();
        if (home != null) {
            showPendingPrompt(home);
        }
    }

    private static void showPendingPrompt(Context context) {
        int prompt = AppSelfUpdate.pendingPrompt();
        AppSelfUpdate.Offer o = AppSelfUpdate.offer();
        if (prompt == AppSelfUpdate.PROMPT_NONE || o == null || AppSelfUpdate.hasUi() || AppSelfUpdate.isRunning()
                || !AppsSettings.get().isSelfUpdate()) {
            return;
        }
        if (DuelPresence.isInDuel()) {
            //经典界面的对局在另一个任务里，用户可能从最近任务切回了首页：对局没关就不弹，留到回到首页时
            return;
        }
        AppSelfUpdate.setPendingPrompt(AppSelfUpdate.PROMPT_NONE);
        AppSelfUpdateDialog d = show(context, o);
        if (prompt == AppSelfUpdate.PROMPT_READY) {
            d.onReady();
        } else {
            //再走一遍：已下的部分接着用，检查到流量就问用户
            d.startUpdate(false);
        }
    }

    // ---------------------------------------------------------------- 导入 .ymp

    /**
     * 从外部打开 .ymp（QQ/微信/文件管理器）：复制并用本机安装包合成，成功后问用户是否安装。
     * 校验全部在 {@link AppSelfUpdate#importPatch} 里做（旧包哈希、新包哈希、包名、版本、签名）。
     */
    public static void importPatch(Activity activity, Uri uri) {
        importPatch(activity, uri, null);
    }

    /**
     * 同上，用于应用内网页刚下载完的 .ymp：{@code downloadedFile} 是落地的临时包，由
     * {@link AppSelfUpdate} 在流程结束时删掉（用户自己的文件不要传）。
     */
    public static void importPatch(Activity activity, Uri uri, @Nullable File downloadedFile) {
        if (AppSelfUpdate.isRunning() || AppSelfUpdate.isImporting()) {
            //下载任务或另一个导入正占着缓存目录：不弹进度框（真正的抢占在 AppSelfUpdate 里，这里挡不住的竞态走 onBusy）
            LogUtil.i(TAG, "已有更新任务在跑，暂不导入升级包");
            YGOUtil.show(R.string.patch_import_busy);
            return;
        }
        DialogPlus progress = new DialogPlus(activity);
        progress.setMessage(R.string.patch_importing);
        progress.hideButton(true);
        progress.setCancelable(false);
        progress.show();
        AppSelfUpdate.importPatch(activity, uri, downloadedFile, new AppSelfUpdate.ImportListener() {
            @Override
            public void onBusy() {
                //下载任务或另一个导入正占着缓存目录：不合成，说一声（临时包已由 AppSelfUpdate 删掉）
                dismissImportProgress(progress, activity);
                YGOUtil.show(R.string.patch_import_busy);
            }

            @Override
            public void onMerging() {
                progress.setMessage(R.string.patch_importing);
            }

            @Override
            public void onVerifying() {
                progress.setMessage(R.string.self_update_verifying);
            }

            @Override
            public void onReady(String version) {
                if (!dismissImportProgress(progress, activity)) {
                    return;
                }
                showImportReady(activity, version);
            }

            @Override
            public void onNoSpace() {
                if (!dismissImportProgress(progress, activity)) {
                    return;
                }
                showImportFailed(activity, activity.getString(R.string.patch_import_no_space));
            }

            @Override
            public void onFailed(String reason) {
                if (!dismissImportProgress(progress, activity)) {
                    return;
                }
                showImportFailed(activity, activity.getString(R.string.patch_import_failed, reason));
            }

            @Override
            public void onPermissionDenied() {
                if (!dismissImportProgress(progress, activity)) {
                    return;
                }
                showImportPermissionDenied(activity);
            }
        });
    }

    /** 页面还在就关掉进度框并返回 true；已经 finishing/销毁了返回 false（调用方不再弹后续对话框） */
    private static boolean dismissImportProgress(DialogPlus progress, Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }
        progress.dismiss();
        return true;
    }

    private static void showImportReady(Activity activity, String version) {
        DialogPlus dialog = new DialogPlus(activity);
        dialog.setMessage(R.string.patch_import_ready);
        dialog.setLeftButtonText(R.string.self_update_install);
        dialog.setLeftButtonListener((dlg, i) -> {
            dlg.dismiss();
            if (AppSelfUpdate.canInstall(activity)) {
                AppSelfUpdate.install(activity, version);
                return;
            }
            //去系统设置授权；回来由 onHomeResumed 用 pendingInstall 接着安装
            AppSelfUpdate.setPendingInstall(version);
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())));
            } catch (Exception e) {
                AppSelfUpdate.clearPendingInstall();
                LogUtil.e(TAG, "打不开安装未知应用设置", e);
                YGOUtil.show(R.string.self_update_permission_denied);
            }
        });
        dialog.setRightButtonText(R.string.self_update_later);
        dialog.setRightButtonListener((dlg, i) -> dlg.dismiss());
        dialog.show();
    }

    private static void showImportFailed(Activity activity, CharSequence message) {
        DialogPlus dialog = new DialogPlus(activity);
        dialog.setMessage(message);
        dialog.setLeftButtonText(R.string.OK);
        dialog.setLeftButtonListener((dlg, i) -> dlg.dismiss());
        dialog.show();
    }

    /** 外部应用发来的 content:// 没带临时读权限时：给一句人话说明并一键拉起系统文件选择器重选 */
    private static void showImportPermissionDenied(Activity activity) {
        DialogPlus dialog = new DialogPlus(activity);
        dialog.setTitle(R.string.tip);
        dialog.setMessage(R.string.patch_import_no_permission);
        dialog.setLeftButtonText(R.string.patch_import_reselect);
        dialog.setLeftButtonListener((dlg, i) -> {
            dlg.dismiss();
            openPatchFilePicker(activity);
        });
        dialog.setRightButtonText(R.string.Cancel);
        dialog.setRightButtonListener((dlg, i) -> dlg.dismiss());
        dialog.show();
    }

    private static void openPatchFilePicker(Activity activity) {
        try {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivityForResult(pick, REQUEST_PICK_IMPORT_YMP);
        } catch (ActivityNotFoundException e) {
            try {
                Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                fallback.addCategory(Intent.CATEGORY_OPENABLE);
                fallback.setType("*/*");
                activity.startActivityForResult(fallback, REQUEST_PICK_IMPORT_YMP);
            } catch (ActivityNotFoundException e2) {
                showImportFailed(activity, activity.getString(R.string.patch_import_no_permission));
            }
        }
    }

    /** 由承载页面的 onActivityResult 转发；处理返回 true 表示请求码属于重选 .ymp */
    public static boolean handlePickResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_PICK_IMPORT_YMP) {
            return false;
        }
        if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            Uri picked = data.getData();
            if ((data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                try {
                    activity.getContentResolver().takePersistableUriPermission(picked, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception e) {
                    LogUtil.w(TAG, "未能持久化文件读取授权，直接使用本次临时授权：" + e.getMessage());
                }
            }
            importPatch(activity, picked);
        }
        return true;
    }

    // ---------------------------------------------------------------- 开关与授权

    /**
     * 应用内更新没打开时发现新版本：与打开后同一个对话框样子，左边"应用内更新"，右边原来的"官网下载"
     * （跳转浏览器）。用户点了"应用内更新"才去授权"安装未知应用"、打开开关并开始这次的下载。
     */
    private static void showOptIn(Context context, AppSelfUpdate.Offer o) {
        DialogPlus dialog = new DialogPlus(context);
        dialog.setMessage(R.string.Found_Update);
        dialog.setLeftButtonText(R.string.self_update_now);
        dialog.setLeftButtonListener((dlg, s) -> {
            dialog.dismiss();
            if (AppSelfUpdate.canInstall(context)) {
                enableAndStart(context, o);
            } else {
                askInstallPermission(context, o, null);
            }
        });
        dialog.setRightButtonText(R.string.download_home);
        dialog.setRightButtonListener((dlg, s) -> {
            openBrowser(context, o.link);
            dialog.dismiss();
        });
        dialog.show();
    }

    /** 打开应用内更新（同设置里的开关），并开始这次的下载 */
    private static void enableAndStart(Context context, AppSelfUpdate.Offer o) {
        AppsSettings.get().setSelfUpdate(true);
        AppSelfUpdateService.ensureChannel(context);
        LogUtil.i(TAG, "用户在更新对话框里打开了应用内更新");
        AppSelfUpdateDialog d = show(context, o);
        if (!AppSelfUpdate.isRunning()) {
            d.startUpdate(false);
        }
    }

    /**
     * 说明为什么要"安装未知应用"，用户点"去设置"才跳系统设置；回来由 {@link #onHomeResumed} 接着处理。
     * 更新对话框与设置页的开关共用。
     *
     * @param optIn      从更新对话框来的：授权后接着下载这个版本；从设置页的开关来的传 null
     * @param onDeclined 用户没去（取消、关掉对话框）或打不开系统设置时调用，可为 null
     */
    public static void askInstallPermission(Context context, @Nullable AppSelfUpdate.Offer optIn,
                                            @Nullable Runnable onDeclined) {
        Runnable declined = onDeclined == null ? () -> { } : onDeclined;
        DialogPlus dialog = new DialogPlus(context);
        dialog.setTitle(R.string.tip);
        dialog.setMessage(R.string.self_update_permission_message);
        dialog.setLeftButtonText(R.string.self_update_permission_go);
        dialog.setLeftButtonListener((dlg, s) -> {
            dialog.dismiss();
            if (!goToInstallPermission(context, optIn)) {
                declined.run();
            }
        });
        dialog.setRightButtonText(R.string.Cancel);
        dialog.setRightButtonListener((dlg, s) -> {
            dialog.dismiss();
            declined.run();
        });
        dialog.setOnCloseLinster(dlg -> {
            dlg.dismiss();
            declined.run();
        });
        dialog.setCancelable(false);
        dialog.show();
    }

    /**
     * 点了"安装"、但系统里的"安装未知应用"授权已被撤销：收回授权后系统会直接把安装会话取消，
     * 故安装前先检查，没有授权就先引导去系统设置；回来由 {@link #onHomeResumed} 接着安装。
     */
    private static void askInstallPermissionToInstall(Context context, String version) {
        DialogPlus dialog = new DialogPlus(context);
        dialog.setTitle(R.string.tip);
        dialog.setMessage(R.string.self_update_permission_message);
        dialog.setLeftButtonText(R.string.self_update_permission_go);
        dialog.setLeftButtonListener((dlg, s) -> {
            dialog.dismiss();
            if (!goToInstallPermissionForInstall(context, version)) {
                YGOUtil.show(R.string.self_update_permission_denied);
            }
        });
        dialog.setRightButtonText(R.string.Cancel);
        dialog.setRightButtonListener((dlg, s) -> dialog.dismiss());
        dialog.setOnCloseLinster(dlg -> dlg.dismiss());
        dialog.setCancelable(false);
        dialog.show();
    }

    /** 去系统设置允许"安装未知应用"（待安装版本记在状态里），回到首页时由 {@link #onHomeResumed} 接着安装 */
    private static boolean goToInstallPermissionForInstall(Context context, String version) {
        AppSelfUpdate.setPendingInstall(version);
        if (openInstallPermissionSettings(context)) {
            return true;
        }
        AppSelfUpdate.clearPendingInstall();
        return false;
    }

    /** 去系统设置允许"安装未知应用"，回到首页时由 {@link #onHomeResumed} 接着处理。返回打开了系统设置 */
    private static boolean goToInstallPermission(Context context, @Nullable AppSelfUpdate.Offer optIn) {
        AppSelfUpdate.setPendingOptIn(optIn);
        if (openInstallPermissionSettings(context)) {
            return true;
        }
        AppSelfUpdate.clearPendingOptIn();
        return false;
    }

    /**
     * 关掉开关时调用：应用收不回系统里的"安装未知应用"授权，告诉用户可以去系统设置里关，并给一个跳转按钮。
     * 授权本来就没开时不提示。
     */
    public static void showRevokeHint(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !AppSelfUpdate.canInstall(context)) {
            return;
        }
        DialogPlus dialog = new DialogPlus(context);
        dialog.setTitle(R.string.tip);
        dialog.setMessage(R.string.self_update_disabled_revoke);
        dialog.setLeftButtonText(R.string.self_update_permission_go);
        dialog.setLeftButtonListener((dlg, s) -> {
            dialog.dismiss();
            openInstallPermissionSettings(context);
        });
        dialog.setRightButtonText(R.string.Cancel);
        dialog.setRightButtonListener((dlg, s) -> dialog.dismiss());
        dialog.show();
    }

    private static boolean openInstallPermissionSettings(Context context) {
        try {
            context.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.getPackageName())));
            return true;
        } catch (Exception e) {
            LogUtil.e(TAG, "打不开安装未知应用设置", e);
            return false;
        }
    }

    private static void openBrowser(Context context, String link) {
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
        } catch (Exception e) {
            LogUtil.e(TAG, "打不开浏览器：" + link, e);
        }
    }

    // ---------------------------------------------------------------- 对话框的几种样子

    /** 两个按钮：左边 {@code leftText} 执行 {@code left}，右边"官网下载" */
    private void showChoice(CharSequence text, int leftText, Runnable left) {
        message.setText(text);
        progress.setVisibility(View.GONE);
        dialog.hideButton(false);
        dialog.setLeftButtonText(leftText);
        dialog.setLeftButtonListener((dlg, s) -> left.run());
        dialog.setRightButtonText(R.string.download_home);
        dialog.setRightButtonListener((dlg, s) -> {
            openBrowser(context, offer.link);
            dialog.dismiss();
        });
    }

    private void showRunning() {
        message.setText(R.string.self_update_checking);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        dialog.setLeftButtonText(R.string.self_update_background);
        dialog.setLeftButtonListener((dlg, s) -> {
            YGOUtil.show(R.string.self_update_background_tip);
            dialog.dismiss();
        });
        dialog.setRightButtonText(R.string.Cancel);
        //经服务取消：刚点了"应用内更新"、服务还没开始时也能取消
        dialog.setRightButtonListener((dlg, s) -> AppSelfUpdateService.cancel(context));
    }

    /** @param allowMetered 用户刚确认用流量下载（确认过的版本之后不再问，见 {@link AppSelfUpdate#start}） */
    private void startUpdate(boolean allowMetered) {
        showRunning();
        AppSelfUpdateService.start(context, offer, allowMetered);
    }

    private String size(long bytes) {
        return Formatter.formatShortFileSize(context, bytes);
    }

    @Override
    public void onProgress(long done, long total) {
        int percent = total > 0 ? (int) (done * 100 / total) : 0;
        message.setText(context.getString(R.string.self_update_downloading, percent, size(done), size(total)));
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(false);
        progress.setProgress(total > 0 ? (int) (done * PROGRESS_MAX / total) : 0);
    }

    @Override
    public void onRetry() {
        //进度条停在已下载的位置，只换文字
        message.setText(R.string.self_update_retrying);
    }

    @Override
    public void onPaused() {
        message.setText(R.string.self_update_paused_duel);
    }

    @Override
    public void onVerifying() {
        message.setText(R.string.self_update_verifying);
        progress.setIndeterminate(true);
    }

    @Override
    public void onMerging() {
        message.setText(R.string.self_update_merging);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
    }

    @Override
    public void onReady() {
        message.setText(R.string.self_update_ready);
        progress.setVisibility(View.GONE);
        dialog.setLeftButtonText(R.string.self_update_install);
        dialog.setLeftButtonListener((dlg, s) -> {
            // 系统里的"安装未知应用"可能在下载后被撤销：先补授权再安装，否则系统会直接取消会话
            if (!AppSelfUpdate.canInstall(context)) {
                dialog.dismiss();
                askInstallPermissionToInstall(context, offer.version);
                return;
            }
            AppSelfUpdate.install(context, offer.version);
            dialog.dismiss();
        });
        dialog.setRightButtonText(R.string.self_update_later);
        dialog.setRightButtonListener((dlg, s) -> dialog.dismiss());
    }

    @Override
    public void onMetered(long remainingBytes) {
        message.setText(context.getString(R.string.self_update_metered, size(remainingBytes)));
        progress.setVisibility(View.GONE);
        dialog.setLeftButtonText(R.string.self_update_metered_continue);
        dialog.setLeftButtonListener((dlg, s) -> startUpdate(true));
        dialog.setRightButtonText(R.string.Cancel);
        dialog.setRightButtonListener((dlg, s) -> dialog.dismiss());
    }

    @Override
    public void onNetworkFailure(long keptBytes) {
        showChoice(keptBytes > 0
                        ? context.getString(R.string.self_update_network_failed, size(keptBytes))
                        : context.getString(R.string.self_update_network_failed_nothing_kept),
                R.string.self_update_retry, () -> startUpdate(false));
    }

    @Override
    public void onNoSpace(long neededBytes) {
        showChoice(context.getString(R.string.self_update_no_space, size(neededBytes)),
                R.string.self_update_retry, () -> startUpdate(false));
    }

    @Override
    public void onFailed(String reason) {
        showChoice(context.getString(R.string.self_update_failed), R.string.self_update_retry, () -> startUpdate(false));
    }

    @Override
    public void onCancelled(long keptBytes) {
        if (AppsSettings.get().isSelfUpdate()) {
            //关掉开关时也会走到这里，那时缓存已删，不说"已下载的部分会保留"
            YGOUtil.show(R.string.self_update_cancelled);
        }
        dialog.dismiss();
    }
}
