package com.vibestudio.app.activity;

import com.vibestudio.app.R;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.logging.CrashHandler;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.fragments.*;
import com.vibestudio.app.git.GitManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.InputType;
import android.widget.EditText;

import com.libtermux.LibTermux;
import com.libtermux.TermuxConfig;
import com.libtermux.LogLevel;
import com.libtermux.bootstrap.InstallState;

import android.widget.Toast;
import com.vibestudio.app.util.IntentUtils;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.Dispatchers;
import kotlinx.coroutines.flow.Flow;
import kotlinx.coroutines.flow.FlowCollector;

public class OnboardingActivity extends Activity {
    
    


    private static final String TAG = "OnboardingActivity";

    private int mCurrentStep = 1;
    private boolean mIsInstalling = false;
    private boolean mIsInstalled = false;

    private View mStep1Layout;
    private View mStep2Layout;
    private View mStep3Layout;

    private TextView mStep1Indicator;
    private TextView mStep2Indicator;
    private TextView mStep3Indicator;

    private TextView mStep1Title;
    private TextView mStep2Title;
    private TextView mStep3Title;

    private Button mBtnConfigGitUser;
    private TextView mTxtGitUserCheckmark;
    private TextView mTxtGitUserCredentials;
    private Button mBtnConfigSshKeys;
    private TextView mTxtSshKeysCheckmark;
    private EditText mTxtSshPublicKey;
    private Button mBtnCopySshKey;

    private TextView mStatusMessage;
    private TextView mInstallLogText;
    private ScrollView mInstallLogScroll;

    private Button mBtnBack;
    private Button mBtnNext;

