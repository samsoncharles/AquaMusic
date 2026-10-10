// AquaMusic Theme Manager - Modern Dynamic Living Aurora System
class ThemeManager {
  constructor() {
    this.theme = 'dark-violet';
    this.dynamicThemeEnabled = false;
    this.previousStaticTheme = 'dark-violet';
    this.d2Style = localStorage.getItem('wavevault_d2_style') || 'aurora';
    this.currentPalette = null;
    this.faviconAnimator = null;
  }

  init() {
    // Load from localStorage or system preference
    let savedTheme = localStorage.getItem('wavevault_theme');
    if (savedTheme === 'dynamic2') savedTheme = 'dynamic';

    if (savedTheme) {
      this.setTheme(savedTheme);
    } else {
      if (window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches) {
        this.setTheme('nord');
      } else {
        this.setTheme('dark-violet');
      }
    }
    this.bindThemeToggle();
    this.bindSettingsToggle();

    // Start continuous boot-spiral animated favicon
    this.updateFavicon(this.theme);
  }

  getThemeColors(themeName) {
    if (themeName === 'nord') {
      return {
        bg: '#2e3440',
        surface: '#3b4252',
        accent: '#88c0d0',
        accentGlow: 'rgba(136, 192, 208, 0.45)',
        accentDim: 'rgba(136, 192, 208, 0.22)',
        bar: '#eceff4'
      };
    } else if (themeName === 'light-pure') {
      return {
        bg: '#e2e8f0',
        surface: '#ffffff',
        accent: '#7c6af7',
        accentGlow: 'rgba(124, 106, 247, 0.45)',
        accentDim: 'rgba(124, 106, 247, 0.22)',
        bar: '#1e293b'
      };
    } else if (themeName === 'midnight-blue') {
      return {
        bg: '#080b10',
        surface: '#0f172a',
        accent: '#00d2ff',
        accentGlow: 'rgba(0, 210, 255, 0.45)',
        accentDim: 'rgba(0, 210, 255, 0.22)',
        bar: '#f8fafc'
      };
    } else if (themeName === 'carbon') {
      return {
        bg: '#000000',
        surface: '#18181b',
        accent: '#ffffff',
        accentGlow: 'rgba(255, 255, 255, 0.45)',
        accentDim: 'rgba(255, 255, 255, 0.20)',
        bar: '#f4f4f5'
      };
    } else if (themeName === 'dynamic' || themeName === 'dynamic2') {
      const c1 = this.currentPalette?.color1 || { r: 56, g: 189, b: 248 };
      const c2 = this.currentPalette?.color2 || { r: 129, g: 140, b: 248 };
      return {
        bg: '#080c14',
        surface: `rgba(${Math.round(c1.r * 0.25)}, ${Math.round(c1.g * 0.25)}, ${Math.round(c1.b * 0.25)}, 0.9)`,
        accent: `rgb(${c1.r}, ${c1.g}, ${c1.b})`,
        accentGlow: `rgba(${c2.r}, ${c2.g}, ${c2.b}, 0.55)`,
        accentDim: `rgba(${c1.r}, ${c1.g}, ${c1.b}, 0.22)`,
        bar: '#ffffff'
      };
    } else {
      // Default dark-violet
      return {
        bg: '#12111a',
        surface: '#1c1929',
        accent: '#8b5cf6',
        accentGlow: 'rgba(139, 92, 246, 0.45)',
        accentDim: 'rgba(139, 92, 246, 0.22)',
        bar: '#f8fafc'
      };
    }
  }

  updateFavicon(themeName) {
    if (!this.faviconAnimator) {
      this.faviconAnimator = new FaviconAnimator(this);
      this.faviconAnimator.start();
    }
    // Immediately render current frame to apply color changes instantly
    this.faviconAnimator.renderFrame();
  }

