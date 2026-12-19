export type AppLangCode = 'vi' | 'en' | 'zh' | 'ja' | 'ko';
export type AppLangPref = 'auto' | AppLangCode;

export interface LangOption {
  code: AppLangPref;
  shortLabel: string;
  nativeLabel: string;
}

export const LANG_OPTIONS: LangOption[] = [
  { code: 'auto', shortLabel: 'AUTO', nativeLabel: 'Auto (System)' },
  { code: 'vi', shortLabel: 'VI', nativeLabel: 'Tiếng Việt' },
  { code: 'en', shortLabel: 'EN', nativeLabel: 'English' },
  { code: 'zh', shortLabel: 'ZH', nativeLabel: '中文' },
  { code: 'ja', shortLabel: 'JA', nativeLabel: '日本語' },
  { code: 'ko', shortLabel: 'KO', nativeLabel: '한국어' },
];

export const LANG_STORAGE_KEY = 'duo_language_pref_v1';
export const ONBOARDING_STORAGE_KEY = 'duo_onboarding_done_v1';

export function detectSystemLang(localeHint?: string): AppLangCode {
  const raw = (localeHint || navigator.language || 'en').toLowerCase();
  if (raw.startsWith('vi')) return 'vi';
  if (raw.startsWith('zh')) return 'zh';
  if (raw.startsWith('ja')) return 'ja';
  if (raw.startsWith('ko')) return 'ko';
  return 'en';
}

export function resolveEffectiveLang(pref: AppLangPref, localeHint?: string): AppLangCode {
  return pref === 'auto' ? detectSystemLang(localeHint) : pref;
}

export function loadSavedLangPref(): AppLangPref {
  try {
    const v = localStorage.getItem(LANG_STORAGE_KEY);
    if (v === 'auto' || v === 'vi' || v === 'en' || v === 'zh' || v === 'ja' || v === 'ko') return v;
  } catch {
    // ignore
  }
  return 'auto';
}

export function saveLangPref(pref: AppLangPref): void {
  try {
    localStorage.setItem(LANG_STORAGE_KEY, pref);
  } catch {
    // ignore
  }
}

export interface DuoStrings {
  // Navigation
  navConnect: string;
  navDisplay: string;
  navFiles: string;
  navMusic: string;
  onlineUpdate: string;
  updateAvailable: string;
  awaitingDevices: string;
  devicesConnected: string;
  guideTooltip: string;
  languageLabel: string;
  autoSystem: string;
  syncAllDevices: string;
  downloadExeNow: string;
  dismiss: string;
  checkingUpdate: string;
  upToDate: string;

  // Onboarding Visual Guide
  guideKicker: string;
  guideSkip: string;
  guideBack: string;
  guideNext: string;
  guideStart: string;
  guideStep1Tag: string;
  guideStep1Title: string;
  guideStep1Desc: string;
  guideStep1Badges: [string, string, string];
  guideStep2Tag: string;
  guideStep2Title: string;
  guideStep2Desc: string;
  guideStep2Badges: [string, string, string];
  guideStep3Tag: string;
  guideStep3Title: string;
  guideStep3Desc: string;
  guideStep3Badges: [string, string, string];
  guideStep4Tag: string;
  guideStep4Title: string;
  guideStep4Desc: string;
  guideStep4Badges: [string, string, string];

  // Hub / Connect
  hubKicker: string;
  hubHeadline1: string;
  hubHeadlineBold1: string;
  hubHeadline2: string;
  hubHeadlineBold2: string;
  primaryHostTag: string;
  primaryHostDesc: string;
  shareExtendPc: string;
  peersActiveTag: string;
  peersStandbyTag: string;
  peersStandbyDesc: string;
  controlActivePeer: string;
  fleetTitle: string;
  fleetSub: string;
  fleetEmpty: string;
  switchMirror: string;
  extendSlot: string;
  meshTitle: string;
  meshActive: string;
  meshPaused: string;
  mbpsCombined: string;
  helpersBoosting: string;
  setPrimary: string;
  wanExcluded: string;
  globalIdKicker: string;
  onlineWorldwide: string;
  localDirectP2p: string;
  copyId: string;
  copied: string;
  linkRelay: string;
  lanDirectHost: string;
  adbUsbDevices: string;
  bridgeBtn: string;
  activeBtn: string;

  // Display
  controlAndroid: string;
  shareWindows: string;
  rotateBtn: string;
  audioBtn: string;
  startBtn: string;
  stopBtn: string;
  fullscreenBtn: string;
  exitBtn: string;
  standbyLabel: string;
  displayStandbyTitle1: string;
  displayStandbyBold1: string;
  displayStandbyTitle2: string;
  displayStandbyBold2: string;
  displayStandbyConnected: string;
  displayStandbyDisconnected: string;
  touchControlOff: string;
  backKey: string;
  homeKey: string;
  recentsKey: string;
  shadeKey: string;
  liveDesktopCast: string;
  liveDesktopDesc: string;

  // Files
  filesKicker: string;
  filesHeadline1: string;
  filesHeadlineBold1: string;
  filesHeadline2: string;
  filesHeadlineBold2: string;
  dropFilesHere: string;
  selectFiles: string;
  downloadsBtn: string;
  savedTo: string;
  transferActivity: string;
  itemsCount: string;
  noTransfersYet: string;
  doneLabel: string;
  failedLabel: string;
  revealBtn: string;

  // Music
  musicKicker: string;
  musicHeadline1: string;
  musicHeadlineBold1: string;
  musicHeadline2: string;
  musicHeadlineBold2: string;
  selectDsdFlac: string;
  multiRoomSync: string;
  precacheQueue: string;
  liveAudioBridge: string;
  pcAudioAllPeers: string;
  stopPcAudio: string;
  androidAudioToPc: string;
  stopAndroidAudio: string;
  folderBtn: string;
  filesBtn: string;
  filterTracksPlaceholder: string;
  noTracksWin: string;
  noTracksAnd: string;
  cachedSynced: string;

  // Auth
  authKicker: string;
  authHeadline1: string;
  authHeadlineBold1: string;
  authHeadline2: string;
  authHeadlineBold2: string;
  selectChannel: string;
  sendOtp: string;
  verifyContinue: string;

