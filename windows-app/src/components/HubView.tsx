import React, { useLayoutEffect, useRef, useState } from 'react';
import {
  ArrowLeftRight,
  Check,
  ChevronDown,
  ChevronUp,
  Copy,
  Globe,
  Laptop,
  LogOut,
  Monitor,
  Network,
  Play,
  Power,
  QrCode,
  Radio,
  RefreshCw,
  ShieldCheck,
  Smartphone,
  Unplug,
  Usb,
  Wifi,
  X,
  Zap,
} from 'lucide-react';
import { RemotePcSession } from '../codecs/remotePcClient';
import { DuoStrings } from '../i18n';
import {
  AccountSyncSnapshot,
  AdbDevice,
  AuthStateSnapshot,
  DiscoveredAndroidDevice,
  HostInfo,
  MeshMode,
  MeshSnapshot,
  PeerInfo,
  PowerAction,
  ProjectMode,
  StreamDirection,
  SyncedAccountDevice,
} from '../types';
import { MeshModeBar } from './MeshModeBar';
import { AdaptiveBondingPanel } from './AdaptiveBondingPanel';
import { AccountSyncCard } from './AccountSyncCard';
import { InternetRemoteCard } from './InternetRemoteCard';
import { PowerControlModal } from './PowerControlModal';

interface HubViewProps {
  t: DuoStrings;
  host: HostInfo | null;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  discoveredDevices: DiscoveredAndroidDevice[];
  remotePcSession: RemotePcSession | null;
  projectMode: ProjectMode;
  onOpenProjectDrawer: (peerId?: string) => void;
  mesh: MeshSnapshot | null;
  authState: AuthStateSnapshot | null;
  rttMs: number;
  qrDataUrl: string;
  adbDevices: AdbDevice[];
  onRefreshAdb: () => void;
  onEnableUsb: (serial?: string) => Promise<{ ok: boolean; error?: string }>;
  onSelectPeer: (peerId: string) => void;
  onAssignExtended: (peer: PeerInfo, mode: 'mirror' | 'extend') => void;
  onToggleMesh: (enabled: boolean) => void;
  onSetMeshMode?: (mode: MeshMode) => void;
  onSendPowerCommand?: (opts: {
    targetPeerId: string;
    action: PowerAction;
    delaySec?: number;
  }) => Promise<{ ok: boolean; message: string; scheduledFor?: number }>;
  onSetPrimaryMeshNode: (nodeId: string) => void;
  onSaveRelayUrl: (url: string) => Promise<void>;
  onSignOut: () => Promise<void>;
  onLaunchDirection: (direction: StreamDirection, peerId?: string) => void;
  onWakeDevice: (targetIdOrIp: string, opts?: { pushInstaller?: boolean; targetOs?: 'android' | 'windows' }) => Promise<void>;
  onInviteDevice: (ip: string, peerId?: string) => Promise<void>;
  onConnectRemotePc: (ip: string, port?: number, name?: string, asMonitor2?: boolean) => void;
  onConnectInternetPeer?: (opts: {
    url: string;
    token: string;
    deviceName: string;
    deviceId: string;
    os?: 'windows' | 'android';
  }) => void;
  accountSync?: AccountSyncSnapshot | null;
  onAccountSyncChange?: (snap: AccountSyncSnapshot | null) => void;
  onConnectAccountDeviceRdp?: (dev: SyncedAccountDevice) => Promise<void>;
  onPushAccountSettingsNow?: () => void;
  onDisconnectRemotePc: () => void;
  onReclaimHostFromRemote?: () => void;
  onOpenRemotePcDisplay: () => void;
  onRemoveDevice: (idOrIp: string) => Promise<void>;
}

