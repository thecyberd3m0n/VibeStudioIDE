package com.vibestudio.app.ux;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;

import com.vibestudio.app.R;

import java.util.Collections;
import java.util.List;

/** Immutable UI snapshot for {@link OmniBarComponent}. Pure UX state with no domain dependencies. */
public final class OmniBarUiState {

    public enum InputMode {
        SEARCH,
        URL
    }

    public final boolean visible;
    public final InputMode inputMode;
    public final String placeholder;
    public final String displayText;
    public final boolean editUsesDisplayText;
    @DrawableRes public final int leadingIconResId;
    @Nullable public final String actionLabel;
    public final String sectionTitle;
    public final String emptyMessage;
    public final List<CardListUiState.Item> results;

    private OmniBarUiState(Builder builder) {
        this.visible = builder.visible;
        this.inputMode = builder.inputMode;
        this.placeholder = builder.placeholder;
        this.displayText = builder.displayText;
        this.editUsesDisplayText = builder.editUsesDisplayText;
        this.leadingIconResId = builder.leadingIconResId;
        this.actionLabel = builder.actionLabel;
        this.sectionTitle = builder.sectionTitle;
        this.emptyMessage = builder.emptyMessage;
        this.results = builder.results != null ? builder.results : Collections.emptyList();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private boolean visible = true;
        private InputMode inputMode = InputMode.SEARCH;
        private String placeholder = "";
        private String displayText = "";
        private boolean editUsesDisplayText = false;
        @DrawableRes private int leadingIconResId = R.drawable.ic_search;
        @Nullable private String actionLabel = null;
        private String sectionTitle = "";
        private String emptyMessage = "";
        private List<CardListUiState.Item> results = Collections.emptyList();

        public Builder visible(boolean visible) {
            this.visible = visible;
            return this;
        }

        public Builder inputMode(InputMode inputMode) {
            this.inputMode = inputMode != null ? inputMode : InputMode.SEARCH;
            return this;
        }

        public Builder placeholder(@Nullable String placeholder) {
            this.placeholder = placeholder != null ? placeholder : "";
            return this;
        }

        public Builder displayText(@Nullable String displayText) {
            this.displayText = displayText != null ? displayText : "";
            return this;
        }

        public Builder editUsesDisplayText(boolean editUsesDisplayText) {
            this.editUsesDisplayText = editUsesDisplayText;
            return this;
        }

        public Builder leadingIconResId(@DrawableRes int leadingIconResId) {
            this.leadingIconResId = leadingIconResId;
            return this;
        }

        public Builder actionLabel(@Nullable String actionLabel) {
            this.actionLabel = actionLabel;
            return this;
        }

        public Builder sectionTitle(@Nullable String sectionTitle) {
            this.sectionTitle = sectionTitle != null ? sectionTitle : "";
            return this;
        }

        public Builder emptyMessage(@Nullable String emptyMessage) {
            this.emptyMessage = emptyMessage != null ? emptyMessage : "";
            return this;
        }

        public Builder results(@Nullable List<CardListUiState.Item> results) {
            this.results = results != null ? results : Collections.emptyList();
            return this;
        }

        public OmniBarUiState build() {
            return new OmniBarUiState(this);
        }
    }
}
