package cn.garymb.ygomobile.game.p2p;

import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/** P2P 包内共用的小工具。 */
final class P2pUtil {
	private P2pUtil() {}

	static void closeQuietly(Closeable closeable) {
		if (closeable == null) return;
		try {
			closeable.close();
		} catch (IOException | RuntimeException ignored) {
		}
	}

	static ThreadFactory daemonFactory(final String prefix) {
		return new ThreadFactory() {
			private final AtomicInteger index = new AtomicInteger();

			@Override
			public Thread newThread(Runnable runnable) {
				Thread thread = new Thread(runnable, prefix + "-" + index.incrementAndGet());
				thread.setDaemon(true);
				return thread;
			}
		};
	}

	static long deadlineAfterMillis(long millis) {
		return System.nanoTime() + millis * 1_000_000L;
	}

	static long remainingMillis(long deadlineNanos) {
		return (deadlineNanos - System.nanoTime()) / 1_000_000L;
	}
}
