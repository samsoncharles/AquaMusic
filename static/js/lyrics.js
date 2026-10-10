// AquaMusic Modern Synced Lyrics & Immersive Player Engine
// Completely recrafted: seamless player synchronization, smooth karaoke line tracking,
// zero external client-side network dependencies, and high-contrast ambient UI.

class LyricsManager {
  constructor() {
    this.panel = null;
    this.container = null;
    this.lrcLines = []; // [{ time: number, text: string }]
    this.lyricsType = 'none'; // 'none', 'plain', 'lrc'
    this.currentTrackId = null;
    this.activeLineIndex = -1;
    this.isUserScrolling = false;
    this.userScrollTimeout = null;
    this.isScrubbing = false;
    this.lyricsCache = new Map(); // trackId -> { type, content }
  }

  init() {
    this.panel = document.getElementById('lyrics-panel');
    this.container = document.getElementById('lyrics-content-scroller');

    // Bind scroll interaction detection on lyrics container
    if (this.container) {
      const markUserScrolling = () => {
        this.isUserScrolling = true;
        const btnSync = document.getElementById('btn-lyrics-sync-scroll');
        if (btnSync) btnSync.style.display = 'inline-flex';

        clearTimeout(this.userScrollTimeout);
        this.userScrollTimeout = setTimeout(() => {
          this.isUserScrolling = false;
          if (btnSync) btnSync.style.display = 'none';
          this.scrollToActiveLine(true);
        }, 3200);
      };

      this.container.addEventListener('wheel', markUserScrolling, { passive: true });
      this.container.addEventListener('touchstart', markUserScrolling, { passive: true });
      this.container.addEventListener('touchmove', markUserScrolling, { passive: true });
    }

    // Top Header Buttons
    const btnClose = document.getElementById('btn-lyrics-close');
    if (btnClose) {
      btnClose.addEventListener('click', () => this.togglePanel(false));
    }

    const btnToggle = document.getElementById('btn-lyrics-toggle');
    if (btnToggle) {
      btnToggle.addEventListener('click', () => this.togglePanel());
    }

    const btnFullscreen = document.getElementById('btn-lyrics-fullscreen');
    if (btnFullscreen) {
      btnFullscreen.addEventListener('click', () => this.toggleFullscreen());
    }

    const btnSync = document.getElementById('btn-lyrics-sync-scroll');
    if (btnSync) {
      btnSync.addEventListener('click', () => {
        this.isUserScrolling = false;
        btnSync.style.display = 'none';
        this.scrollToActiveLine(true);
      });
    }

    // Bind In-Lyrics Player Controls
    this.bindPlayerControls();

    // Keyboard Shortcuts (Esc closes)
    document.addEventListener('keydown', (e) => {
      if (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA') return;
      if (e.key === 'Escape' && this.isPanelVisible()) {
        this.togglePanel(false);
      }
    });
  }

  isPanelVisible() {
    if (!this.panel) this.panel = document.getElementById('lyrics-panel');
    return !!(this.panel && (this.panel.classList.contains('show') || this.panel.style.display === 'flex'));
  }

  togglePanel(forceState = null) {
    if (!this.panel) this.panel = document.getElementById('lyrics-panel');
    if (!this.panel) return;

    const willShow = (forceState !== null) ? forceState : !this.panel.classList.contains('show');

    if (willShow) {
      if (this.panel) this.panel.scrollTop = 0;
      window.scrollTo(0, 0);
      this.panel.style.display = 'flex';
      // Force layout reflow before triggering css transition
      void this.panel.offsetWidth;
      this.panel.classList.add('show');

      // Update toggle button active styling
      const btnToggle = document.getElementById('btn-lyrics-toggle');
      if (btnToggle) btnToggle.classList.add('active');

      // Sync active track
      const track = window.player?.currentTrack;
      if (track) {
        this.loadLyrics(track);
        this.syncPlayerState();
      }
    } else {
      this.panel.classList.remove('show');
      const btnToggle = document.getElementById('btn-lyrics-toggle');
      if (btnToggle) btnToggle.classList.remove('active');

      // Refresh underlying Now Playing & Mini Player to guarantee realtime sync
      if (window.player?.currentTrack) {
        window.player.updateNowPlayingInfo(window.player.currentTrack);
      }

      setTimeout(() => {
        if (!this.panel.classList.contains('show')) {
          this.panel.style.display = 'none';
        }
      }, 300);

      this.isUserScrolling = false;
      const btnSync = document.getElementById('btn-lyrics-sync-scroll');
      if (btnSync) btnSync.style.display = 'none';
    }
  }

  toggleFullscreen() {
    if (!document.fullscreenElement) {
      if (this.panel?.requestFullscreen) {
        this.panel.requestFullscreen().catch(() => {});
      } else if (document.documentElement.requestFullscreen) {
        document.documentElement.requestFullscreen().catch(() => {});
      }
    } else {
      if (document.exitFullscreen) {
        document.exitFullscreen().catch(() => {});
      }
    }
  }

  bindPlayerControls() {
    // Play / Pause
    const btnPlay = document.getElementById('lyrics-btn-play');
    if (btnPlay) {
      btnPlay.addEventListener('click', () => {
        if (window.player) window.player.togglePlay();
      });
    }

    // Previous Track
    const btnPrev = document.getElementById('lyrics-btn-prev');
    if (btnPrev) {
      btnPrev.addEventListener('click', () => {
        if (window.player) window.player.previous();
      });
    }

    // Next Track
    const btnNext = document.getElementById('lyrics-btn-next');
    if (btnNext) {
      btnNext.addEventListener('click', () => {
        if (window.player) window.player.next();
      });
    }

    // Up Next Queue Header Peek (click to skip to next track)
    const queuePeek = document.getElementById('lyrics-nav-queue-peek');
    if (queuePeek) {
      queuePeek.style.cursor = 'pointer';
      queuePeek.addEventListener('click', () => {
        if (window.player) window.player.next();
      });
    }

    // Like / Dislike (Instant response mirroring main player)
    const btnLike = document.getElementById('lyrics-btn-like');
    if (btnLike) {
      btnLike.addEventListener('click', () => {
        if (window.player) {
          window.player.toggleLike();
          const heartOverlay = document.getElementById('lyrics-heart-anim-overlay');
          if (heartOverlay) {
            heartOverlay.classList.add('animate');
            setTimeout(() => heartOverlay.classList.remove('animate'), 700);
          }
          this.syncLikeButton();
        }
      });
    }

    // Double-tap or double-click cover art in lyrics view to toggle like
    let lastArtClick = 0;
    const artFrame = document.querySelector('.lyrics-art-frame');
    if (artFrame) {
      artFrame.addEventListener('click', (e) => {
        const now = Date.now();
        if (now - lastArtClick < 300) {
          e.preventDefault();
          if (window.player) {
            window.player.toggleLike();
            const heartOverlay = document.getElementById('lyrics-heart-anim-overlay');
            if (heartOverlay) {
              heartOverlay.classList.add('animate');
              setTimeout(() => heartOverlay.classList.remove('animate'), 700);
            }
            this.syncLikeButton();
          }
        }
        lastArtClick = now;
      });
    }

    // Shuffle
    const btnShuffle = document.getElementById('lyrics-btn-shuffle');
    if (btnShuffle) {
      btnShuffle.addEventListener('click', () => {
        if (window.playlists) {
          window.playlists.toggleShuffle();
        } else if (window.player?.toggleShuffle) {
          window.player.toggleShuffle();
        }
        this.syncShuffleRepeatStates();
      });
    }

    // Repeat Mode
    const btnRepeat = document.getElementById('lyrics-btn-repeat');
    if (btnRepeat) {
      btnRepeat.addEventListener('click', () => {
        if (window.playlists) {
          window.playlists.cycleRepeat();
        } else if (window.player?.toggleRepeat) {
          window.player.toggleRepeat();
        }
        this.syncShuffleRepeatStates();
      });
    }

    // Scrubber / Seek Slider
    const seekBar = document.getElementById('lyrics-seek-bar');
    if (seekBar) {
      seekBar.addEventListener('input', (e) => {
        this.isScrubbing = true;
        const dur = window.player?.getDuration() || 0;
        if (dur > 0) {
          const targetTime = (parseFloat(e.target.value) / 100) * dur;
          const lblElapsed = document.getElementById('lyrics-time-elapsed');
          if (lblElapsed) lblElapsed.textContent = this.formatTime(targetTime);
        }
      });

      seekBar.addEventListener('change', (e) => {
        const dur = window.player?.getDuration() || 0;
        if (dur > 0 && window.player) {
          const targetTime = (parseFloat(e.target.value) / 100) * dur;
          window.player.seekTo(targetTime);
        }
        this.isScrubbing = false;
      });
    }

    // Volume Slider
    const volSlider = document.getElementById('lyrics-vol-slider');
    if (volSlider) {
      volSlider.addEventListener('input', (e) => {
        const val = parseFloat(e.target.value) / 100;
        if (window.player) window.player.setVolume(val);
      });
    }

    // Mute Button
    const btnMute = document.getElementById('lyrics-btn-mute');
    if (btnMute) {
      btnMute.addEventListener('click', () => {
        if (window.player) {
          window.player.isMuted = !window.player.isMuted;
          window.player.setVolume(window.player.volume);
          this.syncVolumeState();
        }
      });
    }
  }

  // Called when active track changes
  async onTrackChanged(track) {
    if (!track) return;
    this.currentTrackId = track.id;
    this.activeLineIndex = -1;

    // Pre-cache or load immediately if panel is open
    if (this.isPanelVisible()) {
      await this.loadLyrics(track);
      this.syncPlayerState();
    } else {
      // Quiet background cache fetch from local server
      this.prefetchLyrics(track);
    }
  }

  async prefetchLyrics(track) {
    if (!track || !track.id || this.lyricsCache.has(track.id)) return;
    try {
      const data = await window.api.getLyrics(track.id, track.title, track.artist);
      if (data && (data.type === 'lrc' || data.type === 'plain') && data.content?.trim()) {
        this.lyricsCache.set(track.id, { type: data.type, content: data.content });
      }
    } catch (_) {}
  }

  async loadLyrics(track) {
    if (!track || !track.id) return;
    this.currentTrackId = track.id;
    this.updateTrackMetadataUI(track);

    // 1. Instant check from cache
    if (this.lyricsCache.has(track.id)) {
      const cached = this.lyricsCache.get(track.id);
      this.applyLyrics(cached.content, cached.type, cached.provider);
      return;
    }

    // Show loading state
    this.renderLoading();

    try {
      const data = await window.api.getLyrics(track.id, track.title, track.artist);
      if (this.currentTrackId !== track.id) return; // Discard stale request

      if (data && (data.type === 'lrc' || data.type === 'plain') && data.content?.trim()) {
        this.lyricsCache.set(track.id, { type: data.type, content: data.content, provider: data.provider });
        this.applyLyrics(data.content, data.type, data.provider);
      } else {
        this.renderEmpty();
      }
    } catch (e) {
      if (this.currentTrackId === track.id) {
        this.renderEmpty();
      }
    }
  }

  updateTrackMetadataUI(track) {
    const elTitle = document.getElementById('lyrics-display-title');
    const elArtist = document.getElementById('lyrics-display-artist');
    const elAlbum = document.getElementById('lyrics-display-album');
    const elArt = document.getElementById('lyrics-cover-art');
    const elGlow = document.getElementById('lyrics-ambient-glow');
    const elUpnext = document.getElementById('lyrics-nav-upnext-title');

    const artUrl = `/api/art/${track.id}`;

    if (elTitle) elTitle.textContent = track.title || 'Unknown Title';
    if (elArtist) elArtist.textContent = track.artist || 'Unknown Artist';
    if (elAlbum) elAlbum.textContent = track.album || '';
    if (elArt) {
      elArt.src = artUrl;
      elArt.onerror = () => { elArt.src = '/static/images/default-art.svg'; };
    }
    if (elGlow) {
      elGlow.style.backgroundImage = `url("${artUrl}")`;
    }

    // Up next peek
    if (elUpnext && window.playlists) {
      const queue = window.playlists.activeQueue || [];
      const idx = window.playlists.activeQueueIndex;
      const nextTrack = (queue.length > 0 && idx >= 0 && idx < queue.length - 1) ? queue[idx + 1] : queue[0];
      elUpnext.textContent = nextTrack ? `${nextTrack.title} — ${nextTrack.artist}` : 'Queue Finished';
    }

    this.syncLikeButton();
    this.syncShuffleRepeatStates();
    this.syncVolumeState();
  }

  parseLRC(lrcText) {
    if (!lrcText || typeof lrcText !== 'string') return [];
    const lines = lrcText.split(/\r?\n/);
    const parsed = [];
    const timeRegex = /\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?\]/g;

    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (!line) continue;

      // Extract all timestamp tags on this line
      const tags = [];
      let match;
      timeRegex.lastIndex = 0;
      while ((match = timeRegex.exec(line)) !== null) {
        const min = parseInt(match[1], 10);
        const sec = parseInt(match[2], 10);
        const frac = match[3] ? parseFloat(`0.${match[3]}`) : 0;
        tags.push(min * 60 + sec + frac);
      }

      if (tags.length === 0) continue;

      // Strip all timestamp tags to get text
      const text = line.replace(timeRegex, '').trim();
      if (!text) continue;

      for (const time of tags) {
        parsed.push({ time, text });
      }
    }

