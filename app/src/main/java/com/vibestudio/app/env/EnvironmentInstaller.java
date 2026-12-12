package com.vibestudio.app.env;

import com.google.android.play.core.assetpacks.AssetPackLocation;
import com.google.android.play.core.assetpacks.AssetPackManager;
import com.google.android.play.core.assetpacks.AssetPackManagerFactory;
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener;
import com.google.android.play.core.assetpacks.model.AssetPackStatus;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.terminal.TerminalSessionManager;

import android.content.Context;
import android.content.res.AssetManager;
import android.system.Os;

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
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/** Installs the Debian rootfs (run under proot) used by all terminal sessions. No UI dependencies. */
public class EnvironmentInstaller {
    public interface Listener { void onLog(String line); void onStatus(String message, String colorHex); }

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
    private File getDataDir() { return ctx.getDataDir(); }

    private String rootfsAssetName() {
        String arch = new File(ctx.getApplicationInfo().nativeLibraryDir).getName().equals("x86_64") ? "amd64" : "arm64";
        return "debian-rootfs-" + arch + ".rfs";
    }

    private static String[] debianEnv(File shim, File libDir, File tmp) {
        return new String[]{"LD_LIBRARY_PATH=" + shim + ":" + libDir, "PROOT_LOADER=" + new File(libDir, "libprootloader.so"), "PROOT_TMP_DIR=" + tmp};
    }

    private InputStream openRootfsStream(String filename) throws Exception {
        try {
            return getAssets().open(filename);
        } catch (IOException ignored) {}

        try {
            AssetPackManager mgr =
                    AssetPackManagerFactory.getInstance(ctx);
            AssetPackLocation loc = mgr.getPackLocation("debian_rootfs");

            if (loc == null || loc.assetsPath() == null) {
                appendLog("[debian] waiting for Play Asset Delivery ('debian_rootfs' fast-follow)...");
                CountDownLatch latch = new CountDownLatch(1);
                final String[] errRef = new String[1];

                AssetPackStateUpdateListener listener = state -> {
                    if ("debian_rootfs".equals(state.name())) {
                        int status = state.status();
                        if (status == AssetPackStatus.DOWNLOADING) {
                            long total = state.totalBytesToDownload();
                            long downloaded = state.bytesDownloaded();
                            int pct = total > 0 ? (int) ((downloaded * 100) / total) : 0;
                            appendLog("[debian] downloading rootfs (" + pct + "%)...");
                        } else if (status == AssetPackStatus.COMPLETED) {
                            latch.countDown();
                        } else if (status == AssetPackStatus.FAILED) {
                            errRef[0] = "Asset pack download failed with error code: " + state.errorCode();
                            latch.countDown();
                        }
                    }
                };

                mgr.registerListener(listener);
                try {
                    mgr.fetch(Collections.singletonList("debian_rootfs"));
                    boolean finished = latch.await(10, TimeUnit.MINUTES);
                    if (!finished) {
                        throw new IOException("Timeout waiting for rootfs asset pack download");
                    }
                } finally {
                    mgr.unregisterListener(listener);
                }

                if (errRef[0] != null) {
                    throw new IOException(errRef[0]);
                }

                loc = mgr.getPackLocation("debian_rootfs");
            }

            if (loc != null && loc.assetsPath() != null) {
                File packFile = new File(loc.assetsPath(), filename);
                if (packFile.exists()) {
                    return new FileInputStream(packFile);
                }
            }
        } catch (Throwable t) {
            appendLog("[debian] asset pack resolution note: " + t.getMessage());
        }

        return getAssets().open(filename);
    }

    private static byte[] readStreamBytes(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        return out.toByteArray();
    }

