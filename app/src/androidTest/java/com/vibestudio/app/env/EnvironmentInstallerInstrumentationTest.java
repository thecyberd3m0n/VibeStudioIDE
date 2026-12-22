package com.vibestudio.app.env;

import android.content.Context;
import android.system.Os;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.termux.terminal.TerminalSession;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.terminal.TerminalSessionManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end instrumentation test verifying that {@link EnvironmentInstaller#install()}
 * completes cleanly on a real Android runtime and that {@link TerminalSessionManager#createSession(Context)}
 * produces a working Debian Linux shell afterwards.
 */
@RunWith(AndroidJUnit4.class)
public class EnvironmentInstallerInstrumentationTest {

    private static final String TAG = "EnvInstallerTest";

    private Context mContext;
    private DatabaseHelper mDbHelper;
    private TerminalSession mSession;

    @Before
    public void setUp() throws Exception {
        mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        mDbHelper = new DatabaseHelper(mContext);

        TerminalSessionManager.getInstance().closeAllSessions();
        mDbHelper.setEnvInitialized(false);
        mDbHelper.setSetting("rootfs_migration", "0");

        File filesDir = mContext.getFilesDir();
        deleteRecursively(new File(filesDir, "debian-fs"));
        deleteRecursively(new File(filesDir, "proot-tmp"));
        deleteRecursively(new File(filesDir, "proot-shim"));
        deleteRecursively(new File(filesDir, "rootfs-cache"));
        new File(filesDir, "proot-owners.db").delete();
    }

    @After
    public void tearDown() {
        if (mSession != null) {
            TerminalSessionManager.getInstance().closeSession(mSession);
            mSession = null;
        }
        TerminalSessionManager.getInstance().closeAllSessions();
    }

    @Test
    public void installCompletesAndCreateSessionProvidesWorkingLinux() throws Exception {
        // 1. Before install(), createSession() must be blocked.
        assertFalse("Environment should start uninitialized", mDbHelper.isEnvInitialized());
        try {
            TerminalSessionManager.getInstance().createSession(mContext);
            fail("Expected IllegalStateException before EnvironmentInstaller.install()");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("before environment initialization"));
        }

        // 2. Run EnvironmentInstaller.install() end-to-end.
        List<String> logs = Collections.synchronizedList(new ArrayList<>());
        EnvironmentInstaller installer = new EnvironmentInstaller(mContext, mDbHelper, new EnvironmentInstaller.Listener() {
            @Override
            public void onLog(String line) {
                Log.i(TAG, line);
                logs.add(line);
            }

            @Override
            public void onStatus(String message, String colorHex) {
                Log.i(TAG, "[status] " + message);
                logs.add("[status] " + message);
            }
        });

        try {
            installer.install();
        } catch (Throwable t) {
            fail("EnvironmentInstaller.install() failed: " + t + "\nLast logs:\n" + tailLogs(logs, 40));
        }

        assertTrue("DatabaseHelper.isEnvInitialized() should be true after install()", mDbHelper.isEnvInitialized());
        assertFalse("No migrations should remain pending after install()", installer.hasPendingMigrations());

        File deb = new File(mContext.getFilesDir(), "debian-fs");
        assertTrue("Debian bash binary should exist after install()",
                new File(deb, "bin/bash").exists() || new File(deb, "usr/bin/bash").exists());
        assertTrue("etc/resolv.conf should exist after install()",
                new File(deb, "etc/resolv.conf").isFile());

        // 3. Create a Linux terminal session and execute real commands inside Debian.
        mSession = TerminalSessionManager.getInstance().createSession(mContext);
        assertNotNull("TerminalSessionManager.createSession() returned null after install()", mSession);
        assertTrue("Created TerminalSession should be running", mSession.isRunning());

        TerminalSessionManager.CommandResult basicResult = runCommandSync(
                mSession,
                "echo VIBE_LINUX_OK && whoami && uname -s && pwd",
                45_000
        );
        assertEquals(
                "Basic Linux command failed. Output:\n" + basicResult.output
                        + "\nTranscript:\n" + TerminalSessionManager.getInstance().getSessionOutput(mSession),
                0,
                basicResult.exitCode
        );
        assertTrue("Expected VIBE_LINUX_OK in output:\n" + basicResult.output,
                basicResult.output.contains("VIBE_LINUX_OK"));
        assertTrue("Expected user 'dev' in output:\n" + basicResult.output,
                basicResult.output.contains("dev"));
        assertTrue("Expected 'Linux' from uname -s in output:\n" + basicResult.output,
                basicResult.output.contains("Linux"));
        assertTrue("Expected '/home/dev' in output:\n" + basicResult.output,
                basicResult.output.contains("/home/dev"));

        // 4. Verify installed tooling and filesystem writeability in /home/dev.
        TerminalSessionManager.CommandResult toolingResult = runCommandSync(
                mSession,
                "git --version && touch /home/dev/.vibe_test_ok && ls /home/dev/.vibe_test_ok && rm -f /home/dev/.vibe_test_ok",
                30_000
        );
        assertEquals("Tooling / home write check failed:\n" + toolingResult.output, 0, toolingResult.exitCode);
        assertTrue("Expected git version in output:\n" + toolingResult.output,
                toolingResult.output.contains("git version"));
        assertTrue("Expected test file path in output:\n" + toolingResult.output,
                toolingResult.output.contains(".vibe_test_ok"));
    }

    private TerminalSessionManager.CommandResult runCommandSync(
            TerminalSession session, String command, int timeoutMs) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<TerminalSessionManager.CommandResult> resultRef = new AtomicReference<>();
        TerminalSessionManager.getInstance().runCommand(session, command, timeoutMs, result -> {
            resultRef.set(result);
            latch.countDown();
        });
        assertTrue("Timed out waiting for command callback: " + command,
                latch.await(timeoutMs + 10_000L, TimeUnit.MILLISECONDS));
        TerminalSessionManager.CommandResult result = resultRef.get();
        assertNotNull("CommandResult was null", result);
        return result;
    }

    private static String tailLogs(List<String> logs, int maxLines) {
        int start = Math.max(0, logs.size() - maxLines);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < logs.size(); i++) {
            sb.append(logs.get(i)).append('\n');
        }
        return sb.toString();
    }

    private static void deleteRecursively(File target) throws IOException {
        Path path = target.toPath();
        if (Files.isSymbolicLink(path)) {
            Files.deleteIfExists(path);
            return;
        }
        if (!target.exists()) {
            return;
        }
        if (target.isDirectory()) {
            try {
                Os.chmod(target.getAbsolutePath(), 0700);
            } catch (Exception ignored) {}
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        Files.deleteIfExists(path);
    }
}