  bindThemeToggle() {
    const btn = document.getElementById('btn-theme-toggle');
    if (!btn) return;

    const themes = ['dark-violet', 'midnight-blue', 'carbon', 'nord', 'light-pure', 'dynamic'];

    this._updateThemeIcon(btn, this.theme);

    btn.addEventListener('click', () => {
      let idx = themes.indexOf(this.theme);
      if (idx === -1) idx = 0;
      idx = (idx + 1) % themes.length;
      this.setTheme(themes[idx]);
      this._updateThemeIcon(btn, themes[idx]);
    });
  }

  bindSettingsToggle() {
    const toggle = document.getElementById('setting-dynamic-toggle') || document.getElementById('setting-dynamic2-toggle');
    if (toggle) {
      toggle.checked = (this.theme === 'dynamic');
      toggle.addEventListener('change', () => {
        if (toggle.checked) {
          this.setTheme('dynamic');
        } else {
          this.setTheme(this.previousStaticTheme || 'dark-violet');
        }
      });
    }

    const styleSelect = document.getElementById('setting-dynamic-style') || document.getElementById('setting-dynamic2-style');
    if (styleSelect) {
      styleSelect.value = this.d2Style;
      styleSelect.addEventListener('change', () => {
        this.d2Style = styleSelect.value;
        localStorage.setItem('wavevault_d2_style', this.d2Style);
        document.documentElement.setAttribute('data-d2-style', this.d2Style);
        if (this.dynamicThemeEnabled && window.player?.currentTrack) {
          this.applyDynamicColor(window.player.currentTrack);
        }
      });
    }
  }

  _updateThemeIcon(btn, themeName) {
    if (!btn) return;
    let iconName = 'moon';
    if (themeName === 'light-pure') iconName = 'sun';
    else if (themeName === 'dynamic' || themeName === 'dynamic2') iconName = 'palette';
    else if (themeName === 'nord') iconName = 'cloud-snow';
    else if (themeName === 'carbon') iconName = 'zap';
    else if (themeName === 'dark-violet') iconName = 'disc';

    btn.innerHTML = `<i data-lucide="${iconName}"></i>`;
    if (window.lucide) window.lucide.createIcons({ container: btn });
  }

  cleanDynamicStyles() {
    const props = [
      '--bg-base', '--bg-surface', '--bg-surface-2', '--bg-surface-3',
      '--bg-overlay', '--bg-player', '--border', '--border-strong',
      '--accent', '--accent-2', '--accent-3', '--accent-grad',
      '--accent-dim', '--accent-glow', '--accent-text',
      '--d2-accent-rgb', '--d2-accent2-rgb', '--d2-accent3-rgb', '--d2-surface-rgb',
      '--text-primary', '--text-secondary', '--text-muted'
    ];
    props.forEach(p => document.documentElement.style.removeProperty(p));
    document.documentElement.removeAttribute('data-d2-style');

    const panel = document.getElementById('dynamic-options-panel') || document.getElementById('dynamic2-options-panel');
    if (panel) panel.style.display = 'none';
  }

  /**
   * Applies selected theme.
   * @param {string} themeName - Theme option name.
   */
  setTheme(themeName) {
    this.cleanDynamicStyles();

    if (themeName === 'dynamic' || themeName === 'dynamic2') {
      this.dynamicThemeEnabled = true;
      this.theme = 'dynamic';
      document.documentElement.setAttribute('data-theme', 'dynamic');
      document.documentElement.setAttribute('data-d2-style', this.d2Style || 'aurora');
      
      const panel = document.getElementById('dynamic-options-panel') || document.getElementById('dynamic2-options-panel');
      if (panel) panel.style.display = 'flex';

      if (window.player && window.player.currentTrack) {
        this.applyDynamicColor(window.player.currentTrack);
      }
    } else {
      this.dynamicThemeEnabled = false;
      this.theme = themeName;
      this.previousStaticTheme = themeName;
      document.documentElement.setAttribute('data-theme', themeName);
    }

    // Sync toggle switch in settings
    const toggle = document.getElementById('setting-dynamic-toggle') || document.getElementById('setting-dynamic2-toggle');
    if (toggle) {
      toggle.checked = (this.theme === 'dynamic');
    }

    // Sync theme picker cards in settings modal
    const themePicker = document.getElementById('setting-theme-picker');
    if (themePicker) {
      const cards = themePicker.querySelectorAll('.theme-card');
      cards.forEach(card => {
        card.classList.toggle('active', card.dataset.themeVal === this.theme || (card.dataset.themeVal === 'dynamic' && this.theme === 'dynamic2'));
      });
    }

    // Sync topbar button icon
    const btn = document.getElementById('btn-theme-toggle');
    if (btn) {
      this._updateThemeIcon(btn, this.theme);
    }

    this.updateFavicon(this.theme);
    localStorage.setItem('wavevault_theme', this.theme);

    if (window.lyrics && window.lyrics.syncControlStates) {
      window.lyrics.syncControlStates();
    }
  }

