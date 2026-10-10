package com.aquamusic.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Animated real-time equalizer visualizer bars for the iOS 26 music card.
 */
public class EqualizerWaveformView extends View implements ValueAnimator.AnimatorUpdateListener {

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean isPlaying = false;
    private ValueAnimator waveAnimator;
    private float animTick = 0f;
    private int barColor = Color.WHITE;

    private static final int BAR_COUNT = 4;
    private final RectF barRect = new RectF();

    public EqualizerWaveformView(Context context) {
        super(context);
        init();
    }

    public EqualizerWaveformView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public EqualizerWaveformView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        barPaint.setColor(barColor);
        barPaint.setStyle(Paint.Style.FILL);

        waveAnimator = ValueAnimator.ofFloat(0f, 1f);
        waveAnimator.setDuration(1200);
        waveAnimator.setRepeatCount(ValueAnimator.INFINITE);
        waveAnimator.setInterpolator(new LinearInterpolator());
        waveAnimator.addUpdateListener(this);
    }

    @Override
    public void onAnimationUpdate(ValueAnimator animation) {
        if (isPlaying) {
            animTick = (Float) animation.getAnimatedValue();
            invalidate();
        }
    }

    public void setPlaying(boolean playing) {
        this.isPlaying = playing;
        if (playing) {
            if (!waveAnimator.isStarted()) {
                waveAnimator.start();
            } else if (waveAnimator.isPaused()) {
                waveAnimator.resume();
            }
        } else {
            if (waveAnimator.isRunning()) {
                waveAnimator.pause();
            }
        }
        invalidate();
    }

    public void setBarColor(int color) {
        this.barColor = color;
        barPaint.setColor(color);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float totalBarWidth = w * 0.85f;
        float barWidth = totalBarWidth / (BAR_COUNT * 2f - 1f);
        float spacing = barWidth;
        float startX = (w - (barWidth * BAR_COUNT + spacing * (BAR_COUNT - 1))) / 2f;
        float radius = barWidth / 2f;

        float[] baseFactors = new float[]{0.35f, 0.85f, 0.55f, 0.95f};

        for (int i = 0; i < BAR_COUNT; i++) {
            float x = startX + i * (barWidth + spacing);
            float factor = baseFactors[i];

            if (isPlaying) {
                // Dynamically modulated bar height
                float wave = (float) Math.abs(Math.sin((animTick * Math.PI * 2) + (i * 1.3f)));
                factor = 0.25f + wave * 0.70f;
            } else {
                factor = 0.25f;
            }

            float barH = Math.max(radius * 2, h * factor);
            float top = h - barH;

            barRect.set(x, top, x + barWidth, h);
            canvas.drawRoundRect(barRect, radius, radius, barPaint);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (waveAnimator != null) {
            waveAnimator.cancel();
        }
    }
}
