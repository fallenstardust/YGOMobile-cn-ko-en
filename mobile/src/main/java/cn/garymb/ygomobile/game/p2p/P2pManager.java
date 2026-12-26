package cn.garymb.ygomobile.game.p2p;

import android.util.Log;

import java.io.IOException;
import java.net.URI;
import java.util.Collections;

import cn.garymb.iroh.SecretKey;
import cn.garymb.iroh.Ygopro3P2P;

/**
 * 纯 Java 的 P2P 会话管理：
 * <ul>
 *   <li>{@link #host(int)}：启动主机，返回 {@code p2p://} 房间码；</li>
 *   <li>{@link #join(String)}：解析房间码并建立隧道，返回本地转发地址
 *       {@code 127.0.0.1:port}；</li>
 *   <li>{@link #stop()}：取消进行中的操作并关闭当前会话。</li>
 * </ul>
 */
public final class P2pManager {
	private static final String TAG = "YgoP2p";
	private static final URI RELAY = URI.create("https://p2p.ygopro3.cn");
	private static final Object LOCK = new Object();
	private static long generation;
	private static AutoCloseable current;

	private P2pManager() {}

	/**
	 * 启动 P2P 主机，返回与 YGOPro3 兼容的房间码。{@code Host} 会在每个加入方连线时连接
	 * 本机 {@code 127.0.0.1:localPort} 上的决斗服务。
	 */
	public static String host(int localPort) throws P2pException {
		long myGeneration = beginOperation();
		Ygopro3P2P.Host host = null;
		boolean installed = false;
		try {
			host = Ygopro3P2P.host(SecretKey.generate(), Collections.singletonList(RELAY), localPort);
			synchronized (LOCK) {
				if (generation == myGeneration) {
					current = host;
					installed = true;
				}
			}
			if (!installed) throw new P2pException("P2P operation cancelled");
			Log.i(TAG, "YGOPro3 P2P host ready, room code length=" + host.roomCode().length());
			return host.roomCode();
		}
		catch (IOException | IllegalArgumentException e) {
			Log.w(TAG, "YGOPro3 P2P host failed", e);
			throw new P2pException(message(e), e);
		}
		finally {
			if (host != null && !installed) closeAsync(host);
		}
	}

	/**
	 * 加入 YGOPro3 房间。返回的本地地址已建立好第一条隧道，决斗客户端可直接连接；
	 * 后续本地连接会由库自动新建 QUIC 连接并重新校验房间口令。
	 */
	public static String join(String roomCode) throws P2pException {
		long myGeneration = beginOperation();
		Ygopro3P2P.Join join = null;
		boolean installed = false;
		try {
			join = Ygopro3P2P.join(roomCode);
			synchronized (LOCK) {
				if (generation == myGeneration) {
					current = join;
					installed = true;
				}
			}
			if (!installed) throw new P2pException("P2P operation cancelled");
			String address = join.localAddressString();
			Log.i(TAG, "YGOPro3 P2P join ready at " + address);
			return address;
		}
		catch (IOException | IllegalArgumentException e) {
			Log.w(TAG, "YGOPro3 P2P join failed", e);
			throw new P2pException(message(e), e);
		}
		finally {
			if (join != null && !installed) closeAsync(join);
		}
	}

	/** 取消进行中的 host/join 并关闭当前会话（不阻塞调用方）。 */
	public static void stop() {
		AutoCloseable previous;
		synchronized (LOCK) {
			generation++;
			previous = current;
			current = null;
		}
		closeAsync(previous);
	}

	/** 开启新操作：递增取消代数并关闭遗留会话。 */
	private static long beginOperation() {
		AutoCloseable previous;
		long myGeneration;
		synchronized (LOCK) {
			myGeneration = ++generation;
			previous = current;
			current = null;
		}
		closeAsync(previous);
		return myGeneration;
	}

	private static void closeAsync(AutoCloseable closeable) {
		if (closeable == null) return;
		Thread cleanup = new Thread(() -> {
			try {
				closeable.close();
			}
			catch (Exception e) {
				Log.w(TAG, "Failed to close P2P session", e);
			}
		}, "YgoP2pClose");
		cleanup.setDaemon(true);
		cleanup.start();
	}

	private static String message(Throwable e) {
		String message = e.getMessage();
		return message == null || message.isEmpty() ? "P2P operation failed" : message;
	}
}
