package cn.garymb.ygomobile.game.p2p;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * 主机侧跨网中继会话：连接 iroh relay（断线后自动用同一身份重连），
 * 并在中继数据报上提供带 token 鉴权的多路复用流，每条流对应一个到本地对战服务
 * （127.0.0.1:localPort）的 TCP 连接。
 */
final class P2pHostRelaySession implements Closeable {
	private static final class PeerStreamKey {
		final byte[] peer;
		final int streamId;

		PeerStreamKey(byte[] peer, int streamId) {
			this.peer = peer;
			this.streamId = streamId;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) return true;
			if (!(o instanceof PeerStreamKey)) return false;
			PeerStreamKey other = (PeerStreamKey) o;
			return streamId == other.streamId && Arrays.equals(peer, other.peer);
		}

		@Override
		public int hashCode() {
			return Arrays.hashCode(peer) ^ streamId;
		}
	}

	private final byte[] token;
	private final int localPort;
	private final String relayUrl;
	private final byte[] seed = new byte[32];
	private final byte[] endpointId;
	private volatile IrohRelayClient client;
	private final CountDownLatch readyLatch = new CountDownLatch(1);
	private final AtomicBoolean closed = new AtomicBoolean();
	private final AtomicBoolean reconnectScheduled = new AtomicBoolean();
	private volatile int reconnectAttempts;
	private volatile String lastError;
	private final Map<PeerStreamKey, RelayStream> streams = new ConcurrentHashMap<>();
	private final Set<PeerStreamKey> pendingOpens = Collections.newSetFromMap(new ConcurrentHashMap<PeerStreamKey, Boolean>());
	private final Semaphore permits = new Semaphore(P2pConstants.MAX_CONNECTIONS);
	private final ExecutorService workers = Executors.newCachedThreadPool(P2pUtil.daemonFactory("YgoP2pRelayHost"));
	private final RelayStream.Sink sink = new RelayStream.Sink() {
		@Override
		public void sendStreamFrame(byte[] peerEndpointId, int streamId, int type, byte[] payload, int offset, int length) {
			sendFrame(peerEndpointId, streamId, type, payload, offset, length);
		}

		@Override
		public void onStreamClosed(RelayStream stream) {
			PeerStreamKey key = new PeerStreamKey(stream.peerEndpointId, stream.streamId);
			if (streams.remove(key, stream)) {
				permits.release();
			}
		}
	};
	private final IrohRelayClient.Listener relayListener = new IrohRelayClient.Listener() {
		@Override
		public void onReady(IrohRelayClient relayClient) {
			if (closed.get() || relayClient != client) return;
			reconnectAttempts = 0;
			readyLatch.countDown();
		}

		@Override
		public void onDatagram(IrohRelayClient relayClient, byte[] sourceEndpointId, byte[] payload) {
			if (relayClient != client) return;
			handleDatagram(sourceEndpointId, payload);
		}

		@Override
		public void onPeerGone(IrohRelayClient relayClient, byte[] peerEndpointId) {
			if (relayClient != client) return;
			if (closed.get() || peerEndpointId == null) return;
			for (Map.Entry<PeerStreamKey, RelayStream> entry : streams.entrySet()) {
				if (Arrays.equals(entry.getKey().peer, peerEndpointId)) {
					RelayStream stream = entry.getValue();
					if (stream != null) stream.onRemoteClose();
				}
			}
		}

		@Override
		public void onClosed(IrohRelayClient relayClient, String reason) {
			if (relayClient != client || closed.get()) return;
			if (reason != null) lastError = reason;
			closeStreams();
			scheduleReconnect();
		}
	};

	P2pHostRelaySession(int localPort, byte[] token, String relayUrl) {
		this.localPort = localPort;
		this.token = token.clone();
		this.relayUrl = relayUrl;
		new SecureRandom().nextBytes(seed);
		this.endpointId = Ed25519.publicKey(seed);
		this.client = new IrohRelayClient(relayUrl, seed, endpointId, relayListener);
	}

	void connect() {
		IrohRelayClient current = client;
		if (current != null) current.connect();
	}

	byte[] endpointId() {
		return endpointId.clone();
	}

	String relayUrl() {
		return relayUrl;
	}

	String lastError() {
		return lastError;
	}

	boolean awaitReady(long timeoutMillis, BooleanSupplier cancelled) {
		long deadline = P2pUtil.deadlineAfterMillis(timeoutMillis);
		while (true) {
			IrohRelayClient current = client;
			if (current != null && current.isReady()) return true;
			if (closed.get() || cancelled.getAsBoolean()) return false;
			long remaining = P2pUtil.remainingMillis(deadline);
			if (remaining <= 0) return false;
			try {
				if (readyLatch.await(Math.min(remaining, 100), TimeUnit.MILLISECONDS)) {
					IrohRelayClient latest = client;
					if (latest != null && latest.isReady()) return true;
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
	}

	private void scheduleReconnect() {
		if (closed.get() || !reconnectScheduled.compareAndSet(false, true)) return;
		final int attempt = reconnectAttempts++;
		final long delay = Math.min(5_000L, 1_000L << Math.min(attempt, 3));
		Thread thread = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					Thread.sleep(delay);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					reconnectScheduled.set(false);
					return;
				}
				if (closed.get()) {
					reconnectScheduled.set(false);
					return;
				}
				try {
					IrohRelayClient fresh = new IrohRelayClient(relayUrl, seed, endpointId, relayListener);
					IrohRelayClient old = client;
					client = fresh;
					reconnectScheduled.set(false);
					if (old != null && old != fresh) P2pUtil.closeQuietly(old);
					if (closed.get() || client != fresh) return;
					fresh.connect();
				} catch (RuntimeException e) {
					if (!closed.get()) {
						lastError = "relay reconnect failed: " + e.getMessage();
						reconnectScheduled.set(false);
						scheduleReconnect();
					}
				}
			}
		}, "YgoP2pRelayReconnect");
		thread.setDaemon(true);
		thread.start();
	}

	private void handleDatagram(byte[] sourceEndpointId, byte[] frame) {
		if (closed.get() || frame == null || frame.length < P2pRelayProtocol.HEADER_LENGTH) return;
		if (sourceEndpointId == null || sourceEndpointId.length != 32) return;
		if (!P2pRelayProtocol.tokenMatches(token, frame)) return;
		int streamId = P2pRelayProtocol.readStreamId(frame);
		int type = frame[20] & 0xFF;
		int payloadOffset = P2pRelayProtocol.HEADER_LENGTH;
		int payloadLength = frame.length - payloadOffset;
		switch (type) {
			case P2pRelayProtocol.TYPE_HELLO:
				if (streamId == 0) {
					sendFrame(sourceEndpointId, 0, P2pRelayProtocol.TYPE_HELLO_ACK, null, 0, 0);
				}
				break;
			case P2pRelayProtocol.TYPE_OPEN:
				if (streamId > 0) handleOpen(sourceEndpointId, streamId);
				break;
			case P2pRelayProtocol.TYPE_DATA: {
				RelayStream stream = streams.get(new PeerStreamKey(sourceEndpointId, streamId));
				if (stream != null && payloadLength > 0) {
					stream.onData(Arrays.copyOfRange(frame, payloadOffset, frame.length));
				}
				break;
			}
			case P2pRelayProtocol.TYPE_FIN: {
				RelayStream stream = streams.get(new PeerStreamKey(sourceEndpointId, streamId));
				if (stream != null) stream.onFin();
				break;
			}
			case P2pRelayProtocol.TYPE_CLOSE: {
				RelayStream stream = streams.get(new PeerStreamKey(sourceEndpointId, streamId));
				if (stream != null) stream.onRemoteClose();
				break;
			}
			default:
				break;
		}
	}

	private void handleOpen(final byte[] peerEndpointId, final int streamId) {
		final PeerStreamKey key = new PeerStreamKey(peerEndpointId, streamId);
		if (streams.containsKey(key) || !pendingOpens.add(key)) {
			sendFrame(peerEndpointId, streamId, P2pRelayProtocol.TYPE_REJECT, null, 0, 0);
			return;
		}
		if (!permits.tryAcquire()) {
			pendingOpens.remove(key);
			sendFrame(peerEndpointId, streamId, P2pRelayProtocol.TYPE_REJECT, null, 0, 0);
			return;
		}
		try {
			workers.execute(new Runnable() {
				@Override
				public void run() {
					openLocalStream(key);
				}
			});
		} catch (RejectedExecutionException e) {
			pendingOpens.remove(key);
			permits.release();
			sendFrame(peerEndpointId, streamId, P2pRelayProtocol.TYPE_REJECT, null, 0, 0);
		}
	}

	private void openLocalStream(PeerStreamKey key) {
		Socket local = new Socket();
		RelayStream stream = null;
		boolean registered = false;
		try {
			if (closed.get()) throw new IOException("session closed");
			local.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), localPort),
					P2pConstants.HANDSHAKE_TIMEOUT_MS);
			local.setTcpNoDelay(true);
			stream = new RelayStream(local, key.streamId, key.peer, sink);
			if (closed.get()) throw new IOException("session closed");
			streams.put(key, stream);
			registered = true;
			pendingOpens.remove(key);
			if (!sendFrame(key.peer, key.streamId, P2pRelayProtocol.TYPE_OPEN_OK, null, 0, 0)) {
				throw new IOException("relay unavailable");
			}
			stream.start();
		} catch (IOException | RuntimeException e) {
			pendingOpens.remove(key);
			if (registered) {
				if (streams.remove(key, stream)) permits.release();
				if (stream != null) stream.closeLocal();
			} else {
				permits.release();
				P2pUtil.closeQuietly(local);
			}
			sendFrame(key.peer, key.streamId, P2pRelayProtocol.TYPE_REJECT, null, 0, 0);
		}
	}

	private boolean sendFrame(byte[] peerEndpointId, int streamId, int type, byte[] payload, int offset, int length) {
		IrohRelayClient relayClient = client;
		if (relayClient == null || !relayClient.isReady()) return false;
		byte[] frame = P2pRelayProtocol.encode(token, streamId, type, payload, offset, length);
		return relayClient.sendDatagram(peerEndpointId, frame);
	}

	private void closeStreams() {
		for (RelayStream stream : streams.values()) {
			if (stream != null) stream.closeLocal();
		}
		streams.clear();
		pendingOpens.clear();
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true)) return;
		reconnectScheduled.set(true);
		P2pUtil.closeQuietly(client);
		closeStreams();
		workers.shutdownNow();
		readyLatch.countDown();
	}
}
