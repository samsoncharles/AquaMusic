// AquaMusic Lock Screen Extension for GNOME Shell 46-51
// Native 'unlock-dialog' Architecture:
// - Universal Multi-Player Support (AquaMusic API, Spotify, VLC, Chrome, Firefox, etc.)
// - Full-Screen Dynamic Album Art Backdrop (liquid frosted blur, updates on song transition)
// - Mode 1: Clean Floating Player mounted directly into GNOME's native UnlockDialogClock
//          (Swipes up/away naturally with native SwipeTracker, 0 interference with login prompt)
// - Mode 2: Custom Floating Auth Screen:
//          * 90x90 Glowing AquaMusic Badge (Avatar)
//          * Crisp White User Full Name
//          * Sleek Rounded Liquid Glass Password Pill
//          * Docked Current Playing Song Pill with Art, Metadata & Controls
//          * NO primitive square modal cards
// - Inactivity Bypass: 100% native GNOME Shell when no music is playing.
import Clutter from 'gi://Clutter';
import St from 'gi://St';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import GdkPixbuf from 'gi://GdkPixbuf';
import Shell from 'gi://Shell';
import Soup from 'gi://Soup';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import { Extension } from 'resource:///org/gnome/shell/extensions/extension.js';

function unpackVariant(val) {
    if (val === null || val === undefined) return val;
    if (typeof val === 'object' && typeof val.deepUnpack === 'function') {
        return unpackVariant(val.deepUnpack());
    }
    return val;
}

export default class AquaMusicLockScreenExtension extends Extension {
    enable() {
        this._httpSession = new Soup.Session();
        this._notifSettings = null;
        this._origShowInLock = true;

        this._mode1Card = null;
        this._miniCardContainer = null;
        this._customAvatar = null;
        this._backdropActor = null;
        this._backdropTint = null;

        this._mode1ProgressTrack = null;
        this._mode1ProgressFill = null;
        this._mode2ProgressTrack = null;
        this._mode2ProgressFill = null;

        this._pollTimerId = null;
        this._progressTimerId = null;
        this._playerProxy = null;
        this._dbusProxy = null;
        this._dbusSignalId = null;
        this._propChangedId = null;
        this._activeBusName = null;

        this._isUIActive = false;
        this._lockedWithMusic = false;
        this._shieldSignalId = null;
        this._status = 'Stopped';
        this._position = 0;
        this._duration = 0;
        this._trackId = '';
        this._currentTitle = '';
        this._currentArtist = '';
        this._currentArtPath = null;
        this._loopStatus = 'None';
        this._currentThemeColor = { hex: '#38bdf8', r: 56, g: 189, b: 248 };

        // 1. Connect to screenShield locked events
        if (Main.screenShield) {
            this._shieldSignalId = Main.screenShield.connect('locked-changed', () => this._onLockedChanged());
            // If already locked when extension enables:
            if (Main.screenShield.locked && this._status === 'Playing') {
                this._lockedWithMusic = true;
            }
        }

        // 2. Setup DBus MPRIS Watcher
        this._setupDBusWatcher();

        // 3. Start Polling Loop (polls AquaMusic state & MPRIS)
        this._startPolling();

        // 4. Initial sync
        this._syncPlaybackState();
    }

    disable() {
        if (this._shieldSignalId && Main.screenShield) {
            try { Main.screenShield.disconnect(this._shieldSignalId); } catch (_) {}
            this._shieldSignalId = null;
        }

        this._stopPolling();
        this._cleanupDBus();

        if (this._isUIActive) {
            this._deactivateLockscreenUI();
        }

        this._httpSession = null;
    }

    _onLockedChanged() {
        if (!Main.screenShield) return;
        const isLocked = Main.screenShield.locked;
        if (isLocked) {
            // Screen just locked: if any track is loaded, keep lockedWithMusic active!
            if (this._status === 'Playing' || this._status === 'Paused' || this._currentTitle || this._trackId) {
                this._lockedWithMusic = true;
            }
        } else {
            // Screen unlocked (user logged in): reset locked session flag
            this._lockedWithMusic = false;
            if (this._isUIActive && this._status !== 'Playing') {
                this._deactivateLockscreenUI();
            }
        }
        this._syncPlaybackState();
    }

    _getDialog() {
        return Main.screenShield?._dialog || null;
    }

    _hasActiveMusic() {
        const hasTrack = Boolean(this._currentTitle || this._trackId);
        // While screen is locked, if we locked with music or player is active, NEVER dismiss when paused!
        if (Main.screenShield?.locked) {
            if (this._lockedWithMusic || this._isUIActive) {
                return hasTrack;
            }
            if (this._status === 'Playing' || this._status === 'Paused') {
                return hasTrack;
            }
        }
        // When not locked:
        if (this._status === 'Playing') return hasTrack;
        if (this._isUIActive && this._status === 'Paused') return hasTrack;
        return false;
    }

    _activateLockscreenUI() {
        const dialog = this._getDialog();
        if (this._isUIActive || !dialog) return;
        this._isUIActive = true;

        // 1. Suppress notifications if app.py is active
        this._setupNotificationsSuppression(dialog);

        // 2. Make dialog transparent
        this._setupDialogStyles(dialog);

        // 3. Mount Dynamic Liquid Glass Background Backdrop
        this._updateBackdropActor(dialog);

        // 4. Mount Mode 1 inside dialog._clock so GNOME Shell's native swipeTracker swipes it away!
        this._mountMode1(dialog);

        // 5. Setup Mode 2 (Custom floating password screen with avatar, name, glass entry & song pill)
        this._setupMode2(dialog);

        // 6. Apply dynamic colors
        if (this._currentThemeColor) {
            const { hex, r, g, b } = this._currentThemeColor;
            this._applyDynamicColor(hex, r, g, b);
        }
    }

    _deactivateLockscreenUI() {
        if (!this._isUIActive) return;
        this._isUIActive = false;

        const dialog = this._getDialog();

        // 1. Remove backdrop
        this._cleanupBackdropActor();

        // 2. Restore native clock and unmount Mode 1
        this._unmountMode1(dialog);

        // 3. Restore Mode 2 prompt
        this._cleanupMode2(dialog);

        // 4. Restore notifications
        this._restoreNotificationsSuppression(dialog);

        // 5. Restore dialog styles
        this._restoreDialogStyles(dialog);
    }

    _isActorAlive(actor) {
        if (!actor) return false;
        if (actor._aquaDestroyed) return false;
        try {
            if (typeof actor.is_finalized === 'function' && actor.is_finalized()) return false;
            return Boolean(typeof actor.get_parent === 'function');
        } catch (_) {
            return false;
        }
    }

    _getLogoPath() {
        const localLogo = this.path ? (this.path + '/aquamusic.png') : null;
        if (localLogo && GLib.file_test(localLogo, GLib.FileTest.EXISTS)) return localLogo;
        const fallbackLogo = '/home/samson/mahakama/music/ctf/aquamusic.png';
        if (GLib.file_test(fallbackLogo, GLib.FileTest.EXISTS)) return fallbackLogo;
        return null;
    }

    _isAppActive() {
        try {
            const [res, out] = GLib.spawn_command_line_sync('pgrep -f app.py');
            if (res && out) {
                const pids = new TextDecoder().decode(out).trim();
                return pids.length > 0;
            }
        } catch (_) {}
        return false;
    }

    // =========================================================================
    // Dynamic Liquid Glass Album Art Backdrop
    // =========================================================================
    _updateBackdropActor(dialog) {
        dialog = dialog || this._getDialog();
        if (!dialog) return;

        if (!this._backdropActor) {
            const primary = Main.layoutManager.primaryMonitor;
            this._backdropActor = new St.Widget({
                x: primary.x,
                y: primary.y,
                width: primary.width,
                height: primary.height,
                reactive: false,
            });

            this._backdropTint = new St.Widget({
                x: 0,
                y: 0,
                width: primary.width,
                height: primary.height,
                reactive: false,
                style: 'background-color: rgba(10, 16, 30, 0.40);',
            });
            this._backdropActor.add_child(this._backdropTint);

            try {
                const blur = new Shell.BlurEffect({ name: 'aquamusic-wall-blur' });
                blur.set({
                    brightness: 0.65,
                    radius: 45,
                });
                this._backdropActor.add_effect(blur);
            } catch (_) {}

            if (dialog._backgroundGroup) {
                dialog.insert_child_above(this._backdropActor, dialog._backgroundGroup);
            } else if (dialog._stack) {
                dialog.insert_child_below(this._backdropActor, dialog._stack);
            } else {
                dialog.add_child(this._backdropActor);
            }
        }

        if (this._currentArtPath && GLib.file_test(this._currentArtPath, GLib.FileTest.EXISTS)) {
            this._backdropActor.set_style(`
                background-image: url("${this._currentArtPath}");
                background-size: cover;
                background-position: center;
            `);
            this._backdropActor.show();
        } else {
            this._backdropActor.hide();
        }
    }

