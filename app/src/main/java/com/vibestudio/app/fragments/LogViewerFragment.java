package com.vibestudio.app.fragments;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.terminal.TerminalSession;
import com.vibestudio.app.R;
import com.vibestudio.app.git.GitManager;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.logging.SessionLogger;
import com.vibestudio.app.terminal.TerminalSessionManager;
import com.vibestudio.app.util.FontUtils;
import com.vibestudio.app.view.LogLineAdapter;
import com.vibestudio.app.view.LogSelectionController;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class LogViewerFragment extends Fragment implements LogViewerService.OnLogListener, SessionLogger.Listener {

    private static final int MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP_CONTENT = ViewGroup.LayoutParams.WRAP_CONTENT;

    public static class SystemServiceInfo {
        public final String name;
        public final String serviceName;
        public final String description;
        public final String path;
        public final boolean isEnabled;

        public SystemServiceInfo(String name, String serviceName, String description, String path, boolean isEnabled) {
            this.name = name;
            this.serviceName = serviceName;
            this.description = description != null ? description : "Systemd Service";
            this.path = path;
            this.isEnabled = isEnabled;
        }
    }

    private enum Mode {
        PROCESS_LIST,
        GLOBAL_LOGCAT,
        SYSTEM_JOURNAL,
        SERVICE_LOG,
        SESSION_CHANNEL
    }

    private View mContainerProcessList;
    private View mContainerLogDetail;
    private LinearLayout mLlProcessContainer;

    private TextView mTvLogDetailTitle;
    private RecyclerView mRvLogContent;
    private LogLineAdapter mLogAdapter;
    private LogSelectionController mSelectionController;
    private LinearLayoutManager mLayoutManager;
    private Button mBtnBack;
    private Button mBtnCopy;
    private Button mBtnClear;

    private Mode mCurrentMode = Mode.PROCESS_LIST;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private LogViewerService mLogService;
    private SessionLogger mCurrentChannel;
    private SystemServiceInfo mSelectedService;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_log_viewer, container, false);

        mContainerProcessList = view.findViewById(R.id.container_process_list);
        mContainerLogDetail = view.findViewById(R.id.container_log_detail);
        mLlProcessContainer = view.findViewById(R.id.ll_process_container);

        mTvLogDetailTitle = view.findViewById(R.id.tv_log_detail_title);
        mRvLogContent = view.findViewById(R.id.rv_log_content);
        if (mRvLogContent != null) {
            mLayoutManager = new LinearLayoutManager(getContext());
            mRvLogContent.setLayoutManager(mLayoutManager);
            mLogAdapter = new LogLineAdapter(getContext());
            mRvLogContent.setAdapter(mLogAdapter);
            mSelectionController = new LogSelectionController(requireContext(), mRvLogContent, mLogAdapter);
        }

        mBtnBack = view.findViewById(R.id.btn_back_to_processes);
        mBtnCopy = view.findViewById(R.id.btn_copy_logs);
        mBtnClear = view.findViewById(R.id.btn_clear_logs);

        mLogService = LogViewerService.getInstance();

        if (mBtnBack != null) {
            mBtnBack.setOnClickListener(v -> showProcessList());
        }

        if (mBtnCopy != null) {
            mBtnCopy.setOnClickListener(v -> {
                Context context = getContext();
                if (context != null && mLogAdapter != null) {
                    ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                    String label = (mCurrentMode == Mode.GLOBAL_LOGCAT || mCurrentMode == Mode.SYSTEM_JOURNAL || mCurrentMode == Mode.SERVICE_LOG || mCurrentChannel == null)
                            ? "VibeStudio Logs" : "VibeStudio " + mCurrentChannel.getLabel();
                    ClipData clip = ClipData.newPlainText(label, mLogAdapter.getAllText());
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(clip);
                        Toast.makeText(context, "Logs copied to clipboard!", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        if (mBtnClear != null) {
            mBtnClear.setOnClickListener(v -> {
                if (mCurrentMode == Mode.GLOBAL_LOGCAT) {
                    mLogService.clear();
                } else if (mCurrentMode == Mode.SYSTEM_JOURNAL || mCurrentMode == Mode.SERVICE_LOG) {
                    if (mLogAdapter != null) mLogAdapter.clear();
                } else if (mCurrentMode == Mode.SESSION_CHANNEL && mCurrentChannel != null) {
                    mCurrentChannel.clear();
                }
            });
        }

        showProcessList();
        return view;
    }

    @Override
    public void onStart() {
        super.onStart();
        if (mCurrentMode == Mode.GLOBAL_LOGCAT || mCurrentMode == Mode.SYSTEM_JOURNAL || mCurrentMode == Mode.SERVICE_LOG || mCurrentMode == Mode.SESSION_CHANNEL) {
            reloadCurrentLogDetail();
            attachListeners();
        }
    }

    @Override
    public void onStop() {
        super.onStop();
        if (mSelectionController != null) mSelectionController.finish();
        detachListeners();
    }

    private void showProcessList() {
        if (mSelectionController != null) mSelectionController.finish();
        mCurrentMode = Mode.PROCESS_LIST;
        detachListeners();
        mCurrentChannel = null;
        mSelectedService = null;
        if (mContainerProcessList != null) mContainerProcessList.setVisibility(View.VISIBLE);
        if (mContainerLogDetail != null) mContainerLogDetail.setVisibility(View.GONE);

        renderProcessList();
    }

    private void renderProcessList() {
        if (mLlProcessContainer == null || getContext() == null) return;
        mLlProcessContainer.removeAllViews();

        Context context = getContext();

        // 1. SYSTEM SECTION
        addSectionHeader(context, "SYSTEM SERVICES & LOGS");

        int globalPid = Process.myPid();
        String globalPath = context.getFilesDir() != null ? context.getFilesDir().getAbsolutePath() : "App Sandbox";
        addProcessCard(context, "Global Logcat", "Android system & app stdout/stderr (~10KB max)",
                globalPid, globalPath, true, () -> openLogDetail(Mode.GLOBAL_LOGCAT));

        addProcessCard(context, "System Journal (journalctl)", "Debian background services, systemctl & daemon logs",
                1, "/var/log", true, () -> openLogDetail(Mode.SYSTEM_JOURNAL));

        // Discovered Systemd Services
        List<SystemServiceInfo> services = discoverSystemServices(context);
        for (SystemServiceInfo svc : services) {
            addProcessCard(context, svc.name, svc.description,
                    -1, svc.path, svc.isEnabled, () -> {
                        mSelectedService = svc;
                        openLogDetail(Mode.SERVICE_LOG);
                    });
        }

        // 2. MANAGED PROCESSES SECTION
        addSectionHeader(context, "MANAGED PROCESSES & PTYs");

        GitManager.getInstance().getGitLogger();
        for (SessionLogger channel : mLogService.getChannels()) {
            boolean isGit = GitManager.GIT_SESSION_LABEL.equals(channel.getLabel());
            TerminalSession session = isGit ? GitManager.getInstance().getGitSession() : null;
            boolean running = session != null && session.isRunning();
            int pid = running ? session.getPid() : -1;
            String cwd = session != null && session.getCwd() != null ? session.getCwd() : "N/A";
            addProcessCard(context, channel.getLabel(), "PTY stdin/stdout and command log",
                    pid, cwd, running, () -> {
                        mCurrentChannel = channel;
                        openLogDetail(Mode.SESSION_CHANNEL);
                    });
        }
    }

    private void addSectionHeader(Context context, String title) {
        TextView tvHeader = new TextView(context);
        tvHeader.setText(title);
        tvHeader.setTextColor(Color.parseColor("#BB86FC"));
        tvHeader.setTextSize(11);
        tvHeader.setTypeface(FontUtils.getMonospaceTypeface(context), Typeface.BOLD);
        tvHeader.setPadding(4, 16, 4, 12);
        mLlProcessContainer.addView(tvHeader);
    }

    private void addProcessCard(Context context, String label, String description,
                                int pid, String path, boolean isActive, Runnable onClick) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(20, 20, 20, 20);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#1E1E2E"));
        cardBg.setCornerRadius(16f);
        cardBg.setStroke(2, Color.parseColor("#2E2E3E"));
        card.setBackground(cardBg);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        cardParams.setMargins(0, 0, 0, 20);
        card.setLayoutParams(cardParams);

        // Header Row: Label & Status Badge
        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        TextView tvLabel = new TextView(context);
        tvLabel.setText(label);
        tvLabel.setTextColor(Color.parseColor("#BB86FC"));
        tvLabel.setTextSize(16);
        tvLabel.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        tvLabel.setLayoutParams(labelParams);

        TextView tvStatus = new TextView(context);
        if (isActive) {
            tvStatus.setText("● Active");
            tvStatus.setTextColor(Color.parseColor("#03DAC6"));
        } else {
            tvStatus.setText("● Idle");
            tvStatus.setTextColor(Color.parseColor("#8E8EA0"));
        }
        tvStatus.setTextSize(12);
        tvStatus.setPadding(8, 0, 0, 0);

        headerRow.addView(tvLabel);
        headerRow.addView(tvStatus);
        card.addView(headerRow);

        // Description
        TextView tvDesc = new TextView(context);
        tvDesc.setText(description);
        tvDesc.setTextColor(Color.parseColor("#CDD6F4"));
        tvDesc.setTextSize(12);
        tvDesc.setPadding(0, 8, 0, 4);
        card.addView(tvDesc);

        // Details Row: PID & Path
        LinearLayout detailsRow = new LinearLayout(context);
        detailsRow.setOrientation(LinearLayout.HORIZONTAL);
        detailsRow.setPadding(0, 6, 0, 0);

        TextView tvPid = new TextView(context);
        tvPid.setText("PID: " + (pid > 0 ? pid : "N/A"));
        tvPid.setTextColor(Color.parseColor("#8E8EA0"));
        tvPid.setTextSize(11);
        tvPid.setTypeface(FontUtils.getMonospaceTypeface(context));

        TextView tvPath = new TextView(context);
        tvPath.setText("  •  Path: " + path);
        tvPath.setTextColor(Color.parseColor("#8E8EA0"));
        tvPath.setTextSize(11);
        tvPath.setSingleLine(true);
        tvPath.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams pathParams = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        tvPath.setLayoutParams(pathParams);

        detailsRow.addView(tvPid);
        detailsRow.addView(tvPath);
        card.addView(detailsRow);

        card.setOnClickListener(v -> onClick.run());
        mLlProcessContainer.addView(card);
    }

    private List<SystemServiceInfo> discoverSystemServices(Context context) {
        List<SystemServiceInfo> list = new ArrayList<>();
        File filesDir = context.getApplicationContext().getFilesDir();
        File deb = new File(filesDir, "debian-fs");
        if (!deb.exists()) return list;

        File[] searchDirs = new File[] {
                new File(deb, "etc/systemd/system"),
                new File(deb, "lib/systemd/system")
        };

        Set<String> seen = new HashSet<>();

        for (File dir : searchDirs) {
            if (!dir.exists() || !dir.isDirectory()) continue;
            File[] files = dir.listFiles((d, name) -> name.endsWith(".service") && !name.contains("@"));
            if (files == null) continue;

            for (File f : files) {
                String name = f.getName();
                if (seen.contains(name)) continue;
                seen.add(name);

                String serviceName = name.substring(0, name.length() - ".service".length());
                String description = serviceName;

                try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        line = line.trim();
                        if (line.startsWith("Description=")) {
                            description = line.substring("Description=".length()).trim();
                            break;
                        }
                    }
                } catch (Exception ignored) {}

                String relativePath = f.getAbsolutePath().replace(deb.getAbsolutePath(), "");
                list.add(new SystemServiceInfo(name, serviceName, description, relativePath, true));
            }
        }

        return list;
    }

    private void openLogDetail(Mode mode) {
        mCurrentMode = mode;
        if (mContainerProcessList != null) mContainerProcessList.setVisibility(View.GONE);
        if (mContainerLogDetail != null) mContainerLogDetail.setVisibility(View.VISIBLE);
        reloadCurrentLogDetail();
        attachListeners();
    }

    private void attachListeners() {
        if (mCurrentMode == Mode.GLOBAL_LOGCAT && mLogService != null) {
            mLogService.addListener(this);
        } else if (mCurrentMode == Mode.SESSION_CHANNEL && mCurrentChannel != null) {
            mCurrentChannel.addListener(this);
        }
    }

    private void detachListeners() {
        if (mLogService != null) mLogService.removeListener(this);
        if (mCurrentChannel != null) mCurrentChannel.removeListener(this);
    }

    private void reloadCurrentLogDetail() {
        if (mCurrentMode == Mode.GLOBAL_LOGCAT) {
            if (mTvLogDetailTitle != null) {
                mTvLogDetailTitle.setText("Global Logcat (~10KB Max)");
            }
            if (mLogAdapter != null && mLogService != null) {
                mLogAdapter.setLines(mLogService.getLogList());
            }
            scrollToBottom();
        } else if (mCurrentMode == Mode.SYSTEM_JOURNAL) {
            if (mTvLogDetailTitle != null) {
                mTvLogDetailTitle.setText("System Journal (journalctl)");
            }
            if (mLogAdapter != null) {
                List<String> loadingMsg = new ArrayList<>();
                loadingMsg.add("[system] Fetching system journal logs via journalctl...");
                mLogAdapter.setLines(loadingMsg);
            }
            fetchSystemJournalLogs();
        } else if (mCurrentMode == Mode.SERVICE_LOG && mSelectedService != null) {
            if (mTvLogDetailTitle != null) {
                mTvLogDetailTitle.setText(mSelectedService.name + " (" + mSelectedService.serviceName + ")");
            }
            if (mLogAdapter != null) {
                List<String> loadingMsg = new ArrayList<>();
                loadingMsg.add("[system] Fetching logs for " + mSelectedService.serviceName + " via journalctl...");
                mLogAdapter.setLines(loadingMsg);
            }
            fetchServiceLogs(mSelectedService.serviceName);
        } else if (mCurrentMode == Mode.SESSION_CHANNEL && mCurrentChannel != null) {
            if (mTvLogDetailTitle != null) {
                mTvLogDetailTitle.setText(mCurrentChannel.getLabel());
            }
            mCurrentChannel.flush();
            if (mLogAdapter != null) {
                mLogAdapter.setLines(mCurrentChannel.getEntries());
            }
            scrollToBottom();
        }
    }

    private void fetchSystemJournalLogs() {
        Context context = getContext();
        if (context == null) return;

        new Thread(() -> {
            List<String> logs = new ArrayList<>();
            try {
                File filesDir = context.getApplicationContext().getFilesDir();
                File libDir = new File(context.getApplicationInfo().nativeLibraryDir);
                File deb = new File(filesDir, "debian-fs");

                if (!deb.exists()) {
                    logs.add("[system] Debian rootfs not installed yet.");
                } else {
                    TerminalSessionManager.prepareProotShim(context);
                    File prootTmp = new File(filesDir, "proot-tmp");
                    if (!prootTmp.exists()) {
                        prootTmp.mkdirs();
                    }

                    ProcessBuilder pb = new ProcessBuilder(
                            new File(libDir, "libproot.so").getPath(),
                            "-0",
                            "--link2symlink",
                            "-r", deb.getPath(),
                            "-b", "/dev",
                            "-b", "/proc",
                            "-b", "/sys",
                            "-w", "/home/dev",
                            "journalctl", "-n", "200", "--no-pager"
                    );
                    pb.environment().put("PATH", "/usr/local/bin:/usr/bin:/bin");
                    pb.environment().put("HOME", "/home/dev");
                    pb.environment().put("PROOT_LOADER", new File(libDir, "libprootloader.so").getAbsolutePath());
                    pb.environment().put("PROOT_TMP_DIR", prootTmp.getAbsolutePath());
                    pb.environment().put("PROOT_OWNER_DB", new File(filesDir, "proot-owners.db").getAbsolutePath());
                    pb.redirectErrorStream(true);

                    java.lang.Process process = pb.start();
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                        String lineStr;
                        while ((lineStr = reader.readLine()) != null) {
                            logs.add(lineStr);
                        }
                    }
                    process.waitFor();
                }
            } catch (Exception e) {
                logs.add("[system error] Failed to query system journal: " + e.getMessage());
            }

            if (logs.isEmpty()) {
                logs.add("[system] No journal entries found.");
            }

            mHandler.post(() -> {
                if (mCurrentMode == Mode.SYSTEM_JOURNAL && mLogAdapter != null) {
                    mLogAdapter.setLines(logs);
                    scrollToBottom();
                }
            });
        });
    }

    private void fetchServiceLogs(String serviceName) {
        Context context = getContext();
        if (context == null) return;

        new Thread(() -> {
            List<String> logs = new ArrayList<>();
            try {
                File filesDir = context.getApplicationContext().getFilesDir();
                File libDir = new File(context.getApplicationInfo().nativeLibraryDir);
                File deb = new File(filesDir, "debian-fs");

                if (!deb.exists()) {
                    logs.add("[system] Debian rootfs not installed yet.");
                } else {
                    TerminalSessionManager.prepareProotShim(context);
                    File prootTmp = new File(filesDir, "proot-tmp");
                    if (!prootTmp.exists()) {
                        prootTmp.mkdirs();
                    }

                    ProcessBuilder pb = new ProcessBuilder(
                            new File(libDir, "libproot.so").getPath(),
                            "-0",
                            "--link2symlink",
                            "-r", deb.getPath(),
                            "-b", "/dev",
                            "-b", "/proc",
                            "-b", "/sys",
                            "-w", "/home/dev",
                            "journalctl", "-u", serviceName, "-n", "200", "--no-pager"
                    );
                    pb.environment().put("PATH", "/usr/local/bin:/usr/bin:/bin");
                    pb.environment().put("HOME", "/home/dev");
                    pb.environment().put("PROOT_LOADER", new File(libDir, "libprootloader.so").getAbsolutePath());
                    pb.environment().put("PROOT_TMP_DIR", prootTmp.getAbsolutePath());
                    pb.environment().put("PROOT_OWNER_DB", new File(filesDir, "proot-owners.db").getAbsolutePath());
                    pb.redirectErrorStream(true);

                    java.lang.Process process = pb.start();
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                        String lineStr;
                        while ((lineStr = reader.readLine()) != null) {
                            logs.add(lineStr);
                        }
                    }
                    process.waitFor();
                }
            } catch (Exception e) {
                logs.add("[system error] Failed to query journal for " + serviceName + ": " + e.getMessage());
            }

            if (logs.isEmpty()) {
                logs.add("[system] No journal entries found for " + serviceName + ".");
            }

            mHandler.post(() -> {
                if (mCurrentMode == Mode.SERVICE_LOG && mLogAdapter != null) {
                    mLogAdapter.setLines(logs);
                    scrollToBottom();
                }
            });
        });
    }

    @Override
    public void onLogAdded(String logEntry) {
        mHandler.post(() -> {
            if (mLogAdapter != null) {
                mLogAdapter.appendLine(logEntry);
                if (!mLogAdapter.hasSelection()) scrollToBottom();
            }
        });
    }

    @Override
    public void onLogsCleared() {
        mHandler.post(() -> {
            if (mLogAdapter != null) {
                mLogAdapter.clear();
            }
        });
    }

    private void scrollToBottom() {
        if (mRvLogContent != null && mLogAdapter != null && mLogAdapter.getItemCount() > 0) {
            mRvLogContent.post(() -> mRvLogContent.smoothScrollToPosition(mLogAdapter.getItemCount() - 1));
        }
    }
}