    private Handler mHandler;
    private DatabaseHelper mDbHelper;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        try {
            mDbHelper = new DatabaseHelper(this);

            Intent launchIntent = getIntent();
            boolean isShareOrView = IntentUtils.isShareOrViewIntent(launchIntent);

            if (mDbHelper.isEnvInitialized()) {
                String storedPrefix = mDbHelper.getSetting("env_prefix");
                File expectedUsrDir = new File(getFilesDir(), "usr");
                if (storedPrefix != null && new File(storedPrefix).getAbsolutePath().equals(expectedUsrDir.getAbsolutePath())) {
                    if (com.vibestudio.app.env.EnvironmentUpgrader.needsUpgrade(this)) {
                        runEnvironmentUpgrade(launchIntent);
                        return;
                    }
                    navigateToMain(launchIntent);
                    return;
                }

                // Invalid or legacy path (e.g., libtermux/usr), invalidate readiness flag so onboarding completes migration
                mDbHelper.setEnvInitialized(false);
            }

            if (isShareOrView) {
                Toast.makeText(this, "VibeStudio Browser is not ready", Toast.LENGTH_SHORT).show();
            }

            setContentView(R.layout.activity_onboarding);

            mHandler = new Handler(Looper.getMainLooper());

            mStep1Layout = findViewById(R.id.step1_layout);
            mStep2Layout = findViewById(R.id.step2_layout);
            mStep3Layout = findViewById(R.id.step3_layout);

            mStep1Indicator = (TextView) findViewById(R.id.step1_indicator);
            mStep2Indicator = (TextView) findViewById(R.id.step2_indicator);
            mStep3Indicator = (TextView) findViewById(R.id.step3_indicator);

            mStep1Title = (TextView) findViewById(R.id.step1_title);
            mStep2Title = (TextView) findViewById(R.id.step2_title);
            mStep3Title = (TextView) findViewById(R.id.step3_title);

            mBtnConfigGitUser = (Button) findViewById(R.id.btn_config_git_user);
            mTxtGitUserCheckmark = (TextView) findViewById(R.id.txt_git_user_checkmark);
            mTxtGitUserCredentials = (TextView) findViewById(R.id.txt_git_user_credentials);
            mBtnConfigSshKeys = (Button) findViewById(R.id.btn_config_ssh_keys);
            mTxtSshKeysCheckmark = (TextView) findViewById(R.id.txt_ssh_keys_checkmark);
            mTxtSshPublicKey = (EditText) findViewById(R.id.txt_ssh_public_key);
            mBtnCopySshKey = (Button) findViewById(R.id.btn_copy_ssh_key);

            if (mBtnCopySshKey != null) {
                mBtnCopySshKey.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        copySshPublicKeyToClipboard();
                    }
                });
            }

            if (mBtnConfigGitUser != null) {
                mBtnConfigGitUser.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onConfigureGitUserRequested();
                    }
                });
            }

            if (mBtnConfigSshKeys != null) {
                mBtnConfigSshKeys.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onConfigureSshKeysRequested();
                    }
                });
            }

            mStatusMessage = (TextView) findViewById(R.id.status_message);
            mInstallLogText = (TextView) findViewById(R.id.install_log_text);
            mInstallLogScroll = (ScrollView) findViewById(R.id.install_log_scroll);

            mBtnBack = (Button) findViewById(R.id.btn_back);
            mBtnNext = (Button) findViewById(R.id.btn_next);

            updateStepUi();

            mBtnNext.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mCurrentStep < 3) {
                        if (mCurrentStep == 2 && !mIsInstalled) {
                            return;
                        }
                        mCurrentStep++;
                        updateStepUi();
                        if (mCurrentStep == 2 && !mIsInstalled && !mIsInstalling) {
                            installTermux2ndStep();
                        } else if (mCurrentStep == 3) {
                            configureGit3rdStep();
                        }
                    } else if (mCurrentStep == 3) {
                        navigateToMain();
                    }
                }
            });

            mBtnBack.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mCurrentStep == 3) {
                        navigateToMain();
                    } else if (mCurrentStep > 1 && !mIsInstalling) {
                        mCurrentStep--;
                        updateStepUi();
                    }
                }
            });
        } catch (Throwable t) {
            CrashHandler.getInstance().logError("OnboardingActivity", "Error in onCreate", t);
            throw t;
        }
    }

    private void updateStepUi() {
        mStep1Layout.setVisibility(mCurrentStep == 1 ? View.VISIBLE : View.GONE);
        mStep2Layout.setVisibility(mCurrentStep == 2 ? View.VISIBLE : View.GONE);
        mStep3Layout.setVisibility(mCurrentStep == 3 ? View.VISIBLE : View.GONE);

        updateIndicator(mStep1Indicator, mStep1Title, mCurrentStep == 1, mCurrentStep > 1);
        updateIndicator(mStep2Indicator, mStep2Title, mCurrentStep == 2, mCurrentStep > 2 || mIsInstalled);
        if (mStep3Indicator != null && mStep3Title != null) {
            updateIndicator(mStep3Indicator, mStep3Title, mCurrentStep == 3, false);
        }

        if (mCurrentStep == 3) {
            mBtnBack.setText("Later");
            mBtnBack.setVisibility(View.VISIBLE);
        } else {
            mBtnBack.setText("Back");
            mBtnBack.setVisibility(mCurrentStep > 1 && !mIsInstalling ? View.VISIBLE : View.INVISIBLE);
        }

        if (mCurrentStep == 1) {
            mBtnNext.setText("Next");
            mBtnNext.setEnabled(true);
        } else if (mCurrentStep == 2) {
            if (mIsInstalled) {
                mBtnNext.setText("Next");
                mBtnNext.setEnabled(true);
            } else {
                mBtnNext.setText("Installing...");
                mBtnNext.setEnabled(false);
            }
        } else if (mCurrentStep == 3) {
            mBtnNext.setText("Finish & Launch");
        }
    }

    public void configureGit3rdStep() {
        if (!mIsInstalled) return;

        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean gitUserConfigured = GitManager.getInstance().isGitUserConfigured(OnboardingActivity.this);
                final boolean sshKeysConfigured = GitManager.getInstance().isSshKeyConfigured(OnboardingActivity.this);
                final String gitUserName = GitManager.getInstance().getGitUserName(OnboardingActivity.this);
                final String gitUserEmail = GitManager.getInstance().getGitUserEmail(OnboardingActivity.this);
                final String pubKey = GitManager.getInstance().getSshPublicKey(OnboardingActivity.this);

                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (mStep3Indicator != null && mStep3Title != null) {
                            updateIndicator(mStep3Indicator, mStep3Title, mCurrentStep == 3, gitUserConfigured);
                        }

                        if (mBtnConfigGitUser != null) {
                            if (gitUserConfigured) {
                                mBtnConfigGitUser.setText("Configured");
                                mBtnConfigGitUser.setEnabled(false);
                                mBtnConfigGitUser.setBackgroundResource(R.drawable.bg_btn_secondary);
                            } else {
                                mBtnConfigGitUser.setText("Configure");
                                mBtnConfigGitUser.setEnabled(true);
                                mBtnConfigGitUser.setBackgroundResource(R.drawable.bg_btn_primary);
                            }
                        }

                        if (mTxtGitUserCheckmark != null) {
                            mTxtGitUserCheckmark.setVisibility(gitUserConfigured ? View.VISIBLE : View.GONE);
                        }

                        if (mTxtGitUserCredentials != null) {
                            if (gitUserConfigured && gitUserName != null && !gitUserName.isEmpty() && gitUserEmail != null && !gitUserEmail.isEmpty()) {
                                mTxtGitUserCredentials.setText("👤 " + gitUserName + " <" + gitUserEmail + ">");
                                mTxtGitUserCredentials.setVisibility(View.VISIBLE);
                            } else {
                                mTxtGitUserCredentials.setVisibility(View.GONE);
                            }
                        }

                        if (mBtnConfigSshKeys != null) {
                            if (sshKeysConfigured) {
                                mBtnConfigSshKeys.setText("Configured");
                                mBtnConfigSshKeys.setEnabled(false);
                                mBtnConfigSshKeys.setBackgroundResource(R.drawable.bg_btn_secondary);
                            } else {
                                mBtnConfigSshKeys.setText("Configure");
                                mBtnConfigSshKeys.setEnabled(true);
                                mBtnConfigSshKeys.setBackgroundResource(R.drawable.bg_btn_primary);
                            }
                        }

                        if (mTxtSshKeysCheckmark != null) {
                            mTxtSshKeysCheckmark.setVisibility(sshKeysConfigured ? View.VISIBLE : View.GONE);
                        }

                        if (mTxtSshPublicKey != null) {
                            if (pubKey != null && !pubKey.trim().isEmpty()) {
                                mTxtSshPublicKey.setText(pubKey);
                            } else {
                                mTxtSshPublicKey.setText("not configured");
                            }
                        }

                        if (mCurrentStep == 3) {
                            if (gitUserConfigured) {
                                mBtnNext.setEnabled(true);
                                mBtnNext.setBackgroundResource(R.drawable.bg_btn_primary);
                            } else {
                                mBtnNext.setEnabled(false);
                                mBtnNext.setBackgroundResource(R.drawable.bg_btn_secondary);
                            }
                        }
                    }
                });
            }
        }).start();
    }

    public void onConfigureGitUserRequested() {
        if (!mIsInstalled) {
            Toast.makeText(this, "Environment is not installed yet", Toast.LENGTH_SHORT).show();
            return;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        builder.setTitle("Configure Git User");

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(40, 20, 40, 20);

        final EditText inputName = new EditText(this);
        inputName.setHint("Name (e.g. John Doe)");
        inputName.setTextColor(Color.WHITE);
        inputName.setHintTextColor(Color.GRAY);
        layout.addView(inputName);

        final EditText inputEmail = new EditText(this);
        inputEmail.setHint("Email (e.g. john@example.com)");
        inputEmail.setTextColor(Color.WHITE);
        inputEmail.setHintTextColor(Color.GRAY);
        inputEmail.setInputType(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        layout.addView(inputEmail);

        String currentName = GitManager.getInstance().getGitUserName(this);
        String currentEmail = GitManager.getInstance().getGitUserEmail(this);
        if (currentName != null && !currentName.isEmpty()) {
            inputName.setText(currentName);
        }
        if (currentEmail != null && !currentEmail.isEmpty()) {
            inputEmail.setText(currentEmail);
        }

        builder.setView(layout);

        builder.setPositiveButton("Save", (dialog, which) -> {
            String name = inputName.getText().toString().trim();
            String email = inputEmail.getText().toString().trim();

            if (name.isEmpty() || email.isEmpty()) {
                Toast.makeText(OnboardingActivity.this, "Please fill in both name and email", Toast.LENGTH_SHORT).show();
                return;
            }

            Toast.makeText(OnboardingActivity.this, "Configuring Git credentials...", Toast.LENGTH_SHORT).show();
            GitManager.getInstance().setGitCredentials(OnboardingActivity.this, name, email, null, (success, output) -> {
                runOnUiThread(() -> {
                    boolean isConfigured = GitManager.getInstance().isGitUserConfigured(OnboardingActivity.this);
                    if (success || isConfigured) {
                        Toast.makeText(OnboardingActivity.this, "Git credentials saved!", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(OnboardingActivity.this, "Failed to set Git credentials: " + output, Toast.LENGTH_LONG).show();
                    }
                    configureGit3rdStep();
                });
            });
        });

        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.cancel());

        builder.show();
    }

    public void onConfigureSshKeysRequested() {
        if (!mIsInstalled) {
            Toast.makeText(this, "Environment is not installed yet", Toast.LENGTH_SHORT).show();
            return;
        }

        if (GitManager.getInstance().isSshKeyConfigured(this)) {
            Toast.makeText(this, "SSH Key is already configured", Toast.LENGTH_SHORT).show();
            return;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        builder.setTitle("Generate SSH Key");

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(40, 20, 40, 20);

        TextView message = new TextView(this);
        message.setText("Generate a new ed25519 SSH key pair for remote Git authentication.");
        message.setTextColor(Color.LTGRAY);
        message.setTextSize(13);
        message.setPadding(0, 0, 0, 20);
        layout.addView(message);

        final EditText inputComment = new EditText(this);
        inputComment.setHint("Comment / Hostname (e.g. vibestudio@termux)");
        inputComment.setText("vibestudio@termux");
        inputComment.setTextColor(Color.WHITE);
        inputComment.setHintTextColor(Color.GRAY);
        layout.addView(inputComment);

        final EditText inputPassphrase = new EditText(this);
        inputPassphrase.setHint("Passphrase (optional)");
        inputPassphrase.setTextColor(Color.WHITE);
        inputPassphrase.setHintTextColor(Color.GRAY);
        inputPassphrase.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        layout.addView(inputPassphrase);

        builder.setView(layout);

        builder.setPositiveButton("Generate", (dialog, which) -> {
            String comment = inputComment.getText().toString().trim();
            String passphrase = inputPassphrase.getText().toString();
            Toast.makeText(OnboardingActivity.this, "Generating SSH key...", Toast.LENGTH_SHORT).show();
            GitManager.getInstance().generateSshKey(OnboardingActivity.this, passphrase, comment, (success, output) -> {
                runOnUiThread(() -> {
                    if (success || GitManager.getInstance().isSshKeyConfigured(OnboardingActivity.this)) {
                        Toast.makeText(OnboardingActivity.this, "SSH key generated!", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(OnboardingActivity.this, "Failed to generate SSH key", Toast.LENGTH_SHORT).show();
                    }
                    configureGit3rdStep();
                });
            });
        });

        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    private void updateIndicator(TextView indicator, TextView title, boolean isActive, boolean isDone) {
        if (isActive) {
            indicator.setBackgroundResource(R.drawable.bg_step_circle_active);
            indicator.setTextColor(Color.WHITE);
            title.setTextColor(Color.WHITE);
            title.setTypeface(null, Typeface.BOLD);
        } else if (isDone) {
            indicator.setBackgroundResource(R.drawable.bg_step_circle_active);
            indicator.setTextColor(Color.WHITE);
            title.setTextColor(Color.parseColor("#AAAAAA"));
            title.setTypeface(null, Typeface.NORMAL);
        } else {
            indicator.setBackgroundResource(R.drawable.bg_step_circle_inactive);
            indicator.setTextColor(Color.parseColor("#888888"));
            title.setTextColor(Color.parseColor("#666666"));
            title.setTypeface(null, Typeface.NORMAL);
        }
    }

    private void appendLog(final String text) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                mInstallLogText.append(text + "\n");
                if (mInstallLogScroll != null) {
                    mInstallLogScroll.post(new Runnable() {
                        @Override
                        public void run() {
                            mInstallLogScroll.fullScroll(View.FOCUS_DOWN);
                        }
                    });
                }
            }
        });
    }

    private void setStatusMessage(final String message, final String colorHex) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                mStatusMessage.setText(message);
                mStatusMessage.setTextColor(Color.parseColor(colorHex));
            }
        });
    }

    private void installTermux2ndStep() {
        mIsInstalling = true;
        mBtnBack.setVisibility(View.INVISIBLE);
        mBtnNext.setEnabled(false);

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    new com.vibestudio.app.env.EnvironmentInstaller(getApplicationContext(), mDbHelper, new com.vibestudio.app.env.EnvironmentInstaller.Listener() {
                        public void onLog(String l) { appendLog(l); }
                        public void onStatus(String m, String c) { setStatusMessage(m, c); }
                    }).install();
                    
                    GitManager.getInstance().ensureGitSession(OnboardingActivity.this);

                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            mIsInstalling = false;
                            mIsInstalled = true;
                            mStatusMessage.setText("LibTermux Linux Environment installed!");
                            mStatusMessage.setTextColor(Color.parseColor("#10B981"));
                            updateStepUi();
                        }
                    });

                } catch (Exception e) {
                    final String err = e.getMessage();
                    CrashHandler.getInstance().logError("OnboardingActivity", "Error during environment installation", e);
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            mIsInstalling = false;
                            mStatusMessage.setText("Installation error: " + err);
                            mStatusMessage.setTextColor(Color.parseColor("#EF4444"));
                            appendLog("[error] " + err);
                        }
                    });
                }
            }
        }).start();
    }

    /** Runs pending environment migrations (assets/migrations/N.sh) on the shared EnvProgressView, then opens the main UI. */
    private void runEnvironmentUpgrade(final Intent launchIntent) {
        mHandler = new Handler(Looper.getMainLooper());
        final com.vibestudio.app.ux.EnvProgressView progress = new com.vibestudio.app.ux.EnvProgressView(this);
        progress.setHeader("🐧", "Updating Environment");
        progress.setStatus("Applying environment migrations...", "#3B82F6");
        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(Color.parseColor("#121212"));
        root.setGravity(android.view.Gravity.CENTER);
        root.setPadding(70, 70, 70, 70);
        root.setFitsSystemWindows(true);
        root.addView(progress, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        final com.vibestudio.app.env.EnvironmentUpgrader upgrader = new com.vibestudio.app.env.EnvironmentUpgrader(this, mDbHelper,
                new com.vibestudio.app.env.EnvironmentInstaller.Listener() {
                    public void onLog(String line) { progress.appendLog(line); }
                    public void onStatus(String message, String colorHex) { progress.setStatus(message, colorHex); }
                });
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    upgrader.upgrade();
                    progress.setStatus("Environment updated!", "#10B981");
                    mHandler.post(new Runnable() { public void run() { navigateToMain(launchIntent); } });
                } catch (final Exception e) {
                    CrashHandler.getInstance().logError("OnboardingActivity", "Environment upgrade failed", e);
                    progress.appendLog("[error] " + e.getMessage());
                    progress.setStatus("Update error: " + e.getMessage() + " (tap to continue, will retry on next start)", "#EF4444");
                    mHandler.post(new Runnable() {
                        public void run() {
                            progress.setOnClickListener(new View.OnClickListener() {
                                public void onClick(View v) { navigateToMain(launchIntent); }
                            });
                        }
                    });
                }
            }
        }).start();
    }




    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (IntentUtils.isShareOrViewIntent(intent)) {
            if (mDbHelper != null && mDbHelper.isEnvInitialized()) {
                navigateToMain(intent);
            } else {
                Toast.makeText(this, "VibeStudio Browser is not ready", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void navigateToMain() {
        navigateToMain(getIntent());
    }

    private void navigateToMain(Intent originalIntent) {
        if (mDbHelper != null) {
            mDbHelper.setEnvInitialized(true);
        }
        Intent intent = new Intent(OnboardingActivity.this, MainActivity.class);
        if (originalIntent != null) {
            if (originalIntent.getAction() != null) {
                intent.setAction(originalIntent.getAction());
            }
            if (originalIntent.getData() != null) {
                intent.setData(originalIntent.getData());
            }
            if (originalIntent.getExtras() != null) {
                intent.putExtras(originalIntent.getExtras());
            }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
        finish();
    }


    public void copySshPublicKeyToClipboard() {
        if (!mIsInstalled) {
            Toast.makeText(this, "No SSH key configured to copy", Toast.LENGTH_SHORT).show();
            return;
        }
        String pubKey = GitManager.getInstance().getSshPublicKey(this);
        if (pubKey != null && !pubKey.trim().isEmpty()) {
            try {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData clip = ClipData.newPlainText("SSH Public Key", pubKey);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(clip);
                    Toast.makeText(this, "SSH public key copied to clipboard", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Toast.makeText(this, "Failed to copy SSH key", Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(this, "No SSH key configured to copy", Toast.LENGTH_SHORT).show();
        }
    }

}