  // Windows Win+P Project Switcher (4 modes)
  projectBtn: string;
  projectTitle: string;
  projectSubtitle: string;
  projectSourcePc: string;
  projectSourceAndroid: string;
  projectPcOnlyTitle: string;
  projectPcOnlyDesc: string;
  projectAndroidOnlyTitle: string;
  projectAndroidOnlyDesc: string;
  projectDuplicateTitle: string;
  projectDuplicateDesc: string;
  projectExtendTitle: string;
  projectExtendDesc: string;
  projectSecondOnlyTitle: string;
  projectSecondOnlyDesc: string;
  projectPositionLabel: string;
  projectPosRight: string;
  projectPosLeft: string;
  projectPosTop: string;
  projectPosBottom: string;
  projectEscHint: string;

  // v2.4.0 Auto-Discovery, Wake & Ultra-Simple 1-Click UI
  wakeBtn: string;
  wakingBtn: string;
  connectNowBtn: string;
  connectingBtn: string;
  deviceStatusConnected: string;
  deviceStatusReady: string;
  deviceStatusSleeping: string;
  nearbyDevicesTitle: string;
  nearbyDevicesHint: string;
  moreConnectOptions: string;
  hideConnectOptions: string;
  advancedSettings: string;
  openExtendedWinBtn: string;
  castingExtendDesc: string;
  castingSecondOnlyDesc: string;
  controlNowBtn: string;

  // v3.0.0 True Windows OS Multi-Display (MttVDD / spacedesk) & PC-PC Mode
  vddReady: string;
  vddNotInstalled: string;
  installVddBtn: string;
  installingVddBtn: string;
  openWinDisplayBtn: string;
  vddMonitorsDetected: string;
  vddNeededHint: string;
  remotePcModeLabel: string;
  disconnectRemotePc: string;
  connectPcNow: string;
  actAsMonitor2: string;
  connectPcByIp: string;
  monitorsCountLabel: string;

  // v3.1.0 Live Feature Logs & Source Hardware Volume
  navLogs: string;
  logsTitle: string;
  copyLogs: string;
  clearLogs: string;
  openLogFile: string;
  sendToAntigravity: string;
  sendToTelegramTxt: string;
  telegramLogin: string;
  telegramLogout: string;
  includeAllPeersLogs: string;
  sourceVolumeLabel: string;
  pcMasterVolume: string;
  androidSourceVolume: string;
}

