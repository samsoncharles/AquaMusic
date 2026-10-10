// AquaMusic High-Performance Audio Playback Engine (Web Audio API)
class AquaMusicPlayer {
  constructor() {
    this.audioCtx = null;
    
    // Alternating Audio elements for seamless gapless / crossfade support
    this.audioA = new Audio();
    this.audioA.crossOrigin = 'anonymous';
    this.audioB = new Audio();
    this.audioB.crossOrigin = 'anonymous';
    this.audioA.preload = 'metadata';
    this.audioB.preload = 'metadata';

    this.activeAudio = this.audioA;
    this.standbyAudio = this.audioB;

    this.sourceA = null;
    this.sourceB = null;
    
    this.gainA = null;
    this.gainB = null;
    
    this.gainNode = null; // Master volume node
    this.analyser = null;  // Master visualizer analysis
    this.limiter = null;   // Brickwall soft-knee studio limiter (anti-scratch)

    this.currentTrack = null;
    this.isPlaying = false;
    this.preloadedNext = false;
    this.isCrossfading = false;
    this._crossfadeTimer = null;
    
    // Settings configurations
    this.crossfadeEnabled = true;
    this.crossfadeDuration = 5; // seconds
    this.sweetFadesEnabled = true;
    this.gaplessEnabled = true;
    this.replayGainEnabled = true;
    this.playbackSpeed = 1.0;
    this.isMuted = false;
    this.volume = 1.0; // Original unmodified volume
    this.lastSessionCheckpoint = 0;
    this.lastCommandTime = Date.now() / 1000;
    this._startCommandListener();
  }

  _startCommandListener() {
    setInterval(async () => {
      try {
        const res = await fetch('/api/player/command');
        if (res.ok) {
          const data = await res.json();
          if (data && data.cmd && data.time > this.lastCommandTime) {
            this.lastCommandTime = data.time;
            if (data.cmd === 'next') {
              this.next();
            } else if (data.cmd === 'prev') {
              this.prev();
            } else if (data.cmd === 'play_pause') {
              this.togglePlay();
            } else if (data.cmd === 'repeat') {
              if (window.playlists) {
                window.playlists.cycleRepeat();
                this.saveSession(true);
              }
            } else if (data.cmd === 'seek') {
              const pos = Number(data.position);
              if (!isNaN(pos) && pos >= 0) {
                this.seekTo(pos);
                this.saveSession(true);
              }
            }
          }
        }
      } catch (_) {}
    }, 350);
  }

  /**
   * Initializes the Web Audio graph on first user interaction.
   */
  async initAudioContext() {
    if (this.audioCtx) return;

    const AudioContextClass = window.AudioContext || window.webkitAudioContext;
    this.audioCtx = new AudioContextClass();

    // 1. Create Media Sources
    this.sourceA = this.audioCtx.createMediaElementSource(this.audioA);
    this.sourceB = this.audioCtx.createMediaElementSource(this.audioB);

    // 2. Create independent gain nodes for crossfade controls
    this.gainA = this.audioCtx.createGain();
    this.gainB = this.audioCtx.createGain();
    
    // 3. Create Master Gain & Analyser nodes
    this.gainNode = this.audioCtx.createGain();
    this.analyser = this.audioCtx.createAnalyser();

    // Set initial volume parameters
    this.gainA.gain.value = 1.0;
    this.gainB.gain.value = 0.0;
    this.gainNode.gain.value = (window.AndroidBridge) ? 0.0 : this.volume;
    if (window.AndroidBridge) {
      this.audioA.muted = true;
      this.audioB.muted = true;
    }

    // Connect Source -> Channel Gain -> Master Gain -> EQ Chain -> Analyser -> Output
    this.sourceA.connect(this.gainA);
    this.sourceB.connect(this.gainB);
    
    this.gainA.connect(this.gainNode);
    this.gainB.connect(this.gainNode);

    // Initialize 10-Band EQ filters chain
    let lastNode = this.gainNode;
    if (window.eq) {
      const filters = window.eq.createFilters(this.audioCtx);
      filters.forEach(filter => {
        lastNode.connect(filter);
        lastNode = filter;
      });
      
      // Load saved band levels
      window.eq.loadSavedBands();
    }

    // 4. Connect Master Analyser directly to Audio Destination for bit-perfect, pristine audio reproduction
    lastNode.connect(this.analyser);
    // In Android APK, audio is played exclusively by native MediaPlayer in AquaMediaService.
    if (!window.AndroidBridge) {
      this.analyser.connect(this.audioCtx.destination);
    }

    // Link Visualizers to master analyser
    const visualizerCanvas = document.getElementById('mini-visualizer-canvas');
    const radialVisualizerCanvas = document.getElementById('art-visualizer-canvas');
    const playerVisualizerCanvas = document.getElementById('player-visualizer-canvas');
    if (visualizerCanvas && window.visualizer) {
      window.visualizer.link(visualizerCanvas, this.analyser, radialVisualizerCanvas, playerVisualizerCanvas);
    }

    // Attach Event Listeners to both audio objects
    this.setupAudioListeners(this.audioA);
    this.setupAudioListeners(this.audioB);

    // Watchdog: Immediately resume AudioContext if browser suspends it in background window
    this.audioCtx.onstatechange = () => {
      if (this.audioCtx && this.audioCtx.state === 'suspended' && this.isPlaying) {
        this.audioCtx.resume().catch(() => {});
      }
    };

    const recoverBackgroundAudio = () => {
      if (this.audioCtx && this.isPlaying) {
        if (this.audioCtx.state === 'suspended') {
          this.audioCtx.resume().catch(() => {});
        }
        if (!this.isCrossfading) {
          const now = this.audioCtx.currentTime;
          const currentGain = (this.activeAudio === this.audioA) ? this.gainA : this.gainB;
          if (currentGain && currentGain.gain.value < 0.05) {
            currentGain.gain.cancelScheduledValues(now);
            currentGain.gain.setValueAtTime(1.0, now);
          }
          if (this.gainNode) {
            const vol = (window.AndroidBridge) ? 0.0 : (this.isMuted ? 0.0 : this.volume);
            this.gainNode.gain.cancelScheduledValues(now);
            this.gainNode.gain.setValueAtTime(vol, now);
          }
        }
      }
    };

    document.addEventListener('visibilitychange', recoverBackgroundAudio);
    window.addEventListener('focus', recoverBackgroundAudio);
    window.addEventListener('pageshow', recoverBackgroundAudio);
  }

