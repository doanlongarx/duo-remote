export type NavSection = 'connect' | 'display' | 'files' | 'music';

export interface DuoLogEntry {
  id: number;
  ts: number;
  level: 'info' | 'warn' | 'error' | 'debug';
  category: 'audio' | 'video' | 'control' | 'project' | 'files' | 'network' | 'system';
  source: 'main' | 'renderer' | 'peer';
  message: string;
  data?: Record<string, unknown>;
}

export type AuthChannel = 'email' | 'phone' | 'telegram' | 'zalo';
export type StreamDirection = 'android_to_win' | 'win_to_android';
export type LiveAudioDirection = 'off' | 'win_to_android' | 'android_to_win';
export type ProjectMode = 'source_only' | 'duplicate' | 'extend' | 'second_only' | 'kvm';

export type KvmButtonAction =
  | 'default'
  | 'none'
  | 'back'
  | 'home'
  | 'recents'
  | 'return_host'
  | 'next_screen'
  | 'volume_up'
  | 'volume_down'
  | 'volume_mute'
  | 'media_play_pause'
  | 'media_next'
  | 'media_prev'
  | 'screenshot'
  | 'notifications'
  | 'quick_settings'
  | 'copy'
  | 'paste'
  | 'cut'
  | 'undo'
  | 'enter';

export interface KvmButtonBinding {
  buttonId: string;
  label: string;
  action: KvmButtonAction;
  builtin?: boolean;
}

export interface KvmMouseSettings {
  pointerSpeed: number;
  scrollSpeed: number;
  bindings: KvmButtonBinding[];
}

export interface KvmFocusState {
  enabled: boolean;
  focusedDeviceId: string;
  focusedDisplayIndex: number;
  focusedDeviceName: string;
  focusedPlatform: 'windows' | 'android';
  cursorNormX: number;
  cursorNormY: number;
  kvmPeerIds: string[];
  hookStatus: string;
}
export type ExtendedPosition = 'right' | 'left' | 'top' | 'bottom';
export type ResolutionMode =
  | 'auto'
  | 'high'
  | 'medium'
  | 'low'
  | '360p'
  | '480p'
  | '720p'
  | '1080p'
  | '2k'
  | '1440p'
  | '4k'
  | 'portrait_720'
  | 'portrait_1080'
  | 'native'
  | 'custom';

export interface VerifiedSession {
  userId: string;
  channel: AuthChannel;
  target: string;
  deviceId: string;
  deviceName: string;
  token: string;
  verifiedAt: number;
}

export interface RelayStatus {
  configuredUrl: string;
  connected: boolean;
  deviceId: string;
  peerOnlineViaRelay: boolean;
  lastError?: string;
}

export interface AuthStateSnapshot {
  deviceId: string;
  relayUrl: string;
  session: VerifiedSession | null;
  providerStatus: {
    email?: boolean;
    phone?: boolean;
    telegram?: boolean;
    zalo?: boolean;
    telegramBotUsername?: string;
  };
  relayStatus: RelayStatus | null;
}

export interface MeshNodeInfo {
  nodeId: string;
  name: string;
  os: 'windows' | 'android';
  ip: string;
  proxyPort: number;
  transport: 'local' | 'lan' | 'usb' | 'p2p' | 'cloud';
  interfaces: string[];
  estimatedMbps: number;
  rttMs: number;
  role: 'primary' | 'helper';
  sharingEnabled: boolean;
  bytesAssisted: number;
  activeStreams: number;
}

export type MeshMode = 'bond_to_host' | 'off' | 'balanced' | 'auto';
export type PowerAction = 'shutdown' | 'restart' | 'cancel_timer';

export interface BondingPairPrompt {
  requestId: string;
  peerId: string;
  deviceName: string;
  os: 'android' | 'windows';
  remoteIp: string;
  requestedAtMs: number;
}

export interface BondingPairQrSnapshot {
  uri: string;
  qrDataUrl: string;
  tokenId: string;
  hostIp: string;
  bondingPort: number;
  expiresAt: number;
}

export interface MeshSnapshot {
  enabled: boolean;
  mode: MeshMode;
  proxyHost: string;
  proxyPort: number;
  primaryNodeId: string;
  totalCombinedMbps: number;
  activeHelperCount: number;
  totalBytesRouted: number;
  bytesViaHelpers: number;
  nodes: MeshNodeInfo[];
}

export interface OsDisplayInfo {
  id: string;
  electronId: number;
  index: number;
  label: string;
  isPrimary: boolean;
  x: number;
  y: number;
  width: number;
  height: number;
  scaleFactor: number;
  sourceId: string;
}

export interface VddStatusSnapshot {
  driverInstalled: boolean;
  driverActive: boolean;
  driverName: string;
  osDisplayCount: number;
  osDisplays: OsDisplayInfo[];
  scriptAvailable: boolean;
}

