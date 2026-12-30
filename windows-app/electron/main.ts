import { app, BrowserWindow, clipboard, desktopCapturer, dialog, globalShortcut, ipcMain, Menu, nativeImage, powerSaveBlocker, session, shell, Tray } from 'electron';
import { execFile } from 'child_process';
import crypto from 'crypto';
import fs from 'fs';
import http from 'http';
import os from 'os';
import path from 'path';
import QRCode from 'qrcode';
import { enableUsbBridge, listAdbDevices, rotateAndroidScreenViaAdb } from './adbBridge';
import { inspectAppPackageFile } from './appPackageInspector';
import { AuthChannel, AuthProviderConfig, WindowsAuthStore } from './authStore';
import { duoLogger, LogCategory, LogLevel } from './duoLogger';
import { ExtendedDisplayManager, ProjectMode } from './extendedDisplay';
import { ANDROID_MEDIA_PORT, DuoHubServer, HUB_PORT } from './hubServer';
import {
  copyFilesToWindowsClipboard,
  launchWindowsBluetoothSend,
  openWindowsNearbyShare,
} from './bluetoothInstaller';
import {
  acceptAndDownloadWindowsInstaller,
  InstallerPushOffer,
  reportInstallerDecisionToSender,
  showWindowsInstallerNotification,
} from './installerPush';
import { AntigravityBridgeConfig, DuoLogExporter } from './logExporter';
import { AdaptiveBondingBridge } from './bonding/bondingBridge';
import { HostInterfaceManager } from './bonding/interfaceManager';
import { BondingModeSwitcher } from './bonding/modeSwitcher';
import { getWindowsBatteryStatus, runWindowsNetworkSpeedTest } from './networkSpeed';
import { getHostMonoUs } from './ptpClockServer';
import { DuoRelayClient } from './relayClient';
import { DuoInternetRemoteManager, resolveInternetRemotePeer } from './internetRemote';
import {
  AccountLoginType,
  DuoAccountSyncManager,
  SyncedAppSettings,
} from './accountSync';
import {
  autoSetupWindowsRdp,
  connectWindowsRdpByCode,
  inspectWindowsRdpState,
  stopAllLocalRdpBridges,
} from './rdpManager';
import { checkOnlineUpdate, downloadUpdateAsset } from './updater';
import {
  getWindowsMasterVolume,
  isWin32CursorIBeam,
  keyEvent,
  mouseButton,
  mouseScroll,
  moveMouseNormalized,
  moveMouseRelative,
  rotatePrimaryDisplay,
  setWindowsMasterMute,
  setWindowsMasterVolume,
  stepWindowsMasterVolume,
  stopWindowsVolumeHelper,
  triggerWinShortcut,
  typeUnicodeText,
  wakeWindowsDisplay,
} from './win32Input';
import { WasapiProcessLoopbackCapture } from './wasapiProcessLoopback';
import { SecureDesktopBridge } from './secureDesktopBridge';

let nativeLoopbackCapture: WasapiProcessLoopbackCapture | null = null;
let secureDesktopBridge: SecureDesktopBridge | null = null;

app.commandLine.appendSwitch('enable-features', 'PlatformHEVCDecoderSupport,MediaFoundationHardwareH264Encoding,WebCodecs');
app.commandLine.appendSwitch('disable-renderer-backgrounding');
app.commandLine.appendSwitch('disable-background-timer-throttling');
app.commandLine.appendSwitch('disable-backgrounding-occluded-windows');
app.commandLine.appendSwitch('autoplay-policy', 'no-user-gesture-required');

let keepAwakeBlockerId: number | null = null;
let keepAwakeDisplayMode = false;

function startSystemKeepAwake(preventDisplaySleep = false) {
  try {
    if (
      keepAwakeBlockerId !== null &&
      powerSaveBlocker.isStarted(keepAwakeBlockerId) &&
      keepAwakeDisplayMode === preventDisplaySleep
    ) {
      return;
    }
    if (keepAwakeBlockerId !== null && powerSaveBlocker.isStarted(keepAwakeBlockerId)) {
      powerSaveBlocker.stop(keepAwakeBlockerId);
    }
    keepAwakeDisplayMode = preventDisplaySleep;
    const mode = preventDisplaySleep ? 'prevent-display-sleep' : 'prevent-app-suspension';
    keepAwakeBlockerId = powerSaveBlocker.start(mode);
    duoLogger.info('system', `Keep-awake active (powerSaveBlocker ${mode}, id=${keepAwakeBlockerId})`);
  } catch (err) {
    duoLogger.warn('system', `Failed to start powerSaveBlocker: ${err instanceof Error ? err.message : String(err)}`);
  }
}

function stopSystemKeepAwake() {
  try {
    if (keepAwakeBlockerId !== null && powerSaveBlocker.isStarted(keepAwakeBlockerId)) {
      powerSaveBlocker.stop(keepAwakeBlockerId);
    }
  } catch {
    // ignore
  }
  keepAwakeBlockerId = null;
}

// Prevent duplicate DUO instances from conflicting on port 19840 (EADDRINUSE).
// If the user opens DUO again while it is already running, focus the existing window instead.
const gotSingleInstanceLock = app.requestSingleInstanceLock();
if (!gotSingleInstanceLock) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (mainWindow && !mainWindow.isDestroyed()) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.show();
      mainWindow.focus();
    }
  });
}

function reclaimPortFromStaleDuo(port: number): Promise<{ reclaimed: boolean; ownerInfo: string }> {
  return new Promise((resolve) => {
    if (process.platform !== 'win32') {
      resolve({ reclaimed: false, ownerInfo: 'non-windows' });
      return;
    }
    const selfPid = process.pid;
    const parentPid = process.ppid;
    const psScript = `
      $pids = @()
      try {
        $conns = Get-NetTCPConnection -LocalPort ${port} -State Listen -ErrorAction SilentlyContinue
        if ($conns) { $pids += ($conns | Select-Object -ExpandProperty OwningProcess -Unique) }
      } catch {}
      if ($pids.Count -eq 0) {
        $lines = netstat -ano | Select-String ":${port}\\s+.*LISTENING\\s+(\\d+)$"
        foreach ($m in $lines) {
          if ($m.Matches.Count -gt 0) { $pids += [int]$m.Matches[0].Groups[1].Value }
        }
      }
      $pids = $pids | Select-Object -Unique | Where-Object { $_ -gt 0 -and $_ -ne ${selfPid} -and $_ -ne ${parentPid} }
      $killed = @()
      $other = @()
      foreach ($p in $pids) {
        $proc = Get-Process -Id $p -ErrorAction SilentlyContinue
        if ($null -eq $proc) { continue }
        $name = $proc.ProcessName
        if ($name -like 'DUO*' -or $name -like 'electron*') {
          Stop-Process -Id $p -Force -ErrorAction SilentlyContinue
          $killed += "$name($p)"
        } else {
          $other += "$name($p)"
        }
      }
      Write-Output ("KILLED:" + ($killed -join ',') + "|OTHER:" + ($other -join ','))
    `;
    execFile(
      'powershell.exe',
      ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', psScript],
      { timeout: 6000 },
      (err, stdout) => {
        if (err) {
          resolve({ reclaimed: false, ownerInfo: err.message });
          return;
        }
        const out = String(stdout || '').trim();
        const killedMatch = out.match(/KILLED:([^|]*)\|OTHER:(.*)/);
        const killed = killedMatch?.[1]?.trim() || '';
        const other = killedMatch?.[2]?.trim() || '';
        if (killed.length > 0) {
          setTimeout(() => resolve({ reclaimed: true, ownerInfo: killed }), 700);
        } else {
          resolve({ reclaimed: false, ownerInfo: other || 'unknown' });
        }
      }
    );
  });
}

let mainWindow: BrowserWindow | null = null;
let floatingControlWindow: BrowserWindow | null = null;
let appTray: Tray | null = null;
let isQuitting = false;
let closePromptOpen = false;
let authStore: WindowsAuthStore | null = null;
let hubServer: DuoHubServer | null = null;
let bondingSwitcher: BondingModeSwitcher | null = null;
let logExporter: DuoLogExporter | null = null;
let relayClient: DuoRelayClient | null = null;
let internetRemote: DuoInternetRemoteManager | null = null;
let accountSync: DuoAccountSyncManager | null = null;
let extendedDisplays: ExtendedDisplayManager | null = null;
let selectedDisplaySourceId: string | null = null;
const captureSourceQueue: string[] = [];

async function createWindow(): Promise<void> {
  const iconPng = path.join(__dirname, '..', 'build', 'icon.png');
  const iconIco = path.join(__dirname, '..', 'build', 'icon.ico');
  const resolvedIcon = fs.existsSync(iconPng) ? iconPng : fs.existsSync(iconIco) ? iconIco : undefined;

  mainWindow = new BrowserWindow({
    width: 1360,
    height: 880,
    minWidth: 960,
    minHeight: 640,
    icon: resolvedIcon,
    backgroundColor: '#F6F4F0',
    titleBarStyle: 'hidden',
    frame: false,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      backgroundThrottling: false,
    },
  });

  session.defaultSession.setDisplayMediaRequestHandler(async (request, callback) => {
    try {
      const sources = await desktopCapturer.getSources({ types: ['screen', 'window'] });
      // CRITICAL: ALWAYS dequeue the requested Extend monitor sourceId even when audioRequested=true!
      // Previously skipping captureSourceQueue when audioRequested=true caused ALL Extend monitors
      // to capture primary DISPLAY1 (landscape) and stretch it into portrait tablets!
      const requestedId = captureSourceQueue.shift() || selectedDisplaySourceId;
      const chosen =
        (requestedId && sources.find((s) => s.id === requestedId)) ||
        sources.find((s) => s.id.startsWith('screen:')) ||
        sources[0];
      if (!chosen) {
        callback({});
        return;
      }
      duoLogger.info(
        'video',
        `DisplayMedia selected ${chosen.name} (${chosen.id}) display_id=${chosen.display_id || '-'} requested=${requestedId || 'none'} audio=${Boolean(request.audioRequested)}`
      );
      if (request.audioRequested) {
        callback({ video: chosen, audio: 'loopback' });
      } else {
        callback({ video: chosen });
      }
    } catch (err) {
      console.error('[DisplayMedia] Error:', err);
      duoLogger.error('video', `DisplayMedia handler error: ${err instanceof Error ? err.message : String(err)}`);
      callback({});
    }
  });

  mainWindow.once('ready-to-show', () => {
    const startHidden = process.argv.includes('--startup');
    if (!startHidden) {
      mainWindow?.show();
    } else {
      duoLogger.info('system', 'DUO started with OS (--startup) — ready in system tray');
    }
  });

  const isDev = process.argv.includes('--dev');
  if (isDev) {
    await mainWindow.loadURL('http://localhost:5173');
  } else {
    await mainWindow.loadFile(path.join(__dirname, '..', 'dist', 'index.html'));
  }

  mainWindow.on('close', (ev) => {
    if (isQuitting || !mainWindow) return;
    ev.preventDefault();
    if (closePromptOpen) return;
    closePromptOpen = true;
    const peerCount = hubServer?.getPeers().length || 0;
    const detailText =
      peerCount > 0
        ? `Hiện có ${peerCount} thiết bị đang kết nối. Chọn "Chạy ẩn" để thu nhỏ xuống khay hệ thống và giữ kết nối KVM / Truyền âm thanh / Tệp tin hoạt động bình thường.`
        : 'Chọn "Chạy ẩn" để thu nhỏ DUO xuống khay hệ thống (sẵn sàng kết nối ngay), hoặc chọn "Thoát hẳn" để tắt hoàn toàn ứng dụng.';
    void dialog
      .showMessageBox(mainWindow, {
        type: 'question',
        title: 'Đóng DUO',
        message: 'Bạn muốn chạy ẩn dưới nền hay thoát hẳn DUO?',
        detail: detailText,
        buttons: ['Chạy ẩn', 'Thoát hẳn', 'Hủy'],
        defaultId: 0,
        cancelId: 2,
        noLink: true,
      })
      .then((res) => {
        closePromptOpen = false;
        if (res.response === 0) {
          mainWindow?.hide();
          duoLogger.info('system', 'DUO minimized to system tray (background mode)');
        } else if (res.response === 1) {
          isQuitting = true;
          app.quit();
        }
      })
      .catch(() => {
        closePromptOpen = false;
      });
  });

  mainWindow.on('closed', () => {
    mainWindow = null;
  });
}