  setupAudioListeners(audioElement) {
    audioElement.addEventListener('timeupdate', () => {
      if (audioElement !== this.activeAudio) return;
      if (window.AndroidBridge) return;
      this.onTimeUpdate();
    });

    audioElement.addEventListener('ended', () => {
      if (audioElement !== this.activeAudio) return;
      this.onTrackEnded();
    });

    audioElement.addEventListener('play', () => {
      if (audioElement === this.activeAudio) {
        this.isPlaying = true;
        this.updatePlayPauseButton();
        this.saveSession(true);
        if (window.wakeLock) window.wakeLock.requestLock();
      }
    });

    audioElement.addEventListener('pause', () => {
      if (audioElement === this.activeAudio && !this.isCrossfading) {
        this.isPlaying = false;
        this.updatePlayPauseButton();
        this.saveSession(true);
      }
    });

    const handleDuration = () => {
      if (audioElement !== this.activeAudio) return;
      const dur = audioElement.duration;
      if (dur && !isNaN(dur) && isFinite(dur) && dur > 0) {
        if (this.currentTrack) {
          this.currentTrack.duration = Math.round(dur);
          this.currentTrack.duration_fmt = this.formatTime(dur);
        }
        const lblTotal = document.getElementById('time-total');
        if (lblTotal) lblTotal.innerText = this.formatTime(dur);
        const lblDuration = document.getElementById('time-duration');
        if (lblDuration) lblDuration.innerText = this.formatTime(dur);
        const lyrRemain = document.getElementById('lyrics-time-remaining');
        if (lyrRemain) lyrRemain.innerText = this.formatTime(dur);
      }
    };
    audioElement.addEventListener('loadedmetadata', handleDuration);
    audioElement.addEventListener('durationchange', handleDuration);

    audioElement.addEventListener('error', (e) => {
      if (audioElement !== this.activeAudio) return;
      if (window.AndroidBridge) {
        console.log("[Player] Ignored web audio error in APK mode (native player handles it)");
        return;
      }
      if (!audioElement.src || audioElement.error?.code === 20) return; // Ignore aborts during fast track switches

      console.warn("[Player] Stream error encountered:", audioElement.error);

      // Attempt single resilient reconnect for the track
      if (this.currentTrack && !this.retryAttempt) {
        this.retryAttempt = true;
        const savedTime = audioElement.currentTime || 0;
        console.log(`[Player] Auto-reconnecting stream for "${this.currentTrack.title}"...`);
        setTimeout(() => {
          if (!this.currentTrack) return;
          audioElement.src = `/api/stream/${this.currentTrack.id}?t=${Date.now()}`;
          audioElement.load();
          if (savedTime > 0) {
            try { audioElement.currentTime = savedTime; } catch (_) {}
          }
          audioElement.play().then(() => {
            this.retryAttempt = false;
            this.isPlaying = true;
            this.updatePlayPauseButton();
          }).catch(err => {
            console.warn("[Player] Reconnect failed:", err);
            this.retryAttempt = false;
            this.isPlaying = false;
            this.updatePlayPauseButton();
            window.toast.show(`Stream interrupted for "${this.currentTrack.title}". Click play to retry.`, "warning");
          });
        }, 1200);
        return;
      }

      this.isPlaying = false;
      this.updatePlayPauseButton();
      window.toast.show(`Could not play "${this.currentTrack ? this.currentTrack.title : 'track'}".`, "error");
    });
  }

  /**
   * Resolves a track object from ID or object, supporting both local and online tracks.
   */
  resolveTrack(trackIdOrObj) {
    if (!trackIdOrObj) return null;
    if (typeof trackIdOrObj === 'object' && trackIdOrObj.id) {
      window.onlineTracks = window.onlineTracks || {};
      window.onlineTracks[trackIdOrObj.id] = trackIdOrObj;
      return trackIdOrObj;
    }
    const tid = String(trackIdOrObj);
    if (window.library && window.library.tracks && window.library.tracks[tid]) {
      return window.library.tracks[tid];
    }
    if (window.onlineTracks && window.onlineTracks[tid]) {
      return window.onlineTracks[tid];
    }
    if (this.currentTrack && String(this.currentTrack.id) === tid) {
      return this.currentTrack;
    }
    return {
      id: tid,
      title: 'Online Stream',
      artist: 'YouTube Music',
      album: 'Stream',
      duration: 0,
      duration_fmt: '0:00',
      thumbnail: `https://i.ytimg.com/vi/${tid}/hqdefault.jpg`,
      is_online: true,
      path: ''
    };
  }

  /**
   * Starts playing a track by its ID or track object.
   */
  async playTrack(trackIdOrObj, forceNoCrossfade = true) {
    await this.initAudioContext();
    
    // Resume audio context if suspended (browser security)
    if (this.audioCtx && this.audioCtx.state === 'suspended') {
      try { await this.audioCtx.resume(); } catch (_) {}
    }

    const track = this.resolveTrack(trackIdOrObj);
    if (!track) return;
    const trackId = track.id;
    this._lastTrackChangeTime = Date.now();
    this.cancelOngoingCrossfade();
    this.preloadedNext = false;
    this.retryAttempt = false;

    // 1. Immediately stop any active or standby playback and purge both audio sources
    try {
      this.audioA.pause();
      this.audioB.pause();
      this.audioA.removeAttribute('src');
      this.audioB.removeAttribute('src');
      this.audioA.load();
      this.audioB.load();
      this.audioA.currentTime = 0;
      this.audioB.currentTime = 0;
    } catch (_) {}

    this.hasTriggeredAutoCrossfade = false;

    // Clear standby channel source so old stream never overlaps
    try {
      this.standbyAudio.removeAttribute('src');
      this.standbyAudio.load();
    } catch (_) {}

    // 2. Immediately register currentTrack and reset scrubber & UI to 0:00
    // 2. Immediately register currentTrack and reset scrubber & UI to 0:00 / track duration
    this.currentTrack = track;
    this.resetTimelineUI(track);
    this.updateNowPlayingInfo(track);
    if (window.mainApp && typeof window.mainApp.toggleNowPlayingPanel === 'function') {
      window.mainApp.toggleNowPlayingPanel(true);
    }

    // 3. Load and play new track stream
    this.activeAudio.src = `/api/stream/${track.id}`;
    this.activeAudio.playbackRate = this.playbackSpeed;
    this.activeAudio.load();
    
    // Reset channel gains
    const currentGainNode = this.activeAudio === this.audioA ? this.gainA : this.gainB;
    const standbyGainNode = this.activeAudio === this.audioA ? this.gainB : this.gainA;
    
    if (currentGainNode && this.audioCtx) currentGainNode.gain.setValueAtTime(1.0, this.audioCtx.currentTime);
    if (standbyGainNode && this.audioCtx) standbyGainNode.gain.setValueAtTime(0.0, this.audioCtx.currentTime);

    this.applyReplayGain(track);
    
    if (this.gainNode && this.audioCtx) {
      const vol = (window.AndroidBridge) ? 0.0 : (this.isMuted ? 0.0 : this.volume);
      this.gainNode.gain.setValueAtTime(vol, this.audioCtx.currentTime);
    }
    if (window.AndroidBridge) {
      this.activeAudio.muted = true;
      this.standbyAudio.muted = true;
    }

    this.activeAudio.play().then(() => {
      this.isPlaying = true;
      this.updatePlayPauseButton();
    }).catch(err => {
      if (err && err.name !== 'AbortError' && !err.message?.includes('aborted')) {
        console.warn("[Player] play() deferred by browser policy:", err);
      }
    });

    this.isPlaying = true;
    this.updatePlayPauseButton();
    this.onTrackChanged(track);
  }

