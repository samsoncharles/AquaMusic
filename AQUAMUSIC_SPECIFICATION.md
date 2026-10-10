# AquaMusic: Comprehensive Full-Stack Architecture & Feature Specification
> **Universal Blueprint & Master Implementation Prompt for AI Code Generation**
> **Target Application**: AquaMusic — Offline/LAN/Online Audiophile Music Streaming & Management Suite

---

## 1. Executive Summary & Product Vision

**AquaMusic** is a comprehensive, modern, audiophile-grade music streaming server and Single Page Application (SPA). It seamlessly unifies:
1. **Local Audio Library Management**: High-speed multi-threaded metadata scanning (ID3v1, ID3v2, FLAC Vorbis, MP4/M4A), artwork extraction, tag editing, M3U playlists, and audio waveform generation.
2. **Studio-Grade Web Audio Engine**: Dual-channel zero-gap playback, seamless DJ crossfading, Plexamp-style "Sweet Fades", ReplayGain loudness normalization, a 10-band biquad equalizer with studio limiting, and real-time canvas visualizers.
3. **YouTube Streaming & Downloading ("Uyube" Engine)**: Direct Innertube API and `yt-dlp` extraction for streaming audio without adverts, plus a high-quality download engine that tags MP3s with full ID3 metadata, embedded high-res thumbnails, and synchronized LRC lyrics, saving into organized safe folders or playlists.
4. **Time-Synchronized Lyrics (LRCLIB Integration)**: Immersive Apple Music / Spotify-style synced lyrics view with smooth scrolling, line-by-line karaoking, and batch library lyric caching.
5. **Local Network Sharing & Security Control**: Dual-port architecture (Port 5000 Admin, Port 80 Guest), interactive device access authorization modal with configurable session durations (30m, 1h, 4h, 24h, Lifetime), and real-time session monitoring.
6. **Adaptive "Living Aurora" Dynamic Theme**: Real-time extraction of primary, harmonic, and highlight color palettes from the current song's album art, rendering an animated frosted-glass aurora backdrop.

---

## 2. Technology Stack & Dependencies

### Backend Stack
- **Runtime**: Python 3.10+
- **Web Framework**: Flask 3.0+ (serving REST API and SPA static bundle)
- **Database**: SQLite3 (configured with `PRAGMA journal_mode=WAL` and `PRAGMA synchronous=NORMAL` for concurrent multi-client read/write resilience)
- **Audio Metadata & Tagging**: `mutagen` (FLAC, MP3 ID3, Ogg Vorbis, MP4)
- **Image Processing**: `Pillow` (PIL) for artwork resizing, thumbnail generation, and HSV/RGB dominant color extraction
- **Online Audio Extraction & Ingestion**: `yt-dlp` with custom extractor options, cookie bypass, and `requests` with persistent connection pooling (`HTTPAdapter`, `Retry`)
- **System Integrations**: Native file reveal (`explorer.exe` on Windows, `xdg-open` on Linux, `open` on macOS)

### Frontend Stack
- **Architecture**: Vanilla ES6+ Modular JavaScript (Class-based controllers) — zero heavy framework overhead, near-instant load time.
- **Audio Rendering**: HTML5 Web Audio API (`AudioContext`, `MediaElementAudioSourceNode`, `GainNode`, `BiquadFilterNode`, `DynamicsCompressorNode`, `AnalyserNode`)
- **Rendering Engines**: HTML5 `<canvas>` 2D context for radial spectrums, equalizer bars, waveforms, and particle backdrops.
- **Styling**: Modern CSS3 Custom Properties (CSS variables), CSS Grid, Flexbox, backdrop-filter frosted glassmorphism, responsive breakpoints (Desktop, Tablet, Mobile/PWA).
- **Icons**: Lucide Icons (vendored local SVG library for completely offline operation).
- **Media Controls**: Full integration with the browser's `navigator.mediaSession` and `navigator.wakeLock`.

---

## 3. Directory & File Architecture

