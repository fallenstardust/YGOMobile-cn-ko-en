package cn.garymb.ygomobile.game.p2p;

import java.util.function.BooleanSupplier;

/** 端口映射编排：优先 UPnP IGD，失败再试 NAT-PMP；都不可用时返回 null（仅保留局域网/IPv6 候选）。 */
final class P2pPortMapper {
	private P2pPortMapper() {}

	static PortMapping open(int internalPort, P2pNetwork.Snapshot network, BooleanSupplier cancelled) {
		if (network == null || cancelled.getAsBoolean()) return null;
		UpnpMapper upnp = UpnpMapper.open(internalPort, network.preferredLocalV4, cancelled);
		if (upnp != null) return upnp;
		if (cancelled.getAsBoolean()) return null;
		return NatPmpMapper.open(internalPort, network.gatewayV4, cancelled);
	}
}
