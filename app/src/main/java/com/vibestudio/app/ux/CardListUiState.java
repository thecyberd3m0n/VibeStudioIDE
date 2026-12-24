package com.vibestudio.app.ux;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;

import com.vibestudio.app.R;

import java.util.Collections;
import java.util.List;

/** Immutable snapshot of everything a {@link CardListComponent} needs to draw itself. */
public final class CardListUiState {

    public enum IconTone {
        NEUTRAL(R.drawable.bg_chat_chip),
        ACCENT(R.drawable.bg_vibe_icon_tile_teal),
        SECONDARY(R.drawable.bg_vibe_icon_tile_purple);

        @DrawableRes final int tileBackgroundRes;

        IconTone(@DrawableRes int tileBackgroundRes) {
            this.tileBackgroundRes = tileBackgroundRes;
        }
    }

    public static final class Item {
        public final String id;
        public final String title;
        public final String subtitle;
        public final boolean mutedTitle;
        public final IconTone iconTone;
        @Nullable public final Integer iconResId;
        @Nullable public final String iconText;
        public final boolean showOverflow;
        @Nullable public final String badgeText;
        @Nullable public final StatusBadgeView.Tone badgeTone;

        public Item(String id,
                    String title,
                    String subtitle,
                    boolean mutedTitle,
                    IconTone iconTone,
                    @Nullable Integer iconResId,
                    @Nullable String iconText,
                    boolean showOverflow,
                    @Nullable String badgeText,
                    @Nullable StatusBadgeView.Tone badgeTone) {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
            this.mutedTitle = mutedTitle;
            this.iconTone = iconTone != null ? iconTone : IconTone.NEUTRAL;
            this.iconResId = iconResId;
            this.iconText = iconText;
            this.showOverflow = showOverflow;
            this.badgeText = badgeText;
            this.badgeTone = badgeTone;
        }
    }

    public final List<Item> items;
    public final boolean showEmptyState;

    public CardListUiState(List<Item> items) {
        this(items, items == null || items.isEmpty());
    }

    public CardListUiState(List<Item> items, boolean showEmptyState) {
        this.items = items != null ? items : Collections.emptyList();
        this.showEmptyState = showEmptyState;
    }
}