const EN: DuoStrings = {
  navConnect: 'Connect',
  navDisplay: 'Display',
  navFiles: 'Files',
  navMusic: 'Music',
  onlineUpdate: 'Online Update',
  updateAvailable: 'Update',
  awaitingDevices: 'Awaiting Devices',
  devicesConnected: 'Devices Connected',
  guideTooltip: 'Quick Visual Guide',
  languageLabel: 'Language',
  autoSystem: 'Auto (System)',
  syncAllDevices: 'Sync all devices',
  downloadExeNow: 'Download & Run .EXE',
  dismiss: 'Dismiss',
  checkingUpdate: 'Checking GitHub Releases...',
  upToDate: 'is up to date.',

  guideKicker: 'Quick Visual Guide',
  guideSkip: 'Skip',
  guideBack: 'Back',
  guideNext: 'Next',
  guideStart: 'Get Started',
  guideStep1Tag: 'STEP 01 · CONNECT',
  guideStep1Title: 'Pair Any Device in 1 Tap',
  guideStep1Desc: 'Connect over Wi-Fi LAN, USB 0ms, Direct P2P (no router), or anywhere worldwide via your 9-digit Global ID.',
  guideStep1Badges: ['Wi-Fi / USB 0ms', 'Direct P2P', 'Global 9-Digit ID'],
  guideStep2Tag: 'STEP 02 · CONTROL & DISPLAY',
  guideStep2Title: 'Control Both Ways & Extend Screens',
  guideStep2Desc: 'Click, drag, scroll & rotate across Windows and Android. Turn phones into Extended Monitor #2, #3, #N.',
  guideStep2Badges: ['Touch · Mouse · D-Pad', 'Monitor #2 / #3 / #N', 'Rotate 90°'],
  guideStep3Tag: 'STEP 03 · HI-RES AUDIO & FILES',
  guideStep3Title: 'DSD / FLAC Multi-Room Sync & Files',
  guideStep3Desc: 'Pre-caches Hi-Res DSD & lossless tracks on every receiver before synced playback. Drag & drop unlimited files.',
  guideStep3Badges: ['DSD64–512 · FLAC', '100% Pre-Cache Sync', 'Instant File Bridge'],
  guideStep4Tag: 'STEP 04 · NETWORK BONDING',
  guideStep4Title: 'Pool Speed Across Devices',
  guideStep4Desc: 'Secondary screens share their Wi-Fi + 5G/LTE hardware bandwidth to boost your Primary device (auto-off on Online WAN).',
  guideStep4Badges: ['Wi-Fi + 5G Bonding', 'Primary Boost', 'Auto-Off on WAN'],

  hubKicker: 'Multi-Display · Hi-Res Sync · Mesh Bonding',
  hubHeadline1: 'Seamless ',
  hubHeadlineBold1: 'Control',
  hubHeadline2: ' Across Every ',
  hubHeadlineBold2: 'Device',
  primaryHostTag: 'Primary Host · Monitor #1',
  primaryHostDesc: 'Extend onto Monitor #2, #3, ..., #N, stream synchronized DSD/FLAC audio, and pool every device\'s network speed.',
  shareExtendPc: 'Share / Extend PC',
  peersActiveTag: 'Active',
  peersStandbyTag: 'Peers · Standby',
  peersStandbyDesc: 'Connect multiple Android devices via Wi-Fi LAN, Direct P2P (no router), USB 0ms, or Global 9-Digit ID.',
  controlActivePeer: 'Control Active Peer',
  fleetTitle: 'Connected Multi-Display Fleet',
  fleetSub: 'Monitor #2 · #3 · #N Simultaneous',
  fleetEmpty: 'Connect 1 or more Android devices (LAN, Wi-Fi Direct P2P, or USB) to turn them into Monitor #2, #3, and Hi-Res synced speakers.',
  switchMirror: 'Switch Mirror',
  extendSlot: 'Extend',
  meshTitle: 'Hardware Network Bonding Mesh',
  meshActive: 'Bonding Active',
  meshPaused: 'Paused',
  mbpsCombined: 'Mbps Combined',
  helpersBoosting: 'helper device(s) boosting Primary · Proxy',
  setPrimary: 'Helper → Set Primary',
  wanExcluded: 'WAN Excluded',
  globalIdKicker: 'Global ID & Direct Link',
  onlineWorldwide: 'Online Worldwide',
  localDirectP2p: 'Local / Direct P2P',
  copyId: 'Copy ID',
  copied: 'Copied',
  linkRelay: 'Link',
  lanDirectHost: 'LAN / Direct P2P Host:',
  adbUsbDevices: 'ADB / USB 0ms Devices',
  bridgeBtn: 'Bridge',
  activeBtn: 'Active',

  controlAndroid: 'Control Android',
  shareWindows: 'Share Windows',
  rotateBtn: 'Rotate',
  audioBtn: 'Audio',
  startBtn: 'Start',
  stopBtn: 'Stop',
  fullscreenBtn: 'Fullscreen',
  exitBtn: 'Exit',
  standbyLabel: 'Standby',
  displayStandbyTitle1: 'Hardware ',
  displayStandbyBold1: 'H.264',
  displayStandbyTitle2: ' · Instant ',
  displayStandbyBold2: 'Control',
  displayStandbyConnected: 'Connected. Choose Auto or Custom resolution above and click Start.',
  displayStandbyDisconnected: 'Connect your Android device on the Connect tab first to begin bidirectional remote control.',
  touchControlOff: 'Touch Control OFF · Click to Enable',
  backKey: 'Back',
  homeKey: 'Home',
  recentsKey: 'Recents',
  shadeKey: 'Shade',
  liveDesktopCast: 'Live Desktop Cast',
  liveDesktopDesc: 'Touchpad, direct touch, USB/BT mouse, D-Pad & keyboard on Android now control this Windows PC in real time.',

  filesKicker: 'Bidirectional File Bridge',
  filesHeadline1: 'Instant ',
  filesHeadlineBold1: 'Transfer',
  filesHeadline2: ' No ',
  filesHeadlineBold2: 'Limits',
  dropFilesHere: 'Drop files here',
  selectFiles: 'Select Files',
  downloadsBtn: 'Downloads',
  savedTo: 'Saved to:',
  transferActivity: 'Transfer Activity',
  itemsCount: 'items',
  noTransfersYet: 'No transfers yet — drop files here or send from Android DUO.',
  doneLabel: 'Done',
  failedLabel: 'Failed',
  revealBtn: 'Reveal',

  musicKicker: 'Hi-Res DSD · FLAC · Multi-Room Sync',
  musicHeadline1: 'Lossless ',
  musicHeadlineBold1: 'Audio',
  musicHeadline2: ' Every ',
  musicHeadlineBold2: 'Room',
  selectDsdFlac: 'Select DSD / FLAC',
  multiRoomSync: 'Multi-Room Pre-Cache & Clock Sync',
  precacheQueue: 'Pre-Cache Queue',
  liveAudioBridge: 'Live System Audio Bridge (48kHz PCM)',
  pcAudioAllPeers: 'PC Audio → All Peers',
  stopPcAudio: 'Stop PC → All Peers',
  androidAudioToPc: 'Android Audio → PC',
  stopAndroidAudio: 'Stop Android → PC',
  folderBtn: 'Folder',
  filesBtn: 'DSD / FLAC / Files',
  filterTracksPlaceholder: 'Filter tracks (DSD64, FLAC 24-bit, 192 kHz, title, artist...)',
  noTracksWin: 'Add DSD (.dsf/.dff), FLAC, WAV, ALAC, AIFF, or MP3 files to pre-cache and sync-stream to all devices.',
  noTracksAnd: 'Connect Android devices to browse and stream their local Hi-Res music library.',
  cachedSynced: 'Cached 100% · Synced',

  authKicker: 'First-Time Identity Verification',
  authHeadline1: 'Verify ',
  authHeadlineBold1: 'Once',
  authHeadline2: ' Remote ',
  authHeadlineBold2: 'Anywhere',
  selectChannel: 'Select Verification Channel',
  sendOtp: 'Send OTP',
  verifyContinue: 'Verify & Continue',

  projectBtn: 'Project',
  projectTitle: 'Project Display',
  projectSubtitle: 'Choose how to project across screens (Ctrl+Shift+P)',
  projectSourcePc: 'PC → Android',
  projectSourceAndroid: 'Android → PC',
  projectPcOnlyTitle: 'PC screen only',
  projectPcOnlyDesc: 'Show only on this Windows PC. Disconnect secondary display stream.',
  projectAndroidOnlyTitle: 'Android screen only',
  projectAndroidOnlyDesc: 'Show only on Android device. Stop mirroring to this PC.',
  projectDuplicateTitle: 'Duplicate',
  projectDuplicateDesc: 'Mirror the exact same screen onto both displays simultaneously.',
  projectExtendTitle: 'Extend',
  projectExtendDesc: 'Expand your workspace onto an independent Monitor #2, #3, #N.',
  projectSecondOnlyTitle: 'Second screen only',
  projectSecondOnlyDesc: 'Show exclusively on the second screen and darken primary display.',
  projectPositionLabel: 'Extended position:',
  projectPosRight: 'Right',
  projectPosLeft: 'Left',
  projectPosTop: 'Top',
  projectPosBottom: 'Bottom',
  projectEscHint: 'Press Esc anytime to wake primary screen',

  wakeBtn: 'Wake',
  wakingBtn: 'Waking...',
  connectNowBtn: 'Connect',
  connectingBtn: 'Connecting...',
  deviceStatusConnected: 'Connected',
  deviceStatusReady: 'Ready nearby',
  deviceStatusSleeping: 'Asleep / Saved',
  nearbyDevicesTitle: 'Your Devices',
  nearbyDevicesHint: 'Open DUO on any Android device on the same Wi-Fi — it appears here automatically.',
  moreConnectOptions: 'QR · USB · Global ID',
  hideConnectOptions: 'Hide Options',
  advancedSettings: 'Quality & Resolution',
  openExtendedWinBtn: 'Open Windows Display Settings',
  castingExtendDesc: 'Move your mouse smoothly across the screen edge and drag any app onto Monitor #2/#3 — works natively like spacedesk.',
  castingSecondOnlyDesc: 'Primary display is off. Press Esc or Ctrl+Shift+P anytime to restore.',
  controlNowBtn: 'Control',

  vddReady: 'Virtual Display Driver: Ready',
  vddNotInstalled: 'Virtual Display Driver not installed',
  installVddBtn: 'Install Virtual Display Driver (1-Click)',
  installingVddBtn: 'Installing driver (approve UAC)...',
  openWinDisplayBtn: 'Windows Display Settings',
  vddMonitorsDetected: 'Windows displays',
  vddNeededHint: 'Install the signed Virtual Display Driver once (no reboot) so Windows creates real Monitor #2/#3 — mouse & apps glide across screens just like spacedesk.',
  remotePcModeLabel: 'Connected to Remote PC',
  disconnectRemotePc: 'Disconnect PC',
  connectPcNow: 'Control PC',
  actAsMonitor2: 'Use as Monitor #2',
  connectPcByIp: 'Connect Another PC (IP)',
  monitorsCountLabel: 'Virtual monitors:',

  navLogs: 'Logs',
  logsTitle: 'System & Feature Logs',
  copyLogs: 'Copy Logs',
  clearLogs: 'Clear',
  openLogFile: 'Log File',
  sendToAntigravity: 'Send to Antigravity',
  sendToTelegramTxt: 'Send Telegram (.txt)',
  telegramLogin: 'Telegram Login',
  telegramLogout: 'Sign out',
  includeAllPeersLogs: 'Include connected devices',
  sourceVolumeLabel: 'Source Hardware Volume',
  pcMasterVolume: 'PC Master Volume',
  androidSourceVolume: 'Android Media Volume',
};

