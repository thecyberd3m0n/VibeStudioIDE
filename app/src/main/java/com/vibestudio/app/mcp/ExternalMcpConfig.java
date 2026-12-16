package com.vibestudio.app.mcp;

import android.content.Context;

import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.service.LogViewerService;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Configuration model and pure-Java loader for remote HTTP/SSE MCP servers declared in {@code mcp.json} files:
 * global {@code ~/.vibestudio/mcp.json} + workspace {@code mcp.json} files.
 * Local {@code stdio} commands and {@code localhost}/loopback URLs are intentionally ignored.
 */
public class ExternalMcpConfig {

    private static final String TAG = "ExternalMcpConfig";
    public static final int DEFAULT_TIMEOUT_MS = 30_000;

    private static final String[] WORKSPACE_CONFIG_REL_PATHS = new String[] {
            ".vscode/mcp.json",
            ".mcp.json",
            "mcp.json",
            ".vibestudio/mcp.json"
    };

    private static final Pattern ENV_VAR_PATTERN = Pattern.compile("\\$\\{env:([A-Za-z0-9_]+)\\}");

    public enum Transport { HTTP, SSE }
    public enum Source { GLOBAL, WORKSPACE }

    private final String name;
    private final String description;
    private final Transport transport;
    private final String url;
    private final Map<String, String> headers;
    private final boolean enabled;
    private final Source source;
    private final String sourcePath;
    private final int timeoutMs;

    public ExternalMcpConfig(String name, String description, Transport transport,
                             String url, Map<String, String> headers,
                             boolean enabled, Source source, String sourcePath, int timeoutMs) {
        this.name = name;
        this.description = description;
        this.transport = transport;
        this.url = url;
        this.headers = headers != null ? Collections.unmodifiableMap(new LinkedHashMap<>(headers)) : Collections.emptyMap();
        this.enabled = enabled;
        this.source = source;
        this.sourcePath = sourcePath;
        this.timeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
    }

    public String getName() { return name; }
    public String getDescription() { return description; }
    public Transport getTransport() { return transport; }
    public String getUrl() { return url; }
    public Map<String, String> getHeaders() { return headers; }
    public boolean isEnabled() { return enabled; }
    public Source getSource() { return source; }
    public String getSourcePath() { return sourcePath; }
    public int getTimeoutMs() { return timeoutMs; }

