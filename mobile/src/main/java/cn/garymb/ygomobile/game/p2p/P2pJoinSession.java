package cn.garymb.ygomobile.game.p2p;

import android.util.Log;

import java.io.Closeable;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 加入方 P2P 会话：在 127.0.0.1 随机端口开本地监听，供本机决斗客户端连接；
 * 每个本地连接对应一条通往主机的隧道连接（首个连接复用 join 阶段建立的隧道）。
 */
final class P2pJoinSession implements Closeable {
	private static final String TAG = "YgoP2p";

	private final ServerSocket listener;
	private final P2pTicket ticket;
	private final AtomicReference<P2pTunnel> first;
	private final P2pJoinRelaySession relay;
	private final String localAddress;
	private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
	private final Semaphore permits = new Semaphore(P2pConstants.MAX_CONNECTIONS);
	private final ExecutorService workers = Executors.newCachedThreadPool(P2pUtil.daemonFactory("YgoP2pJoin"));
	private volatile boolean closed;
	private Thread acceptThread;

	P2pJoinSession(ServerSocket listener, P2pTicket ticket, P2pTunnel first) {
		this.listener = listener;
		this.ticket = ticket;
		this.first = new AtomicReference<>(first);
		this.relay = null;
		this.localAddress = listener.getInetAddress().getHostAddress() + ":" + listener.getLocalPort();
	}

	P2pJoinSession(ServerSocket listener, P2pTicket ticket, P2pJoinRelaySession relay) {
		this.listener = listener;
		this.ticket = ticket;
		this.first = new AtomicReference<>(null);
		this.relay = relay;
		this.localAddress = listener.getInetAddress().getHostAddress() + ":" + listener.getLocalPort();
	}

	String localAddress() {
		return localAddress;
	}

	void start() {
		if (closed) return;
		acceptThread = new Thread(this::acceptLoop, "YgoP2pJoinAccept");
		acceptThread.setDaemon(true);
		acceptThread.start();
	}

	private void acceptLoop() {
		boolean waitingFirst = true;
		while (!closed) {
			Socket local;
			try {
				// 对齐原实现：首个本地连接需在 60 秒内接入，否则结束会话
				listener.setSoTimeout(waitingFirst ? P2pConstants.LOCAL_CONNECT_TIMEOUT_MS : 0);
				local = listener.accept();
				waitingFirst = false;
			} catch (SocketTimeoutException e) {
				if (!closed) {
					Log.w(TAG, "P2P join: no local client connected within "
							+ (P2pConstants.LOCAL_CONNECT_TIMEOUT_MS / 1000) + " seconds");
				}
				break;
			} catch (IOException e) {
				if (!closed) Log.w(TAG, "P2P join listener failed", e);
				break;
			}
			if (closed) {
				P2pUtil.closeQuietly(local);
				break;
			}
			if (!permits.tryAcquire()) {
				P2pUtil.closeQuietly(local);
				continue;
			}
			sockets.add(local);
			try {
				workers.execute(() -> serveLocal(local));
			} catch (RejectedExecutionException e) {
				sockets.remove(local);
				permits.release();
				P2pUtil.closeQuietly(local);
			}
		}
		if (!closed) close();
	}

	private void serveLocal(Socket local) {
		if (relay != null) {
			boolean handedOff = false;
			try {
				local.setTcpNoDelay(true);
				if (!closed && relay.openStream(local, P2pConstants.JOIN_TIMEOUT_MS)) {
					sockets.remove(local);
					handedOff = true;
					return;
				}
				if (!closed) Log.w(TAG, "P2P relay stream could not be opened");
			} catch (IOException | RuntimeException e) {
				if (!closed) Log.w(TAG, "P2P relay connection failed: " + e.getMessage());
			} finally {
				if (!handedOff) {
					sockets.remove(local);
					P2pUtil.closeQuietly(local);
				}
				permits.release();
			}
			return;
		}
		P2pTunnel tunnel = null;
		try {
			local.setTcpNoDelay(true);
			tunnel = first.getAndSet(null);
			if (tunnel == null) {
				tunnel = P2pTunnel.connect(ticket, P2pUtil.deadlineAfterMillis(P2pConstants.JOIN_TIMEOUT_MS),
						() -> closed,
						"P2P connection and room handshake timed out (" + (P2pConstants.JOIN_TIMEOUT_MS / 1000)
								+ " seconds)");
			}
			if (closed) return;
			Socket tunnelSocket = tunnel.socket;
			sockets.add(tunnelSocket);
			P2pTunnel.forward(tunnelSocket, local);
		} catch (P2pException | IOException | RuntimeException e) {
			if (!closed) Log.w(TAG, "P2P join connection failed: " + e.getMessage());
		} finally {
			if (tunnel != null) {
				sockets.remove(tunnel.socket);
				P2pUtil.closeQuietly(tunnel.socket);
			}
			sockets.remove(local);
			P2pUtil.closeQuietly(local);
			permits.release();
		}
	}

	@Override
	public synchronized void close() {
		if (closed) return;
		closed = true;
		P2pUtil.closeQuietly(listener);
		for (Socket socket : sockets) {
			P2pUtil.closeQuietly(socket);
		}
		sockets.clear();
		P2pUtil.closeQuietly(relay);
		P2pTunnel reserved = first.getAndSet(null);
		if (reserved != null) P2pUtil.closeQuietly(reserved.socket);
		workers.shutdownNow();
		if (acceptThread != null) acceptThread.interrupt();
	}
}
