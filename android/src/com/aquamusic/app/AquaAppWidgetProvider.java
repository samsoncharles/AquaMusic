package com.aquamusic.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.widget.RemoteViews;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * AquaMusic theme-adaptive home screen widget.
 * Features live metadata, transport controls, synchronized lyrics line,
 * and dynamic brand icon/accent coloring that changes with the active music theme.
 */
public class AquaAppWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_UPDATE_WIDGET = "com.aquamusic.app.ACTION_UPDATE_WIDGET";
    public static final String ACTION_TOGGLE_PLAY = "com.aquamusic.app.ACTION_TOGGLE_PLAY";
    public static final String ACTION_NEXT = "com.aquamusic.app.ACTION_NEXT";
    public static final String ACTION_PREV = "com.aquamusic.app.ACTION_PREV";

    private static MusicTrack currentTrack = new MusicTrack();
    private static String currentLyric = "♪ AquaMusic Hi-Fi Player ♪";

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId);
        }
    }

    public static void updateTrackInfo(Context context, MusicTrack track, String activeLyric) {
        if (track != null) {
            currentTrack = track;
        }
        if (activeLyric != null && !activeLyric.isEmpty()) {
            currentLyric = activeLyric;
        }

        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        ComponentName componentName = new ComponentName(context, AquaAppWidgetProvider.class);
        int[] appWidgetIds = manager.getAppWidgetIds(componentName);
        for (int id : appWidgetIds) {
            updateAppWidget(context, manager, id);
        }
    }

    private static void updateAppWidget(Context context, AppWidgetManager appWidgetManager, int appWidgetId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_player);

        // Track details
        views.setTextViewText(R.id.widget_title, currentTrack.title);
        views.setTextViewText(R.id.widget_artist, currentTrack.artist);
        views.setTextViewText(R.id.widget_lyrics_line, currentLyric);

        // Play/Pause icon toggle
        if (currentTrack.isPlaying) {
            views.setImageViewResource(R.id.widget_btn_play, R.drawable.ic_pause);
        } else {
            views.setImageViewResource(R.id.widget_btn_play, R.drawable.ic_play);
        }

        // Dynamic theme styling - user requirement: "the icon must also change color with theme"
        try {
            int themeColor = Color.parseColor(currentTrack.themeColor);
            views.setInt(R.id.widget_app_logo, "setColorFilter", themeColor);
            views.setInt(R.id.widget_theme_badge, "setTextColor", themeColor);
            views.setInt(R.id.widget_lyrics_line, "setTextColor", themeColor);
        } catch (Exception ignored) {
            int fallbackColor = 0xFF8A2BE2; // Aqua Violet
            views.setInt(R.id.widget_app_logo, "setColorFilter", fallbackColor);
            views.setInt(R.id.widget_theme_badge, "setTextColor", fallbackColor);
            views.setInt(R.id.widget_lyrics_line, "setTextColor", fallbackColor);
        }

        // PendingIntent to launch main app on container click
        Intent mainIntent = new Intent(context, MainActivity.class);
        PendingIntent mainPending = PendingIntent.getActivity(
            context, 0, mainIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_container, mainPending);
        views.setOnClickPendingIntent(R.id.widget_album_art, mainPending);

        // Play/Pause control
        Intent playIntent = new Intent(context, AquaMediaService.class);
        playIntent.setAction(AquaMediaService.ACTION_TOGGLE_PLAY);
        PendingIntent playPending = PendingIntent.getService(
            context, 1, playIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_btn_play, playPending);

        // Next control
        Intent nextIntent = new Intent(context, AquaMediaService.class);
        nextIntent.setAction(AquaMediaService.ACTION_NEXT);
        PendingIntent nextPending = PendingIntent.getService(
            context, 2, nextIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_btn_next, nextPending);

        // Prev control
        Intent prevIntent = new Intent(context, AquaMediaService.class);
        prevIntent.setAction(AquaMediaService.ACTION_PREV);
        PendingIntent prevPending = PendingIntent.getService(
            context, 3, prevIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_btn_prev, prevPending);

        appWidgetManager.updateAppWidget(appWidgetId, views);
    }
}