    _cleanupBackdropActor() {
        if (this._backdropActor) {
            try {
                const parent = this._backdropActor.get_parent();
                if (parent) parent.remove_child(this._backdropActor);
                this._backdropActor.destroy();
            } catch (_) {}
            this._backdropActor = null;
            this._backdropTint = null;
        }
    }

    // =========================================================================
    // Notifications Suppression
    // =========================================================================
    _setupNotificationsSuppression(dialog) {
        try {
            if (this._isAppActive()) {
                this._notifSettings = new Gio.Settings({ schema_id: 'org.gnome.desktop.notifications' });
                this._origShowInLock = this._notifSettings.get_boolean('show-in-lock-screen');
                this._notifSettings.set_boolean('show-in-lock-screen', false);

                if (dialog?._notificationsBox) {
                    dialog._notificationsBox.hide();
                }
            }
        } catch (_) {}
    }

    _restoreNotificationsSuppression(dialog) {
        try {
            if (this._notifSettings) {
                this._notifSettings.set_boolean('show-in-lock-screen', this._origShowInLock);
                this._notifSettings = null;
            }
            if (dialog?._notificationsBox) {
                dialog._notificationsBox.show();
            }
        } catch (_) {}
    }

    // =========================================================================
    // Dialog Transparent Background Styles
    // =========================================================================
    _setupDialogStyles(dialog) {
        try {
            if (dialog) {
                dialog.set_style('background-color: transparent !important; background: transparent !important;');
            }
            if (Main.screenShield._lockDialogGroup) {
                Main.screenShield._lockDialogGroup.set_style('background-color: transparent !important; background: transparent !important;');
            }
        } catch (_) {}
    }

    _restoreDialogStyles(dialog) {
        try {
            if (dialog) {
                dialog.set_style('');
            }
            if (Main.screenShield._lockDialogGroup) {
                Main.screenShield._lockDialogGroup.set_style('');
            }
        } catch (_) {}
    }

    // =========================================================================
    // MODE 1: Idle Screen Player
    // Top:    Song thumbnail (200x200 cover art)
    // Below:  Song title & artist
    // Bottom: Floating controller pill (Repeat, Prev, Play/Pause, Next)
    //
    // MOUNTED INSIDE dialog._clock:
    // This allows GNOME Shell's native SwipeTracker and _setTransitionProgress to
    // animate, slide UP, and fade out Mode 1 naturally with zero occlusion of the
    // login prompt!
    // =========================================================================
    _mountMode1(dialog) {
        dialog = dialog || this._getDialog();
        if (!dialog?._clock) return;

        // Hide native clock labels while music is active
        if (dialog._clock._time) dialog._clock._time.hide();
        if (dialog._clock._date) dialog._clock._date.hide();
        if (dialog._clock._hint) dialog._clock._hint.hide();

        const { hex, r, g, b } = this._currentThemeColor;

        // Outer Frosted Glass Card (reactive: false so empty clicks propagate to clickGesture -> password prompt)
        this._mode1Card = new St.BoxLayout({
            vertical: true,
            x_align: Clutter.ActorAlign.CENTER,
            y_align: Clutter.ActorAlign.CENTER,
            reactive: false,
            style: `
                background-color: rgba(15, 23, 42, 0.48);
                border: 1px solid rgba(255, 255, 255, 0.18);
                border-radius: 32px;
                padding: 26px 36px;
                box-shadow: 0 24px 60px rgba(0, 0, 0, 0.50), 0 0 30px rgba(${r}, ${g}, ${b}, 0.20);
            `,
        });

        // Clutter Background Blur Effect for authentic liquid glass
        try {
            const blur = new Shell.BlurEffect({ name: 'aquamusic-mode1-blur' });
            blur.set({
                brightness: 0.85,
                radius: 36,
                mode: Shell.BlurMode.BACKGROUND,
            });
            this._mode1Card.add_effect(blur);
        } catch (_) {}

        // 1. Center Section: 200x200 Song Thumbnail (Cover art)
        this._largeArtBtn = new St.Button({
            reactive: true,
            can_focus: true,
            x_align: Clutter.ActorAlign.CENTER,
            style: `
                width: 200px;
                height: 200px;
                border-radius: 24px;
                border: 1.5px solid rgba(255, 255, 255, 0.32);
                background-color: rgba(255, 255, 255, 0.08);
                ${this._currentArtPath ? `background-image: url("${this._currentArtPath}");` : ''}
                background-size: cover;
                background-position: center;
                box-shadow: 0 18px 45px rgba(0, 0, 0, 0.60), 0 0 30px rgba(${r}, ${g}, ${b}, 0.25);
            `,
        });

        this._largeArtIcon = new St.Icon({
            icon_name: 'audio-x-generic-symbolic',
            icon_size: 54,
            style: 'color: rgba(255, 255, 255, 0.35); margin: 73px;',
        });
        if (!this._currentArtPath) {
            this._largeArtBtn.set_child(this._largeArtIcon);
        }
        this._mode1Card.add_child(this._largeArtBtn);

        // 2. Track Title & Artist (Directly below thumbnail)
        this._trackTitleLabel = new St.Label({
            text: this._currentTitle || 'AquaMusic Player',
            x_align: Clutter.ActorAlign.CENTER,
            style: `
                font-weight: 700;
                font-size: 16px;
                color: #ffffff;
                text-shadow: 0 2px 4px rgba(0, 0, 0, 0.70);
                margin-top: 14px;
            `,
        });
        this._mode1Card.add_child(this._trackTitleLabel);

        this._trackArtistLabel = new St.Label({
            text: this._currentArtist || 'Ready to play',
            x_align: Clutter.ActorAlign.CENTER,
            style: `
                font-weight: 400;
                font-size: 12px;
                color: rgba(255, 255, 255, 0.80);
                margin-top: 2px;
                margin-bottom: 12px;
                text-shadow: 0 1px 3px rgba(0, 0, 0, 0.60);
            `,
        });
        this._mode1Card.add_child(this._trackArtistLabel);

        // Mode 1: Interactive Ultra-Thin Song Progress Line (300px x 3px with 16px hit target)
        this._mode1ProgressHitBox = new St.Bin({
            reactive: true,
            can_focus: true,
            track_hover: true,
            width: 300,
            height: 16,
            x_align: Clutter.ActorAlign.CENTER,
            y_align: Clutter.ActorAlign.CENTER,
            style: 'margin-top: 4px; margin-bottom: 14px;',
        });
        this._mode1ProgressTrack = new St.Widget({
            width: 300,
            height: 3,
            y_align: Clutter.ActorAlign.CENTER,
            style: 'background-color: rgba(255, 255, 255, 0.16); border-radius: 2px; width: 300px; height: 3px;',
        });
        this._mode1ProgressFill = new St.Widget({
            width: 0,
            height: 3,
            style: `background-color: ${hex}; border-radius: 2px; box-shadow: 0 0 10px rgba(${r}, ${g}, ${b}, 0.75);`,
        });
        this._mode1ProgressTrack.add_child(this._mode1ProgressFill);
        this._mode1ProgressHitBox.set_child(this._mode1ProgressTrack);
        this._mode1Card.add_child(this._mode1ProgressHitBox);
        this._attachScrubHandler(this._mode1ProgressHitBox, 300, this._mode1ProgressFill);

        // 3. Controller Row: [Repeat] [|<<] [Play/Pause] [>>|]
        this._controllerBar = new St.BoxLayout({
            vertical: false,
            x_align: Clutter.ActorAlign.CENTER,
            y_align: Clutter.ActorAlign.CENTER,
            reactive: true,
            style: `
                background-color: rgba(255, 255, 255, 0.09);
                border: 1px solid rgba(${r}, ${g}, ${b}, 0.30);
                border-radius: 24px;
                padding: 10px 20px;
                box-shadow: 0 14px 35px rgba(0, 0, 0, 0.35), 0 0 20px rgba(${r}, ${g}, ${b}, 0.18);
            `,
        });

        // Repeat Toggle Button with standard symbolic icon + web-app style '1' indicator badge
        const isNone = this._loopStatus === 'None';
        const isTrack = this._loopStatus === 'Track';
        this._repeatBox = new St.BoxLayout({
            vertical: false,
            y_align: Clutter.ActorAlign.CENTER,
        });

        this._repeatIcon = new St.Icon({
            icon_name: 'media-playlist-repeat-symbolic',
            icon_size: 17,
        });
        this._repeatBox.add_child(this._repeatIcon);

        this._repeatBadge = new St.Label({
            text: '1',
            style: 'font-size: 11px; font-weight: 800; margin-left: 2px;',
            y_align: Clutter.ActorAlign.CENTER,
        });
        if (!isTrack) this._repeatBadge.hide();
        this._repeatBox.add_child(this._repeatBadge);

        this._repeatBtn = new St.Button({
            child: this._repeatBox,
            reactive: true,
            can_focus: true,
            margin_right: 14,
            style: isNone ? `
                background-color: rgba(255, 255, 255, 0.12);
                border: 1px solid rgba(255, 255, 255, 0.22);
                border-radius: 20px;
                padding: 7px 11px;
                color: #ffffff;
            ` : `
                background-color: ${hex};
                border: 1px solid ${hex};
                border-radius: 20px;
                padding: 7px 11px;
                color: #0b1120;
                box-shadow: 0 2px 10px rgba(0, 0, 0, 0.35);
            `,
        });
        this._repeatBtn.opacity = isNone ? 140 : 255;
        this._repeatBtn.connect('clicked', () => this._toggleRepeat());
        this._controllerBar.add_child(this._repeatBtn);

        // Prev Button
        this._prevBtn = new St.Button({
            child: new St.Icon({ icon_name: 'media-skip-backward-symbolic', icon_size: 18 }),
            reactive: true,
            can_focus: true,
            style: `
                background-color: rgba(255, 255, 255, 0.12);
                border: 1px solid rgba(255, 255, 255, 0.22);
                border-radius: 20px;
                padding: 8px 14px;
                color: #ffffff;
            `,
        });
        this._prevBtn.connect('clicked', () => this._previous());
        this._controllerBar.add_child(this._prevBtn);

        // Play/Pause Button
        const isPlaying = this._status === 'Playing';
        this._playIcon = new St.Icon({
            icon_name: isPlaying ? 'media-playback-pause-symbolic' : 'media-playback-start-symbolic',
            icon_size: 22,
        });
        this._playBtn = new St.Button({
            child: this._playIcon,
            reactive: true,
            can_focus: true,
            margin_left: 18,
            margin_right: 18,
            style: `
                background-color: ${hex};
                border: none;
                border-radius: 24px;
                padding: 10px 18px;
                color: #0b1120;
                box-shadow: 0 6px 20px rgba(${r}, ${g}, ${b}, 0.60);
            `,
        });
        this._playBtn.connect('clicked', () => this._playPause());
        this._controllerBar.add_child(this._playBtn);

        // Next Button
        this._nextBtn = new St.Button({
            child: new St.Icon({ icon_name: 'media-skip-forward-symbolic', icon_size: 18 }),
            reactive: true,
            can_focus: true,
            style: `
                background-color: rgba(255, 255, 255, 0.12);
                border: 1px solid rgba(255, 255, 255, 0.22);
                border-radius: 20px;
                padding: 8px 14px;
                color: #ffffff;
            `,
        });
        this._nextBtn.connect('clicked', () => this._next());
        this._controllerBar.add_child(this._nextBtn);

        this._mode1Card.add_child(this._controllerBar);

        // Add Mode 1 Card directly into dialog._clock!
        dialog._clock.add_child(this._mode1Card);
    }

