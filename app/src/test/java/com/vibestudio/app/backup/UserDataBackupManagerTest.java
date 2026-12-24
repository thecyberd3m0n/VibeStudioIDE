package com.vibestudio.app.backup;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.util.Base64;

import com.vibestudio.app.chat.history.ChatHistoryStore;
import com.vibestudio.app.chat.history.ChatSessionRecord;
import com.vibestudio.app.chat.model.ChatAttachment;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.db.DatabaseHelper;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class UserDataBackupManagerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Context mContext;
    private DatabaseHelper mDbHelper;
    private ChatHistoryStore mChatStore;
    private File mSourceHome;
    private File mTargetHome;
    private File mStagingRoot;

    @Before
    public void setUp() throws Exception {
        mContext = RuntimeEnvironment.getApplication();
        mContext.deleteDatabase(DatabaseHelper.DATABASE_NAME);
        mDbHelper = DatabaseHelper.getInstance(mContext);
        mChatStore = ChatHistoryStore.getInstance(mContext);
        mSourceHome = tempFolder.newFolder("src-home");
        mTargetHome = tempFolder.newFolder("dst-home");
        mStagingRoot = tempFolder.newFolder("staging");
    }

    @Test
    public void homeRoundTripPreservesFilesPermissionsSymlinksLongPathsAndExcludesSsh() throws Exception {
        // Regular files, nested directories, empty directory, executable script, symlink, and >100-char path.
        writeFile(new File(mSourceHome, "project/README.md"), "hello vibestudio\n");
        writeFile(new File(mSourceHome, "project/node_modules/pkg/index.js"), "module.exports = 42;");
        assertTrue(new File(mSourceHome, "empty-dir").mkdirs());

        File script = writeFile(new File(mSourceHome, ".local/bin/mytool"), "#!/bin/sh\necho hi\n");
        assertTrue(script.setExecutable(true, false));

        Files.createSymbolicLink(new File(mSourceHome, "project/latest.md").toPath(), Paths.get("README.md"));

        String longRel = "deep/directory/with/very/long/segment/names/that/exceed/one/hundred/bytes/"
                + "to_exercise_pax_extended_header_encoding_and_decoding_cleanly.txt";
        writeFile(new File(mSourceHome, longRel), "pax-payload");

        // SSH keys MUST be excluded on export.
        writeFile(new File(mSourceHome, ".ssh/id_ed25519"), "SUPER-SECRET-PRIVATE-KEY");
        writeFile(new File(mSourceHome, ".ssh/id_ed25519.pub"), "ssh-ed25519 AAAA");

        UserDataBackupManager exporter = new UserDataBackupManager(mContext, mSourceHome, mChatStore, mStagingRoot);
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        UserDataBackupManager.OperationResult exportResult = exporter.exportBackup(
                archive, new UserDataBackupManager.BackupOptions(true, false), null);

        assertEquals(4, exportResult.homeFilesProcessed);
        assertEquals(1, exportResult.homeSymlinksProcessed);

        // Inspect manifest
        UserDataBackupManager importer = new UserDataBackupManager(mContext, mTargetHome, mChatStore, mStagingRoot);
        UserDataBackupManager.BackupManifest manifest = importer.inspectBackup(new ByteArrayInputStream(archive.toByteArray()));
        assertTrue(manifest.hasManifestEntry);
        assertTrue(manifest.hasHome);
        assertFalse(manifest.hasChats);
        assertEquals(5, manifest.homeEntryCount);
        assertTrue(manifest.excludedSsh);
        assertTrue(manifest.excludedApiKeys);

        // Pre-populate target with an existing SSH key (must stay untouched) and a non-conflicting file (must be kept)
        // plus conflicting files/dirs to test overwrite-all semantics.
        writeFile(new File(mTargetHome, ".ssh/id_ed25519"), "EXISTING-DEVICE-SSH-KEY");
        writeFile(new File(mTargetHome, "keep-me.txt"), "do not delete");
        writeFile(new File(mTargetHome, "project/README.md"), "OLD CONTENT");
        // Conflicting directory where a regular file will be extracted:
        writeFile(new File(mTargetHome, ".local/bin/mytool/nested.txt"), "stale dir");

        UserDataBackupManager.OperationResult importResult = importer.importBackup(
                new ByteArrayInputStream(archive.toByteArray()),
                new UserDataBackupManager.RestoreOptions(true, false),
                null);

        assertEquals(4, importResult.homeFilesProcessed);
        assertEquals(1, importResult.homeSymlinksProcessed);

        // Verify restored content & overwrite-all behavior
        assertEquals("hello vibestudio\n", readFile(new File(mTargetHome, "project/README.md")));
        assertEquals("module.exports = 42;", readFile(new File(mTargetHome, "project/node_modules/pkg/index.js")));
        assertTrue(new File(mTargetHome, "empty-dir").isDirectory());
        assertEquals("pax-payload", readFile(new File(mTargetHome, longRel)));
        assertEquals("do not delete", readFile(new File(mTargetHome, "keep-me.txt")));

        // Verify executable bit preserved on restored script
        File restoredScript = new File(mTargetHome, ".local/bin/mytool");
        assertTrue(restoredScript.isFile());
        Set<PosixFilePermission> perms = Files.getPosixFilePermissions(restoredScript.toPath(), LinkOption.NOFOLLOW_LINKS);
        assertTrue(perms.contains(PosixFilePermission.OWNER_EXECUTE));

        // Verify symlink restored as symlink
        File restoredLink = new File(mTargetHome, "project/latest.md");
        assertTrue(Files.isSymbolicLink(restoredLink.toPath()));
        assertEquals("README.md", Files.readSymbolicLink(restoredLink.toPath()).toString());

        // Verify SSH key was NOT overwritten and archive contains no secret key
        assertEquals("EXISTING-DEVICE-SSH-KEY", readFile(new File(mTargetHome, ".ssh/id_ed25519")));
        assertFalse(new File(mTargetHome, ".ssh/id_ed25519.pub").exists());
    }

    @Test
    public void chatHistoryRoundTripOverwritesMatchingSessionPreservesOthersAndNeverExportsApiKeys() throws Exception {
        // Store a sensitive API key in vibestudio.db that must NEVER enter the backup.
        mDbHelper.saveApiKey("OpenAI", "sk-secret-do-not-export-12345");
        mDbHelper.setSetting("custom_pref", "should_not_export");

        long now = System.currentTimeMillis();
        String sessionId = "sess-export-1";
        ChatSessionRecord record = new ChatSessionRecord(
                sessionId,
                "Build backup feature",
                new File(mSourceHome, "my-app").getAbsolutePath(),
                "Coder",
                Arrays.asList("file", "terminal"),
                "file_read",
                "Gemini",
                "gemini-2.5-pro",
                ChatSessionRecord.Status.RUNNING, // should normalize to IDLE on restore
                now - 5000,
                now);

        byte[] attBytes = "attachment-binary-payload".getBytes(StandardCharsets.UTF_8);
        ChatAttachment att = new ChatAttachment(
                "notes.txt",
                "text/plain",
                Base64.encodeToString(attBytes, Base64.NO_WRAP),
                ChatAttachment.AttachmentType.FILE,
                null);
        ChatMessage userMsg = new ChatMessage("User", "Please help", true, Collections.singletonList(att));
        ChatMessage botMsg = new ChatMessage("Gemini", "Sure thing!", false).withModel("Gemini", "gemini-2.5-pro");
        ChatSessionRecord.Permission perm = new ChatSessionRecord.Permission("workspace_write", "/home/dev/my-app", true, now);

        assertTrue(mChatStore.saveSessionWithInitialState(
                record, Arrays.asList(userMsg, botMsg), Collections.singletonList(perm), Collections.emptyList()));

        // Export chats only
        UserDataBackupManager exporter = new UserDataBackupManager(mContext, mSourceHome, mChatStore, mStagingRoot);
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        UserDataBackupManager.OperationResult exportResult = exporter.exportBackup(
                archive, new UserDataBackupManager.BackupOptions(false, true), null);

        assertEquals(1, exportResult.chatSessionsProcessed);
        assertEquals(1, exportResult.chatAttachmentsProcessed);

        // Verify the API key string does NOT appear anywhere in the decompressed archive
        StringBuilder dump = new StringBuilder();
        try (java.util.zip.GZIPInputStream gzis = new java.util.zip.GZIPInputStream(new ByteArrayInputStream(archive.toByteArray()))) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = gzis.read(buf)) > 0) {
                dump.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            }
        }
        assertFalse("API key must never be exported", dump.toString().contains("sk-secret-do-not-export-12345"));
        assertFalse("App settings must never be exported", dump.toString().contains("should_not_export"));

        // Mutate DB: overwrite sess-export-1 with stale text, add another unrelated session, wipe API key.
        mChatStore.deleteSession(sessionId);
        ChatSessionRecord colliding = new ChatSessionRecord(
                sessionId, "Stale local title", mTargetHome.getAbsolutePath(), null,
                Collections.emptyList(), null, null, null, ChatSessionRecord.Status.IDLE, now - 9000, now - 9000);
        assertTrue(mChatStore.saveSessionWithInitialState(
                colliding, Collections.singletonList(new ChatMessage("User", "stale", true)),
                Collections.emptyList(), Collections.emptyList()));

        ChatSessionRecord other = new ChatSessionRecord(
                "sess-keep-me", "Unrelated session", mTargetHome.getAbsolutePath(), null,
                Collections.emptyList(), null, null, null, ChatSessionRecord.Status.IDLE, now - 1000, now - 1000);
        assertTrue(mChatStore.saveSessionWithInitialState(
                other, Collections.singletonList(new ChatMessage("User", "keep me", true)),
                Collections.emptyList(), Collections.emptyList()));

        // Import into a different home directory path to verify $HOME remapping
        UserDataBackupManager importer = new UserDataBackupManager(mContext, mTargetHome, mChatStore, mStagingRoot);
        UserDataBackupManager.OperationResult importResult = importer.importBackup(
                new ByteArrayInputStream(archive.toByteArray()),
                new UserDataBackupManager.RestoreOptions(false, true),
                null);

        assertEquals(1, importResult.chatSessionsProcessed);
        assertEquals(1, importResult.chatAttachmentsProcessed);

        // Non-conflicting session preserved
        assertNotNull(mChatStore.loadSession("sess-keep-me"));

        // Colliding session overwritten with backup content and remapped workspace path
        ChatSessionRecord.LoadedSession loaded = mChatStore.loadSession(sessionId);
        assertNotNull(loaded);
        assertEquals("Build backup feature", loaded.getSession().getTitle());
        assertEquals(new File(mTargetHome, "my-app").getAbsolutePath(), loaded.getSession().getWorkspacePath());
        assertEquals(ChatSessionRecord.Status.IDLE, loaded.getSession().getStatus());
        assertEquals(2, loaded.getMessages().size());
        assertEquals("Please help", loaded.getMessages().get(0).getText());
        assertEquals(1, loaded.getMessages().get(0).getAttachments().size());
        byte[] restoredAttBytes = Base64.decode(loaded.getMessages().get(0).getAttachments().get(0).getBase64Data(), Base64.DEFAULT);
        assertArrayEquals(attBytes, restoredAttBytes);
        assertEquals("Sure thing!", loaded.getMessages().get(1).getText());
        assertEquals(1, loaded.getPermissions().size());
    }

    @Test
    public void importRejectsZipSlipAndSkipsCraftedSshEntries() throws Exception {
        ByteArrayOutputStream rawTarGz = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(rawTarGz)) {
            writeRawTarFile(gz, "home/../escaped.txt", "evil".getBytes(StandardCharsets.UTF_8));
            writeRawTarFile(gz, "home/.ssh/authorized_keys", "ssh-ed25519 EVIL".getBytes(StandardCharsets.UTF_8));
            writeRawTarFile(gz, "home/safe.txt", "safe-content".getBytes(StandardCharsets.UTF_8));
            gz.write(new byte[1024]);
        }

        UserDataBackupManager importer = new UserDataBackupManager(mContext, mTargetHome, mChatStore, mStagingRoot);
        UserDataBackupManager.OperationResult res = importer.importBackup(
                new ByteArrayInputStream(rawTarGz.toByteArray()),
                new UserDataBackupManager.RestoreOptions(true, false),
                null);

        assertEquals(1, res.homeFilesProcessed);
        assertEquals("safe-content", readFile(new File(mTargetHome, "safe.txt")));
        assertFalse("Zip-slip file must not be created", new File(mTargetHome.getParentFile(), "escaped.txt").exists());
        assertFalse("Crafted .ssh entry must be skipped on import", new File(mTargetHome, ".ssh/authorized_keys").exists());
    }

    @Test
    public void gsonHandlesUnknownEnumsSafelyAndRejectsCorruptManifest() throws Exception {
        // 1. Corrupt manifest JSON must throw IOException cleanly.
        ByteArrayOutputStream corruptArchive = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(corruptArchive)) {
            writeRawTarFile(gz, "manifest.json", "{not-valid-json".getBytes(StandardCharsets.UTF_8));
            gz.write(new byte[1024]);
        }
        UserDataBackupManager importer = new UserDataBackupManager(mContext, mTargetHome, mChatStore, mStagingRoot);
        boolean threw = false;
        try {
            importer.inspectBackup(new ByteArrayInputStream(corruptArchive.toByteArray()));
        } catch (IOException expected) {
            threw = true;
        }
        assertTrue("Corrupt manifest.json should fail with IOException", threw);

        // 2. Forward-compatible enum fallback when importing newer/unknown enum constants via Gson.
        String futureChatsJson = "{"
                + "\"version\":1,"
                + "\"sessions\":[{"
                + "\"id\":\"sess-future\","
                + "\"title\":\"Future Chat\","
                + "\"status\":\"FUTURE_STATUS\","
                + "\"created_at\":1700000000000,"
                + "\"updated_at\":1700000000000,"
                + "\"messages\":[{"
                + "\"seq\":0,\"role\":\"USER\",\"text\":\"hello\",\"type\":\"FUTURE_TYPE\","
                + "\"attachments\":[{"
                + "\"id\":\"att-future\",\"ordinal\":0,\"name\":\"doc.bin\","
                + "\"mime_type\":\"application/octet-stream\",\"attachment_type\":\"FUTURE_ATT\","
                + "\"relative_path\":\"sess-future/att-future.bin\",\"byte_size\":3"
                + "}]}]"
                + "}]}";
        ByteArrayOutputStream futureArchive = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(futureArchive)) {
            writeRawTarFile(gz, "chats/sessions.json", futureChatsJson.getBytes(StandardCharsets.UTF_8));
            writeRawTarFile(gz, "chats/attachments/sess-future/att-future.bin", new byte[]{1, 2, 3});
            gz.write(new byte[1024]);
        }

        UserDataBackupManager.OperationResult imported = importer.importBackup(
                new ByteArrayInputStream(futureArchive.toByteArray()),
                new UserDataBackupManager.RestoreOptions(false, true),
                null);
        assertEquals(1, imported.chatSessionsProcessed);
        assertEquals(1, imported.chatAttachmentsProcessed);

        ChatSessionRecord.LoadedSession loaded = mChatStore.loadSession("sess-future");
        assertNotNull(loaded);
        assertEquals(ChatSessionRecord.Status.IDLE, loaded.getSession().getStatus());
        assertEquals(1, loaded.getMessages().size());
        assertTrue(loaded.getMessages().get(0).isUser());
        assertEquals(ChatMessage.MessageType.NORMAL, loaded.getMessages().get(0).getType());
        assertEquals(1, loaded.getMessages().get(0).getAttachments().size());
        assertEquals(ChatAttachment.AttachmentType.FILE, loaded.getMessages().get(0).getAttachments().get(0).getType());
    }

    @Test
    public void importRejectsDotSessionIdWithoutDeletingOtherAttachmentsAndReimportUsesFreshAttachmentIds() throws Exception {
        long now = System.currentTimeMillis();
        byte[] origBytes = "keep-this-attachment".getBytes(StandardCharsets.UTF_8);
        ChatAttachment att = new ChatAttachment(
                "keep.txt", "text/plain",
                Base64.encodeToString(origBytes, Base64.NO_WRAP),
                ChatAttachment.AttachmentType.FILE, null);
        ChatSessionRecord existing = new ChatSessionRecord(
                "sess-existing", "Existing", mTargetHome.getAbsolutePath(), null,
                Collections.emptyList(), null, null, null, ChatSessionRecord.Status.IDLE, now, now);
        assertTrue(mChatStore.saveSessionWithInitialState(
                existing,
                Collections.singletonList(new ChatMessage("User", "hi", true, Collections.singletonList(att))),
                Collections.emptyList(), Collections.emptyList()));

        String origAttId = mDbHelper.dao(com.vibestudio.app.db.entities.ChatAttachmentRow.class)
                .queryForEq("session_id", "sess-existing").get(0).id;

        // 1. Crafted "." session ID must be rejected without touching existing sessions' attachments.
        String dotJson = "{\"version\":1,\"sessions\":[{\"id\":\".\",\"title\":\"Evil\",\"created_at\":1,\"updated_at\":1}]}";
        ByteArrayOutputStream dotArchive = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(dotArchive)) {
            writeRawTarFile(gz, "chats/sessions.json", dotJson.getBytes(StandardCharsets.UTF_8));
            gz.write(new byte[1024]);
        }
        UserDataBackupManager manager = new UserDataBackupManager(mContext, mTargetHome, mChatStore, mStagingRoot);
        UserDataBackupManager.OperationResult dotRes = manager.importBackup(
                new ByteArrayInputStream(dotArchive.toByteArray()),
                new UserDataBackupManager.RestoreOptions(false, true),
                null);
        assertEquals(0, dotRes.chatSessionsProcessed);
        ChatSessionRecord.LoadedSession stillIntact = mChatStore.loadSession("sess-existing");
        assertNotNull(stillIntact);
        assertEquals(1, stillIntact.getMessages().get(0).getAttachments().size());

        // 2. Re-importing the exported session allocates a fresh attachment ID so rollback cannot delete originals.
        ByteArrayOutputStream exported = new ByteArrayOutputStream();
        manager.exportBackup(exported, new UserDataBackupManager.BackupOptions(false, true), null);
        manager.importBackup(
                new ByteArrayInputStream(exported.toByteArray()),
                new UserDataBackupManager.RestoreOptions(false, true),
                null);
        String newAttId = mDbHelper.dao(com.vibestudio.app.db.entities.ChatAttachmentRow.class)
                .queryForEq("session_id", "sess-existing").get(0).id;
        assertFalse("Re-import must allocate a fresh attachment storage ID", origAttId.equals(newAttId));
        ChatSessionRecord.LoadedSession reloaded = mChatStore.loadSession("sess-existing");
        assertNotNull(reloaded);
        assertArrayEquals(origBytes, Base64.decode(
                reloaded.getMessages().get(0).getAttachments().get(0).getBase64Data(), Base64.DEFAULT));
    }

    private static File writeFile(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) assertTrue(parent.mkdirs());
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return file;
    }

    private static String readFile(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void writeRawTarFile(GZIPOutputStream out, String name, byte[] data) throws IOException {
        byte[] h = new byte[512];
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nameBytes, 0, h, 0, Math.min(100, nameBytes.length));
        putOctal(h, 100, 8, 0644);
        putOctal(h, 108, 8, 0);
        putOctal(h, 116, 8, 0);
        putOctal(h, 124, 12, data.length);
        putOctal(h, 136, 12, 1700000000L);
        Arrays.fill(h, 148, 156, (byte) ' ');
        h[156] = '0';
        System.arraycopy("ustar".getBytes(StandardCharsets.US_ASCII), 0, h, 257, 5);
        h[263] = '0';
        h[264] = '0';
        long sum = 0;
        for (byte b : h) sum += (b & 0xFF);
        byte[] chk = String.format("%06o", sum).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(chk, 0, h, 148, 6);
        h[154] = 0;
        h[155] = ' ';
        out.write(h);
        out.write(data);
        int pad = (512 - (data.length % 512)) % 512;
        if (pad > 0) out.write(new byte[pad]);
    }

    private static void putOctal(byte[] h, int off, int len, long val) {
        byte[] b = String.format("%0" + (len - 1) + "o", val).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, h, off, b.length);
        h[off + len - 1] = 0;
    }
}