export interface PeerInfo {
  peerId: string;
  connected: boolean;
  deviceName: string;
  deviceModel?: string;
  usbSerial?: string;
  hardwareSerial?: string;
  os: 'android' | 'windows';
  screenWidth: number;
  screenHeight: number;
  refreshRate?: number;
  rotation: number;
  remoteIp: string;
  androidHttpPort: number;
  meshProxyPort: number;
  transport: 'usb' | 'lan' | 'p2p' | 'cloud';
  displaySlot: number;
  displayMode: 'mirror' | 'extend';
  projectMode?: ProjectMode;
  audioSyncEnabled: boolean;
  audioSyncLagSkipped?: boolean;
  audioSyncLagReason?: string;
  audioSyncDriftMs?: number;
  audioSyncErrorUs?: number;
  audioSyncSkewPpm?: number;
  audioSyncPtpRttUs?: number;
  volumeLevel?: number;
  volumeMuted?: boolean;
  cachedTracks: Record<string, number>;
  clockOffsetMs: number;
  rttMs: number;
  netInterfaces: string[];
  estimatedMbps: number;
  accessibilityEnabled?: boolean;
  accessibilitySettingsEnabled?: boolean;
  adbInputFallbackActive?: boolean;
  version?: string;
  connectedAt: number;
}

export interface DiscoveredAndroidDevice {
  id: string;
  peerId?: string;
  name: string;
  ip: string;
  port?: number;
  os: 'android' | 'windows';
  mac?: string;
  hardwareSerial?: string;
  deviceModel?: string;
  transport?: 'usb' | 'lan' | 'p2p' | 'cloud';
  screenWidth: number;
  screenHeight: number;
  screenOn: boolean;
  online: boolean;
  connected: boolean;
  version?: string;
  duoInstalled?: boolean;
  firstSeenMs?: number;
  lastSeenMs: number;
}

export interface HostInfo {
  deviceName: string;
  deviceId: string;
  relayUrl: string;
  os: 'windows';
  version?: string;
  port: number;
  webAliasPort?: number | null;
  mdnsHostnames?: string[];
  softAp?: WifiDirectApSnapshot;
  androidMediaPort: number;
  ips: string[];
  primaryIp: string;
  mac?: string;
  screenWidth: number;
  screenHeight: number;
  orientation?: number;
  downloadsDir: string;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  discoveredDevices?: DiscoveredAndroidDevice[];
  activePeerId: string | null;
  mesh?: MeshSnapshot;
  droppedVideoFrames: number;
  musicTrackCount: number;
  usbSessionHostRole?: 'none' | 'self' | 'peer';
  usbSessionHostName?: string;
  usbHostLocked?: boolean;
  usbAttachedCount?: number;
}

export interface InternetRemoteStatus {
  enabled: boolean;
  ready: boolean;
  state: 'disabled' | 'downloading' | 'connecting' | 'ready' | 'error';
  deviceId: string;
  formattedDeviceId: string;
  password: string;
  keepAwake: boolean;
  tunnelUrl: string;
  brokersConnected: number;
  statusMessage: string;
  lastError?: string;
}

export interface DirectRdpCandidate {
  host: string;
  port: number;
  kind: 'vpn' | 'lan';
  iface?: string;
}

export interface WindowsRdpState {
  supported: boolean;
  edition: string;
  enabled: boolean;
  listening: boolean;
  port: number;
  nlaEnabled: boolean;
  optimized60fps?: boolean;
  username: string;
  firewallTcpEnabled: boolean;
  firewallUdpEnabled: boolean;
  directCandidates: DirectRdpCandidate[];
  statusText: string;
}

export interface SecureDesktopState {
  active: boolean;
  desktop: string;
  screenLocked: boolean;
  serviceInstalled: boolean;
  serviceRunning: boolean;
  agentReachable: boolean;
  isSystemAgent: boolean;
  width: number;
  height: number;
}

export interface SecureDesktopFrameResult {
  ok: boolean;
  jpegBytes?: Uint8Array;
  width: number;
  height: number;
  desktop: string;
  secureDesktop: boolean;
}

export interface RdpLaunchResult {
  ok: boolean;
  mode?: 'direct_vpn' | 'direct_lan' | 'tunnel_tls';
  endpoint?: string;
  deviceName?: string;
  rdpUser?: string;
  errorCode?: string;
  error?: string;
}

export type AccountLoginType = 'email' | 'phone';
export type UiMode = 'minimal' | 'advanced';

export interface SyncedAccountDevice {
  deviceKey: string;
  deviceId: string;
  hardwareSerial?: string;
  deviceName: string;
  deviceModel?: string;
  os: 'windows' | 'android';
  lanIp: string;
  port: number;
  screenWidth: number;
  screenHeight: number;
  tunnelUrl?: string;
  irohAddr?: string;
  internetToken?: string;
  internetPassword?: string;
  rdpEnabled?: boolean;
  rdpPort?: number;
  rdpUser?: string;
  directHosts?: DirectRdpCandidate[];
  updatedAt: number;
  online: boolean;
  isSelf?: boolean;
}

export interface SyncedSavedPeer {
  deviceId: string;
  password: string;
  deviceName?: string;
  savedAt: number;
}

export interface SyncedAppSettings {
  themeMode?: 'light' | 'dark';
  uiMode?: UiMode;
  language?: string;
  showBatteryOverlay?: boolean;
  keepAwakeEnabled?: boolean;
  spatialCardOpacity?: number;
  streamSettings?: {
    mode?: string;
    fps?: number;
    bitrateMbps?: number;
    includeAudio?: boolean;
  };
  kvmMouseSettings?: {
    pointerSpeed?: number;
    scrollSpeed?: number;
    bindings?: unknown[];
  };
  displayAliases?: Record<string, string>;
  savedInternetPeers?: SyncedSavedPeer[];
  updatedAt: number;
  updatedBy: string;
}

