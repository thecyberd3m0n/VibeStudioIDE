package com.vibestudio.app.mcp;

import android.content.Context;

import com.vibestudio.app.chat.safety.PermissionPromptManager;
import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.mcp.model.McpTool;
import com.vibestudio.app.mcp.model.McpToolResult;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.view.BaseToolMessageView;
import com.vibestudio.app.view.CustomStatusToolMessage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure-Java adapter bridging remote HTTP/SSE MCP servers defined in {@code mcp.json}
 * into VibeStudio's {@link McpServer} plugin interface (no child processes or proot).
 */
public class ExternalMcpServer implements McpServer {

    private static final String TAG = "ExternalMcpServer";
    private static final String MCP_PROTOCOL_VERSION = "2025-03-26";
    private static final int MAX_TOOL_NAME_LEN = 64;
    private static final int MAX_TOOL_PAGES = 20;

    private final ExternalMcpConfig mConfig;
    private final Context mAppContext;
    private final boolean mAllowLoopbackForTest;

    private final Object mLifecycleLock = new Object();
    private final AtomicLong mNextRequestId = new AtomicLong(1);
    private final Map<Long, CompletableFuture<JSONObject>> mPendingRequests = new ConcurrentHashMap<>();

    private volatile boolean mConnected = false;
    private volatile String mLastError = null;
    private volatile List<McpTool> mTools = Collections.emptyList();
    private volatile Map<String, String> mExposedToRemote = Collections.emptyMap();

    // HTTP / SSE transport state
    private volatile String mSessionId = null;
    private volatile String mSseMessageEndpoint = null;
    private volatile HttpURLConnection mSseConnection = null;
    private volatile Thread mSseReaderThread = null;
    private volatile CompletableFuture<String> mSseEndpointFuture = null;

    public ExternalMcpServer(ExternalMcpConfig config, Context context) {
        this(config, context, false);
    }

    /** Package-private constructor allowing unit tests to connect to a local mock HTTP ServerSocket. */
    ExternalMcpServer(ExternalMcpConfig config, Context context, boolean allowLoopbackForTest) {
        this.mConfig = config;
        this.mAppContext = context != null ? context.getApplicationContext() : null;
        this.mAllowLoopbackForTest = allowLoopbackForTest;
    }

    public ExternalMcpConfig getConfig() { return mConfig; }
    public String getLastError() { return mLastError; }
    public boolean isConnected() { return mConnected; }
    public int getDiscoveredToolCount() { return mTools.size(); }

    @Override public String getName() { return mConfig.getName(); }
    @Override public String getDescription() { return mConfig.getDescription(); }
    @Override public void startServer() { /* Lazy: connects on first schema load, tool call, or explicit test. */ }
    @Override public boolean isActive() { return mConnected; }
    @Override public int getPriority() { return 4; }
    @Override public boolean isLazy() { return true; }
    @Override public boolean isAvailable() { return mConfig.isEnabled(); }
    @Override public boolean enforcesWorkspacePaths() { return false; }

    @Override
    public List<McpTool> getTools() {
        return mTools;
    }

    /** Connects lazily (if needed) and returns the discovered tools; throws on connection failure. */
    public List<McpTool> loadToolsSync(Context context) throws Exception {
        ensureConnected(context);
        return mTools;
    }

    @Override
    public boolean handlesTool(String toolName) {
        return toolName != null && mExposedToRemote.containsKey(toolName);
    }

    @Override
    public CharSequence prepareToolCall(String toolName, JSONObject args, Context context, WorkspaceChangesetTracker tracker) {
        String remote = mExposedToRemote.get(toolName);
        String label = remote != null ? remote : toolName;
        String argPreview = (args != null && args.length() > 0) ? ": " + args : "";
        if (argPreview.length() > 140) argPreview = argPreview.substring(0, 137) + "...";
        return "MCP [" + mConfig.getName() + "] " + label + argPreview;
    }

    @Override
    public BaseToolMessageView createToolMessageView(Context context, String toolName) {
        return new CustomStatusToolMessage(context);
    }

