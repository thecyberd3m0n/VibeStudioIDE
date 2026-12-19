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

    private TextView mBtnModels;
    private TextView mBtnLogs;
    private TextView mBtnGit;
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
        mBtnAbout = view.findViewById(R.id.btn_settings_about);

        if (mBtnModels != null) mBtnModels.setOnClickListener(v -> switchSubTab(0));
        if (mBtnLogs != null) mBtnLogs.setOnClickListener(v -> switchSubTab(1));
        if (mBtnGit != null) mBtnGit.setOnClickListener(v -> switchSubTab(2));
        if (mBtnAbout != null) mBtnAbout.setOnClickListener(v -> switchSubTab(3));

        if (savedInstanceState == null) {
            int start = sPendingSubTab >= 0 ? sPendingSubTab : 0;
            sPendingSubTab = -1;
            switchSubTab(start);
        }

        return view;
    }

    public void switchSubTab(int index) {
        Fragment selectedFragment;
        resetTabStyles();

        switch (index) {
            case 0:
                selectedFragment = new ModelsFragment();
                setTabActive(mBtnModels);
                break;
            case 1:
                selectedFragment = new LogViewerFragment();
                setTabActive(mBtnLogs);
                break;
            case 3:
                selectedFragment = new AboutFragment();
                setTabActive(mBtnAbout);
                break;
            case 2:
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

        TextView[] tabs = {mBtnModels, mBtnLogs, mBtnGit, mBtnAbout};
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
