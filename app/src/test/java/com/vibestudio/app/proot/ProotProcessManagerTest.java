package com.vibestudio.app.proot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.vibestudio.app.logging.ProcessLogChannel;
import com.vibestudio.app.logging.SessionLogger;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ProotProcessManagerTest {

    private Context mContext;
    private File mDebRoot;

    @Before
    public void setUp() {
        mContext = ApplicationProvider.getApplicationContext();
        mDebRoot = ProotProcessManager.getDebianRoot(mContext);
        new File(mDebRoot, "home/dev/project").mkdirs();
    }

    @Test
    public void hostGuestPathAndUriTranslationRoundTrips() {
        String hostFile = new File(mDebRoot, "home/dev/project/my file.py").getAbsolutePath();
        assertEquals("/home/dev/project/my file.py", ProotProcessManager.toGuestPath(mContext, hostFile));
        assertEquals("/", ProotProcessManager.toGuestPath(mContext, mDebRoot.getAbsolutePath()));
        assertEquals("/home/dev", ProotProcessManager.toGuestPath(mContext, null));

        String uri = ProotProcessManager.toGuestFileUri(mContext, hostFile);
        assertEquals("file:///home/dev/project/my%20file.py", uri);
        assertEquals(hostFile, ProotProcessManager.fromGuestFileUri(mContext, uri));
        assertEquals(hostFile, ProotProcessManager.toHostPath(mContext, "/home/dev/project/my file.py"));
    }

    @Test
    public void resolveGuestCwdMapsHostAndGuestDirectories() {
        File projectDir = new File(mDebRoot, "home/dev/project");
        assertEquals("/home/dev/project", ProotProcessManager.resolveGuestCwd(mContext, projectDir.getAbsolutePath()));
        assertEquals("/home/dev/project", ProotProcessManager.resolveGuestCwd(mContext, "/home/dev/project"));
        assertEquals("/home/dev", ProotProcessManager.resolveGuestCwd(mContext, "/nonexistent/dir"));
        assertEquals("/home/dev", ProotProcessManager.resolveGuestCwd(mContext, null));
    }

    @Test
    public void buildProotArgsConfiguresDevAndRootModes() {
        List<String> devArgs = ProotProcessManager.buildProotArgs(
                mContext, "/home/dev/project", false, "dumb", "/bin/su", "-m", "-s", "/bin/bash", "dev", "--", "-c", "git status");
        assertTrue(devArgs.contains("-r"));
        assertTrue(devArgs.contains(mDebRoot.getAbsolutePath()));
        assertTrue(devArgs.contains("-w"));
        assertTrue(devArgs.contains("/home/dev/project"));
        assertTrue(devArgs.contains("HOME=/home/dev"));
        assertTrue(devArgs.contains("GIT_TERMINAL_PROMPT=0"));
        assertEquals("git status", devArgs.get(devArgs.size() - 1));

        List<String> rootArgs = ProotProcessManager.buildProotArgs(
                mContext, "/root", true, "dumb", "/bin/bash", "-c", "echo hi");
        assertTrue(rootArgs.contains("HOME=/root"));
        assertFalse(rootArgs.contains("USER=dev"));
        assertEquals("echo hi", rootArgs.get(rootArgs.size() - 1));
    }

    @Test
    public void executeProcessPreservesExactRawStdoutAndLogsStderrSeparately() throws Exception {
        Process process = new ProcessBuilder("/bin/sh", "-c",
                "printf '  leading indent\\nline2\\n' ; printf 'warning line\\n' >&2").start();
        ProcessLogChannel channel = new SessionLogger("test-proc");

        ProotProcessManager.CommandResult result = ProotProcessManager.getInstance()
                .executeProcessWithTimeout(process, "/tmp", "printf test", 5000, System.currentTimeMillis(), channel);

        assertTrue(result.isSuccess());
        assertEquals(0, result.exitCode);
        assertEquals("  leading indent\nline2\n", result.stdout);
        assertEquals("warning line\n", result.stderr);
        assertFalse(channel.isActive());

        String allLogs = channel.getAllText();
        assertTrue(allLogs.contains("OUT leading indent"));
        assertTrue(allLogs.contains("ERR warning line"));
        assertTrue(allLogs.contains("EXIT exit=0"));
    }

    @Test
    public void executeProcessEnforcesTimeoutAndDestroysStalledProcess() throws Exception {
        Process process = new ProcessBuilder("/bin/sh", "-c", "echo started ; sleep 15").start();
        ProcessLogChannel channel = new SessionLogger("timeout-proc");

        long start = System.currentTimeMillis();
        ProotProcessManager.CommandResult result = ProotProcessManager.getInstance()
                .executeProcessWithTimeout(process, "/tmp", "sleep 15", 300, start, channel);
        long elapsed = System.currentTimeMillis() - start;

        assertFalse(result.isSuccess());
        assertTrue(result.timedOut);
        assertEquals(-1, result.exitCode);
        assertTrue("Expected timeout under 3s, took " + elapsed + "ms", elapsed < 3000);
        assertFalse(channel.isActive());
        assertTrue(channel.getAllText().contains("timed out"));
    }
}