    /** Extracts the rootfs (gzip tar, .rfs so aapt does not unpack it) (GNU/pax tar subset) bundled in the APK assets. Nothing is downloaded: the archive is
     *  verified against its bundled sha256 before a single byte is unpacked. */
    private void extractBundledRootfs(File dest) throws Exception {
        String asset = rootfsAssetName();
        String expected;
        try (InputStream s = openRootfsStream(asset + ".sha256")) {
            expected = new String(readStreamBytes(s), "UTF-8").trim().split("\\s+")[0];
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream s = openRootfsStream(asset)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = s.read(buf)) > 0; ) md.update(buf, 0, n);
        }
        StringBuilder actual = new StringBuilder();
        for (byte b : md.digest()) actual.append(String.format("%02x", b));
        if (!actual.toString().equalsIgnoreCase(expected)) throw new SecurityException("Bundled rootfs checksum mismatch");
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
                    String t = new String(d, "UTF-8");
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
        ProcessBuilder pb = new ProcessBuilder(new File(libDir, "libproot.so").getPath(), "-0", "--link2symlink", "-r", deb.getPath(),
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

    /** Full install: downloads the Debian rootfs, installs git + ssh, marks the environment initialized. */
    public void install() throws Exception {
        File libDir = new File(ctx.getApplicationInfo().nativeLibraryDir);
        File shim = TerminalSessionManager.prepareProotShim(ctx);
File tmp = new File(getFilesDir(), "proot-tmp");
        tmp.mkdirs();
        File deb = new File(getFilesDir(), "debian-fs");
        if (!new File(deb, "bin/bash").exists() && !new File(deb, "usr/bin/bash").exists()) {
            appendLog("[debian] extracting bundled Debian rootfs (no download)...");
            extractBundledRootfs(deb);
        }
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
            script = bos.toString("UTF-8");
        }
        int rc = runInDebian(libDir, shim, tmp, deb, script);
        if (rc != 0) throw new IllegalStateException("Debian setup failed, exit=" + rc);

        // Move legacy Termux home (files/home) into Debian /home/dev so user files survive with no old copies left behind.
        File legacyHome = new File(getFilesDir(), "home");
        File newHome = new File(deb, "home/dev");
        newHome.mkdirs();
        if (legacyHome.isDirectory() && !legacyHome.getCanonicalFile().equals(newHome.getCanonicalFile())) {
            appendLog("[debian] moving legacy home " + legacyHome + " -> " + newHome);
            moveDirContents(legacyHome.toPath(), newHome.toPath());
            Files.deleteIfExists(legacyHome.toPath());
            appendLog("[debian] legacy home moved and removed");
        }

        // Legacy Termux prefix (files/usr) is dead weight once Debian works. Runs only after a successful install.
        File legacyUsr = new File(getFilesDir(), "usr");
        if (legacyUsr.exists()) {
            appendLog("[debian] removing legacy Termux prefix " + legacyUsr);
            try {
                Files.walkFileTree(legacyUsr.toPath(), new SimpleFileVisitor<Path>() {
                    @Override public FileVisitResult visitFile(Path p, BasicFileAttributes a) throws IOException {
                        Files.delete(p); // symlinks are deleted, never followed
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
                        Files.delete(d);
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException e) {
                appendLog("[debian] WARNING: legacy prefix cleanup incomplete: " + e); // non-fatal, Debian is already installed
            }

        }
        for (File legacy : new File[]{
                new File(getFilesDir(), "h"), new File(getFilesDir(), "u"), new File(getFilesDir(), ".bootstrap_ok"),
                new File(getDataDir(), "h"), new File(getDataDir(), "u")}) {
            try { Files.deleteIfExists(legacy.toPath()); } catch (IOException ignored) {}
        }
        mDbHelper.setEnvInitialized(true);
    }

    private static void moveDirContents(Path srcDir, Path dstDir) throws IOException {
        Files.createDirectories(dstDir);
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(srcDir)) {
            for (Path src : entries) {
                Path dst = dstDir.resolve(src.getFileName());
                boolean srcIsDir = Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS);
                boolean dstExists = Files.exists(dst, LinkOption.NOFOLLOW_LINKS);
                boolean dstIsDir = Files.isDirectory(dst, LinkOption.NOFOLLOW_LINKS);
                if (srcIsDir && dstIsDir) {
                    moveDirContents(src, dst);
                    Files.deleteIfExists(src);
                } else {
                    if (dstExists && !dstIsDir) Files.delete(dst);
                    Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

}