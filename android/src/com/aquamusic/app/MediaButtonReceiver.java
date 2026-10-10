package com.aquamusic.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;

/**
 * Intercepts ACTION_MEDIA_BUTTON broadcasts from Samsung One UI Keyguard, lockscreen ServiceBox,
 * wired headsets, and Bluetooth media controls.
 */
public class MediaButtonReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_MEDIA_BUTTON.equals(action)) {
            KeyEvent event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
            if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
                Intent serviceIntent = new Intent(context, AquaMediaService.class);
                switch (event.getKeyCode()) {
                    case KeyEvent.KEYCODE_MEDIA_PLAY:
                        serviceIntent.setAction(AquaMediaService.ACTION_PLAY);
                        break;
                    case KeyEvent.KEYCODE_MEDIA_PAUSE:
                        serviceIntent.setAction(AquaMediaService.ACTION_PAUSE);
                        break;
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    case KeyEvent.KEYCODE_HEADSETHOOK:
                        serviceIntent.setAction(AquaMediaService.ACTION_TOGGLE_PLAY);
                        break;
                    case KeyEvent.KEYCODE_MEDIA_NEXT:
                    case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                        serviceIntent.setAction(AquaMediaService.ACTION_NEXT);
                        break;
                    case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    case KeyEvent.KEYCODE_MEDIA_REWIND:
                        serviceIntent.setAction(AquaMediaService.ACTION_PREV);
                        break;
                    case KeyEvent.KEYCODE_MEDIA_STOP:
                        serviceIntent.setAction(AquaMediaService.ACTION_PAUSE);
                        break;
                    default:
                        return;
                }
                context.startService(serviceIntent);
            }
        }
    }
}