    _unmountMode1(dialog) {
        dialog = dialog || this._getDialog();
        if (dialog?._clock) {
            if (this._mode1Card && this._isActorAlive(this._mode1Card) && this._mode1Card.get_parent() === dialog._clock) {
                try {
                    dialog._clock.remove_child(this._mode1Card);
                    this._mode1Card.destroy();
                } catch (_) {}
            }
            if (dialog._clock._time) dialog._clock._time.show();
            if (dialog._clock._date) dialog._clock._date.show();
            if (dialog._clock._hint) dialog._clock._hint.show();
        }
        this._mode1Card = null;
        this._mode1ProgressHitBox = null;
        this._mode1ProgressTrack = null;
        this._mode1ProgressFill = null;
        this._repeatBtn = null;
        this._repeatBadge = null;
        this._repeatIcon = null;
        this._prevBtn = null;
        this._playBtn = null;
        this._playIcon = null;
        this._nextBtn = null;
        this._controllerBar = null;
        this._trackTitleLabel = null;
        this._trackArtistLabel = null;
        this._largeArtBtn = null;
        this._largeArtBox = null;
    }

    // =========================================================================
    // Player Control Dispatcher (HTTP Bridge + MPRIS DBus Dual-Dispatch)
    // =========================================================================
    _sendCommand(action, extraData = {}) {
        if (!this._httpSession) return;
        try {
            const msg = Soup.Message.new('POST', 'http://127.0.0.1:5000/api/player/command');
            const payload = Object.assign({ action: action }, extraData);
            const body = JSON.stringify(payload);
            msg.set_request_body_from_bytes('application/json', new GLib.Bytes(new TextEncoder().encode(body)));
            this._httpSession.send_and_read_async(msg, GLib.PRIORITY_DEFAULT, null, () => {});
        } catch (_) {}
    }

    _seek(seconds) {
        if (seconds === undefined || isNaN(seconds)) return;
        const targetSec = Math.max(0, Math.min(this._duration || 0, seconds));

        // 1. Dispatch via MPRIS if connected (instant & direct)
        if (this._playerProxy) {
            try {
                const trackPath = (this._trackId && this._trackId.startsWith('/'))
                    ? this._trackId
                    : '/org/mpris/MediaPlayer2/CurrentTrack';
                const microsec = Math.round(targetSec * 1000000);
                this._playerProxy.call(
                    'SetPosition',
                    new GLib.Variant('(ox)', [trackPath, BigInt(microsec)]),
                    Gio.DBusCallFlags.NONE,
                    -1,
                    null,
                    null
                );
                return;
            } catch (_) {}
        }

        // 2. Fallback to Web App via HTTP Command Bridge
        this._sendCommand('seek', { position: targetSec });
    }

    _attachScrubHandler(hitBox, totalWidth, fillActor) {
        let isDragging = false;

        const performSeek = (event) => {
            if (!this._duration || this._duration <= 0) return;
            const [stageX] = event.get_coords();
            let clickX = 0;
            try {
                const [ok, x] = hitBox.transform_stage_point(stageX, 0);
                if (ok) {
                    clickX = x;
                } else {
                    const [boxX] = hitBox.get_transformed_position();
                    clickX = stageX - boxX;
                }
            } catch (_) {
                try {
                    const [boxX] = hitBox.get_transformed_position();
                    clickX = stageX - boxX;
                } catch (__) {}
            }

            const clampedX = Math.max(0, Math.min(totalWidth, clickX));
            const frac = totalWidth > 0 ? (clampedX / totalWidth) : 0;
            const targetSec = frac * this._duration;

            // Optimistic visual update
            if (fillActor && this._isActorAlive(fillActor)) {
                fillActor.set_width(Math.round(clampedX));
            }
            this._position = targetSec;

            this._seek(targetSec);
        };

        hitBox.connect('button-press-event', (a, event) => {
            if (event.get_button() === 1) {
                isDragging = true;
                performSeek(event);
                return Clutter.EVENT_STOP;
            }
            return Clutter.EVENT_PROPAGATE;
        });

        hitBox.connect('motion-event', (a, event) => {
            if (isDragging) {
                performSeek(event);
                return Clutter.EVENT_STOP;
            }
            return Clutter.EVENT_PROPAGATE;
        });

        hitBox.connect('button-release-event', (a, event) => {
            if (isDragging && event.get_button() === 1) {
                isDragging = false;
                performSeek(event);
                return Clutter.EVENT_STOP;
            }
            return Clutter.EVENT_PROPAGATE;
        });
    }

    _playPause() {
        const now = Date.now();
        if (this._lastPlayPauseTime && (now - this._lastPlayPauseTime < 350)) return;
        this._lastPlayPauseTime = now;

        if (this._playerProxy) {
            try {
                this._playerProxy.call('PlayPause', null, Gio.DBusCallFlags.NONE, -1, null, null);
                this._status = (this._status === 'Playing') ? 'Paused' : 'Playing';
                this._updatePlayButtonState();
                return;
            } catch (_) {}
        }
        this._sendCommand('play_pause');
        this._status = (this._status === 'Playing') ? 'Paused' : 'Playing';
        this._updatePlayButtonState();
    }

    _previous() {
        const now = Date.now();
        if (this._lastPrevTime && (now - this._lastPrevTime < 500)) return;
        this._lastPrevTime = now;
        this._sendCommand('prev');
    }

    _next() {
        const now = Date.now();
        if (this._lastNextTime && (now - this._lastNextTime < 500)) return;
        this._lastNextTime = now;
        this._sendCommand('next');
    }

    _toggleRepeat() {
        const next = (this._loopStatus === 'None')
            ? 'Playlist'
            : (this._loopStatus === 'Playlist' ? 'Track' : 'None');
        this._loopStatus = next;
        this._updateRepeatButtonState();
        this._sendCommand('repeat');
    }

