package com.vibestudio.app.fragments;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.activity.MainActivity;
import com.vibestudio.app.chat.session.ChatSession;
import com.vibestudio.app.chat.session.ChatSessionManager;
import com.vibestudio.app.mcp.ExternalMcpConfig;
import com.vibestudio.app.mcp.ExternalMcpServer;
import com.vibestudio.app.mcp.McpClientManager;
import com.vibestudio.app.mcp.model.McpTool;
import com.vibestudio.app.service.McpService;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.tab.TabType;

import java.io.File;
import java.util.List;

public class McpFragment extends Fragment implements McpService.OnMcpServerChangeListener {

    private static final int MATCH_PARENT = -1;
    private static final int WRAP_CONTENT = -2;

    private LinearLayout mainContainer;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        Context context = getContext();
        if (context == null) return null;

        ScrollView scrollView = new ScrollView(context);
        scrollView.setBackgroundColor(Color.parseColor("#121212"));
        mainContainer = new LinearLayout(context);
        mainContainer.setOrientation(LinearLayout.VERTICAL);
        mainContainer.setPadding(0, 8, 0, 24);
        scrollView.addView(mainContainer);

        McpService service = McpService.ensureStarted();
        service.reloadExternalServers(context, findActiveWorkspacePath(), false);
        renderServers();
        return scrollView;
    }

    @Override
    public void onStart() {
        super.onStart();
        Context context = getContext();
        McpService service = McpService.ensureStarted();
        service.addListener(this);
        if (context != null) {
            service.reloadExternalServers(context, findActiveWorkspacePath(), false);
        }
        renderServers();
    }

    @Override
    public void onStop() {
        super.onStop();
        McpService service = McpService.getInstance();
        if (service != null) {
            service.removeListener(this);
        }
    }

    @Override
    public void onServerListUpdated(List<McpClientManager.McpServerInfo> servers) {
        if (getActivity() != null) {
            getActivity().runOnUiThread(this::renderServers);
        }
    }

    private String findActiveWorkspacePath() {
        List<ChatSession> sessions = ChatSessionManager.getInstance().getSessions();
        for (int i = sessions.size() - 1; i >= 0; i--) {
            String ws = sessions.get(i).getWorkspacePath();
            if (ws != null && !ws.trim().isEmpty()) return ws;
        }
        return null;
    }

    private void renderServers() {
        if (mainContainer == null) return;
        Context context = getContext();
        if (context == null) return;

        mainContainer.removeAllViews();

        // Top action bar: Edit global mcp.json + Reload
        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        actionsParams.setMargins(16, 12, 16, 4);
        actions.setLayoutParams(actionsParams);

        Button btnEdit = new Button(context);
        btnEdit.setText("Edit mcp.json");
        btnEdit.setAllCaps(false);
        btnEdit.setTextColor(Color.WHITE);
        btnEdit.setBackgroundColor(Color.parseColor("#2C2C3A"));
        LinearLayout.LayoutParams editParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        editParams.setMarginEnd(8);
        btnEdit.setLayoutParams(editParams);
        btnEdit.setOnClickListener(v -> openGlobalMcpJson(context));

        Button btnReload = new Button(context);
        btnReload.setText("Reload");
        btnReload.setAllCaps(false);
        btnReload.setTextColor(Color.parseColor("#03DAC6"));
        btnReload.setBackgroundColor(Color.parseColor("#2C2C3A"));
        LinearLayout.LayoutParams reloadParams = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        btnReload.setLayoutParams(reloadParams);
        btnReload.setOnClickListener(v -> {
            McpService.ensureStarted().reloadExternalServers(context, findActiveWorkspacePath(), true);
            renderServers();
            Toast.makeText(context, "Reloaded mcp.json servers", Toast.LENGTH_SHORT).show();
        });

        actions.addView(btnEdit);
        actions.addView(btnReload);
        mainContainer.addView(actions);

        McpService service = McpService.ensureStarted();
        McpClientManager mgr = service.getMcpClientManager();
        List<ExternalMcpServer> externalServers = mgr.getExternalServers();

        // External MCP servers from mcp.json
        addSectionHeader(context, "External MCP Servers (mcp.json)");
        if (externalServers.isEmpty()) {
            LinearLayout hintCard = createCard(context);
            TextView hint = new TextView(context);
            hint.setText("No remote MCP servers configured.\n\nAdd remote HTTP/SSE servers in ~/.vibestudio/mcp.json (global) or .mcp.json / .vscode/mcp.json / mcp.json inside a workspace.");
            hint.setTextColor(Color.parseColor("#9E9E9E"));
            hint.setTextSize(13);
            hintCard.addView(hint);
            mainContainer.addView(hintCard);
        } else {
            for (ExternalMcpServer ext : externalServers) {
                renderExternalServerCard(context, ext);
            }
        }

        // Built-in MCP servers
        addSectionHeader(context, "Built-in MCP Servers");
        List<McpClientManager.McpServerInfo> allInfos = service.getConfiguredServers();
        for (McpClientManager.McpServerInfo server : allInfos) {
            if (isExternalName(externalServers, server.getName())) continue;
            LinearLayout card = createCard(context);

            TextView name = new TextView(context);
            name.setText("MCP: " + server.getName());
            name.setTextColor(Color.WHITE);
            name.setTextSize(15);
            name.setTypeface(null, Typeface.BOLD);

            TextView info = new TextView(context);
            info.setText(server.getStatus());
            info.setTextColor(Color.parseColor(server.getColor()));
            info.setTextSize(13);
            info.setPadding(0, 6, 0, 0);

            card.addView(name);
            card.addView(info);
            mainContainer.addView(card);
        }
    }

    private void renderExternalServerCard(Context context, ExternalMcpServer ext) {
        ExternalMcpConfig cfg = ext.getConfig();
        LinearLayout card = createCard(context);

        TextView title = new TextView(context);
        title.setText(cfg.getName() + "  [" + cfg.getTransport().name() + " · " + cfg.getSource().name().toLowerCase() + "]");
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        title.setTypeface(null, Typeface.BOLD);
        card.addView(title);

        TextView target = new TextView(context);
        target.setText(cfg.getUrl());
        target.setTextColor(Color.parseColor("#B0B0B0"));
        target.setTextSize(12);
        target.setPadding(0, 4, 0, 0);
        card.addView(target);

        TextView status = new TextView(context);
        if (!cfg.isEnabled()) {
            status.setText("Disabled");
            status.setTextColor(Color.parseColor("#888888"));
        } else if (ext.getLastError() != null && !ext.isConnected()) {
            status.setText("Error: " + ext.getLastError());
            status.setTextColor(Color.parseColor("#F44336"));
        } else if (ext.isConnected()) {
            status.setText("Connected · " + ext.getDiscoveredToolCount() + " tool(s)");
            status.setTextColor(Color.parseColor("#4CAF50"));
        } else {
            status.setText("Ready (connects lazily on first use)");
            status.setTextColor(Color.parseColor("#03DAC6"));
        }
        status.setTextSize(13);
        status.setPadding(0, 6, 0, 0);
        card.addView(status);

        if (cfg.isEnabled()) {
            Button btnTest = new Button(context);
            btnTest.setText("Test Connection");
            btnTest.setAllCaps(false);
            btnTest.setTextColor(Color.WHITE);
            btnTest.setBackgroundColor(Color.parseColor("#2C2C3A"));
            LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
            btnParams.topMargin = 10;
            btnTest.setLayoutParams(btnParams);
            btnTest.setOnClickListener(v -> {
                btnTest.setEnabled(false);
                status.setText("Connecting...");
                status.setTextColor(Color.parseColor("#FFB74D"));
                new Thread(() -> {
                    try {
                        List<McpTool> tools = ext.reconnectAndListTools(context);
                        if (getActivity() != null) {
                            getActivity().runOnUiThread(() -> {
                                Toast.makeText(context, cfg.getName() + ": " + tools.size() + " tool(s) loaded", Toast.LENGTH_SHORT).show();
                                renderServers();
                            });
                        }
                    } catch (Exception e) {
                        if (getActivity() != null) {
                            getActivity().runOnUiThread(() -> {
                                Toast.makeText(context, cfg.getName() + " failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                                renderServers();
                            });
                        }
                    }
                }, "mcp-test-" + cfg.getName()).start();
            });
            card.addView(btnTest);
        }

        mainContainer.addView(card);
    }

    private void openGlobalMcpJson(Context context) {
        File file = ExternalMcpConfig.ensureGlobalConfigExists(context);
        if (getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).openFileInEditor(file.getAbsolutePath());
        } else {
            EditorFragment frag = EditorFragment.newInstance(file.getAbsolutePath());
            TabManager.getInstance().openTab(TabType.EDITOR, file.getName(), frag);
        }
    }

    private void addSectionHeader(Context context, String label) {
        TextView header = new TextView(context);
        header.setText(label);
        header.setTextColor(Color.parseColor("#03DAC6"));
        header.setTextSize(13);
        header.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.setMargins(20, 18, 20, 4);
        header.setLayoutParams(params);
        mainContainer.addView(header);
    }

    private static boolean isExternalName(List<ExternalMcpServer> externalServers, String name) {
        for (ExternalMcpServer s : externalServers) {
            if (s.getName().equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    private LinearLayout createCard(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.setMargins(16, 10, 16, 0);
        card.setLayoutParams(params);
        card.setPadding(24, 20, 24, 20);
        card.setBackgroundColor(Color.parseColor("#1E1E1E"));
        return card;
    }
}