const VI: DuoStrings = {
  navConnect: 'Kết nối',
  navDisplay: 'Màn hình',
  navFiles: 'Tệp tin',
  navMusic: 'Truyền âm thanh',
  onlineUpdate: 'Cập nhật Online',
  updateAvailable: 'Cập nhật',
  awaitingDevices: 'Chờ thiết bị',
  devicesConnected: 'thiết bị đã kết nối',
  guideTooltip: 'Hướng dẫn nhanh',
  languageLabel: 'Ngôn ngữ',
  autoSystem: 'Tự động (Theo máy)',
  syncAllDevices: 'Đồng bộ tất cả thiết bị',
  downloadExeNow: 'Tải & Chạy .EXE',
  dismiss: 'Đóng',
  checkingUpdate: 'Đang kiểm tra bản mới trên GitHub...',
  upToDate: 'đang là bản mới nhất.',

  guideKicker: 'Hướng dẫn sử dụng nhanh',
  guideSkip: 'Bỏ qua',
  guideBack: 'Quay lại',
  guideNext: 'Tiếp tục',
  guideStart: 'Bắt đầu ngay',
  guideStep1Tag: 'BƯỚC 01 · KẾT NỐI',
  guideStep1Title: 'Ghép nối 1 chạm mọi thiết bị',
  guideStep1Desc: 'Kết nối qua Wi-Fi LAN, USB 0ms, Wi-Fi Direct (không cần router) hoặc điều khiển toàn cầu bằng mã ID 9 số.',
  guideStep1Badges: ['Wi-Fi / USB 0ms', 'Direct P2P', 'ID 9 số toàn cầu'],
  guideStep2Tag: 'BƯỚC 02 · ĐIỀU KHIỂN & MÀN HÌNH',
  guideStep2Title: 'Điều khiển 2 chiều & Mở rộng màn hình',
  guideStep2Desc: 'Chạm, kéo vuốt, chuột rời, D-Pad & xoay 90° siêu mượt. Biến điện thoại/Hub thành Màn hình phụ #2, #3, #N.',
  guideStep2Badges: ['Cảm ứng · Chuột · D-Pad', 'Màn hình #2 / #3 / #N', 'Xoay màn hình 90°'],
  guideStep3Tag: 'BƯỚC 03 · NHẠC HI-RES & GỬI FILE',
  guideStep3Title: 'Phát nhạc DSD/FLAC đồng bộ & Truyền tệp',
  guideStep3Desc: 'Tự tải trước (Pre-Cache) nhạc DSD/Lossless về máy nhận để phát mượt tuyệt đối nhiều phòng. Kéo thả file không giới hạn.',
  guideStep3Badges: ['DSD64–512 · FLAC', 'Pre-Cache 100% đồng bộ', 'Gửi File tức thì'],
  guideStep4Tag: 'BƯỚC 04 · CỘNG GỘP MẠNG',
  guideStep4Title: 'Huy động toàn bộ tốc độ mạng các máy',
  guideStep4Desc: 'Các thiết bị phụ tự chia sẻ tốc độ Wi-Fi + 5G/LTE hỗ trợ máy làm việc chính (tự tắt khi dùng Remote qua mạng Online).',
  guideStep4Badges: ['Gộp Wi-Fi + 5G', 'Tăng tốc máy chính', 'Tự tắt trên WAN'],

  hubKicker: 'Đa màn hình · Nhạc Hi-Res Đồng bộ · Gộp mạng',
  hubHeadline1: 'Điều khiển ',
  hubHeadlineBold1: 'Mượt mà',
  hubHeadline2: ' Mọi ',
  hubHeadlineBold2: 'Thiết bị',
  primaryHostTag: 'Máy chủ chính · Màn hình #1',
  primaryHostDesc: 'Mở rộng ra Màn hình #2, #3, ..., #N, phát nhạc DSD/FLAC đồng bộ đa phòng và gộp tốc độ mạng mọi máy kết nối.',
  shareExtendPc: 'Chia sẻ / Mở rộng PC',
  peersActiveTag: 'Đang kết nối',
  peersStandbyTag: 'Thiết bị phụ · Chờ',
  peersStandbyDesc: 'Kết nối nhiều thiết bị Android qua Wi-Fi LAN, Direct P2P (không cần router), USB 0ms hoặc ID 9 số toàn cầu.',
  controlActivePeer: 'Điều khiển máy đang chọn',
  fleetTitle: 'Danh sách Đa màn hình đang kết nối',
  fleetSub: 'Màn hình #2 · #3 · #N Đồng thời',
  fleetEmpty: 'Kết nối 1 hoặc nhiều thiết bị Android (LAN, Wi-Fi Direct, USB) để dùng làm Màn hình phụ #2, #3 và loa Hi-Res đồng bộ.',
  switchMirror: 'Về chế độ Mirror',
  extendSlot: 'Mở rộng',
  meshTitle: 'Gộp & Chia sẻ mạng đa phần cứng (Mesh)',
  meshActive: 'Đang gộp mạng',
  meshPaused: 'Tạm dừng',
  mbpsCombined: 'Mbps Tổng hợp',
  helpersBoosting: 'thiết bị phụ đang tăng tốc máy Chính · Proxy',
  setPrimary: 'Phụ → Chọn làm Chính',
  wanExcluded: 'Tắt trên WAN',
  globalIdKicker: 'ID Toàn cầu & Kết nối trực tiếp',
  onlineWorldwide: 'Trực tuyến toàn cầu',
  localDirectP2p: 'Mạng LAN / Direct P2P',
  copyId: 'Chép ID',
  copied: 'Đã chép',
  linkRelay: 'Kết nối',
  lanDirectHost: 'Địa chỉ LAN / Direct P2P:',
  adbUsbDevices: 'Thiết bị ADB / USB 0ms',
  bridgeBtn: 'Cầu nối USB',
  activeBtn: 'Đang bật',

  controlAndroid: 'Điều khiển Android',
  shareWindows: 'Chiếu Windows',
  rotateBtn: 'Xoay 90°',
  audioBtn: 'Âm thanh',
  startBtn: 'Bắt đầu',
  stopBtn: 'Dừng',
  fullscreenBtn: 'Toàn màn hình',
  exitBtn: 'Thoát',
  standbyLabel: 'Chế độ chờ',
  displayStandbyTitle1: 'Phần cứng ',
  displayStandbyBold1: 'H.264',
  displayStandbyTitle2: ' · Điều khiển ',
  displayStandbyBold2: 'Tức thì',
  displayStandbyConnected: 'Đã kết nối. Chọn độ phân giải Tự động hoặc Tùy chỉnh ở trên rồi bấm Bắt đầu.',
  displayStandbyDisconnected: 'Hãy kết nối thiết bị Android ở mục Kết nối trước để bắt đầu điều khiển 2 chiều.',
  touchControlOff: 'Cảm ứng đang TẮT · Bấm để bật ngay',
  backKey: 'Lùi',
  homeKey: 'Home',
  recentsKey: 'Đa nhiệm',
  shadeKey: 'Thông báo',
  liveDesktopCast: 'Đang chiếu màn hình PC',
  liveDesktopDesc: 'Cảm ứng, Trackpad, chuột rời USB/BT, D-Pad và bàn phím trên Android hiện điều khiển máy Windows trực tiếp.',

  filesKicker: 'Cầu nối Truyền tệp 2 chiều',
  filesHeadline1: 'Gửi tệp ',
  filesHeadlineBold1: 'Tức thì',
  filesHeadline2: ' Không ',
  filesHeadlineBold2: 'Giới hạn',
  dropFilesHere: 'Kéo thả tệp vào đây',
  selectFiles: 'Chọn tệp gửi đi',
  downloadsBtn: 'Thư mục tải về',
  savedTo: 'Lưu tại:',
  transferActivity: 'Lịch sử truyền tệp',
  itemsCount: 'tệp',
  noTransfersYet: 'Chưa có tệp nào — kéo thả tệp vào đây hoặc gửi từ Android DUO.',
  doneLabel: 'Hoàn tất',
  failedLabel: 'Lỗi',
  revealBtn: 'Mở thư mục',

  musicKicker: 'Nhạc Hi-Res DSD · FLAC · Đồng bộ đa phòng',
  musicHeadline1: 'Âm thanh ',
  musicHeadlineBold1: 'Lossless',
  musicHeadline2: ' Mọi ',
  musicHeadlineBold2: 'Thiết bị',
  selectDsdFlac: 'Chọn nhạc DSD / FLAC',
  multiRoomSync: 'Pre-Cache & Đồng bộ đa phòng',
  precacheQueue: 'Tải trước danh sách',
  liveAudioBridge: 'Cầu âm thanh hệ thống trực tiếp (48kHz PCM)',
  pcAudioAllPeers: 'Âm thanh PC → Tất cả máy',
  stopPcAudio: 'Dừng phát PC → Tất cả máy',
  androidAudioToPc: 'Âm thanh Android → PC',
  stopAndroidAudio: 'Dừng Android → PC',
  folderBtn: 'Thêm thư mục',
  filesBtn: 'Thêm DSD / FLAC',
  filterTracksPlaceholder: 'Lọc bài hát (DSD64, FLAC 24-bit, 192 kHz, tên bài, ca sĩ...)',
  noTracksWin: 'Thêm nhạc DSD (.dsf/.dff), FLAC, WAV, ALAC, AIFF hoặc MP3 để tải trước và phát đồng bộ đa thiết bị.',
  noTracksAnd: 'Kết nối thiết bị Android để duyệt và phát nhạc Hi-Res lưu trên máy Android.',
  cachedSynced: 'Đã đệm 100% · Đồng bộ',

  authKicker: 'Xác thực lần đầu bảo mật',
  authHeadline1: 'Xác thực ',
  authHeadlineBold1: 'Một lần',
  authHeadline2: ' Điều khiển ',
  authHeadlineBold2: 'Toàn cầu',
  selectChannel: 'Chọn kênh xác thực',
  sendOtp: 'Gửi mã OTP',
  verifyContinue: 'Xác nhận & Tiếp tục',

  projectBtn: 'Trình chiếu',
  projectTitle: 'Chế độ màn hình (Project)',
  projectSubtitle: 'Giống Win + P của Windows (phím tắt Ctrl+Shift+P)',
  projectSourcePc: 'PC → Android',
  projectSourceAndroid: 'Android → PC',
  projectPcOnlyTitle: 'Chỉ màn hình PC',
  projectPcOnlyDesc: 'Chỉ hiển thị trên máy tính này, dừng chiếu sang màn hình phụ.',
  projectAndroidOnlyTitle: 'Chỉ màn hình Android',
  projectAndroidOnlyDesc: 'Chỉ hiển thị trên máy Android, dừng chiếu sang máy tính.',
  projectDuplicateTitle: 'Nhân đôi (Duplicate)',
  projectDuplicateDesc: 'Hiển thị cùng một nội dung đồng thời trên cả hai màn hình.',
  projectExtendTitle: 'Mở rộng (Extend)',
  projectExtendDesc: 'Mở rộng không gian làm việc thành Màn hình phụ #2, #3, #N độc lập.',
  projectSecondOnlyTitle: 'Chỉ màn hình phụ',
  projectSecondOnlyDesc: 'Chỉ hiển thị trên màn hình phụ và tắt đen màn hình chính (riêng tư & tiết kiệm pin).',
  projectPositionLabel: 'Vị trí màn hình phụ:',
  projectPosRight: 'Phải',
  projectPosLeft: 'Trái',
  projectPosTop: 'Trên',
  projectPosBottom: 'Dưới',
  projectEscHint: 'Nhấn Esc bất kỳ lúc nào để bật lại màn hình chính',

  wakeBtn: 'Đánh thức',
  wakingBtn: 'Đang gọi...',
  connectNowBtn: 'Kết nối ngay',
  connectingBtn: 'Đang kết nối...',
  deviceStatusConnected: 'Đã kết nối',
  deviceStatusReady: 'Sẵn sàng gần đây',
  deviceStatusSleeping: 'Đang ngủ / Đã lưu',
  nearbyDevicesTitle: 'Thiết bị của bạn',
  nearbyDevicesHint: 'Chỉ cần mở DUO trên thiết bị Android hoặc Windows PC khác cùng Wi-Fi — các máy sẽ tự tìm thấy nhau và hiện ở đây.',
  moreConnectOptions: 'Mã QR · USB · PC khác · ID toàn cầu',
  hideConnectOptions: 'Thu gọn',
  advancedSettings: 'Độ phân giải & Chất lượng',
  openExtendedWinBtn: 'Cài đặt hiển thị Windows',
  castingExtendDesc: 'Di chuột mượt qua mép màn hình và kéo thả trực tiếp mọi cửa sổ ứng dụng sang Màn hình #2/#3 — hoạt động y như màn hình rời Windows / spacedesk.',
  castingSecondOnlyDesc: 'Màn hình chính đang tắt. Nhấn phím Esc hoặc Ctrl+Shift+P bất cứ lúc nào để bật lại.',
  controlNowBtn: 'Điều khiển',

  vddReady: 'Driver Màn hình ảo: Đã sẵn sàng',
  vddNotInstalled: 'Chưa cài Driver Màn hình ảo (giống spacedesk)',
  installVddBtn: 'Cài Driver Màn hình ảo (1 chạm)',
  installingVddBtn: 'Đang cài driver (bấm Yes trên UAC)...',
  openWinDisplayBtn: 'Cài đặt hiển thị Windows',
  vddMonitorsDetected: 'màn hình Windows',
  vddNeededHint: 'Cần cài Driver Màn hình ảo 1 lần (không cần khởi động lại) để Windows tạo Màn hình #2, #3 thật — chuột & bàn phím chạy qua lại mượt như spacedesk.',
  remotePcModeLabel: 'Đang kết nối PC từ xa',
  disconnectRemotePc: 'Ngắt kết nối PC',
  connectPcNow: 'Điều khiển PC này',
  actAsMonitor2: 'Làm Màn hình #2',
  connectPcByIp: 'Kết nối PC khác qua IP',
  monitorsCountLabel: 'Số màn hình ảo:',

  navLogs: 'Nhật ký',
  logsTitle: 'Nhật ký toàn bộ tính năng',
  copyLogs: 'Sao chép Log',
  clearLogs: 'Xóa Log',
  openLogFile: 'Mở file Log',
  sendToAntigravity: 'Gửi thẳng Antigravity',
  sendToTelegramTxt: 'Gửi Telegram (.txt)',
  telegramLogin: 'Đăng nhập Telegram',
  telegramLogout: 'Đăng xuất',
  includeAllPeersLogs: 'Gộp log thiết bị kết nối',
  sourceVolumeLabel: 'Âm lượng thiết bị gốc (Hệ thống)',
  pcMasterVolume: 'Âm lượng gốc Windows',
  androidSourceVolume: 'Âm lượng gốc Android',
};

