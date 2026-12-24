package com.vibestudio.app.fragments;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.R;
import com.vibestudio.app.backup.UserDataBackupManager;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.ui.VibeButton;
import com.vibestudio.app.ui.VibeCheckBox;
import com.vibestudio.app.ui.VibeTerminalLogView;
import com.vibestudio.app.ux.StatusBadgeView;

import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Settings sub-tab for exporting and importing VibeStudio user data ({@code /home/dev} without
 * {@code ~/.ssh} and chat history + attachments without API keys) as unencrypted {@code .tar.gz} archives.
 */
public class BackupSettingsFragment extends Fragment {

    private static final String TAG = "BackupSettingsFragment";

    private VibeCheckBox mCbExportHome;
    private VibeCheckBox mCbExportChats;
    private VibeButton mBtnExport;
    private TextView mBtnImport;
    private View mProgressSection;
    private TextView mStatusMessage;
    private StatusBadgeView mStatusBadge;
    private VibeTerminalLogView mTerminalLog;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private volatile boolean mBusy = false;

    private final ActivityResultLauncher<Intent> mCreateDocumentLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) return;
                Uri uri = result.getData().getData();
                if (uri != null) {
                    startExport(uri);
                }
            });

    private final ActivityResultLauncher<Intent> mOpenDocumentLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) return;
                Uri uri = result.getData().getData();
                if (uri != null) {
                    inspectAndConfirmImport(uri);
                }
            });

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_backup_settings, container, false);

        TextView heroTitle = view.findViewById(R.id.backup_hero_title);
        if (heroTitle != null) {
            String headline = getString(R.string.backup_headline);
            String accent = getString(R.string.backup_headline_accent);
            SpannableString span = new SpannableString(headline);
            int start = headline.indexOf(accent);
            if (start >= 0) {
                span.setSpan(new ForegroundColorSpan(requireContext().getColor(R.color.vibe_accent_teal)),
                        start, start + accent.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            heroTitle.setText(span);
        }

        mCbExportHome = view.findViewById(R.id.cb_backup_export_home);
        mCbExportChats = view.findViewById(R.id.cb_backup_export_chats);
        mBtnExport = view.findViewById(R.id.btn_backup_export);
        mBtnImport = view.findViewById(R.id.btn_backup_import);
        mProgressSection = view.findViewById(R.id.backup_progress_section);
        mStatusMessage = view.findViewById(R.id.txt_backup_status_message);
        mStatusBadge = view.findViewById(R.id.badge_backup_status);
        mTerminalLog = view.findViewById(R.id.backup_terminal_log);

        if (mCbExportHome != null) {
            mCbExportHome.setOnCheckedChangeListener((buttonView, isChecked) -> updateControlsEnabled());
        }
        if (mCbExportChats != null) {
            mCbExportChats.setOnCheckedChangeListener((buttonView, isChecked) -> updateControlsEnabled());
        }
        if (mBtnExport != null) {
            mBtnExport.setOnClickListener(v -> launchExportPicker());
        }
        if (mBtnImport != null) {
            mBtnImport.setOnClickListener(v -> launchImportPicker());
        }

        updateControlsEnabled();
        return view;
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void updateControlsEnabled() {
        boolean anyExportSelected = (mCbExportHome != null && mCbExportHome.isChecked())
                || (mCbExportChats != null && mCbExportChats.isChecked());
        if (mCbExportHome != null) mCbExportHome.setEnabled(!mBusy);
        if (mCbExportChats != null) mCbExportChats.setEnabled(!mBusy);
        if (mBtnExport != null) mBtnExport.setEnabled(!mBusy && anyExportSelected);
        if (mBtnImport != null) {
            mBtnImport.setEnabled(!mBusy);
            mBtnImport.setAlpha(mBusy ? 0.45f : 1.0f);
        }
    }

    private void launchExportPicker() {
        if (mBusy) return;
        boolean includeHome = mCbExportHome != null && mCbExportHome.isChecked();
        boolean includeChats = mCbExportChats != null && mCbExportChats.isChecked();
        if (!includeHome && !includeChats) {
            Context ctx = getContext();
            if (ctx != null) {
                Toast.makeText(ctx, R.string.backup_toast_select_one, Toast.LENGTH_SHORT).show();
            }
            return;
        }

        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/gzip");
        intent.putExtra(Intent.EXTRA_TITLE, UserDataBackupManager.defaultBackupFileName());
        mCreateDocumentLauncher.launch(intent);
    }

    private void launchImportPicker() {
        if (mBusy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/gzip",
                "application/x-gzip",
                "application/x-tar",
                "application/octet-stream",
                "*/*"
        });
        mOpenDocumentLauncher.launch(intent);
    }

    private void startExport(Uri uri) {
        Context context = getContext();
        if (context == null || mBusy) return;
        final Context appCtx = context.getApplicationContext();
        final UserDataBackupManager.BackupOptions options = new UserDataBackupManager.BackupOptions(
                mCbExportHome != null && mCbExportHome.isChecked(),
                mCbExportChats != null && mCbExportChats.isChecked());

        beginOperation(getString(R.string.backup_status_exporting));
        mExecutor.execute(() -> {
            try {
                UserDataBackupManager manager = new UserDataBackupManager(appCtx);
                UserDataBackupManager.OperationResult result = manager.exportBackup(uri, options, this::appendLogLine);
                mMainHandler.post(() -> {
                    finishOperation(true, getString(R.string.backup_status_export_done));
                    Context ctx = getContext();
                    if (ctx != null) {
                        Toast.makeText(ctx,
                                getString(R.string.backup_toast_export_done,
                                        result.homeFilesProcessed + result.homeSymlinksProcessed,
                                        result.chatSessionsProcessed),
                                Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Backup export failed", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                appendLogLine("[error] " + msg);
                mMainHandler.post(() -> finishOperation(false, getString(R.string.backup_status_failed, msg)));
            }
        });
    }

    private void inspectAndConfirmImport(Uri uri) {
        Context context = getContext();
        if (context == null || mBusy) return;
        final Context appCtx = context.getApplicationContext();

        beginOperation(getString(R.string.backup_status_inspecting));
        appendLogLine("[restore] inspecting selected archive...");

        mExecutor.execute(() -> {
            try {
                UserDataBackupManager manager = new UserDataBackupManager(appCtx);
                UserDataBackupManager.BackupManifest manifest = manager.inspectBackup(uri);
                mMainHandler.post(() -> {
                    mBusy = false;
                    updateControlsEnabled();
                    if (mTerminalLog != null) mTerminalLog.setRunning(false);
                    if (!isAdded() || getContext() == null) return;
                    showImportConfirmationDialog(uri, manifest);
                });
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Backup inspect failed", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                appendLogLine("[error] " + msg);
                mMainHandler.post(() -> finishOperation(false, getString(R.string.backup_status_failed, msg)));
            }
        });
    }

    private void showImportConfirmationDialog(Uri uri, UserDataBackupManager.BackupManifest manifest) {
        Context ctx = getContext();
        if (ctx == null) return;

        float density = getResources().getDisplayMetrics().density;
        int padH = Math.round(20 * density);
        int padV = Math.round(12 * density);

        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(padH, padV, padH, padV);

        TextView summaryView = new TextView(ctx);
        summaryView.setTextColor(ctx.getColor(R.color.vibe_text_primary));
        summaryView.setTextSize(13f);
        if (manifest.hasManifestEntry && manifest.createdAtMs > 0) {
            String dateStr = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(new Date(manifest.createdAtMs));
            summaryView.setText(getString(R.string.backup_confirm_summary_app, manifest.appVersion, dateStr));
        } else {
            summaryView.setText(R.string.backup_confirm_summary_unknown);
        }
        container.addView(summaryView);

        TextView warningView = new TextView(ctx);
        warningView.setTextColor(ctx.getColor(R.color.vibe_text_muted));
        warningView.setTextSize(12.5f);
        warningView.setPadding(0, Math.round(8 * density), 0, Math.round(12 * density));
        warningView.setText(R.string.backup_confirm_message);
        container.addView(warningView);

        final VibeCheckBox cbHome = manifest.hasHome ? new VibeCheckBox(ctx) : null;
        if (cbHome != null) {
            cbHome.setText(getString(R.string.backup_confirm_home_count, manifest.homeEntryCount));
            cbHome.setChecked(true);
            container.addView(cbHome);
        }

        final VibeCheckBox cbChats = manifest.hasChats ? new VibeCheckBox(ctx) : null;
        if (cbChats != null) {
            cbChats.setText(getString(R.string.backup_confirm_chats_count, manifest.chatSessionCount));
            cbChats.setChecked(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Math.round(8 * density);
            cbChats.setLayoutParams(lp);
            container.addView(cbChats);
        }

        new AlertDialog.Builder(ctx)
                .setTitle(R.string.backup_confirm_title)
                .setView(container)
                .setNegativeButton(R.string.backup_confirm_cancel, (d, which) -> {
                    if (mStatusBadge != null) {
                        mStatusBadge.setStatus(StatusBadgeView.Tone.NEUTRAL, R.string.backup_status_ready);
                    }
                    if (mStatusMessage != null) {
                        mStatusMessage.setText(R.string.backup_status_ready);
                    }
                })
                .setPositiveButton(R.string.backup_confirm_restore, (d, which) -> {
                    boolean importHome = cbHome != null && cbHome.isChecked();
                    boolean importChats = cbChats != null && cbChats.isChecked();
                    if (!importHome && !importChats) return;
                    startImport(uri, new UserDataBackupManager.RestoreOptions(importHome, importChats));
                })
                .show();
    }

    private void startImport(Uri uri, UserDataBackupManager.RestoreOptions options) {
        Context context = getContext();
        if (context == null || mBusy) return;
        final Context appCtx = context.getApplicationContext();

        beginOperation(getString(R.string.backup_status_importing));
        mExecutor.execute(() -> {
            try {
                UserDataBackupManager manager = new UserDataBackupManager(appCtx);
                UserDataBackupManager.OperationResult result = manager.importBackup(uri, options, this::appendLogLine);
                mMainHandler.post(() -> {
                    finishOperation(true, getString(R.string.backup_status_import_done));
                    Context ctx = getContext();
                    if (ctx != null) {
                        Toast.makeText(ctx,
                                getString(R.string.backup_toast_import_done,
                                        result.homeFilesProcessed + result.homeSymlinksProcessed,
                                        result.chatSessionsProcessed),
                                Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                LogViewerService.getInstance().e(TAG, "Backup import failed", e);
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                appendLogLine("[error] " + msg);
                mMainHandler.post(() -> finishOperation(false, getString(R.string.backup_status_failed, msg)));
            }
        });
    }

    private void beginOperation(String statusText) {
        mBusy = true;
        updateControlsEnabled();
        if (mProgressSection != null) mProgressSection.setVisibility(View.VISIBLE);
        if (mStatusMessage != null) mStatusMessage.setText(statusText);
        if (mStatusBadge != null) {
            mStatusBadge.setStatus(StatusBadgeView.Tone.ACCENT, R.string.onboarding_status_in_progress);
        }
        if (mTerminalLog != null) {
            mTerminalLog.reset();
            mTerminalLog.setError(false);
        }
    }

    private void finishOperation(boolean success, String statusText) {
        mBusy = false;
        updateControlsEnabled();
        if (!isAdded()) return;
        if (mStatusMessage != null) mStatusMessage.setText(statusText);
        if (mStatusBadge != null) {
            mStatusBadge.setStatus(
                    success ? StatusBadgeView.Tone.ACCENT : StatusBadgeView.Tone.ERROR,
                    success ? R.string.onboarding_status_completed : R.string.onboarding_status_error);
        }
        if (mTerminalLog != null) {
            mTerminalLog.setRunning(false);
            mTerminalLog.setError(!success);
        }
    }

    private void appendLogLine(String line) {
        if (mTerminalLog != null) {
            mTerminalLog.appendLine(line);
        }
    }
}
