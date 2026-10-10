package com.aquamusic.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import java.io.File;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

/**
 * AquaMusic Foreground Media Playback Service.
 * Manages native MediaPlayer, MediaSession (system media controls, Bluetooth, Android Auto),
 * MediaStyle notifications, hardware Equalizer/BassBoost DSP, and widget broadcasts.
 */
public class AquaMediaService extends Service implements MediaPlayer.OnPreparedListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener, MediaPlayer.OnSeekCompleteListener, CoverArtLoader.Callback {

    private static final String TAG = "AquaMediaService";
    public static final String CHANNEL_ID = "aquamusic_playback_channel";
    private static final int NOTIFICATION_ID = 1001;

    public static final String ACTION_PLAY = "com.aquamusic.app.ACTION_PLAY";
    public static final String ACTION_PAUSE = "com.aquamusic.app.ACTION_PAUSE";
    public static final String ACTION_TOGGLE_PLAY = "com.aquamusic.app.ACTION_TOGGLE_PLAY";
    public static final String ACTION_NEXT = "com.aquamusic.app.ACTION_NEXT";
    public static final String ACTION_PREV = "com.aquamusic.app.ACTION_PREV";
    public static final String ACTION_SEEK = "com.aquamusic.app.ACTION_SEEK";
    public static final String ACTION_UPDATE_TRACK = "com.aquamusic.app.ACTION_UPDATE_TRACK";
    public static final String ACTION_SET_PRESET = "com.aquamusic.app.ACTION_SET_PRESET";
    public static final String ACTION_SET_EQ_BAND = "com.aquamusic.app.ACTION_SET_EQ_BAND";
    public static final String ACTION_SET_BASS = "com.aquamusic.app.ACTION_SET_BASS";
    public static final String ACTION_UPDATE_LYRICS = "com.aquamusic.app.ACTION_UPDATE_LYRICS";
    public static final String ACTION_TOGGLE_SHUFFLE = "com.aquamusic.app.ACTION_TOGGLE_SHUFFLE";
    public static final String ACTION_TOGGLE_REPEAT = "com.aquamusic.app.ACTION_TOGGLE_REPEAT";

    public static final String BROADCAST_TRACK_STATE = "com.aquamusic.app.BROADCAST_TRACK_STATE";
    public static final String BROADCAST_PROGRESS_TICK = "com.aquamusic.app.BROADCAST_PROGRESS_TICK";

    private static MusicTrack activeTrack = new MusicTrack();
    private static AquaMediaService instance = null;

    public static boolean isShuffleEnabled = false;
    public static int repeatMode = 0; // 0 = off, 1 = all, 2 = one
    public static final java.util.List<MusicTrack> playQueue = new java.util.ArrayList<MusicTrack>();
    private volatile boolean isSeeking = false;

    public static java.util.List<MusicTrack> getPlayQueue() {
        return playQueue;
    }

    public static synchronized void setPlayQueue(java.util.List<MusicTrack> queue) {
        playQueue.clear();
        if (queue != null) playQueue.addAll(queue);
    }

    private MediaPlayer mediaPlayer;
    private MediaSession mediaSession;
    private EqualizerManager equalizerManager;
    private AudioManager audioManager;
    private final Handler progressHandler = new Handler(Looper.getMainLooper());
    private ProgressTickerRunnable progressTickerRunnable;
    private Bitmap currentCoverBitmap = null;

    private boolean isPrepared = false;
    private boolean isPreparing = false;

    private IBinder binder;

    public static class LocalBinder extends Binder {
        private final AquaMediaService service;

        public LocalBinder(AquaMediaService service) {
            this.service = service;
        }

        public AquaMediaService getService() {
            return service;
        }
    }

    public static class AquaSessionCallback extends MediaSession.Callback {
        private final AquaMediaService service;

        public AquaSessionCallback(AquaMediaService service) {
            this.service = service;
        }

        @Override
        public void onPlay() {
            if (service != null) service.playMedia();
        }

        @Override
        public void onPause() {
            if (service != null) service.pauseMedia();
        }

        @Override
        public void onSkipToNext() {
            if (service != null) service.skipNext();
        }

        @Override
        public void onSkipToPrevious() {
            if (service != null) service.skipPrev();
        }

