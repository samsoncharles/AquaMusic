// AquaMusic Network Sharing & Guest Access Control Manager
class AccessControlManager {
  constructor() {
    this.role = 'guest'; // 'admin' or 'guest'
    this.clientIp = '127.0.0.1';
    this.canManage = false;
    this.sessionValid = false;
    this.expiresAt = 0;
    this.durationSeconds = 0;
    this.timeRemaining = -1;
    this.countdownTimer = null;
    this.adminPollTimer = null;
    this.currentPendingRequest = null;
    this.activeRequestId = null;
    this.pollStatusTimer = null;
  }

  async init() {
    this.bindModals();
    await this.checkAccessState();
  }

  bindModals() {
    // Guest modal elements
    const btnSendReq = document.getElementById('btn-send-access-request');
    if (btnSendReq) {
      btnSendReq.addEventListener('click', () => this.sendRequest());
    }

    // Host approval modal elements
    const btnApprove = document.getElementById('btn-host-approve');
    if (btnApprove) {
      btnApprove.addEventListener('click', () => this.approvePending());
    }

    const btnDeny = document.getElementById('btn-host-deny');
    if (btnDeny) {
      btnDeny.addEventListener('click', () => this.denyPending());
    }
  }

  async checkAccessState() {
    try {
      const data = await window.api.getAccessMe();
      this.role = data.role || 'guest';
      this.clientIp = data.client_ip || '127.0.0.1';
      this.canManage = !!data.can_manage;
      this.sessionValid = !!data.session_valid;

      // Update UI elements based on role
      this.applyRolePermissions();

      if (this.role === 'admin') {
        // Host mode: start listening for incoming requests from network devices
        this.startAdminPolling();
      } else {
        // Guest mode (Port 80)
        if (!this.sessionValid) {
          this.showGuestRequestModal();
        } else {
          this.expiresAt = data.expires_at || 0;
          this.durationSeconds = data.duration_seconds || 0;
          this.timeRemaining = data.time_remaining !== undefined ? data.time_remaining : -1;
          this.startCountdownTimer();
        }
      }
    } catch (err) {
      console.warn('[AccessManager] Check failed:', err);
    }
  }

  applyRolePermissions() {
    const isGuest = this.role === 'guest';

    // Hide admin sections in Settings for network guests
    const adminLyrics = document.getElementById('section-admin-lyrics');
    const adminSharing = document.getElementById('section-admin-sharing');
    const safeFolderSection = document.getElementById('setting-safe-folder-input')?.closest('.settings-section');
    const pruneBtn = document.getElementById('btn-settings-prune');
    const clearBtn = document.getElementById('btn-settings-clear');

    if (isGuest) {
      if (adminLyrics) adminLyrics.style.display = 'none';
      if (adminSharing) adminSharing.style.display = 'none';
      if (safeFolderSection) safeFolderSection.style.display = 'none';
      if (pruneBtn) pruneBtn.style.display = 'none';
      if (clearBtn) clearBtn.style.display = 'none';
    } else {
      if (adminLyrics) adminLyrics.style.display = 'block';
      if (adminSharing) adminSharing.style.display = 'block';
      if (safeFolderSection) safeFolderSection.style.display = 'block';
      if (pruneBtn) pruneBtn.style.display = 'flex';
      if (clearBtn) clearBtn.style.display = 'flex';
    }
  }

  showGuestRequestModal() {
    const overlay = document.getElementById('modal-overlay');
    const modal = document.getElementById('modal-access-request');
    const ipDisplay = document.getElementById('access-request-client-ip');
    const spinnerBox = document.getElementById('access-request-spinner-box');
    const footer = document.getElementById('access-request-footer');

    if (ipDisplay) ipDisplay.textContent = this.clientIp;
    if (spinnerBox) spinnerBox.style.display = 'none';
    if (footer) footer.style.display = 'flex';

    if (overlay) overlay.classList.add('show');
    if (modal) {
      modal.style.display = 'block';
      if (window.lucide) window.lucide.createIcons({ container: modal });
      if (window.dialog) window.dialog.activeModal = modal;
    }
  }

