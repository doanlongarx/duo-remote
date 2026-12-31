import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { DownloadCloud, Loader2, X } from 'lucide-react';
import { WindowsAudioBridge } from './codecs/audioBridge';
import { alignEven, fitAspectAligned16 } from './codecs/h264Utils';
import { SyncMusicEngine, SyncMusicTelemetry } from './codecs/syncMusicEngine';
import {
  DEFAULT_GAIN_RAMP_MS,
  SpatialDelayDebouncer,
  classifySpeakerPositionRole,
  computeCalibrationHardwareVolumePct,
  computeEnsembleGainAllocation,
  computeSpatialParams,
  computeVerifyFineTrim,
  defaultSpatialAudioConfig,
  ensureSpeakerConfig,
  setSpeakerDistance,
} from './audio/spatialAudioEngine';
import {
  listHostMicrophones,
  runHostMicCalibration,
} from './audio/hostMicCalibrator';
import {
  AcousticRangingReadyMsg,
  AcousticRangingResponseMsg,
  AcousticRangingTdmaReadyMsg,
  AcousticRangingTdmaResMsg,
  handleWindowsAcousticRangingRequest,
  handleWindowsTdmaRangingRequest,
  notifyWindowsTdmaGo,
  runHostPingPongRanging,
} from './audio/hostAcousticRanger';
import { generateLogSineSweep } from './audio/micCalibrationDsp';
import { AggregatedRangingResult } from './audio/acousticRangingDsp';
import {
  SpatialCalibrationUiState,
  SpatialSpeakerDevice,
} from './components/SpatialSpeakerArrangement';
import { RemoteHostClient, RemotePcSession } from './codecs/remotePcClient';
import { PwaScreenStreamer } from './codecs/pwaStreamer';
import { AndroidVideoReceiver, WindowsScreenSender } from './codecs/videoStreamer';
import { BondingPairModal } from './components/BondingPairModal';
import { PeerVolumeMap } from './components/DeviceVolumePanel';
import { DisplayArrangementPanel } from './components/DisplayArrangementPanel';
import { DisplayView } from './components/DisplayView';
import { FilesView } from './components/FilesView';
import { HubView } from './components/HubView';
import { MinimalAudioView } from './components/MinimalAudioView';
import { MusicView } from './components/MusicView';
import { MinimalAccountModal, SuperDeviceView } from './components/SuperDeviceView';
import { buildWindowsSuperDevices, SuperDeviceNode } from './utils/superDeviceEngine';
import { CustomKeyBinding, KvmKeymapGuide } from './components/KvmKeymapGuide';
import { NetworkSpeedModal, speedColorForScore } from './components/NetworkSpeedModal';
import { OnboardingOverlay } from './components/OnboardingOverlay';
import { ProjectDrawer } from './components/ProjectDrawer';
import { SendInstallerModal } from './components/SendInstallerModal';
import {
  DEFAULT_UI_KVM_MOUSE_SETTINGS,
  SettingsModal,
  SettingsTabId,
  ThemeMode,
} from './components/SettingsModal';
import { TitleBar } from './components/TitleBar';
import { UsbConnectModal } from './components/UsbConnectModal';
import {
  AppLangPref,
  getStrings,
  loadSavedLangPref,
  ONBOARDING_STORAGE_KEY,
  resolveEffectiveLang,
  saveLangPref,
} from './i18n';
import {
  AccountSyncSnapshot,
  AdbDevice,
  AudioOutputTarget,
  AudioQualityMode,
  AuthStateSnapshot,
  BondingPairPrompt,
  BondingPairQrSnapshot,
  KvmMouseSettings,
  LiveAudioDirection,
  DiscoveredAndroidDevice,
  DisplayNode,
  DisplaySource,
  DuoLogEntry,
  ExtendedPosition,
  FileTransferItem,
  HostInfo,
  InstallerDownloadProgress,
  InstallerPushOffer,
  InstallerSendProgress,
  MeshSnapshot,
  MusicTrack,
  NavSection,
  NetworkSpeedSnapshot,
  OnlineUpdateInfo,
  PeerInfo,
  ProjectMode,
  SpatialAudioConfig,
  SyncedAccountDevice,
  SyncedAppSettings,
  SyncedSavedPeer,
  UiMode,
  UsbAttachEvent,
  WifiDirectApSnapshot,
  StreamDirection,
  StreamSettings,
  StreamTelemetry,
  VddStatusSnapshot,
  WindowsBatterySnapshot,
} from './types';

const HUB_HTTP = 'http://127.0.0.1:19840';
const HUB_WS = 'ws://127.0.0.1:19840';

function computeTargetResolution(
  settings: StreamSettings,
  direction: StreamDirection,
  host: HostInfo | null,
  peer: PeerInfo | null
): { width: number; height: number } {
  if (settings.mode === 'custom') {
    return {
      width: alignEven(settings.customWidth, 320, 3840),
      height: alignEven(settings.customHeight, 240, 3840),
    };
  }
  const srcW =
    direction === 'win_to_android'
      ? host?.screenWidth || 1920
      : peer?.screenWidth || 1080;
  const srcH =
    direction === 'win_to_android'
      ? host?.screenHeight || 1080
      : peer?.screenHeight || 2400;

  if (settings.mode === 'portrait_720') {
    const pw = Math.min(srcW, srcH);
    const ph = Math.max(srcW, srcH);
    return fitAspectAligned16(pw, ph, 1280);
  }
  if (settings.mode === 'portrait_1080') {
    const pw = Math.min(srcW, srcH);
    const ph = Math.max(srcW, srcH);
    return fitAspectAligned16(pw, ph, 1920);
  }
  if (settings.mode === '4k') {
    return fitAspectAligned16(srcW, srcH, 3840);
  }
  if (settings.mode === 'native' || settings.mode === 'high') {
    return fitAspectAligned16(srcW, srcH, direction === 'win_to_android' ? 3840 : 2560);
  }
  if (settings.mode === '1440p' || settings.mode === '2k') {
    return fitAspectAligned16(srcW, srcH, 2560);
  }
  if (settings.mode === '1080p') {
    return fitAspectAligned16(srcW, srcH, 1920);
  }
  if (settings.mode === '720p' || settings.mode === 'medium') {
    return fitAspectAligned16(srcW, srcH, 1280);
  }
  if (settings.mode === '480p' || settings.mode === 'low') {
    return fitAspectAligned16(srcW, srcH, 854);
  }
  if (settings.mode === '360p') {
    return fitAspectAligned16(srcW, srcH, 640);
  }
  if (direction === 'win_to_android') {
    const peerLong = peer ? Math.max(peer.screenWidth, peer.screenHeight) : 1920;
    const targetLong = Math.min(1920, Math.max(1280, peerLong));
    return fitAspectAligned16(srcW, srcH, targetLong);
  }
  return fitAspectAligned16(srcW, srcH, 1600);
}

