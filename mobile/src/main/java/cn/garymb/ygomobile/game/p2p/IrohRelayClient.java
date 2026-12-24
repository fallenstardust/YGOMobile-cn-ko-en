package cn.garymb.ygomobile.game.p2p;

import java.io.Closeable;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * 纯 Java 的 iroh-relay 客户端（WebSocket）：完成挑战-签名认证后收发中继数据报。
 * 协议帧：ServerChallenge(0) / ClientAuth(1) / ConfirmsAuth(2) / DeniesAuth(3) /
 * ClientToRelayDatagram(4) / RelayToClientDatagram(6) / EndpointGone(8) / Ping(9) / Pong(10)。
 */
final class IrohRelayClient implements Closeable {
	interface Listener {
		void onReady(IrohRelayClient client);

		void onDatagram(IrohRelayClient client, byte[] sourceEndpointId, byte[] payload);

		void onPeerGone(IrohRelayClient client, byte[] endpointId);

		void onClosed(IrohRelayClient client, String reason);
	}

	private static final String CHALLENGE_DOMAIN = "iroh-relay handshake v1 challenge signature";
	private static final String PROTOCOLS = "iroh-relay-v2, iroh-relay-v1";
	private static final int MAX_RELAY_PAYLOAD = 60_000;
	private static final OkHttpClient HTTP = new OkHttpClient.Builder()
			.connectTimeout(10, TimeUnit.SECONDS)
			.readTimeout(0, TimeUnit.MILLISECONDS)
			.writeTimeout(10, TimeUnit.SECONDS)
			.pingInterval(10, TimeUnit.SECONDS)
			.build();

	private final String wsUrl;
	private final byte[] seed;
	private final byte[] publicKey;
	private final Listener listener;
	private final AtomicBoolean closed = new AtomicBoolean();
	private final AtomicBoolean closedNotified = new AtomicBoolean();
	private volatile WebSocket webSocket;
	private volatile boolean ready;

	IrohRelayClient(String relayUrl, byte[] seed, Listener listener) {
		this(relayUrl, seed, Ed25519.publicKey(seed), listener);
	}

	IrohRelayClient(String relayUrl, byte[] seed, byte[] publicKey, Listener listener) {
		this.seed = seed.clone();
		this.publicKey = publicKey.clone();
		this.listener = listener;
		this.wsUrl = toWebSocketUrl(relayUrl);
	}

	byte[] publicKey() {
		return publicKey.clone();
	}

	boolean isReady() {
		return ready;
	}

	void connect() {
		if (closed.get()) return;
		Request request = new Request.Builder()
				.url(wsUrl)
				.addHeader("Sec-WebSocket-Protocol", PROTOCOLS)
				.build();
		WebSocket socket = HTTP.newWebSocket(request, new WebSocketListener() {
			@Override
			public void onOpen(WebSocket socket, Response response) {
				if (closed.get()) {
					socket.close(1000, "bye");
					return;
				}
				webSocket = socket;
			}

			@Override
			public void onMessage(WebSocket socket, ByteString bytes) {
				if (closed.get()) return;
				handleFrame(socket, bytes.toByteArray());
			}

			@Override
			public void onMessage(WebSocket socket, String text) {
			}

			@Override
			public void onClosing(WebSocket socket, int code, String reason) {
				socket.close(code, reason);
			}

			@Override
			public void onClosed(WebSocket socket, int code, String reason) {
				fail("relay connection closed: " + code + " " + reason);
			}

			@Override
			public void onFailure(WebSocket socket, Throwable t, Response response) {
				fail("relay connection failed: " + t + (response == null ? "" : " (HTTP " + response.code() + ")"));
			}
		});
		webSocket = socket;
		if (closed.get()) {
			try {
				socket.close(1000, "bye");
			} catch (RuntimeException ignored) {
			}
		}
	}