    /** Stable fingerprint of the remote endpoint so workspace trust approval invalidates if mcp.json changes. */
    public String getTrustFingerprint() {
        String payload = source + "|" + name + "|" + transport + "|" + (url != null ? url : "");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8 && i < digest.length; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xff));
            }
            return hex.toString();
        } catch (Exception e) {
            return Integer.toHexString(payload.hashCode());
        }
    }

    /** Returns {@code true} only for remote {@code http://} or {@code https://} URLs (rejects localhost/loopback). */
    public static boolean isRemoteHttpUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.trim().isEmpty()) return false;
            String h = host.trim().toLowerCase(Locale.ROOT);
            if (h.startsWith("[") && h.endsWith("]")) {
                h = h.substring(1, h.length() - 1);
            }
            while (h.endsWith(".")) {
                h = h.substring(0, h.length() - 1);
            }
            return !h.isEmpty()
                    && !"localhost".equals(h)
                    && !h.endsWith(".localhost")
                    && !h.startsWith("127.")
                    && !"0.0.0.0".equals(h)
                    && !"::1".equals(h)
                    && !"::".equals(h)
                    && !"0:0:0:0:0:0:0:1".equals(h);
        } catch (Exception e) {
            return false;
        }
    }

    public static File getGlobalConfigFile(Context context) {
        return PathResolver.resolveFile("~/.vibestudio/mcp.json", context);
    }

    /** Creates a minimal starter global {@code mcp.json} if it does not exist yet. */
    public static File ensureGlobalConfigExists(Context context) {
        File file = getGlobalConfigFile(context);
        if (!file.exists()) {
            try {
                File parent = file.getParentFile();
                if (parent != null && !parent.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    parent.mkdirs();
                }
                String template = "{\n"
                        + "  \"servers\": {\n"
                        + "  }\n"
                        + "}\n";
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(template.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                LogViewerService.getInstance().w(TAG, "Failed to create starter mcp.json: " + e.getMessage());
            }
        }
        return file;
    }

    /**
     * Loads and merges all remote MCP server definitions from:
     * 1) Global {@code ~/.vibestudio/mcp.json}, 2) Workspace {@code mcp.json} files.
     */
    public static List<ExternalMcpConfig> loadAll(Context context, String workspacePath) {
        Map<String, ExternalMcpConfig> merged = new LinkedHashMap<>();

        File globalFile = getGlobalConfigFile(context);
        if (globalFile.isFile()) {
            parseConfigFileInto(globalFile, Source.GLOBAL, context, workspacePath, merged);
        }

        if (workspacePath != null && !workspacePath.trim().isEmpty()) {
            File wsDir = new File(workspacePath);
            if (wsDir.isDirectory()) {
                for (String rel : WORKSPACE_CONFIG_REL_PATHS) {
                    File f = new File(wsDir, rel);
                    if (f.isFile()) {
                        parseConfigFileInto(f, Source.WORKSPACE, context, workspacePath, merged);
                    }
                }
            }
        }

        return new ArrayList<>(merged.values());
    }

    /** Cheap signature of mcp.json file timestamps/sizes to skip redundant reloads. */
    public static String computeSignature(Context context, String workspacePath) {
        StringBuilder sb = new StringBuilder();
        File globalFile = getGlobalConfigFile(context);
        if (globalFile.isFile()) {
            sb.append("g:").append(globalFile.lastModified()).append(':').append(globalFile.length()).append('|');
        }
        if (workspacePath != null && !workspacePath.trim().isEmpty()) {
            sb.append("w:").append(workspacePath).append('|');
            File wsDir = new File(workspacePath);
            for (String rel : WORKSPACE_CONFIG_REL_PATHS) {
                File f = new File(wsDir, rel);
                if (f.isFile()) {
                    sb.append(rel).append(':').append(f.lastModified()).append(':').append(f.length()).append('|');
                }
            }
        }
        return sb.toString();
    }

    /** Parses a single {@code mcp.json} file (supporting both {@code "servers"} and {@code "mcpServers"}). */
    public static void parseConfigFileInto(File file, Source source, Context context, String workspacePath,
                                           Map<String, ExternalMcpConfig> out) {
        if (file == null || !file.isFile()) return;
        try {
            String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            if (raw.trim().isEmpty()) return;
            JSONObject root = new JSONObject(raw);
            for (String containerKey : new String[] { "servers", "mcpServers" }) {
                JSONObject serversObj = root.optJSONObject(containerKey);
                if (serversObj == null) continue;
                Iterator<String> names = serversObj.keys();
                while (names.hasNext()) {
                    String rawName = names.next();
                    JSONObject entry = serversObj.optJSONObject(rawName);
                    if (entry == null) continue;
                    ExternalMcpConfig parsed = parseServerEntry(rawName, entry, source, file.getAbsolutePath(), context, workspacePath);
                    if (parsed != null) {
                        out.put(parsed.getName(), parsed);
                    }
                }
            }
        } catch (Exception e) {
            LogViewerService.getInstance().w(TAG, "Failed to parse MCP config " + file.getAbsolutePath() + ": " + e.getMessage());
        }
    }

    private static ExternalMcpConfig parseServerEntry(String rawName, JSONObject entry, Source source,
                                                      String sourcePath, Context context, String workspacePath) {
        String cleanName = normalizeServerName(rawName);
        if (cleanName.isEmpty()) return null;

        boolean disabled = entry.optBoolean("disabled", false);
        boolean enabled = entry.has("enabled") ? entry.optBoolean("enabled", true) : !disabled;

        String rawUrl = entry.optString("url", "").trim();
        String rawType = entry.optString("type", "").trim().toLowerCase(Locale.ROOT);

        if ("stdio".equals(rawType) || rawUrl.isEmpty()) {
            LogViewerService.getInstance().w(TAG, "Ignoring local/stdio MCP server '" + cleanName + "' (only remote HTTP/SSE servers are supported).");
            return null;
        }

        Transport transport = "sse".equals(rawType) ? Transport.SSE : Transport.HTTP;
        String url = interpolate(rawUrl, context, workspacePath);
        if (!isRemoteHttpUrl(url)) {
            LogViewerService.getInstance().w(TAG, "Ignoring non-remote/localhost MCP server '" + cleanName + "' (" + url + ").");
            return null;
        }

        Map<String, String> headers = new LinkedHashMap<>();
        JSONObject headersObj = entry.optJSONObject("headers");
        if (headersObj != null) {
            Iterator<String> keys = headersObj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (!headersObj.isNull(k)) {
                    headers.put(k, interpolate(headersObj.optString(k, ""), context, workspacePath));
                }
            }
        }

        int timeoutMs = entry.optInt("timeout", DEFAULT_TIMEOUT_MS);
        String desc = entry.optString("description", "").trim();
        if (desc.isEmpty()) {
            desc = "External MCP server '" + cleanName + "' (" + transport.name().toLowerCase(Locale.ROOT) + ": " + url + ").";
        }

        return new ExternalMcpConfig(cleanName, desc, transport, url, headers, enabled, source, sourcePath, timeoutMs);
    }

    static String normalizeServerName(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
    }

    static String interpolate(String value, Context context, String workspacePath) {
        if (value == null || value.isEmpty()) return value;
        String out = value;
        if (workspacePath != null && !workspacePath.isEmpty()) {
            out = out.replace("${workspaceFolder}", workspacePath);
        }
        Matcher m = ENV_VAR_PATTERN.matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String varName = m.group(1);
            String resolved = varName != null ? System.getenv(varName) : null;
            if ((resolved == null || resolved.isEmpty()) && context != null && varName != null) {
                try (DatabaseHelper db = new DatabaseHelper(context.getApplicationContext())) {
                    resolved = db.getApiKey(varName);
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(resolved != null ? resolved : ""));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
