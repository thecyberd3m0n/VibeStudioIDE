package com.vibestudio.app.lsp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;

import com.vibestudio.app.R;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.editor.CodeOutlineProvider;
import com.vibestudio.app.editor.CodeOutlineRegistry;
import com.vibestudio.app.editor.TextMateManager;
import com.vibestudio.app.fragments.EditorFragment;
import com.vibestudio.app.logging.ProcessLogChannel;
import com.vibestudio.app.proot.ProotProcessManager;
import com.vibestudio.app.service.TerminalService;

import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionOptions;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.DidChangeTextDocumentParams;
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TextDocumentSyncKind;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceFoldersOptions;
import org.eclipse.lsp4j.WorkspaceServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.eclipse.lsp4j.services.WorkspaceService;

import io.github.rosemoe.sora.lang.Language;
import io.github.rosemoe.sora.lang.completion.CompletionPublisher;
import io.github.rosemoe.sora.lang.completion.SimpleCompletionItem;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.Content;
import io.github.rosemoe.sora.text.ContentReference;
import io.github.rosemoe.sora.widget.CodeEditor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class LanguageServerManagerTest {

    private Context mContext;
    private File mDebRoot;
    private ExecutorService mServerExecutor;
    private InMemoryLspBackend mBackend;
    private LanguageServerManager mManager;

    @Before
    public void setUp() {
        mContext = ApplicationProvider.getApplicationContext();
        mDebRoot = ProotProcessManager.getDebianRoot(mContext);
        mServerExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "FakeLspServer");
            t.setDaemon(true);
            return t;
        });
        mBackend = new InMemoryLspBackend(mServerExecutor);
        mManager = LanguageServerManager.getInstance();
        mManager.resetForTesting(mContext, mBackend);
    }

    @After
    public void tearDown() {
        CodeOutlineRegistry.clear();
        mManager.shutdown();
        mServerExecutor.shutdownNow();
    }

    @Test
    public void specRegistryMatchesExtensionsAndExactFilenames() {
        assertEquals("python", LanguageServerSpec.forFilePath("/home/dev/app.py").id);
        assertEquals("python", LanguageServerSpec.forFilePath("/home/dev/app.py").languageIdForFile("app.py"));
        assertEquals("typescript", LanguageServerSpec.forFilePath("/home/dev/index.tsx").id);
        assertEquals("typescriptreact", LanguageServerSpec.forFilePath("/home/dev/index.tsx").languageIdForFile("index.tsx"));
        assertEquals("javascript", LanguageServerSpec.forFilePath("/home/dev/main.mjs").languageIdForFile("main.mjs"));
        assertEquals("html", LanguageServerSpec.forFilePath("/home/dev/index.html").id);
        assertEquals("css", LanguageServerSpec.forFilePath("/home/dev/style.scss").id);
        assertEquals("scss", LanguageServerSpec.forFilePath("/home/dev/style.scss").languageIdForFile("style.scss"));
        assertEquals("json", LanguageServerSpec.forFilePath("/home/dev/.eslintrc").id);
        assertEquals("c-cpp", LanguageServerSpec.forFilePath("/home/dev/main.cpp").id);
        assertEquals("bash", LanguageServerSpec.forFilePath("/home/dev/.bashrc").id);
        assertEquals("go", LanguageServerSpec.forFilePath("/home/dev/main.go").id);
        assertEquals("rust", LanguageServerSpec.forFilePath("/home/dev/lib.rs").id);
        assertNull("Rust uses manual-install UI until rustup is bundled",
                LanguageServerSpec.forFilePath("/home/dev/lib.rs").installCommand);
        assertNull(LanguageServerSpec.forFilePath("/home/dev/notes.txt"));
        assertNull(LanguageServerSpec.forFilePath(null));

        TextMateManager tm = TextMateManager.getInstance();
        assertEquals("source.python", tm.getScopeForFile("/home/dev/types.pyi"));
        assertEquals("source.cpp", tm.getScopeForFile("/home/dev/header.hxx"));
        assertEquals("source.css", tm.getScopeForFile("/home/dev/theme.less"));
    }

    @Test
    public void projectRootResolutionFindsNearestMarkerBoundedAtHomeDev() throws Exception {
        mBackend.availableIds.add("python");
        File repoA = new File(mDebRoot, "home/dev/repoA");
        File nestedDir = new File(repoA, "src/pkg");
        assertTrue(nestedDir.mkdirs() || nestedDir.isDirectory());
        assertTrue(new File(repoA, "pyproject.toml").createNewFile() || new File(repoA, "pyproject.toml").exists());

        String nestedFile = new File(nestedDir, "calc.py").getAbsolutePath();
        loadOutlineSync(nestedFile, "x = 1\n");
        FakeServerInstance pyServer = mBackend.lastServerFor("python");
        assertNotNull(pyServer);
        assertEquals("file:///home/dev/repoA", pyServer.initializedRootUri);

        // File without markers falls back to its immediate parent directory.
        mManager.shutdown();
        File standaloneDir = new File(mDebRoot, "home/dev/scratch/sub");
        assertTrue(standaloneDir.mkdirs() || standaloneDir.isDirectory());
        String scratchFile = new File(standaloneDir, "quick.py").getAbsolutePath();
        loadOutlineSync(scratchFile, "y = 2\n");
        pyServer = mBackend.lastServerFor("python");
        assertNotNull(pyServer);
        assertEquals("file:///home/dev/scratch/sub", pyServer.initializedRootUri);
    }

    @Test
    public void singleProcessLifecycleDocumentSyncAndSymbolFlattening() throws Exception {
        mBackend.availableIds.add("python");
        File pyFile = new File(mDebRoot, "home/dev/proj/calc.py");
        assertTrue(pyFile.getParentFile().mkdirs() || pyFile.getParentFile().isDirectory());

        DocumentSymbol addMethod = new DocumentSymbol(
                "add", SymbolKind.Method,
                new Range(new Position(2, 4), new Position(3, 18)),
                new Range(new Position(2, 8), new Position(2, 11)),
                "(self, a, b)");
        DocumentSymbol calcClass = new DocumentSymbol(
                "Calculator", SymbolKind.Class,
                new Range(new Position(0, 0), new Position(5, 0)),
                new Range(new Position(0, 6), new Position(0, 16)),
                null, Collections.singletonList(addMethod));
        mBackend.symbolsBySpecId.put("python", Collections.singletonList(Either.forRight(calcClass)));

        List<CodeOutlineProvider.Symbol> first = loadOutlineSync(pyFile.getAbsolutePath(), "class Calculator:\n  def add(self, a, b): return a+b\n");
        assertEquals(2, first.size());
        assertEquals("Calculator", first.get(0).name);
        assertEquals(CodeOutlineProvider.SymbolKind.CLASS, first.get(0).kind);
        assertEquals(0, first.get(0).line);
        assertEquals(6, first.get(0).column);
        assertNull(first.get(0).containerName);

        assertEquals("add", first.get(1).name);
        assertEquals(CodeOutlineProvider.SymbolKind.METHOD, first.get(1).kind);
        assertEquals(2, first.get(1).line);
        assertEquals(8, first.get(1).column);
        assertEquals("Calculator", first.get(1).containerName);
        assertEquals("(self, a, b)", first.get(1).detail);

        FakeServerInstance pyServer = mBackend.lastServerFor("python");
        assertNotNull(pyServer);
        assertEquals(1, pyServer.didOpenUris.size());
        assertEquals("file:///home/dev/proj/calc.py", pyServer.didOpenUris.get(0));
        assertEquals(0, pyServer.didChangeVersions.size());

        // Edit content -> should send didChange(v2) on the same process without restarting.
        loadOutlineSync(pyFile.getAbsolutePath(), "class Calculator:\n  def add(self, a, b): return a + b\n");
        assertEquals(1, mBackend.startCount.get());
        assertEquals(Collections.singletonList(2), pyServer.didChangeVersions);

        // didSave & didClose notifications arrive on the same server.
        mManager.notifyDocumentSaved(pyFile.getAbsolutePath(), "saved");
        mManager.notifyDocumentClosed(pyFile.getAbsolutePath());
        mManager.shutdown();
        assertEquals(1, pyServer.didSaveCount.get());
        assertEquals(1, pyServer.didCloseUris.size());
        assertTrue(pyServer.shutdownCalled.get());
        assertTrue(pyServer.stopped.get());
    }

    @Test
    public void switchesSingleServerProcessAcrossLanguages() throws Exception {
        mBackend.availableIds.add("python");
        mBackend.availableIds.add("typescript");

        File pyFile = new File(mDebRoot, "home/dev/app/main.py");
        File tsFile = new File(mDebRoot, "home/dev/web/app.ts");
        assertTrue(pyFile.getParentFile().mkdirs() || pyFile.getParentFile().isDirectory());
        assertTrue(tsFile.getParentFile().mkdirs() || tsFile.getParentFile().isDirectory());

        DocumentSymbol pyFn = new DocumentSymbol("run", SymbolKind.Function,
                new Range(new Position(0, 0), new Position(1, 0)),
                new Range(new Position(0, 4), new Position(0, 7)));
        mBackend.symbolsBySpecId.put("python", Collections.singletonList(Either.forRight(pyFn)));

        @SuppressWarnings("deprecation")
        SymbolInformation tsSym = new SymbolInformation("renderApp", SymbolKind.Function,
                new Location("file:///home/dev/web/app.ts", new Range(new Position(4, 0), new Position(10, 1))),
                "AppModule");
        mBackend.symbolsBySpecId.put("typescript", Collections.singletonList(Either.forLeft(tsSym)));

        List<CodeOutlineProvider.Symbol> pyOut = loadOutlineSync(pyFile.getAbsolutePath(), "def run(): pass");
        assertEquals(1, pyOut.size());
        assertEquals("run", pyOut.get(0).name);
        FakeServerInstance pyServer = mBackend.lastServerFor("python");
        assertNotNull(pyServer);
        assertFalse(pyServer.stopped.get());

        // Switching to TypeScript must stop Python BEFORE starting TypeScript (never >1 live server).
        List<CodeOutlineProvider.Symbol> tsOut = loadOutlineSync(tsFile.getAbsolutePath(), "function renderApp() {}");
        assertEquals(1, tsOut.size());
        assertEquals("renderApp", tsOut.get(0).name);
        assertEquals("AppModule", tsOut.get(0).containerName);
        assertEquals(4, tsOut.get(0).line);

        assertTrue("Previous Python server must be shutdown on language switch", pyServer.shutdownCalled.get());
        assertTrue("Previous Python server process must be stopped", pyServer.stopped.get());
        assertEquals("At most one LSP process may ever run concurrently", 1, mBackend.maxConcurrentRunning.get());
        assertEquals("typescript", mManager.getStatus().spec.id);
    }

    @Test
    public void crossRepoSameLanguageReusesServerAndUpdatesWorkspaceFolders() throws Exception {
        mBackend.availableIds.add("python");
        File fileA = new File(mDebRoot, "home/dev/repoA/a.py");
        File fileB = new File(mDebRoot, "home/dev/repoB/b.py");
        assertTrue(fileA.getParentFile().mkdirs() || fileA.getParentFile().isDirectory());
        assertTrue(fileB.getParentFile().mkdirs() || fileB.getParentFile().isDirectory());

        DocumentSymbol sym = new DocumentSymbol("helper", SymbolKind.Function,
                new Range(new Position(0, 0), new Position(1, 0)),
                new Range(new Position(0, 4), new Position(0, 10)));
        mBackend.symbolsBySpecId.put("python", Collections.singletonList(Either.forRight(sym)));

        loadOutlineSync(fileA.getAbsolutePath(), "def helper(): pass");
        loadOutlineSync(fileB.getAbsolutePath(), "def helper(): pass");

        assertEquals("Same-language cross-repo switch must reuse running server", 1, mBackend.startCount.get());
        FakeServerInstance pyServer = mBackend.lastServerFor("python");
        assertNotNull(pyServer);
        assertEquals(1, pyServer.didCloseUris.size());
        assertEquals("file:///home/dev/repoA/a.py", pyServer.didCloseUris.get(0));
        assertEquals(2, pyServer.didOpenUris.size());
        assertEquals("file:///home/dev/repoB/b.py", pyServer.didOpenUris.get(1));
        assertEquals(1, pyServer.workspaceFolderChanges.size());
        assertEquals("file:///home/dev/repoB", pyServer.workspaceFolderChanges.get(0).getAdded().get(0).getUri());
        assertEquals("file:///home/dev/repoA", pyServer.workspaceFolderChanges.get(0).getRemoved().get(0).getUri());
    }

    @Test
    public void missingBinaryReportsNotInstalledAndInstallClearsCache() throws Exception {
        File cFile = new File(mDebRoot, "home/dev/native/main.c");
        assertTrue(cFile.getParentFile().mkdirs() || cFile.getParentFile().isDirectory());

        DocumentSymbol mainFn = new DocumentSymbol("main", SymbolKind.Function,
                new Range(new Position(0, 0), new Position(0, 14)),
                new Range(new Position(0, 4), new Position(0, 8)));
        mBackend.symbolsBySpecId.put("c-cpp", Collections.singletonList(Either.forRight(mainFn)));

        List<CodeOutlineProvider.Symbol> empty = loadOutlineSync(cFile.getAbsolutePath(), "int main() {}");
        assertTrue(empty.isEmpty());
        assertEquals(LanguageServerManager.ServerState.NOT_INSTALLED, mManager.getStatus().state);
        assertEquals("c-cpp", mManager.getStatus().spec.id);

        // Install on demand -> clears cache and enables subsequent outline load.
        LanguageServerSpec cSpec = LanguageServerSpec.forFilePath(cFile.getAbsolutePath());
        assertNotNull(cSpec);
        CountDownLatch installLatch = new CountDownLatch(1);
        AtomicBoolean installOk = new AtomicBoolean(false);
        mManager.installServer(cSpec, (success, msg) -> {
            installOk.set(success);
            installLatch.countDown();
        });
        // Pump main looper while waiting for background install callback posted to main handler.
        long deadline = System.currentTimeMillis() + 5000;
        while (installLatch.getCount() > 0 && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(mContext.getMainLooper()).idle();
            Thread.sleep(10);
        }
        assertTrue("Install callback timed out", installLatch.await(1, TimeUnit.SECONDS));
        assertTrue(installOk.get());

        List<CodeOutlineProvider.Symbol> loaded = loadOutlineSync(cFile.getAbsolutePath(), "int main() {}");
        assertEquals(1, loaded.size());
        assertEquals("main", loaded.get(0).name);
        assertEquals(LanguageServerManager.ServerState.READY, mManager.getStatus().state);
    }

    @Test
    public void editorShowsInstallProposalForUninstalledWebFileAndLoadsOutlineAfterInstall() throws Exception {
        // HTML server is NOT installed (Node is not preinstalled).
        File htmlFile = new File(mDebRoot, "home/dev/site/index.html");
        assertTrue(htmlFile.getParentFile().mkdirs() || htmlFile.getParentFile().isDirectory());
        try (FileWriter fw = new FileWriter(htmlFile)) {
            fw.write("<html><body><h1>Hello</h1></body></html>\n");
        }
        DocumentSymbol h1Sym = new DocumentSymbol("h1", SymbolKind.Field,
                new Range(new Position(0, 12), new Position(0, 26)),
                new Range(new Position(0, 13), new Position(0, 15)));
        mBackend.symbolsBySpecId.put("html", Collections.singletonList(Either.forRight(h1Sym)));

        CodeOutlineRegistry.clear();
        CodeOutlineRegistry.register(mManager);

        EditorFragment fragment = EditorFragment.newInstance(htmlFile.getAbsolutePath());
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "editor")
                .commitNow();

        View root = fragment.getView();
        assertNotNull(root);
        Button actionBtn = root.findViewById(R.id.omni_bar_action);
        EditText input = root.findViewById(R.id.omni_bar_input);
        FrameLayout listContainer = root.findViewById(R.id.omni_dropdown_list_container);

        // Wait for background NOT_INSTALLED status to render onto main looper.
        awaitCondition(() -> actionBtn.getVisibility() == View.VISIBLE);
        assertEquals("Install", actionBtn.getText().toString());
        assertTrue(input.getHint().toString().contains("HTML"));

        // Tapping Install installs the server and automatically reloads HTML outline symbols.
        actionBtn.performClick();
        RecyclerView rv = (RecyclerView) listContainer.getChildAt(0);
        awaitCondition(() -> actionBtn.getVisibility() == View.GONE
                && rv != null && rv.getAdapter() != null && rv.getAdapter().getItemCount() == 1);

        rv.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 1080, 1920);
        TextView title = rv.getChildAt(0).findViewById(R.id.list_card_title);
        assertEquals("h1", title.getText().toString());
    }

    @Test
    public void publishDiagnosticsAppliesRedErrorAndWarningUnderlinesInSoraEditor() throws Exception {
        mBackend.availableIds.add("python");
        File pyFile = new File(mDebRoot, "home/dev/diag_proj/broken.py");
        assertTrue(pyFile.getParentFile().mkdirs() || pyFile.getParentFile().isDirectory());
        try (FileWriter fw = new FileWriter(pyFile)) {
            fw.write("def broken(:\n    x = unknown_var\n");
        }

        // Zero-width EOL syntax error + explicit warning range.
        Diagnostic syntaxErr = new Diagnostic(
                new Range(new Position(0, 12), new Position(0, 12)),
                "invalid syntax",
                DiagnosticSeverity.Error,
                "pyflakes");
        syntaxErr.setCode("E999");

        Diagnostic undefWarn = new Diagnostic(
                new Range(new Position(1, 8), new Position(1, 19)),
                "undefined name 'unknown_var'",
                DiagnosticSeverity.Warning,
                "pyflakes");

        List<Diagnostic> initialDiags = new ArrayList<>();
        initialDiags.add(syntaxErr);
        initialDiags.add(undefWarn);
        mBackend.diagnosticsBySpecId.put("python", initialDiags);

        CodeOutlineRegistry.clear();
        CodeOutlineRegistry.register(mManager);

        EditorFragment fragment = EditorFragment.newInstance(pyFile.getAbsolutePath());
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "editor")
                .commitNow();

        View root = fragment.getView();
        assertNotNull(root);
        CodeEditor editor = root.findViewById(R.id.code_editor);
        assertNotNull(editor);

        awaitCondition(() -> editor.getDiagnostics() != null);
        DiagnosticsContainer container = editor.getDiagnostics();
        assertNotNull(container);
        List<DiagnosticRegion> regions = new ArrayList<>();
        container.queryInRegion(regions, 0, editor.getText().length());
        assertEquals(2, regions.size());

        DiagnosticRegion errRegion = regions.get(0);
        assertEquals(DiagnosticRegion.SEVERITY_ERROR, errRegion.severity);
        assertTrue("Zero-width syntax error must expand to visible span", errRegion.endIndex > errRegion.startIndex);
        assertNotNull(errRegion.detail);
        assertEquals("invalid syntax", errRegion.detail.getBriefMessage().toString());
        assertEquals("pyflakes (E999)", errRegion.detail.getDetailedMessage().toString());

        DiagnosticRegion warnRegion = regions.get(1);
        assertEquals(DiagnosticRegion.SEVERITY_WARNING, warnRegion.severity);
        assertTrue(warnRegion.endIndex > warnRegion.startIndex);
        assertEquals("undefined name 'unknown_var'", warnRegion.detail.getBriefMessage().toString());

        // When LSP publishes empty diagnostics (errors fixed), Sora underlines must clear.
        FakeServerInstance pyServer = mBackend.lastServerFor("python");
        assertNotNull(pyServer);
        pyServer.clientProxy.publishDiagnostics(new PublishDiagnosticsParams(
                ProotProcessManager.toGuestFileUri(mContext, pyFile.getAbsolutePath()),
                Collections.emptyList()));
        awaitCondition(() -> editor.getDiagnostics() == null);
    }

    @Test
    public void lspCompletionQueriesServerAndPublishesFilteredSoraCompletionItems() throws Exception {
        mBackend.availableIds.add("python");
        File pyFile = new File(mDebRoot, "home/dev/comp_proj/calc.py");
        assertTrue(pyFile.getParentFile().mkdirs() || pyFile.getParentFile().isDirectory());

        CompletionItem addItem = new CompletionItem("add");
        addItem.setKind(CompletionItemKind.Method);
        addItem.setDetail("(self, a, b)");
        addItem.setInsertTextFormat(InsertTextFormat.Snippet);
        addItem.setInsertText("add(${1:a}, ${2:b})$0");

        CompletionItem mulItem = new CompletionItem("multiply");
        mulItem.setKind(CompletionItemKind.Method);
        mulItem.setDetail("(self, a, b)");

        CompletionItem plainShellVar = new CompletionItem("echo_arg");
        plainShellVar.setKind(CompletionItemKind.Text);
        plainShellVar.setInsertTextFormat(InsertTextFormat.PlainText);
        plainShellVar.setInsertText("echo $1");

        CompletionItem rangeImportItem = new CompletionItem("sqrt");
        rangeImportItem.setKind(CompletionItemKind.Function);
        rangeImportItem.setTextEdit(Either.forLeft(new TextEdit(
                new Range(new Position(1, 0), new Position(1, 8)), "math.sqrt")));
        rangeImportItem.setAdditionalTextEdits(Collections.singletonList(
                new TextEdit(new Range(new Position(0, 0), new Position(0, 0)), "import math\n")));

        List<CompletionItem> items = new ArrayList<>();
        items.add(addItem);
        items.add(mulItem);
        items.add(plainShellVar);
        items.add(rangeImportItem);
        mBackend.completionsBySpecId.put("python", items);

        // Before server starts, completeSync returns empty immediately (never blocks typing).
        assertTrue(mManager.completeSync(pyFile.getAbsolutePath(), "calc.", 0, 5).isEmpty());

        // Start server via normal outline load.
        loadOutlineSync(pyFile.getAbsolutePath(), "class Calc:\n  def add(self): pass\n");
        assertTrue(mManager.isCompletionTriggerChar('.'));

        // Attach real LspTextMateLanguage via TextMateManager and invoke requireAutoComplete directly.
        CodeEditor editor = new CodeEditor(mContext);
        TextMateManager.getInstance().applyLanguageAndTheme(mContext, editor, pyFile.getAbsolutePath());
        Language lang = editor.getEditorLanguage();

        // Prefix "mu" -> filters to "multiply" with kind badge & detail.
        Content muContent = new Content("calc.mu");
        CompletionPublisher publisher = new CompletionPublisher(
                new android.os.Handler(mContext.getMainLooper()), () -> {}, Language.INTERRUPTION_LEVEL_SLIGHT);
        lang.requireAutoComplete(new ContentReference(muContent), new CharPosition(0, 7), publisher, new Bundle());
        publisher.updateList(true);
        Shadows.shadowOf(mContext.getMainLooper()).idle();
        assertEquals(1, publisher.getItems().size());
        SimpleCompletionItem mulSora = (SimpleCompletionItem) publisher.getItems().get(0);
        assertEquals("multiply", mulSora.label.toString());
        assertEquals("(self, a, b)", mulSora.desc.toString());
        assertEquals(2, mulSora.prefixLength);

        // Prefix "ad" -> Snippet placeholders stripped cleanly and performCompletion commits onto buffer.
        Content adContent = new Content("calc.ad");
        CompletionPublisher addPub = new CompletionPublisher(
                new android.os.Handler(mContext.getMainLooper()), () -> {}, Language.INTERRUPTION_LEVEL_SLIGHT);
        lang.requireAutoComplete(new ContentReference(adContent), new CharPosition(0, 7), addPub, new Bundle());
        addPub.updateList(true);
        Shadows.shadowOf(mContext.getMainLooper()).idle();
        assertEquals(1, addPub.getItems().size());
        SimpleCompletionItem addSora = (SimpleCompletionItem) addPub.getItems().get(0);
        assertEquals("add(a, b)", addSora.commitText);
        addSora.performCompletion(editor, adContent, 0, 7);
        assertEquals("calc.add(a, b)", adContent.toString());

        // PlainText completion preserves literal "$1" unchanged.
        Content plainContent = new Content("echo_");
        CompletionPublisher plainPub = new CompletionPublisher(
                new android.os.Handler(mContext.getMainLooper()), () -> {}, Language.INTERRUPTION_LEVEL_SLIGHT);
        lang.requireAutoComplete(new ContentReference(plainContent), new CharPosition(0, 5), plainPub, new Bundle());
        plainPub.updateList(true);
        Shadows.shadowOf(mContext.getMainLooper()).idle();
        assertEquals(1, plainPub.getItems().size());
        assertEquals("echo $1", ((SimpleCompletionItem) plainPub.getItems().get(0)).commitText);

        // Range-aware textEdit + additionalTextEdits replaces mid-identifier suffix and inserts auto-import.
        Content rangeContent = new Content("# header\nsq_stale");
        CompletionPublisher rangePub = new CompletionPublisher(
                new android.os.Handler(mContext.getMainLooper()), () -> {}, Language.INTERRUPTION_LEVEL_SLIGHT);
        lang.requireAutoComplete(new ContentReference(rangeContent), new CharPosition(1, 2), rangePub, new Bundle());
        rangePub.updateList(true);
        Shadows.shadowOf(mContext.getMainLooper()).idle();
        assertEquals(1, rangePub.getItems().size());
        rangePub.getItems().get(0).performCompletion(editor, rangeContent, 1, 2);
        assertEquals("import math\n# header\nmath.sqrt", rangeContent.toString());
    }

    @Test
    public void crossRepoRestartsServerWhenWorkspaceFoldersUnsupported() throws Exception {
        mBackend.availableIds.add("python");
        mBackend.supportsWorkspaceFolders = false;
        File fileA = new File(mDebRoot, "home/dev/repoX/a.py");
        File fileB = new File(mDebRoot, "home/dev/repoY/b.py");
        assertTrue(fileA.getParentFile().mkdirs() || fileA.getParentFile().isDirectory());
        assertTrue(fileB.getParentFile().mkdirs() || fileB.getParentFile().isDirectory());

        loadOutlineSync(fileA.getAbsolutePath(), "x = 1");
        FakeServerInstance first = mBackend.lastServerFor("python");
        assertNotNull(first);
        assertEquals("file:///home/dev/repoX", first.initializedRootUri);

        loadOutlineSync(fileB.getAbsolutePath(), "y = 2");
        FakeServerInstance second = mBackend.lastServerFor("python");
        assertNotNull(second);
        assertEquals("Server must restart for a new project root without workspace-folder support",
                2, mBackend.startCount.get());
        assertTrue(first.stopped.get());
        assertEquals("file:///home/dev/repoY", second.initializedRootUri);
    }

    @Test
    public void saveSyncsContentBeforeDidSaveFlushesToDiskAndHiddenFragmentSkipsOutline() throws Exception {
        mBackend.availableIds.add("python");
        File pyFile = new File(mDebRoot, "home/dev/save_proj/app.py");
        assertTrue(pyFile.getParentFile().mkdirs() || pyFile.getParentFile().isDirectory());
        try (FileWriter fw = new FileWriter(pyFile)) {
            fw.write("x = 1\n");
        }

        CodeOutlineRegistry.clear();
        CodeOutlineRegistry.register(mManager);

        EditorFragment fragment = EditorFragment.newInstance(pyFile.getAbsolutePath());
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "editor")
                .commitNow();

        awaitCondition(() -> mBackend.lastServerFor("python") != null
                && !mBackend.lastServerFor("python").didOpenUris.isEmpty());
        FakeServerInstance pyServer = mBackend.lastServerFor("python");
        assertNotNull(pyServer);

        // Save directly without waiting for 350ms outline debounce -> disk must already be flushed AND didChange must precede didSave.
        AtomicReference<String> diskContentOnDidSave = new AtomicReference<>();
        pyServer.onDidSave = () -> {
            try {
                diskContentOnDidSave.set(new String(java.nio.file.Files.readAllBytes(pyFile.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8));
            } catch (IOException ignored) {}
        };
        fragment.saveFileContent(pyFile.getAbsolutePath(), "x = 2\n");
        awaitCondition(() -> pyServer.didSaveCount.get() == 1);

        assertEquals("x = 2\n", diskContentOnDidSave.get());
        assertEquals("didChange must precede didSave when saved before debounce",
                java.util.Arrays.asList("didChange:x = 2\n", "didSave:x = 2\n"), pyServer.syncEventLog);

        // Hide fragment and edit text -> outline dispatch must be skipped while hidden.
        int callsBeforeHide = pyServer.documentSymbolCalls.get();
        activity.getSupportFragmentManager().beginTransaction().hide(fragment).commitNow();
        View fragView = fragment.getView();
        assertNotNull(fragView);
        CodeEditor editor = fragView.findViewById(R.id.code_editor);
        editor.setText("x = 3\n");
        Shadows.shadowOf(mContext.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        Thread.sleep(50);
        assertEquals("Hidden editor must not dispatch outline refreshes",
                callsBeforeHide, pyServer.documentSymbolCalls.get());
    }

    @Test
    public void inFlightInstallTracksStatusRejectsDuplicatesAndStartsForegroundService() throws Exception {
        Robolectric.buildService(TerminalService.class).create().destroy();
        DatabaseHelper.getInstance(mContext).setEnvInitialized(true);
        Application app = (Application) mContext.getApplicationContext();
        Shadows.shadowOf(app).clearStartedServices();

        File htmlFile = new File(mDebRoot, "home/dev/web_install/index.html");
        assertTrue(htmlFile.getParentFile().mkdirs() || htmlFile.getParentFile().isDirectory());
        LanguageServerSpec htmlSpec = LanguageServerSpec.forFilePath(htmlFile.getAbsolutePath());
        assertNotNull(htmlSpec);

        // Calling loadOutline requests TerminalService synchronously on caller thread.
        loadOutlineSync(htmlFile.getAbsolutePath(), "<h1>hi</h1>");
        Intent started = Shadows.shadowOf(app).getNextStartedService();
        assertNotNull("Expected loadOutline to request TerminalService before queuing lane work", started);
        assertEquals(TerminalService.ACTION_START, started.getAction());

        CountDownLatch installStarted = new CountDownLatch(1);
        CountDownLatch releaseInstall = new CountDownLatch(1);
        mBackend.installGate = () -> {
            installStarted.countDown();
            try {
                assertTrue(releaseInstall.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        };

        CountDownLatch firstDone = new CountDownLatch(1);
        AtomicBoolean firstOk = new AtomicBoolean(false);
        mManager.installServer(htmlSpec, (ok, msg) -> {
            firstOk.set(ok);
            firstDone.countDown();
        });
        assertTrue(installStarted.await(5, TimeUnit.SECONDS));

        // Duplicate install must be rejected immediately while first install is in flight.
        CountDownLatch dupDone = new CountDownLatch(1);
        AtomicBoolean dupOk = new AtomicBoolean(true);
        mManager.installServer(htmlSpec, (ok, msg) -> {
            dupOk.set(ok);
            dupDone.countDown();
        });
        awaitCondition(() -> dupDone.getCount() == 0);
        assertFalse("Duplicate install must be rejected", dupOk.get());

        // Outline refresh during install must keep INSTALLING status instead of reverting to NOT_INSTALLED.
        loadOutlineSync(htmlFile.getAbsolutePath(), "<h1>edited</h1>");
        assertEquals(LanguageServerManager.ServerState.INSTALLING, mManager.getStatus().state);

        releaseInstall.countDown();
        awaitCondition(() -> firstDone.getCount() == 0);
        assertTrue(firstOk.get());
        assertEquals(1, mBackend.installCount.get());
    }

    @Test
    public void terminalServiceExitDoesNotBlockOnBusyLspLane() throws Exception {
        CountDownLatch laneBlocked = new CountDownLatch(1);
        CountDownLatch releaseLane = new CountDownLatch(1);
        ProotProcessManager.getInstance().runInLane("lsp:lifecycle", () -> {
            laneBlocked.countDown();
            try {
                assertTrue(releaseLane.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(laneBlocked.await(5, TimeUnit.SECONDS));

        try {
            Intent exitIntent = new Intent(mContext, TerminalService.class);
            exitIntent.setAction(TerminalService.ACTION_EXIT);
            long startMs = System.currentTimeMillis();
            Robolectric.buildService(TerminalService.class, exitIntent).create().startCommand(0, 0);
            long elapsedMs = System.currentTimeMillis() - startMs;
            assertTrue("ACTION_EXIT must not block main thread behind LSP lane (took " + elapsedMs + "ms)",
                    elapsedMs < 1500);
        } finally {
            releaseLane.countDown();
        }
    }

    private void awaitCondition(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(mContext.getMainLooper()).idle();
            Thread.sleep(10);
        }
        Shadows.shadowOf(mContext.getMainLooper()).idle();
        assertTrue("Condition was not met within timeout", condition.getAsBoolean());
    }

    private List<CodeOutlineProvider.Symbol> loadOutlineSync(String filePath, String content) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<CodeOutlineProvider.Symbol>> result = new AtomicReference<>(Collections.emptyList());
        mManager.loadOutline(filePath, content, symbols -> {
            result.set(symbols);
            latch.countDown();
        });
        assertTrue("Outline request timed out for " + filePath, latch.await(10, TimeUnit.SECONDS));
        return result.get();
    }

    // --- In-Memory LSP4J Test Backend ---

    private static final class InMemoryLspBackend implements LanguageServerManager.Backend {
        final ExecutorService executor;
        final Set<String> availableIds = Collections.synchronizedSet(new HashSet<>());
        final Map<String, List<Either<SymbolInformation, DocumentSymbol>>> symbolsBySpecId = new HashMap<>();
        final Map<String, List<Diagnostic>> diagnosticsBySpecId = new HashMap<>();
        final Map<String, List<CompletionItem>> completionsBySpecId = new HashMap<>();
        final AtomicInteger startCount = new AtomicInteger(0);
        final AtomicInteger installCount = new AtomicInteger(0);
        final AtomicInteger liveRunning = new AtomicInteger(0);
        final AtomicInteger maxConcurrentRunning = new AtomicInteger(0);
        final Map<String, FakeServerInstance> lastServers = new HashMap<>();
        volatile boolean supportsWorkspaceFolders = true;
        volatile Runnable installGate;

        InMemoryLspBackend(ExecutorService executor) {
            this.executor = executor;
        }

        FakeServerInstance lastServerFor(String specId) {
            return lastServers.get(specId);
        }

        @Override
        public boolean isEnvironmentReady(Context context) {
            return true;
        }

        @Override
        public boolean isBinaryAvailable(Context context, LanguageServerSpec spec) {
            return availableIds.contains(spec.id);
        }

        @Override
        public LanguageServerManager.ServerProcess start(Context context, LanguageServerSpec spec,
                                                         String guestCwd, ProcessLogChannel channel) throws Exception {
            startCount.incrementAndGet();
            int now = liveRunning.incrementAndGet();
            maxConcurrentRunning.accumulateAndGet(now, Math::max);

            PipedOutputStream clientToServerOut = new PipedOutputStream();
            PipedInputStream clientToServerIn = new PipedInputStream(clientToServerOut, 65536);
            PipedOutputStream serverToClientOut = new PipedOutputStream();
            PipedInputStream serverToClientIn = new PipedInputStream(serverToClientOut, 65536);

            FakeServerInstance serverImpl = new FakeServerInstance(
                    symbolsBySpecId.getOrDefault(spec.id, Collections.emptyList()),
                    diagnosticsBySpecId.getOrDefault(spec.id, Collections.emptyList()),
                    completionsBySpecId.getOrDefault(spec.id, Collections.emptyList()),
                    supportsWorkspaceFolders);
            lastServers.put(spec.id, serverImpl);

            Launcher<LanguageClient> serverLauncher = LSPLauncher.createServerLauncher(
                    serverImpl, clientToServerIn, serverToClientOut, executor, Function.identity());
            serverImpl.clientProxy = serverLauncher.getRemoteProxy();
            Future<?> serverFuture = serverLauncher.startListening();

            return new LanguageServerManager.ServerProcess() {
                @Override public InputStream getInputStream() { return serverToClientIn; }
                @Override public OutputStream getOutputStream() { return clientToServerOut; }
                @Override public boolean isRunning() { return !serverImpl.stopped.get(); }
                @Override public void stop(long graceMs) {
                    if (serverImpl.stopped.compareAndSet(false, true)) {
                        liveRunning.decrementAndGet();
                    }
                    serverFuture.cancel(true);
                    try { clientToServerOut.close(); } catch (IOException ignored) {}
                    try { serverToClientOut.close(); } catch (IOException ignored) {}
                    try { clientToServerIn.close(); } catch (IOException ignored) {}
                    try { serverToClientIn.close(); } catch (IOException ignored) {}
                }
            };
        }

        @Override
        public ProotProcessManager.CommandResult install(Context context, LanguageServerSpec spec,
                                                         ProcessLogChannel channel) {
            installCount.incrementAndGet();
            Runnable gate = installGate;
            if (gate != null) {
                gate.run();
            }
            availableIds.add(spec.id);
            return new ProotProcessManager.CommandResult(0, "installed " + spec.binaryName, "", false);
        }
    }

    private static final class FakeServerInstance implements LanguageServer, TextDocumentService, WorkspaceService {
        final List<Either<SymbolInformation, DocumentSymbol>> symbols;
        final List<Diagnostic> diagnostics;
        final List<CompletionItem> completions;
        final boolean supportsWorkspaceFolders;
        volatile LanguageClient clientProxy;
        volatile String initializedRootUri;
        volatile Runnable onDidSave;
        final List<String> didOpenUris = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> didChangeVersions = Collections.synchronizedList(new ArrayList<>());
        final List<String> didCloseUris = Collections.synchronizedList(new ArrayList<>());
        final List<String> syncEventLog = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger didSaveCount = new AtomicInteger(0);
        final AtomicInteger documentSymbolCalls = new AtomicInteger(0);
        final List<org.eclipse.lsp4j.WorkspaceFoldersChangeEvent> workspaceFolderChanges =
                Collections.synchronizedList(new ArrayList<>());
        final AtomicBoolean shutdownCalled = new AtomicBoolean(false);
        final AtomicBoolean stopped = new AtomicBoolean(false);

        FakeServerInstance(List<Either<SymbolInformation, DocumentSymbol>> symbols,
                           List<Diagnostic> diagnostics,
                           List<CompletionItem> completions,
                           boolean supportsWorkspaceFolders) {
            this.symbols = symbols;
            this.diagnostics = diagnostics;
            this.completions = completions;
            this.supportsWorkspaceFolders = supportsWorkspaceFolders;
        }

        @Override
        public CompletableFuture<InitializeResult> initialize(InitializeParams params) {
            initializedRootUri = params.getRootUri();
            ServerCapabilities caps = new ServerCapabilities();
            caps.setTextDocumentSync(TextDocumentSyncKind.Full);
            caps.setDocumentSymbolProvider(true);
            caps.setCompletionProvider(new CompletionOptions(false, Collections.singletonList(".")));
            if (supportsWorkspaceFolders) {
                WorkspaceFoldersOptions wsOpts = new WorkspaceFoldersOptions();
                wsOpts.setSupported(true);
                wsOpts.setChangeNotifications(true);
                caps.setWorkspace(new WorkspaceServerCapabilities(wsOpts));
            }
            return CompletableFuture.completedFuture(new InitializeResult(caps));
        }

        @Override
        public CompletableFuture<Object> shutdown() {
            shutdownCalled.set(true);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void exit() {}

        @Override
        public TextDocumentService getTextDocumentService() {
            return this;
        }

        @Override
        public WorkspaceService getWorkspaceService() {
            return this;
        }

        @Override
        public void didOpen(DidOpenTextDocumentParams params) {
            String uri = params.getTextDocument().getUri();
            didOpenUris.add(uri);
            if (!diagnostics.isEmpty() && clientProxy != null) {
                clientProxy.publishDiagnostics(new PublishDiagnosticsParams(uri, diagnostics));
            }
        }

        @Override
        public void didChange(DidChangeTextDocumentParams params) {
            didChangeVersions.add(params.getTextDocument().getVersion());
            String text = params.getContentChanges() != null && !params.getContentChanges().isEmpty()
                    ? params.getContentChanges().get(0).getText() : "";
            syncEventLog.add("didChange:" + text);
        }

        @Override
        public void didClose(DidCloseTextDocumentParams params) {
            didCloseUris.add(params.getTextDocument().getUri());
        }

        @Override
        public void didSave(DidSaveTextDocumentParams params) {
            Runnable hook = onDidSave;
            if (hook != null) {
                hook.run();
            }
            syncEventLog.add("didSave:" + params.getText());
            didSaveCount.incrementAndGet();
        }

        @Override
        public CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> documentSymbol(DocumentSymbolParams params) {
            documentSymbolCalls.incrementAndGet();
            return CompletableFuture.completedFuture(symbols);
        }

        @Override
        public CompletableFuture<Either<List<CompletionItem>, CompletionList>> completion(CompletionParams position) {
            return CompletableFuture.completedFuture(Either.forRight(new CompletionList(false, completions)));
        }

        @Override
        public void didChangeConfiguration(org.eclipse.lsp4j.DidChangeConfigurationParams params) {}

        @Override
        public void didChangeWatchedFiles(org.eclipse.lsp4j.DidChangeWatchedFilesParams params) {}

        @Override
        public void didChangeWorkspaceFolders(DidChangeWorkspaceFoldersParams params) {
            workspaceFolderChanges.add(params.getEvent());
        }
    }
}
