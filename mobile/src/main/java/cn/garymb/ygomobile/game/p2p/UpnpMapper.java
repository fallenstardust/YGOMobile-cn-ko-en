package cn.garymb.ygomobile.game.p2p;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import cn.garymb.ygomobile.App;

/**
 * 纯 Java 的 UPnP IGD 端口映射：SSDP 发现网关 → 读取设备描述找 WANIPConnection/WANPPPConnection →
 * SOAP 添加 TCP 端口映射并读取 WAN 口 IPv4。所有网络请求都带短超时，失败时静默回退。
 */
final class UpnpMapper implements PortMapping {
	private static final String TAG = "YgoP2p";
	private static final Pattern EXTERNAL_IP = Pattern.compile("<(?:[A-Za-z0-9_]+:)?NewExternalIPAddress>([^<]*)</");
	private static final Pattern ERROR_CODE = Pattern.compile("<(?:[A-Za-z0-9_]+:)?errorCode>([^<]*)</");
	private static final int PORT_MAPPING_ATTEMPTS = 2;

	private static final class Service {
		final URL controlUrl;
		final String serviceType;

		Service(URL controlUrl, String serviceType) {
			this.controlUrl = controlUrl;
			this.serviceType = serviceType;
		}
	}

	private final Service service;
	private final InetAddress internalClient;
	private final int internalPort;
	private final InetAddress externalAddress;
	private final int externalPort;
	private final int leaseSeconds;
	private boolean closed;

	private UpnpMapper(Service service, InetAddress internalClient, int internalPort,
			InetAddress externalAddress, int externalPort, int leaseSeconds) {
		this.service = service;
		this.internalClient = internalClient;
		this.internalPort = internalPort;
		this.externalAddress = externalAddress;
		this.externalPort = externalPort;
		this.leaseSeconds = leaseSeconds;
	}

	/** 发现网关并建立 internalPort 的 TCP 映射；不可用/被取消时返回 null。 */
	static UpnpMapper open(int internalPort, InetAddress internalClient, BooleanSupplier cancelled) {
		if (internalClient == null || cancelled.getAsBoolean()) return null;
		List<URL> locations = discoverLocations(cancelled);
		for (URL location : locations) {
			if (cancelled.getAsBoolean()) return null;
			Service service = fetchService(location);
			if (service == null) continue;
			try {
				InetAddress external = readExternalAddress(service);
				if (external == null) continue;
				if (!P2pNetwork.isPublicIpv4(external)) {
					Log.w(TAG, "UPnP external address is not public: " + external);
					continue;
				}
				if (cancelled.getAsBoolean()) return null;
				int mappedPort = createMapping(service, internalClient, internalPort, cancelled);
				if (mappedPort <= 0) continue;
				if (cancelled.getAsBoolean()) {
					deleteMapping(service, mappedPort);
					return null;
				}
				return new UpnpMapper(service, internalClient, internalPort, external, mappedPort,
						P2pConstants.MAPPING_LEASE_SECONDS);
			} catch (IOException | RuntimeException e) {
				if (!cancelled.getAsBoolean()) Log.w(TAG, "UPnP mapping via " + location + " failed", e);
			}
		}
		return null;
	}

	private static List<URL> discoverLocations(BooleanSupplier cancelled) {
		Set<URL> locations = new LinkedHashSet<>();
		DatagramSocket socket = null;
		WifiManager.MulticastLock multicastLock = null;
		try {
			try {
				Context context = App.get();
				if (context != null) {
					WifiManager wifiManager = (WifiManager) context.getApplicationContext()
							.getSystemService(Context.WIFI_SERVICE);
					if (wifiManager != null) {
						multicastLock = wifiManager.createMulticastLock("ygo-p2p-upnp");
						multicastLock.setReferenceCounted(false);
						multicastLock.acquire();
					}
				}
			} catch (RuntimeException ignored) {
			}
			socket = new DatagramSocket();
			socket.setSoTimeout(150);
			InetAddress group = InetAddress.getByName("239.255.255.250");
			String[] searchTargets = {
				"urn:schemas-upnp-org:device:InternetGatewayDevice:1",
				"urn:schemas-upnp-org:device:InternetGatewayDevice:2"
			};
			for (String target : searchTargets) {
				String message = "M-SEARCH * HTTP/1.1\r\n"
						+ "HOST: 239.255.255.250:1900\r\n"
						+ "MAN: \"ssdp:discover\"\r\n"
						+ "MX: 1\r\n"
						+ "ST: " + target + "\r\n\r\n";
				byte[] data = message.getBytes(StandardCharsets.US_ASCII);
				try {
					socket.send(new DatagramPacket(data, data.length, group, 1900));
				} catch (IOException e) {
					Log.d(TAG, "SSDP send failed", e);
				}
			}
			long deadline = System.nanoTime() + P2pConstants.SSDP_WAIT_MS * 1_000_000L;
			byte[] buffer = new byte[2048];
			while (System.nanoTime() < deadline && !cancelled.getAsBoolean()) {
				DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
				try {
					socket.receive(packet);
				} catch (SocketTimeoutException e) {
					continue;
				} catch (IOException e) {
					break;
				}
				String response = new String(packet.getData(), packet.getOffset(), packet.getLength(),
						StandardCharsets.US_ASCII);
				URL location = parseLocation(response);
				if (location == null) continue;
				if (locations.add(location) && locations.size() == 1) {
					// 已有一个网关响应后短暂继续收包，兼顾多网关设备，再尽快结束发现
					deadline = Math.min(deadline, System.nanoTime() + 300_000_000L);
				}
			}
		} catch (IOException | RuntimeException e) {
			Log.w(TAG, "SSDP discovery failed", e);
		} finally {
			P2pUtil.closeQuietly(socket);
			if (multicastLock != null) {
				try {
					if (multicastLock.isHeld()) multicastLock.release();
				} catch (RuntimeException ignored) {
				}
			}
		}
		return new ArrayList<>(locations);
	}

