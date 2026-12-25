package com.vibestudio.app.lsp;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.editor.CodeOutlineProvider;
import com.vibestudio.app.editor.CodeOutlineRegistry;
import com.vibestudio.app.logging.ProcessLogChannel;
import com.vibestudio.app.proot.ProotProcessManager;
import com.vibestudio.app.service.LogViewerService;

import org.eclipse.lsp4j.ClientCapabilities;
import org.eclipse.lsp4j.ClientInfo;
import org.eclipse.lsp4j.CompletionCapabilities;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemCapabilities;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionOptions;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.ConfigurationParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidChangeTextDocumentParams;
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolCapabilities;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.InitializedParams;
import org.eclipse.lsp4j.MessageActionItem;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.ProgressParams;
import org.eclipse.lsp4j.PublishDiagnosticsCapabilities;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.ShowMessageRequestParams;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKindCapabilities;
import org.eclipse.lsp4j.SynchronizationCapabilities;
import org.eclipse.lsp4j.TextDocumentClientCapabilities;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.UnregistrationParams;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.eclipse.lsp4j.WorkDoneProgressCreateParams;
import org.eclipse.lsp4j.WorkspaceClientCapabilities;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.WorkspaceFoldersChangeEvent;
import org.eclipse.lsp4j.WorkspaceFoldersOptions;
import org.eclipse.lsp4j.WorkspaceServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageServer;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Manages strictly one active Language Server Protocol (LSP) process inside the Debian proot
 * environment over direct OS pipes using Eclipse LSP4J.
 *
 * <p>All lifecycle transitions (start, switch, document sync, outline queries, shutdown) execute
 * FIFO on {@link ProotProcessManager}'s {@code "lsp:lifecycle"} serial lane so at most one LSP
 * process is ever alive at a time. Only the currently visible file is kept open on the server,
 * while cross-repo switches reuse the running server when the language matches.
 */
public class LanguageServerManager implements CodeOutlineProvider {

    private static final String TAG = "LanguageServerManager";
    public static final String LSP_LOG_LABEL = "Language Server";
    private static final String LSP_LOG_DESCRIPTION = "Active LSP server protocol & stderr logs";
    private static final String LSP_LANE_KEY = "lsp:lifecycle";
    private static final String INSTALL_LANE_KEY = "lsp:install";