```text
aquamusic/
├── app.py                      # Core Flask application, REST API endpoints, streaming proxies, database
├── requirements.txt            # Python dependencies (Flask, mutagen, Pillow, yt-dlp, requests)
├── scanner.py                  # Multi-threaded filesystem scanner and audio metadata extractor
├── art.py                      # Cover art extractor, caching, and dominant color palette analyzer
├── tagger.py                   # Multi-format audio tag reader and writer (ID3, FLAC, Vorbis, MP4)
├── waveform.py                 # Audio peak visualizer data generator (downsampled normalized peaks)
├── core/
│   ├── __init__.py
│   ├── extractor.py            # Innertube search, direct yt-dlp metadata & audio URL extraction, TTL cache
│   ├── downloader.py           # Background track & playlist downloader, progress hooks, tag & art embedding
│   ├── safe_folder.py          # Designated download directory resolver, path sanitizer, and validation
│   └── cookies.py              # Automatic browser cookie extraction (Firefox/Chrome) for YouTube bot bypass
├── templates/
│   ├── index.html              # Main SPA HTML structure (Sidebar, Content, Player, Lyrics, Modals)
│   └── error.html              # 404 / 500 error display
└── static/
    ├── css/
    │   ├── main.css            # Base resets, typography, layout container, buttons, sliders
    │   ├── sidebar.css         # Navigation sidebar, playlist links, status badges
    │   ├── player.css          # Bottom mini-player bar, expanded now-playing drawer, controls
    │   ├── library.css         # Song lists, album grids, artist cards, folder trees, table views
    │   ├── eq.css              # 10-band equalizer sliders and preset selectors
    │   ├── lyrics.css          # Fullscreen immersive synced lyrics showcase and scrubbers
    │   ├── modals.css          # Tag editor, keyboard shortcuts, settings, network access dialogs
    │   └── themes.css          # CSS variable definitions (Dark Violet, Midnight, Carbon, Nord, Light, Dynamic)
    ├── js/
    │   ├── api.js              # REST client wrapper with fetch, error handling, and file downloads
    │   ├── player.js           # Web Audio API engine, dual Audio elements, crossfade, volume, limiter
    │   ├── library.js          # Library state store, sorting, searching, filtering, favorites, ratings
    │   ├── views.js            # View renderers (Songs, Albums, Artists, Genres, Playlists, Online, Queue, Folders)
    │   ├── eq.js               # Equalizer filter graph controller, presets, and slider events
    │   ├── lyrics.js           # LRCLIB synced lyrics synchronizer, auto-scroll, manual search & edit
    │   ├── visualizer.js       # Real-time audio spectrum canvases (Radial, Bars dock, Waveform oscilloscope)
    │   ├── waveform.js         # Click-to-seek interactive waveform canvas renderer
    │   ├── themes.js           # Dynamic living aurora engine, color interpolation, theme persistence
    │   ├── access.js           # Port 80 guest access client & Port 5000 host approval dialog manager
    │   ├── persistence.js      # Server state sync (playlists, queue, volume, history, settings)
    │   ├── settings.js         # Settings modal controller, preferences, safe folder chooser
    │   ├── tagger.js           # In-app ID3 tag editor modal controller
    │   ├── context-menu.js     # Global custom right-click context menu (Add to queue, Play next, Edit tags, etc.)
    │   ├── dialog.js           # Beautiful replacement for window.alert / confirm / prompt
    │   ├── toast.js            # Non-blocking notification toasts
    │   ├── keyboard.js         # Global hotkey manager (Space, Arrows, L, E, F, S, R, M, 1-5, /)
    │   ├── sleep-timer.js      # Auto-fadeout sleep timer controller
    │   ├── wakelock.js         # Screen & system sleep prevention controller
    │   ├── ratings.js          # 5-star rating controller
    │   └── main.js             # Application bootstrapper, DOM bindings, and initial routing
    ├── images/
    │   ├── favicon.svg         # Animated boot-spiral SVG logo
    │   └── default-art.svg     # Default placeholder cover artwork
    └── vendor/
        └── lucide.min.js       # Lucide vector icons library
```

---

