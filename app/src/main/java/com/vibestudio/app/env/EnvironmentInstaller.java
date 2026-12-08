package com.vibestudio.app.env;

import com.vibestudio.app.db.DatabaseHelper;
import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;

/** Installs the Debian rootfs (run under proot) used by all terminal sessions. No UI dependencies. */
public class EnvironmentInstaller {
    public interface Listener { void onLog(String line); void onStatus(String message, String colorHex); }

    private static final String TAG = "EnvironmentInstaller";
    private final Context ctx;
    private final DatabaseHelper mDbHelper;
    private final Listener listener;

    public EnvironmentInstaller(Context ctx, DatabaseHelper db, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.mDbHelper = db;
        this.listener = listener;
    }

    private void appendLog(String s) { if (listener != null) listener.onLog(s); }


    private void setStatusMessage(String m, String c) { if (listener != null) listener.onStatus(m, c); }
    private android.content.res.AssetManager getAssets() { return ctx.getAssets(); }
    private File getFilesDir() { return ctx.getFilesDir(); }
    private File getDataDir() { return ctx.getDataDir(); }
    private String getPackageName() { return ctx.getPackageName(); }
    private Context getApplicationContext() { return ctx; }

    private String rootfsAssetName() {
        String arch = new File(ctx.getApplicationInfo().nativeLibraryDir).getName().equals("x86_64") ? "amd64" : "arm64";
        return "debian-rootfs-" + arch + ".rfs";
    }

    private static String[] debianEnv(File shim, File libDir, File tmp) {
        return new String[]{"LD_LIBRARY_PATH=" + shim + ":" + libDir, "PROOT_LOADER=" + new File(libDir, "libprootloader.so"), "PROOT_TMP_DIR=" + tmp};
    }

