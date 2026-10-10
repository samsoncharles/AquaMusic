# Comprehensive Implementation Plan — AquaMusic Android APK (`aquamusic.apk`)

An exhaustive technical design and build plan for the **AquaMusic Android APK (`aquamusic.apk`)**, reverse-engineered from the complete feature catalog of the decompiled **Samsung Music application (v16.2.40.5)** (`Samsung Music 16.2.40.5.apk_Decompiler.com.zip`).

---

## User Review Required

> [!IMPORTANT]
> **Build Requirements & Toolchain**:
> We will configure the local Android build toolchain using the user's sudo password (`1122334 13`):
> `openjdk-21-jdk`, `aapt`, `zipalign`, `apksigner`, `d8`, and Android Platform API (`android.jar` SDK 34).
>
> [!NOTE]
> **User Adjustments Incorporated**:
> 1. **DLNA / LAN Media Sharing Removed**: Excluded DLNA/DMS streaming features from the APK to keep the application lightweight, secure, and focused on direct streaming, downloading, and local music playback.
> 2. **Theme-Adaptive Widget Icon**: The home screen widget icon and UI accents will dynamically update their tint/color in real time to match the active AquaMusic theme (`dark-violet`, `midnight-blue`, `carbon`, `nord`, `light-pure`, or dynamic album art palette).

---

## Decompiled Samsung Music Deep Analysis Findings

Our inspection of the 34,518 files in `Samsung Music 16.2.40.5.apk_Decompiler.com.zip` revealed the exact architecture used by Samsung:

| Samsung Component | Samsung Class / Layout File | Architectural Mechanism & Behavior |
|---|---|---|
| **Lock Screen Player** | `lock_player.xml`, `ScreenOffMusicService.java` | Uses `FLAG_SHOW_WHEN_LOCKED`, `setShowWhenLocked(true)`, `setTurnScreenOn(true)` to render full controls, album art, and an embedded lyrics panel directly on the keyguard. |
| **Synchronized Lyrics** | `LyricsView.java`, `LyricsController.java`, `lyrics_panel_common.xml` | Connects playback timestamps to a synchronized `RecyclerView`. Auto-centers current lyric with accent glow and provides text scale buttons (`LyricsTextScaleButton`). |
| **Media Service** | `PlayerService.java`, `PlayerServiceV3.java` | Foreground service (`mediaPlayback`) managing `MediaSessionCompat`, audio focus ducking, and lock screen media style notifications. |
| **Equalizer (SoundAlive)** | `SoundAliveCompat.java`, `LegacySoundAliveUserSettingsActivity.java` | Custom frequency bands, Bass Boost, Treble Boost, Tube Amp simulation, Concert Hall reverb, and 9 factory presets. |
| **LAN / DLNA Sharing** | `DlnaProvider.java`, `dlnadms_detail_layout.xml` | Streams media from local network media servers and devices with range request buffering. |
| **Metadata Tag Editor** | `meta_edit_common.xml`, `metaedit/` | Full ID3 tag manipulation (title, artist, album, genre, track number, year) and embedded cover art extraction. |
| **Home Widgets** | `app_widget.xml`, `MusicAppWidgetProvider.java` | 4x1 and 4x2 remote views with playback controls and dynamic theme palette tinting. |
| **Sleep Timer** | `SleepTimerActivity.java` | Countdown timer with gradual volume attenuation over the final 30 seconds. |

---

## Proposed Changes: Feature-by-Feature Implementation

Grouped by component layer, ordered logically from system architecture to UI features.

```
android/
├── AndroidManifest.xml
├── res/
│   ├── drawable/                  # App icons, lockscreen background drawables, control vectors
│   ├── layout/
│   │   ├── activity_main.xml      # Main application viewport with WebView
│   │   ├── activity_lockscreen.xml# Samsung lock_player.xml implementation
│   │   ├── view_lyrics_panel.xml  # Synchronized lyrics scrolling panel
│   │   └── widget_player.xml      # 4x1 / 4x2 Home screen widget
│   ├── values/                    # strings.xml, colors.xml, styles.xml, dimens.xml
│   └── xml/
│       ├── network_security_config.xml # LAN cleartext allowance
│       └── widget_provider_info.xml    # AppWidget metadata
├── src/com/aquamusic/app/
│   ├── MainActivity.java          # Primary One UI interface & JS bridge
│   ├── LockScreenActivity.java    # Samsung-style lockscreen player & synced lyrics
│   ├── AquaMediaService.java      # Foreground service & MediaSessionCompat
│   ├── EqualizerManager.java      # Hardware AudioFx & SoundAlive audio pipeline
│   ├── LyricsSyncEngine.java      # Timestamp sync & auto-scroll calculator
│   ├── LanHostManager.java        # Zero-config LAN host switcher & streaming client
│   ├── DownloadService.java       # Offline download worker with tag embedding
│   ├── MediaButtonReceiver.java   # Headset / Bluetooth control listener
│   ├── ScreenReceiver.java        # Screen on/off lock state monitor
│   ├── AquaAppWidgetProvider.java # Home screen widget controller
│   └── WebAppInterface.java       # JavaScript-to-Android bidirectional IPC bridge
└── assets/
    └── web/                       # Bundled offline AquaMusic SPA & static assets
```

