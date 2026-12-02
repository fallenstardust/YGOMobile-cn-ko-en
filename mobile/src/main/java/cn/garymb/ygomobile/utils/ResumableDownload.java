package cn.garymb.ygomobile.utils;

import android.system.ErrnoException;
import android.system.OsConstants;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.TimeUnit;

import cn.garymb.ygomobile.lite.BuildConfig;
import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 大文件下载的通用部分，先行卡增量更新（{@code ExCardIncrementalUpdate}）与应用内更新（{@code AppSelfUpdate}）共用：
 * HTTP 客户端、断点续传地下载一个文件、错误码分类、出错时写日志用的说明。
 *
 * <p>失败了怎么重试、重试用尽怎么办（改下完整包、提示用户等）各不相同，留在调用方；这里只给退避时间
 * {@link #backoffMillis} 与次数 {@link #ATTEMPTS}。
 *
 * <p>不用 {@link DownloadUtil}：那里是异步回调、每次从头写，没有跨次续传、If-Range、重试与空间满的区分。
 * 每个任务用自己的客户端（{@link #newClient}），重试前清自己的连接池不影响别的下载。
 */
public final class ResumableDownload {
    public static final int BUFFER_SIZE = 64 * 1024;
    /** 连续这么多次失败且没有进展就放弃，退避 1、2、4、8 秒 */
    public static final int ATTEMPTS = 5;
    public static final int CONNECT_TIMEOUT_S = 15;
    public static final int READ_TIMEOUT_S = 30;
    public static final String USER_AGENT = "YGOMobile/" + BuildConfig.VERSION_NAME;

    private ResumableDownload() {
    }

    /** 第 {@code failures} 次失败后等多久再试：1、2、4、8 秒 */
    public static long backoffMillis(int failures) {
        return 1000L << (failures - 1);
    }

    /** 服务端返回的可重试错误码（5xx、408、429）或不是想要的内容（如 204） */
    public static final class HttpException extends IOException {
        public HttpException(String message) {
            super(message);
        }
    }

    /** 服务端回了 4xx（408、429 除外），或内容比说好的长：这条路不通，重试也没用 */
    public static final class DeadEndException extends Exception {
        public DeadEndException(String message) {
            super(message);
        }
    }

    /**
     * 服务器上的文件和说好的不一样了（回了 200 整个文件，长度或 ETag 对不上）：通常是同一地址的文件被换了。
     * 重试会一遍遍整个下完再失败，调用方应重新取大小与 ETag，或按服务器数据问题处理
     */
    public static final class FileChangedException extends Exception {
        public FileChangedException(String message) {
            super(message);
        }
    }

    /** 写文件时空间满了（ENOSPC） */
    public static final class DiskFullException extends IOException {
        public DiskFullException(IOException cause) {
            super("存储空间已满", cause);
        }
    }

    /**
     * 记下当前请求走到了哪一步（{@link #get}），失败时写进日志，分清是连不上还是连上了等不到回应。
     * 一个实例只给一条线程里顺序执行的请求用。
     */
    public static final class Phase extends EventListener {
        private volatile String phase = "";

        private void at(Call call, String step) {
            phase = step + " " + call.request().url().host();
        }

        @Override public void callStart(Call call) { at(call, "解析域名"); }
        @Override public void connectStart(Call call, InetSocketAddress address, Proxy proxy) { at(call, "连接"); }
        @Override public void secureConnectStart(Call call) { at(call, "TLS 握手"); }
        @Override public void requestHeadersStart(Call call) { at(call, "发送请求"); }
        @Override public void responseHeadersStart(Call call) { at(call, "等待回应"); }
        @Override public void responseBodyStart(Call call) { at(call, "读取响应"); }

        /** 新的一次尝试开始前调用 */
        public void reset() {
            phase = "";
        }

        /** 最近一次请求走到的那一步；还没发过请求时为空串 */
        public String get() {
            return phase;
        }
    }

    /**
     * 下载用的客户端。断线靠读超时发现，不开 HTTP/2 PING：慢网上数据塞满链路，PING 的回应排在数据后面赶不回来，
     * OkHttp 会自己掐断好好的连接（实测 10 KB/s 的蜂窝网络下校验清单连续 5 次被掐断）。
     * 超时只取消那个请求、连接还留在池里，重试前要 {@code connectionPool().evictAll()}，否则会拿到已死的连接。
     */
    public static OkHttpClient.Builder newClient(@Nullable EventListener listener) {
        OkHttpClient.Builder b = new OkHttpClient.Builder()
                .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS);
        if (listener != null) {
            b.eventListener(listener);
        }
        return b;
    }

    /** 下载用的请求：带 User-Agent，不要压缩（要的是文件本身的字节，续传的偏移与大小都按原文件算） */
    public static Request.Builder newRequest(String url) {
        return new Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept-Encoding", "identity");
    }

    /** 4xx（除 408、429）抛 {@link DeadEndException}，不重试；5xx、408、429 抛 {@link HttpException}，可以重试 */
    public static void checkStatus(Response response) throws HttpException, DeadEndException {
        int code = response.code();
        String status = response.request().method() + " " + response.request().url().host() + " 返回 HTTP " + code;
        if (code >= 400 && code < 500 && code != 408 && code != 429) {
            throw new DeadEndException(status);
        }
        if (!response.isSuccessful() || response.body() == null) {
            throw new HttpException(status);
        }
    }

    /** 下载过程中的回调，都在下载线程 */
    public interface Sink {
        /** 请求已建好、还没发出：要能中途停掉的调用方在这里记下它 */
        default void onCall(Call call) throws IOException {
        }

        /** 每读到一块、写入之前调用：要停下就抛异常（取消、暂停等），已写的部分留着 */
        default void check() throws IOException {
        }

        /** 文件里已有 {@code have} 字节 */
        default void onProgress(long have) {
        }

        /** 要从第 {@code had} 字节续传，服务器却回了 200 整个文件（不支持续传，或 If-Range 发现文件换了）：从头写 */
        default void onRestart(long had) {
        }
    }

    /**
     * 把 {@code url} 下到 {@code file}，共 {@code size} 字节；已有一部分就从那里续传。
     *
     * <ul>
     *     <li>{@code etag} 不为空时带 {@code If-Range}：服务器上的文件在两次请求之间换了，会回 200 整个新文件，
     *     不会把新旧两半拼在一起；</li>
     *     <li>416：残片不可信，删掉后抛 IOException，重试时从头下；</li>
     *     <li>206 的起点必须正好接在已有部分后面，否则删掉残片、抛 IOException；</li>
     *     <li>200：从头写；长度不是 {@code size} 或 ETag 不是 {@code etag}（文件换了）时不碰已下的部分，抛
     *     {@link FileChangedException}；200、206 以外的 2xx 不是文件内容，不碰已下的部分，抛 {@link HttpException}；</li>
     *     <li>内容比 {@code size} 长：抛 {@link DeadEndException}；连接中途断开：抛 IOException，已下的部分留着；</li>
     *     <li>写文件时空间满了：抛 {@link DiskFullException}。</li>
     * </ul>
     * 文件已经完整（长度等于 {@code size}）时直接返回；比 {@code size} 还长时删掉从头下。
     */
    public static void fetch(OkHttpClient client, String url, File file, long size, @Nullable String etag, Sink sink)
            throws IOException, DeadEndException, FileChangedException {
        if (file.length() > size) {
            file.delete();
        }
        long have = file.length();
        if (have == size) {
            return;
        }
        Request.Builder builder = newRequest(url);
        if (have > 0) {
            builder.header("Range", "bytes=" + have + "-");
            if (!TextUtils.isEmpty(etag)) {
                builder.header("If-Range", etag);
            }
        }
        Call call = client.newCall(builder.build());
        sink.onCall(call);
        try (Response response = call.execute()) {
            if (response.code() == 416 && have > 0) {
                file.delete();
                throw new IOException("续传 " + have + " 字节处返回 HTTP 416，丢掉残片从头下");
            }
            checkStatus(response);
            int code = response.code();
            if (code != 200 && code != 206) {
                throw new HttpException(response.request().method() + " " + response.request().url().host()
                        + " 返回 HTTP " + code + "，不是文件内容");
            }
            if (code == 206) {
                String range = response.header("Content-Range");
                if (range == null || !range.trim().startsWith("bytes " + have + "-")) {
                    file.delete();
                    throw new IOException("续传 " + have + " 字节处返回的范围是 \"" + range + "\"，丢掉残片从头下");
                }
            } else {
                //整个文件：先核对是不是说好的那个，不是就别动已下的部分
                long length = response.body().contentLength();
                String got = response.header("ETag");
                if (length >= 0 && length != size) {
                    throw new FileChangedException(response.request().url().host() + " 回的文件是 " + length
                            + " 字节，不是说好的 " + size + " 字节");
                }
                if (!TextUtils.isEmpty(etag) && !TextUtils.isEmpty(got) && !etag.equals(got)) {
                    throw new FileChangedException(response.request().url().host() + " 回的文件 ETag 是 " + got
                            + "，不是说好的 " + etag);
                }
                if (have > 0) {
                    sink.onRestart(have);
                    have = 0;
                }
            }
            try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                raf.setLength(have);
                raf.seek(have);
                InputStream in = response.body().byteStream();
                byte[] buf = new byte[BUFFER_SIZE];
                int n;
                while ((n = in.read(buf)) != -1) {
                    sink.check();
                    if (have + n > size) {
                        throw new DeadEndException("下载的内容比说好的 " + size + " 字节还长");
                    }
                    try {
                        raf.write(buf, 0, n);
                    } catch (IOException e) {
                        if (isDiskFull(e)) {
                            throw new DiskFullException(e);
                        }
                        throw e;
                    }
                    have += n;
                    sink.onProgress(have);
                }
            }
            if (have != size) {
                throw new IOException("连接在第 " + have + " 字节断开，共 " + size + " 字节");
            }
        }
    }

    /** 是写文件时空间满了（ENOSPC，系统把它包在 IOException 里） */
    public static boolean isDiskFull(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof DiskFullException
                    || t instanceof ErrnoException && ((ErrnoException) t).errno == OsConstants.ENOSPC) {
                return true;
            }
        }
        return false;
    }

    /** 异常写成人话，写日志用 */
    public static String describe(Throwable e) {
        if (e instanceof SocketTimeoutException) {
            return "超时";
        }
        if (e instanceof UnknownHostException) {
            return "域名解析失败";
        }
        if (e instanceof HttpException || e instanceof DeadEndException || e instanceof DiskFullException
                || e instanceof FileChangedException) {
            return e.getMessage();
        }
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : "（" + e.getMessage() + "）");
    }

    public static String elapsed(long startTime) {
        return "（" + (System.currentTimeMillis() - startTime) + " 毫秒）";
    }
}