## 4. Database Schema & State Architecture

The application persists durable state in SQLite (`aquamusic.db`) with Write-Ahead Logging (`WAL`):

### 1. `tracks` Table
Stores indexed local track metadata payloads:
- `id` (TEXT PRIMARY KEY): MD5 hash of absolute file path.
- `payload` (TEXT NOT NULL): JSON object containing:
  - `id`: Unique hash string.
  - `path`: Full path on filesystem.
  - `title`: Track title (fallback: filename).
  - `artist`: Track artist (fallback: "Unknown Artist").
  - `album`: Album title (fallback: "Unknown Album").
  - `album_artist`: Album artist.
  - `genre`: Music genre.
  - `year`: Release year.
  - `duration`: Duration in seconds.
  - `bitrate`: Bitrate in kbps (e.g., 320).
  - `sample_rate`: Sample rate in Hz (e.g., 44100).
  - `channels`: Channel count (1 for Mono, 2 for Stereo).
  - `format`: Audio format extension (`mp3`, `flac`, `m4a`, `ogg`, `wav`, `opus`).
  - `has_art`: Boolean indicating embedded artwork existence.
  - `has_lyrics`: Boolean indicating presence of synced `.lrc` or embedded lyrics.
  - `date_added`: Unix epoch timestamp.
  - `rating`: Integer (0-5 stars).
  - `play_count`: Integer.

### 2. `app_state` Table
Key-value document store for flexible user state synchronization:
- `key` (TEXT PRIMARY KEY): e.g., `playlists`, `favorites`, `history`, `active_queue`, `eq_settings`, `settings`.
- `payload` (TEXT NOT NULL): JSON serialized object.

### 3. `access_requests` Table (Guest LAN Access)
Tracks connection authorization requests from guest devices connecting over Port 80:
- `id` (TEXT PRIMARY KEY): UUID string.
- `ip` (TEXT NOT NULL): Requesting client IPv4 address.
- `user_agent` (TEXT): Client browser user agent string.
- `status` (TEXT NOT NULL): `'pending'`, `'approved'`, `'denied'`, `'expired'`.
- `created_at` (REAL NOT NULL): Timestamp of request.
- `resolved_at` (REAL): Timestamp when Host approved/denied.
- `duration_seconds` (INTEGER): Authorized duration (0 for Lifetime, 1800 for 30m, 3600 for 1h, 14400 for 4h, 86400 for 24h).
- `token` (TEXT): Cryptographic bearer token assigned upon approval.

### 4. `access_tokens` Table
Maintains active authorized sessions:
- `token` (TEXT PRIMARY KEY): 32-byte hex token stored in client cookie/localStorage.
- `ip` (TEXT NOT NULL): IP address bound to token.
- `expires_at` (REAL): Unix timestamp when access expires (`0` = lifetime).
- `created_at` (REAL NOT NULL): Timestamp granted.

---

## 5. Comprehensive REST API Specifications

### Library & Filesystem Endpoints

| Method | Endpoint | Description | Query / Body Params | Response |
| :--- | :--- | :--- | :--- | :--- |
| `GET` | `/api/library` | Returns complete track catalog | None | `{ "tracks": [ { track_obj }... ], "total": 1200 }` |
| `DELETE` | `/api/library` | Resets and clears entire database catalog | None | `{ "status": "cleared" }` |
| `DELETE` | `/api/library/tracks` | Deletes selected tracks from library & disk | `{ "track_ids": ["id1", "id2"], "delete_files": true }` | `{ "status": "deleted", "count": 2 }` |
| `POST` | `/api/library/prune-missing` | Removes indexed tracks whose files no longer exist on disk | None | `{ "pruned": 14, "remaining": 1186 }` |
| `GET` | `/api/library/stats` | Aggregated metrics | None | `{ "total_tracks": 1200, "total_duration": 298400, "total_size_mb": 14200, "artists_count": 180, "albums_count": 240 }` |
| `POST` | `/api/scan` | Initiates asynchronous filesystem scan | `{ "folders": ["/home/music"] }` | `{ "status": "scanning", "job_id": "abc" }` |
| `GET` | `/api/scan/status` | Polling endpoint for active scan job | None | `{ "scanning": true, "scanned_files": 450, "total_files": 1200, "current_dir": "..." }` |
| `GET` | `/api/folders` | Browses directories for the folder selector modal | `?path=/home/user` | `{ "current": "/home/user", "parent": "/home", "folders": ["Music", "Downloads"] }` |
| `GET` | `/api/auto_search` | Discovers standard music directories in user home | None | `{ "candidates": ["/home/user/Music", "/home/user/Downloads"] }` |
| `POST` | `/api/reveal-file` | Opens native file explorer pointing to file | `{ "path": "/path/to/song.mp3" }` | `{ "success": true }` |