    private static final long INITIALIZE_TIMEOUT_MS = 15_000;
    private static final long SYMBOL_TIMEOUT_MS = 8_000;
    private static final long COMPLETION_TIMEOUT_MS = 2_500;
    private static final long SHUTDOWN_RPC_TIMEOUT_MS = 1_500;
    private static final long PROCESS_STOP_GRACE_MS = 500;
    private static final int INSTALL_TIMEOUT_MS = 180_000;
    private static final int MAX_MARKER_WALK_DEPTH = 6;
    private static final Set<Character> DEFAULT_COMPLETION_TRIGGERS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList('.', ':', '<', '/', '@')));
    private static final String[] STANDARD_GUEST_BIN_DIRS = {
            "usr/bin", "usr/local/bin", "bin",
            "home/dev/.local/bin", "home/dev/.cargo/bin", "home/dev/go/bin"
    };

    public enum ServerState {
        IDLE,
        STARTING,
        READY,
        NOT_INSTALLED,
        INSTALLING,
        ERROR
    }

    public static final class StatusSnapshot {
        @NonNull public final ServerState state;
        @Nullable public final LanguageServerSpec spec;
        @Nullable public final String message;

        public StatusSnapshot(@NonNull ServerState state,
                              @Nullable LanguageServerSpec spec,
                              @Nullable String message) {
            this.state = state;
            this.spec = spec;
            this.message = message;
        }
    }

    public interface StatusListener {
        void onStatusChanged(@NonNull StatusSnapshot status);
    }

    public interface DiagnosticsListener {
        void onDiagnosticsUpdated(@NonNull String filePath, @NonNull List<Diagnostic> diagnostics);
    }

    public interface InstallCallback {
        void onCompleted(boolean success, @NonNull String message);
    }

    /** Seam for unit testing without spawning native libproot.so. */
    interface ServerProcess {
        InputStream getInputStream();
        OutputStream getOutputStream();
        boolean isRunning();
        void stop(long graceMs);
    }

    interface Backend {
        boolean isEnvironmentReady(Context context);
        boolean isBinaryAvailable(Context context, LanguageServerSpec spec);
        default void clearProbeCache(@Nullable String specId) {}
        ServerProcess start(Context context, LanguageServerSpec spec, String guestCwd, ProcessLogChannel channel) throws Exception;
        ProotProcessManager.CommandResult install(Context context, LanguageServerSpec spec, ProcessLogChannel channel);
    }

    private static final Backend PROOT_BACKEND = new Backend() {
        @Override
        public boolean isEnvironmentReady(Context context) {
            return context != null && DatabaseHelper.getInstance(context).isEnvInitialized();
        }

        private final Map<String, Boolean> mShellProbeCache = new ConcurrentHashMap<>();

        @Override
        public boolean isBinaryAvailable(Context context, LanguageServerSpec spec) {
            File debRoot = ProotProcessManager.getDebianRoot(context);
            for (String relDir : STANDARD_GUEST_BIN_DIRS) {
                Path candidate = new File(debRoot, relDir + "/" + spec.binaryName).toPath();
                if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                    return true;
                }
            }
            Boolean probed = mShellProbeCache.get(spec.id);
            if (probed != null) {
                return probed;
            }
            ProotProcessManager.CommandResult res = ProotProcessManager.getInstance().runShellCommandSync(
                    context, "command -v " + spec.binaryName + " >/dev/null 2>&1",
                    null, 5_000, null, null, null);
            boolean found = res.isSuccess();
            if (!res.timedOut && res.exitCode >= 0) {
                mShellProbeCache.put(spec.id, found);
            }
            return found;
        }

        @Override
        public void clearProbeCache(String specId) {
            if (specId == null) {
                mShellProbeCache.clear();
            } else {
                mShellProbeCache.remove(specId);
            }
        }

        @Override
        public ServerProcess start(Context context, LanguageServerSpec spec, String guestCwd,
                                   ProcessLogChannel channel) throws Exception {
            ProotProcessManager.ManagedProotProcess proc = ProotProcessManager.getInstance().startProcess(
                    context, spec.command, guestCwd, LSP_LOG_LABEL, LSP_LOG_DESCRIPTION);
            return new ServerProcess() {
                @Override public InputStream getInputStream() { return proc.getInputStream(); }
                @Override public OutputStream getOutputStream() { return proc.getOutputStream(); }
                @Override public boolean isRunning() { return proc.isRunning(); }
                @Override public void stop(long graceMs) { proc.stop(graceMs); }
            };
        }

        @Override
        public ProotProcessManager.CommandResult install(Context context, LanguageServerSpec spec,
                                                         ProcessLogChannel channel) {
            return ProotProcessManager.getInstance().runShellCommandSync(
                    context, spec.installCommand, "/home/dev", INSTALL_TIMEOUT_MS,
                    LSP_LOG_LABEL, LSP_LOG_DESCRIPTION, null);
        }
    };

    private static LanguageServerManager sInstance;

    private final Gson mGson = new Gson();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mLspIoExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "LspJsonRpc");
        t.setDaemon(true);
        return t;
    });
    private final List<StatusListener> mStatusListeners = new CopyOnWriteArrayList<>();
    private final List<DiagnosticsListener> mDiagnosticsListeners = new CopyOnWriteArrayList<>();
    private final Map<String, List<Diagnostic>> mDiagnosticsByHostPath = new ConcurrentHashMap<>();
    private final Map<String, Boolean> mBinaryAvailabilityCache = new ConcurrentHashMap<>();
    private final Set<String> mInstallingSpecIds = ConcurrentHashMap.newKeySet();
    private final AtomicInteger mOutlineRequestSeq = new AtomicInteger(0);

    private volatile Context mAppContext;
    private volatile Backend mBackend = PROOT_BACKEND;
    private volatile StatusSnapshot mStatus = new StatusSnapshot(ServerState.IDLE, null, null);

    // Active single-process session state (mutated exclusively on LSP_LANE_KEY)
    @Nullable private volatile LanguageServerSpec mActiveSpec;
    @Nullable private volatile LanguageServer mActiveServer;
    @Nullable private volatile ServerProcess mActiveProcess;
    @Nullable private Future<?> mListenerFuture;
    @Nullable private String mActiveRootUri;
    private boolean mSupportsWorkspaceFolderChanges;
    private volatile boolean mSupportsCompletion = true;
    @NonNull private volatile Set<Character> mCompletionTriggers = DEFAULT_COMPLETION_TRIGGERS;
    @Nullable private String mOpenDocUri;
    @Nullable private String mOpenDocContent;
    private int mOpenDocVersion;

    private LanguageServerManager() {}

    public static synchronized LanguageServerManager getInstance() {
        if (sInstance == null) {
            sInstance = new LanguageServerManager();
        }
        return sInstance;
    }

    /** Initializes the manager with the application context and registers it as a {@link CodeOutlineProvider}. */
    public void init(@NonNull Context context) {
        mAppContext = context.getApplicationContext();
        CodeOutlineRegistry.register(this);
    }

    /** Package-private test seam for injecting an in-memory LSP4J backend and clearing state. */
    void resetForTesting(@NonNull Context context, @NonNull Backend backend) {
        shutdown();
        mAppContext = context.getApplicationContext();
        mBackend = backend;
        mBinaryAvailabilityCache.clear();
        mInstallingSpecIds.clear();
        mDiagnosticsByHostPath.clear();
        mOutlineRequestSeq.set(0);
        updateStatus(ServerState.IDLE, null, null);
    }

    @NonNull
    public StatusSnapshot getStatus() {
        return mStatus;
    }

    public void addStatusListener(@NonNull StatusListener listener) {
        if (!mStatusListeners.contains(listener)) {
            mStatusListeners.add(listener);
        }
    }

    public void removeStatusListener(@NonNull StatusListener listener) {
        mStatusListeners.remove(listener);
    }

    public void addDiagnosticsListener(@NonNull DiagnosticsListener listener) {
        if (!mDiagnosticsListeners.contains(listener)) {
            mDiagnosticsListeners.add(listener);
        }
    }

    public void removeDiagnosticsListener(@NonNull DiagnosticsListener listener) {
        mDiagnosticsListeners.remove(listener);
    }

    @NonNull
    public List<Diagnostic> getDiagnosticsForFile(@Nullable String filePath) {
        Context ctx = mAppContext;
        if (ctx == null || filePath == null || filePath.isEmpty()) {
            return Collections.emptyList();
        }
        List<Diagnostic> cached = mDiagnosticsByHostPath.get(ProotProcessManager.toHostPath(ctx, filePath));
        return cached != null ? cached : Collections.emptyList();
    }

    public boolean isCompletionTriggerChar(char ch) {
        return mCompletionTriggers.contains(ch);
    }

    // --- CodeOutlineProvider ---

    @Override
    public boolean supports(@Nullable String filePath) {
        return LanguageServerSpec.forFilePath(filePath) != null;
    }

    @Override
    public void loadOutline(@NonNull String filePath,
                            @NonNull String content,
                            @NonNull Callback callback) {
        LanguageServerSpec spec = LanguageServerSpec.forFilePath(filePath);
        Context ctx = mAppContext;
        if (spec == null || ctx == null) {
            callback.onOutlineLoaded(Collections.emptyList());
            return;
        }

        final int seq = mOutlineRequestSeq.incrementAndGet();
        ProotProcessManager.ensureForegroundService(ctx);
        ProotProcessManager.getInstance().runInLane(LSP_LANE_KEY, () -> {
            if (seq != mOutlineRequestSeq.get()) {
                return; // Superseded by a newer outline request while queued.
            }
            if (!mBackend.isEnvironmentReady(ctx)) {
                updateStatus(ServerState.IDLE, spec, "Debian environment not ready");
                callback.onOutlineLoaded(Collections.emptyList());
                return;
            }

            boolean available = Boolean.TRUE.equals(mBinaryAvailabilityCache.get(spec.id));
            if (!available) {
                available = mBackend.isBinaryAvailable(ctx, spec);
                if (available) {
                    mBinaryAvailabilityCache.put(spec.id, true);
                }
            }
            if (!available) {
                if (mInstallingSpecIds.contains(spec.id)) {
                    updateStatus(ServerState.INSTALLING, spec, "Installing " + spec.displayName + "…");
                } else {
                    updateStatus(ServerState.NOT_INSTALLED, spec, spec.displayName + " is not installed");
                }
                callback.onOutlineLoaded(Collections.emptyList());
                return;
            }

            // Infer lightweight project root bounded at debian-fs/home/dev so we never index the whole rootfs.
            String hostPath = ProotProcessManager.toHostPath(ctx, filePath);
            File parent = new File(hostPath).getParentFile();
            String rootHostDir;
            if (parent == null) {
                rootHostDir = ProotProcessManager.toHostPath(ctx, "/home/dev");
            } else {
                rootHostDir = parent.getAbsolutePath();
                if (spec.projectMarkers.length > 0) {
                    String stopBoundary = new File(ProotProcessManager.getDebianRoot(ctx), "home/dev").getAbsolutePath();
                    File cursor = parent;
                    outer:
                    for (int depth = 0; depth <= MAX_MARKER_WALK_DEPTH && cursor != null; depth++) {
                        for (String marker : spec.projectMarkers) {
                            if (new File(cursor, marker).exists()) {
                                rootHostDir = cursor.getAbsolutePath();
                                break outer;
                            }
                        }
                        if (cursor.getAbsolutePath().equals(stopBoundary)) {
                            break;
                        }
                        cursor = cursor.getParentFile();
                    }
                }
            }
            String rootGuestCwd = ProotProcessManager.toGuestPath(ctx, rootHostDir);
            String rootUri = ProotProcessManager.toGuestFileUri(ctx, rootHostDir);
            String rawRootName = new File(rootGuestCwd).getName();
            String rootName = rawRootName.isEmpty() ? "workspace" : rawRootName;
            ProcessLogChannel channel = LogViewerService.getInstance().getOrCreateChannel(LSP_LOG_LABEL, LSP_LOG_DESCRIPTION);

            // Start or reuse the strictly single active language server process.
            LanguageServerSpec currentSpec = mActiveSpec;
            ServerProcess runningProc = mActiveProcess;
            boolean sameServer = currentSpec != null && currentSpec.id.equals(spec.id)
                    && runningProc != null && runningProc.isRunning()
                    && mActiveServer != null;
            if (sameServer && (rootUri.equals(mActiveRootUri) || mSupportsWorkspaceFolderChanges)) {
                updateStatus(ServerState.READY, spec, null);
            } else {
                stopActiveServerOnLane();
                updateStatus(ServerState.STARTING, spec, "Starting " + spec.displayName + "…");

                ServerProcess proc;
                try {
                    proc = mBackend.start(ctx, spec, rootGuestCwd, channel);
                } catch (Throwable t) {
                    channel.event("Failed to launch " + spec.binaryName, t);
                    updateStatus(ServerState.ERROR, spec, "Failed to start " + spec.displayName);
                    callback.onOutlineLoaded(Collections.emptyList());
                    return;
                }

                LanguageClient client = new LanguageClient() {
                    @Override public void telemetryEvent(Object object) {}
                    @Override public void publishDiagnostics(PublishDiagnosticsParams params) {
                        if (params == null || params.getUri() == null) return;
                        String diagHostPath = ProotProcessManager.fromGuestFileUri(ctx, params.getUri());
                        if (diagHostPath == null || diagHostPath.isEmpty()) return;
                        List<Diagnostic> list = params.getDiagnostics() != null
                                ? Collections.unmodifiableList(new ArrayList<>(params.getDiagnostics()))
                                : Collections.emptyList();
                        if (list.isEmpty()) {
                            mDiagnosticsByHostPath.remove(diagHostPath);
                        } else {
                            mDiagnosticsByHostPath.put(diagHostPath, list);
                            Diagnostic first = list.get(0);
                            String firstMsg = (first != null && first.getMessage() != null)
                                    ? (first.getMessage().isLeft() ? first.getMessage().getLeft()
                                    : (first.getMessage().getRight() != null ? first.getMessage().getRight().getValue() : ""))
                                    : "";
                            channel.event("Diagnostics (" + list.size() + ") for " + new File(diagHostPath).getName()
                                    + (firstMsg != null && !firstMsg.isEmpty() ? ": " + firstMsg.trim() : ""));
                        }
                        notifyDiagnostics(diagHostPath, list);
                    }
                    @Override public void showMessage(MessageParams params) {
                        if (params != null && params.getMessage() != null) {
                            channel.event("[" + spec.binaryName + "] " + params.getMessage());
                        }
                    }
                    @Override public CompletableFuture<MessageActionItem> showMessageRequest(ShowMessageRequestParams params) {
                        if (params != null && params.getMessage() != null) {
                            channel.event("[" + spec.binaryName + "] " + params.getMessage());
                        }
                        return CompletableFuture.completedFuture(null);
                    }
                    @Override public void logMessage(MessageParams params) {
                        if (params != null && params.getMessage() != null) {
                            channel.event("[" + spec.binaryName + "] " + params.getMessage());
                        }
                    }
                    @Override public CompletableFuture<List<Object>> configuration(ConfigurationParams params) {
                        int count = (params != null && params.getItems() != null) ? params.getItems().size() : 0;
                        return CompletableFuture.completedFuture(Collections.nCopies(count, Collections.emptyMap()));
                    }
                    @Override public CompletableFuture<Void> registerCapability(RegistrationParams params) {
                        return CompletableFuture.completedFuture(null);
                    }
                    @Override public CompletableFuture<Void> unregisterCapability(UnregistrationParams params) {
                        return CompletableFuture.completedFuture(null);
                    }
                    @Override public CompletableFuture<Void> createProgress(WorkDoneProgressCreateParams params) {
                        return CompletableFuture.completedFuture(null);
                    }
                    @Override public void notifyProgress(ProgressParams params) {}
                    @Override public CompletableFuture<List<WorkspaceFolder>> workspaceFolders() {
                        String uri = mActiveRootUri;
                        if (uri == null) return CompletableFuture.completedFuture(Collections.emptyList());
                        String hp = ProotProcessManager.fromGuestFileUri(ctx, uri);
                        String name = hp != null ? new File(hp).getName() : "";
                        return CompletableFuture.completedFuture(Collections.singletonList(
                                new WorkspaceFolder(uri, name.isEmpty() ? "workspace" : name)));
                    }
                };

                Launcher<LanguageServer> launcher = LSPLauncher.createClientLauncher(
                        client, proc.getInputStream(), proc.getOutputStream(), mLspIoExecutor, Function.identity());
                Future<?> listenerFuture = launcher.startListening();
                LanguageServer startedServer = launcher.getRemoteProxy();

                try {
                    InitializeParams initParams = new InitializeParams();
                    initParams.setProcessId(null); // Avoid cross-namespace Android PID checks inside proot.
                    initParams.setClientInfo(new ClientInfo("VibeStudio IDE", "1.0"));
                    initParams.setRootUri(rootUri);
                    initParams.setWorkspaceFolders(Collections.singletonList(new WorkspaceFolder(rootUri, rootName)));
                    if (spec.initializationOptionsJson != null) {
                        initParams.setInitializationOptions(mGson.fromJson(spec.initializationOptionsJson, Object.class));
                    }

                    DocumentSymbolCapabilities docSymCaps = new DocumentSymbolCapabilities();
                    docSymCaps.setHierarchicalDocumentSymbolSupport(true);
                    docSymCaps.setSymbolKind(new SymbolKindCapabilities(Arrays.asList(org.eclipse.lsp4j.SymbolKind.values())));

                    TextDocumentClientCapabilities textDocCaps = new TextDocumentClientCapabilities();
                    textDocCaps.setSynchronization(new SynchronizationCapabilities(false, false, true));
                    textDocCaps.setDocumentSymbol(docSymCaps);
                    textDocCaps.setPublishDiagnostics(new PublishDiagnosticsCapabilities(true));
                    textDocCaps.setCompletion(new CompletionCapabilities(new CompletionItemCapabilities(false)));

                    WorkspaceClientCapabilities workspaceCaps = new WorkspaceClientCapabilities();
                    workspaceCaps.setWorkspaceFolders(true);
                    workspaceCaps.setConfiguration(true);

                    ClientCapabilities caps = new ClientCapabilities();
                    caps.setTextDocument(textDocCaps);
                    caps.setWorkspace(workspaceCaps);
                    initParams.setCapabilities(caps);

                    InitializeResult initResult = startedServer.initialize(initParams)
                            .get(INITIALIZE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    startedServer.initialized(new InitializedParams());

                    boolean wsChangeSupported = false;
                    ServerCapabilities serverCaps = initResult != null ? initResult.getCapabilities() : null;
                    WorkspaceServerCapabilities wsCaps = serverCaps != null ? serverCaps.getWorkspace() : null;
                    WorkspaceFoldersOptions wsOpts = wsCaps != null ? wsCaps.getWorkspaceFolders() : null;
                    if (wsOpts != null && Boolean.TRUE.equals(wsOpts.getSupported()) && wsOpts.getChangeNotifications() != null) {
                        Either<String, Boolean> ch = wsOpts.getChangeNotifications();
                        wsChangeSupported = ch.isLeft() ? (ch.getLeft() != null && !ch.getLeft().isEmpty())
                                : Boolean.TRUE.equals(ch.getRight());
                    }

                    CompletionOptions compOpts = serverCaps != null ? serverCaps.getCompletionProvider() : null;
                    boolean completionSupported = serverCaps == null || compOpts != null;
                    Set<Character> triggers = DEFAULT_COMPLETION_TRIGGERS;
                    if (compOpts != null && compOpts.getTriggerCharacters() != null && !compOpts.getTriggerCharacters().isEmpty()) {
                        Set<Character> merged = new HashSet<>(DEFAULT_COMPLETION_TRIGGERS);
                        for (String s : compOpts.getTriggerCharacters()) {
                            if (s != null && s.length() == 1) {
                                merged.add(s.charAt(0));
                            }
                        }
                        triggers = Collections.unmodifiableSet(merged);
                    }

                    mActiveSpec = spec;
                    mActiveServer = startedServer;
                    mActiveProcess = proc;
                    mListenerFuture = listenerFuture;
                    mActiveRootUri = rootUri;
                    mSupportsWorkspaceFolderChanges = wsChangeSupported;
                    mSupportsCompletion = completionSupported;
                    mCompletionTriggers = triggers;
                    mOpenDocUri = null;
                    mOpenDocContent = null;
                    mOpenDocVersion = 0;

                    channel.event("Initialized " + spec.displayName + " (root=" + rootGuestCwd + ")");
                    updateStatus(ServerState.READY, spec, null);
                } catch (Throwable t) {
                    channel.event("Failed to initialize " + spec.binaryName + ": " + t.getMessage());
                    listenerFuture.cancel(true);
                    proc.stop(PROCESS_STOP_GRACE_MS);
                    updateStatus(ServerState.ERROR, spec, "Failed to initialize " + spec.displayName);
                    callback.onOutlineLoaded(Collections.emptyList());
                    return;
                }
            }

            LanguageServer server = mActiveServer;
            if (server == null) {
                callback.onOutlineLoaded(Collections.emptyList());
                return;
            }

            // Cross-repo switch with the same language server: update workspace folders in-place without restarting.
            if (mSupportsWorkspaceFolderChanges && mActiveRootUri != null && !mActiveRootUri.equals(rootUri)) {
                try {
                    String oldPath = ProotProcessManager.fromGuestFileUri(ctx, mActiveRootUri);
                    String oldName = oldPath != null ? new File(oldPath).getName() : "";
                    WorkspaceFoldersChangeEvent event = new WorkspaceFoldersChangeEvent(
                            Collections.singletonList(new WorkspaceFolder(rootUri, rootName)),
                            Collections.singletonList(new WorkspaceFolder(mActiveRootUri, oldName.isEmpty() ? "workspace" : oldName)));
                    server.getWorkspaceService().didChangeWorkspaceFolders(new DidChangeWorkspaceFoldersParams(event));
                    mActiveRootUri = rootUri;
                } catch (Throwable t) {
                    channel.event("didChangeWorkspaceFolders failed: " + t.getMessage());
                }
            }

            // Visible-file-only sync + documentSymbol query.
            try {
                String syncedUri = syncOpenDocumentOnLane(ctx, spec, filePath, content, server);
                List<Either<SymbolInformation, DocumentSymbol>> rawSymbols = server
                        .getTextDocumentService()
                        .documentSymbol(new DocumentSymbolParams(new TextDocumentIdentifier(syncedUri)))
                        .get(SYMBOL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                List<Symbol> symbols = new ArrayList<>();
                if (rawSymbols != null) {
                    for (Either<SymbolInformation, DocumentSymbol> entry : rawSymbols) {
                        if (entry == null) continue;
                        if (entry.isRight() && entry.getRight() != null) {
                            appendDocumentSymbol(entry.getRight(), null, symbols);
                        } else if (entry.isLeft() && entry.getLeft() != null) {
                            SymbolInformation info = entry.getLeft();
                            if (info.getName() == null || info.getName().isEmpty()) continue;
                            Position pos = (info.getLocation() != null && info.getLocation().getRange() != null)
                                    ? info.getLocation().getRange().getStart() : null;
                            symbols.add(new Symbol(info.getName(), mapSymbolKind(info.getKind()),
                                    pos != null ? pos.getLine() : 0, pos != null ? pos.getCharacter() : 0,
                                    null, info.getContainerName()));
                        }
                    }
                }
                callback.onOutlineLoaded(symbols);
            } catch (Throwable t) {
                channel.event("documentSymbol failed for " + spec.binaryName + ": " + t.getMessage());
                ServerProcess proc = mActiveProcess;
                if (proc == null || !proc.isRunning()) {
                    stopActiveServerOnLane();
                    updateStatus(ServerState.ERROR, spec, "Language server exited unexpectedly");
                }
                callback.onOutlineLoaded(Collections.emptyList());
            }
        });
    }

    /** Sends {@code textDocument/didSave} if {@code filePath} is the currently open document. */
    public void notifyDocumentSaved(@NonNull String filePath, @NonNull String content) {
        Context ctx = mAppContext;
        LanguageServerSpec spec = LanguageServerSpec.forFilePath(filePath);
        if (ctx == null || spec == null) return;
        String docUri = ProotProcessManager.toGuestFileUri(ctx, filePath);
        ProotProcessManager.getInstance().runInLane(LSP_LANE_KEY, () -> {
            LanguageServer server = mActiveServer;
            ServerProcess proc = mActiveProcess;
            LanguageServerSpec activeSpec = mActiveSpec;
            if (server != null && proc != null && proc.isRunning()
                    && activeSpec != null && activeSpec.id.equals(spec.id)
                    && docUri.equals(mOpenDocUri)) {
                try {
                    syncOpenDocumentOnLane(ctx, spec, filePath, content, server);
                    DidSaveTextDocumentParams params = new DidSaveTextDocumentParams(
                            new TextDocumentIdentifier(docUri), content);
                    server.getTextDocumentService().didSave(params);
                } catch (Throwable t) {
                    LogViewerService.getInstance().getOrCreateChannel(LSP_LOG_LABEL, LSP_LOG_DESCRIPTION)
                            .event("didSave failed: " + t.getMessage());
                }
            }
        });
    }

    /**
     * Queries {@code textDocument/completion} synchronously (with a short deadline) when the
     * matching language server is already running. Never blocks typing to spawn or install a
     * server; returns an empty list so the editor falls back to local identifier completion.
     */
    @NonNull
    public List<CompletionItem> completeSync(@NonNull String filePath,
                                             @NonNull String content,
                                             int line,
                                             int column) {
        Context ctx = mAppContext;
        LanguageServerSpec spec = LanguageServerSpec.forFilePath(filePath);
        LanguageServerSpec activeSpec = mActiveSpec;
        ServerProcess activeProc = mActiveProcess;
        if (ctx == null || spec == null || !mSupportsCompletion
                || activeSpec == null || !activeSpec.id.equals(spec.id)
                || activeProc == null || !activeProc.isRunning()
                || mActiveServer == null) {
            return Collections.emptyList();
        }
        try {
            List<CompletionItem> result = ProotProcessManager.getInstance().runInLaneSync(LSP_LANE_KEY, () -> {
                LanguageServer server = mActiveServer;
                LanguageServerSpec currentSpec = mActiveSpec;
                if (server == null || currentSpec == null || !currentSpec.id.equals(spec.id)
                        || mActiveProcess == null || !mActiveProcess.isRunning()) {
                    return Collections.emptyList();
                }
                String docUri = syncOpenDocumentOnLane(ctx, spec, filePath, content, server);
                Either<List<CompletionItem>, CompletionList> raw = server
                        .getTextDocumentService()
                        .completion(new CompletionParams(new TextDocumentIdentifier(docUri), new Position(line, column)))
                        .get(COMPLETION_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (raw == null) {
                    return Collections.emptyList();
                }
                List<CompletionItem> items = raw.isLeft()
                        ? raw.getLeft()
                        : (raw.getRight() != null ? raw.getRight().getItems() : null);
                return items != null ? items : Collections.emptyList();
            });
            return result != null ? result : Collections.emptyList();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return Collections.emptyList();
        } catch (Throwable t) {
            LogViewerService.getInstance().getOrCreateChannel(LSP_LOG_LABEL, LSP_LOG_DESCRIPTION)
                    .event("completion failed for " + spec.binaryName + ": " + t.getMessage());
            return Collections.emptyList();
        }
    }

    /** Sends {@code textDocument/didClose} if {@code filePath} is the currently open document. */
    public void notifyDocumentClosed(@NonNull String filePath) {
        Context ctx = mAppContext;
        if (ctx == null) return;
        String docUri = ProotProcessManager.toGuestFileUri(ctx, filePath);
        ProotProcessManager.getInstance().runInLane(LSP_LANE_KEY, () -> {
            if (mActiveServer != null && mActiveProcess != null && mActiveProcess.isRunning()
                    && docUri.equals(mOpenDocUri)) {
                closeOpenDocumentOnLane();
            }
        });
    }

    /** Installs an on-demand language server inside Debian and invalidates its availability cache. */
    public void installServer(@NonNull LanguageServerSpec spec, @Nullable InstallCallback callback) {
        Context ctx = mAppContext;
        if (ctx == null || spec.installCommand == null || spec.installCommand.isEmpty()) {
            if (callback != null) {
                mMainHandler.post(() -> callback.onCompleted(false, "No automated install command for " + spec.displayName));
            }
            return;
        }
        if (!mInstallingSpecIds.add(spec.id)) {
            if (callback != null) {
                mMainHandler.post(() -> callback.onCompleted(false, "Already installing " + spec.displayName));
            }
            return;
        }
        ProotProcessManager.ensureForegroundService(ctx);
        ProotProcessManager.getInstance().runInLane(INSTALL_LANE_KEY, () -> {
            boolean ok;
            String msg = "Installation failed";
            try {
                ProcessLogChannel channel = LogViewerService.getInstance().getOrCreateChannel(LSP_LOG_LABEL, LSP_LOG_DESCRIPTION);
                updateStatus(ServerState.INSTALLING, spec, "Installing " + spec.displayName + "…");
                channel.event("Installing " + spec.displayName + " (" + spec.binaryName + ")");
                ProotProcessManager.CommandResult result = mBackend.install(ctx, spec, channel);
                mBinaryAvailabilityCache.remove(spec.id);
                mBackend.clearProbeCache(spec.id);
                ok = result != null && result.isSuccess();
                if (ok) {
                    mBinaryAvailabilityCache.put(spec.id, true);
                    msg = "Installed " + spec.displayName;
                    updateStatus(ServerState.IDLE, spec, msg);
                } else {
                    if (result != null && !result.getCombinedOutput().isEmpty()) {
                        msg = result.getCombinedOutput();
                    }
                    updateStatus(ServerState.NOT_INSTALLED, spec, msg);
                }
            } finally {
                mInstallingSpecIds.remove(spec.id);
            }
            if (callback != null) {
                final boolean finalOk = ok;
                final String finalMsg = msg;
                mMainHandler.post(() -> callback.onCompleted(finalOk, finalMsg));
            }
        });
    }

    /** Synchronously shuts down the active language server on the lifecycle lane. */
    public void shutdown() {
        try {
            ProotProcessManager.getInstance().runInLaneSync(LSP_LANE_KEY, () -> {
                stopActiveServerOnLane();
                updateStatus(ServerState.IDLE, null, null);
                return null;
            });
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LogViewerService.getInstance().w(TAG, "Error during LSP shutdown: " + e.getMessage());
        }
    }

    // --- Internal Lane Helpers ---

    @NonNull
    private String syncOpenDocumentOnLane(@NonNull Context ctx,
                                          @NonNull LanguageServerSpec spec,
                                          @NonNull String filePath,
                                          @NonNull String content,
                                          @NonNull LanguageServer server) {
        String docUri = ProotProcessManager.toGuestFileUri(ctx, filePath);
        String languageId = spec.languageIdForFile(filePath);
        if (languageId == null) languageId = spec.id;
        if (mOpenDocUri != null && !mOpenDocUri.equals(docUri)) {
            closeOpenDocumentOnLane();
        }
        if (mOpenDocUri == null) {
            mOpenDocUri = docUri;
            mOpenDocVersion = 1;
            mOpenDocContent = content;
            server.getTextDocumentService().didOpen(
                    new DidOpenTextDocumentParams(new TextDocumentItem(docUri, languageId, mOpenDocVersion, content)));
        } else if (!content.equals(mOpenDocContent)) {
            mOpenDocVersion++;
            mOpenDocContent = content;
            server.getTextDocumentService().didChange(new DidChangeTextDocumentParams(
                    new VersionedTextDocumentIdentifier(docUri, mOpenDocVersion),
                    Collections.singletonList(new TextDocumentContentChangeEvent(content))));
        }
        return docUri;
    }

    private void closeOpenDocumentOnLane() {
        LanguageServer server = mActiveServer;
        String closingUri = mOpenDocUri;
        if (server != null && closingUri != null) {
            try {
                server.getTextDocumentService().didClose(
                        new DidCloseTextDocumentParams(new TextDocumentIdentifier(closingUri)));
            } catch (Throwable ignored) {}
        }
        if (closingUri != null && mAppContext != null) {
            String hostPath = ProotProcessManager.fromGuestFileUri(mAppContext, closingUri);
            if (hostPath != null && mDiagnosticsByHostPath.remove(hostPath) != null) {
                notifyDiagnostics(hostPath, Collections.emptyList());
            }
        }
        mOpenDocUri = null;
        mOpenDocContent = null;
        mOpenDocVersion = 0;
    }

    private void stopActiveServerOnLane() {
        closeOpenDocumentOnLane();
        if (!mDiagnosticsByHostPath.isEmpty()) {
            List<String> stalePaths = new ArrayList<>(mDiagnosticsByHostPath.keySet());
            mDiagnosticsByHostPath.clear();
            for (String path : stalePaths) {
                notifyDiagnostics(path, Collections.emptyList());
            }
        }
        LanguageServer server = mActiveServer;
        ServerProcess proc = mActiveProcess;
        if (server != null && proc != null && proc.isRunning()) {
            try {
                server.shutdown().get(SHUTDOWN_RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {}
            try {
                server.exit();
            } catch (Throwable ignored) {}
        }
        if (mListenerFuture != null) {
            mListenerFuture.cancel(true);
            mListenerFuture = null;
        }
        if (proc != null) {
            proc.stop(PROCESS_STOP_GRACE_MS);
            mActiveProcess = null;
        }
        mActiveServer = null;
        mActiveSpec = null;
        mActiveRootUri = null;
        mSupportsWorkspaceFolderChanges = false;
        mSupportsCompletion = true;
        mCompletionTriggers = DEFAULT_COMPLETION_TRIGGERS;
    }

    private static void appendDocumentSymbol(@NonNull DocumentSymbol sym,
                                             @Nullable String containerName,
                                             @NonNull List<Symbol> out) {
        String name = sym.getName();
        if (name != null && !name.isEmpty()) {
            Range targetRange = sym.getSelectionRange() != null ? sym.getSelectionRange() : sym.getRange();
            Position pos = targetRange != null ? targetRange.getStart() : null;
            out.add(new Symbol(name, mapSymbolKind(sym.getKind()),
                    pos != null ? pos.getLine() : 0, pos != null ? pos.getCharacter() : 0,
                    sym.getDetail(), containerName));
        }
        List<DocumentSymbol> children = sym.getChildren();
        if (children != null) {
            for (DocumentSymbol child : children) {
                if (child != null) {
                    appendDocumentSymbol(child, name, out);
                }
            }
        }
    }

    @NonNull
    private static SymbolKind mapSymbolKind(@Nullable org.eclipse.lsp4j.SymbolKind kind) {
        if (kind == null) return SymbolKind.OTHER;
        switch (kind) {
            case Constructor: return SymbolKind.METHOD;
            case EnumMember:
            case Variable: return SymbolKind.FIELD;
            case Package:
            case File: return SymbolKind.MODULE;
            case Object:
            case Array: return SymbolKind.KEY;
            default:
                try {
                    return SymbolKind.valueOf(kind.name().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ignored) {
                    return SymbolKind.OTHER;
                }
        }
    }

    private void notifyDiagnostics(@NonNull String hostPath, @NonNull List<Diagnostic> diagnostics) {
        for (DiagnosticsListener listener : mDiagnosticsListeners) {
            mMainHandler.post(() -> listener.onDiagnosticsUpdated(hostPath, diagnostics));
        }
    }

    private void updateStatus(@NonNull ServerState state,
                              @Nullable LanguageServerSpec spec,
                              @Nullable String message) {
        StatusSnapshot snapshot = new StatusSnapshot(state, spec, message);
        mStatus = snapshot;
        for (StatusListener listener : mStatusListeners) {
            mMainHandler.post(() -> listener.onStatusChanged(snapshot));
        }
    }
}