  rgbToHsl(r, g, b) {
    r /= 255; g /= 255; b /= 255;
    const max = Math.max(r, g, b), min = Math.min(r, g, b);
    let h, s, l = (max + min) / 2;
    if (max === min) {
      h = s = 0;
    } else {
      const d = max - min;
      s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
      switch (max) {
        case r: h = (g - b) / d + (g < b ? 6 : 0); break;
        case g: h = (b - r) / d + 2; break;
        case b: h = (r - g) / d + 4; break;
      }
      h /= 6;
    }
    return [h, s, l];
  }

  hslToRgb(h, s, l) {
    let r, g, b;
    if (s === 0) {
      r = g = b = l;
    } else {
      const hue2rgb = (p, q, t) => {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1/6) return p + (q - p) * 6 * t;
        if (t < 1/2) return q;
        if (t < 2/3) return p + (q - p) * (2/3 - t) * 6;
        return p;
      };
      const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
      const p = 2 * l - q;
      r = hue2rgb(p, q, h + 1/3);
      g = hue2rgb(p, q, h);
      b = hue2rgb(p, q, h - 1/3);
    }
    return [Math.round(r * 255), Math.round(g * 255), Math.round(b * 255)];
  }

  /**
   * Extracts a 3-color palette (Primary, Harmonic, Highlight) from album art.
   */
  extractPaletteFromImage(imageUrl) {
    return new Promise((resolve) => {
      if (!imageUrl) return resolve(null);
      let settled = false;
      const timer = setTimeout(() => {
        if (!settled) {
          settled = true;
          resolve(null);
        }
      }, 1400);

      const img = new Image();
      img.crossOrigin = 'Anonymous';
      img.onload = () => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        try {
          const canvas = document.createElement('canvas');
          canvas.width = 48;
          canvas.height = 48;
          const ctx = canvas.getContext('2d', { willReadFrequently: true });
          ctx.drawImage(img, 0, 0, 48, 48);
          const data = ctx.getImageData(0, 0, 48, 48).data;

          // Bucket pixels into 12 hue ranges (30 degrees each)
          const bins = Array.from({ length: 12 }, () => ({
            rSum: 0, gSum: 0, bSum: 0, count: 0, totalWeight: 0, maxSat: 0
          }));

          for (let i = 0; i < data.length; i += 4) {
            const r = data[i], g = data[i+1], b = data[i+2], a = data[i+3];
            if (a < 128) continue;
            const [h, s, l] = this.rgbToHsl(r, g, b);
            if (s < 0.16 || l < 0.10 || l > 0.92) continue;

            const binIdx = Math.floor(((h * 360) % 360) / 30);
            const weight = (s * s) * (1 - Math.abs(l - 0.5) * 1.5) + 0.1;
            const bin = bins[binIdx];
            bin.rSum += r * weight;
            bin.gSum += g * weight;
            bin.bSum += b * weight;
            bin.totalWeight += weight;
            bin.count++;
            if (s > bin.maxSat) bin.maxSat = s;
          }

          const validBins = bins
            .filter(b => b.count >= 4)
            .sort((a, b) => (b.totalWeight * b.maxSat) - (a.totalWeight * a.maxSat));

          let color1, color2, color3;

          if (validBins.length > 0) {
            const b1 = validBins[0];
            color1 = {
              r: Math.round(b1.rSum / b1.totalWeight),
              g: Math.round(b1.gSum / b1.totalWeight),
              b: Math.round(b1.bSum / b1.totalWeight)
            };
          }

          if (validBins.length > 1) {
            const b2 = validBins[1];
            color2 = {
              r: Math.round(b2.rSum / b2.totalWeight),
              g: Math.round(b2.gSum / b2.totalWeight),
              b: Math.round(b2.bSum / b2.totalWeight)
            };
          }

          if (validBins.length > 2) {
            const b3 = validBins[2];
            color3 = {
              r: Math.round(b3.rSum / b3.totalWeight),
              g: Math.round(b3.gSum / b3.totalWeight),
              b: Math.round(b3.bSum / b3.totalWeight)
            };
          }

          // Smart artistic harmonics fallback for monochromatic/duotone artwork
          if (!color1) {
            color1 = { r: 56, g: 189, b: 248 };
          }
          if (!color2) {
            const [h, s, l] = this.rgbToHsl(color1.r, color1.g, color1.b);
            const [r2, g2, b2] = this.hslToRgb((h + 0.12) % 1, Math.min(1, s + 0.15), Math.max(0.45, l));
            color2 = { r: r2, g: g2, b: b2 };
          }
          if (!color3) {
            const [h, s, l] = this.rgbToHsl(color1.r, color1.g, color1.b);
            const [r3, g3, b3] = this.hslToRgb((h + 0.45) % 1, Math.min(1, s + 0.2), Math.min(0.85, l + 0.15));
            color3 = { r: r3, g: g3, b: b3 };
          }

          resolve({ color1, color2, color3 });
        } catch (_) {
          resolve(null);
        }
      };
      img.onerror = () => {
        if (!settled) {
          settled = true;
          clearTimeout(timer);
          resolve(null);
        }
      };
      img.src = imageUrl;
    });
  }

  /**
   * Dynamic: Living multi-color ambient aurora mesh and frosted glassmorphism.
   */
  async applyDynamicColor(track) {
    if (!this.dynamicThemeEnabled || !track) return;

    let palette = null;
    let artUrl = track.thumbnail;
    if ((!navigator.onLine && artUrl && artUrl.startsWith('http')) || !artUrl) {
      artUrl = `/api/art/${track.id}`;
    }

    // 1. Multi-color sampling directly from thumbnail/art
    try {
      palette = await this.extractPaletteFromImage(artUrl);
    } catch (_) {}

    // 2. Fallback to backend dominant color if client extraction fails
    if (!palette || !palette.color1) {
      try {
        const data = await window.api.getDominantColor(track.id);
        if (data && typeof data.r === 'number') {
          const c1 = { r: data.r, g: data.g, b: data.b };
          const [h, s, l] = this.rgbToHsl(c1.r, c1.g, c1.b);
          const [r2, g2, b2] = this.hslToRgb((h + 0.15) % 1, Math.min(1, s + 0.15), Math.max(0.5, l));
          const [r3, g3, b3] = this.hslToRgb((h + 0.45) % 1, Math.min(1, s + 0.2), Math.min(0.85, l + 0.15));
          palette = {
            color1: c1,
            color2: { r: r2, g: g2, b: b2 },
            color3: { r: r3, g: g3, b: b3 }
          };
        }
      } catch (_) {}
    }

    if (!palette || !palette.color1) {
      palette = {
        color1: { r: 56, g: 189, b: 248 },
        color2: { r: 129, g: 140, b: 248 },
        color3: { r: 236, g: 72, b: 153 }
      };
    }

    this.currentPalette = palette;
    const { color1: c1 } = palette;

    const [h1_raw, s1_raw, l1_raw] = this.rgbToHsl(c1.r, c1.g, c1.b);
    
    // Clamp saturation (55% to 82%) and lightness (45% to 62%) so accent is always vibrant, contrast-safe, and non-muddy
    const s1 = Math.max(0.55, Math.min(0.82, s1_raw));
    const l1 = Math.max(0.45, Math.min(0.62, l1_raw));
    const h1 = h1_raw;
    const [c1_r, c1_g, c1_b] = this.hslToRgb(h1, s1, l1);

    // Harmonious Analogous Water Caustic Accent (+22 deg) for fluid aquatic refraction
    const h2 = (h1 + 0.06) % 1.0;
    const [c2_r, c2_g, c2_b] = this.hslToRgb(h2, Math.max(0.50, s1 * 0.9), Math.min(0.70, l1 + 0.08));

    // Harmonious Deep Caustic Accent (-18 deg) for subtle depth without color clash
    const h3 = (h1 - 0.05 + 1.0) % 1.0;
    const [c3_r, c3_g, c3_b] = this.hslToRgb(h3, Math.max(0.45, s1 * 0.8), Math.max(0.40, l1 - 0.05));

    const H1_deg = Math.round(h1 * 360);

    const rootStyle = document.documentElement.style;

    // Set RGB triplets for transparent borders & glass shadows
    rootStyle.setProperty('--d2-accent-rgb', `${c1_r}, ${c1_g}, ${c1_b}`);
    rootStyle.setProperty('--d2-accent2-rgb', `${c2_r}, ${c2_g}, ${c2_b}`);
    rootStyle.setProperty('--d2-accent3-rgb', `${c3_r}, ${c3_g}, ${c3_b}`);
    rootStyle.setProperty('--d2-surface-rgb', `10, 16, 28`);

    // Glasswater Color swatches & gradients
    rootStyle.setProperty('--accent', `rgb(${c1_r}, ${c1_g}, ${c1_b})`);
    rootStyle.setProperty('--accent-2', `rgb(${c2_r}, ${c2_g}, ${c2_b})`);
    rootStyle.setProperty('--accent-3', `rgb(${c3_r}, ${c3_g}, ${c3_b})`);
    rootStyle.setProperty('--accent-grad', `linear-gradient(135deg, rgb(${c1_r}, ${c1_g}, ${c1_b}) 0%, rgb(${c2_r}, ${c2_g}, ${c2_b}) 100%)`);

    rootStyle.setProperty('--accent-dim', `rgba(${c1_r}, ${c1_g}, ${c1_b}, 0.16)`);
    rootStyle.setProperty('--accent-glow', `rgba(${c1_r}, ${c1_g}, ${c1_b}, 0.38)`);
    rootStyle.setProperty('--accent-text', `hsl(${H1_deg}, 85%, 88%)`);

    // Glasswater Translucent Liquid Glass System Surfaces
    rootStyle.setProperty('--bg-base', '#060911');
    rootStyle.setProperty('--bg-surface', 'rgba(10, 16, 28, 0.72)');
    rootStyle.setProperty('--bg-surface-2', 'rgba(16, 24, 40, 0.62)');
    rootStyle.setProperty('--bg-surface-3', 'rgba(24, 34, 56, 0.70)');
    rootStyle.setProperty('--bg-overlay', 'rgba(6, 9, 17, 0.90)');
    rootStyle.setProperty('--bg-player', 'rgba(10, 16, 28, 0.82)');

    rootStyle.setProperty('--border', 'rgba(255, 255, 255, 0.08)');
    rootStyle.setProperty('--border-strong', 'rgba(255, 255, 255, 0.16)');

    // Guaranteed High-Contrast Typography
    rootStyle.setProperty('--text-primary', '#ffffff');
    rootStyle.setProperty('--text-secondary', 'rgba(235, 243, 255, 0.72)');
    rootStyle.setProperty('--text-muted', 'rgba(180, 202, 230, 0.50)');

    // Update live aquatic caustic backdrop orbs smoothly
    const blob1 = document.getElementById('aurora-blob-1');
    const blob2 = document.getElementById('aurora-blob-2');
    const blob3 = document.getElementById('aurora-blob-3');
    if (blob1) blob1.style.background = `radial-gradient(circle, rgba(${c1_r}, ${c1_g}, ${c1_b}, 0.38) 0%, transparent 68%)`;
    if (blob2) blob2.style.background = `radial-gradient(circle, rgba(${c2_r}, ${c2_g}, ${c2_b}, 0.30) 0%, transparent 68%)`;
    if (blob3) blob3.style.background = `radial-gradient(circle, rgba(${c3_r}, ${c3_g}, ${c3_b}, 0.22) 0%, transparent 68%)`;

    // Update palette preview swatches in settings modal
    const sw1 = document.getElementById('d2-swatch-1');
    const sw2 = document.getElementById('d2-swatch-2');
    const sw3 = document.getElementById('d2-swatch-3');
    if (sw1) {
      sw1.style.background = `rgb(${c1_r}, ${c1_g}, ${c1_b})`;
      sw1.style.boxShadow = `0 0 10px rgba(${c1_r}, ${c1_g}, ${c1_b}, 0.6)`;
    }
    if (sw2) {
      sw2.style.background = `rgb(${c2_r}, ${c2_g}, ${c2_b})`;
      sw2.style.boxShadow = `0 0 8px rgba(${c2_r}, ${c2_g}, ${c2_b}, 0.4)`;
    }
    if (sw3) {
      sw3.style.background = `rgb(${c3_r}, ${c3_g}, ${c3_b})`;
      sw3.style.boxShadow = `0 0 8px rgba(${c3_r}, ${c3_g}, ${c3_b}, 0.4)`;
    }

    if (window.waveformSeekbar) {
      window.waveformSeekbar.redraw();
    }
    if (window.lyrics && window.lyrics.syncControlStates) {
      window.lyrics.syncControlStates();
    }
    this.updateFavicon('dynamic');
  }

  /**
   * Invoked by player when track changes.
   * @param {string} trackId 
   * @param {object} [track]
   */
  onTrackChanged(trackId, track) {
    if (this.dynamicThemeEnabled) {
      this.applyDynamicColor(track || window.player?.currentTrack || { id: trackId });
    }
  }
}

