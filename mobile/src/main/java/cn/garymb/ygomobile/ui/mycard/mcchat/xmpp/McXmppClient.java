package cn.garymb.ygomobile.ui.mycard.mcchat.xmpp;

import android.util.Base64;
import android.util.Log;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 萌卡聊天室使用的轻量 XMPP 客户端，仅实现 STARTTLS + SASL PLAIN + 资源绑定 + MUC 群聊。
 */
public class McXmppClient {
    private static final String TAG = "McXmppClient";

    private static final String HOST = "mchat.moecube.com";
    private static final int PORT = 5222;
    private static final String DOMAIN = "mycard.moe";
    private static final String NS_STREAM = "http://etherx.jabber.org/streams";
    private static final String NS_TLS = "urn:ietf:params:xml:ns:xmpp-tls";
    private static final String NS_SASL = "urn:ietf:params:xml:ns:xmpp-sasl";
    private static final String NS_BIND = "urn:ietf:params:xml:ns:xmpp-bind";
    private static final String NS_MUC = "http://jabber.org/protocol/muc";

    private static final int CONNECT_TIMEOUT = 10000;
    private static final int REPLY_TIMEOUT = 15000;
    private static final long JOIN_TIMEOUT = 15000;

    public interface Listener {
        void onGroupMessage(McXmppClient client, String from, String body);

        void onConnectionClosed(McXmppClient client, Exception e);
    }

    private static class Features {
        boolean starttls;
        boolean bind;
        final Set<String> mechanisms = new HashSet<>();
    }

    public static class AuthException extends IOException {
        public AuthException(String message) {
            super(message);
        }
    }

    public static class StreamErrorException extends IOException {
        public StreamErrorException(String message) {
            super(message);
        }
    }

    private final Listener listener;

    private volatile Socket socket;
    private InputStream input;
    private volatile OutputStream output;
    private XmlPullParser parser;
    private Thread readerThread;

    private final Object writeLock = new Object();
    private final ArrayDeque<String> writeQueue = new ArrayDeque<>();
    private Thread writerThread;
    private final AtomicBoolean notified = new AtomicBoolean(false);
    private volatile boolean closed;

    private volatile String roomJid;
    private volatile String nickname;
    private final Map<String, Boolean> occupants = new ConcurrentHashMap<>();
    private volatile CountDownLatch joinLatch;
    private volatile String joinError;

    public McXmppClient(Listener listener) {
        this.listener = listener;
    }

    public void connectAndLogin(String username, String password) throws IOException, InterruptedException {
        socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(HOST, PORT), CONNECT_TIMEOUT);
            socket.setSoTimeout(REPLY_TIMEOUT);
            socket.setTcpNoDelay(true);
            input = socket.getInputStream();
            output = socket.getOutputStream();

            openParser();
            sendStreamOpen();
            Features features = readFeatures();
            if (!features.starttls) {
                throw new IOException("服务器未提供 STARTTLS");
            }
            send("<starttls xmlns='" + NS_TLS + "'/>");
            waitForStart("proceed");
            upgradeTls();

            openParser();
            sendStreamOpen();
            features = readFeatures();
            if (!features.mechanisms.contains("PLAIN")) {
                throw new IOException("服务器不支持 PLAIN 认证");
            }
            send("<auth xmlns='" + NS_SASL + "' mechanism='PLAIN'>" + plainToken(username, password) + "</auth>");
            String result = waitForStart("success", "failure");
            if ("failure".equals(result)) {
                throw new AuthException(readFirstChildName());
            }