const ZH: DuoStrings = {
  ...EN,
  navConnect: '连接',
  navDisplay: '屏幕',
  navFiles: '文件',
  navMusic: '音乐',
  onlineUpdate: '在线更新',
  updateAvailable: '更新',
  awaitingDevices: '等待设备',
  devicesConnected: '台设备已连接',
  guideTooltip: '快速指南',
  languageLabel: '语言',
  autoSystem: '自动（跟随系统）',
  syncAllDevices: '同步所有设备',
  downloadExeNow: '下载并运行 .EXE',
  dismiss: '关闭',
  guideKicker: '快速视觉指南',
  guideSkip: '跳过',
  guideBack: '上一步',
  guideNext: '下一步',
  guideStart: '立即开始',
  guideStep1Tag: '步骤 01 · 连接',
  guideStep1Title: '一键连接任意设备',
  guideStep1Desc: '支持局域网 Wi-Fi、USB 0ms、Wi-Fi 直连（无需路由器）及 9 位全球 ID 远程连接。',
  guideStep1Badges: ['Wi-Fi / USB 0ms', '直连 P2P', '9 位全球 ID'],
  guideStep2Tag: '步骤 02 · 控屏与扩展',
  guideStep2Title: '双向零延迟控制与多屏扩展',
  guideStep2Desc: '支持触控、外接鼠标、遥控方向键与 90° 旋转，将多台设备变为扩展屏 #2、#3、#N。',
  guideStep2Badges: ['触控 · 鼠标 · 方向键', '扩展屏 #2 / #3 / #N', '旋转 90°'],
  guideStep3Tag: '步骤 03 · Hi-Res 音频与文件',
  guideStep3Title: 'DSD / FLAC 多设备同步与文件互传',
  guideStep3Desc: '接收端预先缓存无损音频确保零卡顿同步播放，支持不限大小极速互传文件。',
  guideStep3Badges: ['DSD64–512 · FLAC', '100% 预缓存同步', '极速文件传输'],
  guideStep4Tag: '步骤 04 · 多网聚合',
  guideStep4Title: '聚合所有设备硬件网速',
  guideStep4Desc: '副屏设备共享 Wi-Fi + 5G/LTE 带宽为主设备加速（在线广域网模式自动关闭）。',
  guideStep4Badges: ['Wi-Fi + 5G 聚合', '主设备加速', '广域网自动关闭'],
  controlAndroid: '控制 Android',
  shareWindows: '共享 Windows',
  rotateBtn: '旋转',
  audioBtn: '音频',
  startBtn: '开始',
  stopBtn: '停止',
  fullscreenBtn: '全屏',
  exitBtn: '退出',
  backKey: '返回',
  homeKey: '主页',
  recentsKey: '多任务',
  shadeKey: '通知栏',
  dropFilesHere: '拖放文件到此处',
  selectFiles: '选择文件',
  downloadsBtn: '下载目录',
  transferActivity: '传输记录',
  meshTitle: '多硬件网络聚合 Mesh',
  meshActive: '聚合运行中',
  meshPaused: '已暂停',
  projectBtn: '投影',
  projectTitle: '屏幕投影 (Project)',
  projectSubtitle: '类似 Windows Win+P（快捷键 Ctrl+Shift+P）',
  projectPcOnlyTitle: '仅电脑屏幕',
  projectPcOnlyDesc: '仅在此电脑显示，停止向副屏投屏。',
  projectAndroidOnlyTitle: '仅 Android 屏幕',
  projectAndroidOnlyDesc: '仅在 Android 设备显示，停止投屏至电脑。',
  projectDuplicateTitle: '复制 (Duplicate)',
  projectDuplicateDesc: '在两块屏幕上同时镜像相同画面。',
  projectExtendTitle: '扩展 (Extend)',
  projectExtendDesc: '将副设备扩展为独立副屏 #2、#3、#N。',
  projectSecondOnlyTitle: '仅第二屏幕',
  projectSecondOnlyDesc: '仅在第二屏幕显示，主屏黑屏省电保护隐私。',
  projectPositionLabel: '扩展位置:',
  projectPosRight: '右',
  projectPosLeft: '左',
  projectPosTop: '上',
  projectPosBottom: '下',
  wakeBtn: '唤醒',
  wakingBtn: '唤醒中...',
  connectNowBtn: '立即连接',
  connectingBtn: '连接中...',
  deviceStatusConnected: '已连接',
  deviceStatusReady: '附近可用',
  deviceStatusSleeping: '休眠 / 已保存',
  nearbyDevicesTitle: '我的设备',
  moreConnectOptions: '二维码 · USB · 全球 ID',
  advancedSettings: '画质与分辨率',
  openExtendedWinBtn: '显示扩展窗口',
  controlNowBtn: '控制',
};

