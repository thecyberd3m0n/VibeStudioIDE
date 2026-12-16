package com.vibestudio.app.env;

import android.content.Context;
import android.content.res.AssetManager;
import android.system.Os;

import com.google.android.play.core.assetpacks.AssetPackLocation;
import com.google.android.play.core.assetpacks.AssetPackManager;
import com.google.android.play.core.assetpacks.AssetPackManagerFactory;
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener;
import com.google.android.play.core.assetpacks.model.AssetPackStatus;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.terminal.TerminalSessionManager;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/** Installs and initializes the Debian rootfs (run under proot) used by all terminal sessions. */
public class EnvironmentInstaller {
    public interface Listener { void onLog(String line); void onStatus(String message, String colorHex); }

    private static final String ROOTFS_ASSET_PACK = "debian_rootfs";
    private static final String ROOTFS_FALLBACK_RELEASE_TAG = "rootfs-v1";

    private final Context ctx;
    private final DatabaseHelper mDbHelper;
    private final Listener listener;

    public EnvironmentInstaller(Context ctx, DatabaseHelper db, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.mDbHelper = db;
        this.listener = listener;
    }

    private void appendLog(String s) { if (listener != null) listener.onLog(s); }
    private AssetManager getAssets() { return ctx.getAssets(); }
    private File getFilesDir() { return ctx.getFilesDir(); }

    private String rootfsAssetName() {
        String arch = new File(ctx.getApplicationInfo().nativeLibraryDir).getName().equals("x86_64") ? "amd64" : "arm64";
        return "debian-rootfs-" + arch + ".rfs";
    }

    private String[] debianEnv(File shim, File libDir, File tmp) {
        return new String[]{
                "LD_LIBRARY_PATH=" + shim + ":" + libDir,
                "PROOT_LOADER=" + new File(libDir, "libprootloader.so"),
                "PROOT_TMP_DIR=" + tmp,
                "PROOT_OWNER_DB=" + new File(getFilesDir(), "proot-owners.db")
        };
    }

    private InputStream openRootfsStream(String filename) throws Exception {
        // 1. Try local APK assets (debug/standalone builds)
        try {
            return getAssets().open(filename);
        } catch (IOException ignored) {}

        // 2. Try Play Asset Delivery (on-demand / fast-follow pack)
        try {
            AssetPackManager mgr = AssetPackManagerFactory.getInstance(ctx);
            AssetPackLocation loc = mgr.getPackLocation(ROOTFS_ASSET_PACK);

            if (loc == null || loc.assetsPath() == null) {
                appendLog("[debian] requesting Play Asset Delivery ('" + ROOTFS_ASSET_PACK + "')...");
                CountDownLatch latch = new CountDownLatch(1);
                final String[] errRef = new String[1];

                AssetPackStateUpdateListener packListener = state -> {
                    if (ROOTFS_ASSET_PACK.equals(state.name())) {
                        int status = state.status();
                        if (status == AssetPackStatus.DOWNLOADING) {
                            long total = state.totalBytesToDownload();
                            long downloaded = state.bytesDownloaded();
                            int pct = total > 0 ? (int) ((downloaded * 100) / total) : 0;
                            appendLog("[debian] downloading Debian Linux Subsystem (" + pct + "%)...");
                        } else if (status == AssetPackStatus.COMPLETED) {
                            latch.countDown();
                        } else if (status == AssetPackStatus.FAILED) {
                            errRef[0] = "Asset pack download failed with error code: " + state.errorCode();
                            latch.countDown();
                        }
                    }
                };

                mgr.registerListener(packListener);
                try {
                    mgr.fetch(Collections.singletonList(ROOTFS_ASSET_PACK));
                    boolean finished = latch.await(15, TimeUnit.MINUTES);
                    if (!finished) {
                        throw new IOException("Timeout waiting for Debian rootfs asset pack download");
                    }
                } finally {
                    mgr.unregisterListener(packListener);
                }

                if (errRef[0] != null) {
                    throw new IOException(errRef[0]);
                }

                loc = mgr.getPackLocation(ROOTFS_ASSET_PACK);
            }

            if (loc != null && loc.assetsPath() != null) {
                File packFile = new File(loc.assetsPath(), filename);
                if (packFile.exists()) {
                    return new FileInputStream(packFile);
                }
            }
        } catch (Throwable t) {
            appendLog("[debian] asset pack note: " + t.getMessage());
        }

        // 3. Fallback: Download from GitHub Releases (for debug / standalone builds without Play Store)
        File cacheDir = new File(getFilesDir(), "rootfs-cache");
        cacheDir.mkdirs();
        File cachedFile = new File(cacheDir, filename);

        if (!cachedFile.exists() || cachedFile.length() == 0) {
            String url = "https://github.com/thecyberd3m0n/VibeStudioIDE/releases/download/" + ROOTFS_FALLBACK_RELEASE_TAG + "/" + filename;
            appendLog("[debian] downloading " + filename + " from GitHub Releases...");
            downloadFileHttp(url, cachedFile);
        }

        if (cachedFile.exists()) {
            return new FileInputStream(cachedFile);
        }

        return getAssets().open(filename);
    }

