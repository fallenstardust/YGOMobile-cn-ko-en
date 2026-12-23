package cn.garymb.ygomobile.network;

import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** YGOPro3 iroh tunnel. Room codes contain a private room credential. */
public final class P2pBridge {
	private static final Handler MAIN = new Handler(Looper.getMainLooper());
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
	private static boolean loaded;
	private static long generation;
	private static String roomCode;
	private static String roomRelay;
	private P2pBridge() {}

	public interface Callback {
		void complete(String value, String error);
	}

	private static synchronized void load() {
		if (!loaded) {
			System.loadLibrary("ygop2p");
			loaded = true;
		}
	}

	public static void join(String code, Callback callback) {
		start(code, false, callback);
	}

	public static void host(Callback callback) {
		start("", true, callback);
	}

	private static synchronized void start(String code, boolean host, Callback callback) {
		final long attempt = ++generation;
		final String relay = P2pSettings.relayUrl();
		WORKER.execute(() -> {
			String value = null;
			String error = null;
			try {
				load();
				if (host && roomCode != null && relay.equals(roomRelay)) {
					value = roomCode;
				} else {
					stopNative();
					roomCode = null;
					roomRelay = null;
					value = host ? hostNative(7911, relay) : joinNative(code, relay);
					if (host) {
						roomCode = value;
						roomRelay = relay;
					}
				}
			} catch (RuntimeException | LinkageError e) {
				error = e instanceof LinkageError ? "P2P native library is unavailable" : e.getMessage();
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
		WORKER.execute(() -> {
			if (loaded) stopNative();
			roomCode = null;
			roomRelay = null;
		});
	}

	private static native String hostNative(int port, String relay);
	private static native String joinNative(String code, String relay);
	private static native void stopNative();
}
