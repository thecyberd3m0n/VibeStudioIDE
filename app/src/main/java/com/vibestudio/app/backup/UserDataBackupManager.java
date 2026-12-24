package com.vibestudio.app.backup;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;
import com.vibestudio.app.chat.history.ChatHistoryStore;
import com.vibestudio.app.chat.session.ChatSessionManager;
import com.vibestudio.app.db.entities.ChatBackupPayload;
import com.vibestudio.app.service.LogViewerService;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Exports and imports VibeStudio user data (Debian {@code /home/dev} directory and chat history +
 * attachments) as a standard unencrypted {@code .tar.gz} archive via Android SAF streams.
 *
 * <p>Security invariants:
 * <ul>
 *   <li>SSH keys ({@code ~/.ssh}) are strictly excluded on both export and import.</li>
 *   <li>API keys and app settings are never exported or imported.</li>
 *   <li>Import uses overwrite-all merge semantics while guarding against path traversal and symlink escapes.</li>
 * </ul>
 */
public class UserDataBackupManager {

    private static final String TAG = "UserDataBackupManager";
    public static final int SCHEMA_VERSION = 1;

    private static final String ENTRY_MANIFEST = "manifest.json";
    private static final String ENTRY_CHATS_JSON = "chats/sessions.json";
    private static final String PREFIX_HOME = "home/";
    private static final String PREFIX_CHAT_ATTACHMENTS = "chats/attachments/";

    private static final int TAR_BLOCK_SIZE = 512;
    private static final int IO_BUFFER_SIZE = 1 << 16;
    private static final long MAX_METADATA_ENTRY_BYTES = 64L * 1024L * 1024L;

    private static final Gson GSON = new GsonBuilder()
            .excludeFieldsWithoutExposeAnnotation()
            .create();
    private static final Gson GSON_PRETTY = new GsonBuilder()
            .excludeFieldsWithoutExposeAnnotation()
            .setPrettyPrinting()
            .create();

    public interface Listener {
        void onLog(String line);
    }

    public static final class BackupOptions {
        public final boolean includeHome;
        public final boolean includeChats;

        public BackupOptions(boolean includeHome, boolean includeChats) {
            this.includeHome = includeHome;
            this.includeChats = includeChats;
        }
    }

    public static final class RestoreOptions {
        public final boolean importHome;
        public final boolean importChats;

        public RestoreOptions(boolean importHome, boolean importChats) {
            this.importHome = importHome;
            this.importChats = importChats;
        }
    }

    public static final class BackupManifest {
        @Expose
        @SerializedName("schema_version")
        public int schemaVersion = SCHEMA_VERSION;
        @Expose
        @SerializedName("app_version")
        public String appVersion = "unknown";
        @Expose
        @SerializedName("created_at")
        public long createdAtMs;
        @Expose
        @SerializedName("has_home")
        public boolean hasHome;
        @Expose
        @SerializedName("has_chats")
        public boolean hasChats;
        @Expose
        @SerializedName("home_entry_count")
        public int homeEntryCount;
        @Expose
        @SerializedName("chat_session_count")
        public int chatSessionCount;
        @Expose
        @SerializedName("excluded_ssh")
        public boolean excludedSsh = true;
        @Expose
        @SerializedName("excluded_api_keys")
        public boolean excludedApiKeys = true;

        // Transient runtime flag (not serialized to manifest.json).
        public boolean hasManifestEntry;

        public BackupManifest() {}

        public BackupManifest(int schemaVersion, String appVersion, long createdAtMs,
                              boolean hasHome, boolean hasChats, int homeEntryCount,
                              int chatSessionCount, boolean hasManifestEntry) {
            this.schemaVersion = schemaVersion;
            this.appVersion = appVersion;
            this.createdAtMs = createdAtMs;
            this.hasHome = hasHome;
            this.hasChats = hasChats;
            this.homeEntryCount = homeEntryCount;
            this.chatSessionCount = chatSessionCount;
            this.hasManifestEntry = hasManifestEntry;
        }
    }

    public static final class OperationResult {
        public final int homeFilesProcessed;
        public final int homeSymlinksProcessed;
        public final int chatSessionsProcessed;
        public final int chatAttachmentsProcessed;
        public final long bytesProcessed;

        public OperationResult(int homeFilesProcessed, int homeSymlinksProcessed,
                               int chatSessionsProcessed, int chatAttachmentsProcessed,
                               long bytesProcessed) {
            this.homeFilesProcessed = homeFilesProcessed;
            this.homeSymlinksProcessed = homeSymlinksProcessed;
            this.chatSessionsProcessed = chatSessionsProcessed;
            this.chatAttachmentsProcessed = chatAttachmentsProcessed;
            this.bytesProcessed = bytesProcessed;
        }
    }

    private final Context mContext;
    private final File mHomeDir;
    private final ChatHistoryStore mChatHistoryStore;
    private final File mStagingRoot;

    public UserDataBackupManager(Context context) {
        this(context.getApplicationContext(),
                new File(context.getApplicationContext().getFilesDir(), "debian-fs/home/dev"),
                ChatHistoryStore.getInstance(context.getApplicationContext()),
                new File(context.getApplicationContext().getFilesDir(), "backup-import-tmp"));
    }

    UserDataBackupManager(Context context, File homeDir, ChatHistoryStore chatHistoryStore, File stagingRoot) {
        this.mContext = context != null ? context.getApplicationContext() : null;
        this.mHomeDir = homeDir;
        this.mChatHistoryStore = chatHistoryStore;
        this.mStagingRoot = stagingRoot;
    }

