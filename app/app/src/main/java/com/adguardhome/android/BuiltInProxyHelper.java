package com.adguardhome.android;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Self-contained root helper invoked by aghbox via app_process.
 * Handles safe box.config/config.yaml updates (Unix-socket controller, zero unused ports),
 * subscription & per-app sync, and reversible AdGuard Home DNS synergy.
 */
public final class BuiltInProxyHelper {
    private static final String SUBS_BEGIN = "# >>> AGH_PROXY_SUBS_BEGIN >>>";
    private static final String SUBS_END = "# <<< AGH_PROXY_SUBS_END <<<";
    private static final String TUN_PKG_BEGIN = "# >>> AGH_TUN_PACKAGES_BEGIN >>>";
    private static final String TUN_PKG_END = "# <<< AGH_TUN_PACKAGES_END <<<";
    private static final String UNIX_SOCK_PATH = "/data/adb/agh/proxy/run/mihomo.sock";
    private static final String DEFAULT_UA = "ClashMetaForAndroid/2.11.2.Meta";
    private static final Pattern APP_ENTRY = Pattern.compile("^([0-9]{1,5}):([a-zA-Z0-9_.]{1,255})$");
    private static final Pattern IPV4 = Pattern.compile("^((25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.){3}(25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)$");
    private static final Set<Integer> RESERVED_PORTS = new HashSet<>(Arrays.asList(3000, 3001, 5353, 1053, 1536, 7891));

