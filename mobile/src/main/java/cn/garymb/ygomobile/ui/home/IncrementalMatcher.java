package cn.garymb.ygomobile.ui.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 增量补丁候选筛选（纯 Java，不依赖 Android 框架，便于离线单测）：
 * 从 {@code ver_code.json} 收集与本机 versionName、目标 versionName 对得上的候选补丁（带 from_sha256 的优先），
 * 并给出“补丁是否允许下载”的门控判断——核心目标是绝不下载一份按旧包哈希就算得出合不上的补丁。
 */
final class IncrementalMatcher {

    private IncrementalMatcher() {
    }

    static final class Candidate {
        final String from;
        final String to;
        final String fromSha256;
        final String patchUrl;
        final String patchSha256;
        final long patchSize;

        Candidate(String from, String to, String fromSha256, String patchUrl, String patchSha256, long patchSize) {
            this.from = s(from);
            this.to = s(to);
            this.fromSha256 = s(fromSha256).toLowerCase(Locale.ROOT);
            this.patchUrl = s(patchUrl);
            this.patchSha256 = s(patchSha256).toLowerCase(Locale.ROOT);
            this.patchSize = patchSize;
        }

        boolean applicable(String currentVersionName, String targetVersion) {
            if (patchUrl.isEmpty() || from.isEmpty() || currentVersionName == null) {
                return false;
            }
            if (!from.equalsIgnoreCase(currentVersionName)) {
                return false;
            }
            return to.isEmpty() || targetVersion == null || targetVersion.isEmpty()
                    || to.equalsIgnoreCase(targetVersion);
        }

        boolean hasFromSha() {
            return !fromSha256.isEmpty();
        }
    }

    /**
     * 依次看 {@code incrementals} 数组（多基线，带 from_sha256）、{@code incremental} 单对象、
     * {@code ymp_link}（字符串或数组），只保留适用于本机当前版本与目标版本的条目；同一 patch 地址去重时
     * 优先保留带 {@code from_sha256} 的那条（客户端能在下载前直接比对本地旧包哈希）。
     */
    static List<Candidate> parse(String verCodeJson, String currentVersionName) {
        Map<String, Candidate> byUrl = new LinkedHashMap<>();
        if (verCodeJson == null || verCodeJson.trim().isEmpty()) {
            return new ArrayList<>();
        }
        JsonObject root = new JsonParser().parse(verCodeJson).getAsJsonObject();
        String target = optString(root, "versionname");

        JsonArray many = optArray(root, "incrementals");
        if (many != null) {
            for (JsonElement el : many) {
                if (el != null && el.isJsonObject()) {
                    add(byUrl, fromJsonObject(el.getAsJsonObject()), currentVersionName, target);
                }
            }
        }
        JsonObject single = optObject(root, "incremental");
        if (single != null) {
            add(byUrl, fromJsonObject(single), currentVersionName, target);
        }

        JsonElement link = root.get("ymp_link");
        if (link != null && link.isJsonArray()) {
            for (JsonElement el : link.getAsJsonArray()) {
                if (el != null && el.isJsonPrimitive()) {
                    add(byUrl, fromYmpLink(el.getAsString(), target), currentVersionName, target);
                }
            }
        } else if (link != null && link.isJsonPrimitive()) {
            add(byUrl, fromYmpLink(link.getAsString(), target), currentVersionName, target);
        }
        return new ArrayList<>(byUrl.values());
    }

    private static void add(Map<String, Candidate> byUrl, Candidate c, String currentVersionName, String target) {
        if (c == null || !c.applicable(currentVersionName, target)) {
            return;
        }
        Candidate old = byUrl.get(c.patchUrl);
        if (old == null || (!old.hasFromSha() && c.hasFromSha())) {
            byUrl.put(c.patchUrl, c);
        }
    }