    _updateRepeatButtonState() {
        const { hex } = this._currentThemeColor;
        const isNone = this._loopStatus === 'None';
        const isTrack = this._loopStatus === 'Track';

        // 1. Update Mode 1 Repeat Button & Badge
        if (this._repeatBadge && this._isActorAlive(this._repeatBadge)) {
            if (isTrack) {
                this._repeatBadge.show();
            } else {
                this._repeatBadge.hide();
            }
        }

        if (this._repeatBtn && this._isActorAlive(this._repeatBtn)) {
            if (isNone) {
                this._repeatBtn.set_style(`
                    background-color: rgba(255, 255, 255, 0.12);
                    border: 1px solid rgba(255, 255, 255, 0.22);
                    border-radius: 20px;
                    padding: 7px 11px;
                    color: #ffffff;
                    margin-right: 14px;
                `);
                this._repeatBtn.opacity = 140;
            } else {
                this._repeatBtn.set_style(`
                    background-color: ${hex};
                    border: 1px solid ${hex};
                    border-radius: 20px;
                    padding: 7px 11px;
                    color: #0b1120;
                    margin-right: 14px;
                    box-shadow: 0 2px 10px rgba(0, 0, 0, 0.35);
                `);
                this._repeatBtn.opacity = 255;
            }
        }

        // 2. Update Mode 2 Mini Repeat Button & Badge
        if (this._miniRepeatBadge && this._isActorAlive(this._miniRepeatBadge)) {
            if (isTrack) {
                this._miniRepeatBadge.show();
            } else {
                this._miniRepeatBadge.hide();
            }
        }

        if (this._miniRepeatBtn && this._isActorAlive(this._miniRepeatBtn)) {
            if (isNone) {
                this._miniRepeatBtn.set_style(`
                    background-color: rgba(255, 255, 255, 0.10);
                    border: 1px solid rgba(255, 255, 255, 0.18);
                    border-radius: 12px;
                    padding: 4px 6px;
                    color: #ffffff;
                    margin-right: 5px;
                `);
                this._miniRepeatBtn.opacity = 140;
            } else {
                this._miniRepeatBtn.set_style(`
                    background-color: ${hex};
                    border: 1px solid ${hex};
                    border-radius: 12px;
                    padding: 4px 6px;
                    color: #0b1120;
                    margin-right: 5px;
                    box-shadow: 0 2px 8px rgba(0, 0, 0, 0.30);
                `);
                this._miniRepeatBtn.opacity = 255;
            }
        }
    }

    // =========================================================================
    // MODE 2: Custom Floating Auth Screen
    // Transforms default GNOME / Kali prompt into our custom UI:
    // 1. Transparent prompt (no rectangular primitive modal card)
    // 2. 90x90 Circular Glowing AquaMusic Avatar
    // 3. Crisp white bold user full name
    // 4. Sleek rounded liquid glass password entry pill with theme glow
    // 5. Docked current playing song pill with cover art & playback controls
    // =========================================================================
    _setupMode2(dialog) {
        dialog = dialog || this._getDialog();
        if (!dialog) return;

        // Hook _ensureAuthPrompt so whenever GNOME Shell creates authPrompt, our styling runs!
        if (!dialog._aquaOrigEnsureAuthPrompt) {
            dialog._aquaOrigEnsureAuthPrompt = dialog._ensureAuthPrompt;
            dialog._ensureAuthPrompt = () => {
                dialog._aquaOrigEnsureAuthPrompt.call(dialog);
                GLib.idle_add(GLib.PRIORITY_DEFAULT_IDLE, () => {
                    this._styleMode2Prompt(dialog);
                    return GLib.SOURCE_REMOVE;
                });
            };
        }

        // Also style immediately if authPrompt is already instantiated
        if (dialog._authPrompt) {
            this._styleMode2Prompt(dialog);
        }
    }

    _styleMode2Prompt(dialog) {
        dialog = dialog || this._getDialog();
        const authPrompt = dialog?._authPrompt;
        if (!authPrompt) return;

        const { hex, r, g, b } = this._currentThemeColor;
        const CARD_WIDTH = 340;
        const MODAL_WIDTH = 388;

        // 1. Single Unified Glass Modal on authPrompt (enclosing avatar, user name, password & player)
        try {
            authPrompt.set_style(`
                background-color: rgba(14, 18, 26, 0.60) !important;
                border: 1.5px solid rgba(${r}, ${g}, ${b}, 0.38) !important;
                border-radius: 28px !important;
                padding: 28px 24px 22px 24px !important;
                box-shadow: 0 24px 60px rgba(0, 0, 0, 0.65), 0 0 35px rgba(${r}, ${g}, ${b}, 0.22) !important;
                width: ${MODAL_WIDTH}px !important;
                min-width: ${MODAL_WIDTH}px !important;
                max-width: ${MODAL_WIDTH}px !important;
            `);
            authPrompt.set_width(MODAL_WIDTH);
            authPrompt.set_x_align(Clutter.ActorAlign.CENTER);
        } catch (_) {}

        if (dialog._promptBox) {
            try {
                dialog._promptBox.set_style('background-color: transparent !important; background: transparent !important; border: none !important; box-shadow: none !important;');
                dialog._promptBox.set_x_align(Clutter.ActorAlign.CENTER);
            } catch (_) {}
        }

        // 2. Center Password Box by collapsing GNOME Shell's cancelButton and aligning wells
        if (authPrompt.cancelButton) {
            try {
                authPrompt.cancelButton.hide();
                authPrompt.cancelButton.set_size(0, 0);
                authPrompt.cancelButton.set_width(0);
                authPrompt.cancelButton.set_height(0);
                authPrompt.cancelButton.set_style('width: 0px !important; min-width: 0px !important; max-width: 0px !important; margin: 0px !important; padding: 0px !important; border: none !important;');
            } catch (_) {}
        }

        if (authPrompt._defaultButtonWell) {
            try {
                authPrompt._defaultButtonWell.set_size(0, 0);
                authPrompt._defaultButtonWell.set_width(0);
                authPrompt._defaultButtonWell.set_style('width: 0px !important; min-width: 0px !important; max-width: 0px !important; margin: 0px !important; padding: 0px !important; border: none !important;');
            } catch (_) {}
        }

        if (authPrompt._mainBox) {
            try {
                authPrompt._mainBox.set_x_align(Clutter.ActorAlign.CENTER);
                authPrompt._mainBox.set_x_expand(false);
                authPrompt._mainBox.set_width(CARD_WIDTH);
                authPrompt._mainBox.set_size(CARD_WIDTH, -1);
                authPrompt._mainBox.set_style(`margin: 0px !important; padding: 0px !important; spacing: 0px !important; width: ${CARD_WIDTH}px !important;`);
            } catch (_) {}
        }

        if (authPrompt._inputWell) {
            try {
                authPrompt._inputWell.set_x_align(Clutter.ActorAlign.CENTER);
                authPrompt._inputWell.set_width(CARD_WIDTH);
                authPrompt._inputWell.set_y_expand(false);
                authPrompt._inputWell.set_style(`background: transparent !important; background-color: transparent !important; border: none !important; box-shadow: none !important; margin: 0px !important; padding: 0px !important; spacing: 0px !important; width: ${CARD_WIDTH}px !important;`);
            } catch (_) {}
        }

        if (authPrompt._message) {
            try {
                authPrompt._message.set_y_expand(false);
                authPrompt._message.set_style('margin: 0px !important; padding: 0px !important; height: 0px;');
            } catch (_) {}
        }

        if (authPrompt._capsLockWarningLabel) {
            try {
                authPrompt._capsLockWarningLabel.set_y_expand(false);
            } catch (_) {}
        }

        // Add dedicated modal class so only authPrompt gets the outer glass card
        try {
            authPrompt.add_style_class_name('aquamusic-auth-modal');
        } catch (_) {}

        // 3. Style the password entry pill with exact matched vertices (CARD_WIDTH = 340px)
        const hasMusic = this._hasActiveMusic();
        try {
            const entryRadius = hasMusic ? '16px 16px 0px 0px' : '16px';
            const entryBottomBorder = hasMusic ? '1px solid rgba(255, 255, 255, 0.12)' : `1.5px solid rgba(${r}, ${g}, ${b}, 0.45)`;
            const entryStyle = `
                background-color: rgba(255, 255, 255, 0.10) !important;
                border: 1.5px solid rgba(${r}, ${g}, ${b}, 0.45) !important;
                border-bottom: ${entryBottomBorder} !important;
                border-radius: ${entryRadius} !important;
                padding: 10px 20px !important;
                color: #ffffff !important;
                font-size: 15px !important;
                width: ${CARD_WIDTH}px !important;
                min-width: ${CARD_WIDTH}px !important;
                max-width: ${CARD_WIDTH}px !important;
                margin: 0px !important;
                text-align: center !important;
                box-shadow: none !important;
            `;
            if (authPrompt._passwordEntry && this._isActorAlive(authPrompt._passwordEntry)) {
                authPrompt._passwordEntry.set_style(entryStyle);
                authPrompt._passwordEntry.set_width(CARD_WIDTH);
                authPrompt._passwordEntry.set_size(CARD_WIDTH, -1);
            }
            if (authPrompt._textEntry && this._isActorAlive(authPrompt._textEntry)) {
                authPrompt._textEntry.set_style(entryStyle);
                authPrompt._textEntry.set_width(CARD_WIDTH);
                authPrompt._textEntry.set_size(CARD_WIDTH, -1);
            }
        } catch (_) {}

        // 4. Transform User Avatar & User Label into an illuminated glowing profile view
        const applyUserWellStyling = () => {
            if (!authPrompt || !this._isActorAlive(authPrompt)) return;
            const userWell = authPrompt._userWell;
            if (!userWell || !this._isActorAlive(userWell)) return;

            try {
                const userWidget = userWell.get_child();
                if (!userWidget || !this._isActorAlive(userWidget)) return;

                // Frame the avatar inside an illuminated glowing theme circle
                if (userWidget._avatar && this._isActorAlive(userWidget._avatar)) {
                    userWidget._avatar.show();
                    userWidget._avatar.set_size(76, 76);
                    userWidget._avatar.set_style(`
                        width: 76px;
                        height: 76px;
                        border-radius: 999px;
                        border: 2px solid ${hex};
                        box-shadow: 0 0 20px rgba(${r}, ${g}, ${b}, 0.50), 0 4px 12px rgba(0, 0, 0, 0.40);
                        margin-bottom: 8px;
                    `);
                }

                // Style User Name Label
                if (userWidget._label && this._isActorAlive(userWidget._label)) {
                    userWidget._label.set_style(`
                        font-size: 16px !important;
                        font-weight: 700 !important;
                        color: #ffffff !important;
                        text-shadow: 0 2px 6px rgba(0, 0, 0, 0.70);
                        margin-top: 4px !important;
                        margin-bottom: 14px !important;
                        text-align: center !important;
                    `);
                }
            } catch (_) {}
        };

        applyUserWellStyling();

        // Connect notify::child on userWell safely
        if (authPrompt._userWell && !authPrompt._aquaUserWellNotifyId) {
            authPrompt._aquaUserWellNotifyId = authPrompt._userWell.connect('notify::child', () => {
                applyUserWellStyling();
            });
        }

        // 5. Inject Mode 2 Docked Song Pill directly beneath password entry (0px gap, matched vertices)
        this._injectMode2SongPill(authPrompt);
    }

