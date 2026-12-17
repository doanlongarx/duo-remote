import { app, BrowserWindow, desktopCapturer, dialog, globalShortcut, ipcMain, screen, session, shell } from 'electron';
import fs from 'fs';
import os from 'os';
import path from 'path';
import QRCode from 'qrcode';
import { enableUsbBridge, listAdbDevices, rotateAndroidScreenViaAdb } from './adbBridge';
import { AuthChannel, AuthProviderConfig, WindowsAuthStore } from './authStore';
import { ExtendedDisplayManager, ProjectMode } from './extendedDisplay';
import { ANDROID_MEDIA_PORT, DuoHubServer, HUB_PORT } from './hubServer';
import { DuoRelayClient } from './relayClient';
import { checkOnlineUpdate, downloadUpdateAsset } from './updater';
import { rotatePrimaryDisplay, wakeWindowsDisplay } from './win32Input';

app.commandLine.appendSwitch('enable-features', 'PlatformHEVCDecoderSupport,MediaFoundationHardwareH264Encoding,WebCodecs');
app.commandLine.appendSwitch('disable-renderer-backgrounding');
app.commandLine.appendSwitch('disable-background-timer-throttling');
app.commandLine.appendSwitch('autoplay-policy', 'no-user-gesture-required');

let mainWindow: BrowserWindow | null = null;
let authStore: WindowsAuthStore | null = null;
let hubServer: DuoHubServer | null = null;
let relayClient: DuoRelayClient | null = null;
let extendedDisplays: ExtendedDisplayManager | null = null;
let selectedDisplaySourceId: string | null = null;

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

  session.defaultSession.setDisplayMediaRequestHandler(async (_request, callback) => {
    try {
      const sources = await desktopCapturer.getSources({ types: ['screen', 'window'] });
      const chosen =
        (selectedDisplaySourceId && sources.find((s) => s.id === selectedDisplaySourceId)) ||
        sources.find((s) => s.id.startsWith('screen:')) ||
        sources[0];
      if (!chosen) {
        callback({});
        return;
      }
      callback({ video: chosen, audio: 'loopback' });
    } catch (err) {
      console.error('[DisplayMedia] Error:', err);
      callback({});
    }
  });

  mainWindow.once('ready-to-show', () => {
    mainWindow?.show();
  });

  const isDev = process.argv.includes('--dev');
  if (isDev) {
    await mainWindow.loadURL('http://localhost:5173');
  } else {
    await mainWindow.loadFile(path.join(__dirname, '..', 'dist', 'index.html'));
  }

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
  ipcMain.handle('duo:setPeerAudioSync', (_ev, peerId: string, enabled: boolean) =>
    hubServer?.setPeerAudioSync(peerId, enabled) || []
  );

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
      const slot = await extendedDisplays.assignDisplayToPeer(opts);
      if (slot.sourceId) selectedDisplaySourceId = slot.sourceId;
      return slot;
    }
  );

  // Auto-Discovery & Remote Device Wake-Up (Windows <-> Android)
  ipcMain.handle('duo:getDiscoveredDevices', () => hubServer?.getDiscoveredDevices() || []);
  ipcMain.handle('duo:wakeDevice', (_ev, targetIdOrIp: string) => hubServer?.wakeDevice(targetIdOrIp) || { ok: false });
  ipcMain.handle('duo:inviteDevice', (_ev, ip: string, peerId?: string) =>
    hubServer?.inviteDeviceToConnect(ip, peerId) || { ok: false }
  );
  ipcMain.handle('duo:wakeHostDisplay', () => wakeWindowsDisplay());
  ipcMain.handle('duo:focusExtendedWindow', (_ev, peerId: string) => extendedDisplays?.focusVirtualWindow(peerId) || false);

  ipcMain.handle('duo:getExtendedSlots', () => extendedDisplays?.getSlots() || []);

  // Windows-Style 4-Mode Project Switcher (PC/Android Screen Only, Duplicate, Extend, Second Screen Only)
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
        if (opts.mode === 'source_only') {
          extendedDisplays.disablePrimaryBlankCurtain();
          extendedDisplays.removePeer(opts.peerId);
          return { mode: opts.mode, slot: null, curtainActive: false, excludedFromCapture: false };
        }
        if (opts.mode === 'duplicate') {
          extendedDisplays.disablePrimaryBlankCurtain();
          const slot = await extendedDisplays.assignDisplayToPeer({
            peerId: opts.peerId,
            peerName: opts.peerName,
            mode: 'mirror',
            projectMode: 'duplicate',
            width: opts.width,
            height: opts.height,
            position: opts.position,
          });
          if (slot.sourceId) selectedDisplaySourceId = slot.sourceId;
          return { mode: opts.mode, slot, curtainActive: false, excludedFromCapture: false };
        }
        if (opts.mode === 'extend') {
          extendedDisplays.disablePrimaryBlankCurtain();
          const slot = await extendedDisplays.assignDisplayToPeer({
            peerId: opts.peerId,
            peerName: opts.peerName,
            mode: 'extend',
            projectMode: 'extend',
            width: opts.width,
            height: opts.height,
            position: opts.position,
          });
          if (slot.sourceId) selectedDisplaySourceId = slot.sourceId;
          return { mode: opts.mode, slot, curtainActive: false, excludedFromCapture: false };
        }
        if (opts.mode === 'second_only') {
          const slot = await extendedDisplays.assignDisplayToPeer({
            peerId: opts.peerId,
            peerName: opts.peerName,
            mode: 'mirror',
            projectMode: 'second_only',
            width: opts.width,
            height: opts.height,
            position: opts.position,
          });
          if (slot.sourceId) selectedDisplaySourceId = slot.sourceId;
          const curtain = await extendedDisplays.enablePrimaryBlankCurtain(opts.peerName, () => {
            hubServer?.setPeerProjectMode(opts.peerId, 'duplicate');
            mainWindow?.webContents.send('duo:projectCurtainRestored', { peerId: opts.peerId });
          });
          return {
            mode: opts.mode,
            slot,
            curtainActive: curtain.active,
            excludedFromCapture: curtain.excludedFromCapture,
          };
        }
      }

      // When Android is source (android_to_win), always ensure PC curtain is off
      extendedDisplays.disablePrimaryBlankCurtain();
      return { mode: opts.mode, slot: null, curtainActive: false, excludedFromCapture: false };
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
  ipcMain.handle('duo:setPrimaryMeshNode', (_ev, nodeId: string) => hubServer?.netMesh.setPrimaryNode(nodeId) || null);

  // Multi-Room Hi-Res Audio Pre-Cache & Synchronized Play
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
        positionMs: number;
        qualityMode: string;
        volume?: number;
      }
    ) => {
      return hubServer?.broadcastMusicSyncPlay(opts) || { startAtServerMs: Date.now() + 300 };
    }
  );

  // Online In-App Auto-Updater (GitHub Releases — Windows .exe priority)
  ipcMain.handle('duo:checkOnlineUpdate', () => checkOnlineUpdate());
  ipcMain.handle('duo:downloadUpdate', (_ev, url: string, fileName: string) => downloadUpdateAsset(url, fileName));
  ipcMain.handle('duo:downloadAndInstallUpdate', async (_ev, url: string, fileName: string) => {
    const res = await downloadUpdateAsset(url, fileName || 'DUO-Setup.exe');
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

  ipcMain.handle('duo:getDisplays', async () => {
    const sources = await desktopCapturer.getSources({ types: ['screen', 'window'] });
    const displays = screen.getAllDisplays();
    const screenSources = sources.filter((s) => s.id.startsWith('screen:'));
    const extendedWinSources = sources.filter((s) => s.name.includes('DUO Extended Monitor'));
    return [
      ...screenSources.map((s, idx) => {
        const d = displays[idx] || screen.getPrimaryDisplay();
        return {
          id: s.id,
          name: s.name || `Display ${idx + 1}`,
          width: Math.round(d.size.width * d.scaleFactor),
          height: Math.round(d.size.height * d.scaleFactor),
        };
      }),
      ...extendedWinSources.map((s) => ({
        id: s.id,
        name: s.name,
        width: 1920,
        height: 1080,
      })),
    ];
  });

  ipcMain.handle('duo:selectDisplay', (_ev, displayId: string) => {
    selectedDisplaySourceId = displayId;
    return true;
  });

  ipcMain.handle('duo:listAdbDevices', () => listAdbDevices());
  ipcMain.handle('duo:enableUsbBridge', (_ev, serial?: string) =>
    enableUsbBridge(serial, HUB_PORT, ANDROID_MEDIA_PORT)
  );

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

  ipcMain.handle('duo:getTransfers', () => hubServer?.getTransfers() || []);
  ipcMain.handle('duo:openDownloadsFolder', async () => {
    if (hubServer) await shell.openPath(hubServer.downloadsDir);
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

app.whenReady().then(async () => {
  authStore = new WindowsAuthStore(app.getPath('userData'));
  hubServer = new DuoHubServer(undefined, authStore);
  relayClient = new DuoRelayClient(hubServer);
  extendedDisplays = new ExtendedDisplayManager();
  hubServer.setExtendedRectResolver((peerId) => extendedDisplays?.getTargetRectForPeer(peerId));

  try {
    await hubServer.start();
    console.log(`[DUO v2.4.0] Hub listening on :${HUB_PORT} · Mesh Proxy :19845 · Global ID: ${authStore.getDeviceId()}`);
  } catch (err) {
    console.error('[DUO] Failed to start hub server:', err);
  }

  if (authStore.getRelayUrl()) {
    relayClient.start(authStore.getRelayUrl(), authStore.getDeviceId(), authStore.getSession()?.token || '');
  }

  registerIpcHandlers();
  await createWindow();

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

app.on('will-quit', () => {
  try {
    globalShortcut.unregisterAll();
  } catch {
    // ignore
  }
});

app.on('window-all-closed', () => {
  extendedDisplays?.closeAll();
  relayClient?.stop();
  hubServer?.stop();
  if (process.platform !== 'darwin') app.quit();
});
