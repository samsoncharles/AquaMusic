package com.aquamusic.app;

import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.util.Log;

/**
 * Manages native hardware AudioFx Equalizer and BassBoost on Android.
 * Bridges AquaMusic's 10-band high-fidelity DSP sliders directly to native audio effects.
 */
public class EqualizerManager {
    private static final String TAG = "EqualizerManager";

    private Equalizer equalizer;
    private BassBoost bassBoost;
    private boolean isEnabled = true;

    // Target AquaMusic 10-band frequencies in mHz
    public static final int[] FREQUENCIES_HZ = {
        32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000
    };

    public EqualizerManager() {}

    public synchronized void attachAudioSession(int audioSessionId) {
        release();
        try {
            equalizer = new Equalizer(0, audioSessionId);
            equalizer.setEnabled(isEnabled);

            bassBoost = new BassBoost(0, audioSessionId);
            bassBoost.setEnabled(isEnabled);
            Log.d(TAG, "AudioFx attached to session " + audioSessionId + " with " + equalizer.getNumberOfBands() + " hardware bands.");
        } catch (Exception e) {
            Log.e(TAG, "Error initializing AudioFx: " + e.getMessage());
        }
    }

    public synchronized void setBandLevel(int bandIndex, int levelMillibels) {
        if (equalizer == null) return;
        try {
            short numBands = equalizer.getNumberOfBands();
            if (numBands <= 0) return;

            // Map the 10-band index (0-9) to available hardware band
            short targetBand = (short) Math.min(bandIndex * numBands / FREQUENCIES_HZ.length, numBands - 1);
            short[] range = equalizer.getBandLevelRange();
            short clampedLevel = (short) Math.max(range[0], Math.min(range[1], levelMillibels));
            equalizer.setBandLevel(targetBand, clampedLevel);
        } catch (Exception e) {
            Log.e(TAG, "Failed to set band level: " + e.getMessage());
        }
    }

    public synchronized void setBassBoostStrength(int strength) {
        if (bassBoost == null) return;
        try {
            // Strength is between 0 and 1000
            short s = (short) Math.max(0, Math.min(1000, strength));
            bassBoost.setStrength(s);
        } catch (Exception e) {
            Log.e(TAG, "Failed to set bass boost: " + e.getMessage());
        }
    }

    public synchronized void setPreset(String presetName) {
        if (equalizer == null) return;
        try {
            short numBands = equalizer.getNumberOfBands();
            short[] range = equalizer.getBandLevelRange();
            short max = range[1];
            short min = range[0];
            short mid = 0;

            switch (presetName.toLowerCase()) {
                case "bass boost":
                    for (short i = 0; i < numBands; i++) {
                        if (i < numBands / 3) equalizer.setBandLevel(i, (short) (max * 0.75));
                        else equalizer.setBandLevel(i, mid);
                    }
                    setBassBoostStrength(800);
                    break;
                case "treble boost":
                    for (short i = 0; i < numBands; i++) {
                        if (i > numBands * 2 / 3) equalizer.setBandLevel(i, (short) (max * 0.75));
                        else equalizer.setBandLevel(i, mid);
                    }
                    break;
                case "vocal":
                    for (short i = 0; i < numBands; i++) {
                        if (i >= numBands / 3 && i <= numBands * 2 / 3) equalizer.setBandLevel(i, (short) (max * 0.6));
                        else equalizer.setBandLevel(i, (short) (min * 0.2));
                    }
                    break;
                case "hi-fi":
                case "club":
                    for (short i = 0; i < numBands; i++) {
                        if (i == 0 || i == numBands - 1) equalizer.setBandLevel(i, (short) (max * 0.6));
                        else equalizer.setBandLevel(i, (short) (min * 0.1));
                    }
                    setBassBoostStrength(500);
                    break;
                case "flat":
                default:
                    for (short i = 0; i < numBands; i++) {
                        equalizer.setBandLevel(i, mid);
                    }
                    setBassBoostStrength(0);
                    break;
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to apply preset: " + e.getMessage());
        }
    }

    public synchronized void release() {
        if (equalizer != null) {
            try { equalizer.release(); } catch (Exception ignored) {}
            equalizer = null;
        }
        if (bassBoost != null) {
            try { bassBoost.release(); } catch (Exception ignored) {}
            bassBoost = null;
        }
    }
}

