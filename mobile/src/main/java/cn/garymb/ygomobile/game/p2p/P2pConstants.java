package cn.garymb.ygomobile.game.p2p;

/** P2P 隧道常量。 */
final class P2pConstants {
	static final String PREFIX = "p2p://";
	static final int MAX_CODE_LENGTH = 8192;
	static final int MAX_CONNECTIONS = 32;
	static final int TOKEN_LENGTH = 16;
	static final int MAX_CANDIDATES = 32;
	static final int JOIN_TIMEOUT_MS = 10_000;
	static final int HANDSHAKE_TIMEOUT_MS = 10_000;
	static final int LOCAL_CONNECT_TIMEOUT_MS = 60_000;
	static final int CANDIDATE_CONNECT_TIMEOUT_MS = 5_000;
	static final int COPY_BUFFER_SIZE = 16 * 1024;
	/** 跨网中继服务器与连接参数。 */
	static final String DEFAULT_RELAY_URL = "https://p2p.ygopro3.cn";
	static final int RELAY_CONNECT_TIMEOUT_MS = 5_000;
	static final int RELAY_DATA_CHUNK_SIZE = 16 * 1024;
	/** 端口映射租期与网络请求上限。 */
	static final int MAPPING_LEASE_SECONDS = 3600;
	/** UPnP 发现/控制请求的耗时上限。 */
	static final int SSDP_WAIT_MS = 1200;
	static final int MAPPING_HTTP_TIMEOUT_MS = 1500;
	/** NAT-PMP 单次请求超时与重试次数。 */
	static final int NAT_PMP_TIMEOUT_MS = 700;
	static final int NAT_PMP_RETRIES = 2;

	private P2pConstants() {}
}