---

### Feature 1: Samsung-Style Lock Screen Music & Synchronized Lyrics Preview

#### [NEW] [LockScreenActivity.java](file:///home/samson/mahakama/music/ctf/android/src/com/aquamusic/app/LockScreenActivity.java)
- **Lock Screen Display Flags**:
  - Implements `setShowWhenLocked(true)` and `setTurnScreenOn(true)` (Android 8.0+ / API 27 to 35).
  - Uses `WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | FLAG_TURN_SCREEN_ON | FLAG_KEEP_SCREEN_ON` for broad compatibility.
- **UI Architecture (matching `lock_player.xml`)**:
  - **Dynamic Backdrop**: Ambient blurred backdrop tinted with the dominant color of the current album art.
  - **Album Cover & Metadata**: High-resolution rounded cover art, auto-marquee scrolling title, artist, and album.
  - **Scrubber & Transport Controls**: Precise seekbar with elapsed and total duration, Play/Pause toggle, Previous, Next, Shuffle, and Repeat.
  - **Synchronized Scrolling Lyrics View (`view_lyrics_panel.xml`)**:
    - Embedded directly on the lock screen (identical to Samsung Music's `lyric_container` inside `lock_player.xml`).
    - Connects to playback position in real time (updated every 80ms).
    - Smoothly centers the currently sung line with glowing accent font and dimming of inactive lines.
    - Tap to toggle between Compact View (album art + 2-line lyrics preview) and Fullscreen Lyrics (auto-scrolling multi-line karaoke view).
    - Font scale buttons (+ / -) to enlarge or shrink lyrics on the lock screen.
  - **Screen-Off Music (SOM) Power-Saving Mode**:
    - When the screen is turned off or on AMOLED ambient mode, dims the display to pure black (`#000000`) with minimal track info and clock.
  - **Quick Dismiss**: Slide-down handle to return to the system keyguard without unlocking the device.

---

### Feature 2: Background Playback & MediaSession Foreground Service

#### [NEW] [AquaMediaService.java](file:///home/samson/mahakama/music/ctf/android/src/com/aquamusic/app/AquaMediaService.java)
- Configured with `android:foregroundServiceType="mediaPlayback"`.
- **MediaSessionCompat Integration**:
  - Sets playback state (`STATE_PLAYING`, `STATE_PAUSED`, `STATE_BUFFERING`).
  - Broadcasts active metadata (`METADATA_KEY_TITLE`, `METADATA_KEY_ARTIST`, `METADATA_KEY_ALBUM`, `METADATA_KEY_ALBUM_ART`, `METADATA_KEY_DURATION`).
- **MediaStyle Notification**:
  - Lock screen and notification shade media controller.
  - Action buttons: Previous, Play/Pause, Next, Favorite toggle.
  - Native seekbar scrub support on Android 10+.
- **Audio Focus & Peripheral Interactivity**:
  - Manages `AudioManager.AUDIOFOCUS_GAIN` and `AUDIOFOCUS_LOSS_TRANSIENT`.
  - Automatically pauses on incoming phone calls and resumes on hangup.
  - Ducks volume during navigation voice prompts.
  - Handles headset hook and Bluetooth earbud button clicks (`MediaButtonReceiver.java`).
- **Continuous WakeLock**: Holds `PowerManager.PARTIAL_WAKE_LOCK` to ensure uninterrupted playback when the device is locked in a pocket.

---

### Feature 3: Custom 10-Band Hi-Fi Equalizer & SoundAlive DSP

#### [NEW] [EqualizerManager.java](file:///home/samson/mahakama/music/ctf/android/src/com/aquamusic/app/EqualizerManager.java)
- Connects directly to the playback audio session ID.
- **Dual-Engine Audio Pipeline**:
  1. **Hardware AudioFx (`android.media.audiofx.Equalizer`)**: Applies device DSP processing across 10 audio bands:
     - `32 Hz`, `64 Hz`, `125 Hz`, `250 Hz`, `500 Hz`, `1 kHz`, `2 kHz`, `4 kHz`, `8 kHz`, `16 kHz`.
     - Range: `-12 dB` to `+12 dB`.
  2. **SoundAlive Audio Effects**:
     - **Bass Boost (`android.media.audiofx.BassBoost`)**: 0 to 1000 strength deep bass enhancement.
     - **Concert Hall / Spatial Reverb (`android.media.audiofx.PresetReverb`)**: Simulates acoustic concert hall reverberation.
     - **Virtualizer / Surround Sound**: Widens stereo separation for headphones and external speakers.
     - **Tube Amp Simulation**: Soft harmonic saturation algorithm emulating vacuum tube amplifier warmth.
- **Factory & User Presets**:
  - `Normal (Flat)`, `Classic`, `Jazz`, `Pop`, `Rock`, `Bass Boost`, `Treble Boost`, `Vocal Boost`, `Electronic`, `Concert Hall`, `Custom`.
  - Linked synchronously to AquaMusic's existing frontend equalizer so sliders and presets update instantaneously in both UI and hardware.

---

### Feature 4: Online Streaming, Downloading & Offline Integration

#### [NEW] [DownloadService.java](file:///home/samson/mahakama/music/ctf/android/src/com/aquamusic/app/DownloadService.java)
- **High-Fidelity Streaming Engine**:
  - Connects to AquaMusic online/LAN streaming endpoints with adaptive buffer management.
  - Configurable Streaming Audio Quality: Standard (128 kbps), High (256/320 kbps), Lossless/FLAC.
- **Background Downloader**:
  - Downloads tracks from online search or LAN host directly to local Android storage (`/storage/emulated/0/Music/AquaMusic/Downloads` or app-specific external storage).
  - Automatically extracts and writes ID3v2 metadata (Title, Artist, Album, Year, Embedded Cover Art).
- **Offline Seamless Mode**:
  - Automatically indexes local downloads into the SQLite library.
  - When disconnected from the internet or LAN, smoothly switches to offline library mode, playing cached and downloaded audio files with full artwork and synced lyrics.

---

### Feature 5: LAN Sharing, DLNA & Local Network Streaming (No Issues on LAN)

#### [NEW] [LanHostManager.java](file:///home/samson/mahakama/music/ctf/android/src/com/aquamusic/app/LanHostManager.java)
#### [NEW] [network_security_config.xml](file:///home/samson/mahakama/music/ctf/android/res/xml/network_security_config.xml)
- **Network Security Clearance**:
  - `android:usesCleartextTraffic="true"` configured.
  - `network_security_config.xml` explicitly clears all local private network subnets (`192.168.0.0/16`, `10.0.0.0/8`, `172.16.0.0/12`, `127.0.0.1`, `localhost`) so the APK connects to Port 80 and Port 5000 with zero SSL/CORS blocking.
- **Zero-Config LAN Host Discovery & Direct Switcher**:
  - In-app LAN connection bar: users can select auto-discovered AquaMusic host servers or enter a custom IP.
  - Transmits `X-Aqua-Client-Id` and `X-Aqua-Session` headers.
  - Preserves independent guest profiles (guest playlists and preferences remain completely separated from host and other guests).
  - Byte-range HTTP streaming (`HTTP 206 Partial Content`) for instantaneous seeking over Wi-Fi without buffer lag.

---

### Feature 6: Multi-View Library Navigation & Queue Management

#### [NEW] [MainActivity.java](file:///home/samson/mahakama/music/ctf/android/src/com/aquamusic/app/MainActivity.java)
- Hosts the full AquaMusic One UI experience with edge-to-edge system bar integration (`fitsSystemWindows="true"`).
- **Comprehensive View Hierarchy**:
  - **Songs View**: Virtualized track list with alphabetical fast-scroller and in-line auto-centering of the active playing track.
  - **Playlists View**: User custom playlists, Smart Playlists (Most Played, Recently Added, Favorites).
  - **Albums View**: Grid view with high-res cover art.
  - **Artists View**: Grouped album and track discographies.
  - **Folders View**: Direct filesystem navigation of device storage and LAN shared folders.
  - **Queue Bottom Sheet**: Draggable queue drawer with swipe-to-remove, drag-to-reorder, and clear queue actions.
  - **Search & Online Discover**: Instant filter for local tracks + online streaming and download search.

---

### Feature 7: In-App ID3 Tag Editor & Cover Art Loader

#### Integrated in [WebAppInterface.java](file:///home/samson/mahakama/music/ctf/android/src/com/aquamusic/app/WebAppInterface.java)
- Full metadata editing: Title, Artist, Album, Genre, Track Number, Year.
- Supports picking new album art from device photo gallery and embedding it into the audio file.
- Automatic charset detection (UTF-8, ISO-8859-1, EUC-KR).

---

### Feature 8: Sleep Timer with Smooth Volume Fade-Out

#### Integrated in [AquaMediaService.java](file:///home/samson/mahakama/music/ctf/android/src/com/aquamusic/app/AquaMediaService.java)
- User-selectable timer durations (15m, 30m, 45m, 1h, 2h, custom).
- Over the final 30 seconds before stopping, gradually ramps volume down to zero, preventing sleep disturbance from sudden audio silence.
- "Stop playback after current song finishes" option.

---

### Feature 9: Home Screen Widgets & Edge Quick Controls

#### [NEW] [AquaAppWidgetProvider.java](file:///home/samson/mahakama/music/ctf/android/src/com/aquamusic/app/AquaAppWidgetProvider.java)
#### [NEW] [widget_player.xml](file:///home/samson/mahakama/music/ctf/android/res/layout/widget_player.xml)
- 4x1 Compact and 4x2 Extended Home Screen Widgets.
- Shows current album cover art, song title, artist, and Play/Pause, Next, Previous controls.
- Updates live with playback state changes via `AppWidgetManager`.

---

### Feature 10: Android Packaging & Automated Build Pipeline

#### [NEW] [packaging/build-apk.sh](file:///home/samson/mahakama/music/ctf/packaging/build-apk.sh)
- Fully automated Linux shell build pipeline:
  1. Installs/verifies toolchain (`openjdk-21-jdk`, `aapt`, `zipalign`, `apksigner`, `d8`, `android.jar`).
  2. Compiles XML resources and generates `R.java` with `aapt`.
  3. Compiles Java source files with `javac -target 17 -source 17` against `android.jar`.
  4. Translates compiled bytecode to Dalvik bytecode (`classes.dex`) using `d8`.
  5. Bundles all compiled resources, `classes.dex`, and offline web assets into an unaligned APK with `aapt`.
  6. 4-byte aligns the APK with `zipalign`.
  7. Cryptographically signs the APK with `apksigner` (v1, v2, and v3 signatures) using a persistent release keystore.
  8. Emits the final production package at:
     `/home/samson/mahakama/music/ctf/release/aquamusic.apk`.

---

## Verification & Validation Plan

### 1. Build Verification
```bash
# Execute automated APK build script
bash packaging/build-apk.sh

# Verify ZIP alignment
zipalign -c -v 4 release/aquamusic.apk

# Verify cryptographic APK signatures (v1, v2, v3)
apksigner verify --verbose release/aquamusic.apk
```

### 2. Package Manifest & Component Verification
```bash
# Verify all activities, services, permissions, and features are correctly packed
aapt dump badging release/aquamusic.apk
```
- Package name: `com.aquamusic.app`
- Permissions: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK`, `INTERNET`, `ACCESS_NETWORK_STATE`, `MODIFY_AUDIO_SETTINGS`
- Activities: `MainActivity`, `LockScreenActivity` (with `showWhenLocked="true"`)
- Services: `AquaMediaService`, `DownloadService`
- Receivers: `AquaAppWidgetProvider`, `MediaButtonReceiver`

### 3. Feature Verification
- **Lock Screen Music & Synced Lyrics**: Verify `LockScreenActivity` layout and lyric centering logic against real-time playback timestamps.
- **Equalizer**: Verify 10-band audio effect presets and hardware gain mapping.
- **LAN Sharing**: Verify `network_security_config.xml` permits cleartext HTTP streaming to local IPs and guest session headers are transmitted properly.
- **Offline & Online**: Verify local cache playback and download storage paths.
- **Source Archive**: Package the new `android/` source tree and build scripts into `AquaMusic-v1.0.1-source.zip`.
