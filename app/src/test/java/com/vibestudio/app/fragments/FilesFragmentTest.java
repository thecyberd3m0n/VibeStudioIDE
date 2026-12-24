package com.vibestudio.app.fragments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.vibestudio.app.R;
import com.vibestudio.app.ux.CardListComponent;
import com.vibestudio.app.ux.CardListUiState;
import com.vibestudio.app.ux.StatusBadgeView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Collections;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class FilesFragmentTest {

    private Context mContext;
    private File mHomeDir;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        File debianFs = new File(mContext.getFilesDir(), "debian-fs");
        mHomeDir = new File(debianFs, "home/dev");
        deleteRecursively(debianFs);
        mHomeDir.mkdirs();
    }

    private void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }

    private FragmentActivity mountFragment(FilesFragment fragment) {
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment, "files")
                .commitNow();
        return activity;
    }

    private void layoutRecyclerView(RecyclerView rv) {
        rv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 1080, 1920);
    }

    @Test
    public void testEmptyDirectoryShowsEmptyStateAndUpEntry() {
        FilesFragment fragment = new FilesFragment();
        mountFragment(fragment);

        View root = fragment.getView();
        assertNotNull(root);

        TextView pathView = root.findViewById(R.id.tv_current_path);
        TextView subtitle = root.findViewById(R.id.tv_files_subtitle);
        View emptyState = root.findViewById(R.id.files_empty_state);
        FrameLayout content = root.findViewById(R.id.fl_content_container);

        assertEquals("~", pathView.getText().toString());
        assertEquals(mContext.getString(R.string.files_count_empty), subtitle.getText().toString());
        assertEquals(View.VISIBLE, emptyState.getVisibility());
        assertEquals(1, content.getChildCount());
        assertTrue(content.getChildAt(0) instanceof RecyclerView);

        RecyclerView rv = (RecyclerView) content.getChildAt(0);
        assertNotNull(rv.getAdapter());
        // Contains only the ".." up-directory entry
        assertEquals(1, rv.getAdapter().getItemCount());
    }

    @Test
    public void testDirectoryRendersCardsAndReusesRecyclerViewOnReload() throws IOException {
        File subDir = new File(mHomeDir, "project");
        subDir.mkdirs();
        File readme = new File(mHomeDir, "README.md");
        try (FileWriter fw = new FileWriter(readme)) {
            fw.write("# VibeStudio\n");
        }

        FilesFragment fragment = new FilesFragment();
        mountFragment(fragment);

        View root = fragment.getView();
        assertNotNull(root);

        TextView subtitle = root.findViewById(R.id.tv_files_subtitle);
        View emptyState = root.findViewById(R.id.files_empty_state);
        FrameLayout content = root.findViewById(R.id.fl_content_container);

        assertEquals(mContext.getString(R.string.files_count_plural, 2), subtitle.getText().toString());
        assertEquals(View.GONE, emptyState.getVisibility());

        RecyclerView firstRv = (RecyclerView) content.getChildAt(0);
        layoutRecyclerView(firstRv);
        // "..", "project", "README.md"
        assertEquals(3, firstRv.getAdapter().getItemCount());

        View projectRow = firstRv.getChildAt(1);
        TextView projectName = projectRow.findViewById(R.id.list_card_title);
        assertEquals("project", projectName.getText().toString());

        // Reloading in place should reuse the same RecyclerView instance (preserving scroll position)
        fragment.loadDirectory(mHomeDir);
        assertSame(firstRv, content.getChildAt(0));
    }

    @Test
    public void testCardListComponentRendersStatusBadgeAndCallbacks() {
        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        FrameLayout container = new FrameLayout(activity);
        View emptyState = new View(activity);
        String[] clickedId = new String[1];

        CardListComponent component = new CardListComponent(container, emptyState, new CardListComponent.Listener() {
            @Override
            public void onItemClicked(String itemId) {
                clickedId[0] = itemId;
            }

            @Override
            public void onItemOverflowClicked(View anchor, String itemId) {}
        });

        CardListUiState.Item item = new CardListUiState.Item(
                "item-1",
                "Main.java",
                "0 B • Today",
                false,
                CardListUiState.IconTone.NEUTRAL,
                null,
                "💻",
                true,
                "MODIFIED +4 -1",
                StatusBadgeView.Tone.WARN
        );
        component.render(new CardListUiState(Collections.singletonList(item)));

        assertEquals(View.GONE, emptyState.getVisibility());
        RecyclerView rv = (RecyclerView) container.getChildAt(0);
        layoutRecyclerView(rv);

        View row = rv.getChildAt(0);
        StatusBadgeView badge = row.findViewById(R.id.list_card_badge);
        assertEquals(View.VISIBLE, badge.getVisibility());
        assertEquals("MODIFIED +4 -1", badge.getText().toString());
        assertEquals(StatusBadgeView.Tone.WARN, badge.getTone());

        row.performClick();
        assertEquals("item-1", clickedId[0]);
    }

    @Test
    public void testOmniBarProposesQuickJumpsAndFiltersRecursively() throws IOException {
        File subDir = new File(mHomeDir, "alpha");
        subDir.mkdirs();
        File topFile = new File(mHomeDir, "notes.txt");
        try (FileWriter fw = new FileWriter(topFile)) {
            fw.write("hello\n");
        }
        File nested = new File(subDir, "TargetConfig.json");
        try (FileWriter fw = new FileWriter(nested)) {
            fw.write("{\"ok\": true}\n");
        }

        FilesFragment fragment = new FilesFragment();
        mountFragment(fragment);

        View root = fragment.getView();
        assertNotNull(root);

        // OmniBar lives inside the topbar; dropdown overlay sits directly below it over path bar + content
        View header = root.findViewById(R.id.files_header);
        View omniBar = root.findViewById(R.id.files_omni_bar);
        FrameLayout contentHost = root.findViewById(R.id.files_content_host);
        View contentBody = root.findViewById(R.id.files_content_body);
        View pathBar = root.findViewById(R.id.files_path_bar);
        View overlay = root.findViewById(R.id.omni_dropdown_overlay);
        assertSame(header, omniBar.getParent());
        assertSame(contentHost, contentBody.getParent());
        assertSame(contentHost, overlay.getParent());
        assertSame(contentBody, pathBar.getParent());

        View pill = root.findViewById(R.id.omni_bar_pill);
        EditText input = root.findViewById(R.id.omni_bar_input);
        TextView section = root.findViewById(R.id.omni_dropdown_section);
        FrameLayout listContainer = root.findViewById(R.id.omni_dropdown_list_container);

        assertEquals(View.GONE, overlay.getVisibility());

        pill.performClick();
        assertEquals(View.VISIBLE, overlay.getVisibility());
        assertEquals(mContext.getString(R.string.files_omni_section_proposed), section.getText().toString());
        RecyclerView rv = (RecyclerView) listContainer.getChildAt(0);
        assertNotNull(rv);
        assertNotNull(rv.getAdapter());
        assertEquals(2, rv.getAdapter().getItemCount());

        input.setText("TargetConfig");
        assertEquals(mContext.getString(R.string.files_omni_section_results), section.getText().toString());
        assertEquals(1, rv.getAdapter().getItemCount());

        layoutRecyclerView(rv);
        TextView matchTitle = rv.getChildAt(0).findViewById(R.id.list_card_title);
        assertEquals("TargetConfig.json", matchTitle.getText().toString());

        // Clicking a directory match navigates into it (both "alpha" and "alpha/TargetConfig.json" match)
        input.setText("alpha");
        assertEquals(2, rv.getAdapter().getItemCount());
        layoutRecyclerView(rv);
        TextView dirMatchTitle = rv.getChildAt(0).findViewById(R.id.list_card_title);
        assertEquals("alpha", dirMatchTitle.getText().toString());
        rv.getChildAt(0).performClick();
        assertEquals(View.GONE, overlay.getVisibility());
        TextView pathView = root.findViewById(R.id.tv_current_path);
        assertEquals("~/alpha", pathView.getText().toString());

        // Expanding inside a subdirectory proposes Home (~) quick-jump + directory contents
        pill.performClick();
        assertEquals(View.VISIBLE, overlay.getVisibility());
        assertEquals(2, rv.getAdapter().getItemCount());
        layoutRecyclerView(rv);
        TextView homeTitle = rv.getChildAt(0).findViewById(R.id.list_card_title);
        assertEquals("~", homeTitle.getText().toString());

        // Clicking search again with no text entered collapses the dropdown and unsets cursor
        input.performClick();
        assertEquals(View.GONE, overlay.getVisibility());
        assertEquals(false, input.hasFocus());

        // First tap on unfocused EditText takes focus -> sets cursor & opens dropdown immediately
        input.requestFocus();
        assertEquals(View.VISIBLE, overlay.getVisibility());
        assertEquals(true, input.hasFocus());

        // Second tap while empty -> unsets cursor & closes dropdown
        input.performClick();
        assertEquals(View.GONE, overlay.getVisibility());
        assertEquals(false, input.hasFocus());

        // Clicking search with text entered keeps it open for text selection/editing
        input.requestFocus();
        assertEquals(View.VISIBLE, overlay.getVisibility());
        input.setText("Target");
        input.performClick();
        assertEquals(View.VISIBLE, overlay.getVisibility());
    }
}