function registerIpcHandlers(): void {
  ipcMain.handle('duo:getHostInfo', () => hubServer?.getHostInfo());

  ipcMain.handle('duo:getPairingQr', async () => {
    const info = hubServer?.getHostInfo();
    const payload = JSON.stringify({
      duo: 2,
      host: info?.primaryIp || '127.0.0.1',
      ips: info?.ips || [],
      port: HUB_PORT,
      name: info?.deviceName || 'Windows PC',
      deviceId: authStore?.getDeviceId() || '',
      relayUrl: authStore?.getRelayUrl() || '',
    });
    const dataUrl = await QRCode.toDataURL(payload, {
      margin: 1,
      width: 240,
      color: { dark: '#0B0B0B', light: '#FFFFFF' },
    });
    return { dataUrl, payload };
  });

  // Multi-Device & Extended Display (Monitor #2, #3, ..., #N)
  ipcMain.handle('duo:getPeers', () => hubServer?.getPeers() || []);
  ipcMain.handle('duo:setActivePeer', (_ev, peerId: string) => hubServer?.setActivePeer(peerId) || null);
  ipcMain.handle('duo:disconnectPeer', (_ev, peerId: string) => ({
    ok: Boolean(hubServer?.disconnectPeer(peerId)),
  }));
  ipcMain.handle('duo:becomeClientOfPeer', async (_ev, peerId: string) => {
    if (!hubServer) return { ok: false, error: 'Hub server unavailable' };
    return hubServer.requestRoleSwapToClient(peerId);
  });
  ipcMain.handle('duo:reclaimHostRole', () => {
    if (!hubServer) return { ok: false };
    return hubServer.reclaimHostRole();
  });
  ipcMain.handle('duo:setPeerAudioSync', (_ev, peerId: string, enabled: boolean) =>
    hubServer?.setPeerAudioSync(peerId, enabled) || []
  );

  // True Windows OS Multi-Display Driver (MttVDD — identical to spacedesk!)
  ipcMain.handle('duo:getVddStatus', () => extendedDisplays?.getVddStatus() || null);
  ipcMain.handle('duo:installVddDriver', (_ev, count?: number) =>
    extendedDisplays?.installVddDriver(count ?? 2) || { ok: false, error: 'Unavailable' }
  );
  ipcMain.handle('duo:setVddMonitorCount', (_ev, count: number) =>
    extendedDisplays?.setVddMonitorCount(count) || { ok: false }
  );
  ipcMain.handle('duo:openWindowsDisplaySettings', () => {
    extendedDisplays?.openWindowsDisplaySettings();
    return true;
  });

  ipcMain.handle(
    'duo:assignExtendedDisplay',
    async (
      _ev,
      opts: {
        peerId: string;
        peerName: string;
        mode: 'mirror' | 'extend';
        width: number;
        height: number;
        position?: 'right' | 'left' | 'top' | 'bottom';
      }
    ) => {
      if (!extendedDisplays || !hubServer) return null;
      hubServer.setPeerDisplayMode(opts.peerId, opts.mode);
      const res = await extendedDisplays.applyWindowsProject({
        peerId: opts.peerId,
        peerName: opts.peerName,
        mode: opts.mode === 'extend' ? 'extend' : 'duplicate',
        width: opts.width,
        height: opts.height,
        position: opts.position,
        onRestoreRequested: () => {
          hubServer?.setPeerProjectMode(opts.peerId, 'duplicate');
          mainWindow?.webContents.send('duo:projectCurtainRestored', { peerId: opts.peerId });
        },
      });
      if (res.slot?.sourceId) selectedDisplaySourceId = res.slot.sourceId;
      return res.slot;
    }
  );

  // Auto-Discovery, Remote Device Wake-Up & Consent-Based Installer Push (PC-PC & PC-Android)
  ipcMain.handle('duo:getDiscoveredDevices', () => hubServer?.getDiscoveredDevices() || []);
  ipcMain.handle(
    'duo:probeDeviceStatus',
    (_ev, targetIdOrIp: string, hintOs?: 'android' | 'windows') =>
      hubServer?.probeDeviceStatus(targetIdOrIp, hintOs) || {
        duoInstalled: false,
        version: '',
        os: hintOs || 'android',
        name: targetIdOrIp,
        ip: targetIdOrIp,
      }
  );
  ipcMain.handle(
    'duo:wakeDevice',
    (_ev, targetIdOrIp: string, opts?: { pushInstaller?: boolean; targetOs?: 'android' | 'windows' }) =>
      hubServer?.wakeDevice(targetIdOrIp, opts) || { ok: false }
  );
  ipcMain.handle('duo:removeDevice', (_ev, idOrIp: string) =>
    hubServer?.removeDiscoveredDevice(idOrIp) || { ok: false, removed: false }
  );
  ipcMain.handle('duo:clearDismissedDevices', () =>
    hubServer?.clearDismissedDevices() || []
  );
  ipcMain.handle(
    'duo:pushInstallerOffer',
    (_ev, opts: { targetIp: string; targetOs: 'android' | 'windows'; targetPort?: number; peerId?: string }) =>
      hubServer?.pushInstallerOfferToDevice(opts) || { ok: false, delivered: false }
  );
  ipcMain.handle('duo:respondInstallerOffer', async (_ev, offerId: string, accept: boolean) => {
    const offer = hubServer?.getPendingInstallerOffer(offerId);
    if (!offer) return { ok: false, error: 'Offer expired or not found' };
    if (!accept) {
      hubServer?.clearPendingInstallerOffer(offerId);
      void reportInstallerDecisionToSender(offer, false, 'declined');
      duoLogger.info('system', `User declined installer push offer ${offer.fileName} from ${offer.fromDeviceName}`);
      mainWindow?.webContents.send('duo:installerDownloadProgress', {
        offerId: offer.offerId,
        fileName: offer.fileName,
        status: 'declined',
        percent: 0,
        receivedBytes: 0,
        totalBytes: offer.sizeBytes,
        speedBps: 0,
      });
      return { ok: true, declined: true };
    }
    const res = await acceptAndDownloadWindowsInstaller(offer, (progress) => {
      mainWindow?.webContents.send('duo:installerDownloadProgress', progress);
    });
    hubServer?.clearPendingInstallerOffer(offerId);
    return res;
  });
  ipcMain.handle('duo:inviteDevice', (_ev, ip: string, peerId?: string) =>
    hubServer?.inviteDeviceToConnect(ip, peerId) || { ok: false }
  );
  ipcMain.handle('duo:wakeHostDisplay', () => wakeWindowsDisplay());

  ipcMain.handle('duo:getExtendedSlots', () => extendedDisplays?.getSlots() || []);
  ipcMain.handle('duo:getSpatialAudioConfig', () => {
    try {
      const cfgPath = path.join(app.getPath('userData'), 'spatial-audio-config.json');
      if (!fs.existsSync(cfgPath)) return null;
      const raw = fs.readFileSync(cfgPath, 'utf8');
      const parsed = JSON.parse(raw);
      return parsed && typeof parsed === 'object' ? parsed : null;
    } catch {
      return null;
    }
  });
  ipcMain.handle('duo:saveSpatialAudioConfig', (_ev, cfg: Record<string, unknown>) => {
    try {
      const cfgPath = path.join(app.getPath('userData'), 'spatial-audio-config.json');
      fs.writeFileSync(cfgPath, JSON.stringify(cfg, null, 2), 'utf8');
      return { ok: true };
    } catch (err) {
      duoLogger.warn('audio', `Failed to save spatial audio config: ${err instanceof Error ? err.message : String(err)}`);
      return { ok: false };
    }
  });
  ipcMain.handle('duo:enqueueDisplayCaptureSource', (_ev, sourceId: string) => {
    if (sourceId) captureSourceQueue.push(sourceId);
    return true;
  });
  ipcMain.handle('duo:getDisplayLayout', () => hubServer?.getDisplayLayoutNodes() || []);
  ipcMain.handle(
    'duo:applyDisplayLayout',
    async (_ev, nodes: Array<{ deviceId: string; x: number; y: number; isPrimary?: boolean }>) => {
      if (!extendedDisplays || !hubServer) return { ok: false, osAppliedCount: 0 };
      const res = await extendedDisplays.applyDisplayLayout(nodes);
      const updated = await hubServer.broadcastDisplayLayout();
      return { ...res, nodes: updated };
    }
  );
  ipcMain.handle('duo:setDisplayAlias', async (_ev, deviceId: string, customName: string) => {
    if (!extendedDisplays || !hubServer) return { ok: false };
    const res = extendedDisplays.setCustomAlias(deviceId, customName);
    hubServer.applyAliasToKnownDevices(deviceId, customName);
    const updated = await hubServer.broadcastDisplayLayout();
    return { ...res, nodes: updated };
  });
  ipcMain.handle('duo:setDisplayMinFps', async (_ev, deviceId: string, minFps: number) => {
    if (!hubServer) return { ok: false, nodes: [] };
    return hubServer.setDisplayMinFps(deviceId, minFps);
  });
  ipcMain.handle('duo:identifyDisplays', async (_ev, durationMs?: number) => {
    if (!hubServer) return [];
    return hubServer.identifyAllDisplays(durationMs ?? 3000);
  });
  ipcMain.handle('duo:getKvmStatus', () => hubServer?.getKvmStatus() || null);
  ipcMain.handle('duo:focusKvmPeer', (_ev, peerId: string | null) => hubServer?.focusKvmPeer(peerId) || null);
  ipcMain.handle('duo:setKvmMouseSpeed', (_ev, speed: number, peerId?: string) => ({
    ok: true,
    speed: hubServer?.setKvmMouseSpeed(speed, peerId) ?? 1.0,
  }));
  ipcMain.handle('duo:getKvmMouseSpeed', (_ev, peerId?: string) => hubServer?.getKvmMouseSpeed(peerId) ?? 1.0);
  const kvmSettingsFile = () => path.join(app.getPath('userData'), 'kvm-mouse-settings.json');
  try {
    const raw = fs.existsSync(kvmSettingsFile()) ? fs.readFileSync(kvmSettingsFile(), 'utf8') : '';
    if (raw) {
      const parsed = JSON.parse(raw);
      hubServer?.setKvmMouseSettings(parsed);
    }
  } catch {
    // ignore corrupted settings file
  }
  ipcMain.handle('duo:getKvmMouseSettings', () => hubServer?.getKvmMouseSettings() || null);
  ipcMain.handle('duo:saveKvmMouseSettings', (_ev, settings: Record<string, unknown>) => {
    const updated = hubServer?.setKvmMouseSettings(settings as never) || null;
    if (updated) {
      try {
        fs.writeFileSync(kvmSettingsFile(), JSON.stringify(updated, null, 2), 'utf8');
      } catch {
        // ignore disk error
      }
    }
    return updated;
  });
  ipcMain.handle('duo:startLearnKvmButton', () => {
    if (!hubServer) return { ok: false };
    hubServer.startLearnKvmButton((res) => {
      mainWindow?.webContents.send('duo:kvmButtonLearned', res);
    });
    return { ok: true };
  });
  ipcMain.handle('duo:stopLearnKvmButton', () => {
    hubServer?.stopLearnKvmButton();
    return { ok: true };
  });
  ipcMain.handle('duo:runNetworkSpeedTest', () => runWindowsNetworkSpeedTest());
  ipcMain.handle('duo:getBatteryStatus', () => getWindowsBatteryStatus());
  ipcMain.handle('duo:injectLocalInput', async (_ev, msg: Record<string, unknown>) => {
    const kind = String(msg.kind || '');
    if (kind === 'mouse_move') {
      if (msg.relative) {
        moveMouseRelative(Number(msg.dx || 0), Number(msg.dy || 0));
      } else {
        moveMouseNormalized(Number(msg.x || 0), Number(msg.y || 0));
      }
      if (msg.probeCursor) {
        await new Promise((r) => setTimeout(r, 45));
        return isWin32CursorIBeam();
      }
    } else if (kind === 'mouse_button') {
      mouseButton(
        (msg.button as 'left' | 'right' | 'middle') || 'left',
        (msg.action as 'down' | 'up' | 'click' | 'dblclick' | 'word_select_down') || 'click',
        typeof msg.x === 'number' ? msg.x : undefined,
        typeof msg.y === 'number' ? msg.y : undefined
      );
    } else if (kind === 'mouse_scroll') {
      mouseScroll(
        Number(msg.dx || 0),
        Number(msg.dy || 0),
        typeof msg.x === 'number' ? msg.x : undefined,
        typeof msg.y === 'number' ? msg.y : undefined
      );
    } else if (kind === 'key') {
      keyEvent(
        (msg.action as 'down' | 'up' | 'press') || 'press',
        msg.code ? String(msg.code) : undefined,
        msg.key ? String(msg.key) : undefined,
        {
          ctrl: Boolean(msg.ctrl),
          alt: Boolean(msg.alt),
          shift: Boolean(msg.shift),
          meta: Boolean(msg.meta),
        }
      );
    } else if (kind === 'text') {
      typeUnicodeText(String(msg.text || ''));
    } else if (kind === 'win_shortcut') {
      triggerWinShortcut(String(msg.shortcut || ''));
    }
    return true;
  });

  // Real Windows Win+P 4-Mode Project Switcher (uses Win32 SetDisplayConfig + MttVDD real OS monitors!)
  ipcMain.handle(
    'duo:setProjectMode',
    async (
      _ev,
      opts: {
        peerId: string;
        peerName: string;
        mode: ProjectMode;
        direction: 'win_to_android' | 'android_to_win';
        width: number;
        height: number;
        position?: 'right' | 'left' | 'top' | 'bottom';
      }
    ) => {
      if (!extendedDisplays || !hubServer) return null;
      hubServer.setPeerProjectMode(opts.peerId, opts.mode);

      if (opts.direction === 'win_to_android') {
        const matchedPeer = hubServer.getPeers().find((p) => p.peerId === opts.peerId);
        const res = await extendedDisplays.applyWindowsProject({
          peerId: opts.peerId,
          peerName: opts.peerName,
          mode: opts.mode,
          width: opts.width,
          height: opts.height,
          preferredSlotIndex: matchedPeer?.displaySlot,
          position: opts.position,
          onRestoreRequested: () => {
            hubServer?.setPeerProjectMode(opts.peerId, 'duplicate');
            mainWindow?.webContents.send('duo:projectCurtainRestored', { peerId: opts.peerId });
          },
        });
        if (opts.mode !== 'extend' && res.slot?.sourceId) selectedDisplaySourceId = res.slot.sourceId;
        void hubServer.broadcastDisplayLayout();
        return res;
      }

      // When Android is source (android_to_win), always ensure PC curtain is off
      extendedDisplays.disablePrimaryBlankCurtain();
      return {
        mode: opts.mode,
        slot: null,
        curtainActive: false,
        excludedFromCapture: false,
        needsVddDriver: false,
        nativeTopologyApplied: false,
        osDisplayCount: (await extendedDisplays.getOsDisplays()).length,
      };
    }
  );

  ipcMain.handle(
    'duo:confirmSecondOnlyBlank',
    async (_ev, opts: { peerId: string; peerName: string }) => {
      if (!extendedDisplays) return { ok: false, curtainActive: false };
      return extendedDisplays.confirmSecondOnlyBlank({
        peerId: opts.peerId,
        peerName: opts.peerName,
        onRestoreRequested: () => {
          hubServer?.setPeerProjectMode(opts.peerId, 'duplicate');
          mainWindow?.webContents.send('duo:projectCurtainRestored', { peerId: opts.peerId });
        },
      });
    }
  );

  ipcMain.handle('duo:disablePrimaryBlank', () => {
    extendedDisplays?.disablePrimaryBlankCurtain();
    return true;
  });

  // Remote Screen Rotation
  ipcMain.handle('duo:rotateWindowsDisplay', (_ev, rotation: number | 'next') => rotatePrimaryDisplay(rotation));
  ipcMain.handle('duo:rotateAndroidDevice', async (_ev, peerId: string, rotation: number | 'next') => {
    const peer = hubServer?.getPeers().find((p) => p.peerId === peerId);
    if (!peer) return { ok: false };
    return rotateAndroidScreenViaAdb(peer.remoteIp, rotation);
  });

  // Network Bonding Mesh
  ipcMain.handle('duo:getMeshState', () => hubServer?.getMeshSnapshot() || null);
  ipcMain.handle('duo:setMeshEnabled', (_ev, enabled: boolean) => hubServer?.netMesh.setEnabled(enabled) || null);
  ipcMain.handle('duo:setMeshMode', (_ev, mode: 'bond_to_host' | 'off' | 'balanced' | 'auto') =>
    hubServer?.setMeshMode(mode) || null
  );
  ipcMain.handle('duo:setPrimaryMeshNode', (_ev, nodeId: string) => hubServer?.netMesh.setPrimaryNode(nodeId) || null);

  // DUO Adaptive Bonding Milestone 1-3 Pairing, Local Paths, Scheduler, Mode Switcher & Emergency Off
  const hostInterfaceManager = new HostInterfaceManager();
  const bondingBridge = new AdaptiveBondingBridge();
  const getBondingSwitcher = () => {
    if (!bondingSwitcher && hubServer) {
      bondingSwitcher = new BondingModeSwitcher(hubServer.netMesh, bondingBridge, {
        onStartCoreEngine: async () => {
          bondingBridge.initTrustStore(hubServer!.bondingPairing.getTrustFilePath());
          hubServer!.bondingPairing.setOnPeerApproved((peer) => {
            bondingBridge.syncApprovedPeerToCore(
              peer.peerId,
              peer.deviceName,
              peer.os,
              peer.method,
              peer.secretHex
            );
          });
          // Sync any already-paired peers immediately into Go TrustStore before accepting :19846 tunnels.
          for (const peer of hubServer!.bondingPairing.listPeersWithSecrets()) {
            bondingBridge.syncApprovedPeerToCore(
              peer.peerId,
              peer.deviceName,
              peer.os,
              peer.method,
              peer.secretHex
            );
          }
          const hostTunnel = bondingBridge.startHostTunnel('0.0.0.0:19846');
          if (!hostTunnel.ok) {
            return { ok: false, error: hostTunnel.error };
          }
          if (!bondingBridge.isWindowsAdmin(true)) {
            return {
              ok: true,
              wintunActive: false,
              message:
                'Host Tunnel :19846 đã bật, nhưng chưa có quyền Administrator (UAC) để mở Wintun /1 routes — giữ Direct Mode.',
            };
          }
          const onlineWorkerIps = hubServer!
            .getHostInfo()
            .discoveredDevices.filter((d) => d.online && d.ip)
            .map((d) => d.ip);
          const tunRes = bondingBridge.startWindowsHostTun({
            adapterName: 'DUO-Bonding',
            mtu: 1380,
            workerIps: onlineWorkerIps,
          });
          if (!tunRes.ok) {
            return { ok: true, wintunActive: false, error: tunRes.error };
          }
          const data = (tunRes.data || {}) as { statePath?: string; hbPath?: string };
          return {
            ok: true,
            wintunActive: true,
            statePath: data.statePath,
            hbPath: data.hbPath,
            message: 'Đã bật Wintun (0.0.0.0/1 + 128.0.0.0/1) & duo-watchdog.exe Fail-Open.',
          };
        },
      });
    }
    return bondingSwitcher;
  };
  ipcMain.handle('duo:resolveBondingPair', (_ev, requestId: string, approved: boolean) => {
    const out = hubServer?.bondingPairing.resolveConsent(requestId, approved) || { ok: false };
    if (approved && hubServer && out.ok) {
      const peer = hubServer.bondingPairing.listPeersWithSecrets().find((p) => p.peerId === (out as { peer?: { peerId: string } }).peer?.peerId);
      if (peer) {
        bondingBridge.syncApprovedPeerToCore(peer.peerId, peer.deviceName, peer.os, peer.method, peer.secretHex);
      }
    }
    return out;
  });
  ipcMain.handle('duo:createBondingPairQr', async () => {
    if (!hubServer) return null;
    const info = hubServer.getHostInfo();
    return hubServer.bondingPairing.createQrFallback(info.primaryIp, info.deviceId || 'windows-host');
  });
  ipcMain.handle('duo:listBondingPairedPeers', () => hubServer?.bondingPairing.listPeersRedacted() || []);
  ipcMain.handle('duo:getBondingLocalPaths', () => hostInterfaceManager.refresh().current);
  ipcMain.handle('duo:getBondingScheduler', () => bondingBridge.getSchedulerSnapshot());
  ipcMain.handle('duo:setBondingConfig', (_ev, goodputCapPct: number, bloatThresholdMs: number) =>
    bondingBridge.setSchedulerConfig(goodputCapPct, bloatThresholdMs)
  );
  ipcMain.handle('duo:getBondingAdminStatus', () => ({
    isAdmin: bondingBridge.isWindowsAdmin(true),
    message: bondingBridge.isWindowsAdmin(true)
      ? 'Đã có quyền Administrator cho Wintun'
      : 'Cần quyền Administrator (UAC) để bật chế độ Gộp mạng Wintun; giữ nguyên Direct Mode.',
  }));
  ipcMain.handle('duo:getBondingPacketStats', () => bondingBridge.getPacketEngineStats());
  ipcMain.handle('duo:bondingEmergencyOff', async () => {
    const sw = getBondingSwitcher();
    if (sw) return sw.emergencyOff();
    return { ok: bondingBridge.emergencyOff() === 0, code: 0 };
  });
  ipcMain.handle('duo:setAdaptiveBondingMode', async (_ev, enabled: boolean) => {
    const sw = getBondingSwitcher();
    if (!sw) return { ok: false, error: 'HubServer chưa khởi tạo' };
    return sw.setEnabled(Boolean(enabled));
  });
  ipcMain.handle(
    'duo:setVPSTrueBondingMode',
    async (
      _ev,
      opts: { enabled: boolean; vpsAddr?: string; pskHex?: string; workerNextHops?: string[] }
    ) => {
      const next = Boolean(opts?.enabled);
      process.env.DUO_TRUE_BONDING_VPS_ENABLED = next ? 'true' : 'false';
      if (!next) {
        return bondingBridge.stopVPSTrueBonding();
      }
      if (!opts?.vpsAddr?.trim() || !opts?.pskHex?.trim()) {
        process.env.DUO_TRUE_BONDING_VPS_ENABLED = 'false';
        return { ok: false, error: 'Vui lòng nhập VPS IP:Port và PSK 256-bit (64 ký tự hex).' };
      }
      const res = bondingBridge.startVPSTrueBonding({
        vpsAddr: opts.vpsAddr.trim(),
        pskHex: opts.pskHex.trim(),
        workerNextHops: opts.workerNextHops || [],
      });
      if (!res.ok) {
        process.env.DUO_TRUE_BONDING_VPS_ENABLED = 'false';
      }
      return res;
    }
  );
  ipcMain.handle('duo:getVPSBondingStatus', () => bondingBridge.getVPSStatus());

  // Remote Power Controls (Shutdown / Restart / Timed / Cancel Timer)
  ipcMain.handle(
    'duo:sendPowerCommand',
    (_ev, opts: { targetPeerId: string; action: 'shutdown' | 'restart' | 'cancel_timer'; delaySec?: number }) =>
      hubServer?.executePowerCommand(opts) || { ok: false, message: 'Hub unavailable' }
  );

  // OS Startup (Launch with Windows & stay ready in System Tray immediately)
  ipcMain.handle('duo:getStartupEnabled', () => {
    try {
      const settings = app.getLoginItemSettings({ args: ['--startup'] });
      return { ok: true, enabled: Boolean(settings.openAtLogin) };
    } catch {
      return { ok: false, enabled: false };
    }
  });
  ipcMain.handle('duo:setStartupEnabled', (_ev, enabled: boolean) => {
    try {
      app.setLoginItemSettings({
        openAtLogin: Boolean(enabled),
        args: ['--startup'],
      });
      duoLogger.info('system', `Windows startup setting updated: ${enabled ? 'enabled' : 'disabled'}`);
      return { ok: true, enabled: Boolean(enabled) };
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      duoLogger.warn('system', `Failed to update startup setting: ${msg}`);
      return { ok: false, enabled: false, error: msg };
    }
  });

  // Multi-Room Hi-Res Audio Pre-Cache & Synchronized Play
  ipcMain.on('duo:getHostMonoUsSync', (ev) => {
    ev.returnValue = getHostMonoUs();
  });
  ipcMain.handle('duo:precacheMusic', (_ev, trackIds: string[]) => {
    hubServer?.broadcastMusicPrecache(trackIds);
    return true;
  });

  ipcMain.handle(
    'duo:syncPlayMusic',
    (
      _ev,
      opts: {
        trackId: string;
        source: 'windows' | 'android';
        streamPath?: string;
        positionMs: number;
        qualityMode: string;
        volume?: number;
      }
    ) => {
      return hubServer?.broadcastMusicSyncPlay(opts) || { startAtServerMs: Date.now() + 300 };
    }
  );

  // Live Full-Feature Logs & Real Windows Master System Volume
  ipcMain.handle('duo:getLogs', (_ev, opts?: { category?: string; level?: string; limit?: number }) =>
    duoLogger.getLogs(opts)
  );
  ipcMain.handle(
    'duo:addLog',
    (_ev, level: LogLevel, category: LogCategory, message: string, data?: Record<string, unknown>) =>
      duoLogger.log(level, category, message, data, 'renderer')
  );
  ipcMain.handle('duo:clearLogs', () => {
    duoLogger.clear();
    return true;
  });
  ipcMain.handle('duo:openLogFile', () => {
    shell.showItemInFolder(duoLogger.getLogFilePath());
    return true;
  });
  ipcMain.handle('duo:getLogIntegrations', () => logExporter?.getStatus() || null);
  ipcMain.handle('duo:updateAntigravityConfig', (_ev, cfg: Partial<AntigravityBridgeConfig>) =>
    logExporter?.updateAntigravityConfig(cfg) || null
  );
  ipcMain.handle(
    'duo:sendLogsToAntigravity',
    (
      _ev,
      opts?: { customLogText?: string; includeConnectedPeers?: boolean; note?: string }
    ) => {
      if (!logExporter) return { ok: false, error: 'Log exporter unavailable' };
      return logExporter.sendToAntigravity(opts);
    }
  );
  ipcMain.handle('duo:startTelegramPhoneLogin', (_ev, phone: string) => {
    if (!logExporter) return { ok: false, error: 'Log exporter unavailable' };
    return logExporter.startTelegramPhoneLogin(phone);
  });
  ipcMain.handle('duo:submitTelegramPhoneCode', (_ev, code: string) => {
    if (!logExporter) return { ok: false, error: 'Log exporter unavailable' };
    return logExporter.submitTelegramPhoneCode(code);
  });
  ipcMain.handle('duo:submitTelegramPassword', (_ev, password: string) => {
    if (!logExporter) return { ok: false, error: 'Log exporter unavailable' };
    return logExporter.submitTelegramPassword(password);
  });
  ipcMain.handle('duo:startTelegramLogLogin', async (_ev, botToken?: string) => {
    if (!logExporter) return { ok: false, error: 'Log exporter unavailable' };
    const res = await logExporter.startTelegramLogin(botToken);
    if (res.ok && res.deepLink) {
      void shell.openExternal(res.deepLink);
    }
    return res;
  });
  ipcMain.handle('duo:pollTelegramLogLogin', (_ev, nonce: string, offset: number) => {
    if (!logExporter) return { ok: false, loggedIn: false, nextOffset: offset };
    return logExporter.pollTelegramLogin(nonce, offset);
  });
  ipcMain.handle('duo:saveManualTelegramLogLogin', (_ev, botToken: string, chatId: string) => {
    if (!logExporter) return { ok: false, error: 'Log exporter unavailable' };
    return logExporter.saveManualTelegramLogin(botToken, chatId);
  });
  ipcMain.handle('duo:logoutTelegramLogs', (_ev, clearBotToken?: boolean) =>
    logExporter?.logoutTelegram(Boolean(clearBotToken)) || null
  );
  ipcMain.handle(
    'duo:sendLogsToTelegram',
    (
      _ev,
      opts?: { customLogText?: string; includeConnectedPeers?: boolean; note?: string }
    ) => {
      if (!logExporter) return { ok: false, error: 'Log exporter unavailable' };
      return logExporter.sendLogsTxtToTelegram(opts);
    }
  );
  ipcMain.handle('duo:getSystemVolume', () => getWindowsMasterVolume());
  ipcMain.handle('duo:setSystemVolume', (_ev, level: number) => setWindowsMasterVolume(level));
  ipcMain.handle('duo:setSystemMute', (_ev, muted: boolean) => setWindowsMasterMute(muted));
  ipcMain.handle('duo:stepSystemVolume', (_ev, action: 'up' | 'down' | 'mute') => stepWindowsMasterVolume(action));
  ipcMain.handle('duo:startNativeAudioCapture', async () => {
    if (!nativeLoopbackCapture) nativeLoopbackCapture = new WasapiProcessLoopbackCapture();
    const res = await nativeLoopbackCapture.start(
      (pkt) => hubServer?.broadcastAudioBinary(pkt, 'native'),
      (peak) => hubServer?.emitLocalAudioLevel(peak)
    );
    hubServer?.setNativeLoopbackActive(Boolean(res?.ok));
    return res;
  });
  ipcMain.handle('duo:stopNativeAudioCapture', () => {
    hubServer?.setNativeLoopbackActive(false);
    nativeLoopbackCapture?.stop();
    hubServer?.emitLocalAudioLevel(0);
    return { ok: true };
  });

  // Online In-App Auto-Updater (GitHub Releases — Windows .exe priority, HTTP Range resumable!)
  ipcMain.handle('duo:checkOnlineUpdate', () => checkOnlineUpdate());
  const emitUpdateProgress = (p: import('./updater').UpdateDownloadProgress) => {
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('duo:updateProgress', p);
    }
  };
  ipcMain.handle('duo:downloadUpdate', (_ev, url: string, fileName: string) =>
    downloadUpdateAsset(url, fileName, emitUpdateProgress)
  );
  ipcMain.handle('duo:downloadAndInstallUpdate', async (_ev, url: string, fileName: string) => {
    const res = await downloadUpdateAsset(url, fileName || 'DUO-Setup.exe', emitUpdateProgress);
    if (res.ok && res.filePath) {
      if (/\.(exe|msi)$/i.test(res.filePath)) {
        const openErr = await shell.openPath(res.filePath);
        if (openErr) {
          shell.showItemInFolder(res.filePath);
          return { ok: true, filePath: res.filePath, launched: false, error: openErr };
        }
        return { ok: true, filePath: res.filePath, launched: true };
      }
      shell.showItemInFolder(res.filePath);
      return { ok: true, filePath: res.filePath, launched: false };
    }
    return res;
  });
  ipcMain.handle('duo:openExternalUrl', async (_ev, url: string) => {
    if (url) await shell.openExternal(url);
  });

  // OS Locale Auto-Detection
  ipcMain.handle('duo:getSystemLocale', () => {
    try {
      return app.getLocale() || Intl.DateTimeFormat().resolvedOptions().locale || 'en-US';
    } catch {
      return 'en-US';
    }
  });

  // First-Time Auth & Relay
  ipcMain.handle('duo:getAuthState', () => ({
    deviceId: authStore?.getDeviceId() || '',
    relayUrl: authStore?.getRelayUrl() || '',
    session: authStore?.getSession() || null,
    providerStatus: authStore?.getProviderStatus() || {},
    relayStatus: relayClient?.getStatus() || null,
  }));

  ipcMain.handle('duo:requestOtp', async (_ev, channel: AuthChannel, target: string) => {
    if (!authStore) return { ok: false, error: 'Auth store not initialized' };
    return authStore.requestOtp(channel, target, os.hostname());
  });

  ipcMain.handle('duo:verifyOtp', async (_ev, challengeId: string, code: string) => {
    if (!authStore) return { ok: false, error: 'Auth store not initialized' };
    const result = await authStore.verifyOtp(challengeId, code, os.hostname(), 'windows');
    if (result.ok && authStore.getRelayUrl()) {
      relayClient?.start(authStore.getRelayUrl(), authStore.getDeviceId(), result.token || '');
    }
    return result;
  });

  ipcMain.handle('duo:signOut', () => {
    authStore?.setSession(null);
    return true;
  });

  ipcMain.handle('duo:getAuthProviders', () => ({
    config: authStore?.getProviders() || {},
    status: authStore?.getProviderStatus() || {},
  }));

  ipcMain.handle('duo:updateAuthProviders', (_ev, partial: Partial<AuthProviderConfig>) => {
    if (!authStore) return {};
    return authStore.updateProviders(partial);
  });

  ipcMain.handle('duo:setRelayUrl', (_ev, url: string) => {
    if (!authStore) return null;
    const saved = authStore.setRelayUrl(url);
    const token = authStore.getSession()?.token || '';
    if (saved) relayClient?.start(saved, authStore.getDeviceId(), token);
    else relayClient?.stop();
    return relayClient?.getStatus() || null;
  });

  ipcMain.handle('duo:getRelayStatus', () => relayClient?.getStatus() || null);

  // Zero-Config Internet / 4G Remote Control (9-digit ID + Password, zero VPS!)
  ipcMain.handle('duo:getInternetRemoteStatus', () => internetRemote?.getStatus() || null);

  ipcMain.handle('duo:setInternetRemoteEnabled', (_ev, enabled: boolean) => {
    authStore?.setInternetRemoteEnabled(Boolean(enabled));
    return internetRemote?.setEnabled(Boolean(enabled)) || null;
  });

  ipcMain.handle('duo:rotateInternetPassword', (_ev, customPassword?: string) => {
    const status = internetRemote?.rotatePassword(customPassword);
    if (status?.password) authStore?.setInternetRemotePassword(status.password);
    return status || null;
  });

  ipcMain.handle('duo:setKeepAwakeEnabled', (_ev, enabled: boolean) => {
    const val = Boolean(enabled);
    authStore?.setKeepAwakeEnabled(val);
    startSystemKeepAwake(val);
    return internetRemote?.setKeepAwakeState(val) || null;
  });

  ipcMain.handle('duo:resolveInternetRemotePeer', async (_ev, deviceId: string, password: string) => {
    return resolveInternetRemotePeer(deviceId, password);
  });

  // Windows Native Remote Desktop (RDP — GDI/DirectX/AVC444 + Direct TCP/UDP + 4G TLS Bridge)
  const syncRdpBeaconNow = async () => {
    const st = await inspectWindowsRdpState();
    hubServer?.setRdpBridgePort(st.port);
    internetRemote?.setRdpBeaconInfo({
      enabled: st.enabled && st.listening,
      port: st.port,
      username: st.username,
      directHosts: st.directCandidates.map((c) => ({ host: c.host, port: c.port, kind: c.kind })),
    });
    return st;
  };

  ipcMain.handle('duo:getWindowsRdpState', async () => syncRdpBeaconNow());

  ipcMain.handle('duo:autoSetupWindowsRdp', async () => {
    const res = await autoSetupWindowsRdp();
    hubServer?.setRdpBridgePort(res.state.port);
    internetRemote?.setRdpBeaconInfo({
      enabled: res.state.enabled && res.state.listening,
      port: res.state.port,
      username: res.state.username,
      directHosts: res.state.directCandidates.map((c) => ({ host: c.host, port: c.port, kind: c.kind })),
    });
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('duo:windowsRdpState', res.state);
    }
    return res;
  });

  ipcMain.handle('duo:connectWindowsRdpByCode', async (_ev, deviceId: string, password: string) => {
    return connectWindowsRdpByCode(deviceId, password);
  });

  // Windows Lock / Login / UAC Secure Desktop (WinSta0\Winlogon) capture & input bridge
  ipcMain.handle('duo:getSecureDesktopState', async () => {
    if (!secureDesktopBridge) return null;
    return secureDesktopBridge.pollNow();
  });

  ipcMain.handle('duo:getSecureDesktopFrame', async (_ev, maxWidth?: number, quality?: number) => {
    if (!secureDesktopBridge) return { ok: false, width: 1920, height: 1080, desktop: 'Default', secureDesktop: false };
    return secureDesktopBridge.fetchFrame(maxWidth || 1280, quality || 72);
  });

  ipcMain.handle('duo:installSecureDesktopService', async () => {
    if (!secureDesktopBridge) return { ok: false, state: null, error: 'Dịch vụ Secure Desktop chưa sẵn sàng.' };
    const res = await secureDesktopBridge.installService();
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('duo:secureDesktopState', res.state);
    }
    return res;
  });

  // Optional Gmail / Phone Account Sync (syncs connections + app settings; LAN/Hotspot/USB work without sign-in!)
  ipcMain.handle('duo:getAccountSyncState', () => accountSync?.getSnapshot() || null);

  ipcMain.handle(
    'duo:signInAccountSync',
    (_ev, type: AccountLoginType, identifier: string, syncPassword: string) => {
      if (!accountSync) return { ok: false, error: 'Account sync unavailable' };
      return accountSync.signIn(type, identifier, syncPassword);
    }
  );

  ipcMain.handle('duo:signOutAccountSync', () => accountSync?.signOut() || null);

  ipcMain.handle(
    'duo:pushAccountSettings',
    (_ev, partial: Omit<SyncedAppSettings, 'updatedAt' | 'updatedBy'>) => {
      return accountSync?.pushSettings(partial) || null;
    }
  );

  ipcMain.handle('duo:triggerAccountSyncNow', () => accountSync?.syncNow() || null);

  ipcMain.handle('duo:wakeAccountDevice', (_ev, targetDeviceKey: string) => ({
    ok: Boolean(accountSync?.sendWakeToDevice(targetDeviceKey)),
  }));

  ipcMain.handle('duo:startIrohHubProxy', async (_ev, irohAddr: string, token: string) => {
    if (!internetRemote) return { ok: false, error: 'Internet remote manager unavailable' };
    return internetRemote.startIrohHubProxy(irohAddr, token);
  });

  ipcMain.handle('duo:stopIrohHubProxy', () => {
    internetRemote?.stopIrohHubProxy();
    return true;
  });

  ipcMain.handle('duo:getDisplays', async () => {
    if (extendedDisplays) {
      const osDisplays = await extendedDisplays.getOsDisplays();
      return osDisplays.map((d) => ({
        id: d.sourceId,
        name: d.label,
        width: d.width,
        height: d.height,
        index: d.index,
        isPrimary: d.isPrimary,
      }));
    }
    const sources = await desktopCapturer.getSources({ types: ['screen'] });
    return sources.map((s, idx) => ({
      id: s.id,
      name: s.name || `Monitor #${idx + 1}`,
      width: 1920,
      height: 1080,
      index: idx + 1,
      isPrimary: idx === 0,
    }));
  });

  ipcMain.handle('duo:selectDisplay', (_ev, displayId: string) => {
    // Clear any stale queued Extend monitor sourceId so Duplicate / Second Screen Only
    // always captures the explicitly selected primary monitor instead of an old virtual display.
    captureSourceQueue.length = 0;
    selectedDisplaySourceId = displayId;
    return true;
  });

  ipcMain.handle('duo:listAdbDevices', () => listAdbDevices());
  ipcMain.handle('duo:enableUsbBridge', (_ev, serial?: string) =>
    hubServer
      ? hubServer.connectUsbDevice(serial)
      : enableUsbBridge(serial, HUB_PORT, ANDROID_MEDIA_PORT)
  );

  ipcMain.handle('duo:scanBluetoothDevices', () => hubServer?.scanBluetoothTargets() || []);
  ipcMain.handle('duo:getCachedBluetoothDevices', () => hubServer?.getCachedBluetoothTargets() || []);
  ipcMain.handle(
    'duo:getInstallerQr',
    async (_ev, osHint?: 'android' | 'windows' | 'auto' | 'pwa') => {
      const hostInfo = hubServer?.getHostInfo();
      const ip = hostInfo?.primaryIp || '127.0.0.1';
      const webPort = hubServer?.getWebAliasPort() || HUB_PORT;
      const url =
        osHint === 'pwa'
          ? `http://${ip}:${webPort}/app`
          : `http://${ip}:${HUB_PORT}/dl${osHint && osHint !== 'auto' ? `?os=${osHint}` : ''}`;
      const dataUrl = await QRCode.toDataURL(url, { width: 220, margin: 1 });
      return { url, dataUrl };
    }
  );
  ipcMain.handle('duo:getSoftApStatus', () => hubServer?.getSoftApStatus() || null);
  ipcMain.handle('duo:startSoftAp', () => hubServer?.startSoftAp() || null);
  ipcMain.handle('duo:stopSoftAp', () => hubServer?.stopSoftAp() || null);
  ipcMain.handle('duo:getNetworkStatus', () =>
    hubServer?.getNetworkConnectivitySnapshot() || {
      hasExternalNetwork: true,
      softApActive: false,
      activeInterfaces: [],
    }
  );
  ipcMain.handle('duo:openBluetoothAudioSettings', async () => {
    try {
      await shell.openExternal('ms-settings:bluetooth');
      return { ok: true };
    } catch (err) {
      return { ok: false, error: err instanceof Error ? err.message : String(err) };
    }
  });
  ipcMain.handle('duo:triggerUsbScan', () => hubServer?.triggerManualUsbScan() || []);
  ipcMain.handle('duo:installUsbApk', (_ev, serial: string) =>
    hubServer?.installUsbApk(serial) || { ok: false, error: 'Hub unavailable' }
  );
  ipcMain.handle('duo:openFloatingControlWindow', async (_ev, peerIds?: string[]) => {
    const iconPng = path.join(__dirname, '..', 'build', 'icon.png');
    const iconIco = path.join(__dirname, '..', 'build', 'icon.ico');
    const resolvedIcon = fs.existsSync(iconPng) ? iconPng : fs.existsSync(iconIco) ? iconIco : undefined;
    const listParam = Array.isArray(peerIds) && peerIds.length > 0 ? peerIds.join(',') : '';
    const hash = `#/floating-control${listParam ? `?peers=${encodeURIComponent(listParam)}` : ''}`;

    if (floatingControlWindow && !floatingControlWindow.isDestroyed()) {
      const isDev = process.argv.includes('--dev');
      if (isDev) {
        await floatingControlWindow.loadURL(`http://localhost:5173/${hash}`);
      } else {
        await floatingControlWindow.loadFile(path.join(__dirname, '..', 'dist', 'index.html'), {
          hash: hash.slice(1),
        });
      }
      if (floatingControlWindow.isMinimized()) floatingControlWindow.restore();
      floatingControlWindow.show();
      floatingControlWindow.focus();
      return { ok: true };
    }

    floatingControlWindow = new BrowserWindow({
      width: 460,
      height: 820,
      minWidth: 320,
      minHeight: 400,
      resizable: true,
      maximizable: true,
      minimizable: true,
      frame: false,
      titleBarStyle: 'hidden',
      backgroundColor: '#0D0D0D',
      icon: resolvedIcon,
      alwaysOnTop: true,
      webPreferences: {
        preload: path.join(__dirname, 'preload.js'),
        contextIsolation: true,
        nodeIntegration: false,
        backgroundThrottling: false,
      },
    });
    floatingControlWindow.on('closed', () => {
      floatingControlWindow = null;
    });
    const isDev = process.argv.includes('--dev');
    if (isDev) {
      await floatingControlWindow.loadURL(`http://localhost:5173/${hash}`);
    } else {
      await floatingControlWindow.loadFile(path.join(__dirname, '..', 'dist', 'index.html'), {
        hash: hash.slice(1),
      });
    }
    return { ok: true };
  });
  ipcMain.handle('duo:toggleFloatingFullscreen', () => {
    if (!floatingControlWindow || floatingControlWindow.isDestroyed()) return { fullscreen: false };
    const next = !floatingControlWindow.isFullScreen();
    floatingControlWindow.setFullScreen(next);
    return { fullscreen: next };
  });
  ipcMain.handle('duo:setFloatingAlwaysOnTop', (_ev, pinned: boolean) => {
    if (!floatingControlWindow || floatingControlWindow.isDestroyed()) return { pinned: false };
    floatingControlWindow.setAlwaysOnTop(Boolean(pinned));
    return { pinned: Boolean(pinned) };
  });
  ipcMain.handle('duo:closeFloatingControlWindow', () => {
    if (floatingControlWindow && !floatingControlWindow.isDestroyed()) {
      floatingControlWindow.close();
    }
    return { ok: true };
  });
  ipcMain.handle(
    'duo:sendInstallerSmart',
    (
      _ev,
      opts: {
        targetOs: 'android' | 'windows' | 'auto';
        method: 'auto' | 'nearby' | 'quickshare' | 'bluetooth_bait' | 'duo_lan';
        targetIp?: string;
        targetPort?: number;
        peerId?: string;
        targetName?: string;
        btAddress?: string;
      }
    ) => hubServer?.sendInstallerSmart(opts) || { ok: false, methodUsed: 'none', fileName: '', message: 'Hub unavailable', installUrl: '' }
  );
  ipcMain.handle('duo:pickAndSendFilesToPeers', async (_ev, targetPeerIds: string[]) => {
    if (!mainWindow || !hubServer) return [];
    const res = await dialog.showOpenDialog(mainWindow, {
      title: 'Chọn tệp gửi tới các thiết bị DUO',
      properties: ['openFile', 'multiSelections'],
    });
    if (res.canceled || res.filePaths.length === 0) return [];
    return hubServer.queueOutgoingFilesMulti(res.filePaths, targetPeerIds);
  });
  ipcMain.handle('duo:sendFilePathsToPeers', (_ev, filePaths: string[], targetPeerIds: string[]) => {
    if (!hubServer || !Array.isArray(filePaths)) return [];
    return hubServer.queueOutgoingFilesMulti(filePaths, targetPeerIds);
  });

  ipcMain.handle('duo:pickAndInspectAppPackages', async () => {
    if (!mainWindow) return [];
    const res = await dialog.showOpenDialog(mainWindow, {
      title: 'Chọn bộ cài ứng dụng Android (APK / APKS / XAPK / APKM / AAB)',
      properties: ['openFile', 'multiSelections'],
      filters: [
        {
          name: 'Gói ứng dụng Android',
          extensions: ['apk', 'apks', 'xapk', 'apkm', 'aab'],
        },
        { name: 'Tất cả tệp', extensions: ['*'] },
      ],
    });
    if (res.canceled || res.filePaths.length === 0) return [];
    return res.filePaths.map((fp) => inspectAppPackageFile(fp)).filter(Boolean);
  });

  ipcMain.handle(
    'duo:listPeerInstalledApps',
    async (_ev, peerIp: string, port = 19843, includeSystem = false) => {
      if (!peerIp) return { ok: false, apps: [], error: 'Thiếu địa chỉ IP Android' };
      // /api/apps is served by AndroidPeerHubServer on :19843 (never :19841 media server)
      const targetPort = !port || port === 19841 ? 19843 : port;
      return new Promise((resolve) => {
        const req = http.get(
          {
            hostname: peerIp,
            port: targetPort,
            path: `/api/apps?includeSystem=${includeSystem ? '1' : '0'}`,
            timeout: 15000,
          },
          (res) => {
            const chunks: Buffer[] = [];
            res.on('data', (c) => chunks.push(Buffer.from(c)));
            res.on('end', () => {
              const raw = Buffer.concat(chunks).toString('utf8');
              if ((res.statusCode || 500) >= 300) {
                resolve({ ok: false, apps: [], error: `HTTP ${res.statusCode}: ${raw.slice(0, 160)}` });
                return;
              }
              try {
                const parsed = JSON.parse(raw);
                resolve({
                  ok: Boolean(parsed.ok ?? true),
                  device: parsed.device || '',
                  apps: Array.isArray(parsed.apps) ? parsed.apps : [],
                });
              } catch (err) {
                resolve({ ok: false, apps: [], error: err instanceof Error ? err.message : 'JSON parse failed' });
              }
            });
          }
        );
        req.on('timeout', () => {
          req.destroy(new Error('Hết thời gian chờ danh sách App từ Android'));
        });
        req.on('error', (err) => {
          resolve({ ok: false, apps: [], error: err.message });
        });
      });
    }
  );

  ipcMain.handle(
    'duo:pullAndSendPeerApp',
    async (
      _ev,
      opts: {
        sourceIp: string;
        sourcePort?: number;
        packageName: string;
        format?: string;
        targetPeerIds?: string[];
      }
    ) => {
      if (!opts?.sourceIp || !opts?.packageName) {
        return { ok: false, error: 'Thiếu nguồn Android hoặc tên gói (packageName)' };
      }
      const dir = hubServer?.downloadsDir || path.join(os.homedir(), 'Downloads', 'DUO');
      fs.mkdirSync(dir, { recursive: true });
      const fmt = (opts.format || 'AUTO').toUpperCase();
      const urlPath = `/api/apps/extract?pkg=${encodeURIComponent(opts.packageName)}&format=${encodeURIComponent(fmt)}`;

      const targetPort = !opts.sourcePort || opts.sourcePort === 19841 ? 19843 : opts.sourcePort;
      const extracted = await new Promise<{
        ok: boolean;
        savedPath?: string;
        fileName?: string;
        format?: string;
        bytes?: number;
        error?: string;
      }>((resolve) => {
        const req = http.get(
          {
            hostname: opts.sourceIp,
            port: targetPort,
            path: urlPath,
            timeout: 180000,
          },
          (res) => {
            if ((res.statusCode || 500) >= 300) {
              const chunks: Buffer[] = [];
              res.on('data', (c) => chunks.push(Buffer.from(c)));
              res.on('end', () => {
                resolve({
                  ok: false,
                  error: `HTTP ${res.statusCode}: ${Buffer.concat(chunks).toString('utf8').slice(0, 180)}`,
                });
              });
              return;
            }
            const hdrName = String(res.headers['x-file-name'] || '');
            let fileName = '';
            if (hdrName) {
              try {
                fileName = decodeURIComponent(hdrName);
              } catch {
                fileName = hdrName;
              }
            }
            if (!fileName) {
              const cd = String(res.headers['content-disposition'] || '');
              const m = cd.match(/filename="?([^"]+)"?/i);
              if (m?.[1]) fileName = m[1];
            }
            if (!fileName) {
              const ext = fmt === 'AUTO' ? 'apk' : fmt.toLowerCase();
              fileName = `${opts.packageName}.${ext}`;
            }
            const safeName = path.basename(fileName.replace(/[/\\:*?"<>|]/g, '_'));
            const destPath = path.join(dir, safeName);
            const ws = fs.createWriteStream(destPath);
            let bytes = 0;
            res.on('data', (chunk: Buffer) => {
              bytes += chunk.length;
            });
            res.pipe(ws);
            ws.on('finish', () => {
              const actualFmt = String(res.headers['x-app-format'] || fmt);
              resolve({ ok: true, savedPath: destPath, fileName: safeName, format: actualFmt, bytes });
            });
            ws.on('error', (err) => {
              try {
                fs.unlinkSync(destPath);
              } catch {
                // ignore
              }
              resolve({ ok: false, error: err.message });
            });
          }
        );
        req.on('timeout', () => {
          req.destroy(new Error('Hết thời gian trích xuất gói App từ Android'));
        });
        req.on('error', (err) => resolve({ ok: false, error: err.message }));
      });

      if (!extracted.ok || !extracted.savedPath) return extracted;
      duoLogger.info('files', `Extracted app package from ${opts.sourceIp}: ${extracted.fileName} (${extracted.format})`, {
        bytes: extracted.bytes,
        targets: opts.targetPeerIds?.length || 0,
      });

      const targets = Array.isArray(opts.targetPeerIds) ? opts.targetPeerIds.filter(Boolean) : [];
      if (hubServer && targets.length > 0) {
        hubServer.queueOutgoingFilesMulti([extracted.savedPath], targets);
      }
      return extracted;
    }
  );
  ipcMain.handle('duo:pickAndSendFileViaBluetooth', async (_ev, btAddress?: string) => {
    if (!mainWindow) return { ok: false, channel: 'bluetooth', error: 'No window' };
    const res = await dialog.showOpenDialog(mainWindow, {
      title: 'Chọn tệp gửi qua Bluetooth OBEX',
      properties: ['openFile'],
    });
    if (res.canceled || res.filePaths.length === 0) return { ok: false, channel: 'bluetooth', cancelled: true };
    return launchWindowsBluetoothSend(res.filePaths[0], btAddress);
  });
  ipcMain.handle('duo:sendFileViaBluetooth', (_ev, filePath: string, btAddress?: string) =>
    launchWindowsBluetoothSend(filePath, btAddress)
  );
  ipcMain.handle('duo:shareFileNearby', (_ev, filePath?: string) =>
    openWindowsNearbyShare(filePath)
  );
  ipcMain.handle('duo:copyFilesClipboard', (_ev, filePaths: string[], mode: 'copy' | 'cut') =>
    copyFilesToWindowsClipboard(filePaths, mode)
  );
  ipcMain.handle('duo:readClipboardText', async () => {
    try {
      const text = await Promise.resolve(clipboard.readText());
      return typeof text === 'string' ? text : '';
    } catch {
      return '';
    }
  });
  ipcMain.handle('duo:writeClipboardText', (_ev, text: string) => {
    try {
      if (typeof text === 'string' && text.length > 0) {
        clipboard.writeText(text);
        return true;
      }
      return false;
    } catch {
      return false;
    }
  });
  ipcMain.handle('duo:pickAndSendFiles', async () => {
    if (!mainWindow || !hubServer) return [];
    const res = await dialog.showOpenDialog(mainWindow, {
      title: 'Send Files to Android',
      properties: ['openFile', 'multiSelections'],
    });
    if (res.canceled || res.filePaths.length === 0) return [];
    return res.filePaths.map((fp) => hubServer!.queueOutgoingFile(fp)).filter(Boolean);
  });

  ipcMain.handle('duo:sendFilePaths', (_ev, filePaths: string[]) => {
    if (!hubServer || !Array.isArray(filePaths)) return [];
    return filePaths.map((fp) => hubServer!.queueOutgoingFile(fp)).filter(Boolean);
  });

  // Resumable Direct File Upload to Remote Host (queries /api/files/upload/status & resumes via X-File-Offset!)
  const computeFileFingerprint = (filePath: string, size: number): string => {
    try {
      const fd = fs.openSync(filePath, 'r');
      const buf = Buffer.alloc(Math.min(64 * 1024, Math.max(0, size)));
      const read = buf.length > 0 ? fs.readSync(fd, buf, 0, buf.length, 0) : 0;
      fs.closeSync(fd);
      const hash = crypto.createHash('sha1').update(buf.subarray(0, read)).digest('hex').slice(0, 12);
      return `${size}:${hash}`;
    } catch {
      return `${size}:0`;
    }
  };

  const queryRemoteUploadStatus = (
    hostIp: string,
    port: number,
    id: string,
    size: number,
    fp: string
  ): Promise<{ offset: number; complete: boolean }> =>
    new Promise((resolve) => {
      const q = `/api/files/upload/status?id=${encodeURIComponent(id)}&size=${size}&fp=${encodeURIComponent(fp)}`;
      const req = http.request({ hostname: hostIp, port, path: q, method: 'GET', timeout: 3500 }, (res) => {
        let raw = '';
        res.on('data', (c) => { raw += String(c); });
        res.on('end', () => {
          if ((res.statusCode || 500) >= 300) {
            resolve({ offset: 0, complete: false });
            return;
          }
          try {
            const j = JSON.parse(raw) as { offset?: number; complete?: boolean };
            resolve({ offset: Math.max(0, Number(j.offset || 0)), complete: Boolean(j.complete) });
          } catch {
            resolve({ offset: 0, complete: false });
          }
        });
      });
      req.on('error', () => resolve({ offset: 0, complete: false }));
      req.on('timeout', () => { req.destroy(); resolve({ offset: 0, complete: false }); });
      req.end();
    });

  const pendingRemoteUploads = new Map<string, { hostIp: string; port: number; filePath: string }>();

  const uploadFileToRemoteHost = async (
    hostIp: string,
    port: number,
    filePath: string,
    forceReset = false
  ): Promise<{ ok: boolean; name: string; bytes?: number; paused?: boolean; error?: string }> => {
    if (!fs.existsSync(filePath)) {
      return { ok: false, name: path.basename(filePath), error: 'File not found' };
    }
    const stat = fs.statSync(filePath);
    const name = path.basename(filePath);
    const targetPort = port || HUB_PORT;
    const fp = computeFileFingerprint(filePath, stat.size);
    const transferId = crypto.createHash('sha1').update(`${name}|${stat.size}|${fp}|${hostIp}:${targetPort}`).digest('hex').slice(0, 12);

    const st = forceReset
      ? { offset: 0, complete: false }
      : await queryRemoteUploadStatus(hostIp, targetPort, transferId, stat.size, fp);
    if (st.complete && stat.size > 0) {
      pendingRemoteUploads.delete(transferId);
      return { ok: true, name, bytes: stat.size };
    }
    const resumeOffset = Math.min(stat.size, Math.max(0, st.offset));
    const remaining = Math.max(0, stat.size - resumeOffset);

    return new Promise((resolve) => {
      const req = http.request(
        {
          hostname: hostIp,
          port: targetPort,
          path: '/api/files/upload',
          method: 'POST',
          headers: {
            'Content-Type': 'application/octet-stream',
            'Content-Length': remaining,
            'X-File-Name': encodeURIComponent(name),
            'X-File-Size': String(stat.size),
            'X-File-Offset': String(resumeOffset),
            'X-File-Fingerprint': fp,
            'X-Transfer-Id': transferId,
          },
        },
        (res) => {
          res.resume();
          const code = res.statusCode || 500;
          if (code === 409 && !forceReset) {
            void uploadFileToRemoteHost(hostIp, targetPort, filePath, true).then(resolve);
            return;
          }
          if (code < 300) {
            pendingRemoteUploads.delete(transferId);
            resolve({ ok: true, name, bytes: stat.size });
          } else {
            pendingRemoteUploads.set(transferId, { hostIp, port: targetPort, filePath });
            resolve({ ok: false, name, bytes: stat.size, paused: true, error: `HTTP ${code}` });
          }
        }
      );
      req.on('error', (err) => {
        pendingRemoteUploads.set(transferId, { hostIp, port: targetPort, filePath });
        resolve({ ok: false, name, bytes: stat.size, paused: true, error: err.message });
      });
      const rs = fs.createReadStream(filePath, { start: resumeOffset, highWaterMark: 256 * 1024 });
      rs.on('error', (err) => {
        req.destroy(err);
      });
      rs.pipe(req);
    });
  };

  ipcMain.handle('duo:resumeTransfer', async (_ev, id: string) => {
    const pendingRemote = pendingRemoteUploads.get(id);
    if (pendingRemote) {
      return uploadFileToRemoteHost(pendingRemote.hostIp, pendingRemote.port, pendingRemote.filePath);
    }
    const ok = hubServer?.resumeOutgoingTransfer(id) ?? false;
    return { ok };
  });

  ipcMain.handle('duo:pickAndSendFilesToRemoteHost', async (_ev, hostIp: string, port: number) => {
    if (!mainWindow) return [];
    const res = await dialog.showOpenDialog(mainWindow, {
      title: `Send Files to ${hostIp}`,
      properties: ['openFile', 'multiSelections'],
    });
    if (res.canceled || res.filePaths.length === 0) return [];
    const results = [];
    for (const fp of res.filePaths) {
      results.push(await uploadFileToRemoteHost(hostIp, port || HUB_PORT, fp));
    }
    return results;
  });

  ipcMain.handle('duo:uploadFilePathsToRemoteHost', async (_ev, hostIp: string, port: number, filePaths: string[]) => {
    const results = [];
    for (const fp of filePaths || []) {
      results.push(await uploadFileToRemoteHost(hostIp, port || HUB_PORT, fp));
    }
    return results;
  });

  ipcMain.handle('duo:downloadRemoteFile', async (_ev, downloadUrl: string, fileName: string) => {
    try {
      const dir = hubServer?.downloadsDir || path.join(os.homedir(), 'Downloads', 'DUO');
      fs.mkdirSync(dir, { recursive: true });
      const safeName = path.basename((fileName || `duo_${Date.now()}`).replace(/[/\\:*?"<>|]/g, '_'));
      const dest = path.join(dir, safeName);
      const res = await fetch(downloadUrl);
      if (!res.ok) return { ok: false, error: `HTTP ${res.status}` };
      const buf = Buffer.from(await res.arrayBuffer());
      fs.writeFileSync(dest, buf);
      return { ok: true, filePath: dest, name: safeName, bytes: buf.length };
    } catch (err) {
      return { ok: false, error: err instanceof Error ? err.message : 'Download failed' };
    }
  });

  ipcMain.handle('duo:getTransfers', () => hubServer?.getTransfers() || []);
  ipcMain.handle('duo:deleteTransfers', (_ev, ids: string[], deleteLocalFiles = true) =>
    hubServer?.deleteTransfers(Array.isArray(ids) ? ids : [], Boolean(deleteLocalFiles)) || []
  );
  ipcMain.handle('duo:clearTransfers', (_ev, deleteLocalFiles = true) =>
    hubServer?.clearTransfers(Boolean(deleteLocalFiles)) || []
  );
  ipcMain.handle('duo:selectDownloadsFolder', async () => {
    if (!mainWindow || !hubServer) return hubServer?.downloadsDir || '';
    const res = await dialog.showOpenDialog(mainWindow, {
      title: 'Chọn thư mục lưu tệp tải xuống DUO',
      defaultPath: hubServer.downloadsDir,
      properties: ['openDirectory', 'createDirectory'],
    });
    if (!res.canceled && res.filePaths[0]) {
      return hubServer.setDownloadsDir(res.filePaths[0]);
    }
    return hubServer.downloadsDir;
  });
  ipcMain.handle('duo:resetDownloadsFolder', () => hubServer?.setDownloadsDir('') || '');
  ipcMain.handle('duo:openDownloadsFolder', async () => {
    if (hubServer) await shell.openPath(hubServer.downloadsDir);
  });
  ipcMain.handle('duo:openFilePath', async (_ev, filePath: string) => {
    if (!filePath) return '';
    return shell.openPath(filePath);
  });
  ipcMain.handle('duo:revealFile', (_ev, filePath: string) => {
    if (filePath) shell.showItemInFolder(filePath);
  });

  ipcMain.handle('duo:getWindowsMusic', () => ({
    tracks: hubServer?.musicLibrary.getTracks().map(({ filePath: _fp, ...pub }) => pub) || [],
    folders: hubServer?.musicLibrary.getFolders() || [],
  }));

  ipcMain.handle('duo:addMusicFolder', async () => {
    if (!mainWindow || !hubServer) return { tracks: [], folders: [] };
    const res = await dialog.showOpenDialog(mainWindow, {
      title: 'Add Hi-Res / DSD / FLAC Music Folder',
      properties: ['openDirectory'],
    });
    if (!res.canceled && res.filePaths[0]) {
      hubServer.musicLibrary.addFolder(res.filePaths[0]);
      hubServer.syncWindowsMusicToPeer();
    }
    return {
      tracks: hubServer.musicLibrary.getTracks().map(({ filePath: _fp, ...pub }) => pub),
      folders: hubServer.musicLibrary.getFolders(),
    };
  });

  ipcMain.handle('duo:addMusicFiles', async () => {
    if (!mainWindow || !hubServer) return { tracks: [], folders: [] };
    const res = await dialog.showOpenDialog(mainWindow, {
      title: 'Add Hi-Res Audio Files (DSD, FLAC, WAV, Lossless)',
      properties: ['openFile', 'multiSelections'],
      filters: [
        {
          name: 'Hi-Res & Lossless Audio',
          extensions: ['dsf', 'dff', 'flac', 'wav', 'aiff', 'aif', 'alac', 'wv', 'ape', 'm4a', 'aac', 'mp3', 'ogg', 'opus'],
        },
      ],
    });
    if (!res.canceled && res.filePaths.length > 0) {
      hubServer.musicLibrary.addFiles(res.filePaths);
      hubServer.syncWindowsMusicToPeer();
    }
    return {
      tracks: hubServer.musicLibrary.getTracks().map(({ filePath: _fp, ...pub }) => pub),
      folders: hubServer.musicLibrary.getFolders(),
    };
  });

  ipcMain.handle('duo:rescanMusic', () => {
    if (!hubServer) return { tracks: [], folders: [] };
    hubServer.musicLibrary.scan();
    hubServer.syncWindowsMusicToPeer();
    return {
      tracks: hubServer.musicLibrary.getTracks().map(({ filePath: _fp, ...pub }) => pub),
      folders: hubServer.musicLibrary.getFolders(),
    };
  });

  ipcMain.handle('duo:winMinimize', () => mainWindow?.minimize());
  ipcMain.handle('duo:winToggleMaximize', () => {
    if (!mainWindow) return;
    if (mainWindow.isMaximized()) mainWindow.unmaximize();
    else mainWindow.maximize();
  });
  ipcMain.handle('duo:winClose', () => mainWindow?.close());
}

if (gotSingleInstanceLock) {
app.whenReady().then(async () => {
  authStore = new WindowsAuthStore(app.getPath('userData'));
  startSystemKeepAwake(authStore.getKeepAwakeEnabled());
  hubServer = new DuoHubServer(undefined, authStore);
  secureDesktopBridge = new SecureDesktopBridge();
  secureDesktopBridge.onStateChanged((st) => {
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('duo:secureDesktopState', st);
    }
  });
  hubServer.setSecureDesktopInputInterceptor((msg) => secureDesktopBridge?.forwardInputIfSecureDesktop(msg) ?? false);
  secureDesktopBridge.start();
  logExporter = new DuoLogExporter(app.getPath('userData'), authStore);
  hubServer.setLogExporter(logExporter);
  hubServer.setIncomingInstallerOfferHandler((offer: InstallerPushOffer) => {
    const focusApp = () => {
      if (mainWindow && !mainWindow.isDestroyed()) {
        if (mainWindow.isMinimized()) mainWindow.restore();
        mainWindow.show();
        mainWindow.focus();
        mainWindow.webContents.send('duo:incomingInstallerOffer', offer);
      }
    };
    showWindowsInstallerNotification(offer, focusApp);
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('duo:incomingInstallerOffer', offer);
    }
  });
  relayClient = new DuoRelayClient(hubServer);
  internetRemote = new DuoInternetRemoteManager({
    dataDir: app.getPath('userData'),
    hubPort: HUB_PORT,
    deviceId: authStore.getDeviceId(),
    password: authStore.getInternetRemotePassword(),
    enabled: authStore.getInternetRemoteEnabled(),
    keepAwake: authStore.getKeepAwakeEnabled(),
    onStatusChanged: (st) => {
      if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.webContents.send('duo:internetRemoteStatus', st);
      }
      if (st.ready) {
        accountSync?.publishSelfPresenceNow();
      }
    },
    onAccessGateChanged: (enabled, token, kickActive) => {
      hubServer?.setInternetAccessGate(enabled, token, kickActive);
    },
  });
  accountSync = new DuoAccountSyncManager({
    dataDir: app.getPath('userData'),
    selfDeviceKey: `win-${authStore.getDeviceId().replace(/[^0-9A-Za-z]/g, '')}`,
    selfDeviceProvider: () => {
      const hostInfo = hubServer?.getHostInfo();
      const inetSt = internetRemote?.getStatus();
      const rdpInfo = internetRemote?.getRdpBeaconInfo();
      return {
        deviceId: authStore?.getDeviceId() || '000-000-000',
        deviceName: hostInfo?.deviceName || os.hostname(),
        os: 'windows',
        lanIp: hostInfo?.primaryIp || '127.0.0.1',
        port: HUB_PORT,
        screenWidth: hostInfo?.screenWidth || 1920,
        screenHeight: hostInfo?.screenHeight || 1080,
        tunnelUrl: inetSt?.tunnelUrl || '',
        irohAddr: internetRemote?.getIrohAddr() || '',
        internetToken: internetRemote?.getAccessToken() || '',
        internetPassword: authStore?.getInternetRemotePassword() || '',
        rdpEnabled: Boolean(rdpInfo?.enabled),
        rdpPort: rdpInfo?.port || 3389,
        rdpUser: rdpInfo?.username || '',
        directHosts: rdpInfo?.directHosts || [],
      };
    },
    onSnapshotChanged: (snap) => {
      if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.webContents.send('duo:accountSyncSnapshot', snap);
      }
    },
    onRemoteSettingsApplied: (settings) => {
      if (typeof settings.keepAwakeEnabled === 'boolean') {
        authStore?.setKeepAwakeEnabled(settings.keepAwakeEnabled);
        startSystemKeepAwake(settings.keepAwakeEnabled);
        internetRemote?.setKeepAwakeState(settings.keepAwakeEnabled);
      }
      if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.webContents.send('duo:accountSettingsSynced', settings);
      }
    },
    onRemoteWakeReceived: () => {
      try {
        startSystemKeepAwake(true);
        if (mainWindow && !mainWindow.isDestroyed()) {
          if (mainWindow.isMinimized()) mainWindow.restore();
          mainWindow.showInactive();
        }
      } catch {
        // ignore
      }
    },
  });
  extendedDisplays = new ExtendedDisplayManager(app.getPath('userData'));
  hubServer.setDisplayManager(extendedDisplays);
  hubServer.setPeerDisconnectedHandler((peerId) => {
    extendedDisplays?.removePeer(peerId);
  });
  hubServer.setExtendedRectResolver((peerId) => extendedDisplays?.getTargetRectForPeer(peerId));

  const startHubWithRecovery = async (): Promise<void> => {
    try {
      await hubServer!.start();
      console.log(`[DUO vtrợ] Hub listening on :${HUB_PORT} · Mesh Proxy :19845 · Global ID: ${authStore!.getDeviceId()}`);
      duoLogger.info('system', `DUO Windows vtrợ ready (Global ID ${authStore!.getDeviceId()})`);
    } catch (err) {
      const code = (err as NodeJS.ErrnoException)?.code || '';
      const msg = err instanceof Error ? err.message : String(err);
      if (code === 'EADDRINUSE' || msg.includes('EADDRINUSE')) {
        duoLogger.warn('system', `Port ${HUB_PORT} busy — attempting to reclaim from stale DUO instance...`);
        const rec = await reclaimPortFromStaleDuo(HUB_PORT);
        if (rec.reclaimed) {
          duoLogger.info('system', `Reclaimed port ${HUB_PORT} from previous DUO process (${rec.ownerInfo}), retrying Hub start`);
          await hubServer!.start();
          console.log(`[DUO vtrợ] Hub listening on :${HUB_PORT} after stale-instance takeover · Global ID: ${authStore!.getDeviceId()}`);
          duoLogger.info('system', `DUO Windows vtrợ ready after reclaiming :${HUB_PORT}`);
          return;
        }
        duoLogger.error('system', `Port ${HUB_PORT} is held by another application (${rec.ownerInfo}): ${msg}`);
      } else {
        console.error('[DUO] Failed to start hub server:', err);
        duoLogger.error('system', `Failed to start hub server: ${msg}`);
      }
    }
  };
  await startHubWithRecovery();

  process.on('uncaughtException', (err) => {
    duoLogger.error('system', `Uncaught exception: ${err.message}`, { stack: err.stack?.slice(0, 400) });
  });
  process.on('unhandledRejection', (reason) => {
    duoLogger.error('system', `Unhandled rejection: ${String(reason)}`);
  });

  if (authStore.getRelayUrl()) {
    relayClient.start(authStore.getRelayUrl(), authStore.getDeviceId(), authStore.getSession()?.token || '');
  }
  internetRemote.start();
  accountSync.start();
  // Auto-inspect native Windows RDP (port 3389, user, VPN/LAN direct endpoints) and auto-optimize 60fps GPU + P2P UDP on startup!
  const applyRdpStateToServices = (st: Awaited<ReturnType<typeof inspectWindowsRdpState>>) => {
    hubServer?.setRdpBridgePort(st.port);
    internetRemote?.setRdpBeaconInfo({
      enabled: st.enabled && st.listening,
      port: st.port,
      username: st.username,
      directHosts: st.directCandidates.map((c) => ({ host: c.host, port: c.port, kind: c.kind })),
    });
    accountSync?.publishSelfPresenceNow();
    if (mainWindow && !mainWindow.isDestroyed()) {
      mainWindow.webContents.send('duo:windowsRdpState', st);
    }
  };

  void inspectWindowsRdpState().then(async (st) => {
    applyRdpStateToServices(st);
    if (st.supported && (!st.enabled || !st.listening || !st.optimized60fps)) {
      duoLogger.info('network', 'Auto-optimizing Windows RDP (60fps GPU H.264 + P2P UDP 19849) on startup...');
      // Wait briefly so the main DUO window appears first before applying/elevating once
      await new Promise((r) => setTimeout(r, 1500));
      const res = await autoSetupWindowsRdp();
      applyRdpStateToServices(res.state);
    }
  });

  registerIpcHandlers();
  // Keep Windows Startup entry pointing to THIS latest DUO.exe if user enabled auto-start
  try {
    if (app.isPackaged && app.getLoginItemSettings().openAtLogin) {
      app.setLoginItemSettings({ openAtLogin: true, args: ['--startup'] });
    }
  } catch {
    // ignore
  }
  await createWindow();

  // Persistent Windows System Tray so KVM, File Transfers & Music keep running seamlessly in background!
  try {
    const iconPng = path.join(__dirname, '..', 'build', 'icon.png');
    const iconIco = path.join(__dirname, '..', 'build', 'icon.ico');
    const trayPath = fs.existsSync(iconPng) ? iconPng : fs.existsSync(iconIco) ? iconIco : '';
    const trayImg = trayPath ? nativeImage.createFromPath(trayPath).resize({ width: 16, height: 16 }) : nativeImage.createEmpty();
    appTray = new Tray(trayImg);
    appTray.setToolTip('DUO Remote Desktop · KVM, Files & Music');
    appTray.setContextMenu(
      Menu.buildFromTemplate([
        {
          label: 'Mở cửa sổ DUO',
          click: () => {
            if (!mainWindow || mainWindow.isDestroyed()) {
              void createWindow();
            } else {
              if (mainWindow.isMinimized()) mainWindow.restore();
              mainWindow.show();
              mainWindow.focus();
            }
          },
        },
        {
          label: 'Kéo chuột KVM về Màn chính #1',
          click: () => {
            hubServer?.focusKvmPeer('windows-host');
          },
        },
        { type: 'separator' },
        {
          label: 'Thoát hoàn toàn DUO',
          click: () => {
            isQuitting = true;
            app.quit();
          },
        },
      ])
    );
    appTray.on('double-click', () => {
      if (!mainWindow || mainWindow.isDestroyed()) {
        void createWindow();
      } else {
        if (mainWindow.isMinimized()) mainWindow.restore();
        mainWindow.show();
        mainWindow.focus();
      }
    });
  } catch {
    // ignore tray creation failure on headless sessions
  }

  // Global shortcut Ctrl+Shift+P opens the Windows-style Project Panel (like Win+P!)
  try {
    globalShortcut.register('CommandOrControl+Shift+P', () => {
      if (extendedDisplays?.isPrimaryBlankActive()) {
        extendedDisplays.disablePrimaryBlankCurtain();
        mainWindow?.webContents.send('duo:projectCurtainRestored', {});
      }
      if (mainWindow && !mainWindow.isDestroyed()) {
        if (mainWindow.isMinimized()) mainWindow.restore();
        mainWindow.show();
        mainWindow.focus();
        mainWindow.webContents.send('duo:toggleProjectDrawer');
      }
    });
  } catch {
    // ignore shortcut conflict
  }

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) void createWindow();
  });
});
}

app.on('before-quit', () => {
  isQuitting = true;
});

app.on('will-quit', () => {
  stopSystemKeepAwake();
  try {
    appTray?.destroy();
    appTray = null;
    globalShortcut.unregisterAll();
  } catch {
    // ignore
  }
});

app.on('window-all-closed', () => {
  stopSystemKeepAwake();
  try {
    bondingSwitcher?.emergencyOff();
  } catch {
    // ignore
  }
  extendedDisplays?.closeAll();
  nativeLoopbackCapture?.stop();
  secureDesktopBridge?.stop();
  stopWindowsVolumeHelper();
  stopAllLocalRdpBridges();
  accountSync?.stop();
  internetRemote?.stop();
  relayClient?.stop();
  hubServer?.stop();
  if (process.platform !== 'darwin') app.quit();
});
