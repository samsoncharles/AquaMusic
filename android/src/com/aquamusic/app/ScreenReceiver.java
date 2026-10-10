package com.aquamusic.app;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Listens for ACTION_SCREEN_ON events.
 * Strictly avoids waking the screen on its own when the screen turns off.
 * When the user manually wakes their locked device and music is playing, displays
 * the Samsung-style lock screen player and synchronized lyrics overlay.
 */
public class ScreenReceiver extends BroadcastReceiver {
    private static final String TAG = "ScreenReceiver";
    public static boolean isLockScreenPreviewEnabled = true;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (action == null) return;

        // ONLY trigger when the screen turns ON (i.e. user explicitly pressed power button)
        // Do NOT trigger on ACTION_SCREEN_OFF!
        if (Intent.ACTION_SCREEN_ON.equals(action)) {
            Log.d(TAG, "Screen ON received, evaluating lock state");
            KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            boolean isLocked = (km != null && km.isKeyguardLocked());

            if (isLocked && isLockScreenPreviewEnabled && AquaMediaService.isPlaying()) {
                Intent lockIntent = new Intent(context, LockScreenActivity.class);
                lockIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK |
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP |
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP);
                context.startActivity(lockIntent);
            }
        }
    }
}
