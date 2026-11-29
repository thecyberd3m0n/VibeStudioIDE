package com.vibestudio.app.fragments;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.R;

import java.util.Arrays;

/** Settings → About: app version(s), architecture and information about the author. */
public class AboutFragment extends Fragment {

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_about, container, false);

        String versionName = "?";
        long versionCode = 0;
        String pkg = requireContext().getPackageName();
        int targetSdk = 0;
        int minSdk = 0;
        boolean debuggable = false;
        String nativeDir = "?";
        try {
            PackageInfo pi = requireContext().getPackageManager().getPackageInfo(pkg, 0);
            versionName = pi.versionName;
            versionCode = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            ApplicationInfo ai = pi.applicationInfo;
            targetSdk = ai.targetSdkVersion;
            if (Build.VERSION.SDK_INT >= 24) minSdk = ai.minSdkVersion;
            debuggable = (ai.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            nativeDir = ai.nativeLibraryDir;
        } catch (PackageManager.NameNotFoundException ignored) {
        }

        String appAbi = nativeDir.contains("arm64") ? "arm64-v8a"
                : nativeDir.contains("x86_64") ? "x86_64"
                : nativeDir.contains("arm") ? "armeabi-v7a"
                : nativeDir.contains("x86") ? "x86" : "unknown";

        ((TextView) view.findViewById(R.id.about_version_headline))
                .setText("Version " + versionName + " (" + versionCode + ")");

        String[][] rows = {
                {"App version", versionName},
                {"Version code", String.valueOf(versionCode)},
                {"Build type", debuggable ? "debug" : "release"},
                {"Package", pkg},
                {"App ABI", appAbi},
                {"Device ABIs", Arrays.toString(Build.SUPPORTED_ABIS)},
                {"CPU arch", String.valueOf(System.getProperty("os.arch"))},
                {"Min / Target", "API " + minSdk + " / API " + targetSdk},
                {"Android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"},
                {"Device", Build.MANUFACTURER + " " + Build.MODEL},
        };
        TableLayout table = view.findViewById(R.id.about_build_info);
        float d = getResources().getDisplayMetrics().density;
        for (String[] r : rows) {
            TableRow tr = new TableRow(requireContext());
            tr.addView(cell(r[0] + ":", "#9A9FB0", (int) (16 * d)));
            tr.addView(cell(r[1], "#E6E6EE", 0));
            table.addView(tr);
        }

        bindLink(view, R.id.about_link_website, "https://dmitrijrysanow.pro");
        bindLink(view, R.id.about_link_linkedin, "https://www.linkedin.com/in/tcdsoftware/");
        bindLink(view, R.id.about_link_project, "https://vibestudio-ide.dev");
        bindLink(view, R.id.about_link_issue, "https://github.com/thecyberd3m0n/VibeStudioIDE/issues");
        bindLink(view, R.id.about_link_email, "mailto:dmitrij.rysanow@gmail.com");
        return view;
    }

    private TextView cell(String text, String color, int rightPad) {
        TextView t = new TextView(requireContext());
        t.setText(text);
        t.setTextColor(android.graphics.Color.parseColor(color));
        t.setTextSize(13);
        t.setTextIsSelectable(true);
        t.setPadding(0, (int) (3 * getResources().getDisplayMetrics().density), rightPad, (int) (3 * getResources().getDisplayMetrics().density));
        return t;
    }

    private void bindLink(View root, int id, String url) {
        root.findViewById(id).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                Toast.makeText(requireContext(), "Can't open " + url, Toast.LENGTH_SHORT).show();
            }
        });
    }
}
