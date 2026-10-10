package com.aquamusic.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Procedural generative wallpaper for tracks without cover art thumbnails.
 * Creates an iOS 26-inspired ambient fluid mesh gradient with luminous sound waves,
 * harmonic resonance orbs, and animated acoustic breathing.
 */
public class GenerativeWallpaperView extends View implements ValueAnimator.AnimatorUpdateListener {

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int primaryColor = 0xFF8B5CF6;
    private int secondaryColor = 0xFF00E5FF;
    private int accentColor = 0xFFFF2D55;
    private int darkBgColor = 0xFF0D0C15;

    private float animPhase = 0f;
    private ValueAnimator pulseAnimator;
    private boolean isPlaying = false;

    private String trackInitial = "♪";
    private String trackTitle = "";
    private String trackArtist = "";

    public GenerativeWallpaperView(Context context) {
        super(context);
        init();
    }

    public GenerativeWallpaperView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public GenerativeWallpaperView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(2.5f);

        wavePaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(Color.WHITE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));

        pulseAnimator = ValueAnimator.ofFloat(0f, 1f);
        pulseAnimator.setDuration(8000);
        pulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnimator.setRepeatMode(ValueAnimator.RESTART);
        pulseAnimator.setInterpolator(new LinearInterpolator());
        pulseAnimator.addUpdateListener(this);
    }

    @Override
    public void onAnimationUpdate(ValueAnimator animation) {
        if (isPlaying) {
            animPhase = (Float) animation.getAnimatedValue();
            invalidate();
        }
    }

    public void setTrack(MusicTrack track) {
        if (track == null) return;
        this.trackTitle = track.title != null ? track.title : "";
        this.trackArtist = track.artist != null ? track.artist : "";

        if (!trackTitle.trim().isEmpty()) {
            this.trackInitial = trackTitle.trim().substring(0, 1).toUpperCase();
        } else {
            this.trackInitial = "♪";
        }

        deriveColors(track);
        invalidate();
    }

    public void setPlaying(boolean playing) {
        this.isPlaying = playing;
        if (playing) {
            if (!pulseAnimator.isStarted()) {
                pulseAnimator.start();
            } else if (pulseAnimator.isPaused()) {
                pulseAnimator.resume();
            }
        } else {
            if (pulseAnimator.isRunning()) {
                pulseAnimator.pause();
            }
        }
        invalidate();
    }

    public int getDominantColor() {
        return primaryColor;
    }

    public int getSecondaryColor() {
        return secondaryColor;
    }

    private void deriveColors(MusicTrack track) {
        float hue = 265f; // Default violet
        if (track.themeColor != null && !track.themeColor.isEmpty()) {
            try {
                int c = Color.parseColor(track.themeColor);
                float[] hsv = new float[3];
                Color.colorToHSV(c, hsv);
                hue = hsv[0];
            } catch (Exception ignored) {}
        } else {
            int seed = (trackTitle + trackArtist).hashCode();
            hue = Math.abs(seed % 360);
        }

        float secHue = (hue + 45f) % 360f;
        float accHue = (hue + 160f) % 360f;

        primaryColor = Color.HSVToColor(new float[]{hue, 0.88f, 0.96f});
        secondaryColor = Color.HSVToColor(new float[]{secHue, 0.82f, 0.92f});
        accentColor = Color.HSVToColor(new float[]{accHue, 0.80f, 0.90f});
        darkBgColor = Color.HSVToColor(new float[]{hue, 0.70f, 0.08f});
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 1. Deep ambient vertical base gradient
        LinearGradient baseGrad = new LinearGradient(
            0, 0, 0, h,
            new int[]{
                Color.argb(255, Color.red(darkBgColor) + 15, Color.green(darkBgColor) + 10, Color.blue(darkBgColor) + 25),
                darkBgColor,
                0xFF08070E
            },
            new float[]{0f, 0.5f, 1f},
            Shader.TileMode.CLAMP
        );
        bgPaint.setShader(baseGrad);
        canvas.drawRect(0, 0, w, h, bgPaint);

        // Calculate dynamic wave and pulse offsets
        float pulse = (float) Math.sin(animPhase * Math.PI * 2);
        float pulseScale = 1.0f + (pulse * 0.08f);

        // 2. Primary Luminous Ambient Orb (Upper Center)
        float orbCenterX = w * 0.5f + (float) Math.cos(animPhase * Math.PI * 2) * (w * 0.05f);
        float orbCenterY = h * 0.38f + (float) Math.sin(animPhase * Math.PI * 2) * (h * 0.03f);
        float orbRadius = (w * 0.65f) * pulseScale;

        RadialGradient primaryOrb = new RadialGradient(
            orbCenterX, orbCenterY, Math.max(10, orbRadius),
            new int[]{
                Color.argb(160, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)),
                Color.argb(90, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)),
                Color.argb(0, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor))
            },
            new float[]{0f, 0.55f, 1f},
            Shader.TileMode.CLAMP
        );
        orbPaint.setShader(primaryOrb);
        canvas.drawCircle(orbCenterX, orbCenterY, orbRadius, orbPaint);

        // 3. Secondary Radiant Orb (Right Accent)
        float secOrbX = w * 0.85f;
        float secOrbY = h * 0.28f;
        float secOrbRadius = (w * 0.5f) * (1.0f - pulse * 0.06f);

        RadialGradient secOrb = new RadialGradient(
            secOrbX, secOrbY, Math.max(10, secOrbRadius),
            new int[]{
                Color.argb(130, Color.red(secondaryColor), Color.green(secondaryColor), Color.blue(secondaryColor)),
                Color.argb(0, Color.red(secondaryColor), Color.green(secondaryColor), Color.blue(secondaryColor))
            },
            new float[]{0f, 1f},
            Shader.TileMode.CLAMP
        );
        orbPaint.setShader(secOrb);
        canvas.drawCircle(secOrbX, secOrbY, secOrbRadius, orbPaint);

        // 4. Tertiary Ambient Glow (Lower-Left Accent)
        float accOrbX = w * 0.15f;
        float accOrbY = h * 0.55f;
        float accOrbRadius = (w * 0.45f) * pulseScale;

        RadialGradient accOrb = new RadialGradient(
            accOrbX, accOrbY, Math.max(10, accOrbRadius),
            new int[]{
                Color.argb(100, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.argb(0, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            },
            new float[]{0f, 1f},
            Shader.TileMode.CLAMP
        );
        orbPaint.setShader(accOrb);
        canvas.drawCircle(accOrbX, accOrbY, accOrbRadius, orbPaint);

        // 5. Harmonic Sound Waves (Flowing across middle)
        drawAcousticWave(canvas, w, h, h * 0.44f, w * 0.08f, 0.006f, animPhase * (float) Math.PI * 2, primaryColor, 40);
        drawAcousticWave(canvas, w, h, h * 0.48f, w * 0.06f, 0.009f, -animPhase * (float) Math.PI * 2 + 1.2f, secondaryColor, 30);

        // 6. Concentric Acoustic Resonance Rings (Vinyl / Audio ripples)
        float ringCenterY = h * 0.38f;
        float ringBase = w * 0.24f * pulseScale;

        ringPaint.setColor(Color.argb(45, 255, 255, 255));
        canvas.drawCircle(w * 0.5f, ringCenterY, ringBase, ringPaint);

        ringPaint.setColor(Color.argb(30, Color.red(secondaryColor), Color.green(secondaryColor), Color.blue(secondaryColor)));
        canvas.drawCircle(w * 0.5f, ringCenterY, ringBase * 1.35f, ringPaint);

        ringPaint.setColor(Color.argb(18, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)));
        canvas.drawCircle(w * 0.5f, ringCenterY, ringBase * 1.75f, ringPaint);

        // 7. Centerpiece Emblem Disc
        float discRadius = w * 0.16f;
        RadialGradient discGrad = new RadialGradient(
            w * 0.5f, ringCenterY, Math.max(10, discRadius),
            new int[]{
                Color.argb(200, 35, 30, 55),
                Color.argb(220, 20, 18, 35)
            },
            new float[]{0f, 1f},
            Shader.TileMode.CLAMP
        );
        badgePaint.setStyle(Paint.Style.FILL);
        badgePaint.setShader(discGrad);
        canvas.drawCircle(w * 0.5f, ringCenterY, discRadius, badgePaint);

        // Thin glow ring around center emblem
        ringPaint.setColor(Color.argb(140, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)));
        canvas.drawCircle(w * 0.5f, ringCenterY, discRadius, ringPaint);

        // Track initial monogram inside center disc
        textPaint.setTextSize(discRadius * 1.05f);
        textPaint.setColor(Color.WHITE);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float textY = ringCenterY - (fm.ascent + fm.descent) / 2;
        canvas.drawText(trackInitial, w * 0.5f, textY, textPaint);
    }

    private void drawAcousticWave(Canvas canvas, int w, int h, float midY, float amplitude, float freq, float phase, int color, int alpha) {
        Path path = new Path();
        path.moveTo(0, h);
        path.lineTo(0, midY);

        int steps = 24;
        float stepX = (float) w / steps;
        for (int i = 0; i <= steps; i++) {
            float x = i * stepX;
            float y = midY + (float) Math.sin(x * freq + phase) * amplitude;
            path.lineTo(x, y);
        }

        path.lineTo(w, h);
        path.close();

        wavePaint.setColor(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)));
        canvas.drawPath(path, wavePaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (pulseAnimator != null) {
            pulseAnimator.cancel();
        }
    }
}