export interface AccountSyncSnapshot {
  signedIn: boolean;
  accountType?: AccountLoginType;
  identifier?: string;
  canonicalId?: string;
  brokersConnected: number;
  syncing: boolean;
  lastSyncedAt: number;
  statusMessage: string;
  lastError?: string;
  devices: SyncedAccountDevice[];
  settings: SyncedAppSettings | null;
}

export interface InternetResolveResult {
  ok: boolean;
  url?: string;
  token?: string;
  deviceName?: string;
  os?: 'windows' | 'android';
  screenWidth?: number;
  screenHeight?: number;
  rdpEnabled?: boolean;
  rdpPort?: number;
  rdpUser?: string;
  directHosts?: DirectRdpCandidate[];
  errorCode?: 'wrong_password' | 'offline' | 'invalid_input' | 'network';
  error?: string;
}

export interface OnlineUpdateInfo {
  currentVersion: string;
  latestVersion: string;
  updateAvailable: boolean;
  releaseName: string;
  releaseNotes: string;
  htmlUrl: string;
  publishedAt: string;
  apkDownloadUrl: string;
  windowsDownloadUrl: string;
  windowsAssetName?: string;
  error?: string;
}

export interface DisplaySource {
  id: string;
  name: string;
  width: number;
  height: number;
}

export interface AdbDevice {
  serial: string;
  hardwareSerial?: string;
  isWifiAdb?: boolean;
  wifiIp?: string;
  duoPeerId?: string;
  state: string;
  model: string;
  usbBridged: boolean;
}

export interface StreamSettings {
  mode: ResolutionMode;
  customWidth: number;
  customHeight: number;
  fps: number;
  bitrateMbps: number;
  includeAudio: boolean;
}

export interface StreamTelemetry {
  active: boolean;
  direction: StreamDirection | null;
  width: number;
  height: number;
  fps: number;
  bitrateMbps: number;
  rttMs: number;
  encoderLabel: string;
}

export interface FileTransferItem {
  id: string;
  name: string;
  size: number;
  transferred: number;
  direction: 'outgoing' | 'incoming';
  status: 'queued' | 'transferring' | 'paused' | 'done' | 'error';
  localPath: string;
  speedBps: number;
  createdAt: number;
  error?: string;
}

export type AppPackageFormat = 'APK' | 'AAB' | 'APKS' | 'XAPK' | 'APKM';

export interface InspectedAppPackageInfo {
  filePath: string;
  fileName: string;
  format: AppPackageFormat;
  sizeBytes: number;
  apkCount: number;
  obbCount: number;
  hasManifest: boolean;
  isAabBundle: boolean;
  installableDirectly: boolean;
  summary: string;
}

export interface RemoteAndroidAppItem {
  packageName: string;
  appName: string;
  versionName: string;
  versionCode: number;
  isSystem: boolean;
  splitCount: number;
  obbCount: number;
  totalSizeBytes: number;
  recommendedFormat: AppPackageFormat;
  recommendedReason: string;
}

export interface MusicTrack {
  id: string;
  title: string;
  artist: string;
  album: string;
  ext: string;
  mime: string;
  size: number;
  durationMs: number;
  sampleRateHz?: number;
  bitDepth?: number;
  channels?: number;
  isLossless?: boolean;
  isDsd?: boolean;
  formatBadge?: string;
  source: 'windows' | 'android';
  streamPath: string;
  pcmStreamPath?: string;
}

export interface BluetoothTarget {
  id: string;
  name: string;
  address: string;
  deviceType: 'windows' | 'android' | 'other';
  connected: boolean;
  remembered: boolean;
  ready: boolean;
  classOfDevice: number;
}

export interface WifiDirectApSnapshot {
  active: boolean;
  starting: boolean;
  ssid: string;
  password: string;
  hostIp: string;
  httpPort: number;
  webAliasPort: number | null;
  wifiQrPayload: string;
  wifiQrDataUrl: string;
  webUrl: string;
  webQrDataUrl: string;
  mdnsUrl: string;
  error?: string;
}

export interface UsbAttachEvent {
  serial: string;
  model: string;
  os: 'android' | 'windows';
  duoInstalled: boolean;
  pushedFile?: string;
  status: 'prompting_connect' | 'needs_install' | 'connected';
  message: string;
}

export interface InstallerSendProgress {
  active: boolean;
  completed?: boolean;
  percent: number;
  fileName: string;
  targetName?: string;
  targetIp?: string;
  method: string;
  message?: string;
}

export type AudioOutputTarget = 'windows' | 'android' | 'both';
export type AudioQualityMode = 'bit_perfect' | 'hires_192' | 'studio_96' | 'cd_48';

export interface SpatialCalibrationResult {
  measuredAtMs: number;
  stable: boolean;
  measuredRmsDb: number;
  snrDb: number;
  residualMs: number;
  spreadMs: number;
  reason?: string;
}

export interface SpatialSpeakerConfig {
  deviceId: string;
  xMeters: number;
  yMeters: number;
  manualTrimDb: number;
  micGainOffsetDb: number;
  micDelayOffsetMs: number;
  calibratedHardwareVolumePct?: number;
  lastCalibration?: SpatialCalibrationResult;
}