    @Override
    public McpToolResult callTool(String toolName, Map<String, Object> arguments, Context context) {
        if (!mConfig.isEnabled()) {
            return McpToolResult.error("External MCP server '" + mConfig.getName() + "' is disabled.");
        }
        try {
            ensureConnected(context);
            String remoteName = mExposedToRemote.get(toolName);
            if (remoteName == null) {
                return McpToolResult.error("Unknown tool '" + toolName + "' on MCP server '" + mConfig.getName() + "'.");
            }
            JSONObject params = new JSONObject();
            params.put("name", remoteName);
            params.put("arguments", mapToJsonObject(arguments));

            JSONObject result = sendRequest("tools/call", params, mConfig.getTimeoutMs());
            return parseToolCallResult(remoteName, result);
        } catch (Exception e) {
            mLastError = e.getMessage();
            LogViewerService.getInstance().e(TAG, "MCP tool call failed [" + mConfig.getName() + "/" + toolName + "]: " + e.getMessage());
            return McpToolResult.error("MCP [" + mConfig.getName() + "] error: " + e.getMessage());
        }
    }

    @Override
    public void stopServer() {
        synchronized (mLifecycleLock) {
            mConnected = false;
            for (CompletableFuture<JSONObject> f : mPendingRequests.values()) {
                f.cancel(true);
            }
            mPendingRequests.clear();

            if (mConfig.getTransport() == ExternalMcpConfig.Transport.HTTP && mSessionId != null) {
                final String sid = mSessionId;
                mSessionId = null;
                new Thread(() -> {
                    HttpURLConnection conn = null;
                    try {
                        conn = (HttpURLConnection) new URL(mConfig.getUrl()).openConnection();
                        conn.setRequestMethod("DELETE");
                        conn.setConnectTimeout(3000);
                        conn.setReadTimeout(3000);
                        applyHeaders(conn);
                        conn.setRequestProperty("Mcp-Session-Id", sid);
                        conn.getResponseCode();
                    } catch (Exception ignored) {
                    } finally {
                        if (conn != null) conn.disconnect();
                    }
                }, "mcp-http-close-" + mConfig.getName()).start();
            }

            if (mSseConnection != null) {
                try { mSseConnection.disconnect(); } catch (Exception ignored) {}
                mSseConnection = null;
            }
            if (mSseReaderThread != null) {
                mSseReaderThread.interrupt();
                mSseReaderThread = null;
            }
            mSseMessageEndpoint = null;
            if (mSseEndpointFuture != null) {
                mSseEndpointFuture.cancel(true);
                mSseEndpointFuture = null;
            }
        }
    }

    /** Forces a fresh handshake and tool-list refresh (used by Settings "Test Connection" button). */
    public List<McpTool> reconnectAndListTools(Context context) throws Exception {
        stopServer();
        mTools = Collections.emptyList();
        mExposedToRemote = Collections.emptyMap();
        mLastError = null;
        ensureConnected(context);
        return mTools;
    }

    private void ensureConnected(Context context) throws Exception {
        if (mConnected && !mTools.isEmpty()) return;
        synchronized (mLifecycleLock) {
            if (mConnected && !mTools.isEmpty()) return;
            if (!mConfig.isEnabled()) {
                throw new Exception("Server '" + mConfig.getName() + "' is disabled.");
            }
            if (!mAllowLoopbackForTest && !ExternalMcpConfig.isRemoteHttpUrl(mConfig.getUrl())) {
                throw new Exception("Only remote HTTP/SSE MCP servers are supported (localhost is disabled).");
            }

            Context effectiveCtx = context != null ? context : mAppContext;
            if (mConfig.getSource() == ExternalMcpConfig.Source.WORKSPACE && !mAllowLoopbackForTest) {
                ensureWorkspaceServerTrusted(effectiveCtx);
            }

            try {
                if (mConfig.getTransport() == ExternalMcpConfig.Transport.SSE) {
                    startSseTransport();
                }

                JSONObject initParams = new JSONObject();
                initParams.put("protocolVersion", MCP_PROTOCOL_VERSION);
                initParams.put("capabilities", new JSONObject());
                initParams.put("clientInfo", new JSONObject().put("name", "VibeStudio").put("version", "1.0"));

                sendRequest("initialize", initParams, mConfig.getTimeoutMs());
                sendInitializedNotification();

                fetchAllTools();
                mConnected = true;
                mLastError = null;
                LogViewerService.getInstance().i(TAG, "Connected to MCP server '" + mConfig.getName() + "' (" + mTools.size() + " tools)");
            } catch (Exception e) {
                mLastError = e.getMessage();
                stopServer();
                throw e;
            }
        }
    }

