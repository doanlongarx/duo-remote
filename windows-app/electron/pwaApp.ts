export interface PwaHostMeta {
  deviceName: string;
  primaryIp: string;
  port: number;
  screenWidth: number;
  screenHeight: number;
  version: string;
}

export function getPwaManifestJson(): string {
  return JSON.stringify(
    {
      name: 'DUO Remote Desktop',
      short_name: 'DUO',
      description: 'Điều khiển Windows từ iOS Safari, Linux và trình duyệt LAN tốc độ 60Hz, không cần Internet.',
      start_url: '/app',
      scope: '/',
      display: 'standalone',
      display_override: ['standalone', 'fullscreen'],
      orientation: 'any',
      background_color: '#0B0B0B',
      theme_color: '#0B0B0B',
      icons: [
        { src: '/pwa/icon-192.png', sizes: '192x192', type: 'image/png', purpose: 'any maskable' },
        { src: '/pwa/icon-512.png', sizes: '512x512', type: 'image/png', purpose: 'any maskable' },
      ],
    },
    null,
    2
  );
}

export function getPwaServiceWorkerJs(): string {
  return `const CACHE = 'duo-pwa-v1';
self.addEventListener('install', (e) => {
  e.waitUntil(caches.open(CACHE).then((c) => c.addAll(['/app', '/pwa/manifest.webmanifest'])).catch(() => {}));
  self.skipWaiting();
});
self.addEventListener('activate', (e) => {
  e.waitUntil(self.clients.claim());
});
self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== 'GET' || url.pathname.startsWith('/api/') || url.pathname.startsWith('/ws/')) return;
  e.respondWith(
    fetch(e.request).catch(() => caches.match(e.request))
  );
});
`;
}