    _injectMode2SongPill(authPrompt) {
        if (!authPrompt) return;

        if (this._miniCardContainer) {
            try {
                if (!this._miniCardContainer._aquaDestroyed) {
                    const parent = this._miniCardContainer.get_parent();
                    if (parent) parent.remove_child(this._miniCardContainer);
                    this._miniCardContainer.destroy();
                }
            } catch (_) {}
            this._miniCardContainer = null;
            this._miniPlayIcon = null;
            this._miniPlayBtn = null;
            this._miniRepeatBtn = null;
            this._miniRepeatBadge = null;
            this._miniRepeatIcon = null;
            this._mode2ProgressTrack = null;
            this._mode2ProgressFill = null;
            this._mode2ProgressHitBox = null;
            this._miniTitleLabel = null;
            this._miniArtistLabel = null;
            this._miniArtBtn = null;
        }

        const { hex, r, g, b } = this._currentThemeColor;
        const CARD_WIDTH = 340;

        // If no active music, do not inject player pill
        if (!this._hasActiveMusic()) {
            return;
        }

        // Container: exact 340px width matching password entry, 0px margin, seamless bottom-docked border
        this._miniCardContainer = new St.BoxLayout({
            vertical: true,
            x_align: Clutter.ActorAlign.CENTER,
            y_align: Clutter.ActorAlign.CENTER,
            reactive: true,
            style: `
                background-color: rgba(255, 255, 255, 0.08) !important;
                border: 1.5px solid rgba(${r}, ${g}, ${b}, 0.45) !important;
                border-top: none !important;
                border-radius: 0px 0px 16px 16px !important;
                padding: 0px !important;
                margin-top: 0px !important;
                width: ${CARD_WIDTH}px !important;
                min-width: ${CARD_WIDTH}px !important;
                max-width: ${CARD_WIDTH}px !important;
                box-shadow: none !important;
            `,
        });
        this._miniCardContainer.set_width(CARD_WIDTH);
        this._miniCardContainer.set_size(CARD_WIDTH, -1);

        this._miniCardContainer.connect('destroy', () => {
            if (this._miniCardContainer) this._miniCardContainer._aquaDestroyed = true;
            this._miniCardContainer = null;
            this._miniPlayIcon = null;
            this._miniPlayBtn = null;
            this._miniRepeatBtn = null;
            this._miniRepeatBadge = null;
            this._miniRepeatIcon = null;
            this._mode2ProgressTrack = null;
            this._mode2ProgressFill = null;
            this._mode2ProgressHitBox = null;
            this._miniTitleLabel = null;
            this._miniArtistLabel = null;
            this._miniArtBtn = null;
        });

        // Mode 2 Interactive Ultra-Thin Progress Bar (340px x 2px at top seam with 14px hit target)
        this._mode2ProgressHitBox = new St.Bin({
            reactive: true,
            can_focus: true,
            track_hover: true,
            width: CARD_WIDTH,
            height: 14,
            x_align: Clutter.ActorAlign.FILL,
            y_align: Clutter.ActorAlign.CENTER,
        });
        this._mode2ProgressTrack = new St.Widget({
            width: CARD_WIDTH,
            height: 2,
            y_align: Clutter.ActorAlign.CENTER,
            style: `background-color: rgba(255, 255, 255, 0.15); width: ${CARD_WIDTH}px; height: 2px;`,
        });
        this._mode2ProgressFill = new St.Widget({
            width: 0,
            height: 2,
            style: `background-color: ${hex}; height: 2px; box-shadow: 0 0 8px rgba(${r}, ${g}, ${b}, 0.80);`,
        });
        this._mode2ProgressTrack.add_child(this._mode2ProgressFill);
        this._mode2ProgressHitBox.set_child(this._mode2ProgressTrack);
        this._miniCardContainer.add_child(this._mode2ProgressHitBox);
        this._attachScrubHandler(this._mode2ProgressHitBox, CARD_WIDTH, this._mode2ProgressFill);

        // Content Row: artwork, labels, playback controls
        const contentRow = new St.BoxLayout({
            vertical: false,
            y_align: Clutter.ActorAlign.CENTER,
            style: 'padding: 8px 12px;',
            width: CARD_WIDTH,
        });
        contentRow.set_width(CARD_WIDTH);

        // Mini art (34x34)
        this._miniArtBtn = new St.Widget({
            width: 34,
            height: 34,
            style: `
                width: 34px;
                height: 34px;
                border-radius: 8px;
                border: 1px solid rgba(255, 255, 255, 0.28);
                ${this._currentArtPath ? `background-image: url("${this._currentArtPath}");` : ''}
                background-size: cover;
                background-position: center;
            `,
        });
        contentRow.add_child(this._miniArtBtn);

        // Track title & artist
        const infoCol = new St.BoxLayout({
            vertical: true,
            margin_left: 10,
            x_expand: true,
        });

        this._miniTitleLabel = new St.Label({
            text: this._currentTitle || 'AquaMusic Player',
            style: 'font-weight: 600; font-size: 12px; color: #ffffff;',
        });
        infoCol.add_child(this._miniTitleLabel);

        this._miniArtistLabel = new St.Label({
            text: this._currentArtist || 'Ready to play',
            style: 'font-weight: 400; font-size: 10px; color: rgba(255, 255, 255, 0.70);',
        });
        infoCol.add_child(this._miniArtistLabel);
        contentRow.add_child(infoCol);

        // Controller row: [Repeat] [Prev] [Play/Pause] [Next]
        const ctrlRow = new St.BoxLayout({
            vertical: false,
            y_align: Clutter.ActorAlign.CENTER,
            margin_left: 6,
        });

        // Mini Repeat button
        const isNone = this._loopStatus === 'None';
        const isTrack = this._loopStatus === 'Track';
        this._miniRepeatIcon = new St.Icon({
            icon_name: 'media-playlist-repeat-symbolic',
            icon_size: 13,
        });
        const miniRepeatBox = new St.BoxLayout({ vertical: false, y_align: Clutter.ActorAlign.CENTER });
        miniRepeatBox.add_child(this._miniRepeatIcon);
        this._miniRepeatBadge = new St.Label({
            text: '1',
            style: 'font-size: 9px; font-weight: 800; margin-left: 1px;',
            y_align: Clutter.ActorAlign.CENTER,
        });
        if (!isTrack) this._miniRepeatBadge.hide();
        miniRepeatBox.add_child(this._miniRepeatBadge);

        this._miniRepeatBtn = new St.Button({
            child: miniRepeatBox,
            reactive: true,
            can_focus: true,
            style: isNone ? `
                background-color: rgba(255, 255, 255, 0.10);
                border: 1px solid rgba(255, 255, 255, 0.18);
                border-radius: 12px;
                padding: 4px 6px;
                color: #ffffff;
                margin-right: 5px;
            ` : `
                background-color: ${hex};
                border: 1px solid ${hex};
                border-radius: 12px;
                padding: 4px 6px;
                color: #0b1120;
                margin-right: 5px;
                box-shadow: 0 2px 8px rgba(0, 0, 0, 0.30);
            `,
        });
        this._miniRepeatBtn.opacity = isNone ? 140 : 255;
        this._miniRepeatBtn.connect('clicked', () => this._toggleRepeat());
        ctrlRow.add_child(this._miniRepeatBtn);

        // Mini Prev
        const miniPrevBtn = new St.Button({
            child: new St.Icon({ icon_name: 'media-skip-backward-symbolic', icon_size: 13 }),
            reactive: true,
            can_focus: true,
            style: `
                background-color: rgba(255, 255, 255, 0.10);
                border: 1px solid rgba(255, 255, 255, 0.18);
                border-radius: 12px;
                padding: 4px 6px;
                color: #ffffff;
                margin-right: 5px;
            `,
        });
        miniPrevBtn.connect('clicked', () => this._previous());
        ctrlRow.add_child(miniPrevBtn);

        // Mini Play/Pause
        const isPlaying = this._status === 'Playing';
        this._miniPlayIcon = new St.Icon({
            icon_name: isPlaying ? 'media-playback-pause-symbolic' : 'media-playback-start-symbolic',
            icon_size: 14,
        });
        this._miniPlayBtn = new St.Button({
            child: this._miniPlayIcon,
            reactive: true,
            can_focus: true,
            style: `
                background-color: ${hex};
                border: none;
                border-radius: 14px;
                padding: 5px 9px;
                color: #0b1120;
                box-shadow: 0 2px 10px rgba(${r}, ${g}, ${b}, 0.45);
            `,
        });
        this._miniPlayBtn.connect('clicked', () => this._playPause());
        ctrlRow.add_child(this._miniPlayBtn);

        // Mini Next
        const miniNextBtn = new St.Button({
            child: new St.Icon({ icon_name: 'media-skip-forward-symbolic', icon_size: 13 }),
            reactive: true,
            can_focus: true,
            style: `
                background-color: rgba(255, 255, 255, 0.10);
                border: 1px solid rgba(255, 255, 255, 0.18);
                border-radius: 12px;
                padding: 4px 6px;
                color: #ffffff;
                margin-left: 5px;
            `,
        });
        miniNextBtn.connect('clicked', () => this._next());
        ctrlRow.add_child(miniNextBtn);

        contentRow.add_child(ctrlRow);
        this._miniCardContainer.add_child(contentRow);

        // Dock directly below _mainBox inside _inputWell at index 1 for zero gap!
        if (authPrompt._inputWell) {
            authPrompt._inputWell.insert_child_at_index(this._miniCardContainer, 1);
        } else {
            authPrompt.add_child(this._miniCardContainer);
        }

        // Initialize progress bar position
        this._updateProgressBars();
    }