	private static URL parseLocation(String response) {
		for (String line : response.split("\r\n|\n")) {
			int colon = line.indexOf(':');
			if (colon <= 0) continue;
			if (!"location".equals(line.substring(0, colon).trim().toLowerCase(Locale.US))) continue;
			String value = line.substring(colon + 1).trim();
			try {
				URL url = new URL(value);
				if ("http".equalsIgnoreCase(url.getProtocol())) return url;
			} catch (MalformedURLException ignored) {
			}
		}
		return null;
	}

	private static Service fetchService(URL location) {
		try {
			String xml = httpGet(location);
			DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			factory.setNamespaceAware(true);
			factory.setExpandEntityReferences(false);
			try {
				factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
				factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
				factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
			} catch (Exception ignored) {
				// 不同解析器支持的特性不同，不支持时保持默认
			}
			Document document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
			URL base = location;
			NodeList baseNodes = document.getElementsByTagNameNS("*", "URLBase");
			if (baseNodes.getLength() > 0) {
				String text = baseNodes.item(0).getTextContent();
				if (text != null && !text.trim().isEmpty()) {
					try {
						URL candidate = new URL(text.trim());
						if ("http".equalsIgnoreCase(candidate.getProtocol())) base = candidate;
					} catch (MalformedURLException ignored) {
					}
				}
			}
			Service preferred = null;
			Service fallback = null;
			NodeList services = document.getElementsByTagNameNS("*", "service");
			for (int i = 0; i < services.getLength(); i++) {
				Node node = services.item(i);
				if (!(node instanceof Element)) continue;
				Element element = (Element) node;
				String serviceType = childText(element, "serviceType");
				String controlUrl = childText(element, "controlURL");
				if (serviceType == null || controlUrl == null || controlUrl.trim().isEmpty()) continue;
				serviceType = serviceType.trim();
				if (!serviceType.contains("WANIPConnection") && !serviceType.contains("WANPPPConnection")) continue;
				Service service = new Service(new URL(base, controlUrl.trim()), serviceType);
				if (serviceType.contains("WANIPConnection")) {
					preferred = service;
					break;
				}
				if (fallback == null) fallback = service;
			}
			return preferred != null ? preferred : fallback;
		} catch (Exception e) {
			Log.w(TAG, "Failed to read UPnP description from " + location, e);
			return null;
		}
	}

