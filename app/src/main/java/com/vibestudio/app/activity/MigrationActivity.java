package com.vibestudio.app.activity;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.env.EnvironmentInstaller;

/** Shown to existing users after an app update while pending rootfs migrations run; then continues to the original destination. */
public class MigrationActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#0B0C0F"));
        TextView log = new TextView(this);
        log.setTextColor(Color.parseColor("#34E5C0"));
        log.setPadding(48, 32, 48, 0);
        log.setText("Updating Linux environment...");
        root.addView(new ProgressBar(this));
        root.addView(log);
        setContentView(root);

        final Intent next = new Intent(getIntent()).setClass(this, MainActivity.class);
        new Thread(() -> {
            try {
                new EnvironmentInstaller(getApplicationContext(), new DatabaseHelper(this), new EnvironmentInstaller.Listener() {
                    public void onLog(String l) { runOnUiThread(() -> log.setText(l)); }
                    public void onStatus(String m, String c) { }
                }).migrate();
            } catch (Exception e) {
                // Terminal keeps working without the migration; it is retried on the next launch.
                runOnUiThread(() -> log.setText("Environment update failed: " + e.getMessage()));
                try { Thread.sleep(2500); } catch (InterruptedException ignored) { }
            }
            runOnUiThread(() -> { startActivity(next); finish(); });
        }).start();
    }
}
