package com.vibestudio.app.proot;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;

import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.logging.ProcessLogChannel;
import com.vibestudio.app.logging.SessionLogger;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.service.TerminalService;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unified execution engine for non-PTY Linux processes running inside the bundled Debian rootfs
 * via {@code libproot.so} and direct OS pipes ({@link ProcessBuilder}).
 *
 * <p>Handles shared proot environment setup, host/guest path and URI mapping, short-lived
 * command execution with non-blocking stream draining and strict deadlines, and long-lived
 * stdio daemons (such as language servers).
 */
public class ProotProcessManager {

    private static final String TAG = "ProotProcessManager";
    private static final int DEFAULT_TIMEOUT_MS = 10_000;
    private static final int IO_BUFFER_BYTES = 8192;

    private static ProotProcessManager sInstance;

    public interface CommandCallback {
        void onResult(CommandResult result);
    }

    public interface LineConsumer {
        void onLine(String line);
    }

    public static final class CommandResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;
        public final boolean timedOut;

        public CommandResult(int exitCode, String stdout, String stderr, boolean timedOut) {
            this.exitCode = exitCode;
            this.stdout = stdout != null ? stdout : "";
            this.stderr = stderr != null ? stderr : "";
            this.timedOut = timedOut;
        }

        public boolean isSuccess() {
            return !timedOut && exitCode == 0;
        }