    private BuiltInProxyHelper() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("missing command");
        }
        String cmd = args[0];
        switch (cmd) {
            case "config-set":
                requireArgs(args, 6);
                configSet(Paths.get(args[1]), Paths.get(args[2]), Paths.get(args[3]), Paths.get(args[4]), args[5]);
                System.out.println("saved");
                break;
            case "subs-set":
                requireArgs(args, 5);
                subsSet(Paths.get(args[1]), Paths.get(args[2]), Paths.get(args[3]), args[4]);
                System.out.println("saved");
                break;
            case "subs-fetch-profile":
                requireArgs(args, 5);
                SubscriptionEntry feed = readSubscriptions(Paths.get(args[1])).get(Integer.parseInt(args[3]));
                String agent = readBoxConfig(Paths.get(args[2])).get("user_agent");
                String file = feedFile(feed.url);
                String profile = "mode: direct\ndns:\n  enable: false\nproxy-providers:\n  fetch:\n"
                        + "    type: http\n    proxy: DIRECT\n    url: \"" + escapeDoubleQuoted(feed.url)
                        + "\"\n    path: \"./" + file + "\"\n    header:\n      User-Agent:\n      - \""
                        + escapeDoubleQuoted(agent == null || agent.isEmpty() ? DEFAULT_UA : agent)
                        + "\"\nproxy-groups:\n  - name: preview\n    type: select\n    use: [fetch]\n";
                writeAtomic(Paths.get(args[4]), profile);
                System.out.println(file);
                break;
            case "subs-sync":
                requireArgs(args, 4);
                subsSync(Paths.get(args[1]), Paths.get(args[2]), Paths.get(args[3]));
                System.out.println("synced");
                break;
            case "sync-all":
                requireArgs(args, 5);
                syncYamlWithConfig(Paths.get(args[2]), readBoxConfig(Paths.get(args[1])), Paths.get(args[3]), Paths.get(args[4]));
                System.out.println("synced");
                break;
            case "apps-set":
                requireArgs(args, 5);
                appsSet(Paths.get(args[1]), Paths.get(args[2]), Paths.get(args[3]), args[4]);
                System.out.println("saved");
                break;
            case "rules-set":
                requireArgs(args, 3);
                rulesSet(Paths.get(args[1]), args[2]);
                System.out.println("saved");
                break;
            case "agh-synergy-enable":
                requireArgs(args, 4);
                aghSynergyEnable(Paths.get(args[1]), Paths.get(args[2]), parsePortStrict(args[3], false));
                System.out.println("synergy-active");
                break;
            case "agh-synergy-disable":
                requireArgs(args, 3);
                aghSynergyDisable(Paths.get(args[1]), Paths.get(args[2]));
                System.out.println("synergy-restored");
                break;
            case "enable-redir-fallback":
                requireArgs(args, 3);
                enableRedirFallback(Paths.get(args[1]), parsePortStrict(args[2], false));
                System.out.println("ok");
                break;
            default:
                throw new IllegalArgumentException("unknown command: " + cmd);
        }
    }

    private static void requireArgs(String[] args, int count) {
        if (args.length != count) {
            throw new IllegalArgumentException("invalid argument count for " + args[0]);
        }
    }

    static void enableRedirFallback(Path yamlPath, int redirPort) throws IOException {
        if (!Files.isRegularFile(yamlPath)) return;
        List<String> lines = new ArrayList<>(Files.readAllLines(yamlPath, StandardCharsets.UTF_8));
        replaceTopLevelScalar(lines, "redir-port", String.valueOf(redirPort));
        replaceTopLevelScalar(lines, "tproxy-port", "0");
        writeAtomic(yamlPath, joinLines(lines));
    }

    // -------------------------------------------------------------------------
    // box.config & config.yaml management
    // -------------------------------------------------------------------------
    static Map<String, String> defaultBoxConfig() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("proxy_method", "TPROXY");
        map.put("proxy_mode", "blacklist");
        map.put("ipv6", "enable");
        map.put("enable_ap_proxy", "true");
        map.put("ap_bypass_dns", "223.5.5.5");
        map.put("auto_start", "false");
        map.put("mixed_port", "0");
        map.put("redir_port", "7891");
        map.put("tproxy_port", "1536");
        map.put("dns_port", "1053");
        map.put("tun_device", "agh_meta");
        map.put("allow_lan", "false");
        map.put("user_agent", DEFAULT_UA);
        return map;
    }

    static Map<String, String> readBoxConfig(Path file) throws IOException {
        Map<String, String> cfg = defaultBoxConfig();
        if (!Files.isRegularFile(file)) return cfg;
        for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim();
            if (!cfg.containsKey(key)) continue;
            String val = unquote(line.substring(eq + 1).trim());
            cfg.put(key, val);
        }
        return cfg;
    }

    static void writeBoxConfig(Path file, Map<String, String> cfg) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : cfg.entrySet()) {
            sb.append(entry.getKey()).append("=\"").append(escapeDoubleQuoted(entry.getValue())).append("\"\n");
        }
        writeAtomic(file, sb.toString());
    }

    static void configSet(Path boxConfig, Path yamlPath, Path subsTsv, Path appsList, String base64Payload) throws IOException {
        Map<String, String> cfg = readBoxConfig(boxConfig);
        String decoded = new String(decodeBase64(base64Payload), StandardCharsets.UTF_8);
        for (String raw : decoded.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("invalid-config-line");
            String key = line.substring(0, eq).trim();
            String val = line.substring(eq + 1).trim();
            validateConfigEntry(key, val);
            cfg.put(key, val);
        }
        writeBoxConfig(boxConfig, cfg);
        if (Files.isRegularFile(yamlPath)) {
            syncYamlWithConfig(yamlPath, cfg, subsTsv, appsList);
        }
    }

    private static void validateConfigEntry(String key, String val) {
        switch (key) {
            case "proxy_method":
                if (!("TPROXY".equals(val) || "REDIRECT".equals(val) || "MIXED".equals(val) || "TUN".equals(val))) {
                    throw new IllegalArgumentException("invalid-proxy-method");
                }
                break;
            case "proxy_mode":
                if (!("blacklist".equals(val) || "whitelist".equals(val) || "global".equals(val))) {
                    throw new IllegalArgumentException("invalid-proxy-mode");
                }
                break;
            case "ipv6":
                if (!("enable".equals(val) || "disable".equals(val))) {
                    throw new IllegalArgumentException("invalid-ipv6");
                }
                break;
            case "enable_ap_proxy":
            case "auto_start":
            case "allow_lan":
                if (!("true".equals(val) || "false".equals(val))) {
                    throw new IllegalArgumentException("invalid-boolean");
                }
                break;
            case "mixed_port":
                if (!"0".equals(val)) {
                    parsePortStrict(val, true);
                }
                break;
            case "ap_bypass_dns":
                if (!val.isEmpty() && !IPV4.matcher(val).matches()) {
                    throw new IllegalArgumentException("invalid-ap-dns");
                }
                break;
            case "user_agent":
                if (val.isEmpty() || val.length() > 120) {
                    throw new IllegalArgumentException("invalid-user-agent");
                }
                for (int i = 0; i < val.length(); i++) {
                    char c = val.charAt(i);
                    if (c < 0x20 || c >= 0x7F || c == '"' || c == '\'' || c == '\\' || c == '$' || c == '`') {
                        throw new IllegalArgumentException("invalid-user-agent");
                    }
                }
                break;
            default:
                throw new IllegalArgumentException("unsupported-config-key: " + key);
        }
    }

    private static int parsePortStrict(String value, boolean checkReserved) {
        if (value == null || !value.matches("[0-9]{1,5}")) {
            throw new IllegalArgumentException("invalid-port");
        }
        int port = Integer.parseInt(value);
        int min = checkReserved ? 1024 : 1;
        if (port < min || port > 65535) {
            throw new IllegalArgumentException("invalid-port");
        }
        if (checkReserved && RESERVED_PORTS.contains(port)) {
            throw new IllegalArgumentException("port-conflict");
        }
        return port;
    }

    static void syncYamlWithConfig(Path yamlPath, Map<String, String> cfg, Path subsTsv, Path appsList) throws IOException {
        List<String> lines = new ArrayList<>(Files.readAllLines(yamlPath, StandardCharsets.UTF_8));
        boolean ipv6Enabled = "enable".equals(cfg.get("ipv6"));
        boolean allowLan = "true".equals(cfg.get("allow_lan"));
        boolean apProxy = "true".equals(cfg.get("enable_ap_proxy"));
        String method = cfg.get("proxy_method");
        boolean tunEnabled = "TUN".equals(method) || "MIXED".equals(method);
        String activeTproxy = "TPROXY".equals(method) ? cfg.get("tproxy_port") : "0";
        String activeRedir = ("REDIRECT".equals(method) || "MIXED".equals(method)) ? cfg.get("redir_port") : "0";
        String dnsBind = (apProxy ? "0.0.0.0:" : "127.0.0.1:") + cfg.get("dns_port");

        replaceTopLevelScalar(lines, "mixed-port", cfg.get("mixed_port"));
        replaceTopLevelScalar(lines, "redir-port", activeRedir);
        replaceTopLevelScalar(lines, "tproxy-port", activeTproxy);
        replaceTopLevelScalar(lines, "ipv6", String.valueOf(ipv6Enabled));
        replaceTopLevelScalar(lines, "allow-lan", String.valueOf(allowLan));
        removeTopLevelKey(lines, "external-controller");
        removeTopLevelKey(lines, "external-ui");
        removeTopLevelKey(lines, "external-ui-url");
        replaceTopLevelScalar(lines, "external-controller-unix", UNIX_SOCK_PATH);

        replaceSectionScalar(lines, "tun", "enable", String.valueOf(tunEnabled));
        replaceSectionScalar(lines, "tun", "device", cfg.get("tun_device"));
        replaceSectionScalar(lines, "dns", "ipv6", String.valueOf(ipv6Enabled));
        replaceSectionScalar(lines, "dns", "listen", dnsBind);

        List<String> apps = readAppsList(appsList);
        replaceMarkerBlock(lines, TUN_PKG_BEGIN, TUN_PKG_END, buildTunPackageLines(cfg.get("proxy_mode"), apps));

        List<SubscriptionEntry> subs = readSubscriptions(subsTsv);
        replaceMarkerBlock(lines, SUBS_BEGIN, SUBS_END, buildSubscriptionBlock(subs, cfg.get("user_agent")));

        writeAtomic(yamlPath, joinLines(lines));
    }

    // -------------------------------------------------------------------------
    // Subscriptions
    // -------------------------------------------------------------------------
    static final class SubscriptionEntry {
        final String name;
        final String url;
        final boolean enabled;
        final String prefix;

        SubscriptionEntry(String name, String url, boolean enabled, String prefix) {
            this.name = name;
            this.url = url;
            this.enabled = enabled;
            this.prefix = prefix;
        }
    }

    static List<SubscriptionEntry> readSubscriptions(Path subsTsv) throws IOException {
        List<SubscriptionEntry> list = new ArrayList<>();
        if (subsTsv == null || !Files.isRegularFile(subsTsv)) return list;
        for (String raw : Files.readAllLines(subsTsv, StandardCharsets.UTF_8)) {
            if (raw.trim().isEmpty()) continue;
            String[] parts = raw.split("\t", -1);
            if (parts.length < 2) continue;
            String name = sanitizeSingleLine(parts[0], 48);
            String url = parts[1].trim();
            boolean enabled = parts.length < 3 || !"0".equals(parts[2].trim());
            String prefix = parts.length >= 4 ? sanitizeSingleLine(parts[3], 24) : "";
            if (!isValidHttpUrl(url)) continue;
            if (name.isEmpty()) name = "订阅 " + (list.size() + 1);
            list.add(new SubscriptionEntry(name, url, enabled, prefix));
        }
        return list;
    }

    static void subsSet(Path subsTsv, Path yamlPath, Path boxConfig, String base64Tsv) throws IOException {
        String decoded = new String(decodeBase64(base64Tsv), StandardCharsets.UTF_8);
        List<SubscriptionEntry> entries = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();
        for (String raw : decoded.split("\\r?\\n")) {
            if (raw.trim().isEmpty()) continue;
            String[] parts = raw.split("\t", -1);
            if (parts.length < 2) throw new IllegalArgumentException("invalid-subscription-format");
            String name = sanitizeSingleLine(parts[0], 48);
            String url = parts[1].trim();
            boolean enabled = parts.length < 3 || !"0".equals(parts[2].trim());
            String prefix = parts.length >= 4 ? sanitizeSingleLine(parts[3], 24) : "";
            if (!isValidHttpUrl(url)) throw new IllegalArgumentException("invalid-url");
            if (!seenUrls.add(url)) continue;
            if (name.isEmpty()) name = "订阅 " + (entries.size() + 1);
            entries.add(new SubscriptionEntry(name, url, enabled, prefix));
        }
        StringBuilder tsv = new StringBuilder();
        for (SubscriptionEntry e : entries) {
            tsv.append(e.name).append('\t')
               .append(e.url).append('\t')
               .append(e.enabled ? "1" : "0").append('\t')
               .append(e.prefix).append('\n');
        }
        writeAtomic(subsTsv, tsv.toString());
        subsSync(subsTsv, yamlPath, boxConfig);
    }

    static void subsSync(Path subsTsv, Path yamlPath, Path boxConfig) throws IOException {
        if (!Files.isRegularFile(yamlPath)) return;
        Map<String, String> cfg = readBoxConfig(boxConfig);
        List<SubscriptionEntry> entries = readSubscriptions(subsTsv);
        List<String> lines = new ArrayList<>(Files.readAllLines(yamlPath, StandardCharsets.UTF_8));
        replaceMarkerBlock(lines, SUBS_BEGIN, SUBS_END, buildSubscriptionBlock(entries, cfg.get("user_agent")));
        writeAtomic(yamlPath, joinLines(lines));
    }

    private static String feedFile(String url) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder("feed-");
            for (int i = 0; i < 16; i++) name.append(Integer.toHexString(256 + (digest[i] & 255)).substring(1));
            return name + ".yaml";
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static List<String> buildSubscriptionBlock(List<SubscriptionEntry> entries, String userAgent) {
        String ua = (userAgent == null || userAgent.trim().isEmpty()) ? DEFAULT_UA : userAgent.trim();
        List<SubscriptionEntry> active = new ArrayList<>();
        for (SubscriptionEntry e : entries) {
            if (e.enabled) active.add(e);
        }
        List<String> out = new ArrayList<>();
        out.add("p: &p");
        out.add("  type: http");
        out.add("  interval: *Time");
        out.add("  health-check:");
        out.add("    enable: true");
        out.add("    url: https://www.gstatic.com/generate_204");
        out.add("    interval: 300");
        out.add("  proxy: DIRECT");
        out.add("  header:");
        out.add("    User-Agent:");
        out.add("      - \"" + escapeDoubleQuoted(ua) + "\"");
        if (active.isEmpty()) {
            out.add("A: &A");
            out.add("  proxies:");
            out.add("    - 🌐 本机·本地直连");
            out.add("All: &All");
            out.add("  type: url-test");
            out.add("  proxies:");
            out.add("    - 🌐 本机·本地直连");
            out.add("proxy-providers: {}");
            return out;
        }
        List<String> providerIds = new ArrayList<>();
        for (int i = 0; i < active.size(); i++) {
            providerIds.add("sub-" + (i + 1));
        }
        out.add("A: &A");
        out.add("  filter: \"^(?!.*(套餐|重置|剩余|到期|订阅|群|账户|流量|有效期|时间|官网|失联|余额)).*$\"");
        out.add("  use:");
        for (String id : providerIds) {
            out.add("    - \"" + id + "\"");
        }
        out.add("All: &All");
        out.add("  type: url-test");
        out.add("  use:");
        for (String id : providerIds) {
            out.add("    - \"" + id + "\"");
        }
        out.add("proxy-providers:");
        for (int i = 0; i < active.size(); i++) {
            SubscriptionEntry e = active.get(i);
            String id = providerIds.get(i);
            out.add("  \"" + id + "\":");
            out.add("    <<: *p");
            out.add("    override:");
            String prefix = (active.size() > 1 ? "[" + (i + 1) + "] " : "") + e.prefix;
            if (!prefix.isEmpty()) {
                out.add("      additional-prefix: \"" + escapeDoubleQuoted(prefix) + "\"");
            }
            out.add("      <<: *proxy_fp");
            out.add("    path: \"./proxies/" + feedFile(e.url) + "\"");
            out.add("    url: \"" + escapeDoubleQuoted(e.url) + "\"");
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Per-app proxy rules (apps.list & TUN exclude/include-package)
    // -------------------------------------------------------------------------
    static List<String> readAppsList(Path appsList) throws IOException {
        List<String> list = new ArrayList<>();
        if (appsList == null || !Files.isRegularFile(appsList)) return list;
        for (String raw : Files.readAllLines(appsList, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (APP_ENTRY.matcher(line).matches() && !list.contains(line)) {
                list.add(line);
            }
        }
        return list;
    }

    static void appsSet(Path appsList, Path yamlPath, Path boxConfig, String base64Lines) throws IOException {
        String decoded = new String(decodeBase64(base64Lines), StandardCharsets.UTF_8);
        List<String> valid = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : decoded.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (!APP_ENTRY.matcher(line).matches()) {
                throw new IllegalArgumentException("invalid-app-entry");
            }
            if (seen.add(line)) valid.add(line);
        }
        StringBuilder sb = new StringBuilder();
        for (String line : valid) sb.append(line).append('\n');
        writeAtomic(appsList, sb.toString());

        if (Files.isRegularFile(yamlPath)) {
            Map<String, String> cfg = readBoxConfig(boxConfig);
            List<String> lines = new ArrayList<>(Files.readAllLines(yamlPath, StandardCharsets.UTF_8));
            replaceMarkerBlock(lines, TUN_PKG_BEGIN, TUN_PKG_END, buildTunPackageLines(cfg.get("proxy_mode"), valid));
            writeAtomic(yamlPath, joinLines(lines));
        }
    }

    static List<String> buildTunPackageLines(String proxyMode, List<String> appEntries) {
        if ("global".equals(proxyMode) || appEntries.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> packages = new LinkedHashSet<>();
        for (String entry : appEntries) {
            Matcher m = APP_ENTRY.matcher(entry);
            if (m.matches()) packages.add(m.group(2));
        }
        if (packages.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        out.add("whitelist".equals(proxyMode) ? "  include-package:" : "  exclude-package:");
        for (String pkg : packages) {
            out.add("    - " + pkg);
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Custom proxy rules list
    // -------------------------------------------------------------------------
    static void rulesSet(Path rulesFile, String base64Text) throws IOException {
        String decoded = new String(decodeBase64(base64Text), StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        for (String raw : decoded.split("\\r?\\n")) {
            if (raw.indexOf('\0') >= 0) throw new IllegalArgumentException("invalid-rules-content");
            sb.append(raw).append('\n');
        }
        writeAtomic(rulesFile, sb.toString());
    }

    // -------------------------------------------------------------------------
    // AdGuard Home DNS Synergy (AGH filters ads -> Mihomo splits & prevents DNS poisoning)
    // -------------------------------------------------------------------------
    static void aghSynergyEnable(Path aghYaml, Path backupFile, int mihomoDnsPort) throws IOException {
        int port = readAghHttpPort(aghYaml);
        String mihomoTarget = "127.0.0.1:" + mihomoDnsPort;
        AghHttpSession agh = new AghHttpSession(port);
        String infoJson = agh.request("GET", "/control/dns_info", null);

        List<String> currentUpstreams = parseJsonStringArray(infoJson, "upstream_dns");
        List<String> currentFallbacks = parseJsonStringArray(infoJson, "fallback_dns");
        String currentMode = parseJsonString(infoJson, "upstream_mode");
        int currentCacheTtlMin = parseJsonInt(infoJson, "cache_ttl_min", 600);

        boolean alreadySynergy = currentUpstreams.size() == 1 && mihomoTarget.equals(currentUpstreams.get(0));
        if (!Files.isRegularFile(backupFile) && !alreadySynergy) {
            StringBuilder backup = new StringBuilder();
            backup.append("mode=").append(currentMode == null ? "load_balance" : currentMode).append('\n');
            backup.append("cache_ttl_min=").append(currentCacheTtlMin).append('\n');
            for (String u : currentUpstreams) backup.append("upstream=").append(u).append('\n');
            for (String f : currentFallbacks) backup.append("fallback=").append(f).append('\n');
            writeAtomic(backupFile, backup.toString());
        }

        String payload = "{"
                + "\"upstream_dns\":[\"" + escapeJson(mihomoTarget) + "\"],"
                + "\"fallback_dns\":[],"
                + "\"cache_ttl_min\":0"
                + "}";
        agh.request("POST", "/control/dns_config", payload);
        try {
            agh.request("POST", "/control/cache_clear", "{}");
        } catch (IOException ignored) {
        }
    }

    static void aghSynergyDisable(Path aghYaml, Path backupFile) throws IOException {
        if (!Files.isRegularFile(backupFile)) {
            return;
        }
        List<String> upstreams = new ArrayList<>();
        List<String> fallbacks = new ArrayList<>();
        String mode = "load_balance";
        int cacheTtlMin = 600;
        for (String line : Files.readAllLines(backupFile, StandardCharsets.UTF_8)) {
            if (line.startsWith("upstream=")) {
                String v = line.substring("upstream=".length()).trim();
                if (!v.isEmpty()) upstreams.add(v);
            } else if (line.startsWith("fallback=")) {
                String v = line.substring("fallback=".length()).trim();
                if (!v.isEmpty()) fallbacks.add(v);
            } else if (line.startsWith("mode=")) {
                String v = line.substring("mode=".length()).trim();
                if (!v.isEmpty()) mode = v;
            } else if (line.startsWith("cache_ttl_min=")) {
                try {
                    cacheTtlMin = Integer.parseInt(line.substring("cache_ttl_min=".length()).trim());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (upstreams.isEmpty()) {
            upstreams.add("https://1.12.12.12/dns-query");
            upstreams.add("https://120.53.53.53/dns-query");
        }

        boolean restoredViaApi = false;
        try {
            int port = readAghHttpPort(aghYaml);
            AghHttpSession agh = new AghHttpSession(port);
            String payload = "{"
                    + "\"upstream_dns\":" + toJsonStringArray(upstreams) + ","
                    + "\"fallback_dns\":" + toJsonStringArray(fallbacks) + ","
                    + "\"upstream_mode\":\"" + escapeJson(mode) + "\","
                    + "\"cache_ttl_min\":" + cacheTtlMin
                    + "}";
            agh.request("POST", "/control/dns_config", payload);
            try {
                agh.request("POST", "/control/cache_clear", "{}");
            } catch (IOException ignored) {
            }
            restoredViaApi = true;
        } catch (IOException ignored) {
        }

        if (!restoredViaApi && Files.isRegularFile(aghYaml)) {
            restoreAghYamlOffline(aghYaml, upstreams, fallbacks, mode, cacheTtlMin);
        }
        Files.deleteIfExists(backupFile);
    }

    static void restoreAghYamlOffline(Path aghYaml, List<String> upstreams, List<String> fallbacks,
                                      String mode, int cacheTtlMin) throws IOException {
        List<String> lines = new ArrayList<>(Files.readAllLines(aghYaml, StandardCharsets.UTF_8));
        replaceSectionList(lines, "dns", "upstream_dns", upstreams);
        replaceSectionList(lines, "dns", "fallback_dns", fallbacks);
        replaceSectionScalar(lines, "dns", "upstream_mode", mode);
        replaceSectionScalar(lines, "dns", "cache_ttl_min", String.valueOf(cacheTtlMin));
        writeAtomic(aghYaml, joinLines(lines));
    }

    static int readAghHttpPort(Path aghYaml) throws IOException {
        if (!Files.isRegularFile(aghYaml)) return 3000;
        boolean inHttp = false;
        for (String line : Files.readAllLines(aghYaml, StandardCharsets.UTF_8)) {
            if (!line.isEmpty() && !Character.isWhitespace(line.charAt(0))) {
                inHttp = line.startsWith("http:");
                continue;
            }
            if (inHttp && line.startsWith("  address:")) {
                int colon = line.lastIndexOf(':');
                if (colon > 0) {
                    String digits = line.substring(colon + 1).replaceAll("[^0-9]", "");
                    if (!digits.isEmpty()) {
                        int parsed = Integer.parseInt(digits);
                        if (parsed >= 1 && parsed <= 65535) return parsed;
                    }
                }
            }
        }
        return 3000;
    }

    // -------------------------------------------------------------------------
    // Minimal AGH HTTP client (mirrors ApiClient.java Basic + Cookie login)
    // -------------------------------------------------------------------------
    private static final class AghHttpSession {
        private static final String BASIC_AUTH = "Basic cm9vdDpyb290"; // root:root
        private final int port;
        private boolean loggedIn;

        AghHttpSession(int port) {
            this.port = port;
            CookieHandler.setDefault(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        }

        String request(String method, String path, String jsonBody) throws IOException {
            return requestInternal(method, path, jsonBody, true);
        }

        private String requestInternal(String method, String path, String jsonBody, boolean retryAuth) throws IOException {
            HttpURLConnection conn = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Authorization", BASIC_AUTH);
            conn.setInstanceFollowRedirects(false);
            if (jsonBody != null) {
                byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setFixedLengthStreamingMode(bytes.length);
                conn.getOutputStream().write(bytes);
            }
            int code = conn.getResponseCode();
            String resp = readStream(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            conn.disconnect();
            if ((code == 401 || code == 403 || code == 302) && retryAuth && login()) {
                return requestInternal(method, path, jsonBody, false);
            }
            if (code < 200 || code >= 300) {
                throw new IOException("AGH HTTP " + code + (resp.isEmpty() ? "" : ": " + resp));
            }
            return resp;
        }

        private boolean login() {
            if (loggedIn) return false;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/control/login").openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(2500);
                conn.setReadTimeout(3500);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                byte[] bytes = "{\"name\":\"root\",\"password\":\"root\"}".getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                conn.getOutputStream().write(bytes);
                int code = conn.getResponseCode();
                readStream(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                loggedIn = code >= 200 && code < 300;
                return loggedIn;
            } catch (IOException ignored) {
                return false;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    }

    // -------------------------------------------------------------------------
    // YAML & JSON utility helpers
    // -------------------------------------------------------------------------
    private static void removeTopLevelKey(List<String> lines, String key) {
        String prefix = key + ":";
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (lines.get(i).startsWith(prefix)) {
                lines.remove(i);
            }
        }
    }

    private static void replaceTopLevelScalar(List<String> lines, String key, String value) {
        String prefix = key + ":";
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith(prefix)) {
                lines.set(i, key + ": " + value);
                return;
            }
        }
        lines.add(0, key + ": " + value);
    }

    private static void replaceSectionScalar(List<String> lines, String section, String key, String value) {
        int start = findTopLevelSection(lines, section);
        if (start < 0) return;
        int end = sectionEnd(lines, start);
        String prefix = "  " + key + ":";
        for (int i = start + 1; i < end; i++) {
            if (lines.get(i).startsWith(prefix)) {
                lines.set(i, "  " + key + ": " + value);
                return;
            }
        }
        lines.add(start + 1, "  " + key + ": " + value);
    }

    private static void replaceSectionList(List<String> lines, String section, String key, List<String> values) {
        int start = findTopLevelSection(lines, section);
        if (start < 0) return;
        int end = sectionEnd(lines, start);
        String prefix = "  " + key + ":";
        for (int i = start + 1; i < end; i++) {
            if (lines.get(i).startsWith(prefix)) {
                int itemEnd = i + 1;
                while (itemEnd < end) {
                    String next = lines.get(itemEnd);
                    String trimmed = next.trim();
                    if (!trimmed.isEmpty() && !trimmed.startsWith("#") && indentation(next) <= 2) break;
                    itemEnd++;
                }
                for (int r = itemEnd - 1; r >= i; r--) lines.remove(r);
                if (values.isEmpty()) {
                    lines.add(i, "  " + key + ": []");
                } else {
                    lines.add(i, "  " + key + ":");
                    for (int k = 0; k < values.size(); k++) {
                        lines.add(i + 1 + k, "    - " + values.get(k));
                    }
                }
                return;
            }
        }
    }

    private static int findTopLevelSection(List<String> lines, String section) {
        String prefix = section + ":";
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.equals(prefix) || line.startsWith(prefix + " ")) return i;
        }
        return -1;
    }

    private static int sectionEnd(List<String> lines, int start) {
        for (int i = start + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#") && indentation(line) == 0) {
                return i;
            }
        }
        return lines.size();
    }

    private static int indentation(String line) {
        int n = 0;
        while (n < line.length() && line.charAt(n) == ' ') n++;
        return n;
    }

    private static void replaceMarkerBlock(List<String> lines, String beginMarker, String endMarker, List<String> body) {
        int begin = -1;
        int end = -1;
        for (int i = 0; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (begin < 0 && beginMarker.equals(t)) {
                begin = i;
            } else if (begin >= 0 && endMarker.equals(t)) {
                end = i;
                break;
            }
        }
        if (begin < 0 || end < 0) {
            return;
        }
        for (int i = end - 1; i > begin; i--) {
            lines.remove(i);
        }
        lines.addAll(begin + 1, body);
    }

    static List<String> parseJsonStringArray(String json, String field) {
        List<String> out = new ArrayList<>();
        int keyPos = json.indexOf("\"" + field + "\"");
        if (keyPos < 0) return out;
        int colon = json.indexOf(':', keyPos + field.length() + 2);
        if (colon < 0) return out;
        int pos = skipWs(json, colon + 1);
        if (pos >= json.length() || json.charAt(pos) != '[') return out;
        pos++;
        while (pos < json.length()) {
            pos = skipWs(json, pos);
            if (pos >= json.length() || json.charAt(pos) == ']') break;
            if (json.charAt(pos) == '"') {
                StringBuilder sb = new StringBuilder();
                pos = readJsonString(json, pos, sb);
                out.add(sb.toString());
            } else {
                while (pos < json.length() && json.charAt(pos) != ',' && json.charAt(pos) != ']') pos++;
            }
            pos = skipWs(json, pos);
            if (pos < json.length() && json.charAt(pos) == ',') pos++;
        }
        return out;
    }

    static String parseJsonString(String json, String field) {
        int keyPos = json.indexOf("\"" + field + "\"");
        if (keyPos < 0) return null;
        int colon = json.indexOf(':', keyPos + field.length() + 2);
        if (colon < 0) return null;
        int pos = skipWs(json, colon + 1);
        if (pos >= json.length() || json.charAt(pos) != '"') return null;
        StringBuilder sb = new StringBuilder();
        readJsonString(json, pos, sb);
        return sb.toString();
    }

    static int parseJsonInt(String json, String field, int fallback) {
        int keyPos = json.indexOf("\"" + field + "\"");
        if (keyPos < 0) return fallback;
        int colon = json.indexOf(':', keyPos + field.length() + 2);
        if (colon < 0) return fallback;
        int pos = skipWs(json, colon + 1);
        int start = pos;
        if (pos < json.length() && json.charAt(pos) == '-') pos++;
        while (pos < json.length() && Character.isDigit(json.charAt(pos))) pos++;
        if (pos == start) return fallback;
        try {
            return Integer.parseInt(json.substring(start, pos));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static int skipWs(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private static int readJsonString(String s, int quoteStart, StringBuilder out) {
        int i = quoteStart + 1;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') return i;
            if (c == '\\' && i < s.length()) {
                char esc = s.charAt(i++);
                switch (esc) {
                    case '"': out.append('"'); break;
                    case '\\': out.append('\\'); break;
                    case '/': out.append('/'); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u':
                        if (i + 4 <= s.length()) {
                            out.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        break;
                    default: out.append(esc); break;
                }
            } else {
                out.append(c);
            }
        }
        return i;
    }

    private static String toJsonStringArray(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(escapeJson(items.get(i))).append('"');
        }
        return sb.append(']').toString();
    }

    private static String escapeJson(String value) {
        if (value == null) return "";
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String escapeDoubleQuoted(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        return s;
    }

    private static boolean isValidHttpUrl(String url) {
        if (url == null) return false;
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return false;
        if (url.length() < 10 || url.length() > 4096) return false;
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '"' || c == '\'' || c == '\\') return false;
        }
        return true;
    }

    private static String sanitizeSingleLine(String text, int maxLen) {
        if (text == null) return "";
        String clean = text.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ')
                .replace('"', ' ').replace('\\', ' ').trim();
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    static byte[] decodeBase64(String input) {
        if (input == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int[] vals = new int[4];
        int count = 0;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '+' || c == '-') v = 62;
            else if (c == '/' || c == '_') v = 63;
            else if (c == '=') v = -2;
            else if (Character.isWhitespace(c)) continue;
            else throw new IllegalArgumentException("invalid-base64");
            vals[count++] = v;
            if (count == 4) {
                if (vals[0] < 0 || vals[1] < 0) throw new IllegalArgumentException("invalid-base64");
                out.write((vals[0] << 2) | (vals[1] >> 4));
                if (vals[2] >= 0) {
                    out.write(((vals[1] & 0xF) << 4) | (vals[2] >> 2));
                    if (vals[3] >= 0) {
                        out.write(((vals[2] & 0x3) << 6) | vals[3]);
                    }
                }
                count = 0;
            }
        }
        if (count == 2) {
            if (vals[0] < 0 || vals[1] < 0) throw new IllegalArgumentException("invalid-base64");
            out.write((vals[0] << 2) | (vals[1] >> 4));
        } else if (count == 3) {
            if (vals[0] < 0 || vals[1] < 0 || vals[2] < 0) throw new IllegalArgumentException("invalid-base64");
            out.write((vals[0] << 2) | (vals[1] >> 4));
            out.write(((vals[1] & 0xF) << 4) | (vals[2] >> 2));
        } else if (count == 1) {
            throw new IllegalArgumentException("invalid-base64");
        }
        return out.toByteArray();
    }

    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) sb.append(line).append('\n');
        return sb.toString();
    }

    private static void writeAtomic(Path target, String content) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = Paths.get(target.toAbsolutePath().toString() + ".tmp." + System.nanoTime());
        try {
            Files.write(tmp, content.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String readStream(InputStream stream) throws IOException {
        if (stream == null) return "";
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            return sb.toString();
        }
    }
}