### Audio Streaming & Processing Endpoints

| Method | Endpoint | Description | Details & Streaming Logic |
| :--- | :--- | :--- | :--- |
| `GET/HEAD` | `/api/stream/<track_id>` | **Universal Audio Streamer** | **Local Tracks**: Fully supports HTTP 206 Partial Content with `Range: bytes=start-end` headers, emitting `Accept-Ranges: bytes`, proper `Content-Range`, `Content-Length`, and `Content-Type`.<br>**Online Tracks (`yt_...`)**: Extracts direct progressive audio stream URL via yt-dlp, proxying chunks through persistent connection pool with Firefox cookie bypass. Caches stream chunks in memory. |
| `GET` | `/api/art/<track_id>` | Cover Art Extractor | Extracts embedded ID3/FLAC/MP4 APIC image. Falls back to folder image (`cover.jpg`, `folder.png`) or default SVG. Supports `?size=300` for thumbnail caching. |
| `GET` | `/api/art/<track_id>/dominant` | Dynamic Theme Color Extractor | Downsamples album art to 64x64, runs k-means / color quantization to return 3 harmonious color hex codes (`primary`, `harmonic`, `highlight`) with sufficient contrast for dark UI backdrops. |
| `GET` | `/api/waveform/<track_id>` | Waveform Peak Generator | Computes or reads cached downsampled peak amplitudes (array of 100-200 floats between `0.0` and `1.0`) for accurate interactive waveform rendering. |

### Synced Lyrics (LRCLIB Integration) Endpoints

| Method | Endpoint | Description | Request / Response Details |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/lyrics/<track_id>` | Fetch synchronized lyrics | Checks: 1) local `.lrc` file beside audio, 2) embedded `USLT`/`SYLT` tags, 3) cached lyrics in database. If missing, auto-queries `https://lrclib.net/api/get` using title, artist, album, and duration. Returns `{ "synced": true, "lines": [ { "time": 12.4, "text": "Hello world" } ] }` |
| `POST` | `/api/lyrics/<track_id>` | Save/override lyrics | Saves custom `.lrc` text to disk and cache: `{ "lrc_text": "[00:12.40]Hello world..." }` |
| `GET` | `/api/lyrics/analyze` | Scan library for missing lyrics | Returns breakdown: `{ "total": 1200, "has_lyrics": 850, "missing_lyrics": 350 }` |
| `POST` | `/api/lyrics/batch-fetch` | Batch download missing lyrics | Spawns background worker querying LRCLIB with rate limiting (1 req/sec). |
| `GET` | `/api/lyrics/batch-status` | Polling endpoint for batch lyrics | Returns `{ "running": true, "processed": 120, "found": 95, "total": 350 }` |

### YouTube Online Music ("Uyube") Endpoints

