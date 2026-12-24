package cn.garymb.ygomobile.game.p2p;

import android.util.Log;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 主机侧 P2P 会话：在随机端口监听加入方的隧道连接，校验 16 字节房间口令后连到本机决斗服务
 * （127.0.0.1:localPort）并双向透传；同时维护路由器端口映射的租期续订。
 */
final class P2pHostSession implements Closeable {
	private static final String TAG = "YgoP2p";

	private final ServerSocket server;
	private final byte[] token;
	private final int localPort;
	private final PortMapping mapping;
	private final P2pHostRelaySession relay;
	private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
	private final Semaphore permits = new Semaphore(P2pConstants.MAX_CONNECTIONS);
	private final ExecutorService workers = Executors.newCachedThreadPool(P2pUtil.daemonFactory("YgoP2pHost"));
	private final ScheduledExecutorService renewer = Executors.newSingleThreadScheduledExecutor(P2pUtil.daemonFactory("YgoP2pRenew"));
	private volatile boolean closed;
	private Thread acceptThread;

	P2pHostSession(ServerSocket server, byte[] token, int localPort, PortMapping mapping,
			P2pHostRelaySession relay) {
		this.server = server;
		this.token = token.clone();
		this.localPort = localPort;
		this.mapping = mapping;
		this.relay = relay;
	}

	boolean hasPortMapping() {
		return mapping != null;
	}

	boolean hasRelay() {
		return relay != null;
	}

	void start() {
		if (closed) return;
		if (mapping != null) {
			long interval = mapping.renewIntervalMs();
			try {
				renewer.scheduleWithFixedDelay(() -> {
					if (closed) return;
					if (!mapping.renew()) Log.w(TAG, "P2P port mapping renewal failed");
				}, interval, interval, TimeUnit.MILLISECONDS);
			} catch (RejectedExecutionException e) {
				return; // 会话在启动过程中已被关闭
			}
		}
		if (closed) return;
		acceptThread = new Thread(this::acceptLoop, "YgoP2pHostAccept");
		acceptThread.setDaemon(true);
		acceptThread.start();
	}

	private void acceptLoop() {
		while (!closed) {
			Socket incoming;
			try {
				incoming = server.accept();
			} catch (IOException e) {
				if (!closed) Log.w(TAG, "P2P host accept failed", e);
				break;
			}
			if (closed) {
				P2pUtil.closeQuietly(incoming);
				break;
			}
			if (!permits.tryAcquire()) {
				P2pUtil.closeQuietly(incoming);
				continue;
			}
			sockets.add(incoming);
			try {
				workers.execute(() -> serve(incoming));
			} catch (RejectedExecutionException e) {
				sockets.remove(incoming);
				permits.release();
				P2pUtil.closeQuietly(incoming);
			}
		}
	}

	private void serve(Socket incoming) {
		Socket local = null;
		try {
			incoming.setTcpNoDelay(true);
			incoming.setSoTimeout(P2pConstants.HANDSHAKE_TIMEOUT_MS);
			InputStream input = incoming.getInputStream();
			OutputStream output = incoming.getOutputStream();
			byte[] supplied;
			try {
				supplied = P2pTunnel.readExactly(input, P2pConstants.TOKEN_LENGTH);
			} catch (IOException e) {
				return;
			}
			if (!MessageDigest.isEqual(supplied, token)) {
				try {
					output.write(0);
					output.flush();
				} catch (IOException ignored) {
				}
				Log.w(TAG, "P2P host rejected a connection with an invalid room credential");
				return;
			}
			local = new Socket();
			sockets.add(local);
			try {
				local.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), localPort),
						P2pConstants.HANDSHAKE_TIMEOUT_MS);
			} catch (IOException e) {
				sockets.remove(local);
				P2pUtil.closeQuietly(local);
				local = null;
				try {
					output.write(0);
					output.flush();
				} catch (IOException ignored) {
				}
				Log.w(TAG, "P2P host could not reach local duel server on port " + localPort, e);
				return;
			}
			local.setTcpNoDelay(true);
			incoming.setSoTimeout(0);
			output.write(1);
			output.flush();
			P2pTunnel.forward(incoming, local);
		} catch (IOException | RuntimeException e) {
			if (!closed) Log.w(TAG, "P2P host connection failed", e);
		} finally {
			if (local != null) {
				sockets.remove(local);
				P2pUtil.closeQuietly(local);
			}
			sockets.remove(incoming);
			P2pUtil.closeQuietly(incoming);
			permits.release();
		}
	}

	@Override
	public synchronized void close() {
		if (closed) return;
		closed = true;
		P2pUtil.closeQuietly(server);
		P2pUtil.closeQuietly(relay);
		for (Socket socket : sockets) {
			P2pUtil.closeQuietly(socket);
		}
		sockets.clear();
		workers.shutdownNow();
		renewer.shutdownNow();
		if (acceptThread != null) acceptThread.interrupt();
		if (mapping != null) {
			// 删除映射要走网络请求，放到后台线程，避免阻塞调用方（可能是 UI 线程）
			Thread cleanup = new Thread(mapping::close, "YgoP2pUnmap");
			cleanup.setDaemon(true);
			cleanup.start();
		}
	}
}
