package cn.garymb.ygomobile.game.p2p;

import android.util.Log;

import java.io.Closeable;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.UnknownHostException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * 纯 Java 的 P2P 会话管理：
 * <ul>
 *   <li>{@link #host(int)}：开隧道监听端口、做 UPnP/NAT-PMP 端口映射并连接跨网中继，返回 {@code p2p://} 房间码；</li>
 *   <li>{@link #join(String)}：解析房间码，并行尝试主机候选地址直连与跨网中继，返回本地转发地址
 *       {@code 127.0.0.1:port}；</li>
 *   <li>{@link #stop()}：取消进行中的操作并关闭当前会话。</li>
 * </ul>
 */
public final class P2pManager {
	private static final String TAG = "YgoP2p";
	private static final Object LOCK = new Object();
	private static final SecureRandom RANDOM = new SecureRandom();
	private static long generation;
	private static Closeable current;

	private static final class JoinRace {
		P2pTunnel tunnel;
		P2pJoinRelaySession relay;
	}

	private P2pManager() {}

	/**
	 * 以本机 127.0.0.1:localPort 上的决斗服务为后端启动 P2P 主机，返回可分享的房间码。
	 */
	public static String host(int localPort) throws P2pException {
		if (localPort <= 0 || localPort > 65535) throw new P2pException("Invalid local port");
		final long myGeneration = beginOperation();
		ServerSocket server = null;
		PortMapping mapping = null;
		P2pHostRelaySession relay = null;
		try {
			try {
				server = new ServerSocket(0);
			} catch (IOException e) {
				throw new P2pException("Could not open the P2P listening socket: " + e.getMessage(), e);
			}
			int listenPort = server.getLocalPort();
			byte[] token = new byte[P2pConstants.TOKEN_LENGTH];
			RANDOM.nextBytes(token);
			// 中继连接与端口映射并行，缩短建房等待时间
			try {
				relay = new P2pHostRelaySession(localPort, token, P2pConstants.DEFAULT_RELAY_URL);
				relay.connect();
			} catch (RuntimeException e) {
				Log.w(TAG, "P2P relay initialization failed", e);
				String detail = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
				throw new P2pException("Could not initialize the P2P relay: " + detail, e);
			}
			P2pNetwork.Snapshot network = P2pNetwork.snapshot();
			checkCancelled(myGeneration);
			mapping = P2pPortMapper.open(listenPort, network, cancelledSupplier(myGeneration));
			checkCancelled(myGeneration);
			boolean relayReady = false;
			if (relay != null) {
				relayReady = relay.awaitReady(P2pConstants.RELAY_CONNECT_TIMEOUT_MS, cancelledSupplier(myGeneration));
				checkCancelled(myGeneration);
			}
			if (!relayReady && relay != null) {
				String reason = relay.lastError();
				Log.w(TAG, "P2P relay not ready yet"
						+ (reason != null ? " (" + reason + ")" : " (connection timed out)")
						+ "; room code still carries relay info, host will keep reconnecting");
			}
			// 只要中继会话已创建，房间码就始终携带中继信息：即使主机当前尚未连上中继，
			// 后台重连成功后加入方仍可通过同一 EndpointId 完成中继握手，不会静默退化成纯直连房间。
			List<P2pCandidate> candidates = buildCandidates(listenPort, network, mapping);
			P2pTicket ticket = new P2pTicket(token, candidates,
					relay != null ? relay.relayUrl() : null,
					relay != null ? relay.endpointId() : null);
			String roomCode = ticket.encode();

			P2pHostSession session = new P2pHostSession(server, token, localPort, mapping, relay);
			synchronized (LOCK) {
				if (generation != myGeneration) throw new P2pException("P2P operation cancelled");
				current = session;
				server = null;
				mapping = null;
				relay = null;
			}
			session.start();
			checkCancelled(myGeneration);
			Log.i(TAG, "P2P host ready on tunnel port " + listenPort + ", candidates=" + candidates.size()
					+ ", portMapped=" + session.hasPortMapping() + ", relay=" + session.hasRelay());
			return roomCode;
		} finally {
			P2pUtil.closeQuietly(server);
			if (mapping != null) {
				final PortMapping leftover = mapping;
				Thread cleanup = new Thread(leftover::close, "YgoP2pUnmap");
				cleanup.setDaemon(true);
				cleanup.start();
			}
			P2pUtil.closeQuietly(relay);
		}
	}

	/**
	 * 解析房间码并建立到主机的 P2P 隧道，随后在本机 127.0.0.1 随机端口监听，
	 * 返回 {@code 127.0.0.1:port} 供决斗客户端连接。
	 */
	public static String join(String roomCode) throws P2pException {
		final long myGeneration = beginOperation();
		final long deadline = P2pUtil.deadlineAfterMillis(P2pConstants.JOIN_TIMEOUT_MS);
		P2pTicket ticket = P2pTicket.decode(roomCode);
		ServerSocket listener = null;
		P2pTunnel ownedTunnel = null;
		P2pJoinRelaySession ownedRelay = null;
		try {
			checkCancelled(myGeneration);
			try {
				listener = new ServerSocket(0, 50, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
			} catch (IOException e) {
				throw new P2pException("Could not create the local P2P listener: " + e.getMessage(), e);
			}
			checkCancelled(myGeneration);
			String timeoutMessage = "P2P join timed out connecting to the room ("
					+ (P2pConstants.JOIN_TIMEOUT_MS / 1000) + " seconds)";
			BooleanSupplier cancelled = cancelledSupplier(myGeneration);
			if (ticket.hasRelay()) {
				JoinRace race = raceJoin(ticket, deadline, cancelled, timeoutMessage);
				ownedTunnel = race.tunnel;
				ownedRelay = race.relay;
			} else {
				try {
					ownedTunnel = P2pTunnel.connect(ticket, deadline, cancelled, timeoutMessage);
				} catch (P2pException e) {
					String message = e.getMessage();
					if (message != null && message.startsWith("P2P connection failed")) {
						throw new P2pException(message + " (room code has no relay info; ask the host to recreate the room with the current version)", e);
					}
					throw e;
				}
			}
			checkCancelled(myGeneration);
			P2pJoinSession session;
			boolean viaRelay = ownedRelay != null;
			if (viaRelay) {
				session = new P2pJoinSession(listener, ticket, ownedRelay);
			} else {
				session = new P2pJoinSession(listener, ticket, ownedTunnel);
			}
			synchronized (LOCK) {
				if (generation != myGeneration) throw new P2pException("P2P operation cancelled");
				current = session;
				listener = null;
				ownedTunnel = null;
				ownedRelay = null;
			}
			session.start();
			checkCancelled(myGeneration);
			Log.i(TAG, "P2P join ready at " + session.localAddress() + (viaRelay ? " via relay" : " via direct"));
			return session.localAddress();
		} finally {
			if (ownedTunnel != null) P2pUtil.closeQuietly(ownedTunnel.socket);
			P2pUtil.closeQuietly(ownedRelay);
			P2pUtil.closeQuietly(listener);
		}
	}

	private static JoinRace raceJoin(final P2pTicket ticket, final long deadline, final BooleanSupplier cancelled,
			final String timeoutMessage) throws P2pException {
		P2pJoinRelaySession relay;
		try {
			relay = new P2pJoinRelaySession(ticket.token, ticket.relayEndpointId, ticket.relayUrl);
		} catch (RuntimeException e) {
			Log.w(TAG, "P2P relay initialization failed", e);
			JoinRace directOnly = new JoinRace();
			directOnly.tunnel = P2pTunnel.connect(ticket, deadline, cancelled, timeoutMessage);
			return directOnly;
		}
		final P2pJoinRelaySession relaySession = relay;
		final AtomicReference<Object> winner = new AtomicReference<>();
		final AtomicInteger finished = new AtomicInteger(2);
		final Object lock = new Object();
		final P2pException[] directError = new P2pException[1];
		final String[] relayError = new String[1];

		Thread directThread = new Thread(() -> {
			try {
				P2pTunnel tunnel = P2pTunnel.connect(ticket, deadline,
						() -> cancelled.getAsBoolean() || winner.get() instanceof P2pJoinRelaySession,
						timeoutMessage);
				if (!winner.compareAndSet(null, tunnel)) {
					P2pUtil.closeQuietly(tunnel.socket);
				}
			} catch (P2pException e) {
				synchronized (lock) {
					directError[0] = e;
				}
			} catch (RuntimeException e) {
				synchronized (lock) {
					directError[0] = new P2pException(String.valueOf(e.getMessage()), e);
				}
			} finally {
				finished.decrementAndGet();
				synchronized (lock) {
					lock.notifyAll();
				}
			}
		}, "YgoP2pDirectJoin");
		directThread.setDaemon(true);

		Thread relayThread = new Thread(() -> {
			try {
				boolean ok = relaySession.connectAndHello(P2pUtil.remainingMillis(deadline),
						() -> cancelled.getAsBoolean() || winner.get() instanceof P2pTunnel);
				if (ok) {
					winner.compareAndSet(null, relaySession);
				} else {
					synchronized (lock) {
						String reason = relaySession.lastError();
						relayError[0] = reason != null ? reason : "relay handshake failed";
					}
				}
			} catch (RuntimeException e) {
				synchronized (lock) {
					relayError[0] = "relay error: " + e.getMessage();
				}
			} finally {
				if (winner.get() != relaySession) P2pUtil.closeQuietly(relaySession);
				finished.decrementAndGet();
				synchronized (lock) {
					lock.notifyAll();
				}
			}
		}, "YgoP2pRelayJoin");
		relayThread.setDaemon(true);

		directThread.start();
		relayThread.start();

		Object selected = null;
		boolean timedOut = false;
		try {
			synchronized (lock) {
				while (true) {
					if (cancelled.getAsBoolean()) throw new P2pException("P2P operation cancelled");
					Object current = winner.get();
					if (current != null) {
						selected = current;
						break;
					}
					if (finished.get() <= 0) break;
					long remaining = P2pUtil.remainingMillis(deadline);
					if (remaining <= 0) {
						timedOut = true;
						break;
					}
					try {
						lock.wait(Math.min(remaining, 100));
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new P2pException("P2P operation cancelled");
					}
				}
			}
		} finally {
			if (selected == null) {
				// 占位符阻止仍在收尾的线程把资源判为胜者；关闭中继让中继线程尽快退出
				Object displaced = winner.getAndSet(Boolean.FALSE);
				if (displaced instanceof P2pTunnel) {
					P2pUtil.closeQuietly(((P2pTunnel) displaced).socket);
				}
				P2pUtil.closeQuietly(relaySession);
			}
		}
		if (selected == null) {
			P2pException de;
			String re;
			synchronized (lock) {
				de = directError[0];
				re = relayError[0];
			}
			String message = de != null ? de.getMessage()
					: (timedOut ? timeoutMessage : "P2P join failed");
			if (re != null) message += "; relay: " + re;
			throw new P2pException(message);
		}
		JoinRace result = new JoinRace();
		if (selected instanceof P2pTunnel) {
			P2pUtil.closeQuietly(relaySession);
			result.tunnel = (P2pTunnel) selected;
		} else {
			result.relay = (P2pJoinRelaySession) selected;
		}
		return result;
	}

	/** 取消进行中的 host/join 并关闭当前会话（不阻塞调用方）。 */
	public static void stop() {
		Closeable previous;
		synchronized (LOCK) {
			generation++;
			previous = current;
			current = null;
		}
		P2pUtil.closeQuietly(previous);
	}

	/** 开启新操作：递增取消代数（使仍在进行的旧操作失效并清理）并关闭遗留会话。 */
	private static long beginOperation() {
		Closeable previous;
		long myGeneration;
		synchronized (LOCK) {
			myGeneration = ++generation;
			previous = current;
			current = null;
		}
		P2pUtil.closeQuietly(previous);
		return myGeneration;
	}

	private static void checkCancelled(long myGeneration) throws P2pException {
		synchronized (LOCK) {
			if (generation != myGeneration) throw new P2pException("P2P operation cancelled");
		}
	}

	private static BooleanSupplier cancelledSupplier(final long myGeneration) {
		return () -> {
			synchronized (LOCK) {
				return generation != myGeneration;
			}
		};
	}

	private static List<P2pCandidate> buildCandidates(int listenPort, P2pNetwork.Snapshot network, PortMapping mapping) {
		List<P2pCandidate> candidates = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		if (mapping != null && mapping.externalAddress() instanceof Inet4Address && mapping.externalPort() > 0) {
			addCandidate(candidates, seen, P2pCandidate.KIND_PUBLIC_V4, mapping.externalAddress(), mapping.externalPort());
		}
		for (InetAddress address : network.ipv4Lan) {
			addCandidate(candidates, seen, P2pCandidate.KIND_LAN_V4, address, listenPort);
		}
		for (InetAddress address : network.ipv4Public) {
			addCandidate(candidates, seen, P2pCandidate.KIND_PUBLIC_V4, address, listenPort);
		}
		for (InetAddress address : network.ipv6Global) {
			addCandidate(candidates, seen, P2pCandidate.KIND_IPV6, address, listenPort);
		}
		try {
			addCandidate(candidates, seen, P2pCandidate.KIND_LOOPBACK_V4,
					InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), listenPort);
		} catch (UnknownHostException ignored) {
		}
		if (candidates.size() > P2pConstants.MAX_CANDIDATES) {
			return new ArrayList<>(candidates.subList(0, P2pConstants.MAX_CANDIDATES));
		}
		return candidates;
	}

	private static void addCandidate(List<P2pCandidate> candidates, Set<String> seen, int kind,
			InetAddress address, int port) {
		if (address == null || port <= 0 || port > 65535) return;
		if (kind == P2pCandidate.KIND_IPV6 ? !(address instanceof Inet6Address) : !(address instanceof Inet4Address)) {
			return;
		}
		if (kind == P2pCandidate.KIND_PUBLIC_V4 && !P2pNetwork.isPublicIpv4(address)) return;
		if (address.isAnyLocalAddress() || address.isMulticastAddress()) return;
		String key = address.getHostAddress() + ":" + port;
		if (!seen.add(key)) return;
		candidates.add(new P2pCandidate(kind, address, port));
	}
}
