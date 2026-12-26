(() => {
  "use strict";

  const isTouchDevice = () =>
    window.matchMedia("(pointer: coarse)").matches || "ontouchstart" in window;

  const isMobileViewport = () => window.innerWidth < 640;

  const state = {
    playlists: [],
    currentPlaylist: "",
    channels: [],
    filteredChannels: [],
    groups: [],
    activeGroup: "ALL",
    searchQuery: "",
    activeChannel: null,
    useProxy: true,
    importTab: "paste",
    player: null,
    mpegtsPlayer: null,
    activeEngine: "shaka",
    selectedQualityId: "auto",
    hideControlsTimer: null,
    statsTimer: null,
    isSeeking: false,
    loadStartTs: 0,
  };

  const els = {
    videoFrame: document.getElementById("videoFrame"),
    video: document.getElementById("videoPlayer"),
    hudChno: document.getElementById("hudChno"),
    hudName: document.getElementById("hudName"),
    hudTelemetry: document.getElementById("hudTelemetry"),
    centerPlayBtn: document.getElementById("centerPlayBtn"),

    seekTrack: document.getElementById("seekTrack"),
    seekBuffered: document.getElementById("seekBuffered"),
    seekPlayed: document.getElementById("seekPlayed"),
    seekThumb: document.getElementById("seekThumb"),

    playPauseBtn: document.getElementById("playPauseBtn"),
    prevChBtn: document.getElementById("prevChBtn"),
    nextChBtn: document.getElementById("nextChBtn"),
    muteBtn: document.getElementById("muteBtn"),
    volumeSlider: document.getElementById("volumeSlider"),
    liveBadge: document.getElementById("liveBadge"),
    liveBadgeText: document.getElementById("liveBadgeText"),
    timeDisplay: document.getElementById("timeDisplay"),

    audioMenuAnchor: document.getElementById("audioMenuAnchor"),
    audioMenuBtn: document.getElementById("audioMenuBtn"),
    audioBtnLabel: document.getElementById("audioBtnLabel"),
    audioPopover: document.getElementById("audioPopover"),
    audioMenuList: document.getElementById("audioMenuList"),

    qualityMenuBtn: document.getElementById("qualityMenuBtn"),
    qualityBtnLabel: document.getElementById("qualityBtnLabel"),
    qualityPopover: document.getElementById("qualityPopover"),
    qualityMenuList: document.getElementById("qualityMenuList"),
    sheetBackdrop: document.getElementById("sheetBackdrop"),

    pipBtn: document.getElementById("pipBtn"),
    fullscreenBtn: document.getElementById("fullscreenBtn"),

    stageOverlay: document.getElementById("stageOverlay"),
    overlayContent: document.getElementById("overlayContent"),
    loadingBar: document.getElementById("loadingBar"),
    loadingText: document.getElementById("loadingText"),

    playlistSelect: document.getElementById("playlistSelect"),
    deletePlaylistBtn: document.getElementById("deletePlaylistBtn"),
    proxyToggle: document.getElementById("proxyToggle"),
    openImportBtn: document.getElementById("openImportBtn"),
    openAboutBtn: document.getElementById("openAboutBtn"),
    footerDonateBtn: document.getElementById("footerDonateBtn"),

    npChno: document.getElementById("npChno"),
    npGroup: document.getElementById("npGroup"),
    npStatus: document.getElementById("npStatus"),
    npTitle: document.getElementById("npTitle"),
    quickQualityBtn: document.getElementById("quickQualityBtn"),
    quickQualityLabel: document.getElementById("quickQualityLabel"),
    reloadBtn: document.getElementById("reloadBtn"),

    techQuick: document.getElementById("techQuick"),
    techType: document.getElementById("techType"),
    techDrm: document.getElementById("techDrm"),
    techStats: document.getElementById("techStats"),
    techStartup: document.getElementById("techStartup"),
    techUa: document.getElementById("techUa"),
    techUrl: document.getElementById("techUrl"),

    searchInput: document.getElementById("searchInput"),
    groupBar: document.getElementById("groupBar"),
    channelCount: document.getElementById("channelCount"),
    channelList: document.getElementById("channelList"),

    importModal: document.getElementById("importModal"),
    closeImportBtn: document.getElementById("closeImportBtn"),
    cancelImportBtn: document.getElementById("cancelImportBtn"),
    importForm: document.getElementById("importForm"),
    playlistNameInput: document.getElementById("playlistNameInput"),
    m3uTextInput: document.getElementById("m3uTextInput"),
    m3uFileInput: document.getElementById("m3uFileInput"),
    m3uUrlInput: document.getElementById("m3uUrlInput"),
    xtreamServerInput: document.getElementById("xtreamServerInput"),
    xtreamUserInput: document.getElementById("xtreamUserInput"),
    xtreamPassInput: document.getElementById("xtreamPassInput"),
    xtreamFormatSelect: document.getElementById("xtreamFormatSelect"),
    importError: document.getElementById("importError"),
    submitImportBtn: document.getElementById("submitImportBtn"),

    aboutModal: document.getElementById("aboutModal"),
    closeAboutBtn: document.getElementById("closeAboutBtn"),
    copyStkBtn: document.getElementById("copyStkBtn"),
  };

  function escapeHtml(str) {
    return String(str ?? "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }

  function getInitials(name) {
    const words = String(name || "TV").trim().split(/\s+/);
    if (words.length >= 2) return (words[0][0] + words[1][0]).toUpperCase();
    return words[0].slice(0, 2).toUpperCase();
  }

  function formatTime(sec) {
    if (!Number.isFinite(sec) || sec < 0) return "00:00";
    const total = Math.floor(sec);
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    const pad = (n) => String(n).padStart(2, "0");
    return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`;
  }

  function setStatus(label, kind = "idle") {
    els.npStatus.textContent = label;
    els.npStatus.classList.remove("is-live", "is-error");
    if (kind === "live") els.npStatus.classList.add("is-live");
    if (kind === "error") els.npStatus.classList.add("is-error");
  }

  function showLoading(show, text = "Đang mở luồng...") {
    els.loadingText.textContent = text;
    els.loadingBar.hidden = !show;
  }

  function showOverlay(title, subtitle, isError = false, actionsHtml = "") {
    els.stageOverlay.hidden = false;
    els.overlayContent.className = isError ? "overlay-inner overlay-error" : "overlay-inner";
    els.overlayContent.innerHTML = `
      <p class="overlay-title">${escapeHtml(title)}</p>
      <p class="overlay-sub">${escapeHtml(subtitle)}</p>
      ${actionsHtml ? `<div class="overlay-actions">${actionsHtml}</div>` : ""}
    `;
  }

  function hideOverlay() {
    els.stageOverlay.hidden = true;
  }

  function closePopovers() {
    els.qualityPopover.hidden = true;
    els.qualityMenuBtn.setAttribute("aria-expanded", "false");
    els.audioPopover.hidden = true;
    els.audioMenuBtn.setAttribute("aria-expanded", "false");
    els.sheetBackdrop.hidden = true;
  }

  function openPopover(which) {
    const isQuality = which === "quality";
    const target = isQuality ? els.qualityPopover : els.audioPopover;
    const btn = isQuality ? els.qualityMenuBtn : els.audioMenuBtn;
    const willOpen = target.hidden;
    closePopovers();
    if (willOpen) {
      target.hidden = false;
      btn.setAttribute("aria-expanded", "true");
      if (isMobileViewport()) {
        els.sheetBackdrop.hidden = false;
      }
      clearTimeout(state.hideControlsTimer);
    }
  }

  function revealControls() {
    if (!state.activeChannel) return;
    els.videoFrame.classList.remove("controls-hidden");
    clearTimeout(state.hideControlsTimer);
    const popoverOpen = !els.qualityPopover.hidden || !els.audioPopover.hidden;
    if (!els.video.paused && !popoverOpen) {
      state.hideControlsTimer = setTimeout(() => {
        els.videoFrame.classList.add("controls-hidden");
      }, 2800);
    }
  }

  function syncPlayState() {
    const paused = els.video.paused;
    els.playPauseBtn.querySelector(".icon-play").hidden = !paused;
    els.playPauseBtn.querySelector(".icon-pause").hidden = paused;
    els.centerPlayBtn.hidden = !paused || !state.activeChannel || !els.stageOverlay.hidden;
    if (paused) {
      clearTimeout(state.hideControlsTimer);
      els.videoFrame.classList.remove("controls-hidden");
    } else {
      revealControls();
    }
  }

  function syncVolumeState() {
    const muted = els.video.muted || els.video.volume === 0;
    els.muteBtn.querySelector(".icon-vol-on").hidden = muted;
    els.muteBtn.querySelector(".icon-vol-off").hidden = !muted;
    els.volumeSlider.value = muted ? "0" : String(els.video.volume);
  }

  function syncFullscreenIcon() {
    const isFs = document.fullscreenElement === els.videoFrame;
    els.fullscreenBtn.querySelector(".icon-fs-enter").hidden = isFs;
    els.fullscreenBtn.querySelector(".icon-fs-exit").hidden = !isFs;
  }

  function updateSeekAndTime() {
    if (!state.activeChannel) return;
    if (state.activeEngine !== "shaka" || !state.player) {
      els.liveBadge.hidden = false;
      els.timeDisplay.hidden = true;
      els.liveBadge.classList.add("is-at-live");
      els.liveBadgeText.textContent = "LIVE";
      els.seekPlayed.style.width = "100%";
      els.seekThumb.style.left = "100%";
      els.seekBuffered.style.width = "100%";
      return;
    }

    const isLive = state.player.isLive();
    const range = state.player.seekRange();
    const span = Math.max(0, range.end - range.start);
    const cur = els.video.currentTime;

    if (isLive) {
      els.liveBadge.hidden = false;
      els.timeDisplay.hidden = true;
      const behind = Math.max(0, range.end - cur);
      const atLive = behind < 8;
      els.liveBadge.classList.toggle("is-at-live", atLive);
      els.liveBadgeText.textContent = atLive ? "LIVE" : `-${formatTime(behind)}`;
    } else {
      els.liveBadge.hidden = true;
      els.timeDisplay.hidden = false;
      els.timeDisplay.textContent = `${formatTime(cur - range.start)} / ${formatTime(span)}`;
    }

    if (span > 0.5 && !state.isSeeking) {
      const pct = Math.max(0, Math.min(100, ((cur - range.start) / span) * 100));
      els.seekPlayed.style.width = `${pct}%`;
      els.seekThumb.style.left = `${pct}%`;
      els.seekTrack.setAttribute("aria-valuenow", String(Math.round(pct)));

      if (els.video.buffered.length > 0) {
        const bufEnd = els.video.buffered.end(els.video.buffered.length - 1);
        const bufPct = Math.max(0, Math.min(100, ((bufEnd - range.start) / span) * 100));
        els.seekBuffered.style.width = `${bufPct}%`;
      }
    } else if (isLive) {
      els.seekPlayed.style.width = "100%";
      els.seekThumb.style.left = "100%";
      els.seekBuffered.style.width = "100%";
    }
  }

  function seekToClientX(clientX) {
    if (state.activeEngine !== "shaka" || !state.player) return;
    const range = state.player.seekRange();
    const span = range.end - range.start;
    if (span <= 0.5) return;
    const rect = els.seekTrack.getBoundingClientRect();
    const ratio = Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
    els.video.currentTime = range.start + ratio * span;
    updateSeekAndTime();
  }

  /* ---- Engine Management: Shaka (DASH/HLS) + mpegts.js (FLV/TS/UDP) ---- */
  function destroyMpegts() {
    if (state.mpegtsPlayer) {
      try {
        state.mpegtsPlayer.pause();
        state.mpegtsPlayer.unload();
        state.mpegtsPlayer.detachMediaElement();
        state.mpegtsPlayer.destroy();
      } catch {
        // ignore cleanup error
      }
      state.mpegtsPlayer = null;
    }
  }

  function getBasePlayerConfig() {
    const mobile = isMobileViewport() || isTouchDevice();
    return {
      manifest: {
        dash: {
          ignoreMinBufferTime: true,
          autoCorrectDrift: true,
        },
        retryParameters: {
          maxAttempts: 2,
          baseDelay: 400,
          backoffFactor: 1.5,
          timeout: 10000,
        },
      },
      streaming: {
        lowLatencyMode: true,
        bufferingGoal: mobile ? 6 : 8,
        rebufferingGoal: 0.5,
        bufferBehind: mobile ? 10 : 15,
        segmentPrefetchLimit: 2,
        startAtSegmentBoundary: true,
        inaccurateManifestTolerance: 0,
        retryParameters: {
          maxAttempts: 3,
          baseDelay: 400,
          backoffFactor: 1.5,
          timeout: 12000,
        },
      },
      abr: {
        enabled: true,
        defaultBandwidthEstimate: mobile ? 2_200_000 : 4_500_000,
        switchInterval: 2,
        bandwidthUpgradeTarget: 0.8,
        bandwidthDowngradeTarget: 0.9,
      },
    };
  }

  function initShaka() {
    shaka.polyfill.installAll();
    if (!shaka.Player.isBrowserSupported()) {
      showOverlay(
        "Trình duyệt không hỗ trợ Shaka Player",
        "Hãy dùng Chrome, Edge hoặc Firefox phiên bản mới để phát DASH ClearKey.",
        true
      );
      return false;
    }

    const player = new shaka.Player();
    player.attach(els.video);
    player.configure(getBasePlayerConfig());
    state.player = player;

    player.addEventListener("error", (event) => handlePlayerError(event.detail));
    player.addEventListener("buffering", (event) => {
      if (state.activeEngine !== "shaka") return;
      if (event.buffering) {
        showLoading(true, "Đang nạp bộ đệm...");
      } else {
        showLoading(false);
      }
    });

    player.addEventListener("trackschanged", refreshTrackMenus);
    player.addEventListener("adaptation", () => {
      refreshTrackMenus();
      updateLiveStats();
    });

    const net = player.getNetworkingEngine();

    net.registerRequestFilter((type, request) => {
      if (!state.useProxy || !state.activeChannel) return;
      const cid = encodeURIComponent(state.activeChannel.id);
      request.uris = request.uris.map((uri) => {
        if (!/^https?:\/\//i.test(uri)) {
          return uri;
        }
        if (uri.startsWith(window.location.origin + "/api/proxy") || uri.startsWith("/api/proxy")) {
          return uri;
        }
        return `/api/proxy?url=${encodeURIComponent(uri)}&cid=${cid}`;
      });
    });

    net.registerResponseFilter((type, response) => {
      const origUrl = response.headers && (response.headers["x-original-url"] || response.headers["X-Original-URL"]);
      if (origUrl) {
        response.uri = origUrl;
      }
    });

    return true;
  }

  function handlePlayerError(err) {
    showLoading(false);
    setStatus("Lỗi phát", "error");
    els.centerPlayBtn.hidden = true;

    const code = err && err.code ? `Mã ${err.code}` : (err && err.message ? err.message : "Lỗi luồng");
    let hint = "Luồng có thể đang tạm gián đoạn, bị chặn vùng địa lý hoặc khóa ClearKey đã thay đổi.";

    if (state.activeChannel && state.activeChannel.stream_type === "udp") {
      hint = "Không nhận được gói UDP/RTP từ mạng nội bộ. Kiểm tra đường truyền IPTV/multicast hoặc dùng bản App Android TV.";
    } else if (err && err.category === shaka.util.Error.Category.NETWORK) {
      hint = state.useProxy
        ? "Không kết nối được tới máy chủ nguồn qua Proxy. Thử tải lại hoặc tắt Proxy."
        : "Trình duyệt bị chặn CORS hoặc thiếu User-Agent. Hãy bật chế độ Proxy.";
    } else if (err && err.category === shaka.util.Error.Category.DRM) {
      hint = "Không giải mã được DRM ClearKey. Nếu xem trên điện thoại qua IP mạng LAN, Chrome yêu cầu HTTPS hoặc dùng App APK Android.";
    }

    const toggleLabel = state.useProxy ? "Thử phát trực tiếp" : "Bật Proxy & thử lại";
    showOverlay(
      `Không phát được kênh (${code})`,
      hint,
      true,
      `
        <button type="button" class="btn-primary" id="overlayRetryBtn">Thử tải lại</button>
        <button type="button" class="btn-secondary" id="overlayToggleProxyBtn">${toggleLabel}</button>
      `
    );

    const retryBtn = document.getElementById("overlayRetryBtn");
    const toggleBtn = document.getElementById("overlayToggleProxyBtn");
    if (retryBtn) {
      retryBtn.addEventListener("click", () => {
        if (state.activeChannel) playChannel(state.activeChannel);
      });
    }
    if (toggleBtn) {
      toggleBtn.addEventListener("click", () => {
        state.useProxy = !state.useProxy;
        els.proxyToggle.checked = state.useProxy;
        if (state.activeChannel) playChannel(state.activeChannel);
      });
    }
  }

  function refreshTrackMenus() {
    if (state.activeEngine !== "shaka" || !state.player) {
      els.qualityBtnLabel.textContent = "GỐC";
      els.quickQualityLabel.textContent = "GỐC";
      els.audioMenuAnchor.hidden = true;
      els.qualityMenuList.innerHTML = `<div class="popover-option active"><span>Chất lượng gốc (luồng đơn)</span><span class="popover-sub">LIVE</span></div>`;
      return;
    }

    const variants = state.player.getVariantTracks();
    const activeTrack = variants.find((t) => t.active);

    const byHeight = new Map();
    for (const t of variants) {
      const h = t.height || 0;
      if (!h) continue;
      const prev = byHeight.get(h);
      if (!prev || (t.bandwidth || 0) > (prev.bandwidth || 0)) {
        byHeight.set(h, t);
      }
    }
    const sorted = Array.from(byHeight.values()).sort((a, b) => (b.height || 0) - (a.height || 0));

    let badgeLabel = "AUTO";
    if (state.selectedQualityId === "auto") {
      badgeLabel = activeTrack && activeTrack.height ? `AUTO · ${activeTrack.height}p` : "AUTO";
    } else if (activeTrack && activeTrack.height) {
      badgeLabel = `${activeTrack.height}p`;
    }
    els.qualityBtnLabel.textContent = badgeLabel;
    els.quickQualityLabel.textContent = badgeLabel;
    els.quickQualityBtn.disabled = !state.activeChannel;

    els.qualityMenuList.innerHTML = "";

    const autoBtn = document.createElement("button");
    autoBtn.type = "button";
    autoBtn.className = "popover-option" + (state.selectedQualityId === "auto" ? " active" : "");
    autoBtn.setAttribute("role", "menuitemradio");
    autoBtn.setAttribute("aria-checked", String(state.selectedQualityId === "auto"));
    autoBtn.innerHTML = `
      <span>Tự động (ABR)</span>
      <span class="popover-sub">${activeTrack && activeTrack.height ? activeTrack.height + "p" : "Nhanh nhất"}</span>
    `;
    autoBtn.addEventListener("click", () => {
      state.selectedQualityId = "auto";
      state.player.configure({ abr: { enabled: true } });
      closePopovers();
      refreshTrackMenus();
    });
    els.qualityMenuList.appendChild(autoBtn);

    for (const t of sorted) {
      const isSelected = state.selectedQualityId === String(t.id);
      const mbps = t.bandwidth ? `${(t.bandwidth / 1_000_000).toFixed(1)} Mbps` : "";
      const fps = t.frameRate && t.frameRate >= 45 ? ` · ${Math.round(t.frameRate)}fps` : "";
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "popover-option" + (isSelected ? " active" : "");
      btn.setAttribute("role", "menuitemradio");
      btn.setAttribute("aria-checked", String(isSelected));
      btn.innerHTML = `
        <span>${t.height}p${fps}</span>
        <span class="popover-sub">${mbps}</span>
      `;
      btn.addEventListener("click", () => {
        state.selectedQualityId = String(t.id);
        state.player.configure({ abr: { enabled: false } });
        state.player.selectVariantTrack(t, true);
        closePopovers();
        refreshTrackMenus();
        updateLiveStats();
      });
      els.qualityMenuList.appendChild(btn);
    }

    const langs = state.player.getAudioLanguages();
    if (langs.length > 1) {
      els.audioMenuAnchor.hidden = false;
      const curLang = activeTrack ? activeTrack.language : langs[0];
      els.audioBtnLabel.textContent = (curLang || "AUD").toUpperCase();
      els.audioMenuList.innerHTML = "";
      for (const lang of langs) {
        const isCur = lang === curLang;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "popover-option" + (isCur ? " active" : "");
        btn.setAttribute("role", "menuitemradio");
        btn.setAttribute("aria-checked", String(isCur));
        btn.innerHTML = `<span>${escapeHtml(lang.toUpperCase())}</span><span class="popover-sub">${isCur ? "Đang bật" : ""}</span>`;
        btn.addEventListener("click", () => {
          state.player.selectAudioLanguage(lang);
          closePopovers();
          refreshTrackMenus();
        });
        els.audioMenuList.appendChild(btn);
      }
    } else {
      els.audioMenuAnchor.hidden = true;
    }

    updateLiveStats();
  }

  function updateLiveStats() {
    if (!state.activeChannel) return;
    let w = els.video.videoWidth || 0;
    let h = els.video.videoHeight || 0;
    let bw = "";

    if (state.activeEngine === "shaka" && state.player) {
      const stats = state.player.getStats();
      w = stats.width || w;
      h = stats.height || h;
      if (stats.streamBandwidth) {
        bw = `${(stats.streamBandwidth / 1_000_000).toFixed(2)} Mbps`;
      }
    }

    const resText = w && h ? `${w}×${h}${bw ? " · " + bw : ""}` : bw || "—";
    els.techStats.textContent = resText;

    if (h) {
      els.hudTelemetry.hidden = false;
      els.hudTelemetry.textContent = `${h}p${bw ? " · " + bw : ""}`;
    } else {
      els.hudTelemetry.hidden = true;
    }
  }

  async function playWithMpegts(channel, mediaType, sourceUrl) {
    if (typeof window.mpegts === "undefined" || !window.mpegts.isSupported()) {
      handlePlayerError({ message: "Trình duyệt không hỗ trợ mpegts.js" });
      return;
    }

    if (state.player) {
      await state.player.unload();
      await state.player.detach();
    }
    destroyMpegts();
    state.activeEngine = "mpegts";

    const mPlayer = window.mpegts.createPlayer(
      {
        type: mediaType,
        isLive: true,
        url: sourceUrl,
      },
      {
        enableWorker: true,
        liveBufferLatencyChasing: true,
        liveBufferLatencyMaxLatency: 2.5,
        liveBufferLatencyMinRemain: 0.6,
        lazyLoad: false,
      }
    );

    state.mpegtsPlayer = mPlayer;
    mPlayer.attachMediaElement(els.video);

    mPlayer.on(window.mpegts.Events.ERROR, (errType, errDetail) => {
      handlePlayerError({ message: `${errType}: ${errDetail}` });
    });

    mPlayer.on(window.mpegts.Events.MEDIA_INFO, () => {
      const elapsedSec = ((performance.now() - state.loadStartTs) / 1000).toFixed(2);
      showLoading(false);
      setStatus(`Đang phát · ${elapsedSec}s`, "live");
      els.techStartup.textContent = `${elapsedSec} giây`;
      refreshTrackMenus();
      updateLiveStats();
    });

    mPlayer.load();
    els.video.play().catch(() => syncPlayState());
  }

  async function playChannel(channel) {
    state.activeChannel = channel;
    state.selectedQualityId = "auto";
    state.loadStartTs = performance.now();
    closePopovers();
    els.videoFrame.classList.remove("is-idle");
    renderChannelList();

    const chLabel = channel.chno ? `CH ${channel.chno}` : "TV";
    els.npChno.textContent = chLabel;
    els.npGroup.textContent = channel.group || "Chưa phân loại";
    els.npTitle.textContent = channel.name;
    els.hudChno.textContent = chLabel;
    els.hudName.textContent = channel.name;
    els.reloadBtn.disabled = false;
    els.quickQualityBtn.disabled = false;

    const stype = (channel.stream_type || "unknown").toLowerCase();
    const useMpegts = stype === "flv" || stype === "ts" || stype === "udp";
    const keyCount = channel.clear_keys ? Object.keys(channel.clear_keys).length : 0;
    const drmLabel =
      channel.license_type === "clearkey"
        ? `ClearKey (${keyCount} khóa)`
        : channel.license_type
        ? channel.license_type.toUpperCase()
        : "Không mã hóa";

    els.techType.textContent = `${stype.toUpperCase()} · ${useMpegts ? "mpegts.js" : "Shaka"} (${state.useProxy || stype === "udp" ? "Proxy" : "Trực tiếp"})`;
    els.techDrm.textContent = drmLabel;
    els.techUa.textContent = (channel.headers && channel.headers["User-Agent"]) || "Mặc định";
    els.techUrl.textContent = channel.url;
    els.techStats.textContent = "Đang đo...";
    els.techStartup.textContent = "Đang mở...";
    els.techQuick.textContent = `${stype.toUpperCase()} · ${drmLabel}`;
    els.qualityBtnLabel.textContent = useMpegts ? "GỐC" : "AUTO";
    els.quickQualityLabel.textContent = useMpegts ? "GỐC" : "AUTO";

    hideOverlay();
    setStatus("Đang mở...", "idle");
    showLoading(true, `Đang mở ${channel.name}...`);
    revealControls();

    if (useMpegts) {
      let srcUrl = channel.url;
      let mediaType = stype === "flv" ? "flv" : "mpegts";
      if (stype === "udp") {
        srcUrl = `/api/udp?url=${encodeURIComponent(channel.url)}`;
        mediaType = "mpegts";
      } else if (state.useProxy) {
        srcUrl = `/api/proxy?url=${encodeURIComponent(channel.url)}&cid=${encodeURIComponent(channel.id)}`;
      }
      await playWithMpegts(channel, mediaType, srcUrl);
      return;
    }

    if (!state.player) return;

    try {
      if (state.activeEngine !== "shaka") {
        destroyMpegts();
        await state.player.attach(els.video);
        state.activeEngine = "shaka";
      }

      const drmConfig = { clearKeys: {}, servers: {} };
      if (channel.clear_keys && Object.keys(channel.clear_keys).length > 0) {
        drmConfig.clearKeys = channel.clear_keys;
      }
      if (channel.license_type === "widevine" && channel.license_url) {
        drmConfig.servers["com.widevine.alpha"] = channel.license_url;
      }

      state.player.configure({
        drm: drmConfig,
        abr: { enabled: true },
      });

      await state.player.load(channel.url);
      const elapsedSec = ((performance.now() - state.loadStartTs) / 1000).toFixed(2);
      showLoading(false);
      setStatus(`Đang phát · ${elapsedSec}s`, "live");
      els.techStartup.textContent = `${elapsedSec} giây`;
      refreshTrackMenus();

      els.video.play().catch(() => {
        syncPlayState();
      });
    } catch (err) {
      if (err && err.code === 7000) return;
      handlePlayerError(err);
    }
  }

  /* ---- Playlist & Channel Rail ---- */
  function renderGroups() {
    els.groupBar.innerHTML = "";
    const allGroups = ["ALL", ...state.groups];

    for (const grp of allGroups) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "group-chip" + (state.activeGroup === grp ? " active" : "");
      btn.textContent = grp === "ALL" ? `Tất cả (${state.channels.length})` : grp;
      btn.setAttribute("role", "tab");
      btn.setAttribute("aria-selected", String(state.activeGroup === grp));
      btn.addEventListener("click", () => {
        state.activeGroup = grp;
        applyFilter();
        renderGroups();
      });
      els.groupBar.appendChild(btn);
    }
  }

  function applyFilter() {
    const q = state.searchQuery.trim().toLowerCase();
    state.filteredChannels = state.channels.filter((ch) => {
      if (state.activeGroup !== "ALL" && ch.group !== state.activeGroup) return false;
      if (!q) return true;
      return (
        ch.name.toLowerCase().includes(q) ||
        (ch.chno && ch.chno.toLowerCase().includes(q)) ||
        (ch.group && ch.group.toLowerCase().includes(q))
      );
    });
    renderChannelList();
  }

  function renderChannelList() {
    els.channelCount.textContent = `${state.filteredChannels.length} kênh`;
    els.channelList.innerHTML = "";

    if (state.filteredChannels.length === 0) {
      const li = document.createElement("li");
      li.className = "empty-state";
      li.textContent = "Không tìm thấy kênh nào khớp bộ lọc.";
      els.channelList.appendChild(li);
      return;
    }

    for (const ch of state.filteredChannels) {
      const isActive = state.activeChannel && state.activeChannel.id === ch.id;
      const li = document.createElement("li");
      li.className = "channel-item" + (isActive ? " active" : "");
      li.setAttribute("role", "option");
      li.setAttribute("aria-selected", String(Boolean(isActive)));
      li.tabIndex = 0;

      const logoWrap = document.createElement("div");
      logoWrap.className = "channel-logo";
      if (ch.logo) {
        const img = document.createElement("img");
        img.src = ch.logo;
        img.alt = ch.name;
        img.loading = "lazy";
        img.referrerPolicy = "no-referrer";
        img.onerror = () => {
          logoWrap.textContent = getInitials(ch.name);
        };
        logoWrap.appendChild(img);
      } else {
        logoWrap.textContent = getInitials(ch.name);
      }

      const info = document.createElement("div");
      info.className = "channel-info";
      info.innerHTML = `
        <div class="channel-name">${escapeHtml(ch.name)}</div>
        <div class="channel-meta">
          ${ch.chno ? `<span class="channel-chno">${escapeHtml(ch.chno)}</span>` : ""}
          <span>${escapeHtml(ch.group)}</span>
        </div>
      `;

      const badge = document.createElement("span");
      badge.className = "channel-badge";
      badge.textContent = ch.license_type === "clearkey" ? "CK" : (ch.stream_type || "TV");

      li.appendChild(logoWrap);
      li.appendChild(info);
      li.appendChild(badge);

      const activate = () => playChannel(ch);
      li.addEventListener("click", activate);
      li.addEventListener("keydown", (e) => {
        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          activate();
        }
      });

      els.channelList.appendChild(li);
    }
  }

  async function loadPlaylists(selectName = null) {
    const res = await fetch("/api/playlists");
    const data = await res.json();
    state.playlists = data.playlists || [];

    els.playlistSelect.innerHTML = "";
    for (const name of state.playlists) {
      const opt = document.createElement("option");
      opt.value = name;
      opt.textContent = name;
      els.playlistSelect.appendChild(opt);
    }

    const target = selectName && state.playlists.includes(selectName) ? selectName : data.default;
    if (target) {
      els.playlistSelect.value = target;
      await loadChannels(target);
    }
  }

  async function loadChannels(playlistName) {
    state.currentPlaylist = playlistName;
    els.deletePlaylistBtn.hidden = playlistName === "default.m3u";

    const res = await fetch(`/api/channels?playlist=${encodeURIComponent(playlistName)}`);
    if (!res.ok) {
      state.channels = [];
      state.groups = [];
      applyFilter();
      renderGroups();
      return;
    }
    const data = await res.json();
    state.channels = data.channels || [];
    state.groups = data.groups || [];
    state.activeGroup = "ALL";
    renderGroups();
    applyFilter();
  }

  function stepChannel(delta) {
    if (state.filteredChannels.length === 0) return;
    if (!state.activeChannel) {
      playChannel(state.filteredChannels[0]);
      return;
    }
    const idx = state.filteredChannels.findIndex((c) => c.id === state.activeChannel.id);
    const nextIdx = (idx + delta + state.filteredChannels.length) % state.filteredChannels.length;
    playChannel(state.filteredChannels[nextIdx]);
  }

  function togglePlayPause() {
    if (!state.activeChannel) return;
    if (els.video.paused) {
      els.video.play().catch(() => {});
    } else {
      els.video.pause();
    }
  }

  async function toggleFullscreen() {
    try {
      if (document.fullscreenElement === els.videoFrame) {
        await document.exitFullscreen();
        if (screen.orientation && screen.orientation.unlock) {
          screen.orientation.unlock();
        }
      } else {
        await els.videoFrame.requestFullscreen();
        if (isTouchDevice() && screen.orientation && screen.orientation.lock) {
          screen.orientation.lock("landscape").catch(() => {});
        }
      }
    } catch {
      if (els.video.webkitEnterFullscreen) {
        els.video.webkitEnterFullscreen();
      }
    }
  }

  function bindEvents() {
    els.video.addEventListener("play", syncPlayState);
    els.video.addEventListener("pause", syncPlayState);
    els.video.addEventListener("volumechange", syncVolumeState);
    els.video.addEventListener("timeupdate", updateSeekAndTime);
    els.video.addEventListener("progress", updateSeekAndTime);

    els.video.addEventListener("click", () => {
      if (!els.qualityPopover.hidden || !els.audioPopover.hidden) {
        closePopovers();
        return;
      }
      if (isTouchDevice() && els.videoFrame.classList.contains("controls-hidden")) {
        revealControls();
        return;
      }
      togglePlayPause();
    });
    els.video.addEventListener("dblclick", toggleFullscreen);

    els.centerPlayBtn.addEventListener("click", togglePlayPause);
    els.playPauseBtn.addEventListener("click", togglePlayPause);
    els.prevChBtn.addEventListener("click", () => stepChannel(-1));
    els.nextChBtn.addEventListener("click", () => stepChannel(1));

    els.muteBtn.addEventListener("click", () => {
      els.video.muted = !els.video.muted;
      if (!els.video.muted && els.video.volume === 0) {
        els.video.volume = 0.7;
      }
    });

    els.volumeSlider.addEventListener("input", () => {
      const val = parseFloat(els.volumeSlider.value);
      els.video.volume = val;
      els.video.muted = val === 0;
    });

    els.liveBadge.addEventListener("click", () => {
      if (state.activeEngine === "shaka" && state.player) {
        const range = state.player.seekRange();
        if (range.end > 0) {
          els.video.currentTime = Math.max(range.start, range.end - 0.8);
          if (els.video.paused) els.video.play().catch(() => {});
        }
      }
    });

    els.seekTrack.addEventListener("pointerdown", (e) => {
      state.isSeeking = true;
      els.seekTrack.setPointerCapture(e.pointerId);
      seekToClientX(e.clientX);
    });
    els.seekTrack.addEventListener("pointermove", (e) => {
      if (state.isSeeking) seekToClientX(e.clientX);
    });
    els.seekTrack.addEventListener("pointerup", () => {
      state.isSeeking = false;
    });

    els.qualityMenuBtn.addEventListener("click", (e) => {
      e.stopPropagation();
      openPopover("quality");
    });

    els.quickQualityBtn.addEventListener("click", (e) => {
      e.stopPropagation();
      openPopover("quality");
    });

    els.audioMenuBtn.addEventListener("click", (e) => {
      e.stopPropagation();
      openPopover("audio");
    });

    els.sheetBackdrop.addEventListener("click", closePopovers);
    document.querySelectorAll("[data-close-popover]").forEach((btn) => {
      btn.addEventListener("click", closePopovers);
    });

    document.addEventListener("click", (e) => {
      if (!e.target.closest(".menu-anchor") && !e.target.closest("#quickQualityBtn")) {
        closePopovers();
      }
    });

    els.pipBtn.addEventListener("click", async () => {
      if (!document.pictureInPictureEnabled) return;
      try {
        if (document.pictureInPictureElement) {
          await document.exitPictureInPicture();
        } else {
          await els.video.requestPictureInPicture();
        }
      } catch {
        // ignore
      }
    });

    els.fullscreenBtn.addEventListener("click", toggleFullscreen);
    document.addEventListener("fullscreenchange", syncFullscreenIcon);

    els.videoFrame.addEventListener("mousemove", revealControls);
    els.videoFrame.addEventListener("touchstart", revealControls, { passive: true });
    els.videoFrame.addEventListener("mouseleave", () => {
      if (!els.video.paused && els.qualityPopover.hidden && els.audioPopover.hidden) {
        els.videoFrame.classList.add("controls-hidden");
      }
    });

    els.playlistSelect.addEventListener("change", () => loadChannels(els.playlistSelect.value));

    els.deletePlaylistBtn.addEventListener("click", async () => {
      if (!state.currentPlaylist || state.currentPlaylist === "default.m3u") return;
      if (!confirm(`Xóa danh sách "${state.currentPlaylist}"?`)) return;
      const res = await fetch(`/api/playlists/${encodeURIComponent(state.currentPlaylist)}`, { method: "DELETE" });
      if (res.ok) await loadPlaylists("default.m3u");
    });

    els.proxyToggle.addEventListener("change", () => {
      state.useProxy = els.proxyToggle.checked;
      if (state.activeChannel) playChannel(state.activeChannel);
    });

    els.reloadBtn.addEventListener("click", () => {
      if (state.activeChannel) playChannel(state.activeChannel);
    });

    els.searchInput.addEventListener("input", () => {
      state.searchQuery = els.searchInput.value;
      applyFilter();
    });

    // About & Donate Modal
    const openAbout = () => els.aboutModal.showModal();
    els.openAboutBtn.addEventListener("click", openAbout);
    els.footerDonateBtn.addEventListener("click", openAbout);
    els.closeAboutBtn.addEventListener("click", () => els.aboutModal.close());
    els.copyStkBtn.addEventListener("click", async () => {
      try {
        await navigator.clipboard.writeText("0325456250");
        els.copyStkBtn.textContent = "Đã sao chép!";
        setTimeout(() => {
          els.copyStkBtn.textContent = "Sao chép STK";
        }, 1800);
      } catch {
        els.copyStkBtn.textContent = "0325456250";
      }
    });

    // Import Modal
    els.openImportBtn.addEventListener("click", () => {
      els.importError.hidden = true;
      els.importModal.showModal();
    });

    const closeModal = () => els.importModal.close();
    els.closeImportBtn.addEventListener("click", closeModal);
    els.cancelImportBtn.addEventListener("click", closeModal);

    document.querySelectorAll(".tab-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        const tab = btn.dataset.tab;
        state.importTab = tab;
        document.querySelectorAll(".tab-btn").forEach((b) => {
          b.classList.toggle("active", b === btn);
          b.setAttribute("aria-selected", String(b === btn));
        });
        document.querySelectorAll(".tab-panel").forEach((panel) => {
          panel.hidden = panel.id !== `tab-${tab}`;
        });
      });
    });

    els.importForm.addEventListener("submit", async (e) => {
      e.preventDefault();
      els.importError.hidden = true;
      els.submitImportBtn.disabled = true;

      try {
        let res;
        const name = els.playlistNameInput.value.trim() || "custom";

        if (state.importTab === "xtream") {
          const server = els.xtreamServerInput.value.trim();
          const username = els.xtreamUserInput.value.trim();
          const password = els.xtreamPassInput.value.trim();
          const format = els.xtreamFormatSelect.value;
          if (!server || !username || !password) {
            throw new Error("Hãy nhập đủ Server URL, Username và Password Xtream Codes.");
          }
          res = await fetch("/api/xtream/import", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ name: name === "custom" ? "xtream" : name, server, username, password, format }),
          });
        } else if (state.importTab === "file") {
          const file = els.m3uFileInput.files[0];
          if (!file) throw new Error("Hãy chọn một tệp .m3u hoặc .m3u8.");
          const fd = new FormData();
          fd.append("file", file);
          fd.append("name", name === "custom" ? file.name : name);
          res = await fetch("/api/playlists/import", { method: "POST", body: fd });
        } else if (state.importTab === "url") {
          const url = els.m3uUrlInput.value.trim();
          if (!url) throw new Error("Hãy nhập đường dẫn URL của danh sách M3U.");
          res = await fetch("/api/playlists/import", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ name, url }),
          });
        } else {
          const content = els.m3uTextInput.value.trim();
          if (!content) throw new Error("Hãy dán nội dung M3U, UDP hoặc link + ClearKey.");
          res = await fetch("/api/playlists/import", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ name, content }),
          });
        }

        const data = await res.json();
        if (!res.ok) throw new Error(data.error || "Không thể nhập danh sách.");

        els.importModal.close();
        els.m3uTextInput.value = "";
        els.m3uUrlInput.value = "";
        els.m3uFileInput.value = "";
        await loadPlaylists(data.playlist);
      } catch (err) {
        els.importError.textContent = err.message || "Có lỗi xảy ra khi nhập danh sách.";
        els.importError.hidden = false;
      } finally {
        els.submitImportBtn.disabled = false;
      }
    });

    document.addEventListener("keydown", (e) => {
      if (els.importModal.open || els.aboutModal.open) return;
      const tag = document.activeElement && document.activeElement.tagName;
      if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT") {
        if (e.key === "Escape") document.activeElement.blur();
        return;
      }
      if (e.key === "/") {
        e.preventDefault();
        els.searchInput.focus();
      } else if (e.key === " ") {
        e.preventDefault();
        togglePlayPause();
      } else if (e.key === "ArrowDown" || e.key === "j") {
        e.preventDefault();
        stepChannel(1);
      } else if (e.key === "ArrowUp" || e.key === "k") {
        e.preventDefault();
        stepChannel(-1);
      } else if (e.key === "m" || e.key === "M") {
        els.video.muted = !els.video.muted;
      } else if (e.key === "f" || e.key === "F") {
        toggleFullscreen();
      } else if (e.key === "Escape") {
        closePopovers();
      }
    });

    state.statsTimer = setInterval(updateLiveStats, 3000);
  }

  async function boot() {
    bindEvents();
    syncVolumeState();
    initShaka();
    await loadPlaylists();
  }

  boot();
})();