export interface SpatialAudioConfig {
  schemaVersion: 1;
  mode: 'auto' | 'manual';
  attenuationK: number;
  masterGainDb: number;
  gridCellMeters: number;
  stabilitySpreadThresholdMs: number;
  selectedMicDeviceId: string;
  speakerCardTransparencyPct?: number;
  measureDistanceBySound?: boolean;
  speakers: Record<string, SpatialSpeakerConfig>;
}

export interface SpatialAudioParamsPayload {
  type: 'spatial_audio_params';
  version: 1;
  targetPeerId?: string;
  deviceId: string;
  distanceM: number;
  finalGainDb: number;
  linearGain: number;
  totalDelayMs: number;
  acousticDelayMs: number;
  micDelayOffsetMs: number;
  gainRampMs: number;
  bypassLimiter: boolean;
  calibrationCleanMode: boolean;
}

export interface SpatialCalibrationSweepPayload {
  type: 'spatial_calibration_sweep';
  version: 1;
  testId: string;
  targetPeerId?: string;
  deviceId: string;
  scheduledStartHostUs: number;
  durationMs: number;
  fStartHz: number;
  fEndHz: number;
  levelDb: number;
  acousticDelayMs: number;
  bypassNormalization: boolean;
  bypassMasterGain: boolean;
  bypassLimiter: boolean;
}

export interface LogIntegrationsStatus {
  antigravity: {
    connected: boolean;
    source: 'env' | 'saved' | 'none';
    lsAddress: string;
    projectId: string;
    inboxDir: string;
  };
  telegram: {
    loggedIn: boolean;
    authMode?: 'phone' | 'bot';
    phone?: string;
    hasPhoneSession?: boolean;
    hasBotToken: boolean;
    botUsername: string;
    chatId: string;
    userName: string;
    firstName: string;
    loggedInAt: number;
  };
}

export interface DisplayNode {
  deviceId: string;
  customName: string;
  deviceName: string;
  displayIndex: number;
  width: number;
  height: number;
  refreshRate: number;
  x: number;
  y: number;
  platform: 'windows' | 'android';
  isPrimary: boolean;
  connected: boolean;
  mode: ProjectMode;
  backingType: 'os_monitor' | 'virtual_workspace' | 'presentation' | 'kvm_input';
  minFps?: number;
  liveFps?: number;
  streamWidth?: number;
  streamHeight?: number;
  osDisplayId?: number;
  osDeviceName?: string;
  sourceId?: string;
}

export interface InstallerPushOffer {
  offerId: string;
  fromDeviceName: string;
  fromOs: 'windows' | 'android';
  fromIp: string;
  fromPort: number;
  targetOs: 'windows' | 'android';
  version: string;
  fileName: string;
  sizeBytes: number;
  downloadUrl: string;
  fallbackUrl: string;
  createdAt: number;
}

export interface NetworkSpeedSnapshot {
  downloadMbps: number;
  uploadMbps: number;
  pingMs: number;
  jitterMs: number;
  packetLossPct: number;
  rssiDbm: number | null;
  snrDb: number | null;
  linkType: string;
  score: number;
  ratingTier: number;
  ratingLabel: string;
  testing: boolean;
  testedAtMs: number;
}

export interface WindowsBatterySnapshot {
  percent: number;
  charging: boolean;
  hasBattery: boolean;
}

export interface InstallerDownloadProgress {
  offerId: string;
  fileName: string;
  status: 'downloading' | 'launching' | 'done' | 'error' | 'declined';
  percent: number;
  receivedBytes: number;
  totalBytes: number;
  speedBps: number;
  savedPath?: string;
  error?: string;
}

export interface DuoBridgeApi {
  getHostInfo: () => Promise<HostInfo>;
  getPairingQr: () => Promise<{ dataUrl: string; payload: string }>;
  getDisplays: () => Promise<DisplaySource[]>;
  selectDisplay: (displayId: string) => Promise<boolean>;

