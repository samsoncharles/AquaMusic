## AquaMusic v1.0.2

### 🚀 What's New in AquaMusic v1.0.2

- **YouTube Music Streaming & Extraction Resilience**:
  - Direct audio streaming now reliably prioritizes Android/iOS extraction clients with Web fallback, bypassing YouTube's latest web bot / n-sig challenges.
  - Added remote EJS solver resolution (`--remote-components ejs:github`) and automated Node.js/QuickJS runtime detection.
  - Optimized audio format fallback (`ba[ext=m4a]/ba[ext=webm]/bestaudio[abr<=160]/bestaudio/ba/b/best`) preventing empty stream errors.
- **Embedded GNOME Lock Screen Liquid Glass Extension**:
  - Embedded `aquamusic-lockscreen@samson.mahakama` directly into the package.
  - Automatic deployment to `~/.local/share/gnome-shell/extensions/` and seamless auto-activation upon server startup.
- **Debian Packaging v1.0.2**:
  - Completely silent `postinst` without noisy terminal banners.
  - Lightweight single Debian package (`aquamusic_1.0.2_all.deb`).
  - Architecture-independent (`all`) package running on all Debian / Ubuntu / Kali / Mint systems.
- **Lightweight Control Panel**:
  - Native Tkinter Control Panel GUI with service control, status pills, and instant web player launch.