    private void downloadFileHttp(String urlStr, File destFile) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);

        int responseCode = conn.getResponseCode();
        if (responseCode == HttpURLConnection.HTTP_MOVED_PERM
                || responseCode == HttpURLConnection.HTTP_MOVED_TEMP) {
            String location = conn.getHeaderField("Location");
            if (location != null) {
                conn.disconnect();
                url = new URL(location);
                conn = (HttpURLConnection) url.openConnection();
            }
        }

        long totalSize = conn.getContentLengthLong();
        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             FileOutputStream out = new FileOutputStream(destFile)) {
            byte[] buf = new byte[1 << 16];
            long downloaded = 0;
            int lastPct = -1;
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                downloaded += n;
                if (totalSize > 0) {
                    int pct = (int) ((downloaded * 100) / totalSize);
                    if (pct >= lastPct + 10 || pct == 100) {
                        lastPct = pct;
                        appendLog("[debian] downloading rootfs (" + pct + "%)...");
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readStreamBytes(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        return out.toByteArray();
    }

    /** Extracts the Debian rootfs archive after verifying SHA-256 checksum. */
    private void extractRootfs(File dest) throws Exception {
        String asset = rootfsAssetName();
        String expected;
        try (InputStream s = openRootfsStream(asset + ".sha256")) {
            expected = new String(readStreamBytes(s), StandardCharsets.UTF_8).trim().split("\\s+")[0];
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream s = openRootfsStream(asset)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = s.read(buf)) > 0; ) md.update(buf, 0, n);
        }
        StringBuilder actual = new StringBuilder();
        for (byte b : md.digest()) actual.append(String.format("%02x", b));
        if (!actual.toString().equalsIgnoreCase(expected)) throw new SecurityException("Rootfs SHA-256 checksum mismatch");
        dest.mkdirs();
        String canon = dest.getCanonicalPath();
        int files = 0, links = 0;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(openRootfsStream(asset), 1 << 16), 1 << 16))) {

            byte[] h = new byte[512];
            String longName = null, longLink = null;
            while (true) {
                try { in.readFully(h); } catch (EOFException e) { break; }
                if (h[0] == 0) continue;
                String name = tarStr(h, 0, 100);
                String pre = tarStr(h, 345, 155);
                if (!pre.isEmpty()) name = pre + "/" + name;
                long size = Long.parseLong(tarStr(h, 124, 12).trim().isEmpty() ? "0" : tarStr(h, 124, 12).trim(), 8);
                int mode = Integer.parseInt(tarStr(h, 100, 8).trim().isEmpty() ? "644" : tarStr(h, 100, 8).trim(), 8);
                char type = (char) h[156];
                String link = tarStr(h, 157, 100);
                long pad = (512 - size % 512) % 512;
                if (type == 'L' || type == 'K' || type == 'x' || type == 'g') {
                    byte[] d = new byte[(int) size];
                    in.readFully(d);
                    in.skipBytes((int) pad);
                    String t = new String(d, StandardCharsets.UTF_8);
                    if (type == 'L') longName = t.trim().replace("\0", "");
                    else if (type == 'K') longLink = t.trim().replace("\0", "");
                    else if (type == 'x') {
                        for (String line : t.split("\n")) {
                            int sp = line.indexOf(' '), eq = line.indexOf('=');
                            if (sp < 0 || eq < 0) continue;
                            String k = line.substring(sp + 1, eq), v = line.substring(eq + 1);
                            if (k.equals("path")) longName = v; else if (k.equals("linkpath")) longLink = v;
                        }
                    }
                    continue;
                }
                if (longName != null) { name = longName; longName = null; }
                if (longLink != null) { link = longLink; longLink = null; }
                File f = new File(dest, name);
                if (!f.getCanonicalPath().startsWith(canon)) { in.skipBytes((int) (size + pad)); continue; }
                if (type == '5') {
                    f.mkdirs();
                    Os.chmod(f.getPath(), (mode & 07777) | 0700);
                } else if (type == '2') {
                    f.getParentFile().mkdirs();
                    f.delete();
                    Os.symlink(link, f.getPath());
                    links++;
                } else if (type == '1') {
                    f.getParentFile().mkdirs();
                    f.delete();
                    Files.copy(new File(dest, link).toPath(), f.toPath());
                    Os.chmod(f.getPath(), (mode & 07777) | 0600);
                } else if (type == '0' || type == 0) {
                    f.getParentFile().mkdirs();
                    f.delete();
                    try (FileOutputStream out = new FileOutputStream(f)) {
                        byte[] buf = new byte[1 << 16];
                        for (long left = size; left > 0; ) {
                            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                            if (n < 0) throw new EOFException();
                            out.write(buf, 0, n);
                            left -= n;
                        }
                    }
                    Os.chmod(f.getPath(), (mode & 07777) | 0600);
                    files++;
                    in.skipBytes((int) pad);
                    continue;
                }
                in.skipBytes((int) (size + pad));
            }
        }
        appendLog("[debian] extracted " + files + " files, " + links + " symlinks");
    }

    private static String tarStr(byte[] b, int off, int len) {
        int e = off;
        while (e < off + len && b[e] != 0) e++;
        return new String(b, off, e - off, StandardCharsets.UTF_8);
    }

    /** Runs a command through proot inside the Debian rootfs, streaming each output line to the install log. */
    private int runInDebian(File libDir, File shim, File tmp, File deb, String script) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(new File(libDir, "libproot.so").getPath(), "-0", "--link2symlink", "--sysvipc", "-r", deb.getPath(),
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root",
                "/usr/bin/env", "-i", "PATH=/usr/bin:/bin:/usr/sbin:/sbin", "HOME=/root", "TERM=dumb", "/bin/bash", "-c", script)
                .redirectErrorStream(true);
        for (String e : debianEnv(shim, libDir, tmp)) pb.environment().put(e.substring(0, e.indexOf('=')), e.substring(e.indexOf('=') + 1));
        Process p = pb.start();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            for (String l; (l = r.readLine()) != null; ) appendLog("[debian] " + l);
        }
        return p.waitFor();
    }

    /** Removes cached APT list files (preserving partial/ and lock) so stale InRelease files never break apt update. */
    private void cleanStaleAptLists(File deb) {
        File listsDir = new File(deb, "var/lib/apt/lists");
        File[] entries = listsDir.listFiles();
        if (entries == null) return;
        for (File entry : entries) {
            String name = entry.getName();
            if ("partial".equals(name) || "lock".equals(name)) continue;
            if (entry.isDirectory()) {
                File[] children = entry.listFiles();
                if (children != null) for (File c : children) c.delete();
            }
            entry.delete();
        }
        new File(listsDir, "partial").mkdirs();
    }

    /** Full install: initializes the Debian rootfs and executes bootstrap setup. */
    public void install() throws Exception {
        File libDir = new File(ctx.getApplicationInfo().nativeLibraryDir);
        File shim = TerminalSessionManager.prepareProotShim(ctx);
        File tmp = new File(getFilesDir(), "proot-tmp");
        tmp.mkdirs();
        File deb = new File(getFilesDir(), "debian-fs");
        if (!new File(deb, "bin/bash").exists() && !new File(deb, "usr/bin/bash").exists()) {
            appendLog("[debian] extracting Debian rootfs...");
            extractRootfs(deb);
        }
        cleanStaleAptLists(deb);
        try (FileOutputStream rc = new FileOutputStream(new File(deb, "etc/resolv.conf"))) {
            rc.write("nameserver 8.8.8.8\nnameserver 1.1.1.1\n".getBytes());
        }
        Files.createDirectories(new File(deb, "root").toPath());
        appendLog("[debian] running vibestudio-bootstrap.sh ...");
        String script;
        try (InputStream in = ctx.getAssets().open("vibestudio-bootstrap.sh")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) bos.write(buf, 0, n);
            script = bos.toString(StandardCharsets.UTF_8.name());
        }
        int rc = runInDebian(libDir, shim, tmp, deb, script);
        if (rc != 0) throw new IllegalStateException("Debian setup failed, exit=" + rc);

        migrate();
        mDbHelper.setEnvInitialized(true);
        releaseRootfsPack(ctx);
    }

    /** Removes the on-demand PAD pack and fallback cache once rootfs is extracted so Play updates stay small. */
    public static void releaseRootfsPack(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        try {
            AssetPackManager mgr = AssetPackManagerFactory.getInstance(appCtx);
            if (mgr.getPackLocation(ROOTFS_ASSET_PACK) != null) {
                mgr.removePack(ROOTFS_ASSET_PACK);
            }
        } catch (Throwable ignored) {}
        File cacheDir = new File(appCtx.getFilesDir(), "rootfs-cache");
        File[] cached = cacheDir.listFiles();
        if (cached != null) {
            for (File f : cached) f.delete();
        }
        cacheDir.delete();
    }

    /** Scripts assets/migrations/NNN-name.sh with NNN above the last applied number (setting "rootfs_migration"). */
    private java.util.List<String> pendingMigrations() throws IOException {
        String applied = mDbHelper.getSetting("rootfs_migration");
        int last = applied == null ? 0 : Integer.parseInt(applied);
        String[] all = getAssets().list("migrations");
        java.util.Arrays.sort(all);
        java.util.List<String> pending = new java.util.ArrayList<>();
        for (String f : all) if (f.endsWith(".sh") && Integer.parseInt(f.substring(0, 3)) > last) pending.add(f);
        return pending;
    }

    public boolean hasPendingMigrations() throws IOException { return !pendingMigrations().isEmpty(); }

    /**
     * Applies pending rootfs migrations as (fake) root inside the Debian rootfs. Runs after a fresh install and, for existing
     * users, from MigrationActivity after an app update. Migration scripts must be idempotent; the number is stored per success.
     */
    public void migrate() throws Exception {
        java.util.List<String> pending = pendingMigrations();
        if (pending.isEmpty()) return;
        File libDir = new File(ctx.getApplicationInfo().nativeLibraryDir);
        File shim = TerminalSessionManager.prepareProotShim(ctx);
        File tmp = new File(getFilesDir(), "proot-tmp");
        tmp.mkdirs();
        File deb = new File(getFilesDir(), "debian-fs");
        cleanStaleAptLists(deb);
        File dir = new File(deb, "opt/vibestudio/migrations");
        dir.mkdirs();
        for (String f : getAssets().list("migrations")) {
            try (InputStream in = getAssets().open("migrations/" + f)) {
                Files.copy(in, new File(dir, f).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        for (String f : pending) {
            appendLog("[migrate] " + f);
            int rc = runInDebian(libDir, shim, tmp, deb, "bash /opt/vibestudio/migrations/" + f);
            if (rc != 0) throw new IllegalStateException("Migration " + f + " failed, exit=" + rc);
            mDbHelper.setSetting("rootfs_migration", String.valueOf(Integer.parseInt(f.substring(0, 3))));
        }
        releaseRootfsPack(ctx);
    }
}
