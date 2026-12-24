package com.vibestudio.app.fragments;

import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.R;
import com.vibestudio.app.tab.TabManager;
import com.vibestudio.app.tab.TabType;

public class LauncherFragment extends Fragment {

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_launcher, container, false);

        TextView heroTitle = view.findViewById(R.id.launcher_hero_title);
        if (heroTitle != null) {
            String headline = getString(R.string.launcher_headline);
            String accent = getString(R.string.launcher_headline_accent);
            SpannableString span = new SpannableString(headline);
            int start = headline.indexOf(accent);
            if (start >= 0) {
                span.setSpan(new ForegroundColorSpan(requireContext().getColor(R.color.vibe_accent_purple)),
                        start, start + accent.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            heroTitle.setText(span);
        }

        view.findViewById(R.id.btn_launch_files).setOnClickListener(v ->
                TabManager.getInstance().openTab(TabType.FILES));

        view.findViewById(R.id.btn_launch_chat).setOnClickListener(v ->
                TabManager.getInstance().openTab(TabType.CHAT));

        view.findViewById(R.id.btn_launch_browser).setOnClickListener(v ->
                TabManager.getInstance().openTab(TabType.BROWSER));

        view.findViewById(R.id.btn_launch_terminal).setOnClickListener(v ->
                TabManager.getInstance().openTab(TabType.TERMINAL));

        view.findViewById(R.id.btn_launch_settings).setOnClickListener(v ->
                TabManager.getInstance().openTab(TabType.SETTINGS));

        view.findViewById(R.id.btn_launch_about).setOnClickListener(v -> {
            // Settings is single-instance: if already open, switch its sub-tab directly.
            for (com.vibestudio.app.tab.TabItem tab : TabManager.getInstance().getTabs()) {
                if (tab.getType() == TabType.SETTINGS && tab.getFragment() instanceof SettingsFragment) {
                    SettingsFragment sf = (SettingsFragment) tab.getFragment();
                    TabManager.getInstance().selectTab(tab);
                    if (sf.isAdded()) {
                        sf.switchSubTab(SettingsFragment.TAB_ABOUT);
                        return;
                    }
                }
            }
            SettingsFragment.sPendingSubTab = SettingsFragment.TAB_ABOUT;
            TabManager.getInstance().openTab(TabType.SETTINGS);
        });

        return view;
    }
}
