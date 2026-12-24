package cn.garymb.ygomobile.game.p2p;

import java.io.Closeable;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * 加入侧跨网中继会话：连接 iroh relay，与主机完成 HELLO/HELLO_ACK 鉴权后，
 * 为每个本地 TCP 连接打开一条中继流。
 */
final class P2pJoinRelaySession implements Closeable {
	private static final class PendingOpen {
		final CountDownLatch latch = new CountDownLatch(1);
		volatile boolean accepted;
	}

	private final byte[] token;
	private final byte[] hostEndpointId;
	private final String relayUrl;
	private final byte[] seed = new byte[32];
	private final IrohRelayClient client;
	private final CountDownLatch readyLatch = new CountDownLatch(1);
	private final AtomicBoolean closed = new AtomicBoolean();
	private final Object helloSync = new Object();
	private boolean helloAcked;
	private boolean helloRejected;
	private volatile String lastError;
	private final Map<Integer, RelayStream> streams = new ConcurrentHashMap<>();
	private final Map<Integer, PendingOpen> pendingOpens = new ConcurrentHashMap<>();
	private final Semaphore permits = new Semaphore(P2pConstants.MAX_CONNECTIONS);
	private final AtomicInteger nextStreamId = new AtomicInteger();
	private final RelayStream.Sink sink = new RelayStream.Sink() {
		@Override
		public void sendStreamFrame(byte[] peerEndpointId, int streamId, int type, byte[] payload, int offset, int length) {
			sendFrame(streamId, type, payload, offset, length);
		}

		@Override
		public void onStreamClosed(RelayStream stream) {
			if (streams.remove(stream.streamId, stream)) {
				permits.release();
			}
		}
	};
	private final IrohRelayClient.Listener relayListener = new IrohRelayClient.Listener() {
		@Override
		public void onReady(IrohRelayClient relayClient) {
			if (relayClient != client) return;
			readyLatch.countDown();
		}

		@Override
		public void onDatagram(IrohRelayClient relayClient, byte[] sourceEndpointId, byte[] payload) {
			if (relayClient != client) return;
			handleDatagram(sourceEndpointId, payload);
		}

		@Override
		public void onPeerGone(IrohRelayClient relayClient, byte[] endpointId) {
			if (relayClient != client) return;
			if (closed.get() || !P2pRelayProtocol.sameEndpoint(endpointId, hostEndpointId)) return;
			closeStreams();
			rejectPendingOpens();
		}

		@Override
		public void onClosed(IrohRelayClient relayClient, String reason) {
			if (relayClient != client) return;
			if (!closed.get()) lastError = reason;
			shutdownInternal();
		}
	};

	P2pJoinRelaySession(byte[] token, byte[] hostEndpointId, String relayUrl) {
		this.token = token.clone();
		this.hostEndpointId = hostEndpointId.clone();
		this.relayUrl = relayUrl;
		new SecureRandom().nextBytes(seed);
		this.client = new IrohRelayClient(relayUrl, seed, relayListener);
		client.connect();
	}

	String relayUrl() {
		return relayUrl;
	}

	String lastError() {
		return lastError;
	}

	boolean connectAndHello(long timeoutMillis, BooleanSupplier cancelled) {
		long deadline = P2pUtil.deadlineAfterMillis(timeoutMillis);
		if (!awaitReady(deadline, cancelled)) {
			if (lastError == null && !closed.get() && !cancelled.getAsBoolean()) {
				lastError = "relay connection timed out";
			}
			return false;
		}
		while (true) {
			if (closed.get() || cancelled.getAsBoolean()) return false;
			long remaining = P2pUtil.remainingMillis(deadline);
			if (remaining <= 0) {
				if (lastError == null) lastError = "relay handshake timed out";
				return false;
			}
			sendFrame(0, P2pRelayProtocol.TYPE_HELLO, null, 0, 0);
			synchronized (helloSync) {
				long retryDeadline = System.nanoTime() + Math.min(remaining, 800) * 1_000_000L;
				while (!helloAcked && !helloRejected && !closed.get() && !cancelled.getAsBoolean()) {
					long wait = Math.min(P2pUtil.remainingMillis(deadline), P2pUtil.remainingMillis(retryDeadline));
					if (wait <= 0) break;
					try {
						helloSync.wait(Math.min(wait, 100));
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						return false;
					}
				}
				if (helloAcked) return !closed.get();
				if (helloRejected && lastError == null) lastError = "relay handshake was rejected";
			}
		}
	}