const JA: DuoStrings = {
  ...EN,
  navConnect: '接続',
  navDisplay: '画面',
  navFiles: 'ファイル',
  navMusic: '音楽',
  onlineUpdate: 'オンライン更新',
  updateAvailable: '更新',
  awaitingDevices: '接続待機中',
  devicesConnected: '台接続中',
  guideTooltip: 'クイックガイド',
  languageLabel: '言語',
  autoSystem: '自動（システム）',
  syncAllDevices: '全デバイスに同期',
  downloadExeNow: '.EXEをダウンロード実行',
  dismiss: '閉じる',
  guideKicker: 'クイックビジュアルガイド',
  guideSkip: 'スキップ',
  guideBack: '戻る',
  guideNext: '次へ',
  guideStart: 'はじめる',
  guideStep1Tag: 'STEP 01 · 接続',
  guideStep1Title: 'ワンタップで全デバイス接続',
  guideStep1Desc: 'LAN Wi-Fi、USB 0ms、ルーター不要のWi-Fi Direct、9桁グローバルIDで世界中から接続。',
  guideStep1Badges: ['Wi-Fi / USB 0ms', 'Direct P2P', '9桁グローバルID'],
  guideStep2Tag: 'STEP 02 · 操作と画面拡張',
  guideStep2Title: '双方向操作とマルチディスプレイ',
  guideStep2Desc: 'タッチ・マウス・D-Pad・90°回転対応。Android端末を拡張モニター #2, #3, #N として活用。',
  guideStep2Badges: ['タッチ・マウス・D-Pad', '拡張モニター #2〜#N', '90°回転'],
  guideStep3Tag: 'STEP 03 · ハイレゾ同期と転送',
  guideStep3Title: 'DSD/FLAC同時再生＆高速ファイル送信',
  guideStep3Desc: '受信側へ事前キャッシュして途切れゼロのマルチ再生。ドラッグ＆ドロップで大容量ファイル転送。',
  guideStep3Badges: ['DSD64–512・FLAC', '事前キャッシュ同期', '高速ファイル転送'],
  guideStep4Tag: 'STEP 04 · ネットワーク統合',
  guideStep4Title: '複数デバイスの通信速度を統合',
  guideStep4Desc: 'サブ端末のWi-Fi + 5G/LTE回線でメイン端末を高速化（オンラインWAN時は自動OFF）。',
  guideStep4Badges: ['Wi-Fi + 5G統合', 'メイン機を高速化', 'WAN時自動OFF'],
  controlAndroid: 'Androidを操作',
  shareWindows: 'Windowsを共有',
  rotateBtn: '回転',
  audioBtn: '音声',
  startBtn: '開始',
  stopBtn: '停止',
  fullscreenBtn: '全画面',
  exitBtn: '終了',
  backKey: '戻る',
  homeKey: 'ホーム',
  recentsKey: '履歴',
  shadeKey: '通知',
  dropFilesHere: 'ファイルをドロップ',
  selectFiles: 'ファイル選択',
  downloadsBtn: 'ダウンロード',
  transferActivity: '転送履歴',
  meshTitle: 'マルチハードウェア通信統合 Mesh',
  meshActive: '統合アクティブ',
  meshPaused: '一時停止',
  projectBtn: '表示画面',
  projectTitle: '画面投影 (Project)',
  projectSubtitle: 'Windows Win+P 方式（Ctrl+Shift+P）',
  projectPcOnlyTitle: 'PC 画面のみ',
  projectPcOnlyDesc: 'このPCのみ表示し、サブ画面への投影を停止します。',
  projectAndroidOnlyTitle: 'Android 画面のみ',
  projectAndroidOnlyDesc: 'Android端末のみ表示し、PCへの投影を停止します。',
  projectDuplicateTitle: '複製 (Duplicate)',
  projectDuplicateDesc: '両方の画面に同じデスクトップを同時表示します。',
  projectExtendTitle: '拡張 (Extend)',
  projectExtendDesc: '独立した拡張モニター #2, #3, #N として拡張します。',
  projectSecondOnlyTitle: 'セカンドスクリーンのみ',
  projectSecondOnlyDesc: 'サブ画面のみ表示し、メイン画面を暗転します。',
  projectPositionLabel: '拡張位置:',
  projectPosRight: '右',
  projectPosLeft: '左',
  projectPosTop: '上',
  projectPosBottom: '下',
  wakeBtn: 'スリープ解除',
  wakingBtn: '起動中...',
  connectNowBtn: '今すぐ接続',
  connectingBtn: '接続中...',
  deviceStatusConnected: '接続中',
  deviceStatusReady: '近くで検出',
  deviceStatusSleeping: 'スリープ中',
  nearbyDevicesTitle: '検出されたデバイス',
  moreConnectOptions: 'QR · USB · グローバルID',
  advancedSettings: '画質・解像度設定',
  openExtendedWinBtn: '拡張ウィンドウを表示',
  controlNowBtn: '操作',
};

