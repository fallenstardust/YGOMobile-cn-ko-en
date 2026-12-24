package cn.garymb.ygomobile.game.p2p;

import android.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BooleanSupplier;

/** 纯 Java 的 NAT-PMP（RFC 6886）TCP 端口映射，作为 UPnP 不可用时的回退。 */
final class NatPmpMapper implements PortMapping {
	private static final String TAG = "YgoP2p";
	private static final int NAT_PMP_PORT = 5351;
	private static final int OPCODE_EXTERNAL_ADDRESS = 0;
	private static final int OPCODE_MAP_TCP = 2;

	private static final class MapResult {
		final int port;
		final int lifetime;

		MapResult(int port, int lifetime) {
			this.port = port;
			this.lifetime = lifetime;
		}
	}

	private final InetAddress gateway;
	private final InetAddress externalAddress;
	private final int internalPort;
	private final int externalPort;
	private final int leaseSeconds;
	private boolean closed;

	private NatPmpMapper(InetAddress gateway, InetAddress externalAddress, int internalPort,
			int externalPort, int leaseSeconds) {
		this.gateway = gateway;
		this.externalAddress = externalAddress;
		this.internalPort = internalPort;
		this.externalPort = externalPort;
		this.leaseSeconds = leaseSeconds;
	}

	static NatPmpMapper open(int internalPort, InetAddress gateway, BooleanSupplier cancelled) {
		if (gateway == null || cancelled.getAsBoolean()) return null;
		try {
			InetAddress external = queryExternalAddress(gateway, cancelled);
			if (external == null || cancelled.getAsBoolean()) return null;
			if (!P2pNetwork.isPublicIpv4(external)) {
				Log.w(TAG, "NAT-PMP external address is not public: " + external);
				return null;
			}
			MapResult result = mapPort(gateway, internalPort, internalPort, P2pConstants.MAPPING_LEASE_SECONDS, cancelled);
			if (result.port <= 0 || result.lifetime <= 0) return null;
			if (cancelled.getAsBoolean()) {
				try {
					mapPort(gateway, internalPort, result.port, 0, () -> false);
				} catch (IOException | RuntimeException ignored) {
				}
				return null;
			}
			return new NatPmpMapper(gateway, external, internalPort, result.port, result.lifetime);
		} catch (IOException | RuntimeException e) {
			if (!cancelled.getAsBoolean()) Log.w(TAG, "NAT-PMP mapping failed", e);
			return null;
		}
	}

	private static InetAddress queryExternalAddress(InetAddress gateway, BooleanSupplier cancelled) throws IOException {
		byte[] response = request(gateway, new byte[] {0, OPCODE_EXTERNAL_ADDRESS}, cancelled);
		ByteBuffer buffer = ByteBuffer.wrap(response).order(ByteOrder.BIG_ENDIAN);
		buffer.get();
		buffer.get();
		int result = buffer.getShort() & 0xFFFF;
		if (result != 0) throw new IOException("NAT-PMP external address error " + result);
		buffer.getInt();
		if (buffer.remaining() < 4) throw new IOException("NAT-PMP response too short");
		byte[] raw = new byte[4];
		buffer.get(raw);
		InetAddress address = InetAddress.getByAddress(raw);
		if (address.isAnyLocalAddress() || address.isLoopbackAddress()) return null;
		return address;
	}

	private static MapResult mapPort(InetAddress gateway, int internalPort, int suggestedExternalPort, int lifetime,
			BooleanSupplier cancelled) throws IOException {
		ByteBuffer body = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN);
		body.put((byte) 0);
		body.put((byte) OPCODE_MAP_TCP);
		body.putShort((short) 0);
		body.putShort((short) internalPort);
		body.putShort((short) suggestedExternalPort);
		body.putInt(lifetime);
		byte[] response = request(gateway, body.array(), cancelled);
		ByteBuffer buffer = ByteBuffer.wrap(response).order(ByteOrder.BIG_ENDIAN);
		buffer.get();
		buffer.get();
		int result = buffer.getShort() & 0xFFFF;
		if (result != 0) throw new IOException("NAT-PMP mapping error " + result);
		buffer.getInt();
		if (buffer.remaining() < 8) throw new IOException("NAT-PMP response too short");
		int responseInternal = buffer.getShort() & 0xFFFF;
		int mappedPort = buffer.getShort() & 0xFFFF;
		int grantedLifetime = buffer.getInt();
		if (responseInternal != internalPort) throw new IOException("NAT-PMP response port mismatch");
		return new MapResult(mappedPort, grantedLifetime);
	}

	private static byte[] request(InetAddress gateway, byte[] payload, BooleanSupplier cancelled) throws IOException {
		try (DatagramSocket socket = new DatagramSocket()) {
			InetSocketAddress target = new InetSocketAddress(gateway, NAT_PMP_PORT);
			int expectedOpcode = (payload[1] & 0xFF) + 128;
			byte[] responseBuffer = new byte[64];
			for (int attempt = 0; attempt < P2pConstants.NAT_PMP_RETRIES; attempt++) {
				if (cancelled.getAsBoolean()) throw new SocketTimeoutException("NAT-PMP operation cancelled");
				socket.send(new DatagramPacket(payload, payload.length, target));
				long deadline = System.nanoTime() + P2pConstants.NAT_PMP_TIMEOUT_MS * 1_000_000L;
				while (true) {
					long left = (deadline - System.nanoTime()) / 1_000_000L;
					if (left <= 0) break;
					if (cancelled.getAsBoolean()) throw new SocketTimeoutException("NAT-PMP operation cancelled");
					// 100ms 切片接收，使外部取消能及时中断等待
					socket.setSoTimeout((int) Math.min(left, 100L));
					DatagramPacket response = new DatagramPacket(responseBuffer, responseBuffer.length);
					try {
						socket.receive(response);
					} catch (SocketTimeoutException e) {
						continue;
					}
					if (response.getLength() < 8 || !gateway.equals(response.getAddress())) continue;
					if ((response.getData()[response.getOffset()] & 0xFF) != 0) continue;
					if ((response.getData()[response.getOffset() + 1] & 0xFF) != expectedOpcode) continue;
					byte[] copy = new byte[response.getLength()];
					System.arraycopy(response.getData(), response.getOffset(), copy, 0, response.getLength());
					return copy;
				}
			}
		}
		throw new SocketTimeoutException("NAT-PMP gateway did not respond");
	}

	@Override
	public InetAddress externalAddress() {
		return externalAddress;
	}

	@Override
	public int externalPort() {
		return externalPort;
	}

	@Override
	public long renewIntervalMs() {
		return Math.max(1_000L, leaseSeconds * 500L);
	}

	@Override
	public synchronized boolean renew() {
		if (closed) return false;
		try {
			MapResult result = mapPort(gateway, internalPort, externalPort, leaseSeconds, () -> false);
			if (result.port != externalPort) {
				Log.w(TAG, "NAT-PMP renewal returned a different external port " + result.port);
				return false;
			}
			return result.lifetime > 0;
		} catch (IOException | RuntimeException e) {
			Log.w(TAG, "NAT-PMP renewal failed", e);
			return false;
		}
	}

	@Override
	public synchronized void close() {
		if (closed) return;
		closed = true;
		try {
			mapPort(gateway, internalPort, externalPort, 0, () -> false);
		} catch (IOException | RuntimeException e) {
			Log.d(TAG, "NAT-PMP mapping deletion failed", e);
		}
	}
}
