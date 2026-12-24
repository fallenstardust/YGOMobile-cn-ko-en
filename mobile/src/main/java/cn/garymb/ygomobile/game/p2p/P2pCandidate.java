package cn.garymb.ygomobile.game.p2p;

import java.net.InetAddress;

/** 房间码里携带的主机候选地址。 */
final class P2pCandidate {
	/** 局域网 IPv4（10/8、172.16/12、192.168/16）。 */
	static final int KIND_LAN_V4 = 1;
	/** 公网 IPv4（UPnP/NAT-PMP 映射结果，或设备直接持有的公网地址）。 */
	static final int KIND_PUBLIC_V4 = 2;
	/** 本机回环 IPv4，用于同机自测。 */
	static final int KIND_LOOPBACK_V4 = 3;
	/** 非链路本地 IPv6（公网或 ULA）。 */
	static final int KIND_IPV6 = 4;

	final int kind;
	final InetAddress address;
	final int port;

	P2pCandidate(int kind, InetAddress address, int port) {
		this.kind = kind;
		this.address = address;
		this.port = port;
	}

	boolean isIpv6() {
		return kind == KIND_IPV6;
	}
}