	private static String childText(Element parent, String tag) {
		NodeList children = parent.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			Node child = children.item(i);
			if (!(child instanceof Element)) continue;
			String name = child.getLocalName();
			if (name == null) name = child.getNodeName();
			if (tag.equals(name)) return child.getTextContent();
		}
		return null;
	}

	private static String httpGet(URL url) throws IOException {
		HttpURLConnection connection = (HttpURLConnection) url.openConnection();
		try {
			connection.setConnectTimeout(P2pConstants.MAPPING_HTTP_TIMEOUT_MS);
			connection.setReadTimeout(P2pConstants.MAPPING_HTTP_TIMEOUT_MS);
			connection.setUseCaches(false);
			connection.setRequestProperty("Accept", "text/xml, application/xml, */*");
			int code = connection.getResponseCode();
			if (code / 100 != 2) throw new IOException("UPnP description HTTP " + code);
			InputStream input = connection.getInputStream();
			try {
				return readText(input, 512 * 1024);
			} finally {
				P2pUtil.closeQuietly(input);
			}
		} finally {
			connection.disconnect();
		}
	}

	private static String soapInvoke(Service service, String action, String arguments) throws IOException {
		HttpURLConnection connection = (HttpURLConnection) service.controlUrl.openConnection();
		try {
			connection.setConnectTimeout(P2pConstants.MAPPING_HTTP_TIMEOUT_MS);
			connection.setReadTimeout(P2pConstants.MAPPING_HTTP_TIMEOUT_MS);
			connection.setUseCaches(false);
			connection.setRequestMethod("POST");
			connection.setDoOutput(true);
			connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
			connection.setRequestProperty("SOAPAction", "\"" + service.serviceType + "#" + action + "\"");
			String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
					+ "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
					+ "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
					+ "<s:Body><u:" + action + " xmlns:u=\"" + service.serviceType + "\">"
					+ arguments
					+ "</u:" + action + "></s:Body></s:Envelope>";
			byte[] payload = body.getBytes(StandardCharsets.UTF_8);
			connection.setFixedLengthStreamingMode(payload.length);
			OutputStream output = connection.getOutputStream();
			try {
				output.write(payload);
			} finally {
				P2pUtil.closeQuietly(output);
			}
			int code = connection.getResponseCode();
			InputStream input = code / 100 == 2 ? connection.getInputStream() : connection.getErrorStream();
			String response;
			try {
				response = input != null ? readText(input, 64 * 1024) : "";
			} finally {
				P2pUtil.closeQuietly(input);
			}
			if (code / 100 != 2) {
				Matcher matcher = ERROR_CODE.matcher(response);
				String detail = matcher.find() ? "UPnP error " + matcher.group(1).trim() : "HTTP " + code;
				throw new IOException("UPnP " + action + " failed: " + detail);
			}
			return response;
		} finally {
			connection.disconnect();
		}
	}

	private static InetAddress readExternalAddress(Service service) throws IOException {
		String response = soapInvoke(service, "GetExternalIPAddress", "");
		Matcher matcher = EXTERNAL_IP.matcher(response);
		if (!matcher.find()) throw new IOException("UPnP response missing external address");
		String text = matcher.group(1).trim();
		InetAddress address = parseIpv4(text);
		if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress()) {
			throw new IOException("Invalid UPnP external address: " + text);
		}
		return address;
	}

	private static int createMapping(Service service, InetAddress internalClient, int internalPort,
			BooleanSupplier cancelled) throws IOException {
		int preferredExternal = internalPort;
		IOException last = null;
		for (int attempt = 0; attempt < PORT_MAPPING_ATTEMPTS; attempt++) {
			if (cancelled.getAsBoolean()) return -1;
			int externalPort = attempt == 0 ? preferredExternal : ThreadLocalRandom.current().nextInt(40000, 60000);
			try {
				soapInvoke(service, "AddPortMapping",
						mappingArgs(externalPort, internalClient, internalPort, P2pConstants.MAPPING_LEASE_SECONDS));
				return externalPort;
			} catch (IOException e) {
				last = e;
				Log.d(TAG, "UPnP AddPortMapping on port " + externalPort + " failed", e);
			}
		}
		if (last != null) throw last;
		return -1;
	}

	private static String mappingArgs(int externalPort, InetAddress internalClient, int internalPort, int leaseSeconds) {
		return "<NewRemoteHost></NewRemoteHost>"
				+ "<NewExternalPort>" + externalPort + "</NewExternalPort>"
				+ "<NewProtocol>TCP</NewProtocol>"
				+ "<NewInternalPort>" + internalPort + "</NewInternalPort>"
				+ "<NewInternalClient>" + internalClient.getHostAddress() + "</NewInternalClient>"
				+ "<NewEnabled>1</NewEnabled>"
				+ "<NewPortMappingDescription>YGOMobile P2P</NewPortMappingDescription>"
				+ "<NewLeaseDuration>" + leaseSeconds + "</NewLeaseDuration>";
	}

	private static void deleteMapping(Service service, int externalPort) {
		try {
			soapInvoke(service, "DeletePortMapping",
					"<NewRemoteHost></NewRemoteHost><NewExternalPort>" + externalPort
							+ "</NewExternalPort><NewProtocol>TCP</NewProtocol>");
		} catch (IOException | RuntimeException e) {
			Log.d(TAG, "UPnP DeletePortMapping failed", e);
		}
	}

	private static InetAddress parseIpv4(String text) {
		String[] parts = text.split("\\.", -1);
		if (parts.length != 4) return null;
		byte[] bytes = new byte[4];
		for (int i = 0; i < 4; i++) {
			String part = parts[i];
			if (part.isEmpty() || part.length() > 3) return null;
			int value = 0;
			for (int j = 0; j < part.length(); j++) {
				char c = part.charAt(j);
				if (c < '0' || c > '9') return null;
				value = value * 10 + (c - '0');
			}
			if (value > 255) return null;
			bytes[i] = (byte) value;
		}
		try {
			return InetAddress.getByAddress(bytes);
		} catch (UnknownHostException e) {
			return null;
		}
	}

	private static String readText(InputStream input, int limit) throws IOException {
		byte[] buffer = new byte[4096];
		java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
		int total = 0;
		int read;
		while (total < limit && (read = input.read(buffer, 0, Math.min(buffer.length, limit - total))) != -1) {
			output.write(buffer, 0, read);
			total += read;
		}
		return new String(output.toByteArray(), StandardCharsets.UTF_8);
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
			soapInvoke(service, "AddPortMapping", mappingArgs(externalPort, internalClient, internalPort, leaseSeconds));
			return true;
		} catch (IOException | RuntimeException e) {
			Log.w(TAG, "UPnP port mapping renewal failed", e);
			return false;
		}
	}

	@Override
	public synchronized void close() {
		if (closed) return;
		closed = true;
		deleteMapping(service, externalPort);
	}
}