  resetTimelineUI(track) {
    const lblCurrent = document.getElementById('time-current');
    const lblTotal = document.getElementById('time-total');
    const lblDuration = document.getElementById('time-duration');
    const lyrElapsed = document.getElementById('lyrics-time-elapsed');
    const lyrRemain = document.getElementById('lyrics-time-remaining');
    const timelineFill = document.getElementById('timeline-slider-fill');
    const timelineHandle = document.getElementById('timeline-slider-handle');
    const lyricsSeekBar = document.getElementById('lyrics-seek-bar');

    const durFmt = (track?.duration && track.duration > 0)
      ? (track.duration_fmt || this.formatTime(track.duration))
      : (track?.duration_fmt && track.duration_fmt !== '0:00' ? track.duration_fmt : "0:00");

    if (lblCurrent) lblCurrent.innerText = "0:00";
    if (lblTotal) lblTotal.innerText = durFmt;
    if (lblDuration) lblDuration.innerText = durFmt;
    if (lyrElapsed) lyrElapsed.innerText = "0:00";
    if (lyrRemain) lyrRemain.innerText = durFmt;

    if (timelineFill) timelineFill.style.width = "0%";
    if (timelineHandle) timelineHandle.style.left = "0%";
    if (lyricsSeekBar) lyricsSeekBar.value = 0;

    // Reset clock hands
    const handSec = document.getElementById('upnext-hand-second');
    const handMin = document.getElementById('upnext-hand-minute');
    const ring = document.getElementById('upnext-clock-ring');
    if (handSec) handSec.style.transform = 'rotate(0deg)';
    if (handMin) handMin.style.transform = 'rotate(0deg)';
    if (ring) ring.style.strokeDashoffset = '0';

    // Reset waveform
    if (window.waveform && typeof window.waveform.reset === 'function') {
      window.waveform.reset();
    }

    // Update lyrics and trigger proactive background prefetching
    if (window.lyrics) {
      window.lyrics.onTrackChanged(track);
    }
  }

  async togglePlay() {
    if (!this.currentTrack) return;
    
    await this.initAudioContext();

    if (this.isPlaying) {
      if (this.sweetFadesEnabled) {
        await this.rampGain(this.isMuted ? 0.0 : this.volume, 0.0, 0.2);
      }
      this.activeAudio.pause();
      this.isPlaying = false;
      this.updatePlayPauseButton();
      this.saveSession(true);
    } else {
      if (this.audioCtx.state === 'suspended') {
        await this.audioCtx.resume();
      }
      this.activeAudio.play();
      this.isPlaying = true;
      this.updatePlayPauseButton();
      this.saveSession(true);
      
      if (this.sweetFadesEnabled) {
        this.gainNode.gain.setValueAtTime(0.0, this.audioCtx.currentTime);
        await this.rampGain(0.0, this.isMuted ? 0.0 : this.volume, 0.2);
      } else {
        this.gainNode.gain.setValueAtTime(this.isMuted ? 0.0 : this.volume, this.audioCtx.currentTime);
      }
    }
  }

  async softPause() {
    if (this.isPlaying) {
      await this.togglePlay();
    }
  }

  async softResume() {
    if (!this.isPlaying) {
      await this.togglePlay();
    }
  }

  seekTo(seconds) {
    if (!this.currentTrack) return;
    if (isNaN(seconds) || !isFinite(seconds) || seconds < 0) seconds = 0;
    const dur = this.getDuration();
    if (dur > 0 && isFinite(dur)) {
      seconds = Math.min(seconds, dur);
    }
    
    this.lastSeekTimestamp = Date.now();
    this.lastSeekTargetSec = seconds;

    if (window.AndroidBridge && window.AndroidBridge.seekTo) {
      window.AndroidBridge.seekTo(Math.floor(seconds * 1000));
      if (this.activeAudio) {
        try { this.activeAudio.currentTime = seconds; } catch (_) {}
      }
      this.onTimeUpdate();
      this.saveSession(true);
      return;
    }
    
    try {
      if (this.activeAudio) this.activeAudio.currentTime = seconds;
    } catch (e) {
      console.warn("[Player] seekTo error:", e);
    }
    this.onTimeUpdate();
    this.saveSession(true);
  }

  seekRelative(secs) {
    if (!this.currentTrack) return;
    const target = this.activeAudio.currentTime + secs;
    this.seekTo(Math.max(0, Math.min(target, this.getDuration())));
  }

  setVolume(val) {
    // Standard volume capped at 1.0 (100% gain) to maintain original sound quality and prevent clipping
    this.volume = Math.max(0, Math.min(val, 1.0));
    localStorage.setItem('wavevault_volume', this.volume.toString());

    if (this.gainNode) {
      this.gainNode.gain.setValueAtTime(this.isMuted ? 0 : this.volume, this.audioCtx.currentTime);
    }

    // Update Slider UI
    const fill = document.getElementById('volume-slider-fill');
    const handle = document.getElementById('volume-slider-handle');
    if (fill && handle) {
      const pct = this.volume * 100;
      fill.style.width = `${pct}%`;
      handle.style.left = `${pct}%`;
    }

    this.updateVolumeIcon();
  }

  toggleMute() {
    this.isMuted = !this.isMuted;
    localStorage.setItem('wavevault_muted', JSON.stringify(this.isMuted));
    this.setVolume(this.volume);
  }

  setPlaybackSpeed(speed) {
    this.playbackSpeed = parseFloat(speed);
    localStorage.setItem('wavevault_playback_speed', this.playbackSpeed.toString());

    this.activeAudio.playbackRate = this.playbackSpeed;
    this.standbyAudio.playbackRate = this.playbackSpeed;

    const speedSelect = document.getElementById('playback-speed-select');
    if (speedSelect) speedSelect.value = speed;
  }