    // Sort chronologically
    parsed.sort((a, b) => a.time - b.time);
    return parsed;
  }

  applyLyrics(content, type, provider = null) {
    if (!this.container) return;
    this.lyricsType = type;

    // Update Lyrics Provider Attribution Pill in Top Nav
    const provPill = document.getElementById('lyrics-provider-pill');
    const provName = document.getElementById('lyrics-provider-name');
    if (provPill && provName) {
      provName.textContent = provider || (type === 'lrc' ? 'Synced LRC' : 'Lyrics');
      provPill.style.display = 'inline-flex';
      if (window.lucide) window.lucide.createIcons({ root: provPill });
    }

    if (type === 'lrc') {
      this.lrcLines = this.parseLRC(content);
      if (this.lrcLines.length > 0) {
        this.renderSyncedLyrics();
        return;
      }
    }

    if (type === 'plain' || content?.trim()) {
      this.lrcLines = [];
      this.renderPlainText(content);
      return;
    }

    this.renderEmpty();
  }

  renderSyncedLyrics() {
    if (!this.container) return;
    this.container.innerHTML = '';
    this.activeLineIndex = -1;

    const frag = document.createDocumentFragment();
    this.lrcLines.forEach((item, idx) => {
      const lineEl = document.createElement('div');
      lineEl.className = 'lyric-line';
      lineEl.dataset.idx = idx;
      lineEl.textContent = item.text;

      // Click to seek directly to this line
      lineEl.addEventListener('click', () => {
        if (window.player) {
          window.player.seekTo(item.time);
          this.setActiveLine(idx, true);
        }
      });

      frag.appendChild(lineEl);
    });

    this.container.appendChild(frag);

    // Initial positioning based on current playback time
    if (window.player?.activeAudio) {
      this.onTimeUpdate(window.player.activeAudio.currentTime || 0);
    }
  }

  renderPlainText(text) {
    if (!this.container) return;
    this.container.innerHTML = `<div class="lyric-plain-text">${this.escapeHtml(text)}</div>`;
  }

  renderLoading() {
    if (!this.container) return;
    const provPill = document.getElementById('lyrics-provider-pill');
    if (provPill) provPill.style.display = 'none';

    this.container.innerHTML = `
      <div class="lyric-empty">
        <div class="loader" style="width: 32px; height: 32px; border-width: 3px;"></div>
        <span style="font-size: 0.95rem; font-weight: 500;">Loading lyrics...</span>
      </div>
    `;
  }

  renderEmpty() {
    if (!this.container) return;
    const provPill = document.getElementById('lyrics-provider-pill');
    if (provPill) provPill.style.display = 'none';

    this.container.innerHTML = `
      <div class="lyric-empty">
        <i data-lucide="music-2" style="width: 44px; height: 44px; opacity: 0.6;"></i>
        <h3 style="font-size: 1.15rem; font-weight: 700; margin: 0; color: var(--text-primary);">No Lyrics Available</h3>
        <p style="font-size: 0.85rem; margin: 0; color: var(--text-muted);">Enjoy the audio flow</p>
      </div>
    `;
    if (window.lucide) window.lucide.createIcons({ container: this.container });
  }

  onTimeUpdate(currentTime) {
    // 1. Sync Scrubber in Lyrics View
    if (!this.isScrubbing) {
      const dur = window.player?.getDuration() || 0;
      const seekBar = document.getElementById('lyrics-seek-bar');
      const lblElapsed = document.getElementById('lyrics-time-elapsed');
      const lblRemaining = document.getElementById('lyrics-time-remaining');

      if (dur > 0 && seekBar) {
        seekBar.value = ((currentTime / dur) * 100).toFixed(1);
      }
      if (lblElapsed) lblElapsed.textContent = this.formatTime(currentTime);
      if (lblRemaining && dur > 0) lblRemaining.textContent = this.formatTime(Math.max(0, dur - currentTime));
    }

    // 2. Sync Karaoke Scrolling Lines
    if (!this.isPanelVisible() || this.lyricsType !== 'lrc' || this.lrcLines.length === 0) return;

    let targetIdx = -1;
    for (let i = 0; i < this.lrcLines.length; i++) {
      if (this.lrcLines[i].time <= currentTime + 0.15) {
        targetIdx = i;
      } else {
        break;
      }
    }

    if (targetIdx !== this.activeLineIndex) {
      this.setActiveLine(targetIdx, !this.isUserScrolling);
    }
  }

  setActiveLine(idx, shouldScroll = true) {
    this.activeLineIndex = idx;
    if (!this.container) return;

    const children = this.container.children;
    for (let i = 0; i < children.length; i++) {
      const child = children[i];
      if (i === idx) {
        child.classList.add('active');
        child.classList.remove('passed');
      } else if (i < idx) {
        child.classList.remove('active');
        child.classList.add('passed');
      } else {
        child.classList.remove('active', 'passed');
      }
    }

    if (shouldScroll && idx >= 0 && idx < children.length) {
      this.scrollToActiveLine(true);
    }
  }

  scrollToActiveLine(smooth = true) {
    if (!this.container || this.activeLineIndex < 0) return;
    const targetEl = this.container.children[this.activeLineIndex];
    if (targetEl) {
      const containerHeight = this.container.clientHeight;
      const targetOffsetTop = targetEl.offsetTop;
      const targetHeight = targetEl.offsetHeight;
      const desiredScrollTop = targetOffsetTop - (containerHeight / 2) + (targetHeight / 2);

      this.container.scrollTo({
        top: Math.max(0, desiredScrollTop),
        behavior: smooth ? 'smooth' : 'auto'
      });

      // Defensive guard: Ensure top lyrics-panel or window never shifts
      if (this.panel && this.panel.scrollTop !== 0) {
        this.panel.scrollTop = 0;
      }
      if (window.scrollY !== 0) {
        window.scrollTo(0, 0);
      }
    }
  }

  syncPlayerState() {
    this.syncPlayPauseButton();
    this.syncLikeButton();
    this.syncShuffleRepeatStates();
    this.syncVolumeState();
  }

  syncPlayPauseButton() {
    const btnPlay = document.getElementById('lyrics-btn-play');
    if (!btnPlay) return;
    const isPlaying = window.player?.isPlaying;
    btnPlay.innerHTML = `<i data-lucide="${isPlaying ? 'pause' : 'play'}"></i>`;
    if (window.lucide) window.lucide.createIcons({ container: btnPlay });
  }

  syncLikeButton() {
    const btnLike = document.getElementById('lyrics-btn-like');
    if (!btnLike || !window.player?.currentTrack) return;
    const isLiked = (window.ratings?.getRating(window.player.currentTrack.id) || 0) >= 4;

    btnLike.classList.toggle('active', isLiked);
    btnLike.style.color = isLiked ? 'var(--accent)' : '';
    btnLike.innerHTML = `<i data-lucide="heart" style="${isLiked ? 'fill: currentColor;' : ''}"></i>`;
    if (window.lucide) window.lucide.createIcons({ container: btnLike });
  }

  syncShuffleRepeatStates() {
    const btnShuffle = document.getElementById('lyrics-btn-shuffle');
    const btnRepeat = document.getElementById('lyrics-btn-repeat');

    if (btnShuffle && window.playlists) {
      btnShuffle.classList.toggle('active', !!window.playlists.isShuffled);
    }

    if (btnRepeat && window.playlists) {
      const mode = window.playlists.repeatMode || 'none';
      btnRepeat.classList.toggle('active', mode !== 'none');
      btnRepeat.title = `Repeat Mode: ${mode}`;
    }
  }

  syncVolumeState() {
    const volSlider = document.getElementById('lyrics-vol-slider');
    const btnMute = document.getElementById('lyrics-btn-mute');
    if (!window.player) return;

    if (volSlider) {
      volSlider.value = Math.round(window.player.volume * 100);
    }

    if (btnMute) {
      const isMuted = !!window.player.isMuted || window.player.volume === 0;
      btnMute.innerHTML = `<i data-lucide="${isMuted ? 'volume-x' : 'volume-2'}"></i>`;
      if (window.lucide) window.lucide.createIcons({ container: btnMute });
    }
  }

  formatTime(seconds) {
    if (isNaN(seconds) || seconds < 0) return '0:00';
    const m = Math.floor(seconds / 60);
    const s = Math.floor(seconds % 60);
    return `${m}:${s < 10 ? '0' : ''}${s}`;
  }

  escapeHtml(str) {
    if (!str) return '';
    return str
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#039;");
  }

  update(curTime) {
    this.onTimeUpdate(curTime);
  }
}

// Global initialization
window.lyrics = new LyricsManager();