const KO: DuoStrings = {
  ...EN,
  navConnect: '연결',
  navDisplay: '화면',
  navFiles: '파일',
  navMusic: '음악',
  onlineUpdate: '온라인 업데이트',
  updateAvailable: '업데이트',
  awaitingDevices: '기기 대기 중',
  devicesConnected: '대 연결됨',
  guideTooltip: '빠른 가이드',
  languageLabel: '언어',
  autoSystem: '자동 (시스템)',
  syncAllDevices: '모든 기기 동기화',
  downloadExeNow: '.EXE 다운로드 및 실행',
  dismiss: '닫기',
  guideKicker: '빠른 시각 가이드',
  guideSkip: '건너뛰기',
  guideBack: '이전',
  guideNext: '다음',
  guideStart: '시작하기',
  guideStep1Tag: 'STEP 01 · 연결',
  guideStep1Title: '한 번의 탭으로 모든 기기 연결',
  guideStep1Desc: 'Wi-Fi LAN, USB 0ms, 공유기 없는 Wi-Fi Direct, 9자리 글로벌 ID로 전 세계 어디서나 연결.',
  guideStep1Badges: ['Wi-Fi / USB 0ms', 'Direct P2P', '9자리 글로벌 ID'],
  guideStep2Tag: 'STEP 02 · 제어 및 화면 확장',
  guideStep2Title: '양방향 제어와 멀티 모니터 확장',
  guideStep2Desc: '터치, 외장 마우스, D-Pad 및 90° 회전 지원. 안드로이드 기기를 확장 모니터 #2, #3, #N으로 사용.',
  guideStep2Badges: ['터치 · 마우스 · D-Pad', '모니터 #2 / #3 / #N', '90° 화면 회전'],
  guideStep3Tag: 'STEP 03 · 하이레스 음악 및 파일',
  guideStep3Title: 'DSD/FLAC 멀티룸 동기화 및 파일 전송',
  guideStep3Desc: '수신 기기에 사전 캐시하여 끊김 없이 동시 재생하며 무제한 초고속 파일 전송을 지원합니다.',
  guideStep3Badges: ['DSD64–512 · FLAC', '100% 사전 캐시', '즉시 파일 전송'],
  guideStep4Tag: 'STEP 04 · 네트워크 결합',
  guideStep4Title: '기기 간 네트워크 대역폭 통합',
  guideStep4Desc: '보조 기기의 Wi-Fi + 5G/LTE 대역폭을 결합해 메인 기기 속도를 극대화합니다 (온라인 WAN 시 자동 해제).',
  guideStep4Badges: ['Wi-Fi + 5G 결합', '메인 기기 가속', 'WAN 자동 해제'],
  controlAndroid: 'Android 제어',
  shareWindows: 'Windows 공유',
  rotateBtn: '회전',
  audioBtn: '오디오',
  startBtn: '시작',
  stopBtn: '중지',
  fullscreenBtn: '전체화면',
  exitBtn: '종료',
  backKey: '뒤로',
  homeKey: '홈',
  recentsKey: '최근 앱',
  shadeKey: '알림창',
  dropFilesHere: '파일을 여기에 놓으세요',
  selectFiles: '파일 선택',
  downloadsBtn: '다운로드',
  transferActivity: '전송 기록',
  meshTitle: '멀티 하드웨어 네트워크 결합 Mesh',
  meshActive: '결합 활성',
  meshPaused: '일시중지',
  projectBtn: '프로젝트',
  projectTitle: '화면 프로젝트 (Project)',
  projectSubtitle: 'Windows Win+P 스타일 (Ctrl+Shift+P)',
  projectPcOnlyTitle: 'PC 화면만',
  projectPcOnlyDesc: '이 PC 화면에만 표시하고 보조 화면 송출을 중지합니다.',
  projectAndroidOnlyTitle: 'Android 화면만',
  projectAndroidOnlyDesc: 'Android 기기에서만 표시하고 PC 미러링을 중지합니다.',
  projectDuplicateTitle: '복제 (Duplicate)',
  projectDuplicateDesc: '두 화면에 동일한 화면을 실시간 미러링합니다.',
  projectExtendTitle: '확장 (Extend)',
  projectExtendDesc: '독립된 확장 모니터 #2, #3, #N으로 작업 공간을 넓힙니다.',
  projectSecondOnlyTitle: '두 번째 화면만',
  projectSecondOnlyDesc: '보조 화면에만 표시하고 메인 화면을 어둡게 유지합니다.',
  projectPositionLabel: '확장 위치:',
  projectPosRight: '오른쪽',
  projectPosLeft: '왼쪽',
  projectPosTop: '위쪽',
  projectPosBottom: '아래쪽',
  wakeBtn: '깨우기',
  wakingBtn: '깨우는 중...',
  connectNowBtn: '바로 연결',
  connectingBtn: '연결 중...',
  deviceStatusConnected: '연결됨',
  deviceStatusReady: '주변 기기',
  deviceStatusSleeping: '절전 / 저장됨',
  nearbyDevicesTitle: '내 기기',
  moreConnectOptions: 'QR · USB · 글로벌 ID',
  advancedSettings: '해상도 및 화질',
  openExtendedWinBtn: '확장 창 열기',
  controlNowBtn: '제어',
};

const DICT: Record<AppLangCode, DuoStrings> = { en: EN, vi: VI, zh: ZH, ja: JA, ko: KO };

export function getStrings(lang: AppLangCode): DuoStrings {
  return DICT[lang] || EN;
}