        @Override
        public void onSeekTo(long pos) {
            if (service != null) service.seekToPosition(pos);
        }

        @Override
        public void onStop() {
            if (service != null) service.pauseMedia();
        }

        @Override
        public void onFastForward() {
            if (service != null) service.seekToPosition(service.getCurrentPositionMs() + 10000);
        }

        @Override
        public void onRewind() {
            if (service != null) service.seekToPosition(Math.max(0, service.getCurrentPositionMs() - 10000));
        }


        @Override
        public void onCustomAction(String action, Bundle extras) {
            if ("Shuffle".equalsIgnoreCase(action) || "ACTION_SHUFFLE".equalsIgnoreCase(action)) {
                isShuffleEnabled = !isShuffleEnabled;
                Intent intent = new Intent("com.aquamusic.app.WEB_ACTION");
                intent.putExtra("action", "toggle_shuffle");
                if (service != null) service.sendBroadcast(intent);
            } else if ("Repeat".equalsIgnoreCase(action) || "ACTION_REPEAT".equalsIgnoreCase(action)) {
                repeatMode = (repeatMode + 1) % 3;
                Intent intent = new Intent("com.aquamusic.app.WEB_ACTION");
                intent.putExtra("action", "toggle_repeat");
                if (service != null) service.sendBroadcast(intent);
            }
        }
    }

    public static class ProgressTickerRunnable implements Runnable {
        private final AquaMediaService service;

        public ProgressTickerRunnable(AquaMediaService service) {
            this.service = service;
        }

        @Override
        public void run() {
            if (service == null || service.isSeeking) return;
            if (AquaMediaService.isPlaying()) {
                long current = service.getCurrentPositionMs();
                activeTrack.currentPositionMs = current;

                Intent intent = new Intent(BROADCAST_PROGRESS_TICK);
                intent.putExtra("position_ms", current);
                intent.putExtra("duration_ms", service.getDurationMs());
                service.sendBroadcast(intent);

                String activeLyric = "";
                if (activeTrack.lrcLyrics != null && !activeTrack.lrcLyrics.isEmpty()) {
                    LyricsSyncEngine engine = new LyricsSyncEngine();
                    engine.loadLrc(activeTrack.lrcLyrics);
                    activeLyric = engine.getActiveLineText(current);
                }
                AquaAppWidgetProvider.updateTrackInfo(service, activeTrack, activeLyric);
            }
            service.progressHandler.postDelayed(this, 400);
        }
    }

    public static boolean isPlaying() {
        if (instance != null && instance.mediaPlayer != null) {
            try {
                return instance.isPrepared && instance.mediaPlayer.isPlaying();
            } catch (Exception ignored) {}
        }
        return activeTrack.isPlaying;
    }

    public static MusicTrack getActiveTrack() {
        return activeTrack;
    }

    public long getCurrentPositionMs() {
        if (mediaPlayer != null && isPrepared) {
            try {
                return mediaPlayer.getCurrentPosition();
            } catch (Exception ignored) {}
        }
        return activeTrack.currentPositionMs;
    }

    public long getDurationMs() {
        if (mediaPlayer != null && isPrepared) {
            try {
                long d = mediaPlayer.getDuration();
                if (d > 0) return d;
            } catch (Exception ignored) {}
        }
        return activeTrack.durationMs;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        binder = new LocalBinder(this);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        equalizerManager = new EqualizerManager();

        createNotificationChannel();
        initMediaSession();
        initMediaPlayer();

        // Android 14/15 Requirement: Start foreground service immediately in onCreate()
        startForegroundCompat();

        startProgressTicker();
    }

    private void initMediaPlayer() {
        if (mediaPlayer != null) {
            try { mediaPlayer.release(); } catch (Exception ignored) {}
        }
        mediaPlayer = new MediaPlayer();
        mediaPlayer.setAudioAttributes(
            new AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build()
        );
        mediaPlayer.setOnPreparedListener(this);
        mediaPlayer.setOnCompletionListener(this);
        mediaPlayer.setOnErrorListener(this);

        equalizerManager.attachAudioSession(mediaPlayer.getAudioSessionId());
    }

    private void initMediaSession() {
        mediaSession = new MediaSession(this, "AquaMediaSession");
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);

