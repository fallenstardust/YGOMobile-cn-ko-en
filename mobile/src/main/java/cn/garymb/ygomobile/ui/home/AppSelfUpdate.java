package cn.garymb.ygomobile.ui.home;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.TextUtils;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.lang.ref.WeakReference;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.DuelPresence;
import cn.garymb.ygomobile.lite.BuildConfig;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.ApkPatch;
import cn.garymb.ygomobile.utils.FileUtils;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.MD5Util;
import cn.garymb.ygomobile.utils.ResumableDownload;
import cn.garymb.ygomobile.utils.TxEndpoint;
import cn.garymb.ygomobile.utils.YGOUtil;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import static cn.garymb.ygomobile.utils.ResumableDownload.ATTEMPTS;
import static cn.garymb.ygomobile.utils.ResumableDownload.elapsed;

/**
 * 应用内更新：下载新版本安装包、本机校验，用户点"安装"后再调起系统安装；应用内更新的状态都在这里。
 *
 * <p>默认关闭：用户在设置里打开"允许应用内更新"（并允许"安装未知应用"）后才走这里，没打开时发现新版本
 * 仍是原来的跳转浏览器下载。下载跑在 {@link AppSelfUpdateService}（前台服务，通知栏显示进度）里。
 * <ul>
 *     <li>续传：安装包按版本号命名留在 {@code cache/app-update/}，断网、取消、退出后下次接着下；
 *     服务器上的文件换了（ETag 变了）就丢掉残片从头下；已经下完的直接本机校验，不再连服务器；</li>
 *     <li>手机流量：用的是按流量计费的网络时（开始时，或中途从 Wi-Fi 切过去），停下来回报
 *     {@link Listener#onMetered} 由用户确认，确认后才下；一次下载（同一个版本）只问一次；</li>
 *     <li>对局中暂停：对局页面开着时（{@link DuelPresence}）停掉当前请求、保留已下部分，关了接着下，不算失败；</li>
 *     <li>校验：包名与本应用相同、versionCode 比当前高、签名证书与当前安装的一致；
 *     {@code ver_code.json} 带 {@code sha256} 时再核对哈希，不带就跳过。任何一项不符都删掉文件；</li>
 *     <li>增量：支持 {@code ver_code.json} 的 {@code incrementals} 多基线数组（兼容旧的 {@code incremental}
 *     与 {@code ymp_link}）。先按 {@code from_sha256} 与本机已安装 base.apk 的 sha256 精确比对，再用
 *     {@code Range: bytes=0-91} 只取 92 字节补丁头预检旧包大小与 sha256，都一致才下整份补丁合成，
 *     避免下完补丁才发现合不上；没有匹配的基线直接走全量下载（不在应用内报错打断）：</li>
 *     <li>导入：外部或应用内网页下载的 {@code .ymp} 走 {@link #importPatch}，在专门的临时目录里合成
 *     （与下载任务互斥，合成完再拷进缓存目录）；</li>
 *     <li>安装：从不自动调起。校验通过只回报 {@link Listener#onReady}，用户点"安装"才调 {@link #install}；
 *     会话限定只能装本应用的包（{@code setAppPackageName}），并向系统请求免掉确认界面
 *     （{@code USER_ACTION_NOT_REQUIRED}；条件不满足时照常回 {@code STATUS_PENDING_USER_ACTION}，
 *     行为退回原来的确认安装），结果由 {@link AppSelfUpdateReceiver} 接收；装完系统随即结束本进程，
 *     接收器会自己把应用重新拉回前台，不需要用户手动重开。</li>
 * </ul>
 * 同一时间只跑一个任务。回调发给服务（更新通知）和当前开着的对话框（{@link #setUi}）。
 *
 * <p>状态：发现的新版本（{@link #offer}）、待弹的提示、"去授权中"、结果通知的内容、前台的首页、对局开没开都放在
 * 这里（主线程读写），服务、对话框、安装结果接收器只读这些、按它们显示；关掉开关时 {@link #disable} 一处全部清掉。
 * 下载任务本身（{@code current}、暂停、已确认用流量的版本）下载线程也会碰，持类锁。
 */
public final class AppSelfUpdate {

    /** 应用内更新几个类共用的日志标签 */
    static final String TAG = "AppSelfUpdate";
    private static final String DIR = "app-update";
    /** 与安装包同名加此后缀：第一行 ETag，第二行大小 */
    private static final String META_SUFFIX = ".meta";
    /** 增量补丁缓存后缀：按基线 sha/地址打标签（{@code YGOMobile_<版本>.apk.<tag>.patch}），不同基线不共用残片 */
    private static final String PATCH_SUFFIX = ".patch";
    /** 下载前只取补丁头预检的状态：明确匹配 */
    private static final int PROBE_MATCH = 1;
    /** 下载前只取补丁头预检的状态：明确不符（头哈希/大小不符、头损坏、补丁地址 4xx） */
    private static final int PROBE_MISMATCH = 0;
    /** 下载前只取补丁头预检的状态：未知（服务器不支持 Range 或网络失败） */
    private static final int PROBE_UNKNOWN = -1;
    /** 系统安装时还要把包拷一份，下载前按"剩余部分 + 整包 + 余量"检查空间 */
    private static final long SPACE_MARGIN = 50L * 1024 * 1024;
    /** 导入 .ymp 的大小上限：正常增量补丁远小于这个值，超过说明选错了文件 */
    private static final long MAX_IMPORT_SIZE = 1024L * 1024 * 1024;
    /** 导入 .ymp 的临时子目录（在 {@code app-update} 里面）：与下载任务的续传缓存分开，两边都不会删到对方 */
    private static final String IMPORT_DIR = "import-tmp";
    /** 本进程内合成成功但整包校验未通过的补丁地址：手动重试也不再下它，直接走全量 */
    private static final Set<String> BAD_PATCH_URLS = Collections.synchronizedSet(new HashSet<>());
    /** 交给系统的安装会话回调里带上版本号：进程被结束过、收到结果时也知道装的是哪个版本 */
    static final String EXTRA_VERSION = "self_update_version";

    /** 回调都在主线程 */
    public interface Listener {
        /** 已下载 {@code done} / 共 {@code total} 字节 */
        void onProgress(long done, long total);

        /** 网络失败，稍后重试 */
        void onRetry();

        /** 对局中，下载已暂停 */
        void onPaused();

        /** 下载完成，正在校验 */
        void onVerifying();

        /** 正在用本机已安装的包与补丁合成新安装包（增量更新才有） */
        void onMerging();

        /** 校验通过，可以安装（不会自动安装） */
        void onReady();

        /** 正在用按流量计费的网络，还需下载 {@code remainingBytes} 字节；什么都没下，等用户确认 */
        void onMetered(long remainingBytes);

        /** 网络失败，重试用尽；已下载的 {@code keptBytes} 字节留着，下次接着下 */
        void onNetworkFailure(long keptBytes);

        /** 空间不够：还需要 {@code neededBytes} 字节 */
        void onNoSpace(long neededBytes);

        /** 服务器、数据或校验问题，应用内更新走不通；{@code reason} 已写进日志 */
        void onFailed(String reason);

        /** 下载被取消（用户取消，或关掉了应用内更新） */
        void onCancelled(long keptBytes);
    }

    /**
     * 检查更新发现的新版本。
     *
     * <p>{@code incremental} 是 {@code ver_code.json} 的增量信息，没有时为 null：能从本机已安装的
     * {@code from} 版本直接升级时，先下补丁再合成，省流量。
     */
    static final class Offer {
        final String version;
        /** 安装包地址（{@code download_link} 第一个；已废弃的固定源站已改写为 CDN API 302 入口） */
        final String link;
        /** {@code ver_code.json} 的 sha256，没有时为空串 */
        final String sha256;
        /** 增量信息，没有时 null */
        @Nullable
        final Incremental incremental;

        Offer(String version, String link, @Nullable String sha256, @Nullable Incremental incremental) {
            this.version = version;
            //服务端下发地址可能仍是旧源站（cdntx / cdn02），统一改写到 CDN API 302 入口
            this.link = TxEndpoint.toCdnApi(link);
            this.sha256 = sha256 == null ? "" : sha256;
            this.incremental = incremental;
        }
    }

    /**
     * {@code ver_code.json} 的增量信息：从哪个版本、补丁在哪、补丁有多大。
     *
     * <p>{@code from_sha256} 是本机要匹配的旧包哈希：用户装的不是同一份发布包（换了渠道、改过包）时
     * 补丁必然对不上，客户端会直接改下完整包。
     */
    public static final class Incremental {
        final String from;
        /** 补丁升到的目标版本名；只写 from 的旧格式条目为空串，不额外卡这一项 */
        final String to;
        final String fromSha256;
        final String patchUrl;
        final String patchSha256;
        final long patchSize;
        /** 本机当前版本可尝试的候选列表（元素间共享同一份），下载线程再按 base.apk 的 sha256 精确挑选 */
        private List<Incremental> pool;

        public Incremental(String from, String fromSha256, String patchUrl, String patchSha256, long patchSize) {
            this(from, "", fromSha256, patchUrl, patchSha256, patchSize);
        }

