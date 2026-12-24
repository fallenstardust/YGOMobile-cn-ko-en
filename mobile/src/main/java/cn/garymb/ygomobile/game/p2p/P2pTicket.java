package cn.garymb.ygomobile.game.p2p;

import android.util.Base64;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 房间凭证：16 字节房间口令 + 候选地址列表 + 可选的中继信息，编码为 {@code p2p://<base64url>}。
 * <p>v1 二进制格式（大端）：版本(1) | 口令(16) | 候选数(1) | 若干候选{类型(1) | 地址(4 或 16) | 端口(2)}。
 * <p>v2 格式：版本(1)=2 | 口令(16) | 中继 URL 长度(2) | 中继 URL | 主机中继 EndpointId(32) | 候选数(1) | 若干候选。
 */
final class P2pTicket {
	private static final int FORMAT_VERSION_V1 = 1;
	private static final int FORMAT_VERSION = 2;
	private static final int MAX_RELAY_URL_LENGTH = 512;
	private static final int ENDPOINT_ID_LENGTH = 32;
	private static final int BASE64_FLAGS = Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP;

	final byte[] token;
	final List<P2pCandidate> candidates;
	final String relayUrl;
	final byte[] relayEndpointId;

	P2pTicket(byte[] token, List<P2pCandidate> candidates) {
		this(token, candidates, null, null);
	}

	P2pTicket(byte[] token, List<P2pCandidate> candidates, String relayUrl, byte[] relayEndpointId) {
		this.token = token.clone();
		this.candidates = Collections.unmodifiableList(new ArrayList<>(candidates));
		this.relayUrl = relayUrl;
		this.relayEndpointId = relayEndpointId == null ? null : relayEndpointId.clone();
	}

	boolean hasRelay() {
		return relayUrl != null && !relayUrl.isEmpty()
				&& relayEndpointId != null && relayEndpointId.length == ENDPOINT_ID_LENGTH;
	}

	String encode() throws P2pException {
		if (token.length != P2pConstants.TOKEN_LENGTH) throw new P2pException("Invalid P2P room credential");
		if (candidates.isEmpty() || candidates.size() > P2pConstants.MAX_CANDIDATES) {
			throw new P2pException("Invalid P2P endpoint addresses");
		}
		byte[] relayBytes = new byte[0];
		byte[] relayId = new byte[ENDPOINT_ID_LENGTH];
		if (relayUrl != null && !relayUrl.isEmpty()) {
			relayBytes = relayUrl.getBytes(StandardCharsets.UTF_8);
			if (relayBytes.length > MAX_RELAY_URL_LENGTH || relayEndpointId == null
					|| relayEndpointId.length != ENDPOINT_ID_LENGTH) {
				throw new P2pException("Invalid P2P relay information");
			}
			System.arraycopy(relayEndpointId, 0, relayId, 0, ENDPOINT_ID_LENGTH);
		}
		int size = 1 + token.length + 2 + relayBytes.length + ENDPOINT_ID_LENGTH + 1;
		for (P2pCandidate candidate : candidates) {
			if (candidate.port <= 0 || candidate.port > 65535) {
				throw new P2pException("Invalid P2P endpoint address port");
			}
			InetAddress address = candidate.address;
			if (address == null || address.isAnyLocalAddress() || address.isMulticastAddress()) {
				throw new P2pException("Invalid P2P endpoint address");
			}
			switch (candidate.kind) {
				case P2pCandidate.KIND_LAN_V4:
				case P2pCandidate.KIND_PUBLIC_V4:
				case P2pCandidate.KIND_LOOPBACK_V4:
				case P2pCandidate.KIND_IPV6:
					break;
				default:
					throw new P2pException("Invalid P2P endpoint address type");
			}
			boolean expectIpv6 = candidate.isIpv6();
			if (expectIpv6 ? !(address instanceof Inet6Address) : !(address instanceof Inet4Address)) {
				throw new P2pException("Invalid P2P endpoint address");
			}
			size += 1 + (expectIpv6 ? 16 : 4) + 2;
		}
		ByteBuffer buffer = ByteBuffer.allocate(size);
		buffer.put((byte) FORMAT_VERSION);
		buffer.put(token);
		buffer.putShort((short) relayBytes.length);
		buffer.put(relayBytes);
		buffer.put(relayId);
		buffer.put((byte) candidates.size());
		for (P2pCandidate candidate : candidates) {
			buffer.put((byte) candidate.kind);
			buffer.put(candidate.address.getAddress());
			buffer.putShort((short) candidate.port);
		}
		String code = P2pConstants.PREFIX + Base64.encodeToString(buffer.array(), BASE64_FLAGS);
		if (code.length() > P2pConstants.MAX_CODE_LENGTH) throw new P2pException("P2P room code is too long");
		return code;
	}

	static P2pTicket decode(String input) throws P2pException {
		if (input == null) throw new P2pException("Invalid P2P room code prefix");
		String code = input.trim();
		if (code.length() > P2pConstants.MAX_CODE_LENGTH) throw new P2pException("P2P room code is too long");
		if (!code.startsWith(P2pConstants.PREFIX)) throw new P2pException("Invalid P2P room code prefix");
		String payload = code.substring(P2pConstants.PREFIX.length());
		if (payload.isEmpty()) throw new P2pException("Invalid P2P room code encoding");
		byte[] bytes;
		try {
			bytes = Base64.decode(payload, BASE64_FLAGS);
		} catch (IllegalArgumentException e) {
			throw new P2pException("Invalid P2P room code encoding", e);
		}
		// android.util.Base64 解码会跳过部分非法字符，重编码比对保证严格性
		if (bytes == null || !payload.equals(Base64.encodeToString(bytes, BASE64_FLAGS))) {
			throw new P2pException("Invalid P2P room code encoding");
		}
		if (bytes.length == 0) throw new P2pException("Invalid P2P room code");
		int version = bytes[0] & 0xFF;
		if (version != FORMAT_VERSION_V1 && version != FORMAT_VERSION) {
			if (looksLikeLegacyIrohTicket(bytes)) {
				throw new P2pException("Legacy iroh P2P room code is not supported; ask the host to create a new room code with the current version");
			}
			throw new P2pException("Unsupported P2P room code version");
		}
		int headerLength = 1 + P2pConstants.TOKEN_LENGTH + (version == FORMAT_VERSION ? 2 + ENDPOINT_ID_LENGTH : 0) + 1;
		if (bytes.length < headerLength) throw new P2pException("Invalid P2P room code");
		ByteBuffer buffer = ByteBuffer.wrap(bytes);
		buffer.get();
		byte[] token = new byte[P2pConstants.TOKEN_LENGTH];
		buffer.get(token);
		String relayUrl = null;
		byte[] relayEndpointId = null;
		if (version == FORMAT_VERSION) {
			int relayLength = buffer.getShort() & 0xFFFF;
			if (relayLength > MAX_RELAY_URL_LENGTH || buffer.remaining() < relayLength + ENDPOINT_ID_LENGTH + 1) {
				throw new P2pException("Invalid P2P relay information");
			}
			if (relayLength > 0) {
				byte[] relayBytes = new byte[relayLength];
				buffer.get(relayBytes);
				String url = new String(relayBytes, StandardCharsets.UTF_8);
				if (!url.startsWith("https://") && !url.startsWith("http://")
						&& !url.startsWith("wss://") && !url.startsWith("ws://")) {
					throw new P2pException("Invalid P2P relay information");
				}
				relayUrl = url;
			}
			byte[] id = new byte[ENDPOINT_ID_LENGTH];
			buffer.get(id);
			if (relayUrl != null) {
				boolean allZero = true;
				for (byte value : id) {
					if (value != 0) {
						allZero = false;
						break;
					}
				}
				if (allZero) throw new P2pException("Invalid P2P relay information");
				relayEndpointId = id;
			}
		}
		int count = buffer.get() & 0xFF;
		if (count == 0 || count > P2pConstants.MAX_CANDIDATES) throw new P2pException("Invalid P2P endpoint addresses");
		List<P2pCandidate> candidates = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			if (buffer.remaining() < 1) throw new P2pException("Invalid P2P room code");
			int kind = buffer.get() & 0xFF;
			int length;
			switch (kind) {
				case P2pCandidate.KIND_LAN_V4:
				case P2pCandidate.KIND_PUBLIC_V4:
				case P2pCandidate.KIND_LOOPBACK_V4:
					length = 4;
					break;
				case P2pCandidate.KIND_IPV6:
					length = 16;
					break;
				default:
					throw new P2pException("Invalid P2P endpoint address type");
			}
			if (buffer.remaining() < length + 2) throw new P2pException("Invalid P2P room code");
			byte[] raw = new byte[length];
			buffer.get(raw);
			int port = buffer.getShort() & 0xFFFF;
			if (port == 0) throw new P2pException("Invalid P2P endpoint address port");
			InetAddress address;
			try {
				address = InetAddress.getByAddress(raw);
			} catch (UnknownHostException e) {
				throw new P2pException("Invalid P2P endpoint address", e);
			}
			boolean expectIpv6 = kind == P2pCandidate.KIND_IPV6;
			if (expectIpv6 ? !(address instanceof Inet6Address) : !(address instanceof Inet4Address)) {
				throw new P2pException("Invalid P2P endpoint address");
			}
			if (address.isAnyLocalAddress() || address.isMulticastAddress()) {
				throw new P2pException("Invalid P2P endpoint address");
			}
			candidates.add(new P2pCandidate(kind, address, port));
		}
		if (buffer.hasRemaining()) throw new P2pException("Invalid P2P room code trailing data");
		return new P2pTicket(token, candidates, relayUrl, relayEndpointId);
	}

	/**
	 * 识别旧版 Rust/iroh 实现用 bincode(serde) 编出的房间券：
	 * EndpointId(32 字节) + 候选地址集合{RelayUrl 或 SocketAddr} + token(16 字节)。
	 * 纯 Java 版无法与 iroh 的 QUIC/relay 协议互通，这里仅用于给出明确报错。
	 */
	private static boolean looksLikeLegacyIrohTicket(byte[] bytes) {
		try {
			ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
			if (buffer.remaining() < 32 + 1 + P2pConstants.TOKEN_LENGTH) return false;
			buffer.position(buffer.position() + 32);
			long count = readBincodeVarint(buffer);
			if (count <= 0 || count > 64) return false;
			for (int i = 0; i < count; i++) {
				long variant = readBincodeVarint(buffer);
				if (variant == 0) {
					// TransportAddr::Relay(RelayUrl)
					long length = readBincodeVarint(buffer);
					if (length <= 0 || length > 512 || buffer.remaining() < length) return false;
					byte[] url = new byte[(int) length];
					buffer.get(url);
					String text = new String(url, StandardCharsets.UTF_8);
					if (!text.startsWith("http://") && !text.startsWith("https://")) return false;
				} else if (variant == 1) {
					// TransportAddr::Ip(SocketAddr)
					long family = readBincodeVarint(buffer);
					if (family == 0) {
						if (buffer.remaining() < 4 + 1) return false;
						buffer.position(buffer.position() + 4);
					} else if (family == 1) {
						if (buffer.remaining() < 16 + 1) return false;
						buffer.position(buffer.position() + 16);
					} else {
						return false;
					}
					long port = readBincodeVarint(buffer);
					if (port <= 0 || port > 65535) return false;
				} else {
					return false;
				}
			}
			return buffer.remaining() == P2pConstants.TOKEN_LENGTH;
		} catch (RuntimeException e) {
			return false;
		}
	}

	private static long readBincodeVarint(ByteBuffer buffer) {
		if (!buffer.hasRemaining()) throw new IllegalArgumentException("truncated");
		int first = buffer.get() & 0xFF;
		if (first < 251) return first;
		if (first == 251) return readLittleEndian(buffer, 2);
		if (first == 252) return readLittleEndian(buffer, 4);
		if (first == 253) return readLittleEndian(buffer, 8);
		throw new IllegalArgumentException("unsupported varint");
	}

	private static long readLittleEndian(ByteBuffer buffer, int length) {
		if (buffer.remaining() < length) throw new IllegalArgumentException("truncated");
		long value = 0;
		for (int i = 0; i < length; i++) {
			value |= (buffer.get() & 0xFFL) << (8 * i);
		}
		if (value < 0) throw new IllegalArgumentException("invalid varint");
		return value;
	}
}