  hideGuestRequestModal() {
    const modal = document.getElementById('modal-access-request');
    if (modal) modal.style.display = 'none';
    const overlay = document.getElementById('modal-overlay');
    if (overlay) overlay.classList.remove('show');
  }

  async sendRequest() {
    const spinnerBox = document.getElementById('access-request-spinner-box');
    const footer = document.getElementById('access-request-footer');
    const statusText = document.getElementById('access-request-status-text');

    if (footer) footer.style.display = 'none';
    if (spinnerBox) spinnerBox.style.display = 'block';
    if (statusText) statusText.textContent = 'Sending request to Host...';

    try {
      const res = await window.api.sendAccessRequest();
      if (res.status === 'pending') {
        this.activeRequestId = res.request_id;
        if (statusText) statusText.textContent = 'Waiting for Host approval...';
        this.startPollingRequestStatus();
      } else {
        if (statusText) statusText.textContent = res.message || 'Error sending request';
        if (footer) footer.style.display = 'flex';
      }
    } catch (e) {
      if (statusText) statusText.textContent = 'Connection error. Please try again.';
      if (footer) footer.style.display = 'flex';
    }
  }

  startPollingRequestStatus() {
    if (this.pollStatusTimer) clearInterval(this.pollStatusTimer);
    const statusText = document.getElementById('access-request-status-text');
    const footer = document.getElementById('access-request-footer');
    const spinnerBox = document.getElementById('access-request-spinner-box');

    this.pollStatusTimer = setInterval(async () => {
      try {
        const res = await window.api.checkAccessStatus(this.activeRequestId);
        if (res.status === 'approved') {
          clearInterval(this.pollStatusTimer);
          this.pollStatusTimer = null;
          this.sessionValid = true;
          this.expiresAt = res.expires_at || 0;
          this.durationSeconds = res.duration_seconds || 0;
          this.timeRemaining = res.time_remaining !== undefined ? res.time_remaining : -1;

          if (res.token) {
            const oldToken = localStorage.getItem('aqua_session_token');
            if (oldToken && oldToken !== res.token) {
              // Session changed: assign fresh client ID for this guest
              const newClientId = 'guest_' + Math.random().toString(36).substring(2, 10) + '_' + Date.now().toString(36);
              localStorage.setItem('aqua_client_id', newClientId);
              document.cookie = `aqua_client_id=${encodeURIComponent(newClientId)}; path=/; max-age=31536000; SameSite=Lax`;
            }
            localStorage.setItem('aqua_session_token', res.token);
          }

          this.hideGuestRequestModal();
          this.startCountdownTimer();
          if (window.toast) {
            window.toast.show("Access Approved! Welcome to AquaMusic.", "success");
          }
          // Reload library, playlists, ratings, and preferences for this specific guest
          if (window.library) await window.library.reload();
          if (window.playlists) await window.playlists.loadPlaylists();
          if (window.ratings?.loadRatings) await window.ratings.loadRatings();
          if (window.persistence?.loadPreferences) await window.persistence.loadPreferences();
        } else if (res.status === 'denied') {
          clearInterval(this.pollStatusTimer);
          this.pollStatusTimer = null;
          if (statusText) statusText.textContent = 'Access request was denied by Host.';
          if (spinnerBox) spinnerBox.style.display = 'none';
          if (footer) {
            footer.style.display = 'flex';
            const btn = document.getElementById('btn-send-access-request');
            if (btn) {
              btn.innerHTML = '<i data-lucide="refresh-cw"></i><span>Try Requesting Again</span>';
              if (window.lucide) window.lucide.createIcons({ container: btn });
            }
          }
        }
      } catch (err) {
        // Continue polling
      }
    }, 2500);
  }

