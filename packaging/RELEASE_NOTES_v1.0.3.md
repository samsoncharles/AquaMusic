## AquaMusic v1.0.3

### What is New in AquaMusic v1.0.3

- **Self-Contained Linux Debian Package (`aquamusic_1.0.3_amd64.deb`)**:
  - Bundles all runtime tools inside `/opt/aquamusic/bin/`: `deno` (`2.9.5`), `node` (`v20.20.2`), and static `ffmpeg` + `ffprobe` (`n8.0.1`).
  - Bundles pure-Python dependencies inside `/opt/aquamusic/vendor/`: `yt-dlp` (`2026.11.23`), `yt-dlp-ejs` (`0.8.0`), `Flask` (`3.1.3`), `Werkzeug`, `Jinja2`, `MarkupSafe`, `itsdangerous`, `click`, `blinker`, `mutagen` (`1.48.1`), `requests` (`2.34.2`), `urllib3`, `certifi`, `charset-normalizer`, and `idna`.
  - Trims Debian package dependencies to base desktop packages (`python3`, `python3-tk`, `python3-pil`, `xdg-utils`) for single-command installation (`sudo dpkg -i aquamusic_1.0.3_amd64.deb`).

- **YouTube Streaming and Download Reliability**:
  - Replaced the hardcoded `["android", "ios", "web_embedded"]` `player_client` override with resilient multi-stage extraction: fast cookieless `visionos` first, then adaptive default clients with EJS runtime support, then Firefox cookie fallback for age-restricted/auth-gated tracks, and `["tv", "web"]` fallback.
  - Prioritizes direct progressive HTTPS audio formats over `m3u8` manifests in `get_stream_url()` and forwards extracted `http_headers` in `/api/stream/<track_id>`.
  - Prevented repeated player reconnect loops on failed streams in `static/js/player.js`.

- **Automatic Server-Side Saving of Streamed Tracks**:
  - Streaming an online track now triggers a silent background download directly into your active Safe Folder (`~/Music/AquaMusic`) and auto-imports it into the local library without pushing a download to the client browser.
  - Subsequent plays of that track stream directly from local disk as `audio/mpeg`.

- **GNOME Shell 45-51 Lock Screen Extension Fix**:
  - Updated `extension/aquamusic-lockscreen@samson.mahakama/metadata.json` to declare `"session-modes": ["user", "unlock-dialog"]` and `"shell-version": ["45", "46", "47", "48", "49", "50", "51"]`.
  - Updated `postinst` and `aquamusic-setup-lockscreen` to sync extension files into `~/.local/share/gnome-shell/extensions/` and enable the extension via `gnome-extensions` and `gsettings`.
