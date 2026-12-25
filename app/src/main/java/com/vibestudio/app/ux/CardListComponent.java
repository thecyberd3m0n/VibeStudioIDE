package com.vibestudio.app.ux;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.vibestudio.app.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Reusable presentational card list: draws a {@link CardListUiState} inside a container using
 * recycled cards, optional empty-state overlay, and optional slide transitions between pages.
 */
public class CardListComponent {

    public enum Transition {
        NONE,
        FORWARD,
        BACKWARD
    }

    public interface Listener {
        void onItemClicked(String itemId);
        void onItemOverflowClicked(View anchor, String itemId);
    }

    private final Context mContext;
    private final FrameLayout mContainer;
    @Nullable private final View mEmptyStateView;
    @Nullable private final Listener mListener;

    private RecyclerView mActiveRecyclerView;
    private CardListAdapter mActiveAdapter;

    public CardListComponent(@NonNull FrameLayout container,
                             @Nullable View emptyStateView,
                             @Nullable Listener listener) {
        mContext = container.getContext();
        mContainer = container;
        mEmptyStateView = emptyStateView;
        mListener = listener;
    }

    public void render(CardListUiState state) {
        render(state, Transition.NONE);
    }

    public void render(CardListUiState state, Transition transition) {
        List<CardListUiState.Item> items = state != null ? state.items : Collections.emptyList();
        boolean showEmpty = state == null || state.showEmptyState;

        if (mEmptyStateView != null) {
            mEmptyStateView.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        }

        Transition effectiveTransition = transition != null ? transition : Transition.NONE;
        if (effectiveTransition == Transition.NONE && mActiveRecyclerView != null && mActiveAdapter != null
                && mActiveRecyclerView.getParent() == mContainer) {
            mActiveAdapter.submit(items);
            return;
        }

        CardListAdapter newAdapter = new CardListAdapter();
        RecyclerView newRecyclerView = createRecyclerView(newAdapter);
        newAdapter.submit(items);

        if (effectiveTransition == Transition.NONE || mContainer.getChildCount() == 0) {
            clearStaleViews(0);
            mContainer.addView(newRecyclerView);
            mActiveRecyclerView = newRecyclerView;
            mActiveAdapter = newAdapter;
            return;
        }

        // Remove any lingering views from previous rapid navigations before animating
        clearStaleViews(1);

        final View oldView = mContainer.getChildAt(0);
        int inAnimRes = effectiveTransition == Transition.FORWARD ? R.anim.slide_in_right : R.anim.slide_in_left;
        int outAnimRes = effectiveTransition == Transition.FORWARD ? R.anim.slide_out_left : R.anim.slide_out_right;

        Animation inAnim = AnimationUtils.loadAnimation(mContext, inAnimRes);
        Animation outAnim = AnimationUtils.loadAnimation(mContext, outAnimRes);
        outAnim.setAnimationListener(new Animation.AnimationListener() {
            @Override
            public void onAnimationStart(Animation animation) {}

            @Override
            public void onAnimationEnd(Animation animation) {
                mContainer.post(() -> mContainer.removeView(oldView));
            }

            @Override
            public void onAnimationRepeat(Animation animation) {}
        });

        mContainer.addView(newRecyclerView);
        mActiveRecyclerView = newRecyclerView;
        mActiveAdapter = newAdapter;

        oldView.startAnimation(outAnim);
        newRecyclerView.startAnimation(inAnim);
    }

    private RecyclerView createRecyclerView(CardListAdapter adapter) {
        LayoutInflater inflater = LayoutInflater.from(mContext);
        RecyclerView recyclerView = (RecyclerView) inflater.inflate(R.layout.view_card_list, mContainer, false);
        ViewGroup.LayoutParams hostLp = mContainer.getLayoutParams();
        if (hostLp != null && hostLp.height == ViewGroup.LayoutParams.WRAP_CONTENT) {
            ViewGroup.LayoutParams rvLp = recyclerView.getLayoutParams();
            if (rvLp != null) {
                rvLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                recyclerView.setLayoutParams(rvLp);
            }
        }
        recyclerView.setLayoutManager(new LinearLayoutManager(mContext));
        recyclerView.setAdapter(adapter);
        return recyclerView;
    }

