package com.vibestudio.app.proot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.content.Intent;

import androidx.test.core.app.ApplicationProvider;

import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.logging.ProcessLogChannel;
import com.vibestudio.app.logging.SessionLogger;
import com.vibestudio.app.service.TerminalService;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ProotProcessManagerTest {

    private Context mContext;
    private File mDebRoot;

    @Before
    public void setUp() {
        mContext = ApplicationProvider.getApplicationContext();
        mDebRoot = ProotProcessManager.getDebianRoot(mContext);
        assertTrue(new File(mDebRoot, "home/dev/project").mkdirs()
                || new File(mDebRoot, "home/dev/project").isDirectory());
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
        assertTrue(devArgs.stream().anyMatch(a -> a.startsWith("PATH=")
                && a.contains("/usr/local/bin")
                && a.contains("/home/dev/.local/bin")
                && a.contains("/home/dev/go/bin")
                && a.contains("/home/dev/.cargo/bin")));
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

    @Test
    public void prepareProotShimReplacesStaleSymlinkAtomicallyUnderConcurrency() throws Exception {
        File fakeLibDir = new File(mContext.getFilesDir(), "fake-native-libs");
        assertTrue(fakeLibDir.mkdirs() || fakeLibDir.isDirectory());
        mContext.getApplicationInfo().nativeLibraryDir = fakeLibDir.getAbsolutePath();

        File shimDir = new File(mContext.getFilesDir(), "proot-shim");
        assertTrue(shimDir.mkdirs() || shimDir.isDirectory());
        File tallocLink = new File(shimDir, "libtalloc.so.2");
        Files.deleteIfExists(tallocLink.toPath());
        Files.createSymbolicLink(tallocLink.toPath(), Paths.get("/stale/old/apk/libtalloc.so"));

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        for (int i = 0; i < threads; i++) {
            pool.execute(() -> {
                ready.countDown();
                try {
                    assertTrue(go.await(5, TimeUnit.SECONDS));
                    for (int iter = 0; iter < 5; iter++) {
                        File res = ProotProcessManager.prepareProotShim(mContext);
                        assertEquals(shimDir, res);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    done.countDown();
                }
            });
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();

        if (failure.get() != null) {
            throw new AssertionError("Concurrent prepareProotShim failed", failure.get());
        }
        String expectedTarget = new File(fakeLibDir, "libtalloc.so").getPath();
        assertEquals(Paths.get(expectedTarget), Files.readSymbolicLink(tallocLink.toPath()));
        // Ensure no temporary symlink files were left behind.
        String[] entries = shimDir.list();
        assertNotNull(entries);
        assertEquals(1, entries.length);
    }

    @Test
    public void serialLaneExecutesSameKeyFifoWhileDifferentKeysRunConcurrently() throws Exception {
        ProotProcessManager mgr = ProotProcessManager.getInstance();
        String laneA = "test-lane-a";
        String laneB = "test-lane-b";

        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger concurrentInLaneA = new AtomicInteger(0);
        AtomicInteger maxConcurrentInLaneA = new AtomicInteger(0);
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch allowFirstFinish = new CountDownLatch(1);
        CountDownLatch laneADone = new CountDownLatch(3);

        for (int i = 1; i <= 3; i++) {
            final int id = i;
            mgr.runInLane(laneA, () -> {
                int now = concurrentInLaneA.incrementAndGet();
                maxConcurrentInLaneA.accumulateAndGet(now, Math::max);
                try {
                    if (id == 1) {
                        firstStarted.countDown();
                        allowFirstFinish.await(5, TimeUnit.SECONDS);
                    } else {
                        Thread.sleep(20);
                    }
                    order.add(id);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally {
                    concurrentInLaneA.decrementAndGet();
                    laneADone.countDown();
                }
            });
        }

        assertTrue("Task 1 should start on lane A", firstStarted.await(5, TimeUnit.SECONDS));

        // While lane A is blocked on task 1, lane B must execute immediately without waiting.
        String laneBResult = mgr.runInLaneSync(laneB, () -> "lane-b-fast");
        assertEquals("lane-b-fast", laneBResult);

        // Queue a sync task on lane A after tasks 1..3; it must run strictly 4th.
        allowFirstFinish.countDown();
        Integer syncId = mgr.runInLaneSync(laneA, () -> {
            order.add(4);
            return 4;
        });
        assertEquals(Integer.valueOf(4), syncId);
        assertTrue(laneADone.await(5, TimeUnit.SECONDS));

        assertEquals("Lane A must never overlap tasks", 1, maxConcurrentInLaneA.get());
        assertEquals(Arrays.asList(1, 2, 3, 4), order);
    }

    @Test
    public void runShellCommandStartsForegroundServiceBeforeScheduling() {
        Robolectric.buildService(TerminalService.class).create().destroy();
        DatabaseHelper.getInstance(mContext).setEnvInitialized(true);
        Application app = (Application) mContext.getApplicationContext();
        Shadows.shadowOf(app).clearStartedServices();

        ProotProcessManager.getInstance().runShellCommand(
                mContext, "echo test", null, 500, null, null, "test-fgs-lane", null);

        Intent started = Shadows.shadowOf(app).getNextStartedService();
        assertNotNull("Expected TerminalService to be started on caller thread", started);
        assertEquals(TerminalService.class.getName(), started.getComponent().getClassName());
        assertEquals(TerminalService.ACTION_START, started.getAction());
    }

    @Test
    public void runInLaneSyncCancelsQueuedTaskWhenCallerInterrupted() throws Exception {
        ProotProcessManager mgr = ProotProcessManager.getInstance();
        String lane = "test-cancel-lane";
        CountDownLatch blockerStarted = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        AtomicInteger cancelledTaskRuns = new AtomicInteger(0);

        mgr.runInLane(lane, () -> {
            blockerStarted.countDown();
            try {
                releaseBlocker.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(blockerStarted.await(5, TimeUnit.SECONDS));

        CountDownLatch interruptedLatch = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            try {
                mgr.runInLaneSync(lane, () -> {
                    cancelledTaskRuns.incrementAndGet();
                    return "should-not-run";
                });
            } catch (InterruptedException ie) {
                interruptedLatch.countDown();
            } catch (Exception ignored) {
            }
        });
        waiter.start();
        Thread.sleep(50);
        waiter.interrupt();
        assertTrue("Waiter thread should observe InterruptedException", interruptedLatch.await(5, TimeUnit.SECONDS));

        releaseBlocker.countDown();
        assertEquals("tail", mgr.runInLaneSync(lane, () -> "tail"));
        assertEquals("Cancelled queued task must be skipped by lane", 0, cancelledTaskRuns.get());
    }
}
