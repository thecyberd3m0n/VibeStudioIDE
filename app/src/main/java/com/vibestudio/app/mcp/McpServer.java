package com.vibestudio.app.mcp;

import android.content.Context;

import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;
import com.vibestudio.app.mcp.model.McpTool;
import com.vibestudio.app.mcp.model.McpToolResult;
import com.vibestudio.app.view.BaseToolMessageView;

import org.json.JSONObject;

import java.util.List;
import java.util.Map;

public interface McpServer {
    String getName();
    String getDescription();
    void startServer();
    void stopServer();
    boolean isActive();
    List<McpTool> getTools();
    boolean handlesTool(String toolName);
    McpToolResult callTool(String toolName, Map<String, Object> arguments, Context context);

    default JSONObject onToolCallCompleted(String toolName, Map<String, Object> arguments, Context context, JSONObject result) {
        return result;
    }

    /**
     * Single funneled pre-execution hook for state preparation (e.g. changeset backups)
     * and UI display text formatting.
     * Returns custom formatted status text for chat UI. Throws Exception if preparation fails.
     */
    default CharSequence prepareToolCall(String toolName, JSONObject args, Context context, WorkspaceChangesetTracker tracker) throws Exception {
        return null;
    }

    /**
     * Skill priority tier for tool selection:
     * Lower integer = higher priority / simpler tool (e.g. 1 for file/editor, 2 for terminal/browser).
     */
    default int getPriority() {
        return 1;
    }


    /**
     * Creates a tool message view for chat UI for tools handled by this McpServer.
     */
    /**
     * Lazy skills keep their tools out of the natively declared tool list until the agent loads the skill
     * through the skill-schema meta tool (used for optional, device-level or external MCP servers).
     */
    default boolean isLazy() {
        return false;
    }

    /**
     * Whether this server should appear in the model's skill catalog. Lazy external servers return true
     * when enabled without eagerly connecting during catalog construction.
     */
    default boolean isAvailable() {
        return !getTools().isEmpty();
    }

    /**
     * Whether tool path arguments (e.g. {@code path}) refer to local workspace files that must be
     * canonicalized and checked by {@link com.vibestudio.app.chat.safety.WorkspaceBoundaryGuard}.
     */
    default boolean enforcesWorkspacePaths() {
        return true;
    }

    BaseToolMessageView createToolMessageView(Context context, String toolName);
}