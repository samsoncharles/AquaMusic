package com.aquamusic.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;

/**
 * Swipeable horizontal playlist/queue carousel for the iOS-style lock screen.
 * Displays swipeable cards with cover art, track info, active highlight, and tap-to-play.
 */
public class SwipeableQueueView extends HorizontalScrollView {

    private LinearLayout container;
    private int accentColor = 0xFF8B5CF6;
    private String currentTrackId = "";

    public interface OnTrackSelectedListener {
        void onTrackSelected(MusicTrack track);
    }

    private OnTrackSelectedListener listener;

    public SwipeableQueueView(Context context) {
        super(context);
        init(context);
    }

    public SwipeableQueueView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public SwipeableQueueView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);

        container = new LinearLayout(context);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dpToPx(16);
        container.setPadding(pad, dpToPx(8), pad, dpToPx(8));

        addView(container, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    public void setOnTrackSelectedListener(OnTrackSelectedListener listener) {
        this.listener = listener;
    }

    public void setAccentColor(int color) {
        this.accentColor = color;
    }

    public void populate(List<MusicTrack> queue, MusicTrack currentTrack) {
        this.currentTrackId = (currentTrack != null && currentTrack.id != null) ? currentTrack.id : "";
        container.removeAllViews();

        if (queue == null || queue.isEmpty()) {
            TextView emptyTv = new TextView(getContext());
            emptyTv.setText("Queue is empty");
            emptyTv.setTextColor(0x99FFFFFF);
            emptyTv.setTextSize(13f);
            container.addView(emptyTv);
            return;
        }

        int cardWidth = dpToPx(240);
        int cardMargin = dpToPx(10);
        int activePos = -1;

        for (int i = 0; i < queue.size(); i++) {
            final MusicTrack track = queue.get(i);
            final int index = i;
            boolean isCur = (track.id != null && track.id.equals(currentTrackId));
            if (isCur) activePos = i;

            LinearLayout card = createTrackCard(track, i + 1, isCur, cardWidth);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.setMarginStart(cardMargin);
            card.setLayoutParams(lp);

            card.setOnClickListener(new CardClickListener(listener, track));
            container.addView(card);
        }

        // Scroll to current active track
        if (activePos >= 0) {
            final int targetX = Math.max(0, activePos * (cardWidth + cardMargin) - dpToPx(20));
            post(new ScrollRunnable(this, targetX));
        }
    }

    public static class CardClickListener implements View.OnClickListener {
        private final OnTrackSelectedListener listener;
        private final MusicTrack track;

        public CardClickListener(OnTrackSelectedListener listener, MusicTrack track) {
            this.listener = listener;
            this.track = track;
        }

        @Override
        public void onClick(View v) {
            if (listener != null) {
                listener.onTrackSelected(track);
            }
        }
    }

    public static class ScrollRunnable implements Runnable {
        private final HorizontalScrollView scrollView;
        private final int targetX;

        public ScrollRunnable(HorizontalScrollView scrollView, int targetX) {
            this.scrollView = scrollView;
            this.targetX = targetX;
        }

        @Override
        public void run() {
            if (scrollView != null) {
                scrollView.smoothScrollTo(targetX, 0);
            }
        }
    }

    public static class ThumbCallback implements CoverArtLoader.Callback {
        private final ImageView thumb;
        private final int accent;

        public ThumbCallback(ImageView thumb, int accent) {
            this.thumb = thumb;
            this.accent = accent;
        }

        @Override
        public void onLoaded(Bitmap bitmap) {
            if (thumb == null) return;
            if (bitmap != null) {
                thumb.setImageBitmap(bitmap);
            } else {
                thumb.setImageResource(R.drawable.ic_stat_music);
                thumb.setColorFilter(accent);
            }
        }
    }

    private LinearLayout createTrackCard(final MusicTrack track, int position, boolean isCurrent, int width) {
        Context ctx = getContext();
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dpToPx(12);
        card.setPadding(pad, pad, pad, pad);

        // Card background: Frosted glass with accent border if current track
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dpToPx(18));
        if (isCurrent) {
            gd.setColor(0x8025203A);
            gd.setStroke(dpToPx(1.5f), accentColor);
        } else {
            gd.setColor(0x59151426);
            gd.setStroke(dpToPx(1), 0x33FFFFFF);
        }
        card.setBackground(gd);

        // Thumbnail / Avatar Image
        final ImageView thumb = new ImageView(ctx);
        int artSize = dpToPx(48);
        LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(artSize, artSize);
        thumbLp.setMarginEnd(dpToPx(12));
        thumb.setLayoutParams(thumbLp);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);

        GradientDrawable thumbBg = new GradientDrawable();
        thumbBg.setShape(GradientDrawable.RECTANGLE);
        thumbBg.setCornerRadius(dpToPx(10));
        thumbBg.setColor(0x33FFFFFF);
        thumb.setBackground(thumbBg);
        thumb.setClipToOutline(true);

        // Load thumbnail
        CoverArtLoader.load(ctx, track.coverArtUrl, new ThumbCallback(thumb, accentColor));
        card.addView(thumb);

        // Track details layout
        LinearLayout details = new LinearLayout(ctx);
        details.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams detLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        details.setLayoutParams(detLp);

        // Position & Title row
        TextView titleTv = new TextView(ctx);
        titleTv.setText(position + ". " + track.title);
        titleTv.setTextSize(13.5f);
        titleTv.setTextColor(isCurrent ? accentColor : Color.WHITE);
        titleTv.setTypeface(isCurrent ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        details.addView(titleTv);

        // Artist & Duration row
        TextView artistTv = new TextView(ctx);
        String sub = track.artist;
        if (track.durationMs > 0) {
            sub += " • " + LyricsSyncEngine.formatDuration(track.durationMs);
        }
        artistTv.setText(sub);
        artistTv.setTextSize(11.5f);
        artistTv.setTextColor(isCurrent ? 0xDDFFFFFF : 0x88FFFFFF);
        artistTv.setSingleLine(true);
        artistTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        artistTv.setPadding(0, dpToPx(2), 0, 0);
        details.addView(artistTv);

        card.addView(details);

        return card;
    }

    private int dpToPx(float dp) {
        float density = getContext().getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
    }
}