// ── Favicon Animator (Boot Spiral Animation & Live Theme Adaptation) ─────────
class FaviconAnimator {
  constructor(themeManager) {
    this.themeManager = themeManager;
    this.canvas = document.createElement('canvas');
    this.canvas.width = 64;
    this.canvas.height = 64;
    this.ctx = this.canvas.getContext('2d');
    this.angle = 0;
    this.lastFrameTime = 0;
    this.fps = 18; // Smooth 18 FPS (~55ms interval)
    this.frameInterval = 1000 / this.fps;
    this.animId = null;
    this.linkEl = null;
    this.isPageVisible = true;
    this.setupLink();
    this.bindVisibility();
  }

  setupLink() {
    const icons = document.querySelectorAll("link[rel*='icon']");
    if (icons && icons.length > 0) {
      this.linkEl = icons[0];
      for (let i = 1; i < icons.length; i++) {
        icons[i].parentNode?.removeChild(icons[i]);
      }
    } else {
      this.linkEl = document.createElement('link');
      this.linkEl.rel = 'icon';
      document.head.appendChild(this.linkEl);
    }
  }

  bindVisibility() {
    document.addEventListener('visibilitychange', () => {
      this.isPageVisible = !document.hidden;
      if (this.isPageVisible && !this.animId) {
        this.start();
      }
    });
  }