        public Incremental(String from, String to, String fromSha256, String patchUrl, String patchSha256, long patchSize) {
            this.from = trim(from);
            this.to = trim(to);
            this.fromSha256 = trim(fromSha256).toLowerCase(Locale.ROOT);
            //补丁地址同安装包：旧源站（cdntx / cdn02）改写到 CDN API 302 入口
            this.patchUrl = TxEndpoint.toCdnApi(trim(patchUrl));
            this.patchSha256 = trim(patchSha256).toLowerCase(Locale.ROOT);
            this.patchSize = patchSize;
        }

        /** 能走增量至少要给出旧版本名与补丁地址：补丁哈希、大小可由补丁头与 HEAD 得到 */
        boolean usable() {
            return !TextUtils.isEmpty(from) && !TextUtils.isEmpty(patchUrl);
        }

        /**
         * 解析 ver_code.json 的增量信息，收集适用于本机当前版本（versionName 与目标 versionName 对得上）的
         * 全部候选并挂在返回值上：依次看 {@code incrementals} 数组（多基线，带 from_sha256）、{@code incremental}
         * 单对象、{@code ymp_link}（字符串或数组）。这里不做文件 IO（在主线程调用），本机 base.apk 的 sha256
         * 留到下载线程里逐个精确比对。一条候选都没有时返回 null（全量下载）。
         */
        @Nullable
        public static Incremental fromVerCode(@Nullable JSONObject json) {
            if (json == null) {
                return null;
            }
            String target = json.optString("versionname").trim();
            List<IncrementalMatcher.Candidate> cs = IncrementalMatcher.parse(json.toString(), BuildConfig.VERSION_NAME);
            if (cs.isEmpty()) {
                if (json.has("incrementals") || json.has("incremental") || json.has("ymp_link")) {
                    LogUtil.i(TAG, "ver_code.json 的增量条目都不适用于本机 " + BuildConfig.VERSION_NAME + " → " + target
                            + "，更新时直接下完整包");
                }
                return null;
            }
            List<Incremental> pool = new ArrayList<>();
            for (IncrementalMatcher.Candidate c : cs) {
                pool.add(fromCandidate(c));
            }
            Incremental best = pool.get(0);
            for (Incremental inc : pool) {
                if (!TextUtils.isEmpty(inc.fromSha256)) {
                    best = inc;
                    break;
                }
            }
            for (Incremental inc : pool) {
                inc.pool = pool;
            }
            return best;
        }

        /** 本机当前版本可尝试的候选列表（不含其他 versionName 的条目） */
        List<Incremental> candidates() {
            return pool != null && !pool.isEmpty() ? pool : Collections.singletonList(this);
        }

        /** 序列化候选列表给前台服务透传（进程被杀重建服务时还能恢复全部候选） */
        String candidatesJson() {
            List<IncrementalMatcher.Candidate> list = new ArrayList<>();
            for (Incremental inc : candidates()) {
                list.add(new IncrementalMatcher.Candidate(inc.from, inc.to, inc.fromSha256,
                        inc.patchUrl, inc.patchSha256, inc.patchSize));
            }
            return IncrementalMatcher.candidatesToJson(list);
        }

        /** 从 {@link #candidatesJson()} 恢复候选列表；为空或解析失败返回 null */
        @Nullable
        static Incremental fromCandidatesJson(@Nullable String jsonText) {
            List<IncrementalMatcher.Candidate> cs = IncrementalMatcher.candidatesFromJson(jsonText);
            if (cs.isEmpty()) {
                return null;
            }
            List<Incremental> pool = new ArrayList<>();
            for (IncrementalMatcher.Candidate c : cs) {
                pool.add(fromCandidate(c));
            }
            for (Incremental inc : pool) {
                inc.pool = pool;
            }
            return pool.get(0);
        }

        private static Incremental fromCandidate(IncrementalMatcher.Candidate c) {
            return new Incremental(c.from, c.to, c.fromSha256, c.patchUrl, c.patchSha256, c.patchSize);
        }

        private static String trim(String s) {
            return s == null ? "" : s.trim();
        }
    }

    /** 下载结束后留在通知栏里的结果 */
    static final class Notice {
        final String version;
        final String text;
        /** 是"已下载完成"（对局中显示为"结束对局后可安装"） */
        final boolean ready;

        Notice(String version, String text, boolean ready) {
            this.version = version;
            this.text = text;
            this.ready = ready;
        }
    }

    /** 下完了或中途切到了流量、而通知显示不了时，回到首页要弹的提示 */
    static final int PROMPT_NONE = 0, PROMPT_READY = 1, PROMPT_METERED = 2;

    private static final class FailedException extends Exception {
        FailedException(String message) {
            super(message);
        }
    }

    private static final class NoSpaceException extends Exception {
        final long needed;

        NoSpaceException(long needed) {
            super("空间不足，还需要 " + needed + " 字节");
            this.needed = needed;
        }
    }

    private static final class MeteredException extends Exception {
        final long remaining;

        MeteredException(long remaining) {
            super("正在用按流量计费的网络，还需下载 " + remaining + " 字节，等用户确认");
            this.remaining = remaining;
        }
    }

    private static final class NetworkException extends Exception {
        NetworkException(String message) {
            super(message);
        }
    }

    private static final class CancelledException extends Exception {
        CancelledException() {
            super("用户取消");
        }
    }

    /** 增量补丁本身走不通（补丁坏了、与旧包对不上、合成结果不对）：改下完整包，不重试补丁 */
    private static final class IncrementalFallbackException extends Exception {
        IncrementalFallbackException(String message) {
            super(message);
        }
    }

