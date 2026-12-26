package cn.garymb.ygomobile.utils;

import java.util.Locale;

/**
 * MyCard CDN API 访问入口：把已废弃的 TX 固定源站域名改写到 CDN API 的 302 接口。
 *
 * <p>背景：{@code cdntx.moecube.com} 与 {@code cdn02.moecube.com:444} 都是同一套 TX 资
 * 源桶（先行卡包/版本文件/卡图/lflist）的固定入口，已被 MyCard 标记为 deprecated，不再保
 * 证可用。客户端唯一受支持的访问入口是 MyCard CDN API：
 * <ul>
 *     <li>普通资源走 HTTP 302：{@code https://sapi.moecube.com:444/cdn/<原资源路径>}，
 *     保留路径编码与查询参数，由服务端按可用性分配节点、客户端跟随重定向；每次独立请求
 *     都从该入口发起，不缓存重定向目标，节点被移除后下一次请求自然换到可用节点；</li>
 *     <li>其他来源的主机（{@code ygom.top}、{@code raw.githubusercontent.com}、
 *     {@code sapi.moecube.com} 等）原样返回。</li>
 * </ul>
 */
public final class TxEndpoint {

    /** MyCard CDN API 的 302 入口前缀：把原资源路径（含编码）与查询参数直接接在其后即可。 */
    public static final String CDN_API_PREFIX = "https://sapi.moecube.com:444/cdn";

    /** 已废弃、需要改写到 CDN API 的固定 authority（带/不带端口两种写法）。 */
    private static final String[] LEGACY_AUTHORITIES = {
            "cdntx.moecube.com",
            "cdn02.moecube.com:444",
            "cdn02.moecube.com"
    };

    private TxEndpoint() {
    }

    /**
     * 把 URL 里已废弃的固定源站（cdntx / cdn02）改写到 MyCard CDN API 的 302 入口
     * {@code https://sapi.moecube.com:444/cdn/<原路径>[?query]}：路径编码与查询参数原样保留，由服务端
     * 分配可用节点、客户端跟随重定向；其他主机（ygom.top、sapi.moecube.com、raw.githubusercontent.com
     * 等）原样返回。每次独立请求都从该入口发起，不缓存重定向目标，节点被移除后下一次请求自然换到可用节点。
     * 调用方仍应继续用<b>原始</b> URL 作为缓存/ETag 的键，避免入口切换导致键漂移。
     */
    public static String toCdnApi(String url) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) {
            return url;
        }
        int authorityStart = schemeEnd + 3;
        int authorityEnd = url.length();
        for (int i = authorityStart; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                authorityEnd = i;
                break;
            }
        }
        String authority = url.substring(authorityStart, authorityEnd).toLowerCase(Locale.ROOT);
        for (String legacy : LEGACY_AUTHORITIES) {
            if (legacy.equals(authority)) {
                // 原路径（含编码）、查询串与片段原样接在 302 入口前缀后
                return CDN_API_PREFIX + url.substring(authorityEnd);
            }
        }
        return url;
    }
}
