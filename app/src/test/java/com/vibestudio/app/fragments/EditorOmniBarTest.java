package com.vibestudio.app.fragments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.content.Context;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.vibestudio.app.R;
import com.vibestudio.app.editor.CodeOutlineProvider;
import com.vibestudio.app.editor.CodeOutlineRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.github.rosemoe.sora.widget.CodeEditor;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class EditorOmniBarTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        CodeOutlineRegistry.clear();
    }

    @After
    public void tearDown() {
        CodeOutlineRegistry.clear();
    }

    private void layoutRecyclerView(RecyclerView rv) {
        rv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 1080, 1920);
    }

    @Test
    public void editorFragmentReadsOutlineFromRegisteredProviderAndJumpsToSymbol() throws IOException {
        File pyFile = tempFolder.newFile("worker.py");
        try (FileWriter fw = new FileWriter(pyFile)) {
            fw.write("class Worker:\n"
                    + "    def start(self):\n"
                    + "        pass\n\n"
                    + "    def target_task(self):\n"
                    + "        return 42\n");
        }

        CodeOutlineRegistry.register(new CodeOutlineProvider() {
            @Override
            public boolean supports(@Nullable String filePath) {
                return filePath != null && filePath.endsWith(".py");
            }

            @Override
            public void loadOutline(@NonNull String filePath,
                                    @NonNull String content,
                                    @NonNull Callback callback) {
                callback.onOutlineLoaded(Arrays.asList(
                        new Symbol("Worker", SymbolKind.CLASS, 0, 6, null, null),
                        new Symbol("start", SymbolKind.METHOD, 1, 8, "def start(self)", "Worker"),
                        new Symbol("target_task", SymbolKind.METHOD, 4, 8, "def target_task(self)", "Worker")
                ));
            }
        });

        Context ctx = RuntimeEnvironment.getApplication();
        EditorFragment fragment = EditorFragment.newInstance(pyFile.getAbsolutePath());
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "editor")
                .commitNow();

        View root = fragment.getView();
        assertNotNull(root);

        View topbar = root.findViewById(R.id.editor_topbar);
        View omniBar = root.findViewById(R.id.editor_omni_bar);
        View contentWrapper = root.findViewById(R.id.editor_content_wrapper);
        View contentBody = root.findViewById(R.id.editor_content_body);
        View editorPathBar = root.findViewById(R.id.editor_path_bar);
        View overlay = root.findViewById(R.id.omni_dropdown_overlay);
        assertEquals(View.VISIBLE, omniBar.getVisibility());
        assertEquals(View.VISIBLE, editorPathBar.getVisibility());
        assertEquals(topbar, omniBar.getParent());
        assertEquals(contentWrapper, contentBody.getParent());
        assertEquals(contentWrapper, overlay.getParent());
        assertEquals(contentBody, editorPathBar.getParent());

        View pill = root.findViewById(R.id.omni_bar_pill);
        EditText input = root.findViewById(R.id.omni_bar_input);
        TextView section = root.findViewById(R.id.omni_dropdown_section);
        FrameLayout listContainer = root.findViewById(R.id.omni_dropdown_list_container);

        pill.performClick();
        assertEquals(View.VISIBLE, overlay.getVisibility());
        assertEquals(ctx.getString(R.string.editor_omni_section_outline), section.getText().toString());

        RecyclerView rv = (RecyclerView) listContainer.getChildAt(0);
        assertNotNull(rv);
        assertNotNull(rv.getAdapter());
        assertEquals(3, rv.getAdapter().getItemCount());

        input.setText("target_task");
        assertEquals(ctx.getString(R.string.editor_omni_section_results), section.getText().toString());
        assertEquals(1, rv.getAdapter().getItemCount());

        layoutRecyclerView(rv);
        rv.getChildAt(0).performClick();
        assertEquals(View.GONE, overlay.getVisibility());

        CodeEditor editor = root.findViewById(R.id.code_editor);
        assertNotNull(editor);
        assertEquals(4, editor.getCursor().getLeftLine());
        assertEquals(8, editor.getCursor().getLeftColumn());
    }

    @Test
    public void editorFragmentShowsEmptyOutlineWithoutRegisteredProvider() throws IOException {
        File javaFile = tempFolder.newFile("NoProvider.java");
        try (FileWriter fw = new FileWriter(javaFile)) {
            fw.write("public class NoProvider { void run() {} }\n");
        }

        EditorFragment fragment = EditorFragment.newInstance(javaFile.getAbsolutePath());
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "editor")
                .commitNow();

        View root = fragment.getView();
        assertNotNull(root);
        root.findViewById(R.id.omni_bar_pill).performClick();

        FrameLayout listContainer = root.findViewById(R.id.omni_dropdown_list_container);
        TextView emptyView = root.findViewById(R.id.omni_dropdown_empty);
        RecyclerView rv = (RecyclerView) listContainer.getChildAt(0);
        assertEquals(0, rv.getAdapter().getItemCount());
        assertEquals(View.VISIBLE, emptyView.getVisibility());
    }

    @Test
    public void staleAsyncOutlineCallbackIsIgnored() throws IOException {
        File file = tempFolder.newFile("async.ts");
        try (FileWriter fw = new FileWriter(file)) {
            fw.write("function first() {}\n");
        }

        AtomicReference<CodeOutlineProvider.Callback> firstCallback = new AtomicReference<>();
        AtomicReference<CodeOutlineProvider.Callback> secondCallback = new AtomicReference<>();
        CodeOutlineRegistry.register(new CodeOutlineProvider() {
            @Override
            public boolean supports(@Nullable String filePath) {
                return filePath != null && filePath.endsWith(".ts");
            }

            @Override
            public void loadOutline(@NonNull String filePath,
                                    @NonNull String content,
                                    @NonNull Callback callback) {
                if (firstCallback.get() == null) {
                    firstCallback.set(callback);
                } else {
                    secondCallback.set(callback);
                }
            }
        });

        EditorFragment fragment = EditorFragment.newInstance(file.getAbsolutePath());
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "editor")
                .commitNow();

        // Trigger a second load before the first async response arrives
        fragment.loadFileContent(file.getAbsolutePath());
        assertNotNull(firstCallback.get());
        assertNotNull(secondCallback.get());

        // Deliver newer response first, then stale older response
        secondCallback.get().onOutlineLoaded(Collections.singletonList(
                new CodeOutlineProvider.Symbol("freshSymbol", CodeOutlineProvider.SymbolKind.FUNCTION, 0)));
        firstCallback.get().onOutlineLoaded(Collections.singletonList(
                new CodeOutlineProvider.Symbol("staleSymbol", CodeOutlineProvider.SymbolKind.FUNCTION, 0)));

        View root = fragment.getView();
        assertNotNull(root);
        root.findViewById(R.id.omni_bar_pill).performClick();
        FrameLayout listContainer = root.findViewById(R.id.omni_dropdown_list_container);
        RecyclerView rv = (RecyclerView) listContainer.getChildAt(0);
        assertEquals(1, rv.getAdapter().getItemCount());
        layoutRecyclerView(rv);
        TextView title = rv.getChildAt(0).findViewById(R.id.list_card_title);
        assertEquals("freshSymbol", title.getText().toString());
    }

    @Test
    public void conflictEditorFragmentHidesOmniBar() throws IOException {
        File repoDir = tempFolder.newFolder("repo");
        File conflictFile = new File(repoDir, "conflict.txt");
        try (FileWriter fw = new FileWriter(conflictFile)) {
            fw.write("<<<<<<< HEAD\nours\n=======\ntheirs\n>>>>>>> branch\n");
        }

        ConflictEditorFragment fragment = ConflictEditorFragment.newInstance(repoDir, "conflict.txt");
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "conflict")
                .commitNow();

        View root = fragment.getView();
        assertNotNull(root);
        View omniBar = root.findViewById(R.id.editor_omni_bar);
        View filePath = root.findViewById(R.id.tv_file_path);
        View editorPathBar = root.findViewById(R.id.editor_path_bar);
        assertNotNull(omniBar);
        assertNotNull(filePath);
        assertNotNull(editorPathBar);
        assertEquals("Conflict view must NOT display OmniBar", View.GONE, omniBar.getVisibility());
        assertEquals("Conflict view keeps title in topbar", View.VISIBLE, filePath.getVisibility());
        assertEquals("Conflict view hides editor content path strip", View.GONE, editorPathBar.getVisibility());
        assertNull(root.findViewById(R.id.omni_dropdown_overlay));
    }

    @Test
    public void rapidTypingDebouncesOutlineRequests() throws IOException {
        File pyFile = tempFolder.newFile("debounce.py");
        try (FileWriter fw = new FileWriter(pyFile)) {
            fw.write("def a(): pass\n");
        }

        AtomicInteger loadCount = new AtomicInteger(0);
        CodeOutlineRegistry.register(new CodeOutlineProvider() {
            @Override
            public boolean supports(@Nullable String filePath) {
                return filePath != null && filePath.endsWith(".py");
            }

            @Override
            public void loadOutline(@NonNull String filePath,
                                    @NonNull String content,
                                    @NonNull Callback callback) {
                loadCount.incrementAndGet();
                callback.onOutlineLoaded(Collections.emptyList());
            }
        });

        EditorFragment fragment = EditorFragment.newInstance(pyFile.getAbsolutePath());
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "editor")
                .commitNow();

        // Initial loadFileContent calls loadOutline once immediately.
        assertEquals(1, loadCount.get());

        View root = fragment.getView();
        assertNotNull(root);
        CodeEditor editor = root.findViewById(R.id.code_editor);
        assertNotNull(editor);

        // Rapid edits must be coalesced by the 350ms debounce.
        editor.setText("def a(): pass\ndef b(): pass\n");
        editor.setText("def a(): pass\ndef b(): pass\ndef c(): pass\n");
        Shadows.shadowOf(RuntimeEnvironment.getApplication().getMainLooper()).idle();
        assertEquals("Edits must not trigger immediate outline reload before debounce", 1, loadCount.get());

        Shadows.shadowOf(RuntimeEnvironment.getApplication().getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS);
        assertEquals("Coalesced edits should trigger exactly one outline reload after debounce", 2, loadCount.get());
    }
}