| Method | Endpoint | Description | Request / Response Details |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/online/search` | Search YouTube or parse playlist | Query param `?q=query+or+url`.<br>If URL is a **Playlist**, returns playlist metadata + track list.<br>If regular query, calls direct YouTube Innertube API returning results: `[{ "id": "videoId", "title": "...", "artist": "...", "duration": 215, "thumbnail": "...", "is_playlist": false }]`. |
| `GET` | `/api/online/track/<video_id>` | Detailed track metadata | Returns title, artist, duration, high-res thumbnail, audio bitrate, and direct stream URL. |
| `POST` | `/api/download/start/<video_id>` | Download single track | Initiates background download into the user's Safe Folder. Runs yt-dlp extracting best audio, converts to 320kbps MP3, embeds thumbnail as ID3 APIC, writes artist/title tags, auto-fetches LRC lyrics, and automatically registers track in AquaMusic library. |
| `GET` | `/api/download/status/<video_id>` | Download progress polling | Returns `{ "status": "downloading"|"converting"|"complete", "percent": 68.4, "speed": "2.4MB/s", "eta": "00:12" }`. |
| `POST` | `/api/download/playlist` | Download entire playlist | Body: `{ "url": "https://youtube.com/playlist?list=...", "folder_name": "Summer Hits" }`. Downloads all tracks concurrently (4 workers) into dedicated folder `/SafeFolder/Summer Hits/`, embeds all tags, and creates an M3U playlist file. |
| `GET` | `/api/download/playlist/status` | Playlist download progress | Returns `{ "completed": 12, "total": 25, "percent": 48.0, "current_track": "Song Name" }`. |
| `GET` | `/api/downloads` | List all downloaded files | Returns all tracks stored in the Safe Folder with sizes and dates. |
| `DELETE` | `/api/download/<track_id>` | Delete downloaded file | Removes the MP3 from disk and deletes database record. |

### Network Sharing & Guest Authorization Endpoints

| Method | Endpoint | Description | Security & Authorization Details |
| :--- | :--- | :--- | :--- |
| `GET/POST`| `/api/sharing` | Toggle LAN Sharing | Host can enable Port 80 sharing. Returns local network IP addresses (e.g. `http://192.168.1.150:80`). |
| `GET` | `/api/access/me` | Check client authorization | Verifies whether the requesting client IP or bearer token is granted access. Returns `{ "authorized": true, "is_admin": true|false, "expires_in": 3600 }`. |
| `POST` | `/api/access/request` | Guest submits access request | Called from Port 80 guest devices. Submits client IP and User-Agent to the Host queue. |
| `GET` | `/api/access/status/<req_id>` | Guest polls approval status | Returns `{ "status": "pending"|"approved"|"denied", "token": "..." }`. |
| `GET` | `/api/access/pending` | Host polls for incoming requests | Displayed on Host screen as an interactive modal dialog showing requesting IP. |
| `POST` | `/api/access/decide` | Host approves or denies guest | Body: `{ "request_id": "...", "action": "approve"|"deny", "duration": "lifetime"|"24h"|"4h"|"1h"|"30m" }`. Creates auth token with timestamp. |
| `GET` | `/api/access/sessions` | Host views active guest sessions | Lists active connected guest IPs, user agents, expiration times, and token IDs. |
| `DELETE` | `/api/access/sessions/<token>` | Host revokes guest session | Immediately kicks guest off the network player. |

---

## 6. Audio Engine & Signal Graph Architecture

The client playback engine (`static/js/player.js`) is constructed using the **Web Audio API** graph:

```text
                     [ <audio> Element A ] ──> [ MediaElementSourceNode A ] ──> [ GainNode A ] ──┐
                                                                                                  ├──> [ Master GainNode ] ──> [ 10-Band BiquadEQ ] ──> [ Limiter ] ──> [ AnalyserNode ] ──> [ Destination ]
                     [ <audio> Element B ] ──> [ MediaElementSourceNode B ] ──> [ GainNode B ] ──┘
```

### 1. Dual-Element Zero-Gap & DJ Crossfader
- Two persistent HTML5 `<audio>` elements (`audioA` and `audioB`) alternate roles as `activeAudio` and `standbyAudio`.
- **Pre-buffering**: When the active track reaches `duration - crossfadeDuration - 2` seconds, the standby element preloads the next track and prepares its media source.
- **Crossfade Ramping**:
  ```javascript
  const now = this.audioCtx.currentTime;
  this.gainA.gain.setValueAtTime(1.0, now);
  this.gainA.gain.linearRampToValueAtTime(0.0, now + duration);
  this.gainB.gain.setValueAtTime(0.0, now);
  this.gainB.gain.linearRampToValueAtTime(1.0, now + duration);
  ```
