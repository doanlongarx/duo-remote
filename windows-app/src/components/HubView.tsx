import React, { useState } from 'react';
import {
  Check,
  ChevronDown,
  ChevronUp,
  Copy,
  Globe,
  LogOut,
  Monitor,
  Network,
  Play,
  QrCode,
  RefreshCw,
  ShieldCheck,
  Smartphone,
  Usb,
  Zap,
} from 'lucide-react';
import { DuoStrings } from '../i18n';
import {
  AdbDevice,
  AuthStateSnapshot,
  DiscoveredAndroidDevice,
  HostInfo,
  MeshSnapshot,
  PeerInfo,
  ProjectMode,
  StreamDirection,
} from '../types';

interface HubViewProps {
  t: DuoStrings;
  host: HostInfo | null;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  discoveredDevices: DiscoveredAndroidDevice[];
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
  onSetPrimaryMeshNode: (nodeId: string) => void;
  onSaveRelayUrl: (url: string) => Promise<void>;
  onSignOut: () => Promise<void>;
  onLaunchDirection: (direction: StreamDirection, peerId?: string) => void;
  onWakeDevice: (targetIdOrIp: string) => Promise<void>;
  onInviteDevice: (ip: string, peerId?: string) => Promise<void>;
}

export const HubView: React.FC<HubViewProps> = ({
  t,
  host,
  peer,
  peers,
  discoveredDevices,
  onOpenProjectDrawer,
  mesh,
  authState,
  rttMs,
  qrDataUrl,
  adbDevices,
  onRefreshAdb,
  onEnableUsb,
  onToggleMesh,
  onSaveRelayUrl,
  onSignOut,
  onLaunchDirection,
  onWakeDevice,
  onInviteDevice,
}) => {
  const [showMoreOptions, setShowMoreOptions] = useState(false);
  const [copied, setCopied] = useState(false);
  const [copiedId, setCopiedId] = useState(false);
  const [relayInput, setRelayInput] = useState(authState?.relayUrl || '');
  const [relaySaving, setRelaySaving] = useState(false);
  const [busyWakeId, setBusyWakeId] = useState<string>('');
  const [busyConnectId, setBusyConnectId] = useState<string>('');
  const [usbStatus, setUsbStatus] = useState('');

  const addressText = host ? `${host.primaryIp}:${host.port}` : '127.0.0.1:19840';
  const deviceId = authState?.deviceId || host?.deviceId || '000-000-000';
  const relayConnected = Boolean(authState?.relayStatus?.connected);

  // Merge connected peers + auto-discovered / saved nearby Android devices into one clean unified list!
  const connectedPeerIds = new Set(peers.map((p) => p.peerId));
  const connectedIps = new Set(peers.map((p) => p.remoteIp).filter((ip) => ip !== '127.0.0.1'));
  const nearbyOnly = discoveredDevices.filter(
    (d) => !connectedPeerIds.has(d.id) && !connectedIps.has(d.ip)
  );

  const handleWake = async (idOrIp: string) => {
    setBusyWakeId(idOrIp);
    await onWakeDevice(idOrIp);
    setTimeout(() => setBusyWakeId(''), 1400);
  };

  const handleInvite = async (dev: DiscoveredAndroidDevice) => {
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
            <span>{host?.deviceName || 'Windows PC'} · {addressText}</span>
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

      {/* Unified Auto-Discovered & Connected Devices Grid — 1 Click & Use! */}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <span style={{ fontSize: 14, fontWeight: 700, color: 'var(--ink-primary)' }}>
            {t.nearbyDevicesTitle} ({peers.length + nearbyOnly.length})
          </span>
          <button
            className="btn-pill btn-light"
            style={{ height: 30, padding: '0 12px', fontSize: 11.5 }}
            onClick={onRefreshAdb}
          >
            <RefreshCw size={12} />
            <span>Scan</span>
          </button>
        </div>

        {peers.length === 0 && nearbyOnly.length === 0 ? (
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
            <div style={{ fontSize: 13, color: 'var(--ink-secondary)', maxWidth: 420, lineHeight: 1.55 }}>
              {t.nearbyDevicesHint}
            </div>
          </div>
        ) : (
          <div
            style={{
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fill, minmax(340px, 1fr))',
              gap: 16,
            }}
          >
            {/* Connected Devices — Instant 1-Click Control, Project & Wake */}
            {peers.map((p) => {
              const waking = busyWakeId === p.peerId;
              return (
                <div
                  key={p.peerId}
                  style={{
                    background: '#FFFFFF',
                    border: '1.5px solid #0B0B0B',
                    borderRadius: 22,
                    padding: 20,
                    display: 'flex',
                    flexDirection: 'column',
                    gap: 16,
                    boxShadow: '0 12px 32px rgba(0, 0, 0, 0.06)',
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                      <div
                        style={{
                          width: 44,
                          height: 44,
                          borderRadius: '50%',
                          background: '#0A0A0A',
                          color: '#FFFFFF',
                          display: 'flex',
                          alignItems: 'center',
                          justifyContent: 'center',
                          fontWeight: 700,
                          fontSize: 14,
                          flexShrink: 0,
                        }}
                      >
                        #{p.displaySlot}
                      </div>
                      <div>
                        <div style={{ fontSize: 16, fontWeight: 700, color: '#0B0B0B' }}>{p.deviceName}</div>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--ink-secondary)', marginTop: 2 }}>
                          <span className="status-dot online" />
                          <span>
                            {t.deviceStatusConnected}
                            {rttMs > 0 ? ` · ${rttMs}ms` : ''}
                          </span>
                        </div>
                      </div>
                    </div>

                    <button
                      className="btn-pill btn-light"
                      style={{ height: 34, padding: '0 12px', fontSize: 11.5 }}
                      disabled={waking}
                      onClick={() => void handleWake(p.peerId)}
                      title={t.wakeBtn}
                    >
                      <Zap size={13} color="#D95D24" />
                      <span>{waking ? t.wakingBtn : t.wakeBtn}</span>
                    </button>
                  </div>

                  {/* 2 Big Unmistakable 1-Click Actions */}
                  <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                    <button
                      className="btn-pill btn-dark"
                      style={{ height: 42, fontSize: 13 }}
                      onClick={() => onLaunchDirection('android_to_win', p.peerId)}
                    >
                      <Play size={13} fill="currentColor" />
                      <span>{t.controlNowBtn}</span>
                    </button>
                    <button
                      className="btn-pill btn-accent"
                      style={{ height: 42, fontSize: 13 }}
                      onClick={() => onOpenProjectDrawer(p.peerId)}
                    >
                      <Monitor size={14} />
                      <span>{t.projectBtn}</span>
                    </button>
                  </div>
                </div>
              );
            })}

            {/* Auto-Discovered / Saved Nearby Devices — 1-Click Connect or Wake! */}
            {nearbyOnly.map((dev) => {
              const waking = busyWakeId === dev.id;
              const connecting = busyConnectId === dev.id;
              return (
                <div
                  key={dev.id}
                  style={{
                    background: '#FFFFFF',
                    border: '1px solid var(--border-hairline)',
                    borderRadius: 22,
                    padding: 20,
                    display: 'flex',
                    flexDirection: 'column',
                    gap: 16,
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                      <div
                        style={{
                          width: 44,
                          height: 44,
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
                        <Smartphone size={19} />
                      </div>
                      <div>
                        <div style={{ fontSize: 16, fontWeight: 700, color: '#0B0B0B' }}>{dev.name}</div>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--ink-secondary)', marginTop: 2 }}>
                          <span className={`status-dot ${dev.online ? 'online' : ''}`} />
                          <span>
                            {dev.online ? t.deviceStatusReady : t.deviceStatusSleeping} · {dev.ip}
                          </span>
                        </div>
                      </div>
                    </div>
                  </div>

                  <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                    <button
                      className="btn-pill btn-dark"
                      style={{ height: 40, fontSize: 12.5 }}
                      disabled={connecting}
                      onClick={() => void handleInvite(dev)}
                    >
                      <span>{connecting ? t.connectingBtn : t.connectNowBtn}</span>
                    </button>
                    <button
                      className="btn-pill btn-light"
                      style={{ height: 40, fontSize: 12.5 }}
                      disabled={waking}
                      onClick={() => void handleWake(dev.id)}
                    >
                      <Zap size={13} color="#D95D24" />
                      <span>{waking ? t.wakingBtn : t.wakeBtn}</span>
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>

      {/* Compact Utility Strip: 1-Click Network Bonding + Collapsible QR / USB / Global ID */}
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
          <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
            <button
              className={`btn-pill ${mesh?.enabled ? 'btn-accent' : 'btn-light'}`}
              style={{ height: 34, padding: '0 14px', fontSize: 12 }}
              onClick={() => onToggleMesh(!mesh?.enabled)}
            >
              <Network size={13} />
              <span>
                {mesh?.enabled ? t.meshActive : t.meshPaused} · {mesh?.totalCombinedMbps || 0} Mbps
              </span>
            </button>

            <span style={{ fontSize: 12, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>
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

        {/* Optional Collapsible Drawer for QR, USB ADB & Global WAN Relay */}
        {showMoreOptions && (
          <div
            style={{
              borderTop: '1px solid var(--border-hairline)',
              paddingTop: 14,
              display: 'grid',
              gridTemplateColumns: 'repeat(auto-fit, minmax(250px, 1fr))',
              gap: 16,
            }}
          >
            <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
              {qrDataUrl && <img src={qrDataUrl} alt="QR" className="qr-img" style={{ width: 80, height: 80 }} />}
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                <div style={{ fontSize: 12, fontWeight: 600 }}>{t.lanDirectHost}</div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                  <span className="mono-badge" style={{ fontSize: 11.5 }}>{addressText}</span>
                  <button
                    className="btn-pill btn-light"
                    style={{ height: 28, padding: '0 8px' }}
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

            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', fontSize: 12, fontWeight: 600 }}>
                <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                  <Globe size={13} color={relayConnected ? 'var(--accent)' : 'var(--ink-muted)'} />
                  {t.globalIdKicker}: {deviceId}
                </span>
                <button
                  className="btn-pill btn-light"
                  style={{ height: 24, padding: '0 8px', fontSize: 10.5 }}
                  onClick={() => {
                    void navigator.clipboard.writeText(deviceId);
                    setCopiedId(true);
                    setTimeout(() => setCopiedId(false), 1500);
                  }}
                >
                  {copiedId ? t.copied : t.copyId}
                </button>
              </div>
              <div style={{ display: 'flex', gap: 6 }}>
                <input
                  className="minimal-input"
                  style={{ flex: 1, height: 32, fontSize: 11.5 }}
                  value={relayInput}
                  onChange={(e) => setRelayInput(e.target.value)}
                  placeholder="Cloud Relay URL"
                />
                <button
                  className="btn-pill btn-dark"
                  style={{ height: 32, padding: '0 12px', fontSize: 11.5 }}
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

            <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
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
    </div>
  );
};