    private void clearStaleViews(int keepLast) {
        while (mContainer.getChildCount() > keepLast) {
            View child = mContainer.getChildAt(0);
            child.clearAnimation();
            mContainer.removeViewAt(0);
        }
    }

    private final class CardListAdapter extends RecyclerView.Adapter<CardViewHolder> {

        private final List<CardListUiState.Item> mItems = new ArrayList<>();

        void submit(List<CardListUiState.Item> items) {
            mItems.clear();
            mItems.addAll(items);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public CardViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View row = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_list_card, parent, false);
            return new CardViewHolder(row);
        }

        @Override
        public void onBindViewHolder(@NonNull CardViewHolder holder, int position) {
            holder.bind(mItems.get(position));
        }

        @Override
        public int getItemCount() {
            return mItems.size();
        }
    }

    private final class CardViewHolder extends RecyclerView.ViewHolder {
        final View iconTile;
        final TextView iconText;
        final ImageView iconImage;
        final TextView title;
        final TextView subtitle;
        final StatusBadgeView badge;
        final ImageView overflowBtn;

        CardViewHolder(@NonNull View itemView) {
            super(itemView);
            iconTile = itemView.findViewById(R.id.list_card_icon_tile);
            iconText = itemView.findViewById(R.id.list_card_icon_text);
            iconImage = itemView.findViewById(R.id.list_card_icon_image);
            title = itemView.findViewById(R.id.list_card_title);
            subtitle = itemView.findViewById(R.id.list_card_subtitle);
            badge = itemView.findViewById(R.id.list_card_badge);
            overflowBtn = itemView.findViewById(R.id.list_card_overflow);
        }

        void bind(CardListUiState.Item item) {
            title.setText(item.title);
            title.setTextColor(mContext.getColor(
                    item.mutedTitle ? R.color.vibe_text_muted : R.color.vibe_text_primary));

            if (item.subtitle != null && !item.subtitle.isEmpty()) {
                subtitle.setText(item.subtitle);
                subtitle.setVisibility(View.VISIBLE);
            } else {
                subtitle.setVisibility(View.GONE);
            }

            iconTile.setBackgroundResource(item.iconTone.tileBackgroundRes);
            if (item.iconResId != null) {
                iconText.setVisibility(View.GONE);
                iconImage.setVisibility(View.VISIBLE);
                iconImage.setImageResource(item.iconResId);
            } else {
                iconImage.setVisibility(View.GONE);
                iconText.setVisibility(View.VISIBLE);
                iconText.setText(item.iconText != null ? item.iconText : "");
            }

            if (badge != null) {
                if (item.badgeText != null && !item.badgeText.isEmpty()) {
                    badge.setStatus(
                            item.badgeTone != null ? item.badgeTone : StatusBadgeView.Tone.NEUTRAL,
                            item.badgeText);
                    badge.setVisibility(View.VISIBLE);
                } else {
                    badge.setVisibility(View.GONE);
                }
            }

            overflowBtn.setVisibility(item.showOverflow ? View.VISIBLE : View.GONE);
            overflowBtn.setOnClickListener(item.showOverflow
                    ? v -> { if (mListener != null) mListener.onItemOverflowClicked(v, item.id); }
                    : null);

            itemView.setOnClickListener(v -> {
                if (mListener != null) mListener.onItemClicked(item.id);
            });
            itemView.setOnLongClickListener(item.showOverflow
                    ? v -> {
                        if (mListener != null) mListener.onItemOverflowClicked(overflowBtn, item.id);
                        return true;
                    }
                    : null);
        }
    }
}