    /** Extracts the rootfs (gzip tar, .rfs so aapt does not unpack it) (GNU/pax tar subset) bundled in the APK assets. Nothing is downloaded: the archive is
     *  verified against its bundled sha256 before a single byte is unpacked. */
    private void extractBundledRootfs(File dest) throws Exception {
        String asset = rootfsAssetName();
        String expected;
        try (java.io.InputStream s = getAssets().open(asset + ".sha256")) {
            expected = new String(s.readAllBytes(), "UTF-8").trim().split("\\s+")[0];
        }
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream s = getAssets().open(asset)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = s.read(buf)) > 0; ) md.update(buf, 0, n);
        }
        StringBuilder actual = new StringBuilder();
        for (byte b : md.digest()) actual.append(String.format("%02x", b));
        if (!actual.toString().equalsIgnoreCase(expected)) throw new SecurityException("Bundled rootfs checksum mismatch");
        dest.mkdirs();
        String canon = dest.getCanonicalPath();
        int files = 0, links = 0;
        try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(new java.util.zip.GZIPInputStream(getAssets().open(asset), 1 << 16), 1 << 16))) {

            byte[] h = new byte[512];
            String longName = null, longLink = null;
            while (true) {
                try { in.readFully(h); } catch (java.io.EOFException e) { break; }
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
                    android.system.Os.chmod(f.getPath(), (mode & 0777) | 0700);
                } else if (type == '2') {
                    f.getParentFile().mkdirs();
                    f.delete();
                    android.system.Os.symlink(link, f.getPath());
                    links++;
                } else if (type == '1') {
                    f.getParentFile().mkdirs();
                    f.delete();
                    java.nio.file.Files.copy(new File(dest, link).toPath(), f.toPath());
                    android.system.Os.chmod(f.getPath(), (mode & 0777) | 0600);
                } else if (type == '0' || type == 0) {
                    f.getParentFile().mkdirs();
                    f.delete();
                    try (FileOutputStream out = new FileOutputStream(f)) {
                        byte[] buf = new byte[1 << 16];
                        for (long left = size; left > 0; ) {
                            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                            if (n < 0) throw new java.io.EOFException();
                            out.write(buf, 0, n);
                            left -= n;
                        }
                    }
                    android.system.Os.chmod(f.getPath(), (mode & 0777) | 0600);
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
        return new String(b, off, e - off, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Runs a command through proot inside the Debian rootfs, streaming each output line to the install log. */
    private int runInDebian(File libDir, File shim, File tmp, File deb, String script) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(new File(libDir, "libproot.so").getPath(), "-0", "--link2symlink", "-r", deb.getPath(),
                "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root",
                "/usr/bin/env", "-i", "PATH=/usr/bin:/bin:/usr/sbin:/sbin", "HOME=/root", "TERM=dumb", "/bin/bash", "-c", script)
                .redirectErrorStream(true);
        for (String e : debianEnv(shim, libDir, tmp)) pb.environment().put(e.substring(0, e.indexOf('=')), e.substring(e.indexOf('=') + 1));
        Process p = pb.start();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
            for (String l; (l = r.readLine()) != null; ) appendLog("[debian] " + l);
        }
        return p.waitFor();
    }

    /** Full install: downloads the Debian rootfs, installs git + ssh, marks the environment initialized. */
    public void install() throws Exception {
        File libDir = new File(ctx.getApplicationInfo().nativeLibraryDir);
        File shim = com.vibestudio.app.terminal.TerminalSessionManager.prepareProotShim(ctx);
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
        java.nio.file.Files.createDirectories(new File(deb, "root").toPath());
        appendLog("[debian] running vibestudio-bootstrap.sh ...");
        String script;
        try (java.io.InputStream in = ctx.getAssets().open("vibestudio-bootstrap.sh")) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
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
            java.nio.file.Files.deleteIfExists(legacyHome.toPath());
            appendLog("[debian] legacy home moved and removed");
        }

        // Legacy Termux prefix (files/usr) is dead weight once Debian works. Runs only after a successful install.
        File legacyUsr = new File(getFilesDir(), "usr");
        if (legacyUsr.exists()) {
            appendLog("[debian] removing legacy Termux prefix " + legacyUsr);
            try {
                java.nio.file.Files.walkFileTree(legacyUsr.toPath(), new java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                    @Override public java.nio.file.FileVisitResult visitFile(java.nio.file.Path p, java.nio.file.attribute.BasicFileAttributes a) throws java.io.IOException {
                        java.nio.file.Files.delete(p); // symlinks are deleted, never followed
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }
                    @Override public java.nio.file.FileVisitResult postVisitDirectory(java.nio.file.Path d, java.io.IOException e) throws java.io.IOException {
                        java.nio.file.Files.delete(d);
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }
                });
            } catch (java.io.IOException e) {
                appendLog("[debian] WARNING: legacy prefix cleanup incomplete: " + e); // non-fatal, Debian is already installed
            }

        }
        for (File legacy : new File[]{
                new File(getFilesDir(), "h"), new File(getFilesDir(), "u"), new File(getFilesDir(), ".bootstrap_ok"),
                new File(getDataDir(), "h"), new File(getDataDir(), "u")}) {
            try { java.nio.file.Files.deleteIfExists(legacy.toPath()); } catch (java.io.IOException ignored) {}
        }
        mDbHelper.setEnvInitialized(true);
    }

    private static void moveDirContents(java.nio.file.Path srcDir, java.nio.file.Path dstDir) throws java.io.IOException {
        java.nio.file.Files.createDirectories(dstDir);
        try (java.nio.file.DirectoryStream<java.nio.file.Path> entries = java.nio.file.Files.newDirectoryStream(srcDir)) {
            for (java.nio.file.Path src : entries) {
                java.nio.file.Path dst = dstDir.resolve(src.getFileName());
                boolean srcIsDir = java.nio.file.Files.isDirectory(src, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                boolean dstExists = java.nio.file.Files.exists(dst, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                boolean dstIsDir = java.nio.file.Files.isDirectory(dst, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                if (srcIsDir && dstIsDir) {
                    moveDirContents(src, dst);
                    java.nio.file.Files.deleteIfExists(src);
                } else {
                    if (dstExists && !dstIsDir) java.nio.file.Files.delete(dst);
                    java.nio.file.Files.move(src, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

}