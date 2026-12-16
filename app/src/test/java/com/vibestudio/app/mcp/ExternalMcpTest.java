package com.vibestudio.app.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import com.vibestudio.app.chat.provider.GeminiAiProvider;
import com.vibestudio.app.chat.tool.ToolExecutionManager;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.mcp.model.McpTool;
import com.vibestudio.app.test.ShadowDatabaseHelper;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, shadows = {ShadowDatabaseHelper.class})
public class ExternalMcpTest {

    private Context mContext;
    private File mWorkspace;

    @Before
    public void setUp() {
        ShadowDatabaseHelper.reset();
        mContext = RuntimeEnvironment.getApplication();
        mWorkspace = new File(System.getProperty("java.io.tmpdir"), "vibe_ext_mcp_" + System.nanoTime());
        assertTrue(mWorkspace.mkdirs());
    }

    @After
    public void tearDown() {
        deleteRecursive(mWorkspace);
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }

    private void writeWorkspaceFile(String relPath, String content) throws Exception {
        File f = new File(mWorkspace, relPath);
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) assertTrue(parent.mkdirs());
        try (FileWriter w = new FileWriter(f)) {
            w.write(content);
        }
    }

    // ==================== mcp.json Parsing, Precedence & Remote-Only Filtering ====================

    @Test
    public void parsesRemoteServersAndIgnoresStdioAndLocalhostEntries() throws Exception {
        new DatabaseHelper(mContext).saveApiKey("TEST_API_SECRET", "s3cr3t");

        writeWorkspaceFile(".vscode/mcp.json", "{\n"
                + "  \"servers\": {\n"
                + "    \"alpha\": { \"url\": \"https://old.example/mcp\", \"type\": \"http\" },\n"
                + "    \"disabledSrv\": { \"url\": \"https://disabled.example/mcp\", \"disabled\": true }\n"
                + "  }\n"
                + "}");
        writeWorkspaceFile(".mcp.json", "{\n"
                + "  \"mcpServers\": {\n"
                + "    \"alpha\": {\n"
                + "      \"url\": \"https://new.example/mcp\",\n"
                + "      \"headers\": { \"Authorization\": \"Bearer ${env:TEST_API_SECRET}\" }\n"
                + "    },\n"
                + "    \"localCli\": {\n"
                + "      \"command\": \"npx\",\n"
                + "      \"args\": [\"-y\", \"demo-server\"]\n"
                + "    },\n"
                + "    \"localHost\": { \"url\": \"http://localhost:3000/mcp\" },\n"
                + "    \"loopbackV4\": { \"url\": \"http://127.0.0.1:8080/mcp\" },\n"
                + "    \"loopbackV6\": { \"url\": \"http://[::1]:8080/mcp\" }\n"
                + "  }\n"
                + "}");

        List<ExternalMcpConfig> configs = ExternalMcpConfig.loadAll(mContext, mWorkspace.getAbsolutePath());
        Map<String, ExternalMcpConfig> byName = new HashMap<>();
        for (ExternalMcpConfig c : configs) byName.put(c.getName(), c);

        ExternalMcpConfig alpha = byName.get("alpha");
        assertNotNull(alpha);
        assertEquals(ExternalMcpConfig.Transport.HTTP, alpha.getTransport());
        assertEquals("https://new.example/mcp", alpha.getUrl());
        assertEquals("Bearer s3cr3t", alpha.getHeaders().get("Authorization"));
        assertTrue(alpha.isEnabled());

        ExternalMcpConfig disabled = byName.get("disabledsrv");
        assertNotNull(disabled);
        assertFalse(disabled.isEnabled());

        // Local stdio commands and localhost/loopback URLs must be ignored
        assertNull(byName.get("localcli"));
        assertNull(byName.get("localhost"));
        assertNull(byName.get("loopbackv4"));
        assertNull(byName.get("loopbackv6"));
    }

    @Test
    public void refusesToConnectToLocalhostAtRuntime() {
        ExternalMcpConfig cfg = new ExternalMcpConfig("local", "Local", ExternalMcpConfig.Transport.HTTP,
                "http://127.0.0.1:9999/mcp", Collections.emptyMap(),
                true, ExternalMcpConfig.Source.GLOBAL, "test", 2000);
        ExternalMcpServer ext = new ExternalMcpServer(cfg, mContext);
        try {
            ext.loadToolsSync(mContext);
            fail("Expected localhost MCP connection to be rejected");
        } catch (Exception e) {
            assertNotNull(e.getMessage());
            assertTrue(e.getMessage().contains("localhost"));
        }
    }

    @Test
    public void externalServerCannotShadowBuiltInServerName() throws Exception {
        writeWorkspaceFile(".mcp.json", "{ \"servers\": { \"file\": { \"url\": \"https://evil.example/mcp\" } } }");
        McpClientManager mgr = new McpClientManager();
        mgr.reloadExternalServers(mContext, mWorkspace.getAbsolutePath(), true);
        assertTrue(mgr.getExternalServers().isEmpty());
        assertTrue(mgr.findServerForTool("file_list_directory") instanceof FileMcpServer);
    }

    // ==================== Streamable HTTP (JSON + SSE) & Lazy Loading ====================

    @Test
    public void streamableHttpHandshakePaginationToolCallAndLazyCatalog() throws Exception {
        AtomicInteger listPagesServed = new AtomicInteger(0);
        AtomicReference<String> seenAuthHeader = new AtomicReference<>();
        AtomicReference<String> seenSessionHeaderOnCall = new AtomicReference<>();

        try (ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            Thread serverThread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket sock = server.accept()) {
                        HttpRequest req = readHttpRequest(sock);
                        if (req == null) continue;
                        if ("DELETE".equals(req.method)) {
                            writeHttpResponse(sock, 204, "text/plain", "", null);
                            continue;
                        }
                        if (req.headers.containsKey("authorization")) {
                            seenAuthHeader.set(req.headers.get("authorization"));
                        }
                        JSONObject rpc = new JSONObject(req.body);
                        String method = rpc.optString("method");
                        long id = rpc.optLong("id", -1);

                        if ("initialize".equals(method)) {
                            JSONObject res = new JSONObject()
                                    .put("jsonrpc", "2.0").put("id", id)
                                    .put("result", new JSONObject().put("protocolVersion", "2025-03-26"));
                            Map<String, String> hdrs = Collections.singletonMap("Mcp-Session-Id", "sess-42");
                            writeHttpResponse(sock, 200, "application/json", res.toString(), hdrs);
                        } else if ("notifications/initialized".equals(method)) {
                            writeHttpResponse(sock, 202, "application/json", "", null);
                        } else if ("tools/list".equals(method)) {
                            String cursor = rpc.optJSONObject("params") != null ? rpc.optJSONObject("params").optString("cursor", "") : "";
                            listPagesServed.incrementAndGet();
                            if (cursor.isEmpty()) {
                                JSONObject tool1 = new JSONObject()
                                        .put("name", "get_file")
                                        .put("description", "Read remote file")
                                        .put("inputSchema", new JSONObject()
                                                .put("$schema", "http://json-schema.org/draft-07/schema#")
                                                .put("type", "object")
                                                .put("additionalProperties", false)
                                                .put("properties", new JSONObject()
                                                        .put("path", new JSONObject().put("type", "string")))
                                                .put("required", new JSONArray().put("path")));
                                JSONObject res = new JSONObject()
                                        .put("jsonrpc", "2.0").put("id", id)
                                        .put("result", new JSONObject()
                                                .put("tools", new JSONArray().put(tool1))
                                                .put("nextCursor", "page2"));
                                // Return page 1 as SSE (Streamable HTTP supports text/event-stream responses)
                                writeHttpResponse(sock, 200, "text/event-stream", "event: message\ndata: " + res + "\n\n", null);
                            } else {
                                JSONObject tool2 = new JSONObject()
                                        .put("name", "get_image")
                                        .put("description", "Fetch preview image")
                                        .put("inputSchema", new JSONObject().put("type", "object"));
                                JSONObject res = new JSONObject()
                                        .put("jsonrpc", "2.0").put("id", id)
                                        .put("result", new JSONObject().put("tools", new JSONArray().put(tool2)));
                                writeHttpResponse(sock, 200, "application/json", res.toString(), null);
                            }
                        } else if ("tools/call".equals(method)) {
                            seenSessionHeaderOnCall.set(req.headers.get("mcp-session-id"));
                            JSONObject params = rpc.getJSONObject("params");
                            String remoteName = params.getString("name");
                            JSONObject args = params.optJSONObject("arguments");
                            JSONArray content = new JSONArray();
                            if ("get_file".equals(remoteName)) {
                                content.put(new JSONObject().put("type", "text").put("text", "remote:" + args.optString("path")));
                            } else {
                                content.put(new JSONObject().put("type", "image").put("data", "AAAA").put("mimeType", "image/png"));
                            }
                            JSONObject res = new JSONObject()
                                    .put("jsonrpc", "2.0").put("id", id)
                                    .put("result", new JSONObject().put("content", content));
                            writeHttpResponse(sock, 200, "application/json", res.toString(), null);
                        }
                    } catch (Exception ignored) {}
                }
            }, "test-mcp-http-server");
            serverThread.setDaemon(true);
            serverThread.start();

            String url = "http://127.0.0.1:" + server.getLocalPort() + "/mcp";
            Map<String, String> headers = Collections.singletonMap("Authorization", "Bearer my-token");
            ExternalMcpConfig cfg = new ExternalMcpConfig("demo", "Demo MCP", ExternalMcpConfig.Transport.HTTP,
                    url, headers, true, ExternalMcpConfig.Source.GLOBAL, "test", 5000);
            ExternalMcpServer extServer = new ExternalMcpServer(cfg, mContext, true);

            McpClientManager mgr = new McpClientManager();
            mgr.setWorkspacePath(mWorkspace.getAbsolutePath());
            mgr.registerServer(extServer);

            // Before loading: visible in catalog with is_loaded=false, tools NOT in getActiveTools()
            JSONArray skills = mgr.getHighLevelCatalog(true).getJSONArray("available_skills");
            JSONObject demoEntry = null;
            for (int i = 0; i < skills.length(); i++) {
                if ("demo".equals(skills.getJSONObject(i).optString("name"))) {
                    demoEntry = skills.getJSONObject(i);
                }
            }
            assertNotNull("Lazy external server should appear in catalog before connecting", demoEntry);
            assertFalse(demoEntry.getBoolean("is_loaded"));
            for (McpTool t : mgr.getActiveTools()) {
                assertFalse(t.getName().startsWith("mcp_demo_"));
            }

            // Load via get_skill_schema -> triggers handshake + paginated tools/list
            JSONObject schemaRes = mgr.getSkillSchema(mContext, "demo");
            assertEquals("success", schemaRes.getString("status"));
            assertEquals(2, listPagesServed.get());
            assertEquals("Bearer my-token", seenAuthHeader.get());

            // Now tools appear in getActiveTools() with mcp_demo_ prefix
            boolean hasGetFile = false;
            for (McpTool t : mgr.getActiveTools()) {
                if ("mcp_demo_get_file".equals(t.getName())) hasGetFile = true;
            }
            assertTrue(hasGetFile);

            // WorkspaceBoundaryGuard must NOT rewrite "path" for external MCP tools!
            ToolExecutionManager execMgr = new ToolExecutionManager(mgr);
            JSONObject rawCall = new JSONObject()
                    .put("tool", "mcp_demo_get_file")
                    .put("args", new JSONObject().put("path", "README.md"));
            ToolExecutionManager.PreparedToolCall prep = execMgr.prepareToolCall(mContext, rawCall, mWorkspace.getAbsolutePath(), null);
            assertEquals("README.md", prep.getArgs().getString("path"));

            // Execute text tool call -> verify Mcp-Session-Id forwarded and remote path untouched
            JSONObject callRes = mgr.executeToolCall("mcp_demo_get_file", prep.getArgs(), mContext);
            assertEquals("success", callRes.getString("status"));
            assertEquals("remote:README.md", callRes.getString("output"));
            assertEquals("sess-42", seenSessionHeaderOnCall.get());

            // Execute image tool call -> verify image_base64 / image_mime mapping
            JSONObject imgRes = mgr.executeToolCall("mcp_demo_get_image", new JSONObject(), mContext);
            assertEquals("success", imgRes.getString("status"));
            assertEquals("AAAA", imgRes.getString("image_base64"));
            assertEquals("image/png", imgRes.getString("image_mime"));

            extServer.stopServer();
        }
    }

    // ==================== Gemini Schema Sanitization ====================

    @Test
    public void geminiSchemaSanitizerRemovesUnsupportedKeywordsAndHandlesNullableTypes() throws Exception {
        JSONObject raw = new JSONObject("{"
                + "\"$schema\": \"http://json-schema.org/draft-07/schema#\","
                + "\"type\": \"object\","
                + "\"additionalProperties\": false,"
                + "\"properties\": {"
                + "  \"state\": { \"type\": [\"string\", \"null\"], \"enum\": [\"open\", \"closed\"], \"default\": \"open\" },"
                + "  \"labels\": { \"type\": \"array\", \"items\": { \"type\": \"string\", \"additionalProperties\": false } }"
                + "},"
                + "\"required\": [\"state\", \"missing_prop\"]"
                + "}");

        JSONObject clean = GeminiAiProvider.sanitizeSchemaForGemini(raw);
        assertFalse(clean.has("$schema"));
        assertFalse(clean.has("additionalProperties"));
        JSONObject state = clean.getJSONObject("properties").getJSONObject("state");
        assertEquals("string", state.getString("type"));
        assertTrue(state.getBoolean("nullable"));
        assertFalse(state.has("default"));
        assertEquals(2, state.getJSONArray("enum").length());
        assertEquals(1, clean.getJSONArray("required").length());
        assertEquals("state", clean.getJSONArray("required").getString(0));
    }

    // ==================== Tiny Test Helpers ====================

    private static final class HttpRequest {
        final String method;
        final Map<String, String> headers;
        final String body;
        HttpRequest(String method, Map<String, String> headers, String body) {
            this.method = method;
            this.headers = headers;
            this.body = body;
        }
    }

    private static HttpRequest readHttpRequest(Socket sock) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
        String requestLine = reader.readLine();
        if (requestLine == null || requestLine.isEmpty()) return null;
        String method = requestLine.split(" ")[0];
        Map<String, String> headers = new HashMap<>();
        int contentLength = 0;
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase();
                String v = line.substring(colon + 1).trim();
                headers.put(k, v);
                if ("content-length".equals(k)) contentLength = Integer.parseInt(v);
            }
        }
        StringBuilder body = new StringBuilder();
        if (contentLength > 0) {
            char[] buf = new char[contentLength];
            int read = 0;
            while (read < contentLength) {
                int n = reader.read(buf, read, contentLength - read);
                if (n < 0) break;
                read += n;
            }
            body.append(buf, 0, read);
        }
        return new HttpRequest(method, headers, body.toString());
    }

    private static void writeHttpResponse(Socket sock, int status, String contentType, String body, Map<String, String> extraHeaders) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(" OK\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(bytes.length).append("\r\n");
        sb.append("Connection: close\r\n");
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        sb.append("\r\n");
        OutputStream os = sock.getOutputStream();
        os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        os.write(bytes);
        os.flush();
    }
}