	private boolean awaitReady(long deadline, BooleanSupplier cancelled) {
		while (true) {
			if (client.isReady()) return true;
			if (closed.get() || cancelled.getAsBoolean()) return false;
			long remaining = P2pUtil.remainingMillis(deadline);
			if (remaining <= 0) return false;
			try {
				if (readyLatch.await(Math.min(remaining, 100), TimeUnit.MILLISECONDS)) {
					return client.isReady();
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
	}

	boolean openStream(Socket local, long timeoutMillis) {
		if (closed.get() || !client.isReady()) return false;
		if (!permits.tryAcquire()) return false;
		int streamId = nextStreamId.incrementAndGet();
		if (streamId <= 0) {
			permits.release();
			return false;
		}
		RelayStream stream = new RelayStream(local, streamId, hostEndpointId, sink);
		PendingOpen pending = new PendingOpen();
		pendingOpens.put(streamId, pending);
		streams.put(streamId, stream);
		if (!sendFrame(streamId, P2pRelayProtocol.TYPE_OPEN, null, 0, 0)) {
			cleanupOpen(streamId, pending, stream);
			return false;
		}
		long deadline = P2pUtil.deadlineAfterMillis(timeoutMillis);
		boolean accepted = false;
		try {
			while (!closed.get()) {
				long remaining = P2pUtil.remainingMillis(deadline);
				if (remaining <= 0) break;
				if (pending.latch.await(Math.min(remaining, 100), TimeUnit.MILLISECONDS)) {
					accepted = pending.accepted && !closed.get();
					break;
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		pendingOpens.remove(streamId, pending);
		if (accepted && streams.get(streamId) == stream && !closed.get()) {
			stream.start();
			return true;
		}
		if (streams.remove(streamId, stream)) {
			permits.release();
			sendFrame(streamId, P2pRelayProtocol.TYPE_CLOSE, null, 0, 0);
		}
		stream.closeLocal();
		return false;
	}

	private void cleanupOpen(int streamId, PendingOpen pending, RelayStream stream) {
		pendingOpens.remove(streamId, pending);
		if (streams.remove(streamId, stream)) {
			permits.release();
		}
		stream.closeLocal();
	}

	private void handleDatagram(byte[] sourceEndpointId, byte[] frame) {
		if (closed.get() || frame == null || frame.length < P2pRelayProtocol.HEADER_LENGTH) return;
		if (!P2pRelayProtocol.sameEndpoint(sourceEndpointId, hostEndpointId)) return;
		if (!P2pRelayProtocol.tokenMatches(token, frame)) return;
		int streamId = P2pRelayProtocol.readStreamId(frame);
		int type = frame[20] & 0xFF;
		int payloadOffset = P2pRelayProtocol.HEADER_LENGTH;
		int payloadLength = frame.length - payloadOffset;
		if (streamId == 0) {
			if (type == P2pRelayProtocol.TYPE_HELLO_ACK || type == P2pRelayProtocol.TYPE_REJECT) {
				synchronized (helloSync) {
					if (type == P2pRelayProtocol.TYPE_HELLO_ACK) helloAcked = true;
					else helloRejected = true;
					helloSync.notifyAll();
				}
			}
			return;
		}
		switch (type) {
			case P2pRelayProtocol.TYPE_OPEN_OK: {
				PendingOpen pending = pendingOpens.get(streamId);
				if (pending != null) {
					pending.accepted = true;
					pending.latch.countDown();
				}
				break;
			}
			case P2pRelayProtocol.TYPE_REJECT: {
				PendingOpen pending = pendingOpens.get(streamId);
				if (pending != null) {
					pending.accepted = false;
					pending.latch.countDown();
				} else {
					RelayStream stream = streams.get(streamId);
					if (stream != null) stream.onRemoteClose();
				}
				break;
			}
			case P2pRelayProtocol.TYPE_DATA: {
				RelayStream stream = streams.get(streamId);
				if (stream != null && payloadLength > 0) {
					stream.onData(Arrays.copyOfRange(frame, payloadOffset, frame.length));
				}
				break;
			}
			case P2pRelayProtocol.TYPE_FIN: {
				RelayStream stream = streams.get(streamId);
				if (stream != null) stream.onFin();
				break;
			}
			case P2pRelayProtocol.TYPE_CLOSE: {
				RelayStream stream = streams.get(streamId);
				if (stream != null) stream.onRemoteClose();
				break;
			}
			default:
				break;
		}
	}

	private boolean sendFrame(int streamId, int type, byte[] payload, int offset, int length) {
		if (closed.get()) return false;
		byte[] frame = P2pRelayProtocol.encode(token, streamId, type, payload, offset, length);
		return client.sendDatagram(hostEndpointId, frame);
	}

	private void rejectPendingOpens() {
		for (PendingOpen pending : pendingOpens.values()) {
			pending.accepted = false;
			pending.latch.countDown();
		}
	}

	private void closeStreams() {
		for (RelayStream stream : streams.values()) {
			if (stream != null) stream.closeLocal();
		}
		streams.clear();
		pendingOpens.clear();
	}

	private void shutdownInternal() {
		if (!closed.compareAndSet(false, true)) return;
		P2pUtil.closeQuietly(client);
		readyLatch.countDown();
		synchronized (helloSync) {
			helloRejected = true;
			helloSync.notifyAll();
		}
		rejectPendingOpens();
		closeStreams();
	}

	@Override
	public void close() {
		shutdownInternal();
	}
}