  start() {
    if (this.animId) return;
    const loop = (timestamp) => {
      this.animId = requestAnimationFrame(loop);
      // Reduce frame rate to 3 FPS when tab is hidden to save power
      const interval = this.isPageVisible ? this.frameInterval : 350;
      if (timestamp - this.lastFrameTime >= interval) {
        this.lastFrameTime = timestamp;
        this.renderFrame();
      }
    };
    this.animId = requestAnimationFrame(loop);
  }

  stop() {
    if (this.animId) {
      cancelAnimationFrame(this.animId);
      this.animId = null;
    }
  }

  drawRoundRect(ctx, x, y, w, h, r) {
    if (ctx.roundRect) {
      ctx.beginPath();
      ctx.roundRect(x, y, w, h, r);
      ctx.fill();
    } else {
      ctx.beginPath();
      ctx.moveTo(x + r, y);
      ctx.lineTo(x + w - r, y);
      ctx.arcTo(x + w, y, x + w, y + r, r);
      ctx.lineTo(x + w, y + h - r);
      ctx.arcTo(x + w, y + h, x + w - r, y + h, r);
      ctx.lineTo(x + r, y + h);
      ctx.arcTo(x, y + h, x, y + h - r, r);
      ctx.lineTo(x, y + r);
      ctx.arcTo(x, y, x + r, y, r);
      ctx.closePath();
      ctx.fill();
    }
  }