        Intent mbrIntent = new Intent(Intent.ACTION_MEDIA_BUTTON, null, this, MediaButtonReceiver.class);
        PendingIntent mbrPending = PendingIntent.getBroadcast(this, 0, mbrIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        mediaSession.setMediaButtonReceiver(mbrPending);

        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        mediaSession.setSessionActivity(openPending);

        mediaSession.setCallback(new AquaSessionCallback(this));
        mediaSession.setActive(true);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription(getString(R.string.notification_channel_desc));
            channel.setShowBadge(false);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);

            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private void startForegroundCompat() {
        try {
            Notification notification = buildNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error in startForegroundCompat: " + e.getMessage());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundCompat();

        if (intent == null || intent.getAction() == null) {
            return START_STICKY;
        }

        String action = intent.getAction();
        Log.d(TAG, "onStartCommand: " + action);

        switch (action) {
            case ACTION_PLAY:
                playMedia();
                break;
            case ACTION_PAUSE:
                pauseMedia();
                break;
            case ACTION_TOGGLE_PLAY:
                if (isPlaying()) pauseMedia(); else playMedia();
                break;
            case ACTION_NEXT:
                skipNext();
                break;
            case ACTION_PREV:
                skipPrev();
                break;
            case ACTION_SEEK:
                long pos = intent.getLongExtra("position_ms", 0);
                seekToPosition(pos);
                break;
            case ACTION_UPDATE_TRACK:
                String trackJson = intent.getStringExtra("track_json");
                if (trackJson != null) {
                    MusicTrack track = MusicTrack.fromJson(trackJson);
                    loadAndPlayTrack(track);
                }
                break;
            case ACTION_SET_PRESET:
                String preset = intent.getStringExtra("preset");
                if (preset != null) equalizerManager.setPreset(preset);
                break;
            case ACTION_SET_EQ_BAND:
                int band = intent.getIntExtra("band", 0);
                int level = intent.getIntExtra("level", 0);
                equalizerManager.setBandLevel(band, level);
                break;
            case ACTION_SET_BASS:
                int strength = intent.getIntExtra("strength", 0);
                equalizerManager.setBassBoostStrength(strength);
                break;
            case ACTION_UPDATE_LYRICS:
                String lyr = intent.getStringExtra("lyrics");
                if (lyr != null && activeTrack != null) {
                    activeTrack.lrcLyrics = lyr;
                    notifyStateChange();
                }
                break;
            case ACTION_TOGGLE_SHUFFLE:
                isShuffleEnabled = !isShuffleEnabled;
                notifyStateChange();
                break;
            case ACTION_TOGGLE_REPEAT:
                repeatMode = (repeatMode + 1) % 3;
                notifyStateChange();
                break;
        }

        updateNotification();
        return START_STICKY;
    }

    public synchronized void loadAndPlayTrack(MusicTrack track) {
        if (track == null) return;
        if (activeTrack != null && track.id != null && track.id.equals(activeTrack.id) && isPrepared) {
            playMedia();
            return;
        }
        activeTrack = track;
        isPrepared = false;
        isPreparing = false;
        synchronized (playQueue) {
            boolean found = false;
            for (MusicTrack t : playQueue) {
                if (t.id != null && t.id.equals(track.id)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                playQueue.add(0, track);
            }
        }

        // Fetch companion/cached/online lyrics if missing
        if (track.lrcLyrics == null || track.lrcLyrics.trim().isEmpty() || !track.lrcLyrics.contains("[")) {
            LyricsFetcher.fetch(this, track, new ServiceLyricsCallback(this, track.id));
        }

        try {
            if (mediaPlayer != null) {
                mediaPlayer.reset();
            } else {
                initMediaPlayer();
            }

            if (track.audioUrl != null && !track.audioUrl.isEmpty()) {
                isPreparing = true;
                String url = track.audioUrl;
                if (url.startsWith("content://") || url.startsWith("file://")) {
                    mediaPlayer.setDataSource(this, Uri.parse(url));
                    mediaPlayer.prepareAsync();
                } else if (url.startsWith("/")) {
                    mediaPlayer.setDataSource(url);
                    mediaPlayer.prepareAsync();
                } else if (url.contains("dl_") || (track.id != null && track.id.startsWith("dl_"))) {
                    String cleanKey = (track.id != null && track.id.startsWith("dl_")) ? track.id : url;
                    File f = NativeDownloadManager.getInstance(this).findDownloadedFile(cleanKey);
                    if (f != null && f.exists()) {
                        mediaPlayer.setDataSource(f.getAbsolutePath());
                        mediaPlayer.prepareAsync();
                    } else {
                        throw new Exception("Downloaded audio file not found on disk");
                    }
                } else if (url.contains("local_")) {
                    String trackId = url;
                    if (url.contains("/api/stream/")) {
                        trackId = url.substring(url.indexOf("/api/stream/") + 12);
                    }
                    LocalMediaScanner.DeviceTrack local = LocalMediaScanner.getTrack(trackId);
                    if (local == null) {
                        LocalMediaScanner.scanTracks(this, false);
                        local = LocalMediaScanner.getTrack(trackId);
                    }
                    if (local != null) {
                        if (local.contentUri != null) {
                            mediaPlayer.setDataSource(this, local.contentUri);
                        } else if (local.dataPath != null) {
                            mediaPlayer.setDataSource(local.dataPath);
                        }
                    } else {
                        mediaPlayer.setDataSource(url);
                    }
                    mediaPlayer.prepareAsync();
                } else {
                    // Online YouTube track (e.g. /api/stream/dQw4w9WgXcQ or video ID)
                    String videoId = track.id;
                    if (url.contains("/api/stream/")) {
                        videoId = url.substring(url.indexOf("/api/stream/") + 12);
                    }
                    if (videoId.contains("?")) {
                        videoId = videoId.substring(0, videoId.indexOf("?"));
                    }
                    if (videoId.endsWith(".m4a")) videoId = videoId.substring(0, videoId.length() - 4);
                    if (videoId.endsWith(".webm")) videoId = videoId.substring(0, videoId.length() - 5);

                    Thread resolverThread = new Thread(new OnlineStreamResolverRunnable(this, videoId));
                    resolverThread.setDaemon(true);
                    resolverThread.setName("OnlineStreamResolver");
                    resolverThread.start();
                }
            }
        } catch (Exception e) {
            isPreparing = false;
            Log.e(TAG, "Error playing audio source: " + e.getMessage());
        }

        CoverArtLoader.load(this, track.coverArtUrl, this);
        updateMediaSessionMetadata();
        notifyStateChange();
    }

    @Override
    public void onPrepared(MediaPlayer mp) {
        isPrepared = true;
        isPreparing = false;
        try {
            mp.start();
            activeTrack.isPlaying = true;
            activeTrack.durationMs = mp.getDuration();
            updateMediaSessionState(PlaybackState.STATE_PLAYING);
            updateNotification();
            notifyStateChange();
        } catch (Exception e) {
            Log.e(TAG, "Error starting MediaPlayer on prepared: " + e.getMessage());
        }
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        activeTrack.isPlaying = false;
        updateMediaSessionState(PlaybackState.STATE_PAUSED);
        skipNext();
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        Log.e(TAG, "MediaPlayer error: what=" + what + ", extra=" + extra);
        isPrepared = false;
        isPreparing = false;
        activeTrack.isPlaying = false;
        updateMediaSessionState(PlaybackState.STATE_PAUSED);
        updateNotification();
        notifyStateChange();
        return true; // Error handled cleanly
    }

    public void playMedia() {
        if (mediaPlayer != null) {
            if (isPrepared) {
                if (!mediaPlayer.isPlaying()) {
                    try {
                        mediaPlayer.start();
                        activeTrack.isPlaying = true;
                        updateMediaSessionState(PlaybackState.STATE_PLAYING);
                        updateNotification();
                        notifyStateChange();
                    } catch (Exception e) {
                        Log.e(TAG, "Error resuming MediaPlayer: " + e.getMessage());
                    }
                }
            } else if (!isPreparing && activeTrack != null && activeTrack.audioUrl != null && !activeTrack.audioUrl.isEmpty()) {
                loadAndPlayTrack(activeTrack);
            }
        }
    }

    public void pauseMedia() {
        if (mediaPlayer != null && isPrepared) {
            try {
                if (mediaPlayer.isPlaying()) {
                    mediaPlayer.pause();
                }
            } catch (Exception ignored) {}
            activeTrack.isPlaying = false;
            updateMediaSessionState(PlaybackState.STATE_PAUSED);
            updateNotification();
            notifyStateChange();
        }
    }

    @Override
    public void onSeekComplete(MediaPlayer mp) {
        isSeeking = false;
        notifyStateChange();
    }

    public void seekToPosition(long positionMs) {
        if (mediaPlayer != null && isPrepared) {
            try {
                isSeeking = true;
                activeTrack.currentPositionMs = positionMs;
                mediaPlayer.setOnSeekCompleteListener(this);
                mediaPlayer.seekTo((int) positionMs);
                updateMediaSessionState(activeTrack.isPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED);
            } catch (Exception ignored) {
                isSeeking = false;
            }
        }
    }

    public void skipNext() {
        Intent intent = new Intent("com.aquamusic.app.WEB_ACTION");
        intent.putExtra("action", "next");
        sendBroadcast(intent);
    }

    public void skipPrev() {
        Intent intent = new Intent("com.aquamusic.app.WEB_ACTION");
        intent.putExtra("action", "prev");
        sendBroadcast(intent);
    }

    private void updateMediaSessionState(int state) {
        if (mediaSession == null) return;
        long pos = getCurrentPositionMs();
        float speed = (state == PlaybackState.STATE_PLAYING) ? 1.0f : 0.0f;

        // Exact full Samsung One UI Keyguard & MediaSession actions mask (2481023)
        long actions = 2481023L;

        Bundle customExtras = new Bundle();
        PlaybackState.CustomAction shuffleAction = new PlaybackState.CustomAction.Builder(
            "Shuffle", "Shuffle", R.drawable.ic_stat_music
        ).setExtras(customExtras).build();

        PlaybackState.CustomAction repeatAction = new PlaybackState.CustomAction.Builder(
            "Repeat", "Repeat", R.drawable.ic_stat_music
        ).setExtras(customExtras).build();

        PlaybackState.Builder psb = new PlaybackState.Builder()
            .setActions(actions)
            .addCustomAction(shuffleAction)
            .addCustomAction(repeatAction)
            .setActiveQueueItemId(activeTrack != null && activeTrack.id != null ? Math.abs((long) activeTrack.id.hashCode()) : 1L)
            .setState(state, pos, speed);

        mediaSession.setPlaybackState(psb.build());
    }

    private void updateMediaSessionMetadata() {
        if (mediaSession == null) return;
        MediaMetadata.Builder builder = new MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, activeTrack.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, activeTrack.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, activeTrack.album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, activeTrack.durationMs);

        if (currentCoverBitmap != null) {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, currentCoverBitmap);
        }
        mediaSession.setMetadata(builder.build());
    }

