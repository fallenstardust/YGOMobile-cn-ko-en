package cn.garymb.ygomobile.game.p2p;

/**
 * 中继 datagram 上的多路复用帧。
 * 帧格式：token(16) | streamId(4, BE) | type(1) | payload。
 */
final class P2pRelayProtocol {
	static final int TYPE_HELLO = 1;
	static final int TYPE_HELLO_ACK = 2;
	static final int TYPE_REJECT = 3;
	static final int TYPE_OPEN = 4;
	static final int TYPE_OPEN_OK = 5;
	static final int TYPE_DATA = 6;
	static final int TYPE_FIN = 7;
	static final int TYPE_CLOSE = 8;
	static final int TOKEN_LENGTH = 16;
	static final int HEADER_LENGTH = TOKEN_LENGTH + 4 + 1;
	static final int MAX_DATAGRAM_PAYLOAD = 60_000;
	static final int MAX_DATA_CHUNK = P2pConstants.RELAY_DATA_CHUNK_SIZE;

	private P2pRelayProtocol() {}

	static byte[] encode(byte[] token, int streamId, int type, byte[] payload, int offset, int length) {
		int safeLength = Math.max(0, length);
		byte[] frame = new byte[HEADER_LENGTH + safeLength];
		System.arraycopy(token, 0, frame, 0, TOKEN_LENGTH);
		frame[16] = (byte) (streamId >>> 24);
		frame[17] = (byte) (streamId >>> 16);
		frame[18] = (byte) (streamId >>> 8);
		frame[19] = (byte) streamId;
		frame[20] = (byte) type;
		if (safeLength > 0 && payload != null) {
			System.arraycopy(payload, offset, frame, HEADER_LENGTH, safeLength);
		}
		return frame;
	}

	static int readStreamId(byte[] frame) {
		return ((frame[16] & 0xFF) << 24)
				| ((frame[17] & 0xFF) << 16)
				| ((frame[18] & 0xFF) << 8)
				| (frame[19] & 0xFF);
	}

	static boolean tokenMatches(byte[] token, byte[] frame) {
		if (token == null || frame == null || frame.length < TOKEN_LENGTH) return false;
		int diff = 0;
		for (int i = 0; i < TOKEN_LENGTH; i++) {
			diff |= (token[i] ^ frame[i]);
		}
		return diff == 0;
	}

	static boolean sameEndpoint(byte[] a, byte[] b) {
		if (a == null || b == null || a.length != 32 || b.length != 32) return false;
		int diff = 0;
		for (int i = 0; i < 32; i++) diff |= (a[i] ^ b[i]);
		return diff == 0;
	}
}