	private void handleFrame(WebSocket socket, byte[] data) {
		if (data.length == 0) return;
		int type = data[0] & 0xFF;
		switch (type) {
			case 0: // ServerChallenge
				if (data.length < 17) return;
				handleChallenge(socket, data);
				break;
			case 2: // ServerConfirmsAuth
				ready = true;
				listener.onReady(this);
				break;
			case 3: // ServerDeniesAuth
				fail("relay denied authentication" + parsePostcardStringSuffix(data));
				break;
			case 6: // RelayToClientDatagram
				if (data.length < 34) return;
				byte[] source = Arrays.copyOfRange(data, 1, 33);
				byte[] payload = Arrays.copyOfRange(data, 34, data.length);
				listener.onDatagram(this, source, payload);
				break;
			case 8: // EndpointGone
				if (data.length >= 33) listener.onPeerGone(this, Arrays.copyOfRange(data, 1, 33));
				break;
			case 9: // Ping -> Pong
				if (data.length < 9) return;
				byte[] pong = new byte[9];
				pong[0] = 10;
				System.arraycopy(data, 1, pong, 1, 8);
				socket.send(ByteString.of(pong));
				break;
			case 10: // Pong
			case 11: // Health (v1)
			case 13: // Status (v2)
				break;
			case 12: // Restarting
				fail("relay server is restarting");
				break;
			default:
				break;
		}
	}

	private void handleChallenge(WebSocket socket, byte[] data) {
		byte[] challenge = Arrays.copyOfRange(data, 1, 17);
		byte[] message = Blake3.deriveKey(CHALLENGE_DOMAIN, challenge);
		byte[] signature = Ed25519.sign(seed, publicKey, message);
		byte[] frame = new byte[1 + 32 + 1 + 64];
		frame[0] = 1;
		System.arraycopy(publicKey, 0, frame, 1, 32);
		frame[33] = 64;
		System.arraycopy(signature, 0, frame, 34, 64);
		socket.send(ByteString.of(frame));
	}

	private void fail(String reason) {
		ready = false;
		if (closedNotified.compareAndSet(false, true)) {
			listener.onClosed(this, reason);
		}
	}

	/** 通过 relay 向指定 EndpointId 发送一个原始 datagram。 */
	boolean sendDatagram(byte[] destinationEndpointId, byte[] payload) {
		WebSocket socket = webSocket;
		if (socket == null || !ready || destinationEndpointId == null || destinationEndpointId.length != 32) {
			return false;
		}
		if (payload == null || payload.length > MAX_RELAY_PAYLOAD) return false;
		byte[] frame = new byte[1 + 32 + 1 + payload.length];
		frame[0] = 4;
		System.arraycopy(destinationEndpointId, 0, frame, 1, 32);
		frame[33] = 0;
		if (payload.length > 0) System.arraycopy(payload, 0, frame, 34, payload.length);
		return socket.send(ByteString.of(frame));
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true)) return;
		closedNotified.set(true);
		ready = false;
		WebSocket socket = webSocket;
		if (socket != null) {
			try {
				socket.close(1000, "bye");
			} catch (RuntimeException ignored) {
			}
		}
	}

	private static String parsePostcardStringSuffix(byte[] data) {
		if (data.length <= 1) return "";
		int length = data[1] & 0x7F;
		int offset = 2;
		if ((data[1] & 0x80) != 0 && data.length > 2) {
			length = (data[1] & 0x7F) | ((data[2] & 0x7F) << 7);
			offset = 3;
		}
		int available = Math.min(length, Math.max(0, data.length - offset));
		if (available <= 0) return "";
		return ": " + new String(data, offset, available, StandardCharsets.UTF_8);
	}

	static String toWebSocketUrl(String relayUrl) {
		String url = relayUrl == null ? P2pConstants.DEFAULT_RELAY_URL : relayUrl.trim();
		if (url.isEmpty()) url = P2pConstants.DEFAULT_RELAY_URL;
		if (url.startsWith("https://")) url = "wss://" + url.substring(8);
		else if (url.startsWith("http://")) url = "ws://" + url.substring(7);
		else if (!url.startsWith("wss://") && !url.startsWith("ws://")) url = "wss://" + url;
		while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
		int schemeEnd = url.indexOf("://");
		int pathStart = schemeEnd >= 0 ? url.indexOf('/', schemeEnd + 3) : -1;
		if (pathStart < 0) url += "/relay";
		return url;
	}
}
