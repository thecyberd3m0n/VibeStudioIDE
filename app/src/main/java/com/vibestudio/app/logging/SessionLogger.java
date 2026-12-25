package com.vibestudio.app.logging;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * Bounded, thread-safe log channel for a managed Linux process (PTY or proot subprocess).
 * Records stdin (IN), stdout (OUT), stderr (ERR), and structured records (CMD / EXIT / EVT).
 * Secrets are redacted before anything is stored.
 */
public class SessionLogger implements ProcessLogChannel {

    public static final int DEFAULT_MAX_BYTES = 256 * 1024;
    private static final int MAX_PENDING_CHARS = 8 * 1024;
    private static final String INTERNAL_MARKER = "___CMD_";

    private static final Pattern URL_CREDENTIALS = Pattern.compile("https?://[^:@\\s]+:[^@\\s]+@");
    private static final Pattern TOKENS = Pattern.compile(
            "(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|glpat-[A-Za-z0-9_\\-]{16,})");
    private static final Pattern SSH_PASSPHRASE = Pattern.compile("(ssh-keygen\\b[^\\n;&|]*?\\s-N\\s+)('[^']*'|\"[^\"]*\"|\\S+)");

    /** Same method names as {@code LogViewerService.OnLogListener}, so one class can listen to both. */
    public interface Listener extends ProcessLogChannel.Listener {
    }

    private final String mLabel;
    private final int mMaxBytes;
    private final Deque<String> mEntries = new ArrayDeque<>();
    private int mCurrentBytes = 0;
    private final List<ProcessLogChannel.Listener> mListeners = new CopyOnWriteArrayList<>();

    private volatile String mDescription = "Process stdin/stdout/stderr and command log";
    private volatile boolean mActive = false;
    private volatile int mPid = -1;
    private volatile String mCwd = "N/A";

    private final StreamAssembler mStdin = new StreamAssembler("IN ");
    private final StreamAssembler mStdout = new StreamAssembler("OUT");
    private final StreamAssembler mStderr = new StreamAssembler("ERR");

    public SessionLogger(String label) {
        this(label, DEFAULT_MAX_BYTES);
    }

    public SessionLogger(String label, int maxBytes) {
        mLabel = label;
        mMaxBytes = maxBytes;
    }

    @Override
    public String getLabel() {
        return mLabel;
    }

    @Override
    public String getDescription() {
        return mDescription;
    }

    @Override
    public void setDescription(String description) {
        if (description != null && !description.isEmpty()) {
            mDescription = description;
        }
    }

    @Override
    public boolean isActive() {
        return mActive;
    }

    @Override
    public int getPid() {
        return mPid;
    }

    @Override
    public String getCwd() {
        return mCwd;
    }

    @Override
    public void setProcessState(boolean active, int pid, String cwd) {
        mActive = active;
        mPid = active ? pid : -1;
        if (cwd != null && !cwd.isEmpty()) {
            mCwd = cwd;
        }
    }

    @Override
    public void addListener(ProcessLogChannel.Listener listener) {
        if (listener != null && !mListeners.contains(listener)) mListeners.add(listener);
    }

    @Override
    public void removeListener(ProcessLogChannel.Listener listener) {
        mListeners.remove(listener);
    }

    // --- Raw stream taps ---

    @Override
    public void onStdin(byte[] data, int offset, int count) {
        mStdin.append(data, offset, count);
    }

    @Override
    public void onStdout(byte[] data, int offset, int count) {
        mStdout.append(data, offset, count);
    }

    @Override
    public void onStderr(byte[] data, int offset, int count) {
        mStderr.append(data, offset, count);
    }

    /** Emits any partially received line (e.g. a shell prompt that has no trailing newline). */
    @Override
    public void flush() {
        mStdin.flush();
        mStdout.flush();
        mStderr.flush();
    }

    // --- Structured records ---

    @Override
    public void command(String command) {
        add("CMD", redact(command));
    }

    @Override
    public void exit(String message) {
        flush();
        add("EXIT", message);
    }

    @Override
    public void event(String message) {
        add("EVT", message);
    }

    @Override
    public void event(String message, Throwable t) {
        add("EVT", message + (t != null ? " (" + t + ")" : ""));
    }

    // --- Access ---

    @Override
    public synchronized List<String> getEntries() {
        return new ArrayList<>(mEntries);
    }

    @Override
    public synchronized String getAllText() {
        StringBuilder sb = new StringBuilder();
        for (String entry : mEntries) sb.append(entry).append('\n');
        return sb.toString();
    }

    @Override
    public void clear() {
        synchronized (this) {
            mEntries.clear();
            mCurrentBytes = 0;
        }
        for (ProcessLogChannel.Listener l : mListeners) l.onLogsCleared();
    }

    // --- Helpers ---

    public static String redact(String text) {
        if (text == null) return "";
        String s = URL_CREDENTIALS.matcher(text).replaceAll("******");
        s = TOKENS.matcher(s).replaceAll("******");
        s = SSH_PASSPHRASE.matcher(s).replaceAll("$1******");
        return s;
    }

    public static String stripAnsi(String text) {
        if (text == null) return "";
        String s = text.replaceAll("\033\\][^\007\033]*(\007|\033\\\\)", "");
        s = s.replaceAll("\033\\[[0-9;?]*[ -/]*[@-~]", "");
        s = s.replaceAll("\033[()][A-Z0-9]", "");
        s = s.replaceAll("\033[=>]", "");
        return s;
    }

    private void add(String kind, String text) {
        String entry = "[" + new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + "] " + kind + " " + text;
        synchronized (this) {
            int bytes = entry.getBytes(StandardCharsets.UTF_8).length + 1;
            while (!mEntries.isEmpty() && mCurrentBytes + bytes > mMaxBytes) {
                mCurrentBytes -= mEntries.removeFirst().getBytes(StandardCharsets.UTF_8).length + 1;
            }
            mEntries.addLast(entry);
            mCurrentBytes += bytes;
        }
        for (ProcessLogChannel.Listener l : mListeners) l.onLogAdded(entry);
    }

    /** Turns a raw byte stream into clean, redacted text lines. */
    private final class StreamAssembler {
        private final String mKind;
        private final ByteArrayOutputStream mPending = new ByteArrayOutputStream();

        StreamAssembler(String kind) {
            mKind = kind;
        }

        synchronized void append(byte[] data, int offset, int count) {
            if (data == null || count <= 0) return;
            List<String> lines = new ArrayList<>();
            for (int i = offset; i < offset + count; i++) {
                byte b = data[i];
                if (b == '\n') {
                    lines.add(takePending());
                } else {
                    mPending.write(b);
                    if (mPending.size() >= MAX_PENDING_CHARS) lines.add(takePending());
                }
            }
            for (String line : lines) emit(line);
        }

        synchronized void flush() {
            if (mPending.size() > 0) emit(takePending());
        }

        private String takePending() {
            String s = new String(mPending.toByteArray(), StandardCharsets.UTF_8);
            mPending.reset();
            return s;
        }

        private void emit(String rawLine) {
            // A carriage return rewrites the line (progress output); keep the last non-empty segment.
            String line = "";
            for (String segment : rawLine.split("\r")) {
                if (!stripAnsi(segment).trim().isEmpty()) line = segment;
            }
            line = stripAnsi(line).replaceAll("[\\x00-\\x08\\x0B-\\x1F\\x7F]", "").trim();
            if (line.isEmpty() || line.contains(INTERNAL_MARKER)) return;
            add(mKind, redact(line));
        }
    }
}
