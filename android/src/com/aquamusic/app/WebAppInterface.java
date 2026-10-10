package com.aquamusic.app;

import android.content.Context;
import android.content.Intent;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

/**
 * JavaScript Interface Bridge between AquaMusic Web Application and Native Android Subsystems.
 * Handles audio playback dispatching, AudioFx equalizer adjustments, theme color synchronization,
 * and lock screen preview controls.
 */
public class WebAppInterface {

    private final Context context;

    public WebAppInterface(Context context) {
        this.context = context;
    }

    @JavascriptInterface
    public void playTrack(String jsonTrackData) {
        Intent intent = new Intent(context, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_UPDATE_TRACK);
        intent.putExtra("track_json", jsonTrackData);
        context.startService(intent);
    }

    @JavascriptInterface
    public void pause() {
        Intent intent = new Intent(context, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_PAUSE);
        context.startService(intent);
    }

    @JavascriptInterface
    public void resume() {
        Intent intent = new Intent(context, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_PLAY);
        context.startService(intent);
    }

    @JavascriptInterface
    public void seekTo(long positionMs) {
        Intent intent = new Intent(context, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_SEEK);
        intent.putExtra("position_ms", positionMs);
        context.startService(intent);
    }

    @JavascriptInterface
    public void setEqBand(int bandIndex, int millibels) {
        Intent intent = new Intent(context, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_SET_EQ_BAND);
        intent.putExtra("band", bandIndex);
        intent.putExtra("level", millibels);
        context.startService(intent);
    }

    @JavascriptInterface
    public void setBassBoost(int strength) {
        Intent intent = new Intent(context, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_SET_BASS);
        intent.putExtra("strength", strength);
        context.startService(intent);
    }

    @JavascriptInterface
    public void setEqPreset(String presetName) {
        Intent intent = new Intent(context, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_SET_PRESET);
        intent.putExtra("preset", presetName);
        context.startService(intent);
    }

    @JavascriptInterface
    public void setTheme(String themeColorHex) {
        MusicTrack track = AquaMediaService.getActiveTrack();
        track.themeColor = themeColorHex;
        AquaAppWidgetProvider.updateTrackInfo(context, track, null);
    }

    @JavascriptInterface
    public void updateLyrics(String lrcContent) {
        if (lrcContent == null) return;
        Intent intent = new Intent(context, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_UPDATE_LYRICS);
        intent.putExtra("lyrics", lrcContent);
        context.startService(intent);
    }

    @JavascriptInterface
    public void setLockScreenPreview(boolean enabled) {
        ScreenReceiver.isLockScreenPreviewEnabled = enabled;
        showToast(enabled ? "Lock screen preview enabled" : "Lock screen preview disabled");
    }

    @JavascriptInterface
    public boolean isLockScreenPreviewEnabled() {
        return ScreenReceiver.isLockScreenPreviewEnabled;
    }

    @JavascriptInterface
    public void openLockScreenPreview() {
        Intent intent = new Intent(context, LockScreenActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    @JavascriptInterface
    public void showToast(final String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    @JavascriptInterface
    public void saveState(String key, String jsonValue) {
        if (key != null && jsonValue != null) {
            android.content.SharedPreferences sp = context.getSharedPreferences("AquaState", Context.MODE_PRIVATE);
            sp.edit().putString(key, jsonValue).apply();
        }
    }

    private static class MinimizeTask implements Runnable {
        private final android.app.Activity activity;
        public MinimizeTask(android.app.Activity activity) {
            this.activity = activity;
        }
        @Override
        public void run() {
            if (activity != null) {
                activity.moveTaskToBack(true);
            }
        }
    }

    @JavascriptInterface
    public void minimizeApp() {
        if (context instanceof android.app.Activity) {
            android.app.Activity act = (android.app.Activity) context;
            act.runOnUiThread(new MinimizeTask(act));
        }
    }

    @JavascriptInterface
    public String getNativeVersion() {
        return "1.0.1-hifi";
    }
}

