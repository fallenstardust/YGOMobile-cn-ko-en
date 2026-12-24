package cn.garymb.ygomobile.game.p2p;

import java.net.InetAddress;

/** 路由器上的 TCP 端口映射会话（UPnP 或 NAT-PMP 的公共视图）。 */
interface PortMapping {
	/** 路由器 WAN 口 IPv4 地址。 */
	InetAddress externalAddress();

	/** 路由器上映射出的公网 TCP 端口。 */
	int externalPort();

	long renewIntervalMs();

	/** 续订映射租期，成功返回 true。 */
	boolean renew();

	/** 尽力删除映射，不抛异常。 */
	void close();
}