  getPeers: () => Promise<PeerInfo[]>;
  setActivePeer: (peerId: string) => Promise<PeerInfo | null>;
  disconnectPeer: (peerId: string) => Promise<{ ok: boolean }>;
  becomeClientOfPeer: (peerId: string) => Promise<{ ok: boolean; hostIp?: string; hostPort?: number; error?: string }>;
  assignExtendedDisplay: (opts: {
    peerId: string;
    peerName: string;
    mode: 'mirror' | 'extend';
    width: number;
    height: number;
    position?: 'right' | 'left' | 'top' | 'bottom';
  }) => Promise<{ slotIndex: number; sourceId: string } | null>;
  getExtendedSlots: () => Promise<unknown[]>;
  enqueueDisplayCaptureSource: (sourceId: string) => Promise<boolean>;
  getDisplayLayout: () => Promise<DisplayNode[]>;
  applyDisplayLayout: (
    nodes: Array<{ deviceId: string; x: number; y: number; isPrimary?: boolean }>
  ) => Promise<{ ok: boolean; osAppliedCount: number; nodes?: DisplayNode[]; error?: string }>;
  setDisplayAlias: (
    deviceId: string,
    customName: string
  ) => Promise<{ ok: boolean; deviceId?: string; customName?: string; nodes?: DisplayNode[] }>;
  setDisplayMinFps: (
    deviceId: string,
    minFps: number
  ) => Promise<{ ok: boolean; deviceId?: string; minFps?: number; nodes?: DisplayNode[] }>;
  identifyDisplays: (durationMs?: number) => Promise<DisplayNode[]>;
  getKvmStatus?: () => Promise<KvmFocusState | null>;
  focusKvmPeer?: (peerId: string | null) => Promise<KvmFocusState | null>;
  setKvmMouseSpeed?: (speed: number, peerId?: string) => Promise<{ ok: boolean; speed: number }>;
  getKvmMouseSpeed?: (peerId?: string) => Promise<number>;
  getKvmMouseSettings?: () => Promise<KvmMouseSettings | null>;
  saveKvmMouseSettings?: (settings: Partial<KvmMouseSettings>) => Promise<KvmMouseSettings | null>;
  startLearnKvmButton?: () => Promise<{ ok: boolean }>;
  stopLearnKvmButton?: () => Promise<{ ok: boolean }>;
  onKvmButtonLearned?: (cb: (res: { buttonId: string; label: string } | null) => void) => () => void;
  reclaimHostRole?: () => Promise<{ ok: boolean }>;
  injectLocalInput?: (msg: Record<string, unknown>) => Promise<boolean>;
  getVddStatus: () => Promise<VddStatusSnapshot | null>;
  installVddDriver: (count?: number) => Promise<{ ok: boolean; error?: string; status?: VddStatusSnapshot }>;
  setVddMonitorCount: (count: number) => Promise<{ ok: boolean; status?: VddStatusSnapshot }>;
  openWindowsDisplaySettings: () => Promise<boolean>;
  getDiscoveredDevices: () => Promise<DiscoveredAndroidDevice[]>;
  probeDeviceStatus: (
    targetIdOrIp: string,
    hintOs?: 'android' | 'windows'
  ) => Promise<{ duoInstalled: boolean; version: string; os: 'android' | 'windows'; name: string; ip: string }>;
  wakeDevice: (
    targetIdOrIp: string,
    opts?: { pushInstaller?: boolean; targetOs?: 'android' | 'windows' }
  ) => Promise<{
    ok: boolean;
    method?: string;
    installerPush?: { delivered: boolean; channel: string; fileName: string; installUrl: string };
  }>;
  pushInstallerOffer: (opts: {
    targetIp: string;
    targetOs: 'android' | 'windows';
    targetPort?: number;
    peerId?: string;
  }) => Promise<{ ok: boolean; delivered?: boolean; channel?: string; offer?: InstallerPushOffer; error?: string }>;
  respondInstallerOffer: (
    offerId: string,
    accept: boolean
  ) => Promise<{ ok: boolean; declined?: boolean; savedPath?: string; error?: string }>;
  onIncomingInstallerOffer: (cb: (offer: InstallerPushOffer) => void) => () => void;
  onInstallerDownloadProgress: (cb: (progress: InstallerDownloadProgress) => void) => () => void;
  inviteDevice: (ip: string, peerId?: string) => Promise<{ ok: boolean }>;
  wakeHostDisplay: () => Promise<boolean>;
  setProjectMode: (opts: {
    peerId: string;
    peerName: string;
    mode: ProjectMode;
    direction: StreamDirection;
    width: number;
    height: number;
    position?: ExtendedPosition;
  }) => Promise<{
    mode: ProjectMode;
    slot: { slotIndex: number; sourceId: string; width?: number; height?: number; label?: string; isRealOsMonitor?: boolean } | null;
    curtainActive: boolean;
    excludedFromCapture: boolean;
    awaitingConfirm?: boolean;
    needsVddDriver?: boolean;
    nativeTopologyApplied?: boolean;
    osDisplayCount?: number;
  } | null>;
  confirmSecondOnlyBlank?: (opts: { peerId: string; peerName: string }) => Promise<{
    ok: boolean;
    curtainActive: boolean;
    nativeTopologyApplied?: boolean;
    excludedFromCapture?: boolean;
  }>;
  disablePrimaryBlank: () => Promise<boolean>;
  onToggleProjectDrawer: (cb: () => void) => () => void;
  onProjectCurtainRestored: (cb: (payload: { peerId?: string }) => void) => () => void;
  setPeerAudioSync: (peerId: string, enabled: boolean) => Promise<PeerInfo[]>;

  rotateWindowsDisplay: (rotation: number | 'next') => Promise<{ ok: boolean; orientation: number; width: number; height: number }>;
  rotateAndroidDevice: (peerId: string, rotation: number | 'next') => Promise<{ ok: boolean }>;

