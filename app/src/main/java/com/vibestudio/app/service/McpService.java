package com.vibestudio.app.service;

import android.util.Log;

import com.vibestudio.app.mcp.McpClientManager;

import java.util.ArrayList;
import java.util.List;

/**
 * In-process MCP service singleton, lazily started the first time the user talks to the Assistant.
 */
public class McpService {

    private static final String TAG = "McpService";
    private static McpService sInstance;

    private final McpClientManager mcpClientManager;
    private final List<OnMcpServerChangeListener> listeners = new ArrayList<>();

    public interface OnMcpServerChangeListener {
        void onServerListUpdated(List<McpClientManager.McpServerInfo> servers);
    }

    private McpService() {
        Log.i(TAG, "McpService: Lazily initializing MCP subsystem...");
        mcpClientManager = new McpClientManager();
        Log.i(TAG, "McpService ready. Configured servers count: " + mcpClientManager.getConfiguredServers().size());
    }

    public static synchronized McpService getInstance() {
        return sInstance;
    }

    public static synchronized McpService ensureStarted() {
        if (sInstance == null) {
            sInstance = new McpService();
        }
        return sInstance;
    }

    public List<McpClientManager.McpServerInfo> getConfiguredServers() {
        List<McpClientManager.McpServerInfo> servers = mcpClientManager.getConfiguredServers();
        Log.d(TAG, "getConfiguredServers returned " + servers.size() + " server(s)");
        return servers;
    }

    public McpClientManager getMcpClientManager() {
        return mcpClientManager;
    }

    public void reloadExternalServers(android.content.Context context, String workspacePath, boolean force) {
        if (mcpClientManager.reloadExternalServers(context, workspacePath, force)) {
            notifyServersChanged();
        }
    }

    public void addListener(OnMcpServerChangeListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
            Log.d(TAG, "Listener added. Active listeners: " + listeners.size());
        }
    }

    public void removeListener(OnMcpServerChangeListener listener) {
        if (listeners.remove(listener)) {
            Log.d(TAG, "Listener removed. Active listeners: " + listeners.size());
        }
    }

    public void notifyServersChanged() {
        List<McpClientManager.McpServerInfo> servers = getConfiguredServers();
        Log.i(TAG, "Notifying " + listeners.size() + " listener(s) of server changes");
        for (OnMcpServerChangeListener listener : new ArrayList<>(listeners)) {
            listener.onServerListUpdated(servers);
        }
    }
}
