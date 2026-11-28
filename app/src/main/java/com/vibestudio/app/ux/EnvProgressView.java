package com.vibestudio.app.ux;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.vibestudio.app.R;

/**
 * Look of the "Installing Environment" screen: emoji, title, colored status line and a log window
 * with a Copy Logs button. Used by onboarding step 2 and by the environment upgrader.
 * All methods may be called from any thread.
 */
public class EnvProgressView extends LinearLayout {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView emoji, title, status, log;
    private ScrollView scroll;

    public EnvProgressView(Context c) { super(c); init(c); }
    public EnvProgressView(Context c, AttributeSet a) { super(c, a); init(c); }

    private void init(Context c) {
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        LayoutInflater.from(c).inflate(R.layout.view_env_progress, this, true);
        emoji = (TextView) findViewById(R.id.env_progress_emoji);
        title = (TextView) findViewById(R.id.env_progress_title);
        status = (TextView) findViewById(R.id.status_message);
        log = (TextView) findViewById(R.id.install_log_text);
        scroll = (ScrollView) findViewById(R.id.install_log_scroll);
        findViewById(R.id.btn_copy_logs).setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) {
                Context ctx = getContext();
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("VibeStudio environment log", log.getText()));
                    Toast.makeText(ctx, "Logs copied", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    public void setHeader(final String emojiText, final String titleText) {
        ui.post(new Runnable() { public void run() { emoji.setText(emojiText); title.setText(titleText); } });
    }

    public void setStatus(final String message, final String colorHex) {
        ui.post(new Runnable() { public void run() { status.setText(message); status.setTextColor(Color.parseColor(colorHex)); } });
    }

    public void appendLog(final String line) {
        ui.post(new Runnable() {
            public void run() {
                log.append(line + "\n");
                scroll.post(new Runnable() { public void run() { scroll.fullScroll(View.FOCUS_DOWN); } });
            }
        });
    }

    public CharSequence getLogText() { return log.getText(); }
}
