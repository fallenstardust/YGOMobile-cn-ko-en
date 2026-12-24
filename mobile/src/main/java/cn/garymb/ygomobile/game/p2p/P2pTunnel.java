package cn.garymb.ygomobile.game.p2p;

import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * 一条已完成口令握手的 P2P 隧道连接。
 * <p>握手协议：加入方连接主机监听端口后发送 16 字节房间口令；主机校验通过并连上本地决斗服务后
 * 回 1 字节 {@code 0x01}（失败回 {@code 0x00} 并关闭），随后双向透传原始字节流。
 * 每个本地 TCP 连接都对应一条独立隧道连接。
 */
final class P2pTunnel {
	private static final String TAG = "YgoP2p";

	final Socket socket;

	P2pTunnel(Socket socket) {
		this.socket = socket;
	}

	/**
	 * 并行尝试凭证里的全部候选地址，取最先完成握手的连接；失败方在产生胜者后立即关闭。
	 *
	 * @param timeoutMessage 整体超时（到 deadline）时抛出的错误文案
	 */
	static P2pTunnel connect(final P2pTicket ticket, final long deadlineNanos, final BooleanSupplier cancelled,
			final String timeoutMessage) throws P2pException {
		final List<P2pCandidate> candidates = new ArrayList<>();
		final boolean ipv6Available = P2pNetwork.hasIpv6Route();
		boolean hasPublicV4 = false;
		for (P2pCandidate candidate : ticket.candidates) {
			if (candidate.kind == P2pCandidate.KIND_PUBLIC_V4) hasPublicV4 = true;
			if (candidate.isIpv6() && !ipv6Available) continue;
			candidates.add(candidate);
		}
		if (candidates.isEmpty()) {
			throw new P2pException("P2P connection failed: host only provides IPv6 addresses but this network has no IPv6");
		}
		final boolean noPublicV4Hint = !hasPublicV4;
		final Object lock = new Object();
		final AtomicReference<P2pTunnel> winner = new AtomicReference<>();
		final String[] failures = new String[candidates.size()];
		final Set<Socket> pending = ConcurrentHashMap.newKeySet();
		final AtomicInteger remaining = new AtomicInteger(candidates.size());

		for (int candidateIndex = 0; candidateIndex < candidates.size(); candidateIndex++) {
			final P2pCandidate candidate = candidates.get(candidateIndex);
			final int failureIndex = candidateIndex;
			Thread attempt = new Thread(() -> {
				Socket socket = new Socket();
				boolean keep = false;
				try {
					if (winner.get() != null || cancelled.getAsBoolean()) return;
					pending.add(socket);
					if (winner.get() != null || cancelled.getAsBoolean()) return;
					long left = P2pUtil.remainingMillis(deadlineNanos);
					if (left <= 0) throw new SocketTimeoutException("P2P connect timed out");
					int connectTimeout = (int) Math.min(left, P2pConstants.CANDIDATE_CONNECT_TIMEOUT_MS);
					socket.connect(new InetSocketAddress(candidate.address, candidate.port), connectTimeout);
					left = P2pUtil.remainingMillis(deadlineNanos);
					if (left <= 0) throw new SocketTimeoutException("P2P connect timed out");
					if (winner.get() != null || cancelled.getAsBoolean()) return;
					int handshakeTimeout = (int) Math.min(left, P2pConstants.HANDSHAKE_TIMEOUT_MS);
					handshakeClient(socket, ticket.token, handshakeTimeout);
					if (cancelled.getAsBoolean()) return;
					P2pTunnel tunnel = new P2pTunnel(socket);
					if (winner.compareAndSet(null, tunnel)) {
						keep = true;
						pending.remove(socket);
					}
				} catch (SocketTimeoutException e) {
					failures[failureIndex] = "timeout";
				} catch (Exception e) {
					failures[failureIndex] = briefError(e);
					Log.w(TAG, "P2P candidate " + describeCandidate(candidate) + " failed", e);
				} finally {
					pending.remove(socket);
					if (!keep) P2pUtil.closeQuietly(socket);
					synchronized (lock) {
						remaining.decrementAndGet();
						lock.notifyAll();
					}
				}
			}, "YgoP2pConnect");
			attempt.setDaemon(true);
			attempt.start();
		}

		synchronized (lock) {
			while (true) {
				P2pTunnel tunnel = winner.get();
				if (cancelled.getAsBoolean()) {
					// 取消优先于胜者：并发的胜者连接也要关闭，避免泄漏
					if (tunnel != null) P2pUtil.closeQuietly(tunnel.socket);
					abort(pending);
					throw new P2pException("P2P operation cancelled");
				}
				if (tunnel != null) {
					// 先从待中止集合移除胜者连接，避免并发轮询时把胜者 socket 误关
					pending.remove(tunnel.socket);
					abort(pending);
					return tunnel;
				}
				if (remaining.get() <= 0) {
					abort(pending);
					String message = connectionFailureMessage(candidates, failures);
					if (hasUnreachableSameSubnetLan(candidates, failures)) {
						message += " (LAN candidate is in the same subnet but unreachable at link layer: check AP isolation or same-subnet conflict between different routers)";
					} else if (noPublicV4Hint) {
						message += " (host has no public IPv4 candidate; same LAN or IPv6 is required)";
					}
					throw new P2pException(message);
				}
				long left = P2pUtil.remainingMillis(deadlineNanos);
				if (left <= 0) {
					abort(pending);
					throw new P2pException(timeoutMessage);
				}
				try {
					lock.wait(Math.min(left, 100L));
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					abort(pending);
					throw new P2pException("P2P operation cancelled");
				}
			}
		}
	}