    public static String defaultBackupFileName() {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        return "vibestudio-backup-" + ts + ".tar.gz";
    }

    /** Inspects a backup archive from a SAF URI to preview its contents before import. */
    public BackupManifest inspectBackup(Uri uri) throws IOException {
        if (mContext == null || uri == null) {
            throw new IOException("Invalid backup URI");
        }
        try (InputStream in = mContext.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IOException("Unable to open selected backup file");
            }
            return inspectBackup(in);
        }
    }

    /** Inspects a backup archive stream; fast-paths when {@code manifest.json} is the first entry. */
    public BackupManifest inspectBackup(InputStream rawIn) throws IOException {
        boolean hasHome = false;
        boolean hasChats = false;
        int homeEntries = 0;

        try (BufferedInputStream in = new BufferedInputStream(new GZIPInputStream(rawIn, IO_BUFFER_SIZE), IO_BUFFER_SIZE)) {
            TarEntryHeader entry;
            while ((entry = readNextTarHeader(in)) != null) {
                String name = normalizeTarEntryName(entry.name);
                if (ENTRY_MANIFEST.equals(name) && entry.isRegularFile()) {
                    byte[] bytes = readLimitedEntryBytes(in, entry.size, entry.padBytes);
                    BackupManifest manifest = GSON.fromJson(new String(bytes, StandardCharsets.UTF_8), BackupManifest.class);
                    if (manifest == null) {
                        throw new IOException("Corrupt backup manifest: empty JSON");
                    }
                    if (manifest.schemaVersion <= 0) manifest.schemaVersion = SCHEMA_VERSION;
                    if (manifest.appVersion == null) manifest.appVersion = "unknown";
                    manifest.hasManifestEntry = true;
                    return manifest;
                }
                if (name.startsWith(PREFIX_HOME) && !isExcludedHomeRelPath(name.substring(PREFIX_HOME.length()))) {
                    hasHome = true;
                    if (entry.isRegularFile() || entry.isSymlink()) {
                        homeEntries++;
                    }
                } else if (ENTRY_CHATS_JSON.equals(name)) {
                    hasChats = true;
                }
                skipFully(in, entry.size + entry.padBytes);
            }
        } catch (JsonParseException e) {
            throw new IOException("Corrupt backup manifest: " + e.getMessage(), e);
        }

        if (!hasHome && !hasChats) {
            throw new IOException("Selected archive does not contain VibeStudio home or chat backup data");
        }
        return new BackupManifest(SCHEMA_VERSION, "unknown", 0L, hasHome, hasChats, homeEntries, 0, false);
    }

    /** Exports selected user data to a SAF document URI. */
    public OperationResult exportBackup(Uri uri, BackupOptions options, @Nullable Listener listener) throws IOException {
        if (mContext == null || uri == null) {
            throw new IOException("Invalid destination URI");
        }
        try (OutputStream out = mContext.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) {
                throw new IOException("Unable to open destination file for writing");
            }
            return exportBackup(out, options, listener);
        }
    }

    /** Streams selected user data as a standard unencrypted {@code .tar.gz} archive. */
    public OperationResult exportBackup(OutputStream rawOut, BackupOptions options, @Nullable Listener listener) throws IOException {
        if (options == null || (!options.includeHome && !options.includeChats)) {
            throw new IllegalArgumentException("Select at least one data section to export");
        }

        long now = System.currentTimeMillis();
        long mtimeSec = now / 1000L;

        ChatBackupPayload chatsPayload = null;
        List<String> attachmentRelPaths = new ArrayList<>();
        int chatSessionCount = 0;
        if (options.includeChats && mChatHistoryStore != null) {
            log(listener, "[backup] preparing chat history snapshot...");
            try {
                chatsPayload = mChatHistoryStore.exportChatsPayload(mHomeDir.getAbsolutePath(), attachmentRelPaths);
                chatSessionCount = chatsPayload.sessions != null ? chatsPayload.sessions.size() : 0;
            } catch (Exception e) {
                throw new IOException("Failed to export chat history: " + e.getMessage(), e);
            }
        }

        int estimatedHomeEntries = 0;
        if (options.includeHome && mHomeDir.isDirectory()) {
            estimatedHomeEntries = countExportableHomeEntries(mHomeDir, "");
        }

        BackupManifest manifest = new BackupManifest(
                SCHEMA_VERSION,
                resolveAppVersion(),
                now,
                options.includeHome,
                options.includeChats,
                estimatedHomeEntries,
                chatSessionCount,
                true);

        int homeFiles = 0;
        int homeSymlinks = 0;
        int chatAttachments = 0;
        long totalBytes = 0L;

        try (GZIPOutputStream gzOut = new GZIPOutputStream(new BufferedOutputStream(rawOut, IO_BUFFER_SIZE), IO_BUFFER_SIZE)) {
            byte[] manifestBytes = GSON_PRETTY.toJson(manifest).getBytes(StandardCharsets.UTF_8);
            writeTarBytesEntry(gzOut, ENTRY_MANIFEST, manifestBytes, 0644, mtimeSec);
            totalBytes += manifestBytes.length;

            if (options.includeChats && chatsPayload != null) {
                log(listener, "[backup] writing " + chatSessionCount + " chat session(s)...");
                byte[] chatsBytes = GSON.toJson(chatsPayload).getBytes(StandardCharsets.UTF_8);
                writeTarBytesEntry(gzOut, ENTRY_CHATS_JSON, chatsBytes, 0644, mtimeSec);
                totalBytes += chatsBytes.length;

                for (String relPath : attachmentRelPaths) {
                    File attFile = mChatHistoryStore.resolveAttachmentFile(relPath);
                    if (attFile == null || !attFile.isFile()) continue;
                    String entryName = PREFIX_CHAT_ATTACHMENTS + relPath;
                    long written = writeTarFileEntry(gzOut, entryName, attFile, 0644, attFile.lastModified() / 1000L);
                    totalBytes += written;
                    chatAttachments++;
                }
                log(listener, "[backup] exported " + chatSessionCount + " chat session(s), "
                        + chatAttachments + " attachment(s)");
            }

            if (options.includeHome) {
                if (mHomeDir.isDirectory()) {
                    log(listener, "[backup] archiving /home/dev (excluding ~/.ssh)...");
                    int[] counters = new int[2]; // [files, symlinks]
                    long[] bytesCounter = new long[1];
                    exportHomeDirectoryRecursive(gzOut, mHomeDir, "", counters, bytesCounter, listener);
                    homeFiles = counters[0];
                    homeSymlinks = counters[1];
                    totalBytes += bytesCounter[0];
                    log(listener, "[backup] exported " + homeFiles + " file(s), "
                            + homeSymlinks + " symlink(s) from /home/dev");
                } else {
                    log(listener, "[backup] /home/dev directory not found; skipping home files");
                }
            }

            // Standard tar EOF trailer: two 512-byte zero blocks.
            gzOut.write(new byte[TAR_BLOCK_SIZE * 2]);
            gzOut.finish();
        }

        log(listener, "[backup] export complete (" + formatByteSize(totalBytes) + ")");
        return new OperationResult(homeFiles, homeSymlinks, chatSessionCount, chatAttachments, totalBytes);
    }

    /** Imports user data from a SAF document URI using overwrite-all conflict resolution. */
    public OperationResult importBackup(Uri uri, RestoreOptions options, @Nullable Listener listener) throws IOException {
        if (mContext == null || uri == null) {
            throw new IOException("Invalid backup URI");
        }
        try (InputStream in = mContext.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IOException("Unable to open backup file for reading");
            }
            return importBackup(in, options, listener);
        }
    }

    /**
     * Streams a {@code .tar.gz} backup archive and restores selected sections with overwrite-all semantics.
     * Existing non-conflicting files and chat sessions are preserved; {@code ~/.ssh} is never overwritten.
     */
    public OperationResult importBackup(InputStream rawIn, RestoreOptions options, @Nullable Listener listener) throws IOException {
        if (options == null || (!options.importHome && !options.importChats)) {
            throw new IllegalArgumentException("Select at least one data section to restore");
        }

        if (options.importHome && !mHomeDir.exists() && !mHomeDir.mkdirs() && !mHomeDir.isDirectory()) {
            throw new IOException("Failed to create /home/dev destination directory");
        }
        String homeCanon = options.importHome ? mHomeDir.getCanonicalPath() : null;

        File stagingDir = new File(mStagingRoot, UUID.randomUUID().toString());
        File stagedAttachmentsDir = new File(stagingDir, "attachments");

        int homeFiles = 0;
        int homeSymlinks = 0;
        int chatSessions = 0;
        int chatAttachments = 0;
        long totalBytes = 0L;
        ChatBackupPayload chatsPayload = null;

        try {
            if (options.importHome) {
                log(listener, "[restore] restoring /home/dev (overwrite conflicts, skipping ~/.ssh)...");
            }
            try (BufferedInputStream in = new BufferedInputStream(new GZIPInputStream(rawIn, IO_BUFFER_SIZE), IO_BUFFER_SIZE)) {
                TarEntryHeader entry;
                while ((entry = readNextTarHeader(in)) != null) {
                    String name = normalizeTarEntryName(entry.name);
                    if (name.isEmpty() || ENTRY_MANIFEST.equals(name)) {
                        skipFully(in, entry.size + entry.padBytes);
                        continue;
                    }

                    if (options.importHome && name.startsWith(PREFIX_HOME)) {
                        String relPath = name.substring(PREFIX_HOME.length());
                        if (relPath.isEmpty() || isExcludedHomeRelPath(relPath) || !isSafeRelativePath(relPath)) {
                            if (isExcludedHomeRelPath(relPath)) {
                                log(listener, "[restore] skipped excluded SSH path: " + relPath);
                            }
                            skipFully(in, entry.size + entry.padBytes);
                            continue;
                        }

                        if (entry.isDirectory()) {
                            File dir = ensureHomeDirectoryOverwrite(relPath, homeCanon);
                            applyFileMode(dir, entry.mode, true);
                            if (entry.mtimeSec > 0) dir.setLastModified(entry.mtimeSec * 1000L);
                            skipFully(in, entry.size + entry.padBytes);
                        } else if (entry.isSymlink()) {
                            File linkFile = prepareHomeTargetForOverwrite(relPath, homeCanon);
                            createSymlink(entry.linkName, linkFile);
                            homeSymlinks++;
                            skipFully(in, entry.size + entry.padBytes);
                        } else if (entry.isHardLink()) {
                            String linkTargetNorm = normalizeTarEntryName(entry.linkName);
                            if (linkTargetNorm.startsWith(PREFIX_HOME)) {
                                String targetRel = linkTargetNorm.substring(PREFIX_HOME.length());
                                if (isSafeRelativePath(targetRel) && !isExcludedHomeRelPath(targetRel)) {
                                    File srcFile = new File(mHomeDir, targetRel);
                                    if (srcFile.isFile() && srcFile.getCanonicalPath().startsWith(homeCanon + File.separator)) {
                                        File dstFile = prepareHomeTargetForOverwrite(relPath, homeCanon);
                                        copyFileBytes(srcFile, dstFile);
                                        applyFileMode(dstFile, entry.mode, false);
                                        homeFiles++;
                                    }
                                }
                            }
                            skipFully(in, entry.size + entry.padBytes);
                        } else if (entry.isRegularFile()) {
                            File targetFile = prepareHomeTargetForOverwrite(relPath, homeCanon);
                            copyStreamToFile(in, targetFile, entry.size);
                            skipFully(in, entry.padBytes);
                            applyFileMode(targetFile, entry.mode, false);
                            if (entry.mtimeSec > 0) targetFile.setLastModified(entry.mtimeSec * 1000L);
                            homeFiles++;
                            totalBytes += entry.size;
                            if (homeFiles % 100 == 0) {
                                log(listener, "[restore] restored " + homeFiles + " files...");
                            }
                        } else {
                            skipFully(in, entry.size + entry.padBytes);
                        }
                        continue;
                    }

                    if (options.importChats && ENTRY_CHATS_JSON.equals(name) && entry.isRegularFile()) {
                        byte[] bytes = readLimitedEntryBytes(in, entry.size, entry.padBytes);
                        totalBytes += bytes.length;
                        chatsPayload = GSON.fromJson(
                                new String(bytes, StandardCharsets.UTF_8),
                                ChatBackupPayload.class);
                        continue;
                    }

                    if (options.importChats && name.startsWith(PREFIX_CHAT_ATTACHMENTS) && entry.isRegularFile()) {
                        String relAttPath = name.substring(PREFIX_CHAT_ATTACHMENTS.length());
                        if (isSafeRelativePath(relAttPath)) {
                            if (!stagedAttachmentsDir.exists()) stagedAttachmentsDir.mkdirs();
                            String stagedCanon = stagedAttachmentsDir.getCanonicalPath();
                            File destAtt = new File(stagedAttachmentsDir, relAttPath);
                            File parent = destAtt.getParentFile();
                            if (parent != null && !parent.exists()) parent.mkdirs();
                            if (destAtt.getCanonicalPath().startsWith(stagedCanon + File.separator)) {
                                copyStreamToFile(in, destAtt, entry.size);
                                skipFully(in, entry.padBytes);
                                chatAttachments++;
                                totalBytes += entry.size;
                                continue;
                            }
                        }
                        skipFully(in, entry.size + entry.padBytes);
                        continue;
                    }

                    skipFully(in, entry.size + entry.padBytes);
                }
            } catch (JsonParseException e) {
                throw new IOException("Failed to parse chat history from backup: " + e.getMessage(), e);
            }

            if (options.importHome) {
                log(listener, "[restore] restored " + homeFiles + " file(s), "
                        + homeSymlinks + " symlink(s) to /home/dev");
            }

            if (options.importChats && mChatHistoryStore != null && chatsPayload != null) {
                log(listener, "[restore] importing chat sessions...");
                try {
                    List<String> importedIds = mChatHistoryStore.importChatsPayload(
                            chatsPayload, mHomeDir.getAbsolutePath(), stagedAttachmentsDir);
                    chatSessions = importedIds.size();
                    ChatSessionManager sessionManager = ChatSessionManager.getInstance();
                    for (String id : importedIds) {
                        sessionManager.closeSession(id);
                    }
                    log(listener, "[restore] imported " + chatSessions + " chat session(s), "
                            + chatAttachments + " attachment(s)");
                } catch (Exception e) {
                    throw new IOException("Failed to restore chat history: " + e.getMessage(), e);
                }
            } else if (options.importChats) {
                log(listener, "[restore] no chat history present in backup");
            }
        } finally {
            deleteRecursivelyNoFollow(stagingDir);
        }

        log(listener, "[restore] import complete (" + formatByteSize(totalBytes) + ")");
        return new OperationResult(homeFiles, homeSymlinks, chatSessions, chatAttachments, totalBytes);
    }

    // -------------------------------------------------------------------------
    // Home directory traversal & overwrite-all extraction helpers
    // -------------------------------------------------------------------------

    private int countExportableHomeEntries(File dir, String relPrefix) {
        File[] children = dir.listFiles();
        if (children == null) return 0;
        int count = 0;
        for (File child : children) {
            String rel = relPrefix.isEmpty() ? child.getName() : relPrefix + "/" + child.getName();
            if (isExcludedHomeRelPath(rel)) continue;
            if (isSymbolicLink(child)) {
                count++;
            } else if (child.isDirectory()) {
                count += countExportableHomeEntries(child, rel);
            } else if (isRegularFile(child)) {
                count++;
            }
        }
        return count;
    }

    private void exportHomeDirectoryRecursive(OutputStream tarOut, File dir, String relPrefix,
                                              int[] counters, long[] bytesCounter,
                                              @Nullable Listener listener) throws IOException {
        File[] children = dir.listFiles();
        if (children == null) return;
        Arrays.sort(children, (a, b) -> a.getName().compareTo(b.getName()));

        for (File child : children) {
            String name = child.getName();
            String rel = relPrefix.isEmpty() ? name : relPrefix + "/" + name;
            if (isExcludedHomeRelPath(rel)) {
                log(listener, "[backup] excluding SSH directory: ~/.ssh");
                continue;
            }

            String entryName = PREFIX_HOME + rel;
            long mtimeSec = Math.max(0L, child.lastModified() / 1000L);

            if (isSymbolicLink(child)) {
                String target = readSymlinkTarget(child);
                if (target != null) {
                    writeTarSymlinkEntry(tarOut, entryName, target, mtimeSec);
                    counters[1]++;
                }
                continue;
            }

            if (child.isDirectory()) {
                int mode = readFileMode(child, true);
                writeTarDirectoryEntry(tarOut, entryName + "/", mode, mtimeSec);
                exportHomeDirectoryRecursive(tarOut, child, rel, counters, bytesCounter, listener);
                continue;
            }

            if (isRegularFile(child)) {
                int mode = readFileMode(child, false);
                long written = writeTarFileEntry(tarOut, entryName, child, mode, mtimeSec);
                counters[0]++;
                bytesCounter[0] += written;
                if (counters[0] % 100 == 0) {
                    log(listener, "[backup] archived " + counters[0] + " files...");
                }
            } else {
                log(listener, "[backup] skipped special file: " + rel);
            }
        }
    }

    private File ensureHomeDirectoryOverwrite(String relPath, String homeCanon) throws IOException {
        String[] segments = relPath.split("/");
        File cur = mHomeDir;
        for (String seg : segments) {
            if (seg.isEmpty()) continue;
            cur = new File(cur, seg);
            if (isSymbolicLink(cur) || (cur.exists() && !cur.isDirectory())) {
                if (!cur.delete()) {
                    throw new IOException("Failed to replace conflicting file with directory: " + relPath);
                }
            }
            if (!cur.exists() && !cur.mkdir() && !cur.isDirectory()) {
                throw new IOException("Failed to create directory: " + relPath);
            }
        }
        verifyWithinCanonicalRoot(cur, homeCanon, relPath);
        return cur;
    }

    private File prepareHomeTargetForOverwrite(String relPath, String homeCanon) throws IOException {
        String[] segments = relPath.split("/");
        File parent = mHomeDir;
        for (int i = 0; i < segments.length - 1; i++) {
            String seg = segments[i];
            if (seg.isEmpty()) continue;
            parent = new File(parent, seg);
            if (isSymbolicLink(parent) || (parent.exists() && !parent.isDirectory())) {
                if (!parent.delete()) {
                    throw new IOException("Failed to replace conflicting parent path: " + relPath);
                }
            }
            if (!parent.exists() && !parent.mkdir() && !parent.isDirectory()) {
                throw new IOException("Failed to create parent directory for: " + relPath);
            }
        }
        verifyWithinCanonicalRoot(parent, homeCanon, relPath);

        String leafName = segments[segments.length - 1];
        File target = new File(parent, leafName);
        if (isSymbolicLink(target)) {
            target.delete();
        } else if (target.isDirectory()) {
            deleteRecursivelyNoFollow(target);
        } else if (target.exists()) {
            target.delete();
        }
        return target;
    }

    private static void verifyWithinCanonicalRoot(File dir, String rootCanon, String relPath) throws IOException {
        String canon = dir.getCanonicalPath();
        if (!canon.equals(rootCanon) && !canon.startsWith(rootCanon + File.separator)) {
            throw new IOException("Refusing to write outside /home/dev: " + relPath);
        }
    }

    static boolean isExcludedHomeRelPath(String relPath) {
        if (relPath == null) return false;
        String clean = relPath;
        while (clean.startsWith("./")) clean = clean.substring(2);
        while (clean.startsWith("/")) clean = clean.substring(1);
        return ".ssh".equals(clean) || clean.startsWith(".ssh/");
    }

    private static boolean isSafeRelativePath(String relPath) {
        if (relPath == null || relPath.isEmpty()) return false;
        if (relPath.startsWith("/") || relPath.indexOf('\0') >= 0 || relPath.contains("\\")) return false;
        String[] parts = relPath.split("/");
        for (String part : parts) {
            if ("..".equals(part) || ".".equals(part)) return false;
        }
        return true;
    }

    private static String normalizeTarEntryName(String raw) {
        if (raw == null) return "";
        String s = raw;
        while (s.startsWith("./")) s = s.substring(2);
        while (s.endsWith("/") && s.length() > 1) s = s.substring(0, s.length() - 1);
        return s;
    }

    // -------------------------------------------------------------------------
    // Pure-Java POSIX / PAX TAR writer & reader
    // -------------------------------------------------------------------------

    private static final class TarEntryHeader {
        final String name;
        final long size;
        final long padBytes;
        final int mode;
        final long mtimeSec;
        final char type;
        final String linkName;

        TarEntryHeader(String name, long size, int mode, long mtimeSec, char type, String linkName) {
            this.name = name;
            this.size = size;
            this.padBytes = (TAR_BLOCK_SIZE - (size % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE;
            this.mode = mode;
            this.mtimeSec = mtimeSec;
            this.type = type;
            this.linkName = linkName;
        }

        boolean isRegularFile() { return type == '0' || type == 0; }
        boolean isHardLink() { return type == '1'; }
        boolean isSymlink() { return type == '2'; }
        boolean isDirectory() { return type == '5'; }
    }

    private static void writeTarBytesEntry(OutputStream out, String name, byte[] data,
                                           int mode, long mtimeSec) throws IOException {
        writeTarHeaderWithPax(out, name, data.length, mode, mtimeSec, (byte) '0', "");
        out.write(data);
        writeTarPadding(out, data.length);
    }

    private static long writeTarFileEntry(OutputStream out, String name, File file,
                                          int mode, long mtimeSec) throws IOException {
        long size = file.length();
        writeTarHeaderWithPax(out, name, size, mode, mtimeSec, (byte) '0', "");
        long written = 0L;
        byte[] buf = new byte[IO_BUFFER_SIZE];
        try (FileInputStream fis = new FileInputStream(file)) {
            while (written < size) {
                int toRead = (int) Math.min(buf.length, size - written);
                int n = fis.read(buf, 0, toRead);
                if (n < 0) break;
                out.write(buf, 0, n);
                written += n;
            }
        }
        // If file shrank during read, pad remaining declared bytes with zeros to preserve tar framing.
        while (written < size) {
            int padChunk = (int) Math.min(buf.length, size - written);
            Arrays.fill(buf, 0, padChunk, (byte) 0);
            out.write(buf, 0, padChunk);
            written += padChunk;
        }
        writeTarPadding(out, size);
        return size;
    }

    private static void writeTarDirectoryEntry(OutputStream out, String name, int mode, long mtimeSec) throws IOException {
        writeTarHeaderWithPax(out, name, 0L, mode, mtimeSec, (byte) '5', "");
    }

    private static void writeTarSymlinkEntry(OutputStream out, String name, String target, long mtimeSec) throws IOException {
        writeTarHeaderWithPax(out, name, 0L, 0777, mtimeSec, (byte) '2', target);
    }

    private static void writeTarHeaderWithPax(OutputStream out, String name, long size, int mode,
                                              long mtimeSec, byte typeFlag, String linkName) throws IOException {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        byte[] linkBytes = linkName != null ? linkName.getBytes(StandardCharsets.UTF_8) : new byte[0];
        boolean needPaxPath = nameBytes.length > 100 || !isAscii(name);
        boolean needPaxLink = linkBytes.length > 100 || (linkName != null && !isAscii(linkName));
        boolean needPaxSize = size > 077777777777L;

        if (needPaxPath || needPaxLink || needPaxSize) {
            ByteArrayOutputStream pax = new ByteArrayOutputStream();
            if (needPaxPath) writePaxRecord(pax, "path", name);
            if (needPaxLink) writePaxRecord(pax, "linkpath", linkName);
            if (needPaxSize) writePaxRecord(pax, "size", Long.toString(size));
            byte[] paxBytes = pax.toByteArray();
            String paxHeaderName = "PaxHeader/" + truncateAscii(name, 80);
            out.write(buildUstarHeader(paxHeaderName, paxBytes.length, 0644, mtimeSec, (byte) 'x', ""));
            out.write(paxBytes);
            writeTarPadding(out, paxBytes.length);
        }

        String ustarName = needPaxPath ? truncateAscii(name, 100) : name;
        String ustarLink = needPaxLink ? truncateAscii(linkName, 100) : (linkName != null ? linkName : "");
        long ustarSize = needPaxSize ? 0L : size;
        out.write(buildUstarHeader(ustarName, ustarSize, mode, mtimeSec, typeFlag, ustarLink));
    }

    private static byte[] buildUstarHeader(String name, long size, int mode,
                                           long mtimeSec, byte typeFlag, String linkName) {
        byte[] h = new byte[TAR_BLOCK_SIZE];
        putTarString(h, 0, 100, name);
        putTarOctal(h, 100, 8, mode & 07777);
        putTarOctal(h, 108, 8, 0); // uid
        putTarOctal(h, 116, 8, 0); // gid
        putTarOctal(h, 124, 12, Math.max(0L, size));
        putTarOctal(h, 136, 12, Math.max(0L, mtimeSec));
        Arrays.fill(h, 148, 156, (byte) ' ');
        h[156] = typeFlag;
        putTarString(h, 157, 100, linkName);
        putTarString(h, 257, 6, "ustar");
        h[262] = 0;
        h[263] = '0';
        h[264] = '0';

        long sum = 0;
        for (byte b : h) {
            sum += (b & 0xFF);
        }
        String chk = String.format(Locale.US, "%06o", sum);
        byte[] chkBytes = chk.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(chkBytes, 0, h, 148, Math.min(6, chkBytes.length));
        h[154] = 0;
        h[155] = ' ';
        return h;
    }

    private static void writePaxRecord(ByteArrayOutputStream out, String key, String value) throws IOException {
        String body = " " + key + "=" + value + "\n";
        int bodyBytes = body.getBytes(StandardCharsets.UTF_8).length;
        int len = bodyBytes + 1;
        while (Integer.toString(len).length() + bodyBytes != len) {
            len = Integer.toString(len).length() + bodyBytes;
        }
        out.write((len + body).getBytes(StandardCharsets.UTF_8));
    }

    private static void writeTarPadding(OutputStream out, long size) throws IOException {
        int pad = (int) ((TAR_BLOCK_SIZE - (size % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE);
        if (pad > 0) {
            out.write(new byte[pad]);
        }
    }

    @Nullable
    private static TarEntryHeader readNextTarHeader(InputStream in) throws IOException {
        byte[] h = new byte[TAR_BLOCK_SIZE];
        String longName = null;
        String longLink = null;
        Long paxSize = null;

        while (true) {
            int read = readFullyOrEof(in, h);
            if (read == 0) return null;
            if (read < TAR_BLOCK_SIZE) {
                throw new EOFException("Truncated tar header");
            }
            if (isAllZero(h)) {
                return null;
            }

            String name = parseTarString(h, 0, 100);
            String prefix = parseTarString(h, 345, 155);
            if (!prefix.isEmpty()) {
                name = prefix + "/" + name;
            }
            int mode = (int) parseTarOctal(h, 100, 8, 0644);
            long size = parseTarOctal(h, 124, 12, 0L);
            long mtime = parseTarOctal(h, 136, 12, 0L);
            char type = (char) h[156];
            String link = parseTarString(h, 157, 100);
            long pad = (TAR_BLOCK_SIZE - (size % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE;

            if (type == 'L' || type == 'K' || type == 'x' || type == 'g') {
                byte[] ext = readLimitedEntryBytes(in, size, pad);
                if (type == 'L') {
                    longName = trimTrailingNulls(new String(ext, StandardCharsets.UTF_8));
                } else if (type == 'K') {
                    longLink = trimTrailingNulls(new String(ext, StandardCharsets.UTF_8));
                } else if (type == 'x') {
                    int pos = 0;
                    while (pos < ext.length) {
                        int sp = indexOfByte(ext, (byte) ' ', pos);
                        if (sp < 0) break;
                        int recLen;
                        try {
                            recLen = Integer.parseInt(new String(ext, pos, sp - pos, StandardCharsets.UTF_8).trim());
                        } catch (NumberFormatException e) {
                            break;
                        }
                        if (recLen <= 0 || pos + recLen > ext.length) break;
                        int end = pos + recLen;
                        int contentEnd = (end > sp + 1 && ext[end - 1] == '\n') ? end - 1 : end;
                        int eq = indexOfByte(ext, (byte) '=', sp + 1);
                        if (eq > sp && eq < contentEnd) {
                            String key = new String(ext, sp + 1, eq - (sp + 1), StandardCharsets.UTF_8);
                            String val = new String(ext, eq + 1, contentEnd - (eq + 1), StandardCharsets.UTF_8);
                            if ("path".equals(key)) longName = val;
                            else if ("linkpath".equals(key)) longLink = val;
                            else if ("size".equals(key)) {
                                try { paxSize = Long.parseLong(val.trim()); } catch (NumberFormatException ignored) {}
                            }
                        }
                        pos = end;
                    }
                }
                continue;
            }

            if (longName != null) name = longName;
            if (longLink != null) link = longLink;
            if (paxSize != null) size = paxSize;
            return new TarEntryHeader(name, size, mode, mtime, type, link);
        }
    }

    // -------------------------------------------------------------------------
    // POSIX file attribute, symlink, and stream utilities (Android + JVM safe)
    // -------------------------------------------------------------------------

    private static boolean isSymbolicLink(File file) {
        try {
            return Files.isSymbolicLink(file.toPath());
        } catch (Throwable ignored) {
            try {
                StructStat st = Os.lstat(file.getPath());
                return st != null && OsConstants.S_ISLNK(st.st_mode);
            } catch (Throwable t) {
                return false;
            }
        }
    }

    private static boolean isRegularFile(File file) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attrs.isRegularFile();
        } catch (Throwable ignored) {
            return file.isFile();
        }
    }

    @Nullable
    private static String readSymlinkTarget(File file) {
        try {
            return Files.readSymbolicLink(file.toPath()).toString();
        } catch (Throwable ignored) {
            try {
                return Os.readlink(file.getPath());
            } catch (Throwable t) {
                LogViewerService.getInstance().e(TAG, "Failed to read symlink " + file.getPath(), t);
                return null;
            }
        }
    }

    private static void createSymlink(String target, File linkFile) throws IOException {
        try {
            Files.createSymbolicLink(linkFile.toPath(), Paths.get(target));
        } catch (Throwable t) {
            try {
                Os.symlink(target, linkFile.getPath());
            } catch (Throwable osErr) {
                throw new IOException("Failed to create symlink " + linkFile.getPath() + " -> " + target, osErr);
            }
        }
    }

    private static int readFileMode(File file, boolean isDir) {
        try {
            StructStat st = Os.lstat(file.getPath());
            if (st != null && st.st_mode != 0) {
                return st.st_mode & 07777;
            }
        } catch (Throwable ignored) {}
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(file.toPath(), LinkOption.NOFOLLOW_LINKS);
            return posixPermsToMode(perms);
        } catch (Throwable ignored) {}
        return isDir ? 0755 : 0644;
    }

    private static void applyFileMode(File file, int mode, boolean isDir) {
        int effective = (mode & 07777) | (isDir ? 0700 : 0600);
        try {
            Os.chmod(file.getPath(), effective);
        } catch (Throwable ignored) {}
        try {
            Files.setPosixFilePermissions(file.toPath(), modeToPosixPerms(effective));
        } catch (Throwable ignored) {}
    }

    private static int posixPermsToMode(Set<PosixFilePermission> perms) {
        int m = 0;
        if (perms.contains(PosixFilePermission.OWNER_READ)) m |= 0400;
        if (perms.contains(PosixFilePermission.OWNER_WRITE)) m |= 0200;
        if (perms.contains(PosixFilePermission.OWNER_EXECUTE)) m |= 0100;
        if (perms.contains(PosixFilePermission.GROUP_READ)) m |= 0040;
        if (perms.contains(PosixFilePermission.GROUP_WRITE)) m |= 0020;
        if (perms.contains(PosixFilePermission.GROUP_EXECUTE)) m |= 0010;
        if (perms.contains(PosixFilePermission.OTHERS_READ)) m |= 0004;
        if (perms.contains(PosixFilePermission.OTHERS_WRITE)) m |= 0002;
        if (perms.contains(PosixFilePermission.OTHERS_EXECUTE)) m |= 0001;
        return m;
    }

    private static Set<PosixFilePermission> modeToPosixPerms(int mode) {
        Set<PosixFilePermission> perms = EnumSet.noneOf(PosixFilePermission.class);
        if ((mode & 0400) != 0) perms.add(PosixFilePermission.OWNER_READ);
        if ((mode & 0200) != 0) perms.add(PosixFilePermission.OWNER_WRITE);
        if ((mode & 0100) != 0) perms.add(PosixFilePermission.OWNER_EXECUTE);
        if ((mode & 0040) != 0) perms.add(PosixFilePermission.GROUP_READ);
        if ((mode & 0020) != 0) perms.add(PosixFilePermission.GROUP_WRITE);
        if ((mode & 0010) != 0) perms.add(PosixFilePermission.GROUP_EXECUTE);
        if ((mode & 0004) != 0) perms.add(PosixFilePermission.OTHERS_READ);
        if ((mode & 0002) != 0) perms.add(PosixFilePermission.OTHERS_WRITE);
        if ((mode & 0001) != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE);
        return perms;
    }

    private static void deleteRecursivelyNoFollow(File target) {
        if (target == null) return;
        if (isSymbolicLink(target)) {
            target.delete();
            return;
        }
        if (!target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursivelyNoFollow(child);
                }
            }
        }
        target.delete();
    }

    private static void copyStreamToFile(InputStream in, File dest, long size) throws IOException {
        byte[] buf = new byte[IO_BUFFER_SIZE];
        try (FileOutputStream out = new FileOutputStream(dest)) {
            long left = size;
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) throw new EOFException("Unexpected EOF while extracting " + dest.getName());
                out.write(buf, 0, n);
                left -= n;
            }
        }
    }

    private static void copyFileBytes(File src, File dst) throws IOException {
        byte[] buf = new byte[IO_BUFFER_SIZE];
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }

    private static byte[] readLimitedEntryBytes(InputStream in, long size, long pad) throws IOException {
        if (size < 0 || size > MAX_METADATA_ENTRY_BYTES) {
            throw new IOException("Backup metadata entry exceeds size limit: " + size);
        }
        byte[] data = new byte[(int) size];
        int off = 0;
        while (off < data.length) {
            int n = in.read(data, off, data.length - off);
            if (n < 0) throw new EOFException("Unexpected EOF in tar entry");
            off += n;
        }
        skipFully(in, pad);
        return data;
    }

    private static int readFullyOrEof(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) return off;
            off += n;
        }
        return off;
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        long remaining = bytes;
        byte[] discard = null;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
            } else {
                if (discard == null) discard = new byte[8192];
                int n = in.read(discard, 0, (int) Math.min(discard.length, remaining));
                if (n < 0) throw new EOFException("Unexpected EOF while skipping tar bytes");
                remaining -= n;
            }
        }
    }

    private static boolean isAllZero(byte[] block) {
        for (byte b : block) {
            if (b != 0) return false;
        }
        return true;
    }

    private static void putTarString(byte[] header, int off, int len, String value) {
        if (value == null) return;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, header, off, Math.min(len, bytes.length));
    }

    private static void putTarOctal(byte[] header, int off, int len, long value) {
        String oct = String.format(Locale.US, "%0" + (len - 1) + "o", value);
        if (oct.length() > len - 1) {
            oct = oct.substring(oct.length() - (len - 1));
        }
        byte[] bytes = oct.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, header, off, bytes.length);
        header[off + len - 1] = 0;
    }

    private static String parseTarString(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static long parseTarOctal(byte[] b, int off, int len, long fallback) {
        String s = parseTarString(b, off, len).trim();
        if (s.isEmpty()) return fallback;
        try {
            return Long.parseLong(s, 8);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String trimTrailingNulls(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '\0') end--;
        return s.substring(0, end);
    }

    private static int indexOfByte(byte[] data, byte target, int from) {
        for (int i = from; i < data.length; i++) {
            if (data[i] == target) return i;
        }
        return -1;
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 0x7F) return false;
        }
        return true;
    }

    private static String truncateAscii(String s, int maxLen) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(Math.min(maxLen, s.length()));
        for (int i = 0; i < s.length() && sb.length() < maxLen; i++) {
            char c = s.charAt(i);
            sb.append(c <= 0x7F ? c : '_');
        }
        return sb.toString();
    }

    private String resolveAppVersion() {
        if (mContext == null) return "unknown";
        try {
            PackageInfo info = mContext.getPackageManager().getPackageInfo(mContext.getPackageName(), 0);
            return info != null && info.versionName != null ? info.versionName : "unknown";
        } catch (Exception ignored) {
            return "unknown";
        }
    }

    private static void log(@Nullable Listener listener, String line) {
        if (listener != null) listener.onLog(line);
    }

    public static String formatByteSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }
}