    private void ensureWorkspaceServerTrusted(Context context) throws Exception {
        String trustKey = "mcp_trusted_" + mConfig.getTrustFingerprint();
        if (mAppContext != null) {
            try (DatabaseHelper db = new DatabaseHelper(mAppContext)) {
                if ("true".equals(db.getSetting(trustKey))) return;
            }
        }
        String msg = "Workspace config (" + mConfig.getSourcePath() + ") defines external MCP server '"
                + mConfig.getName() + "':\n\n" + mConfig.getUrl() + "\n\nAllow connecting to this server?";
        boolean allowed = PermissionPromptManager.getInstance().promptSync(
                context,
                "External MCP Server",
                msg,
                "Trust & Connect",
                () -> {
                    if (mAppContext != null) {
                        try (DatabaseHelper db = new DatabaseHelper(mAppContext)) {
                            db.setSetting(trustKey, "true");
                        }
                    }
                });
        if (!allowed) {
            throw new Exception("User denied workspace MCP server '" + mConfig.getName() + "'.");
        }
    }

    private void fetchAllTools() throws Exception {
        List<McpTool> discovered = new ArrayList<>();
        Map<String, String> nameMap = new LinkedHashMap<>();
        String cursor = "";

        for (int page = 0; page < MAX_TOOL_PAGES; page++) {
            JSONObject params = new JSONObject();
            if (!cursor.isEmpty()) params.put("cursor", cursor);
            JSONObject res = sendRequest("tools/list", params, mConfig.getTimeoutMs());
            JSONArray toolsArr = res != null ? res.optJSONArray("tools") : null;
            if (toolsArr != null) {
                for (int i = 0; i < toolsArr.length(); i++) {
                    JSONObject t = toolsArr.optJSONObject(i);
                    if (t == null) continue;
                    String remoteName = t.optString("name", "").trim();
                    if (remoteName.isEmpty()) continue;
                    String desc = t.optString("description", "").trim();
                    JSONObject inputSchema = t.optJSONObject("inputSchema");
                    String exposed = uniqueExposedToolName(mConfig.getName(), remoteName, nameMap);
                    nameMap.put(exposed, remoteName);
                    discovered.add(McpTool.fromRawSchema(exposed, desc, inputSchema));
                }
            }
            cursor = res != null ? res.optString("nextCursor", "") : "";
            if (cursor.isEmpty()) break;
        }

        mTools = Collections.unmodifiableList(discovered);
        mExposedToRemote = Collections.unmodifiableMap(nameMap);
    }

    static String uniqueExposedToolName(String serverName, String remoteName, Map<String, String> existing) {
        String s = serverName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        String r = remoteName.replaceAll("[^a-zA-Z0-9_-]", "_");
        String base = "mcp_" + s + "_" + r;
        if (base.length() > MAX_TOOL_NAME_LEN) {
            base = base.substring(0, MAX_TOOL_NAME_LEN);
        }
        String candidate = base;
        int suffix = 2;
        while (existing.containsKey(candidate)) {
            String tag = "_" + suffix++;
            int cut = Math.min(base.length(), MAX_TOOL_NAME_LEN - tag.length());
            candidate = base.substring(0, cut) + tag;
        }
        return candidate;
    }

    // ==================== JSON-RPC 2.0 Dispatch ====================

    private JSONObject sendRequest(String method, JSONObject params, int timeoutMs) throws Exception {
        long id = mNextRequestId.getAndIncrement();
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", id);
        req.put("method", method);
        if (params != null) req.put("params", params);

        if (mConfig.getTransport() == ExternalMcpConfig.Transport.SSE) {
            return sendSseRpcRequest(req, id, timeoutMs);
        }
        return sendStreamableHttpRequest(req, id, timeoutMs, true);
    }