- **Plexamp-Style Sweet Fades**:
  Analyzes trailing silence and track energy; if the outgoing track ends with a sudden drop or intro starts softly, crossfade adjusts transition curves to beat-match and avoid jarring volume dips.

### 2. Studio-Grade Brickwall Soft-Knee Limiter
Boosted equalizer frequencies or loud mastering can cause ugly digital clipping / scratching distortion in web browsers. AquaMusic inserts a specialized `DynamicsCompressorNode` right before the audio destination:
```javascript
this.limiter = this.audioCtx.createDynamicsCompressor();
this.limiter.threshold.setValueAtTime(-0.5, this.audioCtx.currentTime); // -0.5 dBFS ceiling
this.limiter.knee.setValueAtTime(3.0, this.audioCtx.currentTime);        // Smooth soft knee
this.limiter.ratio.setValueAtTime(20.0, this.audioCtx.currentTime);      // Brickwall compression
this.limiter.attack.setValueAtTime(0.001, this.audioCtx.currentTime);   // 1ms ultra-fast attack
this.limiter.release.setValueAtTime(0.05, this.audioCtx.currentTime);    // 50ms fast release
```

### 3. 10-Band Biquad Filter Equalizer
Frequencies: `32Hz`, `64Hz`, `125Hz`, `250Hz`, `500Hz`, `1kHz`, `2kHz`, `4kHz`, `8kHz`, `16kHz`.
- Filter types: `lowshelf` for 32Hz, `peaking` for mid frequencies, `highshelf` for 16kHz.
- Gain range: `-12dB` to `+12dB`.
- Built-in presets: Flat, Bass Boost, Treble Boost, Pop, Rock, Jazz, Classical, Electronic, Hip-Hop, and Custom (auto-saved to persistent state).

### 4. Analogue Countdown Clock & Up Next Widget
In the expanded Now Playing drawer, an analogue clock with real minute and second hands visualizes song progress:
- **Minute Hand**: Completes exactly 1 full rotation (`0deg` to `360deg`) over the total length of the song: `(currentTime / duration) * 360deg`.
- **Second Hand**: Rotates 360 degrees every 60 seconds: `(currentTime % 60) * 6deg`.
- **SVG Ring**: Circular progress stroke uncoils synchronously as track finishes.

---

## 7. Frontend User Interface & Experience (UI/UX)

### 1. View Navigation
- **All Songs (`songs`)**: Sortable, filterable table view with columns for Play button, Cover Art, Title, Artist, Album, Genre, Duration, Bitrate/Codec, and 5-Star Rating. Supports compact 40px table mode for power users.
- **Albums (`albums`)**: High-res album cover card grid with hover play actions and album track drawer.
- **Artists (`artists`)**: Circular artist avatars with artist diskography views.
- **Genres (`genres`)**: Categorized card view with track count badges.
- **Liked Music (`favorites`)**: Direct access to heart-marked songs.
- **Active Queue (`queue`)**: Drag-and-drop / click-to-reorder current playback queue with "Play Next" and "Clear Queue" controls.
- **YouTube Stream (`online`)**: Built-in YouTube search engine, direct audio playback without downloading, and one-click downloading to Safe Folder.
- **User Playlists**: Custom user-created playlists with M3U import and export.

### 2. Theming & The "Living Aurora" Engine
- **Themes**:
  1. `dark-violet`: Deep obsidian with vibrant violet neon accents.
  2. `midnight-blue`: Electric cyan with deep navy blacks.
  3. `carbon`: Pure OLED #000000 black with clean monochromatic accents.
  4. `nord`: Arctic ice blue with pastel slate hues.
  5. `light-pure`: Clean white minimal aesthetic.
  6. `dynamic` (**Living Aurora**): Extracts the 3 dominant colors of the active song's artwork and creates 3 dynamic fluid blobs with CSS gaussian blur (`backdrop-filter: blur(80px)`), breathing and rotating behind the frosted glass interface.