        /** Returns stdout and stderr joined with a newline when both are non-empty. */
        public String getCombinedOutput() {
            if (stdout.isEmpty()) return stderr;
            if (stderr.isEmpty()) return stdout;
            return stdout.endsWith("\n") ? stdout + stderr : stdout + "\n" + stderr;
        }
    }

    /** Long-lived proot subprocess exposing raw stdin/stdout pipes and streaming stderr to its log channel. */
    public final class ManagedProotProcess {
        private final Process mProcess;
        private final int mPid;
        private final String mGuestCwd;
        private final ProcessLogChannel mChannel;
        private final Thread mStderrThread;

        ManagedProotProcess(Process process, String guestCwd, ProcessLogChannel channel) {
            mProcess = process;
            mPid = extractPid(process);
            mGuestCwd = guestCwd;
            mChannel = channel;
            if (mChannel != null) {
                mChannel.setProcessState(true, mPid, mGuestCwd);
                mChannel.event("Process started (pid=" + mPid + ", cwd=" + mGuestCwd + ")");
            }
            mStderrThread = new Thread(() -> {
                byte[] buf = new byte[IO_BUFFER_BYTES];
                try (InputStream err = mProcess.getErrorStream()) {
                    int n;
                    while ((n = err.read(buf)) != -1) {
                        if (mChannel != null) mChannel.onStderr(buf, 0, n);
                    }
                } catch (IOException ignored) {
                } finally {
                    int exitCode = -1;
                    try {
                        exitCode = mProcess.waitFor();
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                    mActiveDaemons.remove(this);
                    if (mChannel != null) {
                        mChannel.setProcessState(false, -1, mGuestCwd);
                        mChannel.exit("Process exited (code=" + exitCode + ")");
                    }
                }
            }, "ProotStderr-" + mPid);
            mStderrThread.setDaemon(true);
            mStderrThread.start();
        }

        public InputStream getInputStream() {
            return mProcess.getInputStream();
        }

        public OutputStream getOutputStream() {
            return mProcess.getOutputStream();
        }

        public int getPid() {
            return mPid;
        }

        public String getCwd() {
            return mGuestCwd;
        }

        public ProcessLogChannel getLogChannel() {
            return mChannel;
        }

        public boolean isRunning() {
            return mProcess.isAlive();
        }

        public int waitForExit(long timeoutMs) throws InterruptedException {
            if (timeoutMs <= 0) {
                return mProcess.waitFor();
            }
            if (mProcess.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                return mProcess.exitValue();
            }
            return -1;
        }

        public void stop(long graceMs) {
            mActiveDaemons.remove(this);
            try {
                mProcess.getOutputStream().close();
            } catch (IOException ignored) {}
            if (mProcess.isAlive()) {
                mProcess.destroy();
                if (graceMs > 0) {
                    try {
                        mProcess.waitFor(graceMs, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (mProcess.isAlive()) {
                    mProcess.destroyForcibly();
                }
            }
            mStderrThread.interrupt();
            if (mChannel != null) {
                mChannel.setProcessState(false, -1, mGuestCwd);
            }
        }
    }

    private final ExecutorService mExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ProotCmdWorker");
        t.setDaemon(true);
        return t;
    });
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final Set<ManagedProotProcess> mActiveDaemons = Collections.synchronizedSet(new HashSet<>());
    private final Set<Process> mRunningOneShots = Collections.synchronizedSet(new HashSet<>());
    private final Map<String, AtomicInteger> mChannelActiveCounts = new ConcurrentHashMap<>();

    private ProotProcessManager() {}

    public static synchronized ProotProcessManager getInstance() {
        if (sInstance == null) {
            sInstance = new ProotProcessManager();
        }
        return sInstance;
    }

    // --- Shared Proot Setup & Path Translation ---

    /**
     * proot links against libtalloc.so.2, but Android only extracts lib*.so; expose it through a symlink dir on
     * LD_LIBRARY_PATH. The nativeLibraryDir moves on every APK reinstall, so recreate the symlink each launch.
     */
    public static File prepareProotShim(Context context) throws Exception {
        File shim = new File(context.getApplicationContext().getFilesDir(), "proot-shim");
        shim.mkdirs();
        File talloc = new File(shim, "libtalloc.so.2");
        talloc.delete();
        Os.symlink(new File(context.getApplicationInfo().nativeLibraryDir, "libtalloc.so").getPath(), talloc.getPath());
        return shim;
    }

    public static File getDebianRoot(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), "debian-fs");
    }

    public static String getProotBinaryPath(Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libproot.so").getAbsolutePath();
    }

    public static String toGuestPath(Context context, String hostOrGuestPath) {
        if (hostOrGuestPath == null || hostOrGuestPath.trim().isEmpty()) {
            return "/home/dev";
        }
        String debRoot = getDebianRoot(context).getAbsolutePath();
        if (hostOrGuestPath.equals(debRoot)) {
            return "/";
        }
        if (hostOrGuestPath.startsWith(debRoot + "/")) {
            return hostOrGuestPath.substring(debRoot.length());
        }
        return hostOrGuestPath;
    }

    public static String toHostPath(Context context, String guestPath) {
        File debRoot = getDebianRoot(context);
        if (guestPath == null || guestPath.trim().isEmpty()) {
            return new File(debRoot, "home/dev").getAbsolutePath();
        }
        String debRootPath = debRoot.getAbsolutePath();
        if (guestPath.equals(debRootPath) || guestPath.startsWith(debRootPath + "/")) {
            return guestPath;
        }
        if (guestPath.startsWith("/")) {
            return new File(debRoot, guestPath.substring(1)).getAbsolutePath();
        }
        return new File(debRoot, "home/dev/" + guestPath).getAbsolutePath();
    }

    public static String toGuestFileUri(Context context, String hostOrGuestPath) {
        String guestPath = toGuestPath(context, hostOrGuestPath);
        if (!guestPath.startsWith("/")) {
            guestPath = "/home/dev/" + guestPath;
        }
        try {
            return new URI("file", "", guestPath, null).toASCIIString();
        } catch (Exception e) {
            return "file://" + guestPath;
        }
    }

    public static String fromGuestFileUri(Context context, String uri) {
        if (uri == null || uri.isEmpty()) return null;
        try {
            URI parsed = new URI(uri);
            if ("file".equalsIgnoreCase(parsed.getScheme()) && parsed.getPath() != null) {
                return toHostPath(context, parsed.getPath());
            }
        } catch (Exception ignored) {}
        return toHostPath(context, uri);
    }

    public static String resolveGuestCwd(Context context, String initialCwd) {
        if (initialCwd == null || initialCwd.trim().isEmpty()) {
            return "/home/dev";
        }
        File debRoot = getDebianRoot(context);
        String debRootPath = debRoot.getAbsolutePath();
        if (initialCwd.equals(debRootPath)) {
            return "/";
        }
        if (initialCwd.startsWith(debRootPath + "/")) {
            return initialCwd.substring(debRootPath.length());
        }
        if (new File(initialCwd).isDirectory()) {
            return initialCwd;
        }
        if (initialCwd.startsWith("/") && new File(debRoot, initialCwd.substring(1)).isDirectory()) {
            return initialCwd;
        }
        return "/home/dev";
    }

    public static Map<String, String> buildProotEnv(Context context) throws Exception {
        Context appCtx = context.getApplicationContext();
        File filesDir = appCtx.getFilesDir();
        String libDir = appCtx.getApplicationInfo().nativeLibraryDir;
        File shimDir = prepareProotShim(appCtx);
        File prootTmp = new File(filesDir, "proot-tmp");
        prootTmp.mkdirs();

        Map<String, String> env = new HashMap<>();
        env.put("LD_LIBRARY_PATH", shimDir.getAbsolutePath() + ":" + libDir);
        env.put("PROOT_LOADER", new File(libDir, "libprootloader.so").getAbsolutePath());
        env.put("PROOT_TMP_DIR", prootTmp.getAbsolutePath());
        env.put("PROOT_OWNER_DB", new File(filesDir, "proot-owners.db").getAbsolutePath());
        return env;
    }

    public static String[] buildProotEnvArray(Context context) throws Exception {
        Map<String, String> env = buildProotEnv(context);
        String[] result = new String[env.size()];
        int i = 0;
        for (Map.Entry<String, String> entry : env.entrySet()) {
            result[i++] = entry.getKey() + "=" + entry.getValue();
        }
        return result;
    }

    /**
     * Builds the argument list (without the {@code libproot.so} executable itself) for running inside
     * the Debian rootfs. Used by {@link ProotProcessManager} and {@code TerminalSessionManager}.
     */
    public static List<String> buildProotArgs(Context context, String guestCwd, boolean asRoot,
                                              String term, String... guestCmd) {
        Context appCtx = context.getApplicationContext();
        File filesDir = appCtx.getFilesDir();
        File debianFs = getDebianRoot(appCtx);
        String debRoot = debianFs.getAbsolutePath();

        List<String> args = new ArrayList<>();
        args.add("-0");
        args.add("--link2symlink");
        args.add("--sysvipc");
        args.add("-r");
        args.add(debRoot);
        args.add("-b");
        args.add("/dev");
        args.add("-b");
        args.add("/proc");
        args.add("-b");
        args.add("/sys");

        if (!asRoot) {
            File sudoBin = new File(debianFs, "usr/bin/sudo");
            if (sudoBin.isFile()) {
                try { Os.chmod(sudoBin.getPath(), 04755); } catch (Exception ignored) {}
            }
            File homeDir = new File(debianFs, "home/dev");
            if (!homeDir.exists()) homeDir.mkdirs();
            File tmpDir = new File(filesDir, "tmp");
            tmpDir.mkdirs();

            args.add("-b");
            args.add(homeDir.getAbsolutePath() + ":" + homeDir.getAbsolutePath());
            args.add("-b");
            args.add(tmpDir.getAbsolutePath() + ":/tmp");
        }

        String effectiveCwd = (guestCwd != null && !guestCwd.isEmpty())
                ? guestCwd
                : (asRoot ? "/root" : "/home/dev");
        args.add("-w");
        args.add(effectiveCwd);

        args.add("/usr/bin/env");
        args.add("-i");
        args.add("PATH=/usr/bin:/bin:/usr/sbin:/sbin");
        if (asRoot) {
            args.add("HOME=/root");
            args.add("TERM=" + (term != null ? term : "dumb"));
        } else {
            args.add("HOME=/home/dev");
            args.add("USER=dev");
            args.add("LOGNAME=dev");
            args.add("TMPDIR=/tmp");
            args.add("TERM=" + (term != null ? term : "dumb"));
            args.add("LANG=C.UTF-8");
            args.add("GIT_TERMINAL_PROMPT=0");
            args.add("GIT_SSH_COMMAND=ssh -o StrictHostKeyChecking=no");
            args.add("GIT_CONFIG_COUNT=1");
            args.add("GIT_CONFIG_KEY_0=safe.directory");
            args.add("GIT_CONFIG_VALUE_0=*");
            args.add("GIT_EDITOR=true");
            args.add("GIT_MERGE_AUTOEDIT=no");
            args.add("GIT_SEQUENCE_EDITOR=true");
        }

        if (guestCmd != null) {
            Collections.addAll(args, guestCmd);
        }
        return args;
    }

    // --- One-Shot Command Execution ---

    /** Runs a shell command as {@code dev} on a background thread and delivers the result on the main thread. */
    public void runShellCommand(Context context, String shellCommand, String cwd, int timeoutMs,
                                String logLabel, String logDescription, CommandCallback callback) {
        mExecutor.execute(() -> {
            CommandResult result = runShellCommandSync(context, shellCommand, cwd, timeoutMs, logLabel, logDescription);
            if (callback != null) {
                mMainHandler.post(() -> callback.onResult(result));
            }
        });
    }

    /** Runs a shell command as {@code dev} synchronously on the calling thread with non-blocking stream draining. */
    public CommandResult runShellCommandSync(Context context, String shellCommand, String cwd, int timeoutMs,
                                             String logLabel, String logDescription) {
        if (context == null || shellCommand == null || shellCommand.isEmpty()) {
            return new CommandResult(-1, "", "Invalid context or command", false);
        }
        ProcessLogChannel channel = logLabel != null
                ? LogViewerService.getInstance().getOrCreateChannel(logLabel, logDescription)
                : null;
        if (!DatabaseHelper.getInstance(context).isEnvInitialized()) {
            if (channel != null) channel.event("Environment not initialized; skipped: " + SessionLogger.redact(shellCommand));
            return new CommandResult(-1, "", "Debian environment is not initialized", false);
        }

        String guestCwd = resolveGuestCwd(context, cwd);
        String[] guestCmd = new String[]{"/bin/su", "-m", "-s", "/bin/bash", "dev", "--", "-c", shellCommand};
        return runDirectCommandSync(context, guestCwd, guestCmd, shellCommand, timeoutMs, channel);
    }

    /** Runs an argv command directly as {@code dev} (via {@code exec "$@"}) synchronously. */
    public CommandResult runCommandSync(Context context, String[] argv, String cwd, int timeoutMs,
                                        String logLabel, String logDescription) {
        if (context == null || argv == null || argv.length == 0) {
            return new CommandResult(-1, "", "Invalid context or command", false);
        }
        ProcessLogChannel channel = logLabel != null
                ? LogViewerService.getInstance().getOrCreateChannel(logLabel, logDescription)
                : null;
        if (!DatabaseHelper.getInstance(context).isEnvInitialized()) {
            if (channel != null) channel.event("Environment not initialized");
            return new CommandResult(-1, "", "Debian environment is not initialized", false);
        }

        String guestCwd = resolveGuestCwd(context, cwd);
        String[] guestCmd = wrapAsDevExec(argv);
        return runDirectCommandSync(context, guestCwd, guestCmd, String.join(" ", argv), timeoutMs, channel);
    }

    /**
     * Runs a bootstrap/migration bash script as fake root inside {@code debian-fs}, streaming combined output
     * line-by-line. Intentionally bypasses {@code isEnvInitialized()} since it is invoked during setup.
     */
    public int runAsRootStreaming(Context context, String script, LineConsumer lineConsumer) throws Exception {
        List<String> fullCmd = new ArrayList<>();
        fullCmd.add(getProotBinaryPath(context));
        fullCmd.addAll(buildProotArgs(context, "/root", true, "dumb", "/bin/bash", "-c", script));

        ProcessBuilder pb = new ProcessBuilder(fullCmd).redirectErrorStream(true);
        pb.environment().putAll(buildProotEnv(context));

        Process process = pb.start();
        mRunningOneShots.add(process);
        try {
            try { process.getOutputStream().close(); } catch (IOException ignored) {}
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (lineConsumer != null) lineConsumer.onLine(line);
                }
            }
            return process.waitFor();
        } finally {
            mRunningOneShots.remove(process);
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    /** Starts a long-lived proot process as {@code dev} with raw stdin/stdout pipes (e.g. a language server). */
    public ManagedProotProcess startProcess(Context context, String[] argv, String cwd,
                                            String logLabel, String logDescription) throws Exception {
        if (context == null || argv == null || argv.length == 0) {
            throw new IllegalArgumentException("Context and command argv are required");
        }
        if (!DatabaseHelper.getInstance(context).isEnvInitialized()) {
            throw new IllegalStateException("Cannot start proot process before environment initialization");
        }
        String guestCwd = resolveGuestCwd(context, cwd);
        List<String> fullCmd = new ArrayList<>();
        fullCmd.add(getProotBinaryPath(context));
        fullCmd.addAll(buildProotArgs(context, guestCwd, false, "dumb", wrapAsDevExec(argv)));

        ProcessBuilder pb = new ProcessBuilder(fullCmd);
        pb.environment().putAll(buildProotEnv(context));

        ProcessLogChannel channel = logLabel != null
                ? LogViewerService.getInstance().getOrCreateChannel(logLabel, logDescription)
                : null;
        if (channel != null) {
            channel.command(String.join(" ", argv));
        }

        Process process = pb.start();
        ManagedProotProcess managed = new ManagedProotProcess(process, guestCwd, channel);
        mActiveDaemons.add(managed);
        TerminalService.start(context);
        return managed;
    }

    /** Forcefully terminates all tracked daemons and in-flight one-shot processes. */
    public void closeAllProcesses() {
        List<ManagedProotProcess> daemons;
        synchronized (mActiveDaemons) {
            daemons = new ArrayList<>(mActiveDaemons);
        }
        for (ManagedProotProcess daemon : daemons) {
            try {
                daemon.stop(500);
            } catch (Exception ignored) {}
        }

        List<Process> oneShots;
        synchronized (mRunningOneShots) {
            oneShots = new ArrayList<>(mRunningOneShots);
        }
        for (Process p : oneShots) {
            try {
                if (p.isAlive()) p.destroyForcibly();
            } catch (Exception ignored) {}
        }
        mRunningOneShots.clear();
    }

    // --- Internal Execution Engine ---

    private CommandResult runDirectCommandSync(Context context, String guestCwd,
                                               String[] guestCmd, String displayCommand,
                                               int timeoutMs, ProcessLogChannel channel) {
        int effectiveTimeout = timeoutMs > 0 ? timeoutMs : DEFAULT_TIMEOUT_MS;
        long startMs = System.currentTimeMillis();
        if (channel != null) {
            channel.command(displayCommand);
        }

        Process process;
        try {
            List<String> fullCmd = new ArrayList<>();
            fullCmd.add(getProotBinaryPath(context));
            fullCmd.addAll(buildProotArgs(context, guestCwd, false, "dumb", guestCmd));

            ProcessBuilder pb = new ProcessBuilder(fullCmd);
            pb.environment().putAll(buildProotEnv(context));
            process = pb.start();
        } catch (Throwable t) {
            LogViewerService.getInstance().e(TAG, "Failed to start proot command: " + SessionLogger.redact(displayCommand), t);
            if (channel != null) channel.event("Failed to start process", t);
            return new CommandResult(-1, "", t.getMessage() != null ? t.getMessage() : t.toString(), false);
        }

        return executeProcessWithTimeout(process, guestCwd, displayCommand, effectiveTimeout, startMs, channel);
    }

    /**
     * Drains stdout and stderr concurrently on daemon threads while enforcing {@code timeoutMs}
     * via {@link Process#waitFor(long, TimeUnit)}. Package-private for unit testing with host processes.
     */
    CommandResult executeProcessWithTimeout(Process process, String cwd, String displayCommand,
                                            int timeoutMs, long startMs, ProcessLogChannel channel) {
        int pid = extractPid(process);
        mRunningOneShots.add(process);
        AtomicInteger activeCounter = channel != null
                ? mChannelActiveCounts.computeIfAbsent(channel.getLabel(), k -> new AtomicInteger(0))
                : null;
        if (channel != null) {
            activeCounter.incrementAndGet();
            channel.setProcessState(true, pid, cwd);
        }

        // Close stdin immediately so non-interactive commands get EOF instead of blocking for input.
        try {
            process.getOutputStream().close();
        } catch (IOException ignored) {}

        ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();

        Thread stdoutReader = new Thread(() -> drainStream(process.getInputStream(), stdoutBuf, channel, false),
                "ProotOut-" + pid);
        Thread stderrReader = new Thread(() -> drainStream(process.getErrorStream(), stderrBuf, channel, true),
                "ProotErr-" + pid);
        stdoutReader.setDaemon(true);
        stderrReader.setDaemon(true);
        stdoutReader.start();
        stderrReader.start();

        boolean finished;
        try {
            finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            finished = false;
        }

        long elapsed = System.currentTimeMillis() - startMs;
        if (!finished) {
            process.destroyForcibly();
            stdoutReader.interrupt();
            stderrReader.interrupt();
            joinQuietly(stdoutReader, 500);
            joinQuietly(stderrReader, 500);
            finishChannelState(channel, activeCounter, cwd);

            String msg = "Command timed out after " + elapsed + "ms: " + SessionLogger.redact(displayCommand);
            if (channel != null) channel.exit(msg);
            LogViewerService.getInstance().w(TAG, msg);
            mRunningOneShots.remove(process);

            String outStr = new String(stdoutBuf.toByteArray(), StandardCharsets.UTF_8);
            String errStr = new String(stderrBuf.toByteArray(), StandardCharsets.UTF_8);
            if (errStr.isEmpty()) errStr = "Command timed out";
            return new CommandResult(-1, outStr, errStr, true);
        }

        joinQuietly(stdoutReader, 2000);
        joinQuietly(stderrReader, 2000);
        mRunningOneShots.remove(process);
        finishChannelState(channel, activeCounter, cwd);

        int exitCode = process.exitValue();
        if (channel != null) {
            channel.exit("exit=" + exitCode + " (" + elapsed + "ms)");
        }

        String outStr = new String(stdoutBuf.toByteArray(), StandardCharsets.UTF_8);
        String errStr = new String(stderrBuf.toByteArray(), StandardCharsets.UTF_8);
        return new CommandResult(exitCode, outStr, errStr, false);
    }

    private static void finishChannelState(ProcessLogChannel channel, AtomicInteger activeCounter, String cwd) {
        if (channel != null && activeCounter != null) {
            if (activeCounter.decrementAndGet() <= 0) {
                activeCounter.set(0);
                channel.setProcessState(false, -1, cwd);
            }
        }
    }

    private static void drainStream(InputStream in, ByteArrayOutputStream sink,
                                    ProcessLogChannel channel, boolean isStderr) {
        byte[] buf = new byte[IO_BUFFER_BYTES];
        try {
            int n;
            while ((n = in.read(buf)) != -1) {
                sink.write(buf, 0, n);
                if (channel != null) {
                    if (isStderr) {
                        channel.onStderr(buf, 0, n);
                    } else {
                        channel.onStdout(buf, 0, n);
                    }
                }
            }
        } catch (IOException ignored) {
        } finally {
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    private static void joinQuietly(Thread t, long timeoutMs) {
        try {
            t.join(timeoutMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static String[] wrapAsDevExec(String[] argv) {
        String[] wrapped = new String[argv.length + 9];
        wrapped[0] = "/bin/su";
        wrapped[1] = "-m";
        wrapped[2] = "-s";
        wrapped[3] = "/bin/bash";
        wrapped[4] = "dev";
        wrapped[5] = "--";
        wrapped[6] = "-c";
        wrapped[7] = "exec \"$@\"";
        wrapped[8] = "_";
        System.arraycopy(argv, 0, wrapped, 9, argv.length);
        return wrapped;
    }

    private static int extractPid(Process process) {
        if (process == null) return -1;
        try {
            Field field = process.getClass().getDeclaredField("pid");
            field.setAccessible(true);
            return field.getInt(process);
        } catch (Throwable ignored) {
            return -1;
        }
    }
}