    private void sendInitializedNotification() {
        try {
            JSONObject notif = new JSONObject();
            notif.put("jsonrpc", "2.0");
            notif.put("method", "notifications/initialized");
            notif.put("params", new JSONObject());

            String targetUrl = mConfig.getTransport() == ExternalMcpConfig.Transport.SSE
                    ? mSseMessageEndpoint : mConfig.getUrl();
            if (targetUrl != null) {
                postHttpRaw(targetUrl, notif.toString(), Math.min(mConfig.getTimeoutMs(), 10_000));
            }
        } catch (Exception e) {
            LogViewerService.getInstance().w(TAG, "MCP notifications/initialized failed: " + e.getMessage());
        }
    }

    // ==================== Streamable HTTP Transport ====================

    private JSONObject sendStreamableHttpRequest(JSONObject req, long id, int timeoutMs, boolean allowSessionRetry) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(mConfig.getUrl()).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(Math.min(timeoutMs, 15_000));
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "application/json, text/event-stream");
            conn.setRequestProperty("MCP-Protocol-Version", MCP_PROTOCOL_VERSION);
            applyHeaders(conn);
            if (mSessionId != null && !mSessionId.isEmpty()) {
                conn.setRequestProperty("Mcp-Session-Id", mSessionId);
            }

            byte[] payload = req.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int status = conn.getResponseCode();
            String newSessionId = conn.getHeaderField("Mcp-Session-Id");
            if (newSessionId != null && !newSessionId.trim().isEmpty()) {
                mSessionId = newSessionId.trim();
            }

            if (status == 404 && allowSessionRetry && mSessionId != null && !"initialize".equals(req.optString("method"))) {
                mSessionId = null;
                JSONObject initParams = new JSONObject()
                        .put("protocolVersion", MCP_PROTOCOL_VERSION)
                        .put("capabilities", new JSONObject())
                        .put("clientInfo", new JSONObject().put("name", "VibeStudio").put("version", "1.0"));
                long initId = mNextRequestId.getAndIncrement();
                JSONObject initReq = new JSONObject().put("jsonrpc", "2.0").put("id", initId).put("method", "initialize").put("params", initParams);
                sendStreamableHttpRequest(initReq, initId, timeoutMs, false);
                sendInitializedNotification();
                return sendStreamableHttpRequest(req, id, timeoutMs, false);
            }

            String contentType = conn.getContentType();
            InputStream stream = (status >= 200 && status < 300) ? conn.getInputStream() : conn.getErrorStream();
            String body = readStreamAll(stream);

            if (status == 401 || status == 403) {
                throw new Exception("HTTP " + status + " Unauthorized for '" + mConfig.getName()
                        + "'. Check headers/token in mcp.json" + (body.isEmpty() ? "" : " (" + truncate(body, 160) + ")"));
            }
            if (status < 200 || status >= 300) {
                throw new Exception("HTTP " + status + " from '" + mConfig.getName() + "': " + truncate(body, 200));
            }
            if (body.trim().isEmpty()) {
                return new JSONObject();
            }

            JSONObject rpcMsg;
            if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/event-stream")) {
                rpcMsg = extractRpcMessageFromSse(body, id);
            } else {
                rpcMsg = new JSONObject(body);
            }
            return unwrapRpcResponse(rpcMsg);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void postHttpRaw(String targetUrl, String jsonBody, int timeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(targetUrl).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(Math.min(timeoutMs, 10_000));
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "application/json, text/event-stream");
            applyHeaders(conn);
            if (mSessionId != null && !mSessionId.isEmpty()) {
                conn.setRequestProperty("Mcp-Session-Id", mSessionId);
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
            int status = conn.getResponseCode();
            if (status >= 400) {
                String err = readStreamAll(conn.getErrorStream());
                throw new Exception("HTTP " + status + ": " + truncate(err, 160));
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void applyHeaders(HttpURLConnection conn) {
        conn.setRequestProperty("User-Agent", "VibeStudio-MCP/1.0");
        for (Map.Entry<String, String> h : mConfig.getHeaders().entrySet()) {
            if (h.getKey() != null && !h.getKey().isEmpty() && h.getValue() != null) {
                conn.setRequestProperty(h.getKey(), h.getValue());
            }
        }
    }

    static JSONObject extractRpcMessageFromSse(String sseBody, long expectedId) throws Exception {
        StringBuilder dataBuf = new StringBuilder();
        JSONObject fallback = null;
        String[] lines = sseBody.split("\r?\n");
        for (int i = 0; i <= lines.length; i++) {
            String line = (i < lines.length) ? lines[i] : "";
            if (line.startsWith("data:")) {
                if (dataBuf.length() > 0) dataBuf.append('\n');
                dataBuf.append(line.substring(5).trim());
            } else if (line.trim().isEmpty() && dataBuf.length() > 0) {
                String payload = dataBuf.toString().trim();
                dataBuf.setLength(0);
                if (payload.startsWith("{")) {
                    try {
                        JSONObject msg = new JSONObject(payload);
                        if (msg.has("id") && msg.optLong("id", Long.MIN_VALUE) == expectedId) {
                            return msg;
                        }
                        if (msg.has("result") || msg.has("error")) {
                            fallback = msg;
                        }
                    } catch (Exception ignored) {}
                }
            }
        }
        if (fallback != null) return fallback;
        throw new Exception("No JSON-RPC response found in SSE stream.");
    }

    // ==================== Legacy SSE Transport ====================

    private void startSseTransport() throws Exception {
        mSseEndpointFuture = new CompletableFuture<>();
        HttpURLConnection conn = (HttpURLConnection) new URL(mConfig.getUrl()).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(0);
        conn.setRequestProperty("Accept", "text/event-stream");
        applyHeaders(conn);

        int status = conn.getResponseCode();
        if (status < 200 || status >= 300) {
            String err = readStreamAll(conn.getErrorStream());
            conn.disconnect();
            throw new Exception("SSE HTTP " + status + ": " + truncate(err, 160));
        }

        mSseConnection = conn;
        mSseReaderThread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String eventType = "message";
                StringBuilder dataBuf = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("event:")) {
                        eventType = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        if (dataBuf.length() > 0) dataBuf.append('\n');
                        dataBuf.append(line.substring(5).trim());
                    } else if (line.trim().isEmpty() && dataBuf.length() > 0) {
                        String data = dataBuf.toString().trim();
                        dataBuf.setLength(0);
                        if ("endpoint".equals(eventType)) {
                            String resolved = URI.create(mConfig.getUrl()).resolve(data).toString();
                            if (!mAllowLoopbackForTest && !ExternalMcpConfig.isRemoteHttpUrl(resolved)) {
                                if (mSseEndpointFuture != null) {
                                    mSseEndpointFuture.completeExceptionally(new Exception("SSE endpoint redirected to non-remote URL: " + resolved));
                                }
                                return;
                            }
                            mSseMessageEndpoint = resolved;
                            if (mSseEndpointFuture != null) mSseEndpointFuture.complete(resolved);
                        } else if (data.startsWith("{")) {
                            dispatchIncomingRpcLine(data);
                        }
                        eventType = "message";
                    }
                }
            } catch (Exception e) {
                if (mSseEndpointFuture != null && !mSseEndpointFuture.isDone()) {
                    mSseEndpointFuture.completeExceptionally(e);
                }
                failAllPending(e);
            }
        }, "mcp-sse-" + mConfig.getName());
        mSseReaderThread.setDaemon(true);
        mSseReaderThread.start();

        try {
            mSseMessageEndpoint = mSseEndpointFuture.get(Math.min(mConfig.getTimeoutMs(), 15_000), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new Exception("Timed out waiting for SSE endpoint event from " + mConfig.getUrl());
        }
    }

    private JSONObject sendSseRpcRequest(JSONObject req, long id, int timeoutMs) throws Exception {
        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        mPendingRequests.put(id, future);
        try {
            if (mSseMessageEndpoint == null) throw new Exception("SSE message endpoint not established.");
            postHttpRaw(mSseMessageEndpoint, req.toString(), timeoutMs);
            JSONObject rpcMsg = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            return unwrapRpcResponse(rpcMsg);
        } catch (TimeoutException e) {
            throw new Exception("MCP request '" + req.optString("method") + "' timed out after " + timeoutMs + "ms");
        } finally {
            mPendingRequests.remove(id);
        }
    }

    private void dispatchIncomingRpcLine(String jsonLine) {
        try {
            JSONObject msg = new JSONObject(jsonLine);
            if (msg.has("id") && !msg.isNull("id")) {
                long id = msg.optLong("id", Long.MIN_VALUE);
                CompletableFuture<JSONObject> pending = mPendingRequests.remove(id);
                if (pending != null) {
                    pending.complete(msg);
                }
            }
        } catch (Exception ignored) {}
    }

    private void failAllPending(Throwable t) {
        for (Map.Entry<Long, CompletableFuture<JSONObject>> entry : mPendingRequests.entrySet()) {
            CompletableFuture<JSONObject> f = mPendingRequests.remove(entry.getKey());
            if (f != null && !f.isDone()) f.completeExceptionally(t);
        }
    }

    // ==================== Response Mapping ====================

    private static JSONObject unwrapRpcResponse(JSONObject rpcMsg) throws Exception {
        if (rpcMsg == null) throw new Exception("Empty JSON-RPC response.");
        if (rpcMsg.has("error") && !rpcMsg.isNull("error")) {
            JSONObject err = rpcMsg.optJSONObject("error");
            String msg = err != null ? err.optString("message", err.toString()) : rpcMsg.optString("error");
            int code = err != null ? err.optInt("code", -1) : -1;
            throw new Exception("RPC error (" + code + "): " + msg);
        }
        JSONObject result = rpcMsg.optJSONObject("result");
        return result != null ? result : new JSONObject();
    }

    private McpToolResult parseToolCallResult(String remoteName, JSONObject result) {
        boolean isError = result != null && result.optBoolean("isError", false);
        StringBuilder textOut = new StringBuilder();
        Map<String, Object> extraFields = new HashMap<>();

        JSONArray content = result != null ? result.optJSONArray("content") : null;
        if (content != null) {
            for (int i = 0; i < content.length(); i++) {
                JSONObject item = content.optJSONObject(i);
                if (item == null) continue;
                String type = item.optString("type", "");
                if ("text".equals(type)) {
                    if (textOut.length() > 0) textOut.append('\n');
                    textOut.append(item.optString("text", ""));
                } else if ("image".equals(type) && !extraFields.containsKey("image_base64")) {
                    String data = item.optString("data", "");
                    String mime = item.optString("mimeType", "image/png");
                    if (!data.isEmpty()) {
                        extraFields.put("image_base64", data);
                        extraFields.put("image_mime", mime);
                    }
                } else if ("resource".equals(type)) {
                    JSONObject resObj = item.optJSONObject("resource");
                    if (resObj != null) {
                        if (textOut.length() > 0) textOut.append('\n');
                        String resText = resObj.optString("text", "");
                        textOut.append(!resText.isEmpty() ? resText : resObj.toString());
                    }
                } else {
                    if (textOut.length() > 0) textOut.append('\n');
                    textOut.append(item);
                }
            }
        } else if (result != null && result.length() > 0) {
            textOut.append(result);
        }

        String finalOutput = textOut.toString();
        if (isError) {
            return McpToolResult.error(finalOutput.isEmpty() ? "Remote MCP tool returned an error." : finalOutput, remoteName);
        }
        if (!extraFields.isEmpty()) {
            return McpToolResult.success(finalOutput.isEmpty() ? null : finalOutput, remoteName, extraFields);
        }
        return McpToolResult.success(finalOutput, remoteName);
    }

    private static JSONObject mapToJsonObject(Map<String, Object> map) {
        JSONObject obj = new JSONObject();
        if (map == null) return obj;
        for (Map.Entry<String, Object> e : map.entrySet()) {
            try {
                obj.put(e.getKey(), e.getValue());
            } catch (Exception ignored) {}
        }
        return obj;
    }

    private static String readStreamAll(InputStream is) {
        if (is == null) return "";
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String trimmed = s.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "...";
    }
}