export const HubView: React.FC<HubViewProps> = ({
  t,
  host,
  peer,
  peers,
  discoveredDevices,
  remotePcSession,
  onOpenProjectDrawer,
  mesh,
  authState,
  rttMs,
  qrDataUrl,
  adbDevices,
  onRefreshAdb,
  onEnableUsb,
  onToggleMesh,
  onSetMeshMode,
  onSendPowerCommand,
  onSaveRelayUrl,
  onSignOut,
  onLaunchDirection,
  onWakeDevice,
  onInviteDevice,
  onConnectRemotePc,
  onConnectInternetPeer,
  accountSync,
  onAccountSyncChange,
  onConnectAccountDeviceRdp,
  onPushAccountSettingsNow,
  onDisconnectRemotePc,
  onReclaimHostFromRemote,
  onOpenRemotePcDisplay,
  onRemoveDevice,
}) => {
  const [showMoreOptions, setShowMoreOptions] = useState(false);
  const [copied, setCopied] = useState(false);
  const [copiedId, setCopiedId] = useState(false);
  const [relayInput, setRelayInput] = useState(authState?.relayUrl || '');
  const [manualPcIp, setManualPcIp] = useState('');
  const [manualTargetOs, setManualTargetOs] = useState<'android' | 'windows'>('android');
  const [relaySaving, setRelaySaving] = useState(false);
  const [busyWakeId, setBusyWakeId] = useState<string>('');
  const [busyConnectId, setBusyConnectId] = useState<string>('');
  const [usbStatus, setUsbStatus] = useState('');
  const [powerTarget, setPowerTarget] = useState<PeerInfo | null>(null);
  const [deleteRevealedId, setDeleteRevealedId] = useState<string | null>(null);
  const [revealedCardId, setRevealedCardId] = useState<string | null>(null);
  const cardRefs = useRef<Map<string, HTMLDivElement>>(new Map());
  const prevCardRectsRef = useRef<Map<string, DOMRect>>(new Map());
  const holdTimerRef = React.useRef<number | null>(null);
  const holdTriggeredRef = React.useRef<boolean>(false);

  const startHoldForDelete = (cardId: string) => {
    if (holdTimerRef.current) window.clearTimeout(holdTimerRef.current);
    holdTriggeredRef.current = false;
    holdTimerRef.current = window.setTimeout(() => {
      holdTriggeredRef.current = true;
      setDeleteRevealedId((cur) => (cur === cardId ? null : cardId));
      holdTimerRef.current = null;
    }, 480);
  };

  const [actionDeviceModal, setActionDeviceModal] = useState<DiscoveredAndroidDevice | null>(null);
  const cancelHoldForDelete = () => {
    if (holdTimerRef.current) {
      window.clearTimeout(holdTimerRef.current);
      holdTimerRef.current = null;
    }
  };

  const makeCardHoldProps = (cardId: string, discoveredDev?: DiscoveredAndroidDevice) => ({
    tabIndex: 0,
    onMouseDown: (e: React.MouseEvent) => {
      if (e.button === 0) startHoldForDelete(cardId);
    },
    onMouseUp: cancelHoldForDelete,
    onMouseLeave: cancelHoldForDelete,
    onTouchStart: () => startHoldForDelete(cardId),
    onTouchEnd: cancelHoldForDelete,
    onTouchCancel: cancelHoldForDelete,
    onKeyDown: (e: React.KeyboardEvent) => {
      if (e.key === 'Escape' && deleteRevealedId === cardId) {
        setDeleteRevealedId(null);
        return;
      }
      if ((e.key === 'Enter' || e.key === ' ') && e.target === e.currentTarget && !e.repeat) {
        startHoldForDelete(cardId);
      }
    },
    onKeyUp: (e: React.KeyboardEvent) => {
      if ((e.key === 'Enter' || e.key === ' ') && e.target === e.currentTarget) {
        cancelHoldForDelete();
        if (!holdTriggeredRef.current && discoveredDev) {
          setActionDeviceModal(discoveredDev);
        }
      }
    },
    onClickCapture: (e: React.MouseEvent) => {
      if (holdTriggeredRef.current) {
        e.stopPropagation();
        e.preventDefault();
        holdTriggeredRef.current = false;
      }
    },
  });
  const [pendingInstallPrompt, setPendingInstallPrompt] = useState<{
    targetIdOrIp: string;
    targetOs: 'android' | 'windows';
    displayName: string;
    reason: 'uninstalled' | 'outdated' | 'monitor2';
    currentVersion?: string;
    ip: string;
  } | null>(null);
  const [wakeInfoBanner, setWakeInfoBanner] = useState('');

  const compareSemVer = (a?: string, b?: string): number => {
    const pa = (a || '').replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
    const pb = (b || '').replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
    for (let i = 0; i < 3; i++) {
      const d = (pa[i] || 0) - (pb[i] || 0);
      if (d !== 0) return d;
    }
    return 0;
  };
  const localVersion = host?.version || '6.5.0';

  const addressText = host ? `${host.primaryIp}:${host.port}` : '127.0.0.1:19840';
  const deviceId = authState?.deviceId || host?.deviceId || '000-000-000';
  const relayConnected = Boolean(authState?.relayStatus?.connected);

  const normalizeDevName = (name?: string): string => {
    const clean = (name || '')
      .replace(/\s*[·•-]\s*USB(?:-C)?(?:\s*0ms)?$/i, '')
      .replace(/\s*\(USB(?:-C)?\)$/i, '')
      .trim()
      .toLowerCase();
    if (!clean || clean === 'android' || clean === 'windows pc' || /^\d{1,3}(\.\d{1,3}){3}$/.test(clean)) {
      return '';
    }
    return clean.replace(/[^a-z0-9]/g, '');
  };

  const formatTransportLabel = (ip?: string, transport?: string, rtt?: number): string => {
    const cleanIp = (ip || '').trim();
    const isUsb =
      transport === 'usb' ||
      cleanIp === '127.0.0.1' ||
      cleanIp === 'localhost' ||
      cleanIp.startsWith('192.168.42.');
    if (isUsb) return rtt && rtt > 0 ? `USB / Type-C · ${rtt}ms` : 'USB / Type-C · 0ms';
    const isHotspot =
      transport === 'p2p' ||
      cleanIp.startsWith('192.168.137.') ||
      cleanIp.startsWith('192.168.43.') ||
      cleanIp.startsWith('192.168.49.');
    if (isHotspot) return cleanIp ? `Hotspot · ${cleanIp}` : 'Hotspot';
    if (cleanIp && cleanIp !== 'global-relay') return `Wi-Fi · ${cleanIp}`;
    return transport === 'cloud' ? 'Cloud Relay' : 'Chưa có IP';
  };

  const renderTransportIcon = (ip?: string, transport?: string) => {
    const cleanIp = (ip || '').trim();
    const isUsb =
      transport === 'usb' ||
      cleanIp === '127.0.0.1' ||
      cleanIp === 'localhost' ||
      cleanIp.startsWith('192.168.42.');
    if (isUsb) return <Usb size={12} color="#D95D24" strokeWidth={2.3} style={{ flexShrink: 0 }} />;
    const isHotspot =
      transport === 'p2p' ||
      cleanIp.startsWith('192.168.137.') ||
      cleanIp.startsWith('192.168.43.') ||
      cleanIp.startsWith('192.168.49.');
    if (isHotspot) return <Radio size={12} color="#D95D24" strokeWidth={2.3} style={{ flexShrink: 0 }} />;
    if (transport === 'cloud') return <Globe size={12} color="#D95D24" strokeWidth={2.2} style={{ flexShrink: 0 }} />;
    return <Wifi size={12} color="#D95D24" strokeWidth={2.3} style={{ flexShrink: 0 }} />;
  };

  // Merge connected peers + auto-discovered Android & Windows PC devices into ONE deduplicated, stably ordered list!
  // Connected devices ALWAYS come first (sorted stably by displaySlot/connectedAt);
  // Disconnected devices follow in strictly stable firstSeenMs order (never jumping on online/IP changes!).
  const sortedPeers = [...peers].sort(
    (a, b) => (a.displaySlot || 99) - (b.displaySlot || 99) || (a.connectedAt || 0) - (b.connectedAt || 0) || a.peerId.localeCompare(b.peerId)
  );
  const isPlaceholderDevId = (id?: string): boolean => {
    const clean = (id || '').trim();
    return (
      !clean ||
      clean.startsWith('ip-') ||
      clean.startsWith('usb-') ||
      clean.startsWith('win-192.') ||
      clean.startsWith('win-10.') ||
      clean.startsWith('win-172.')
    );
  };
  const connectedPeerIds = new Set(sortedPeers.map((p) => p.peerId));
  const connectedIps = new Set(
    sortedPeers.map((p) => p.remoteIp).filter((ip) => ip && ip !== '127.0.0.1' && ip !== 'localhost')
  );
  const connectedUsbNameKeys = new Set<string>();
  for (const p of sortedPeers) {
    if (p.transport === 'usb' || p.remoteIp === '127.0.0.1') {
      const nm = normalizeDevName(p.deviceName);
      const md = normalizeDevName(p.deviceModel);
      if (nm) connectedUsbNameKeys.add(`${p.os}:${nm}`);
      if (md) connectedUsbNameKeys.add(`${p.os}:${md}`);
    }
  }
  if (remotePcSession?.connected) {
    if (remotePcSession.hostIp && remotePcSession.hostIp !== '127.0.0.1') connectedIps.add(remotePcSession.hostIp);
  }

  const nearbyOnly = discoveredDevices
    .filter((d) => {
      if (connectedPeerIds.has(d.id)) return false;
      const hasRealId = !isPlaceholderDevId(d.id);
      const nonLoopIp = d.ip && d.ip !== '127.0.0.1' && d.ip !== 'localhost' ? d.ip : '';
      if (nonLoopIp && connectedIps.has(nonLoopIp)) {
        // Only hide by IP if no connected peer at that IP has a conflicting real peerId
        const conflict = sortedPeers.some(
          (p) => p.remoteIp === nonLoopIp && hasRealId && !isPlaceholderDevId(p.peerId) && p.peerId !== d.id
        );
        if (!conflict) return false;
      }
      // NEVER hide a distinct physical device (e.g. 2x HTC 5G Hub with different real peerIds) by model/name!
      // Only collapse placeholder/loopback USB shadow entries against a USB-connected peer.
      if (!hasRealId && !nonLoopIp) {
        const nm = normalizeDevName(d.name);
        const md = normalizeDevName(d.deviceModel);
        if (nm && connectedUsbNameKeys.has(`${d.os}:${nm}`)) return false;
        if (md && connectedUsbNameKeys.has(`${d.os}:${md}`)) return false;
      }
      return true;
    })
    .sort(
      (a, b) =>
        (a.firstSeenMs || Number.MAX_SAFE_INTEGER) - (b.firstSeenMs || Number.MAX_SAFE_INTEGER) ||
        a.id.localeCompare(b.id)
    );
  const totalCount = sortedPeers.length + nearbyOnly.length + (remotePcSession?.connected ? 1 : 0);

  const cardOrderSig = [
    remotePcSession ? `remote:${remotePcSession.hostIp}:${remotePcSession.port}` : '',
    ...sortedPeers.map((p) => `peer:${p.peerId}`),
    ...nearbyOnly.map((d) => `near:${d.id}`),
  ].join('|');

  // Smooth FLIP reorder animation whenever a device connects (glides smoothly to top) or disconnects (glides smoothly down)
  useLayoutEffect(() => {
    const nextRects = new Map<string, DOMRect>();
    for (const [key, el] of cardRefs.current.entries()) {
      if (!el || !el.isConnected) continue;
      const rect = el.getBoundingClientRect();
      nextRects.set(key, rect);
      const prev = prevCardRectsRef.current.get(key);
      if (prev) {
        const dx = prev.left - rect.left;
        const dy = prev.top - rect.top;
        if (Math.abs(dx) > 1.5 || Math.abs(dy) > 1.5) {
          el.style.transition = 'none';
          el.style.transform = `translate3d(${dx}px, ${dy}px, 0)`;
          void el.offsetWidth;
          el.style.transition = 'transform 420ms cubic-bezier(0.22, 1, 0.36, 1)';
          el.style.transform = 'translate3d(0, 0, 0)';
        }
      }
    }
    prevCardRectsRef.current = nextRects;
  }, [cardOrderSig]);

  const registerCardRef = (key: string) => (el: HTMLDivElement | null) => {
    if (el) cardRefs.current.set(key, el);
    else cardRefs.current.delete(key);
  };

  const handleWake = async (idOrIp: string, targetOs?: 'android' | 'windows') => {
    setBusyWakeId(idOrIp);
    try {
      const matchedPeer = peers.find((p) => p.peerId === idOrIp || p.remoteIp === idOrIp);
      const matchedDisc = discoveredDevices.find((d) => d.id === idOrIp || d.ip === idOrIp);
      const resolvedOs: 'android' | 'windows' = targetOs || matchedPeer?.os || matchedDisc?.os || 'android';
      let duoInstalled = Boolean(matchedPeer || matchedDisc?.duoInstalled || matchedDisc?.version);
      let remoteVer = matchedPeer?.version || matchedDisc?.version || '';
      let displayName = matchedPeer?.deviceName || matchedDisc?.name || idOrIp;
      let targetIp = matchedPeer?.remoteIp || matchedDisc?.ip || idOrIp;

      if (!duoInstalled || !remoteVer) {
        try {
          const probed = await window.duo.probeDeviceStatus(idOrIp, resolvedOs);
          if (probed) {
            duoInstalled = probed.duoInstalled;
            remoteVer = probed.version || remoteVer;
            if (probed.name && probed.name !== targetIp) displayName = probed.name;
            if (probed.ip) targetIp = probed.ip;
          }
        } catch {
          // ignore probe network errors
        }
      }

      // Always send wake packet cleanly without blindly pushing installer first
      await onWakeDevice(idOrIp, { pushInstaller: false, targetOs: resolvedOs });

      if (!duoInstalled) {
        setPendingInstallPrompt({
          targetIdOrIp: idOrIp,
          targetOs: resolvedOs,
          displayName,
          reason: 'uninstalled',
          ip: targetIp,
        });
      } else if (!remoteVer || compareSemVer(remoteVer, localVersion) < 0) {
        setPendingInstallPrompt({
          targetIdOrIp: idOrIp,
          targetOs: resolvedOs,
          displayName,
          reason: 'outdated',
          currentVersion: remoteVer,
          ip: targetIp,
        });
      } else {
        const note = `Đã đánh thức ${displayName} (đã cài bản mới nhất v${remoteVer}).`;
        setWakeInfoBanner(note);
        setTimeout(() => setWakeInfoBanner((c) => (c === note ? '' : c)), 4500);
      }
    } finally {
      setTimeout(() => setBusyWakeId(''), 1000);
    }
  };

  const handleActAsMonitor2 = async (dev: DiscoveredAndroidDevice) => {
    setBusyConnectId(dev.id);
    try {
      let duoInstalled = Boolean(dev.duoInstalled || dev.version);
      if (!duoInstalled) {
        try {
          const probed = await window.duo.probeDeviceStatus(dev.ip, dev.os);
          duoInstalled = Boolean(probed?.duoInstalled);
        } catch {
          duoInstalled = false;
        }
      }
      if (!duoInstalled) {
        setPendingInstallPrompt({
          targetIdOrIp: dev.ip,
          targetOs: dev.os,
          displayName: dev.name || dev.ip,
          reason: 'monitor2',
          ip: dev.ip,
        });
        return;
      }
      if (dev.os === 'windows') {
        onConnectRemotePc(dev.ip, dev.port || 19840, dev.name, true);
      } else {
        await onInviteDevice(dev.ip, dev.id);
      }
    } finally {
      setTimeout(() => setBusyConnectId(''), 1200);
    }
  };

  const handleConnectNearby = async (dev: DiscoveredAndroidDevice) => {
    if (dev.os === 'windows') {
      onConnectRemotePc(dev.ip, dev.port || 19840, dev.name, false);
      return;
    }
    setBusyConnectId(dev.id);
    await onInviteDevice(dev.ip, dev.id);
    setTimeout(() => setBusyConnectId(''), 2500);
  };

  const handleUsb = async (serial?: string) => {
    setUsbStatus('');
    const res = await onEnableUsb(serial);
    if (res.ok) {
      setUsbStatus('USB 0ms OK');
      onRefreshAdb();
    } else {
      setUsbStatus(res.error || 'USB Error');
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0, overflow: 'auto', gap: 22 }}>
      {/* Clean Minimal Editorial Header */}
      <div className="section-header-row" style={{ marginBottom: 0 }}>
        <div>
          <div className="editorial-kicker" style={{ marginBottom: 10 }}>
            <span className="tri-left" />
            <span>{host?.deviceName || 'Windows PC'} · {addressText} · PC↔PC · PC↔Android</span>
            <span className="tri-right" />
          </div>
          <h1 className="editorial-headline" style={{ fontSize: 32 }}>
            {t.hubHeadline1}
            <strong>{t.hubHeadlineBold1}</strong>
            {' '}
            {t.hubHeadline2}
            <strong>{t.hubHeadlineBold2}</strong>
          </h1>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
          {authState?.session && (
            <div className="status-pill" style={{ gap: 7 }}>
              <ShieldCheck size={13} color="var(--accent)" />
              <span>{authState.session.channel.toUpperCase()}</span>
              <button
                className="win-btn"
                style={{ width: 20, height: 20 }}
                onClick={() => void onSignOut()}
                title="Sign out"
              >
                <LogOut size={11} />
              </button>
            </div>
          )}
          <button
            className="btn-pill btn-dark"
            style={{ height: 38 }}
            onClick={() => onOpenProjectDrawer(peer?.peerId)}
          >
            <Monitor size={14} color="#D95D24" />
            <span>{t.projectBtn} (Win+P)</span>
          </button>
        </div>
      </div>

      {/* Unified Auto-Discovered & Connected Devices Grid (Android + Windows PC!) — 1 Click & Use! */}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
            <span style={{ fontSize: 14, fontWeight: 700, color: 'var(--ink-primary)' }}>
              {t.nearbyDevicesTitle} ({totalCount})
            </span>
            <span style={{ fontSize: 11, color: 'var(--ink-muted)' }}>
              Nhấn giữ chuột, chạm hoặc OK D-Pad trên thiết bị để hiện ✕ xóa
            </span>
          </div>
          <button
            className="btn-pill btn-light"
            style={{ height: 30, padding: '0 12px', fontSize: 11.5 }}
            onClick={() => {
              void window.duo?.clearDismissedDevices?.();
              onRefreshAdb();
            }}
          >
            <RefreshCw size={12} />
            <span>Scan</span>
          </button>
        </div>

        {totalCount === 0 ? (
          <div
            style={{
              background: '#FFFFFF',
              border: '1px solid var(--border-hairline)',
              borderRadius: 24,
              padding: '44px 28px',
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              justifyContent: 'center',
              textAlign: 'center',
              gap: 14,
            }}
          >
            <div
              style={{
                width: 72,
                height: 72,
                borderRadius: '50%',
                background: '#0A0A0A',
                color: '#FFFFFF',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
              }}
            >
              <Smartphone size={28} strokeWidth={1.6} />
            </div>
            <div style={{ fontSize: 17, fontWeight: 600 }}>{t.awaitingDevices}</div>
            <div style={{ fontSize: 13, color: 'var(--ink-secondary)', maxWidth: 460, lineHeight: 1.55 }}>
              {t.nearbyDevicesHint}
            </div>
          </div>
        ) : (
          <div className="duo-hub-devices-grid">
            {/* Active Outgoing PC-to-PC Session Card */}
            {remotePcSession && (
              <div
                className="duo-device-card"
                style={{
                  background: '#0B0B0B',
                  color: '#FFFFFF',
                  border: '1.5px solid #0B0B0B',
                  boxShadow: '0 14px 36px rgba(0, 0, 0, 0.16)',
                }}
              >
                <div className="duo-device-card-header">
                  <div className="duo-device-card-identity">
                    <div
                      style={{
                        width: 40,
                        height: 40,
                        borderRadius: '50%',
                        background: '#D95D24',
                        color: '#FFFFFF',
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        flexShrink: 0,
                      }}
                    >
                      <Laptop size={19} />
                    </div>
                    <div className="duo-device-card-meta">
                      <div className="duo-device-card-name" title={remotePcSession.hostName}>
                        {remotePcSession.hostName}
                      </div>
                      <div className="duo-device-card-sub" style={{ color: '#B4B0A8' }}>
                        {remotePcSession.connected ? (
                          renderTransportIcon(remotePcSession.hostIp, remotePcSession.isUsb ? 'usb' : undefined)
                        ) : (
                          <span className="status-dot" />
                        )}
                        <span>
                          {remotePcSession.hostOs === 'android' ? 'Android Host ↔ PC' : 'PC Host ↔ PC'} ·{' '}
                          {remotePcSession.connected ? t.deviceStatusConnected : t.connectingBtn}
                          {remotePcSession.rttMs > 0 ? ` · ${remotePcSession.rttMs}ms` : ''}
                        </span>
                      </div>
                    </div>
                  </div>
                  <button
                    className="btn-pill duo-device-card-wake"
                    style={{ background: '#1E1E1E', color: '#E0DCD4', border: '1px solid #333' }}
                    onClick={onDisconnectRemotePc}
                  >
                    <Unplug size={12} />
                    <span>{t.disconnectRemotePc}</span>
                  </button>
                </div>

                {remotePcSession.lastError && (
                  <div style={{ fontSize: 11.5, color: '#FF9B71', overflowWrap: 'anywhere' }}>{remotePcSession.lastError}</div>
                )}

                <div className="duo-device-card-actions-dual">
                  <button
                    className="btn-pill btn-light"
                    style={{ background: '#FFFFFF', color: '#0B0B0B' }}
                    onClick={onOpenRemotePcDisplay}
                  >
                    <Play size={13} fill="currentColor" style={{ flexShrink: 0 }} />
                    <span>{t.connectPcNow}</span>
                  </button>
                  <button
                    className="btn-pill btn-accent"
                    onClick={() => onOpenProjectDrawer()}
                  >
                    <Monitor size={14} style={{ flexShrink: 0 }} />
                    <span>{t.projectBtn}</span>
                  </button>
                </div>
                {onReclaimHostFromRemote && (
                  <button
                    className="btn-pill"
                    style={{
                      width: '100%',
                      background: 'rgba(217, 93, 36, 0.16)',
                      color: '#FF9B71',
                      border: '1px solid #D95D24',
                      justifyContent: 'center',
                      fontWeight: 700,
                      fontSize: 12,
                      padding: '8px 12px',
                    }}
                    onClick={onReclaimHostFromRemote}
                  >
                    <ArrowLeftRight size={13} color="#D95D24" style={{ flexShrink: 0 }} />
                    <span>Tôi là Host (Đảo vai trò)</span>
                  </button>
                )}
              </div>
            )}

            {/* Connected Incoming Peers (Android OR Another Windows PC connected as Monitor #2/#3!) */}
            {sortedPeers.map((p) => {
              const waking = busyWakeId === p.peerId;
              const isWinPeer = p.os === 'windows';
              const showDelete = deleteRevealedId === p.peerId;
              return (
                <div
                  key={p.peerId}
                  ref={registerCardRef(p.peerId)}
                  {...makeCardHoldProps(p.peerId)}
                  className={`duo-device-card${showDelete ? ' is-delete-revealed' : ''}`}
                  style={{
                    background: '#FFFFFF',
                    border: showDelete ? '1.5px solid #D95D24' : '1.5px solid #0B0B0B',
                    boxShadow: '0 12px 32px rgba(0, 0, 0, 0.06)',
                  }}
                >
                  {showDelete && (
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        setDeleteRevealedId(null);
                        void onRemoveDevice(p.peerId);
                      }}
                      title="Xóa thiết bị"
                      style={{
                        position: 'absolute',
                        top: 10,
                        right: 10,
                        width: 28,
                        height: 28,
                        borderRadius: '50%',
                        border: '1.5px solid #0B0B0B',
                        background: '#D95D24',
                        color: '#FFFFFF',
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        cursor: 'pointer',
                        zIndex: 4,
                      }}
                    >
                      <X size={14} strokeWidth={2.5} />
                    </button>
                  )}
                  <div className="duo-device-card-header">
                    <div className="duo-device-card-identity">
                      <div
                        style={{
                          width: 40,
                          height: 40,
                          borderRadius: '50%',
                          background: '#0A0A0A',
                          color: '#FFFFFF',
                          display: 'flex',
                          alignItems: 'center',
                          justifyContent: 'center',
                          fontWeight: 700,
                          fontSize: 13.5,
                          flexShrink: 0,
                        }}
                      >
                        #{p.displaySlot}
                      </div>
                      <div className="duo-device-card-meta">
                        <div className="duo-device-card-title-row">
                          <span className="duo-device-card-name" style={{ color: '#0B0B0B' }} title={p.deviceName}>
                            {p.deviceName}
                          </span>
                          <span className="mono-badge" style={{ fontSize: 10, padding: '1px 6px', flexShrink: 0 }}>
                            {isWinPeer ? 'PC' : 'Android'}
                          </span>
                        </div>
                        <div className="duo-device-card-sub">
                          {renderTransportIcon(p.remoteIp, p.transport)}
                          <span>
                            {t.deviceStatusConnected} · {formatTransportLabel(p.remoteIp, p.transport, rttMs)}
                          </span>
                        </div>
                      </div>
                    </div>

                    <button
                      className="btn-pill btn-light duo-device-card-wake"
                      disabled={waking}
                      onClick={() => void handleWake(p.peerId)}
                      title={t.wakeBtn}
                    >
                      <Zap size={13} color="#D95D24" style={{ flexShrink: 0 }} />
                      <span>{waking ? t.wakingBtn : t.wakeBtn}</span>
                    </button>
                  </div>

                  {/* Big 1-Click Actions: Clicking "Điều khiển" again disconnects back to "Kết nối ngay" */}
                  <div className="duo-device-card-actions">
                    <button
                      className="btn-pill btn-dark duo-action-primary"
                      title="Nhấn lại để ngắt kết nối và quay về Kết nối ngay"
                      onClick={() => {
                        void window.duo?.disconnectPeer?.(p.peerId);
                      }}
                    >
                      <Check size={13} />
                      <span>{t.controlNowBtn}</span>
                    </button>
                    <button
                      className="btn-pill btn-accent duo-action-primary"
                      onClick={() => onOpenProjectDrawer(p.peerId)}
                    >
                      <Monitor size={13} />
                      <span>{t.projectBtn}</span>
                    </button>
                    <button
                      className="btn-pill btn-light duo-action-icon"
                      title={`Đảo vai trò: ${p.deviceName} làm HOST · Máy này làm màn hình phụ`}
                      onClick={(e) => {
                        e.stopPropagation();
                        void window.duo?.becomeClientOfPeer?.(p.peerId).then((res) => {
                          if (res && !res.ok) {
                            const errMsg = `Không thể đảo vai trò với ${p.deviceName}: ${res.error || 'Chưa sẵn sàng'}`;
                            setWakeInfoBanner(errMsg);
                            setTimeout(() => setWakeInfoBanner((c) => (c === errMsg ? '' : c)), 5000);
                          }
                        });
                      }}
                    >
                      <ArrowLeftRight size={14} color="#D95D24" />
                    </button>
                    <button
                      className="btn-pill btn-light duo-action-icon"
                      title="Mở màn hình điều khiển thiết bị"
                      onClick={(e) => {
                        e.stopPropagation();
                        if (isWinPeer) onConnectRemotePc(p.remoteIp, 19840, p.deviceName, false);
                        else onLaunchDirection('android_to_win', p.peerId);
                      }}
                    >
                      <Play size={13} fill="currentColor" />
                    </button>
                    <button
                      className="btn-pill btn-light duo-action-icon"
                      title="Nguồn (Tắt máy / Khởi động lại / Hẹn giờ)"
                      onClick={(e) => {
                        e.stopPropagation();
                        setPowerTarget(p);
                      }}
                    >
                      <Power size={14} />
                    </button>
                  </div>
                </div>
              );
            })}

            {/* Auto-Discovered / Saved Nearby Devices (BOTH Android AND Windows PCs!) */}
            {nearbyOnly.map((dev) => {
              const waking = busyWakeId === dev.id;
              const connecting = busyConnectId === dev.id;
              const isPc = dev.os === 'windows';
              const showDelete = deleteRevealedId === dev.id;
              const isRevealed = revealedCardId === dev.id || connecting || waking;
              return (
                <div
                  key={dev.id}
                  ref={registerCardRef(dev.id)}
                  {...makeCardHoldProps(dev.id, dev)}
                  className={`duo-device-card is-disconnected-card${isRevealed ? ' is-revealed' : ''}${showDelete ? ' is-delete-revealed' : ''}`}
                  style={{
                    background: '#FFFFFF',
                    border: showDelete ? '1.5px solid #D95D24' : '1px solid var(--border-hairline)',
                  }}
                  onPointerDown={(e) => {
                    if (e.pointerType === 'touch' && revealedCardId !== dev.id) {
                      setRevealedCardId(dev.id);
                    }
                  }}
                  onMouseLeave={() => {
                    cancelHoldForDelete();
                    if (revealedCardId === dev.id) setRevealedCardId(null);
                  }}
                  onBlur={(e) => {
                    if (!e.currentTarget.contains(e.relatedTarget as Node | null) && revealedCardId === dev.id) {
                      setRevealedCardId(null);
                    }
                  }}
                >
                  {/* Soft Frosted Disconnect Blur Veil with compact orange Lightning Bolt + crisp white device name */}
                  <div
                    className="duo-card-disconnect-veil"
                    title="Đưa chuột, chạm hoặc dùng D-pad để hiện rõ thiết bị"
                    onClick={(e) => {
                      e.stopPropagation();
                      setRevealedCardId(dev.id);
                    }}
                  >
                    <div className="duo-card-disconnect-bolt">
                      <Zap size={20} color="#D95D24" fill="#D95D24" strokeWidth={1.9} />
                    </div>
                    <span className="duo-card-disconnect-name" title={dev.name}>
                      {dev.name}
                    </span>
                  </div>

                  {showDelete && (
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        setDeleteRevealedId(null);
                        void onRemoveDevice(dev.id || dev.ip);
                      }}
                      title="Xóa thiết bị"
                      style={{
                        position: 'absolute',
                        top: 10,
                        right: 10,
                        width: 28,
                        height: 28,
                        borderRadius: '50%',
                        border: '1.5px solid #0B0B0B',
                        background: '#D95D24',
                        color: '#FFFFFF',
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        cursor: 'pointer',
                        zIndex: 5,
                      }}
                    >
                      <X size={14} strokeWidth={2.5} />
                    </button>
                  )}

                  <div className="duo-card-disconnect-content">
                    <div className="duo-device-card-header">
                      <div className="duo-device-card-identity">
                        <div
                          style={{
                            width: 40,
                            height: 40,
                            borderRadius: '50%',
                            background: 'var(--bg-canvas)',
                            border: '1px solid var(--border-hairline)',
                            color: '#0B0B0B',
                            display: 'flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            flexShrink: 0,
                          }}
                        >
                          {isPc ? <Laptop size={18} /> : <Smartphone size={18} />}
                        </div>
                        <div className="duo-device-card-meta">
                          <div className="duo-device-card-title-row">
                            <span className="duo-device-card-name" style={{ color: '#0B0B0B' }} title={dev.name}>
                              {dev.name}
                            </span>
                            <span className="mono-badge" style={{ fontSize: 10, padding: '1px 6px', flexShrink: 0 }}>
                              {isPc ? 'Windows PC' : 'Android'}
                            </span>
                          </div>
                          <div className="duo-device-card-sub">
                            <span className={`status-dot ${dev.online ? 'online' : ''}`} />
                            <span>
                              {dev.online ? t.deviceStatusReady : t.deviceStatusSleeping} ·{' '}
                              {formatTransportLabel(dev.ip, dev.transport)}
                            </span>
                          </div>
                        </div>
                      </div>
                    </div>

                    {isPc ? (
                      <div className="duo-device-card-actions-nearby">
                        <button
                          className="btn-pill btn-dark duo-action-connect"
                          onClick={() => onConnectRemotePc(dev.ip, dev.port || 19840, dev.name, false)}
                        >
                          <span>{t.connectPcNow}</span>
                        </button>
                        <button
                          className="btn-pill btn-gray-muted duo-action-monitor2"
                          disabled={connecting}
                          onClick={() => void handleActAsMonitor2(dev)}
                        >
                          <span>{t.actAsMonitor2}</span>
                        </button>
                        <button
                          className="btn-pill btn-light duo-action-wake-icon"
                          disabled={waking}
                          onClick={() => void handleWake(dev.id, 'windows')}
                          title={t.wakeBtn}
                        >
                          <Zap size={13} color="#D95D24" />
                        </button>
                      </div>
                    ) : (
                      <div className="duo-device-card-actions-nearby">
                        <button
                          className="btn-pill btn-dark duo-action-connect"
                          disabled={connecting}
                          onClick={() => void handleConnectNearby(dev)}
                        >
                          <span>{connecting ? t.connectingBtn : t.connectNowBtn}</span>
                        </button>
                        <button
                          className="btn-pill btn-gray-muted duo-action-monitor2"
                          disabled={connecting}
                          onClick={() => void handleActAsMonitor2(dev)}
                        >
                          <span>{t.actAsMonitor2}</span>
                        </button>
                        <button
                          className="btn-pill btn-light duo-action-wake-icon"
                          disabled={waking}
                          onClick={() => void handleWake(dev.id, 'android')}
                          title={t.wakeBtn}
                        >
                          <Zap size={13} color="#D95D24" />
                        </button>
                      </div>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>

      {/* Compact Utility Strip: 1-Click Network Bonding + Collapsible QR / USB / Manual PC IP / Global ID */}
      <div
        style={{
          marginTop: 'auto',
          background: '#FFFFFF',
          border: '1px solid var(--border-hairline)',
          borderRadius: 18,
          padding: '12px 16px',
          display: 'flex',
          flexDirection: 'column',
          gap: 14,
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
            <MeshModeBar
              mesh={mesh}
              compact
              onChangeMode={(mode) => {
                if (onSetMeshMode) onSetMeshMode(mode);
                else if (mode === 'off') onToggleMesh(false);
                else void window.duo.setMeshMode(mode);
              }}
            />

            <span style={{ fontSize: 11.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>
              ID: {deviceId}
            </span>
          </div>

          <button
            className="btn-pill btn-light"
            style={{ height: 34, padding: '0 14px', fontSize: 12 }}
            onClick={() => setShowMoreOptions((v) => !v)}
          >
            <QrCode size={13} />
            <span>{showMoreOptions ? t.hideConnectOptions : t.moreConnectOptions}</span>
            {showMoreOptions ? <ChevronUp size={13} /> : <ChevronDown size={13} />}
          </button>
        </div>

        <AdaptiveBondingPanel />

        {/* Optional Gmail / Phone Account Sync (Syncs connections & app settings; LAN/Hotspot/USB work without sign-in!) */}
        <div
          style={{
            borderTop: '1px solid var(--border-hairline)',
            paddingTop: 14,
          }}
        >
          <AccountSyncCard
            snapshot={accountSync || null}
            onRefreshSnapshot={(snap) => onAccountSyncChange?.(snap)}
            onConnectAccountDeviceRdp={async (dev) => {
              if (onConnectAccountDeviceRdp) await onConnectAccountDeviceRdp(dev);
            }}
            onConnectAccountDeviceDuo={(dev) => {
              if (dev.tunnelUrl && dev.internetToken) {
                onConnectInternetPeer?.({
                  url: dev.tunnelUrl,
                  token: dev.internetToken,
                  deviceName: dev.deviceName,
                  deviceId: dev.deviceId,
                  os: dev.os,
                });
              }
            }}
            onConnectAccountDeviceLan={(dev) => {
              if (dev.lanIp) {
                onConnectRemotePc(dev.lanIp, dev.port || (dev.os === 'android' ? 19843 : 19840), dev.deviceName);
              }
            }}
            onPushLocalSettingsNow={() => onPushAccountSettingsNow?.()}
          />
        </div>

        {/* Zero-Config Internet / 4G Remote Control (9-digit ID + Password, zero VPS!) */}
        <div
          style={{
            borderTop: '1px solid var(--border-hairline)',
            paddingTop: 14,
          }}
        >
          <InternetRemoteCard
            onConnectInternetPeer={(opts) => {
              onConnectInternetPeer?.(opts);
            }}
          />
        </div>

        {/* Optional Collapsible Drawer for Manual PC-to-PC IP, QR, USB ADB & Global WAN Relay */}
        {showMoreOptions && (
          <div
            style={{
              borderTop: '1px solid var(--border-hairline)',
              paddingTop: 14,
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fit, minmax(290px, 1fr))',
              gap: 16,
              overflow: 'hidden',
            }}
          >
            {/* Direct IP Connect OR Wake + Auto-Push Installer (New Android / Windows Device) */}
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8, minWidth: 0 }}>
              <div style={{ fontSize: 12, fontWeight: 600, display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 6 }}>
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, minWidth: 0 }}>
                  <Zap size={13} color="var(--accent)" style={{ flexShrink: 0 }} />
                  <span>Đánh thức & gửi bộ cài (IP mới)</span>
                </span>
                <div className="segmented" style={{ padding: 2, flexShrink: 0 }}>
                  <button
                    className={manualTargetOs === 'android' ? 'active' : ''}
                    style={{ padding: '2px 7px', fontSize: 10 }}
                    onClick={() => setManualTargetOs('android')}
                  >
                    Android
                  </button>
                  <button
                    className={manualTargetOs === 'windows' ? 'active' : ''}
                    style={{ padding: '2px 7px', fontSize: 10 }}
                    onClick={() => setManualTargetOs('windows')}
                  >
                    Windows
                  </button>
                </div>
              </div>
              <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center', minWidth: 0 }}>
                <input
                  className="minimal-input"
                  style={{ flex: '1 1 115px', minWidth: 110, height: 32, fontSize: 11.5 }}
                  value={manualPcIp}
                  onChange={(e) => setManualPcIp(e.target.value)}
                  placeholder="192.168.1.50"
                />
                <button
                  className="btn-pill btn-accent"
                  style={{ height: 32, padding: '0 10px', fontSize: 11, whiteSpace: 'nowrap', flexShrink: 0 }}
                  disabled={!manualPcIp.trim() || busyWakeId === manualPcIp.trim()}
                  onClick={() => void handleWake(manualPcIp.trim(), manualTargetOs)}
                  title="Đánh thức và tự động gửi thông báo cài đặt tới thiết bị mới"
                >
                  <Zap size={12} />
                  <span>Đánh thức</span>
                </button>
                <button
                  className="btn-pill btn-dark"
                  style={{ height: 32, padding: '0 10px', fontSize: 11, whiteSpace: 'nowrap', flexShrink: 0 }}
                  disabled={!manualPcIp.trim()}
                  onClick={() => onConnectRemotePc(manualPcIp.trim(), 19840)}
                >
                  {t.connectNowBtn}
                </button>
              </div>
            </div>

            <div style={{ display: 'flex', alignItems: 'center', gap: 12, minWidth: 0 }}>
              {qrDataUrl && (
                <img
                  src={qrDataUrl}
                  alt="QR"
                  className="qr-img"
                  style={{ width: 80, height: 80, flexShrink: 0, display: 'block' }}
                />
              )}
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6, minWidth: 0, flex: 1 }}>
                <div style={{ fontSize: 12, fontWeight: 600 }}>{t.lanDirectHost}</div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap', minWidth: 0 }}>
                  <span className="mono-badge" style={{ fontSize: 11.5, overflowWrap: 'anywhere' }}>{addressText}</span>
                  <button
                    className="btn-pill btn-light"
                    style={{ height: 28, padding: '0 8px', flexShrink: 0 }}
                    onClick={() => {
                      void navigator.clipboard.writeText(addressText);
                      setCopied(true);
                      setTimeout(() => setCopied(false), 1500);
                    }}
                  >
                    {copied ? <Check size={12} /> : <Copy size={12} />}
                  </button>
                </div>
              </div>
            </div>

            <div style={{ display: 'flex', flexDirection: 'column', gap: 8, minWidth: 0 }}>
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 6, fontSize: 12, fontWeight: 600 }}>
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, minWidth: 0 }}>
                  <Globe size={13} color={relayConnected ? 'var(--accent)' : 'var(--ink-muted)'} style={{ flexShrink: 0 }} />
                  <span>{t.globalIdKicker}: {deviceId}</span>
                </span>
                <button
                  className="btn-pill btn-light"
                  style={{ height: 24, padding: '0 8px', fontSize: 10.5, whiteSpace: 'nowrap', flexShrink: 0 }}
                  onClick={() => {
                    void navigator.clipboard.writeText(deviceId);
                    setCopiedId(true);
                    setTimeout(() => setCopiedId(false), 1500);
                  }}
                >
                  {copiedId ? t.copied : t.copyId}
                </button>
              </div>
              <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center', minWidth: 0 }}>
                <input
                  className="minimal-input"
                  style={{ flex: '1 1 130px', minWidth: 110, height: 32, fontSize: 11.5 }}
                  value={relayInput}
                  onChange={(e) => setRelayInput(e.target.value)}
                  placeholder="Cloud Relay URL"
                />
                <button
                  className="btn-pill btn-dark"
                  style={{ height: 32, padding: '0 12px', fontSize: 11.5, whiteSpace: 'nowrap', flexShrink: 0 }}
                  disabled={relaySaving}
                  onClick={async () => {
                    setRelaySaving(true);
                    await onSaveRelayUrl(relayInput);
                    setRelaySaving(false);
                  }}
                >
                  {relaySaving ? '...' : t.linkRelay}
                </button>
              </div>
            </div>

            <div style={{ display: 'flex', flexDirection: 'column', gap: 6, minWidth: 0 }}>
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', fontSize: 12, fontWeight: 600 }}>
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                  <Usb size={13} /> {t.adbUsbDevices} ({adbDevices.length})
                </span>
                {usbStatus && <span style={{ fontSize: 11, color: 'var(--accent)' }}>{usbStatus}</span>}
              </div>
              {adbDevices.slice(0, 2).map((dev) => (
                <div
                  key={dev.serial}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    padding: '5px 10px',
                    borderRadius: 10,
                    background: 'var(--bg-canvas)',
                    fontSize: 11.5,
                  }}
                >
                  <span><strong>{dev.model}</strong></span>
                  <button
                    className={`btn-pill ${dev.usbBridged ? 'btn-accent' : 'btn-dark'}`}
                    style={{ height: 24, padding: '0 10px', fontSize: 10.5 }}
                    onClick={() => void handleUsb(dev.serial)}
                  >
                    {dev.usbBridged ? t.activeBtn : t.bridgeBtn}
                  </button>
                </div>
              ))}
            </div>
          </div>
        )}
      </div>

      {wakeInfoBanner && (
        <div
          style={{
            background: '#0B0B0B',
            color: '#F6F4F0',
            borderRadius: 14,
            padding: '10px 14px',
            fontSize: 12,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
          }}
        >
          <span>{wakeInfoBanner}</span>
          <button
            className="btn-pill btn-light"
            style={{ height: 24, padding: '0 10px', fontSize: 11 }}
            onClick={() => setWakeInfoBanner('')}
          >
            OK
          </button>
        </div>
      )}

      {pendingInstallPrompt && (
        <div
          style={{
            position: 'fixed',
            inset: 0,
            background: 'rgba(11,11,11,0.55)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            zIndex: 9999,
            padding: 20,
          }}
        >
          <div
            style={{
              width: '100%',
              maxWidth: 420,
              background: '#FFFFFF',
              borderRadius: 24,
              border: '1px solid var(--border-hairline)',
              padding: 22,
              display: 'flex',
              flexDirection: 'column',
              gap: 12,
              boxShadow: '0 24px 60px rgba(0,0,0,0.22)',
            }}
          >
            <div style={{ fontSize: 11, fontWeight: 700, letterSpacing: '0.08em', color: 'var(--accent)', textTransform: 'uppercase' }}>
              {pendingInstallPrompt.reason === 'outdated'
                ? 'Cập nhật phiên bản DUO'
                : pendingInstallPrompt.reason === 'monitor2'
                  ? 'Thiết bị mới · Làm màn hình #2'
                  : 'Thiết bị chưa cài DUO'}
            </div>
            <div style={{ fontSize: 17, fontWeight: 700, color: '#0B0B0B' }}>
              {pendingInstallPrompt.reason === 'outdated'
                ? `Gửi bản DUO v${localVersion} tới ${pendingInstallPrompt.displayName}?`
                : `Gửi file cài đặt DUO tới ${pendingInstallPrompt.displayName}?`}
            </div>
            <div style={{ fontSize: 13, color: 'var(--ink-secondary)', lineHeight: 1.5 }}>
              {pendingInstallPrompt.reason === 'outdated'
                ? `Thiết bị đang chạy phiên bản ${pendingInstallPrompt.currentVersion ? `v${pendingInstallPrompt.currentVersion}` : 'cũ'} (thấp hơn bản mới v${localVersion}). Bạn có muốn gửi file cập nhật mới nhất không?`
                : pendingInstallPrompt.reason === 'monitor2'
                  ? `Thiết bị ${pendingInstallPrompt.displayName} (${pendingInstallPrompt.ip}) chưa cài DUO. Gửi file cài đặt ngay để biến máy này thành Màn hình #2?`
                  : `Thiết bị ${pendingInstallPrompt.displayName} (${pendingInstallPrompt.ip}) chưa cài ứng dụng DUO. Bạn có muốn gửi file cài đặt (.apk / .exe) sang máy đó không?`}
            </div>
            <div style={{ display: 'flex', gap: 10, marginTop: 4 }}>
              <button
                className="btn-pill btn-light"
                style={{ flex: 1, height: 40, fontSize: 12.5 }}
                onClick={() => setPendingInstallPrompt(null)}
              >
                Không gửi
              </button>
              <button
                className="btn-pill btn-accent"
                style={{ flex: 1, height: 40, fontSize: 12.5, fontWeight: 700 }}
                onClick={() => {
                  const p = pendingInstallPrompt;
                  setPendingInstallPrompt(null);
                  void onWakeDevice(p.targetIdOrIp, { pushInstaller: true, targetOs: p.targetOs });
                }}
              >
                ✓ Gửi file cài đặt
              </button>
            </div>
          </div>
        </div>
      )}

      {powerTarget && (
        <PowerControlModal
          targetPeerId={powerTarget.peerId}
          targetName={powerTarget.deviceName}
          targetOs={powerTarget.os}
          onExecute={(opts) =>
            onSendPowerCommand ? onSendPowerCommand(opts) : window.duo.sendPowerCommand(opts)
          }
          onClose={() => setPowerTarget(null)}
        />
      )}

      {actionDeviceModal && (
        <div
          style={{
            position: 'fixed',
            inset: 0,
            background: 'rgba(11,11,11,0.45)',
            backdropFilter: 'blur(6px)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            zIndex: 95,
          }}
          onClick={() => setActionDeviceModal(null)}
        >
          <div
            onClick={(e) => e.stopPropagation()}
            onKeyDown={(e) => {
              if (e.key === 'Escape') setActionDeviceModal(null);
            }}
            style={{
              width: 'min(400px, 92vw)',
              background: '#FFFFFF',
              borderRadius: 20,
              padding: 20,
              border: '1px solid var(--border-hairline)',
              boxShadow: '0 24px 60px rgba(0,0,0,0.22)',
              display: 'flex',
              flexDirection: 'column',
              gap: 10,
            }}
          >
            <div style={{ fontSize: 16, fontWeight: 700, color: '#0B0B0B' }}>{actionDeviceModal.name}</div>
            <div style={{ fontSize: 12, color: 'var(--ink-secondary)' }}>
              {actionDeviceModal.os === 'windows' ? 'Windows PC' : 'Android'} · {actionDeviceModal.ip}
            </div>
            <button
              autoFocus
              className="btn-pill btn-dark"
              style={{ width: '100%', height: 42, fontSize: 13 }}
              onClick={() => {
                const d = actionDeviceModal;
                setActionDeviceModal(null);
                if (d.os === 'windows') onConnectRemotePc(d.ip, d.port || 19840, d.name, false);
                else void handleConnectNearby(d);
              }}
            >
              {t.connectNowBtn}
            </button>
            <button
              className="btn-pill btn-accent"
              style={{ width: '100%', height: 42, fontSize: 13 }}
              onClick={() => {
                const d = actionDeviceModal;
                setActionDeviceModal(null);
                void handleWake(d.id, d.os === 'windows' ? 'windows' : 'android');
              }}
            >
              <Zap size={14} />
              <span>{t.wakeBtn}</span>
            </button>
            <div style={{ display: 'flex', gap: 8 }}>
              <button
                className="btn-pill btn-light"
                style={{ flex: 1, height: 38, fontSize: 12 }}
                onClick={() => {
                  const d = actionDeviceModal;
                  setActionDeviceModal(null);
                  void onRemoveDevice(d.id || d.ip);
                }}
              >
                <X size={13} color="#D95D24" />
                <span>Xóa</span>
              </button>
              <button
                className="btn-pill btn-light"
                style={{ flex: 1, height: 38, fontSize: 12 }}
                onClick={() => setActionDeviceModal(null)}
              >
                Đóng
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
