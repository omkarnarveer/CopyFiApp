(() => {
  "use strict";

  const CHUNK_SIZE = 2 * 1024 * 1024; // 2 MiB resumable chunks (Wi-Fi resilient)
  const PARALLEL_CHUNKS = 3;
  const MAX_CHUNK_RETRIES = 8;
  const CHUNK_TIMEOUT_MS = 45000;
  const THUMB_MAX_BYTES = 15 * 1024 * 1024;

  const $ = (id) => document.getElementById(id);
  const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

  function detectDefaultName() {
    const ua = navigator.userAgent || "";
    if (/iPad/i.test(ua)) return "iPad";
    if (/iPhone/i.test(ua)) return "iPhone";
    if (/Android/i.test(ua)) return "Android Phone";
    if (/Macintosh/i.test(ua)) return "Mac Browser";
    if (/Windows/i.test(ua)) return "Windows Browser";
    return "Web Device";
  }

  function getOrCreateClientId() {
    let cid = localStorage.getItem("copyfi_web_cid");
    if (!cid) {
      const rand = () => Math.random().toString(16).slice(2, 10);
      cid = `wd-${rand()}${rand()}`;
      localStorage.setItem("copyfi_web_cid", cid);
    }
    return cid;
  }

  let pin = new URLSearchParams(location.search).get("pin") || localStorage.getItem("copyfi_pin") || "";
  const clientId = getOrCreateClientId();
  const loadedUiVersion = window.__COPYFI_UI_VER__ || "";
  let pendingUiReload = false;
  let sseRetryTimer = null;
  let curMode = "share"; // "share" | "receive"
  let curShare = null;
  let curPath = "";
  let activeUpload = null; // { tid, files, meta, totalBytes, startIndex, cancelled, paused, xhr, wakeLock }
  let inboxItems = [];
  let expandedInboxIds = new Set();
  let seenInboxIds = new Set();
  let recentSent = [];
  let webEventSource = null;
  let isDisconnected = false;

  function fmtBytes(n) {
    let v = Math.max(0, Number(n || 0));
    const u = ["B", "KB", "MB", "GB", "TB"];
    let i = 0;
    while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
    return i === 0 ? `${Math.round(v)} B` : `${v.toFixed(1)} ${u[i]}`;
  }

  function fmtTime(ts) {
    if (!ts) return "";
    return new Date(ts * 1000).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  }

  function clientName() {
    const inp = $("senderName");
    return (inp && inp.value.trim()) || localStorage.getItem("copyfi_sender_name") || detectDefaultName();
  }

  function hdrs(extra = {}) {
    const h = { ...extra };
    if (pin) h["X-CopyFi-PIN"] = pin;
    const cn = clientName();
    if (cn) h["X-CopyFi-Client"] = encodeURIComponent(cn);
    h["X-CopyFi-Client-Id"] = clientId;
    return h;
  }

  function authQs(prefixAmp = true) {
    const parts = [];
    if (pin) parts.push(`pin=${encodeURIComponent(pin)}`);
    if (clientId) parts.push(`cid=${encodeURIComponent(clientId)}`);
    if (!parts.length) return "";
    return (prefixAmp ? "&" : "?") + parts.join("&");
  }

  function setConnPill(text, color) {
    const el = $("connPill");
    if (!el) return;
    el.textContent = text;
    if (color === "ok") {
      el.style.background = "rgba(22, 163, 74, 0.14)";
      el.style.color = "var(--ok)";
    } else if (color === "warn") {
      el.style.background = "rgba(217, 119, 6, 0.15)";
      el.style.color = "var(--warn)";
    } else if (color === "err") {
      el.style.background = "rgba(220, 38, 38, 0.14)";
      el.style.color = "var(--err)";
    } else {
      el.style.background = "";
      el.style.color = "";
    }
  }

  function sleep(ms) { return new Promise((resolve) => setTimeout(resolve, ms)); }

  function waitForOnline(maxMs = 15000) {
    if (navigator.onLine !== false) return Promise.resolve();
    return new Promise((resolve) => {
      let done = false;
      const finish = () => {
        if (done) return;
        done = true;
        window.removeEventListener("online", finish);
        resolve();
      };
      window.addEventListener("online", finish);
      setTimeout(finish, maxMs);
    });
  }

  async function copyToClipboard(text) {
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(text);
        return true;
      }
    } catch (_) {}
    try {
      const ta = document.createElement("textarea");
      ta.value = text;
      ta.style.position = "fixed";
      ta.style.opacity = "0";
      document.body.appendChild(ta);
      ta.focus();
      ta.select();
      const ok = document.execCommand("copy");
      ta.remove();
      return ok;
    } catch (_) {
      return false;
    }
  }

  function extractFirstUrl(text) {
    const m = String(text || "").match(/https?:\/\/[^\s<>"']+/i);
    return m ? m[0] : "";
  }

  function filePreviewKind(name) {
    const ext = (String(name || "").split(".").pop() || "").toLowerCase();
    if (["jpg", "jpeg", "png", "gif", "webp", "bmp", "svg"].includes(ext)) return "image";
    if (["mp4", "mov", "webm", "m4v"].includes(ext)) return "video";
    if (["mp3", "wav", "m4a", "ogg", "aac", "flac"].includes(ext)) return "audio";
    if (ext === "pdf") return "pdf";
    if (["txt", "md", "json", "csv", "log", "xml", "html", "ini", "py", "js", "css"].includes(ext)) return "text";
    return "";
  }

  // Mode Switcher (Share vs Receive)
  function setMode(mode) {
    curMode = mode === "receive" ? "receive" : "share";
    const isShare = curMode === "share";
    $("tabBtnShare").classList.toggle("active", isShare);
    $("tabBtnReceive").classList.toggle("active", !isShare);
    $("tabBtnShare").setAttribute("aria-selected", String(isShare));
    $("tabBtnReceive").setAttribute("aria-selected", String(!isShare));
    $("panelShare").classList.toggle("hidden", !isShare);
    $("panelReceive").classList.toggle("hidden", isShare);
    if (!isShare) {
      $("incomingBanner").classList.add("hidden");
      loadInbox(false);
      if (curShare) openFolder(curShare.id, curShare.name, curPath);
      else loadShares();
    }
  }

  function updateReceiveBadge() {
    const pendingCount = inboxItems.filter((it) => it.status !== "completed" && it.status !== "dismissed").length;
    const badge = $("receiveBadge");
    if (!badge) return;
    if (pendingCount > 0) {
      badge.textContent = String(pendingCount);
      badge.classList.remove("hidden");
    } else {
      badge.classList.add("hidden");
    }
  }

  function showIncomingAlert(item) {
    if (curMode === "receive") return;
    const banner = $("incomingBanner");
    const txt = $("incomingBannerText");
    if (!banner || !txt) return;
    if (item.kind === "text") {
      txt.textContent = `${item.sender_name || "PC"} sent a text / link`;
    } else {
      const cnt = item.file_count || 1;
      txt.textContent = `${item.sender_name || "PC"} sent ${cnt} file${cnt === 1 ? "" : "s"} (${fmtBytes(item.total_bytes)})`;
    }
    banner.classList.remove("hidden");
  }

  function pushRecentSent(label, detail) {
    recentSent.unshift({ label, detail, ts: Date.now() / 1000 });
    recentSent = recentSent.slice(0, 12);
    const card = $("recentSentCard");
    const list = $("recentSentList");
    if (!card || !list) return;
    card.classList.toggle("hidden", recentSent.length === 0);
    list.innerHTML = recentSent.map((r) => `
      <div class="mini-item">
        <span><strong>${esc(r.label)}</strong> · ${esc(r.detail)}</span>
        <span class="entry-meta">${fmtTime(r.ts)}</span>
      </div>`).join("");
  }

  function checkUiVersion(serverVer) {
    if (!loadedUiVersion || !serverVer || serverVer === loadedUiVersion) return;
    if (activeUpload) {
      pendingUiReload = true;
      return;
    }
    const qs = new URLSearchParams(location.search);
    qs.delete("pair"); // avoid hitting expired QR token after PC restart
    qs.set("_r", String(Date.now()));
    location.replace(`${location.pathname}?${qs.toString()}`);
  }

  function scheduleSseReconnect() {
    if (sseRetryTimer || isDisconnected) return;
    sseRetryTimer = setTimeout(() => {
      sseRetryTimer = null;
      if (!document.hidden && !isDisconnected && !$("mainPanels").classList.contains("hidden")) {
        connectWebEvents();
      }
    }, 3000);
  }

  // Initialization & Live SSE
  function connectWebEvents() {
    if (webEventSource) {
      try { webEventSource.close(); } catch (_) {}
      webEventSource = null;
    }
    if (isDisconnected) return;
    try {
      const es = new EventSource(`/api/web/events${authQs(false)}`);
      webEventSource = es;
      es.addEventListener("hello", (ev) => {
        if (!activeUpload) setConnPill("Live", "ok");
        try {
          const data = JSON.parse(ev.data || "{}");
          checkUiVersion(data.ui_version);
        } catch (_) {}
        loadInbox(false);
        if (curShare) openFolder(curShare.id, curShare.name, curPath);
        else loadShares();
      });
      es.addEventListener("inbox_item", (ev) => {
        try {
          const data = JSON.parse(ev.data || "{}");
          if (data.item && !seenInboxIds.has(data.item.id)) {
            seenInboxIds.add(data.item.id);
            showIncomingAlert(data.item);
            try { if (navigator.vibrate) navigator.vibrate(120); } catch (_) {}
          }
        } catch (_) {}
        loadInbox(false);
      });
      es.addEventListener("inbox_updated", () => loadInbox(false));
      es.addEventListener("shares_updated", () => {
        if (curShare) openFolder(curShare.id, curShare.name, curPath);
        else loadShares();
      });
      es.addEventListener("disconnected", () => {
        handleDisconnected();
      });
      es.addEventListener("web_approval_result", (ev) => {
        try {
          const data = JSON.parse(ev.data || "{}");
          if (data.approved) {
            $("approvalCard").classList.add("hidden");
            $("mainPanels").classList.remove("hidden");
            Promise.all([loadInbox(true), loadShares()]);
          } else {
            $("approvalMsg").textContent = "Connection was declined on the PC.";
            setConnPill("Declined", "err");
          }
        } catch (_) {}
      });
      es.onerror = () => {
        if (!activeUpload && !isDisconnected) setConnPill("Reconnecting…", "warn");
        try { es.close(); } catch (_) {}
        if (webEventSource === es) webEventSource = null;
        scheduleSseReconnect();
      };
    } catch (_) {
      scheduleSseReconnect();
    }
  }

  function handleDisconnected() {
    isDisconnected = true;
    if (webEventSource) {
      try { webEventSource.close(); } catch (_) {}
      webEventSource = null;
    }
    setConnPill("Disconnected", "err");
    $("mainPanels").classList.add("hidden");
    $("pinCard").classList.add("hidden");
    $("disconnectedCard").classList.remove("hidden");
  }

  async function init() {
    const savedName = localStorage.getItem("copyfi_sender_name");
    $("senderName").value = savedName || detectDefaultName();
    $("senderName").addEventListener("change", () => {
      const val = $("senderName").value.trim() || detectDefaultName();
      $("senderName").value = val;
      localStorage.setItem("copyfi_sender_name", val);
      fetch("/api/info", { headers: hdrs() }).catch(() => {});
    });

    // Feature-detect folder picker hint for iOS / Android
    const folderInput = $("folderInput");
    const hasDirPicker = "webkitdirectory" in folderInput;
    const isIos = /iPhone|iPad|iPod/i.test(navigator.userAgent || "");
    if (!hasDirPicker) {
      $("folderHint").textContent = "Folder picker not supported in this browser — select multiple files or a ZIP archive instead.";
    } else if (isIos) {
      $("folderHint").textContent = "iPhone/iPad: choose photos/videos/files directly, or pick a folder from the Files app (iOS 16+).";
    }
    if (navigator.clipboard && typeof navigator.clipboard.readText === "function") {
      $("btnPasteClip").classList.remove("hidden");
    }

    try {
      const res = await fetch("/api/info", { headers: hdrs(), cache: "no-store" });
      const info = await res.json();
      checkUiVersion(info.ui_version);
      const mdnsHint = info.mdns_host ? ` · ${info.mdns_host}` : "";
      $("hostName").textContent = `${info.https_active ? "🔒 " : ""}${info.device_name} · ${info.host}:${info.share_port}${mdnsHint}`;
      if (info.disconnected) {
        handleDisconnected();
        return;
      }
      isDisconnected = false;
      $("disconnectedCard").classList.add("hidden");
      if (info.require_pin && !info.pin_ok) {
        setConnPill("PIN Needed", "warn");
        $("pinCard").classList.remove("hidden");
        $("approvalCard").classList.add("hidden");
        $("mainPanels").classList.add("hidden");
      } else if (info.require_web_approval && !info.approved) {
        setConnPill("Approval Needed", "warn");
        $("pinCard").classList.add("hidden");
        $("mainPanels").classList.add("hidden");
        $("approvalCard").classList.remove("hidden");
        await fetch(`/api/web/approval/request${authQs(false)}`, {
          method: "POST",
          headers: hdrs({ "Content-Type": "application/json" }),
          body: JSON.stringify({ sender_name: clientName(), client_id: clientId }),
        }).catch(() => {});
        connectWebEvents();
      } else {
        setConnPill("Connected", "ok");
        $("pinCard").classList.add("hidden");
        $("approvalCard").classList.add("hidden");
        $("mainPanels").classList.remove("hidden");
        await Promise.all([loadInbox(true), loadShares()]);
        connectWebEvents();
      }
    } catch (_) {
      setConnPill("Offline", "err");
      $("hostName").textContent = "Offline / unreachable";
    }
  }

  async function unlockPin() {
    const val = $("pinInput").value.trim();
    if (!val) return;
    const res = await fetch("/api/pin/verify", {
      method: "POST",
      headers: hdrs({ "Content-Type": "application/json" }),
      body: JSON.stringify({ pin: val, sender_name: clientName() }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok || !data.ok) {
      $("pinErr").textContent = data.error || "Incorrect PIN";
      $("pinErr").classList.remove("hidden");
      return;
    }
    pin = val;
    localStorage.setItem("copyfi_pin", val);
    setConnPill("Connected", "ok");
    $("pinErr").classList.add("hidden");
    $("pinCard").classList.add("hidden");
    $("mainPanels").classList.remove("hidden");
    await Promise.all([loadInbox(true), loadShares()]);
    connectWebEvents();
  }

  // ------------------------------------------------------------------
  // SHARE TAB: Resumable Upload (Files + Folders, Pause / Resume / Cancel)
  // ------------------------------------------------------------------

  function uniquifyMeta(files) {
    const seen = new Set();
    return files.map((f) => {
      const rawRel = (f._relPath || f.webkitRelativePath || f.name || "file").replace(/\\/g, "/");
      let rel = rawRel;
      if (seen.has(rel.toLowerCase())) {
        const slash = rawRel.lastIndexOf("/");
        const dir = slash >= 0 ? rawRel.slice(0, slash + 1) : "";
        const base = slash >= 0 ? rawRel.slice(slash + 1) : rawRel;
        const dot = base.lastIndexOf(".");
        const stem = dot > 0 ? base.slice(0, dot) : base;
        const ext = dot > 0 ? base.slice(dot) : "";
        let idx = 1;
        while (seen.has(`${dir}${stem} (${idx})${ext}`.toLowerCase())) idx++;
        rel = `${dir}${stem} (${idx})${ext}`;
      }
      seen.add(rel.toLowerCase());
      return {
        name: rel.includes("/") ? rel.slice(rel.lastIndexOf("/") + 1) : rel,
        rel_path: rel,
        size: Number(f.size || 0),
      };
    });
  }

  async function readDroppedEntries(dataTransfer) {
    const items = dataTransfer && dataTransfer.items ? Array.from(dataTransfer.items) : [];
    const hasEntryApi = items.some((it) => typeof it.webkitGetAsEntry === "function");
    if (!hasEntryApi) return Array.from(dataTransfer.files || []);
    const out = [];
    async function walkEntry(entry, prefix) {
      if (!entry) return;
      if (entry.isFile) {
        await new Promise((resolve) => {
          entry.file((file) => {
            if (prefix) file._relPath = `${prefix}${file.name}`;
            out.push(file);
            resolve();
          }, () => resolve());
        });
      } else if (entry.isDirectory) {
        const reader = entry.createReader();
        const dirPrefix = `${prefix}${entry.name}/`;
        while (true) {
          const batch = await new Promise((resolve) => {
            reader.readEntries((entries) => resolve(entries || []), () => resolve([]));
          });
          if (!batch.length) break;
          for (const child of batch) await walkEntry(child, dirPrefix);
        }
      }
    }
    for (const it of items) {
      const ent = it.webkitGetAsEntry ? it.webkitGetAsEntry() : null;
      if (ent) await walkEntry(ent, "");
    }
    return out.length ? out : Array.from(dataTransfer.files || []);
  }

  async function acquireWakeLock() {
    try {
      if (navigator.wakeLock && typeof navigator.wakeLock.request === "function") {
        return await navigator.wakeLock.request("screen");
      }
    } catch (_) {}
    return null;
  }

  async function releaseWakeLock(lock) {
    try {
      if (lock && typeof lock.release === "function") await lock.release();
    } catch (_) {}
  }

  function parseXhrError(xhr, fallback) {
    try {
      const obj = JSON.parse(xhr.responseText || "{}");
      if (obj && obj.error) return obj.error;
    } catch (_) {}
    return fallback;
  }

  function setRetryNote(text) {
    const el = $("uploadRetryNote");
    if (!el) return;
    if (text) {
      el.textContent = text;
      el.classList.remove("hidden");
    } else {
      el.textContent = "";
      el.classList.add("hidden");
    }
  }

  function setUploadActions(showPause, showResume, showCancel) {
    const box = $("uploadActs");
    $("btnUploadPause").classList.toggle("hidden", !showPause);
    $("btnUploadResume").classList.toggle("hidden", !showResume);
    $("btnUploadCancel").classList.toggle("hidden", !showCancel);
    box.classList.toggle("hidden", !showPause && !showResume && !showCancel);
  }

  function updateProgressUI(label, loaded, totalBytes, elapsedSec, filesDone, fileCount) {
    const pct = totalBytes > 0 ? Math.min(100, Math.round((loaded / totalBytes) * 100)) : 100;
    const spd = loaded / Math.max(0.1, elapsedSec);
    $("uploadLabel").textContent = label;
    $("uploadPct").textContent = `${pct}%`;
    $("uploadFill").style.width = `${pct}%`;
    const countPart = fileCount > 0 ? ` · ${filesDone}/${fileCount} files` : "";
    $("uploadStats").textContent = `${fmtBytes(loaded)} / ${fmtBytes(totalBytes)} · ${fmtBytes(spd)}/s${countPart}`;
  }

  async function fetchServerStatus(tid, rel, size, markDone = false) {
    const qs = new URLSearchParams({ relpath: rel, size: String(size) });
    if (markDone) qs.set("mark_done", "1");
    const res = await fetch(`/api/transfer/status/${encodeURIComponent(tid)}?${qs}`, {
      headers: hdrs(),
      cache: "no-store",
    });
    if (res.status === 401) throw Object.assign(new Error("PIN required or expired — reload and re-enter PIN"), { fatal: true });
    if (res.status === 404) throw Object.assign(new Error("Transfer session not found on PC"), { fatal: true });
    if (!res.ok) throw new Error(`Status check failed (${res.status})`);
    return await res.json();
  }

  function uploadChunkXhr(ctx, tid, rel, fileSize, offset, chunkBlob, isFinal, onChunkProgress, parallel = false) {
    return new Promise((resolve, reject) => {
      if (ctx.cancelled) return reject(Object.assign(new Error("Upload cancelled"), { cancelled: true }));
      if (ctx.paused) return reject(Object.assign(new Error("Upload paused"), { localPaused: true }));
      const xhr = new XMLHttpRequest();
      ctx.xhrs = ctx.xhrs || new Set();
      ctx.xhrs.add(xhr);
      ctx.xhr = xhr;
      const qs = new URLSearchParams({
        relpath: rel,
        size: String(fileSize),
        offset: String(offset),
        final: isFinal ? "1" : "0",
      });
      if (parallel) qs.set("parallel", "1");
      xhr.open("POST", `/api/transfer/upload/${encodeURIComponent(tid)}?${qs}`);
      xhr.timeout = CHUNK_TIMEOUT_MS;
      xhr.setRequestHeader("Content-Type", "application/octet-stream");
      if (pin) xhr.setRequestHeader("X-CopyFi-PIN", pin);
      const cn = clientName();
      if (cn) xhr.setRequestHeader("X-CopyFi-Client", encodeURIComponent(cn));
      xhr.setRequestHeader("X-CopyFi-Client-Id", clientId);

      xhr.upload.onprogress = (ev) => {
        if (onChunkProgress) onChunkProgress(ev.loaded || 0);
      };
      xhr.onload = () => {
        ctx.xhrs.delete(xhr);
        if (ctx.xhr === xhr) ctx.xhr = null;
        if (xhr.status >= 200 && xhr.status < 300) {
          let data = {};
          try { data = JSON.parse(xhr.responseText || "{}"); } catch (_) {}
          return resolve(data);
        }
        const serverMsg = parseXhrError(xhr, `Upload failed (${xhr.status})`);
        const err = new Error(serverMsg);
        err.status = xhr.status;
        if (xhr.status === 423) err.paused = true;
        if (xhr.status === 409) {
          try {
            const obj = JSON.parse(xhr.responseText || "{}");
            if (typeof obj.offset === "number") err.offsetMismatch = obj.offset;
            else err.cancelledByServer = true;
          } catch (_) {
            err.cancelledByServer = true;
          }
        }
        if (xhr.status === 401 || xhr.status === 404) err.fatal = true;
        reject(err);
      };
      xhr.onerror = () => {
        ctx.xhrs.delete(xhr);
        if (ctx.xhr === xhr) ctx.xhr = null;
        reject(Object.assign(new Error("Network error during upload"), { retryable: true }));
      };
      xhr.ontimeout = () => {
        ctx.xhrs.delete(xhr);
        if (ctx.xhr === xhr) ctx.xhr = null;
        reject(Object.assign(new Error("Upload chunk timed out"), { retryable: true }));
      };
      xhr.onabort = () => {
        ctx.xhrs.delete(xhr);
        if (ctx.xhr === xhr) ctx.xhr = null;
        if (ctx.paused) return reject(Object.assign(new Error("Upload paused"), { localPaused: true }));
        reject(Object.assign(new Error("Upload cancelled"), { cancelled: true }));
      };
      xhr.send(chunkBlob);
    });
  }

  async function runUploadLoop(ctx) {
    const msg = $("uploadMsg");
    msg.classList.add("hidden");
    msg.classList.remove("err");
    setRetryNote("");
    setUploadActions(true, false, true);
    setConnPill("Uploading…", "");

    ctx.cancelled = false;
    ctx.paused = false;
    ctx.wakeLock = await acquireWakeLock();
    const t0 = Date.now();
    let sentThisRun = 0;

    try {
      if (!ctx.tid) {
        $("uploadBox").classList.remove("hidden");
        $("uploadLabel").textContent = "Waiting for PC to choose destination…";
        $("uploadPct").textContent = "0%";
        $("uploadFill").style.width = "0%";
        $("uploadStats").textContent = `${ctx.files.length} file(s) · ${fmtBytes(ctx.totalBytes)}`;

        const offerRes = await fetch("/api/transfer/offer", {
          method: "POST",
          headers: hdrs({ "Content-Type": "application/json" }),
          body: JSON.stringify({
            sender_name: clientName(),
            via_web: true,
            files: ctx.meta,
            total_bytes: ctx.totalBytes,
          }),
        });
        const offerData = await offerRes.json().catch(() => ({}));
        if (!offerRes.ok) throw new Error(offerData.error || `Offer failed (${offerRes.status})`);
        if (!offerData.accepted) throw new Error(offerData.reason || "Transfer declined on PC");
        ctx.tid = offerData.transfer_id;
      } else {
        // Tell PC to clear pause state if we were paused
        await fetch(`/api/transfer/resume/${encodeURIComponent(ctx.tid)}`, {
          method: "POST",
          headers: hdrs({ "Content-Type": "application/json" }),
          body: "{}",
        }).catch(() => {});
      }

      let sentBefore = 0;
      for (let k = 0; k < ctx.startIndex; k++) sentBefore += ctx.meta[k].size;

      for (let i = ctx.startIndex; i < ctx.files.length; i++) {
        if (ctx.cancelled) throw Object.assign(new Error("Upload cancelled"), { cancelled: true });
        if (ctx.paused) throw Object.assign(new Error("Upload paused"), { localPaused: true });
        ctx.startIndex = i;
        const f = ctx.files[i];
        const m = ctx.meta[i];
        const rel = m.rel_path;
        const fileSize = m.size;

        let offset = 0;
        let alreadyDone = false;
        try {
          const st = await fetchServerStatus(ctx.tid, rel, fileSize, true);
          if (st.cancelled) throw Object.assign(new Error("Transfer cancelled on PC"), { fatal: true });
          if (st.paused) {
            setConnPill("Paused", "warn");
            setRetryNote("Paused on PC — waiting to resume…");
            while (!ctx.cancelled && !ctx.paused) {
              await sleep(1500);
              const pst = await fetchServerStatus(ctx.tid, rel, fileSize, true).catch(() => ({ paused: true }));
              if (pst.cancelled) throw Object.assign(new Error("Transfer cancelled on PC"), { fatal: true });
              if (!pst.paused) break;
            }
            setRetryNote("");
            setConnPill("Uploading…", "");
          }
          if (st.completed) alreadyDone = true;
          else if (typeof st.offset === "number" && st.offset > 0 && st.offset < fileSize) offset = st.offset;
        } catch (stErr) {
          if (stErr.fatal || stErr.cancelled || stErr.localPaused) throw stErr;
          offset = 0;
        }

        if (alreadyDone) {
          sentBefore += fileSize;
          updateProgressUI(
            `Skipped ${i + 1}/${ctx.files.length}: ${m.name} (already on PC)`,
            sentBefore, ctx.totalBytes, (Date.now() - t0) / 1000, i + 1, ctx.files.length
          );
          continue;
        }

        if (fileSize === 0) {
          await uploadChunkXhr(ctx, ctx.tid, rel, 0, 0, new Blob([]), true);
          updateProgressUI(
            `Sending ${i + 1}/${ctx.files.length}: ${m.name}`,
            sentBefore, ctx.totalBytes, (Date.now() - t0) / 1000, i + 1, ctx.files.length
          );
          continue;
        }

        // Build remaining chunk queue and pipeline up to PARALLEL_CHUNKS concurrently for fast Wi-Fi transfers
        const chunks = [];
        for (let pos = offset; pos < fileSize; pos += CHUNK_SIZE) {
          chunks.push({ start: pos, end: Math.min(fileSize, pos + CHUNK_SIZE) });
        }
        const useParallel = chunks.length > 1;
        let nextIdx = 0;
        let doneBytesFile = offset;
        const inFlight = new Map();
        let fatalErr = null;

        const reportFileProgress = () => {
          let inflightSum = 0;
          for (const v of inFlight.values()) inflightSum += v;
          const loaded = Math.min(ctx.totalBytes, sentBefore + doneBytesFile + inflightSum);
          const elapsed = (Date.now() - t0) / 1000;
          const spdBytes = Math.max(sentThisRun + inflightSum, 0);
          const pct = ctx.totalBytes > 0 ? Math.min(100, Math.round((loaded / ctx.totalBytes) * 100)) : 100;
          $("uploadLabel").textContent = `Sending ${i + 1}/${ctx.files.length}: ${m.name}`;
          $("uploadPct").textContent = `${pct}%`;
          $("uploadFill").style.width = `${pct}%`;
          $("uploadStats").textContent = `${fmtBytes(loaded)} / ${fmtBytes(ctx.totalBytes)} · ${fmtBytes(spdBytes / Math.max(0.1, elapsed))}/s · ${i}/${ctx.files.length} files`;
        };

        async function uploadWorker() {
          while (!fatalErr && !ctx.cancelled && !ctx.paused) {
            const idx = nextIdx++;
            if (idx >= chunks.length) return;
            const c = chunks[idx];
            const chunkLen = c.end - c.start;
            const chunkBlob = f.slice(c.start, c.end);
            let retries = 0;
            while (true) {
              if (ctx.cancelled) throw Object.assign(new Error("Upload cancelled"), { cancelled: true });
              if (ctx.paused) throw Object.assign(new Error("Upload paused"), { localPaused: true });
              try {
                await uploadChunkXhr(
                  ctx, ctx.tid, rel, fileSize, c.start, chunkBlob, c.end >= fileSize,
                  (chunkLoaded) => {
                    inFlight.set(idx, Math.min(chunkLen, chunkLoaded));
                    reportFileProgress();
                  },
                  useParallel
                );
                inFlight.delete(idx);
                doneBytesFile += chunkLen;
                sentThisRun += chunkLen;
                setRetryNote("");
                setConnPill("Uploading…", "");
                reportFileProgress();
                break;
              } catch (err) {
                inFlight.delete(idx);
                if (err.cancelled || ctx.cancelled || err.localPaused || ctx.paused) throw err;
                if (err.cancelledByServer) throw new Error("Transfer cancelled on PC");
                if (err.fatal) throw err;
                if (err.paused) {
                  setConnPill("Paused", "warn");
                  setRetryNote("Paused on PC — waiting for resume…");
                  while (!ctx.cancelled && !ctx.paused) {
                    await sleep(1500);
                    const pst = await fetchServerStatus(ctx.tid, rel, fileSize, false).catch(() => ({ paused: true }));
                    if (pst.cancelled) throw new Error("Transfer cancelled on PC");
                    if (!pst.paused) break;
                  }
                  setRetryNote("");
                  setConnPill("Uploading…", "");
                  continue;
                }
                retries++;
                if (retries > MAX_CHUNK_RETRIES) {
                  throw new Error(`${err.message} (paused on ${m.name} — tap Resume to continue)`);
                }
                const delayMs = Math.min(8000, 400 * Math.pow(1.65, retries - 1));
                setConnPill("Reconnecting…", "warn");
                setRetryNote(`Connection hiccup on ${m.name} — retrying (${retries}/${MAX_CHUNK_RETRIES})…`);
                await waitForOnline(12000);
                await sleep(delayMs);
              }
            }
          }
        }

        const workers = [];
        const concurrency = useParallel ? Math.min(PARALLEL_CHUNKS, chunks.length) : 1;
        for (let w = 0; w < concurrency; w++) {
          workers.push(uploadWorker().catch((e) => {
            if (!fatalErr) fatalErr = e;
            if (ctx.xhrs) for (const x of Array.from(ctx.xhrs)) { try { x.abort(); } catch (_) {} }
          }));
        }
        await Promise.all(workers);
        if (fatalErr) throw fatalErr;
        sentBefore += fileSize;
      }

      for (let attempt = 0; attempt < 3; attempt++) {
        try {
          const doneRes = await fetch(`/api/transfer/complete/${encodeURIComponent(ctx.tid)}`, {
            method: "POST",
            headers: hdrs({ "Content-Type": "application/json" }),
            body: "{}",
          });
          if (doneRes.ok) break;
        } catch (_) {
          await sleep(500 * (attempt + 1));
        }
      }

      $("uploadFill").style.width = "100%";
      $("uploadPct").textContent = "100%";
      $("uploadLabel").textContent = "Done!";
      $("uploadStats").textContent = `${fmtBytes(ctx.totalBytes)} / ${fmtBytes(ctx.totalBytes)} · ${ctx.files.length}/${ctx.files.length} files`;
      setRetryNote("");
      setUploadActions(false, false, false);
      setConnPill("Live", "ok");
      msg.textContent = `Sent ${ctx.files.length} file(s) (${fmtBytes(ctx.totalBytes)}) successfully!`;
      msg.classList.remove("hidden");
      const firstRoot = ctx.meta[0].rel_path.includes("/") ? ctx.meta[0].rel_path.split("/")[0] : ctx.meta[0].name;
      pushRecentSent(ctx.files.length === 1 ? firstRoot : `${firstRoot} (+${ctx.files.length - 1})`, fmtBytes(ctx.totalBytes));
      activeUpload = null;
    } catch (err) {
      if (err.localPaused || ctx.paused) {
        $("uploadLabel").textContent = "Paused";
        setRetryNote("Upload paused. Tap Resume to continue from the exact saved byte offset.");
        setUploadActions(false, Boolean(ctx.tid), true);
        setConnPill("Paused", "warn");
      } else if (err.cancelled) {
        $("uploadLabel").textContent = "Cancelled";
        setRetryNote("");
        setUploadActions(false, false, false);
        setConnPill("Live", "ok");
        msg.textContent = "Upload cancelled.";
        msg.classList.remove("hidden");
        activeUpload = null;
      } else {
        msg.textContent = err.message;
        msg.classList.add("err");
        msg.classList.remove("hidden");
        $("uploadLabel").textContent = "Stopped";
        setRetryNote("Tap Resume to continue from the saved byte offset.");
        setConnPill("Interrupted", "err");
        setUploadActions(false, Boolean(ctx.tid), true);
      }
    } finally {
      await releaseWakeLock(ctx.wakeLock);
      ctx.wakeLock = null;
      if (pendingUiReload && !activeUpload) {
        pendingUiReload = false;
        checkUiVersion("__force__");
      }
    }
  }

  async function uploadFiles(fileList) {
    const files = Array.from(fileList || []);
    if (!files.length) return;
    if (activeUpload && activeUpload.xhr) {
      activeUpload.cancelled = true;
      try { activeUpload.xhr.abort(); } catch (_) {}
    }
    const meta = uniquifyMeta(files);
    const totalBytes = meta.reduce((acc, f) => acc + f.size, 0);
    activeUpload = {
      tid: "",
      files,
      meta,
      totalBytes,
      startIndex: 0,
      cancelled: false,
      paused: false,
      xhr: null,
      wakeLock: null,
    };
    const fi = $("fileInput");
    const mi = $("mediaInput");
    const foi = $("folderInput");
    if (fi) fi.value = "";
    if (mi) mi.value = "";
    if (foi) foi.value = "";
    await runUploadLoop(activeUpload);
  }

  async function pauseUpload() {
    if (!activeUpload || !activeUpload.tid) return;
    activeUpload.paused = true;
    if (activeUpload.xhrs) for (const x of Array.from(activeUpload.xhrs)) { try { x.abort(); } catch (_) {} }
    if (activeUpload.xhr) {
      try { activeUpload.xhr.abort(); } catch (_) {}
    }
    fetch(`/api/transfer/pause/${encodeURIComponent(activeUpload.tid)}`, {
      method: "POST",
      headers: hdrs({ "Content-Type": "application/json" }),
      body: "{}",
    }).catch(() => {});
  }

  async function resumeUpload() {
    if (!activeUpload || !activeUpload.tid) return;
    await runUploadLoop(activeUpload);
  }

  async function cancelUpload() {
    if (!activeUpload) return;
    const ctx = activeUpload;
    ctx.cancelled = true;
    ctx.paused = false;
    if (ctx.xhrs) for (const x of Array.from(ctx.xhrs)) { try { x.abort(); } catch (_) {} }
    if (ctx.xhr) {
      try { ctx.xhr.abort(); } catch (_) {}
    }
    if (ctx.tid) {
      fetch(`/api/transfer/cancel/${encodeURIComponent(ctx.tid)}?delete=1`, {
        method: "POST",
        headers: hdrs({ "Content-Type": "application/json" }),
        body: "{}",
      }).catch(() => {});
    }
    activeUpload = null;
    $("uploadLabel").textContent = "Cancelled";
    setRetryNote("");
    setUploadActions(false, false, false);
    setConnPill("Live", "ok");
  }

  async function sendClipboard() {
    const text = $("clipText").value.trim();
    const msg = $("clipMsg");
    if (!text) return;
    msg.classList.add("hidden");
    msg.classList.remove("err");
    try {
      const res = await fetch("/api/clipboard/receive", {
        method: "POST",
        headers: hdrs({ "Content-Type": "application/json" }),
        body: JSON.stringify({ text, sender_name: clientName(), via_web: true }),
      });
      const data = await res.json();
      if (!res.ok) throw new Error(data.error || "Failed to send");
      $("clipText").value = "";
      msg.textContent = "Sent to PC clipboard inbox!";
      msg.classList.remove("hidden");
      pushRecentSent("Text / Link", text.length > 42 ? text.slice(0, 42) + "…" : text);
    } catch (err) {
      msg.textContent = err.message;
      msg.classList.add("err");
      msg.classList.remove("hidden");
    }
  }

  // ------------------------------------------------------------------
  // RECEIVE TAB: PC -> Phone Direct Push Inbox
  // ------------------------------------------------------------------

  async function loadInbox(isInitial = false) {
    try {
      const res = await fetch(`/api/web/inbox${authQs(false)}`, { headers: hdrs(), cache: "no-store" });
      if (res.status === 401) { init(); return; }
      const data = await res.json();
      const items = data.items || [];
      if (isInitial) {
        items.forEach((it) => seenInboxIds.add(it.id));
        if (items.some((it) => it.status !== "completed" && it.status !== "dismissed")) {
          showIncomingAlert(items[0]);
        }
      } else {
        for (const it of items) {
          if (!seenInboxIds.has(it.id)) {
            seenInboxIds.add(it.id);
            showIncomingAlert(it);
          }
        }
      }
      inboxItems = items;
      updateReceiveBadge();
      renderInbox();
    } catch (_) {}
  }

  async function decideInbox(itemId, action) {
    try {
      const res = await fetch(`/api/web/inbox/${encodeURIComponent(itemId)}/decide${authQs(false)}`, {
        method: "POST",
        headers: hdrs({ "Content-Type": "application/json" }),
        body: JSON.stringify({ action }),
      });
      if (res.ok) await loadInbox(false);
    } catch (_) {}
  }

  function renderInbox() {
    const area = $("inboxArea");
    if (!area) return;
    if (!inboxItems.length) {
      area.innerHTML = `<div class="empty-tip">Nothing incoming right now. On your PC, click <strong>Send to Phone</strong> (or right-click any file, folder, or drive) to send directly to this phone.</div>`;
      return;
    }

    area.innerHTML = inboxItems.map((it) => {
      if (it.kind === "text") {
        const url = extractFirstUrl(it.text);
        return `
          <div class="inbox-card is-new">
            <div class="inbox-top">
              <div>
                <div class="inbox-title">💬 Text from ${esc(it.sender_name || "PC")}</div>
                <div class="inbox-meta">${fmtTime(it.created_at)}</div>
              </div>
              <span class="inbox-tag">Text / Link</span>
            </div>
            <div class="inbox-text-box">${esc(it.text)}</div>
            <div class="inbox-acts">
              <button type="button" class="btn tiny primary" data-icopy="${esc(it.id)}">Copy Text</button>
              ${url ? `<a class="btn tiny soft" href="${esc(url)}" target="_blank" rel="noopener noreferrer">Open Link</a>` : ""}
              <button type="button" class="btn tiny ghost" data-idecide="${esc(it.id)}" data-iact="dismiss">Dismiss</button>
            </div>
          </div>`;
      }

      const isSingle = it.file_count === 1 && (it.files || []).length === 1;
      const singleFile = isSingle ? it.files[0] : null;
      const groups = it.groups || [];
      const expanded = expandedInboxIds.has(it.id);
      const statusCls = it.status === "completed" ? "ok" : it.status === "downloading" ? "warn" : "";
      const statusLbl = it.status === "completed" ? "Received" : it.status === "downloading" ? "Downloading…" : it.status === "accepted" ? "Accepted" : "Incoming";

      const singleUrl = singleFile
        ? `/api/web/inbox/${encodeURIComponent(it.id)}/file?rel=${encodeURIComponent(singleFile.rel_path)}${authQs(true)}`
        : "";
      const singlePreviewKind = singleFile ? filePreviewKind(singleFile.name) : "";
      const zipAllUrl = `/api/web/inbox/${encodeURIComponent(it.id)}/zip?_=1${authQs(true)}`;

      const groupsHtml = !isSingle && groups.length ? `
        <div class="inbox-groups">
          ${groups.slice(0, 8).map((g) => {
            const gUrl = g.is_dir
              ? `/api/web/inbox/${encodeURIComponent(it.id)}/zip?path=${encodeURIComponent(g.root)}${authQs(true)}`
              : `/api/web/inbox/${encodeURIComponent(it.id)}/file?rel=${encodeURIComponent(g.root)}${authQs(true)}`;
            return `<div class="grp-row">
              <span class="grp-name">${g.is_dir ? "📁" : "📄"} ${esc(g.root)} <span class="inbox-meta">(${g.file_count} · ${fmtBytes(g.total_bytes)})</span></span>
              <a class="btn tiny soft" href="${gUrl}" download>${g.is_dir ? "ZIP" : "Save"}</a>
            </div>`;
          }).join("")}
          ${groups.length > 8 ? `<div class="inbox-meta">+ ${groups.length - 8} more item(s) — tap Browse Files or Download All (ZIP)</div>` : ""}
        </div>` : "";

      const filesHtml = (!isSingle && expanded) ? `
        <div class="inbox-files">
          ${(it.files || []).map((f) => {
            const fUrl = `/api/web/inbox/${encodeURIComponent(it.id)}/file?rel=${encodeURIComponent(f.rel_path)}${authQs(true)}`;
            const pk = filePreviewKind(f.name);
            const thumb = (pk === "image" && Number(f.size || 0) <= THUMB_MAX_BYTES)
              ? `<img class="thumb-img" src="${esc(fUrl)}&inline=1" alt="" loading="lazy" decoding="async" />`
              : "";
            return `<div class="ifile-row">
              ${thumb}
              <div class="ifile-info">
                <div class="ifile-name">${f.downloaded ? "✅ " : ""}${esc(f.rel_path)}</div>
                <div class="ifile-sub">${fmtBytes(f.size)}</div>
              </div>
              <div class="entry-acts">
                ${pk ? `<button type="button" class="btn tiny ghost" data-iprev="${esc(fUrl)}&inline=1" data-iprev-dl="${esc(fUrl)}" data-iprev-name="${esc(f.name)}" data-iprev-kind="${pk}">View</button>` : ""}
                <a class="btn tiny primary" href="${fUrl}" download>Save</a>
              </div>
            </div>`;
          }).join("")}
          ${it.files_truncated ? `<div class="inbox-meta" style="padding:6px 0;">Showing first 5,000 files. Use <strong>Download All (ZIP)</strong> for the full set.</div>` : ""}
        </div>` : "";

      return `
        <div class="inbox-card ${it.status === "completed" ? "is-done" : "is-new"}">
          <div class="inbox-top">
            <div>
              <div class="inbox-title">${isSingle ? "📄" : "📦"} ${esc(it.sender_name || "PC")} · ${it.file_count} item${it.file_count === 1 ? "" : "s"}</div>
              <div class="inbox-meta">${fmtBytes(it.total_bytes)} · ${fmtTime(it.created_at)}</div>
            </div>
            <span class="inbox-tag ${statusCls}">${statusLbl}</span>
          </div>
          ${it.message ? `<div class="inbox-msg">${esc(it.message)}</div>` : ""}
          ${groupsHtml}
          <div class="inbox-acts">
            ${isSingle
              ? `<a class="btn tiny primary" href="${singleUrl}" download data-iaccept="${esc(it.id)}">Download</a>
                 ${singlePreviewKind ? `<button type="button" class="btn tiny soft" data-iprev="${esc(singleUrl)}&inline=1" data-iprev-dl="${esc(singleUrl)}" data-iprev-name="${esc(singleFile.name)}" data-iprev-kind="${singlePreviewKind}">Preview</button>` : ""}`
              : `<a class="btn tiny primary" href="${zipAllUrl}" download data-iaccept="${esc(it.id)}">Download All (ZIP)</a>
                 <button type="button" class="btn tiny soft" data-itoggle="${esc(it.id)}">${expanded ? "Hide Files" : "Browse Files"}</button>`}
            ${it.status !== "completed"
              ? `<button type="button" class="btn tiny ok" data-idecide="${esc(it.id)}" data-iact="complete">Mark Done</button>
                 <button type="button" class="btn tiny danger" data-idecide="${esc(it.id)}" data-iact="decline">Decline</button>`
              : `<button type="button" class="btn tiny ghost" data-idecide="${esc(it.id)}" data-iact="dismiss">Dismiss</button>`}
          </div>
          ${filesHtml}
        </div>`;
    }).join("");

    area.querySelectorAll("button[data-icopy]").forEach((b) => b.addEventListener("click", async () => {
      const it = inboxItems.find((x) => x.id === b.dataset.icopy);
      if (!it) return;
      const ok = await copyToClipboard(it.text || "");
      b.textContent = ok ? "Copied!" : "Select text";
      setTimeout(() => { b.textContent = "Copy Text"; }, 1800);
    }));
    area.querySelectorAll("button[data-idecide]").forEach((b) => b.addEventListener("click", () => {
      decideInbox(b.dataset.idecide, b.dataset.iact);
    }));
    area.querySelectorAll("a[data-iaccept]").forEach((a) => a.addEventListener("click", () => {
      decideInbox(a.dataset.iaccept, "accept");
      setTimeout(() => loadInbox(false), 1800);
    }));
    area.querySelectorAll("button[data-itoggle]").forEach((b) => b.addEventListener("click", () => {
      const id = b.dataset.itoggle;
      if (expandedInboxIds.has(id)) expandedInboxIds.delete(id);
      else expandedInboxIds.add(id);
      renderInbox();
    }));
    area.querySelectorAll("button[data-iprev]").forEach((b) => b.addEventListener("click", () => {
      openPreview(b.dataset.iprevName, b.dataset.iprevKind, b.dataset.iprev, b.dataset.iprevDl);
    }));
  }

  // ------------------------------------------------------------------
  // RECEIVE TAB: Browse, Download, Preview & Upload to Shared PC Folders
  // ------------------------------------------------------------------

  async function uploadToShare(shareId, shareName, targetFolderPath, fileList) {
    const files = Array.from(fileList || []);
    if (!files.length) return;
    const box = $("shareUploadBox");
    box.classList.remove("hidden");
    const totalBytes = files.reduce((a, f) => a + Number(f.size || 0), 0);
    let sentBefore = 0;
    const t0 = Date.now();
    for (let i = 0; i < files.length; i++) {
      const f = files[i];
      const rel = (f._relPath || f.webkitRelativePath || f.name || "file").replace(/\\/g, "/");
      const uq = new URLSearchParams({ path: targetFolderPath || "", relpath: rel, name: f.name });
      $("shareUploadLabel").textContent = `Uploading ${i + 1}/${files.length}: ${rel}`;
      for (let attempt = 0; attempt < 3; attempt++) {
        try {
          const ok = await new Promise((resolve) => {
            const xhr = new XMLHttpRequest();
            xhr.open("POST", `/api/shares/${encodeURIComponent(shareId)}/upload?${uq}`);
            xhr.setRequestHeader("Content-Type", "application/octet-stream");
            if (pin) xhr.setRequestHeader("X-CopyFi-PIN", pin);
            xhr.setRequestHeader("X-CopyFi-Client", encodeURIComponent(clientName()));
            xhr.setRequestHeader("X-CopyFi-Client-Id", clientId);
            xhr.upload.onprogress = (ev) => {
              const loaded = sentBefore + (ev.loaded || 0);
              const pct = totalBytes > 0 ? Math.min(100, Math.round((loaded / totalBytes) * 100)) : 100;
              const spd = loaded / Math.max(0.1, (Date.now() - t0) / 1000);
              $("shareUploadPct").textContent = `${pct}%`;
              $("shareUploadFill").style.width = `${pct}%`;
              $("shareUploadStats").textContent = `${fmtBytes(loaded)} / ${fmtBytes(totalBytes)} · ${fmtBytes(spd)}/s`;
            };
            xhr.onload = () => resolve(xhr.status >= 200 && xhr.status < 300);
            xhr.onerror = () => resolve(false);
            xhr.send(f);
          });
          if (ok) break;
        } catch (_) {
          await sleep(500 * (attempt + 1));
        }
      }
      sentBefore += Number(f.size || 0);
    }
    $("shareUploadLabel").textContent = `Uploaded ${files.length} item(s)!`;
    $("shareUploadPct").textContent = "100%";
    $("shareUploadFill").style.width = "100%";
    setTimeout(() => box.classList.add("hidden"), 2500);
    openFolder(shareId, shareName, targetFolderPath);
  }

  async function loadShares() {
    curShare = null;
    curPath = "";
    const area = $("sharesArea");
    const res = await fetch(`/api/shares${authQs(false)}`, { headers: hdrs(), cache: "no-store" });
    if (res.status === 401) { init(); return; }
    const data = await res.json();
    const shares = data.shares || [];
    if (!shares.length) {
      area.innerHTML = `<div class="empty-tip">No folders or drives are shared on the PC yet.<br><br><strong>Tip:</strong> To send files or folders from PC to this phone, use <strong>Send to Phone</strong> on the PC (they will appear in <strong>Incoming from PC</strong> above), or share a folder/drive from <strong>Local Disks</strong> / <strong>Shared Disks</strong> on the PC.</div>`;
      return;
    }
    area.innerHTML = shares.map((s) => {
      const fUrl = `/api/shares/${encodeURIComponent(s.id)}/file?path=${authQs(true)}`;
      const zUrl = `/api/shares/${encodeURIComponent(s.id)}/zip?path=${authQs(true)}`;
      const pk = s.kind === "file" ? filePreviewKind(s.name) : "";
      const acc = s.access === "full" ? "Full" : s.access === "read_write" ? "R/W" : "Read";
      return `
      <div class="entry">
        <button type="button" class="entry-name" data-sid="${esc(s.id)}" data-sname="${esc(s.name)}" data-skind="${esc(s.kind)}">
          <span>${s.kind === "drive" ? "💾" : s.kind === "file" ? "📄" : "📁"}</span>
          <span>${esc(s.name)} <span class="entry-meta">(${acc})</span></span>
        </button>
        <div class="entry-acts">
          ${pk ? `<button type="button" class="btn tiny ghost" data-sprev="${esc(fUrl)}&inline=1" data-sprev-dl="${esc(fUrl)}" data-sprev-name="${esc(s.name)}" data-sprev-kind="${pk}">View</button>` : ""}
          ${s.kind === "file"
            ? `<a class="btn tiny primary" href="${fUrl}" download>Save</a>`
            : `<a class="btn tiny soft" href="${zUrl}" download>ZIP</a>`}
        </div>
      </div>`;
    }).join("");
    area.querySelectorAll("button[data-sid]").forEach((b) => {
      b.addEventListener("click", () => {
        if (b.dataset.skind === "file") {
          location.href = `/api/shares/${encodeURIComponent(b.dataset.sid)}/file?path=${authQs(true)}`;
        } else {
          openFolder(b.dataset.sid, b.dataset.sname, "");
        }
      });
    });
    area.querySelectorAll("button[data-sprev]").forEach((b) => b.addEventListener("click", () => {
      openPreview(b.dataset.sprevName, b.dataset.sprevKind, b.dataset.sprev, b.dataset.sprevDl);
    }));
  }

  async function openFolder(shareId, shareName, path) {
    curShare = { id: shareId, name: shareName };
    curPath = path;
    const area = $("sharesArea");
    const qs = new URLSearchParams({ path });
    const res = await fetch(`/api/shares/${encodeURIComponent(shareId)}/list?${qs}`, { headers: hdrs(), cache: "no-store" });
    const data = await res.json();
    if (!res.ok) {
      area.innerHTML = `<p class="err-msg">${esc(data.error || "Unable to open folder")}</p><button type="button" class="btn tiny ghost" id="btnBackShares">Back</button>`;
      $("btnBackShares").addEventListener("click", loadShares);
      return;
    }

    const parts = path ? path.split("/").filter(Boolean) : [];
    const crumbs = [`<button type="button" class="btn tiny ghost" data-c="ROOT">All</button>`, `<button type="button" class="btn tiny ghost" data-c="">${esc(shareName)}</button>`];
    parts.forEach((seg, i) => {
      crumbs.push(`<button type="button" class="btn tiny ghost" data-c="${esc(parts.slice(0, i + 1).join("/"))}">${esc(seg)}</button>`);
    });

    const toolbarBtns = [];
    if (data.allow_upload) {
      toolbarBtns.push(`<label class="btn tiny primary">Upload Files<input type="file" id="shareUploadInput" multiple hidden /></label>`);
      toolbarBtns.push(`<label class="btn tiny soft">Upload Folder<input type="file" id="shareFolderInput" webkitdirectory directory multiple hidden /></label>`);
      toolbarBtns.push(`<button type="button" class="btn tiny ghost" id="btnShareMkdir">+ Folder</button>`);
    }
    if (!data.is_single_file) {
      toolbarBtns.push(`<a class="btn tiny soft" href="/api/shares/${encodeURIComponent(shareId)}/zip?path=${encodeURIComponent(path)}${authQs(true)}" download>Download Folder (ZIP)</a>`);
    }

    const rows = (data.entries || []).map((e) => {
      const encPath = encodeURIComponent(e.path);
      const fUrl = `/api/shares/${encodeURIComponent(shareId)}/file?path=${encPath}${authQs(true)}`;
      const zUrl = `/api/shares/${encodeURIComponent(shareId)}/zip?path=${encPath}${authQs(true)}`;
      const pk = !e.is_dir ? filePreviewKind(e.name) : "";
      const iconHtml = (pk === "image" && Number(e.size || 0) <= THUMB_MAX_BYTES)
        ? `<img class="thumb-img" src="${esc(fUrl)}&inline=1" alt="" loading="lazy" decoding="async" />`
        : `<span>${e.is_dir ? "📁" : "📄"}</span>`;
      return `
        <div class="entry">
          <button type="button" class="entry-name" data-epath="${esc(e.path)}" data-isdir="${e.is_dir ? "1" : "0"}">
            ${iconHtml}
            <span>${esc(e.name)}</span>
          </button>
          <span class="entry-meta">${e.is_dir ? "" : fmtBytes(e.size)}</span>
          <div class="entry-acts">
            ${pk ? `<button type="button" class="btn tiny ghost" data-eprev="${esc(fUrl)}&inline=1" data-eprev-dl="${esc(fUrl)}" data-eprev-name="${esc(e.name)}" data-eprev-kind="${pk}">View</button>` : ""}
            ${e.is_dir
              ? `<a class="btn tiny soft" href="${zUrl}" download>ZIP</a>`
              : `<a class="btn tiny primary" href="${fUrl}" download>Save</a>`}
            ${data.allow_delete ? `<button type="button" class="btn tiny danger" data-edel="${esc(e.path)}" data-ename="${esc(e.name)}" title="Delete">×</button>` : ""}
          </div>
        </div>`;
    }).join("") || `<p class="muted" style="margin:8px 0 0;">This folder is empty.</p>`;

    area.innerHTML = `<div class="crumbs">${crumbs.join("")}</div><div class="share-toolbar">${toolbarBtns.join("")}</div>${rows}`;
    area.querySelectorAll("button[data-c]").forEach((b) => b.addEventListener("click", () => {
      if (b.dataset.c === "ROOT") loadShares();
      else openFolder(shareId, shareName, b.dataset.c);
    }));
    area.querySelectorAll("button[data-epath]").forEach((b) => b.addEventListener("click", () => {
      if (b.dataset.isdir === "1") openFolder(shareId, shareName, b.dataset.epath);
      else location.href = `/api/shares/${encodeURIComponent(shareId)}/file?path=${encodeURIComponent(b.dataset.epath)}${authQs(true)}`;
    }));
    area.querySelectorAll("button[data-eprev]").forEach((b) => b.addEventListener("click", () => {
      openPreview(b.dataset.eprevName, b.dataset.eprevKind, b.dataset.eprev, b.dataset.eprevDl);
    }));
    area.querySelectorAll("button[data-edel]").forEach((b) => b.addEventListener("click", async () => {
      if (!confirm(`Delete "${b.dataset.ename}" on the PC?`)) return;
      const r = await fetch(`/api/shares/${encodeURIComponent(shareId)}/delete`, {
        method: "POST",
        headers: hdrs({ "Content-Type": "application/json" }),
        body: JSON.stringify({ path: b.dataset.edel }),
      });
      if (r.ok) openFolder(shareId, shareName, path);
    }));
    const up = $("shareUploadInput");
    if (up) up.addEventListener("change", () => uploadToShare(shareId, shareName, path, up.files));
    const fup = $("shareFolderInput");
    if (fup) fup.addEventListener("change", () => uploadToShare(shareId, shareName, path, fup.files));
    const mk = $("btnShareMkdir");
    if (mk) mk.addEventListener("click", async () => {
      const name = prompt("New folder name:");
      if (!name || !name.trim()) return;
      const r = await fetch(`/api/shares/${encodeURIComponent(shareId)}/mkdir`, {
        method: "POST",
        headers: hdrs({ "Content-Type": "application/json" }),
        body: JSON.stringify({ path, name: name.trim() }),
      });
      if (r.ok) openFolder(shareId, shareName, path);
    });
  }

  // ------------------------------------------------------------------
  // Inline Preview Modal (Android & iOS friendly)
  // ------------------------------------------------------------------

  function openPreview(name, kind, inlineUrl, downloadUrl) {
    $("previewTitle").textContent = name || "Preview";
    $("btnPreviewDownload").href = downloadUrl || inlineUrl;
    $("btnPreviewDownload").setAttribute("download", name || "file");
    const body = $("previewBody");
    const shareBtn = $("btnPreviewShare");
    shareBtn.classList.add("hidden");

    if (kind === "image") {
      body.innerHTML = `<img src="${esc(inlineUrl)}" alt="${esc(name)}" />`;
    } else if (kind === "video") {
      body.innerHTML = `<video src="${esc(inlineUrl)}" controls playsinline></video>`;
    } else if (kind === "audio") {
      body.innerHTML = `<audio src="${esc(inlineUrl)}" controls></audio>`;
    } else if (kind === "pdf") {
      body.innerHTML = `<iframe src="${esc(inlineUrl)}" title="${esc(name)}"></iframe>`;
    } else if (kind === "text") {
      body.innerHTML = `<pre>Loading…</pre>`;
      fetch(inlineUrl, { headers: hdrs() })
        .then((r) => r.text())
        .then((txt) => { body.innerHTML = `<pre>${esc(txt.slice(0, 100000))}</pre>`; })
        .catch(() => { body.innerHTML = `<p class="muted">Unable to preview file. Tap Download instead.</p>`; });
    } else {
      body.innerHTML = `<p class="muted">No inline preview available. Tap Download to save.</p>`;
    }

    // Optional native Share Sheet on secure contexts (iOS/Android Save to Photos / Files)
    if (navigator.share && navigator.canShare && ["image", "video", "audio", "pdf", "text"].includes(kind)) {
      shareBtn.classList.remove("hidden");
      shareBtn.onclick = async () => {
        try {
          const resp = await fetch(downloadUrl || inlineUrl, { headers: hdrs() });
          const blob = await resp.blob();
          const file = new File([blob], name || "file", { type: blob.type || "application/octet-stream" });
          if (navigator.canShare({ files: [file] })) {
            await navigator.share({ files: [file], title: name });
          }
        } catch (_) {}
      };
    }

    $("previewModal").classList.remove("hidden");
  }

  function closePreview() {
    $("previewModal").classList.add("hidden");
    $("previewBody").innerHTML = "";
  }

  // Events
  $("tabBtnShare").addEventListener("click", () => setMode("share"));
  $("tabBtnReceive").addEventListener("click", () => setMode("receive"));
  $("incomingBanner").addEventListener("click", () => setMode("receive"));
  $("btnReconnect").addEventListener("click", () => location.reload());
  $("btnPinUnlock").addEventListener("click", unlockPin);
  $("pinInput").addEventListener("keydown", (e) => e.key === "Enter" && unlockPin());
  $("btnCheckApproval").addEventListener("click", init);
  $("fileInput").addEventListener("change", (e) => uploadFiles(e.target.files));
  $("mediaInput").addEventListener("change", (e) => uploadFiles(e.target.files));
  $("folderInput").addEventListener("change", (e) => uploadFiles(e.target.files));
  $("btnUploadPause").addEventListener("click", pauseUpload);
  $("btnUploadResume").addEventListener("click", resumeUpload);
  $("btnUploadCancel").addEventListener("click", cancelUpload);
  $("btnSendClip").addEventListener("click", sendClipboard);
  $("btnPasteClip").addEventListener("click", async () => {
    try {
      const txt = await navigator.clipboard.readText();
      if (txt) $("clipText").value = txt;
    } catch (_) {}
  });
  $("btnClearSent").addEventListener("click", () => {
    recentSent = [];
    $("recentSentCard").classList.add("hidden");
  });
  $("btnRefreshInbox").addEventListener("click", () => loadInbox(false));
  $("btnRefreshShares").addEventListener("click", () => curShare ? openFolder(curShare.id, curShare.name, curPath) : loadShares());
  $("btnPreviewClose").addEventListener("click", closePreview);
  $("previewModal").addEventListener("click", (e) => { if (e.target === $("previewModal")) closePreview(); });

  const dz = $("dropZone");
  dz.addEventListener("dragover", (e) => { e.preventDefault(); dz.classList.add("drag"); });
  dz.addEventListener("dragleave", () => dz.classList.remove("drag"));
  dz.addEventListener("drop", async (e) => {
    e.preventDefault();
    dz.classList.remove("drag");
    const files = await readDroppedEntries(e.dataTransfer);
    uploadFiles(files);
  });

  // Periodic keep-alive + auto-refresh sync for mobile browsers (especially iOS Safari after screen lock)
  function syncLiveState() {
    if (document.hidden || $("mainPanels").classList.contains("hidden") || isDisconnected) return;
    fetch("/api/info", { headers: hdrs(), cache: "no-store" })
      .then((r) => r.json())
      .then((info) => {
        if (info.disconnected) { handleDisconnected(); return; }
        checkUiVersion(info.ui_version);
      })
      .catch(() => {});
    loadInbox(false);
    if (!webEventSource || webEventSource.readyState !== EventSource.OPEN) {
      if (curShare) openFolder(curShare.id, curShare.name, curPath);
      else loadShares();
      connectWebEvents();
    }
  }
  document.addEventListener("visibilitychange", () => {
    if (!document.hidden) syncLiveState();
  });
  setInterval(syncLiveState, 5000);

  init();
})();