### 3. Synchronized Lyrics Showcase
- Opened via keyboard shortcut `L` or the lyrics button.
- 2-Column responsive split:
  - **Left**: Giant album artwork with subtle breathing drop shadow, full transport controls (Play, Pause, Skip, Prev, Shuffle, Repeat, Volume, Seekbar), and live audio spectrum visualizer.
  - **Right**: High-typography time-synced lyrics. Active line scales up to 1.15x with glowing neon color, while inactive lines dim to 35% opacity. Clicking any lyric line immediately seeks playback to that exact timestamp.

### 4. Comprehensive Keyboard Shortcuts
| Key | Action |
| :--- | :--- |
| `Space` | Play / Pause with smooth volume fade |
| `←` / `→` | Seek backwards / forwards 5 seconds |
| `Shift` + `←` / `→` | Seek backwards / forwards 30 seconds |
| `↑` / `↓` | Increase / Decrease volume 5% |
| `N` | Next track in queue |
| `P` | Previous track in queue |
| `S` | Toggle shuffle mode |
| `R` | Cycle repeat mode (Off -> All -> One) |
| `M` | Toggle mute |
| `L` | Toggle Fullscreen Lyrics View |
| `E` | Toggle 10-Band Equalizer Drawer |
| `F` | Toggle Expanded Now Playing Drawer |
| `1` – `5` | Rate current track (1 to 5 Stars) |
| `/` | Focus global search bar |
| `Esc` | Close any active modal, drawer, or dialog |

---

## 8. Master Build Prompt for AI Agents

To have an AI rebuild or expand this application in any coding environment, use the following exact instructions:

```markdown
You are an expert full-stack software engineer and audio software architect.
Build "AquaMusic", a self-contained local & online music streaming web application in Python (Flask) and Vanilla ES6+ JavaScript, matching the following technical specifications:

1. BACKEND ARCHITECTURE (Python / Flask):
   - app.py: Initialize SQLite database in WAL mode with tables for tracks, app_state, access_requests, and access_tokens.
   - Implement HTTP 206 Partial Content range audio streaming (/api/stream/<track_id>) with byte seeking.
   - Create multi-threaded audio scanner (scanner.py) using mutagen to parse MP3, FLAC, M4A, OGG files into SQLite.
   - Embed yt-dlp extractor (core/extractor.py) supporting both YouTube search queries and direct playlist/video URLs. Proxy audio streams through a persistent requests.Session with connection pooling.
   - Implement download manager (core/downloader.py) downloading YouTube audio into 320kbps MP3s, embedding metadata & album art, fetching synced LRC lyrics from LRCLIB, and registering them into the library.
   - Add network security layer: dual-port support (Port 5000 Admin, Port 80 Guest) with interactive approval requests and session tokens.

2. FRONTEND ARCHITECTURE (Vanilla JS / Web Audio API):
   - Build a Web Audio API graph in static/js/player.js with two alternating <audio> elements (audioA, audioB) for zero-gap playback, seamless crossfading, ReplayGain volume normalization, and a DynamicsCompressorNode studio limiter.
   - Implement a 10-band biquad filter equalizer with sliders from 32Hz to 16kHz and selectable audio presets.
   - Build an interactive waveform canvas that renders peak amplitude bars and supports scrubbing.
   - Build 3 spectrum visualizers on HTML5 canvas: Radial circular spectrum around album cover, Dual-channel bars dock, and Oscilloscope wave.
   - Implement an immersive synced lyrics showcase that reads LRC timestamps, auto-scrolls to the active line, and allows click-to-seek.
   - Implement the "Living Aurora" dynamic theme extracting dominant colors from album art to animate backdrop frosted glass blobs.
   - Support complete keyboard hotkeys (Space, Arrows, N, P, L, E, F, S, R, M, 1-5, /) and navigator.mediaSession handlers.

Ensure all code is clean, modular, fully commented, robust against network errors, and requires zero external cloud dependencies for local playback.
```