  getMeshState: () => Promise<MeshSnapshot | null>;
  setMeshEnabled: (enabled: boolean) => Promise<MeshSnapshot | null>;
  setMeshMode: (mode: MeshMode) => Promise<MeshSnapshot | null>;
  setPrimaryMeshNode: (nodeId: string) => Promise<MeshSnapshot | null>;
  resolveBondingPair?: (requestId: string, approved: boolean) => Promise<{ ok: boolean }>;
  createBondingPairQr?: () => Promise<BondingPairQrSnapshot | null>;
  listBondingPairedPeers?: () => Promise<Array<{ peerId: string; deviceName: string; os: string; pairedAtMs: number; method: string }>>;
  getBondingLocalPaths?: () => Promise<Array<{ pathId: string; name: string; ipv4: string; transport: string; isUp: boolean }>>;
  getBondingScheduler?: () => Promise<{ ok: boolean; data?: Record<string, unknown>; error?: string }>;
  setBondingConfig?: (goodputCapPct: number, bloatThresholdMs: number) => Promise<{ ok: boolean; error?: string }>;
  getBondingAdminStatus?: () => Promise<{ isAdmin: boolean; message: string }>;
  getBondingPacketStats?: () => Promise<{ ok: boolean; data?: Record<string, unknown>; error?: string }>;
  bondingEmergencyOff?: () => Promise<{ ok: boolean; code: number }>;
  setAdaptiveBondingMode?: (enabled: boolean) => Promise<{
    ok: boolean;
    adaptiveBondingEnabled?: boolean;
    port19843Free?: boolean;
    port19845Free?: boolean;
    wintunActive?: boolean;
    watchdogPid?: number | null;
    message?: string;
    error?: string;
  }>;
  setVPSTrueBondingMode?: (opts: {
    enabled: boolean;
    vpsAddr?: string;
    pskHex?: string;
    workerNextHops?: string[];
  }) => Promise<{ ok: boolean; data?: Record<string, unknown>; error?: string }>;
  getVPSBondingStatus?: () => Promise<{ ok: boolean; data?: Record<string, unknown>; error?: string }>;
  sendPowerCommand: (opts: {
    targetPeerId: string;
    action: PowerAction;
    delaySec?: number;
  }) => Promise<{ ok: boolean; message: string; scheduledFor?: number }>;
  getStartupEnabled: () => Promise<{ enabled: boolean; ok: boolean }>;
  setStartupEnabled: (enabled: boolean) => Promise<{ enabled: boolean; ok: boolean; error?: string }>;

  getHostMonoUs: () => number;
  precacheMusic: (trackIds: string[]) => Promise<boolean>;
  syncPlayMusic: (opts: {
    trackId: string;
    source: 'windows' | 'android';
    streamPath?: string;
    positionMs: number;
    qualityMode: string;
    volume?: number;
  }) => Promise<{ startAtServerMs: number }>;

  checkOnlineUpdate: () => Promise<OnlineUpdateInfo>;
  getLogs: (opts?: { category?: string; level?: string; limit?: number }) => Promise<DuoLogEntry[]>;
  addLog: (level: string, category: string, message: string, data?: Record<string, unknown>) => Promise<DuoLogEntry>;
  clearLogs: () => Promise<boolean>;
  openLogFile: () => Promise<boolean>;
  getLogIntegrations: () => Promise<LogIntegrationsStatus | null>;
  updateAntigravityConfig: (cfg: { lsAddress?: string; csrfToken?: string; projectId?: string }) => Promise<LogIntegrationsStatus | null>;
  sendLogsToAntigravity: (opts?: {
    customLogText?: string;
    includeConnectedPeers?: boolean;
    note?: string;
  }) => Promise<{
    ok: boolean;
    mode?: 'antigravity_api' | 'saved_and_copied';
    conversationId?: string;
    savedPath?: string;
    fileName?: string;
    errorCount?: number;
    warnCount?: number;
    totalLines?: number;
    message?: string;
    error?: string;
  }>;
  startTelegramPhoneLogin: (phone: string) => Promise<{
    ok: boolean;
    stage?: 'wait_code' | 'ready';
    phone?: string;
    status?: LogIntegrationsStatus;
    error?: string;
  }>;
  submitTelegramPhoneCode: (code: string) => Promise<{
    ok: boolean;
    stage?: 'wait_password' | 'ready';
    passwordHint?: string;
    status?: LogIntegrationsStatus;
    error?: string;
  }>;
  submitTelegramPassword: (password: string) => Promise<{
    ok: boolean;
    stage?: 'ready';
    status?: LogIntegrationsStatus;
    error?: string;
  }>;
  startTelegramLogLogin: (botToken?: string) => Promise<{
    ok: boolean;
    botUsername?: string;
    botName?: string;
    deepLink?: string;
    nonce?: string;
    offset?: number;
    error?: string;
  }>;
  pollTelegramLogLogin: (nonce: string, offset: number) => Promise<{
    ok: boolean;
    loggedIn: boolean;
    nextOffset: number;
    status?: LogIntegrationsStatus;
    error?: string;
  }>;
  saveManualTelegramLogLogin: (botToken: string, chatId: string) => Promise<{
    ok: boolean;
    status?: LogIntegrationsStatus;
    error?: string;
  }>;
  logoutTelegramLogs: (clearBotToken?: boolean) => Promise<LogIntegrationsStatus | null>;
  sendLogsToTelegram: (opts?: {
    customLogText?: string;
    includeConnectedPeers?: boolean;
    note?: string;
  }) => Promise<{
    ok: boolean;
    needsLogin?: boolean;
    fileName?: string;
    savedPath?: string;
    sentTo?: string;
    messageId?: number;
    error?: string;
  }>;
  getSystemVolume: () => Promise<{ level: number; muted: boolean; ok: boolean }>;
  setSystemVolume: (level: number) => Promise<{ level: number; muted: boolean; ok: boolean }>;
  setSystemMute: (muted: boolean) => Promise<{ level: number; muted: boolean; ok: boolean }>;
  stepSystemVolume: (action: 'up' | 'down' | 'mute') => Promise<{ level: number; muted: boolean; ok: boolean }>;
  startNativeAudioCapture?: () => Promise<{ ok: boolean; error?: string }>;
  stopNativeAudioCapture?: () => Promise<{ ok: boolean }>;
  downloadUpdate: (url: string, fileName: string) => Promise<{ ok: boolean; filePath?: string; error?: string }>;
  downloadAndInstallUpdate: (
    url: string,
    fileName: string
  ) => Promise<{ ok: boolean; filePath?: string; launched?: boolean; error?: string }>;
  onUpdateProgress?: (
    cb: (progress: {
      status: 'downloading' | 'waiting_network' | 'done' | 'error';
      percent: number;
      downloadedBytes: number;
      totalBytes: number;
      resumedFromBytes: number;
      message: string;
    }) => void
  ) => () => void;
  resumeTransfer?: (id: string) => Promise<{ ok: boolean; error?: string }>;
  openExternalUrl: (url: string) => Promise<void>;
  getSystemLocale: () => Promise<string>;
  runNetworkSpeedTest: () => Promise<NetworkSpeedSnapshot>;
  getBatteryStatus: () => Promise<WindowsBatterySnapshot>;