    _cleanupMode2(dialog) {
        dialog = dialog || this._getDialog();

        if (dialog?._authPrompt?._userWell && dialog._authPrompt._aquaUserWellNotifyId) {
            try {
                dialog._authPrompt._userWell.disconnect(dialog._authPrompt._aquaUserWellNotifyId);
            } catch (_) {}
            dialog._authPrompt._aquaUserWellNotifyId = null;
        }

        if (this._miniCardContainer) {
            try {
                const parent = this._miniCardContainer.get_parent();
                if (parent) parent.remove_child(this._miniCardContainer);
                this._miniCardContainer.destroy();
            } catch (_) {}
            this._miniCardContainer = null;
            this._miniPlayIcon = null;
            this._miniPlayBtn = null;
            this._miniRepeatBtn = null;
            this._miniRepeatBadge = null;
            this._mode2ProgressTrack = null;
            this._mode2ProgressFill = null;
            this._mode2ProgressHitBox = null;
        }

        if (dialog?._aquaOrigEnsureAuthPrompt) {
            dialog._ensureAuthPrompt = dialog._aquaOrigEnsureAuthPrompt;
            dialog._aquaOrigEnsureAuthPrompt = null;
        }

        try {
            if (dialog?._authPrompt) {
                dialog._authPrompt.remove_style_class_name('aquamusic-auth-modal');
                dialog._authPrompt.set_style('');
            }
        } catch (_) {}
    }

    // =========================================================================
    // Universal Track Synchronization (MPRIS + AquaMusic State Engine)
    // =========================================================================
    _setupDBusWatcher() {
        try {
            this._dbusProxy = new Gio.DBusProxy({
                g_connection: Gio.DBus.session,
                g_interface_name: 'org.freedesktop.DBus',
                g_name: 'org.freedesktop.DBus',
                g_object_path: '/org/freedesktop/DBus',
                g_flags: Gio.DBusProxyFlags.NONE,
            });

            this._dbusProxy.init(null);

            this._dbusSignalId = this._dbusProxy.connect('g-signal', (proxy, sender, signal, params) => {
                if (signal === 'NameOwnerChanged') {
                    const [name] = params.deepUnpack();
                    if (name.startsWith('org.mpris.MediaPlayer2.')) {
                        this._findActivePlayer();
                    }
                }
            });

            this._findActivePlayer();
        } catch (_) {}
    }

    _findActivePlayer() {
        if (!this._dbusProxy) return;

        try {
            const reply = this._dbusProxy.call_sync(
                'ListNames',
                null,
                Gio.DBusCallFlags.NONE,
                -1,
                null
            );

            const [namesList] = reply.deepUnpack();
            const mprisNames = namesList ? namesList.filter(n => n.startsWith('org.mpris.MediaPlayer2.')) : [];

            let chosen = null;
            if (mprisNames.length > 0) {
                chosen = mprisNames.find(n => n.toLowerCase().includes('aquamusic')) ||
                         mprisNames.find(n => n.toLowerCase().includes('firefox')) ||
                         mprisNames.find(n => n.toLowerCase().includes('chromium')) ||
                         mprisNames.find(n => n.toLowerCase().includes('chrome')) ||
                         mprisNames.find(n => n.toLowerCase().includes('spotify')) ||
                         mprisNames[0];
            }

            if (chosen && chosen !== this._activeBusName) {
                this._connectToPlayer(chosen);
            } else if (!chosen && !this._isAppActive() && this._isUIActive) {
                this._deactivateLockscreenUI();
            }
        } catch (_) {}
    }

    _connectToPlayer(busName) {
        this._activeBusName = busName;

        try {
            this._playerProxy = new Gio.DBusProxy({
                g_connection: Gio.DBus.session,
                g_interface_name: 'org.mpris.MediaPlayer2.Player',
                g_name: busName,
                g_object_path: '/org/mpris/MediaPlayer2',
                g_flags: Gio.DBusProxyFlags.NONE,
            });

            this._playerProxy.init(null);

            this._propChangedId = this._playerProxy.connect('g-properties-changed', (proxy, changed, invalidated) => {
                const dict = changed.deepUnpack();
                if ('PlaybackStatus' in dict) {
                    this._status = dict['PlaybackStatus'];
                    this._syncPlaybackState();
                }
                if ('Metadata' in dict) {
                    this._parseMetadata(dict['Metadata']);
                }
                if ('LoopStatus' in dict) {
                    this._loopStatus = dict['LoopStatus'];
                    this._updateRepeatButtonState();
                }
            });

            const status = this._playerProxy.get_cached_property('PlaybackStatus');
            if (status) {
                this._status = unpackVariant(status) || 'Stopped';
            }

            const loop = this._playerProxy.get_cached_property('LoopStatus');
            if (loop) {
                this._loopStatus = unpackVariant(loop) || 'None';
                this._updateRepeatButtonState();
            }

            const meta = this._playerProxy.get_cached_property('Metadata');
            if (meta) {
                this._parseMetadata(unpackVariant(meta));
            }

            this._syncPlaybackState();
        } catch (_) {}
    }

    _startPolling() {
        this._stopPolling();
        this._pollTimerId = GLib.timeout_add(GLib.PRIORITY_DEFAULT, 800, () => {
            this._pollAquaMusicApp();
            return GLib.SOURCE_CONTINUE;
        });

        // 1-second progress ticker to advance progress bar smoothly during playback
        this._progressTimerId = GLib.timeout_add(GLib.PRIORITY_DEFAULT, 1000, () => {
            if (this._status === 'Playing' && this._duration > 0) {
                this._position = Math.min(this._duration, this._position + 1);
                this._updateProgressBars();
            }
            return GLib.SOURCE_CONTINUE;
        });
    }

    _stopPolling() {
        if (this._pollTimerId) {
            GLib.source_remove(this._pollTimerId);
            this._pollTimerId = null;
        }
        if (this._progressTimerId) {
            GLib.source_remove(this._progressTimerId);
            this._progressTimerId = null;
        }
    }