    /** 对局开始，主动停掉了当前请求 */
    private static final class PausedException extends IOException {
        PausedException() {
            super("对局中暂停");
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // ---------------------------------------------------------------- 状态：下载任务（持类锁）

    private static AppSelfUpdate current;
    private static volatile boolean paused;
    /** 导入 .ymp 正在合成：与下载任务、与其他导入都互斥（都要往同一个缓存目录写整包） */
    private static final AtomicBoolean importing = new AtomicBoolean();
    /** 用户已确认用流量下载的版本：一次下载只问一次，之后切网、重试、再打开都不再问 */
    private static String meteredConfirmedVersion;

    // ---------------------------------------------------------------- 状态：主线程

    /** 当前开着的对话框；页面销毁或对话框关掉时清掉 */
    private static volatile Listener ui;
    private static Offer offer;
    private static int pendingPrompt = PROMPT_NONE;
    /** 在更新对话框里点了"应用内更新"、去系统设置授权了：回来时接着开始这次的下载（进程被结束过就只剩偏好里的标记） */
    private static Offer pendingOptIn;
    /** 点了"安装"、但系统里的"安装未知应用"授权已被撤销：去系统设置补授权，回来后授权已给就立即安装这个版本 */
    private static String pendingInstall;
    private static Notice notice;
    /** 在前台的首页 */
    private static WeakReference<Activity> resumedHome;

    // ---------------------------------------------------------------- 任务

    private final Context context;
    private final String version;
    private final String url;
    private final String sha256;
    /** 当前选中的增量信息（下载线程按本机 base.apk sha256 选定后回填），没有时 null */
    @Nullable
    private Incremental incremental;
    /** 检查更新时收集到的本机适用候选补丁（按 from_sha256 再筛），空列表表示直接下完整包 */
    private final List<Incremental> incrementalCandidates;
    private final boolean allowMetered;
    private final Listener service;
    private final File dir;
    private final File apk;
    private final File metaFile;
    /** 增量补丁与它的续传记录（按选中的基线打标签命名，不同基线不共用残片）；没有增量时不使用 */
    private File patch;
    private File patchMeta;
    private final ResumableDownload.Phase phase = new ResumableDownload.Phase();
    private final OkHttpClient client = ResumableDownload.newClient(phase).build();

    private volatile boolean cancelled;
    /** 应用内更新被关掉了：任务结束时再删一次缓存目录（关掉那一刻任务可能还在建目录、写文件） */
    private volatile boolean discard;
    private volatile Call call;

    private AppSelfUpdate(Context context, String version, String url, String sha256,
                          @Nullable Incremental incremental, boolean allowMetered, Listener service) {
        this.context = context.getApplicationContext();
        this.version = version;
        //同其他下载：已废弃的固定源站（cdntx / cdn02）改写为 CDN API 302 入口，其他主机原样
        this.url = TxEndpoint.toCdnApi(url);
        this.sha256 = sha256;
        this.incremental = incremental;
        this.incrementalCandidates = incremental != null
                ? incremental.candidates() : Collections.<Incremental>emptyList();
        this.allowMetered = allowMetered;
        this.service = service;
        this.dir = cacheDir(this.context);
        this.apk = new File(dir, fileName(version));
        this.metaFile = new File(dir, apk.getName() + META_SUFFIX);
        this.patch = new File(dir, apk.getName() + PATCH_SUFFIX);
        this.patchMeta = new File(dir, patch.getName() + META_SUFFIX);
    }

    /**
     * 开始更新任务；已有任务在跑就什么都不做。由 {@link AppSelfUpdateService} 调用。
     *
     * @param version      {@code ver_code.json} 的 versionname，用作缓存文件名
     * @param url          安装包地址
     * @param sha256       {@code ver_code.json} 的 sha256，没有时传空
     * @param incremental  {@code ver_code.json} 的增量信息，没有时传 null
     * @param allowMetered 用户刚确认可以用按流量计费的网络下载
     * @return 开始了新任务
     */
    static synchronized boolean start(Context context, String version, String url, String sha256,
                                      @Nullable Incremental incremental, boolean allowMetered, Listener service) {
        if (current != null) {
            LogUtil.i(TAG, "更新任务已在进行（" + current.version + "）");
            return false;
        }
        if (allowMetered) {
            meteredConfirmedVersion = version;
        }
        String hash = sha256 == null ? "" : sha256.trim().toLowerCase(Locale.ROOT);
        current = new AppSelfUpdate(context, version, url, hash, incremental,
                allowMetered || version.equals(meteredConfirmedVersion), service);
        new Thread(current::run, TAG).start();
        return true;
    }

    public static synchronized boolean isRunning() {
        return current != null;
    }

    /** 有导入正在合成 */
    public static synchronized boolean isImporting() {
        return importing.get();
    }

    private static synchronized boolean isCurrent(AppSelfUpdate task) {
        return current == null || current == task;
    }

    /** 对话框打开时接上；下载不受影响 */
    static void setUi(Listener listener) {
        ui = listener;
    }

    /** 对话框关掉或所在页面销毁时调用 */
    static void clearUi(Listener listener) {
        if (ui == listener) {
            ui = null;
        }
    }

    /** 有更新对话框开着 */
    static boolean hasUi() {
        return ui != null;
    }

    /** 开着的更新对话框，没有时为 null */
    @Nullable
    static Listener ui() {
        return ui;
    }

    /**
     * 停掉正在跑的任务，已下载的部分留着。不管还没开始的（服务排着的"开始"指令）：要取消下载用
     * {@link AppSelfUpdateService#cancel}，它连同排着的指令一起处理。
     */
    static synchronized void cancelCurrentTask() {
        if (current != null) {
            current.cancelled = true;
            Call c = current.call;
            if (c != null) {
                c.cancel();
            }
        }
    }

    // ---------------------------------------------------------------- 主线程状态的读写

    /** 检查更新发现了新版本时记下（点通知、回到首页提示时用） */
    static void setOffer(Offer o) {
        offer = o;
    }

    /** 这次运行里最近一次发现的新版本；没有时为 null（进程被结束过） */
    @Nullable
    static Offer offer() {
        return offer;
    }

    static int pendingPrompt() {
        return pendingPrompt;
    }

    static void setPendingPrompt(int prompt) {
        pendingPrompt = prompt;
    }

    /** 去系统设置授权前调用：{@code optIn} 为从更新对话框来的那个版本，从设置页的开关来的传 null */
    static void setPendingOptIn(@Nullable Offer optIn) {
        pendingOptIn = optIn;
        AppsSettings.get().setSelfUpdatePendingOptIn(true);
    }

    /** 去授权中（进程被结束过时只剩偏好里的标记） */
    static boolean isPendingOptIn() {
        return pendingOptIn != null || AppsSettings.get().isSelfUpdatePendingOptIn();
    }

    /** 去授权前从更新对话框记下的版本；从设置页的开关来的、或进程被结束过时为 null */
    @Nullable
    static Offer pendingOptIn() {
        return pendingOptIn;
    }

    static void clearPendingOptIn() {
        pendingOptIn = null;
        AppsSettings.get().setSelfUpdatePendingOptIn(false);
    }

    /**
     * 点了"安装"但系统里没有"安装未知应用"授权：记下待安装版本并去系统设置补授权，
     * 回到首页授权已给就立即接着安装（进程被结束过也认得）。
     */
    static void setPendingInstall(String version) {
        pendingInstall = version;
        AppsSettings.get().setSelfUpdatePendingInstall(version);
    }

    /** 去系统设置补"安装未知应用"授权中（内存标记或偏好，进程被结束过只剩偏好） */
    static boolean isPendingInstall() {
        return pendingInstall != null
                || !TextUtils.isEmpty(AppsSettings.get().getSelfUpdatePendingInstall());
    }

    /** 去补授权前记下的待安装版本；没有时为 null */
    @Nullable
    static String pendingInstallVersion() {
        if (pendingInstall != null) {
            return pendingInstall;
        }
        String saved = AppsSettings.get().getSelfUpdatePendingInstall();
        return TextUtils.isEmpty(saved) ? null : saved;
    }

    static void clearPendingInstall() {
        pendingInstall = null;
        AppsSettings.get().setSelfUpdatePendingInstall("");
    }

    @Nullable
    static Notice notice() {
        return notice;
    }

    static void setNotice(@Nullable Notice n) {
        notice = n;
    }

    /** 在前台的首页，没有时为 null */
    @Nullable
    static Activity resumedHome() {
        return resumedHome == null ? null : resumedHome.get();
    }

    /** 首页在前台（这时弹系统安装确认不会打断别的事） */
    static boolean isHomeInFront() {
        return resumedHome() != null;
    }

    // ---------------------------------------------------------------- 主进程启动

    /** 下载暂停期间多久核对一次经典界面对局页面是否还在（{@link DuelPresence#check}） */
    private static final long GAME_CHECK_INTERVAL_MS = 5000;

    /**
     * 主进程启动时调用（在 {@link DuelPresence#watch} 之后）：
     * <ul>
     *     <li>对局页面开着时下载暂停，通知没有点击动作（点了不会切出对局）；关了恢复，首页在前台时补弹待弹的提示
     *     （对局页面关掉时系统先恢复首页、后销毁对局页面，首页恢复那一刻还算对局中，那时没弹）；</li>
     *     <li>记下前台的首页（{@link #isHomeInFront}）。</li>
     * </ul>
     */
    public static void init(Application app) {
        if (DuelPresence.isInDuel()) {
            setPaused(true);
        }
        DuelPresence.addListener(inDuel -> {
            setPaused(inDuel);
            AppSelfUpdateService.onDuelChanged(app);
            if (!inDuel) {
                AppSelfUpdateDialog.onDuelEnded();
            }
        });
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityResumed(@NonNull Activity activity) {
                if (activity instanceof HomeActivity) {
                    resumedHome = new WeakReference<>(activity);
                }
            }

            @Override
            public void onActivityPaused(@NonNull Activity activity) {
                if (resumedHome != null && resumedHome.get() == activity) {
                    resumedHome = null;
                }
            }

            @Override public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) { }
            @Override public void onActivityStarted(@NonNull Activity activity) { }
            @Override public void onActivityStopped(@NonNull Activity activity) { }
            @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) { }
            @Override public void onActivityDestroyed(@NonNull Activity activity) { }
        });
    }

    /** 对局开始时暂停（停掉当前请求，保留已下部分），对局结束时恢复 */
    static synchronized void setPaused(boolean pause) {
        if (paused == pause) {
            return;
        }
        paused = pause;
        if (current != null) {
            LogUtil.i(TAG, pause ? "进入对局，暂停下载" : "退出对局，继续下载");
        }
        if (pause && current != null) {
            Call c = current.call;
            if (c != null) {
                c.cancel();
            }
        }
    }

    // ---------------------------------------------------------------- 开关、缓存、安装

    /** 本应用能不能发起安装（Android 8 起要用户在系统设置里允许"安装未知应用"） */
    public static boolean canInstall(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || context.getPackageManager().canRequestPackageInstalls();
    }

    /**
     * 用户关掉应用内更新：停止进行中的下载（也包括刚点了、服务还没开始的那次），删掉缓存的安装包，
     * 撤掉通知，忘掉待弹的提示、"去授权中"与已确认用流量的版本，之后不会再冒出"下载完成"之类的东西。
     * 这之后才送到的下载结果由 {@link #post} 按取消处理，系统晚到的安装确认由 {@link AppSelfUpdateReceiver} 放弃。
     */
    public static void disable(Context context) {
        synchronized (AppSelfUpdate.class) {
            meteredConfirmedVersion = null;
            if (current != null) {
                current.discard = true;
            }
        }
        AppSelfUpdateService.cancel(context);
        pendingPrompt = PROMPT_NONE;
        clearPendingOptIn();
        clearPendingInstall();
        notice = null;
        AppSelfUpdateService.clearNotifications(context);
        FileUtils.deleteDir(cacheDir(context));
        LogUtil.i(TAG, "应用内更新已关闭，删掉缓存目录 " + cacheDir(context));
    }

    /**
     * 检查更新之后调用：缓存里只留现在提供的那个版本的安装包（续传用），别的版本的残片删掉
     * （比如用户改用浏览器装了更新的版本）；{@code offeredVersion} 为 null（已是最新）时全删。下载进行中不动。
     */
    public static void pruneCache(Context context, @Nullable String offeredVersion) {
        if (isRunning()) {
            return;
        }
        File[] files = cacheDir(context).listFiles();
        if (files == null) {
            return;
        }
        String keep = offeredVersion == null ? null : fileName(offeredVersion);
        for (File f : files) {
            String name = f.getName();
            //同版本的安装包、续传记录与增量补丁都留着：它们的文件名都以 "YGOMobile_<版本>.apk" 开头
            //导入用的临时子目录由导入流程自己管，这里不动（否则会把正在合成的文件删掉）
            boolean keepFile = name.equals(IMPORT_DIR)
                    || (keep != null && (name.equals(keep) || name.startsWith(keep + ".")));
            if (!keepFile) {
                LogUtil.i(TAG, "删掉不再需要的缓存：" + name);
                FileUtils.deleteDir(f);
            }
        }
    }

    /** 启动时调用：正在运行的就是缓存里那个版本时，说明已经装好，删掉它 */
    public static void cleanUpInstalled(Context context) {
        File dir = cacheDir(context);
        File apk = new File(dir, fileName(BuildConfig.VERSION_NAME));
        if (apk.exists()) {
            LogUtil.i(TAG, "已更新到 " + BuildConfig.VERSION_NAME + "，删掉缓存的安装包 " + apk);
            apk.delete();
            new File(dir, apk.getName() + META_SUFFIX).delete();
        }
        deletePatchCachesIn(dir, apk.getName());
    }

    /**
     * 用户点"安装"：把已校验的安装包交给系统安装。在后台线程里做，出错时提示一句。
     *
     * <p>会话请求免掉系统确认界面（{@link #commitSession}），条件不满足时系统照常弹确认；
     * 对局中不提交（免确认下装完就直接结束进程，会把对局掐了），改为重发"点此安装"通知；
     * 装成功后由 {@link AppSelfUpdateReceiver} 自动重开首页。
     */
    static void install(Context context, String version) {
        Context app = context.getApplicationContext();
        File apk = new File(cacheDir(app), fileName(version));
        if (!canInstall(app)) {
            // 系统里撤销了"安装未知应用"（或在授权页又关了）：不提交注定被系统取消的会话
            LogUtil.i(TAG, "没有安装未知应用权限，不提交安装：" + apk);
            MAIN.post(() -> YGOUtil.show(R.string.self_update_permission_denied));
            return;
        }
        if (DuelPresence.isInDuel()) {
            // 对局中不提交：免确认安装装完就把本进程结束掉，会把正在打的对局直接掐了。
            // 改成发一条“点此安装”通知，等用户关了对局再从通知装
            LogUtil.i(TAG, "对局中不提交安装，改发“点此安装”通知");
            AppSelfUpdateService.notifyReadyAgain(app, version);
            return;
        }
        new Thread(() -> {
            try {
                commitSession(app, apk, version);
            } catch (Exception e) {
                //点"安装"时对话框已经关了：直接提示，不依赖对话框
                LogUtil.e(TAG, "提交安装失败：" + apk, e);
                MAIN.post(() -> YGOUtil.show(R.string.self_update_install_failed));
            }
        }, TAG).start();
    }

    private static File cacheDir(Context context) {
        return new File(context.getCacheDir(), DIR);
    }

    private static String fileName(String version) {
        String safe;
        try {
            safe = URLEncoder.encode(version, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            safe = String.valueOf(version.hashCode());
        }
        return "YGOMobile_" + safe + ".apk";
    }

    // ---------------------------------------------------------------- 任务

    private void run() {
        long startTime = System.currentTimeMillis();
        //结果等任务结束（清掉"进行中"）之后再发：收到结果的一方看到的是"已不在运行"
        Callback result = null;
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new FailedException("建不了缓存目录 " + dir);
            }
            //只留这个版本的安装包、补丁与记录，旧版本的残片删掉（补丁名都带 apk.getName() + "." 前缀）
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    String name = f.getName();
                    //导入的临时子目录归导入流程自己清，任务开始时不动它
                    if (!name.equals(IMPORT_DIR) && !name.equals(apk.getName())
                            && !name.startsWith(apk.getName() + ".")) {
                        FileUtils.deleteDir(f);
                    }
                }
            }
            if (!TextUtils.isEmpty(sha256) && !MD5Util.isSHA256Hex(sha256)) {
                throw new FailedException("ver_code.json 里的 sha256 不是 64 位十六进制：\"" + sha256 + "\"");
            }
            boolean fromIncremental = download();
            LogUtil.i(TAG, "安装包完整：" + apk + "，" + apk.length() + " 字节" + elapsed(startTime));
            post(Listener::onVerifying);
            try {
                verify();
            } catch (CancelledException e) {
                throw e;
            } catch (Exception e) {
                if (!fromIncremental || incremental == null) {
                    throw e;
                }
                //verify() 失败时已删掉 apk 与 metaFile：改下完整包再验一次（全量再失败才向上报失败，不循环）
                LogUtil.w(TAG, "增量合成的安装包校验未通过，改下完整包：" + e.getMessage());
                BAD_PATCH_URLS.add(incremental.patchUrl);
                downloadFull();
                LogUtil.i(TAG, "回退下载的完整包完成：" + apk + "，" + apk.length() + " 字节" + elapsed(startTime));
                post(Listener::onVerifying);
                verify();
            }
            LogUtil.i(TAG, "校验通过，等用户点安装" + elapsed(startTime));
            result = Listener::onReady;
        } catch (CancelledException e) {
            result = null;//下面统一按取消处理
        } catch (MeteredException e) {
            LogUtil.i(TAG, e.getMessage());
            result = l -> l.onMetered(e.remaining);
        } catch (NetworkException e) {
            //增量时保留的是补丁，报用户肉眼可见的“已下载多少”
            long kept = Math.max(apk.length(), patch.length());
            LogUtil.e(TAG, e.getMessage() + "；已下载的 " + kept + " 字节留在 " + dir + "，下次接着下");
            result = l -> l.onNetworkFailure(kept);
        } catch (NoSpaceException e) {
            LogUtil.e(TAG, e.getMessage());
            result = l -> l.onNoSpace(e.needed);
        } catch (FailedException e) {
            LogUtil.e(TAG, "应用内更新走不通：" + e.getMessage());
            result = l -> l.onFailed(e.getMessage());
        } catch (Exception e) {
            LogUtil.e(TAG, "应用内更新意外出错", e);
            String reason = ResumableDownload.describe(e);
            result = l -> l.onFailed(reason);
        } finally {
            synchronized (AppSelfUpdate.class) {
                current = null;
            }
        }
        if (cancelled || result == null) {
            //用户取消了（包括校验中途关掉开关）：不论走到哪一步，都只报取消，不再报"下载完成"或"失败"
            long kept = apk.length();
            LogUtil.i(TAG, kept > 0 && !discard ? "用户取消下载，已下载的 " + kept + " 字节留着" : "用户取消下载");
            result = l -> l.onCancelled(kept);
        }
        if (discard) {
            //关掉开关时删过一次，任务到这里才真正停下，期间可能又建了目录、写了文件：再删一次
            FileUtils.deleteDir(dir);
            LogUtil.i(TAG, "应用内更新已关闭，任务结束后再删一次缓存目录 " + dir);
        }
        post(result, true);
    }

    // ---------------------------------------------------------------- 下载

    /** 准备完整安装包；返回 true 表示本次由增量补丁合成产出（用于合并后校验失败时回退全量） */
    private boolean download() throws Exception {
        String[] meta = readMeta(metaFile);
        long savedSize = parseSize(meta[1]);
        if (savedSize > 0 && apk.length() == savedSize) {
            //已经下完（比如点了"点此安装"、或上次点了"稍后"）：不连服务器，直接本机校验。
            //服务器上同版本的包换了时，ver_code.json 的 sha256 会对不上，校验失败删掉后再下
            LogUtil.i(TAG, "本地安装包已完整（" + savedSize + " 字节），直接校验");
            return false;
        }
        if (!incrementalCandidates.isEmpty() && tryIncremental()) {
            return true;
        }
        downloadFull();
        return false;
    }

    /** 下完整安装包：HEAD 取大小与 ETag，断点续传；下载途中服务器上的文件换了就重新取一次再下 */
    private void downloadFull() throws Exception {
        //改下完整包：之前下的补丁与续传记录不再需要
        deletePatchCaches();
        downloadTo(apk, metaFile, url, "安装包");
    }

    private void deletePatchCaches() {
        deletePatchCachesIn(dir, apk.getName());
    }

    /** 删掉本目标版本名下所有基线的补丁缓存与续传记录（不动合成/下载出的 apk 本身） */
    private static void deletePatchCachesIn(File dir, String apkName) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        String prefix = apkName + ".";
        for (File f : files) {
            if (f.getName().startsWith(prefix) && f.getName().contains(PATCH_SUFFIX)) {
                f.delete();
            }
        }
    }

    /**
     * 断点续传下载到 {@code target}（完整安装包或增量补丁）。
     *
     * <p>本地已完整（记录的大小与文件一致）时不连服务器直接返回；下载途中服务器上的文件被换了
     * （如发版时重传）就重新取一次大小与 ETag 再下，再换就不追了。
     */
    private void downloadTo(File target, File meta, String url, String what) throws Exception {
        String[] saved = readMeta(meta);
        long savedSize = parseSize(saved[1]);
        if (savedSize > 0 && target.length() == savedSize) {
            LogUtil.i(TAG, "本地" + what + "已完整（" + savedSize + " 字节），直接校验");
            return;
        }
        for (int round = 1; ; round++) {
            String[] info = retry("取" + what + "大小", target::length, () -> head(url));
            long size = Long.parseLong(info[0]);
            String etag = info[1];
            if (target.length() > 0 && (TextUtils.isEmpty(etag) || !etag.equals(saved[0]) || target.length() > size)) {
                LogUtil.i(TAG, "服务器上的" + what + "换了（ETag " + saved[0] + " → " + etag + "）或残片不可信，从头下");
                target.delete();
            }
            writeMeta(meta, etag, size);
            saved = new String[]{etag, String.valueOf(size)};
            long remaining = size - target.length();
            long need = remaining + size + SPACE_MARGIN;
            if (dir.getUsableSpace() < need) {
                throw new NoSpaceException(need - dir.getUsableSpace());
            }
            //用不用流量在 fetch 每次尝试开始时查（没有网络时交给重试）
            LogUtil.i(TAG, "下载 " + url + "：共 " + size + " 字节，从第 " + target.length() + " 字节开始");
            post(l -> l.onProgress(target.length(), size));
            try {
                retry("下载" + what, target::length, () -> {
                    fetchTo(target, url, size, etag);
                    return null;
                });
                return;
            } catch (ResumableDownload.FileChangedException e) {
                if (round >= 2) {
                    throw new FailedException("下载途中服务器上的" + what + "又换了：" + e.getMessage());
                }
                LogUtil.i(TAG, "下载途中服务器上的" + what + "换了（" + e.getMessage() + "），重新取大小");
            }
        }
    }

    // ---------------------------------------------------------------- 增量

    /**
     * 尝试增量更新：在下载整份补丁之前，先用 from_sha256 与 92 字节补丁头 Range 预检确认候选补丁的旧包
     * sha256/大小与本机已安装 base.apk 完全一致，确认后只下这一份补丁并合成完整新包。
     * 返回 true 表示已产出完整安装包；返回 false 表示没有可用基线（或补丁地址不满足续传/合成异常），改下完整包。
     *
     * <p>预检不符或 from_sha256 不匹配的候选根本不会进入 downloadTo，不会白下补丁再合成失败；
     * 真正下载过程中的网络失败仍与全量一样保留续传、按原策略处理。
     */
    private boolean tryIncremental() throws Exception {
        if (incrementalCandidates.isEmpty()) {
            return false;
        }
        File base = new File(context.getPackageCodePath());
        if (!base.isFile()) {
            LogUtil.w(TAG, "读不到本机安装包 " + base + "，不走增量");
            return false;
        }
        String baseSha;
        try {
            baseSha = MD5Util.getStreamSHA256(new FileInputStream(base));
        } catch (IOException e) {
            LogUtil.w(TAG, "读不了本机安装包 " + base + "，不走增量：" + ResumableDownload.describe(e));
            return false;
        }
        if (cancelled) {
            throw new CancelledException();
        }

        for (Incremental inc : incrementalCandidates) {
            if (cancelled) {
                throw new CancelledException();
            }
            if (inc == null || !inc.usable() || !BuildConfig.VERSION_NAME.equalsIgnoreCase(inc.from)) {
                continue;
            }
            if (!TextUtils.isEmpty(inc.to) && !inc.to.equalsIgnoreCase(version)) {
                continue;
            }
            if (BAD_PATCH_URLS.contains(inc.patchUrl)) {
                LogUtil.i(TAG, "该补丁此前合成的安装包校验未通过，跳过该候选：" + inc.patchUrl);
                continue;
            }
            //JSON 已写明旧包 sha256 且与本机不同：不用发任何网络请求就能断定合不上
            if (!TextUtils.isEmpty(inc.fromSha256) && !inc.fromSha256.equalsIgnoreCase(baseSha)) {
                LogUtil.i(TAG, "候选补丁 from_sha256 是 " + abbreviate(inc.fromSha256) + "，本机安装包是 "
                        + abbreviate(baseSha) + "，跳过该候选（不下载）");
                continue;
            }
            int probe = probePatchStatus(inc, base, baseSha);
            if (!IncrementalMatcher.allowDownloadAfterProbe(probe, baseSha, inc.fromSha256)) {
                LogUtil.i(TAG, "候选补丁未通过下载前预检（状态 " + probe + "），不下载该补丁：" + inc.patchUrl);
                continue;
            }

            this.incremental = inc;
            this.patch = new File(dir, patchFileName(inc));
            this.patchMeta = new File(dir, patch.getName() + META_SUFFIX);
            long need = incrementalSpace(base.length());
            if (dir.getUsableSpace() < need) {
                throw new NoSpaceException(need - dir.getUsableSpace());
            }
            LogUtil.i(TAG, "增量更新 " + inc.from + " → " + version + "（旧包 sha256 下载前已核对一致），补丁 " + inc.patchUrl);
            try {
                downloadTo(patch, patchMeta, inc.patchUrl, "增量补丁");
            } catch (FailedException e) {
                LogUtil.w(TAG, "增量补丁取不到（" + e.getMessage() + "），改下完整包");
                deletePatchCaches();
                return false;
            }
            try {
                verifyPatch();
                if (cancelled) {
                    throw new CancelledException();
                }
                merge(base, baseSha);
            } catch (IncrementalFallbackException e) {
                LogUtil.w(TAG, "增量更新走不通，改下完整包：" + e.getMessage());
                deletePatchCaches();
                apk.delete();
                metaFile.delete();
                return false;
            }
            return true;
        }
        LogUtil.i(TAG, "增量候选都不匹配本机安装包（base.apk sha256 " + abbreviate(baseSha)
                + "），不下载任何补丁，直接走全量");
        return false;
    }

    /** 按基线 sha/地址给补丁缓存起名：不同基线各有自己的残片，互不串包 */
    private String patchFileName(Incremental inc) {
        String tag = MD5Util.getStringSHA256((inc.fromSha256 + "|" + inc.patchUrl).trim()).substring(0, 12);
        return apk.getName() + "." + tag + PATCH_SUFFIX;
    }

    /**
     * 只取补丁前 {@link ApkPatch#HEADER_LENGTH} 字节（Range: bytes=0-91）读补丁头：
     * {@link #PROBE_MATCH} 头 oldSize/oldSha256 与本机一致；{@link #PROBE_MISMATCH} 明确不符或损坏/4xx；
     * {@link #PROBE_UNKNOWN} 服务器未回 206（收到 200 立刻关流不读正文）或网络异常。
     */
    private int probePatchStatus(Incremental inc, File base, String baseSha) throws CancelledException {
        while (true) {
            Request req = ResumableDownload.newRequest(inc.patchUrl)
                    .header("Range", "bytes=0-" + (ApkPatch.HEADER_LENGTH - 1)).build();
            try (Response response = execute(req)) {
                int code = response.code();
                if (code == 206) {
                    if (response.body() == null) {
                        return PROBE_MISMATCH;
                    }
                    InputStream in = response.body().byteStream();
                    byte[] head = new byte[ApkPatch.HEADER_LENGTH];
                    int off = 0;
                    while (off < head.length) {
                        int n = in.read(head, off, head.length - off);
                        if (n < 0) {
                            break;
                        }
                        off += n;
                    }
                    if (off < head.length) {
                        LogUtil.w(TAG, "补丁头预检：206 响应只有 " + off + " 字节，不足补丁头长度");
                        return PROBE_MISMATCH;
                    }
                    ApkPatch.Header h;
                    try {
                        h = ApkPatch.readHeader(new ByteArrayInputStream(head));
                    } catch (IOException e) {
                        LogUtil.w(TAG, "补丁头预检：补丁头无法解析（" + e.getMessage() + "）");
                        return PROBE_MISMATCH;
                    }
                    if (h.oldSize == base.length() && h.oldSha256.equalsIgnoreCase(baseSha)) {
                        return PROBE_MATCH;
                    }
                    LogUtil.i(TAG, "补丁头预检不符：补丁头旧包 " + abbreviate(h.oldSha256) + "（" + h.oldSize
                            + " 字节），本机 " + abbreviate(baseSha) + "（" + base.length() + " 字节）");
                    return PROBE_MISMATCH;
                }
                if (code >= 400 && code < 500 && code != 408 && code != 429) {
                    LogUtil.w(TAG, "补丁头预检返回 HTTP " + code + "，跳过该补丁地址");
                    return PROBE_MISMATCH;
                }
                //200（忽略 Range 直接回全文件）或 5xx：立刻关流不读正文，按未知处理
                LogUtil.i(TAG, "补丁头预检未拿到 206（HTTP " + code + "），按未知处理");
                return PROBE_UNKNOWN;
            } catch (PausedException e) {
                try {
                    waitWhilePaused();
                } catch (CancelledException ce) {
                    throw ce;
                }
            } catch (CancelledException e) {
                throw e;
            } catch (IOException e) {
                client.connectionPool().evictAll();
                LogUtil.w(TAG, "补丁头预检请求失败：" + ResumableDownload.describe(e));
                return PROBE_UNKNOWN;
            }
        }
    }

    /** 补丁下完先核对 ver_code.json 的 patch_sha256；没有给就跳过（合成后还有整包 sha256 与签名校验） */
    private void verifyPatch() throws Exception {
        if (TextUtils.isEmpty(incremental.patchSha256)) {
            return;
        }
        String got;
        try {
            got = MD5Util.getStreamSHA256(new FileInputStream(patch));
        } catch (IOException e) {
            //补丁文件读写不了（被系统清了、目录挂载问题）：不是哈希不合，但同样只能改下完整包
            throw new IncrementalFallbackException("读不了已下载的补丁：" + ResumableDownload.describe(e));
        }
        if (cancelled) {
            throw new CancelledException();
        }
        if (!incremental.patchSha256.equalsIgnoreCase(got)) {
            patch.delete();
            patchMeta.delete();
            throw new IncrementalFallbackException("补丁 sha256 是 " + abbreviate(got)
                    + "，ver_code.json 里是 " + abbreviate(incremental.patchSha256));
        }
    }

    /**
     * 用本机安装包与补丁合成完整的新安装包：先写临时文件，校验补丁头里的旧包哈希、结果 sha256
     * 与大小后再替换正式缓存。合成失败（补丁损坏、与旧包对不上、结果不对）抛
     * {@link IncrementalFallbackException}，由调用方改下完整包；空间不足、取消照常向上抛。
     */
    private void merge(File base, String baseSha) throws Exception {
        post(Listener::onMerging);
        long startTime = System.currentTimeMillis();
        File tmp = new File(dir, apk.getName() + ".tmp");
        tmp.delete();
        boolean ok = false;
        try {
            //合成的整包一份，系统安装时还要再拷一份
            long need = incrementalSpace(base.length());
            if (dir.getUsableSpace() < need) {
                throw new NoSpaceException(need - dir.getUsableSpace());
            }
            //先只读补丁头比旧包哈希：不一致就别白跑一遍几百 MB 的整包合并
            ApkPatch.Header header = ApkPatch.readHeader(patch);
            if (!header.oldSha256.equalsIgnoreCase(baseSha)) {
                throw new IncrementalFallbackException("补丁对应的旧版本与本机不一致（补丁头 "
                        + abbreviate(header.oldSha256) + "，本机 " + abbreviate(baseSha) + "）");
            }
            try (Awake ignored = new Awake()) {
                ApkPatch.apply(base, patch, tmp);
            }
            if (cancelled) {
                throw new CancelledException();
            }
            //ver_code.json 有整包 sha256 时以它为准，没有时用补丁头记录的期望值
            String expected = TextUtils.isEmpty(sha256) ? header.newSha256 : sha256;
            String got = MD5Util.getStreamSHA256(new FileInputStream(tmp));
            if (cancelled) {
                throw new CancelledException();
            }
            if (!expected.equalsIgnoreCase(got)) {
                throw new IncrementalFallbackException("补丁合成出的安装包 sha256 是 " + abbreviate(got)
                        + "，期望 " + abbreviate(expected));
            }
            if (tmp.length() != header.newSize) {
                throw new IncrementalFallbackException("补丁合成出 " + tmp.length() + " 字节，补丁头写的是 "
                        + header.newSize);
            }
            if (!tmp.renameTo(apk)) {
                //同目录改名正常不会失败；失败时复制一份再删临时文件
                copyFile(tmp, apk);
                tmp.delete();
            }
            writeMeta(metaFile, "", apk.length());
            patch.delete();
            patchMeta.delete();
            ok = true;
            LogUtil.i(TAG, "增量合成完成：" + apk + "，" + apk.length() + " 字节" + elapsed(startTime));
        } catch (IOException e) {
            if (ResumableDownload.isDiskFull(e)) {
                throw new NoSpaceException(Math.max(incrementalSpace(base.length()) - dir.getUsableSpace(), 1));
            }
            throw new IncrementalFallbackException("补丁合成失败：" + ResumableDownload.describe(e));
        } finally {
            if (!ok) {
                tmp.delete();
            }
        }
    }

    /** 同目录改名失败时的兜底复制 */
    private static void copyFile(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from);
             OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[ResumableDownload.BUFFER_SIZE];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }
    }

    /**
     * 增量更新要占的空间：合成出的完整安装包（跟本机已安装的差不多大）+ 系统安装时再拷一份 + 余量。
     * 与全量下载按"残片 + 整包 + 余量"算（见 {@link #downloadTo}）同一口径。
     */
    private static long incrementalSpace(long installedApkSize) {
        return installedApkSize * 2 + SPACE_MARGIN;
    }

    private static String abbreviate(String s) {
        return s.length() > 12 ? s.substring(0, 12) + ".." : s;
    }

    /**
     * 当前网络按流量计费。没有网络时抛 IOException 交给重试：{@code isActiveNetworkMetered()} 在没有网络时
     * 也返回 true，用它会把 Wi-Fi 断一下当成切到了流量。
     */
    private boolean isMetered() throws IOException {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return false;
        }
        Network network = cm.getActiveNetwork();
        NetworkCapabilities caps = network == null ? null : cm.getNetworkCapabilities(network);
        if (caps == null) {
            throw new IOException("没有可用的网络");
        }
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
    }

    /**
     * 取文件的大小与 ETag。续传要靠强 ETag 确认是同一个文件，所以下面几种都按走不通报错（改走官网下载），
     * 不另找退路：HEAD 回 4xx（主机不接受 HEAD 等）、没有 Content-Length、没有 ETag、ETag 是弱的（{@code W/}，
     * 按 RFC 7233 不能用于 If-Range）。
     *
     * @return {大小, ETag}
     */
    private String[] head(String url) throws IOException, FailedException, CancelledException {
        Request request = ResumableDownload.newRequest(url).head().build();
        try (Response response = execute(request)) {
            String host = response.request().url().host();
            try {
                ResumableDownload.checkStatus(response);
            } catch (ResumableDownload.DeadEndException e) {
                throw new FailedException(e.getMessage() + "（取不到安装包大小）");
            }
            String len = response.header("Content-Length");
            long size = parseSize(len);
            if (size <= 0) {
                throw new FailedException("HEAD " + host + " 的 Content-Length 不可用：\"" + len + "\"");
            }
            String etag = response.header("ETag");
            if (TextUtils.isEmpty(etag)) {
                throw new FailedException("HEAD " + host + " 没有给 ETag，续传时确认不了是同一个文件");
            }
            if (etag.startsWith("W/")) {
                throw new FailedException("HEAD " + host + " 给的是弱 ETag（" + etag + "），续传时用不了");
            }
            return new String[]{String.valueOf(size), etag};
        }
    }

    /**
     * 续传一次（{@link ResumableDownload#fetch}）；开始前查是不是在用流量，下载中能被取消、暂停停下。
     * 下载期间持有唤醒锁与 Wi-Fi 锁（{@link Awake}）。{@code target} 是安装包或增量补丁。
     */
    private void fetchTo(File target, String url, long size, String etag) throws IOException, FailedException,
            CancelledException, MeteredException, NoSpaceException, ResumableDownload.FileChangedException {
        long have = target.length();
        if (!allowMetered && isMetered()) {
            //开始时是 Wi-Fi，中途切到了流量：停下来问一次，已下的部分留着
            throw new MeteredException(size - have);
        }
        if (have > 0) {
            LogUtil.i(TAG, "从第 " + have + " 字节续传");
        }
        try (Awake ignored = new Awake()) {
            ResumableDownload.fetch(client, url, target, size, etag, new ResumableDownload.Sink() {
                private long lastPost;

                @Override
                public void onCall(Call c) {
                    register(c);
                }

                @Override
                public void check() throws IOException {
                    if (cancelled || paused) {
                        throw new IOException("停下");//下面按取消或暂停处理
                    }
                }

                @Override
                public void onProgress(long done) {
                    long now = System.currentTimeMillis();
                    if (now - lastPost >= 200) {
                        lastPost = now;
                        post(l -> l.onProgress(done, size));
                    }
                }

                @Override
                public void onRestart(long had) {
                    LogUtil.i(TAG, "服务器没有从第 " + had + " 字节续传（HTTP 200），从头下");
                }
            });
        } catch (ResumableDownload.DeadEndException e) {
            throw new FailedException(e.getMessage());
        } catch (ResumableDownload.DiskFullException e) {
            //写到一半空间被别的应用占满了：按空间不足报，不当网络问题重试
            long need = (size - target.length()) + size + SPACE_MARGIN;
            throw new NoSpaceException(Math.max(need - dir.getUsableSpace(), 1));
        } catch (IOException e) {
            if (cancelled) {
                throw new CancelledException();
            }
            if (paused) {
                throw new PausedException();
            }
            throw e;
        }
        post(l -> l.onProgress(size, size));
    }

    /**
     * 下载、校验期间不让 CPU 与 Wi-Fi 休眠：息屏后前台服务也可能停住，几百 MB 的下载会断成一串超时。
     * 只在真正下载、校验时持有（对局中暂停等待时不持有）；最长两小时，防止哪里漏了释放。
     */
    private final class Awake implements AutoCloseable {
        private PowerManager.WakeLock wake;
        private WifiManager.WifiLock wifi;

        @SuppressWarnings("deprecation")
        Awake() {
            try {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YGOMobile:" + TAG);
                    wake.setReferenceCounted(false);
                    wake.acquire(2 * 60 * 60 * 1000L);
                }
                WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "YGOMobile:" + TAG);
                    wifi.setReferenceCounted(false);
                    wifi.acquire();
                }
            } catch (Exception e) {
                //拿不到锁也照常下载，只是息屏时可能变慢
                LogUtil.w(TAG, "拿不到唤醒锁或 Wi-Fi 锁：" + e);
            }
        }

        @Override
        public void close() {
            if (wake != null && wake.isHeld()) {
                wake.release();
            }
            if (wifi != null && wifi.isHeld()) {
                wifi.release();
            }
        }
    }

    /** 记下当前请求，取消、暂停时停掉它 */
    private void register(Call c) {
        call = c;
        if (cancelled || paused) {
            //检查之后、登记之前取消或暂停了：那时停掉的是上一个请求，这个也要停
            c.cancel();
        }
    }

    private Response execute(Request request) throws IOException, CancelledException {
        if (cancelled) {
            throw new CancelledException();
        }
        if (paused) {
            throw new PausedException();
        }
        Call c = client.newCall(request);
        register(c);
        try {
            return c.execute();
        } catch (IOException e) {
            if (cancelled) {
                throw new CancelledException();
            }
            if (paused) {
                throw new PausedException();
            }
            throw e;
        }
    }

    private interface Attempt<T> {
        T run() throws IOException, FailedException, CancelledException, MeteredException, NoSpaceException,
                ResumableDownload.FileChangedException;
    }

    /**
     * 连续 {@link ResumableDownload#ATTEMPTS} 次都没有进展才放弃；已下载字节有增长就重新计数。
     * 对局中暂停不算失败：等对局结束再接着试。
     */
    private <T> T retry(String what, Attempt<T> attempt) throws Exception {
        return retry(what, apk::length, attempt);
    }

    /** @param progress 已下载字节数，重试时用它判断这次有没有进展（安装包或增量补丁） */
    private <T> T retry(String what, LongSupplier progress, Attempt<T> attempt) throws Exception {
        long before = progress.getAsLong();
        String last = null;
        for (int failures = 0; failures < ATTEMPTS; ) {
            phase.reset();
            try {
                return attempt.run();
            } catch (PausedException e) {
                client.connectionPool().evictAll();
                waitWhilePaused();
                before = progress.getAsLong();
                failures = 0;
            } catch (IOException e) {
                if (cancelled) {
                    throw new CancelledException();
                }
                String during = phase.get();
                //超时只取消那个请求，连接还留在池里：不清掉的话重试又会拿到这条可能已死的连接
                client.connectionPool().evictAll();
                long now = progress.getAsLong();
                failures = now > before ? 1 : failures + 1;
                before = now;
                last = ResumableDownload.describe(e)
                        + (e instanceof ResumableDownload.HttpException || during.isEmpty() ? "" : "（" + during + " 时）");
                if (failures < ATTEMPTS) {
                    long wait = ResumableDownload.backoffMillis(failures);
                    LogUtil.w(TAG, what + "：" + last + "（第 " + failures + "/" + ATTEMPTS + " 次，"
                            + wait / 1000 + " 秒后重试）");
                    post(Listener::onRetry);
                    sleep(wait);
                } else {
                    LogUtil.w(TAG, what + "：" + last + "（第 " + failures + "/" + ATTEMPTS + " 次，放弃）");
                }
            }
        }
        throw new NetworkException(what + "：连续 " + ATTEMPTS + " 次没有进展，最后一次：" + last);
    }

    private void waitWhilePaused() throws CancelledException {
        LogUtil.i(TAG, "对局中暂停，已下载 " + apk.length() + " 字节");
        post(Listener::onPaused);
        long waited = 0;
        while (paused) {
            sleep(500);
            waited += 500;
            if (waited % GAME_CHECK_INTERVAL_MS == 0) {
                MAIN.post(DuelPresence::check);
            }
        }
    }

    private void sleep(long ms) throws CancelledException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (cancelled) {
                throw new CancelledException();
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancelledException();
            }
        }
    }

    private static long parseSize(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    /** @return {ETag, 大小}，没有记录时都是空串 */
    private String[] readMeta(File file) {
        try {
            if (file.exists()) {
                String[] lines = FileUtils.readToString(file.getPath()).split("\n", -1);
                return new String[]{lines[0].trim(), lines.length > 1 ? lines[1].trim() : ""};
            }
        } catch (Exception e) {
            LogUtil.w(TAG, "读不了 " + file + "：" + ResumableDownload.describe(e));
        }
        return new String[]{"", ""};
    }

    private static void writeMeta(File file, String etag, long size) throws FailedException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write((etag + "\n" + size).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new FailedException("写不了 " + file + "：" + ResumableDownload.describe(e));
        }
    }

    // ---------------------------------------------------------------- 校验

    private void verify() throws Exception {
        if (cancelled) {
            throw new CancelledException();
        }
        try (Awake ignored = new Awake()) {
            verifyArchive(context, apk, sha256, version);
        } catch (CancelledException e) {
            throw e;//取消不是包有问题，留着下次用
        } catch (Exception e) {
            if (cancelled) {
                //校验途中关掉了开关（文件已被删）：按取消处理
                throw new CancelledException();
            }
            apk.delete();
            metaFile.delete();
            throw e;
        }
    }

    /**
     * 校验安装包：包名、versionCode 比当前高、签名证书与当前安装的一致；
     * {@code expectedSha256} 非空时先核对整包哈希，{@code expectedVersion} 非空时只记日志。
     * 返回解析出的 PackageInfo（导入时要拿合成包的 versionName）。
     */
    @SuppressLint("PackageManagerGetSignatures")
    private static PackageInfo verifyArchive(Context context, File file, @Nullable String expectedSha256,
                                             @Nullable String expectedVersion) throws Exception {
        if (!TextUtils.isEmpty(expectedSha256)) {
            String got = MD5Util.getStreamSHA256(new FileInputStream(file));
            if (!expectedSha256.equals(got)) {
                throw new FailedException("安装包 sha256 是 " + abbreviate(got) + "，期望 " + abbreviate(expectedSha256));
            }
        }
        PackageManager pm = context.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo archive = pm.getPackageArchiveInfo(file.getPath(), flags);
        if (archive == null) {
            throw new FailedException("安装包解析不了（" + file.length() + " 字节）");
        }
        if (!context.getPackageName().equals(archive.packageName)) {
            throw new FailedException("安装包的包名是 " + archive.packageName + "，不是 " + context.getPackageName());
        }
        long archiveCode = versionCode(archive);
        if (archiveCode <= BuildConfig.VERSION_CODE) {
            throw new FailedException("安装包的 versionCode 是 " + archiveCode + "（" + archive.versionName
                    + "），不比当前的 " + BuildConfig.VERSION_CODE + "（" + BuildConfig.VERSION_NAME + "）新");
        }
        if (expectedVersion != null && !TextUtils.equals(archive.versionName, expectedVersion)) {
            LogUtil.w(TAG, "安装包的 versionName 是 " + archive.versionName + "，ver_code.json 里是 " + expectedVersion);
        }
        PackageInfo self = pm.getPackageInfo(context.getPackageName(), flags);
        Set<String> mine = certificates(self);
        Set<String> theirs = certificates(archive);
        if (theirs.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            //有的系统版本读安装包文件时不填 signingInfo：改用旧接口再读一次
            @SuppressWarnings("deprecation")
            PackageInfo legacy = pm.getPackageArchiveInfo(file.getPath(), PackageManager.GET_SIGNATURES);
            theirs = legacy == null ? theirs : signatureHashes(legacy.signatures);
            LogUtil.w(TAG, "安装包的 signingInfo 为空，改用 GET_SIGNATURES 读到 " + theirs.size() + " 个证书");
        }
        if (mine.isEmpty() || !mine.equals(theirs)) {
            throw new FailedException("安装包的签名证书与当前安装的不同：当前 " + mine + "，安装包 " + theirs);
        }
        return archive;
    }

    @SuppressWarnings("deprecation")
    private static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? info.getLongVersionCode() : info.versionCode;
    }

    /** 当前签名证书（不含轮换前的旧证书）的 sha256 */
    @SuppressWarnings("deprecation")
    private static Set<String> certificates(PackageInfo info) {
        Signature[] signatures = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (info.signingInfo != null) {
                signatures = info.signingInfo.getApkContentsSigners();
            }
        } else {
            signatures = info.signatures;
        }
        return signatureHashes(signatures);
    }

    private static Set<String> signatureHashes(Signature[] signatures) {
        Set<String> out = new HashSet<>();
        if (signatures != null) {
            for (Signature s : signatures) {
                out.add(MD5Util.toHexString(MD5Util.newSHA256().digest(s.toByteArray())));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 安装

    private static void commitSession(Context context, File apk, String version) throws Exception {
        if (!apk.isFile()) {
            throw new FailedException("安装包不在了：" + apk);
        }
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        //限定这个会话只能装本应用的包
        params.setAppPackageName(context.getPackageName());
        //自更新请求免掉系统确认界面（要声明 UPDATE_PACKAGES_WITHOUT_USER_ACTION）。系统还会看被装包的
        //targetSdk：Android 12 要 29+、13 要 30+、14 要 31+、15 要 33+、16 要 34+——本包 targetSdk 33，
        //所以 Android 12~15 上不弹系统确认界面，Android 16 及以上照常回 STATUS_PENDING_USER_ACTION
        //（由接收器弹确认），不会因为设了这项而失败
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        params.setSize(apk.length());
        int sessionId = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[ResumableDownload.BUFFER_SIZE];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                session.fsync(out);
            }
            Intent intent = new Intent(context, AppSelfUpdateReceiver.class).putExtra(EXTRA_VERSION, version);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                flags |= PendingIntent.FLAG_MUTABLE;//系统要往里填安装结果
            }
            PendingIntent pending = PendingIntent.getBroadcast(context, sessionId, intent, flags);
            session.commit(pending.getIntentSender());
            LogUtil.i(TAG, "已提交安装会话 " + sessionId + "：" + apk + "（" + apk.length() + " 字节）");
        } catch (Exception e) {
            installer.abandonSession(sessionId);
            throw new FailedException("提交安装失败：" + ResumableDownload.describe(e));
        }
    }

    // ---------------------------------------------------------------- 导入 .ymp

    /** 导入 .ymp 的回调（主线程）：只有导入流程用到的阶段 */
    public interface ImportListener {
        /** 正在用补丁与本机安装包合成新包 */
        void onMerging();

        /** 合成完成，正在校验 */
        void onVerifying();

        /** 校验通过，可以安装；{@code version} 是合成包的版本名 */
        void onReady(String version);

        /** 存储空间不足 */
        void onNoSpace();

        /** 下载任务或另一个导入正占着缓存目录，这次没开始 */
        void onBusy();

        /** 补丁不可用（损坏、与当前安装的版本不匹配等）；{@code reason} 已写进日志 */
        void onFailed(String reason);

        /** 外部来源没有授予临时读权限（如非导出 FileProvider 丢了 grant 标志），界面可引导用系统选择器重选 */
        default void onPermissionDenied() {
        }
    }

    /**
     * 导入外部 .ymp（QQ、微信、文件管理器里"用其他应用打开"）：复制到缓存，与本机已安装的 APK
     * 合成完整新包并校验（旧包哈希、新包哈希、包名、versionCode、签名），成功后回调
     * {@link ImportListener#onReady}，由界面调 {@link #install} 安装。全部工作在后台线程，回调在主线程。
     */
    public static void importPatch(Context context, Uri uri, ImportListener listener) {
        importPatch(context, uri, null, listener);
    }

    /**
     * 同上，并在流程结束时删掉 {@code downloadedFile}：那是应用内网页下载 ymp 用的临时文件
     * （见 {@link #importScratchDir}）。从文件管理器选的用户原文件传 null，不要替用户删掉。
     *
     * <p>同时只跑一个导入，也不与下载任务并行：两者都要往 {@code cache/app-update} 写一份整包。
     * 抢不到时回调 {@link ImportListener#onBusy}，不会开始合成。
     */
    public static void importPatch(Context context, Uri uri, @Nullable File downloadedFile, ImportListener listener) {
        if (listener == null) {
            return;
        }
        Context app = context.getApplicationContext();
        if (isRunning() || !importing.compareAndSet(false, true)) {
            LogUtil.i(TAG, "已有更新下载或导入在跑，不开始这次导入");
            deleteSource(downloadedFile);
            MAIN.post(listener::onBusy);
            return;
        }
        new Thread(() -> {
            try {
                importPatchRun(app, uri, downloadedFile, listener);
            } finally {
                importing.set(false);
            }
        }, TAG).start();
    }

    /**
     * 导入用的临时目录：在更新缓存目录里面（关掉应用内更新时一起清），但与续传缓存分开，
     * 下载任务并不会把它当成残片删掉。网页里点下载 .ymp 时先落这里，下完直接合成。
     */
    public static File importScratchDir(Context context) {
        return new File(cacheDir(context.getApplicationContext()), IMPORT_DIR);
    }

    private static void deleteSource(@Nullable File file) {
        if (file != null) {
            FileUtils.deleteFile(file);
        }
    }

    private static void importPatchRun(Context app, Uri uri, @Nullable File downloadedFile, ImportListener listener) {
        File scratch = importScratchDir(app);
        //scratch 里可能正放着网页刚下载的 downloadedFile：只清上次残留的 work-* 子目录，绝不清整个 scratch
        File workDir = new File(scratch, "work-" + System.currentTimeMillis());
        File tmp = new File(workDir, "import.tmp.apk");
        File dir = cacheDir(app);
        try {
            if (scratch.isDirectory()) {
                File[] stale = scratch.listFiles();
                if (stale != null) {
                    for (File f : stale) {
                        if (f.isDirectory() && f.getName().startsWith("work-")) {
                            FileUtils.deleteDir(f);
                        }
                    }
                }
            }
            if (!workDir.mkdirs()) {
                throw new FailedException("建不了导入临时目录 " + workDir);
            }
            //网页下载的临时包已在 scratch 里且归本流程用完删除，直接读它；外部 uri 才复制进私有 workDir
            File patch;
            if (downloadedFile != null && downloadedFile.isFile()) {
                patch = downloadedFile;
            } else {
                patch = new File(workDir, "import.ymp");
                copyUri(app, uri, patch);
            }
            if (patch.length() <= 0) {
                throw new FailedException("选择的升级包是空的");
            }
            ApkPatch.Header header = ApkPatch.readHeader(patch);
            //补丁头里写着新包多大：合成之前先把空间说清楚，不要写到一半才失败
            long need = header.newSize + SPACE_MARGIN;
            if (scratch.getUsableSpace() < need) {
                throw new NoSpaceException(need - scratch.getUsableSpace());
            }
            File base = new File(app.getPackageCodePath());
            //先比补丁头的旧包哈希与本机安装包：对不上直接拒绝，不白跑一次整包合成
            String baseSha = MD5Util.getStreamSHA256(new FileInputStream(base));
            if (!header.oldSha256.equalsIgnoreCase(baseSha)) {
                throw new FailedException("这个升级包对应的旧版本与本机不一致，不能使用（本机 " + BuildConfig.VERSION_NAME
                        + "，" + base.length() + " 字节，SHA-256 " + abbreviate(baseSha) + "；补丁要求 "
                        + header.oldSize + " 字节，SHA-256 " + abbreviate(header.oldSha256) + "）");
            }
            importPost(listener, listener::onMerging);
            ApkPatch.apply(base, patch, tmp);
            String got = MD5Util.getStreamSHA256(new FileInputStream(tmp));
            if (!header.newSha256.equalsIgnoreCase(got)) {
                throw new FailedException("升级包合成后校验失败，文件可能已损坏");
            }
            importPost(listener, listener::onVerifying);
            PackageInfo archive = verifyArchive(app, tmp, null, null);
            String version = TextUtils.isEmpty(archive.versionName)
                    ? String.valueOf(versionCode(archive)) : archive.versionName;
            //正式安装包要放到与下载任务同一个缓存目录里，install 才找得到；临时目录结束时整个删掉
            File apk = new File(dir, fileName(version));
            if (apk.getParentFile() != null) {
                apk.getParentFile().mkdirs();
            }
            apk.delete();
            if (!tmp.renameTo(apk)) {
                copyFile(tmp, apk);
                tmp.delete();
            }
            writeMeta(new File(dir, apk.getName() + META_SUFFIX), "", apk.length());
            LogUtil.i(TAG, "导入升级包完成：" + patch + " → " + apk + "（" + version + "）");
            importPost(listener, () -> listener.onReady(version));
        } catch (NoSpaceException e) {
            LogUtil.w(TAG, "导入升级包空间不足：" + e.getMessage());
            importPost(listener, listener::onNoSpace);
        } catch (UriPermissionException e) {
            LogUtil.w(TAG, "导入升级包没有文件读取权限：" + e.getMessage());
            importPost(listener, listener::onPermissionDenied);
        } catch (Exception e) {
            if (ResumableDownload.isDiskFull(e)) {
                importPost(listener, listener::onNoSpace);
                return;
            }
            LogUtil.e(TAG, "导入升级包失败", e);
            String reason = ResumableDownload.describe(e);
            importPost(listener, () -> listener.onFailed(reason));
        } finally {
            FileUtils.deleteDir(workDir);
            deleteSource(downloadedFile);
        }
    }

    /** 外部 uri 无临时读权限（非导出 provider 拒绝访问），单独分流让界面引导系统选择器重选 */
    static final class UriPermissionException extends Exception {
        private static final long serialVersionUID = 1L;

        UriPermissionException(String message) {
            super(message);
        }
    }

    /** 把外部 uri 复制到私有缓存；超过上限（选错文件）就停 */
    private static void copyUri(Context context, Uri uri, File target) throws Exception {
        if (uri == null) {
            throw new FailedException("没有拿到要导入的文件");
        }
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new FailedException("打不开选择的文件：" + uri);
            }
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(target), ResumableDownload.BUFFER_SIZE)) {
                byte[] buf = new byte[ResumableDownload.BUFFER_SIZE];
                long total = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_IMPORT_SIZE) {
                        throw new FailedException("文件太大，不是有效的升级包");
                    }
                    out.write(buf, 0, n);
                }
            }
        } catch (SecurityException e) {
            throw new UriPermissionException(String.valueOf(e.getMessage()));
        }
    }

    private static void importPost(ImportListener listener, Runnable action) {
        MAIN.post(action);
    }

    // ---------------------------------------------------------------- 回调

    private interface Callback {
        void call(Listener l);
    }

    /** 发给服务与当前开着的对话框（过程中的进度、重试、暂停等） */
    private void post(Callback callback) {
        post(callback, false);
    }

    /**
     * 回调在主线程送出。送到时：
     * <ul>
     *     <li>已经开始了新任务（这是上一个任务收尾时的结果）：丢掉，不能把新任务的服务停了；</li>
     *     <li>应用内更新已被关掉（关掉那一刻任务正好在收尾、没取消到）：过程中的回调丢掉，最终结果一律按取消送——
     *     服务要收到结束才停下，但不留"下载完成"之类的通知或提示。</li>
     * </ul>
     * 先发服务、再发对话框：服务据"有没有对话框"决定流量的确认由谁来问（{@link AppSelfUpdateService#onMetered}）。
     * 对话框在发服务之前就取定：服务处理时可能新弹一个（通知显示不了时回到首页的提示），那个对话框走它自己的流程，
     * 不能再收到这一条。
     *
     * @param terminal 是任务的最终结果
     */
    private void post(Callback callback, boolean terminal) {
        MAIN.post(() -> {
            if (!isCurrent(this)) {
                return;
            }
            Callback c = callback;
            if (!AppsSettings.get().isSelfUpdate()) {
                if (!terminal) {
                    return;
                }
                c = l -> l.onCancelled(0);
            }
            Listener dialog = ui;
            if (service != null) {
                c.call(service);
            }
            if (dialog != null && dialog == ui) {
                c.call(dialog);
            }
        });
    }
}
