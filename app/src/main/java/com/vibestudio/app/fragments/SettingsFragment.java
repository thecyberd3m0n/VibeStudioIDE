package com.vibestudio.app.fragments;

import android.graphics.Color;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.R;

public class SettingsFragment extends Fragment {

    public static final int TAB_MODELS = 0;
    public static final int TAB_LOGS = 1;
    public static final int TAB_GIT = 2;
    public static final int TAB_BACKUP = 3;
    public static final int TAB_ABOUT = 4;

    private TextView mBtnModels;
    private TextView mBtnLogs;
    private TextView mBtnGit;
    private TextView mBtnBackup;
    private TextView mBtnAbout;

    /** Sub-tab to show the next time Settings is created (set by Home shortcuts). */
    public static int sPendingSubTab = -1;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_settings, container, false);

        mBtnModels = view.findViewById(R.id.btn_settings_models);
        mBtnLogs = view.findViewById(R.id.btn_settings_logs);
        mBtnGit = view.findViewById(R.id.btn_settings_git);
        mBtnBackup = view.findViewById(R.id.btn_settings_backup);
        mBtnAbout = view.findViewById(R.id.btn_settings_about);

        if (mBtnModels != null) mBtnModels.setOnClickListener(v -> switchSubTab(TAB_MODELS));
        if (mBtnLogs != null) mBtnLogs.setOnClickListener(v -> switchSubTab(TAB_LOGS));
        if (mBtnGit != null) mBtnGit.setOnClickListener(v -> switchSubTab(TAB_GIT));
        if (mBtnBackup != null) mBtnBackup.setOnClickListener(v -> switchSubTab(TAB_BACKUP));
        if (mBtnAbout != null) mBtnAbout.setOnClickListener(v -> switchSubTab(TAB_ABOUT));

        if (savedInstanceState == null) {
            int start = sPendingSubTab >= 0 ? sPendingSubTab : TAB_MODELS;
            sPendingSubTab = -1;
            switchSubTab(start);
        }

        return view;
    }

    public void switchSubTab(int index) {
        Fragment selectedFragment;
        resetTabStyles();

        switch (index) {
            case TAB_MODELS:
                selectedFragment = new ModelsFragment();
                setTabActive(mBtnModels);
                break;
            case TAB_LOGS:
                selectedFragment = new LogViewerFragment();
                setTabActive(mBtnLogs);
                break;
            case TAB_BACKUP:
                selectedFragment = new BackupSettingsFragment();
                setTabActive(mBtnBackup);
                break;
            case TAB_ABOUT:
                selectedFragment = new AboutFragment();
                setTabActive(mBtnAbout);
                break;
            case TAB_GIT:
            default:
                selectedFragment = new GitSettingsFragment();
                setTabActive(mBtnGit);
                break;
        }

        getChildFragmentManager()
                .beginTransaction()
                .replace(R.id.settings_content_frame, selectedFragment)
                .commit();
    }

    private void resetTabStyles() {
        int inactiveText = requireContext().getColor(R.color.vibe_text_muted);

        TextView[] tabs = {mBtnModels, mBtnLogs, mBtnGit, mBtnBackup, mBtnAbout};
        for (TextView tab : tabs) {
            if (tab != null) {
                tab.setBackgroundColor(Color.TRANSPARENT);
                tab.setTextColor(inactiveText);
            }
        }
    }

    private void setTabActive(TextView textView) {
        if (textView != null) {
            textView.setBackgroundResource(R.drawable.bg_model_row_selected);
            textView.setTextColor(requireContext().getColor(R.color.vibe_accent_teal));
        }
    }
}
