package com.vibestudio.app.test;

import android.content.Intent;
import android.net.Uri;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import com.vibestudio.app.R;
import com.vibestudio.app.activity.OnboardingActivity;
import com.vibestudio.app.ui.VibeCheckBox;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = "app/src/main/AndroidManifest.xml", shadows = {ShadowDatabaseHelper.class})
public class OnboardingActivityTest {

    @Test
    public void testOnboardingOpensAndDisplaysStep1WorkspaceSetup() {
        OnboardingActivity activity = Robolectric.buildActivity(OnboardingActivity.class)
                .create()
                .start()
                .resume()
                .get();

        Assert.assertNotNull("Activity should not be null", activity);

        View step1Layout = activity.findViewById(R.id.step1_layout);
        TextView heroTitle = activity.findViewById(R.id.onboarding_hero_title);
        View btnInstallDebian = activity.findViewById(R.id.btn_install_debian);
        VibeCheckBox checkboxTos = activity.findViewById(R.id.checkbox_tos);

        Assert.assertNotNull("step1_layout should exist", step1Layout);
        Assert.assertNotNull("onboarding_hero_title should exist", heroTitle);
        Assert.assertNotNull("btn_install_debian should exist", btnInstallDebian);
        Assert.assertNotNull("checkbox_tos should exist", checkboxTos);

        Assert.assertEquals("Step 1 should be visible initially", View.VISIBLE, step1Layout.getVisibility());
        Assert.assertTrue("Hero title should contain imagination", heroTitle.getText().toString().contains("imagination"));
        Assert.assertFalse("ToS checkbox should be unchecked initially", checkboxTos.isChecked());
        Assert.assertFalse("Install Debian button should be disabled when ToS is unchecked", btnInstallDebian.isEnabled());

        checkboxTos.setChecked(true);
        Assert.assertTrue("Install Debian button should be enabled once ToS is checked", btnInstallDebian.isEnabled());

        checkboxTos.setChecked(false);
        Assert.assertFalse("Install Debian button should be disabled again when ToS is unchecked", btnInstallDebian.isEnabled());
    }

    @Test
    public void testStepTransitionAfterAcceptingTos() {
        OnboardingActivity activity = Robolectric.buildActivity(OnboardingActivity.class)
                .create()
                .start()
                .resume()
                .get();

        View btnInstallDebian = activity.findViewById(R.id.btn_install_debian);
        VibeCheckBox checkboxTos = activity.findViewById(R.id.checkbox_tos);
        View step1Layout = activity.findViewById(R.id.step1_layout);
        View step2Layout = activity.findViewById(R.id.step2_layout);
        TextView statusBadge = activity.findViewById(R.id.status_badge_text);
        Button btnConfigGitUser = activity.findViewById(R.id.btn_config_git_user);
        Button btnConfigSshKeys = activity.findViewById(R.id.btn_config_ssh_keys);
        View vcsStepLayout = activity.findViewById(R.id.step3_layout);
        View btnSkipStep3 = activity.findViewById(R.id.btn_skip_step3);
        View btnFinishLaunch = activity.findViewById(R.id.btn_finish_launch);

        Assert.assertNotNull("step2_layout should exist", step2Layout);
        Assert.assertNotNull("status_badge_text should exist", statusBadge);
        Assert.assertNotNull("btn_config_git_user should exist", btnConfigGitUser);
        Assert.assertNotNull("btn_config_ssh_keys should exist", btnConfigSshKeys);
        Assert.assertNotNull("step3_layout (hosts Version Control controls) should exist", vcsStepLayout);
        Assert.assertNotNull("btn_skip_step3 should exist", btnSkipStep3);
        Assert.assertNotNull("btn_finish_launch should exist", btnFinishLaunch);

        // Accept ToS and navigate step 1 -> step 2
        checkboxTos.setChecked(true);
        btnInstallDebian.performClick();
        Assert.assertEquals("Step 1 should hide on step 2", View.GONE, step1Layout.getVisibility());
        Assert.assertEquals("Step 2 should be visible after starting install", View.VISIBLE, step2Layout.getVisibility());
        Assert.assertEquals("Status badge should show 'IN PROGRESS'", "IN PROGRESS", statusBadge.getText().toString());
    }

    @Test
    public void testTermsOfServiceLinkOpensBrowser() {
        OnboardingActivity activity = Robolectric.buildActivity(OnboardingActivity.class)
                .create()
                .start()
                .resume()
                .get();

        VibeCheckBox checkboxTos = activity.findViewById(R.id.checkbox_tos);
        TextView label = checkboxTos.getLabelView();
        Assert.assertTrue("ToS label should be Spanned", label.getText() instanceof Spanned);
        Spanned spanned = (Spanned) label.getText();
        ClickableSpan[] spans = spanned.getSpans(0, spanned.length(), ClickableSpan.class);
        Assert.assertEquals("Expected one ClickableSpan for Terms of Service", 1, spans.length);

        spans[0].onClick(label);

        Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
        Assert.assertNotNull("Clicking ToS link should start browser intent", started);
        Assert.assertEquals(Intent.ACTION_VIEW, started.getAction());
        Assert.assertEquals(Uri.parse("https://vibestudio-ide.dev/terms/"), started.getData());
        Assert.assertTrue(started.hasCategory(Intent.CATEGORY_BROWSABLE));
    }
}