export const App: React.FC = () => {
  const [section, setSection] = useState<NavSection>('connect');
  const [authState, setAuthState] = useState<AuthStateSnapshot | null>(null);
  const [accountSync, setAccountSync] = useState<AccountSyncSnapshot | null>(null);
  const applyingRemoteSettingsRef = useRef<boolean>(false);
  const accountSyncSignedInRef = useRef<boolean>(false);
  accountSyncSignedInRef.current = Boolean(accountSync?.signedIn);
  const [savedPeersSyncRev, setSavedPeersSyncRev] = useState<number>(0);
  const [host, setHost] = useState<HostInfo | null>(null);
  const [peer, setPeer] = useState<PeerInfo | null>(null);
  const [peers, setPeers] = useState<PeerInfo[]>([]);
  const [discoveredDevices, setDiscoveredDevices] = useState<DiscoveredAndroidDevice[]>([]);
  const [mesh, setMesh] = useState<MeshSnapshot | null>(null);
  const [updateInfo, setUpdateInfo] = useState<OnlineUpdateInfo | null>(null);
  const [updateBannerMsg, setUpdateBannerMsg] = useState<string>('');
  const [downloadingExe, setDownloadingExe] = useState(false);
  const [downloadExePercent, setDownloadExePercent] = useState(0);
  const [downloadedExePath, setDownloadedExePath] = useState('');
  const [dismissedUpdateVersion, setDismissedUpdateVersion] = useState<string>('');
  const lastAutoUpdateCheckMsRef = useRef<number>(0);

  // Auto-detect OS language & Fleet-Wide Sync + First-Launch Visual Guide
  const [systemLocale, setSystemLocale] = useState<string>(() => navigator.language || 'en-US');
  const [langPref, setLangPref] = useState<AppLangPref>(() => loadSavedLangPref());
  const [syncLangAll, setSyncLangAll] = useState<boolean>(true);
  const [showBatteryOverlay, setShowBatteryOverlay] = useState<boolean>(() => {
    try {
      return localStorage.getItem('duo_show_battery_overlay') !== 'false';
    } catch {
      return true;
    }
  });
  const [showGuide, setShowGuide] = useState<boolean>(false);
  const [guideInitialStep, setGuideInitialStep] = useState<number>(0);
  const [settingsOpen, setSettingsOpen] = useState<boolean>(false);
  const [settingsTab, setSettingsTab] = useState<SettingsTabId>('appearance');
  const [uiMode, setUiMode] = useState<UiMode>(() => {
    try {
      const saved = localStorage.getItem('duo_ui_mode');
      if (saved === 'advanced' || saved === 'minimal') return saved;
    } catch {
      // ignore
    }
    return 'minimal';
  });
  const uiModeRef = useRef<UiMode>(uiMode);
  uiModeRef.current = uiMode;
  const [minimalControlOverlayOpen, setMinimalControlOverlayOpen] = useState<boolean>(false);
  const [minimalArrangeOpen, setMinimalArrangeOpen] = useState<boolean>(false);
  const [minimalAccountModalOpen, setMinimalAccountModalOpen] = useState<boolean>(false);
  const localVolWriteTsRef = useRef<{ win: number; all: number; peers: Record<string, number> }>({
    win: 0,
    all: 0,
    peers: {},
  });

  // Minimalist mode NEVER opens the separate "Màn hình" tab: keep everything inside "Thiết bị".
  useEffect(() => {
    if (uiMode === 'minimal' && section === 'display') {
      setSection('connect');
    }
  }, [uiMode, section]);

  const openDisplayOrMinimalOverlay = useCallback((kind: 'control' | 'project', hint?: string) => {
    if (uiModeRef.current === 'minimal') {
      setSection('connect');
      if (kind === 'control') {
        setMinimalArrangeOpen(false);
        setMinimalControlOverlayOpen(true);
      } else {
        setMinimalControlOverlayOpen(false);
        if (hint) {
          setSuperStatusHint(hint);
          if (superHintTimerRef.current !== null) window.clearTimeout(superHintTimerRef.current);
          superHintTimerRef.current = window.setTimeout(() => setSuperStatusHint(''), 2600);
        }
      }
    } else {
      setSection('display');
    }
  }, []);
  const [superConnectingKey, setSuperConnectingKey] = useState<string | null>(null);
  const [superBulkBusy, setSuperBulkBusy] = useState<boolean>(false);
  const [superStatusHint, setSuperStatusHint] = useState<string>('');
  const [hiddenSuperDeviceIds, setHiddenSuperDeviceIds] = useState<string[]>(() => {
    try {
      const raw = localStorage.getItem('duo_hidden_super_devices');
      const parsed = raw ? JSON.parse(raw) : [];
      return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string') : [];
    } catch {
      return [];
    }
  });
  const lastHubBulkActionRef = useRef<'connect' | 'disconnect' | null>(null);
  const superHintTimerRef = useRef<number | null>(null);
  const pendingSmartControlRef = useRef<{
    matchName: string;
    matchIp: string;
    matchPeerId: string;
    action: 'control' | 'extend';
    expiresAt: number;
  } | null>(null);
  const [themeMode, setThemeMode] = useState<ThemeMode>(() => {
    try {
      const saved = localStorage.getItem('duo_theme_mode');
      if (saved === 'dark' || saved === 'light' || saved === 'system') return saved;
    } catch {
      // ignore
    }
    return 'light';
  });
  const [startupEnabled, setStartupEnabled] = useState<boolean>(false);

  useEffect(() => {
    const apply = () => {
      const effective =
        themeMode === 'system'
          ? window.matchMedia('(prefers-color-scheme: dark)').matches
            ? 'dark'
            : 'light'
          : themeMode;
      document.documentElement.dataset.theme = effective;
    };
    apply();
    try {
      localStorage.setItem('duo_theme_mode', themeMode);
    } catch {
      // ignore
    }
    if (themeMode === 'system') {
      const mq = window.matchMedia('(prefers-color-scheme: dark)');
      mq.addEventListener('change', apply);
      return () => mq.removeEventListener('change', apply);
    }
  }, [themeMode]);

  useEffect(() => {
    try {
      localStorage.setItem('duo_ui_mode', uiMode);
    } catch {
      // ignore
    }
  }, [uiMode]);

  useEffect(() => {
    void window.duo?.getStartupEnabled?.().then((res) => {
      if (res?.ok) setStartupEnabled(Boolean(res.enabled));
    });
  }, []);
  const [networkSpeedOpen, setNetworkSpeedOpen] = useState<boolean>(false);
  const [logoSpeedToast, setLogoSpeedToast] = useState<{
    visible: boolean;
    testing: boolean;
    snapshot: NetworkSpeedSnapshot | null;
  }>({ visible: false, testing: false, snapshot: null });
  const logoSpeedTimerRef = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (logoSpeedTimerRef.current !== null) window.clearTimeout(logoSpeedTimerRef.current);
    };
  }, []);

  const handleLogoSpeedTest = useCallback(async () => {
    if (logoSpeedTimerRef.current !== null) {
      window.clearTimeout(logoSpeedTimerRef.current);
      logoSpeedTimerRef.current = null;
    }
    setLogoSpeedToast({ visible: true, testing: true, snapshot: null });
    try {
      const snap = (await window.duo?.runNetworkSpeedTest?.()) as NetworkSpeedSnapshot | undefined;
      if (snap) {
        setNetworkSpeed(snap);
        setLogoSpeedToast({ visible: true, testing: false, snapshot: snap });
      } else {
        setLogoSpeedToast((prev) => ({ ...prev, visible: true, testing: false }));
      }
    } catch {
      setLogoSpeedToast((prev) => ({ ...prev, visible: true, testing: false }));
    }
    logoSpeedTimerRef.current = window.setTimeout(() => {
      setLogoSpeedToast((prev) => ({ ...prev, visible: false }));
    }, 2000);
  }, []);
  const [networkSpeed, setNetworkSpeed] = useState<NetworkSpeedSnapshot>({
    downloadMbps: 0,
    uploadMbps: 0,
    pingMs: 0,
    jitterMs: 0,
    packetLossPct: 0,
    rssiDbm: null,
    snrDb: null,
    linkType: 'Đang kiểm tra...',
    score: 0.5,
    ratingTier: 2,
    ratingLabel: 'Đang đo...',
    testing: true,
    testedAtMs: 0,
  });
  const [hostBattery, setHostBattery] = useState<WindowsBatterySnapshot>({
    percent: 100,
    charging: true,
    hasBattery: false,
  });
  const [showKeymapAutoToast, setShowKeymapAutoToast] = useState<boolean>(false);
  const [customKeys, setCustomKeys] = useState<Record<string, CustomKeyBinding>>({});
  const [learningSlot, setLearningSlot] = useState<string>('');

  const effectiveLang = resolveEffectiveLang(langPref, systemLocale);
  const t = getStrings(effectiveLang);
  const syncLangAllRef = useRef(syncLangAll);
  syncLangAllRef.current = syncLangAll;

  const [qrDataUrl, setQrDataUrl] = useState('');
  const [displays, setDisplays] = useState<DisplaySource[]>([]);
  const [selectedDisplayId, setSelectedDisplayId] = useState('');
  const [adbDevices, setAdbDevices] = useState<AdbDevice[]>([]);
  const [rttMs, setRttMs] = useState(0);

  const [direction, setDirection] = useState<StreamDirection>('android_to_win');
  const [controlledPeerIds, setControlledPeerIds] = useState<string[]>([]);
  const controlledPeerIdsRef = useRef<string[]>([]);
  controlledPeerIdsRef.current = controlledPeerIds;
  const [projectMode, setProjectMode] = useState<ProjectMode>('source_only');
  const [projectDirection, setProjectDirection] = useState<StreamDirection>('win_to_android');
  const [projectPosition, setProjectPosition] = useState<ExtendedPosition>('right');
  const [projectDrawerOpen, setProjectDrawerOpen] = useState<boolean>(false);
  const [vddStatus, setVddStatus] = useState<VddStatusSnapshot | null>(null);
  const [displayNodes, setDisplayNodes] = useState<DisplayNode[]>([]);
  const [kvmFocusedDeviceId, setKvmFocusedDeviceId] = useState<string>('');
  const [pendingSecondOnlyConfirm, setPendingSecondOnlyConfirm] = useState<{
    peerId: string;
    peerName: string;
    direction: StreamDirection;
    peerFrameReady: boolean;
  } | null>(null);
  const [installingVdd, setInstallingVdd] = useState<boolean>(false);
  const [vddAlert, setVddAlert] = useState<string>('');
  const [incomingInstallerOffer, setIncomingInstallerOffer] = useState<InstallerPushOffer | null>(null);
  const [installerProgress, setInstallerProgress] = useState<InstallerDownloadProgress | null>(null);
  const [installerToast, setInstallerToast] = useState<string>('');
  const [showSendInstallerModal, setShowSendInstallerModal] = useState<boolean>(false);
  const [installerSendProgress, setInstallerSendProgress] = useState<InstallerSendProgress | null>(null);
  const [usbAttachEvent, setUsbAttachEvent] = useState<UsbAttachEvent | null>(null);
  const [usbModeChooserPeer, setUsbModeChooserPeer] = useState<PeerInfo | null>(null);
  const [softApState, setSoftApState] = useState<WifiDirectApSnapshot | null>(null);
  const [hasExternalNetwork, setHasExternalNetwork] = useState<boolean>(true);
  const [hotspotSyncPromptOpen, setHotspotSyncPromptOpen] = useState<boolean>(false);
  const [screenOffOverlay, setScreenOffOverlay] = useState<boolean>(false);
  const [hotspotSyncBusy, setHotspotSyncBusy] = useState<boolean>(false);
  const hotspotPromptDismissedRef = useRef<boolean>(false);
  const [allSyncing, setAllSyncing] = useState<boolean>(false);
  const [allSyncStatus, setAllSyncStatus] = useState<string>('');
  const allSyncTimerRef = useRef<number | null>(null);
  const handleAllSyncMusicRef = useRef<() => Promise<void>>(async () => {});
  const [loadingDevices, setLoadingDevices] = useState<Record<string, string>>({});
  const loadingTimersRef = useRef<Map<string, number>>(new Map());
  const [secondaryModeLoading, setSecondaryModeLoading] = useState<{
    displaySlot: number;
    deviceName: string;
    mode: string;
    modeLabel: string;
    hostName: string;
    startedAtMs: number;
    fadingOut?: boolean;
  } | null>(null);
  const secondaryLoadingTimerRef = useRef<number | null>(null);
  const secondaryFadeTimerRef = useRef<number | null>(null);
  const introVideoRef = useRef<HTMLVideoElement | null>(null);
  const introDecoderWarmedRef = useRef(false);
  const secondaryModeLoadingActiveRef = useRef(false);
  secondaryModeLoadingActiveRef.current = Boolean(secondaryModeLoading);
  const [introBlobUrl, setIntroBlobUrl] = useState<string>('');

  // Pre-fetch & pre-decode DUO Intro MP4 into RAM on app startup so the VERY FIRST Intro playback has 0ms cold-start lag!
  useEffect(() => {
    let revokedUrl = '';
    let cancelled = false;
    const timer = window.setTimeout(() => {
      void fetch('./duo-intro.mp4')
        .then((res) => (res.ok ? res.blob() : null))
        .then((blob) => {
          if (cancelled || !blob) return;
          revokedUrl = URL.createObjectURL(blob);
          setIntroBlobUrl(revokedUrl);
        })
        .catch(() => {
          if (!cancelled) setIntroBlobUrl('./duo-intro.mp4');
        });
    }, 650);
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
      if (revokedUrl) URL.revokeObjectURL(revokedUrl);
    };
  }, []);

  // Warm the hardware DXVA/D3D11 video decoder pipeline silently on frame 0 once metadata/data is ready
  const handleIntroPrewarmLoaded = useCallback(() => {
    const vid = introVideoRef.current;
    if (!vid || introDecoderWarmedRef.current || secondaryModeLoadingActiveRef.current) return;
    introDecoderWarmedRef.current = true;
    try {
      vid.muted = true;
      vid.currentTime = 0;
      const p = vid.play();
      if (p && typeof p.then === 'function') {
        p.then(() => {
          if (!secondaryModeLoadingActiveRef.current) {
            vid.pause();
            vid.currentTime = 0;
          }
        }).catch(() => {});
      }
    } catch {
      // ignore
    }
  }, []);

  // Trigger instant replay on the persistent pre-warmed <video> element whenever secondaryModeLoading starts
  useEffect(() => {
    const vid = introVideoRef.current;
    if (!vid) return;
    if (secondaryModeLoading && !secondaryModeLoading.fadingOut) {
      try {
        vid.currentTime = 0;
        vid.muted = false;
        const p = vid.play();
        if (p && typeof p.catch === 'function') {
          p.catch(() => {
            vid.muted = true;
            void vid.play().catch(() => {});
          });
        }
      } catch {
        // ignore
      }
    } else if (!secondaryModeLoading) {
      try {
        vid.pause();
        vid.currentTime = 0;
      } catch {
        // ignore
      }
    }
  }, [secondaryModeLoading?.startedAtMs, Boolean(secondaryModeLoading)]);

  const triggerSecondaryIntroOverlay = useCallback(
    (payload: { displaySlot: number; deviceName: string; mode: string; modeLabel: string; hostName: string }) => {
      const now = Date.now();
      setSecondaryModeLoading((prev) => {
        if (prev && !prev.fadingOut && now - prev.startedAtMs < 1600) {
          return { ...prev, ...payload };
        }
        if (secondaryLoadingTimerRef.current) window.clearTimeout(secondaryLoadingTimerRef.current);
        if (secondaryFadeTimerRef.current) window.clearTimeout(secondaryFadeTimerRef.current);
        secondaryLoadingTimerRef.current = window.setTimeout(() => {
          setSecondaryModeLoading((cur) => (cur && cur.startedAtMs === now ? { ...cur, fadingOut: true } : cur));
          secondaryFadeTimerRef.current = window.setTimeout(() => {
            setSecondaryModeLoading((cur) => (cur && cur.startedAtMs === now ? null : cur));
          }, 2050);
        }, 3000);
        return { ...payload, startedAtMs: now, fadingOut: false };
      });
    },
    []
  );

  const dismissSecondaryIntroOverlay = useCallback((immediate = false) => {
    if (immediate) {
      if (secondaryLoadingTimerRef.current) window.clearTimeout(secondaryLoadingTimerRef.current);
      if (secondaryFadeTimerRef.current) window.clearTimeout(secondaryFadeTimerRef.current);
      setSecondaryModeLoading(null);
      return;
    }
    setSecondaryModeLoading((cur) => {
      if (!cur || cur.fadingOut) return cur;
      const elapsed = Math.max(0, Date.now() - cur.startedAtMs);
      const waitBeforeFade = Math.max(0, 3000 - elapsed);
      const originTs = cur.startedAtMs;
      if (secondaryLoadingTimerRef.current) window.clearTimeout(secondaryLoadingTimerRef.current);
      if (secondaryFadeTimerRef.current) window.clearTimeout(secondaryFadeTimerRef.current);
      secondaryLoadingTimerRef.current = window.setTimeout(() => {
        setSecondaryModeLoading((latest) => (latest && latest.startedAtMs === originTs ? { ...latest, fadingOut: true } : latest));
        secondaryFadeTimerRef.current = window.setTimeout(() => {
          setSecondaryModeLoading((latest) => (latest && latest.startedAtMs === originTs ? null : latest));
        }, 2050);
      }, waitBeforeFade);
      return cur;
    });
  }, []);
  const [kvmMouseSettings, setKvmMouseSettings] = useState<KvmMouseSettings>(() => {
    try {
      const raw = localStorage.getItem('duo_kvm_mouse_settings');
      if (raw) {
        const parsed = JSON.parse(raw) as Partial<KvmMouseSettings>;
        return {
          pointerSpeed: Number.isFinite(Number(parsed.pointerSpeed))
            ? Math.max(0.3, Math.min(3.0, Math.round(Number(parsed.pointerSpeed) * 10) / 10))
            : 1.0,
          scrollSpeed: Number.isFinite(Number(parsed.scrollSpeed))
            ? Math.max(0.3, Math.min(3.0, Math.round(Number(parsed.scrollSpeed) * 10) / 10))
            : 1.0,
          bindings: Array.isArray(parsed.bindings) && parsed.bindings.length > 0
            ? parsed.bindings
            : DEFAULT_UI_KVM_MOUSE_SETTINGS.bindings.map((b) => ({ ...b })),
        };
      }
      const legacySpeed = parseFloat(localStorage.getItem('duo_kvm_mouse_speed') || '1.0');
      return {
        ...DEFAULT_UI_KVM_MOUSE_SETTINGS,
        pointerSpeed: Number.isFinite(legacySpeed) ? Math.max(0.3, Math.min(3.0, Math.round(legacySpeed * 10) / 10)) : 1.0,
        bindings: DEFAULT_UI_KVM_MOUSE_SETTINGS.bindings.map((b) => ({ ...b })),
      };
    } catch {
      return { ...DEFAULT_UI_KVM_MOUSE_SETTINGS, bindings: DEFAULT_UI_KVM_MOUSE_SETTINGS.bindings.map((b) => ({ ...b })) };
    }
  });

  const formatProjectModeLabel = useCallback((mode: string): string => {
    switch (mode) {
      case 'extend':
        return 'Mở rộng (Extend)';
      case 'duplicate':
        return 'Nhân đôi (Duplicate)';
      case 'second_only':
        return 'Chỉ màn hình phụ';
      case 'kvm':
        return 'Chuột chung (KVM)';
      case 'control':
      case 'device_control':
        return 'Điều khiển thiết bị';
      default:
        return 'Đang kết nối...';
    }
  }, []);

  useEffect(() => {
    void window.duo?.getKvmMouseSettings?.().then((saved) => {
      if (saved && typeof saved.pointerSpeed === 'number') {
        setKvmMouseSettings(saved);
      }
    });
  }, []);

  useEffect(() => {
    void window.duo?.saveKvmMouseSettings?.(kvmMouseSettings);
    try {
      localStorage.setItem('duo_kvm_mouse_settings', JSON.stringify(kvmMouseSettings));
      localStorage.setItem('duo_kvm_mouse_speed', kvmMouseSettings.pointerSpeed.toFixed(1));
    } catch {
      // ignore
    }
    if (remotePcClientRef.current?.getSession()?.connected) {
      remotePcClientRef.current.send({
        type: 'kvm_mouse_settings',
        pointerSpeed: kvmMouseSettings.pointerSpeed,
        scrollSpeed: kvmMouseSettings.scrollSpeed,
        bindings: kvmMouseSettings.bindings,
      });
    }
  }, [kvmMouseSettings]);

  useEffect(() => {
    if (!installerSendProgress) return;
    if (!installerSendProgress.active && (installerSendProgress.completed || installerSendProgress.percent >= 100)) {
      const timer = window.setTimeout(() => {
        setInstallerSendProgress((cur) =>
          cur && !cur.active && (cur.completed || cur.percent >= 100) ? null : cur
        );
      }, 1300);
      return () => window.clearTimeout(timer);
    }
  }, [installerSendProgress]);
  const [remotePcSession, setRemotePcSession] = useState<RemotePcSession | null>(null);
  const [settings, setSettings] = useState<StreamSettings>({
    mode: 'auto',
    customWidth: 1280,
    customHeight: 720,
    fps: 60,
    bitrateMbps: 10,
    includeAudio: true,
  });
  const [telemetry, setTelemetry] = useState<StreamTelemetry>({
    active: false,
    direction: null,
    width: 0,
    height: 0,
    fps: 0,
    bitrateMbps: 0,
    rttMs: 0,
    encoderLabel: 'HW H.264',
  });

  const [transfers, setTransfers] = useState<FileTransferItem[]>([]);
  const [windowsTracks, setWindowsTracks] = useState<MusicTrack[]>([]);
  const [androidTracks, setAndroidTracks] = useState<MusicTrack[]>([]);
  const [spatialConfig, setSpatialConfig] = useState<SpatialAudioConfig>(() => defaultSpatialAudioConfig());
  const spatialConfigRef = useRef<SpatialAudioConfig>(spatialConfig);
  spatialConfigRef.current = spatialConfig;
  const hostDeviceIdRef = useRef<string>('');
  hostDeviceIdRef.current = host?.deviceId || '';
  const spatialDelayDebouncerRef = useRef<SpatialDelayDebouncer | null>(null);
  const spatialCalRunningRef = useRef(false);
  const rangingReadyWaitersRef = useRef<Map<string, (msg: AcousticRangingReadyMsg) => void>>(new Map());
  const rangingResWaitersRef = useRef<Map<string, (msg: AcousticRangingResponseMsg) => void>>(new Map());
  const rangingTdmaReadyWaitersRef = useRef<Map<string, (msg: AcousticRangingTdmaReadyMsg) => void>>(new Map());
  const rangingTdmaResWaitersRef = useRef<Map<string, (msg: AcousticRangingTdmaResMsg) => void>>(new Map());
  const [spatialCalState, setSpatialCalState] = useState<SpatialCalibrationUiState>({
    running: false,
    mode: null,
    progressText: '',
    errorText: '',
    mics: [],
    summaryRows: [],
  });
  if (!spatialDelayDebouncerRef.current) {
    spatialDelayDebouncerRef.current = new SpatialDelayDebouncer(220);
  }

  const [currentTrack, setCurrentTrack] = useState<MusicTrack | null>(null);
  const [isPlaying, setIsPlaying] = useState(false);
  const [positionSec, setPositionSec] = useState(0);
  const [durationSec, setDurationSec] = useState(0);
  const [volume, setVolume] = useState(0.85);
  const [sourceWinVolume, setSourceWinVolume] = useState(80);
  const [sourceWinMuted, setSourceWinMuted] = useState(false);
  const [peerVolumes, setPeerVolumes] = useState<PeerVolumeMap>({});
  const [syncAllVolumes, setSyncAllVolumes] = useState(false);
  const [fileReceivedToast, setFileReceivedToast] = useState<string | null>(null);
  const [bondingPairPrompt, setBondingPairPrompt] = useState<BondingPairPrompt | null>(null);
  const [bondingPairQr, setBondingPairQr] = useState<BondingPairQrSnapshot | null>(null);
  const [musicSyncTelemetry, setMusicSyncTelemetry] = useState<SyncMusicTelemetry | null>(null);
  const fileToastTimerRef = useRef<number | null>(null);
  const syncPlaybackOriginRef = useRef<{ trackId: string; startPosMs: number; startServerMs: number } | null>(null);

  const showFileReceivedToast = useCallback((fileName: string) => {
    const clean = fileName || 'file';
    setFileReceivedToast(`Đã nhận file "${clean}" thành công`);
    if (fileToastTimerRef.current !== null) clearTimeout(fileToastTimerRef.current);
    fileToastTimerRef.current = window.setTimeout(() => {
      setFileReceivedToast(null);
      fileToastTimerRef.current = null;
    }, 2000);
  }, []);
  const [logs, setLogs] = useState<DuoLogEntry[]>([]);

  useEffect(() => {
    const activeSecondary =
      (kvmFocusedDeviceId && kvmFocusedDeviceId !== 'windows-host') ||
      (projectMode !== 'source_only' && peers.some((p) => p.os === 'android' && p.connected));
    if (!activeSecondary) return;
    try {
      if (localStorage.getItem('duo_secondary_keymap_seen') === '1') return;
      localStorage.setItem('duo_secondary_keymap_seen', '1');
    } catch {
      // ignore
    }
    setShowKeymapAutoToast(true);
  }, [kvmFocusedDeviceId, projectMode, peers]);

  useEffect(() => {
    if (!showKeymapAutoToast) return;
    const timer = window.setTimeout(() => setShowKeymapAutoToast(false), 3000);
    return () => window.clearTimeout(timer);
  }, [showKeymapAutoToast]);
  const [outputTarget, setOutputTarget] = useState<AudioOutputTarget>('both');
  const [qualityMode, setQualityMode] = useState<AudioQualityMode>('bit_perfect');
  const [liveBridgeDirection, setLiveBridgeDirection] = useState<LiveAudioDirection>('off');
  const liveBridgeDirectionRef = useRef<LiveAudioDirection>('off');
  const liveCaptureOpGenRef = useRef(0);
  const liveWinCaptureActiveRef = useRef(false);
  const [audioLevel, setAudioLevel] = useState(0);

  const controlWsRef = useRef<WebSocket | null>(null);
  const videoWsRef = useRef<WebSocket | null>(null);
  const audioWsRef = useRef<WebSocket | null>(null);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const audioElRef = useRef<HTMLAudioElement | null>(null);

  const screenSenderRef = useRef<WindowsScreenSender | null>(null);
  const pwaStreamerRef = useRef<PwaScreenStreamer | null>(null);
  const extendedSendersRef = useRef<Map<string, { sender: WindowsScreenSender; ws: WebSocket }>>(new Map());
  const captureQueueLockRef = useRef<Promise<void>>(Promise.resolve());
  const videoReceiverRef = useRef<AndroidVideoReceiver | null>(null);
  const audioBridgeRef = useRef<WindowsAudioBridge | null>(null);
  const syncMusicEngineRef = useRef<SyncMusicEngine | null>(null);
  const remotePcClientRef = useRef<RemoteHostClient | null>(null);
  const remoteClientSenderRef = useRef<WindowsScreenSender | null>(null);
  const pendingProjectRef = useRef<{ mode: ProjectMode; dir: StreamDirection; pos: ExtendedPosition } | null>(null);
  const autoPromptedVddRef = useRef(false);
  const lastWinStartTsRef = useRef(0);
  const lastAndStartTsRef = useRef(0);
  const winStreamGenRef = useRef(0);

  const hostRef = useRef(host);
  const peerRef = useRef(peer);
  const peersRef = useRef(peers);
  const directionRef = useRef(direction);
  const settingsRef = useRef(settings);
  const telemetryRef = useRef(telemetry);
  const outputTargetRef = useRef(outputTarget);
  const currentTrackRef = useRef(currentTrack);
  const isPlayingRef = useRef(isPlaying);
  const windowsTracksRef = useRef(windowsTracks);
  const androidTracksRef = useRef(androidTracks);
  const playTrackRef = useRef<(track: MusicTrack, targetOverride?: AudioOutputTarget) => Promise<void>>(async () => {});
  const skipTrackRef = useRef<(delta: number) => void>(() => {});
  const togglePlayRef = useRef<() => void>(() => {});
  const handleSeekRef = useRef<(sec: number) => void>(() => {});
  const projectDirectionRef = useRef(projectDirection);
  const projectPositionRef = useRef(projectPosition);
  const applyProjectModeRef = useRef<
    (mode: ProjectMode, dir?: StreamDirection, targetPeer?: PeerInfo | null, pos?: ExtendedPosition) => Promise<void>
  >(async () => {});
  hostRef.current = host;
  peerRef.current = peer;
  peersRef.current = peers;
  directionRef.current = direction;
  settingsRef.current = settings;
  telemetryRef.current = telemetry;
  outputTargetRef.current = outputTarget;
  currentTrackRef.current = currentTrack;
  isPlayingRef.current = isPlaying;
  windowsTracksRef.current = windowsTracks;
  androidTracksRef.current = androidTracks;
  projectDirectionRef.current = projectDirection;
  projectPositionRef.current = projectPosition;

  const sendControl = useCallback((msg: Record<string, unknown>) => {
    const ws = controlWsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(msg));
    }
  }, []);

  const markDeviceLoading = useCallback(
    (peerId: string, mode: string, targetPeer?: PeerInfo | null) => {
      if (!peerId) return;
      const label = formatProjectModeLabel(mode);
      setLoadingDevices((prev) => ({ ...prev, [peerId]: label }));
      const prevTimer = loadingTimersRef.current.get(peerId);
      if (prevTimer) window.clearTimeout(prevTimer);
      const tId = window.setTimeout(() => {
        loadingTimersRef.current.delete(peerId);
        setLoadingDevices((prev) => {
          if (!prev[peerId]) return prev;
          const next = { ...prev };
          delete next[peerId];
          return next;
        });
      }, 12000);
      loadingTimersRef.current.set(peerId, tId);
      const pObj = targetPeer || peersRef.current.find((x) => x.peerId === peerId);
      sendControl({
        type: 'mode_loading',
        active: true,
        targetPeerId: peerId,
        mode,
        modeLabel: label,
        displaySlot: pObj?.displaySlot || 2,
        deviceName: pObj?.deviceName || peerId,
        hostName: hostRef.current?.deviceName || 'Windows PC',
      });
    },
    [formatProjectModeLabel, sendControl]
  );

  const clearDeviceLoading = useCallback(
    (peerId: string, notifyPeer = false) => {
      if (!peerId) return;
      const prevTimer = loadingTimersRef.current.get(peerId);
      if (prevTimer) {
        window.clearTimeout(prevTimer);
        loadingTimersRef.current.delete(peerId);
      }
      setLoadingDevices((prev) => {
        if (!prev[peerId]) return prev;
        const next = { ...prev };
        delete next[peerId];
        return next;
      });
      if (notifyPeer) {
        sendControl({ type: 'mode_loading', active: false, targetPeerId: peerId });
      }
    },
    [sendControl]
  );

  const winTxDropUntilKeyRef = useRef(false);

  const sendVideoBinary = useCallback((buf: ArrayBuffer) => {
    const ws = videoWsRef.current;
    if (!ws || ws.readyState !== WebSocket.OPEN) return;
    const view = new Uint8Array(buf);
    const isCritical = view.byteLength > 5 && (view[4] & 0x03) !== 0;
    if (isCritical) {
      winTxDropUntilKeyRef.current = false;
    } else if (winTxDropUntilKeyRef.current) {
      return;
    }
    if (!isCritical && ws.bufferedAmount > 393_216) {
      winTxDropUntilKeyRef.current = true;
      screenSenderRef.current?.notifyBackpressureDrop();
      screenSenderRef.current?.requestKeyframe();
      return;
    }
    ws.send(buf);
  }, []);

  const sendAudioBinary = useCallback((buf: ArrayBuffer) => {
    const ws = audioWsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(buf);
    }
  }, []);

  const startWindowsToAndroid = useCallback(
    async (overrideSettings?: StreamSettings) => {
      const now = performance.now();
      if (!overrideSettings && telemetryRef.current.active && telemetryRef.current.direction === 'win_to_android' && now - lastWinStartTsRef.current < 800) {
        screenSenderRef.current?.requestKeyframe();
        return;
      }
      lastWinStartTsRef.current = now;
      const gen = ++winStreamGenRef.current;
      // Lock directionRef to 'win_to_android' BEFORE awaiting getDisplayMedia so Android-initiated stream_start isn't aborted!
      directionRef.current = 'win_to_android';
      setDirection('win_to_android');
      const cfg = overrideSettings || settingsRef.current;
      const dim = computeTargetResolution(cfg, 'win_to_android', hostRef.current, peerRef.current);

      videoReceiverRef.current?.reset();
      // Never allow a leaked secondary-role remoteClientSenderRef to capture screen:0:0 concurrently!
      remoteClientSenderRef.current?.stop();
      remoteClientSenderRef.current = null;
      winTxDropUntilKeyRef.current = false;
      if (!screenSenderRef.current) screenSenderRef.current = new WindowsScreenSender();
      if (!audioBridgeRef.current) audioBridgeRef.current = new WindowsAudioBridge();

      try {
        await screenSenderRef.current.start(
          {
            width: dim.width,
            height: dim.height,
            fps: cfg.fps,
            bitrateMbps: cfg.bitrateMbps,
            includeAudio: cfg.includeAudio,
            minFps: peerRef.current ? (displayNodes.find((n) => n.deviceId === peerRef.current?.peerId)?.minFps ?? 0) : 0,
          },
          sendVideoBinary,
          (stats) => {
            if (winStreamGenRef.current !== gen || directionRef.current !== 'win_to_android') return;
            setTelemetry((prev) => ({
              ...prev,
              active: true,
              direction: 'win_to_android',
              width: stats.width,
              height: stats.height,
              fps: stats.fps,
              bitrateMbps: stats.bitrateMbps,
              encoderLabel: stats.encoderLabel,
            }));
          },
          (audioTrack) => {
            if (winStreamGenRef.current !== gen || directionRef.current !== 'win_to_android') return;
            if (cfg.includeAudio) {
              void (async () => {
                const nat = await window.duo?.startNativeAudioCapture?.().catch(() => ({ ok: false }));
                if (!nat?.ok && audioTrack && audioBridgeRef.current) {
                  await audioBridgeRef.current.startCapture(sendAudioBinary, setAudioLevel, audioTrack);
                }
              })();
              sendControl({
                type: 'audio_bridge_start',
                direction: 'win_to_android',
                sampleRate: 48000,
                channels: 2,
                broadcast: true,
              });
            }
          }
        );

        if (winStreamGenRef.current !== gen || directionRef.current !== 'win_to_android') {
          screenSenderRef.current?.stop();
          return;
        }

        directionRef.current = 'win_to_android';
        setDirection('win_to_android');
        setTelemetry((prev) => ({
          ...prev,
          active: true,
          direction: 'win_to_android',
          width: dim.width,
          height: dim.height,
        }));
        sendControl({
          type: 'stream_status',
          active: true,
          direction: 'win_to_android',
          width: dim.width,
          height: dim.height,
          fps: cfg.fps,
          bitrateMbps: cfg.bitrateMbps,
          broadcast: true,
        });
      } catch (err) {
        console.error('[DUO] Failed to start Windows screen capture:', err);
        void window.duo?.addLog?.(
          'error',
          'video',
          `Failed to start Windows screen capture: ${err instanceof Error ? err.message : String(err)}`
        );
      }
    },
    [sendAudioBinary, sendControl, sendVideoBinary]
  );

  const startMultiAndroidToWindows = useCallback(
    (peerIds: string[], overrideSettings?: StreamSettings) => {
      const available = peersRef.current.filter((p) => p.os === 'android');
      const uniqueIds = Array.from(
        new Set(peerIds.filter((id) => available.some((p) => p.peerId === id)))
      );
      const targets =
        uniqueIds.length > 0
          ? uniqueIds
          : peerRef.current
            ? [peerRef.current.peerId]
            : [];
      if (targets.length === 0) return;

      lastAndStartTsRef.current = performance.now();
      winStreamGenRef.current++;
      const cfg = overrideSettings || settingsRef.current;
      screenSenderRef.current?.stop();
      for (const id of targets) {
        stopExtendedSender(id);
        markDeviceLoading(id, 'control');
      }
      videoReceiverRef.current?.reset();

      directionRef.current = 'android_to_win';
      setDirection('android_to_win');
      setControlledPeerIds(targets);

      if (targets.length === 1 && window.duo?.setActivePeer) {
        void window.duo.setActivePeer(targets[0]);
      }

      const usbTargetCount = targets.filter((id) => peersRef.current.find((p) => p.peerId === id)?.transport === 'usb').length;
      const allUsb = usbTargetCount === targets.length;
      // Smart multi-screen bitrate scaling: USB/Type-C gets full high-bitrate wire speed; Wi-Fi avoids airtime saturation!
      const perScreenBitrateMbps = allUsb
        ? targets.length <= 1
          ? Math.max(cfg.bitrateMbps, cfg.mode === 'auto' ? 16 : cfg.bitrateMbps)
          : Math.min(Math.max(cfg.bitrateMbps, 10), 12)
        : targets.length <= 1
          ? Math.min(cfg.bitrateMbps, cfg.mode === 'auto' ? 8 : cfg.bitrateMbps)
          : targets.length === 2
            ? Math.min(cfg.bitrateMbps, 5)
            : Math.min(cfg.bitrateMbps, 3.5);

      const firstPeer = peersRef.current.find((p) => p.peerId === targets[0]) || peerRef.current;
      const firstDim = computeTargetResolution(cfg, 'android_to_win', hostRef.current, firstPeer);
      setTelemetry((prev) => ({
        ...prev,
        active: true,
        direction: 'android_to_win',
        width: firstDim.width,
        height: firstDim.height,
        fps: cfg.fps,
        bitrateMbps: perScreenBitrateMbps,
        encoderLabel: 'HW H.264 Decode',
      }));

      for (const id of targets) {
        const targetPeer = peersRef.current.find((p) => p.peerId === id) || firstPeer;
        const dim = computeTargetResolution(cfg, 'android_to_win', hostRef.current, targetPeer);
        sendControl({
          type: 'stream_start',
          direction: 'android_to_win',
          targetPeerId: id,
          mode: cfg.mode,
          width: dim.width,
          height: dim.height,
          fps: cfg.fps,
          bitrateMbps: perScreenBitrateMbps,
          includeAudio: cfg.includeAudio,
          viewerWidth: window.innerWidth,
          viewerHeight: window.innerHeight,
        });
      }
    },
    [sendControl]
  );

  const startAndroidToWindows = useCallback(
    (overrideSettings?: StreamSettings) => {
      const now = performance.now();
      if (!overrideSettings && telemetryRef.current.active && telemetryRef.current.direction === 'android_to_win' && now - lastAndStartTsRef.current < 800) {
        return;
      }
      const existing = controlledPeerIdsRef.current;
      if (existing.length > 0) {
        startMultiAndroidToWindows(existing, overrideSettings);
      } else if (peerRef.current) {
        startMultiAndroidToWindows([peerRef.current.peerId], overrideSettings);
      }
    },
    [startMultiAndroidToWindows]
  );

  const stopExtendedSender = useCallback((peerId: string) => {
    const entry = extendedSendersRef.current.get(peerId);
    if (entry) {
      entry.sender.stop();
      try { entry.ws.close(); } catch { /* ignore */ }
      extendedSendersRef.current.delete(peerId);
    }
  }, []);

  const stopAllExtendedSenders = useCallback(() => {
    for (const id of Array.from(extendedSendersRef.current.keys())) {
      stopExtendedSender(id);
    }
  }, [stopExtendedSender]);

  const stopStream = useCallback(
    (notifyPeer = true, exitSecondary = false) => {
      winStreamGenRef.current++;
      screenSenderRef.current?.stop();
      stopAllExtendedSenders();
      videoReceiverRef.current?.reset();
      void window.duo?.disablePrimaryBlank();
      if (liveBridgeDirection === 'off') {
        void window.duo?.stopNativeAudioCapture?.();
        audioBridgeRef.current?.stopCapture();
        audioBridgeRef.current?.stopPlayback();
      }
      setControlledPeerIds([]);
      setProjectMode('source_only');
      setTelemetry((prev) => ({ ...prev, active: false, direction: null, fps: 0, bitrateMbps: 0 }));
      if (document.fullscreenElement) {
        void document.exitFullscreen().catch(() => undefined);
      }
      if (notifyPeer) {
        sendControl({ type: 'set_android_screen_blank', blank: false, broadcast: true });
        sendControl({
          type: 'stream_stop',
          broadcast: true,
          exitSecondaryApp: exitSecondary,
        });
      }
    },
    [liveBridgeDirection, sendControl, stopAllExtendedSenders]
  );

  const closeSingleAndroidScreen = useCallback(
    (peerId: string) => {
      sendControl({ type: 'stream_stop', targetPeerId: peerId, exitSecondaryApp: true });
      setControlledPeerIds((prev) => {
        const next = prev.filter((id) => id !== peerId);
        if (next.length === 0) {
          setTelemetry((tPrev) => ({ ...tPrev, active: false, direction: null, fps: 0, bitrateMbps: 0 }));
          if (document.fullscreenElement) {
            void document.exitFullscreen().catch(() => undefined);
          }
        }
        return next;
      });
    },
    [sendControl]
  );

  const handleStartStream = useCallback(
    (dir?: StreamDirection) => {
      const targetDir = dir || direction;
      if (targetDir === 'win_to_android') void startWindowsToAndroid();
      else startAndroidToWindows();
    },
    [direction, startAndroidToWindows, startWindowsToAndroid]
  );

  const handleUpdateSettings = useCallback(
    (next: StreamSettings, applyLive = false) => {
      setSettings(next);
      settingsRef.current = next;
      if (!applyLive || !telemetryRef.current.active) return;

      if (telemetryRef.current.direction === 'win_to_android') {
        void startWindowsToAndroid(next);
      } else if (telemetryRef.current.direction === 'android_to_win') {
        const targets =
          controlledPeerIdsRef.current.length > 0
            ? controlledPeerIdsRef.current
            : peerRef.current
              ? [peerRef.current.peerId]
              : [];
        for (const id of targets) {
          const targetPeer = peersRef.current.find((p) => p.peerId === id) || peerRef.current;
          const dim = computeTargetResolution(next, 'android_to_win', hostRef.current, targetPeer);
          sendControl({
            type: 'stream_config',
            targetPeerId: id,
            mode: next.mode,
            width: dim.width,
            height: dim.height,
            fps: next.fps,
            bitrateMbps: next.bitrateMbps,
          });
        }
      }
    },
    [sendControl, startWindowsToAndroid]
  );

  const refreshAuthState = useCallback(async () => {
    if (!window.duo) return;
    const [aState, qr, mState] = await Promise.all([
      window.duo.getAuthState(),
      window.duo.getPairingQr(),
      window.duo.getMeshState(),
    ]);
    setAuthState(aState);
    setQrDataUrl(qr.dataUrl);
    if (mState) setMesh(mState);
  }, []);

  const refreshAdb = useCallback(async () => {
    if (!window.duo) return;
    const list = await window.duo.listAdbDevices();
    setAdbDevices(list);
  }, []);

  const handleChangeLang = useCallback(
    (nextPref: AppLangPref) => {
      setLangPref(nextPref);
      saveLangPref(nextPref);
      if (syncLangAllRef.current) {
        sendControl({ type: 'set_language', lang: nextPref, broadcast: true });
        remotePcClientRef.current?.syncLanguage(nextPref);
      }
    },
    [sendControl]
  );

  const refreshVddStatus = useCallback(async () => {
    if (!window.duo?.getVddStatus) return;
    const [st, disp, layout] = await Promise.all([
      window.duo.getVddStatus(),
      window.duo.getDisplays(),
      window.duo.getDisplayLayout?.().catch(() => []),
    ]);
    if (st) setVddStatus(st);
    if (disp) setDisplays(disp);
    if (Array.isArray(layout)) setDisplayNodes(layout);
  }, []);

  const handleInstallVdd = useCallback(
    async (count = 2) => {
      if (!window.duo?.installVddDriver) return;
      setInstallingVdd(true);
      setVddAlert('');
      const res = await window.duo.installVddDriver(count);
      setInstallingVdd(false);
      if (res.status) setVddStatus(res.status);
      const disp = await window.duo.getDisplays();
      if (disp) setDisplays(disp);
      if (!res.ok) {
        setVddAlert(res.error || 'Driver installation requires Windows Administrator approval (UAC).');
      }
    },
    []
  );

  const handleSetVddCount = useCallback(async (count: number) => {
    if (!window.duo?.setVddMonitorCount) return;
    setInstallingVdd(true);
    const res = await window.duo.setVddMonitorCount(count);
    setInstallingVdd(false);
    if (res.status) setVddStatus(res.status);
    const disp = await window.duo.getDisplays();
    if (disp) setDisplays(disp);
  }, []);

  const handleConnectRemotePc = useCallback(
    (ip: string, port = 19840, name?: string, asMonitor2 = false) => {
      const client = remotePcClientRef.current;
      if (!client) return;
      videoReceiverRef.current?.reset();
      void audioBridgeRef.current?.ensurePlaybackReady();
      client.connect({
        hostIp: ip,
        port,
        hostName: name,
        selfDeviceId: hostRef.current?.deviceId || 'win-pc',
        selfDeviceName: hostRef.current?.deviceName || 'Windows PC',
        selfIp: hostRef.current?.primaryIp || '127.0.0.1',
        autoStartStream: true,
        initialProjectMode: asMonitor2 ? 'extend' : 'duplicate',
      });
      openDisplayOrMinimalOverlay('control');
    },
    [openDisplayOrMinimalOverlay]
  );

  const handleConnectInternetPeer = useCallback(
    (opts: { url: string; token: string; deviceName: string; deviceId: string; os?: 'windows' | 'android' }) => {
      const client = remotePcClientRef.current;
      if (!client) return;
      videoReceiverRef.current?.reset();
      void audioBridgeRef.current?.ensurePlaybackReady();
      client.connect({
        hostIp: opts.url,
        port: 443,
        baseUrl: opts.url,
        internetToken: opts.token,
        hostName: opts.deviceName || opts.deviceId,
        hostOs: opts.os || 'windows',
        selfDeviceId: hostRef.current?.deviceId || 'win-pc',
        selfDeviceName: hostRef.current?.deviceName || 'Windows PC',
        selfIp: hostRef.current?.primaryIp || '127.0.0.1',
        autoStartStream: true,
        initialProjectMode: 'duplicate',
      });
      openDisplayOrMinimalOverlay('control');
    },
    [openDisplayOrMinimalOverlay]
  );

  const handleConnectAccountDeviceRdp = useCallback(
    async (dev: SyncedAccountDevice) => {
      const cleanId = String(dev.deviceId || '').trim();
      const pw = String(dev.internetPassword || '').trim();
      if (cleanId && pw && window.duo?.connectWindowsRdpByCode) {
        const res = await window.duo.connectWindowsRdpByCode(cleanId, pw);
        const msg = res?.ok
          ? res.message || `Đã mở Remote Desktop tới ${dev.deviceName}`
          : res?.error || `Không thể mở Remote Desktop tới ${dev.deviceName}`;
        setInstallerToast(msg);
        window.setTimeout(() => setInstallerToast((c) => (c === msg ? '' : c)), 6500);
        return;
      }
      if (dev.tunnelUrl && dev.internetToken) {
        handleConnectInternetPeer({
          url: dev.tunnelUrl,
          token: dev.internetToken,
          deviceName: dev.deviceName,
          deviceId: dev.deviceId,
          os: dev.os,
        });
      }
    },
    [handleConnectInternetPeer]
  );

  const collectLocalSyncSettings = useCallback((): Omit<SyncedAppSettings, 'updatedAt' | 'updatedBy'> => {
    let savedInternetPeers: SyncedSavedPeer[] = [];
    try {
      const raw = localStorage.getItem('duo_saved_internet_peers_v1');
      if (raw) {
        const parsed = JSON.parse(raw);
        if (Array.isArray(parsed)) {
          savedInternetPeers = parsed
            .filter((x) => x && typeof x.deviceId === 'string' && typeof x.password === 'string')
            .slice(0, 12);
        }
      }
    } catch {
      // ignore
    }
    return {
      themeMode: themeMode === 'dark' ? 'dark' : 'light',
      uiMode,
      language: langPref,
      showBatteryOverlay,
      spatialCardOpacity:
        typeof spatialConfig.speakerCardTransparencyPct === 'number'
          ? spatialConfig.speakerCardTransparencyPct
          : undefined,
      streamSettings: {
        mode: settings.mode,
        fps: settings.fps,
        bitrateMbps: settings.bitrateMbps,
        includeAudio: settings.includeAudio,
      },
      kvmMouseSettings: {
        pointerSpeed: kvmMouseSettings.pointerSpeed,
        scrollSpeed: kvmMouseSettings.scrollSpeed,
        bindings: kvmMouseSettings.bindings,
      },
      savedInternetPeers,
    };
  }, [themeMode, uiMode, langPref, showBatteryOverlay, spatialConfig.speakerCardTransparencyPct, settings, kvmMouseSettings]);

  const applySyncedRemoteSettings = useCallback((remote: SyncedAppSettings) => {
    if (!remote) return;
    applyingRemoteSettingsRef.current = true;
    try {
      if (remote.themeMode === 'dark' || remote.themeMode === 'light') {
        setThemeMode(remote.themeMode);
      }
      if (remote.uiMode === 'minimal' || remote.uiMode === 'advanced') {
        setUiMode(remote.uiMode);
      }
      if (typeof remote.language === 'string' && remote.language.trim()) {
        const nextLang = remote.language as AppLangPref;
        saveLangPref(nextLang);
        setLangPref(nextLang);
      }
      if (typeof remote.showBatteryOverlay === 'boolean') {
        setShowBatteryOverlay(remote.showBatteryOverlay);
        try {
          localStorage.setItem('duo_show_battery_overlay', remote.showBatteryOverlay ? '1' : 'false');
        } catch {
          // ignore
        }
      }
      if (typeof remote.spatialCardOpacity === 'number' && Number.isFinite(remote.spatialCardOpacity)) {
        const pct = Math.max(0, Math.min(100, Math.round(remote.spatialCardOpacity)));
        setSpatialConfig((prev) => ({ ...prev, speakerCardTransparencyPct: pct }));
      }
      if (remote.streamSettings && typeof remote.streamSettings === 'object') {
        setSettings((prev) => ({
          ...prev,
          mode: (remote.streamSettings?.mode as StreamSettings['mode']) || prev.mode,
          fps: typeof remote.streamSettings?.fps === 'number' ? remote.streamSettings.fps : prev.fps,
          bitrateMbps:
            typeof remote.streamSettings?.bitrateMbps === 'number'
              ? remote.streamSettings.bitrateMbps
              : prev.bitrateMbps,
          includeAudio:
            typeof remote.streamSettings?.includeAudio === 'boolean'
              ? remote.streamSettings.includeAudio
              : prev.includeAudio,
        }));
      }
      if (remote.kvmMouseSettings && typeof remote.kvmMouseSettings === 'object') {
        setKvmMouseSettings((prev) => ({
          ...prev,
          pointerSpeed:
            typeof remote.kvmMouseSettings?.pointerSpeed === 'number'
              ? Math.max(0.25, Math.min(3, remote.kvmMouseSettings.pointerSpeed))
              : prev.pointerSpeed,
          scrollSpeed:
            typeof remote.kvmMouseSettings?.scrollSpeed === 'number'
              ? Math.max(0.25, Math.min(3, remote.kvmMouseSettings.scrollSpeed))
              : prev.scrollSpeed,
          bindings: Array.isArray(remote.kvmMouseSettings?.bindings)
            ? (remote.kvmMouseSettings.bindings as KvmMouseSettings['bindings'])
            : prev.bindings,
        }));
      }
      if (Array.isArray(remote.savedInternetPeers) && remote.savedInternetPeers.length > 0) {
        try {
          const existingRaw = localStorage.getItem('duo_saved_internet_peers_v1');
          const existing: SyncedSavedPeer[] = existingRaw ? JSON.parse(existingRaw) : [];
          const byId = new Map<string, SyncedSavedPeer>();
          for (const item of [...existing, ...remote.savedInternetPeers]) {
            if (!item || typeof item.deviceId !== 'string' || typeof item.password !== 'string') continue;
            const key = item.deviceId.replace(/[^0-9]/g, '') || item.deviceId;
            const cur = byId.get(key);
            if (!cur || (item.savedAt || 0) >= (cur.savedAt || 0)) {
              byId.set(key, item);
            }
          }
          const merged = Array.from(byId.values())
            .sort((a, b) => (b.savedAt || 0) - (a.savedAt || 0))
            .slice(0, 12);
          localStorage.setItem('duo_saved_internet_peers_v1', JSON.stringify(merged));
          window.dispatchEvent(new CustomEvent('duo-saved-peers-remote-synced'));
        } catch {
          // ignore
        }
      }
    } finally {
      window.setTimeout(() => {
        applyingRemoteSettingsRef.current = false;
      }, 900);
    }
  }, []);

  const pushLocalSettingsToAccount = useCallback(() => {
    if (!accountSyncSignedInRef.current) return;
    void window.duo?.pushAccountSettings?.(collectLocalSyncSettings());
  }, [collectLocalSyncSettings]);

  useEffect(() => {
    void window.duo?.getAccountSyncState?.().then((snap) => {
      if (snap) {
        setAccountSync(snap);
        if (snap.signedIn && snap.settings) {
          applySyncedRemoteSettings(snap.settings);
        }
      }
    });
    const unsubSnap = window.duo?.onAccountSyncSnapshot?.((snap) => {
      setAccountSync(snap);
    });
    const unsubSettings = window.duo?.onAccountSettingsSynced?.((remote) => {
      applySyncedRemoteSettings(remote);
    });
    const onLocalPeersChanged = () => setSavedPeersSyncRev((v) => v + 1);
    window.addEventListener('duo-saved-peers-local-changed', onLocalPeersChanged);
    return () => {
      unsubSnap?.();
      unsubSettings?.();
      window.removeEventListener('duo-saved-peers-local-changed', onLocalPeersChanged);
    };
  }, [applySyncedRemoteSettings]);

  // Auto-push app settings whenever user updates them while signed into Gmail/Phone Account Sync
  useEffect(() => {
    if (!accountSync?.signedIn || applyingRemoteSettingsRef.current) return;
    const timer = window.setTimeout(() => {
      if (!applyingRemoteSettingsRef.current) {
        void window.duo?.pushAccountSettings?.(collectLocalSyncSettings());
      }
    }, 650);
    return () => window.clearTimeout(timer);
  }, [
    accountSync?.signedIn,
    themeMode,
    uiMode,
    langPref,
    showBatteryOverlay,
    spatialConfig.speakerCardTransparencyPct,
    settings,
    kvmMouseSettings,
    savedPeersSyncRev,
    collectLocalSyncSettings,
  ]);

  const handleDisconnectRemotePc = useCallback(() => {
    remoteClientSenderRef.current?.stop();
    remoteClientSenderRef.current = null;
    remotePcClientRef.current?.disconnect();
    videoReceiverRef.current?.reset();
    setSecondaryModeLoading(null);
    setTelemetry((prev) => ({ ...prev, active: false, direction: null, fps: 0, bitrateMbps: 0 }));
    void window.duo?.reclaimHostRole?.();
  }, []);

  const handleReclaimHostFromRemote = useCallback(() => {
    const sess = remotePcClientRef.current?.getSession();
    const h = hostRef.current;
    const isUsb = Boolean(sess?.isUsb || sess?.hostIp === '127.0.0.1' || sess?.hostIp === 'localhost');
    if (sess?.connected) {
      remotePcClientRef.current?.send({
        type: 'role_swap_to_client',
        hostIp: isUsb ? '127.0.0.1' : (h?.primaryIp || ''),
        hostPort: h?.port || 19840,
        hostName: h?.deviceName || 'Windows PC',
        hostOs: 'windows',
        isUsb,
      });
    }
    void window.duo?.reclaimHostRole?.();
    const prevHostName = sess?.hostName || 'Host';
    window.setTimeout(() => {
      remoteClientSenderRef.current?.stop();
      remoteClientSenderRef.current = null;
      remotePcClientRef.current?.disconnect();
      videoReceiverRef.current?.reset();
      setSecondaryModeLoading(null);
      setTelemetry((prev) => ({ ...prev, active: false, direction: null, fps: 0, bitrateMbps: 0 }));
      const msg = `Đã đảo vai trò: Máy này (${h?.deviceName || 'Windows'}) đã trở lại làm Host · ${prevHostName} đang kết nối làm máy phụ.`;
      setInstallerToast(msg);
      window.setTimeout(() => setInstallerToast((c) => (c === msg ? '' : c)), 4500);
    }, 160);
  }, []);

  const handleCloseGuide = useCallback(() => {
    setShowGuide(false);
    try {
      localStorage.setItem(ONBOARDING_STORAGE_KEY, '1');
    } catch {
      // ignore
    }
  }, []);

  const handleCheckUpdate = useCallback(async () => {
    if (!window.duo) return;
    setUpdateBannerMsg(t.checkingUpdate);
    const info = await window.duo.checkOnlineUpdate();
    setUpdateInfo(info);
    if (info.updateAvailable) {
      setUpdateBannerMsg(`DUO v${info.latestVersion} (${info.windowsAssetName || 'DUO-Setup.exe'})`);
    } else if (info.error) {
      setUpdateBannerMsg(`v${info.currentVersion} (${info.error})`);
    } else {
      setUpdateBannerMsg(`DUO v${info.currentVersion} ${t.upToDate}`);
      setTimeout(() => setUpdateBannerMsg(''), 3500);
    }
  }, [t.checkingUpdate, t.upToDate]);

  useEffect(() => {
    const off = window.duo?.onUpdateProgress?.((p) => {
      if (typeof p?.percent === 'number' && Number.isFinite(p.percent)) {
        setDownloadExePercent(Math.max(0, Math.min(100, Math.round(p.percent))));
      }
      if (p?.message) setUpdateBannerMsg(p.message);
    });
    return () => { off?.(); };
  }, []);

  // Automatically detect new DUO releases while app is open (on network recovery, window focus, and every 15m)
  useEffect(() => {
    if (!window.duo?.checkOnlineUpdate) return;
    let alive = true;
    const runQuietCheck = async (minIntervalMs: number) => {
      const now = Date.now();
      if (downloadingExe || now - lastAutoUpdateCheckMsRef.current < minIntervalMs) return;
      lastAutoUpdateCheckMsRef.current = now;
      try {
        const info = await window.duo.checkOnlineUpdate();
        if (!alive || !info) return;
        if (info.updateAvailable || !info.error) {
          setUpdateInfo(info);
        }
      } catch {
        // ignore transient offline errors
      }
    };
    if (hasExternalNetwork) {
      void runQuietCheck(30_000);
    }
    const timer = window.setInterval(() => {
      if (hasExternalNetwork) void runQuietCheck(14 * 60_000);
    }, 15 * 60_000);
    const onFocus = () => {
      if (hasExternalNetwork) void runQuietCheck(3 * 60_000);
    };
    window.addEventListener('focus', onFocus);
    return () => {
      alive = false;
      window.clearInterval(timer);
      window.removeEventListener('focus', onFocus);
    };
  }, [hasExternalNetwork, downloadingExe]);

  const handleDownloadExeUpdate = useCallback(async () => {
    if (!window.duo || !updateInfo) return;
    const url = updateInfo.windowsDownloadUrl;
    if (!url || !/\.exe$/i.test(url)) {
      if (updateInfo.htmlUrl) await window.duo.openExternalUrl(updateInfo.htmlUrl);
      return;
    }
    setDownloadingExe(true);
    setDownloadExePercent(0);
    setDownloadedExePath('');
    setUpdateBannerMsg(`Đang tải ${updateInfo.windowsAssetName || `DUO-Setup-${updateInfo.latestVersion}.exe`} · 0%`);
    const res = await window.duo.downloadAndInstallUpdate(
      url,
      updateInfo.windowsAssetName || `DUO-Setup-${updateInfo.latestVersion}.exe`
    );
    setDownloadingExe(false);
    if (res.ok) {
      setDownloadExePercent(100);
      if (res.filePath) setDownloadedExePath(res.filePath);
      setUpdateBannerMsg(
        res.launched ? `Đã mở trình cài đặt: ${res.filePath}` : `Đã tải xong: ${res.filePath}`
      );
    } else {
      setUpdateBannerMsg(`Lỗi tải bản cập nhật: ${res.error || 'Không xác định'}`);
    }
  }, [updateInfo]);

  const handleRunSpeedTest = useCallback(async () => {
    if (!window.duo?.runNetworkSpeedTest) return;
    setNetworkSpeed((prev) => ({ ...prev, testing: true }));
    try {
      const snap = await window.duo.runNetworkSpeedTest();
      if (snap) setNetworkSpeed(snap);
    } catch {
      setNetworkSpeed((prev) => ({ ...prev, testing: false }));
    }
  }, []);

  useEffect(() => {
    const t0 = window.setTimeout(() => void handleRunSpeedTest(), 1200);
    const interval = window.setInterval(() => void handleRunSpeedTest(), 90000);
    return () => {
      window.clearTimeout(t0);
      window.clearInterval(interval);
    };
  }, [handleRunSpeedTest]);

  useEffect(() => {
    let cleanup: (() => void) | undefined;
    const refreshWmi = async () => {
      const res = await window.duo?.getBatteryStatus?.().catch(() => null);
      if (res) setHostBattery(res);
    };
    const navAny = navigator as Navigator & {
      getBattery?: () => Promise<{
        level: number;
        charging: boolean;
        addEventListener: (ev: string, cb: () => void) => void;
        removeEventListener: (ev: string, cb: () => void) => void;
      }>;
    };
    void navAny
      .getBattery?.()
      .then((bat) => {
        const update = () => {
          setHostBattery({
            percent: Math.round((bat.level || 0) * 100),
            charging: Boolean(bat.charging),
            hasBattery: true,
          });
        };
        update();
        bat.addEventListener('levelchange', update);
        bat.addEventListener('chargingchange', update);
        cleanup = () => {
          bat.removeEventListener('levelchange', update);
          bat.removeEventListener('chargingchange', update);
        };
      })
      .catch(() => void refreshWmi());
    const wmiTimer = window.setInterval(() => void refreshWmi(), 60000);
    return () => {
      cleanup?.();
      window.clearInterval(wmiTimer);
    };
  }, []);

  useEffect(() => {
    let alive = true;
    const bridge = new WindowsAudioBridge();
    const receiver = new AndroidVideoReceiver();
    audioBridgeRef.current = bridge;
    videoReceiverRef.current = receiver;

    const remoteClient = new RemoteHostClient({
      onStateChange: (sess) => {
        if (!alive) return;
        setRemotePcSession(sess);
        if (sess?.connected) {
          // Connected as secondary client to another Host -> immediately hide both Host & HotspotSync modals!
          setUsbAttachEvent(null);
          setUsbModeChooserPeer(null);
          setHotspotSyncPromptOpen(false);
          hotspotPromptDismissedRef.current = true;
        } else if (!sess || (!sess.connected && !sess.connecting)) {
          // Secondary session closed -> ALWAYS tear down remoteClientSenderRef so it never leaks WGC capture!
          remoteClientSenderRef.current?.stop();
          remoteClientSenderRef.current = null;
        }
      },
      onVideoBinary: (buf) => {
        dismissSecondaryIntroOverlay(false);
        receiver.handleBinaryMessage(buf, true);
      },
      onAudioBinary: (buf) => {
        void bridge.handleIncomingAudio(buf, setAudioLevel, true);
      },
      onFileOffer: (offer) => {
        void window.duo?.downloadRemoteFile?.(offer.downloadUrl, offer.name).then((res) => {
          if (res?.ok) {
            showFileReceivedToast(res.name || offer.name);
            setTransfers((prev) => [
              {
                id: offer.id || `rpc-${Date.now()}`,
                name: res.name || offer.name,
                size: res.bytes || offer.size,
                transferred: res.bytes || offer.size,
                direction: 'incoming',
                status: 'done',
                localPath: res.filePath || '',
                speedBps: 0,
                createdAt: Date.now(),
              },
              ...prev,
            ]);
          }
        });
      },
      onLanguageSync: (incoming) => {
        if (['auto', 'vi', 'en', 'zh', 'ja', 'ko'].includes(incoming)) {
          setLangPref(incoming as AppLangPref);
          saveLangPref(incoming as AppLangPref);
        }
      },
      onControlMessage: (msg) => {
        const type = String(msg.type || '');
        if (type === 'clipboard_sync') {
          sendControl({ ...msg, type: 'apply_remote_clipboard' });
          return;
        }
        if (type === 'mode_loading') {
          if (msg.active) {
            triggerSecondaryIntroOverlay({
              displaySlot: Number(msg.displaySlot || 2),
              deviceName: String(msg.deviceName || hostRef.current?.deviceName || 'Windows PC'),
              mode: String(msg.mode || ''),
              modeLabel: String(msg.modeLabel || formatProjectModeLabel(String(msg.mode || ''))),
              hostName: String(msg.hostName || remotePcClientRef.current?.getSession()?.hostName || 'Host'),
            });
          } else {
            dismissSecondaryIntroOverlay(false);
          }
          return;
        }
        if (type === 'promote_to_host') {
          handleReclaimHostFromRemote();
          return;
        }
        if (type === 'usb_role_claimed' || type === 'hello') {
          setUsbAttachEvent(null);
          setUsbModeChooserPeer(null);
          setHotspotSyncPromptOpen(false);
          hotspotPromptDismissedRef.current = true;
          return;
        }
        if (type === 'touch') {
          remoteClientSenderRef.current?.notifyControlActivity();
          const act = String(msg.action || 'up');
          const nx = Number(msg.x ?? 0.5);
          const ny = Number(msg.y ?? 0.5);
          if (act === 'move') {
            void window.duo?.injectLocalInput?.({ kind: 'mouse_move', x: nx, y: ny });
          } else {
            void window.duo?.injectLocalInput?.({
              kind: 'mouse_button',
              button: 'left',
              action: act === 'down' ? 'down' : 'up',
              x: nx,
              y: ny,
            });
          }
        } else if (type === 'mouse_move') {
          remoteClientSenderRef.current?.notifyControlActivity();
          const probe = Boolean(msg.probeCursor);
          void window.duo?.injectLocalInput?.({
            kind: 'mouse_move',
            x: Number(msg.x ?? 0.5),
            y: Number(msg.y ?? 0.5),
            probeCursor: probe,
          }).then((res) => {
            if (probe) {
              remoteClient.send({ type: 'cursor_state', isIBeam: Boolean(res) });
            }
          });
        } else if (type === 'mouse_button') {
          remoteClientSenderRef.current?.notifyControlActivity();
          void window.duo?.injectLocalInput?.({
            kind: 'mouse_button',
            button: String(msg.button || 'left'),
            action: String(msg.action || 'click'),
            x: typeof msg.x === 'number' ? msg.x : undefined,
            y: typeof msg.y === 'number' ? msg.y : undefined,
          });
        } else if (type === 'mouse_scroll') {
          void window.duo?.injectLocalInput?.({
            kind: 'mouse_scroll',
            dx: Number(msg.dx || 0),
            dy: Number(msg.dy || 0),
            x: typeof msg.x === 'number' ? msg.x : undefined,
            y: typeof msg.y === 'number' ? msg.y : undefined,
          });
        } else if (type === 'key') {
          remoteClientSenderRef.current?.notifyControlActivity();
          void window.duo?.injectLocalInput?.({
            kind: 'key',
            action: String(msg.action || 'press'),
            code: msg.code,
            key: msg.key,
            ctrl: msg.ctrl,
            alt: msg.alt,
            shift: msg.shift,
            meta: msg.meta,
          });
        } else if (type === 'text') {
          void window.duo?.injectLocalInput?.({ kind: 'text', text: String(msg.text || '') });
        } else if (type === 'android_action') {
          const act = String(msg.action || '');
          if (act === 'back') void window.duo?.injectLocalInput?.({ kind: 'key', action: 'press', key: 'Escape', code: 'Escape' });
          else if (act === 'home') void window.duo?.injectLocalInput?.({ kind: 'key', action: 'press', key: 'Meta', code: 'MetaLeft' });
          else if (act === 'recents') void window.duo?.injectLocalInput?.({ kind: 'key', action: 'press', key: 'Tab', code: 'Tab', alt: true });
        } else if (type === 'rotate_screen') {
          void window.duo?.rotateWindowsDisplay?.('next');
        } else if (type === 'request_keyframe') {
          remoteClientSenderRef.current?.requestKeyframe();
        } else if (type === 'stream_stop') {
          remoteClientSenderRef.current?.stop();
          remoteClientSenderRef.current = null;
        } else if (type === 'stream_start') {
          // Android/Windows HOST wants to view & control THIS Windows Client screen!
          // Stop any primary screenSenderRef first so two WindowsScreenSender instances NEVER fight over WGC capture!
          screenSenderRef.current?.stop();
          const sender = remoteClientSenderRef.current || new WindowsScreenSender();
          remoteClientSenderRef.current = sender;
          const rw = Number(msg.width || 1920);
          const rh = Number(msg.height || 1080);
          const rfps = Math.min(120, Math.max(15, Number(msg.fps || 60)));
          const rmbps = Math.min(30, Math.max(2, Number(msg.bitrateMbps || 10)));
          void sender
            .start(
              { width: rw, height: rh, fps: rfps, bitrateMbps: rmbps, includeAudio: Boolean(msg.includeAudio) },
              (buf) => remoteClient.sendVideoBinary(buf),
              () => { /* host receives stats */ },
              (audioTrack) => {
                if (msg.includeAudio && audioTrack && audioBridgeRef.current) {
                  void audioBridgeRef.current.startCapture(
                    (abuf) => remoteClient.sendAudioBinary(abuf),
                    setAudioLevel,
                    audioTrack
                  );
                }
              }
            )
            .catch(() => {
              /* ignore */
            });
        }
      },
    });
    remotePcClientRef.current = remoteClient;

    const loadInitial = async () => {
      if (!window.duo) return;
      lastAutoUpdateCheckMsRef.current = Date.now();
      const initResults = await Promise.all([
        window.duo.getHostInfo(),
        window.duo.getAuthState(),
        window.duo.getPairingQr(),
        window.duo.getDisplays(),
        window.duo.getTransfers(),
        window.duo.getWindowsMusic(),
        window.duo.listAdbDevices(),
        window.duo.checkOnlineUpdate(),
        window.duo.getSystemLocale ? window.duo.getSystemLocale() : Promise.resolve(navigator.language || 'en-US'),
        window.duo.getVddStatus ? window.duo.getVddStatus() : Promise.resolve(null),
        window.duo.getLogs ? window.duo.getLogs({ limit: 400 }) : Promise.resolve([]),
        window.duo.getSystemVolume ? window.duo.getSystemVolume() : Promise.resolve({ level: 80, muted: false, ok: false }),
        window.duo.getDisplayLayout ? window.duo.getDisplayLayout().catch(() => []) : Promise.resolve([]),
        window.duo.getNetworkStatus ? window.duo.getNetworkStatus().catch(() => ({ hasExternalNetwork: true })) : Promise.resolve({ hasExternalNetwork: true }),
      ]);
      const [hInfo, aState, qr, disp, tList, mus, adb, upd, osLoc, vdd, initLogs, sysVol, dispLayout, netSnap] = initResults;
      if (!alive) return;
      if (netSnap && typeof netSnap.hasExternalNetwork === 'boolean') {
        setHasExternalNetwork(netSnap.hasExternalNetwork);
        const hasUsbPeer =
          (Array.isArray(hInfo?.peers) && hInfo.peers.some((p: PeerInfo) => p.transport === 'usb')) ||
          Number((netSnap as { usbAttachedCount?: number }).usbAttachedCount || hInfo?.usbAttachedCount || 0) > 0 ||
          Boolean(hInfo?.usbHostLocked);
        if (hasUsbPeer) {
          setHotspotSyncPromptOpen(false);
          hotspotPromptDismissedRef.current = true;
        } else if (!netSnap.hasExternalNetwork && !hInfo?.softAp?.active && !hotspotPromptDismissedRef.current) {
          setHotspotSyncPromptOpen(true);
        }
      }
      if (Array.isArray(dispLayout) && dispLayout.length > 0) setDisplayNodes(dispLayout);
      if (osLoc) setSystemLocale(osLoc);
      if (vdd) setVddStatus(vdd);
      if (Array.isArray(initLogs)) setLogs(initLogs);
      if (sysVol?.ok) {
        setSourceWinVolume(sysVol.level);
        setSourceWinMuted(sysVol.muted);
      }
      setHost(hInfo);
      setAuthState(aState);
      if (hInfo.peer) setPeer(hInfo.peer);
      if (Array.isArray(hInfo.peers)) setPeers(hInfo.peers);
      if (Array.isArray(hInfo.discoveredDevices)) setDiscoveredDevices(hInfo.discoveredDevices);
      if (hInfo.mesh) setMesh(hInfo.mesh);
      setQrDataUrl(qr.dataUrl);
      setDisplays(disp);
      if (disp[0]) setSelectedDisplayId(disp[0].id);
      setTransfers(tList);
      setWindowsTracks(mus.tracks);
      setAdbDevices(adb);
      setUpdateInfo(upd);
    };
    void loadInitial();

    const connectWs = () => {
      if (!alive) return;
      const cws = new WebSocket(`${HUB_WS}/ws/control?role=local`);
      controlWsRef.current = cws;

      cws.onmessage = (ev) => {
        try {
          const msg = JSON.parse(String(ev.data)) as Record<string, unknown>;
          switch (msg.type) {
            case 'hub_snapshot':
              if (msg.host) {
                const h = msg.host as HostInfo;
                setHost(h);
                if (h.softAp) setSoftApState(h.softAp);
              }
              setPeer((msg.peer as PeerInfo) || null);
              if (Array.isArray(msg.peers)) setPeers(msg.peers as PeerInfo[]);
              if (Array.isArray(msg.discoveredDevices)) setDiscoveredDevices(msg.discoveredDevices as DiscoveredAndroidDevice[]);
              if (msg.mesh) setMesh(msg.mesh as MeshSnapshot);
              if (Array.isArray(msg.transfers)) setTransfers(msg.transfers as FileTransferItem[]);
              if (Array.isArray(msg.androidTracks)) setAndroidTracks(msg.androidTracks as MusicTrack[]);
              break;

            case 'discovered_devices':
              if (Array.isArray(msg.devices)) setDiscoveredDevices(msg.devices as DiscoveredAndroidDevice[]);
              break;

            case 'peers_state':
            case 'peer_state': {
              const p = (msg.peer as PeerInfo) || null;
              const list = Array.isArray(msg.peers) ? (msg.peers as PeerInfo[]) : p ? [p] : [];
              setPeer(p);
              setPeers(list);
              if (list.length > 0) {
                setHotspotSyncPromptOpen(false);
                hotspotPromptDismissedRef.current = true;
              }
              if (p?.projectMode) {
                setProjectMode(p.projectMode);
              }
              if (Array.isArray(msg.discoveredDevices)) setDiscoveredDevices(msg.discoveredDevices as DiscoveredAndroidDevice[]);
              if (msg.mesh) setMesh(msg.mesh as MeshSnapshot);
              if (p && pendingProjectRef.current) {
                const pending = pendingProjectRef.current;
                pendingProjectRef.current = null;
                void applyProjectModeRef.current(pending.mode, pending.dir, p, pending.pos);
              }
              if (controlledPeerIdsRef.current.length > 0) {
                const liveIds = new Set(list.map((x) => x.peerId));
                const filtered = controlledPeerIdsRef.current.filter((id) => liveIds.has(id));
                if (filtered.length !== controlledPeerIdsRef.current.length) {
                  setControlledPeerIds(filtered);
                  if (filtered.length === 0) {
                    setTelemetry((prev) => ({ ...prev, active: false, direction: null, fps: 0, bitrateMbps: 0 }));
                  }
                }
              }
              if (list.length === 0) {
                setRttMs(0);
                setAndroidTracks([]);
                screenSenderRef.current?.stop();
                videoReceiverRef.current?.reset();
                void window.duo?.stopNativeAudioCapture?.();
                audioBridgeRef.current?.stopCapture();
                setLiveBridgeDirection('off');
                setAudioLevel(0);
                setControlledPeerIds([]);
                setTelemetry((prev) => ({ ...prev, active: false, direction: null, rttMs: 0 }));
              }
              break;
            }

            case 'mesh_state':
              if (msg.mesh) setMesh(msg.mesh as MeshSnapshot);
              break;

            case 'bonding_pair_prompt':
              setBondingPairPrompt((msg.prompt as BondingPairPrompt) || null);
              break;

            case 'log_entry':
              if (msg.entry) {
                const entry = msg.entry as DuoLogEntry;
                setLogs((prev) => (prev.length >= 600 ? [...prev.slice(-550), entry] : [...prev, entry]));
              }
              break;

            case 'clipboard_sync': {
              if (remotePcClientRef.current?.getSession()?.connected) {
                remotePcClientRef.current.send({
                  ...msg,
                  type: 'clipboard_sync',
                  origin: 'windows-client',
                  ts: Date.now(),
                });
              }
              break;
            }

            case 'remote_music_control': {
              const act = String(msg.action || 'toggle');
              if (act === 'toggle') {
                togglePlayRef.current();
              } else if (act === 'next') {
                skipTrackRef.current(1);
              } else if (act === 'prev') {
                skipTrackRef.current(-1);
              } else if (act === 'seek' && typeof msg.positionMs === 'number') {
                handleSeekRef.current(Math.max(0, msg.positionMs / 1000));
              }
              break;
            }

            case 'remote_music_play': {
              const tid = String(msg.trackId || '');
              const src = (msg.source as 'windows' | 'android') || 'windows';
              const spath = msg.streamPath ? String(msg.streamPath) : undefined;
              const match =
                windowsTracksRef.current.find((x) => x.id === tid) ||
                androidTracksRef.current.find((x) => (spath && x.streamPath === spath) || x.id === tid) ||
                ({
                  id: tid,
                  title: 'Hi-Res Stream',
                  artist: 'DUO Studio',
                  album: '',
                  ext: '.mp3',
                  mime: 'audio/mpeg',
                  size: 0,
                  durationMs: 0,
                  sampleRateHz: 48000,
                  bitDepth: 16,
                  channels: 2,
                  isLossless: false,
                  isDsd: false,
                  formatBadge: '48 kHz Sync',
                  source: src,
                  streamPath: spath || (src === 'android' ? `/api/android-music/stream/${tid}` : `/api/music/stream/${tid}`),
                } as MusicTrack);
              void playTrackRef.current(match);
              break;
            }

            case 'audio_sync_handoff': {
              const tid = String(msg.trackId || '');
              const posMs = Number(msg.positionMs || 0);
              const playing = Boolean(msg.playing);
              if (tid && playing) {
                const el = audioElRef.current;
                const found =
                  windowsTracks.find((x) => x.id === tid) ||
                  androidTracks.find((x) => x.id === tid);
                if (found && el) {
                  setCurrentTrack(found);
                  setIsPlaying(true);
                  const rawPath = found.isDsd && found.pcmStreamPath ? found.pcmStreamPath : found.streamPath;
                  const localUrl = rawPath.startsWith('http://') || rawPath.startsWith('https://') ? rawPath : `${HUB_HTTP}${rawPath}`;
                  if (el.src !== localUrl) el.src = localUrl;
                  el.currentTime = Math.max(0, posMs / 1000);
                  void el.play().catch(() => {});
                  syncPlaybackOriginRef.current = {
                    trackId: found.id,
                    startPosMs: posMs,
                    startServerMs: Date.now(),
                  };
                }
              }
              break;
            }

            case 'source_volume_state': {
              const nowMs = Date.now();
              const lvl = Number(msg.level ?? 80);
              const muted = Boolean(msg.muted);
              const fromPid = typeof msg.fromPeerId === 'string' ? msg.fromPeerId : '';
              // Ignore stale delayed echoes right after local drag / wheel changes so volume sliders NEVER jump!
              if (nowMs - localVolWriteTsRef.current.all < 1100) {
                break;
              }
              if (msg.source === 'android' || fromPid) {
                const pid = fromPid || peerRef.current?.peerId || '';
                if (pid) {
                  const lastPeerWrite = localVolWriteTsRef.current.peers[pid] || 0;
                  if (nowMs - lastPeerWrite < 950) break;
                  setPeerVolumes((prev) => ({ ...prev, [pid]: { level: lvl, muted } }));
                }
              } else {
                if (nowMs - localVolWriteTsRef.current.win < 950) break;
                setSourceWinVolume(lvl);
                setSourceWinMuted(muted);
              }
              break;
            }

            case 'pong': {
              const sentAt = Number(msg.t || 0);
              if (sentAt > 0) {
                const rtt = Math.max(1, Math.round(Date.now() - sentAt));
                setRttMs(rtt);
                setTelemetry((prev) => ({ ...prev, rttMs: rtt }));
              }
              break;
            }

            case 'stream_start': {
              if (msg.direction === 'win_to_android') {
                const requestedMode = (msg.mode as StreamSettings['mode']) || 'auto';
                const nextCfg: StreamSettings = {
                  ...settingsRef.current,
                  mode: requestedMode,
                  customWidth: Number(msg.width) || settingsRef.current.customWidth,
                  customHeight: Number(msg.height) || settingsRef.current.customHeight,
                  fps: Number(msg.fps) || settingsRef.current.fps,
                  bitrateMbps: Number(msg.bitrateMbps) || settingsRef.current.bitrateMbps,
                  includeAudio: msg.includeAudio !== false,
                };
                setSettings(nextCfg);
                settingsRef.current = nextCfg;
                directionRef.current = 'win_to_android';
                setDirection('win_to_android');
                void startWindowsToAndroid(nextCfg);
              }
              break;
            }

            case 'stream_config': {
              if (telemetryRef.current.active && telemetryRef.current.direction === 'win_to_android') {
                const nextCfg: StreamSettings = {
                  ...settingsRef.current,
                  mode: (msg.mode as StreamSettings['mode']) || settingsRef.current.mode,
                  customWidth: Number(msg.width) || settingsRef.current.customWidth,
                  customHeight: Number(msg.height) || settingsRef.current.customHeight,
                  fps: Number(msg.fps) || settingsRef.current.fps,
                  bitrateMbps: Number(msg.bitrateMbps) || settingsRef.current.bitrateMbps,
                };
                setSettings(nextCfg);
                settingsRef.current = nextCfg;
                directionRef.current = 'win_to_android';
                setDirection('win_to_android');
                void startWindowsToAndroid(nextCfg);
              }
              break;
            }

            case 'stream_stop': {
              const fromPid = msg.fromPeerId ? String(msg.fromPeerId) : '';
              if (fromPid && controlledPeerIdsRef.current.length > 0) {
                const rem = controlledPeerIdsRef.current.filter((id) => id !== fromPid);
                setControlledPeerIds(rem);
                if (rem.length === 0) {
                  videoReceiverRef.current?.reset();
                  setTelemetry((prev) => ({ ...prev, active: false, direction: null, fps: 0, bitrateMbps: 0 }));
                }
              } else {
                screenSenderRef.current?.stop();
                videoReceiverRef.current?.reset();
                audioBridgeRef.current?.stopPlayback();
                setControlledPeerIds([]);
                setTelemetry((prev) => ({ ...prev, active: false, direction: null, fps: 0, bitrateMbps: 0 }));
              }
              break;
            }

            case 'request_keyframe': {
              screenSenderRef.current?.notifyControlActivity();
              screenSenderRef.current?.requestKeyframe();
              for (const entry of extendedSendersRef.current.values()) {
                entry.sender.requestKeyframe();
              }
              break;
            }

            case 'second_screen_frame_ready': {
              const readyPid = String(msg.peerId || '');
              if (readyPid) clearDeviceLoading(readyPid, false);
              setPendingSecondOnlyConfirm((prev) =>
                prev && (!readyPid || prev.peerId === readyPid) ? { ...prev, peerFrameReady: true } : prev
              );
              break;
            }

            case 'peer_video_ready': {
              const readyPeerId = String(msg.peerId || '');
              screenSenderRef.current?.requestKeyframe();
              if (readyPeerId) {
                clearDeviceLoading(readyPeerId, false);
                extendedSendersRef.current.get(readyPeerId)?.sender.requestKeyframe();
                setPendingSecondOnlyConfirm((prev) =>
                  prev && prev.peerId === readyPeerId ? { ...prev, peerFrameReady: true } : prev
                );
              }
              break;
            }

            case 'audio_level': {
              if (typeof msg.level === 'number') setAudioLevel(msg.level);
              break;
            }

            case 'audio_bridge_start':
              if (msg.direction === 'win_to_android') {
                // Idempotent single-instance guard: ignore redundant peer requests when capture is already live!
                if (liveWinCaptureActiveRef.current && liveBridgeDirectionRef.current === 'win_to_android') {
                  break;
                }
                const myOp = ++liveCaptureOpGenRef.current;
                syncMusicEngineRef.current?.pause();
                if (audioElRef.current) audioElRef.current.pause();
                setIsPlaying(false);
                liveBridgeDirectionRef.current = 'win_to_android';
                setLiveBridgeDirection('win_to_android');
                void (async () => {
                  const nat = await window.duo?.startNativeAudioCapture?.().catch(() => ({ ok: false }));
                  if (myOp !== liveCaptureOpGenRef.current) {
                    if (nat?.ok) void window.duo?.stopNativeAudioCapture?.();
                    return;
                  }
                  if (!nat?.ok) {
                    await audioBridgeRef.current?.startCapture(sendAudioBinary, setAudioLevel);
                    if (myOp !== liveCaptureOpGenRef.current) {
                      audioBridgeRef.current?.stopCapture();
                      return;
                    }
                  }
                  liveWinCaptureActiveRef.current = true;
                })();
              } else if (msg.direction === 'android_to_win') {
                liveCaptureOpGenRef.current++;
                liveWinCaptureActiveRef.current = false;
                void window.duo?.stopNativeAudioCapture?.();
                audioBridgeRef.current?.stopCapture();
                syncMusicEngineRef.current?.pause();
                if (audioElRef.current) audioElRef.current.pause();
                setIsPlaying(false);
                liveBridgeDirectionRef.current = 'android_to_win';
                setLiveBridgeDirection('android_to_win');
                void audioBridgeRef.current?.ensurePlaybackReady();
              }
              break;

            case 'audio_bridge_stop':
              liveCaptureOpGenRef.current++;
              liveWinCaptureActiveRef.current = false;
              void window.duo?.stopNativeAudioCapture?.();
              audioBridgeRef.current?.stopCapture();
              audioBridgeRef.current?.stopPlayback();
              liveBridgeDirectionRef.current = 'off';
              setLiveBridgeDirection('off');
              setAudioLevel(0);
              break;

            case 'file_transfer_update': {
              const t = msg.transfer as FileTransferItem;
              setTransfers((prev) => {
                const idx = prev.findIndex((x) => x.id === t.id);
                const prevStatus = idx >= 0 ? prev[idx].status : '';
                if (t.direction === 'incoming' && t.status === 'done' && prevStatus !== 'done') {
                  showFileReceivedToast(t.name);
                }
                if (idx >= 0) {
                  const copy = [...prev];
                  copy[idx] = t;
                  return copy;
                }
                return [t, ...prev];
              });
              break;
            }

            case 'transfers_sync':
              if (Array.isArray(msg.transfers)) {
                setTransfers(msg.transfers as FileTransferItem[]);
              }
              break;

            case 'downloads_dir_updated':
              if (typeof msg.downloadsDir === 'string') {
                setHost((prev) => (prev ? { ...prev, downloadsDir: msg.downloadsDir as string } : prev));
              }
              break;

            case 'music_library_sync':
              if (msg.source === 'android' && Array.isArray(msg.tracks)) {
                setAndroidTracks(msg.tracks as MusicTrack[]);
              }
              break;

            case 'set_language': {
              const incoming = String(msg.lang || 'auto');
              if (
                incoming === 'auto' ||
                incoming === 'vi' ||
                incoming === 'en' ||
                incoming === 'zh' ||
                incoming === 'ja' ||
                incoming === 'ko'
              ) {
                setLangPref(incoming);
                saveLangPref(incoming);
              }
              break;
            }

            case 'set_battery_overlay': {
              const enabled = msg.enabled !== false;
              setShowBatteryOverlay(enabled);
              try {
                localStorage.setItem('duo_show_battery_overlay', enabled ? '1' : 'false');
              } catch {
                // ignore
              }
              break;
            }

            case 'project_mode_request': {
              const m = String(msg.mode || 'duplicate') as ProjectMode;
              const d = (msg.direction === 'android_to_win' ? 'android_to_win' : 'win_to_android') as StreamDirection;
              const pos = (['right', 'left', 'top', 'bottom'].includes(String(msg.position))
                ? String(msg.position)
                : projectPositionRef.current) as ExtendedPosition;
              const fromId = String(msg.fromPeerId || '');
              const matched = peersRef.current.find((p) => p.peerId === fromId) || peerRef.current;
              void applyProjectModeRef.current(m, d, matched, pos);
              break;
            }

            case 'installer_push_offer': {
              const offer = msg.offer as InstallerPushOffer | undefined;
              if (offer?.offerId) {
                setIncomingInstallerOffer(offer);
                setInstallerProgress(null);
              }
              break;
            }
            case 'installer_push_status': {
              const text = String(msg.message || '');
              if (text) {
                setInstallerToast(text);
                setTimeout(() => {
                  setInstallerToast((cur) => (cur === text ? '' : cur));
                }, 9500);
              }
              break;
            }
            case 'installer_send_progress': {
              const prog = msg as unknown as InstallerSendProgress;
              setInstallerSendProgress(prog);
              if (prog.message) {
                setInstallerToast(prog.message);
                setTimeout(() => {
                  setInstallerToast((cur) => (cur === prog.message ? '' : cur));
                }, 8500);
              }
              if (!prog.active && prog.completed) {
                setTimeout(() => {
                  setInstallerSendProgress((cur) => (cur?.completed ? null : cur));
                }, 1800);
              }
              break;
            }
            case 'display_layout_state': {
              if (Array.isArray(msg.nodes)) {
                setDisplayNodes(msg.nodes as DisplayNode[]);
              }
              if (msg.kvm && typeof (msg.kvm as { focusedDeviceId?: unknown }).focusedDeviceId === 'string') {
                setKvmFocusedDeviceId((msg.kvm as { focusedDeviceId: string }).focusedDeviceId);
              }
              break;
            }
            case 'peer_video_stats': {
              const pid = String(msg.peerId || '');
              const fps = Number(msg.fps || 0);
              const sw = Number(msg.width || 0);
              const sh = Number(msg.height || 0);
              if (pid) {
                if (fps > 0) clearDeviceLoading(pid, false);
                const ext = extendedSendersRef.current.get(pid);
                if (ext) {
                  ext.sender.reportReceiverStats(fps);
                } else if (screenSenderRef.current) {
                  screenSenderRef.current.reportReceiverStats(fps);
                }
                setDisplayNodes((prev) =>
                  prev.map((n) =>
                    n.deviceId === pid
                      ? { ...n, liveFps: fps, streamWidth: sw > 0 ? sw : n.streamWidth, streamHeight: sh > 0 ? sh : n.streamHeight }
                      : n
                  )
                );
              }
              break;
            }
            case 'display_min_fps': {
              const did = String(msg.deviceId || '');
              const minFps = Number(msg.minFps || 0);
              const ext = extendedSendersRef.current.get(did);
              if (ext) ext.sender.setMinFps(minFps);
              else if (peerRef.current?.peerId === did) screenSenderRef.current?.setMinFps(minFps);
              break;
            }
            case 'peer_orientation_changed': {
              const pid = String(msg.peerId || '');
              const newW = Number(msg.width || 0);
              const newH = Number(msg.height || 0);
              const slot = msg.slot as { slotIndex?: number; sourceId?: string; width?: number; height?: number } | null | undefined;
              if (pid && newW > 0 && newH > 0) {
                const ext = extendedSendersRef.current.get(pid);
                if (ext && slot?.sourceId) {
                  // Restart the dedicated Extend stream with the swapped WxH & freshly rotated virtual display!
                  const pInfo =
                    peersRef.current.find((p) => p.peerId === pid) ||
                    ({
                      peerId: pid,
                      deviceName: String(msg.peerName || pid),
                      os: 'android',
                      screenWidth: newW,
                      screenHeight: newH,
                    } as PeerInfo);
                  void startDedicatedExtendedStream(
                    { ...pInfo, screenWidth: newW, screenHeight: newH },
                    {
                      slotIndex: slot.slotIndex || 2,
                      sourceId: slot.sourceId,
                      width: slot.width || newW,
                      height: slot.height || newH,
                    }
                  );
                } else if (peerRef.current?.peerId === pid && screenSenderRef.current) {
                  // Primary Mirror/Extend fallback sender: swap WxH cleanly.
                  void screenSenderRef.current.start(
                    {
                      width: alignEven(Math.min(2560, Math.max(320, newW)), 320, 3840),
                      height: alignEven(Math.min(2560, Math.max(240, newH)), 240, 3840),
                      fps: settingsRef.current.fps,
                      bitrateMbps: settingsRef.current.bitrateMbps,
                      includeAudio: settingsRef.current.includeAudio,
                    },
                    sendVideoBinary,
                    setStreamStats
                  );
                }
              }
              break;
            }
            case 'kvm_focus_state': {
              if (msg.kvm && typeof (msg.kvm as { focusedDeviceId?: unknown }).focusedDeviceId === 'string') {
                setKvmFocusedDeviceId((msg.kvm as { focusedDeviceId: string }).focusedDeviceId);
              }
              break;
            }
            case 'custom_keys_state': {
              if (msg.bindings && typeof msg.bindings === 'object') {
                setCustomKeys(msg.bindings as Record<string, CustomKeyBinding>);
              }
              setLearningSlot(String(msg.learningSlot || ''));
              break;
            }
            case 'peer_stream_cleanup': {
              const deadPeerId = String(msg.peerId || '');
              if (deadPeerId) {
                const entry = extendedSendersRef.current.get(deadPeerId);
                if (entry) {
                  entry.sender.stop();
                  try { entry.ws.close(); } catch { /* ignore */ }
                  extendedSendersRef.current.delete(deadPeerId);
                }
              }
              break;
            }
            case 'pwa_stream_state': {
              const active = Boolean(msg.active);
              const cfg = {
                maxWidth: Number(msg.maxWidth || 1440),
                fps: Number(msg.fps || 60),
                quality: Number(msg.quality || 0.76),
              };
              if (active) {
                if (!pwaStreamerRef.current) pwaStreamerRef.current = new PwaScreenStreamer();
                pwaStreamerRef.current.updateConfig(cfg);
                if (!pwaStreamerRef.current.isRunning()) {
                  void pwaStreamerRef.current.start(`${HUB_WS}/ws/web?role=local_source`, cfg);
                }
              } else {
                pwaStreamerRef.current?.stop();
              }
              break;
            }
            case 'usb_role_claimed': {
              // A device claimed Host -> immediately dismiss BOTH "Tôi là Host" and "Không có mạng - Bật HotspotSync?"!
              setUsbAttachEvent(null);
              setHotspotSyncPromptOpen(false);
              hotspotPromptDismissedRef.current = true;
              if (String(msg.role || '') === 'host_by_peer') {
                setUsbModeChooserPeer(null);
              }
              break;
            }
            case 'usb_device_event': {
              const ev = msg.event as UsbAttachEvent | undefined;
              // USB/Type-C cable plugged in -> immediately hide HotspotSync prompt so devices communicate over USB!
              setHotspotSyncPromptOpen(false);
              hotspotPromptDismissedRef.current = true;
              if (ev) {
                if (msg.autoSecondary || remotePcClientRef.current?.getSession()?.connected) {
                  // Host already chosen (or Windows is already a non-Host secondary client) -> never prompt "Tôi là Host"!
                  setUsbAttachEvent(null);
                  break;
                }
                setUsbAttachEvent(ev);
                if (ev.status === 'connected') {
                  const usbPeer = peersRef.current.find((p) => p.transport === 'usb');
                  if (usbPeer) setUsbModeChooserPeer(usbPeer);
                }
              }
              break;
            }
            case 'usb_mode_chooser_prompt': {
              const usbPeer = msg.peer as PeerInfo | undefined;
              if (usbPeer) {
                setUsbAttachEvent(null);
                setHotspotSyncPromptOpen(false);
                hotspotPromptDismissedRef.current = true;
                setUsbModeChooserPeer(usbPeer);
              }
              break;
            }
            case 'become_secondary_for_host': {
              const hostIp = String(msg.hostIp || '').trim();
              const hostPort = Number(msg.hostPort || 19840) || 19840;
              const hostName = String(msg.hostName || `Host (${hostIp})`);
              const hostOs = msg.hostOs === 'windows' ? 'windows' : 'android';
              if (hostIp && remotePcClientRef.current) {
                // Stop acting as Host screen-sender so we cleanly reverse roles into Secondary Display Client!
                screenSenderRef.current?.stop();
                stopAllExtendedSenders();
                audioBridgeRef.current?.stopCapture();
                setUsbAttachEvent(null);
                setUsbModeChooserPeer(null);
                setHotspotSyncPromptOpen(false);
                hotspotPromptDismissedRef.current = true;
                videoReceiverRef.current?.reset();
                void audioBridgeRef.current?.ensurePlaybackReady();
                remotePcClientRef.current.connect({
                  hostIp,
                  port: hostPort,
                  hostName,
                  hostOs,
                  selfDeviceId: hostRef.current?.deviceId || 'win-pc',
                  selfDeviceName: hostRef.current?.deviceName || 'Windows PC',
                  selfIp: hostRef.current?.primaryIp || '127.0.0.1',
                  autoStartStream: false,
                  initialProjectMode: 'source_only',
                  maxRetries: 4,
                });
                const toastMsg = `Đã đảo vai trò Host: ${hostName} đang làm Host · Máy này kết nối làm thiết bị phụ.`;
                setInstallerToast(toastMsg);
                window.setTimeout(() => setInstallerToast((c) => (c === toastMsg ? '' : c)), 4500);
              }
              break;
            }
            case 'softap_state': {
              if (msg.softAp) setSoftApState(msg.softAp as WifiDirectApSnapshot);
              break;
            }
            case 'network_status': {
              const ext = Boolean(msg.hasExternalNetwork);
              setHasExternalNetwork(ext);
              const hasUsbOrActiveSession =
                Number(msg.usbAttachedCount || 0) > 0 ||
                peersRef.current.length > 0 ||
                Boolean(remotePcClientRef.current?.getSession()?.connected) ||
                (typeof msg.usbSessionHostRole === 'string' && msg.usbSessionHostRole !== 'none');
              if (hasUsbOrActiveSession) {
                setHotspotSyncPromptOpen(false);
                hotspotPromptDismissedRef.current = true;
              } else if (!ext && !hotspotPromptDismissedRef.current) {
                setHotspotSyncPromptOpen(true);
              } else if (ext) {
                hotspotPromptDismissedRef.current = false;
                setHotspotSyncPromptOpen(false);
              }
              break;
            }
            case 'music_all_sync_request': {
              void handleAllSyncMusicRef.current?.();
              break;
            }
            case 'acoustic_ranging_ready': {
              const sid = String(msg.sessionId || '');
              const cb = rangingReadyWaitersRef.current.get(sid);
              if (cb) {
                rangingReadyWaitersRef.current.delete(sid);
                cb(msg as unknown as AcousticRangingReadyMsg);
              }
              break;
            }
            case 'acoustic_ranging_pingpong_res': {
              const sid = String(msg.sessionId || '');
              const cb = rangingResWaitersRef.current.get(sid);
              if (cb) {
                rangingResWaitersRef.current.delete(sid);
                cb(msg as unknown as AcousticRangingResponseMsg);
              }
              break;
            }
            case 'acoustic_ranging_tdma_ready': {
              const sid = String(msg.sessionId || '');
              const devId = String(msg.deviceId || msg.fromPeerId || '');
              const key = `${sid}:${devId}`;
              const cb = rangingTdmaReadyWaitersRef.current.get(key);
              if (cb) {
                rangingTdmaReadyWaitersRef.current.delete(key);
                cb(msg as unknown as AcousticRangingTdmaReadyMsg);
              }
              break;
            }
            case 'acoustic_ranging_tdma_res': {
              const sid = String(msg.sessionId || '');
              const devId = String(msg.deviceId || msg.fromPeerId || '');
              const key = `${sid}:${devId}`;
              const cb = rangingTdmaResWaitersRef.current.get(key);
              if (cb) {
                rangingTdmaResWaitersRef.current.delete(key);
                cb(msg as unknown as AcousticRangingTdmaResMsg);
              }
              break;
            }
            case 'acoustic_ranging_tdma_go': {
              const sid = String(msg.sessionId || '');
              const slots = Array.isArray(msg.activeSlots) ? msg.activeSlots.map((n: unknown) => Number(n)) : [];
              notifyWindowsTdmaGo(sid, slots);
              break;
            }
            case 'acoustic_ranging_tdma_req': {
              const fromPeerId = String(msg.fromPeerId || '');
              if (fromPeerId) {
                void handleWindowsTdmaRangingRequest({
                  req: {
                    sessionId: String(msg.sessionId || ''),
                    slotIndex: Number(msg.slotIndex ?? 2),
                    totalSlots: Number(msg.totalSlots ?? 4),
                    slotIntervalMs: Number(msg.slotIntervalMs ?? 340),
                    chirpDurationMs: Number(msg.chirpDurationMs ?? 50),
                    fLowHz: Number(msg.fLowHz || 16500),
                    fHighHz: Number(msg.fHighHz || 20000),
                    recordAfterGoMs: Number(msg.recordAfterGoMs ?? 2000),
                  },
                  deviceId: hostDeviceIdRef.current || 'windows-host',
                  selectedMicDeviceId: spatialConfigRef.current.selectedMicDeviceId || 'default',
                  sendReply: (reply) => {
                    if (controlWsRef.current?.readyState === WebSocket.OPEN) {
                      controlWsRef.current.send(JSON.stringify({ ...reply, targetPeerId: fromPeerId }));
                    }
                  },
                  onLog: (message, data) => void window.duo?.addLog?.('info', 'audio', message, data),
                });
              }
              break;
            }
            case 'acoustic_ranging_pingpong_req': {
              const fromPeerId = String(msg.fromPeerId || '');
              if (fromPeerId) {
                void handleWindowsAcousticRangingRequest({
                  req: {
                    sessionId: String(msg.sessionId || ''),
                    fLowHz: Number(msg.fLowHz || 18000),
                    fHighHz: Number(msg.fHighHz || 20000),
                    chirpDurationMs: Number(msg.chirpDurationMs || 65),
                    pongDelayMs: Number(msg.pongDelayMs || 550),
                    recordDurationMs: Number(msg.recordDurationMs || 1550),
                  },
                  deviceId: hostDeviceIdRef.current || 'windows-host',
                  selectedMicDeviceId: spatialConfigRef.current.selectedMicDeviceId || 'default',
                  sendReply: (reply) => {
                    if (controlWsRef.current?.readyState === WebSocket.OPEN) {
                      controlWsRef.current.send(JSON.stringify({ ...reply, targetPeerId: fromPeerId }));
                    }
                  },
                  onLog: (message, data) => void window.duo?.addLog?.('info', 'audio', message, data),
                });
              }
              break;
            }
            case 'spatial_calibration_sweep': {
              const durationMs = Math.max(300, Math.min(3000, Number(msg.durationMs || 1200)));
              const fStartHz = Number(msg.fStartHz || 200);
              const fEndHz = Number(msg.fEndHz || 8000);
              const levelDb = Number(msg.levelDb ?? -14);
              const sr = 48000;
              const samples = generateLogSineSweep(sr, durationMs / 1000, fStartHz, fEndHz, levelDb, 0);
              if (!syncMusicEngineRef.current) {
                syncMusicEngineRef.current = new SyncMusicEngine();
              }
              const nowUs = syncMusicEngineRef.current.hostNowUs();
              const reqStartUs = Number(msg.scheduledStartHostUs || 0);
              const scheduledStart =
                reqStartUs > nowUs - 500_000 && reqStartUs < nowUs + 5_000_000 ? reqStartUs : nowUs + 60_000;
              void syncMusicEngineRef.current.playScheduledSweep({
                samples,
                sampleRate: sr,
                scheduledStartHostUs: scheduledStart,
                bypassLimiter: msg.bypassLimiter !== false,
              });
              break;
            }
            default:
              break;
          }
        } catch {
          // ignore
        }
      };

      cws.onclose = () => {
        if (alive) setTimeout(connectWs, 1200);
      };

      const vws = new WebSocket(`${HUB_WS}/ws/video?role=local`);
      vws.binaryType = 'arraybuffer';
      videoWsRef.current = vws;
      vws.onmessage = (ev) => {
        if (ev.data instanceof ArrayBuffer) {
          videoReceiverRef.current?.handleBinaryMessage(ev.data);
        }
      };

      const aws = new WebSocket(`${HUB_WS}/ws/audio?role=local`);
      aws.binaryType = 'arraybuffer';
      audioWsRef.current = aws;
      aws.onmessage = (ev) => {
        if (ev.data instanceof ArrayBuffer) {
          void audioBridgeRef.current?.handleIncomingAudio(ev.data, setAudioLevel);
        }
      };
    };

    connectWs();

    // RTT ping + Continuous Multi-Room Hi-Res Audio Sync Beacon (every 2s!)
    const syncInterval = window.setInterval(() => {
      if (peerRef.current && controlWsRef.current?.readyState === WebSocket.OPEN) {
        controlWsRef.current.send(JSON.stringify({ type: 'ping', t: Date.now() }));
      }
      const el = audioElRef.current;
      const track = currentTrackRef.current;
      // Legacy 750ms sync beacon only when fallback MediaPlayer path is used (SyncMusicEngine uses PTP+DUOS sample lock)
      if (
        track &&
        isPlayingRef.current &&
        !syncMusicEngineRef.current?.hasLoadedTrack(track.id) &&
        (outputTargetRef.current === 'both' || outputTargetRef.current === 'android')
      ) {
        let posMs = 0;
        if (outputTargetRef.current === 'both' && el && !el.paused) {
          posMs = Math.round(el.currentTime * 1000);
        } else if (syncPlaybackOriginRef.current && syncPlaybackOriginRef.current.trackId === track.id) {
          posMs =
            syncPlaybackOriginRef.current.startPosMs +
            Math.max(0, Date.now() - syncPlaybackOriginRef.current.startServerMs);
        } else {
          posMs = Math.round((el?.currentTime || 0) * 1000);
        }
        sendControl({
          type: 'music_sync_beacon',
          trackId: track.id,
          source: track.source,
          playing: true,
          positionMs: posMs,
          serverNow: Date.now(),
          broadcast: true,
        });
      }
    }, 750);

    const adbInterval = window.setInterval(() => {
      void refreshAdb();
      void refreshAuthState();
    }, 5000);

    return () => {
      alive = false;
      clearInterval(syncInterval);
      clearInterval(adbInterval);
      screenSenderRef.current?.stop();
      pwaStreamerRef.current?.stop();
      for (const entry of extendedSendersRef.current.values()) {
        entry.sender.stop();
        try { entry.ws.close(); } catch { /* ignore */ }
      }
      extendedSendersRef.current.clear();
      receiver.destroy();
      remoteClient.disconnect();
      bridge.stopCapture();
      bridge.stopPlayback();
      syncMusicEngineRef.current?.dispose();
      syncMusicEngineRef.current = null;
      controlWsRef.current?.close();
      videoWsRef.current?.close();
      audioWsRef.current?.close();
    };
  }, [refreshAdb, refreshAuthState, sendAudioBinary, sendControl, startWindowsToAndroid]);

  useEffect(() => {
    if (canvasRef.current && videoReceiverRef.current) {
      videoReceiverRef.current.attach(
        canvasRef.current,
        (stats) => {
          if (directionRef.current !== 'android_to_win' && !remotePcClientRef.current?.getSession()?.connected) return;
          if (!telemetryRef.current.active && stats.fps <= 0) return;
          setTelemetry((prev) => ({
            ...prev,
            active: true,
            direction: 'android_to_win',
            width: stats.width,
            height: stats.height,
            fps: stats.fps,
            bitrateMbps: stats.bitrateMbps,
            encoderLabel: stats.encoderLabel,
          }));
        },
        () => {
          if (remotePcClientRef.current?.getSession()?.connected) {
            remotePcClientRef.current.requestKeyframe();
          } else {
            sendControl({ type: 'request_keyframe' });
          }
        }
      );
    }
  }, [section, sendControl]);

  const allTracks = [...windowsTracks, ...androidTracks, ...(remotePcSession?.remoteTracks || [])];

  const playTrack = useCallback(
    async (track: MusicTrack, targetOverride?: AudioOutputTarget) => {
      // Strict mutual exclusion: immediately stop any active All-Apps live capture before starting Library playback!
      liveCaptureOpGenRef.current++;
      if (liveWinCaptureActiveRef.current || liveBridgeDirectionRef.current !== 'off') {
        liveWinCaptureActiveRef.current = false;
        void window.duo?.stopNativeAudioCapture?.();
        audioBridgeRef.current?.stopCapture();
        audioBridgeRef.current?.stopPlayback();
        liveBridgeDirectionRef.current = 'off';
        setLiveBridgeDirection('off');
        setAudioLevel(0);
        sendControl({ type: 'audio_bridge_stop', broadcast: true });
      }

      const target = targetOverride || outputTargetRef.current;
      setCurrentTrack(track);
      setPositionSec(0);
      setIsPlaying(true);

      // Predictive pre-cache current track + next 2 tracks on ALL connected receivers (Windows & Android libraries)!
      const libPool = track.source === 'android' ? androidTracks : windowsTracks;
      const idx = libPool.findIndex((t) => t.id === track.id);
      if (idx >= 0) {
        const upcomingIds = libPool.slice(idx, idx + 3).map((t) => t.id);
        void window.duo?.precacheMusic(upcomingIds);
      }

      const el = audioElRef.current;
      // Use PCM transcoded stream for .dsf/.dff DSD tracks on Windows Chromium; lossless native stream for FLAC/WAV/etc.
      const rawPath = track.isDsd && track.pcmStreamPath ? track.pcmStreamPath : track.streamPath;
      const localUrl = rawPath.startsWith('http://') || rawPath.startsWith('https://') ? rawPath : `${HUB_HTTP}${rawPath}`;

      // Pause legacy <audio> first & engage Sample-Accurate Sub-Millisecond Sync Engine (AudioWorklet + DUOS PTP PCM)!
      if (el) el.pause();
      if (!syncMusicEngineRef.current) {
        syncMusicEngineRef.current = new SyncMusicEngine();
      }
      // Ensure PC Worklet + all Android peers immediately receive current spatial delay/gain before beat 1!
      applySpatialConfigToEngine(spatialConfig, { delayImmediate: true, persist: false });
      const playLocal = target === 'windows' || target === 'both';
      const broadcastRemote = target === 'android' || target === 'both';
      const usedSampleSync = await syncMusicEngineRef.current.playTrack({
        url: localUrl,
        trackId: track.id,
        title: track.title,
        artist: track.artist,
        source: track.source,
        ext: track.ext,
        formatBadge: track.formatBadge || track.ext.replace(/^\./, '').toUpperCase(),
        startPositionMs: 0,
        playLocal,
        broadcastRemote,
        volume,
        sendAudioBinary,
        sendControl,
        onProgress: (tel) => {
          setPositionSec(tel.positionSec);
          if (tel.durationSec > 0) setDurationSec(tel.durationSec);
          setAudioLevel(tel.playing ? (tel.audioLevel ?? 0) : 0);
          setMusicSyncTelemetry(tel);
        },
        onEnded: () => skipTrackRef.current(1),
      });

      if (usedSampleSync) {
        if (!broadcastRemote) {
          sendControl({ type: 'music_control', action: 'pause', broadcast: true });
        }
        return;
      }

      if (target === 'android' || target === 'both') {
        // Pre-load local audio element and wait for canplay (max 1000ms) so Windows starts advancing on beat 1!
        if (target === 'both' && el) {
          el.pause();
          el.preload = 'auto';
          el.src = localUrl;
          el.volume = volume;
          el.currentTime = 0;
          el.load();
          if (el.readyState < 2) {
            await new Promise<void>((resolve) => {
              const done = () => {
                el.removeEventListener('canplay', done);
                el.removeEventListener('error', done);
                resolve();
              };
              el.addEventListener('canplay', done, { once: true });
              el.addEventListener('error', done, { once: true });
              window.setTimeout(done, 1000);
            });
          }
        }
        const { startAtServerMs } = await window.duo.syncPlayMusic({
          trackId: track.id,
          source: track.source,
          streamPath: track.streamPath,
          positionMs: 0,
          qualityMode,
          volume,
        });
        syncPlaybackOriginRef.current = { trackId: track.id, startPosMs: 0, startServerMs: startAtServerMs };

        if (target === 'both' && el) {
          const waitMs = Math.max(0, startAtServerMs - Date.now());
          setTimeout(() => {
            if (currentTrackRef.current?.id === track.id && isPlayingRef.current) {
              void el.play();
            }
          }, waitMs);
        } else if (el) {
          el.pause();
        }
      } else if (el) {
        el.src = localUrl;
        el.volume = volume;
        void el.play();
        sendControl({ type: 'music_control', action: 'pause', broadcast: true });
      }
    },
    [androidTracks, qualityMode, sendControl, volume, windowsTracks]
  );

  const togglePlay = () => {
    if (!currentTrack) return;
    const next = !isPlaying;
    setIsPlaying(next);
    if (!next) setAudioLevel(0);
    const sse = syncMusicEngineRef.current;
    if (sse && sse.hasLoadedTrack(currentTrack.id)) {
      if (next) {
        // Strict mutual exclusion on resume + automatic All Sync across all speakers!
        if (liveWinCaptureActiveRef.current || liveBridgeDirectionRef.current !== 'off') {
          liveCaptureOpGenRef.current++;
          liveWinCaptureActiveRef.current = false;
          void window.duo?.stopNativeAudioCapture?.();
          audioBridgeRef.current?.stopCapture();
          liveBridgeDirectionRef.current = 'off';
          setLiveBridgeDirection('off');
          sendControl({ type: 'audio_bridge_stop', broadcast: true });
        }
        sse.resume();
        void handleAllSyncMusicRef.current?.();
      } else {
        sse.pause();
      }
      return;
    }
    const el = audioElRef.current;
    if (outputTarget === 'windows' || outputTarget === 'both') {
      if (el) {
        if (next) void el.play();
        else el.pause();
      }
    }
    if (outputTarget === 'android' || outputTarget === 'both') {
      if (next) {
        const resumeMs = Math.round(positionSec * 1000);
        void window.duo
          .syncPlayMusic({
            trackId: currentTrack.id,
            source: currentTrack.source,
            streamPath: currentTrack.streamPath,
            positionMs: resumeMs,
            qualityMode,
            volume,
          })
          .then(({ startAtServerMs }) => {
            syncPlaybackOriginRef.current = {
              trackId: currentTrack.id,
              startPosMs: resumeMs,
              startServerMs: startAtServerMs,
            };
            void handleAllSyncMusicRef.current?.();
          });
      } else {
        sendControl({ type: 'music_control', action: 'pause', broadcast: true });
      }
    }
  };

  const skipTrack = (delta: number) => {
    if (allTracks.length === 0) return;
    const idx = currentTrack
      ? allTracks.findIndex((t) => t.id === currentTrack.id && t.source === currentTrack.source)
      : -1;
    const nextIdx = (idx + delta + allTracks.length) % allTracks.length;
    void playTrack(allTracks[nextIdx]);
  };
  playTrackRef.current = playTrack;
  skipTrackRef.current = skipTrack;
  togglePlayRef.current = togglePlay;

  const handleSeek = (sec: number) => {
    setPositionSec(sec);
    if (currentTrack && syncMusicEngineRef.current?.hasLoadedTrack(currentTrack.id)) {
      syncMusicEngineRef.current.seekTo(sec);
      return;
    }
    if (currentTrack) {
      syncPlaybackOriginRef.current = {
        trackId: currentTrack.id,
        startPosMs: Math.round(sec * 1000),
        startServerMs: Date.now(),
      };
    }
    if (audioElRef.current && (outputTarget === 'windows' || outputTarget === 'both')) {
      audioElRef.current.currentTime = sec;
    }
    if (outputTarget === 'android' || outputTarget === 'both') {
      sendControl({
        type: 'music_control',
        action: 'seek',
        positionMs: Math.round(sec * 1000),
        serverNow: Date.now(),
        broadcast: true,
      });
    }
  };
  handleSeekRef.current = handleSeek;

  // Windows System Media Transport Controls (SMTC / Lockscreen & Notification Music Overlay)
  useEffect(() => {
    if (typeof navigator === 'undefined' || !('mediaSession' in navigator)) return;
    const ms = navigator.mediaSession;
    if (!currentTrack) {
      ms.playbackState = 'none';
      return;
    }
    try {
      if (typeof MediaMetadata !== 'undefined') {
        ms.metadata = new MediaMetadata({
          title: currentTrack.title || 'DUO Music',
          artist: currentTrack.artist || 'DUO Studio',
          album: currentTrack.album || currentTrack.formatBadge || 'DUO Remote Audio',
        });
      }
      ms.playbackState = isPlaying ? 'playing' : 'paused';
      ms.setActionHandler('play', () => {
        if (!isPlaying) togglePlayRef.current();
      });
      ms.setActionHandler('pause', () => {
        if (isPlaying) togglePlayRef.current();
      });
      ms.setActionHandler('previoustrack', () => skipTrackRef.current(-1));
      ms.setActionHandler('nexttrack', () => skipTrackRef.current(1));
      ms.setActionHandler('seekto', (details) => {
        if (typeof details.seekTime === 'number') handleSeekRef.current(details.seekTime);
      });
    } catch {
      // ignore unsupported MediaSession handlers
    }
  }, [currentTrack, isPlaying]);

  const handleVolumeChange = (v: number) => {
    setVolume(v);
    syncMusicEngineRef.current?.setVolume(v);
    if (audioElRef.current) audioElRef.current.volume = v;
    audioBridgeRef.current?.setPlaybackVolume(v);
    sendControl({ type: 'music_control', action: 'volume', volume: v, broadcast: true });
  };

  const handleSetSourceWinVolume = (pct: number) => {
    const clamped = Math.max(0, Math.min(100, Math.round(pct)));
    localVolWriteTsRef.current.win = Date.now();
    setSourceWinVolume(clamped);
    setSourceWinMuted(clamped === 0);
    sendControl({ type: 'source_volume', target: 'windows', action: 'set', level: clamped });
  };

  const handleToggleSourceWinMute = () => {
    const nextMute = !sourceWinMuted;
    localVolWriteTsRef.current.win = Date.now();
    setSourceWinMuted(nextMute);
    sendControl({ type: 'source_volume', target: 'windows', action: 'mute', muted: nextMute });
  };

  const handleSetPeerVolume = (peerId: string, pct: number) => {
    const clamped = Math.max(0, Math.min(100, Math.round(pct)));
    localVolWriteTsRef.current.peers[peerId] = Date.now();
    setPeerVolumes((prev) => ({ ...prev, [peerId]: { level: clamped, muted: clamped === 0 } }));
    sendControl({
      type: 'source_volume',
      target: 'android',
      targetPeerId: peerId,
      action: 'set',
      level: clamped,
    });
  };

  const handleTogglePeerMute = (peerId: string) => {
    const cur = peerVolumes[peerId];
    const pObj = peersRef.current.find((x) => x.peerId === peerId);
    const prevMuted = cur ? cur.muted : Boolean(pObj?.volumeMuted);
    const prevLevel = cur ? cur.level : (pObj?.volumeLevel ?? 80);
    const nextMuted = !prevMuted;
    localVolWriteTsRef.current.peers[peerId] = Date.now();
    setPeerVolumes((prev) => ({ ...prev, [peerId]: { level: prevLevel, muted: nextMuted } }));
    sendControl({
      type: 'source_volume',
      target: 'android',
      targetPeerId: peerId,
      action: 'mute',
      muted: nextMuted,
    });
  };

  const handleSetAllVolumes = (pct: number) => {
    const clamped = Math.max(0, Math.min(100, Math.round(pct)));
    const nowMs = Date.now();
    localVolWriteTsRef.current.all = nowMs;
    localVolWriteTsRef.current.win = nowMs;
    setSourceWinVolume(clamped);
    setSourceWinMuted(clamped === 0);
    setPeerVolumes((prev) => {
      const next: PeerVolumeMap = { ...prev };
      for (const p of peersRef.current) {
        localVolWriteTsRef.current.peers[p.peerId] = nowMs;
        next[p.peerId] = { level: clamped, muted: clamped === 0 };
      }
      return next;
    });
    sendControl({ type: 'source_volume', target: 'all', action: 'set', level: clamped });
  };

  const handleToggleAllMute = (muted: boolean) => {
    const nowMs = Date.now();
    localVolWriteTsRef.current.all = nowMs;
    localVolWriteTsRef.current.win = nowMs;
    setSourceWinMuted(muted);
    setPeerVolumes((prev) => {
      const next: PeerVolumeMap = { ...prev };
      for (const p of peersRef.current) {
        localVolWriteTsRef.current.peers[p.peerId] = nowMs;
        const curLvl = prev[p.peerId]?.level ?? p.volumeLevel ?? 80;
        next[p.peerId] = { level: curLvl, muted };
      }
      return next;
    });
    sendControl({ type: 'source_volume', target: 'all', action: 'mute', muted });
  };

  const handleOutputChange = (target: AudioOutputTarget) => {
    setOutputTarget(target);
    outputTargetRef.current = target;
    if (currentTrack && syncMusicEngineRef.current?.hasLoadedTrack(currentTrack.id)) {
      syncMusicEngineRef.current.setOutputRouting(
        target === 'windows' || target === 'both',
        target === 'android' || target === 'both'
      );
      return;
    }
    if (currentTrack && isPlaying) {
      void playTrack(currentTrack, target);
    }
  };

  const handleToggleLiveBridge = async (dir: LiveAudioDirection) => {
    if (dir === 'off' || liveBridgeDirectionRef.current === dir) {
      liveCaptureOpGenRef.current++;
      liveWinCaptureActiveRef.current = false;
      void window.duo?.stopNativeAudioCapture?.();
      audioBridgeRef.current?.stopCapture();
      audioBridgeRef.current?.stopPlayback();
      sendControl({ type: 'audio_bridge_stop', broadcast: true });
      liveBridgeDirectionRef.current = 'off';
      setLiveBridgeDirection('off');
      setAudioLevel(0);
      return;
    }

    // Strict mutual exclusion: pause Library music before engaging Live All-Apps Audio Bridge!
    syncMusicEngineRef.current?.pause();
    if (audioElRef.current) audioElRef.current.pause();
    setIsPlaying(false);

    const myOp = ++liveCaptureOpGenRef.current;
    liveWinCaptureActiveRef.current = false;
    void window.duo?.stopNativeAudioCapture?.();
    audioBridgeRef.current?.stopCapture();
    audioBridgeRef.current?.stopPlayback();

    if (dir === 'win_to_android') {
      try {
        liveBridgeDirectionRef.current = 'win_to_android';
        setLiveBridgeDirection('win_to_android');
        // Prefer Windows Pre-Master-Volume WASAPI Process Loopback so muting/lowering Host PC volume
        // NEVER silences or drags down the volume of connected Android/PC devices!
        const nat = await window.duo?.startNativeAudioCapture?.().catch(() => ({ ok: false }));
        if (myOp !== liveCaptureOpGenRef.current) {
          if (nat?.ok) void window.duo?.stopNativeAudioCapture?.();
          return;
        }
        if (!nat?.ok) {
          await audioBridgeRef.current?.startCapture(sendAudioBinary, setAudioLevel);
          if (myOp !== liveCaptureOpGenRef.current) {
            audioBridgeRef.current?.stopCapture();
            return;
          }
        }
        liveWinCaptureActiveRef.current = true;
        sendControl({
          type: 'audio_bridge_start',
          direction: 'win_to_android',
          sampleRate: 48000,
          channels: 2,
          broadcast: true,
        });
        applySpatialConfigToEngine(spatialConfig, { delayImmediate: true, persist: false });
        sendControl({ type: 'ptp_burst_sync', broadcast: true });
      } catch (err) {
        console.error('[DUO] Failed to start Windows audio bridge:', err);
        if (myOp === liveCaptureOpGenRef.current) {
          liveWinCaptureActiveRef.current = false;
          liveBridgeDirectionRef.current = 'off';
          setLiveBridgeDirection('off');
        }
      }
    } else {
      await audioBridgeRef.current?.ensurePlaybackReady();
      if (myOp !== liveCaptureOpGenRef.current) return;
      liveBridgeDirectionRef.current = 'android_to_win';
      sendControl({ type: 'audio_bridge_start', direction: 'android_to_win', sampleRate: 48000, channels: 2 });
      setLiveBridgeDirection('android_to_win');
    }
  };

  const startDedicatedExtendedStream = async (
    targetPeer: PeerInfo,
    slot: { slotIndex: number; sourceId: string; width?: number; height?: number }
  ) => {
    // Serialize Electron getDisplayMedia acquisition so Display #2, #3, #4 NEVER cross-capture each other!
    const run = async () => {
      stopExtendedSender(targetPeer.peerId);
      await window.duo.enqueueDisplayCaptureSource(slot.sourceId);
      const extWs = new WebSocket(`${HUB_WS}/ws/video?role=local&peerId=${encodeURIComponent(targetPeer.peerId)}`);
      extWs.binaryType = 'arraybuffer';
      await new Promise<void>((resolve) => {
        extWs.onopen = () => resolve();
        extWs.onerror = () => resolve();
        setTimeout(() => resolve(), 1500);
      });
      const extSender = new WindowsScreenSender();
      const cfg = settingsRef.current;
      const targetW = alignEven(Math.min(2560, Math.max(640, slot.width || targetPeer.screenWidth || 1920)), 320, 3840);
      const targetH = alignEven(Math.min(2560, Math.max(480, slot.height || targetPeer.screenHeight || 1080)), 240, 3840);
      extendedSendersRef.current.set(targetPeer.peerId, { sender: extSender, ws: extWs });
      try {
        await extSender.start(
          {
            width: targetW,
            height: targetH,
            fps: cfg.fps,
            bitrateMbps: cfg.bitrateMbps,
            includeAudio: false,
            minFps: displayNodes.find((n) => n.deviceId === targetPeer.peerId)?.minFps ?? 0,
            // Dedicated Extend uses 60Hz zero-lag overlay arrow cursor (fixes invisible cursor on MNA-AL00 & rotated VDD!)
            cursorMode: 'never',
          },
          (buf) => {
            if (extWs.readyState === WebSocket.OPEN) extWs.send(buf);
          },
          (stats) => {
            if (peerRef.current?.peerId === targetPeer.peerId && directionRef.current === 'win_to_android') {
              setTelemetry((prev) => ({
                ...prev,
                active: true,
                direction: 'win_to_android',
                width: stats.width,
                height: stats.height,
                fps: stats.fps,
                bitrateMbps: stats.bitrateMbps,
                encoderLabel: `Display #${slot.slotIndex} · ${stats.encoderLabel}`,
              }));
            }
          }
        );
        sendControl({
          type: 'stream_status',
          targetPeerId: targetPeer.peerId,
          active: true,
          direction: 'win_to_android',
          width: targetW,
          height: targetH,
          fps: cfg.fps,
          bitrateMbps: cfg.bitrateMbps,
          displayMode: 'extend',
          displaySlot: slot.slotIndex,
        });
      } catch (err) {
        console.error('[DUO] Extended monitor stream error:', err);
        void window.duo?.addLog?.(
          'error',
          'project',
          `Extended monitor stream error: ${err instanceof Error ? err.message : String(err)}`
        );
        stopExtendedSender(targetPeer.peerId);
      }
      const refreshed = await window.duo.getDisplays();
      setDisplays(refreshed);
    };

    const next = captureQueueLockRef.current.then(run, run);
    captureQueueLockRef.current = next.catch(() => {});
    await next;
  };

  const handleAssignExtended = async (
    targetPeer: PeerInfo,
    mode: 'mirror' | 'extend',
    pos: ExtendedPosition = projectPositionRef.current
  ) => {
    const slot = await window.duo.assignExtendedDisplay({
      peerId: targetPeer.peerId,
      peerName: targetPeer.deviceName,
      mode,
      width: targetPeer.screenWidth,
      height: targetPeer.screenHeight,
      position: pos,
    });
    await refreshVddStatus();

    if (mode === 'mirror') {
      stopExtendedSender(targetPeer.peerId);
      if (slot?.sourceId) {
        setSelectedDisplayId(slot.sourceId);
        await window.duo.selectDisplay(slot.sourceId);
      }
      if (telemetry.active && telemetry.direction === 'win_to_android') {
        void startWindowsToAndroid();
      }
      return;
    }

    if (slot?.sourceId) {
      await startDedicatedExtendedStream(targetPeer, slot);
    } else {
      setVddAlert(t.vddNeededHint);
      setProjectDrawerOpen(true);
    }
  };

  // True Windows Win+P 4-Mode Project Controller (uses Win32 SetDisplayConfig + Real OS Monitors!)
  const handleApplyProjectMode = async (
    mode: ProjectMode,
    dirOverride?: StreamDirection,
    targetPeerOverride?: PeerInfo | null,
    posOverride?: ExtendedPosition
  ) => {
    const targetDir = dirOverride || projectDirectionRef.current;
    const targetPeer = targetPeerOverride ?? peerRef.current;
    const pos = posOverride || projectPositionRef.current;

    directionRef.current = targetDir;
    setProjectDirection(targetDir);
    setProjectMode(mode);
    setDirection(targetDir);
    setVddAlert('');
    if (targetPeer) {
      if (mode === 'source_only') {
        clearDeviceLoading(targetPeer.peerId, true);
      } else {
        markDeviceLoading(targetPeer.peerId, mode, targetPeer);
      }
      setDisplayNodes((prev) =>
        prev.map((n) => (n.deviceId === targetPeer.peerId ? { ...n, mode } : n))
      );
      setPeers((prev) =>
        prev.map((p) => (p.peerId === targetPeer.peerId ? { ...p, projectMode: mode } : p))
      );
    }

    if (!targetPeer) {
      await window.duo?.disablePrimaryBlank();
      if (mode === 'source_only') {
        stopStream(false);
        return;
      }
      // If no peer connected yet, auto-invite the nearest online Android device and apply Project immediately!
      const candidate = discoveredDevices.find((d) => d.online && d.os === 'android');
      if (candidate) {
        pendingProjectRef.current = { mode, dir: targetDir, pos };
        void window.duo?.addLog?.('info', 'project', `Auto-inviting ${candidate.name} (${candidate.ip}) for Project ${mode}`);
        await window.duo.inviteDevice(candidate.ip, candidate.id);
      }
      return;
    }

    const res = await window.duo.setProjectMode({
      peerId: targetPeer.peerId,
      peerName: targetPeer.deviceName,
      mode,
      direction: targetDir,
      width: targetPeer.screenWidth,
      height: targetPeer.screenHeight,
      position: pos,
    });
    await refreshVddStatus();

    sendControl({
      type: 'project_mode_state',
      mode,
      direction: targetDir,
      targetPeerId: targetPeer.peerId,
      position: pos,
    });

    if (targetDir === 'win_to_android') {
      sendControl({ type: 'set_android_screen_blank', blank: false, targetPeerId: targetPeer.peerId });

      if (mode !== 'second_only') {
        setPendingSecondOnlyConfirm(null);
      }

      if (mode === 'source_only' || mode === 'kvm') {
        stopExtendedSender(targetPeer.peerId);
        const hasOtherMirrorPeers = peersRef.current.some(
          (p) => p.peerId !== targetPeer.peerId && (p.projectMode === 'duplicate' || p.projectMode === 'second_only')
        );
        if (!hasOtherMirrorPeers) {
          screenSenderRef.current?.stop();
          if (liveBridgeDirection !== 'win_to_android') {
            audioBridgeRef.current?.stopCapture();
          }
        }
        if (extendedSendersRef.current.size === 0 && !hasOtherMirrorPeers) {
          setTelemetry((prev) => ({ ...prev, active: false, direction: null, fps: 0, bitrateMbps: 0 }));
        }
        sendControl({ type: 'stream_stop', targetPeerId: targetPeer.peerId });
        if (mode === 'kvm') {
          window.setTimeout(() => clearDeviceLoading(targetPeer.peerId, true), 650);
        } else {
          clearDeviceLoading(targetPeer.peerId, true);
        }
        return;
      }

      if (mode === 'duplicate' || mode === 'second_only') {
        stopExtendedSender(targetPeer.peerId);
        if (res?.slot?.sourceId) {
          setSelectedDisplayId(res.slot.sourceId);
          await window.duo.selectDisplay(res.slot.sourceId);
        }
        openDisplayOrMinimalOverlay(
          'project',
          mode === 'duplicate'
            ? `Đang nhân bản màn hình sang ${targetPeer.deviceName}`
            : `Đang chiếu chỉ màn phụ sang ${targetPeer.deviceName}`
        );
        // Force fresh capture restart so switching between modes always sends immediate SPS/PPS + keyframe
        // to the newly attached peer SurfaceView (prevents black/stuck decoder on second_only).
        lastWinStartTsRef.current = 0;
        await startWindowsToAndroid();
        screenSenderRef.current?.requestKeyframe();
        if (mode === 'second_only') {
          setPendingSecondOnlyConfirm({
            peerId: targetPeer.peerId,
            peerName: targetPeer.deviceName,
            direction: 'win_to_android',
            peerFrameReady: false,
          });
        }
        return;
      }

      if (mode === 'extend') {
        if (!res?.slot?.sourceId) {
          void window.duo?.addLog?.('warn', 'project', 'Extend requires Virtual Display Driver (MttVDD) — launching 1-click installer');
          setVddAlert(t.vddNeededHint);
          setProjectDrawerOpen(true);
          openDisplayOrMinimalOverlay('project', 'Đang cài trình điều khiển màn hình ảo cho Extend...');
          if (!autoPromptedVddRef.current && window.duo?.installVddDriver) {
            autoPromptedVddRef.current = true;
            setInstallingVdd(true);
            const drvRes = await window.duo.installVddDriver(4);
            setInstallingVdd(false);
            if (drvRes.status) setVddStatus(drvRes.status);
            if (drvRes.ok && (drvRes.status?.osDisplayCount || 0) >= 2) {
              await handleApplyProjectMode('extend', targetDir, targetPeer, pos);
              return;
            }
          }
          await startWindowsToAndroid();
          return;
        }
        void window.duo?.addLog?.('info', 'project', `Extend active on ${res.slot.label || `Display #${res.slot.slotIndex}`}`);
        const hasOtherMirror = peersRef.current.some(
          (p) => p.peerId !== targetPeer.peerId && (p.projectMode === 'duplicate' || p.projectMode === 'second_only')
        );
        if (!hasOtherMirror) {
          screenSenderRef.current?.stop();
          if (liveBridgeDirection !== 'win_to_android') {
            audioBridgeRef.current?.stopCapture();
          }
        }
        audioBridgeRef.current?.stopPlayback();
        openDisplayOrMinimalOverlay('project', `Đang mở rộng màn hình sang ${targetPeer.deviceName}`);
        await startDedicatedExtendedStream(targetPeer, res.slot);
        return;
      }
    } else {
      // Source is Android -> Projecting to Windows PC as Second Screen!
      await window.duo.disablePrimaryBlank();
      if (mode !== 'second_only') {
        setPendingSecondOnlyConfirm(null);
      }

      if (mode === 'source_only' || mode === 'kvm') {
        sendControl({ type: 'set_android_screen_blank', blank: false, targetPeerId: targetPeer.peerId });
        stopStream(true);
        return;
      }

      openDisplayOrMinimalOverlay('control');
      sendControl({ type: 'set_android_screen_blank', blank: false, targetPeerId: targetPeer.peerId });
      startAndroidToWindows();
      if (mode === 'second_only') {
        setPendingSecondOnlyConfirm({
          peerId: targetPeer.peerId,
          peerName: targetPeer.deviceName,
          direction: 'android_to_win',
          peerFrameReady: false,
        });
      }
    }
  };
  applyProjectModeRef.current = handleApplyProjectMode;

  useEffect(() => {
    const unsubDrawer = window.duo?.onToggleProjectDrawer?.(() => {
      setProjectDrawerOpen((v) => !v);
    });
    const unsubCurtain = window.duo?.onProjectCurtainRestored?.((payload) => {
      setProjectMode('duplicate');
      sendControl({
        type: 'project_mode_state',
        mode: 'duplicate',
        direction: 'win_to_android',
        targetPeerId: payload?.peerId || peerRef.current?.peerId,
      });
    });
    const unsubOffer = window.duo?.onIncomingInstallerOffer?.((offer) => {
      if (offer?.offerId) {
        setIncomingInstallerOffer(offer);
        setInstallerProgress(null);
      }
    });
    const unsubProg = window.duo?.onInstallerDownloadProgress?.((prog) => {
      setInstallerProgress(prog);
      if (prog.status === 'declined') {
        setIncomingInstallerOffer(null);
        setInstallerProgress(null);
      } else if (prog.status === 'done') {
        setTimeout(() => {
          setIncomingInstallerOffer(null);
          setInstallerProgress(null);
        }, 2600);
      }
    });
    return () => {
      unsubDrawer?.();
      unsubCurtain?.();
      unsubOffer?.();
      unsubProg?.();
    };
  }, [sendControl]);

  const handleRotateControlled = () => {
    if (direction === 'android_to_win' && peer) {
      sendControl({ type: 'rotate_screen', targetPeerId: peer.peerId, rotation: 'next' });
    } else {
      void window.duo.rotateWindowsDisplay('next');
    }
  };

  const handleLaunchDirection = (dir: StreamDirection, peerId?: string) => {
    if (peerId && peerId !== peerRef.current?.peerId) {
      void window.duo.setActivePeer(peerId);
    }
    directionRef.current = dir;
    setDirection(dir);
    openDisplayOrMinimalOverlay(dir === 'android_to_win' ? 'control' : 'project');
    setTimeout(() => handleStartStream(dir), 60);
  };

  // Unified, deduplicated Super Device list (USB 0ms -> LAN -> VPN -> Internet RDP/DUO -> Standby)
  const superDevices = useMemo(() => {
    const hiddenSet = new Set(hiddenSuperDeviceIds.map((s) => s.trim().toLowerCase()).filter(Boolean));
    const built = buildWindowsSuperDevices({
      peers,
      adbDevices,
      discoveredDevices,
      accountDevices: accountSync?.devices || [],
      displayNodes,
      remotePcHostIp: remotePcSession?.hostIp,
      remotePcHostName: remotePcSession?.hostName,
      remotePcConnected: Boolean(remotePcSession?.connected),
      remotePcRttMs: remotePcSession?.rttMs,
      selfDeviceId: host?.deviceId,
      selfDeviceName: host?.deviceName,
      selfIps: host?.ips || [],
    });
    if (hiddenSet.size === 0) return built;
    return built.filter((n) => {
      if (n.connected) return true;
      const keys = [n.key, n.canonicalPeerId, n.hardwareSerial, n.lanIp]
        .filter(Boolean)
        .map((s) => String(s).trim().toLowerCase());
      return !keys.some((k) => hiddenSet.has(k));
    });
  }, [
    peers,
    adbDevices,
    discoveredDevices,
    accountSync?.devices,
    displayNodes,
    hiddenSuperDeviceIds,
    remotePcSession?.hostIp,
    remotePcSession?.hostName,
    remotePcSession?.connected,
    remotePcSession?.rttMs,
    host?.deviceId,
    host?.deviceName,
    host?.ips,
  ]);

  // Auto-fulfill smart connect/extend the instant a woken/invited/USB-bridged Android peer connects!
  useEffect(() => {
    const pending = pendingSmartControlRef.current;
    if (!pending) return;
    if (Date.now() > pending.expiresAt) {
      pendingSmartControlRef.current = null;
      setSuperConnectingKey(null);
      setSuperStatusHint('');
      return;
    }
    const matched = peers.find((p) => {
      if (pending.matchPeerId && p.peerId === pending.matchPeerId) return true;
      if (pending.matchIp && p.remoteIp === pending.matchIp) return true;
      if (
        pending.matchName &&
        p.deviceName.trim().toLowerCase() === pending.matchName.trim().toLowerCase()
      ) {
        return true;
      }
      if (pending.matchIp === 'usb' && p.transport === 'usb') return true;
      return false;
    });
    if (!matched) return;
    pendingSmartControlRef.current = null;
    setSuperConnectingKey(null);
    setSuperStatusHint('');
    void window.duo.setActivePeer(matched.peerId);
    if (pending.action === 'extend') {
      void handleApplyProjectMode('extend', 'win_to_android', matched);
    } else {
      handleLaunchDirection('android_to_win', matched.peerId);
    }
  }, [peers]);

  // Zero-question 1-tap / drag-to-center Smart Auto-Connect on Windows:
  // Automatically selects fastest & smoothest route: USB 0ms -> LAN -> Direct VPN -> Internet RDP / DUO!
  const handleSmartConnectDevice = async (
    node: SuperDeviceNode,
    action: 'control' | 'extend' = 'control'
  ) => {
    setSuperConnectingKey(node.key);
    setSuperStatusHint(`Đang đánh thức & kết nối ${node.name}...`);
    // ALWAYS wake ANY clicked secondary device immediately across every available transport!
    try {
      if (node.peer) {
        void window.duo?.wakeDevice?.(node.peer.peerId, { pushInstaller: false });
      } else if (node.lanIp && (node.route === 'lan' || Boolean(node.discovered))) {
        void window.duo?.wakeDevice?.(node.lanIp, { pushInstaller: false });
      }
      if (node.accountDevice?.deviceKey) {
        void window.duo?.wakeAccountDevice?.(node.accountDevice.deviceKey);
      }
    } catch {
      // ignore non-fatal wake error
    }
    try {
      // 1. Already connected peer (USB 0ms or LAN)
      if (node.peer) {
        void window.duo.setActivePeer(node.peer.peerId);
        if (action === 'extend' && node.os === 'android') {
          await handleApplyProjectMode('extend', 'win_to_android', node.peer);
        } else if (node.os === 'android') {
          handleLaunchDirection('android_to_win', node.peer.peerId);
        } else {
          openDisplayOrMinimalOverlay('control');
        }
        setSuperConnectingKey(null);
        setSuperStatusHint('');
        return;
      }

      // 2. USB ADB Android device plugged in -> bridge 0ms USB immediately & auto-enter control!
      if (node.adbSerial) {
        pendingSmartControlRef.current = {
          matchName: node.name,
          matchIp: 'usb',
          matchPeerId: '',
          action,
          expiresAt: Date.now() + 14_000,
        };
        await window.duo?.enableUsbBridge?.(node.adbSerial);
        window.setTimeout(() => {
          if (pendingSmartControlRef.current) {
            setSuperConnectingKey(null);
            setSuperStatusHint('');
          }
        }, 14_500);
        return;
      }

      // 3. Target is Windows PC (LAN direct H.264 -> Remote Direct VPN/RDP -> Remote DUO Internet)
      if (node.os === 'windows') {
        if (node.route === 'lan' && node.lanIp) {
          handleConnectRemotePc(node.lanIp, node.lanPort || 19840, node.name, action === 'extend');
          setSuperConnectingKey(null);
          setSuperStatusHint('');
          return;
        }
        if (node.accountDevice) {
          if (node.route === 'internet_rdp' || node.route === 'direct_vpn') {
            await handleConnectAccountDeviceRdp(node.accountDevice);
          } else if (node.accountDevice.irohAddr && node.accountDevice.internetToken && window.duo?.startIrohHubProxy) {
            setSuperStatusHint(`Đang mở kênh P2P QUIC tới ${node.name}...`);
            const dial = await window.duo.startIrohHubProxy(node.accountDevice.irohAddr, node.accountDevice.internetToken);
            if (dial?.ok && dial.url) {
              handleConnectInternetPeer({
                url: dial.url,
                token: node.accountDevice.internetToken,
                deviceName: node.accountDevice.deviceName,
                deviceId: node.accountDevice.deviceId,
                os: 'windows',
              });
            } else if (node.accountDevice.tunnelUrl) {
              handleConnectInternetPeer({
                url: node.accountDevice.tunnelUrl,
                token: node.accountDevice.internetToken,
                deviceName: node.accountDevice.deviceName,
                deviceId: node.accountDevice.deviceId,
                os: 'windows',
              });
            }
          } else if (node.accountDevice.tunnelUrl && node.accountDevice.internetToken) {
            handleConnectInternetPeer({
              url: node.accountDevice.tunnelUrl,
              token: node.accountDevice.internetToken,
              deviceName: node.accountDevice.deviceName,
              deviceId: node.accountDevice.deviceId,
              os: 'windows',
            });
          } else {
            await handleConnectAccountDeviceRdp(node.accountDevice);
          }
          setSuperConnectingKey(null);
          setSuperStatusHint('');
          return;
        }
      }

      // 4. LAN-discovered Android device -> ONLY use LAN invite when discovered on THIS local network!
      if (node.lanIp && (node.route === 'lan' || Boolean(node.discovered))) {
        const discoveredPeerId = node.discovered?.id || node.discovered?.peerId || node.canonicalPeerId || '';
        pendingSmartControlRef.current = {
          matchName: node.name,
          matchIp: node.lanIp,
          matchPeerId: discoveredPeerId,
          action,
          expiresAt: Date.now() + 14_000,
        };
        await window.duo?.wakeDevice?.(node.lanIp, { pushInstaller: false });
        await window.duo?.inviteDevice?.(node.lanIp, discoveredPeerId || undefined);
        window.setTimeout(() => {
          if (pendingSmartControlRef.current) {
            pendingSmartControlRef.current = null;
            setSuperConnectingKey(null);
            setSuperStatusHint('');
          }
        }, 14_500);
        return;
      }

      // 5. Remote Internet Android device synced via Account (Iroh P2P QUIC primary -> HTTPS tunnel fallback!)
      if (node.accountDevice) {
        if (node.accountDevice.irohAddr && node.accountDevice.internetToken && window.duo?.startIrohHubProxy) {
          setSuperStatusHint(`Đang mở kênh P2P QUIC qua 4G/Internet tới ${node.name}...`);
          const dial = await window.duo.startIrohHubProxy(node.accountDevice.irohAddr, node.accountDevice.internetToken);
          if (dial?.ok && dial.url) {
            handleConnectInternetPeer({
              url: dial.url,
              token: node.accountDevice.internetToken,
              deviceName: node.accountDevice.deviceName,
              deviceId: node.accountDevice.deviceId,
              os: 'android',
            });
            setSuperConnectingKey(null);
            setSuperStatusHint('');
            return;
          }
        }
        if (node.accountDevice.tunnelUrl && node.accountDevice.internetToken) {
          handleConnectInternetPeer({
            url: node.accountDevice.tunnelUrl,
            token: node.accountDevice.internetToken,
            deviceName: node.accountDevice.deviceName,
            deviceId: node.accountDevice.deviceId,
            os: 'android',
          });
        }
      }
      setSuperConnectingKey(null);
      setSuperStatusHint('');
    } catch {
      setSuperConnectingKey(null);
      setSuperStatusHint('');
    }
  };

  // Center Host orb 1-click toggle: 1st click connects ALL secondary devices, 2nd click disconnects ALL!
  const handleToggleAllSuperDevices = async () => {
    if (superBulkBusy) return;
    if (superHintTimerRef.current !== null) {
      window.clearTimeout(superHintTimerRef.current);
      superHintTimerRef.current = null;
    }

    const connectedNodes = superDevices.filter((d) => d.connected);
    const connectableNodes = superDevices.filter(
      (d) => d.connected || d.online || Boolean(d.adbSerial) || Boolean(d.lanIp)
    );
    const shouldDisconnectAll =
      connectedNodes.length > 0 &&
      (connectedNodes.length >= Math.max(1, connectableNodes.length) ||
        lastHubBulkActionRef.current === 'connect');

    setSuperBulkBusy(true);
    pendingSmartControlRef.current = null;
    setSuperConnectingKey(null);

    try {
      if (shouldDisconnectAll) {
        lastHubBulkActionRef.current = 'disconnect';
        setSuperStatusHint(`Đang ngắt kết nối ${connectedNodes.length} thiết bị...`);
        const activePeers = [...peersRef.current];
        await Promise.allSettled(
          activePeers.map((p) => window.duo?.disconnectPeer?.(p.peerId))
        );
        if (remotePcSession?.connected) {
          handleDisconnectRemotePc();
        }
        setSuperStatusHint('Đã ngắt kết nối toàn bộ thiết bị');
        superHintTimerRef.current = window.setTimeout(() => setSuperStatusHint(''), 2400);
      } else {
        lastHubBulkActionRef.current = 'connect';
        const targets = superDevices.filter((d) => !d.connected);
        void refreshAdb();
        void window.duo?.triggerAccountSyncNow?.();

        if (targets.length === 0) {
          setSuperStatusHint('Đang quét thiết bị xung quanh...');
          superHintTimerRef.current = window.setTimeout(() => setSuperStatusHint(''), 2200);
          return;
        }

        setSuperStatusHint(`Đang kết nối toàn bộ thiết bị (${targets.length})...`);
        await Promise.allSettled(
          targets.map(async (node) => {
            if (node.adbSerial) {
              await window.duo?.enableUsbBridge?.(node.adbSerial);
              return;
            }
            if (node.lanIp) {
              if (!node.online) {
                await window.duo?.wakeDevice?.(node.lanIp, {
                  pushInstaller: false,
                  targetOs: node.os,
                });
              }
              await window.duo?.inviteDevice?.(
                node.lanIp,
                node.discovered?.id || node.discovered?.peerId || node.canonicalPeerId || undefined
              );
              return;
            }
            if (node.accountDevice?.lanIp) {
              if (!node.online) {
                await window.duo?.wakeDevice?.(node.accountDevice.lanIp, {
                  pushInstaller: false,
                  targetOs: node.os,
                });
              }
              await window.duo?.inviteDevice?.(
                node.accountDevice.lanIp,
                node.accountDevice.deviceKey
              );
            }
          })
        );
        superHintTimerRef.current = window.setTimeout(() => setSuperStatusHint(''), 4200);
      }
    } finally {
      setSuperBulkBusy(false);
    }
  };

  // Load persisted Spatial Audio configuration on mount
  useEffect(() => {
    void window.duo?.getSpatialAudioConfig?.().then((loaded) => {
      if (loaded && loaded.schemaVersion === 1) {
        setSpatialConfig({
          ...defaultSpatialAudioConfig(),
          ...loaded,
          speakers: loaded.speakers || {},
        });
      }
    });
  }, []);

  const spatialDevices: SpatialSpeakerDevice[] = React.useMemo(() => {
    const out: SpatialSpeakerDevice[] = [];
    const hostId = host?.deviceId || 'host-windows';
    const hostPlays = outputTarget === 'windows' || outputTarget === 'both';
    if (hostPlays || peers.length === 0) {
      out.push({
        deviceId: hostId,
        name: `${host?.deviceName || 'Windows PC'} (Host)`,
        os: 'windows',
        isHost: true,
        baseSyncDelayMs: 0,
        active: hostPlays,
      });
    }
    for (const p of peers) {
      if (!p.audioSyncEnabled && outputTarget !== 'both') continue;
      out.push({
        deviceId: p.peerId,
        name: p.deviceName,
        os: p.os,
        isHost: false,
        baseSyncDelayMs: Math.min(25, Math.max(0, (p.rttMs || 0) * 0.5)),
        active: p.audioSyncEnabled,
      });
    }
    return out;
  }, [host?.deviceId, host?.deviceName, outputTarget, peers]);

  const applySpatialConfigToEngine = useCallback(
    (next: SpatialAudioConfig, options?: { delayImmediate?: boolean; persist?: boolean }) => {
      if (options?.persist !== false) {
        void window.duo?.saveSpatialAudioConfig?.(next);
      }
      // Never disturb active sweep timing/gain mid-calibration
      if (spatialCalRunningRef.current) return;
      if (spatialDevices.length === 0) return;
      let clientIdx = 0;
      const inputs = spatialDevices.map((d) => {
        const sp = ensureSpeakerConfig(next, d.deviceId, d.isHost, d.isHost ? -1 : clientIdx++);
        return {
          deviceId: d.deviceId,
          xMeters: sp.xMeters,
          yMeters: sp.yMeters,
          manualTrimDb: sp.manualTrimDb,
          micGainOffsetDb: sp.micGainOffsetDb,
          micDelayOffsetMs: sp.micDelayOffsetMs,
          baseSyncDelayMs: d.baseSyncDelayMs,
          isMicCalibrated: Boolean(sp.lastCalibration?.stable),
        };
      });
      const computed = computeSpatialParams(inputs, {
        mode: next.mode,
        attenuationK: next.attenuationK,
        masterGainDb: next.masterGainDb,
      });
      const hostId = host?.deviceId || 'host-windows';

      // Smooth gain ramp applied immediately
      const hostParams = computed.find((c) => c.deviceId === hostId);
      if (hostParams) {
        syncMusicEngineRef.current?.setSpatialParams({
          linearGain: hostParams.linearGain,
          gainRampMs: DEFAULT_GAIN_RAMP_MS,
          bypassLimiter: hostParams.bypassLimiter,
        });
      }

      const pushFullParams = () => {
        for (const c of computed) {
          if (c.deviceId === hostId) {
            syncMusicEngineRef.current?.setSpatialParams({
              linearGain: c.linearGain,
              totalDelayMs: c.totalDelayMs,
              gainRampMs: DEFAULT_GAIN_RAMP_MS,
              bypassLimiter: c.bypassLimiter,
            });
            void window.duo?.addLog?.('info', 'audio', 'Spatial audio applied', {
              deviceId: c.deviceId,
              distanceM: c.distanceM,
              finalGainDb: c.finalGainDb,
              totalDelayMs: c.totalDelayMs,
              acousticDelayMs: c.acousticDelayMs,
            });
          } else {
            const peerIdx = Math.max(0, spatialDevices.filter((x) => !x.isHost).findIndex((x) => x.deviceId === c.deviceId));
            const spCfg = ensureSpeakerConfig(next, c.deviceId, false, peerIdx);
            const speakerRole = classifySpeakerPositionRole(spCfg.xMeters, spCfg.yMeters);
            sendControl({
              type: 'spatial_audio_params',
              version: 1,
              targetPeerId: c.deviceId,
              deviceId: c.deviceId,
              speakerRole,
              distanceM: c.distanceM,
              finalGainDb: c.finalGainDb,
              linearGain: c.linearGain,
              totalDelayMs: c.totalDelayMs,
              acousticDelayMs: c.acousticDelayMs,
              micDelayOffsetMs:
                next.speakers[c.deviceId]?.micDelayOffsetMs ?? 0,
              gainRampMs: DEFAULT_GAIN_RAMP_MS,
              bypassLimiter: c.bypassLimiter,
              calibrationCleanMode: false,
            });
          }
        }
      };

      if (options?.delayImmediate) {
        spatialDelayDebouncerRef.current?.flush(pushFullParams);
      } else {
        spatialDelayDebouncerRef.current?.schedule(pushFullParams);
      }
    },
    [host?.deviceId, sendControl, spatialDevices]
  );

  const handleChangeSpatialConfig = useCallback(
    (next: SpatialAudioConfig, options?: { delayImmediate?: boolean }) => {
      setSpatialConfig(next);
      applySpatialConfigToEngine(next, { delayImmediate: options?.delayImmediate, persist: true });
    },
    [applySpatialConfigToEngine]
  );

  const handleResetSpatialLayout = useCallback(() => {
    const next: SpatialAudioConfig = {
      ...defaultSpatialAudioConfig(),
      selectedMicDeviceId: spatialConfig.selectedMicDeviceId,
      speakerCardTransparencyPct: spatialConfig.speakerCardTransparencyPct ?? 50,
    };
    setSpatialConfig(next);
    applySpatialConfigToEngine(next, { delayImmediate: true, persist: true });
  }, [applySpatialConfigToEngine, spatialConfig.selectedMicDeviceId, spatialConfig.speakerCardTransparencyPct]);

  const handleResetSpatialMicCalibration = useCallback(() => {
    const cleared: SpatialAudioConfig['speakers'] = {};
    for (const [id, sp] of Object.entries(spatialConfig.speakers)) {
      cleared[id] = {
        ...sp,
        micGainOffsetDb: 0,
        micDelayOffsetMs: 0,
        calibratedHardwareVolumePct: undefined,
        lastCalibration: undefined,
      };
    }
    const next: SpatialAudioConfig = { ...spatialConfig, speakers: cleared };
    setSpatialConfig(next);
    setSpatialCalState((prev) => ({ ...prev, errorText: '', progressText: '', summaryRows: [] }));
    applySpatialConfigToEngine(next, { delayImmediate: true, persist: true });
  }, [applySpatialConfigToEngine, spatialConfig]);

  const handleRefreshMics = useCallback(async () => {
    const mics = await listHostMicrophones();
    setSpatialCalState((prev) => ({ ...prev, mics }));
  }, []);

  const handleRunSpatialCalibration = useCallback(
    async (mode: 'calibrate' | 'distance' | 'verify', opts?: { forceMeasureDistance?: boolean }) => {
      if (spatialDevices.length === 0 || spatialCalRunningRef.current) return;
      // CRITICAL: Ensure SyncMusicEngine exists BEFORE opening the mic so anchorHostUs
      // and every scheduled tTriggerHostUs share ONE identical monotonic clock epoch!
      if (!syncMusicEngineRef.current) {
        syncMusicEngineRef.current = new SyncMusicEngine();
      }
      const wasPlaying = isPlaying;
      const shouldMeasureDistance =
        mode === 'distance' || (mode === 'calibrate' && (Boolean(opts?.forceMeasureDistance) || spatialConfig.measureDistanceBySound));
      spatialCalRunningRef.current = true;
      setSpatialCalState((prev) => ({
        ...prev,
        running: true,
        mode,
        progressText:
          shouldMeasureDistance
            ? 'Đang khởi tạo đo khoảng cách sóng âm (15.5–20.5 kHz)...'
            : 'Đang chuẩn bị phiên đo micro liên tục...',
        errorText: '',
      }));

      // Save initial hardware volumes before ranging or calibration so we can cleanly restore on failure
      const savedHostVol = sourceWinVolume;
      const savedHostMuted = sourceWinMuted;
      const savedPeerVols: Array<{ peerId: string; level: number; muted: boolean }> = spatialDevices
        .filter((d) => !d.isHost)
        .map((d) => {
          const pv = peerVolumes[d.deviceId] || { level: 70, muted: false };
          return { peerId: d.deviceId, level: pv.level, muted: pv.muted };
        });

      const restoreHardwareVolumes = () => {
        void window.duo?.setSystemVolume?.(savedHostVol);
        void window.duo?.setSystemMute?.(savedHostMuted);
        for (const pv of savedPeerVols) {
          sendControl({
            type: 'source_volume',
            target: 'android',
            targetPeerId: pv.peerId,
            action: 'set',
            level: pv.level,
          });
          if (pv.muted) {
            sendControl({
              type: 'source_volume',
              target: 'android',
              targetPeerId: pv.peerId,
              action: 'mute',
              muted: true,
            });
          }
        }
      };

      // Step A: Two-Way Ping-Pong Acoustic / Near-Ultrasonic (16.5-20 kHz) Distance Ranging
      let workingConfig: SpatialAudioConfig = spatialConfig;
      const rangedById = new Map<string, AggregatedRangingResult>();

      if (shouldMeasureDistance) {
        const secondaryPeers = spatialDevices.filter((d) => !d.isHost);
        if (secondaryPeers.length > 0) {
          if (wasPlaying) syncMusicEngineRef.current?.pause();
          // Ensure Host + secondary speakers are unmuted at clean volume (78%) so ultrasonic/audible chirps reach clearly
          void window.duo?.setSystemMute?.(false);
          void window.duo?.setSystemVolume?.(78);
          for (const p of secondaryPeers) {
            sendControl({ type: 'source_volume', target: 'android', targetPeerId: p.deviceId, action: 'mute', muted: false });
            sendControl({ type: 'source_volume', target: 'android', targetPeerId: p.deviceId, action: 'set', level: 78 });
          }
          await new Promise((r) => setTimeout(r, 320));

          const waitForRangingReady = (sessionId: string, timeoutMs: number): Promise<AcousticRangingReadyMsg | null> =>
            new Promise((resolve) => {
              const t = setTimeout(() => {
                rangingReadyWaitersRef.current.delete(sessionId);
                resolve(null);
              }, timeoutMs);
              rangingReadyWaitersRef.current.set(sessionId, (m) => {
                clearTimeout(t);
                resolve(m);
              });
            });

          const waitForRangingRes = (sessionId: string, timeoutMs: number): Promise<AcousticRangingResponseMsg | null> =>
            new Promise((resolve) => {
              const t = setTimeout(() => {
                rangingResWaitersRef.current.delete(sessionId);
                resolve(null);
              }, timeoutMs);
              rangingResWaitersRef.current.set(sessionId, (m) => {
                clearTimeout(t);
                resolve(m);
              });
            });

          const waitForTdmaReady = (
            sessionId: string,
            deviceId: string,
            timeoutMs: number
          ): Promise<AcousticRangingTdmaReadyMsg | null> =>
            new Promise((resolve) => {
              const key = `${sessionId}:${deviceId}`;
              const t = setTimeout(() => {
                rangingTdmaReadyWaitersRef.current.delete(key);
                resolve(null);
              }, timeoutMs);
              rangingTdmaReadyWaitersRef.current.set(key, (m) => {
                clearTimeout(t);
                resolve(m);
              });
            });

          const waitForTdmaRes = (
            sessionId: string,
            deviceId: string,
            timeoutMs: number
          ): Promise<AcousticRangingTdmaResMsg | null> =>
            new Promise((resolve) => {
              const key = `${sessionId}:${deviceId}`;
              const t = setTimeout(() => {
                rangingTdmaResWaitersRef.current.delete(key);
                resolve(null);
              }, timeoutMs);
              rangingTdmaResWaitersRef.current.set(key, (m) => {
                clearTimeout(t);
                resolve(m);
              });
            });

          const rangeRun = await runHostPingPongRanging({
            peers: secondaryPeers.map((p, pIdx) => {
              const existing = workingConfig.speakers[p.deviceId];
              const cur = ensureSpeakerConfig(workingConfig, p.deviceId, false, pIdx);
              return {
                deviceId: p.deviceId,
                name: p.name,
                prevX: cur.xMeters,
                prevY: cur.yMeters,
                hasManualPrior: Boolean(existing),
              };
            }),
            selectedMicDeviceId: spatialConfig.selectedMicDeviceId || 'default',
            roundsPerPeer: 5,
            callbacks: {
              sendRangingRequest: (payload) => sendControl(payload),
              waitForReady: waitForRangingReady,
              waitForResponse: waitForRangingRes,
              sendTdmaMessage: (payload) => sendControl(payload),
              waitForTdmaReady,
              waitForTdmaResponse: waitForTdmaRes,
              onProgress: (text) => setSpatialCalState((prev) => ({ ...prev, progressText: text })),
              onLog: (message, data) => void window.duo?.addLog?.('info', 'audio', message, data),
            },
          });

          if (rangeRun.ok && rangeRun.results.length > 0) {
            const nextSpeakers: SpatialAudioConfig['speakers'] = { ...workingConfig.speakers };
            let rIdx = 0;
            let updatedAny = false;
            for (const d of spatialDevices) {
              const cur = ensureSpeakerConfig(workingConfig, d.deviceId, d.isHost, d.isHost ? -1 : rIdx++);
              const rr = rangeRun.results.find((x) => x.deviceId === d.deviceId);
              if (rr) {
                rangedById.set(d.deviceId, rr);
                if (rr.ok && rr.distanceM >= 0.1) {
                  if (typeof rr.xMeters === 'number' && typeof rr.yMeters === 'number') {
                    nextSpeakers[d.deviceId] = {
                      ...cur,
                      xMeters: rr.xMeters,
                      yMeters: rr.yMeters,
                    };
                  } else {
                    const pos = setSpeakerDistance(cur.xMeters, cur.yMeters, rr.distanceM);
                    nextSpeakers[d.deviceId] = {
                      ...cur,
                      xMeters: pos.xMeters,
                      yMeters: pos.yMeters,
                    };
                  }
                  updatedAny = true;
                }
              }
            }
            if (updatedAny) {
              workingConfig = { ...workingConfig, speakers: nextSpeakers };
              setSpatialConfig(workingConfig);
              applySpatialConfigToEngine(workingConfig, { delayImmediate: true, persist: true });
            }
          } else if (!rangeRun.ok && rangeRun.error) {
            void window.duo?.addLog?.('warn', 'audio', 'Acoustic ranging skipped', { error: rangeRun.error });
            if (mode === 'distance') {
              spatialCalRunningRef.current = false;
              restoreHardwareVolumes();
              if (wasPlaying) syncMusicEngineRef.current?.resume();
              setSpatialCalState((prev) => ({
                ...prev,
                running: false,
                mode: null,
                progressText: '',
                errorText: rangeRun.error || 'Đo khoảng cách sóng âm thất bại',
              }));
              return;
            }
          }
          if (mode === 'distance') {
            spatialCalRunningRef.current = false;
            restoreHardwareVolumes();
            if (wasPlaying) syncMusicEngineRef.current?.resume();
            const distRows = secondaryPeers.map((p) => {
              const rr = rangedById.get(p.deviceId);
              return {
                deviceId: p.deviceId,
                name: p.name,
                stable: Boolean(rr?.ok),
                measuredRmsDb: 0,
                snrDb: rr?.minSnrDb ?? 0,
                residualMs: 0,
                spreadMs: 0,
                measuredDistanceM: rr?.ok ? rr.distanceM : undefined,
                distanceSpreadCm: rr?.ok ? rr.spreadCm : undefined,
                distanceBand: rr?.ok ? (rr.bandUsed === 'ultrasonic' ? '15.5–20.5kHz' : '7–11kHz') : undefined,
                distanceNote: rr && !rr.ok ? rr.reason : undefined,
                azimuthDeg: rr?.ok ? rr.azimuthDeg : undefined,
                speakerRole: rr?.ok ? rr.speakerRole : undefined,
                directionMethod: rr?.ok ? rr.directionMethod : undefined,
                distanceOnly: true,
              };
            });
            const okCnt = distRows.filter((r) => r.stable).length;
            const l2d = rangeRun.layout2D;
            const modeTag = l2d?.solvedByTrilateration
              ? ` · Giao hội 2D (${l2d.anchorCount} neo · ${l2d.pairwiseCount} cặp · RMS ${l2d.rmsErrorCm.toFixed(1)} cm)`
              : okCnt > 0
                ? ' · Hướng L/R từ loa Host'
                : '';
            setSpatialCalState((prev) => ({
              ...prev,
              running: false,
              mode: null,
              progressText: `Hoàn tất đo khoảng cách & hướng: ${okCnt}/${secondaryPeers.length} loa${modeTag}`,
              errorText: secondaryPeers.length === 0 ? 'Chưa có thiết bị loa phụ nào đang kết nối.' : '',
              summaryRows: distRows,
            }));
            return;
          }
        }

        if (mode === 'distance') {
          spatialCalRunningRef.current = false;
          restoreHardwareVolumes();
          if (wasPlaying) syncMusicEngineRef.current?.resume();
          setSpatialCalState((prev) => ({
            ...prev,
            running: false,
            mode: null,
            progressText: 'Hoàn tất đo khoảng cách sóng âm: 0/0 loa',
            errorText: 'Chưa có thiết bị loa phụ nào đang kết nối.',
            summaryRows: [],
          }));
          return;
        }
      }

      let clientIdx = 0;
      const spInputs = spatialDevices.map((d) => {
        const sp = ensureSpeakerConfig(workingConfig, d.deviceId, d.isHost, d.isHost ? -1 : clientIdx++);
        return {
          deviceId: d.deviceId,
          xMeters: sp.xMeters,
          yMeters: sp.yMeters,
          manualTrimDb: sp.manualTrimDb,
          micGainOffsetDb: mode === 'calibrate' ? 0 : sp.micGainOffsetDb,
          micDelayOffsetMs: mode === 'calibrate' ? 0 : sp.micDelayOffsetMs,
          baseSyncDelayMs: d.baseSyncDelayMs,
          isMicCalibrated: mode === 'verify' ? Boolean(sp.lastCalibration?.stable) : false,
        };
      });
      const computed = computeSpatialParams(spInputs, {
        mode: workingConfig.mode,
        attenuationK: workingConfig.attenuationK,
        masterGainDb: workingConfig.masterGainDb,
        calibrationCleanMode: mode === 'calibrate',
        calibrationBaseLevelDb: -14,
      });

      // On full calibration: stage initial hardware volumes from measured/user distances as reference.
      // On verification ('verify'): keep the currently active calibrated ensemble volumes untouched!
      const dRefM = Math.min(...computed.map((c) => c.distanceM));
      const stagedVolById: Record<string, number> = {};
      let calibrationSucceeded = false;

      for (let i = 0; i < spatialDevices.length; i++) {
        const d = spatialDevices[i];
        if (mode === 'calibrate') {
          const targetPct = computeCalibrationHardwareVolumePct(computed[i].distanceM, dRefM);
          stagedVolById[d.deviceId] = targetPct;
          if (d.isHost) {
            void window.duo?.setSystemMute?.(false);
            void window.duo?.setSystemVolume?.(targetPct);
          } else {
            sendControl({
              type: 'source_volume',
              target: 'android',
              targetPeerId: d.deviceId,
              action: 'mute',
              muted: false,
            });
            sendControl({
              type: 'source_volume',
              target: 'android',
              targetPeerId: d.deviceId,
              action: 'set',
              level: targetPct,
            });
          }
        } else {
          const existingPct =
            workingConfig.speakers[d.deviceId]?.calibratedHardwareVolumePct ??
            (d.isHost ? sourceWinVolume : peerVolumes[d.deviceId]?.level ?? 70);
          stagedVolById[d.deviceId] = existingPct;
        }
      }
      // Force fresh PTP microsecond burst on all Android peers so any CPU Doze/deep-sleep offset is cleared BEFORE sweeps!
      sendControl({ type: 'ptp_burst_sync', broadcast: true });
      if (mode === 'calibrate') {
        void window.duo?.addLog?.('info', 'audio', 'Mic calibration hardware gain staged', {
          mode,
          dRefM,
          stagedVolumesPct: stagedVolById,
        });
        await new Promise((res) => setTimeout(res, 500));
      } else {
        await new Promise((res) => setTimeout(res, 450));
      }

      const res = await runHostMicCalibration({
        speakers: spatialDevices.map((d, idx) => ({
          deviceId: d.deviceId,
          name: d.name,
          isHost: d.isHost,
          distanceM: computed[idx].distanceM,
          computed: computed[idx],
        })),
        selectedMicDeviceId: spatialConfig.selectedMicDeviceId || 'default',
        mode,
        stabilitySpreadThresholdMs: spatialConfig.stabilitySpreadThresholdMs || 5,
        refDeviceId: host?.deviceId,
        callbacks: {
          hostNowUs: () => syncMusicEngineRef.current?.hostNowUs() ?? performance.now() * 1000,
          playHostSweep: async (samples, sr, startUs) => {
            if (!syncMusicEngineRef.current) syncMusicEngineRef.current = new SyncMusicEngine();
            await syncMusicEngineRef.current.playScheduledSweep({
              samples,
              sampleRate: sr,
              scheduledStartHostUs: startUs,
              bypassLimiter: mode === 'calibrate',
            });
          },
          sendClientSweep: (payload) => sendControl(payload),
          onProgress: (text) => setSpatialCalState((prev) => ({ ...prev, progressText: text })),
          onLog: (message, data) => void window.duo?.addLog?.('info', 'audio', message, data),
          pausePlayback: () => {
            if (wasPlaying) syncMusicEngineRef.current?.pause();
          },
          restoreAfterCalibration: () => {
            if (mode === 'calibrate' && !calibrationSucceeded) {
              restoreHardwareVolumes();
            }
            if (wasPlaying) syncMusicEngineRef.current?.resume();
          },
        },
      });

      if (!res.ok) {
        spatialCalRunningRef.current = false;
        restoreHardwareVolumes();
        setSpatialCalState((prev) => ({
          ...prev,
          running: false,
          mode: null,
          progressText: '',
          errorText: res.error || 'Đo micro thất bại',
        }));
        applySpatialConfigToEngine(spatialConfig, { delayImmediate: true, persist: false });
        return;
      }

      const stableCount = res.results.filter((r) => r.stable).length;
      const hadPriorCalibration = spatialDevices.some((d) => Boolean(spatialConfig.speakers[d.deviceId]?.lastCalibration?.stable));
      if (mode === 'calibrate' && hadPriorCalibration && spatialDevices.length > 1 && stableCount < 2) {
        spatialCalRunningRef.current = false;
        restoreHardwareVolumes();
        setSpatialCalState((prev) => ({
          ...prev,
          running: false,
          mode: null,
          progressText: '',
          errorText: `Chỉ đo được ${stableCount}/${spatialDevices.length} loa do ồn nền (${res.noiseFloorDb.toFixed(1)} dB) — đã giữ nguyên kết quả đo chuẩn trước đó.`,
        }));
        applySpatialConfigToEngine(spatialConfig, { delayImmediate: true, persist: false });
        return;
      }

      calibrationSucceeded = stableCount > 0;
      const nameById = new Map(spatialDevices.map((d) => [d.deviceId, d.name]));
      const allocatedVolById: Record<string, number> = {};
      const allocatedDspDbById: Record<string, number> = {};

      if (mode === 'calibrate') {
        const nextSpeakers: SpatialAudioConfig['speakers'] = { ...workingConfig.speakers };
        let cIdx = 0;
        for (const d of spatialDevices) {
          const base = ensureSpeakerConfig(workingConfig, d.deviceId, d.isHost, d.isHost ? -1 : cIdx++);
          const out = res.results.find((r) => r.deviceId === d.deviceId);
          if (out && out.stable) {
            const alloc = computeEnsembleGainAllocation({
              stagedVolumePct: stagedVolById[d.deviceId] ?? 65,
              rawNeededDb: out.rawDeltaDb ?? out.micGainOffsetDb,
            });
            allocatedVolById[d.deviceId] = alloc.targetHardwareVolumePct;
            allocatedDspDbById[d.deviceId] = alloc.dspMicGainOffsetDb;

            // Apply calibrated hardware volume directly so the whole fleet acts as ONE balanced sound system!
            if (d.isHost) {
              setSourceWinVolume(alloc.targetHardwareVolumePct);
              void window.duo?.setSystemVolume?.(alloc.targetHardwareVolumePct);
            } else {
              setPeerVolumes((prev) => ({
                ...prev,
                [d.deviceId]: { level: alloc.targetHardwareVolumePct, muted: false },
              }));
              sendControl({
                type: 'source_volume',
                target: 'android',
                targetPeerId: d.deviceId,
                action: 'set',
                level: alloc.targetHardwareVolumePct,
              });
            }

            void window.duo?.addLog?.('info', 'audio', 'Mic calibration ensemble applied', {
              deviceId: d.deviceId,
              measuredRmsDb: out.measuredRmsDb,
              rawDeltaDb: out.rawDeltaDb ?? out.micGainOffsetDb,
              targetHardwareVolumePct: alloc.targetHardwareVolumePct,
              dspMicGainOffsetDb: alloc.dspMicGainOffsetDb,
              appliedMicDelayOffsetMs: out.delayWarning ? base.micDelayOffsetMs : out.appliedMicDelayOffsetMs,
            });

            nextSpeakers[d.deviceId] = {
              ...base,
              calibratedHardwareVolumePct: alloc.targetHardwareVolumePct,
              micGainOffsetDb: alloc.dspMicGainOffsetDb,
              micDelayOffsetMs: out.delayWarning ? base.micDelayOffsetMs : out.appliedMicDelayOffsetMs,
              lastCalibration: {
                measuredAtMs: Date.now(),
                stable: true,
                measuredRmsDb: out.measuredRmsDb,
                snrDb: out.snrDb,
                residualMs: out.residualMs,
                spreadMs: out.spreadMs,
                reason: out.reason,
              },
            };
          } else if (out && !base.lastCalibration?.stable) {
            nextSpeakers[d.deviceId] = {
              ...base,
              lastCalibration: {
                measuredAtMs: Date.now(),
                stable: false,
                measuredRmsDb: out.measuredRmsDb,
                snrDb: out.snrDb,
                residualMs: out.residualMs,
                spreadMs: out.spreadMs,
                reason: out.reason,
              },
            };
          }
        }
        const nextCfg: SpatialAudioConfig = { ...workingConfig, speakers: nextSpeakers };
        spatialCalRunningRef.current = false;
        setSpatialConfig(nextCfg);
        applySpatialConfigToEngine(nextCfg, { delayImmediate: true, persist: true });
      } else {
        // Closed-loop damped micro-trim during clean verify runs:
        // drives residual loudness error toward +-0.2 dB and timing error toward +-0.2 ms.
        const allCleanForTrim =
          res.results.length === spatialDevices.length &&
          res.results.every((r) => r.stable && r.snrDb >= 15 && Math.abs(r.residualMs) <= 20);
        spatialCalRunningRef.current = false;
        if (allCleanForTrim && spatialDevices.length > 1) {
          const nextSpeakers: SpatialAudioConfig['speakers'] = { ...spatialConfig.speakers };
          let cIdx = 0;
          for (const d of spatialDevices) {
            const base = ensureSpeakerConfig(spatialConfig, d.deviceId, d.isHost, d.isHost ? -1 : cIdx++);
            const out = res.results.find((r) => r.deviceId === d.deviceId);
            if (!out) continue;
            const trimmed = computeVerifyFineTrim({
              currentMicGainOffsetDb: base.micGainOffsetDb,
              currentMicDelayOffsetMs: base.micDelayOffsetMs,
              rawDeltaDb: out.rawDeltaDb ?? out.micGainOffsetDb,
              residualMs: out.residualMs,
            });
            allocatedDspDbById[d.deviceId] = trimmed.micGainOffsetDb;
            void window.duo?.addLog?.('info', 'audio', 'Verify fine trim applied', {
              deviceId: d.deviceId,
              prevGainDb: base.micGainOffsetDb,
              nextGainDb: trimmed.micGainOffsetDb,
              gainTrimDb: trimmed.gainTrimDb,
              prevDelayMs: base.micDelayOffsetMs,
              nextDelayMs: trimmed.micDelayOffsetMs,
              delayTrimMs: trimmed.delayTrimMs,
              residualMs: out.residualMs,
            });
            nextSpeakers[d.deviceId] = {
              ...base,
              micGainOffsetDb: trimmed.micGainOffsetDb,
              micDelayOffsetMs: trimmed.micDelayOffsetMs,
              lastCalibration: {
                measuredAtMs: Date.now(),
                stable: true,
                measuredRmsDb: out.measuredRmsDb,
                snrDb: out.snrDb,
                residualMs: out.residualMs,
                spreadMs: out.spreadMs,
                reason: out.reason,
              },
            };
          }
          const nextCfg: SpatialAudioConfig = { ...spatialConfig, speakers: nextSpeakers };
          setSpatialConfig(nextCfg);
          applySpatialConfigToEngine(nextCfg, { delayImmediate: true, persist: true });
        } else {
          applySpatialConfigToEngine(spatialConfig, { delayImmediate: true, persist: false });
        }
      }

      const summaryRows = res.results.map((r) => {
        const rr = rangedById.get(r.deviceId);
        return {
          deviceId: r.deviceId,
          name: nameById.get(r.deviceId) || r.deviceId,
          stable: r.stable,
          measuredRmsDb: r.measuredRmsDb,
          snrDb: r.snrDb,
          residualMs: r.residualMs,
          spreadMs: r.spreadMs,
          gainOffsetDb: allocatedDspDbById[r.deviceId] ?? r.micGainOffsetDb,
          delayOffsetMs: r.appliedMicDelayOffsetMs,
          hardwareVolumePct: allocatedVolById[r.deviceId] ?? stagedVolById[r.deviceId],
          rawDeltaDb: r.rawDeltaDb,
          measuredDistanceM: rr?.ok ? rr.distanceM : undefined,
          distanceSpreadCm: rr?.ok ? rr.spreadCm : undefined,
          distanceBand:
            rr?.ok ? (rr.bandUsed === 'ultrasonic' ? '15.5–20.5kHz' : '7–11kHz') : undefined,
          distanceNote: rr && !rr.ok ? rr.reason : undefined,
          warning: r.delayWarning ? r.reason : undefined,
        };
      });

      const rangedOkCount = Array.from(rangedById.values()).filter((x) => x.ok).length;
      const rangedSummarySuffix =
        mode === 'calibrate' && shouldMeasureDistance && rangedById.size > 0
          ? ` · Đo sóng âm ${rangedOkCount}/${rangedById.size} loa`
          : '';

      setSpatialCalState((prev) => ({
        ...prev,
        running: false,
        mode: null,
        progressText:
          mode === 'verify'
            ? `Hoàn tất đo xác nhận (ồn nền ${res.noiseFloorDb.toFixed(1)} dBFS)`
            : `Hoàn tất hiệu chỉnh Micro Host${rangedSummarySuffix} (ồn nền ${res.noiseFloorDb.toFixed(1)} dBFS)`,
        errorText: '',
        noiseFloorDb: res.noiseFloorDb,
        summaryRows,
      }));
    },
    [applySpatialConfigToEngine, host?.deviceId, isPlaying, sendControl, spatialConfig, spatialDevices]
  );

  const handleAllSyncMusic = useCallback(async () => {
    if (allSyncing) return;
    setAllSyncing(true);
    setAllSyncStatus('Đang hiệu chỉnh PTP & căn lại độ trễ toàn bộ loa...');
    if (allSyncTimerRef.current !== null) clearTimeout(allSyncTimerRef.current);
    try {
      const sse = syncMusicEngineRef.current;
      if (sse && currentTrack && sse.hasLoadedTrack(currentTrack.id)) {
        const res = await sse.allSyncResync({
          onBurstPtp: () => sendControl({ type: 'ptp_burst_sync', broadcast: true }),
          onPushSpatial: () => applySpatialConfigToEngine(spatialConfig, { delayImmediate: true, persist: false }),
        });
        setAllSyncStatus(
          res.ok
            ? `Đã căn đồng bộ toàn bộ thiết bị @ ${res.resyncedAtSec.toFixed(1)}s (0 echo)`
            : 'Đã gửi xung PTP căn lại đồng bộ toàn bộ thiết bị'
        );
      } else {
        sendControl({ type: 'ptp_burst_sync', broadcast: true });
        applySpatialConfigToEngine(spatialConfig, { delayImmediate: true, persist: false });
        if (currentTrack && isPlaying) {
          const posMs = Math.max(0, Math.round((audioElRef.current?.currentTime ?? positionSec) * 1000));
          await window.duo?.syncPlayMusic?.({
            trackId: currentTrack.id,
            source: currentTrack.source,
            streamPath: currentTrack.streamPath,
            positionMs: posMs,
            qualityMode,
            volume,
          });
        }
        setAllSyncStatus('Đã căn lại độ trễ đồng bộ trên toàn bộ thiết bị');
      }
    } catch (err) {
      setAllSyncStatus(`Lỗi All Sync: ${(err as Error).message}`);
    } finally {
      setAllSyncing(false);
      allSyncTimerRef.current = window.setTimeout(() => setAllSyncStatus(''), 4500);
    }
  }, [allSyncing, applySpatialConfigToEngine, currentTrack, isPlaying, positionSec, qualityMode, sendControl, spatialConfig, volume]);

  const handleHeadphonesFullSync = useCallback(async () => {
    if (spatialCalRunningRef.current || allSyncing) return;
    const prevLiveDir = liveBridgeDirectionRef.current;
    if (prevLiveDir !== 'off') {
      await handleToggleLiveBridge('off');
      await new Promise((r) => setTimeout(r, 150));
    }
    await handleRunSpatialCalibration('calibrate', { forceMeasureDistance: true });
    if (prevLiveDir === 'win_to_android') {
      await handleToggleLiveBridge('win_to_android');
    }
    await handleAllSyncMusicRef.current?.();
  }, [allSyncing, handleRunSpatialCalibration]);

  useEffect(() => {
    handleAllSyncMusicRef.current = handleAllSyncMusic;
  }, [handleAllSyncMusic]);

  useEffect(() => {
    if (spatialDevices.length > 0) {
      applySpatialConfigToEngine(spatialConfig, { delayImmediate: true, persist: false });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [spatialDevices.length]);

  return (
    <div className="duo-shell">
      {showGuide && (
        <OnboardingOverlay
          t={t}
          langPref={langPref}
          initialStep={guideInitialStep}
          customKeys={customKeys}
          learningSlot={learningSlot}
          peerConnected={Boolean(peer)}
          onStartLearnDpad={(slot) => sendControl({ type: 'start_learn_dpad_key', slot })}
          onAssignPreset={(slot, kind, action, label) =>
            sendControl({ type: 'set_custom_key_binding', slot, kind, action, label })
          }
          onChangeLang={handleChangeLang}
          onClose={() => {
            setGuideInitialStep(0);
            handleCloseGuide();
          }}
        />
      )}

      <BondingPairModal
        prompt={bondingPairPrompt}
        qr={bondingPairQr}
        onResolve={(reqId, approved) => {
          setBondingPairPrompt(null);
          void window.duo?.resolveBondingPair?.(reqId, approved);
        }}
        onGenerateQr={async () => {
          const snap = await window.duo?.createBondingPairQr?.();
          if (snap) setBondingPairQr(snap);
        }}
        onCloseQr={() => setBondingPairQr(null)}
      />

      {showKeymapAutoToast && (
        <div
          style={{
            position: 'fixed',
            right: 20,
            bottom: 20,
            zIndex: 9998,
            width: 560,
            maxWidth: 'calc(100vw - 40px)',
            background: '#FFFFFF',
            border: '1.5px solid #D95D24',
            borderRadius: 20,
            padding: 16,
            boxShadow: '0 24px 60px rgba(0,0,0,0.2)',
            display: 'flex',
            flexDirection: 'column',
            gap: 10,
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
            <div style={{ fontSize: 11, fontWeight: 700, letterSpacing: '0.09em', color: '#D95D24', fontFamily: 'var(--font-mono)' }}>
              PHÍM BÀN PHÍM & D-PAD MÀN PHỤ ANDROID (TỰ ĐÓNG SAU 3S)
            </div>
            <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <button
                type="button"
                className="btn-pill btn-dark"
                style={{ height: 26, padding: '0 10px', fontSize: 10.5 }}
                onClick={() => {
                  setShowKeymapAutoToast(false);
                  setGuideInitialStep(4);
                  setShowGuide(true);
                  sendControl({ type: 'get_custom_keys' });
                }}
              >
                Tùy chỉnh F8–F12 / ?
              </button>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ height: 26, padding: '0 9px', fontSize: 10.5 }}
                onClick={() => setShowKeymapAutoToast(false)}
              >
                Đóng
              </button>
            </div>
          </div>
          <KvmKeymapGuide compact customKeys={customKeys} learningSlot={learningSlot} />
        </div>
      )}

      <MinimalAccountModal
        open={minimalAccountModalOpen}
        accountSync={accountSync}
        onSyncChange={(snap) => setAccountSync(snap)}
        onClose={() => setMinimalAccountModalOpen(false)}
      />

      <SettingsModal
        open={settingsOpen}
        activeTab={settingsTab}
        onChangeTab={setSettingsTab}
        onClose={() => setSettingsOpen(false)}
        t={t}
        host={host}
        vddStatus={vddStatus}
        installingVdd={installingVdd}
        onInstallVdd={() => void handleInstallVdd(4)}
        onOpenWinDisplaySettings={() => void window.duo?.openWindowsDisplaySettings?.()}
        onOpenDownloads={() => void window.duo?.openDownloadsFolder()}
        updateInfo={updateInfo}
        updateBannerMsg={updateBannerMsg}
        downloadingExe={downloadingExe}
        downloadExePercent={downloadExePercent}
        downloadedExePath={downloadedExePath}
        onCheckUpdate={() => void handleCheckUpdate()}
        onDownloadExeUpdate={() => void handleDownloadExeUpdate()}
        onOpenDownloadedExe={() => {
          if (downloadedExePath) void window.duo?.openFilePath?.(downloadedExePath);
        }}
        logs={logs}
        onRefreshLogs={async () => {
          const fresh = await window.duo?.getLogs?.({ limit: 400 });
          if (Array.isArray(fresh)) setLogs(fresh);
        }}
        onClearLogs={async () => {
          await window.duo?.clearLogs?.();
          const fresh = await window.duo?.getLogs?.({ limit: 400 });
          if (Array.isArray(fresh)) setLogs(fresh);
        }}
        onOpenLogFile={() => void window.duo?.openLogFile?.()}
        langPref={langPref}
        effectiveLang={effectiveLang}
        syncLangAll={syncLangAll}
        onChangeLang={handleChangeLang}
        onToggleSyncLangAll={setSyncLangAll}
        themeMode={themeMode}
        onChangeThemeMode={setThemeMode}
        uiMode={uiMode}
        onChangeUiMode={setUiMode}
        startupEnabled={startupEnabled}
        onToggleStartup={(en) => {
          void window.duo?.setStartupEnabled?.(en).then((res) => {
            if (res?.ok) setStartupEnabled(Boolean(res.enabled));
          });
        }}
        spatialCardTransparencyPct={spatialConfig.speakerCardTransparencyPct ?? 50}
        onChangeSpatialCardTransparency={(pct) => {
          const clamped = Math.max(0, Math.min(100, Math.round(pct)));
          const next: SpatialAudioConfig = { ...spatialConfig, speakerCardTransparencyPct: clamped };
          setSpatialConfig(next);
          void window.duo?.saveSpatialAudioConfig?.(next);
        }}
        kvmMouseSettings={kvmMouseSettings}
        onChangeKvmMouseSettings={(next) => {
          setKvmMouseSettings({
            pointerSpeed: Math.max(0.3, Math.min(3.0, Math.round(next.pointerSpeed * 10) / 10)),
            scrollSpeed: Math.max(0.3, Math.min(3.0, Math.round(next.scrollSpeed * 10) / 10)),
            bindings: next.bindings,
          });
        }}
        onOpenGuide={() => {
          setGuideInitialStep(0);
          setShowGuide(true);
          if (peer) sendControl({ type: 'get_custom_keys' });
        }}
        onOpenNetworkSpeed={() => setNetworkSpeedOpen(true)}
        onOpenSendInstaller={() => setShowSendInstallerModal(true)}
        onToggleScreenOff={() => setScreenOffOverlay((v) => !v)}
      />

      <NetworkSpeedModal
        open={networkSpeedOpen}
        snapshot={networkSpeed}
        onRetest={() => void handleRunSpeedTest()}
        onClose={() => setNetworkSpeedOpen(false)}
      />

      <ProjectDrawer
        open={projectDrawerOpen}
        t={t}
        direction={projectDirection}
        activeMode={projectMode}
        position={projectPosition}
        peer={peer}
        peers={peers}
        vddStatus={vddStatus}
        installingVdd={installingVdd}
        vddAlert={vddAlert}
        remotePcSession={remotePcSession}
        onSelectPeer={(pid) => void window.duo.setActivePeer(pid)}
        onChangeDirection={(d) => {
          setProjectDirection(d);
          setDirection(d);
        }}
        onChangePosition={(pos) => {
          setProjectPosition(pos);
          if (projectMode === 'extend' && peer) {
            void handleApplyProjectMode('extend', projectDirection, peer, pos);
          }
        }}
        onSelectMode={(m) => {
          void handleApplyProjectMode(m);
          if (m !== 'extend' || (vddStatus && (vddStatus.driverInstalled || vddStatus.osDisplayCount >= 2))) {
            setProjectDrawerOpen(false);
          }
        }}
        onRemotePcSelectMode={(m) => {
          remotePcClientRef.current?.requestProjectMode(m, projectPosition);
          setProjectDrawerOpen(false);
        }}
        onInstallVdd={(cnt) => void handleInstallVdd(cnt)}
        onSetVddCount={(cnt) => void handleSetVddCount(cnt)}
        onOpenWinDisplaySettings={() => void window.duo?.openWindowsDisplaySettings?.()}
        onClose={() => setProjectDrawerOpen(false)}
      />

      <TitleBar
        t={t}
        uiMode={uiMode}
        accountSync={accountSync}
        onOpenAccountModal={() => setMinimalAccountModalOpen(true)}
        hasActiveControlSession={Boolean(telemetry.active || remotePcSession?.connected || controlledPeerIds.length > 0)}
        isHost={!remotePcSession?.connected}
        remotePcConnected={Boolean(remotePcSession?.connected)}
        remotePcHostIp={remotePcSession?.hostIp || ''}
        softApActive={Boolean(softApState?.active)}
        hasExternalNetwork={hasExternalNetwork}
        section={section}
        onSelectSection={setSection}
        peer={peer}
        peers={peers}
        rttMs={rttMs}
        updateInfo={updateInfo}
        onOpenSettings={() => {
          if (uiMode === 'minimal') setSettingsTab('appearance');
          setSettingsOpen(true);
        }}
        networkSpeed={networkSpeed}
        onOpenNetworkSpeed={() => setNetworkSpeedOpen(true)}
        onLogoSpeedTest={() => void handleLogoSpeedTest()}
        battery={hostBattery}
        screenOffActive={screenOffOverlay}
        onToggleScreenOff={() => setScreenOffOverlay((v) => !v)}
        projectMode={projectMode}
        onOpenProjectDrawer={() => setProjectDrawerOpen(true)}
        onOpenSendInstaller={() => setShowSendInstallerModal(true)}
        installerSendPercent={
          installerSendProgress && (installerSendProgress.active || (installerSendProgress.percent > 0 && installerSendProgress.percent < 100))
            ? installerSendProgress.percent
            : installerSendProgress?.completed
              ? 100
              : null
        }
        errorCount={logs.filter((l) => l.level === 'error').length}
      />

      <SendInstallerModal
        open={showSendInstallerModal}
        host={host}
        softAp={softApState}
        peers={peers}
        discoveredDevices={discoveredDevices}
        sendProgress={installerSendProgress}
        onStartSoftAp={async () => {
          const snap = await window.duo?.startSoftAp?.();
          if (snap) setSoftApState(snap);
        }}
        onStopSoftAp={async () => {
          const snap = await window.duo?.stopSoftAp?.();
          if (snap) setSoftApState(snap);
        }}
        onClose={() => setShowSendInstallerModal(false)}
      />

      {uiMode === 'advanced' && (
        <UsbConnectModal
          modeChooserPeer={usbModeChooserPeer}
          usbEvent={usbAttachEvent}
          onClaimHost={(serial) => {
            const usbPeer =
              peersRef.current.find((p) => p.transport === 'usb') ||
              peersRef.current.find((p) => p.os === 'android') ||
              null;
            sendControl({ type: 'usb_role_claimed', role: 'host_by_windows', serial: serial || '', broadcast: true });
            setUsbAttachEvent(null);
            if (usbPeer) setUsbModeChooserPeer(usbPeer);
          }}
          onSelectMode={(mode, usbPeer) => {
            setUsbModeChooserPeer(null);
            setUsbAttachEvent(null);
            if (mode === 'device_control') {
              markDeviceLoading(usbPeer.peerId, 'control', usbPeer);
              setControlledPeerIds([usbPeer.peerId]);
              setDirection('android_to_win');
              setSection('display');
              void window.duo?.openFloatingControlWindow?.([usbPeer.peerId]);
              window.setTimeout(() => clearDeviceLoading(usbPeer.peerId, false), 2600);
            } else {
              void handleApplyProjectMode(mode, 'win_to_android', usbPeer);
              setSection('display');
            }
          }}
          onInstallUsbApk={(serial) =>
            window.duo?.installUsbApk?.(serial) || Promise.resolve({ ok: false, error: 'Unavailable' })
          }
          onDismiss={() => {
            setUsbModeChooserPeer(null);
            setUsbAttachEvent(null);
          }}
        />
      )}

      {logoSpeedToast.visible && (() => {
        const snap = logoSpeedToast.snapshot || networkSpeed;
        const accent = speedColorForScore(snap.score);
        const signalLine =
          snap.rssiDbm !== null && snap.rssiDbm !== undefined
            ? (() => {
                const pct = Math.max(0, Math.min(100, Math.round((snap.rssiDbm + 100) * 2)));
                const strength = snap.rssiDbm >= -55 ? 'Rất mạnh' : snap.rssiDbm >= -67 ? 'Mạnh' : snap.rssiDbm >= -78 ? 'Khá' : 'Yếu';
                return `${snap.linkType} · ${snap.rssiDbm} dBm (${pct}% · ${strength})`;
              })()
            : snap.linkType;
        return (
          <div
            style={{
              position: 'fixed',
              top: 52,
              left: '50%',
              transform: 'translateX(-50%)',
              zIndex: 145,
              pointerEvents: 'none',
              display: 'inline-flex',
              alignItems: 'center',
              gap: 10,
              padding: '9px 16px',
              borderRadius: 18,
              background: 'var(--bg-surface)',
              border: `1.4px solid ${logoSpeedToast.testing ? 'var(--accent)' : accent}`,
              boxShadow: '0 14px 36px rgba(0, 0, 0, 0.24)',
              maxWidth: '92vw',
            }}
          >
            {logoSpeedToast.testing ? (
              <>
                <Loader2 size={15} className="duo-spin" color="var(--accent)" />
                <span style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--ink-primary)' }}>
                  Đang đo tốc độ & cường độ mạng...
                </span>
              </>
            ) : (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                  <span
                    style={{
                      padding: '2px 9px',
                      borderRadius: 999,
                      background: accent,
                      color: '#FFFFFF',
                      fontSize: 11,
                      fontWeight: 800,
                    }}
                  >
                    {snap.ratingLabel}
                  </span>
                  <span style={{ fontSize: 12, fontWeight: 700, fontFamily: 'var(--font-mono)', color: 'var(--ink-primary)' }}>
                    ↓ {snap.downloadMbps.toFixed(1)} Mbps · ↑ {snap.uploadMbps.toFixed(1)} Mbps · {snap.pingMs} ms
                  </span>
                </div>
                <div style={{ fontSize: 10.5, color: 'var(--ink-secondary)', fontWeight: 500 }}>
                  {signalLine}
                </div>
              </div>
            )}
          </div>
        );
      })()}

      {installerToast && (
        <div
          style={{
            padding: '8px 24px',
            background: '#D95D24',
            color: '#FFFFFF',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            fontSize: 12,
            fontWeight: 600,
          }}
        >
          <span>{installerToast}</span>
          <button
            className="btn-pill btn-light"
            style={{ height: 24, padding: '0 10px', fontSize: 11 }}
            onClick={() => setInstallerToast('')}
          >
            {t.dismiss}
          </button>
        </div>
      )}

      {pendingSecondOnlyConfirm && (
        <div
          style={{
            position: 'fixed',
            inset: 0,
            background: 'rgba(11,11,11,0.52)',
            backdropFilter: 'blur(6px)',
            zIndex: 125,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: 20,
          }}
        >
          <div
            style={{
              width: 470,
              maxWidth: '92vw',
              background: '#FFFFFF',
              border: '1px solid var(--border-hairline)',
              borderRadius: 24,
              padding: 24,
              boxShadow: '0 24px 60px rgba(0,0,0,0.32)',
              display: 'flex',
              flexDirection: 'column',
              gap: 14,
            }}
          >
            <div className="editorial-kicker" style={{ marginBottom: 0 }}>
              <span className="tri-left" />
              <span>XÁC NHẬN CHỈ MÀN HÌNH PHỤ</span>
              <span className="tri-right" />
            </div>
            <h2 style={{ margin: 0, fontSize: 20, fontWeight: 700, color: '#0B0B0B' }}>
              Màn hình phụ {pendingSecondOnlyConfirm.peerName} đã hiển thị chưa?
            </h2>
            <div style={{ fontSize: 13, color: '#4A4742', lineHeight: 1.55 }}>
              Hình ảnh đang được truyền sang <strong>{pendingSecondOnlyConfirm.peerName}</strong>. Để tránh mất hình trên cả hai máy, màn hình chính <strong>không tự tắt</strong> cho đến khi bạn xác nhận màn phụ đã lên hình.
            </div>
            <div
              style={{
                padding: '9px 12px',
                borderRadius: 12,
                background: pendingSecondOnlyConfirm.peerFrameReady ? '#EDF8F0' : '#FFF7F3',
                border: pendingSecondOnlyConfirm.peerFrameReady ? '1px solid #8AD19E' : '1px solid #F2B59A',
                fontSize: 12,
                fontWeight: 600,
                color: pendingSecondOnlyConfirm.peerFrameReady ? '#1E6F36' : '#B84515',
              }}
            >
              {pendingSecondOnlyConfirm.peerFrameReady
                ? `✓ ${pendingSecondOnlyConfirm.peerName} đã nhận và hiển thị khung hình.`
                : `⏳ Đang chờ xác nhận khung hình từ ${pendingSecondOnlyConfirm.peerName}...`}
            </div>
            <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end', flexWrap: 'wrap' }}>
              <button
                className="btn-pill btn-light"
                style={{ height: 40, padding: '0 16px' }}
                onClick={() => {
                  const targetP = peersRef.current.find((p) => p.peerId === pendingSecondOnlyConfirm.peerId) || peerRef.current;
                  const dir = pendingSecondOnlyConfirm.direction;
                  setPendingSecondOnlyConfirm(null);
                  void handleApplyProjectMode('duplicate', dir, targetP);
                }}
              >
                <span>Chưa hiện — Giữ màn chính</span>
              </button>
              <button
                className="btn-pill btn-accent"
                style={{ height: 40, padding: '0 18px', fontWeight: 700 }}
                onClick={async () => {
                  const confirmInfo = pendingSecondOnlyConfirm;
                  setPendingSecondOnlyConfirm(null);
                  if (confirmInfo.direction === 'win_to_android') {
                    await window.duo?.confirmSecondOnlyBlank?.({
                      peerId: confirmInfo.peerId,
                      peerName: confirmInfo.peerName,
                    });
                  } else {
                    sendControl({
                      type: 'set_android_screen_blank',
                      blank: true,
                      targetPeerId: confirmInfo.peerId,
                    });
                  }
                }}
              >
                <span>Đã hiển thị — Tắt màn chính</span>
              </button>
            </div>
          </div>
        </div>
      )}

      {incomingInstallerOffer && (
        <div
          style={{
            position: 'fixed',
            inset: 0,
            background: 'rgba(11,11,11,0.52)',
            backdropFilter: 'blur(6px)',
            zIndex: 120,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: 20,
          }}
        >
          <div
            style={{
              width: 460,
              maxWidth: '92vw',
              background: '#FFFFFF',
              border: '1px solid var(--border-hairline)',
              borderRadius: 24,
              padding: 24,
              boxShadow: '0 24px 60px rgba(0,0,0,0.32)',
              display: 'flex',
              flexDirection: 'column',
              gap: 14,
            }}
          >
            <div className="editorial-kicker" style={{ marginBottom: 0 }}>
              <span className="tri-left" />
              <span>YÊU CẦU NHẬN BỘ CÀI ĐẶT DUO</span>
              <span className="tri-right" />
            </div>
            <h2 style={{ margin: 0, fontSize: 20, fontWeight: 700, color: '#0B0B0B' }}>
              {incomingInstallerOffer.fromDeviceName} muốn gửi file cài đặt
            </h2>
            <div style={{ fontSize: 13, color: '#4A4742', lineHeight: 1.5 }}>
              Thiết bị <strong>{incomingInstallerOffer.fromDeviceName}</strong> ({incomingInstallerOffer.fromIp}) vừa đánh thức máy bạn và muốn gửi bộ cài{' '}
              <strong>{incomingInstallerOffer.fileName}</strong>
              {incomingInstallerOffer.sizeBytes > 0
                ? ` (${(incomingInstallerOffer.sizeBytes / 1048576).toFixed(1)} MB)`
                : ''}
              . Nếu bạn đồng ý, file sẽ được tải trực tiếp và mở trình cài đặt.
            </div>

            {installerProgress && (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 12, fontWeight: 600 }}>
                  <span>
                    {installerProgress.status === 'downloading'
                      ? `Đang tải xuống... ${installerProgress.percent}%`
                      : installerProgress.status === 'launching'
                        ? 'Đã tải xong — đang mở trình cài đặt...'
                        : installerProgress.status === 'done'
                          ? '✓ Đã mở trình cài đặt!'
                          : `Lỗi: ${installerProgress.error || 'Không tải được'}`}
                  </span>
                  {installerProgress.speedBps > 0 && (
                    <span>{(installerProgress.speedBps / 1048576).toFixed(1)} MB/s</span>
                  )}
                </div>
                <div style={{ height: 8, borderRadius: 99, background: '#ECE8E0', overflow: 'hidden' }}>
                  <div
                    style={{
                      height: '100%',
                      width: `${installerProgress.percent}%`,
                      background: installerProgress.status === 'error' ? '#D95D24' : '#0B0B0B',
                      transition: 'width 120ms ease',
                    }}
                  />
                </div>
              </div>
            )}

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10, marginTop: 4 }}>
              <button
                className="btn-pill btn-light"
                style={{ height: 42, fontSize: 13, fontWeight: 600 }}
                disabled={installerProgress?.status === 'downloading' || installerProgress?.status === 'launching'}
                onClick={() => void window.duo?.respondInstallerOffer?.(incomingInstallerOffer.offerId, false)}
              >
                Từ chối
              </button>
              <button
                className="btn-pill btn-accent"
                style={{ height: 42, fontSize: 13, fontWeight: 700 }}
                disabled={installerProgress?.status === 'downloading' || installerProgress?.status === 'launching'}
                onClick={() => void window.duo?.respondInstallerOffer?.(incomingInstallerOffer.offerId, true)}
              >
                {installerProgress?.status === 'downloading'
                  ? `Đang tải... ${Math.max(0, Math.min(100, Math.round(installerProgress.percent || 0)))}%`
                  : installerProgress?.status === 'launching'
                    ? 'Đang cài đặt...'
                    : installerProgress?.status === 'done'
                      ? 'Mở ngay'
                      : '✓ Đồng ý & Cài đặt'}
              </button>
            </div>
          </div>
        </div>
      )}

      {updateInfo?.updateAvailable &&
        Boolean(updateInfo.latestVersion) &&
        dismissedUpdateVersion !== updateInfo.latestVersion &&
        !settingsOpen &&
        !incomingInstallerOffer && (
          <div
            role="dialog"
            aria-label={`Có phiên bản mới DUO v${updateInfo.latestVersion}`}
            style={{
              position: 'fixed',
              top: 56,
              right: 20,
              width: 376,
              maxWidth: 'calc(100vw - 32px)',
              zIndex: 9600,
              borderRadius: 20,
              background: 'var(--bg-surface)',
              color: 'var(--ink-primary)',
              border: '1.5px solid #D95D24',
              boxShadow: '0 18px 48px rgba(0, 0, 0, 0.28)',
              padding: 16,
              display: 'flex',
              flexDirection: 'column',
              gap: 10,
            }}
          >
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
                <div
                  style={{
                    width: 34,
                    height: 34,
                    borderRadius: 11,
                    background: '#D95D24',
                    color: '#FFFFFF',
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                    flexShrink: 0,
                  }}
                >
                  <DownloadCloud size={18} />
                </div>
                <div style={{ minWidth: 0 }}>
                  <div
                    style={{
                      fontSize: 10,
                      fontWeight: 700,
                      letterSpacing: '0.1em',
                      color: '#D95D24',
                      fontFamily: 'var(--font-mono)',
                    }}
                  >
                    CẬP NHẬT MỚI · v{updateInfo.currentVersion} → v{updateInfo.latestVersion}
                  </div>
                  <div style={{ fontSize: 14.5, fontWeight: 700, color: 'var(--ink-primary)' }}>
                    Có phiên bản mới DUO v{updateInfo.latestVersion}
                  </div>
                </div>
              </div>
              <button
                type="button"
                aria-label="Đóng thông báo cập nhật"
                onClick={() => setDismissedUpdateVersion(updateInfo.latestVersion)}
                style={{
                  width: 28,
                  height: 28,
                  borderRadius: '50%',
                  border: '1px solid var(--border-hairline)',
                  background: 'var(--bg-canvas)',
                  color: 'var(--ink-primary)',
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'center',
                  cursor: 'pointer',
                  flexShrink: 0,
                }}
              >
                <X size={14} />
              </button>
            </div>

            {updateInfo.releaseNotes && (
              <div
                style={{
                  fontSize: 11.5,
                  color: 'var(--ink-secondary)',
                  lineHeight: 1.5,
                  whiteSpace: 'pre-wrap',
                  background: 'var(--bg-canvas)',
                  border: '1px solid var(--border-hairline)',
                  borderRadius: 10,
                  padding: '8px 10px',
                  maxHeight: 84,
                  overflowY: 'auto',
                }}
              >
                {updateInfo.releaseNotes}
              </div>
            )}

            {(downloadingExe || (updateBannerMsg && Boolean(downloadedExePath))) && (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 5 }}>
                <div style={{ fontSize: 11.5, fontWeight: 600, color: '#D95D24' }}>
                  {updateBannerMsg || `Đang tải... ${Math.max(0, Math.min(100, Math.round(downloadExePercent)))}%`}
                </div>
                {downloadingExe && (
                  <div style={{ height: 6, borderRadius: 99, background: 'var(--bg-canvas)', overflow: 'hidden' }}>
                    <div
                      style={{
                        height: '100%',
                        width: `${Math.max(0, Math.min(100, Math.round(downloadExePercent)))}%`,
                        background: '#D95D24',
                        transition: 'width 120ms ease',
                      }}
                    />
                  </div>
                )}
              </div>
            )}

            <div style={{ display: 'flex', gap: 8, marginTop: 2 }}>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ flex: 0.8, height: 36, fontSize: 12, fontWeight: 600 }}
                onClick={() => setDismissedUpdateVersion(updateInfo.latestVersion)}
              >
                {downloadingExe ? 'Thu gọn' : 'Để sau'}
              </button>
              {!downloadingExe && downloadedExePath ? (
                <button
                  type="button"
                  className="btn-pill btn-accent"
                  style={{ flex: 1.35, height: 36, fontSize: 12.5, fontWeight: 700 }}
                  onClick={() => void window.duo?.openFilePath?.(downloadedExePath)}
                >
                  Mở ngay
                </button>
              ) : (
                <button
                  type="button"
                  className="btn-pill btn-accent"
                  style={{ flex: 1.35, height: 36, fontSize: 12.5, fontWeight: 700 }}
                  disabled={downloadingExe}
                  onClick={() => void handleDownloadExeUpdate()}
                >
                  {downloadingExe
                    ? `Đang tải... ${Math.max(0, Math.min(100, Math.round(downloadExePercent)))}%`
                    : 'Cập nhật ngay'}
                </button>
              )}
            </div>
          </div>
        )}

      {updateBannerMsg && (
        <div
          style={{
            padding: '8px 24px',
            background: '#0A0A0A',
            color: '#F6F4F0',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            fontSize: 12,
          }}
        >
          <span>{updateBannerMsg}</span>
          <div style={{ display: 'flex', gap: 8 }}>
            {updateInfo?.updateAvailable && (updateInfo.windowsDownloadUrl || updateInfo.htmlUrl) && (
              <button
                className="btn-pill btn-accent"
                style={{ height: 26, padding: '0 12px', fontSize: 11 }}
                disabled={downloadingExe}
                onClick={() => void handleDownloadExeUpdate()}
              >
                {downloadingExe
                  ? `Đang tải... ${Math.max(0, Math.min(100, Math.round(downloadExePercent)))}%`
                  : `${t.downloadExeNow} (v${updateInfo.latestVersion})`}
              </button>
            )}
            {!downloadingExe && downloadedExePath && (
              <button
                className="btn-pill btn-accent"
                style={{ height: 26, padding: '0 12px', fontSize: 11 }}
                onClick={() => void window.duo?.openFilePath?.(downloadedExePath)}
              >
                Mở ngay
              </button>
            )}
            <button
              className="btn-pill btn-light"
              style={{ height: 26, padding: '0 10px', fontSize: 11 }}
              onClick={() => setUpdateBannerMsg('')}
            >
              {t.dismiss}
            </button>
          </div>
        </div>
      )}

      <audio
        ref={audioElRef}
        onTimeUpdate={(e) => setPositionSec(e.currentTarget.currentTime)}
        onLoadedMetadata={(e) => setDurationSec(e.currentTarget.duration || 0)}
        onEnded={() => skipTrack(1)}
      />

      <main className="duo-main" style={uiMode === 'minimal' && (section === 'connect' || section === 'music') ? { padding: 0, overflow: 'hidden' } : undefined}>
        <>
          {section === 'connect' && uiMode === 'minimal' && (
            <div style={{ position: 'relative', width: '100%', height: '100%', overflow: 'hidden' }}>
              <SuperDeviceView
                selfName={host?.deviceName || 'Windows PC'}
                devices={superDevices}
                connectingKey={superConnectingKey}
                bulkBusy={superBulkBusy}
                statusHint={superStatusHint}
                accountSync={accountSync}
                activeControlLabel={
                  remotePcSession?.connected
                    ? `Đang điều khiển ${remotePcSession.hostName}`
                    : (telemetry.active && direction === 'android_to_win') || controlledPeerIds.length > 0
                      ? `Đang điều khiển ${peer?.deviceName || 'thiết bị'}`
                      : ''
                }
                onReturnToControl={() => setMinimalControlOverlayOpen(true)}
                onSmartConnect={(node) => void handleSmartConnectDevice(node, 'control')}
                onExtendScreen={(node) => void handleSmartConnectDevice(node, 'extend')}
                onProjectMode={async (node, mode) => {
                  if (node.peer) {
                    void window.duo.setActivePeer(node.peer.peerId);
                    await handleApplyProjectMode(mode, 'win_to_android', node.peer);
                    if (mode === 'kvm') {
                      openDisplayOrMinimalOverlay('project', `Đã bật chuột/phím chung KVM với ${node.name}`);
                    } else if (mode === 'source_only') {
                      openDisplayOrMinimalOverlay('project', `Đã tắt chiếu màn hình trên ${node.name}`);
                    }
                  } else if (mode === 'extend') {
                    await handleSmartConnectDevice(node, 'extend');
                  } else {
                    await handleSmartConnectDevice(node, 'control');
                  }
                }}
                onOpenDisplayArrangement={() => {
                  void refreshVddStatus();
                  setMinimalArrangeOpen(true);
                }}
                onToggleAudioSpeaker={(node) => {
                  if (node.peer) {
                    void window.duo?.setPeerAudioSync?.(node.peer.peerId, !node.peer.audioSyncEnabled);
                  }
                }}
                onSendFileToDevice={(node) => {
                  if (node.peer) {
                    void window.duo?.pickAndSendFilesToPeers?.([node.peer.peerId]);
                  } else if (node.lanIp && node.os === 'windows') {
                    void window.duo?.pickAndSendFilesToRemoteHost?.(node.lanIp, node.lanPort || 19840);
                  } else {
                    setSection('files');
                  }
                }}
                onDisconnectDevice={(node) => {
                  if (node.peer) {
                    void window.duo?.disconnectPeer?.(node.peer.peerId);
                  } else if (remotePcSession?.connected && node.os === 'windows') {
                    handleDisconnectRemotePc();
                  }
                }}
                onRenameDevice={async (node, newName) => {
                  const targetId =
                    node.canonicalPeerId ||
                    node.peer?.peerId ||
                    node.discovered?.id ||
                    node.accountDevice?.deviceKey ||
                    node.lanIp ||
                    node.key;
                  const res = await window.duo?.setDisplayAlias?.(targetId, newName);
                  if (res?.nodes) setDisplayNodes(res.nodes);
                }}
                onRemoveDevice={async (node) => {
                  if (node.peer) {
                    await window.duo?.disconnectPeer?.(node.peer.peerId);
                  } else if (remotePcSession?.connected && node.os === 'windows') {
                    handleDisconnectRemotePc();
                  }
                  const targetId =
                    node.discovered?.id ||
                    node.canonicalPeerId ||
                    node.peer?.peerId ||
                    node.lanIp ||
                    '';
                  if (targetId) {
                    await window.duo?.removeDevice?.(targetId);
                  }
                  const hideTokens = [node.key, node.canonicalPeerId, node.hardwareSerial, node.lanIp].filter(
                    (x): x is string => Boolean(x && x.trim())
                  );
                  if (hideTokens.length > 0) {
                    setHiddenSuperDeviceIds((prev) => {
                      const next = Array.from(new Set([...prev, ...hideTokens]));
                      try {
                        localStorage.setItem('duo_hidden_super_devices', JSON.stringify(next));
                      } catch {
                        // ignore
                      }
                      return next;
                    });
                  }
                }}
                onToggleAllDevices={() => void handleToggleAllSuperDevices()}
                onRefreshScan={() => {
                  void refreshAdb();
                  void window.duo?.triggerAccountSyncNow?.();
                }}
                onOpenAccountModal={() => setMinimalAccountModalOpen(true)}
              />

              {/* Inline Minimalist Live Control Overlay (lives INSIDE Thiết bị — NEVER opens Màn hình tab!) */}
              {minimalControlOverlayOpen &&
                (remotePcSession?.connected ||
                  controlledPeerIds.length > 0 ||
                  (telemetry.active && direction === 'android_to_win')) && (
                  <div
                    style={{
                      position: 'absolute',
                      inset: 0,
                      zIndex: 60,
                      background: '#0D0D0D',
                    }}
                  >
                    <DisplayView
                      minimalOverlayMode
                      onMinimizeOverlay={() => setMinimalControlOverlayOpen(false)}
                      t={t}
                      host={host}
                      peer={peer}
                      peers={peers}
                      projectMode={projectMode}
                      showBatteryOverlay={showBatteryOverlay}
                      onToggleBatteryOverlay={(enabled) => {
                        setShowBatteryOverlay(enabled);
                        try {
                          localStorage.setItem('duo_show_battery_overlay', enabled ? '1' : 'false');
                        } catch {
                          // ignore
                        }
                        sendControl({ type: 'set_battery_overlay', enabled, broadcast: true });
                      }}
                      vddStatus={vddStatus}
                      displayNodes={displayNodes}
                      installingVdd={installingVdd}
                      vddAlert={vddAlert}
                      remotePcSession={remotePcSession}
                      onOpenProjectDrawer={() => {
                        void refreshVddStatus();
                        setProjectDrawerOpen(true);
                      }}
                      onQuickProjectMode={(m, targetP) => void handleApplyProjectMode(m, 'win_to_android', targetP || peer)}
                      onApplyDisplayLayout={async (nodes) => {
                        const res = await window.duo?.applyDisplayLayout?.(
                          nodes.map((n) => ({ deviceId: n.deviceId, x: n.x, y: n.y, isPrimary: n.isPrimary }))
                        );
                        if (res?.nodes) setDisplayNodes(res.nodes);
                        await refreshVddStatus();
                      }}
                      onRenameDisplayAlias={async (deviceId, customName) => {
                        const res = await window.duo?.setDisplayAlias?.(deviceId, customName);
                        if (res?.nodes) setDisplayNodes(res.nodes);
                      }}
                      onIdentifyDisplays={async () => {
                        await window.duo?.identifyDisplays?.(3000);
                      }}
                      onSetDeviceProjectMode={async (deviceId, m) => {
                        const p = peers.find((x) => x.peerId === deviceId);
                        if (p) await handleApplyProjectMode(m, 'win_to_android', p);
                      }}
                      onSetDeviceMinFps={async (deviceId, minFps) => {
                        const res = await window.duo?.setDisplayMinFps?.(deviceId, minFps);
                        if (res?.nodes) setDisplayNodes(res.nodes);
                        const ext = extendedSendersRef.current.get(deviceId);
                        if (ext) ext.sender.setMinFps(minFps);
                        else if (peerRef.current?.peerId === deviceId) screenSenderRef.current?.setMinFps(minFps);
                      }}
                      onExtendAllPeers={async () => {
                        for (const p of peers) {
                          await handleApplyProjectMode('extend', 'win_to_android', p);
                        }
                      }}
                      onKvmAllPeers={async () => {
                        for (const p of peers) {
                          await handleApplyProjectMode('kvm', 'win_to_android', p);
                        }
                      }}
                      kvmFocusedDeviceId={kvmFocusedDeviceId}
                      loadingDevices={loadingDevices}
                      onFocusKvmPeer={async (pid) => {
                        const st = await window.duo?.focusKvmPeer?.(pid);
                        if (st?.focusedDeviceId) setKvmFocusedDeviceId(st.focusedDeviceId);
                      }}
                      mesh={mesh}
                      onSetMeshMode={(mode) => void window.duo.setMeshMode(mode).then((m) => m && setMesh(m))}
                      onInstallVdd={(cnt) => void handleInstallVdd(cnt)}
                      onOpenWinDisplaySettings={() => void window.duo?.openWindowsDisplaySettings?.()}
                      onWakePeer={(pid) => void window.duo.wakeDevice(pid)}
                      onSelectPeer={(pid) => void window.duo.setActivePeer(pid)}
                      onAssignExtended={(p, mode) => void handleAssignExtended(p, mode)}
                      onRotateControlled={handleRotateControlled}
                      displays={displays}
                      selectedDisplayId={selectedDisplayId}
                      onSelectDisplay={(id) => {
                        setSelectedDisplayId(id);
                        void window.duo?.selectDisplay(id);
                      }}
                      direction={direction}
                      controlledPeerIds={controlledPeerIds}
                      onStartMultiAndroid={(ids) => startMultiAndroidToWindows(ids)}
                      onCloseAndroidScreen={(pid) => {
                        const remaining = controlledPeerIds.filter((id) => id !== pid);
                        closeSingleAndroidScreen(pid);
                        if (remaining.length === 0) setMinimalControlOverlayOpen(false);
                      }}
                      onChangeDirection={(d) => {
                        directionRef.current = d;
                        setDirection(d);
                      }}
                      settings={settings}
                      onUpdateSettings={handleUpdateSettings}
                      telemetry={telemetry}
                      onStartStream={handleStartStream}
                      onStopStream={() => {
                        stopStream(true, true);
                        setMinimalControlOverlayOpen(false);
                      }}
                      onSendControl={sendControl}
                      onSendRemotePcControl={(msg) => remotePcClientRef.current?.send(msg)}
                      onRemotePcProjectMode={(m) => remotePcClientRef.current?.requestProjectMode(m, projectPosition)}
                      onDisconnectRemotePc={() => {
                        void window.duo?.stopIrohHubProxy?.();
                        handleDisconnectRemotePc();
                        setMinimalControlOverlayOpen(false);
                      }}
                      networkSpeedMbps={networkSpeed.downloadMbps}
                      onSwitchRemoteToRdp={
                        remotePcSession?.hostOs === 'windows'
                          ? () => {
                              const target = (accountSync?.devices || []).find(
                                (d) =>
                                  d.os === 'windows' &&
                                  (d.deviceName === remotePcSession.hostName || d.lanIp === remotePcSession.hostIp)
                              );
                              if (target) void handleConnectAccountDeviceRdp(target);
                            }
                          : undefined
                      }
                      sourceWinVolume={sourceWinVolume}
                      sourceWinMuted={sourceWinMuted}
                      peerVolumes={peerVolumes}
                      syncAllVolumes={syncAllVolumes}
                      onToggleSyncAllVolumes={setSyncAllVolumes}
                      onSetSourceWinVolume={handleSetSourceWinVolume}
                      onToggleSourceWinMute={handleToggleSourceWinMute}
                      onSetPeerVolume={handleSetPeerVolume}
                      onTogglePeerMute={handleTogglePeerMute}
                      onSetAllVolumes={handleSetAllVolumes}
                      onToggleAllMute={handleToggleAllMute}
                      canvasRef={canvasRef}
                    />
                  </div>
                )}

              {/* Floating Display Arrangement Popover directly inside Thiết bị */}
              {minimalArrangeOpen && (
                <div
                  style={{
                    position: 'absolute',
                    inset: 0,
                    zIndex: 65,
                    background: 'rgba(11, 11, 13, 0.56)',
                    backdropFilter: 'blur(8px)',
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                    padding: 20,
                    overflowY: 'auto',
                  }}
                  onClick={() => setMinimalArrangeOpen(false)}
                >
                  <div
                    style={{ width: 880, maxWidth: '94vw', maxHeight: '88vh', overflowY: 'auto' }}
                    onClick={(e) => e.stopPropagation()}
                  >
                    <DisplayArrangementPanel
                      nodes={
                        displayNodes.length > 0
                          ? displayNodes
                          : [
                              {
                                deviceId: 'windows-host',
                                customName: host?.deviceName || 'Windows PC',
                                deviceName: host?.deviceName || 'Windows PC',
                                displayIndex: 1,
                                width: host?.screenWidth || 1920,
                                height: host?.screenHeight || 1080,
                                refreshRate: 60,
                                x: 0,
                                y: 0,
                                platform: 'windows',
                                isPrimary: true,
                                connected: true,
                                mode: 'source_only',
                                backingType: 'os_monitor',
                              },
                            ]
                      }
                      selectedDeviceId={peer?.peerId || 'windows-host'}
                      onSelectDevice={(id) => {
                        if (id !== 'windows-host') void window.duo.setActivePeer(id);
                      }}
                      onApplyLayout={async (nodes) => {
                        const res = await window.duo?.applyDisplayLayout?.(
                          nodes.map((n) => ({ deviceId: n.deviceId, x: n.x, y: n.y, isPrimary: n.isPrimary }))
                        );
                        if (res?.nodes) setDisplayNodes(res.nodes);
                        await refreshVddStatus();
                      }}
                      onRenameAlias={async (deviceId, customName) => {
                        const res = await window.duo?.setDisplayAlias?.(deviceId, customName);
                        if (res?.nodes) setDisplayNodes(res.nodes);
                      }}
                      onIdentify={async () => {
                        await window.duo?.identifyDisplays?.(3000);
                      }}
                      onSetDeviceMode={async (deviceId, m) => {
                        const p = peers.find((x) => x.peerId === deviceId);
                        if (p) await handleApplyProjectMode(m, 'win_to_android', p);
                      }}
                      onSetDeviceMinFps={async (deviceId, minFps) => {
                        const res = await window.duo?.setDisplayMinFps?.(deviceId, minFps);
                        if (res?.nodes) setDisplayNodes(res.nodes);
                        const ext = extendedSendersRef.current.get(deviceId);
                        if (ext) ext.sender.setMinFps(minFps);
                        else if (peerRef.current?.peerId === deviceId) screenSenderRef.current?.setMinFps(minFps);
                      }}
                      onExtendAll={async () => {
                        for (const p of peers) {
                          await handleApplyProjectMode('extend', 'win_to_android', p);
                        }
                      }}
                      onKvmAll={async () => {
                        for (const p of peers) {
                          await handleApplyProjectMode('kvm', 'win_to_android', p);
                        }
                      }}
                      kvmFocusedDeviceId={kvmFocusedDeviceId}
                      loadingDevices={loadingDevices}
                      onClose={() => setMinimalArrangeOpen(false)}
                    />
                  </div>
                </div>
              )}
            </div>
          )}

          {section === 'connect' && uiMode === 'advanced' && (
            <HubView
              t={t}
              host={host}
              peer={peer}
              peers={peers}
              discoveredDevices={discoveredDevices}
              remotePcSession={remotePcSession}
              projectMode={projectMode}
              onOpenProjectDrawer={(pid) => {
                if (pid) void window.duo.setActivePeer(pid);
                void refreshVddStatus();
                setProjectDrawerOpen(true);
              }}
              mesh={mesh}
              authState={authState}
              rttMs={rttMs}
              qrDataUrl={qrDataUrl}
              adbDevices={adbDevices}
              onRefreshAdb={() => void refreshAdb()}
              onEnableUsb={(serial) => window.duo.enableUsbBridge(serial)}
              onSelectPeer={(pid) => {
                void window.duo.setActivePeer(pid);
                const mp = peersRef.current.find((x) => x.peerId === pid);
                const mn = displayNodes.find((n) => n.deviceId === pid);
                if (mn?.mode || mp?.projectMode) {
                  setProjectMode(mn?.mode || mp!.projectMode!);
                }
              }}
              onAssignExtended={(p, mode) => void handleAssignExtended(p, mode)}
              onToggleMesh={(en) => void window.duo.setMeshEnabled(en).then((m) => m && setMesh(m))}
              onSetMeshMode={(mode) => void window.duo.setMeshMode(mode).then((m) => m && setMesh(m))}
              onSendPowerCommand={(opts) => window.duo.sendPowerCommand(opts)}
              onSetPrimaryMeshNode={(nid) => void window.duo.setPrimaryMeshNode(nid).then((m) => m && setMesh(m))}
              onSaveRelayUrl={async (url) => {
                await window.duo.setRelayUrl(url);
                await refreshAuthState();
              }}
              onSignOut={async () => {
                await window.duo.signOut();
                await refreshAuthState();
              }}
              onLaunchDirection={handleLaunchDirection}
              onWakeDevice={async (target, opts) => {
                const res = await window.duo.wakeDevice(target, opts);
                if (res?.installerPush) {
                  const msg = res.installerPush.delivered
                    ? `Đã đánh thức & gửi thông báo cài ${res.installerPush.fileName} — chờ thiết bị đồng ý.`
                    : `Đã đánh thức ${target}. Nếu máy chưa cài DUO, mở ${res.installerPush.installUrl} để tải ${res.installerPush.fileName}.`;
                  setInstallerToast(msg);
                  setTimeout(() => setInstallerToast((c) => (c === msg ? '' : c)), 9500);
                } else if (opts?.pushInstaller === false) {
                  const msg = `Đã gửi tín hiệu đánh thức tới ${target}.`;
                  setInstallerToast(msg);
                  setTimeout(() => setInstallerToast((c) => (c === msg ? '' : c)), 4500);
                }
              }}
              onInviteDevice={async (ip, pid) => {
                await window.duo.inviteDevice(ip, pid);
              }}
              onConnectRemotePc={handleConnectRemotePc}
              onConnectInternetPeer={handleConnectInternetPeer}
              accountSync={accountSync}
              onAccountSyncChange={(snap) => setAccountSync(snap)}
              onConnectAccountDeviceRdp={handleConnectAccountDeviceRdp}
              onPushAccountSettingsNow={pushLocalSettingsToAccount}
              onDisconnectRemotePc={handleDisconnectRemotePc}
              onReclaimHostFromRemote={handleReclaimHostFromRemote}
              onOpenRemotePcDisplay={() => setSection('display')}
              onRemoveDevice={async (idOrIp) => {
                await window.duo?.removeDevice?.(idOrIp);
              }}
            />
          )}

            {section === 'display' && uiMode === 'advanced' && (
              <DisplayView
                t={t}
                host={host}
                peer={peer}
                peers={peers}
                projectMode={projectMode}
                showBatteryOverlay={showBatteryOverlay}
                onToggleBatteryOverlay={(enabled) => {
                  setShowBatteryOverlay(enabled);
                  try {
                    localStorage.setItem('duo_show_battery_overlay', enabled ? '1' : 'false');
                  } catch {
                    // ignore
                  }
                  sendControl({ type: 'set_battery_overlay', enabled, broadcast: true });
                }}
                vddStatus={vddStatus}
                displayNodes={displayNodes}
                installingVdd={installingVdd}
                vddAlert={vddAlert}
                remotePcSession={remotePcSession}
                onOpenProjectDrawer={() => {
                  void refreshVddStatus();
                  setProjectDrawerOpen(true);
                }}
                onQuickProjectMode={(m, targetP) => void handleApplyProjectMode(m, 'win_to_android', targetP || peer)}
                onApplyDisplayLayout={async (nodes) => {
                  const res = await window.duo?.applyDisplayLayout?.(
                    nodes.map((n) => ({ deviceId: n.deviceId, x: n.x, y: n.y, isPrimary: n.isPrimary }))
                  );
                  if (res?.nodes) setDisplayNodes(res.nodes);
                  if (res && !res.ok) {
                    setVddAlert(res.error || 'Không thể di chuyển màn hình OS (ChangeDisplaySettingsExW)');
                  } else {
                    setVddAlert('');
                  }
                  await refreshVddStatus();
                }}
                onRenameDisplayAlias={async (deviceId, customName) => {
                  const res = await window.duo?.setDisplayAlias?.(deviceId, customName);
                  if (res?.nodes) setDisplayNodes(res.nodes);
                }}
                onIdentifyDisplays={async () => {
                  await window.duo?.identifyDisplays?.(3000);
                }}
                onSetDeviceProjectMode={async (deviceId, m) => {
                  const p = peers.find((x) => x.peerId === deviceId);
                  if (p) await handleApplyProjectMode(m, 'win_to_android', p);
                }}
                onSetDeviceMinFps={async (deviceId, minFps) => {
                  const res = await window.duo?.setDisplayMinFps?.(deviceId, minFps);
                  if (res?.nodes) setDisplayNodes(res.nodes);
                  const ext = extendedSendersRef.current.get(deviceId);
                  if (ext) ext.sender.setMinFps(minFps);
                  else if (peerRef.current?.peerId === deviceId) screenSenderRef.current?.setMinFps(minFps);
                }}
                onExtendAllPeers={async () => {
                  for (const p of peers) {
                    await handleApplyProjectMode('extend', 'win_to_android', p);
                  }
                }}
                onKvmAllPeers={async () => {
                  for (const p of peers) {
                    await handleApplyProjectMode('kvm', 'win_to_android', p);
                  }
                }}
                kvmFocusedDeviceId={kvmFocusedDeviceId}
                loadingDevices={loadingDevices}
                onFocusKvmPeer={async (pid) => {
                  const st = await window.duo?.focusKvmPeer?.(pid);
                  if (st?.focusedDeviceId) setKvmFocusedDeviceId(st.focusedDeviceId);
                }}
                mesh={mesh}
                onSetMeshMode={(mode) => void window.duo.setMeshMode(mode).then((m) => m && setMesh(m))}
                onInstallVdd={(cnt) => void handleInstallVdd(cnt)}
                onOpenWinDisplaySettings={() => void window.duo?.openWindowsDisplaySettings?.()}
                onWakePeer={(pid) => void window.duo.wakeDevice(pid)}
                onSelectPeer={(pid) => {
                  void window.duo.setActivePeer(pid);
                  const mp = peersRef.current.find((x) => x.peerId === pid);
                  const mn = displayNodes.find((n) => n.deviceId === pid);
                  if (mn?.mode || mp?.projectMode) {
                    setProjectMode(mn?.mode || mp!.projectMode!);
                  }
                }}
                onAssignExtended={(p, mode) => void handleAssignExtended(p, mode)}
                onRotateControlled={handleRotateControlled}
                displays={displays}
                selectedDisplayId={selectedDisplayId}
                onSelectDisplay={(id) => {
                  setSelectedDisplayId(id);
                  void window.duo?.selectDisplay(id);
                }}
                direction={direction}
                controlledPeerIds={controlledPeerIds}
                onStartMultiAndroid={(ids) => startMultiAndroidToWindows(ids)}
                onCloseAndroidScreen={closeSingleAndroidScreen}
                onChangeDirection={(d) => {
                  winStreamGenRef.current++;
                  if (telemetryRef.current.active && telemetryRef.current.direction !== d) {
                    stopStream(true);
                  }
                  directionRef.current = d;
                  setDirection(d);
                }}
                settings={settings}
                onUpdateSettings={handleUpdateSettings}
                telemetry={telemetry}
                onStartStream={handleStartStream}
                onStopStream={() => stopStream(true, true)}
                onSendControl={sendControl}
                onSendRemotePcControl={(msg) => remotePcClientRef.current?.send(msg)}
                onRemotePcProjectMode={(m) => remotePcClientRef.current?.requestProjectMode(m, projectPosition)}
                onDisconnectRemotePc={() => {
                  void window.duo?.stopIrohHubProxy?.();
                  handleDisconnectRemotePc();
                }}
                networkSpeedMbps={networkSpeed.downloadMbps}
                onSwitchRemoteToRdp={
                  remotePcSession?.hostOs === 'windows'
                    ? () => {
                        const target = (accountSync?.devices || []).find(
                          (d) =>
                            d.os === 'windows' &&
                            (d.deviceName === remotePcSession.hostName || d.lanIp === remotePcSession.hostIp)
                        );
                        if (target) {
                          void handleConnectAccountDeviceRdp(target);
                        }
                      }
                    : undefined
                }
                sourceWinVolume={sourceWinVolume}
                sourceWinMuted={sourceWinMuted}
                peerVolumes={peerVolumes}
                syncAllVolumes={syncAllVolumes}
                onToggleSyncAllVolumes={setSyncAllVolumes}
                onSetSourceWinVolume={handleSetSourceWinVolume}
                onToggleSourceWinMute={handleToggleSourceWinMute}
                onSetPeerVolume={handleSetPeerVolume}
                onTogglePeerMute={handleTogglePeerMute}
                onSetAllVolumes={handleSetAllVolumes}
                onToggleAllMute={handleToggleAllMute}
                canvasRef={canvasRef}
              />
            )}

            {section === 'files' && (
              <FilesView
                t={t}
                peer={
                  peer ||
                  (remotePcSession?.connected
                    ? {
                        peerId: 'remote-pc',
                        connected: true,
                        deviceName: remotePcSession.hostName,
                        os: 'windows',
                        screenWidth: remotePcSession.screenWidth,
                        screenHeight: remotePcSession.screenHeight,
                        rotation: 0,
                        remoteIp: remotePcSession.hostIp,
                        androidHttpPort: 19841,
                        meshProxyPort: 19845,
                        transport: 'lan',
                        displaySlot: 2,
                        displayMode: 'mirror',
                        audioSyncEnabled: true,
                        cachedTracks: {},
                        clockOffsetMs: 0,
                        rttMs: remotePcSession.rttMs,
                        netInterfaces: [],
                        estimatedMbps: 500,
                        connectedAt: Date.now(),
                      }
                    : null)
                }
                peers={peers}
                discoveredDevices={discoveredDevices}
                downloadsDir={host?.downloadsDir || 'Downloads/DUO'}
                transfers={transfers}
                onPickAndSend={async () => {
                  if (remotePcSession?.connected && !peer) {
                    const res = await window.duo?.pickAndSendFilesToRemoteHost?.(
                      remotePcSession.hostIp,
                      remotePcSession.port
                    );
                    if (Array.isArray(res)) {
                      setTransfers((prev) => [
                        ...res.map((r, i) => ({
                          id: `rpc-out-${Date.now()}-${i}`,
                          name: r.name,
                          size: r.bytes || 0,
                          transferred: r.ok ? r.bytes || 0 : 0,
                          direction: 'outgoing' as const,
                          status: r.ok ? ('done' as const) : ('error' as const),
                          localPath: '',
                          speedBps: 0,
                          createdAt: Date.now(),
                          error: r.error,
                        })),
                        ...prev,
                      ]);
                    }
                  } else {
                    void window.duo?.pickAndSendFiles();
                  }
                }}
                onPickAndSendToPeers={(targetIds) => {
                  void window.duo?.pickAndSendFilesToPeers?.(targetIds);
                }}
                onDropFiles={async (paths, targetIds) => {
                  if (remotePcSession?.connected && !peer) {
                    const res = await window.duo?.uploadFilePathsToRemoteHost?.(
                      remotePcSession.hostIp,
                      remotePcSession.port,
                      paths
                    );
                    if (Array.isArray(res)) {
                      setTransfers((prev) => [
                        ...res.map((r, i) => ({
                          id: `rpc-drop-${Date.now()}-${i}`,
                          name: r.name,
                          size: r.bytes || 0,
                          transferred: r.ok ? r.bytes || 0 : 0,
                          direction: 'outgoing' as const,
                          status: r.ok ? ('done' as const) : ('error' as const),
                          localPath: '',
                          speedBps: 0,
                          createdAt: Date.now(),
                          error: r.error,
                        })),
                        ...prev,
                      ]);
                    }
                  } else if (targetIds && targetIds.length > 0 && window.duo?.sendFilePathsToPeers) {
                    void window.duo.sendFilePathsToPeers(paths, targetIds);
                  } else {
                    void window.duo?.sendFilePaths(paths);
                  }
                }}
                onPickAndSendBluetooth={(btAddr) => {
                  void window.duo?.pickAndSendFileViaBluetooth?.(btAddr);
                }}
                onOpenSendInstaller={() => setShowSendInstallerModal(true)}
                onPushInstallerToBtTarget={(bt) => {
                  void window.duo?.sendInstallerSmart?.({
                    targetOs: bt.deviceType === 'windows' ? 'windows' : 'auto',
                    method: 'bluetooth_bait',
                    targetName: bt.name,
                    btAddress: bt.address,
                  });
                }}
                onShareFileNearby={(fp) => {
                  void window.duo?.shareFileNearby?.(fp);
                }}
                onSendFileViaBluetooth={(fp, btAddr) => {
                  void window.duo?.sendFileViaBluetooth?.(fp, btAddr);
                }}
                onCopyFilesClipboard={(fps, mode) =>
                  window.duo?.copyFilesClipboard?.(fps, mode) || Promise.resolve({ ok: false, count: 0 })
                }
                onOpenDownloads={() => void window.duo?.openDownloadsFolder()}
                onSelectDownloadsFolder={async () => {
                  const next = await window.duo?.selectDownloadsFolder?.();
                  if (next) setHost((prev) => (prev ? { ...prev, downloadsDir: next } : prev));
                }}
                onResetDownloadsFolder={async () => {
                  const next = await window.duo?.resetDownloadsFolder?.();
                  if (next) setHost((prev) => (prev ? { ...prev, downloadsDir: next } : prev));
                }}
                onOpenFile={(fp) => void window.duo?.openFilePath?.(fp)}
                onRevealFile={(fp) => void window.duo?.revealFile(fp)}
                onResumeTransfer={(id) => void window.duo?.resumeTransfer?.(id)}
                onDeleteTransfers={async (ids) => {
                  const next = await window.duo?.deleteTransfers?.(ids, true);
                  if (Array.isArray(next)) setTransfers(next);
                  else setTransfers((prev) => prev.filter((item) => !ids.includes(item.id)));
                }}
                onClearTransfers={async () => {
                  const next = await window.duo?.clearTransfers?.(true);
                  if (Array.isArray(next)) setTransfers(next);
                  else setTransfers([]);
                }}
              />
            )}

            {section === 'music' && uiMode === 'minimal' && (
              <MinimalAudioView
                hostName={host?.deviceName || 'Windows PC'}
                peers={peers}
                windowsTracks={windowsTracks}
                androidTracks={[...androidTracks, ...(remotePcSession?.remoteTracks || [])]}
                currentTrack={currentTrack}
                isPlaying={isPlaying}
                positionSec={positionSec}
                durationSec={durationSec}
                audioLevel={audioLevel}
                allSyncing={allSyncing}
                allSyncStatus={allSyncStatus}
                sourceWinVolume={sourceWinVolume}
                sourceWinMuted={sourceWinMuted}
                peerVolumes={peerVolumes}
                liveBridgeDirection={liveBridgeDirection}
                spatialDevices={spatialDevices}
                spatialConfig={spatialConfig}
                spatialCalibrationState={spatialCalState}
                onChangeSpatialConfig={handleChangeSpatialConfig}
                onResetSpatialLayout={handleResetSpatialLayout}
                onRunSpatialCalibration={() => void handleRunSpatialCalibration('calibrate')}
                onRunSpatialVerification={() => void handleRunSpatialCalibration('distance')}
                onHeadphonesFullSync={() => void handleHeadphonesFullSync()}
                onAddMusicFiles={async () => {
                  const res = await window.duo?.addMusicFiles();
                  if (res) setWindowsTracks(res.tracks);
                }}
                onPlayTrack={(tr) => void playTrack(tr)}
                onTogglePlay={togglePlay}
                onSeek={handleSeek}
                onNext={() => skipTrack(1)}
                onPrev={() => skipTrack(-1)}
                onSetSourceWinVolume={handleSetSourceWinVolume}
                onToggleSourceWinMute={handleToggleSourceWinMute}
                onSetPeerVolume={handleSetPeerVolume}
                onTogglePeerMute={handleTogglePeerMute}
                onSetAllVolumes={handleSetAllVolumes}
                onToggleAllMute={handleToggleAllMute}
                onTogglePeerAudioSync={(pid, en) => void window.duo.setPeerAudioSync(pid, en)}
                onToggleLiveBridge={(d) => void handleToggleLiveBridge(d)}
              />
            )}

            {section === 'music' && uiMode === 'advanced' && (
              <MusicView
                t={t}
                hostName={host?.deviceName || 'Windows PC'}
                peer={peer}
                peers={peers}
                windowsTracks={windowsTracks}
                androidTracks={[...androidTracks, ...(remotePcSession?.remoteTracks || [])]}
                currentTrack={currentTrack}
                isPlaying={isPlaying}
                positionSec={positionSec}
                durationSec={durationSec}
                volume={volume}
                sourceWinVolume={sourceWinVolume}
                sourceWinMuted={sourceWinMuted}
                peerVolumes={peerVolumes}
                syncAllVolumes={syncAllVolumes}
                onToggleSyncAllVolumes={setSyncAllVolumes}
                outputTarget={outputTarget}
                qualityMode={qualityMode}
                liveBridgeDirection={liveBridgeDirection}
                audioLevel={audioLevel}
                syncTelemetry={musicSyncTelemetry}
                onPlayTrack={(t) => void playTrack(t)}
                onTogglePlay={togglePlay}
                onNext={() => skipTrack(1)}
                onPrev={() => skipTrack(-1)}
                onSeek={handleSeek}
                onVolumeChange={handleVolumeChange}
                onSetSourceWinVolume={handleSetSourceWinVolume}
                onToggleSourceWinMute={handleToggleSourceWinMute}
                onSetPeerVolume={handleSetPeerVolume}
                onTogglePeerMute={handleTogglePeerMute}
                onSetAllVolumes={handleSetAllVolumes}
                onToggleAllMute={handleToggleAllMute}
                onOutputChange={handleOutputChange}
                onQualityModeChange={setQualityMode}
                onTogglePeerAudioSync={(pid, en) => void window.duo.setPeerAudioSync(pid, en)}
                onRetryPeerSync={(pid) => sendControl({ type: 'music_sync_retry', targetPeerId: pid })}
                onPrecacheCurrentQueue={() => {
                  const ids = windowsTracks.slice(0, 5).map((t) => t.id);
                  if (ids.length > 0) void window.duo.precacheMusic(ids);
                }}
                onToggleLiveBridge={(d) => void handleToggleLiveBridge(d)}
                onAddMusicFolder={async () => {
                  const res = await window.duo?.addMusicFolder();
                  if (res) setWindowsTracks(res.tracks);
                }}
                onAddMusicFiles={async () => {
                  const res = await window.duo?.addMusicFiles();
                  if (res) setWindowsTracks(res.tracks);
                }}
                onRescanMusic={async () => {
                  const res = await window.duo?.rescanMusic();
                  if (res) setWindowsTracks(res.tracks);
                }}
                spatialDevices={spatialDevices}
                spatialConfig={spatialConfig}
                onChangeSpatialConfig={handleChangeSpatialConfig}
                onResetSpatialLayout={handleResetSpatialLayout}
                onResetSpatialMicCalibration={handleResetSpatialMicCalibration}
                onRefreshMics={() => void handleRefreshMics()}
                onRunSpatialCalibration={() => void handleRunSpatialCalibration('calibrate')}
                onRunSpatialVerification={() => void handleRunSpatialCalibration('distance')}
                spatialCalibrationState={spatialCalState}
                onAllSync={() => void handleAllSyncMusic()}
                allSyncing={allSyncing}
                allSyncStatus={allSyncStatus}
                hasExternalNetwork={hasExternalNetwork}
                softAp={softApState}
                onStartSoftAp={async () => {
                  const snap = await window.duo?.startSoftAp?.();
                  if (snap) setSoftApState(snap);
                }}
                onStopSoftAp={async () => {
                  const snap = await window.duo?.stopSoftAp?.();
                  if (snap) setSoftApState(snap);
                }}
                onOpenBluetoothAudioSettings={() => void window.duo?.openBluetoothAudioSettings?.()}
              />
            )}
        </>
      </main>

      {/* HotspotSync Offline Startup Prompt Modal */}
      {hotspotSyncPromptOpen && (
        <div
          style={{
            position: 'fixed',
            inset: 0,
            zIndex: 99985,
            background: 'rgba(0,0,0,0.72)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: 20,
          }}
        >
          <div
            style={{
              width: 500,
              maxWidth: '100%',
              background: '#161619',
              color: '#FFFFFF',
              border: '1.5px solid #D95D24',
              borderRadius: 20,
              padding: 20,
              boxShadow: '0 24px 60px rgba(0,0,0,0.58)',
              display: 'flex',
              flexDirection: 'column',
              gap: 14,
            }}
          >
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
              <div style={{ fontSize: 15, fontWeight: 700, color: '#FFFFFF' }}>
                Không có mạng — Bật HotspotSync?
              </div>
              <button
                type="button"
                className="btn-pill btn-dark"
                style={{ height: 28, padding: '0 10px', fontSize: 11.5 }}
                onClick={() => {
                  hotspotPromptDismissedRef.current = true;
                  setHotspotSyncPromptOpen(false);
                }}
              >
                Để sau
              </button>
            </div>
            <div style={{ fontSize: 12.5, color: '#D4D4DC', lineHeight: 1.55 }}>
              DUO phát hiện thiết bị hiện không có kết nối Internet, Wi-Fi, 4G/5G hay mạng dây. Bạn có muốn bật tính năng <strong>HotspotSync</strong> để máy Host tự tạo mạng Wi-Fi cục bộ cho các thiết bị khác kết nối và dùng đầy đủ mọi tính năng (điều khiển Android, chiếu Windows, gửi tệp, gửi App, Truyền âm thanh...)?
            </div>

            {softApState?.active && (
              <div
                style={{
                  display: 'flex',
                  gap: 14,
                  alignItems: 'center',
                  flexWrap: 'wrap',
                  background: '#111114',
                  border: '1px solid rgba(217,93,36,0.55)',
                  borderRadius: 12,
                  padding: 12,
                }}
              >
                {softApState.wifiQrDataUrl && (
                  <div style={{ background: '#FFFFFF', padding: 8, borderRadius: 10, flexShrink: 0 }}>
                    <img
                      src={softApState.wifiQrDataUrl}
                      alt="HotspotSync Wi-Fi QR"
                      style={{ width: 120, height: 120, display: 'block' }}
                    />
                  </div>
                )}
                <div style={{ flex: 1, minWidth: 180, display: 'flex', flexDirection: 'column', gap: 5, fontSize: 12.5 }}>
                  <div style={{ color: '#4ADE80', fontWeight: 700 }}>HotspotSync đã sẵn sàng</div>
                  <div>
                    <span style={{ color: '#A0A0AA' }}>SSID: </span>
                    <strong style={{ fontFamily: 'var(--font-mono)' }}>{softApState.ssid}</strong>
                  </div>
                  <div>
                    <span style={{ color: '#A0A0AA' }}>Mật khẩu: </span>
                    <strong style={{ fontFamily: 'var(--font-mono)' }}>{softApState.password}</strong>
                  </div>
                  <div>
                    <span style={{ color: '#A0A0AA' }}>IP Host: </span>
                    <strong style={{ fontFamily: 'var(--font-mono)' }}>{softApState.hostIp}:19840</strong>
                  </div>
                </div>
              </div>
            )}

            {softApState?.error && !softApState.active && (
              <div style={{ fontSize: 12, color: '#FCA5A5' }}>
                Lỗi bật HotspotSync: {softApState.error}
              </div>
            )}

            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'flex-end', gap: 8 }}>
              {softApState?.active ? (
                <>
                  <button
                    type="button"
                    className="btn-pill btn-dark"
                    style={{ height: 34, padding: '0 14px', fontSize: 12.5 }}
                    onClick={async () => {
                      const snap = await window.duo?.stopSoftAp?.();
                      if (snap) setSoftApState(snap);
                    }}
                  >
                    Tắt HotspotSync
                  </button>
                  <button
                    type="button"
                    className="btn-pill btn-accent"
                    style={{ height: 34, padding: '0 16px', fontSize: 12.5, fontWeight: 700, color: '#0B0B0B' }}
                    onClick={() => {
                      hotspotPromptDismissedRef.current = true;
                      setHotspotSyncPromptOpen(false);
                    }}
                  >
                    Bắt đầu dùng DUO
                  </button>
                </>
              ) : (
                <>
                  <button
                    type="button"
                    className="btn-pill btn-dark"
                    style={{ height: 34, padding: '0 14px', fontSize: 12.5 }}
                    onClick={() => {
                      hotspotPromptDismissedRef.current = true;
                      setHotspotSyncPromptOpen(false);
                    }}
                  >
                    Không bật
                  </button>
                  <button
                    type="button"
                    className="btn-pill btn-accent"
                    disabled={hotspotSyncBusy}
                    style={{ height: 34, padding: '0 16px', fontSize: 12.5, fontWeight: 700, color: '#0B0B0B' }}
                    onClick={async () => {
                      setHotspotSyncBusy(true);
                      try {
                        const snap = await window.duo?.startSoftAp?.();
                        if (snap) setSoftApState(snap);
                      } finally {
                        setHotspotSyncBusy(false);
                      }
                    }}
                  >
                    {hotspotSyncBusy ? 'Đang tạo HotspotSync...' : 'Bật HotspotSync'}
                  </button>
                </>
              )}
            </div>
          </div>
        </div>
      )}

      {/* Secondary Device 5s Cinematic DUO Intro Overlay (persistent pre-warmed <video> -> ZERO first-run decode lag!) */}
      <div
        aria-hidden={!secondaryModeLoading}
        style={{
          position: 'fixed',
          inset: 0,
          zIndex: secondaryModeLoading ? 99997 : -1,
          background:
            secondaryModeLoading && !secondaryModeLoading.fadingOut ? 'rgba(5, 5, 7, 1)' : 'rgba(5, 5, 7, 0)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          visibility: secondaryModeLoading ? 'visible' : 'hidden',
          opacity: secondaryModeLoading ? 1 : 0,
          transition: secondaryModeLoading ? 'background 2000ms cubic-bezier(0.22, 1, 0.36, 1)' : 'none',
          pointerEvents: secondaryModeLoading && !secondaryModeLoading.fadingOut ? 'auto' : 'none',
          willChange: 'opacity',
        }}
      >
        <video
          ref={introVideoRef}
          src={introBlobUrl || undefined}
          preload="auto"
          playsInline
          muted
          onLoadedData={handleIntroPrewarmLoaded}
          style={{
            width: '100%',
            height: '100%',
            objectFit: 'contain',
            background: '#050507',
            opacity: secondaryModeLoading && !secondaryModeLoading.fadingOut ? 1 : 0,
            transform: secondaryModeLoading && secondaryModeLoading.fadingOut ? 'scale(1.038)' : 'scale(1)',
            transition: secondaryModeLoading
              ? 'opacity 2000ms cubic-bezier(0.22, 1, 0.36, 1), transform 2000ms cubic-bezier(0.22, 1, 0.36, 1)'
              : 'none',
            willChange: 'opacity, transform',
          }}
        />
        {secondaryModeLoading && (
          <div
            style={{
              position: 'absolute',
              bottom: 26,
              left: 0,
              right: 0,
              display: 'flex',
              justifyContent: 'center',
              pointerEvents: 'none',
              opacity: secondaryModeLoading.fadingOut ? 0 : 1,
              transition: 'opacity 1400ms ease',
            }}
          >
            <span
              style={{
                padding: '6px 14px',
                borderRadius: 999,
                background: 'rgba(11, 11, 14, 0.72)',
                border: '1px solid rgba(217, 93, 36, 0.45)',
                color: '#E6E2DA',
                fontSize: 12,
                fontWeight: 600,
              }}
            >
              #{secondaryModeLoading.displaySlot} · {secondaryModeLoading.deviceName} ·{' '}
              <strong style={{ color: '#D95D24' }}>{secondaryModeLoading.modeLabel}</strong>
            </span>
          </div>
        )}
      </div>

      {/* Screen-Off Audio Mode Pure Black Overlay */}
      {screenOffOverlay && (
        <div
          onClick={() => setScreenOffOverlay(false)}
          style={{
            position: 'fixed',
            inset: 0,
            zIndex: 99998,
            background: '#000000',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            cursor: 'pointer',
            userSelect: 'none',
          }}
        >
          <div
            style={{
              padding: '28px 44px',
              borderRadius: 24,
              background: '#000000',
              border: '2px solid #D95D24',
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              gap: 8,
              textAlign: 'center',
            }}
          >
            <div style={{ fontSize: 13, fontWeight: 700, color: '#D95D24', letterSpacing: '0.08em' }}>
              CHẾ ĐỘ TẮT MÀN HÌNH · PHÁT ÂM THANH NỀN
            </div>
            <div style={{ fontSize: 12, color: '#A8A8B2' }}>
              Âm thanh & kết nối DUO vẫn đang chạy bình thường · Chạm vào màn hình để bật lại
            </div>
          </div>
        </div>
      )}

      {/* 2-Second Gray Top-Center File Received Notification Toast */}
      {fileReceivedToast && (
        <div
          style={{
            position: 'fixed',
            top: 14,
            left: '50%',
            transform: 'translateX(-50%)',
            zIndex: 99999,
            background: 'rgba(60, 60, 68, 0.94)',
            border: '1px solid #5A5A64',
            color: '#FFFFFF',
            borderRadius: 999,
            padding: '8px 18px',
            fontSize: 12.5,
            fontWeight: 600,
            boxShadow: '0 8px 26px rgba(0,0,0,0.36)',
            pointerEvents: 'none',
            whiteSpace: 'nowrap',
            maxWidth: '86vw',
            overflow: 'hidden',
            textOverflow: 'ellipsis',
          }}
        >
          {fileReceivedToast}
        </div>
      )}
    </div>
  );
};