    private Notification buildNotification() {
        PendingIntent mainPending = PendingIntent.getActivity(
            this, 0, new Intent(this, MainActivity.class),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        PendingIntent prevPending = PendingIntent.getService(
            this, 1, new Intent(this, AquaMediaService.class).setAction(ACTION_PREV),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        PendingIntent playPending = PendingIntent.getService(
            this, 2, new Intent(this, AquaMediaService.class).setAction(ACTION_TOGGLE_PLAY),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        PendingIntent nextPending = PendingIntent.getService(
            this, 3, new Intent(this, AquaMediaService.class).setAction(ACTION_NEXT),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        int playPauseIcon = isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play;
        String playPauseTitle = isPlaying() ? "Pause" : "Play";

        Notification.MediaStyle mediaStyle = new Notification.MediaStyle()
            .setMediaSession(mediaSession != null ? mediaSession.getSessionToken() : null)
            .setShowActionsInCompactView(0, 1, 2);

        String title = (activeTrack != null && activeTrack.title != null && !activeTrack.title.isEmpty()) ? activeTrack.title : "AquaMusic";
        String artist = (activeTrack != null && activeTrack.artist != null && !activeTrack.artist.isEmpty()) ? activeTrack.artist : "Hi-Fi Audio Player";
        String album = (activeTrack != null && activeTrack.album != null) ? activeTrack.album : "";

        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle(title)
            .setContentText(artist)
            .setSubText(album)
            .setContentIntent(mainPending)
            .setStyle(mediaStyle)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(isPlaying())
            .addAction(R.drawable.ic_prev, "Previous", prevPending)
            .addAction(playPauseIcon, playPauseTitle, playPending)
            .addAction(R.drawable.ic_next, "Next", nextPending);

        if (currentCoverBitmap != null) {
            builder.setLargeIcon(currentCoverBitmap);
        } else {
            try {
                Bitmap favBmp = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.ic_launcher);
                if (favBmp != null) {
                    builder.setLargeIcon(favBmp);
                }
            } catch (Exception ignored) {}
        }

        try {
            int themeColor = Color.parseColor(activeTrack.themeColor);
            builder.setColor(themeColor);
            builder.setColorized(true);
        } catch (Exception ignored) {}

        return builder.build();
    }

    private void updateNotification() {
        startForegroundCompat();
    }

    @Override
    public void onLoaded(Bitmap bitmap) {
        currentCoverBitmap = bitmap;
        updateMediaSessionMetadata();
        updateNotification();
    }

    private void startProgressTicker() {
        progressTickerRunnable = new ProgressTickerRunnable(this);
        progressHandler.postDelayed(progressTickerRunnable, 1000);
    }

    private void notifyStateChange() {
        Intent intent = new Intent(BROADCAST_TRACK_STATE);
        intent.putExtra("track_json", activeTrack.toJson().toString());
        sendBroadcast(intent);

        AquaAppWidgetProvider.updateTrackInfo(this, activeTrack, "");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (progressTickerRunnable != null) {
            progressHandler.removeCallbacks(progressTickerRunnable);
        }
        if (mediaPlayer != null) {
            try { mediaPlayer.release(); } catch (Exception ignored) {}
            mediaPlayer = null;
        }
        if (mediaSession != null) {
            mediaSession.release();
            mediaSession = null;
        }
        if (equalizerManager != null) {
            equalizerManager.release();
            equalizerManager = null;
        }
        instance = null;
    }

    public static class OnlineStreamResolverRunnable implements Runnable {
        private final AquaMediaService service;
        private final String videoId;

        public OnlineStreamResolverRunnable(AquaMediaService service, String videoId) {
            this.service = service;
            this.videoId = videoId;
        }

        @Override
        public void run() {
            try {
                StreamExtractor.CachedStream stream = StreamExtractor.getStreamUrl(videoId);
                service.progressHandler.post(new MediaPlayerSetupRunnable(service, videoId, stream));
            } catch (Exception e) {
                Log.e(TAG, "Failed resolving stream in background: " + e.getMessage());
                service.isPreparing = false;
                service.notifyStateChange();
            }
        }
    }

    public static class MediaPlayerSetupRunnable implements Runnable {
        private final AquaMediaService service;
        private final String videoId;
        private final StreamExtractor.CachedStream stream;

        public MediaPlayerSetupRunnable(AquaMediaService service, String videoId, StreamExtractor.CachedStream stream) {
            this.service = service;
            this.videoId = videoId;
            this.stream = stream;
        }

        @Override
        public void run() {
            if (service.mediaPlayer == null || service.activeTrack == null) return;
            if (stream == null || stream.streamUrl == null) {
                Log.e(TAG, "Failed to resolve stream for videoId: " + videoId);
                service.isPreparing = false;
                service.notifyStateChange();
                return;
            }
            try {
                String proxyUrl = LocalStreamProxy.getInstance().getStreamUrl(videoId);
                service.mediaPlayer.setDataSource(proxyUrl);
                service.mediaPlayer.prepareAsync();
            } catch (Exception e) {
                service.isPreparing = false;
                Log.e(TAG, "Error setting online MediaPlayer data source: " + e.getMessage());
            }
        }
    }

    public static class ServiceLyricsCallback implements LyricsFetcher.Callback {
        private final AquaMediaService service;
        private final String trackId;

        public ServiceLyricsCallback(AquaMediaService service, String trackId) {
            this.service = service;
            this.trackId = trackId;
        }

        @Override
        public void onLyricsFetched(String lrcContent, boolean isSynced) {
            if (service != null && lrcContent != null && !lrcContent.isEmpty() &&
                activeTrack != null && trackId != null && trackId.equals(activeTrack.id)) {
                activeTrack.lrcLyrics = lrcContent;
                service.notifyStateChange();
            }
        }
    }
}
