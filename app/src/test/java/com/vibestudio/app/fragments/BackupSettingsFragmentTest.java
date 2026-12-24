package com.vibestudio.app.fragments;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;

import com.vibestudio.app.R;
import com.vibestudio.app.test.ShadowDatabaseHelper;
import com.vibestudio.app.ui.VibeButton;
import com.vibestudio.app.ui.VibeCheckBox;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, shadows = {ShadowDatabaseHelper.class})
public class BackupSettingsFragmentTest {

    private FragmentActivity mActivity;

    @Before
    public void setUp() throws Exception {
        ShadowDatabaseHelper.reset();
        mActivity = Robolectric.buildActivity(FragmentActivity.class).create().start().resume().get();
        android.content.pm.PackageInfo pi = mActivity.getPackageManager().getPackageInfo(mActivity.getPackageName(), 0);
        if (pi != null && pi.applicationInfo != null) {
            pi.applicationInfo.nativeLibraryDir = "/data/app/lib/arm64";
            org.robolectric.Shadows.shadowOf(mActivity.getPackageManager()).installPackage(pi);
        }
    }

    @Test
    public void testSettingsFragmentPlacesBackupBetweenGitAndAboutAndSwitchesTabs() {
        SettingsFragment settingsFragment = new SettingsFragment();
        mActivity.getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, settingsFragment)
                .commitNow();

        View root = settingsFragment.getView();
        Assert.assertNotNull(root);

        TextView btnGit = root.findViewById(R.id.btn_settings_git);
        TextView btnBackup = root.findViewById(R.id.btn_settings_backup);
        TextView btnAbout = root.findViewById(R.id.btn_settings_about);
        Assert.assertNotNull(btnGit);
        Assert.assertNotNull(btnBackup);
        Assert.assertNotNull(btnAbout);
        Assert.assertEquals("Backup", btnBackup.getText().toString());

        ViewGroup tabBar = (ViewGroup) btnBackup.getParent();
        int gitIndex = tabBar.indexOfChild(btnGit);
        int backupIndex = tabBar.indexOfChild(btnBackup);
        int aboutIndex = tabBar.indexOfChild(btnAbout);
        Assert.assertEquals("Backup tab should be immediately after Git", gitIndex + 1, backupIndex);
        Assert.assertEquals("Backup tab should be immediately before About", aboutIndex - 1, backupIndex);

        btnBackup.performClick();
        ShadowLooper.idleMainLooper();
        settingsFragment.getChildFragmentManager().executePendingTransactions();

        Fragment active = settingsFragment.getChildFragmentManager().findFragmentById(R.id.settings_content_frame);
        Assert.assertTrue("Clicking Backup should load BackupSettingsFragment", active instanceof BackupSettingsFragment);

        btnAbout.performClick();
        ShadowLooper.idleMainLooper();
        settingsFragment.getChildFragmentManager().executePendingTransactions();

        Fragment aboutActive = settingsFragment.getChildFragmentManager().findFragmentById(R.id.settings_content_frame);
        Assert.assertTrue("Clicking About should still load AboutFragment", aboutActive instanceof AboutFragment);
    }

    @Test
    public void testBackupSettingsFragmentExportButtonTracksCheckboxes() {
        BackupSettingsFragment fragment = new BackupSettingsFragment();
        mActivity.getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment)
                .commitNow();

        View root = fragment.getView();
        Assert.assertNotNull(root);

        VibeCheckBox cbHome = root.findViewById(R.id.cb_backup_export_home);
        VibeCheckBox cbChats = root.findViewById(R.id.cb_backup_export_chats);
        VibeButton btnExport = root.findViewById(R.id.btn_backup_export);
        TextView btnImport = root.findViewById(R.id.btn_backup_import);

        Assert.assertNotNull(cbHome);
        Assert.assertNotNull(cbChats);
        Assert.assertNotNull(btnExport);
        Assert.assertNotNull(btnImport);

        Assert.assertTrue(cbHome.isChecked());
        Assert.assertTrue(cbChats.isChecked());
        Assert.assertTrue(btnExport.isEnabled());
        Assert.assertTrue(btnImport.isEnabled());

        cbHome.setChecked(false);
        cbChats.setChecked(false);
        Assert.assertFalse("Export button must disable when nothing is selected", btnExport.isEnabled());

        cbChats.setChecked(true);
        Assert.assertTrue("Export button must re-enable when chats are selected", btnExport.isEnabled());
    }
}