export function getPwaHtml(host: PwaHostMeta): string {
  const safeHost = String(host.deviceName || 'Windows PC').replace(/[<>&"]/g, '');
  const safeVer = String(host.version || '5.4.0').replace(/[<>&"]/g, '');
  return `<!doctype html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<meta name="apple-mobile-web-app-title" content="DUO">
<meta name="mobile-web-app-capable" content="yes">
<meta name="theme-color" content="#0B0B0B">
<link rel="manifest" href="/pwa/manifest.webmanifest">
<link rel="apple-touch-icon" sizes="180x180" href="/apple-touch-icon.png">
<link rel="icon" type="image/png" href="/pwa/icon-192.png">
<title>DUO · ${safeHost}</title>
<style>
  :root {
    --bg: #0B0B0B;
    --surface: #161616;
    --card: #F6F4F0;
    --ink: #FFFFFF;
    --muted: #9E9B94;
    --accent: #D95D24;
    --line: rgba(255,255,255,0.12);
  }
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%;
    overflow: hidden; background: var(--bg); color: var(--ink);
    font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "Segoe UI", Roboto, sans-serif;
    user-select: none; -webkit-user-select: none;
  }
  #app {
    position: fixed; inset: 0; display: flex; flex-direction: column;
    padding-top: env(safe-area-inset-top); padding-bottom: env(safe-area-inset-bottom);
  }
  .topbar {
    display: flex; align-items: center; justify-content: space-between; gap: 8px;
    padding: 8px 12px; background: rgba(15,15,15,0.92);
    border-bottom: 1px solid var(--line); z-index: 20; flex-wrap: wrap;
  }
  .topbar.hidden { display: none; }
  .brand { display: flex; align-items: center; gap: 8px; min-width: 0; }
  .dot { width: 8px; height: 8px; border-radius: 50%; background: #666; flex-shrink: 0; }
  .dot.on { background: var(--accent); box-shadow: 0 0 8px rgba(217,93,36,0.75); }
  .host-title { font-size: 13px; font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .stat-pill {
    font-size: 11px; font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
    color: #D7D4CE; background: rgba(255,255,255,0.08); padding: 3px 8px; border-radius: 99px;
  }
  .controls { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
  .pill {
    border: 1px solid var(--line); background: rgba(255,255,255,0.08); color: #fff;
    border-radius: 999px; padding: 6px 11px; font-size: 11.5px; font-weight: 600;
    cursor: pointer; display: inline-flex; align-items: center; gap: 5px; white-space: nowrap;
  }
  .pill.active { background: var(--accent); border-color: var(--accent); color: #fff; }
  .pill.light { background: #fff; color: #0B0B0B; border-color: #fff; }
  .stage {
    position: relative; flex: 1; background: #000; display: flex;
    align-items: center; justify-content: center; overflow: hidden; touch-action: none;
  }
  canvas#screen {
    max-width: 100%; max-height: 100%; width: 100%; height: 100%;
    object-fit: contain; display: block; touch-action: none;
  }
  .floating-hud-btn {
    position: fixed; right: 12px; top: calc(env(safe-area-inset-top) + 10px);
    z-index: 30; background: rgba(11,11,11,0.78); color: #fff;
    border: 1px solid rgba(255,255,255,0.22); border-radius: 999px;
    padding: 6px 11px; font-size: 11px; font-weight: 700; cursor: pointer;
    backdrop-filter: blur(8px);
  }
  .wait-overlay {
    position: absolute; inset: 0; display: flex; flex-direction: column;
    align-items: center; justify-content: center; gap: 10px; pointer-events: none;
    background: radial-gradient(circle at center, rgba(217,93,36,0.12), transparent 65%);
  }
  .wait-overlay.gone { display: none; }
  .kbd-bar {
    background: rgba(18,18,18,0.96); border-top: 1px solid var(--line);
    padding: 8px 10px; display: none; flex-direction: column; gap: 8px; z-index: 25;
  }
  .kbd-bar.open { display: flex; }
  .kbd-row { display: flex; gap: 6px; overflow-x: auto; padding-bottom: 2px; }
  .kbd-key {
    flex-shrink: 0; border: 1px solid var(--line); background: #262626; color: #fff;
    border-radius: 8px; padding: 7px 10px; font-size: 11.5px; font-weight: 600; cursor: pointer;
  }
  .kbd-key.acc { background: var(--accent); border-color: var(--accent); }
  .text-row { display: flex; gap: 6px; }
  .text-input {
    flex: 1; background: #222; color: #fff; border: 1px solid var(--line);
    border-radius: 99px; padding: 7px 12px; font-size: 13px; outline: none;
  }
  .ios-banner {
    display: none; align-items: center; justify-content: space-between; gap: 8px;
    background: #FFF3EC; color: #0B0B0B; padding: 8px 12px; font-size: 12px; font-weight: 600;
    border-bottom: 1px solid rgba(217,93,36,0.3);
  }
  .ios-banner.show { display: flex; }
  .drawer {
    position: fixed; inset: 0; z-index: 50; background: rgba(0,0,0,0.65);
    display: none; align-items: flex-end; justify-content: center; backdrop-filter: blur(4px);
  }
  .drawer.open { display: flex; }
  .sheet {
    width: min(560px, 100%); max-height: 82vh; overflow-y: auto;
    background: var(--card); color: #0B0B0B; border-radius: 22px 22px 0 0;
    padding: 18px 18px calc(18px + env(safe-area-inset-bottom));
    display: flex; flex-direction: column; gap: 12px;
  }
  .card-item {
    background: #fff; border: 1px solid #E2DDD4; border-radius: 14px;
    padding: 10px 12px; display: flex; align-items: center; justify-content: space-between; gap: 10px;
  }
  .btn-card {
    border: none; background: #0B0B0B; color: #fff; border-radius: 99px;
    padding: 6px 12px; font-size: 11.5px; font-weight: 700; cursor: pointer;
  }
  .btn-card.acc { background: var(--accent); }
</style>
</head>
<body>
<div id="app">
  <div id="iosBanner" class="ios-banner">
    <span>iPhone / iPad: Bấm <strong>Chia sẻ (⎙)</strong> → <strong>Thêm vào MH chính</strong> để chạy toàn màn hình như App.</span>
    <button class="btn-card acc" id="dismissIosBanner">Đã hiểu</button>
  </div>

  <div id="topbar" class="topbar">
    <div class="brand">
      <span id="connDot" class="dot"></span>
      <span class="host-title">DUO · ${safeHost}</span>
      <span id="fpsBadge" class="stat-pill">Đang kết nối...</span>
    </div>
    <div class="controls">
      <button class="pill active" id="modeTouch" title="Chạm trực tiếp vào đúng vị trí">Chạm</button>
      <button class="pill" id="modeTrackpad" title="Vuốt tương đối như bàn rê laptop">Trackpad</button>
      <button class="pill" id="modeLock" title="Khóa chạm — chỉ theo dõi màn hình">Khóa</button>
      <button class="pill" id="btnKbd">Phím</button>
      <button class="pill" id="btnRotate" title="Xoay màn hình Windows">Xoay 90°</button>
      <button class="pill" id="btnQuality">60Hz</button>
      <button class="pill" id="btnMedia">Nhạc · Tệp</button>
      <button class="pill" id="btnHideHud">Ẩn thanh</button>
    </div>
  </div>

  <button id="showHudBtn" class="floating-hud-btn" style="display:none">Hiện DUO · <span id="miniFps">0</span>Hz</button>

  <div id="stage" class="stage">
    <canvas id="screen"></canvas>
    <div id="waitOverlay" class="wait-overlay">
      <div style="width:42px;height:42px;border-radius:50%;border:3px solid rgba(217,93,36,0.28);border-top-color:#D95D24;animation:spin .8s linear infinite"></div>
      <div style="font-size:15px;font-weight:700">Đang kết nối tới ${safeHost} qua LAN...</div>
      <div style="font-size:12px;color:#9E9B94">WebSocket 60Hz nội bộ · Không cần Internet (v${safeVer})</div>
    </div>
  </div>

  <div id="kbdBar" class="kbd-bar">
    <div class="text-row">
      <input id="textSendInput" class="text-input" type="text" placeholder="Nhập chữ (gõ Tiếng Việt / văn bản) rồi nhấn Gửi..." autocomplete="off">
      <button id="textSendBtn" class="kbd-key acc">Gửi chữ</button>
    </div>
    <div class="kbd-row">
      <button class="kbd-key" data-key="Escape">Esc</button>
      <button class="kbd-key" data-key="Tab">Tab</button>
      <button class="kbd-key" data-key="Enter">Enter</button>
      <button class="kbd-key" data-key="Backspace">Backspace</button>
      <button class="kbd-key" data-shortcut="win">Win</button>
      <button class="kbd-key" data-shortcut="alt_tab">Alt+Tab</button>
      <button class="kbd-key" data-shortcut="explorer">Win+E</button>
      <button class="kbd-key" data-shortcut="settings">Win+I</button>
      <button class="kbd-key" data-shortcut="copy">Ctrl+C</button>
      <button class="kbd-key" data-shortcut="paste">Ctrl+V</button>
      <button class="kbd-key" data-shortcut="undo">Ctrl+Z</button>
      <button class="kbd-key" data-key="ArrowLeft">←</button>
      <button class="kbd-key" data-key="ArrowUp">↑</button>
      <button class="kbd-key" data-key="ArrowDown">↓</button>
      <button class="kbd-key" data-key="ArrowRight">→</button>
      <button class="kbd-key" data-shortcut="close">Alt+F4</button>
    </div>
  </div>
</div>

<div id="mediaDrawer" class="drawer">
  <div class="sheet">
    <div style="display:flex;justify-content:space-between;align-items:center">
      <div>
        <div style="font-size:10.5px;font-weight:800;letter-spacing:.08em;color:#D95D24">LAN MEDIA & FILE BRIDGE</div>
        <div style="font-size:18px;font-weight:800">Nhạc Lossless & Truyền Tệp</div>
      </div>
      <button class="btn-card" id="closeDrawerBtn">Đóng</button>
    </div>

    <div class="card-item" style="flex-direction:column;align-items:stretch">
      <div style="display:flex;justify-content:space-between;align-items:center">
        <strong>Gửi tệp từ thiết bị sang Windows</strong>
        <label class="btn-card acc" style="cursor:pointer">
          Chọn tệp gửi
          <input id="fileUploadInput" type="file" multiple style="display:none">
        </label>
      </div>
      <div id="uploadStatus" style="font-size:12px;color:#555">Chọn ảnh, video hoặc tài liệu để đẩy qua Wi-Fi LAN vào thư mục Downloads trên Windows.</div>
    </div>

    <audio id="pwaAudio" controls style="width:100%"></audio>
    <div style="font-size:12px;font-weight:700;color:#5A5751">THƯ VIỆN NHẠC TRÊN WINDOWS (<span id="trackCount">0</span>)</div>
    <div id="musicList" style="display:flex;flex-direction:column;gap:8px"></div>
  </div>
</div>

<style>@keyframes spin { to { transform: rotate(360deg); } }</style>
<script>
(() => {
  if ('serviceWorker' in navigator && window.isSecureContext) {
    navigator.serviceWorker.register('/pwa/sw.js').catch(() => {});
  }

  const ua = navigator.userAgent || '';
  const isIos = /iphone|ipad|ipod/i.test(ua);
  const isStandalone = window.matchMedia('(display-mode: standalone)').matches || window.navigator.standalone === true;
  if (isIos && !isStandalone && !localStorage.getItem('duo_ios_hint_done')) {
    document.getElementById('iosBanner').classList.add('show');
  }
  document.getElementById('dismissIosBanner').onclick = () => {
    document.getElementById('iosBanner').classList.remove('show');
    localStorage.setItem('duo_ios_hint_done', '1');
  };

  const canvas = document.getElementById('screen');
  const ctx = canvas.getContext('2d', { alpha: false });
  const stage = document.getElementById('stage');
  const waitOverlay = document.getElementById('waitOverlay');
  const connDot = document.getElementById('connDot');
  const fpsBadge = document.getElementById('fpsBadge');
  const miniFps = document.getElementById('miniFps');
  const topbar = document.getElementById('topbar');
  const showHudBtn = document.getElementById('showHudBtn');

  let ws = null;
  let mode = 'touch'; // touch | trackpad | lock
  let fpsCount = 0;
  let lastFps = 0;
  let decodingFrame = false;
  let pendingBuf = null;
  let qPreset = 0;
  const presets = [
    { label: '60Hz', maxWidth: 1440, fps: 60, quality: 0.76 },
    { label: '60Hz HD', maxWidth: 1920, fps: 60, quality: 0.80 },
    { label: '30Hz', maxWidth: 1280, fps: 30, quality: 0.68 },
  ];

  function sendMsg(obj) {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(obj));
    }
  }

  function mapClientToNormalized(clientX, clientY) {
    const r = canvas.getBoundingClientRect();
    if (!r.width || !r.height) return { x: 0.5, y: 0.5 };
    const cw = canvas.width || 1920;
    const ch = canvas.height || 1080;
    const aspect = cw / ch;
    const boxAspect = r.width / r.height;
    let drawW = r.width, drawH = r.height, offX = r.left, offY = r.top;
    if (boxAspect > aspect) {
      drawW = r.height * aspect;
      offX = r.left + (r.width - drawW) / 2;
    } else {
      drawH = r.width / aspect;
      offY = r.top + (r.height - drawH) / 2;
    }
    const nx = Math.max(0, Math.min(1, (clientX - offX) / Math.max(1, drawW)));
    const ny = Math.max(0, Math.min(1, (clientY - offY) / Math.max(1, drawH)));
    return { x: nx, y: ny };
  }

  async function renderFrame(buf) {
    if (decodingFrame) { pendingBuf = buf; return; }
    decodingFrame = true;
    try {
      const blob = new Blob([buf], { type: 'image/jpeg' });
      if (typeof createImageBitmap === 'function') {
        const bmp = await createImageBitmap(blob);
        if (canvas.width !== bmp.width || canvas.height !== bmp.height) {
          canvas.width = bmp.width;
          canvas.height = bmp.height;
        }
        ctx.drawImage(bmp, 0, 0);
        bmp.close();
      } else {
        const url = URL.createObjectURL(blob);
        const img = new Image();
        await new Promise((res, rej) => { img.onload = res; img.onerror = rej; img.src = url; });
        if (canvas.width !== img.naturalWidth || canvas.height !== img.naturalHeight) {
          canvas.width = img.naturalWidth;
          canvas.height = img.naturalHeight;
        }
        ctx.drawImage(img, 0, 0);
        URL.revokeObjectURL(url);
      }
      fpsCount++;
      waitOverlay.classList.add('gone');
    } catch {
      // ignore frame decode error
    } finally {
      decodingFrame = false;
      if (pendingBuf) {
        const next = pendingBuf;
        pendingBuf = null;
        void renderFrame(next);
      }
    }
  }

  function connect() {
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const url = proto + '//' + location.host + '/ws/web?role=pwa&name=' + encodeURIComponent(isIos ? 'iPhone/iPad Safari' : navigator.platform || 'Web Browser');
    const sock = new WebSocket(url);
    sock.binaryType = 'arraybuffer';
    ws = sock;

    sock.onopen = () => {
      connDot.classList.add('on');
      fpsBadge.textContent = 'Đã kết nối · 60Hz';
      const p = presets[qPreset];
      sendMsg({ type: 'pwa_config', maxWidth: p.maxWidth, fps: p.fps, quality: p.quality });
    };
    sock.onmessage = (ev) => {
      if (ev.data instanceof ArrayBuffer) {
        void renderFrame(ev.data);
      }
    };
    sock.onclose = () => {
      connDot.classList.remove('on');
      fpsBadge.textContent = 'Đang nối lại...';
      setTimeout(connect, 1200);
    };
  }
  connect();

  setInterval(() => {
    lastFps = fpsCount;
    fpsCount = 0;
    miniFps.textContent = String(lastFps);
    if (ws && ws.readyState === WebSocket.OPEN) {
      fpsBadge.textContent = (canvas.width || 1920) + '×' + (canvas.height || 1080) + ' · ' + lastFps + 'fps';
      sendMsg({ type: 'ping', t: Date.now() });
    }
  }, 1000);

  // Mode buttons
  function setMode(m) {
    mode = m;
    document.getElementById('modeTouch').classList.toggle('active', m === 'touch');
    document.getElementById('modeTrackpad').classList.toggle('active', m === 'trackpad');
    document.getElementById('modeLock').classList.toggle('active', m === 'lock');
  }
  document.getElementById('modeTouch').onclick = () => setMode('touch');
  document.getElementById('modeTrackpad').onclick = () => setMode('trackpad');
  document.getElementById('modeLock').onclick = () => setMode('lock');

  document.getElementById('btnKbd').onclick = () => {
    document.getElementById('kbdBar').classList.toggle('open');
  };
  document.getElementById('btnRotate').onclick = () => {
    sendMsg({ type: 'rotate_screen', rotation: 'next' });
  };
  document.getElementById('btnQuality').onclick = () => {
    qPreset = (qPreset + 1) % presets.length;
    const p = presets[qPreset];
    document.getElementById('btnQuality').textContent = p.label;
    sendMsg({ type: 'pwa_config', maxWidth: p.maxWidth, fps: p.fps, quality: p.quality });
  };
  document.getElementById('btnHideHud').onclick = () => {
    topbar.classList.add('hidden');
    showHudBtn.style.display = 'inline-block';
  };
  showHudBtn.onclick = () => {
    topbar.classList.remove('hidden');
    showHudBtn.style.display = 'none';
  };

  // Touch + Mouse + Trackpad gesture mapping
  let activePointers = new Map();
  let gestureStartTs = 0;
  let movedDist = 0;
  let lastPt = null;
  let twoFingerLastY = null;
  let longPressTimer = null;
  let dragging = false;

  stage.addEventListener('pointerdown', (e) => {
    if (mode === 'lock') return;
    e.preventDefault();
    activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (activePointers.size === 1) {
      gestureStartTs = performance.now();
      movedDist = 0;
      dragging = false;
      lastPt = { x: e.clientX, y: e.clientY };
      if (mode === 'touch') {
        if (e.pointerType === 'mouse' && e.button === 2) {
          const p = mapClientToNormalized(e.clientX, e.clientY);
          sendMsg({ type: 'mouse_button', button: 'right', action: 'click', x: p.x, y: p.y });
          return;
        }
        longPressTimer = setTimeout(() => {
          if (activePointers.size === 1 && movedDist < 10) {
            const p = mapClientToNormalized(e.clientX, e.clientY);
            sendMsg({ type: 'mouse_button', button: 'right', action: 'click', x: p.x, y: p.y });
            movedDist = 999;
          }
        }, 520);
      }
    } else if (activePointers.size === 2) {
      if (longPressTimer) { clearTimeout(longPressTimer); longPressTimer = null; }
      const pts = Array.from(activePointers.values());
      twoFingerLastY = (pts[0].y + pts[1].y) / 2;
    }
  }, { passive: false });

  stage.addEventListener('pointermove', (e) => {
    if (mode === 'lock') return;
    if (!activePointers.has(e.pointerId)) {
      if (e.pointerType === 'mouse') {
        const p = mapClientToNormalized(e.clientX, e.clientY);
        sendMsg({ type: 'mouse_move', x: p.x, y: p.y });
      }
      return;
    }
    e.preventDefault();
    const prev = activePointers.get(e.pointerId);
    activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });

    if (activePointers.size === 2) {
      const pts = Array.from(activePointers.values());
      const midY = (pts[0].y + pts[1].y) / 2;
      if (twoFingerLastY !== null) {
        const dy = midY - twoFingerLastY;
        if (Math.abs(dy) >= 2) {
          const p = mapClientToNormalized(pts[0].x, pts[0].y);
          sendMsg({ type: 'mouse_scroll', dx: 0, dy: Math.round(dy * 3), x: p.x, y: p.y });
          twoFingerLastY = midY;
        }
      }
      movedDist += Math.hypot(e.clientX - prev.x, e.clientY - prev.y);
      return;
    }

    const dx = e.clientX - (lastPt ? lastPt.x : e.clientX);
    const dy = e.clientY - (lastPt ? lastPt.y : e.clientY);
    movedDist += Math.hypot(dx, dy);
    lastPt = { x: e.clientX, y: e.clientY };

    if (mode === 'trackpad') {
      sendMsg({ type: 'mouse_move', relative: true, dx: Math.round(dx * 1.45), dy: Math.round(dy * 1.45) });
    } else if (movedDist > 8) {
      if (longPressTimer) { clearTimeout(longPressTimer); longPressTimer = null; }
      const p = mapClientToNormalized(e.clientX, e.clientY);
      if (!dragging) {
        dragging = true;
        sendMsg({ type: 'touch', action: 'down', x: p.x, y: p.y });
      } else {
        sendMsg({ type: 'touch', action: 'move', x: p.x, y: p.y });
      }
    }
  }, { passive: false });

  stage.addEventListener('pointerup', (e) => {
    if (longPressTimer) { clearTimeout(longPressTimer); longPressTimer = null; }
    const hadTwo = activePointers.size === 2;
    activePointers.delete(e.pointerId);
    if (mode === 'lock') return;
    if (hadTwo && movedDist < 14 && activePointers.size === 1) {
      sendMsg({ type: 'mouse_button', button: 'right', action: 'click' });
      return;
    }
    if (dragging) {
      const p = mapClientToNormalized(e.clientX, e.clientY);
      sendMsg({ type: 'touch', action: 'up', x: p.x, y: p.y });
      dragging = false;
    } else if (movedDist < 10 && performance.now() - gestureStartTs < 500) {
      if (mode === 'trackpad') {
        sendMsg({ type: 'mouse_button', button: 'left', action: 'click' });
      } else if (e.pointerType !== 'mouse' || e.button === 0) {
        const p = mapClientToNormalized(e.clientX, e.clientY);
        sendMsg({ type: 'mouse_button', button: 'left', action: 'click', x: p.x, y: p.y });
      }
    }
    if (activePointers.size === 0) { twoFingerLastY = null; lastPt = null; }
  });

  stage.addEventListener('pointercancel', (e) => {
    if (longPressTimer) { clearTimeout(longPressTimer); longPressTimer = null; }
    activePointers.delete(e.pointerId);
    if (dragging) {
      const p = mapClientToNormalized(e.clientX, e.clientY);
      sendMsg({ type: 'touch', action: 'up', x: p.x, y: p.y });
      dragging = false;
    }
  });

  stage.addEventListener('contextmenu', (e) => e.preventDefault());
  stage.addEventListener('wheel', (e) => {
    if (mode === 'lock') return;
    e.preventDefault();
    const p = mapClientToNormalized(e.clientX, e.clientY);
    sendMsg({ type: 'mouse_scroll', dx: Math.round(-e.deltaX), dy: Math.round(-e.deltaY), x: p.x, y: p.y });
  }, { passive: false });

  // Hardware keyboard passthrough (for iPad Smart Keyboard & Linux browsers)
  window.addEventListener('keydown', (e) => {
    if (document.activeElement && document.activeElement.id === 'textSendInput') return;
    if (mode === 'lock') return;
    e.preventDefault();
    sendMsg({
      type: 'key',
      action: 'down',
      code: e.code,
      key: e.key,
      ctrl: e.ctrlKey,
      alt: e.altKey,
      shift: e.shiftKey,
      meta: e.metaKey,
    });
  });
  window.addEventListener('keyup', (e) => {
    if (document.activeElement && document.activeElement.id === 'textSendInput') return;
    if (mode === 'lock') return;
    e.preventDefault();
    sendMsg({
      type: 'key',
      action: 'up',
      code: e.code,
      key: e.key,
      ctrl: e.ctrlKey,
      alt: e.altKey,
      shift: e.shiftKey,
      meta: e.metaKey,
    });
  });

  // Soft Keyboard shortcuts + Vietnamese/Unicode text input
  document.querySelectorAll('.kbd-key[data-key]').forEach((btn) => {
    btn.onclick = () => sendMsg({ type: 'key', action: 'press', key: btn.dataset.key, code: btn.dataset.key });
  });
  document.querySelectorAll('.kbd-key[data-shortcut]').forEach((btn) => {
    btn.onclick = () => sendMsg({ type: 'win_shortcut', shortcut: btn.dataset.shortcut });
  });
  const textInput = document.getElementById('textSendInput');
  const sendTypedText = () => {
    const val = textInput.value;
    if (!val) return;
    sendMsg({ type: 'text', text: val });
    textInput.value = '';
  };
  document.getElementById('textSendBtn').onclick = sendTypedText;
  textInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') { e.preventDefault(); sendTypedText(); }
  });

  // Music & File Drawer (LAN)
  const drawer = document.getElementById('mediaDrawer');
  document.getElementById('btnMedia').onclick = async () => {
    drawer.classList.add('open');
    try {
      const r = await fetch('/api/music/list');
      const d = await r.json();
      const tracks = d.tracks || [];
      document.getElementById('trackCount').textContent = String(tracks.length);
      const box = document.getElementById('musicList');
      box.innerHTML = '';
      if (tracks.length === 0) {
        box.innerHTML = '<div style="font-size:12px;color:#777">Chưa có nhạc trong thư viện DUO trên Windows.</div>';
      } else {
        const audio = document.getElementById('pwaAudio');
        tracks.slice(0, 60).forEach((t) => {
          const row = document.createElement('div');
          row.className = 'card-item';
          const info = document.createElement('div');
          info.style.minWidth = '0';
          info.innerHTML = '<div style="font-size:12.5px;font-weight:700;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">' + (t.title || t.name || 'Track') + '</div><div style="font-size:10.5px;color:#6E6B64">' + (t.formatBadge || 'Audio') + '</div>';
          const playBtn = document.createElement('button');
          playBtn.className = 'btn-card acc';
          playBtn.textContent = 'Phát';
          playBtn.onclick = () => {
            audio.src = t.isDsd && t.pcmStreamPath ? t.pcmStreamPath : t.streamPath;
            void audio.play().catch(() => {});
          };
          row.appendChild(info);
          row.appendChild(playBtn);
          box.appendChild(row);
        });
      }
    } catch {
      // ignore
    }
  };
  document.getElementById('closeDrawerBtn').onclick = () => drawer.classList.remove('open');
  drawer.onclick = (e) => { if (e.target === drawer) drawer.classList.remove('open'); };

  document.getElementById('fileUploadInput').onchange = async (e) => {
    const files = e.target.files;
    if (!files || !files.length) return;
    const status = document.getElementById('uploadStatus');
    for (const f of files) {
      status.textContent = 'Đang gửi ' + f.name + '...';
      const r = await fetch('/api/files/upload', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/octet-stream',
          'X-File-Name': encodeURIComponent(f.name),
          'X-File-Size': String(f.size),
        },
        body: f,
      });
      status.textContent = r.ok ? 'Đã gửi xong ' + f.name + ' tới Windows!' : 'Lỗi gửi ' + f.name;
    }
    e.target.value = '';
  };
})();
</script>
</body>
</html>`;
}
