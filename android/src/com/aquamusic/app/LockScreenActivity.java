package com.aquamusic.app;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Refined iOS 26-inspired lock screen music player for AquaMusic.
 * Features:
 * - Edge-to-edge full-bleed ambient wallpaper matching the artwork color
 * - Letterbox-free YouTube & audio cover art loader with automatic border cropping
 * - Generative animated procedural wallpaper for tracks without artwork
 * - Large iOS bold clock and date display
 * - Complete transport controls row: Shuffle, Prev, Play/Pause, Next, Repeat
 * - Secondary controls row: Favorite, Lyrics toggle, Playlist toggle, 3-dots Menu
 * - Vertical scrollable Playlist queue with track numbers and active track indicator
 * - Synchronized lyrics panel with real LRCLIB online fetching and polite fallback
 * - Frosted glass 3-dots Action Sheet modal: Hardware Equalizer presets & Autopilot toggle
 * - Contrast normalization engine preventing dark-on-dark or washed-out theme clashes
 */
public class LockScreenActivity extends Activity implements View.OnClickListener,
        SeekBar.OnSeekBarChangeListener, CoverArtLoader.Callback {

    private FrameLayout lockscreenRoot;
    private ImageView imgWallpaperArt;
    private GenerativeWallpaperView generativeWallpaperView;
    private View vignetteOverlay;

    // Center interactive areas
    private FrameLayout centerContainer;
    private FrameLayout lyricsOverlay;
    private LinearLayout playlistContainer;
    private TextView playlistHeader;
    private Button btnClosePlaylist;
    private ScrollView playlistScrollView;
    private LinearLayout playlistItemsContainer;

    // Frosted Glass Card components
    private LinearLayout iosCard;
    private TextView txtTitle, txtArtist, txtQualityBadge, txtTimeCurrent, txtTimeRemaining, txtQueueInfo;
    private EqualizerWaveformView waveformBars;
    private SeekBar seekBar;

    // Primary controls
    private ImageButton btnShuffle, btnPrev, btnPlayPause, btnNext, btnRepeat;

    // Secondary controls
    private ImageButton btnFavorite, btnLyrics, btnPlaylist, btnMore;

    // Bottom shortcuts
    private ImageButton btnFlashlight, btnCamera;
    private View homeIndicator;

    // 3-dots overflow action sheet
    private FrameLayout overflowSheetOverlay;
    private LinearLayout overflowSheet;
    private Button btnEqFlat, btnEqBass, btnEqVocal, btnEqTreble, btnEqEdm;
    private LinearLayout overflowAutopilotRow;
    private TextView txtAutopilotStatus;
    private TextView overflowTrackInfo;
    private Button btnOverflowDismiss;

    // Lyrics overlay components
    private ScrollView lyricsScrollView;
    private LinearLayout lyricsLinesContainer;
    private Button btnLyricsScaleDown, btnLyricsScaleUp, btnLyricsReturnArt;
    private View lyricsEmptyContainer;
    private float currentLyricFontSizeSp = 18f;

    private final LyricsSyncEngine lyricsEngine = new LyricsSyncEngine();
    private final List<TextView> lyricLineViews = new ArrayList<>();
    private int currentHighlightedIndex = -1;

    private boolean isUserSeeking = false;
    private boolean isFavorite = false;
    private boolean isFlashlightOn = false;
    private boolean isAutopilotOn = false;
    private String currentEqPreset = "Flat";

    // Mode: 0 = Wallpaper, 1 = Lyrics, 2 = Playlist
    private int currentDisplayMode = 0;

    private MusicTrack currentTrack = new MusicTrack();
    private LockMediaReceiver mediaReceiver;
    private UserPresentReceiver unlockReceiver;
    private int dominantAccentColor = 0xFF8B5CF6;
    private SharedPreferences prefs;

    public static class LockMediaReceiver extends BroadcastReceiver {
        private final LockScreenActivity activity;

        public LockMediaReceiver(LockScreenActivity activity) {
            this.activity = activity;
        }

        @Override
        public void onReceive(Context context, Intent intent) {
            if (activity == null || intent == null) return;
            String action = intent.getAction();
            if (AquaMediaService.BROADCAST_TRACK_STATE.equals(action)) {
                String json = intent.getStringExtra("track_json");
                if (json != null) {
                    activity.currentTrack = MusicTrack.fromJson(json);
                    activity.updateUiWithTrack(activity.currentTrack);
                }
            } else if (AquaMediaService.BROADCAST_PROGRESS_TICK.equals(action)) {
                long pos = intent.getLongExtra("position_ms", 0);
                long dur = intent.getLongExtra("duration_ms", 0);
                activity.updateProgress(pos, dur);
            }
        }
    }

    public static class UserPresentReceiver extends BroadcastReceiver {
        private final LockScreenActivity activity;

        public UserPresentReceiver(LockScreenActivity activity) {
            this.activity = activity;
        }

        @Override
        public void onReceive(Context context, Intent intent) {
            if (activity != null && intent != null) {
                String act = intent.getAction();
                if (Intent.ACTION_USER_PRESENT.equals(act) || Intent.ACTION_SCREEN_OFF.equals(act)) {
                    activity.finish();
                }
            }
        }
    }

    public static class AutoScrollRunnable implements Runnable {
        private final ScrollView scrollView;
        private final View targetView;

        public AutoScrollRunnable(ScrollView scrollView, View targetView) {
            this.scrollView = scrollView;
            this.targetView = targetView;
        }

        @Override
        public void run() {
            if (scrollView == null || targetView == null) return;
            int lineTop = targetView.getTop();
            int lineHeight = targetView.getHeight();
            int scrollHeight = scrollView.getHeight();
            int targetY = lineTop - (scrollHeight / 2) + (lineHeight / 2);
            scrollView.smoothScrollTo(0, Math.max(0, targetY));
        }
    }

    public static class LockLyricsCallback implements LyricsFetcher.Callback {
        private final LockScreenActivity activity;
        private final String trackId;

        public LockLyricsCallback(LockScreenActivity activity, String trackId) {
            this.activity = activity;
            this.trackId = trackId;
        }

        @Override
        public void onLyricsFetched(String lrcContent, boolean isSynced) {
            if (activity != null && lrcContent != null && !lrcContent.trim().isEmpty() &&
                activity.currentTrack != null && trackId != null && trackId.equals(activity.currentTrack.id)) {
                activity.currentTrack.lrcLyrics = lrcContent;
                activity.lyricsEngine.loadLrc(lrcContent);
                activity.populateLyricsView();
            }
        }
    }

    public static class PlaylistItemClickListener implements View.OnClickListener {
        private final LockScreenActivity activity;
        private final MusicTrack track;

        public PlaylistItemClickListener(LockScreenActivity activity, MusicTrack track) {
            this.activity = activity;
            this.track = track;
        }

        @Override
        public void onClick(View v) {
            if (activity != null && track != null) {
                activity.playTrackDirect(track);
                activity.setDisplayMode(0);
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Verify keyguard is locked
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (km == null || !km.isKeyguardLocked()) {
            finish();
            return;
        }

        // Show when locked flag (API 27+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(false);
        }

        Window window = getWindow();
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON |
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON |
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        );

        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED |
            WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        );

        // Edge-to-edge transparent system bars
        window.getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        );
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);

        prefs = getSharedPreferences("aquamusic_lockscreen_prefs", Context.MODE_PRIVATE);
        isAutopilotOn = prefs.getBoolean("autopilot_enabled", false);
        currentEqPreset = prefs.getString("eq_preset", "Flat");

        setContentView(R.layout.activity_lockscreen);

        initViews();
        setupListeners();

        // Load active track
        currentTrack = AquaMediaService.getActiveTrack();
        updateUiWithTrack(currentTrack);

        // Register broadcast listener
        mediaReceiver = new LockMediaReceiver(this);
        IntentFilter filter = new IntentFilter();
        filter.addAction(AquaMediaService.BROADCAST_TRACK_STATE);
        filter.addAction(AquaMediaService.BROADCAST_PROGRESS_TICK);
        registerReceiver(mediaReceiver, filter, Context.RECEIVER_EXPORTED);

        // Register unlock listener
        unlockReceiver = new UserPresentReceiver(this);
        IntentFilter unlockFilter = new IntentFilter();
        unlockFilter.addAction(Intent.ACTION_USER_PRESENT);
        unlockFilter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(unlockReceiver, unlockFilter, Context.RECEIVER_EXPORTED);
    }

    @Override
    protected void onResume() {
        super.onResume();
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (km == null || !km.isKeyguardLocked()) {
            finish();
            return;
        }
        updateControlButtonsState();
    }

    private void initViews() {
        lockscreenRoot = findViewById(R.id.lockscreen_root);
        imgWallpaperArt = findViewById(R.id.lock_wallpaper_art);
        generativeWallpaperView = findViewById(R.id.lock_generative_wallpaper);
        vignetteOverlay = findViewById(R.id.lock_vignette_overlay);

        centerContainer = findViewById(R.id.lock_center_container);
        lyricsOverlay = findViewById(R.id.lock_lyrics_overlay);

        playlistContainer = findViewById(R.id.lock_playlist_container);
        playlistHeader = findViewById(R.id.lock_playlist_header);
        btnClosePlaylist = findViewById(R.id.btn_close_playlist);
        playlistScrollView = findViewById(R.id.lock_playlist_scrollview);
        playlistItemsContainer = findViewById(R.id.lock_playlist_items_container);

        iosCard = findViewById(R.id.lock_ios_card);
        txtTitle = findViewById(R.id.lock_track_title);
        txtArtist = findViewById(R.id.lock_track_artist);
        txtQualityBadge = findViewById(R.id.lock_quality_badge);
        waveformBars = findViewById(R.id.lock_waveform_bars);
        seekBar = findViewById(R.id.lock_seekbar);
        txtTimeCurrent = findViewById(R.id.lock_time_current);
        txtTimeRemaining = findViewById(R.id.lock_time_remaining);
        txtQueueInfo = findViewById(R.id.lock_queue_info);

        // Primary controls
        btnShuffle = findViewById(R.id.lock_btn_shuffle);
        btnPrev = findViewById(R.id.lock_btn_prev);
        btnPlayPause = findViewById(R.id.lock_btn_play_pause);
        btnNext = findViewById(R.id.lock_btn_next);
        btnRepeat = findViewById(R.id.lock_btn_repeat);

        // Secondary controls
        btnFavorite = findViewById(R.id.lock_btn_favorite);
        btnLyrics = findViewById(R.id.lock_btn_lyrics);
        btnPlaylist = findViewById(R.id.lock_btn_playlist);
        btnMore = findViewById(R.id.lock_btn_more);

        // Bottom shortcuts
        btnFlashlight = findViewById(R.id.lock_btn_flashlight);
        btnCamera = findViewById(R.id.lock_btn_camera);
        homeIndicator = findViewById(R.id.lock_home_indicator);

        // 3-dots action sheet
        overflowSheetOverlay = findViewById(R.id.lock_overflow_sheet_overlay);
        overflowSheet = findViewById(R.id.lock_overflow_sheet);
        btnEqFlat = findViewById(R.id.btn_eq_flat);
        btnEqBass = findViewById(R.id.btn_eq_bass);
        btnEqVocal = findViewById(R.id.btn_eq_vocal);
        btnEqTreble = findViewById(R.id.btn_eq_treble);
        btnEqEdm = findViewById(R.id.btn_eq_electronic);
        overflowAutopilotRow = findViewById(R.id.overflow_autopilot_row);
        txtAutopilotStatus = findViewById(R.id.txt_autopilot_status);
        overflowTrackInfo = findViewById(R.id.overflow_track_info);
        btnOverflowDismiss = findViewById(R.id.btn_overflow_dismiss);

        // Lyrics panel views
        lyricsScrollView = findViewById(R.id.lyrics_scrollview);
        lyricsLinesContainer = findViewById(R.id.lyrics_lines_container);
        btnLyricsScaleDown = findViewById(R.id.btn_lyrics_scale_down);
        btnLyricsScaleUp = findViewById(R.id.btn_lyrics_scale_up);
        btnLyricsReturnArt = findViewById(R.id.btn_lyrics_return_art);
        lyricsEmptyContainer = findViewById(R.id.lyrics_empty_container);

        updateAutopilotUi();
    }

    private void setupListeners() {
        if (btnPlayPause != null) btnPlayPause.setOnClickListener(this);
        if (btnPrev != null) btnPrev.setOnClickListener(this);
        if (btnNext != null) btnNext.setOnClickListener(this);
        if (btnShuffle != null) btnShuffle.setOnClickListener(this);
        if (btnRepeat != null) btnRepeat.setOnClickListener(this);

        if (btnFavorite != null) btnFavorite.setOnClickListener(this);
        if (btnLyrics != null) btnLyrics.setOnClickListener(this);
        if (btnPlaylist != null) btnPlaylist.setOnClickListener(this);
        if (btnMore != null) btnMore.setOnClickListener(this);

        if (btnClosePlaylist != null) btnClosePlaylist.setOnClickListener(this);
        if (btnFlashlight != null) btnFlashlight.setOnClickListener(this);
        if (btnCamera != null) btnCamera.setOnClickListener(this);
        if (homeIndicator != null) homeIndicator.setOnClickListener(this);

        if (btnLyricsScaleUp != null) btnLyricsScaleUp.setOnClickListener(this);
        if (btnLyricsScaleDown != null) btnLyricsScaleDown.setOnClickListener(this);
        if (btnLyricsReturnArt != null) btnLyricsReturnArt.setOnClickListener(this);

        if (overflowSheetOverlay != null) overflowSheetOverlay.setOnClickListener(this);
        if (btnOverflowDismiss != null) btnOverflowDismiss.setOnClickListener(this);
        if (overflowAutopilotRow != null) overflowAutopilotRow.setOnClickListener(this);

        if (btnEqFlat != null) btnEqFlat.setOnClickListener(this);
        if (btnEqBass != null) btnEqBass.setOnClickListener(this);
        if (btnEqVocal != null) btnEqVocal.setOnClickListener(this);
        if (btnEqTreble != null) btnEqTreble.setOnClickListener(this);
        if (btnEqEdm != null) btnEqEdm.setOnClickListener(this);

        if (seekBar != null) {
            seekBar.setOnSeekBarChangeListener(this);
        }
    }

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.lock_btn_play_pause) {
            sendServiceAction(AquaMediaService.ACTION_TOGGLE_PLAY);
        } else if (id == R.id.lock_btn_prev) {
            sendServiceAction(AquaMediaService.ACTION_PREV);
        } else if (id == R.id.lock_btn_next) {
            sendServiceAction(AquaMediaService.ACTION_NEXT);
        } else if (id == R.id.lock_btn_shuffle) {
            sendServiceAction(AquaMediaService.ACTION_TOGGLE_SHUFFLE);
            updateControlButtonsState();
        } else if (id == R.id.lock_btn_repeat) {
            sendServiceAction(AquaMediaService.ACTION_TOGGLE_REPEAT);
            updateControlButtonsState();
        } else if (id == R.id.lock_btn_favorite) {
            toggleFavorite();
        } else if (id == R.id.lock_btn_lyrics) {
            // Toggle between Lyrics (1) and Wallpaper (0)
            int nextMode = (currentDisplayMode == 1) ? 0 : 1;
            setDisplayMode(nextMode);
        } else if (id == R.id.lock_btn_playlist) {
            // Toggle between Playlist (2) and Wallpaper (0)
            int nextMode = (currentDisplayMode == 2) ? 0 : 2;
            setDisplayMode(nextMode);
        } else if (id == R.id.lock_btn_more) {
            showOverflowSheet(true);
        } else if (id == R.id.btn_close_playlist || id == R.id.btn_lyrics_return_art) {
            setDisplayMode(0);
        } else if (id == R.id.btn_overflow_dismiss || id == R.id.lock_overflow_sheet_overlay) {
            showOverflowSheet(false);
        } else if (id == R.id.overflow_autopilot_row) {
            toggleAutopilot();
        } else if (id == R.id.btn_eq_flat) {
            applyEqualizerPreset("Flat");
        } else if (id == R.id.btn_eq_bass) {
            applyEqualizerPreset("Bass Boost");
        } else if (id == R.id.btn_eq_vocal) {
            applyEqualizerPreset("Vocal");
        } else if (id == R.id.btn_eq_treble) {
            applyEqualizerPreset("Treble Boost");
        } else if (id == R.id.btn_eq_electronic) {
            applyEqualizerPreset("Club");
        } else if (id == R.id.lock_btn_camera || id == R.id.lock_home_indicator) {
            finish(); // Dismiss lockscreen and take user to app
        } else if (id == R.id.lock_btn_flashlight) {
            toggleFlashlight();
        } else if (id == R.id.btn_lyrics_scale_up) {
            if (currentLyricFontSizeSp < 32f) {
                currentLyricFontSizeSp += 2f;
                applyLyricFontSize();
            }
        } else if (id == R.id.btn_lyrics_scale_down) {
            if (currentLyricFontSizeSp > 12f) {
                currentLyricFontSizeSp -= 2f;
                applyLyricFontSize();
            }
        } else {
            // Check if user tapped a lyric line to seek
            Object tag = v.getTag();
            if (tag instanceof Long) {
                long seekMs = (Long) tag;
                Intent intent = new Intent(this, AquaMediaService.class);
                intent.setAction(AquaMediaService.ACTION_SEEK);
                intent.putExtra("position_ms", seekMs);
                startService(intent);
            }
        }
    }

    private void sendServiceAction(String action) {
        Intent intent = new Intent(this, AquaMediaService.class);
        intent.setAction(action);
        startService(intent);
    }

    private void showOverflowSheet(boolean show) {
        if (overflowSheetOverlay != null) {
            overflowSheetOverlay.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) {
                updateOverflowSheetContent();
            }
        }
    }

    private void updateOverflowSheetContent() {
        if (overflowTrackInfo != null && currentTrack != null) {
            String info = currentTrack.title + " • " + currentTrack.artist + "\n" +
                          (currentTrack.codec != null ? currentTrack.codec : "MP3") + " • " +
                          (currentTrack.bitrate > 0 ? currentTrack.bitrate : 320) + " kbps • Aqua DSP";
            overflowTrackInfo.setText(info);
        }
        highlightEqPresetButton(currentEqPreset);
        updateAutopilotUi();
    }

    private void applyEqualizerPreset(String preset) {
        currentEqPreset = preset;
        if (prefs != null) {
            prefs.edit().putString("eq_preset", preset).apply();
        }
        Intent intent = new Intent(this, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_SET_PRESET);
        intent.putExtra("preset", preset);
        startService(intent);
        highlightEqPresetButton(preset);
    }

    private void highlightEqPresetButton(String preset) {
        int activeBg = dominantAccentColor;
        int defaultColor = 0xCCFFFFFF;

        if (btnEqFlat != null) btnEqFlat.setTextColor("flat".equalsIgnoreCase(preset) ? activeBg : defaultColor);
        if (btnEqBass != null) btnEqBass.setTextColor(preset.toLowerCase().contains("bass") ? activeBg : defaultColor);
        if (btnEqVocal != null) btnEqVocal.setTextColor("vocal".equalsIgnoreCase(preset) ? activeBg : defaultColor);
        if (btnEqTreble != null) btnEqTreble.setTextColor(preset.toLowerCase().contains("treble") ? activeBg : defaultColor);
        if (btnEqEdm != null) btnEqEdm.setTextColor(preset.toLowerCase().contains("club") || preset.toLowerCase().contains("electronic") ? activeBg : defaultColor);
    }

    private void toggleAutopilot() {
        isAutopilotOn = !isAutopilotOn;
        if (prefs != null) {
            prefs.edit().putBoolean("autopilot_enabled", isAutopilotOn).apply();
        }
        updateAutopilotUi();
    }

    private void updateAutopilotUi() {
        if (txtAutopilotStatus != null) {
            txtAutopilotStatus.setText(isAutopilotOn ? "ON" : "OFF");
            txtAutopilotStatus.setTextColor(isAutopilotOn ? dominantAccentColor : 0x80FFFFFF);
        }
    }

    private void playTrackDirect(MusicTrack track) {
        if (track == null) return;
        Intent intent = new Intent(this, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_UPDATE_TRACK);
        intent.putExtra("track_json", track.toJson().toString());
        startService(intent);
    }

    private void setDisplayMode(int mode) {
        this.currentDisplayMode = mode;
        if (lyricsOverlay != null) {
            lyricsOverlay.setVisibility(mode == 1 ? View.VISIBLE : View.GONE);
        }
        if (playlistContainer != null) {
            playlistContainer.setVisibility(mode == 2 ? View.VISIBLE : View.GONE);
            if (mode == 2) {
                populatePlaylist();
            }
        }
        updateControlButtonsState();
    }

    private void toggleFavorite() {
        isFavorite = !isFavorite;
        if (btnFavorite != null) {
            btnFavorite.setImageResource(isFavorite ? R.drawable.ic_star_filled : R.drawable.ic_star);
            btnFavorite.setColorFilter(isFavorite ? dominantAccentColor : 0x80FFFFFF);
        }
    }

    private void toggleFlashlight() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            if (cm != null) {
                try {
                    String[] ids = cm.getCameraIdList();
                    if (ids != null && ids.length > 0) {
                        isFlashlightOn = !isFlashlightOn;
                        cm.setTorchMode(ids[0], isFlashlightOn);
                        if (btnFlashlight != null) {
                            btnFlashlight.setColorFilter(isFlashlightOn ? dominantAccentColor : Color.WHITE);
                        }
                    }
                } catch (Exception ignored) {}
            }
        }
    }

    private void updateControlButtonsState() {
        int accent = dominantAccentColor;

        // Shuffle button: accent when enabled, dimmed white when disabled
        if (btnShuffle != null) {
            btnShuffle.setColorFilter(AquaMediaService.isShuffleEnabled ? accent : 0x80FFFFFF);
        }

        // Repeat button: dimmed when 0 (off), accent when 1 (all) or 2 (one)
        if (btnRepeat != null) {
            btnRepeat.setColorFilter(AquaMediaService.repeatMode != 0 ? accent : 0x80FFFFFF);
        }

        // Mode toggles
        if (btnLyrics != null) {
            btnLyrics.setColorFilter(currentDisplayMode == 1 ? accent : 0x80FFFFFF);
        }
        if (btnPlaylist != null) {
            btnPlaylist.setColorFilter(currentDisplayMode == 2 ? accent : 0x80FFFFFF);
        }
        if (btnFavorite != null) {
            btnFavorite.setColorFilter(isFavorite ? accent : 0x80FFFFFF);
        }
        if (btnMore != null) {
            btnMore.setColorFilter(overflowSheetOverlay != null && overflowSheetOverlay.getVisibility() == View.VISIBLE ? accent : 0x80FFFFFF);
        }
    }

    private void populatePlaylist() {
        if (playlistItemsContainer == null) return;
        playlistItemsContainer.removeAllViews();

        List<MusicTrack> queue = AquaMediaService.getPlayQueue();
        if (queue == null || queue.isEmpty()) {
            List<LocalMediaScanner.DeviceTrack> devTracks = LocalMediaScanner.getTracks();
            queue = new ArrayList<>();
            for (int i = 0; i < Math.min(40, devTracks.size()); i++) {
                queue.add(devTracks.get(i).toMusicTrack());
            }
        }

        if (queue.isEmpty()) return;

        for (int i = 0; i < queue.size(); i++) {
            final MusicTrack item = queue.get(i);
            boolean isCurrent = (currentTrack != null && item.id != null && item.id.equals(currentTrack.id));

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(16, 20, 16, 20);

            // Row background: highlighted if active
            if (isCurrent) {
                GradientDrawable activeBg = new GradientDrawable();
                activeBg.setColor(Color.argb(40, Color.red(dominantAccentColor), Color.green(dominantAccentColor), Color.blue(dominantAccentColor)));
                activeBg.setCornerRadius(14f);
                activeBg.setStroke(1, Color.argb(80, Color.red(dominantAccentColor), Color.green(dominantAccentColor), Color.blue(dominantAccentColor)));
                row.setBackground(activeBg);
            }

            // Index / Playing indicator
            TextView txtNum = new TextView(this);
            txtNum.setText(isCurrent ? "▶" : String.valueOf(i + 1));
            txtNum.setTextSize(12f);
            txtNum.setTextColor(isCurrent ? dominantAccentColor : 0x80FFFFFF);
            txtNum.setTypeface(Typeface.DEFAULT_BOLD);
            txtNum.setGravity(Gravity.CENTER);
            txtNum.setWidth(56);
            row.addView(txtNum);

            // Title & Artist Container
            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
            textCol.setLayoutParams(lp);

            TextView txtSongTitle = new TextView(this);
            txtSongTitle.setText(item.title != null ? item.title : "Unknown Title");
            txtSongTitle.setTextSize(13.5f);
            txtSongTitle.setTextColor(isCurrent ? dominantAccentColor : Color.WHITE);
            txtSongTitle.setTypeface(isCurrent ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            txtSongTitle.setSingleLine(true);
            textCol.addView(txtSongTitle);

            TextView txtSongArtist = new TextView(this);
            txtSongArtist.setText(item.artist != null ? item.artist : "Unknown Artist");
            txtSongArtist.setTextSize(11.5f);
            txtSongArtist.setTextColor(0x80FFFFFF);
            txtSongArtist.setSingleLine(true);
            textCol.addView(txtSongArtist);

            row.addView(textCol);

            // Duration
            if (item.durationMs > 0) {
                TextView txtDur = new TextView(this);
                txtDur.setText(LyricsSyncEngine.formatDuration(item.durationMs));
                txtDur.setTextSize(11f);
                txtDur.setTextColor(0x66FFFFFF);
                txtDur.setPadding(12, 0, 8, 0);
                row.addView(txtDur);
            }

            row.setOnClickListener(new PlaylistItemClickListener(this, item));
            playlistItemsContainer.addView(row);
        }
    }

    private float sp() {
        return 1f;
    }

    @Override
    public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
        if (fromUser && txtTimeCurrent != null) {
            txtTimeCurrent.setText(LyricsSyncEngine.formatDuration(progress));
            if (txtTimeRemaining != null && currentTrack != null && currentTrack.durationMs > 0) {
                long remaining = Math.max(0, currentTrack.durationMs - progress);
                txtTimeRemaining.setText("-" + LyricsSyncEngine.formatDuration(remaining));
            }
        }
    }

    @Override
    public void onStartTrackingTouch(SeekBar sb) {
        isUserSeeking = true;
    }

    @Override
    public void onStopTrackingTouch(SeekBar sb) {
        isUserSeeking = false;
        Intent intent = new Intent(this, AquaMediaService.class);
        intent.setAction(AquaMediaService.ACTION_SEEK);
        intent.putExtra("position_ms", (long) sb.getProgress());
        startService(intent);
    }

    @Override
    public void onLoaded(Bitmap bitmap) {
        if (bitmap != null) {
            // Real thumbnail available -> Use as wallpaper with ambient vignette
            if (imgWallpaperArt != null) {
                imgWallpaperArt.setImageBitmap(bitmap);
                imgWallpaperArt.setVisibility(View.VISIBLE);
            }
            if (generativeWallpaperView != null) {
                generativeWallpaperView.setVisibility(View.GONE);
            }
            applyCoverTheme(bitmap);
        } else {
            // No thumbnail available -> Use procedural generative ambient wallpaper
            if (imgWallpaperArt != null) {
                imgWallpaperArt.setImageDrawable(null);
                imgWallpaperArt.setVisibility(View.GONE);
            }
            if (generativeWallpaperView != null) {
                generativeWallpaperView.setVisibility(View.VISIBLE);
                generativeWallpaperView.setTrack(currentTrack);
                generativeWallpaperView.setPlaying(currentTrack != null && currentTrack.isPlaying);
                applyThemeColor(generativeWallpaperView.getDominantColor());
            }
        }
    }

    private void applyCoverTheme(Bitmap bitmap) {
        if (bitmap == null) return;
        try {
            int dominant = extractDominantColor(bitmap);
            applyThemeColor(dominant);
        } catch (Exception ignored) {}
    }

    /**
     * Resolves and normalizes contrast so the dynamic theme color never clashes
     * with dark glass or becomes unreadable.
     */
    private int resolveContrastColor(int rawColor) {
        float[] hsv = new float[3];
        Color.colorToHSV(rawColor, hsv);

        // Boost brightness if too dim/dark against black background
        if (hsv[2] < 0.72f) {
            hsv[2] = 0.88f;
        }

        // Boost saturation if washed-out gray
        if (hsv[1] < 0.45f) {
            hsv[1] = 0.75f;
        }

        return Color.HSVToColor(hsv);
    }

    private void applyThemeColor(int dominant) {
        dominantAccentColor = resolveContrastColor(dominant);

        // iOS Scrim: Top vignette (for clock contrast) + smooth ambient fade to dark bottom
        int topScrim = Color.argb(140, 0, 0, 0);
        int midColor = Color.argb(60, Color.red(dominantAccentColor) / 3, Color.green(dominantAccentColor) / 3, Color.blue(dominantAccentColor) / 3);
        int bottomColor = Color.argb(240, 10, 9, 18);

        GradientDrawable vignette = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{topScrim, midColor, bottomColor}
        );
        if (vignetteOverlay != null) {
            vignetteOverlay.setBackground(vignette);
        }

        // Tint seekbar
        if (seekBar != null) {
            ColorStateList csl = ColorStateList.valueOf(dominantAccentColor);
            seekBar.setProgressTintList(csl);
            seekBar.setThumbTintList(csl);
        }

        // Tint waveform equalizer bars
        if (waveformBars != null) {
            waveformBars.setBarColor(dominantAccentColor);
        }

        // Tint badges
        if (txtQualityBadge != null) {
            txtQualityBadge.setTextColor(dominantAccentColor);
        }

        // Tint highlighted lyric line if active
        if (currentHighlightedIndex >= 0 && currentHighlightedIndex < lyricLineViews.size()) {
            TextView cur = lyricLineViews.get(currentHighlightedIndex);
            if (cur != null) cur.setTextColor(dominantAccentColor);
        }

        updateControlButtonsState();
        updateAutopilotUi();
    }

    private int extractDominantColor(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width <= 0 || height <= 0) return 0xFF8B5CF6;

        int stepX = Math.max(1, width / 12);
        int stepY = Math.max(1, height / 12);

        float maxScore = -1f;
        int bestColor = 0xFF8B5CF6;
        float[] hsv = new float[3];

        for (int x = 0; x < width; x += stepX) {
            for (int y = 0; y < height; y += stepY) {
                int pixel = bitmap.getPixel(x, y);
                Color.colorToHSV(pixel, hsv);
                float saturation = hsv[1];
                float value = hsv[2];
                if (saturation > 0.25f && value > 0.3f && value < 0.95f) {
                    float score = saturation * 2.0f + value;
                    if (score > maxScore) {
                        maxScore = score;
                        bestColor = pixel;
                    }
                }
            }
        }
        return bestColor;
    }

    public void updateUiWithTrack(MusicTrack track) {
        if (track == null) return;

        if (txtTitle != null) txtTitle.setText(track.title);
        if (txtArtist != null) txtArtist.setText(track.artist);
        if (btnPlayPause != null) {
            btnPlayPause.setImageResource(track.isPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
        }

        if (waveformBars != null) {
            waveformBars.setPlaying(track.isPlaying);
        }

        if (track.durationMs > 0 && seekBar != null) {
            seekBar.setMax((int) track.durationMs);
            if (txtTimeRemaining != null) {
                long rem = Math.max(0, track.durationMs - track.currentPositionMs);
                txtTimeRemaining.setText("-" + LyricsSyncEngine.formatDuration(rem));
            }
        }

        // Audio quality badge
        if (txtQualityBadge != null) {
            String badge = (track.bitrate > 0 ? track.bitrate + "K" : "HI-FI");
            txtQualityBadge.setText(badge);
        }

        // Queue status in card footer
        if (txtQueueInfo != null) {
            List<MusicTrack> queue = AquaMediaService.getPlayQueue();
            int pos = 1;
            int total = 1;
            if (queue != null && !queue.isEmpty()) {
                total = queue.size();
                for (int i = 0; i < queue.size(); i++) {
                    if (queue.get(i).id != null && queue.get(i).id.equals(track.id)) {
                        pos = i + 1;
                        break;
                    }
                }
            }
            txtQueueInfo.setText(pos + " of " + total + " • " + (track.album != null ? track.album : "AquaMusic"));
        }

        // Apply seed theme color immediately
        int initColor = 0xFF8B5CF6;
        try {
            if (track.themeColor != null && !track.themeColor.isEmpty()) {
                initColor = Color.parseColor(track.themeColor);
            }
        } catch (Exception ignored) {}
        applyThemeColor(initColor);

        // Load thumbnail wallpaper (or fallback to generative wallpaper)
        CoverArtLoader.load(this, track.coverArtUrl, this);

        // Load lyrics engine
        if (track.lrcLyrics != null && !track.lrcLyrics.trim().isEmpty() && track.lrcLyrics.contains("[")) {
            lyricsEngine.loadLrc(track.lrcLyrics);
            populateLyricsView();
        } else {
            // Trigger offline-first and online lyrics fetcher
            LyricsFetcher.fetch(this, track, new LockLyricsCallback(this, track.id));
            lyricsEngine.loadLrc("");
            populateLyricsView();
        }

        updateControlButtonsState();

        if (playlistContainer != null && playlistContainer.getVisibility() == View.VISIBLE) {
            populatePlaylist();
        }
    }

    public void updateProgress(long currentPosMs, long durationMs) {
        if (!isUserSeeking && seekBar != null && txtTimeCurrent != null) {
            seekBar.setProgress((int) currentPosMs);
            txtTimeCurrent.setText(LyricsSyncEngine.formatDuration(currentPosMs));

            if (txtTimeRemaining != null && durationMs > 0) {
                long rem = Math.max(0, durationMs - currentPosMs);
                txtTimeRemaining.setText("-" + LyricsSyncEngine.formatDuration(rem));
            }
        }
        if (durationMs > 0 && seekBar != null) {
            seekBar.setMax((int) durationMs);
        }

        syncLyricsHighlight(currentPosMs);
    }

    private void populateLyricsView() {
        if (lyricsLinesContainer == null) return;
        lyricsLinesContainer.removeAllViews();
        lyricLineViews.clear();
        currentHighlightedIndex = -1;

        List<LyricsSyncEngine.LyricLine> lines = lyricsEngine.getLines();
        if (lines.isEmpty()) {
            if (lyricsEmptyContainer != null) {
                lyricsEmptyContainer.setVisibility(View.VISIBLE);
                lyricsLinesContainer.addView(lyricsEmptyContainer);
            }
            return;
        }

        if (lyricsEmptyContainer != null) {
            lyricsEmptyContainer.setVisibility(View.GONE);
        }

        for (int i = 0; i < lines.size(); i++) {
            final LyricsSyncEngine.LyricLine line = lines.get(i);
            TextView tv = new TextView(this);
            tv.setText(line.text);
            tv.setTextSize(currentLyricFontSizeSp);
            tv.setTextColor(line.timeMs >= 0 ? 0x66FFFFFF : 0xDDFFFFFF);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(16, 20, 16, 20);
            tv.setTag(line.timeMs);
            if (line.timeMs >= 0) {
                tv.setOnClickListener(this);
            }

            lyricsLinesContainer.addView(tv);
            lyricLineViews.add(tv);
        }
    }

    private void syncLyricsHighlight(long currentPosMs) {
        int activeIdx = lyricsEngine.getActiveLineIndex(currentPosMs);

        if (activeIdx == currentHighlightedIndex || activeIdx < 0 || activeIdx >= lyricLineViews.size()) {
            return;
        }

        // Dim previous
        if (currentHighlightedIndex >= 0 && currentHighlightedIndex < lyricLineViews.size()) {
            TextView prev = lyricLineViews.get(currentHighlightedIndex);
            prev.setTextColor(0x66FFFFFF);
            prev.setTypeface(Typeface.DEFAULT);
            prev.setScaleX(1.0f);
            prev.setScaleY(1.0f);
        }

        // Highlight active line
        TextView current = lyricLineViews.get(activeIdx);
        current.setTextColor(dominantAccentColor);
        current.setTypeface(Typeface.DEFAULT_BOLD);
        current.setScaleX(1.08f);
        current.setScaleY(1.08f);
        currentHighlightedIndex = activeIdx;

        // Auto-scroll
        if (lyricsScrollView != null) {
            lyricsScrollView.post(new AutoScrollRunnable(lyricsScrollView, current));
        }
    }

    private void applyLyricFontSize() {
        for (TextView tv : lyricLineViews) {
            tv.setTextSize(currentLyricFontSizeSp);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mediaReceiver != null) {
            try { unregisterReceiver(mediaReceiver); } catch (Exception ignored) {}
        }
        if (unlockReceiver != null) {
            try { unregisterReceiver(unlockReceiver); } catch (Exception ignored) {}
        }
    }
}