  renderFrame() {
    const ctx = this.ctx;
    if (!ctx) return;
    const colors = this.themeManager.getThemeColors(this.themeManager.theme);
    const width = 64;
    const height = 64;
    const cx = 32;
    const cy = 32;

    ctx.clearRect(0, 0, width, height);

    // 1. Background rounded card matching theme
    ctx.fillStyle = colors.bg;
    this.drawRoundRect(ctx, 0, 0, width, height, 14);

    // Advance rotation angle (animating fill time as boot spiral)
    this.angle = (this.angle + 0.11) % (Math.PI * 2);

    // 2. Secondary outer counter-rotating orbital ring (matching boot loading screen)
    ctx.save();
    ctx.beginPath();
    ctx.arc(cx, cy, 27, -this.angle * 0.7, -this.angle * 0.7 + Math.PI * 0.85);
    ctx.strokeStyle = colors.accentGlow;
    ctx.lineWidth = 1.6;
    ctx.lineCap = 'round';
    ctx.stroke();
    ctx.restore();

    // 3. Primary animated spiral sweep ring with gradient tail (matching boot loader)
    ctx.save();
    if (ctx.createConicGradient) {
      const grad = ctx.createConicGradient(this.angle, cx, cy);
      grad.addColorStop(0.0, 'transparent');
      grad.addColorStop(0.25, colors.accentDim);
      grad.addColorStop(0.80, colors.accent);
      grad.addColorStop(1.0, '#ffffff');
      ctx.strokeStyle = grad;
    } else {
      ctx.strokeStyle = colors.accent;
    }
    ctx.lineWidth = 3.6;
    ctx.lineCap = 'round';
    ctx.beginPath();
    ctx.arc(cx, cy, 22.5, this.angle, this.angle + Math.PI * 1.55);
    ctx.stroke();
    ctx.restore();

    // 4. Center badge disc
    ctx.fillStyle = colors.surface;
    ctx.beginPath();
    ctx.arc(cx, cy, 14.5, 0, Math.PI * 2);
    ctx.fill();
    ctx.strokeStyle = colors.accentDim;
    ctx.lineWidth = 1;
    ctx.stroke();

    // 5. Sound wave equalizer bars (pulse dynamically with theme color)
    const isPlaying = window.player && window.player.isPlaying;
    const t = performance.now() * 0.005;
    const barMulti = isPlaying ? 1.0 : 0.45;
    const heights = [
      Math.max(4, 7 + Math.sin(t * 3.1) * 3 * barMulti),
      Math.max(6, 12 + Math.sin(t * 4.2) * 5 * barMulti),
      Math.max(8, 16 + Math.sin(t * 5.0) * 6 * barMulti),
      Math.max(5, 11 + Math.cos(t * 3.8) * 4 * barMulti),
      Math.max(4, 7 + Math.cos(t * 4.5) * 3 * barMulti)
    ];

    const xs = [24, 28, 32, 36, 40];
    ctx.lineWidth = 2.4;
    ctx.lineCap = 'round';

    for (let i = 0; i < 5; i++) {
      const x = xs[i];
      const h = heights[i];
      ctx.strokeStyle = (i === 2) ? colors.accent : colors.bar;
      ctx.beginPath();
      ctx.moveTo(x, cy - h / 2);
      ctx.lineTo(x, cy + h / 2);
      ctx.stroke();
    }

    // Center vinyl core bead
    ctx.fillStyle = colors.accent;
    ctx.beginPath();
    ctx.arc(cx, cy, 2.2, 0, Math.PI * 2);
    ctx.fill();

    if (this.linkEl) {
      this.linkEl.type = 'image/png';
      this.linkEl.href = this.canvas.toDataURL('image/png');
    }
  }
}

window.themes = new ThemeManager();