  getAuthState: () => Promise<AuthStateSnapshot>;
  requestOtp: (
    channel: AuthChannel,
    target: string
  ) => Promise<{
    ok: boolean;
    challengeId?: string;
    deliveryMode?: string;
    message?: string;
    sandboxCode?: string;
    error?: string;
  }>;
  verifyOtp: (
    challengeId: string,
    code: string
  ) => Promise<{ ok: boolean; token?: string; session?: VerifiedSession; error?: string }>;
  signOut: () => Promise<boolean>;
  getAuthProviders: () => Promise<{ config: Record<string, unknown>; status: Record<string, unknown> }>;
  updateAuthProviders: (cfg: Record<string, unknown>) => Promise<Record<string, unknown>>;
  setRelayUrl: (url: string) => Promise<RelayStatus | null>;
  getRelayStatus: () => Promise<RelayStatus | null>;
  getInternetRemoteStatus?: () => Promise<InternetRemoteStatus | null>;
  setInternetRemoteEnabled?: (enabled: boolean) => Promise<InternetRemoteStatus | null>;
  rotateInternetPassword?: (customPassword?: string) => Promise<InternetRemoteStatus | null>;
  setKeepAwakeEnabled?: (enabled: boolean) => Promise<InternetRemoteStatus | null>;
  resolveInternetRemotePeer?: (deviceId: string, password: string) => Promise<InternetResolveResult>;
  getWindowsRdpState?: () => Promise<WindowsRdpState | null>;
  autoSetupWindowsRdp?: () => Promise<{ ok: boolean; state: WindowsRdpState; error?: string }>;
  onWindowsRdpState?: (cb: (state: WindowsRdpState) => void) => () => void;
  connectWindowsRdpByCode?: (deviceId: string, password: string) => Promise<RdpLaunchResult>;
  getSecureDesktopState?: () => Promise<SecureDesktopState | null>;
  getSecureDesktopFrame?: (maxWidth?: number, quality?: number) => Promise<SecureDesktopFrameResult>;
  installSecureDesktopService?: () => Promise<{ ok: boolean; state: SecureDesktopState | null; error?: string }>;
  onSecureDesktopState?: (cb: (state: SecureDesktopState) => void) => () => void;
  getAccountSyncState?: () => Promise<AccountSyncSnapshot | null>;
  signInAccountSync?: (
    type: AccountLoginType,
    identifier: string,
    syncPassword: string
  ) => Promise<{ ok: boolean; snapshot?: AccountSyncSnapshot; error?: string }>;
  signOutAccountSync?: () => Promise<AccountSyncSnapshot | null>;
  pushAccountSettings?: (partial: Omit<SyncedAppSettings, 'updatedAt' | 'updatedBy'>) => Promise<AccountSyncSnapshot | null>;
  triggerAccountSyncNow?: () => Promise<AccountSyncSnapshot | null>;
  wakeAccountDevice?: (targetDeviceKey: string) => Promise<{ ok: boolean }>;
  startIrohHubProxy?: (
    irohAddr: string,
    token: string
  ) => Promise<{ ok: boolean; url?: string; port?: number; error?: string }>;
  stopIrohHubProxy?: () => Promise<boolean>;
  onAccountSyncSnapshot?: (cb: (snap: AccountSyncSnapshot) => void) => () => void;
  onAccountSettingsSynced?: (cb: (settings: SyncedAppSettings) => void) => () => void;
  onInternetRemoteStatus?: (cb: (status: InternetRemoteStatus) => void) => () => void;

