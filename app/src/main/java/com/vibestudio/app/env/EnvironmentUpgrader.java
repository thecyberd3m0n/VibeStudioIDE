package com.vibestudio.app.env;

import android.content.Context;

import com.vibestudio.app.db.DatabaseHelper;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Runs assets/migrations/N.sh (N = app versionCode) on an already installed environment.
 * Environment version == versionCode of the app that last set it up. A missing
 * $PREFIX/etc/vibestudio/env-version means the environment predates this mechanism (versionCode 13).
 * Migration N runs when installed < N <= current. Migrations must be idempotent.
 * The data in $PREFIX and $HOME is never replaced; bootstrap is not downloaded again.
 */
public class EnvironmentUpgrader {
    public static final int LEGACY_VERSION = 13;
    private static final String VERSION_FILE = "etc/vibestudio/env-version";

    private final Context ctx;
    private final EnvironmentInstaller installer;
    private final File logFile;

    public EnvironmentUpgrader(Context ctx, DatabaseHelper db, final EnvironmentInstaller.Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.logFile = new File(usrDir(this.ctx), "etc/vibestudio/upgrade.log");
        this.installer = new EnvironmentInstaller(ctx, db, new EnvironmentInstaller.Listener() {
            public void onLog(String line) { appendToLog(line); if (listener != null) listener.onLog(line); }
            public void onStatus(String message, String colorHex) { appendToLog("[status] " + message); if (listener != null) listener.onStatus(message, colorHex); }
        });
    }

    /** Appends a line to $PREFIX/etc/vibestudio/upgrade.log (outside $HOME, survives until the environment is reinstalled). */
    private void appendToLog(String line) {
        try {
            logFile.getParentFile().mkdirs();
            Files.write(logFile.toPath(), (line + "\n").getBytes(StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (Exception ignored) {}
    }


    private static File usrDir(Context c) { return new File(c.getFilesDir(), "usr"); }
    private static File homeDir(Context c) { return new File(c.getFilesDir(), "home"); }

    @SuppressWarnings("deprecation")
    public static int currentVersion(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; }
        catch (Exception e) { return LEGACY_VERSION; }
    }

    public static int installedVersion(Context c) {
        File f = new File(usrDir(c), VERSION_FILE);
        if (!f.isFile()) return LEGACY_VERSION;
        try { return Integer.parseInt(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim()); }
        catch (Exception e) { return LEGACY_VERSION; }
    }

    public static void writeVersion(Context c, int version) {
        try {
            File f = new File(usrDir(c), VERSION_FILE);
            f.getParentFile().mkdirs();
            Files.write(f.toPath(), String.valueOf(version).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    public static boolean needsUpgrade(Context c) {
        return installedVersion(c) < currentVersion(c);
    }

    /** Runs pending migrations in order. On failure throws and leaves the version at the last successful step. */
    public void upgrade() throws Exception {
        File usr = usrDir(ctx), home = homeDir(ctx);
        File aptConf = new File(usr, "etc/apt/apt.conf");
        int installed = installedVersion(ctx), current = currentVersion(ctx);
        appendToLog("=== upgrade " + new java.util.Date() + " : installed=" + installed + " target=" + current + " ===");
        List<Integer> pending = new ArrayList<>();
        String[] names = ctx.getAssets().list("migrations");
        if (names != null) {
            for (String n : names) {
                if (!n.endsWith(".sh")) continue;
                try {
                    int v = Integer.parseInt(n.substring(0, n.length() - 3));
                    if (v > installed && v <= current) pending.add(v);
                } catch (NumberFormatException ignored) {}
            }
        }
        Collections.sort(pending);
        appendToLog("pending migrations: " + pending);
        try {
            for (int v : pending) {
                appendToLog("--- running migrations/" + v + ".sh ---");
                installer.runAssetScript("migrations/" + v + ".sh", usr, home, aptConf);
                writeVersion(ctx, v);
                appendToLog("--- migrations/" + v + ".sh OK, env-version=" + v + " ---");
            }
            writeVersion(ctx, current);
            appendToLog("=== upgrade finished OK, env-version=" + current + " ===");
        } catch (Exception e) {
            appendToLog("=== upgrade FAILED: " + e + " ===");
            throw e;
        }
    }

}