  applyReplayGain(track) {
    if (!this.audioCtx) return;
    
    // Default 0.0dB (no reduction) if replay gain disabled, missing, or invalid
    let rg = 0.0;
    if (this.replayGainEnabled && track && typeof track.replay_gain === 'number' && isFinite(track.replay_gain)) {
      rg = track.replay_gain;
    }
    const linear = Math.pow(10, rg / 20);
    const gainVal = (isFinite(linear) && !isNaN(linear)) ? Math.min(Math.max(0.0, linear), 1.0) : 1.0;

    const activeChannelGain = this.activeAudio === this.audioA ? this.gainA : this.gainB;
    if (activeChannelGain && activeChannelGain.gain && isFinite(this.audioCtx.currentTime)) {
      try {
        activeChannelGain.gain.setValueAtTime(gainVal, this.audioCtx.currentTime);
      } catch (_) {}
    }
  }

  /**
   * Gradually ramps gain values over time.
   */
  rampGain(from, to, duration) {
    if (!this.gainNode || !this.audioCtx) return Promise.resolve();
    
    this.gainNode.gain.setValueAtTime(from, this.audioCtx.currentTime);
    this.gainNode.gain.linearRampToValueAtTime(to, this.audioCtx.currentTime + duration);
    return new Promise(resolve => setTimeout(resolve, duration * 1000));
  }

  /* ----------------------------------------------------
     Spotify-style Crossfading (2 audio source swap)
     ---------------------------------------------------- */
  async crossfadeTo(nextTrackId) {
    if (this.isCrossfading) return;

    // Skip crossfade on Android - native MediaPlayer handles transitions
    if (window.AndroidBridge) {
      await this.playTrack(nextTrackId, true);
      return;
    }

    this.isCrossfading = true;

    const nextTrack = this.resolveTrack(nextTrackId);
    if (!nextTrack) {
      this.isCrossfading = false;
      return;
    }
    const trackId = nextTrack.id;
    
    // 1. Prepare standby audio
    this.standbyAudio.src = `/api/stream/${trackId}`;
    this.standbyAudio.playbackRate = this.playbackSpeed;
    
    // Ensure standby channel volume is 0
    const standbyGainNode = this.activeAudio === this.audioA ? this.gainB : this.gainA;
    const currentGainNode = this.activeAudio === this.audioA ? this.gainA : this.gainB;
    
    standbyGainNode.gain.setValueAtTime(0.0, this.audioCtx.currentTime);
    
    // Compute exact ReplayGains for both tracks (default to 0.0dB if disabled or invalid)
    const currentTrack = this.currentTrack;
    const currentRG = (this.replayGainEnabled && currentTrack && typeof currentTrack.replay_gain === 'number' && isFinite(currentTrack.replay_gain)) ? currentTrack.replay_gain : 0.0;
    const currentLinear = Math.pow(10, currentRG / 20);
    const currentTargetGain = (isFinite(currentLinear) && !isNaN(currentLinear)) ? Math.min(Math.max(0.0, currentLinear), 1.0) : 1.0;

    const nextRG = (this.replayGainEnabled && nextTrack && typeof nextTrack.replay_gain === 'number' && isFinite(nextTrack.replay_gain)) ? nextTrack.replay_gain : 0.0;
    const nextLinear = Math.pow(10, nextRG / 20);
    const targetGain = (isFinite(nextLinear) && !isNaN(nextLinear)) ? Math.min(Math.max(0.0, nextLinear), 1.0) : 1.0;

    // 2. Play standby track
    try {
      await this.standbyAudio.play();
    } catch (e) {
      if (e && e.name !== 'AbortError' && !e.message?.includes('aborted')) {
        console.warn("Standby play failed", e);
      }
    }

    // --- INSTANT UI SWAP ---
    // Swap references early so the UI tracks the new song immediately.
    const temp = this.activeAudio;
    this.activeAudio = this.standbyAudio;
    this.standbyAudio = temp; // standbyAudio is now the old track fading out

    this.currentTrack = nextTrack;
    this.resetTimelineUI(nextTrack);
    this.onTrackChanged(nextTrack);
    // 3. True Studio Equal-Power Crossfade (DSP audio thread automation)
    // Constant-power law: cos^2(theta) + sin^2(theta) = 1.0 (eliminates mid-crossfade volume dips)
    const isHidden = (typeof document !== 'undefined' && document.hidden);
    const duration = isHidden ? 0.6 : Math.max(1, this.crossfadeDuration || 5);
    this._crossfadeStartTime = Date.now();
    const numSamples = 256;
    const curveOut = new Float32Array(numSamples);
    const curveIn = new Float32Array(numSamples);

    for (let i = 0; i < numSamples; i++) {
      const p = i / (numSamples - 1);
      curveOut[i] = Math.cos(p * 0.5 * Math.PI) * currentTargetGain;
      curveIn[i] = Math.sin(p * 0.5 * Math.PI) * targetGain;
    }

    const now = this.audioCtx.currentTime;
    currentGainNode.gain.cancelScheduledValues(now);
    standbyGainNode.gain.cancelScheduledValues(now);
    currentGainNode.gain.setValueCurveAtTime(curveOut, now, duration);
    standbyGainNode.gain.setValueCurveAtTime(curveIn, now, duration);

    // Trigger visual cross-dissolve animation for cover art, metadata, and lyrics backdrop
    this.animateUICrossfade();

    // 4. Safely finalize fading track upon curve completion
    if (this._crossfadeTimer) clearTimeout(this._crossfadeTimer);
    const fadingAudio = this.standbyAudio;
    this._crossfadeTimer = setTimeout(() => {
      if (fadingAudio && fadingAudio !== this.activeAudio) {
        fadingAudio.pause();
      }
      this.isCrossfading = false;
      this._crossfadeTimer = null;
      this._crossfadeStartTime = 0;
      if (this.audioCtx) {
        const tNow = this.audioCtx.currentTime;
        standbyGainNode.gain.cancelScheduledValues(tNow);
        standbyGainNode.gain.setValueAtTime(targetGain, tNow);
      }
    }, duration * 1000);
  }

  cancelOngoingCrossfade() {
    if (this._crossfadeTimer) {
      clearTimeout(this._crossfadeTimer);
      this._crossfadeTimer = null;
    }
    this._crossfadeStartTime = 0;
    this.isCrossfading = false;
    if (this.audioCtx) {
      const now = this.audioCtx.currentTime;
      if (this.gainA) {
        this.gainA.gain.cancelScheduledValues(now);
        this.gainA.gain.setValueAtTime(this.activeAudio === this.audioA ? 1.0 : 0.0, now);
      }
      if (this.gainB) {
        this.gainB.gain.cancelScheduledValues(now);
        this.gainB.gain.setValueAtTime(this.activeAudio === this.audioB ? 1.0 : 0.0, now);
      }
    }
  }

