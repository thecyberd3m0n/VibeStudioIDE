package com.vibestudio.app.env;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;

import androidx.test.core.app.ApplicationProvider;

import com.google.android.gms.tasks.Tasks;
import com.google.android.play.core.assetpacks.AssetPackLocation;
import com.google.android.play.core.assetpacks.AssetPackManager;
import com.google.android.play.core.assetpacks.AssetPackState;
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener;
import com.google.android.play.core.assetpacks.AssetPackStates;
import com.google.android.play.core.assetpacks.model.AssetPackStatus;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.terminal.TerminalSessionManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class EnvironmentInstallerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File mFilesDir;
    private File mLibDir;
    private File mInvocationsLog;
    private AssetManager mSpyAssets;
    private Context mTestContext;
    private DatabaseHelper mDbHelper;

    @Before
    public void setUp() throws Exception {
        Context baseContext = ApplicationProvider.getApplicationContext();
        mFilesDir = tempFolder.newFolder("files");
        mLibDir = tempFolder.newFolder("lib", "x86_64");
        mInvocationsLog = new File(tempFolder.getRoot(), "proot-invocations.log");

        // Stub talloc + prootloader binaries in fake nativeLibraryDir
        Files.write(new File(mLibDir, "libtalloc.so").toPath(), "stub".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(mLibDir, "libprootloader.so").toPath(), "stub".getBytes(StandardCharsets.UTF_8));
        writeStubProot(0);

        mSpyAssets = Mockito.spy(baseContext.getAssets());

        ApplicationInfo customAppInfo = new ApplicationInfo(baseContext.getApplicationInfo());
        customAppInfo.nativeLibraryDir = mLibDir.getAbsolutePath();

        mTestContext = new ContextWrapper(baseContext) {
            @Override
            public Context getApplicationContext() {
                return this;
            }

            @Override
            public File getFilesDir() {
                return mFilesDir;
            }

            @Override
            public ApplicationInfo getApplicationInfo() {
                return customAppInfo;
            }

            @Override
            public AssetManager getAssets() {
                return mSpyAssets;
            }
        };

        mDbHelper = new DatabaseHelper(mTestContext);
        mDbHelper.setEnvInitialized(false);
        mDbHelper.setSetting("rootfs_migration", "0");
    }

    @After
    public void tearDown() {
        TerminalSessionManager.getInstance().closeAllSessions();
        if (mDbHelper != null) {
            mDbHelper.close();
        }
    }

    @Test
    public void install_extractsRootfsRunsBootstrapAndMigrations_andUnlocksSessionCreation() throws Exception {
        stubRootfsAssets(false);

        // Before install(), TerminalSessionManager.createSession() must reject uninitialized env.
        try {
            TerminalSessionManager.getInstance().createSession(mTestContext);
            fail("Expected IllegalStateException before install()");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
            assertTrue(expected.getMessage().contains("before environment initialization"));
        }

        List<String> logs = new ArrayList<>();
        EnvironmentInstaller installer = new EnvironmentInstaller(mTestContext, mDbHelper, new EnvironmentInstaller.Listener() {
            @Override
            public void onLog(String line) {
                logs.add(line);
            }

            @Override
            public void onStatus(String message, String colorHex) {
                logs.add(message);
            }
        });

        installer.install();

        // 1. State persisted in DB
        assertTrue("Environment should be marked initialized", mDbHelper.isEnvInitialized());
        assertFalse("All migrations should be applied", installer.hasPendingMigrations());
        assertFalse("Installer should have emitted progress logs", logs.isEmpty());

        // 2. Rootfs files extracted, stale apt lists cleaned (preserving partial/ and lock), resolv.conf written
        File deb = new File(mFilesDir, "debian-fs");
        assertTrue("bin/bash should be extracted", new File(deb, "bin/bash").isFile());
        assertFalse("Stale InRelease list file must be removed",
                new File(deb, "var/lib/apt/lists/security.debian.org_InRelease").exists());
        assertTrue("var/lib/apt/lists/partial must be preserved",
                new File(deb, "var/lib/apt/lists/partial").isDirectory());
        assertTrue("var/lib/apt/lists/lock must be preserved",
                new File(deb, "var/lib/apt/lists/lock").isFile());

        String resolvConf = new String(Files.readAllBytes(new File(deb, "etc/resolv.conf").toPath()), StandardCharsets.UTF_8);
        assertTrue("resolv.conf should include DNS nameservers", resolvConf.contains("nameserver 8.8.8.8"));

        // 3. proot-shim directory created (actual Os.symlink is verified on-device in instrumentation tests)
        File prootShimDir = new File(mFilesDir, "proot-shim");
        assertTrue("proot-shim directory should be created", prootShimDir.isDirectory());

        // 4. Bootstrap and all migrations were executed through libproot.so in order
        String[] assetMigrations = mTestContext.getAssets().list("migrations");
        assertNotNull(assetMigrations);
        Arrays.sort(assetMigrations);
        List<String> migrationScripts = new ArrayList<>();
        for (String f : assetMigrations) {
            if (f.endsWith(".sh")) {
                migrationScripts.add(f);
                assertTrue("Migration should be copied into rootfs: " + f,
                        new File(deb, "opt/vibestudio/migrations/" + f).isFile());
            }
        }

        List<String> invocations = Files.readAllLines(mInvocationsLog.toPath(), StandardCharsets.UTF_8);
        assertEquals("Expected 1 bootstrap + " + migrationScripts.size() + " migration proot runs",
                1 + migrationScripts.size(), invocations.size());
        assertTrue("First proot call should pass proot-shim in LD_LIBRARY_PATH",
                invocations.get(0).contains("LD_LIBRARY_PATH=" + new File(mFilesDir, "proot-shim").getAbsolutePath()));
        for (int i = 0; i < migrationScripts.size(); i++) {
            assertTrue("Migration invocation #" + i + " should run " + migrationScripts.get(i),
                    invocations.get(i + 1).contains("bash /opt/vibestudio/migrations/" + migrationScripts.get(i)));
        }

        // 5. After install(), TerminalSessionManager.createSession() passes the initialization gate
        //    (on host JVM, native libtermux.so cannot be loaded so createSession catches UnsatisfiedLinkError and returns null,
        //    crucially without throwing IllegalStateException).
        TerminalSessionManager.getInstance().createSession(mTestContext);
    }

    @Test
    public void install_throwsOnChecksumMismatch_andLeavesEnvUninitialized() throws Exception {
        stubRootfsAssets(true);

        EnvironmentInstaller installer = new EnvironmentInstaller(mTestContext, mDbHelper, null);
        try {
            installer.install();
            fail("Expected SecurityException on SHA-256 mismatch");
        } catch (SecurityException expected) {
            assertNotNull(expected.getMessage());
            assertTrue(expected.getMessage().contains("checksum mismatch"));
        }

        assertFalse("Environment must remain uninitialized on checksum mismatch", mDbHelper.isEnvInitialized());
    }

    @Test
    public void install_throwsWhenBootstrapFails_andLeavesEnvUninitialized() throws Exception {
        stubRootfsAssets(false);
        writeStubProot(42);

        EnvironmentInstaller installer = new EnvironmentInstaller(mTestContext, mDbHelper, null);
        try {
            installer.install();
            fail("Expected IllegalStateException when proot exits non-zero");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
            assertTrue("Expected exit code 42 in message: " + expected.getMessage(),
                    expected.getMessage().contains("exit=42"));
        }

        assertFalse("Environment must remain uninitialized when bootstrap fails", mDbHelper.isEnvInitialized());
    }

    @Test(timeout = 5000)
    public void install_failsFastWhenPlayAssetDeliveryTaskFails() throws Exception {
        stubMissingLocalRootfsAssets();
        AssetPackManager mockMgr = mock(AssetPackManager.class);
        when(mockMgr.getPackLocation("debian_rootfs")).thenReturn(null);
        when(mockMgr.fetch(anyList())).thenReturn(Tasks.forException(new IOException("Play Store unavailable (-5)")));

        EnvironmentInstaller installer = installerWithAssetPackManager(mockMgr);
        try {
            installer.install();
            fail("Expected IOException immediately when Play Asset Delivery fetch fails");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
            assertTrue("Expected failure details in message: " + expected.getMessage(),
                    expected.getMessage().contains("Play Store unavailable (-5)"));
        }

        verify(mockMgr).unregisterListener(any(AssetPackStateUpdateListener.class));
        assertFalse("Environment must remain uninitialized on PAD failure", mDbHelper.isEnvInitialized());
    }

    @Test(timeout = 5000)
    public void install_failsFastWhenPlayAssetDeliveryStateIsFailed() throws Exception {
        stubMissingLocalRootfsAssets();
        AssetPackManager mockMgr = mock(AssetPackManager.class);
        when(mockMgr.getPackLocation("debian_rootfs")).thenReturn(null);

        AtomicReference<AssetPackStateUpdateListener> listenerRef = new AtomicReference<>();
        doAnswer(inv -> {
            listenerRef.set(inv.getArgument(0));
            return null;
        }).when(mockMgr).registerListener(any(AssetPackStateUpdateListener.class));

        AssetPackState failedState = mock(AssetPackState.class);
        when(failedState.name()).thenReturn("debian_rootfs");
        when(failedState.status()).thenReturn(AssetPackStatus.FAILED);
        when(failedState.errorCode()).thenReturn(-6);

        when(mockMgr.fetch(anyList())).thenAnswer(inv -> {
            listenerRef.get().onStateUpdate(failedState);
            return Tasks.forResult(mock(AssetPackStates.class));
        });

        EnvironmentInstaller installer = installerWithAssetPackManager(mockMgr);
        try {
            installer.install();
            fail("Expected IOException immediately on FAILED asset pack state");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
            assertTrue("Expected error code -6 in message: " + expected.getMessage(),
                    expected.getMessage().contains("-6"));
        }

        verify(mockMgr).unregisterListener(any(AssetPackStateUpdateListener.class));
        assertFalse("Environment must remain uninitialized on FAILED state", mDbHelper.isEnvInitialized());
    }

    @Test(timeout = 5000)
    public void install_failsFastWhenPlayAssetDeliveryRequiresWifi() throws Exception {
        stubMissingLocalRootfsAssets();
        AssetPackManager mockMgr = mock(AssetPackManager.class);
        when(mockMgr.getPackLocation("debian_rootfs")).thenReturn(null);

        AssetPackState wifiState = mock(AssetPackState.class);
        when(wifiState.name()).thenReturn("debian_rootfs");
        when(wifiState.status()).thenReturn(AssetPackStatus.WAITING_FOR_WIFI);

        AssetPackStates states = mock(AssetPackStates.class);
        when(states.packStates()).thenReturn(Collections.singletonMap("debian_rootfs", wifiState));
        when(mockMgr.fetch(anyList())).thenReturn(Tasks.forResult(states));

        EnvironmentInstaller installer = installerWithAssetPackManager(mockMgr);
        try {
            installer.install();
            fail("Expected IOException immediately on WAITING_FOR_WIFI state");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
            assertTrue("Expected Wi-Fi hint in message: " + expected.getMessage(),
                    expected.getMessage().contains("Wi-Fi"));
        }

        assertFalse("Environment must remain uninitialized on WAITING_FOR_WIFI", mDbHelper.isEnvInitialized());
    }

    @Test(timeout = 5000)
    public void install_succeedsFromPlayAssetDeliveryPack() throws Exception {
        stubMissingLocalRootfsAssets();
        File packDir = tempFolder.newFolder("pad-pack");
        byte[] tarGz = buildMinimalRootfsTarGz();
        String sha = sha256Hex(tarGz);
        Files.write(new File(packDir, "debian-rootfs-amd64.rfs").toPath(), tarGz);
        Files.write(new File(packDir, "debian-rootfs-amd64.rfs.sha256").toPath(),
                (sha + "  debian-rootfs-amd64.rfs\n").getBytes(StandardCharsets.UTF_8));

        AssetPackLocation location = mock(AssetPackLocation.class);
        when(location.assetsPath()).thenReturn(packDir.getAbsolutePath());

        AssetPackState completedState = mock(AssetPackState.class);
        when(completedState.name()).thenReturn("debian_rootfs");
        when(completedState.status()).thenReturn(AssetPackStatus.COMPLETED);
        AssetPackStates states = mock(AssetPackStates.class);
        when(states.packStates()).thenReturn(Collections.singletonMap("debian_rootfs", completedState));

        AssetPackManager mockMgr = mock(AssetPackManager.class);
        when(mockMgr.getPackLocation("debian_rootfs")).thenReturn(null, location);
        when(mockMgr.fetch(anyList())).thenReturn(Tasks.forResult(states));

        EnvironmentInstaller installer = installerWithAssetPackManager(mockMgr);
        installer.install();

        assertTrue("Environment should be initialized after PAD install", mDbHelper.isEnvInitialized());
        assertTrue("bin/bash should be extracted from PAD pack", new File(mFilesDir, "debian-fs/bin/bash").isFile());
    }

    private EnvironmentInstaller installerWithAssetPackManager(AssetPackManager mockMgr) {
        return new EnvironmentInstaller(mTestContext, mDbHelper, null) {
            @Override
            AssetPackManager getAssetPackManager() {
                return mockMgr;
            }
        };
    }

    private void stubMissingLocalRootfsAssets() throws IOException {
        doThrow(new FileNotFoundException("gplay flavor has no bundled rootfs in APK assets"))
                .when(mSpyAssets).open("debian-rootfs-amd64.rfs");
        doThrow(new FileNotFoundException("gplay flavor has no bundled rootfs in APK assets"))
                .when(mSpyAssets).open("debian-rootfs-amd64.rfs.sha256");
    }

    private void writeStubProot(int exitCode) throws IOException {
        File proot = new File(mLibDir, "libproot.so");
        String script = "#!/bin/sh\n"
                + "flat_args=$(printf '%s' \"$*\" | tr '\\n' ' ')\n"
                + "printf 'LD_LIBRARY_PATH=%s PROOT_LOADER=%s ARGS=%s\\n' \"$LD_LIBRARY_PATH\" \"$PROOT_LOADER\" \"$flat_args\" >> \""
                + mInvocationsLog.getAbsolutePath() + "\"\n"
                + "echo 'stub-proot-ok'\n"
                + "exit " + exitCode + "\n";
        Files.write(proot.toPath(), script.getBytes(StandardCharsets.UTF_8));
        assertTrue("Failed to mark stub libproot.so executable", proot.setExecutable(true));
    }

    private void stubRootfsAssets(boolean corruptChecksum) throws Exception {
        byte[] tarGz = buildMinimalRootfsTarGz();
        String sha = corruptChecksum
                ? "0000000000000000000000000000000000000000000000000000000000000000"
                : sha256Hex(tarGz);
        byte[] shaBytes = (sha + "  debian-rootfs-amd64.rfs\n").getBytes(StandardCharsets.UTF_8);

        doAnswer(inv -> new ByteArrayInputStream(tarGz))
                .when(mSpyAssets).open("debian-rootfs-amd64.rfs");
        doAnswer(inv -> new ByteArrayInputStream(shaBytes))
                .when(mSpyAssets).open("debian-rootfs-amd64.rfs.sha256");
    }

    private static byte[] buildMinimalRootfsTarGz() throws IOException {
        ByteArrayOutputStream rawTar = new ByteArrayOutputStream();
        writeTarDir(rawTar, "bin", 0755);
        writeTarFile(rawTar, "bin/bash", "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8), 0755);
        writeTarDir(rawTar, "etc", 0755);
        writeTarDir(rawTar, "usr", 0755);
        writeTarDir(rawTar, "usr/bin", 0755);
        writeTarSymlink(rawTar, "usr/bin/sh", "/bin/bash");
        writeTarDir(rawTar, "var", 0755);
        writeTarDir(rawTar, "var/lib", 0755);
        writeTarDir(rawTar, "var/lib/apt", 0755);
        writeTarDir(rawTar, "var/lib/apt/lists", 0755);
        writeTarDir(rawTar, "var/lib/apt/lists/partial", 0755);
        writeTarFile(rawTar, "var/lib/apt/lists/lock", new byte[0], 0644);
        writeTarFile(rawTar, "var/lib/apt/lists/security.debian.org_InRelease", "stale".getBytes(StandardCharsets.UTF_8), 0644);
        // End-of-archive marker (two 512-byte zero blocks)
        rawTar.write(new byte[1024]);

        ByteArrayOutputStream gzOut = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(gzOut)) {
            gz.write(rawTar.toByteArray());
        }
        return gzOut.toByteArray();
    }

    private static void writeTarDir(ByteArrayOutputStream out, String name, int mode) throws IOException {
        out.write(buildTarHeader(name + "/", '5', mode, 0, ""));
    }

    private static void writeTarSymlink(ByteArrayOutputStream out, String name, String target) throws IOException {
        out.write(buildTarHeader(name, '2', 0777, 0, target));
    }

    private static void writeTarFile(ByteArrayOutputStream out, String name, byte[] content, int mode) throws IOException {
        out.write(buildTarHeader(name, '0', mode, content.length, ""));
        out.write(content);
        int pad = (512 - (content.length % 512)) % 512;
        if (pad > 0) {
            out.write(new byte[pad]);
        }
    }

    private static byte[] buildTarHeader(String name, char typeFlag, int mode, long size, String linkName) {
        byte[] header = new byte[512];
        putAscii(header, 0, 100, name);
        putAscii(header, 100, 8, String.format("%07o\0", mode));
        putAscii(header, 108, 8, "0000000\0");
        putAscii(header, 116, 8, "0000000\0");
        putAscii(header, 124, 12, String.format("%011o\0", size));
        putAscii(header, 136, 12, "00000000000\0");
        Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = (byte) typeFlag;
        putAscii(header, 157, 100, linkName);
        putAscii(header, 257, 6, "ustar\0");
        putAscii(header, 263, 2, "00");

        int checksum = 0;
        for (byte b : header) {
            checksum += (b & 0xFF);
        }
        putAscii(header, 148, 8, String.format("%06o\0 ", checksum));
        return header;
    }

    private static void putAscii(byte[] dest, int offset, int maxLen, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, dest, offset, Math.min(bytes.length, maxLen));
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
