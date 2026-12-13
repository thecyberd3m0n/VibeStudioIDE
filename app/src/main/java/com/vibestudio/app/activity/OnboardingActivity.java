package com.vibestudio.app.activity;

import com.vibestudio.app.R;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.logging.CrashHandler;
import com.vibestudio.app.fragments.*;
import com.vibestudio.app.git.GitManager;
import com.vibestudio.app.ui.VibeButton;
import com.vibestudio.app.ui.VibeCheckBox;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.InputType;
import android.widget.EditText;


import android.widget.Toast;
import com.vibestudio.app.util.IntentUtils;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;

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
    private boolean mInstallFailed = false;
    private long mInstallStartMs = 0L;
    private final SpannableStringBuilder mInstallLogBuilder = new SpannableStringBuilder();
    private int mLastLogLineStart = -1;
    private int mLastLogLineEnd = -1;
    private boolean mLastLogLineIsError = false;

    private View mStep1Layout;
    private View mLegacyStepsContainer;
    private View mStep2Layout;
    private View mStep3Layout;
    private VibeButton mBtnInstallDebian;
    private VibeButton mBtnStep2Action;
    private VibeCheckBox mCheckboxTos;
    private ObjectAnimator mStep1CursorAnimator;
    private ObjectAnimator mStep2CursorAnimator;
    private View mStatusBadgeContainer;
    private View mStatusBadgeDot;
    private TextView mStatusBadgeText;
    private View mStep2Cursor;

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
                if (new File(getFilesDir(), "debian-fs/usr/bin/bash").exists()) {
                    navigateToMain(launchIntent);
                    return;
                }
                // Legacy Termux-style environment (or missing rootfs): redo onboarding to install Debian.
                mDbHelper.setEnvInitialized(false);
            }


            if (isShareOrView) {
                Toast.makeText(this, R.string.onboarding_browser_not_ready, Toast.LENGTH_SHORT).show();
            }

            setContentView(R.layout.activity_onboarding);

            Window window = getWindow();
            if (window != null) {
                int bgColor = Color.parseColor("#0B0C0F");
                window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bgColor));
                window.setStatusBarColor(bgColor);
                window.setNavigationBarColor(bgColor);
            }

            mHandler = new Handler(Looper.getMainLooper());

            mStep1Layout = findViewById(R.id.step1_layout);
            mLegacyStepsContainer = findViewById(R.id.legacy_steps_container);
            mStep2Layout = findViewById(R.id.step2_layout);
            mStep3Layout = findViewById(R.id.step3_layout);

            applyAccentWord(findViewById(R.id.onboarding_hero_title),
                    R.string.onboarding_step1_headline, R.string.onboarding_step1_headline_accent);
            applyAccentWord(findViewById(R.id.onboarding_step2_title),
                    R.string.onboarding_step2_headline, R.string.onboarding_step2_headline_accent);

            View workspaceCard = findViewById(R.id.workspace_preview_card);
            if (workspaceCard != null) {
                workspaceCard.setClipToOutline(true);
            }

            mStep1CursorAnimator = startCursorBlink(findViewById(R.id.onboarding_cursor));
            mStep2Cursor = findViewById(R.id.step2_cursor);
            mStep2CursorAnimator = startCursorBlink(mStep2Cursor);

            mStatusBadgeContainer = findViewById(R.id.status_badge_container);
            mStatusBadgeDot = findViewById(R.id.status_badge_dot);
            mStatusBadgeText = findViewById(R.id.status_badge_text);

            View btnCopyLogs = findViewById(R.id.btn_copy_logs);
            if (btnCopyLogs != null) {
                btnCopyLogs.setOnClickListener(v -> copyInstallLogsToClipboard());
            }

            mBtnStep2Action = findViewById(R.id.btn_step2_action);
            if (mBtnStep2Action != null) {
                mBtnStep2Action.setOnClickListener(v -> {
                    if (mIsInstalled) {
                        mCurrentStep = 3;
                        updateStepUi();
                        configureGit3rdStep();
                    } else if (!mIsInstalling) {
                        installTermux2ndStep();
                    }
                });
            }

            mCheckboxTos = findViewById(R.id.checkbox_tos);
            if (mCheckboxTos != null) {
                String tosFull = getString(R.string.onboarding_tos_acknowledge);
                String tosLink = getString(R.string.onboarding_tos_link);
                SpannableString tosSpan = new SpannableString(tosFull);
                int linkStart = tosFull.indexOf(tosLink);
                if (linkStart >= 0) {
                    tosSpan.setSpan(new ClickableSpan() {
                        @Override
                        public void onClick(@NonNull View widget) {
                            showTermsOfServiceDialog();
                        }

                        @Override
                        public void updateDrawState(@NonNull TextPaint ds) {
                            ds.setColor(Color.parseColor("#A374FF"));
                            ds.setUnderlineText(true);
                        }
                    }, linkStart, linkStart + tosLink.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                mCheckboxTos.setText(tosSpan);
                TextView txtTos = mCheckboxTos.getLabelView();
                txtTos.setMovementMethod(LinkMovementMethod.getInstance());
                txtTos.setHighlightColor(Color.TRANSPARENT);
                mCheckboxTos.setOnCheckedChangeListener((buttonView, isChecked) -> {
                    if (mBtnInstallDebian != null) {
                        mBtnInstallDebian.setEnabled(isChecked);
                    }
                });
            }

            mBtnInstallDebian = findViewById(R.id.btn_install_debian);
            if (mBtnInstallDebian != null) {
                mBtnInstallDebian.setEnabled(mCheckboxTos != null && mCheckboxTos.isChecked());
                mBtnInstallDebian.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (mCheckboxTos != null && !mCheckboxTos.isChecked()) {
                            return;
                        }
                        mCurrentStep = 2;
                        updateStepUi();
                        if (!mIsInstalled && !mIsInstalling) {
                            installTermux2ndStep();
                        }
                    }
                });
            }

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

    @Override
    protected void onDestroy() {
        if (mStep1CursorAnimator != null) {
            mStep1CursorAnimator.cancel();
        }
        if (mStep2CursorAnimator != null) {
            mStep2CursorAnimator.cancel();
        }
        super.onDestroy();
    }

    private void applyAccentWord(@Nullable TextView target, int headlineRes, int accentRes) {
        if (target == null) return;
        String headline = getString(headlineRes);
        String accentWord = getString(accentRes);
        SpannableString span = new SpannableString(headline);
        int start = headline.indexOf(accentWord);
        if (start >= 0) {
            span.setSpan(new ForegroundColorSpan(Color.parseColor("#A374FF")),
                    start, start + accentWord.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        target.setText(span);
    }

    @Nullable
    private ObjectAnimator startCursorBlink(@Nullable View cursorView) {
        if (cursorView == null) return null;
        ObjectAnimator animator = ObjectAnimator.ofFloat(cursorView, "alpha", 1f, 0.15f);
        animator.setDuration(650);
        animator.setRepeatMode(ValueAnimator.REVERSE);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.start();
        return animator;
    }

    private void copyInstallLogsToClipboard() {
        if (mInstallLogText == null) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(
                    getString(R.string.onboarding_logs_clip_label),
                    mInstallLogText.getText()));
            Toast.makeText(this, R.string.onboarding_logs_copied, Toast.LENGTH_SHORT).show();
        }
    }

    private void showTermsOfServiceDialog() {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.onboarding_tos_dialog_title)
                .setMessage(R.string.onboarding_tos_dialog_message)
                .setPositiveButton(R.string.onboarding_tos_accept, (dialog, which) -> {
                    if (mCheckboxTos != null) {
                        mCheckboxTos.setChecked(true);
                    }
                })
                .setNegativeButton(R.string.onboarding_tos_close, null)
                .show();
    }

    private void updateStatusBadge(boolean isError, boolean isCompleted) {
        if (mStatusBadgeContainer == null || mStatusBadgeDot == null || mStatusBadgeText == null) {
            return;
        }
        if (isError) {
            mStatusBadgeContainer.setBackgroundResource(R.drawable.bg_status_pill_error);
            mStatusBadgeDot.setBackgroundResource(R.drawable.dot_error);
            mStatusBadgeText.setText(R.string.onboarding_status_error);
            mStatusBadgeText.setTextColor(Color.parseColor("#F87171"));
        } else {
            mStatusBadgeContainer.setBackgroundResource(R.drawable.bg_status_pill_progress);
            mStatusBadgeDot.setBackgroundResource(R.drawable.dot_teal);
            mStatusBadgeText.setText(isCompleted
                    ? R.string.onboarding_status_completed
                    : R.string.onboarding_status_in_progress);
            mStatusBadgeText.setTextColor(Color.parseColor("#34E5C0"));
        }
    }

    private void updateStepUi() {
        mStep1Layout.setVisibility(mCurrentStep == 1 ? View.VISIBLE : View.GONE);
        mStep2Layout.setVisibility(mCurrentStep == 2 ? View.VISIBLE : View.GONE);
        if (mLegacyStepsContainer != null) {
            mLegacyStepsContainer.setVisibility(mCurrentStep == 3 ? View.VISIBLE : View.GONE);
        }
        mStep3Layout.setVisibility(mCurrentStep == 3 ? View.VISIBLE : View.GONE);

        updateIndicator(mStep1Indicator, mStep1Title, mCurrentStep == 1, mCurrentStep > 1);
        updateIndicator(mStep2Indicator, mStep2Title, mCurrentStep == 2, mCurrentStep > 2 || mIsInstalled);
        if (mStep3Indicator != null && mStep3Title != null) {
            updateIndicator(mStep3Indicator, mStep3Title, mCurrentStep == 3, false);
        }

        if (mCurrentStep == 2) {
            updateStatusBadge(mInstallFailed, mIsInstalled);
            if (mStep2Cursor != null) {
                mStep2Cursor.setVisibility(mIsInstalled || mInstallFailed ? View.GONE : View.VISIBLE);
            }
            if (mBtnStep2Action != null) {
                if (mIsInstalled) {
                    mBtnStep2Action.setText(R.string.onboarding_btn_continue);
                    mBtnStep2Action.setVisibility(View.VISIBLE);
                } else if (mInstallFailed) {
                    mBtnStep2Action.setText(R.string.onboarding_btn_retry);
                    mBtnStep2Action.setVisibility(View.VISIBLE);
                } else {
                    mBtnStep2Action.setVisibility(View.GONE);
                }
            }
        }

        if (mCurrentStep == 3) {
            mBtnBack.setText(R.string.onboarding_btn_later);
            mBtnBack.setVisibility(View.VISIBLE);
        } else {
            mBtnBack.setText(R.string.onboarding_btn_back);
            mBtnBack.setVisibility(mCurrentStep > 1 && !mIsInstalling ? View.VISIBLE : View.INVISIBLE);
        }

        if (mCurrentStep == 1) {
            mBtnNext.setText(R.string.onboarding_btn_next);
            mBtnNext.setEnabled(true);
        } else if (mCurrentStep == 2) {
            if (mIsInstalled) {
                mBtnNext.setText(R.string.onboarding_btn_next);
                mBtnNext.setEnabled(true);
            } else {
                mBtnNext.setText(R.string.onboarding_btn_installing);
                mBtnNext.setEnabled(false);
            }
        } else if (mCurrentStep == 3) {
            mBtnNext.setText(R.string.onboarding_btn_finish_launch);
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
                                mBtnConfigGitUser.setText(R.string.onboarding_btn_configured);
                                mBtnConfigGitUser.setEnabled(false);
                                mBtnConfigGitUser.setBackgroundResource(R.drawable.bg_btn_secondary);
                            } else {
                                mBtnConfigGitUser.setText(R.string.onboarding_btn_configure);
                                mBtnConfigGitUser.setEnabled(true);
                                mBtnConfigGitUser.setBackgroundResource(R.drawable.bg_btn_primary);
                            }
                        }

                        if (mTxtGitUserCheckmark != null) {
                            mTxtGitUserCheckmark.setVisibility(gitUserConfigured ? View.VISIBLE : View.GONE);
                        }

                        if (mTxtGitUserCredentials != null) {
                            if (gitUserConfigured && gitUserName != null && !gitUserName.isEmpty() && gitUserEmail != null && !gitUserEmail.isEmpty()) {
                                mTxtGitUserCredentials.setText(getString(R.string.onboarding_git_user_credentials, gitUserName, gitUserEmail));
                                mTxtGitUserCredentials.setVisibility(View.VISIBLE);
                            } else {
                                mTxtGitUserCredentials.setVisibility(View.GONE);
                            }
                        }

                        if (mBtnConfigSshKeys != null) {
                            if (sshKeysConfigured) {
                                mBtnConfigSshKeys.setText(R.string.onboarding_btn_configured);
                                mBtnConfigSshKeys.setEnabled(false);
                                mBtnConfigSshKeys.setBackgroundResource(R.drawable.bg_btn_secondary);
                            } else {
                                mBtnConfigSshKeys.setText(R.string.onboarding_btn_configure);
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
                                mTxtSshPublicKey.setText(R.string.onboarding_ssh_not_configured);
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
            Toast.makeText(this, R.string.onboarding_env_not_installed, Toast.LENGTH_SHORT).show();
            return;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        builder.setTitle(R.string.onboarding_git_dialog_title);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(40, 20, 40, 20);

        final EditText inputName = new EditText(this);
        inputName.setHint(R.string.onboarding_git_name_hint);
        inputName.setTextColor(Color.WHITE);
        inputName.setHintTextColor(Color.GRAY);
        layout.addView(inputName);

        final EditText inputEmail = new EditText(this);
        inputEmail.setHint(R.string.onboarding_git_email_hint);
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

        builder.setPositiveButton(R.string.onboarding_btn_save, (dialog, which) -> {
            String name = inputName.getText().toString().trim();
            String email = inputEmail.getText().toString().trim();

            if (name.isEmpty() || email.isEmpty()) {
                Toast.makeText(OnboardingActivity.this, R.string.onboarding_git_fill_both, Toast.LENGTH_SHORT).show();
                return;
            }

            Toast.makeText(OnboardingActivity.this, R.string.onboarding_git_configuring, Toast.LENGTH_SHORT).show();
            GitManager.getInstance().setGitCredentials(OnboardingActivity.this, name, email, null, (success, output) -> {
                runOnUiThread(() -> {
                    boolean isConfigured = GitManager.getInstance().isGitUserConfigured(OnboardingActivity.this);
                    if (success || isConfigured) {
                        Toast.makeText(OnboardingActivity.this, R.string.onboarding_git_saved, Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(OnboardingActivity.this, getString(R.string.onboarding_git_failed, output), Toast.LENGTH_LONG).show();
                    }
                    configureGit3rdStep();
                });
            });
        });

        builder.setNegativeButton(R.string.onboarding_btn_cancel, (dialog, which) -> dialog.cancel());

        builder.show();
    }

    public void onConfigureSshKeysRequested() {
        if (!mIsInstalled) {
            Toast.makeText(this, R.string.onboarding_env_not_installed, Toast.LENGTH_SHORT).show();
            return;
        }

        if (GitManager.getInstance().isSshKeyConfigured(this)) {
            Toast.makeText(this, R.string.onboarding_ssh_already_configured, Toast.LENGTH_SHORT).show();
            return;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        builder.setTitle(R.string.onboarding_ssh_dialog_title);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(40, 20, 40, 20);

        TextView message = new TextView(this);
        message.setText(R.string.onboarding_ssh_dialog_message);
        message.setTextColor(Color.LTGRAY);
        message.setTextSize(13);
        message.setPadding(0, 0, 0, 20);
        layout.addView(message);

        final EditText inputComment = new EditText(this);
        inputComment.setHint(R.string.onboarding_ssh_comment_hint);
        inputComment.setText(R.string.onboarding_ssh_default_comment);
        inputComment.setTextColor(Color.WHITE);
        inputComment.setHintTextColor(Color.GRAY);
        layout.addView(inputComment);

        final EditText inputPassphrase = new EditText(this);
        inputPassphrase.setHint(R.string.onboarding_ssh_passphrase_hint);
        inputPassphrase.setTextColor(Color.WHITE);
        inputPassphrase.setHintTextColor(Color.GRAY);
        inputPassphrase.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        layout.addView(inputPassphrase);

        builder.setView(layout);

        builder.setPositiveButton(R.string.onboarding_btn_generate, (dialog, which) -> {
            String comment = inputComment.getText().toString().trim();
            String passphrase = inputPassphrase.getText().toString();
            Toast.makeText(OnboardingActivity.this, R.string.onboarding_ssh_generating, Toast.LENGTH_SHORT).show();
            GitManager.getInstance().generateSshKey(OnboardingActivity.this, passphrase, comment, (success, output) -> {
                runOnUiThread(() -> {
                    if (success || GitManager.getInstance().isSshKeyConfigured(OnboardingActivity.this)) {
                        Toast.makeText(OnboardingActivity.this, R.string.onboarding_ssh_generated, Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(OnboardingActivity.this, R.string.onboarding_ssh_failed, Toast.LENGTH_SHORT).show();
                    }
                    configureGit3rdStep();
                });
            });
        });

        builder.setNegativeButton(R.string.onboarding_btn_cancel, null);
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
                if (mInstallLogText == null) return;
                if (mInstallStartMs == 0L) {
                    mInstallStartMs = SystemClock.elapsedRealtime();
                }
                long elapsedSec = Math.max(0L, (SystemClock.elapsedRealtime() - mInstallStartMs) / 1000L);
                String timestamp = String.format(Locale.US, "%02d:%02d  ", elapsedSec / 60L, elapsedSec % 60L);

                // Dim the previous active line back to normal log text color
                if (mLastLogLineStart >= 0 && mLastLogLineEnd <= mInstallLogBuilder.length() && !mLastLogLineIsError) {
                    mInstallLogBuilder.setSpan(
                            new ForegroundColorSpan(Color.parseColor("#D2D7E2")),
                            mLastLogLineStart,
                            mLastLogLineEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }

                if (mInstallLogBuilder.length() > 0) {
                    mInstallLogBuilder.append('\n');
                }
                int tsStart = mInstallLogBuilder.length();
                mInstallLogBuilder.append(timestamp);
                mInstallLogBuilder.setSpan(
                        new ForegroundColorSpan(Color.parseColor("#585F70")),
                        tsStart,
                        mInstallLogBuilder.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

                boolean isError = text != null && text.startsWith("[error]");
                int msgStart = mInstallLogBuilder.length();
                mInstallLogBuilder.append(text != null ? text : "");
                int msgEnd = mInstallLogBuilder.length();
                mInstallLogBuilder.setSpan(
                        new ForegroundColorSpan(Color.parseColor(isError ? "#F87171" : "#34E5C0")),
                        msgStart,
                        msgEnd,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                int hangIndentPx = Math.round(mInstallLogText.getPaint().measureText(timestamp));
                mInstallLogBuilder.setSpan(
                        new LeadingMarginSpan.Standard(0, hangIndentPx),
                        tsStart,
                        msgEnd,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

                mLastLogLineStart = msgStart;
                mLastLogLineEnd = msgEnd;
                mLastLogLineIsError = isError;

                mInstallLogText.setText(mInstallLogBuilder);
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
                if (mStatusMessage == null) return;
                mStatusMessage.setText(message);
                boolean isError = "#EF4444".equalsIgnoreCase(colorHex);
                mStatusMessage.setTextColor(Color.parseColor(isError ? "#F87171" : "#F2F4F8"));
            }
        });
    }

    private void installTermux2ndStep() {
        mIsInstalling = true;
        mInstallFailed = false;
        mInstallStartMs = SystemClock.elapsedRealtime();
        mInstallLogBuilder.clear();
        mLastLogLineStart = -1;
        mLastLogLineEnd = -1;
        mLastLogLineIsError = false;
        if (mInstallLogText != null) {
            mInstallLogText.setText("");
        }
        if (mStatusMessage != null) {
            mStatusMessage.setText(R.string.onboarding_step2_status_preparing);
            mStatusMessage.setTextColor(Color.parseColor("#F2F4F8"));
        }
        updateStepUi();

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
                            mInstallFailed = false;
                            mStatusMessage.setText(R.string.onboarding_env_installed);
                            mStatusMessage.setTextColor(Color.parseColor("#F2F4F8"));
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
                            mInstallFailed = true;
                            mStatusMessage.setText(getString(R.string.onboarding_install_error, err));
                            mStatusMessage.setTextColor(Color.parseColor("#F87171"));
                            appendLog("[error] " + err);
                            updateStepUi();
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
                Toast.makeText(this, R.string.onboarding_browser_not_ready, Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, R.string.onboarding_ssh_none_to_copy, Toast.LENGTH_SHORT).show();
            return;
        }
        String pubKey = GitManager.getInstance().getSshPublicKey(this);
        if (pubKey != null && !pubKey.trim().isEmpty()) {
            try {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData clip = ClipData.newPlainText(getString(R.string.onboarding_ssh_clip_label), pubKey);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(clip);
                    Toast.makeText(this, R.string.onboarding_ssh_copied, Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Toast.makeText(this, R.string.onboarding_ssh_copy_failed, Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(this, R.string.onboarding_ssh_none_to_copy, Toast.LENGTH_SHORT).show();
        }
    }

}