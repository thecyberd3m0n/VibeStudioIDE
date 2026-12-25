package com.vibestudio.app.logging;

import java.util.List;

/**
 * Unified log channel contract for managed Linux processes (interactive PTYs,
 * one-shot proot subprocesses, and long-lived daemons such as language servers).
 */
public interface ProcessLogChannel {

    /** Same method names as {@code LogViewerService.OnLogListener}, so one class can listen to both. */
    interface Listener {
        void onLogAdded(String entry);

        void onLogsCleared();
    }

    String getLabel();

    String getDescription();

    void setDescription(String description);

    boolean isActive();

    int getPid();

    String getCwd();

    void setProcessState(boolean active, int pid, String cwd);

    void onStdin(byte[] data, int offset, int count);

    void onStdout(byte[] data, int offset, int count);

    void onStderr(byte[] data, int offset, int count);

    void flush();

    void command(String command);

    void exit(String message);

    void event(String message);

    void event(String message, Throwable t);

    List<String> getEntries();

    String getAllText();

    void clear();

    void addListener(Listener listener);

    void removeListener(Listener listener);
}