  animateUICrossfade() {
    const art = document.getElementById('current-art');
    const title = document.getElementById('current-title');
    const artist = document.getElementById('current-artist');
    const lyricsArt = document.getElementById('lyrics-cover-art');
    
    [art, lyricsArt].forEach(el => {
      if (el) {
        el.classList.remove('crossfade-art-anim');
        void el.offsetWidth;
        el.classList.add('crossfade-art-anim');
      }
    });

    [title, artist].forEach(el => {
      if (el && el.parentElement) {
        el.parentElement.classList.remove('crossfade-meta-anim');
        void el.parentElement.offsetWidth;
        el.parentElement.classList.add('crossfade-meta-anim');
      }
    });
  }

  onNativeProgress(posMs, durMs) {
    if (!this.currentTrack || this.isUserSeeking) return;
    const posSec = posMs / 1000.0;

    // Guard against seek rubber-banding: ignore stale pre-seek ticks received immediately after seeking
    if (this.lastSeekTimestamp && (Date.now() - this.lastSeekTimestamp < 1200)) {
      if (Math.abs(posSec - (this.lastSeekTargetSec || 0)) > 2.0) {
        return;
      }
    }

    try {
      this.activeAudio.currentTime = posSec;
    } catch (_) {}
    this.onTimeUpdate();
  }

  onTimeUpdate() {
    if (!this.activeAudio) return;
    const curTime = Number.isFinite(this.activeAudio.currentTime) ? this.activeAudio.currentTime : 0;
    const duration = this.getDuration();
    
    // Update seeking layouts if user is not actively dragging
    const progressPercent = (duration > 0 && isFinite(duration)) ? Math.max(0, Math.min(1, curTime / duration)) : 0;
    
    if (!this.isUserSeeking) {
      const fill = document.getElementById('timeline-slider-fill');
      const handle = document.getElementById('timeline-slider-handle');
      if (fill && handle) {
        fill.style.width = `${progressPercent * 100}%`;
        handle.style.left = `${progressPercent * 100}%`;
      }

      // Update time indicators
      const lblCurrent = document.getElementById('time-current');
      if (lblCurrent) lblCurrent.innerText = this.formatTime(curTime);
    }

    // Keep duration display synced once stream duration is resolved
    if (duration > 0 && isFinite(duration)) {
      const durFormatted = this.formatTime(duration);
      const lblDuration = document.getElementById('time-duration');
      if (lblDuration && (lblDuration.innerText === '0:00' || lblDuration.innerText === '--:--')) {
        lblDuration.innerText = durFormatted;
      }
      const lblTotal = document.getElementById('time-total');
      if (lblTotal && (lblTotal.innerText === '0:00' || lblTotal.innerText === '--:--')) {
        lblTotal.innerText = durFormatted;
      }
      if (this.currentTrack && (!this.currentTrack.duration || this.currentTrack.duration <= 0)) {
        this.currentTrack.duration = Math.round(duration);
        this.currentTrack.duration_fmt = durFormatted;
      }
    }

    // Sync exact playhead with OS MediaSession / MPRIS
    if ('mediaSession' in navigator && 'setPositionState' in navigator.mediaSession && duration > 0 && isFinite(duration) && curTime <= duration) {
      try {
        navigator.mediaSession.setPositionState({
          duration: Math.max(1, duration),
          playbackRate: this.playbackSpeed || 1.0,
          position: Math.max(0, Math.min(curTime, duration))
        });
      } catch (_) {}
    }

    // Update Waveform progress
    if (window.waveformSeekbar && !this.isUserSeeking) {
      window.waveformSeekbar.updateProgress(progressPercent);
    }

    // Update Up Next Analogue Countdown Clock
    const ring = document.getElementById('upnext-clock-ring');
    const minHand = document.getElementById('upnext-hand-minute');
    const secHand = document.getElementById('upnext-hand-second');
    if (ring && minHand && secHand) {
      // Progress ring empties as song plays
      const circumference = 87.964;
      ring.style.strokeDashoffset = (circumference * progressPercent).toString();
      
      // Minute hand spins 1 full rotation per song
      minHand.style.transform = `rotate(${progressPercent * 360}deg)`;
      
      // Second hand spins 1 full rotation every 60 seconds
      secHand.style.transform = `rotate(${(curTime % 60) / 60 * 360}deg)`;
    }

    // Background AudioContext and crossfade recovery watchdog
    if (this.isPlaying && this.audioCtx) {
      if (this.audioCtx.state === 'suspended') {
        this.audioCtx.resume().catch(() => {});
      }
      if (this.isCrossfading && this._crossfadeStartTime) {
        const elapsedSec = (Date.now() - this._crossfadeStartTime) / 1000;
        if (elapsedSec > ((this.crossfadeDuration || 5) + 0.8)) {
          this.cancelOngoingCrossfade();
          if (this.standbyAudio && this.standbyAudio !== this.activeAudio) {
            this.standbyAudio.pause();
          }
        }
      }
      if (!this.isCrossfading) {
        const currentGain = (this.activeAudio === this.audioA) ? this.gainA : this.gainB;
        if (currentGain && currentGain.gain.value < 0.05) {
          const now = this.audioCtx.currentTime;
          currentGain.gain.cancelScheduledValues(now);
          currentGain.gain.setValueAtTime(1.0, now);
        }
      }
    }

    // Update active Lyrics scrolling lines
    if (window.lyrics) {
      window.lyrics.update(curTime);
    }

    // Gapless pre-loading triggers (30s before end of song)
    if (this.gaplessEnabled && duration > 0 && (duration - curTime) <= 30 && !this.preloadedNext) {
      this.preloadedNext = true;
      this.prebufferNextTrack();
    }

    // AUTO CROSSFADE TRIGGERS (approaching end of song)
    if (this.isPlaying && this.crossfadeEnabled && this.crossfadeDuration > 0 && !this.isCrossfading && !this.hasTriggeredAutoCrossfade && duration > 0) {
      const timeRemaining = duration - curTime;
      if (duration > (this.crossfadeDuration + 5) && timeRemaining <= this.crossfadeDuration) {
        this.hasTriggeredAutoCrossfade = true;
        if (window.playlists) {
          const nextTrack = window.playlists.nextTrack();
          if (nextTrack) {
            console.log(`[Player] Auto-crossfading to next track: ${nextTrack.title}`);
            this.crossfadeTo(nextTrack.id);
          }
        }
      }
    }

    this.saveSession(false);
  }