    _pollAquaMusicApp() {
        if (!this._httpSession) return;

        // Poll AquaMusic active playback state (works for ANY browser or direct player)
        try {
            const msg = Soup.Message.new('GET', 'http://127.0.0.1:5000/api/state/playback');
            this._httpSession.send_and_read_async(msg, GLib.PRIORITY_DEFAULT, null, (session, res) => {
                try {
                    const bytes = session.send_and_read_finish(res);
                    if (bytes) {
                        const text = new TextDecoder().decode(bytes.get_data());
                        const state = JSON.parse(text);
                        if (state && state.trackId) {
                            if (state.wasPlaying) {
                                this._status = 'Playing';
                            } else if (this._isUIActive) {
                                // Paused while on lockscreen
                                if (this._status === 'Playing') {
                                    this._status = 'Paused';
                                }
                            }

                            if (state.position !== undefined) {
                                this._position = Number(state.position) || 0;
                                this._updateProgressBars();
                            }

                            // Sync browser repeat mode ('off' | 'all' | 'one') with lockscreen ('None' | 'Playlist' | 'Track')
                            if (state.repeatMode !== undefined) {
                                const mapped = (state.repeatMode === 'all')
                                    ? 'Playlist'
                                    : (state.repeatMode === 'one' ? 'Track' : 'None');
                                if (this._loopStatus !== mapped) {
                                    this._loopStatus = mapped;
                                    this._updateRepeatButtonState();
                                }
                            } else {
                                this._fetchQueueRepeatMode();
                            }

                            if (state.trackId !== this._trackId) {
                                this._trackId = state.trackId;
                                this._fetchAquaMusicTrackDetails(state.trackId);
                            }
                            this._syncPlaybackState();
                        }
                    }
                } catch (_) {}
            });
        } catch (_) {}
    }

    _fetchQueueRepeatMode() {
        if (!this._httpSession) return;
        try {
            const msg = Soup.Message.new('GET', 'http://127.0.0.1:5000/api/state/queue');
            this._httpSession.send_and_read_async(msg, GLib.PRIORITY_LOW, null, (session, res) => {
                try {
                    const bytes = session.send_and_read_finish(res);
                    if (bytes) {
                        const text = new TextDecoder().decode(bytes.get_data());
                        const queue = JSON.parse(text);
                        if (queue && queue.repeatMode !== undefined) {
                            const mapped = (queue.repeatMode === 'all')
                                ? 'Playlist'
                                : (queue.repeatMode === 'one' ? 'Track' : 'None');
                            if (this._loopStatus !== mapped) {
                                this._loopStatus = mapped;
                                this._updateRepeatButtonState();
                            }
                        }
                    }
                } catch (_) {}
            });
        } catch (_) {}
    }

    _fetchAquaMusicTrackDetails(trackId) {
        if (!this._httpSession || !trackId) return;

        // 1. Fetch metadata
        try {
            const msg = Soup.Message.new('GET', `http://127.0.0.1:5000/api/track/${trackId}`);
            this._httpSession.send_and_read_async(msg, GLib.PRIORITY_DEFAULT, null, (session, res) => {
                try {
                    const bytes = session.send_and_read_finish(res);
                    if (bytes) {
                        const text = new TextDecoder().decode(bytes.get_data());
                        const track = JSON.parse(text);
                        if (track && track.title) {
                            this._currentTitle = track.title;
                            this._currentArtist = track.artist || 'AquaMusic';
                            if (track.duration) {
                                this._duration = Number(track.duration) || 0;
                            }
                            this._updateLabels();
                            this._updateProgressBars();
                        }
                    }
                } catch (_) {}
            });
        } catch (_) {}

        // 2. Fetch high-res artwork directly (with unique file path per trackId to bypass St texture cache)
        this._downloadArtwork(`http://127.0.0.1:5000/api/art/${trackId}`, trackId);

        // 3. Fetch exact dominant colors directly
        try {
            const colorMsg = Soup.Message.new('GET', `http://127.0.0.1:5000/api/art/${trackId}/dominant`);
            this._httpSession.send_and_read_async(colorMsg, GLib.PRIORITY_DEFAULT, null, (session, res) => {
                try {
                    const bytes = session.send_and_read_finish(res);
                    if (bytes) {
                        const text = new TextDecoder().decode(bytes.get_data());
                        const col = JSON.parse(text);
                        if (col && col.hex) {
                            this._currentThemeColor = col;
                            this._applyDynamicColor(col.hex, col.r, col.g, col.b);
                        }
                    }
                } catch (_) {}
            });
        } catch (_) {}
    }

    _updateProgressBars() {
        if (!this._duration || this._duration <= 0) return;
        const progress = Math.max(0.0, Math.min(1.0, this._position / this._duration));

        // Mode 1: 300px total width
        if (this._mode1ProgressFill && this._isActorAlive(this._mode1ProgressFill)) {
            try {
                const w = Math.round(300 * progress);
                this._mode1ProgressFill.set_width(w);
            } catch (_) {}
        }

        // Mode 2: 340px total width
        if (this._mode2ProgressFill && this._isActorAlive(this._mode2ProgressFill)) {
            try {
                const w = Math.round(340 * progress);
                this._mode2ProgressFill.set_width(w);
            } catch (_) {}
        }
    }

    _syncPlaybackState() {
        this._updatePlayButtonState();

        if (this._hasActiveMusic()) {
            if (!this._isUIActive) {
                this._activateLockscreenUI();
            }
        } else {
            if (this._isUIActive) {
                this._deactivateLockscreenUI();
            }
        }
    }

    _parseMetadata(meta) {
        if (!meta) return;
        const dict = unpackVariant(meta);
        if (!dict) return;

        let title = unpackVariant(dict['xesam:title']) || 'AquaMusic';
        let artist = unpackVariant(dict['xesam:artist']);
        if (Array.isArray(artist)) artist = artist.join(', ');
        artist = artist || 'AquaMusic Stream';

        let length = unpackVariant(dict['mpris:length']) || 0;
        let durationSec = Math.floor(length / 1000000);

        let trackId = unpackVariant(dict['mpris:trackid']) || '';
        let artUrl = unpackVariant(dict['mpris:artUrl']) || '';

        const titleChanged = (title !== this._currentTitle);
        this._currentTitle = title;
        this._currentArtist = artist;
        this._duration = durationSec;

        this._updateLabels();
        this._updateProgressBars();

        // If MPRIS artUrl is valid and exists, load it
        let loadedFromMpris = false;
        if (artUrl) {
            if (artUrl.startsWith('file://')) {
                const path = GLib.filename_from_uri(artUrl)[0];
                if (path && GLib.file_test(path, GLib.FileTest.EXISTS)) {
                    this._currentArtPath = path;
                    this._applyArtToActors(path);
                    this._updateDominantColor(path);
                    loadedFromMpris = true;
                }
            } else if (artUrl.startsWith('http://') || artUrl.startsWith('https://')) {
                this._downloadArtwork(artUrl, 'mpris_' + Date.now());
                loadedFromMpris = true;
            }
        }

        // If not loaded or title changed, immediately poll AquaMusic backend
        if (!loadedFromMpris || titleChanged) {
            this._pollAquaMusicApp();
        }

        this._syncPlaybackState();
    }

    _updateLabels() {
        if (this._trackTitleLabel && this._isActorAlive(this._trackTitleLabel)) {
            this._trackTitleLabel.set_text(this._currentTitle || 'AquaMusic Player');
        }
        if (this._trackArtistLabel && this._isActorAlive(this._trackArtistLabel)) {
            this._trackArtistLabel.set_text(this._currentArtist || 'Ready to play');
        }
        if (this._miniTitleLabel && this._isActorAlive(this._miniTitleLabel)) {
            this._miniTitleLabel.set_text(this._currentTitle || 'AquaMusic Player');
        }
        if (this._miniArtistLabel && this._isActorAlive(this._miniArtistLabel)) {
            this._miniArtistLabel.set_text(this._currentArtist || 'Ready to play');
        }
    }

    _downloadArtwork(url, trackId = null) {
        if (!this._httpSession) return;
        try {
            const msg = Soup.Message.new('GET', url);
            this._httpSession.send_and_read_async(msg, GLib.PRIORITY_DEFAULT, null, (session, res) => {
                try {
                    const bytes = session.send_and_read_finish(res);
                    if (bytes) {
                        const safeId = trackId || Date.now();
                        const tmpPath = `/tmp/aquamusic_art_${safeId}.jpg`;
                        GLib.file_set_contents(tmpPath, bytes.get_data());
                        this._currentArtPath = tmpPath;
                        this._applyArtToActors(tmpPath);
                        this._updateDominantColor(tmpPath);
                    }
                } catch (_) {}
            });
        } catch (_) {}
    }

    _applyArtToActors(filePath) {
        // 1. Update Mode 1 Thumbnail
        if (this._largeArtBtn && this._isActorAlive(this._largeArtBtn)) {
            this._largeArtBtn.set_child(null);
            const { r, g, b } = this._currentThemeColor;
            this._largeArtBtn.set_style(`
                width: 200px;
                height: 200px;
                border-radius: 24px;
                border: 1.5px solid rgba(255, 255, 255, 0.32);
                background-image: url("${filePath}");
                background-size: cover;
                background-position: center;
                box-shadow: 0 18px 45px rgba(0, 0, 0, 0.60), 0 0 30px rgba(${r}, ${g}, ${b}, 0.25);
            `);
        }

        // 2. Update Mode 2 Mini-Art
        if (this._miniArtBtn && this._isActorAlive(this._miniArtBtn)) {
            this._miniArtBtn.set_style(`
                width: 34px;
                height: 34px;
                border-radius: 8px;
                border: 1px solid rgba(255, 255, 255, 0.28);
                background-image: url("${filePath}");
                background-size: cover;
                background-position: center;
            `);
        }

        // 3. Update Full-Screen Dynamic Lockscreen Backdrop
        if (this._backdropActor && this._isActorAlive(this._backdropActor)) {
            this._backdropActor.set_style(`
                background-image: url("${filePath}");
                background-size: cover;
                background-position: center;
            `);
            this._backdropActor.show();
        }
    }