    private static Candidate fromJsonObject(JsonObject o) {
        long size = -1;
        JsonElement sizeEl = o.get("patch_size");
        if (sizeEl != null && sizeEl.isJsonPrimitive()) {
            try {
                size = Long.parseLong(sizeEl.getAsString().trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return new Candidate(optString(o, "from"), optString(o, "to"), optString(o, "from_sha256"),
                optString(o, "patch"), optString(o, "patch_sha256"), size);
    }

    /**
     * 从 {@code YGOMobile_<from>_to_<to>.ymp}（或旧写法 {@code YGOMobile_<from>.ymp}）解析候选：
     * 带 to 时要求与目标版本一致，from 是否命中本机由 {@link Candidate#applicable} 统一判断。
     */
    static Candidate fromYmpLink(String url, String targetVersion) {
        String name = fileName(s(url));
        if (!name.toLowerCase(Locale.ROOT).endsWith(".ymp")) {
            return null;
        }
        String base = name.substring(0, name.length() - 4);
        if (base.toLowerCase(Locale.ROOT).startsWith("ygomobile_")) {
            base = base.substring("ygomobile_".length());
        }
        String from;
        String to = "";
        int idx = base.toLowerCase(Locale.ROOT).lastIndexOf("_to_");
        if (idx > 0) {
            from = base.substring(0, idx);
            to = base.substring(idx + "_to_".length());
            if (targetVersion != null && !targetVersion.isEmpty() && !to.equalsIgnoreCase(targetVersion)) {
                return null;
            }
        } else {
            from = base;
        }
        if (from.isEmpty()) {
            return null;
        }
        return new Candidate(from, to, "", s(url), "", -1);
    }

    /**
     * 下载前是否放行补丁（纯判定）：
     * <ul>
     *     <li>{@code probeStatus == 1}：92 字节补丁头已取到且 oldSize/oldSha256 与本机一致，放行；</li>
     *     <li>{@code probeStatus == 0}：预检明确不符（头不匹配、头损坏、URL 4xx），一律不放行；</li>
     *     <li>{@code probeStatus == -1}：服务器不支持 Range 或网络失败等未知情况，仅在 JSON 的 from_sha256
     *     非空且已等于本机 baseSha 时放行，否则宁可走全量也不盲下补丁。</li>
     * </ul>
     */
    static boolean allowDownloadAfterProbe(int probeStatus, String localBaseSha, String jsonFromSha256) {
        if (probeStatus == 1) {
            return true;
        }
        if (probeStatus == 0) {
            return false;
        }
        String local = localBaseSha == null ? "" : localBaseSha.trim();
        String json = jsonFromSha256 == null ? "" : jsonFromSha256.trim();
        return !local.isEmpty() && !json.isEmpty() && local.equalsIgnoreCase(json);
    }

    /** 传给下载服务保存的候选列表 JSON（进程被杀重建服务时按同一份列表恢复） */
    static String candidatesToJson(List<Candidate> list) {
        JsonArray arr = new JsonArray();
        if (list != null) {
            for (Candidate c : list) {
                if (c == null) {
                    continue;
                }
                JsonObject o = new JsonObject();
                o.addProperty("from", c.from);
                o.addProperty("to", c.to);
                o.addProperty("from_sha256", c.fromSha256);
                o.addProperty("patch", c.patchUrl);
                o.addProperty("patch_sha256", c.patchSha256);
                o.addProperty("patch_size", c.patchSize);
                arr.add(o);
            }
        }
        return arr.toString();
    }

    static List<Candidate> candidatesFromJson(String jsonText) {
        List<Candidate> out = new ArrayList<>();
        if (jsonText == null || jsonText.trim().isEmpty()) {
            return out;
        }
        try {
            JsonElement el = new JsonParser().parse(jsonText);
            if (el != null && el.isJsonArray()) {
                for (JsonElement one : el.getAsJsonArray()) {
                    if (one != null && one.isJsonObject()) {
                        JsonObject o = one.getAsJsonObject();
                        Candidate c = fromJsonObject(o);
                        if (!c.patchUrl.isEmpty()) {
                            out.add(c);
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            out.clear();
        }
        return out;
    }

    private static JsonArray optArray(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && el.isJsonArray() ? el.getAsJsonArray() : null;
    }

    private static JsonObject optObject(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static String optString(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : "";
    }

    private static String s(String s) {
        return s == null ? "" : s.trim();
    }

    private static String fileName(String url) {
        if (url.isEmpty()) {
            return "";
        }
        String path = url.trim();
        int cut = path.indexOf('?');
        if (cut >= 0) {
            path = path.substring(0, cut);
        }
        cut = path.indexOf('#');
        if (cut >= 0) {
            path = path.substring(0, cut);
        }
        cut = path.lastIndexOf('/');
        String name = cut >= 0 ? path.substring(cut + 1) : path;
        try {
            return URLDecoder.decode(name, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return name;
        }
    }
}
