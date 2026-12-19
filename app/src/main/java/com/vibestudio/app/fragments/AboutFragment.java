package com.vibestudio.app.fragments;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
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
import java.util.List;

/** Settings → About: app version(s), architecture, organization, and contributors. */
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
            tr.addView(cell(r[0] + ":", requireContext().getColor(R.color.vibe_text_muted), (int) (16 * d)));
            tr.addView(cell(r[1], Color.parseColor("#E6E6EE"), 0));
            table.addView(tr);
        }

        bindLink(view, R.id.about_link_email, "mailto:admin@dmitrijrysanow.pro");
        bindLink(view, R.id.about_link_github, "https://github.com/thecyberd3m0n");
        bindLink(view, R.id.about_link_gitlab, "https://gitlab.com/thecyberd3m0n");
        bindLink(view, R.id.about_link_website, "https://dmitrijrysanow.pro");
        bindLink(view, R.id.about_link_project, "https://vibestudio-ide.dev");
        bindLink(view, R.id.about_link_issue, "https://github.com/thecyberd3m0n/VibeStudioIDE/issues");
        return view;
    }

    private TextView cell(String text, int color, int rightPad) {
        TextView t = new TextView(requireContext());
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(13);
        t.setTextIsSelectable(true);
        t.setPadding(0, (int) (3 * getResources().getDisplayMetrics().density), rightPad, (int) (3 * getResources().getDisplayMetrics().density));
        return t;
    }

    private void bindLink(View root, int id, String url) {
        View v = root.findViewById(id);
        if (v == null) return;
        v.setOnClickListener(view -> {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                intent.addCategory(Intent.CATEGORY_BROWSABLE);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                String currentPkg = requireContext().getPackageName();
                PackageManager pm = requireContext().getPackageManager();
                List<ResolveInfo> resolveInfos = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY);
                String externalPkg = null;
                for (ResolveInfo info : resolveInfos) {
                    if (info.activityInfo != null && !currentPkg.equals(info.activityInfo.packageName)) {
                        externalPkg = info.activityInfo.packageName;
                        break;
                    }
                }
                if (externalPkg != null) {
                    intent.setPackage(externalPkg);
                }
                startActivity(intent);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ex) {
                    Toast.makeText(requireContext(), "Can't open " + url, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }
}