  startCountdownTimer() {
    if (this.countdownTimer) clearInterval(this.countdownTimer);
    const badge = document.getElementById('topbar-session-badge');
    const text = document.getElementById('session-countdown-text');

    if (!badge || !text) return;

    if (this.durationSeconds === 0 || this.expiresAt === 0) {
      // Lifetime access
      badge.style.display = 'inline-flex';
      badge.title = 'Connected with Lifetime Access';
      text.textContent = '♾ Lifetime';
      return;
    }

    badge.style.display = 'inline-flex';

    const updateDisplay = () => {
      const now = Date.now() / 1000;
      const rem = Math.max(0, Math.floor(this.expiresAt - now));
      if (rem <= 0) {
        clearInterval(this.countdownTimer);
        this.countdownTimer = null;
        text.textContent = 'Expired';
        this.sessionValid = false;
        if (window.toast) window.toast.show('Your AquaMusic session has expired.', 'warning');
        this.showGuestRequestModal();
        return;
      }

      const hours = Math.floor(rem / 3600);
      const mins = Math.floor((rem % 3600) / 60);
      const secs = rem % 60;

      let fmt = '';
      if (hours > 0) {
        fmt = `${hours}h ${mins < 10 ? '0' : ''}${mins}m`;
      } else {
        fmt = `${mins}m ${secs < 10 ? '0' : ''}${secs}s`;
      }
      text.textContent = `⏳ ${fmt}`;
    };

    updateDisplay();
    this.countdownTimer = setInterval(updateDisplay, 1000);
  }

  // ── Host (Admin) Polling for Pending Requests ──────────────────────────────
  startAdminPolling() {
    if (this.adminPollTimer) clearInterval(this.adminPollTimer);
    this.checkPendingRequests();
    this.adminPollTimer = setInterval(() => this.checkPendingRequests(), 4000);
  }

  async checkPendingRequests() {
    const modal = document.getElementById('modal-host-approval');
    if (modal && modal.style.display === 'block') {
      return; // Already showing an approval dialog
    }

    try {
      const data = await window.api.getPendingAccessRequests();
      const list = data.pending || [];
      if (list.length > 0) {
        this.currentPendingRequest = list[0];
        this.showHostApprovalModal(this.currentPendingRequest);
      }
    } catch (e) {}
  }

  showHostApprovalModal(req) {
    const overlay = document.getElementById('modal-overlay');
    const modal = document.getElementById('modal-host-approval');
    const ipEl = document.getElementById('host-approval-ip');
    if (ipEl) ipEl.textContent = req.ip;

    if (overlay) overlay.classList.add('show');
    if (modal) {
      modal.style.display = 'block';
      if (window.lucide) window.lucide.createIcons({ container: modal });
      if (window.dialog) window.dialog.activeModal = modal;
    }
  }

  hideHostApprovalModal() {
    const modal = document.getElementById('modal-host-approval');
    if (modal) modal.style.display = 'none';
    const overlay = document.getElementById('modal-overlay');
    if (overlay) overlay.classList.remove('show');
    this.currentPendingRequest = null;
  }

  async approvePending() {
    if (!this.currentPendingRequest) return;
    const durSelect = document.getElementById('host-approval-duration');
    const duration = durSelect ? durSelect.value : 'lifetime';
    const reqId = this.currentPendingRequest.id;

    try {
      await window.api.decideAccessRequest(reqId, 'approve', duration);
      if (window.toast) {
        window.toast.show(`Access granted to ${this.currentPendingRequest.ip} (${duration}).`, 'success');
      }
      this.hideHostApprovalModal();
    } catch (e) {
      if (window.toast) window.toast.show('Failed to approve request.', 'error');
    }
  }

  async denyPending() {
    if (!this.currentPendingRequest) return;
    const reqId = this.currentPendingRequest.id;
    try {
      await window.api.decideAccessRequest(reqId, 'deny');
      if (window.toast) {
        window.toast.show(`Access denied for ${this.currentPendingRequest.ip}.`, 'info');
      }
      this.hideHostApprovalModal();
    } catch (e) {
      if (window.toast) window.toast.show('Failed to deny request.', 'error');
    }
  }
}

window.accessManager = new AccessControlManager();

