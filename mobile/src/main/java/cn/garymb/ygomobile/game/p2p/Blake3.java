package cn.garymb.ygomobile.game.p2p;

import java.nio.charset.StandardCharsets;

/** BLAKE3 derive_key 的最小实现（仅用于 relay 挑战派生，上下文与材料均不超过 64 字节）。 */
final class Blake3 {
	private static final int[] IV = {
			0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A,
			0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19
	};
	private static final int CHUNK_START = 1;
	private static final int CHUNK_END = 2;
	private static final int ROOT = 8;
	private static final int DERIVE_KEY_CONTEXT = 32;
	private static final int DERIVE_KEY_MATERIAL = 64;
	private static final int[] MSG_PERMUTATION = {2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8};

	private Blake3() {}

	static byte[] deriveKey(String context, byte[] keyMaterial) {
		byte[] ctx = context.getBytes(StandardCharsets.UTF_8);
		byte[] ctxKey = compressSingle(IV, ctx, DERIVE_KEY_CONTEXT | CHUNK_START | CHUNK_END | ROOT);
		int[] keyWords = new int[8];
		for (int i = 0; i < 8; i++) {
			keyWords[i] = (ctxKey[4 * i] & 0xFF) | ((ctxKey[4 * i + 1] & 0xFF) << 8)
					| ((ctxKey[4 * i + 2] & 0xFF) << 16) | ((ctxKey[4 * i + 3] & 0xFF) << 24);
		}
		return compressSingle(keyWords, keyMaterial, DERIVE_KEY_MATERIAL | CHUNK_START | CHUNK_END | ROOT);
	}

	private static byte[] compressSingle(int[] key, byte[] input, int flags) {
		if (input.length > 64) throw new IllegalArgumentException("single block only");
		int[] block = new int[16];
		for (int i = 0; i < input.length; i++) {
			block[i >> 2] |= (input[i] & 0xFF) << ((i & 3) * 8);
		}
		int[] state = new int[16];
		System.arraycopy(key, 0, state, 0, 8);
		System.arraycopy(IV, 0, state, 8, 4);
		state[12] = 0;
		state[13] = 0;
		state[14] = input.length;
		state[15] = flags;
		int[] m = block.clone();
		for (int round = 0; round < 7; round++) {
			g(state, 0, 4, 8, 12, m[0], m[1]);
			g(state, 1, 5, 9, 13, m[2], m[3]);
			g(state, 2, 6, 10, 14, m[4], m[5]);
			g(state, 3, 7, 11, 15, m[6], m[7]);
			g(state, 0, 5, 10, 15, m[8], m[9]);
			g(state, 1, 6, 11, 12, m[10], m[11]);
			g(state, 2, 7, 8, 13, m[12], m[13]);
			g(state, 3, 4, 9, 14, m[14], m[15]);
			if (round < 6) {
				int[] next = new int[16];
				for (int i = 0; i < 16; i++) next[i] = m[MSG_PERMUTATION[i]];
				m = next;
			}
		}
		byte[] out = new byte[32];
		for (int i = 0; i < 8; i++) {
			int word = state[i] ^ state[i + 8];
			out[4 * i] = (byte) word;
			out[4 * i + 1] = (byte) (word >>> 8);
			out[4 * i + 2] = (byte) (word >>> 16);
			out[4 * i + 3] = (byte) (word >>> 24);
		}
		return out;
	}

	private static void g(int[] s, int a, int b, int c, int d, int mx, int my) {
		s[a] = s[a] + s[b] + mx;
		s[d] = Integer.rotateRight(s[d] ^ s[a], 16);
		s[c] = s[c] + s[d];
		s[b] = Integer.rotateRight(s[b] ^ s[c], 12);
		s[a] = s[a] + s[b] + my;
		s[d] = Integer.rotateRight(s[d] ^ s[a], 8);
		s[c] = s[c] + s[d];
		s[b] = Integer.rotateRight(s[b] ^ s[c], 7);
	}
}