	private static String describeCandidate(P2pCandidate candidate) {
		String address = candidate.address.getHostAddress() + ":" + candidate.port;
		switch (candidate.kind) {
			case P2pCandidate.KIND_LAN_V4:
				return "LAN " + address;
			case P2pCandidate.KIND_PUBLIC_V4:
				return "WAN " + address;
			case P2pCandidate.KIND_IPV6:
				return "IPv6 " + address;
			case P2pCandidate.KIND_LOOPBACK_V4:
				return "loopback " + address;
			default:
				return address;
		}
	}

	private static String briefError(Exception error) {
		String message = error.getMessage();
		if (message == null || message.isEmpty()) return error.getClass().getSimpleName();
		String lower = message.toLowerCase(Locale.US);
		if (lower.contains("network is unreachable") || lower.contains("enetunreach")
				|| lower.contains("no route to host") || lower.contains("ehostunreach")) {
			return "no route";
		}
		if (lower.contains("connection refused") || lower.contains("econnrefused")) return "refused";
		if (lower.contains("timed out")) return "timeout";
		if (message.contains("rejected")) return "rejected";
		return message;
	}

	private static boolean hasUnreachableSameSubnetLan(List<P2pCandidate> candidates, String[] failures) {
		for (int i = 0; i < candidates.size(); i++) {
			P2pCandidate candidate = candidates.get(i);
			if (candidate.kind != P2pCandidate.KIND_LAN_V4) continue;
			String failure = failures[i];
			if (failure == null) continue;
			if (!"no route".equals(failure) && !"timeout".equals(failure)) continue;
			if (P2pNetwork.sharesLocalIpv4Subnet(candidate.address)) return true;
		}
		return false;
	}

	private static String connectionFailureMessage(List<P2pCandidate> candidates, String[] failures) {
		StringBuilder builder = new StringBuilder("P2P connection failed:");
		int shown = 0;
		for (int i = 0; i < candidates.size() && shown < 3; i++, shown++) {
			if (shown > 0) builder.append(';');
			builder.append(' ').append(describeCandidate(candidates.get(i))).append(' ')
					.append(failures[i] != null ? failures[i] : "failed");
		}
		if (candidates.size() > shown) builder.append("; ...");
		return builder.toString();
	}

	private static void handshakeClient(Socket socket, byte[] token, int timeoutMs) throws IOException {
		socket.setTcpNoDelay(true);
		socket.setSoTimeout(Math.max(1, timeoutMs));
		OutputStream out = socket.getOutputStream();
		out.write(token);
		out.flush();
		int accepted = socket.getInputStream().read();
		if (accepted != 1) throw new IOException("P2P room rejected the connection");
		socket.setSoTimeout(0);
	}

	static byte[] readExactly(InputStream input, int length) throws IOException {
		byte[] buffer = new byte[length];
		int offset = 0;
		while (offset < length) {
			int read = input.read(buffer, offset, length - offset);
			if (read < 0) throw new IOException("P2P handshake closed early");
			offset += read;
		}
		return buffer;
	}

	/** 双向透传两条 TCP 连接，直到两个方向都结束或任一出错；返回前关闭两条连接。 */
	static void forward(Socket first, Socket second) {
		Thread upstream = new Thread(() -> pipe(first, second), "YgoP2pPipe");
		Thread downstream = new Thread(() -> pipe(second, first), "YgoP2pPipe");
		upstream.setDaemon(true);
		downstream.setDaemon(true);
		upstream.start();
		downstream.start();
		try {
			upstream.join();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		try {
			downstream.join();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		P2pUtil.closeQuietly(first);
		P2pUtil.closeQuietly(second);
	}

	private static void pipe(Socket from, Socket to) {
		byte[] buffer = new byte[P2pConstants.COPY_BUFFER_SIZE];
		try {
			InputStream input = from.getInputStream();
			OutputStream output = to.getOutputStream();
			int read;
			while ((read = input.read(buffer)) != -1) {
				output.write(buffer, 0, read);
			}
			try {
				to.shutdownOutput();
			} catch (IOException ignored) {
			}
		} catch (IOException e) {
			// 任一侧异常/被关闭时同时关闭两端，让另一个方向的拷贝线程立即退出
			P2pUtil.closeQuietly(from);
			P2pUtil.closeQuietly(to);
		}
	}

	private static void abort(Set<Socket> sockets) {
		for (Socket socket : sockets) {
			P2pUtil.closeQuietly(socket);
		}
	}
}