            openParser();
            sendStreamOpen();
            features = readFeatures();
            if (!features.bind) {
                throw new IOException("服务器未提供资源绑定");
            }
            String resource = "YGOAndroid-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            send("<iq type='set' id='bind_1'><bind xmlns='" + NS_BIND + "'><resource>" + resource
                    + "</resource></bind></iq>");
            waitForIqResult("bind_1");

            socket.setSoTimeout(0);
            startReader();
            Log.d(TAG, "XMPP 登录成功: " + username);
        } catch (IOException e) {
            close();
            throw e;
        } catch (Exception e) {
            close();
            throw new IOException("XMPP 登录失败: " + e.getMessage(), e);
        }
    }

    public boolean isConnected() {
        return !closed && socket != null && socket.isConnected();
    }

    public int getOccupantCount() {
        return occupants.size();
    }

    public void joinRoom(String room, String nick) throws IOException, InterruptedException {
        if (!isConnected()) {
            throw new IOException("连接已关闭");
        }
        roomJid = room;
        nickname = nick;
        occupants.clear();
        joinError = null;
        CountDownLatch latch = new CountDownLatch(1);
        joinLatch = latch;
        send("<presence to='" + escapeAttr(room + "/" + nick) + "'><x xmlns='" + NS_MUC + "'/></presence>");
        boolean joined;
        try {
            joined = latch.await(JOIN_TIMEOUT, TimeUnit.MILLISECONDS);
        } finally {
            joinLatch = null;
        }
        if (!joined) {
            throw new IOException("加入聊天室超时");
        }
        if (joinError != null) {
            throw new IOException(joinError);
        }
    }

    public void sendGroupMessage(String body) throws IOException {
        if (body == null || body.isEmpty()) {
            return;
        }
        String room = roomJid;
        if (room == null) {
            throw new IOException("尚未加入聊天室");
        }
        send("<message to='" + escapeAttr(room) + "' type='groupchat'><body>" + escapeText(body) + "</body></message>");
    }

    public void close() {
        synchronized (writeLock) {
            if (closed) {
                return;
            }
            if (output != null) {
                try {
                    output.write("</stream:stream>".getBytes(StandardCharsets.UTF_8));
                    output.flush();
                } catch (Exception ignored) {
                    // 主线程直接写 socket 会抛 NetworkOnMainThreadException，忽略即可
                }
            }
            closed = true;
            writeLock.notifyAll();
        }
        closeSocket();
    }

    private void startReader() {
        readerThread = new Thread(this::readLoop, "McChat Reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private void readLoop() {
        Exception error = null;
        try {
            while (!closed) {
                int event = parser.next();
                if (event == XmlPullParser.START_TAG) {
                    String name = parser.getName();
                    if ("message".equals(name)) {
                        handleMessage();
                    } else if ("presence".equals(name)) {
                        handlePresence();
                    } else if ("iq".equals(name)) {
                        handleIq();
                    } else if ("error".equals(name)) {
                        throw new StreamErrorException(readFirstChildName());
                    } else if (!"stream".equals(name)) {
                        skipElement();
                    }
                } else if (event == XmlPullParser.END_TAG && "stream".equals(parser.getName())) {
                    throw new IOException("服务器关闭了连接");
                } else if (event == XmlPullParser.END_DOCUMENT) {
                    throw new IOException("连接已断开");
                }
            }
        } catch (Exception e) {
            error = e;
        } finally {
            if (error == null) {
                error = new IOException("连接已断开");
            }
            notifyClosed(error);
        }
    }

    private void handleMessage() throws Exception {
        String from = attr("from");
        String type = attr("type");
        String body = null;
        int depth = parser.getDepth();
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.START_TAG) {
                if ("body".equals(parser.getName())) {
                    body = readElementText();
                } else {
                    skipElement();
                }
            } else if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                break;
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
        boolean roomMessage = type == null || "groupchat".equals(type) || "chat".equals(type);
        if ("error".equals(type)) {
            Log.w(TAG, "收到错误消息: from=" + from + ", body=" + body);
            return;
        }
        if (roomMessage && from != null && body != null) {
            Listener l = listener;
            if (l != null) {
                l.onGroupMessage(this, from, body);
            }
        }
    }

    private void handlePresence() throws Exception {
        String from = attr("from");
        String type = attr("type");
        String errorCondition = null;
        int depth = parser.getDepth();
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.START_TAG) {
                if ("error".equals(parser.getName())) {
                    errorCondition = readFirstChildName();
                } else {
                    skipElement();
                }
            } else if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                break;
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
        String room = roomJid;
        String prefix = room == null ? null : room + "/";
        if (from == null || prefix == null || !from.startsWith(prefix)) {
            return;
        }
        String occupant = from.substring(prefix.length());
        String self = nickname;
        boolean isSelf = self != null && self.equals(occupant);
        if ("error".equals(type)) {
            if (isSelf) {
                failJoin(new IOException(errorCondition == null ? "加入聊天室失败" : errorCondition));
            }
            return;
        }
        if ("unavailable".equals(type)) {
            occupants.remove(occupant);
        } else {
            occupants.put(occupant, Boolean.TRUE);
        }
        if (!isSelf) {
            return;
        }
        CountDownLatch latch = joinLatch;
        if (latch != null) {
            latch.countDown();
        }
    }

    private void handleIq() throws Exception {
        String id = attr("id");
        String type = attr("type");
        String from = attr("from");
        boolean ping = false;
        int depth = parser.getDepth();
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.START_TAG) {
                if ("ping".equals(parser.getName())) {
                    ping = true;
                }
                skipElement();
            } else if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                break;
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
        if (ping && "get".equals(type) && id != null) {
            send("<iq type='result' id='" + escapeAttr(id) + "'"
                    + (from == null ? "" : " to='" + escapeAttr(from) + "'") + "/>");
        }
    }

    private void failJoin(Exception e) {
        CountDownLatch latch = joinLatch;
        if (latch == null) {
            return;
        }
        joinError = e.getMessage() == null ? "连接已断开" : e.getMessage();
        latch.countDown();
    }

    private void readFeaturesInto(Features features) throws Exception {
        int depth = parser.getDepth();
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.START_TAG) {
                String name = parser.getName();
                if ("starttls".equals(name)) {
                    features.starttls = true;
                    skipElement();
                } else if ("bind".equals(name)) {
                    features.bind = true;
                    skipElement();
                } else if ("mechanisms".equals(name)) {
                    readMechanisms(features);
                } else {
                    skipElement();
                }
            } else if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                return;
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
    }

    private void readMechanisms(Features features) throws Exception {
        int depth = parser.getDepth();
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.START_TAG) {
                if ("mechanism".equals(parser.getName())) {
                    features.mechanisms.add(readElementText());
                } else {
                    skipElement();
                }
            } else if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                return;
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
    }

    private Features readFeatures() throws Exception {
        Features features = new Features();
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.START_TAG) {
                String name = parser.getName();
                if ("features".equals(name)) {
                    readFeaturesInto(features);
                    return features;
                } else if ("error".equals(name)) {
                    throw new StreamErrorException(readFirstChildName());
                } else if (!"stream".equals(name)) {
                    skipElement();
                }
            } else if (event == XmlPullParser.END_TAG && "stream".equals(parser.getName())) {
                throw new IOException("服务器关闭了连接");
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
    }

    private String waitForStart(String... names) throws Exception {
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.START_TAG) {
                String name = parser.getName();
                for (String want : names) {
                    if (want.equals(name)) {
                        return name;
                    }
                }
                if ("error".equals(name)) {
                    throw new StreamErrorException(readFirstChildName());
                } else if (!"stream".equals(name)) {
                    skipElement();
                }
            } else if (event == XmlPullParser.END_TAG && "stream".equals(parser.getName())) {
                throw new IOException("服务器关闭了连接");
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
    }

    private void waitForIqResult(String id) throws Exception {
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.START_TAG) {
                String name = parser.getName();
                if ("iq".equals(name)) {
                    String iqId = attr("id");
                    String type = attr("type");
                    if (id.equals(iqId)) {
                        if ("error".equals(type)) {
                            skipElement();
                            throw new IOException("资源绑定失败");
                        }
                        skipElement();
                        return;
                    }
                    skipElement();
                } else if ("error".equals(name)) {
                    throw new StreamErrorException(readFirstChildName());
                } else if (!"stream".equals(name)) {
                    skipElement();
                }
            } else if (event == XmlPullParser.END_TAG && "stream".equals(parser.getName())) {
                throw new IOException("服务器关闭了连接");
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
    }

    private String readElementText() throws Exception {
        int depth = parser.getDepth();
        StringBuilder text = new StringBuilder();
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.TEXT || event == XmlPullParser.ENTITY_REF) {
                text.append(parser.getText());
            } else if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                return text.toString();
            } else if (event == XmlPullParser.START_TAG) {
                skipElement();
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
    }

    private String readFirstChildName() throws Exception {
        int depth = parser.getDepth();
        String name = null;
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.START_TAG) {
                if (name == null && !"text".equals(parser.getName())) {
                    name = parser.getName();
                }
                skipElement();
            } else if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                return name == null ? "unknown" : name;
            } else if (event == XmlPullParser.END_DOCUMENT) {
                return name == null ? "unknown" : name;
            }
        }
    }

    private void skipElement() throws Exception {
        int depth = parser.getDepth();
        while (true) {
            int event = parser.next();
            if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                return;
            } else if (event == XmlPullParser.END_DOCUMENT) {
                throw new IOException("连接已断开");
            }
        }
    }

    private void openParser() throws IOException {
        try {
            parser = Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            parser.setInput(new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (XmlPullParserException e) {
            throw new IOException("初始化 XMPP 解析器失败", e);
        }
    }

    private void sendStreamOpen() throws IOException {
        send("<stream:stream to='" + DOMAIN + "' xmlns='jabber:client' xmlns:stream='" + NS_STREAM + "' version='1.0'>");
    }

    private void upgradeTls() throws IOException {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, null, null);
            SSLSocketFactory factory = context.getSocketFactory();
            SSLSocket sslSocket = (SSLSocket) factory.createSocket(socket, DOMAIN, PORT, true);
            SSLParameters parameters = sslSocket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            parameters.setServerNames(Collections.singletonList(new SNIHostName(DOMAIN)));
            sslSocket.setSSLParameters(parameters);
            List<String> protocols = new ArrayList<>(2);
            for (String protocol : sslSocket.getSupportedProtocols()) {
                if ("TLSv1.2".equals(protocol) || "TLSv1.3".equals(protocol)) {
                    protocols.add(protocol);
                }
            }
            if (!protocols.isEmpty()) {
                sslSocket.setEnabledProtocols(protocols.toArray(new String[0]));
            }
            sslSocket.setSoTimeout(REPLY_TIMEOUT);
            sslSocket.startHandshake();
            socket = sslSocket;
            input = sslSocket.getInputStream();
            output = sslSocket.getOutputStream();
        } catch (Exception e) {
            throw new IOException("TLS 握手失败: " + e.getMessage(), e);
        }
    }

    private void send(String xml) throws IOException {
        synchronized (writeLock) {
            if (closed || output == null) {
                throw new IOException("连接已关闭");
            }
            writeQueue.add(xml);
            if (writerThread == null) {
                writerThread = new Thread(this::writeLoop, "McChat Writer");
                writerThread.setDaemon(true);
                writerThread.start();
            }
            writeLock.notifyAll();
        }
    }

    /**
     * 所有协议写入都在写线程完成，避免主线程直接写 socket 触发 NetworkOnMainThreadException。
     */
    private void writeLoop() {
        while (true) {
            String xml;
            synchronized (writeLock) {
                while (writeQueue.isEmpty() && !closed) {
                    try {
                        writeLock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (closed) {
                    return;
                }
                xml = writeQueue.poll();
            }
            try {
                OutputStream out = output;
                if (out == null) {
                    throw new IOException("连接已关闭");
                }
                out.write(xml.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (Exception e) {
                notifyClosed(e instanceof IOException ? (IOException) e : new IOException(e.getMessage(), e));
                return;
            }
        }
    }

    private void notifyClosed(Exception e) {
        if (closed || !notified.compareAndSet(false, true)) {
            return;
        }
        closed = true;
        synchronized (writeLock) {
            writeLock.notifyAll();
        }
        closeSocket();
        failJoin(e);
        Listener l = listener;
        if (l != null) {
            l.onConnectionClosed(this, e);
        }
    }

    private void closeSocket() {
        Socket current = socket;
        socket = null;
        input = null;
        output = null;
        if (current != null) {
            try {
                current.close();
            } catch (Exception ignored) {
            }
        }
    }

    private String attr(String name) {
        for (int i = 0, count = parser.getAttributeCount(); i < count; i++) {
            if (name.equals(parser.getAttributeName(i))) {
                return parser.getAttributeValue(i);
            }
        }
        return null;
    }

    private static String plainToken(String username, String password) {
        String raw = "\u0000" + username + "\u0000" + password;
        return Base64.encodeToString(raw.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static String escapeText(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String escapeAttr(String text) {
        return escapeText(text).replace("'", "&apos;").replace("\"", "&quot;");
    }
}
