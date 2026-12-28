import { contextBridge, ipcRenderer, webUtils } from 'electron';

contextBridge.exposeInMainWorld('duo', {
  getHostInfo: (): Promise<unknown> => ipcRenderer.invoke('duo:getHostInfo'),
  getPairingQr: (): Promise<{ dataUrl: string; payload: string }> => ipcRenderer.invoke('duo:getPairingQr'),
  getDisplays: (): Promise<unknown[]> => ipcRenderer.invoke('duo:getDisplays'),
  selectDisplay: (displayId: string): Promise<boolean> => ipcRenderer.invoke('duo:selectDisplay', displayId),

  // Multi-Device & Extended Display (Monitor #2, #3, ..., #N)
  getPeers: (): Promise<unknown[]> => ipcRenderer.invoke('duo:getPeers'),
  setActivePeer: (peerId: string): Promise<unknown> => ipcRenderer.invoke('duo:setActivePeer', peerId),
  disconnectPeer: (peerId: string): Promise<{ ok: boolean }> => ipcRenderer.invoke('duo:disconnectPeer', peerId),
  becomeClientOfPeer: (
    peerId: string
  ): Promise<{ ok: boolean; hostIp?: string; hostPort?: number; error?: string }> =>
    ipcRenderer.invoke('duo:becomeClientOfPeer', peerId),
  reclaimHostRole: (): Promise<{ ok: boolean }> => ipcRenderer.invoke('duo:reclaimHostRole'),
  assignExtendedDisplay: (opts: {
    peerId: string;
    peerName: string;
    mode: 'mirror' | 'extend';
    width: number;
    height: number;
    position?: 'right' | 'left' | 'top' | 'bottom';
  }): Promise<unknown> => ipcRenderer.invoke('duo:assignExtendedDisplay', opts),
  // Real Windows OS Virtual Display Driver (MttVDD — identical to spacedesk!)
  getVddStatus: (): Promise<unknown> => ipcRenderer.invoke('duo:getVddStatus'),
  installVddDriver: (count?: number): Promise<{ ok: boolean; error?: string; status?: unknown }> =>
    ipcRenderer.invoke('duo:installVddDriver', count),
  setVddMonitorCount: (count: number): Promise<{ ok: boolean; status?: unknown }> =>
    ipcRenderer.invoke('duo:setVddMonitorCount', count),
  openWindowsDisplaySettings: (): Promise<boolean> => ipcRenderer.invoke('duo:openWindowsDisplaySettings'),

  // Auto-Discovery, Remote Device Wake-Up & Consent-Based Installer Push
  getDiscoveredDevices: (): Promise<unknown[]> => ipcRenderer.invoke('duo:getDiscoveredDevices'),
  probeDeviceStatus: (
    targetIdOrIp: string,
    hintOs?: 'android' | 'windows'
  ): Promise<{ duoInstalled: boolean; version: string; os: 'android' | 'windows'; name: string; ip: string }> =>
    ipcRenderer.invoke('duo:probeDeviceStatus', targetIdOrIp, hintOs),
  wakeDevice: (
    targetIdOrIp: string,
    opts?: { pushInstaller?: boolean; targetOs?: 'android' | 'windows' }
  ): Promise<{ ok: boolean; method?: string; installerPush?: { delivered: boolean; channel: string; fileName: string; installUrl: string } }> =>
    ipcRenderer.invoke('duo:wakeDevice', targetIdOrIp, opts),
  pushInstallerOffer: (opts: {
    targetIp: string;
    targetOs: 'android' | 'windows';
    targetPort?: number;
    peerId?: string;
  }): Promise<unknown> => ipcRenderer.invoke('duo:pushInstallerOffer', opts),
  respondInstallerOffer: (offerId: string, accept: boolean): Promise<{ ok: boolean; declined?: boolean; savedPath?: string; error?: string }> =>
    ipcRenderer.invoke('duo:respondInstallerOffer', offerId, accept),
  onIncomingInstallerOffer: (cb: (offer: unknown) => void): (() => void) => {
    const listener = (_ev: unknown, offer: unknown) => cb(offer);
    ipcRenderer.on('duo:incomingInstallerOffer', listener);
    return () => ipcRenderer.removeListener('duo:incomingInstallerOffer', listener);
  },
  onInstallerDownloadProgress: (cb: (progress: unknown) => void): (() => void) => {
    const listener = (_ev: unknown, progress: unknown) => cb(progress);
    ipcRenderer.on('duo:installerDownloadProgress', listener);
    return () => ipcRenderer.removeListener('duo:installerDownloadProgress', listener);
  },
  inviteDevice: (ip: string, peerId?: string): Promise<{ ok: boolean }> =>
    ipcRenderer.invoke('duo:inviteDevice', ip, peerId),
  wakeHostDisplay: (): Promise<boolean> => ipcRenderer.invoke('duo:wakeHostDisplay'),

  getExtendedSlots: (): Promise<unknown[]> => ipcRenderer.invoke('duo:getExtendedSlots'),
  enqueueDisplayCaptureSource: (sourceId: string): Promise<boolean> =>
    ipcRenderer.invoke('duo:enqueueDisplayCaptureSource', sourceId),
  getDisplayLayout: (): Promise<unknown[]> => ipcRenderer.invoke('duo:getDisplayLayout'),
  applyDisplayLayout: (
    nodes: Array<{ deviceId: string; x: number; y: number; isPrimary?: boolean }>
  ): Promise<unknown> => ipcRenderer.invoke('duo:applyDisplayLayout', nodes),
  setDisplayAlias: (deviceId: string, customName: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:setDisplayAlias', deviceId, customName),
  setDisplayMinFps: (deviceId: string, minFps: number): Promise<unknown> =>
    ipcRenderer.invoke('duo:setDisplayMinFps', deviceId, minFps),
  identifyDisplays: (durationMs?: number): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:identifyDisplays', durationMs),
  getKvmStatus: (): Promise<unknown> => ipcRenderer.invoke('duo:getKvmStatus'),
  focusKvmPeer: (peerId: string | null): Promise<unknown> => ipcRenderer.invoke('duo:focusKvmPeer', peerId),
  setKvmMouseSpeed: (speed: number, peerId?: string): Promise<{ ok: boolean; speed: number }> =>
    ipcRenderer.invoke('duo:setKvmMouseSpeed', speed, peerId),
  getKvmMouseSpeed: (peerId?: string): Promise<number> => ipcRenderer.invoke('duo:getKvmMouseSpeed', peerId),
  getKvmMouseSettings: (): Promise<unknown> => ipcRenderer.invoke('duo:getKvmMouseSettings'),
  saveKvmMouseSettings: (settings: Record<string, unknown>): Promise<unknown> =>
    ipcRenderer.invoke('duo:saveKvmMouseSettings', settings),
  startLearnKvmButton: (): Promise<{ ok: boolean }> => ipcRenderer.invoke('duo:startLearnKvmButton'),
  stopLearnKvmButton: (): Promise<{ ok: boolean }> => ipcRenderer.invoke('duo:stopLearnKvmButton'),
  onKvmButtonLearned: (cb: (res: { buttonId: string; label: string } | null) => void): (() => void) => {
    const listener = (_ev: unknown, res: { buttonId: string; label: string } | null) => cb(res);
    ipcRenderer.on('duo:kvmButtonLearned', listener);
    return () => ipcRenderer.removeListener('duo:kvmButtonLearned', listener);
  },
  injectLocalInput: (msg: Record<string, unknown>): Promise<boolean> =>
    ipcRenderer.invoke('duo:injectLocalInput', msg),
  setProjectMode: (opts: {
    peerId: string;
    peerName: string;
    mode: 'source_only' | 'duplicate' | 'extend' | 'second_only' | 'kvm';
    direction: 'win_to_android' | 'android_to_win';
    width: number;
    height: number;
    position?: 'right' | 'left' | 'top' | 'bottom';
  }): Promise<unknown> => ipcRenderer.invoke('duo:setProjectMode', opts),
  confirmSecondOnlyBlank: (opts: { peerId: string; peerName: string }): Promise<{
    ok: boolean;
    curtainActive: boolean;
    nativeTopologyApplied?: boolean;
    excludedFromCapture?: boolean;
  }> => ipcRenderer.invoke('duo:confirmSecondOnlyBlank', opts),
  disablePrimaryBlank: (): Promise<boolean> => ipcRenderer.invoke('duo:disablePrimaryBlank'),
  onToggleProjectDrawer: (cb: () => void): (() => void) => {
    const listener = () => cb();
    ipcRenderer.on('duo:toggleProjectDrawer', listener);
    return () => ipcRenderer.removeListener('duo:toggleProjectDrawer', listener);
  },
  onProjectCurtainRestored: (cb: (payload: { peerId?: string }) => void): (() => void) => {
    const listener = (_ev: unknown, payload: { peerId?: string }) => cb(payload || {});
    ipcRenderer.on('duo:projectCurtainRestored', listener);
    return () => ipcRenderer.removeListener('duo:projectCurtainRestored', listener);
  },
  setPeerAudioSync: (peerId: string, enabled: boolean): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:setPeerAudioSync', peerId, enabled),

  // Remote Screen Rotation (Both Directions!)
  rotateWindowsDisplay: (rotation: number | 'next'): Promise<unknown> =>
    ipcRenderer.invoke('duo:rotateWindowsDisplay', rotation),
  rotateAndroidDevice: (peerId: string, rotation: number | 'next'): Promise<unknown> =>
    ipcRenderer.invoke('duo:rotateAndroidDevice', peerId, rotation),

  // Multi-Hardware Network Bonding & Sharing Mesh
  getMeshState: (): Promise<unknown> => ipcRenderer.invoke('duo:getMeshState'),
  setMeshEnabled: (enabled: boolean): Promise<unknown> => ipcRenderer.invoke('duo:setMeshEnabled', enabled),
  setMeshMode: (mode: 'bond_to_host' | 'off' | 'balanced' | 'auto'): Promise<unknown> =>
    ipcRenderer.invoke('duo:setMeshMode', mode),
  setPrimaryMeshNode: (nodeId: string): Promise<unknown> => ipcRenderer.invoke('duo:setPrimaryMeshNode', nodeId),

  // DUO Adaptive Bonding Milestone 1 & 2 Pairing, Local Paths & Scheduler (flag OFF by default)
  resolveBondingPair: (requestId: string, approved: boolean): Promise<{ ok: boolean }> =>
    ipcRenderer.invoke('duo:resolveBondingPair', requestId, approved),
  createBondingPairQr: (): Promise<unknown> => ipcRenderer.invoke('duo:createBondingPairQr'),
  listBondingPairedPeers: (): Promise<unknown[]> => ipcRenderer.invoke('duo:listBondingPairedPeers'),
  getBondingLocalPaths: (): Promise<unknown[]> => ipcRenderer.invoke('duo:getBondingLocalPaths'),
  getBondingScheduler: (): Promise<unknown> => ipcRenderer.invoke('duo:getBondingScheduler'),
  setBondingConfig: (goodputCapPct: number, bloatThresholdMs: number): Promise<unknown> =>
    ipcRenderer.invoke('duo:setBondingConfig', goodputCapPct, bloatThresholdMs),
  getBondingAdminStatus: (): Promise<{ isAdmin: boolean; message: string }> =>
    ipcRenderer.invoke('duo:getBondingAdminStatus'),
  getBondingPacketStats: (): Promise<unknown> => ipcRenderer.invoke('duo:getBondingPacketStats'),
  bondingEmergencyOff: (): Promise<{ ok: boolean; code: number }> =>
    ipcRenderer.invoke('duo:bondingEmergencyOff'),
  setAdaptiveBondingMode: (enabled: boolean): Promise<unknown> =>
    ipcRenderer.invoke('duo:setAdaptiveBondingMode', enabled),
  setVPSTrueBondingMode: (opts: {
    enabled: boolean;
    vpsAddr?: string;
    pskHex?: string;
    workerNextHops?: string[];
  }): Promise<unknown> => ipcRenderer.invoke('duo:setVPSTrueBondingMode', opts),
  getVPSBondingStatus: (): Promise<unknown> => ipcRenderer.invoke('duo:getVPSBondingStatus'),

  // Remote Power Controls & OS Startup
  sendPowerCommand: (opts: {
    targetPeerId: string;
    action: 'shutdown' | 'restart' | 'cancel_timer';
    delaySec?: number;
  }): Promise<{ ok: boolean; message: string; scheduledFor?: number }> =>
    ipcRenderer.invoke('duo:sendPowerCommand', opts),
  getStartupEnabled: (): Promise<{ enabled: boolean; ok: boolean }> => ipcRenderer.invoke('duo:getStartupEnabled'),
  setStartupEnabled: (enabled: boolean): Promise<{ enabled: boolean; ok: boolean; error?: string }> =>
    ipcRenderer.invoke('duo:setStartupEnabled', enabled),

  // Multi-Room Hi-Res Pre-Cache & Synchronized Playback
  getHostMonoUs: (): number => ipcRenderer.sendSync('duo:getHostMonoUsSync') as number,
  precacheMusic: (trackIds: string[]): Promise<boolean> => ipcRenderer.invoke('duo:precacheMusic', trackIds),
  getSpatialAudioConfig: (): Promise<unknown> => ipcRenderer.invoke('duo:getSpatialAudioConfig'),
  saveSpatialAudioConfig: (cfg: Record<string, unknown>): Promise<{ ok: boolean }> =>
    ipcRenderer.invoke('duo:saveSpatialAudioConfig', cfg),
  syncPlayMusic: (opts: {
    trackId: string;
    source: 'windows' | 'android';
    streamPath?: string;
    positionMs: number;
    qualityMode: string;
    volume?: number;
  }): Promise<{ startAtServerMs: number }> => ipcRenderer.invoke('duo:syncPlayMusic', opts),

  // Live Full-Feature Logs & Real Windows Master System Volume
  getLogs: (opts?: { category?: string; level?: string; limit?: number }): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:getLogs', opts),
  addLog: (level: string, category: string, message: string, data?: Record<string, unknown>): Promise<unknown> =>
    ipcRenderer.invoke('duo:addLog', level, category, message, data),
  clearLogs: (): Promise<boolean> => ipcRenderer.invoke('duo:clearLogs'),
  openLogFile: (): Promise<boolean> => ipcRenderer.invoke('duo:openLogFile'),
  getLogIntegrations: (): Promise<unknown> => ipcRenderer.invoke('duo:getLogIntegrations'),
  updateAntigravityConfig: (cfg: Record<string, unknown>): Promise<unknown> =>
    ipcRenderer.invoke('duo:updateAntigravityConfig', cfg),
  sendLogsToAntigravity: (opts?: {
    customLogText?: string;
    includeConnectedPeers?: boolean;
    note?: string;
  }): Promise<unknown> => ipcRenderer.invoke('duo:sendLogsToAntigravity', opts),
  startTelegramPhoneLogin: (phone: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:startTelegramPhoneLogin', phone),
  submitTelegramPhoneCode: (code: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:submitTelegramPhoneCode', code),
  submitTelegramPassword: (password: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:submitTelegramPassword', password),
  startTelegramLogLogin: (botToken?: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:startTelegramLogLogin', botToken),
  pollTelegramLogLogin: (nonce: string, offset: number): Promise<unknown> =>
    ipcRenderer.invoke('duo:pollTelegramLogLogin', nonce, offset),
  saveManualTelegramLogLogin: (botToken: string, chatId: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:saveManualTelegramLogLogin', botToken, chatId),
  logoutTelegramLogs: (clearBotToken?: boolean): Promise<unknown> =>
    ipcRenderer.invoke('duo:logoutTelegramLogs', clearBotToken),
  sendLogsToTelegram: (opts?: {
    customLogText?: string;
    includeConnectedPeers?: boolean;
    note?: string;
  }): Promise<unknown> => ipcRenderer.invoke('duo:sendLogsToTelegram', opts),
  getSystemVolume: (): Promise<{ level: number; muted: boolean; ok: boolean }> =>
    ipcRenderer.invoke('duo:getSystemVolume'),
  setSystemVolume: (level: number): Promise<{ level: number; muted: boolean; ok: boolean }> =>
    ipcRenderer.invoke('duo:setSystemVolume', level),
  setSystemMute: (muted: boolean): Promise<{ level: number; muted: boolean; ok: boolean }> =>
    ipcRenderer.invoke('duo:setSystemMute', muted),
  stepSystemVolume: (action: 'up' | 'down' | 'mute'): Promise<{ level: number; muted: boolean; ok: boolean }> =>
    ipcRenderer.invoke('duo:stepSystemVolume', action),
  startNativeAudioCapture: (): Promise<{ ok: boolean; error?: string }> =>
    ipcRenderer.invoke('duo:startNativeAudioCapture'),
  stopNativeAudioCapture: (): Promise<{ ok: boolean }> =>
    ipcRenderer.invoke('duo:stopNativeAudioCapture'),

  // Online In-App Auto-Updater (GitHub Releases — always prefers Windows .exe)
  checkOnlineUpdate: (): Promise<unknown> => ipcRenderer.invoke('duo:checkOnlineUpdate'),
  downloadUpdate: (url: string, fileName: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:downloadUpdate', url, fileName),
  downloadAndInstallUpdate: (url: string, fileName: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:downloadAndInstallUpdate', url, fileName),
  onUpdateProgress: (cb: (progress: unknown) => void): (() => void) => {
    const listener = (_ev: unknown, progress: unknown) => cb(progress);
    ipcRenderer.on('duo:updateProgress', listener);
    return () => ipcRenderer.removeListener('duo:updateProgress', listener);
  },
  resumeTransfer: (id: string): Promise<{ ok: boolean; error?: string }> =>
    ipcRenderer.invoke('duo:resumeTransfer', id),
  openExternalUrl: (url: string): Promise<void> => ipcRenderer.invoke('duo:openExternalUrl', url),

  // OS Locale Auto-Detection
  getSystemLocale: (): Promise<string> => ipcRenderer.invoke('duo:getSystemLocale'),
  runNetworkSpeedTest: (): Promise<unknown> => ipcRenderer.invoke('duo:runNetworkSpeedTest'),
  getBatteryStatus: (): Promise<{ percent: number; charging: boolean; hasBattery: boolean }> =>
    ipcRenderer.invoke('duo:getBatteryStatus'),

  // First-Time Multi-Channel Auth (Email / Phone / Telegram / Zalo) + Global Relay
  getAuthState: (): Promise<unknown> => ipcRenderer.invoke('duo:getAuthState'),
  requestOtp: (channel: string, target: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:requestOtp', channel, target),
  verifyOtp: (challengeId: string, code: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:verifyOtp', challengeId, code),
  signOut: (): Promise<boolean> => ipcRenderer.invoke('duo:signOut'),
  getAuthProviders: (): Promise<unknown> => ipcRenderer.invoke('duo:getAuthProviders'),
  updateAuthProviders: (cfg: Record<string, unknown>): Promise<unknown> =>
    ipcRenderer.invoke('duo:updateAuthProviders', cfg),
  setRelayUrl: (url: string): Promise<unknown> => ipcRenderer.invoke('duo:setRelayUrl', url),
  getRelayStatus: (): Promise<unknown> => ipcRenderer.invoke('duo:getRelayStatus'),

  // Zero-Config Internet / 4G Remote Control (9-digit ID + Password)
  getInternetRemoteStatus: (): Promise<unknown> => ipcRenderer.invoke('duo:getInternetRemoteStatus'),
  setInternetRemoteEnabled: (enabled: boolean): Promise<unknown> =>
    ipcRenderer.invoke('duo:setInternetRemoteEnabled', enabled),
  rotateInternetPassword: (customPassword?: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:rotateInternetPassword', customPassword),
  setKeepAwakeEnabled: (enabled: boolean): Promise<unknown> =>
    ipcRenderer.invoke('duo:setKeepAwakeEnabled', enabled),
  resolveInternetRemotePeer: (deviceId: string, password: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:resolveInternetRemotePeer', deviceId, password),
  getWindowsRdpState: (): Promise<unknown> => ipcRenderer.invoke('duo:getWindowsRdpState'),
  autoSetupWindowsRdp: (): Promise<unknown> => ipcRenderer.invoke('duo:autoSetupWindowsRdp'),
  onWindowsRdpState: (cb: (state: unknown) => void): (() => void) => {
    const listener = (_ev: unknown, state: unknown) => cb(state);
    ipcRenderer.on('duo:windowsRdpState', listener);
    return () => ipcRenderer.removeListener('duo:windowsRdpState', listener);
  },
  connectWindowsRdpByCode: (deviceId: string, password: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:connectWindowsRdpByCode', deviceId, password),
  getSecureDesktopState: (): Promise<unknown> => ipcRenderer.invoke('duo:getSecureDesktopState'),
  getSecureDesktopFrame: (maxWidth?: number, quality?: number): Promise<unknown> =>
    ipcRenderer.invoke('duo:getSecureDesktopFrame', maxWidth, quality),
  installSecureDesktopService: (): Promise<unknown> => ipcRenderer.invoke('duo:installSecureDesktopService'),
  onSecureDesktopState: (cb: (state: unknown) => void): (() => void) => {
    const listener = (_ev: unknown, state: unknown) => cb(state);
    ipcRenderer.on('duo:secureDesktopState', listener);
    return () => ipcRenderer.removeListener('duo:secureDesktopState', listener);
  },
  getAccountSyncState: (): Promise<unknown> => ipcRenderer.invoke('duo:getAccountSyncState'),
  signInAccountSync: (type: 'email' | 'phone', identifier: string, syncPassword: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:signInAccountSync', type, identifier, syncPassword),
  signOutAccountSync: (): Promise<unknown> => ipcRenderer.invoke('duo:signOutAccountSync'),
  pushAccountSettings: (partial: Record<string, unknown>): Promise<unknown> =>
    ipcRenderer.invoke('duo:pushAccountSettings', partial),
  triggerAccountSyncNow: (): Promise<unknown> => ipcRenderer.invoke('duo:triggerAccountSyncNow'),
  wakeAccountDevice: (targetDeviceKey: string): Promise<{ ok: boolean }> =>
    ipcRenderer.invoke('duo:wakeAccountDevice', targetDeviceKey),
  startIrohHubProxy: (
    irohAddr: string,
    token: string
  ): Promise<{ ok: boolean; url?: string; port?: number; error?: string }> =>
    ipcRenderer.invoke('duo:startIrohHubProxy', irohAddr, token),
  stopIrohHubProxy: (): Promise<boolean> => ipcRenderer.invoke('duo:stopIrohHubProxy'),
  onAccountSyncSnapshot: (cb: (snap: unknown) => void): (() => void) => {
    const listener = (_ev: unknown, snap: unknown) => cb(snap);
    ipcRenderer.on('duo:accountSyncSnapshot', listener);
    return () => ipcRenderer.removeListener('duo:accountSyncSnapshot', listener);
  },
  onAccountSettingsSynced: (cb: (settings: unknown) => void): (() => void) => {
    const listener = (_ev: unknown, settings: unknown) => cb(settings);
    ipcRenderer.on('duo:accountSettingsSynced', listener);
    return () => ipcRenderer.removeListener('duo:accountSettingsSynced', listener);
  },
  onInternetRemoteStatus: (cb: (status: unknown) => void): (() => void) => {
    const listener = (_ev: unknown, status: unknown) => cb(status);
    ipcRenderer.on('duo:internetRemoteStatus', listener);
    return () => ipcRenderer.removeListener('duo:internetRemoteStatus', listener);
  },

  listAdbDevices: (): Promise<unknown[]> => ipcRenderer.invoke('duo:listAdbDevices'),
  removeDevice: (idOrIp: string): Promise<{ ok: boolean; removed: boolean }> =>
    ipcRenderer.invoke('duo:removeDevice', idOrIp),
  clearDismissedDevices: (): Promise<unknown[]> => ipcRenderer.invoke('duo:clearDismissedDevices'),
  enableUsbBridge: (serial?: string): Promise<{ ok: boolean; serial?: string; error?: string }> =>
    ipcRenderer.invoke('duo:enableUsbBridge', serial),

  pickAndSendFiles: (): Promise<unknown[]> => ipcRenderer.invoke('duo:pickAndSendFiles'),
  pickAndSendFilesToPeers: (targetPeerIds: string[]): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:pickAndSendFilesToPeers', targetPeerIds),
  sendFilePaths: (filePaths: string[]): Promise<unknown[]> => ipcRenderer.invoke('duo:sendFilePaths', filePaths),
  sendFilePathsToPeers: (filePaths: string[], targetPeerIds: string[]): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:sendFilePathsToPeers', filePaths, targetPeerIds),
  pickAndInspectAppPackages: (): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:pickAndInspectAppPackages'),
  listPeerInstalledApps: (peerIp: string, port = 19843, includeSystem = false): Promise<unknown> =>
    ipcRenderer.invoke('duo:listPeerInstalledApps', peerIp, port, includeSystem),
  pullAndSendPeerApp: (opts: {
    sourceIp: string;
    sourcePort?: number;
    packageName: string;
    format?: string;
    targetPeerIds?: string[];
  }): Promise<unknown> => ipcRenderer.invoke('duo:pullAndSendPeerApp', opts),
  scanBluetoothDevices: (): Promise<unknown[]> => ipcRenderer.invoke('duo:scanBluetoothDevices'),
  getCachedBluetoothDevices: (): Promise<unknown[]> => ipcRenderer.invoke('duo:getCachedBluetoothDevices'),
  getInstallerQr: (osHint?: 'android' | 'windows' | 'auto' | 'pwa'): Promise<{ url: string; dataUrl: string }> =>
    ipcRenderer.invoke('duo:getInstallerQr', osHint),
  getSoftApStatus: (): Promise<unknown> => ipcRenderer.invoke('duo:getSoftApStatus'),
  startSoftAp: (): Promise<unknown> => ipcRenderer.invoke('duo:startSoftAp'),
  stopSoftAp: (): Promise<unknown> => ipcRenderer.invoke('duo:stopSoftAp'),
  getNetworkStatus: (): Promise<{
    hasExternalNetwork: boolean;
    softApActive: boolean;
    activeInterfaces: string[];
  }> => ipcRenderer.invoke('duo:getNetworkStatus'),
  openBluetoothAudioSettings: (): Promise<{ ok: boolean; error?: string }> =>
    ipcRenderer.invoke('duo:openBluetoothAudioSettings'),
  triggerUsbScan: (): Promise<unknown[]> => ipcRenderer.invoke('duo:triggerUsbScan'),
  installUsbApk: (serial: string): Promise<{ ok: boolean; error?: string }> =>
    ipcRenderer.invoke('duo:installUsbApk', serial),
  openFloatingControlWindow: (peerIds?: string[]): Promise<{ ok: boolean }> =>
    ipcRenderer.invoke('duo:openFloatingControlWindow', peerIds),
  toggleFloatingFullscreen: (): Promise<{ fullscreen: boolean }> =>
    ipcRenderer.invoke('duo:toggleFloatingFullscreen'),
  setFloatingAlwaysOnTop: (pinned: boolean): Promise<{ pinned: boolean }> =>
    ipcRenderer.invoke('duo:setFloatingAlwaysOnTop', pinned),
  closeFloatingControlWindow: (): Promise<{ ok: boolean }> =>
    ipcRenderer.invoke('duo:closeFloatingControlWindow'),
  sendInstallerSmart: (opts: {
    targetOs: 'android' | 'windows' | 'auto';
    method: 'auto' | 'nearby' | 'quickshare' | 'bluetooth_bait' | 'duo_lan';
    targetIp?: string;
    targetPort?: number;
    peerId?: string;
    targetName?: string;
    btAddress?: string;
  }): Promise<{ ok: boolean; methodUsed: string; fileName: string; message: string; installUrl: string }> =>
    ipcRenderer.invoke('duo:sendInstallerSmart', opts),
  pickAndSendFileViaBluetooth: (btAddress?: string): Promise<{ ok: boolean; channel: string; cancelled?: boolean; error?: string }> =>
    ipcRenderer.invoke('duo:pickAndSendFileViaBluetooth', btAddress),
  sendFileViaBluetooth: (filePath: string, btAddress?: string): Promise<{ ok: boolean; channel: string; error?: string }> =>
    ipcRenderer.invoke('duo:sendFileViaBluetooth', filePath, btAddress),
  shareFileNearby: (filePath?: string): Promise<{ ok: boolean; method: string; error?: string }> =>
    ipcRenderer.invoke('duo:shareFileNearby', filePath),
  copyFilesClipboard: (filePaths: string[], mode: 'copy' | 'cut'): Promise<{ ok: boolean; count: number; error?: string }> =>
    ipcRenderer.invoke('duo:copyFilesClipboard', filePaths, mode),
  readClipboardText: (): Promise<string> => ipcRenderer.invoke('duo:readClipboardText'),
  writeClipboardText: (text: string): Promise<boolean> => ipcRenderer.invoke('duo:writeClipboardText', text),
  pickAndSendFilesToRemoteHost: (hostIp: string, port?: number): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:pickAndSendFilesToRemoteHost', hostIp, port),
  uploadFilePathsToRemoteHost: (hostIp: string, port: number, filePaths: string[]): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:uploadFilePathsToRemoteHost', hostIp, port, filePaths),
  downloadRemoteFile: (url: string, fileName: string): Promise<unknown> =>
    ipcRenderer.invoke('duo:downloadRemoteFile', url, fileName),
  getPathForFile: (file: File): string => webUtils.getPathForFile(file),
  getTransfers: (): Promise<unknown[]> => ipcRenderer.invoke('duo:getTransfers'),
  deleteTransfers: (ids: string[], deleteLocalFiles = true): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:deleteTransfers', ids, deleteLocalFiles),
  clearTransfers: (deleteLocalFiles = true): Promise<unknown[]> =>
    ipcRenderer.invoke('duo:clearTransfers', deleteLocalFiles),
  selectDownloadsFolder: (): Promise<string> => ipcRenderer.invoke('duo:selectDownloadsFolder'),
  resetDownloadsFolder: (): Promise<string> => ipcRenderer.invoke('duo:resetDownloadsFolder'),
  openDownloadsFolder: (): Promise<void> => ipcRenderer.invoke('duo:openDownloadsFolder'),
  openFilePath: (filePath: string): Promise<string> => ipcRenderer.invoke('duo:openFilePath', filePath),
  revealFile: (filePath: string): Promise<void> => ipcRenderer.invoke('duo:revealFile', filePath),

  getWindowsMusic: (): Promise<{ tracks: unknown[]; folders: string[] }> => ipcRenderer.invoke('duo:getWindowsMusic'),
  addMusicFolder: (): Promise<{ tracks: unknown[]; folders: string[] }> => ipcRenderer.invoke('duo:addMusicFolder'),
  addMusicFiles: (): Promise<{ tracks: unknown[]; folders: string[] }> => ipcRenderer.invoke('duo:addMusicFiles'),
  rescanMusic: (): Promise<{ tracks: unknown[]; folders: string[] }> => ipcRenderer.invoke('duo:rescanMusic'),

  minimizeWindow: (): Promise<void> => ipcRenderer.invoke('duo:winMinimize'),
  toggleMaximizeWindow: (): Promise<void> => ipcRenderer.invoke('duo:winToggleMaximize'),
  closeWindow: (): Promise<void> => ipcRenderer.invoke('duo:winClose'),
});
