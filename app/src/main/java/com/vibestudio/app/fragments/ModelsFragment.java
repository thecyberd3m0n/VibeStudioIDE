package com.vibestudio.app.fragments;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.vibestudio.app.R;
import com.vibestudio.app.chat.provider.AiProvider;
import com.vibestudio.app.chat.provider.GithubCopilotAiProvider;
import com.vibestudio.app.chat.router.AiRouter;
import com.vibestudio.app.db.DatabaseHelper;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.ui.VibeButton;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class ModelsFragment extends Fragment {

    private static final String TAG = "ModelsFragment";

    private DatabaseHelper mDbHelper;
    private LinearLayout mCardsContainer;

    private View mActiveCard;
    private TextView mTxtActiveModelName;
    private TextView mTxtActiveProviderName;
    private View mActiveStatusPill;
    private View mActiveStatusDot;
    private TextView mActiveStatusText;

    // Track collapse state per provider
    private final Map<String, Boolean> mExpandedState = new HashMap<>();
    // Providers whose model list has already been refreshed from the network this session.
    private final Set<String> mModelsRefreshed = new HashSet<>();

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getActivity() != null) {
            mDbHelper = new DatabaseHelper(getActivity().getApplicationContext());
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        final Context context = getContext();
        if (context == null) return null;

        View root = inflater.inflate(R.layout.fragment_models, container, false);

        TextView heroTitle = root.findViewById(R.id.models_hero_title);
        if (heroTitle != null) {
            String headline = getString(R.string.models_headline);
            String accent = getString(R.string.models_headline_accent);
            SpannableString span = new SpannableString(headline);
            int start = headline.indexOf(accent);
            if (start >= 0) {
                span.setSpan(new ForegroundColorSpan(context.getColor(R.color.vibe_accent_purple)),
                        start, start + accent.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            heroTitle.setText(span);
        }

        mActiveCard = root.findViewById(R.id.models_active_card);
        mTxtActiveModelName = root.findViewById(R.id.txt_active_model_name);
        mTxtActiveProviderName = root.findViewById(R.id.txt_active_provider_name);
        mActiveStatusPill = root.findViewById(R.id.models_active_status_pill);
        mActiveStatusDot = root.findViewById(R.id.models_active_status_dot);
        mActiveStatusText = root.findViewById(R.id.models_active_status_text);
        mCardsContainer = root.findViewById(R.id.models_cards_container);

        renderProviderCards(context);

        return root;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (getContext() != null) {
            renderProviderCards(getContext());
        }
    }

    private void renderProviderCards(final Context context) {
        if (mCardsContainer == null) return;
        mCardsContainer.removeAllViews();

        AiRouter router = AiRouter.getInstance();
        router.loadActiveState(context);

        List<AiProvider> providers = router.getProviders();
        String activeProviderName = router.getActiveProviderName();
        String activeApiKey = mDbHelper != null ? mDbHelper.getApiKey(activeProviderName) : null;
        boolean hasActiveKey = !TextUtils.isEmpty(activeApiKey);

        // Update top Active Model summary banner
        if (mTxtActiveModelName != null && mTxtActiveProviderName != null) {
            if (hasActiveKey) {
                String activeModel = router.getActiveModelName(activeProviderName);
                mTxtActiveModelName.setText(!TextUtils.isEmpty(activeModel) ? activeModel : activeProviderName);
                mTxtActiveProviderName.setText(getString(R.string.models_active_via, activeProviderName));
                if (mActiveCard != null) mActiveCard.setBackgroundResource(R.drawable.bg_vibe_card_active);
                if (mActiveStatusPill != null) mActiveStatusPill.setBackgroundResource(R.drawable.bg_status_pill_progress);
                if (mActiveStatusDot != null) mActiveStatusDot.setBackgroundResource(R.drawable.dot_teal);
                if (mActiveStatusText != null) {
                    mActiveStatusText.setText(R.string.models_status_ready);
                    mActiveStatusText.setTextColor(context.getColor(R.color.vibe_accent_teal));
                }
            } else {
                mTxtActiveModelName.setText(R.string.models_active_none);
                mTxtActiveProviderName.setText(R.string.models_active_none_subtitle);
                if (mActiveCard != null) mActiveCard.setBackgroundResource(R.drawable.bg_vibe_card);
                if (mActiveStatusPill != null) mActiveStatusPill.setBackgroundResource(R.drawable.bg_status_pill_error);
                if (mActiveStatusDot != null) mActiveStatusDot.setBackgroundResource(R.drawable.dot_error);
                if (mActiveStatusText != null) {
                    mActiveStatusText.setText(R.string.models_status_setup);
                    mActiveStatusText.setTextColor(context.getColor(R.color.vibe_error_red));
                }
            }
        }

        LayoutInflater inflater = LayoutInflater.from(context);
        float density = context.getResources().getDisplayMetrics().density;

        for (final AiProvider provider : providers) {
            final String pName = provider.getName();
            final String apiKey = mDbHelper != null ? mDbHelper.getApiKey(pName) : null;
            final boolean hasApiKey = !TextUtils.isEmpty(apiKey);
            final boolean isProviderActive = pName.equalsIgnoreCase(activeProviderName);
            final boolean isCopilot = provider instanceof GithubCopilotAiProvider;

            if (hasApiKey && !mExpandedState.containsKey(pName)) {
                mExpandedState.put(pName, true);
            }
            final boolean isExpanded = hasApiKey && Boolean.TRUE.equals(mExpandedState.get(pName));

            View cardView = inflater.inflate(R.layout.item_model_provider_card, mCardsContainer, false);
            cardView.setBackgroundResource(isProviderActive && hasApiKey
                    ? R.drawable.bg_vibe_card_active
                    : R.drawable.bg_vibe_card);

            View headerRow = cardView.findViewById(R.id.provider_header_row);
            View iconTile = cardView.findViewById(R.id.provider_icon_tile);
            ImageView iconView = cardView.findViewById(R.id.provider_icon);
            TextView providerTitle = cardView.findViewById(R.id.provider_title);
            View statusPill = cardView.findViewById(R.id.provider_status_pill);
            View statusDot = cardView.findViewById(R.id.provider_status_dot);
            TextView statusText = cardView.findViewById(R.id.provider_status_text);
            TextView modelCountText = cardView.findViewById(R.id.provider_model_count);
            Button btnAuth = cardView.findViewById(R.id.btn_provider_auth);
            final ImageView chevron = cardView.findViewById(R.id.provider_chevron);

            // Provider-specific icon tile styling
            if ("Gemini".equalsIgnoreCase(pName)) {
                iconTile.setBackgroundResource(R.drawable.bg_vibe_icon_tile_purple);
                iconView.setImageResource(R.drawable.ic_reasoning_sparkle);
            } else if ("Claude".equalsIgnoreCase(pName)) {
                iconTile.setBackgroundResource(R.drawable.bg_vibe_icon_tile_purple);
                iconView.setImageResource(R.drawable.ic_provider_claude);
            } else if (isCopilot) {
                iconTile.setBackgroundResource(R.drawable.bg_vibe_icon_tile_teal);
                iconView.setImageResource(R.drawable.ic_github_logo);
                iconView.setColorFilter(context.getColor(R.color.vibe_accent_teal), PorterDuff.Mode.SRC_IN);
            } else {
                iconTile.setBackgroundResource(R.drawable.bg_vibe_icon_tile_teal);
                iconView.setImageResource(R.drawable.ic_chat_sparkle);
            }

            providerTitle.setText(pName);
            chevron.setVisibility(hasApiKey ? View.VISIBLE : View.GONE);
            chevron.setRotation(isExpanded ? 180f : 0f);

            // Status pill & auth button
            if (hasApiKey) {
                if (isProviderActive) {
                    statusPill.setBackgroundResource(R.drawable.bg_status_pill_progress);
                    statusDot.setBackgroundResource(R.drawable.dot_teal);
                    statusText.setText(R.string.models_status_active);
                    statusText.setTextColor(context.getColor(R.color.vibe_accent_teal));
                } else {
                    statusPill.setBackgroundResource(R.drawable.bg_status_pill_neutral);
                    statusDot.setBackgroundResource(R.drawable.dot_teal);
                    statusText.setText(R.string.models_status_connected);
                    statusText.setTextColor(context.getColor(R.color.vibe_text_muted));
                }
                btnAuth.setText(R.string.models_btn_manage_key);
                btnAuth.setBackgroundResource(R.drawable.bg_vibe_button_pill_muted);
                btnAuth.setTextColor(context.getColor(R.color.vibe_text_muted));
            } else {
                statusPill.setBackgroundResource(R.drawable.bg_status_pill_error);
                statusDot.setBackgroundResource(R.drawable.dot_error);
                statusText.setText(R.string.models_status_key_required);
                statusText.setTextColor(context.getColor(R.color.vibe_error_red));

                btnAuth.setText(isCopilot ? R.string.models_btn_connect : R.string.models_btn_add_key);
                btnAuth.setBackgroundResource(R.drawable.bg_vibe_button_pill_teal);
                btnAuth.setTextColor(context.getColor(R.color.vibe_accent_teal));
            }

            btnAuth.setOnClickListener(v -> showApiKeyDialog(context, pName));

            // Billing & token budget strip (when configured)
            View metaStrip = cardView.findViewById(R.id.provider_meta_strip);
            TextView billingView = cardView.findViewById(R.id.provider_billing_info);
            View budgetSection = cardView.findViewById(R.id.provider_budget_section);
            TextView budgetLabel = cardView.findViewById(R.id.provider_budget_label);
            View budgetFill = cardView.findViewById(R.id.provider_budget_fill);
            View budgetEmpty = cardView.findViewById(R.id.provider_budget_empty);

            if (hasApiKey) {
                metaStrip.setVisibility(View.VISIBLE);
                billingView.setText(provider.getBillingInfo(apiKey));

                provider.fetchBudgetInfo(apiKey, new AiProvider.BudgetCallback() {
                    @Override
                    public void onSuccess(AiProvider.BudgetInfo budgetInfo) {
                        if (budgetInfo != null && getContext() != null) {
                            if (budgetInfo.getTotalBudget() > 0) {
                                router.setTokenBudget(getContext(), pName, (int) budgetInfo.getTotalBudget());
                            }
                            if (budgetInfo.getUsedTokens() > 0) {
                                int storedUsed = router.getUsedTokens(getContext(), pName);
                                if (budgetInfo.getUsedTokens() > storedUsed) {
                                    router.addUsedTokens(getContext(), pName, (int) (budgetInfo.getUsedTokens() - storedUsed));
                                }
                            }
                        }
                    }

                    @Override
                    public void onError(String errorMessage) {
                    }
                });

                long usedTokens = router.getUsedTokens(context, pName);
                long totalBudget = router.getTokenBudget(context, pName);
                if (totalBudget > 0) {
                    float usedRatio = Math.max(0f, Math.min(1f, (float) usedTokens / (float) totalBudget));
                    budgetSection.setVisibility(View.VISIBLE);
                    budgetLabel.setText(String.format(Locale.US, "%,d / %,d tokens used", usedTokens, totalBudget));

                    int fillColor = context.getColor((usedRatio > 0.9f) ? R.color.vibe_error_red
                            : (usedRatio > 0.7f) ? R.color.vibe_warn_amber
                            : R.color.vibe_accent_teal);
                    GradientDrawable fillDrawable = new GradientDrawable();
                    fillDrawable.setColor(fillColor);
                    fillDrawable.setCornerRadius(999f * density);
                    budgetFill.setBackground(fillDrawable);

                    LinearLayout.LayoutParams fillParams = (LinearLayout.LayoutParams) budgetFill.getLayoutParams();
                    fillParams.weight = usedRatio;
                    budgetFill.setLayoutParams(fillParams);

                    LinearLayout.LayoutParams emptyParams = (LinearLayout.LayoutParams) budgetEmpty.getLayoutParams();
                    emptyParams.weight = 1f - usedRatio;
                    budgetEmpty.setLayoutParams(emptyParams);
                } else {
                    budgetSection.setVisibility(View.GONE);
                }
            } else {
                metaStrip.setVisibility(View.GONE);
            }

            // Expandable models section (only shown when provider has an API key / token)
            final View modelsSection = cardView.findViewById(R.id.provider_models_section);
            View loadingView = cardView.findViewById(R.id.provider_models_loading);
            View modelsHeader = cardView.findViewById(R.id.provider_models_header);
            LinearLayout modelsList = cardView.findViewById(R.id.provider_models_list);

            modelsSection.setVisibility(isExpanded ? View.VISIBLE : View.GONE);

            View.OnClickListener toggleClickListener = v -> {
                if (!hasApiKey) {
                    showApiKeyDialog(context, pName);
                } else {
                    boolean newExpandedState = modelsSection.getVisibility() != View.VISIBLE;
                    mExpandedState.put(pName, newExpandedState);
                    modelsSection.setVisibility(newExpandedState ? View.VISIBLE : View.GONE);
                    chevron.setRotation(newExpandedState ? 180f : 0f);
                }
            };
            headerRow.setOnClickListener(toggleClickListener);
            providerTitle.setOnClickListener(toggleClickListener);

            if (hasApiKey) {
                List<String> availableModels = provider.getAvailableModels();
                if (availableModels.isEmpty()) {
                    loadingView.setVisibility(View.VISIBLE);
                    mModelsRefreshed.add(pName);
                    provider.fetchAvailableModels(apiKey, new AiProvider.ModelsCallback() {
                        @Override
                        public void onSuccess(List<String> models) {
                            if (getContext() != null) {
                                AiRouter.getInstance().saveCachedModels(getContext(), pName, models);
                                renderProviderCards(getContext());
                            }
                        }

                        @Override
                        public void onError(String errorMessage) {
                            if (getContext() != null) {
                                renderProviderCards(getContext());
                            }
                        }
                    });
                } else {
                    int count = availableModels.size();
                    modelCountText.setText(count == 1
                            ? getString(R.string.models_count_single)
                            : getString(R.string.models_count_plural, count));
                    modelCountText.setVisibility(View.VISIBLE);
                    modelsHeader.setVisibility(View.VISIBLE);

                    // getAvailableModels() falls back to the default model when nothing has been
                    // fetched yet, so refresh from the network once per session to get the real list.
                    if (!mModelsRefreshed.contains(pName)) {
                        mModelsRefreshed.add(pName);
                        final List<String> shownModels = availableModels;
                        provider.fetchAvailableModels(apiKey, new AiProvider.ModelsCallback() {
                            @Override
                            public void onSuccess(List<String> models) {
                                if (getContext() != null && models != null && !models.equals(shownModels)) {
                                    AiRouter.getInstance().saveCachedModels(getContext(), pName, models);
                                    renderProviderCards(getContext());
                                }
                            }

                            @Override
                            public void onError(String errorMessage) {
                                LogViewerService.getInstance().w(TAG, "Model refresh failed for " + pName + ": " + errorMessage);
                            }
                        });
                    }

                    String currentActiveModel = router.getActiveModelName(pName);
                    boolean hasMatch = false;
                    for (String m : availableModels) {
                        if (m != null && m.equalsIgnoreCase(currentActiveModel)) {
                            hasMatch = true;
                            break;
                        }
                    }

                    // Only one model is selected in the whole app: the active provider's. Other providers show none.
                    if (!isProviderActive) {
                        currentActiveModel = null;
                    } else if (!hasMatch) {
                        String defModel = provider.getDefaultModel();
                        if (defModel != null) {
                            for (String m : availableModels) {
                                if (m.equalsIgnoreCase(defModel)) {
                                    currentActiveModel = m;
                                    hasMatch = true;
                                    break;
                                }
                            }
                        }
                        if (!hasMatch) {
                            currentActiveModel = availableModels.get(0);
                        }
                    }

                    for (final String modelName : availableModels) {
                        final boolean isSelectedModel = isProviderActive && modelName.equalsIgnoreCase(currentActiveModel);
                        View rowView = inflater.inflate(R.layout.item_model_row, modelsList, false);

                        View radioIndicator = rowView.findViewById(R.id.model_radio_indicator);
                        View checkIcon = rowView.findViewById(R.id.model_check_icon);
                        TextView modelTitle = rowView.findViewById(R.id.model_name);
                        View activeBadge = rowView.findViewById(R.id.model_active_badge);

                        modelTitle.setText(modelName);
                        if (isSelectedModel) {
                            rowView.setBackgroundResource(R.drawable.bg_model_row_selected);
                            radioIndicator.setBackgroundResource(R.drawable.bg_model_radio_selected);
                            checkIcon.setVisibility(View.VISIBLE);
                            modelTitle.setTextColor(context.getColor(R.color.vibe_accent_teal));
                            modelTitle.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                            activeBadge.setVisibility(View.VISIBLE);
                        } else {
                            rowView.setBackgroundResource(R.drawable.bg_model_row_unselected);
                            radioIndicator.setBackgroundResource(R.drawable.bg_model_radio_unselected);
                            checkIcon.setVisibility(View.GONE);
                            modelTitle.setTextColor(context.getColor(R.color.vibe_text_primary));
                            modelTitle.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
                            activeBadge.setVisibility(View.GONE);
                        }

                        rowView.setOnClickListener(v -> {
                            AiRouter.getInstance().saveActiveSelection(context, pName, modelName);
                            Toast.makeText(context, "Active model set: " + pName + " - " + modelName, Toast.LENGTH_SHORT).show();
                            renderProviderCards(context);
                        });

                        modelsList.addView(rowView);
                    }
                }
            }

            mCardsContainer.addView(cardView);
        }
    }

    private void showApiKeyDialog(final Context context, final String providerName) {
        final AiProvider providerObj = AiRouter.getInstance().getProvider(providerName);
        if (providerObj == null) return;

        final boolean isCopilot = providerObj instanceof GithubCopilotAiProvider;
        final GithubCopilotAiProvider copilotProvider = isCopilot ? (GithubCopilotAiProvider) providerObj : null;

        View dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_provider_auth, null);

        TextView titleView = dialogView.findViewById(R.id.dialog_auth_title);
        TextView subtitleView = dialogView.findViewById(R.id.dialog_auth_subtitle);
        View copilotSection = dialogView.findViewById(R.id.dialog_copilot_section);
        final VibeButton btnLoginGithub = dialogView.findViewById(R.id.btn_login_github);
        final View codeContainer = dialogView.findViewById(R.id.dialog_device_code_container);
        final TextView userCodeText = dialogView.findViewById(R.id.txt_device_user_code);
        final Button btnCopyOpenBrowser = dialogView.findViewById(R.id.btn_copy_open_browser);
        final TextView statusText = dialogView.findViewById(R.id.txt_device_status);
        final EditText input = dialogView.findViewById(R.id.edit_provider_key);
        final ProgressBar progressBar = dialogView.findViewById(R.id.dialog_auth_progress);
        final TextView errorTextView = dialogView.findViewById(R.id.dialog_auth_error);
        final TextView btnRemove = dialogView.findViewById(R.id.btn_dialog_remove);
        final Button btnCancel = dialogView.findViewById(R.id.btn_dialog_cancel);
        final Button btnSave = dialogView.findViewById(R.id.btn_dialog_save);

        titleView.setText(getString(R.string.models_dialog_title, providerName));
        subtitleView.setText(isCopilot
                ? getString(R.string.models_dialog_subtitle_copilot)
                : getString(R.string.models_dialog_subtitle_api, providerName));
        input.setHint(isCopilot
                ? getString(R.string.models_dialog_hint_copilot)
                : getString(R.string.models_dialog_hint_api, providerName));

        String currentKey = mDbHelper != null ? mDbHelper.getApiKey(providerName) : "";
        boolean hasExistingKey = !TextUtils.isEmpty(currentKey);
        if (hasExistingKey) {
            input.setText(currentKey);
            btnRemove.setVisibility(View.VISIBLE);
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        builder.setView(dialogView);
        final AlertDialog dialog = builder.create();

        if (copilotProvider != null) {
            copilotSection.setVisibility(View.VISIBLE);
            ImageView ghIcon = btnLoginGithub.findViewById(R.id.vibe_button_icon);
            if (ghIcon != null) {
                ghIcon.setColorFilter(context.getColor(R.color.vibe_bg_canvas), PorterDuff.Mode.SRC_IN);
            }

            dialog.setOnDismissListener(d -> copilotProvider.cancelPendingPoll());

            btnLoginGithub.setOnClickListener(v -> {
                copilotProvider.cancelPendingPoll();
                btnLoginGithub.setEnabled(false);
                progressBar.setVisibility(View.VISIBLE);
                errorTextView.setVisibility(View.GONE);

                copilotProvider.requestDeviceCode(new GithubCopilotAiProvider.DeviceCodeCallback() {
                    @Override
                    public void onSuccess(final GithubCopilotAiProvider.DeviceCodeResponse response) {
                        progressBar.setVisibility(View.GONE);
                        codeContainer.setVisibility(View.VISIBLE);
                        userCodeText.setText(response.userCode);

                        final String verificationUri = response.verificationUri;
                        View.OnClickListener openBrowserAction = view -> {
                            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (clipboard != null) {
                                ClipData clip = ClipData.newPlainText("GitHub User Code", response.userCode);
                                clipboard.setPrimaryClip(clip);
                            }
                            Toast.makeText(context, "Code " + response.userCode + " copied! Paste in browser.", Toast.LENGTH_LONG).show();
                            try {
                                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(verificationUri));
                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                context.startActivity(intent);
                            } catch (Exception e) {
                                Toast.makeText(context, "Unable to launch browser: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                            }
                        };

                        btnCopyOpenBrowser.setOnClickListener(openBrowserAction);
                        openBrowserAction.onClick(null);
                        statusText.setText("Code " + response.userCode + " copied! Authorizing on GitHub...");

                        copilotProvider.pollAccessToken(response.deviceCode, response.interval, new GithubCopilotAiProvider.TokenPollCallback() {
                            @Override
                            public void onSuccess(String accessToken) {
                                if (mDbHelper != null) {
                                    mDbHelper.saveApiKey(providerName, accessToken);
                                }
                                input.setText(accessToken);
                                Toast.makeText(context, "GitHub Copilot Authenticated Successfully!", Toast.LENGTH_LONG).show();
                                renderProviderCards(context);
                                dialog.dismiss();
                            }

                            @Override
                            public void onError(String errorMessage) {
                                btnLoginGithub.setEnabled(true);
                                errorTextView.setText(errorMessage);
                                errorTextView.setVisibility(View.VISIBLE);
                                statusText.setText("Authentication failed or expired.");
                            }
                        });
                    }

                    @Override
                    public void onError(String errorMessage) {
                        btnLoginGithub.setEnabled(true);
                        progressBar.setVisibility(View.GONE);
                        errorTextView.setText(errorMessage);
                        errorTextView.setVisibility(View.VISIBLE);
                    }
                });
            });
        }

        btnRemove.setOnClickListener(v -> {
            if (copilotProvider != null) copilotProvider.cancelPendingPoll();
            if (mDbHelper != null) {
                mDbHelper.saveApiKey(providerName, "");
            }
            renderProviderCards(context);
            Toast.makeText(context, providerName + (isCopilot ? " Token removed" : " API Key removed"), Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        });

        btnCancel.setOnClickListener(v -> {
            if (copilotProvider != null) copilotProvider.cancelPendingPoll();
            dialog.cancel();
        });

        btnSave.setOnClickListener(v -> {
            final String key = input.getText().toString().trim();
            if (TextUtils.isEmpty(key)) {
                if (mDbHelper != null) {
                    mDbHelper.saveApiKey(providerName, "");
                }
                renderProviderCards(context);
                Toast.makeText(context, providerName + (isCopilot ? " Token removed" : " API Key removed"), Toast.LENGTH_SHORT).show();
                dialog.dismiss();
                return;
            }

            progressBar.setVisibility(View.VISIBLE);
            errorTextView.setVisibility(View.GONE);
            input.setEnabled(false);
            btnSave.setEnabled(false);

            LogViewerService.getInstance().i(TAG, "Starting validation for " + providerName + " API Key...");

            providerObj.validateKey(key, new AiProvider.ValidationCallback() {
                @Override
                public void onSuccess(List<String> models) {
                    if (mDbHelper != null) {
                        mDbHelper.saveApiKey(providerName, key);
                        AiRouter.getInstance().saveCachedModels(context, providerName, models);
                        LogViewerService.getInstance().i(TAG, providerName + " API Key validated and saved to SQLite DB.");
                    }
                    renderProviderCards(context);
                    Toast.makeText(context, providerName + (isCopilot ? " Authenticated & Saved!" : " API Key validated & saved!"), Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                }

                @Override
                public void onError(String errorMessage) {
                    progressBar.setVisibility(View.GONE);
                    input.setEnabled(true);
                    btnSave.setEnabled(true);
                    errorTextView.setText(errorMessage);
                    errorTextView.setVisibility(View.VISIBLE);
                    LogViewerService.getInstance().w(TAG, providerName + " API Key validation error: " + errorMessage);
                }
            });
        });

        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
    }
}