  listAdbDevices: () => Promise<AdbDevice[]>;
  removeDevice: (idOrIp: string) => Promise<{ ok: boolean; removed: boolean }>;
  clearDismissedDevices: () => Promise<DiscoveredAndroidDevice[]>;
  enableUsbBridge: (serial?: string) => Promise<{ ok: boolean; serial?: string; error?: string }>;
  pickAndSendFiles: () => Promise<FileTransferItem[]>;
  pickAndSendFilesToPeers: (targetPeerIds: string[]) => Promise<FileTransferItem[]>;
  sendFilePaths: (filePaths: string[]) => Promise<FileTransferItem[]>;
  sendFilePathsToPeers: (filePaths: string[], targetPeerIds: string[]) => Promise<FileTransferItem[]>;
  pickAndInspectAppPackages?: () => Promise<InspectedAppPackageInfo[]>;
  listPeerInstalledApps?: (
    peerIp: string,
    port?: number,
    includeSystem?: boolean
  ) => Promise<{ ok: boolean; apps: RemoteAndroidAppItem[]; device?: string; error?: string }>;
  pullAndSendPeerApp?: (opts: {
    sourceIp: string;
    sourcePort?: number;
    packageName: string;
    format?: 'AUTO' | 'APK' | 'APKS' | 'XAPK' | 'APKM';
    targetPeerIds?: string[];
  }) => Promise<{ ok: boolean; savedPath?: string; fileName?: string; format?: string; bytes?: number; error?: string }>;
  scanBluetoothDevices: () => Promise<BluetoothTarget[]>;
  getCachedBluetoothDevices: () => Promise<BluetoothTarget[]>;
  getInstallerQr: (osHint?: 'android' | 'windows' | 'auto' | 'pwa') => Promise<{ url: string; dataUrl: string }>;
  getSoftApStatus?: () => Promise<WifiDirectApSnapshot | null>;
  startSoftAp?: () => Promise<WifiDirectApSnapshot | null>;
  stopSoftAp?: () => Promise<WifiDirectApSnapshot | null>;
  getNetworkStatus?: () => Promise<{
    hasExternalNetwork: boolean;
    softApActive: boolean;
    activeInterfaces: string[];
    usbAttachedCount?: number;
    usbSessionHostRole?: 'none' | 'self' | 'peer';
  }>;
  openBluetoothAudioSettings?: () => Promise<{ ok: boolean; error?: string }>;
  triggerUsbScan?: () => Promise<UsbAttachEvent[]>;
  installUsbApk?: (serial: string) => Promise<{ ok: boolean; error?: string }>;
  openFloatingControlWindow?: (peerIds?: string[]) => Promise<{ ok: boolean }>;
  toggleFloatingFullscreen?: () => Promise<{ fullscreen: boolean }>;
  setFloatingAlwaysOnTop?: (pinned: boolean) => Promise<{ pinned: boolean }>;
  closeFloatingControlWindow?: () => Promise<{ ok: boolean }>;
  sendInstallerSmart: (opts: {
    targetOs: 'android' | 'windows' | 'auto';
    method: 'auto' | 'nearby' | 'quickshare' | 'bluetooth_bait' | 'duo_lan';
    targetIp?: string;
    targetPort?: number;
    peerId?: string;
    targetName?: string;
    btAddress?: string;
  }) => Promise<{ ok: boolean; methodUsed: string; fileName: string; message: string; installUrl: string }>;
  pickAndSendFileViaBluetooth: (btAddress?: string) => Promise<{ ok: boolean; channel: string; cancelled?: boolean; error?: string }>;
  sendFileViaBluetooth: (filePath: string, btAddress?: string) => Promise<{ ok: boolean; channel: string; error?: string }>;
  shareFileNearby: (filePath?: string) => Promise<{ ok: boolean; method: string; error?: string }>;
  copyFilesClipboard: (filePaths: string[], mode: 'copy' | 'cut') => Promise<{ ok: boolean; count: number; error?: string }>;
  readClipboardText?: () => Promise<string>;
  writeClipboardText?: (text: string) => Promise<boolean>;
  pickAndSendFilesToRemoteHost: (hostIp: string, port?: number) => Promise<{ ok: boolean; name: string; bytes?: number; error?: string }[]>;
  uploadFilePathsToRemoteHost: (hostIp: string, port: number, filePaths: string[]) => Promise<{ ok: boolean; name: string; bytes?: number; error?: string }[]>;
  downloadRemoteFile: (url: string, fileName: string) => Promise<{ ok: boolean; filePath?: string; name?: string; bytes?: number; error?: string }>;
  getPathForFile: (file: File) => string;
  getTransfers: () => Promise<FileTransferItem[]>;
  deleteTransfers: (ids: string[], deleteLocalFiles?: boolean) => Promise<FileTransferItem[]>;
  clearTransfers: (deleteLocalFiles?: boolean) => Promise<FileTransferItem[]>;
  selectDownloadsFolder: () => Promise<string>;
  resetDownloadsFolder: () => Promise<string>;
  openDownloadsFolder: () => Promise<void>;
  openFilePath: (filePath: string) => Promise<string>;
  revealFile: (filePath: string) => Promise<void>;
  getWindowsMusic: () => Promise<{ tracks: MusicTrack[]; folders: string[] }>;
  addMusicFolder: () => Promise<{ tracks: MusicTrack[]; folders: string[] }>;
  addMusicFiles: () => Promise<{ tracks: MusicTrack[]; folders: string[] }>;
  rescanMusic: () => Promise<{ tracks: MusicTrack[]; folders: string[] }>;
  getSpatialAudioConfig?: () => Promise<SpatialAudioConfig | null>;
  saveSpatialAudioConfig?: (cfg: SpatialAudioConfig) => Promise<{ ok: boolean }>;
  minimizeWindow: () => Promise<void>;
  toggleMaximizeWindow: () => Promise<void>;
  closeWindow: () => Promise<void>;
}

declare global {
  interface Window {
    duo: DuoBridgeApi;
  }
}
