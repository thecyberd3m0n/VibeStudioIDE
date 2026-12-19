package com.vibestudio.app.activity;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.widget.TextView;

import com.vibestudio.app.R;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.env.EnvironmentInstaller;
import com.vibestudio.app.ui.VibeTerminalLogView;

/** Shown to existing users after an app update while pending rootfs migrations run; then continues to the original destination. */
public class MigrationActivity extends Activity {

    private TextView mStatusMessage;
    private View mStatusBadgeContainer;
    private View mStatusBadgeDot;
    private TextView mStatusBadgeText;
    private VibeTerminalLogView mTerminalLog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_migration);

        Window window = getWindow();
        if (window != null) {
            int bgColor = getColor(R.color.vibe_bg_canvas);
            window.setBackgroundDrawable(new ColorDrawable(bgColor));
            window.setStatusBarColor(bgColor);
            window.setNavigationBarColor(bgColor);
        }

        mStatusMessage = findViewById(R.id.status_message);
        mStatusBadgeContainer = findViewById(R.id.status_badge_container);
        mStatusBadgeDot = findViewById(R.id.status_badge_dot);
        mStatusBadgeText = findViewById(R.id.status_badge_text);
        mTerminalLog = findViewById(R.id.migration_terminal_log);

        mStatusMessage.setText(R.string.migration_status_updating);
        updateStatusBadge(false, false);
        mTerminalLog.reset();

        final Intent next = new Intent(getIntent()).setClass(this, MainActivity.class);
        new Thread(() -> {
            boolean failed = false;
            try {
                new EnvironmentInstaller(getApplicationContext(), new DatabaseHelper(this), new EnvironmentInstaller.Listener() {
                    public void onLog(String l) { mTerminalLog.appendLine(l); }
                    public void onStatus(String m, String c) {
                        runOnUiThread(() -> {
                            mStatusMessage.setText(m);
                            boolean isErr = "#EF4444".equalsIgnoreCase(c);
                            mStatusMessage.setTextColor(isErr ? getColor(R.color.vibe_error_red) : Color.parseColor("#F2F4F8"));
                        });
                    }
                }).migrate();
            } catch (Exception e) {
                failed = true;
                // Terminal keeps working without the migration; it is retried on the next launch.
                final String err = e.getMessage();
                runOnUiThread(() -> {
                    mTerminalLog.appendLine("[error] " + err);
                    mStatusMessage.setText(getString(R.string.migration_status_failed, err));
                    mStatusMessage.setTextColor(getColor(R.color.vibe_error_red));
                    updateStatusBadge(true, false);
                    mTerminalLog.setRunning(false);
                    mTerminalLog.setError(true);
                });
            }
            if (!failed) {
                runOnUiThread(() -> {
                    mStatusMessage.setText(R.string.migration_status_completed);
                    mStatusMessage.setTextColor(Color.parseColor("#F2F4F8"));
                    updateStatusBadge(false, true);
                    mTerminalLog.setRunning(false);
                });
            }
            if (failed) { try { Thread.sleep(2500); } catch (InterruptedException ignored) { } }
            runOnUiThread(() -> { startActivity(next); finish(); });
        }).start();
    }

    private void updateStatusBadge(boolean isError, boolean isCompleted) {
        if (mStatusBadgeContainer == null || mStatusBadgeDot == null || mStatusBadgeText == null) {
            return;
        }
        if (isError) {
            mStatusBadgeContainer.setBackgroundResource(R.drawable.bg_status_pill_error);
            mStatusBadgeDot.setBackgroundResource(R.drawable.dot_error);
            mStatusBadgeText.setText(R.string.onboarding_status_error);
            mStatusBadgeText.setTextColor(getColor(R.color.vibe_error_red));
        } else {
            mStatusBadgeContainer.setBackgroundResource(R.drawable.bg_status_pill_progress);
            mStatusBadgeDot.setBackgroundResource(R.drawable.dot_teal);
            mStatusBadgeText.setText(isCompleted
                    ? R.string.onboarding_status_completed
                    : R.string.onboarding_status_in_progress);
            mStatusBadgeText.setTextColor(getColor(R.color.vibe_accent_teal));
        }
    }
}