  saveSession(force = false) {
    const now = Date.now();
    if (!force && now - this.lastSessionCheckpoint < 5000) return;
    this.lastSessionCheckpoint = now;
    const trackId = this.currentTrack ? this.currentTrack.id : (localStorage.getItem('wavevault_last_track_id') || '');
    const session = {
      trackId: trackId,
      position: Number.isFinite(this.activeAudio?.currentTime) ? this.activeAudio.currentTime : 0,
      wasPlaying: this.isPlaying,
      repeatMode: window.playlists ? window.playlists.repeatMode : 'off',
      savedAt: now
    };
    if (trackId) {
      localStorage.setItem('wavevault_last_track_id', trackId);
    }
    localStorage.setItem('wavevault_last_position', session.position.toString());
    window.api.saveState('playback', session).catch(error =>
      console.warn('Could not save playback session.', error)
    );
  }

  prebufferNextTrack() {
    if (!window.playlists) return;
    const nextIdx = window.playlists.activeQueueIndex + 1;
    if (nextIdx < window.playlists.activeQueue.length) {
      const nextTrack = window.playlists.activeQueue[nextIdx];
      this.standbyAudio.src = `/api/stream/${nextTrack.id}`;
      this.standbyAudio.preload = 'auto';
      console.log(`[Gapless] Pre-buffered next track: ${nextTrack.title}`);
    }
  }

  onTrackEnded() {
    if (this.isCrossfading) return;
    
    // Guard against premature ended event triggered during track swap or load
    if (this._lastTrackChangeTime && (Date.now() - this._lastTrackChangeTime < 1500)) {
      return;
    }

    // Fire Sleep Timer checks if running
    if (window.sleepTimer) {
      if (window.sleepTimer.onTrackEnded()) return;
    }

    // Increment playcount statistics
    if (this.currentTrack && window.playlists) {
      window.playlists.incrementPlayCount(this.currentTrack.id);
    }

    // Advance to next song in queue
    this.next();
  }

  next() {
    const now = Date.now();
    if (this._lastManualNext && (now - this._lastManualNext < 500)) return;
    this._lastManualNext = now;

    if (!window.playlists) return;
    const track = window.playlists.nextTrack(true);
    if (track) {
      this.playTrack(track.id, true);
    } else {
      this.stopAll();
    }
  }

  prev() {
    const now = Date.now();
    if (this._lastManualPrev && (now - this._lastManualPrev < 500)) return;
    this._lastManualPrev = now;

    if (!window.playlists) return;
    const track = window.playlists.prevTrack(true);
    if (track) {
      this.playTrack(track.id, true);
    }
  }

  previous() {
    this.prev();
  }

  toggleShuffle() {
    if (window.playlists) {
      window.playlists.toggleShuffle();
    }
  }

  toggleRepeat() {
    if (window.playlists) {
      window.playlists.cycleRepeat();
    }
  }

  stopAll() {
    this.audioA.pause();
    this.audioB.pause();
    this.isPlaying = false;
    this.currentTrack = null;
    this.updatePlayPauseButton();
    this.updateNowPlayingInfo(null);
  }

  onTrackChanged(track) {
    this.isPlaying = true;
    this.hasTriggeredAutoCrossfade = false;
    this.updatePlayPauseButton();
    this.updateNowPlayingInfo(track);

    // Update active-playing class on all visible song rows across the DOM
    document.querySelectorAll('.song-row').forEach(row => {
      if (row.dataset.id === String(track.id)) {
        row.classList.add('active-playing');
      } else {
        row.classList.remove('active-playing');
      }
    });

    // Save states
    localStorage.setItem('wavevault_last_track_id', track.id);
    if (window.playlists) {
      localStorage.setItem('wavevault_queue_index', window.playlists.activeQueueIndex.toString());
    }
    this.saveSession(true);

    // Trigger theme dynamic color swaps
    try {
      if (window.themes?.onTrackChanged) {
        window.themes.onTrackChanged(track.id, track);
      }
    } catch (e) {
      console.warn("[Player] Themes onTrackChanged error:", e);
    }

    // Trigger waveform canvas loader
    try {
      if (window.waveformSeekbar?.loadTrackWaveform) {
        window.waveformSeekbar.loadTrackWaveform(track.id);
      }
    } catch (e) {
      console.warn("[Player] Waveform load error:", e);
    }

    // Ensure lyrics and its player view are updated
    try {
      if (window.lyrics?.onTrackChanged) {
        window.lyrics.onTrackChanged(track);
      }
    } catch (e) {
      console.warn("[Player] Lyrics onTrackChanged error:", e);
    }

    // Register OS Media Session bindings
    try {
      this.updateMediaSession(track);
    } catch (e) {
      console.warn("[Player] MediaSession update error:", e);
    }
  }

  getDuration() {
    if (this.activeAudio && !isNaN(this.activeAudio.duration) && isFinite(this.activeAudio.duration) && this.activeAudio.duration > 0) {
      return this.activeAudio.duration;
    }
    if (this.currentTrack && typeof this.currentTrack.duration === 'number' && isFinite(this.currentTrack.duration) && this.currentTrack.duration > 0) {
      return this.currentTrack.duration;
    }
    return 0;
  }

  updatePlayPauseButton() {
    const playIcon = document.getElementById('play-pause-icon');
    const playBtn = document.getElementById('btn-play-pause');

    document.body.classList.toggle('is-playing', !!this.isPlaying);

    if (playIcon) {
      if (this.isPlaying) {
        playIcon.setAttribute('data-lucide', 'pause');
        if (playBtn) playBtn.title = "Pause (Space)";
      } else {
        playIcon.setAttribute('data-lucide', 'play');
        if (playBtn) playBtn.title = "Play (Space)";
      }
      if (window.lucide) {
        window.lucide.createIcons({ nodeList: [playIcon] });
      }
    }

    if (window.lyrics?.syncPlayPauseButton) {
      window.lyrics.syncPlayPauseButton();
    }

    if ('mediaSession' in navigator && 'playbackState' in navigator.mediaSession) {
      navigator.mediaSession.playbackState = this.isPlaying ? 'playing' : 'paused';
    }
  }

