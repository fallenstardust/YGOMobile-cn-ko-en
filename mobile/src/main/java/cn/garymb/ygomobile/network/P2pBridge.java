package cn.garymb.ygomobile.network;

import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.garymb.ygomobile.game.p2p.P2pException;
import cn.garymb.ygomobile.game.p2p.P2pManager;

/** P2P 隧道门面（纯 Java 实现位于 cn.garymb.ygomobile.game.p2p）。房间码内含房间口令，不要公开传播。 */
public final class P2pBridge {
	private static final Handler MAIN = new Handler(Looper.getMainLooper());
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
	private static long generation;
	private static String roomCode;
	private P2pBridge() {}

	public interface Callback {
		void complete(String value, String error);
	}

	public static void join(String code, Callback callback) {
		start(code, false, callback);
	}

	public static void host(Callback callback) {
		start("", true, callback);
	}

	private static synchronized void start(String code, boolean host, Callback callback) {
		final long attempt = ++generation;
		WORKER.execute(() -> {
			String value = null;
			String error = null;
			try {
				if (host && roomCode != null) {
					value = roomCode;
				} else {
					P2pManager.stop();
					roomCode = null;
					value = host ? P2pManager.host(7911) : P2pManager.join(code);
					if (host) roomCode = value;
				}
			} catch (P2pException | RuntimeException e) {
				error = e.getMessage();
				if (error == null || error.isEmpty()) error = "P2P operation failed";
			}
			final String result = value;
			final String failure = error;
			MAIN.post(() -> {
				synchronized (P2pBridge.class) {
					if (attempt != generation) return;
				}
				callback.complete(result, failure);
			});
		});
	}

	public static synchronized void stop() {
		++generation;
		roomCode = null;
		// P2pManager.stop 线程安全且不阻塞，直接调用可取消正在进行的 host/join
		P2pManager.stop();
	}
}
