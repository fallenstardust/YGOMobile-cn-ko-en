package cn.garymb.ygomobile.game.p2p;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一条中继流：在本地 Socket 与中继 DATA/FIN/CLOSE 帧之间双向转发。
 */
final class RelayStream {
	interface Sink {
		void sendStreamFrame(byte[] peerEndpointId, int streamId, int type, byte[] payload, int offset, int length);

		void onStreamClosed(RelayStream stream);
	}

	private static final Object FIN_MARK = new Object();
	private static final Object CLOSE_MARK = new Object();
	private static final int INBOUND_QUEUE_CAPACITY = 256;

	final int streamId;
	final byte[] peerEndpointId;
	private final Socket socket;
	private final Sink sink;
	private final BlockingQueue<Object> inbound = new LinkedBlockingQueue<>(INBOUND_QUEUE_CAPACITY);
	private final AtomicBoolean closed = new AtomicBoolean();
	private final AtomicBoolean closeSent = new AtomicBoolean();
	private final AtomicBoolean readerDone = new AtomicBoolean();
	private final AtomicBoolean writerDone = new AtomicBoolean();
	private Thread readerThread;
	private Thread writerThread;

	RelayStream(Socket socket, int streamId, byte[] peerEndpointId, Sink sink) {
		this.socket = socket;
		this.streamId = streamId;
		this.peerEndpointId = peerEndpointId.clone();
		this.sink = sink;
	}

	void start() {
		readerThread = new Thread(this::readLoop, "YgoP2pRelayStreamRead-" + streamId);
		readerThread.setDaemon(true);
		writerThread = new Thread(this::writeLoop, "YgoP2pRelayStreamWrite-" + streamId);
		writerThread.setDaemon(true);
		readerThread.start();
		writerThread.start();
	}

	void onData(byte[] data) {
		if (closed.get()) return;
		if (!inbound.offer(data)) {
			fail("relay stream queue full");
		}
	}

	void onFin() {
		if (closed.get()) return;
		if (!inbound.offer(FIN_MARK)) {
			fail("relay stream queue full");
		}
	}

	/** 收到对端 CLOSE 帧：不再回发 CLOSE，直接释放本地资源并通知所属会话。 */
	void onRemoteClose() {
		abort(true, false);
	}

	/** 所属会话关闭时直接释放本地 Socket，不发送任何帧。 */
	void closeLocal() {
		abort(false, false);
	}

	private void readLoop() {
		byte[] buffer = new byte[P2pRelayProtocol.MAX_DATA_CHUNK];
		try {
			InputStream in = socket.getInputStream();
			int read;
			while (!closed.get() && (read = in.read(buffer)) != -1) {
				if (read > 0) {
					sink.sendStreamFrame(peerEndpointId, streamId, P2pRelayProtocol.TYPE_DATA, buffer, 0, read);
				}
			}
			if (!closed.get()) {
				readerDone.set(true);
				sink.sendStreamFrame(peerEndpointId, streamId, P2pRelayProtocol.TYPE_FIN, null, 0, 0);
				finishIfDone();
			}
		} catch (IOException e) {
			fail("relay stream read failed");
		} catch (RuntimeException e) {
			fail("relay stream read error");
		}
	}

	private void writeLoop() {
		try {
			OutputStream out = socket.getOutputStream();
			while (!closed.get()) {
				Object item = inbound.take();
				if (item == CLOSE_MARK) {
					abort(false, false);
					return;
				}
				if (item == FIN_MARK) {
					writerDone.set(true);
					try {
						socket.shutdownOutput();
					} catch (IOException ignored) {
					}
					finishIfDone();
					return;
				}
				byte[] data = (byte[]) item;
				out.write(data);
			}
		} catch (IOException e) {
			fail("relay stream write failed");
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			fail("relay stream interrupted");
		} catch (RuntimeException e) {
			fail("relay stream write error");
		}
	}

	private void finishIfDone() {
		if (readerDone.get() && writerDone.get()) {
			abort(true, false);
		}
	}

	private void fail(String reason) {
		if (!closed.compareAndSet(false, true)) return;
		if (closeSent.compareAndSet(false, true)) {
			sink.sendStreamFrame(peerEndpointId, streamId, P2pRelayProtocol.TYPE_CLOSE, null, 0, 0);
		}
		cleanup(true);
	}

	private void abort(boolean notifyOwner, boolean sendClose) {
		if (!closed.compareAndSet(false, true)) return;
		if (sendClose && closeSent.compareAndSet(false, true)) {
			sink.sendStreamFrame(peerEndpointId, streamId, P2pRelayProtocol.TYPE_CLOSE, null, 0, 0);
		}
		cleanup(notifyOwner);
	}

	private void cleanup(boolean notifyOwner) {
		inbound.offer(CLOSE_MARK);
		P2pUtil.closeQuietly(socket);
		if (readerThread != null) readerThread.interrupt();
		if (writerThread != null) writerThread.interrupt();
		if (notifyOwner) sink.onStreamClosed(this);
	}
}