  updateNowPlayingInfo(trackId) {
    const titleCellMini = document.getElementById('mini-player-title');
    const artistCellMini = document.getElementById('mini-player-artist');
    const artCellMini = document.getElementById('mini-player-art');

    const titleCellLarge = document.getElementById('nowplaying-track-title');
    const artistCellLarge = document.getElementById('nowplaying-track-artist');
    const artCellLarge = document.getElementById('nowplaying-image');
    const blurArtBg = document.getElementById('nowplaying-blur-art');

    const lblDuration = document.getElementById('time-duration');
    const badgeCodec = document.getElementById('nowplaying-codec');
    const lblBitrate = document.getElementById('nowplaying-bitrate');
    const lblSamplerate = document.getElementById('nowplaying-samplerate');
    const starsWidget = document.getElementById('nowplaying-stars-widget');

    const track = this.resolveTrack(trackId || this.currentTrack);

    if (!track) {
      // Show beautiful idle state
      if (titleCellMini) titleCellMini.innerText = "Not Playing";
      if (artistCellMini) artistCellMini.innerText = "Select a song";
      if (artCellMini) artCellMini.src = "/api/art/default";

      if (titleCellLarge) titleCellLarge.innerText = "Nothing Playing";
      if (artistCellLarge) artistCellLarge.innerText = "Pick a song from your library";
      if (artCellLarge) artCellLarge.src = "/api/art/default";
      if (blurArtBg) blurArtBg.style.backgroundImage = 'none';

      // Add idle class to the art wrapper for CSS-driven idle animation
      const artWrapper = document.getElementById('nowplaying-art-frame');
      if (artWrapper) artWrapper.classList.add('idle-state');

      // Hide live label and stats when idle
      const liveLabel = document.querySelector('.nowplaying-live-label');
      if (liveLabel) liveLabel.style.display = 'none';

      if (lblDuration) lblDuration.innerText = "0:00";
      if (badgeCodec) badgeCodec.innerText = "---";
      if (lblBitrate) lblBitrate.innerText = "-- kbps";
      if (lblSamplerate) lblSamplerate.innerText = "-- kHz";
      if (starsWidget) starsWidget.innerHTML = '';
      
      const upNextWidget = document.getElementById('nowplaying-upnext-widget');
      if (upNextWidget) {
        upNextWidget.style.opacity = '0';
        upNextWidget.style.transform = 'translateY(10px)';
        upNextWidget.style.pointerEvents = 'none';
      }
      return;
    }

    // Remove idle state when a track is playing
    const artWrapper = document.getElementById('nowplaying-art-frame');
    if (artWrapper) artWrapper.classList.remove('idle-state');

    // Show live label when playing
    const liveLabel = document.querySelector('.nowplaying-live-label');
    if (liveLabel) liveLabel.style.display = '';

    const artUrl = track.thumbnail || `/api/art/${track.id}?t=${Date.now()}`;

    // Fill Mini bar UI
    if (titleCellMini) titleCellMini.innerText = track.title;
    if (artistCellMini) artistCellMini.innerText = track.artist;
    if (artCellMini) artCellMini.src = artUrl;

    // Fill Right Sidebar UI
    if (titleCellLarge) titleCellLarge.innerText = track.title;
    if (artistCellLarge) artistCellLarge.innerText = track.artist;
    if (artCellLarge) artCellLarge.src = artUrl;
    if (blurArtBg) blurArtBg.style.backgroundImage = `url(${artUrl})`;

    if (lblDuration) lblDuration.innerText = track.duration_fmt || "0:00";
    if (badgeCodec) badgeCodec.innerText = track.codec || "---";
    if (lblBitrate) {
      if (track.bitrate) {
        const mbps = (track.bitrate / 1000).toFixed(1);
        lblBitrate.innerText = track.bitrate >= 1000 ? `${mbps} mbps` : `${track.bitrate} kbps (${mbps} mbps)`;
      } else {
        lblBitrate.innerText = "-- mbps";
      }
    }
    if (lblSamplerate) lblSamplerate.innerText = track.sample_rate ? `${(track.sample_rate / 1000).toFixed(1)} kHz` : "-- kHz";

    // --- Update Up Next Widget ---
    this.updateUpNextWidget();

    // Like button state
    this.updateLikeButton(track.id);

    const actualTrackId = track?.id ? String(track.id) : (trackId && typeof trackId !== 'object' ? String(trackId) : '');

    // Toggle active song highlight class in song-row lists across DOM
    document.querySelectorAll('.song-row').forEach(row => {
      row.classList.toggle('active-playing', String(row.dataset.id) === actualTrackId);
    });

    // Wait for the current view to finish rendering, then map the playing
    // track to that view's exact row and center it in the playlist table.
    requestAnimationFrame(() => requestAnimationFrame(() => this.syncPlayingRowToCurrentView(actualTrackId)));
  }