    _updateDominantColor(filePath) {
        GLib.idle_add(GLib.PRIORITY_LOW, () => {
            const color = this._extractDominantColor(filePath);
            if (color) {
                this._currentThemeColor = color;
                this._applyDynamicColor(color.hex, color.r, color.g, color.b);
            }
            return GLib.SOURCE_REMOVE;
        });
    }

    _extractDominantColor(filePath) {
        try {
            const pixbuf = GdkPixbuf.Pixbuf.new_from_file_at_scale(filePath, 32, 32, false);
            if (!pixbuf) return null;

            const nChannels = pixbuf.get_n_channels();
            const rowstride = pixbuf.get_rowstride();
            const pixels = pixbuf.get_pixels();
            const w = pixbuf.get_width();
            const h = pixbuf.get_height();

            let totalR = 0, totalG = 0, totalB = 0, count = 0;
            for (let y = 0; y < h; y += 2) {
                for (let x = 0; x < w; x += 2) {
                    const offset = y * rowstride + x * nChannels;
                    const r = pixels[offset];
                    const g = pixels[offset + 1];
                    const b = pixels[offset + 2];
                    const brightness = (r * 299 + g * 587 + b * 114) / 1000;
                    if (brightness > 35 && brightness < 225) {
                        totalR += r; totalG += g; totalB += b;
                        count++;
                    }
                }
            }

            if (count > 0) {
                const r = Math.round(totalR / count);
                const g = Math.round(totalG / count);
                const b = Math.round(totalB / count);
                const hex = '#' + [r, g, b].map(x => x.toString(16).padStart(2, '0')).join('');
                return { hex, r, g, b };
            }
        } catch (_) {}
        return null;
    }

    _applyDynamicColor(hex, r, g, b) {
        const logoPath = this._getLogoPath();

        // 1. Mode 1: Song Thumbnail
        if (this._largeArtBtn && this._isActorAlive(this._largeArtBtn) && this._currentArtPath) {
            this._largeArtBtn.set_style(`
                width: 200px;
                height: 200px;
                border-radius: 24px;
                border: 1.5px solid rgba(255, 255, 255, 0.32);
                background-image: url("${this._currentArtPath}");
                background-size: cover;
                background-position: center;
                box-shadow: 0 18px 45px rgba(0, 0, 0, 0.60), 0 0 30px rgba(${r}, ${g}, ${b}, 0.25);
            `);
        }

        // 2. Mode 1: Play Button & Controller Bar
        if (this._playBtn && this._isActorAlive(this._playBtn)) {
            this._playBtn.set_style(`
                background-color: ${hex};
                border: none;
                border-radius: 24px;
                padding: 10px 18px;
                color: #0b1120;
                box-shadow: 0 6px 20px rgba(${r}, ${g}, ${b}, 0.60);
                margin-left: 18px;
                margin-right: 18px;
            `);
        }

        this._updateRepeatButtonState();

        if (this._controllerBar && this._isActorAlive(this._controllerBar)) {
            this._controllerBar.set_style(`
                background-color: rgba(255, 255, 255, 0.09);
                border: 1px solid rgba(${r}, ${g}, ${b}, 0.30);
                border-radius: 24px;
                padding: 10px 20px;
                box-shadow: 0 14px 35px rgba(0, 0, 0, 0.35), 0 0 20px rgba(${r}, ${g}, ${b}, 0.18);
            `);
        }

        // 3. Update Progress Bars
        if (this._mode1ProgressFill && this._isActorAlive(this._mode1ProgressFill)) {
            this._mode1ProgressFill.set_style(`
                background-color: ${hex};
                border-radius: 2px;
                height: 3px;
                box-shadow: 0 0 10px rgba(${r}, ${g}, ${b}, 0.75);
            `);
        }

        if (this._mode2ProgressFill && this._isActorAlive(this._mode2ProgressFill)) {
            this._mode2ProgressFill.set_style(`
                background-color: ${hex};
                height: 2px;
                box-shadow: 0 0 8px rgba(${r}, ${g}, ${b}, 0.80);
            `);
        }

        // 4. Mode 2: Modal, Avatar, Password Entry & Mini Pill
        const dialog = this._getDialog();
        const authPrompt = dialog?._authPrompt;
        const CARD_WIDTH = 340;
        const MODAL_WIDTH = 388;

        if (authPrompt && this._isActorAlive(authPrompt)) {
            authPrompt.set_style(`
                background-color: rgba(14, 18, 26, 0.60) !important;
                border: 1.5px solid rgba(${r}, ${g}, ${b}, 0.38) !important;
                border-radius: 28px !important;
                padding: 28px 24px 22px 24px !important;
                box-shadow: 0 24px 60px rgba(0, 0, 0, 0.65), 0 0 35px rgba(${r}, ${g}, ${b}, 0.22) !important;
                width: ${MODAL_WIDTH}px !important;
                min-width: ${MODAL_WIDTH}px !important;
                max-width: ${MODAL_WIDTH}px !important;
            `);

            const userWidget = authPrompt._userWell?.get_child();
            if (userWidget?._avatar && this._isActorAlive(userWidget._avatar)) {
                userWidget._avatar.set_style(`
                    width: 76px;
                    height: 76px;
                    border-radius: 999px;
                    border: 2px solid ${hex};
                    box-shadow: 0 0 20px rgba(${r}, ${g}, ${b}, 0.50), 0 4px 12px rgba(0, 0, 0, 0.40);
                    margin-bottom: 8px;
                `);
            }

            const hasMusic = this._hasActiveMusic();
            const entryRadius = hasMusic ? '16px 16px 0px 0px' : '16px';
            const entryBottomBorder = hasMusic ? '1px solid rgba(255, 255, 255, 0.12)' : `1.5px solid rgba(${r}, ${g}, ${b}, 0.45)`;
            if (authPrompt._passwordEntry && this._isActorAlive(authPrompt._passwordEntry)) {
                authPrompt._passwordEntry.set_style(`
                    background-color: rgba(255, 255, 255, 0.10) !important;
                    border: 1.5px solid rgba(${r}, ${g}, ${b}, 0.45) !important;
                    border-bottom: ${entryBottomBorder} !important;
                    border-radius: ${entryRadius} !important;
                    padding: 10px 20px !important;
                    color: #ffffff !important;
                    font-size: 15px !important;
                    width: ${CARD_WIDTH}px !important;
                    min-width: ${CARD_WIDTH}px !important;
                    max-width: ${CARD_WIDTH}px !important;
                    margin: 0px !important;
                    text-align: center !important;
                    box-shadow: none !important;
                `);
            }
        }

        if (this._miniCardContainer && this._isActorAlive(this._miniCardContainer)) {
            this._miniCardContainer.set_style(`
                background-color: rgba(255, 255, 255, 0.08) !important;
                border: 1.5px solid rgba(${r}, ${g}, ${b}, 0.45) !important;
                border-top: none !important;
                border-radius: 0px 0px 16px 16px !important;
                padding: 0px !important;
                margin-top: 0px !important;
                width: ${CARD_WIDTH}px !important;
                min-width: ${CARD_WIDTH}px !important;
                max-width: ${CARD_WIDTH}px !important;
                box-shadow: none !important;
            `);
        }

        if (this._miniPlayBtn && this._isActorAlive(this._miniPlayBtn)) {
            this._miniPlayBtn.set_style(`
                background-color: ${hex};
                border: none;
                border-radius: 14px;
                padding: 5px 9px;
                color: #0b1120;
                box-shadow: 0 2px 10px rgba(${r}, ${g}, ${b}, 0.45);
            `);
        }
    }

    _updatePlayButtonState() {
        const isPlaying = this._status === 'Playing';
        if (this._playIcon && this._isActorAlive(this._playIcon)) {
            try {
                this._playIcon.icon_name = isPlaying ? 'media-playback-pause-symbolic' : 'media-playback-start-symbolic';
            } catch (_) {}
        }
        if (this._miniPlayIcon && this._isActorAlive(this._miniPlayIcon)) {
            try {
                this._miniPlayIcon.icon_name = isPlaying ? 'media-playback-pause-symbolic' : 'media-playback-start-symbolic';
            } catch (_) {}
        }
    }

    _cleanupDBus() {
        if (this._propChangedId && this._playerProxy) {
            try { this._playerProxy.disconnect(this._propChangedId); } catch (_) {}
            this._propChangedId = null;
        }
        if (this._dbusSignalId && this._dbusProxy) {
            try { this._dbusProxy.disconnect(this._dbusSignalId); } catch (_) {}
            this._dbusSignalId = null;
        }
        this._playerProxy = null;
        this._dbusProxy = null;
        this._activeBusName = null;
    }
}
