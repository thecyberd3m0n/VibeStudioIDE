package com.vibestudio.app.fragments;

import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.vibestudio.app.R;
import com.vibestudio.app.browser.BrowserManager;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class BrowserFragmentTest {

    private FragmentActivity mActivity;
    private BrowserFragment mFragment;
    private WebView mWebView;

    @Before
    public void setUp() {
        mActivity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        mWebView = BrowserManager.getInstance().createWebView(mActivity);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        mFragment = BrowserFragment.newInstance(mWebView);

        mActivity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, mFragment)
                .commitNow();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
    }

    @Test
    public void testGoButtonClickNavigatesWebView() {
        EditText editUrl = mFragment.getView().findViewById(R.id.omni_bar_input);
        Button btnGo = mFragment.getView().findViewById(R.id.omni_bar_action);

        assertNotNull(editUrl);
        assertNotNull(btnGo);

        editUrl.setText("example.com");
        btnGo.performClick();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        assertEquals("https://example.com", mWebView.getUrl());
    }

    @Test
    public void testEnterKeyOrActionGoNavigatesWebView() {
        EditText editUrl = mFragment.getView().findViewById(R.id.omni_bar_input);
        assertNotNull(editUrl);

        editUrl.setText("http://localhost:8080");

        // Simulate actionGo
        editUrl.onEditorAction(EditorInfo.IME_ACTION_GO);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals("http://localhost:8080", mWebView.getUrl());

        // Simulate ENTER key down
        editUrl.setText("google.com");
        KeyEvent enterDown = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER);
        editUrl.dispatchKeyEvent(enterDown);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals("https://google.com", mWebView.getUrl());
    }

    @Test
    public void testOmniBarExpandsWithQuickLinksAndFiltersSuggestions() {
        View root = mFragment.getView();
        assertNotNull(root);

        View pill = root.findViewById(R.id.omni_bar_pill);
        EditText editUrl = root.findViewById(R.id.omni_bar_input);
        View overlay = root.findViewById(R.id.omni_dropdown_overlay);
        TextView section = root.findViewById(R.id.omni_dropdown_section);
        FrameLayout listContainer = root.findViewById(R.id.omni_dropdown_list_container);

        assertEquals(View.GONE, overlay.getVisibility());

        pill.performClick();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        assertEquals(View.VISIBLE, overlay.getVisibility());
        assertEquals(mActivity.getString(R.string.browser_omni_section_proposed), section.getText().toString());
        RecyclerView rv = (RecyclerView) listContainer.getChildAt(0);
        assertNotNull(rv);
        assertNotNull(rv.getAdapter());
        assertTrue("Expected proposed quick links when expanded", rv.getAdapter().getItemCount() > 0);

        editUrl.setText("github.com");
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(mActivity.getString(R.string.browser_omni_section_results), section.getText().toString());
        assertTrue(rv.getAdapter().getItemCount() >= 1);

        rv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 1080, 1920);
        rv.getChildAt(0).performClick();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        assertEquals(View.GONE, overlay.getVisibility());
        assertEquals("https://github.com", mWebView.getUrl());
    }
}