  syncPlayingRowToCurrentView(trackId) {
    if (!trackId) return;
    const tid = String(trackId);
    const currentView = window.mainApp?.currentView;
    if (currentView === 'songs' || currentView === 'favorites') {
      window.library?.scrollToTrack?.(tid);
      return;
    }

    const contentArea = document.getElementById('content-area');
    if (!contentArea) return;
    const row = [...contentArea.querySelectorAll('.song-row')]
      .find(candidate => String(candidate.dataset.id) === tid);
    if (!row) return; // The playing track is not part of the view the user chose.

    row.classList.add('active-playing');

    const scrollParent = this.findScrollParent(row, contentArea);
    if (scrollParent) {
      const rowRect = row.getBoundingClientRect();
      const parentRect = scrollParent.getBoundingClientRect();
      const targetTop = Math.max(
        0,
        scrollParent.scrollTop + rowRect.top - parentRect.top - (parentRect.height - rowRect.height) / 2
      );
      if (Math.abs(scrollParent.scrollTop - targetTop) > 4) {
        scrollParent.scrollTo({ top: targetTop, behavior: 'smooth' });
      }
    } else {
      row.scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'nearest' });
    }

    row.classList.remove('jump-pulse');
    void row.offsetWidth;
    row.classList.add('jump-pulse');
  }

  findScrollParent(element, fallback) {
    let parent = element.parentElement;
    while (parent && parent !== fallback) {
      const style = window.getComputedStyle(parent);
      if (/(auto|scroll)/.test(style.overflowY) && parent.scrollHeight > parent.clientHeight) {
        return parent;
      }
      parent = parent.parentElement;
    }
    return fallback.scrollHeight > fallback.clientHeight ? fallback : null;
  }

  updateVolumeIcon() {
    const icon = document.getElementById('volume-icon');
    if (!icon) return;

    let iconName = 'volume-2';
    if (this.isMuted || this.volume === 0) {
      iconName = 'volume-x';
    } else if (this.volume < 0.3) {
      iconName = 'volume';
    } else if (this.volume < 0.7) {
      iconName = 'volume-1';
    }

    icon.setAttribute('data-lucide', iconName);
    if (window.lucide) {
      window.lucide.createIcons({ nodeList: [icon] });
    }
  }

  updateMediaSession(track) {
    if (!('mediaSession' in navigator) || !track) return;

    let artUrl = track.thumbnail || (track.id ? `/api/art/${track.id}` : '/static/img/cover_placeholder.png');
    try {
      artUrl = new URL(artUrl, window.location.origin).href;
    } catch (_) {}

    navigator.mediaSession.metadata = new MediaMetadata({
      title: track.title || 'Unknown Title',
      artist: track.artist || 'AquaMusic',
      album: track.album || 'AquaMusic',
      artwork: [
        { src: artUrl, sizes: '256x256', type: 'image/jpeg' },
        { src: artUrl, sizes: '512x512', type: 'image/jpeg' }
      ]
    });

    if ('playbackState' in navigator.mediaSession) {
      navigator.mediaSession.playbackState = this.isPlaying ? 'playing' : 'paused';
    }

    navigator.mediaSession.setActionHandler('play', () => this.softResume());
    navigator.mediaSession.setActionHandler('pause', () => this.softPause());
    navigator.mediaSession.setActionHandler('previoustrack', () => this.prev());
    navigator.mediaSession.setActionHandler('nexttrack', () => this.next());
    navigator.mediaSession.setActionHandler('seekto', (details) => {
      if (details.fastSeek && 'fastSeek' in this.activeAudio) {
        this.activeAudio.fastSeek(details.seekTime);
      } else {
        this.seekTo(details.seekTime);
      }
    });
  }

  formatTime(secs) {
    if (isNaN(secs)) return "0:00";
    const minutes = Math.floor(secs / 60);
    const seconds = Math.floor(secs % 60);
    return `${minutes}:${seconds.toString().padStart(2, '0')}`;
  }

  triggerPulse(el) {
    if (!el) return;
    el.classList.remove('pulse-active');
    void el.offsetWidth;
    el.classList.add('pulse-active');
    setTimeout(() => el.classList.remove('pulse-active'), 400);
  }

  updateLikeButton(trackId) {
    if (!trackId && this.currentTrack) trackId = this.currentTrack.id;
    if (!trackId) return;

    const isLiked = window.ratings && window.ratings.getRating(trackId) >= 4;
    const btnMain = document.getElementById('btn-like-track');
    const btnLyrics = document.getElementById('lyrics-btn-like');

    [btnMain, btnLyrics].filter(Boolean).forEach(btn => {
      btn.classList.toggle('liked', isLiked);
      btn.classList.toggle('active', isLiked);
      btn.title = isLiked ? 'Unlike this track' : 'Like this track';
      btn.style.color = isLiked ? 'var(--accent)' : '';

      const svg = btn.querySelector('svg');
      if (svg) {
        svg.style.fill = isLiked ? 'var(--accent)' : 'none';
        svg.style.stroke = isLiked ? 'var(--accent)' : 'currentColor';
      }

      const icon = btn.querySelector('i');
      if (icon) {
        icon.setAttribute('data-lucide', 'heart');
        if (window.lucide) window.lucide.createIcons({ nodeList: [icon] });
        const newSvg = btn.querySelector('svg');
        if (newSvg) {
          newSvg.style.fill = isLiked ? 'var(--accent)' : 'none';
          newSvg.style.stroke = isLiked ? 'var(--accent)' : 'currentColor';
        }
      }
    });
  }

  toggleLike() {
    if (!this.currentTrack || !window.ratings) return;
    const trackId = this.currentTrack.id;
    const currentRating = window.ratings.getRating(trackId);
    const isLiked = currentRating >= 4;
    const nextLiked = !isLiked;

    // 1. Instant Synchronous Optimistic UI Update (0ms latency)
    const btnMain = document.getElementById('btn-like-track');
    const btnLyrics = document.getElementById('lyrics-btn-like');
    [btnMain, btnLyrics].filter(Boolean).forEach(btn => {
      btn.classList.toggle('liked', nextLiked);
      btn.classList.toggle('active', nextLiked);
      btn.title = nextLiked ? 'Unlike this track' : 'Like this track';
      btn.style.color = nextLiked ? 'var(--accent)' : '';
      const svg = btn.querySelector('svg');
      if (svg) {
        svg.style.fill = nextLiked ? 'var(--accent)' : 'none';
        svg.style.stroke = nextLiked ? 'var(--accent)' : 'currentColor';
      }
    });

    this.triggerPulse(btnMain);
    this.triggerPulse(btnLyrics);

    if (nextLiked) {
      // Heart pop animation overlay on cover art in both views
      const heartAnim = document.getElementById('heart-anim-overlay');
      if (heartAnim) {
        heartAnim.classList.add('animate');
        setTimeout(() => heartAnim.classList.remove('animate'), 700);
      }
      const lyricsHeartAnim = document.getElementById('lyrics-heart-anim-overlay');
      if (lyricsHeartAnim) {
        lyricsHeartAnim.classList.add('animate');
        setTimeout(() => lyricsHeartAnim.classList.remove('animate'), 700);
      }
    }

    // 2. Persist state in background
    if (nextLiked) {
      window.ratings.setRating(trackId, 5, true);
    } else {
      window.ratings.setRating(trackId, 0, true);
    }

    // Refresh star widget
    const starsWidget = document.getElementById('nowplaying-stars-widget');
    if (starsWidget) window.ratings.render(starsWidget, trackId, true);
  }
  updateUpNextWidget() {
    const upNextWidget = document.getElementById('nowplaying-upnext-widget');
    if (upNextWidget && window.playlists) {
      const nextTrack = window.playlists.peekNextTrack();
      if (nextTrack) {
        // If we want a fresh animation every time it updates:
        upNextWidget.style.opacity = '0';
        upNextWidget.style.transform = 'translateY(10px)';
        upNextWidget.style.pointerEvents = 'none';

        setTimeout(() => {
          document.getElementById('upnext-art-thumb').src = `/api/art/${nextTrack.id}`;
          document.getElementById('upnext-track-title').innerText = nextTrack.title;
          document.getElementById('upnext-track-artist').innerText = nextTrack.artist;
          
          // Animate in
          upNextWidget.style.opacity = '1';
          upNextWidget.style.transform = 'translateY(0)';
          upNextWidget.style.pointerEvents = 'auto';
        }, 150);
        
        // Ensure click handler is set once
        if (!upNextWidget.dataset.bound) {
          upNextWidget.dataset.bound = 'true';
          upNextWidget.addEventListener('click', () => {
            this.next();
          });
        }
      } else {
        upNextWidget.style.opacity = '0';
        upNextWidget.style.transform = 'translateY(10px)';
        upNextWidget.style.pointerEvents = 'none';
      }
    }
  }
}

window.player = new AquaMusicPlayer();
