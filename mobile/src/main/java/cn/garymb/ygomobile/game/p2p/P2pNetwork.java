package cn.garymb.ygomobile.game.p2p;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.RouteInfo;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import cn.garymb.ygomobile.App;

/** 采集本机可用于 P2P 直连的地址：局域网/公网 IPv4、全局 IPv6、默认网关。 */
final class P2pNetwork {
	private P2pNetwork() {}

	static final class Snapshot {
		final List<InetAddress> ipv4Lan;
		final List<InetAddress> ipv4Public;
		final List<InetAddress> ipv6Global;
		final InetAddress gatewayV4;
		final InetAddress preferredLocalV4;

		Snapshot(List<InetAddress> ipv4Lan, List<InetAddress> ipv4Public, List<InetAddress> ipv6Global,
				InetAddress gatewayV4, InetAddress preferredLocalV4) {
			this.ipv4Lan = ipv4Lan;
			this.ipv4Public = ipv4Public;
			this.ipv6Global = ipv6Global;
			this.gatewayV4 = gatewayV4;
			this.preferredLocalV4 = preferredLocalV4;
		}
	}

	static Snapshot snapshot() {
		Set<InetAddress> lan = new LinkedHashSet<>();
		Set<InetAddress> publicV4 = new LinkedHashSet<>();
		Set<InetAddress> ipv6 = new LinkedHashSet<>();
		InetAddress preferred = null;
		InetAddress gateway = null;

		Context context = App.get();
		if (context != null) {
			try {
				ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
				Network network = manager != null ? manager.getActiveNetwork() : null;
				LinkProperties properties = network != null ? manager.getLinkProperties(network) : null;
				if (properties != null) {
					for (RouteInfo route : properties.getRoutes()) {
						if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
							gateway = route.getGateway();
							break;
						}
					}
					for (LinkAddress linkAddress : properties.getLinkAddresses()) {
						InetAddress address = linkAddress.getAddress();
						if (isUsableIpv4(address)) {
							if (preferred == null && address.isSiteLocalAddress()) preferred = address;
							classifyIpv4(address, lan, publicV4);
						} else if (isUsableIpv6(address)) {
							ipv6.add(address);
						}
					}
				}
			} catch (RuntimeException ignored) {
			}
		}

		try {
			Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
			if (interfaces != null) {
				for (NetworkInterface nif : Collections.list(interfaces)) {
					if (!nif.isUp() || nif.isLoopback()) continue;
					for (InetAddress address : Collections.list(nif.getInetAddresses())) {
						if (isUsableIpv4(address)) {
							classifyIpv4(address, lan, publicV4);
						} else if (isUsableIpv6(address)) {
							ipv6.add(address);
						}
					}
				}
			}
		} catch (SocketException | RuntimeException ignored) {
		}

		List<InetAddress> lanList = new ArrayList<>(lan);
		// 优先选与默认网关同 /24 的局域网地址作为 UPnP 的 InternalClient（多网卡/VPN 时避免选错接口）
		InetAddress preferredLocal = matchGatewaySubnet(lanList, gateway);
		if (preferredLocal == null) preferredLocal = preferred != null ? preferred : (lanList.isEmpty() ? null : lanList.get(0));
		if (preferredLocal != null) {
			lanList.remove(preferredLocal);
			lanList.add(0, preferredLocal);
		}
		return new Snapshot(lanList, new ArrayList<>(publicV4), new ArrayList<>(ipv6), gateway, preferredLocal);
	}

	/** 当前默认网络是否有可用的 IPv6 默认路由（没有时加入方直接跳过 IPv6 候选）。 */
	static boolean hasIpv6Route() {
		Context context = App.get();
		if (context != null) {
			try {
				ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
				Network network = manager != null ? manager.getActiveNetwork() : null;
				LinkProperties properties = network != null ? manager.getLinkProperties(network) : null;
				if (properties != null) {
					for (RouteInfo route : properties.getRoutes()) {
						if (route.isDefaultRoute() && route.getDestination().getAddress() instanceof Inet6Address) return true;
					}
					return false;
				}
			} catch (RuntimeException ignored) {
			}
		}
		try {
			Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
			if (interfaces != null) {
				for (NetworkInterface nif : Collections.list(interfaces)) {
					if (!nif.isUp() || nif.isLoopback()) continue;
					for (InetAddress address : Collections.list(nif.getInetAddresses())) {
						if (isUsableIpv6(address)) return true;
					}
				}
			}
		} catch (SocketException | RuntimeException ignored) {
		}
		return false;
	}

	private static InetAddress matchGatewaySubnet(List<InetAddress> lan, InetAddress gateway) {
		if (!(gateway instanceof Inet4Address)) return null;
		byte[] gatewayBytes = gateway.getAddress();
		for (InetAddress address : lan) {
			if (!(address instanceof Inet4Address)) continue;
			byte[] bytes = address.getAddress();
			if (bytes[0] == gatewayBytes[0] && bytes[1] == gatewayBytes[1] && bytes[2] == gatewayBytes[2]) {
				return address;
			}
		}
		return null;
	}

	private static boolean isUsableIpv4(InetAddress address) {
		return address instanceof Inet4Address && !address.isLoopbackAddress() && !address.isLinkLocalAddress()
				&& !address.isAnyLocalAddress() && !address.isMulticastAddress();
	}

	private static boolean isUsableIpv6(InetAddress address) {
		return address instanceof Inet6Address && !address.isLoopbackAddress() && !address.isLinkLocalAddress()
				&& !address.isAnyLocalAddress() && !address.isMulticastAddress();
	}

	/** 是否为可在公网路由的 IPv4（排除 RFC1918 私网、CGNAT 100.64/10 等地址）。 */
	static boolean isPublicIpv4(InetAddress address) {
		if (!(address instanceof Inet4Address)) return false;
		if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
				|| address.isSiteLocalAddress() || address.isMulticastAddress()) {
			return false;
		}
		byte[] bytes = address.getAddress();
		int first = bytes[0] & 0xFF;
		int second = bytes[1] & 0xFF;
		if (first == 0) return false;
		if (first == 100 && second >= 64 && second <= 127) return false;
		if (first == 198 && (second == 18 || second == 19)) return false;
		return true;
	}

	/** 候选 IPv4 是否与本机某个局域网 IPv4 处于同一 /24（用于诊断不同网络同私网网段/AP 隔离）。 */
	static boolean sharesLocalIpv4Subnet(InetAddress candidate) {
		if (!(candidate instanceof Inet4Address)) return false;
		byte[] target = candidate.getAddress();
		Snapshot snapshot = snapshot();
		for (InetAddress local : snapshot.ipv4Lan) {
			if (!(local instanceof Inet4Address)) continue;
			byte[] bytes = local.getAddress();
			if (bytes[0] == target[0] && bytes[1] == target[1] && bytes[2] == target[2]) return true;
		}
		return false;
	}

	private static void classifyIpv4(InetAddress address, Set<InetAddress> lan, Set<InetAddress> publicV4) {
		if (address.isSiteLocalAddress()) lan.add(address);
		else publicV4.add(address);
	}
}
