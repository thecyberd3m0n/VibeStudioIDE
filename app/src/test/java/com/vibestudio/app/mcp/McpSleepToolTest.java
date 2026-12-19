package com.vibestudio.app.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

import com.vibestudio.app.mcp.model.McpTool;

import java.util.List;

public class McpSleepToolTest {

    private McpClientManager mMcpClientManager;

    @Before
    public void setUp() {
        mMcpClientManager = new McpClientManager();
    }

    @Test
    public void testSleepToolInActiveTools() {
        List<McpTool> tools = mMcpClientManager.getActiveTools();
        McpTool sleepTool = null;
        for (McpTool tool : tools) {
            if ("sleep".equals(tool.getName())) {
                sleepTool = tool;
                break;
            }
        }
        assertNotNull("Sleep tool should be declared in getActiveTools()", sleepTool);
        assertTrue(sleepTool.getDescription().contains("Pause execution"));
    }

    @Test
    public void testFormatSleepToolCall() throws Exception {
        JSONObject argsWithReason = new JSONObject();
        argsWithReason.put("seconds", 5);
        argsWithReason.put("reason", "waiting for dev server");

        CharSequence formatted = mMcpClientManager.formatToolCall("sleep", argsWithReason);
        assertEquals("Sleeping for 5s: waiting for dev server", formatted.toString());

        JSONObject argsWithoutReason = new JSONObject();
        argsWithoutReason.put("seconds", 2);
        CharSequence formattedNoReason = mMcpClientManager.formatToolCall("sleep", argsWithoutReason);
        assertEquals("Sleeping for 2s...", formattedNoReason.toString());
    }

    @Test
    public void testExecuteSleepTool() throws Exception {
        JSONObject args = new JSONObject();
        args.put("seconds", 1);
        args.put("reason", "test sleep");

        long start = System.currentTimeMillis();
        JSONObject result = mMcpClientManager.executeToolCall("sleep", args, null);
        long elapsed = System.currentTimeMillis() - start;

        assertEquals("success", result.optString("status"));
        assertTrue(result.optString("output").contains("Slept for 1 second."));
        assertTrue(result.optString("output").contains("Reason: test sleep"));
        assertTrue(elapsed >= 900);
    }
}
