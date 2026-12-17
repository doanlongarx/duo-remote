import React, { useState } from 'react';
import {
  ArrowRight,
  Check,
  Copy,
  Globe,
  LogOut,
  Monitor,
  Network,
  RefreshCw,
  ShieldCheck,
  Usb,
} from 'lucide-react';
import { DuoStrings } from '../i18n';
import { AdbDevice, AuthStateSnapshot, HostInfo, MeshSnapshot, PeerInfo, ProjectMode, StreamDirection } from '../types';

interface HubViewProps {
  t: DuoStrings;
  host: HostInfo | null;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  projectMode: ProjectMode;
  onOpenProjectDrawer: () => void;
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
  onLaunchDirection: (direction: StreamDirection) => void;
}

export const HubView: React.FC<HubViewProps> = ({
  t,
  host,
  peer,
  peers,
  projectMode,
  onOpenProjectDrawer,
  mesh,
  authState,
  rttMs,
  qrDataUrl,
  adbDevices,
  onRefreshAdb,
  onEnableUsb,
  onSelectPeer,
  onAssignExtended,
  onToggleMesh,
  onSetPrimaryMeshNode,
  onSaveRelayUrl,
  onSignOut,
  onLaunchDirection,
}) => {
  const [copied, setCopied] = useState(false);
  const [copiedId, setCopiedId] = useState(false);
  const [usbStatus, setUsbStatus] = useState<string>('');
  const [usbBusy, setUsbBusy] = useState(false);
  const [relayInput, setRelayInput] = useState(authState?.relayUrl || '');
  const [relaySaving, setRelaySaving] = useState(false);

  const addressText = host ? `${host.primaryIp}:${host.port}` : '127.0.0.1:19840';
  const deviceId = authState?.deviceId || host?.deviceId || '000-000-000';
  const relayConnected = Boolean(authState?.relayStatus?.connected);

  const handleCopy = () => {
    void navigator.clipboard.writeText(addressText);
    setCopied(true);
    setTimeout(() => setCopied(false), 1600);
  };

  const handleCopyId = () => {
    void navigator.clipboard.writeText(deviceId);
    setCopiedId(true);
    setTimeout(() => setCopiedId(false), 1600);
  };

  const handleUsb = async (serial?: string) => {
    setUsbBusy(true);
    setUsbStatus('');
    const res = await onEnableUsb(serial);
    setUsbBusy(false);
    if (res.ok) {
      setUsbStatus('USB 0ms tunnel active — tap "USB Direct Connect" on Android');
      onRefreshAdb();
    } else {
      setUsbStatus(res.error || 'Unable to enable USB bridge');
    }
  };

  const handleConnectRelay = async () => {
    setRelaySaving(true);
    await onSaveRelayUrl(relayInput);
    setRelaySaving(false);
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0, overflow: 'auto', gap: 18 }}>
      <div className="section-header-row" style={{ marginBottom: 4 }}>
        <div>
          <div className="editorial-kicker" style={{ marginBottom: 12 }}>
            <span className="tri-left" />
            <span>{t.hubKicker}</span>
            <span className="tri-right" />
          </div>
          <h1 className="editorial-headline">
            {t.hubHeadline1}
            <strong>{t.hubHeadlineBold1}</strong>
            <br />
            {t.hubHeadline2}
            <strong>{t.hubHeadlineBold2}</strong>
          </h1>
        </div>
        <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end', gap: 10 }}>
          <div className="editorial-index">
            <span>01</span>
            <span className="rule" />
            <span className="total">04</span>
          </div>
          {authState?.session && (
            <div className="status-pill" style={{ gap: 8 }}>
              <ShieldCheck size={13} color="var(--accent)" />
              <span>
                {authState.session.channel.toUpperCase()} · {authState.session.target}
              </span>
              <button
                className="win-btn"
                style={{ width: 22, height: 22 }}
                onClick={() => void onSignOut()}
                title="Sign out / Re-verify"
              >
                <LogOut size={12} />
              </button>
            </div>
          )}
        </div>
      </div>

      <div className="hub-layout" style={{ alignItems: 'start' }}>
        {/* Left: Signature Overlapping Circles + Multi-Device Fleet & Network Mesh */}
        <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
          <div className="circles-stage" style={{ height: 420 }}>
            <div className="hero-circle hero-circle-dark">
              <div className="circle-tag">{t.primaryHostTag}</div>
              <h2 className="circle-title">{host?.deviceName || 'Windows PC'}</h2>
              <p className="circle-desc">{t.primaryHostDesc}</p>
              <div className="circle-meta">
                {host ? `${host.screenWidth} × ${host.screenHeight}` : '...'}
              </div>
              <div>
                <button
                  className="btn-pill btn-light"
                  disabled={peers.length === 0}
                  onClick={() => onLaunchDirection('win_to_android')}
                >
                  <span>{t.shareExtendPc}</span>
                  <ArrowRight size={14} />
                </button>
              </div>
            </div>

            <div className="hero-circle hero-circle-light">
              <div className="circle-tag">
                {peers.length > 0 ? `${peers.length} ${t.peersActiveTag}` : t.peersStandbyTag}
              </div>
              <h2 className="circle-title">{peer ? peer.deviceName : 'Android Fleet'}</h2>
              <p className="circle-desc">
                {peers.length > 0
                  ? `${peers.map((p) => `#${p.displaySlot} ${p.deviceName}`).join(' · ')}`
                  : t.peersStandbyDesc}
              </p>
              <div className="circle-meta">
                {peer
                  ? `${peer.screenWidth} × ${peer.screenHeight}${rttMs > 0 ? ` · ${rttMs} ms` : ''}`
                  : 'Multi-Device Hub Ready'}
              </div>
              <div>
                <button
                  className="btn-pill btn-dark"
                  disabled={!peer}
                  onClick={() => onLaunchDirection('android_to_win')}
                >
                  <span>{t.controlActivePeer}</span>
                  <ArrowRight size={14} />
                </button>
              </div>
            </div>
          </div>

          {/* Multi-Device Extended Display & Fleet Strip (Monitor #2, #3, ..., #N) */}
          <div className="pair-card" style={{ gap: 12, padding: 18 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 13, fontWeight: 600 }}>
                <Monitor size={15} color="var(--accent)" />
                <span>{t.fleetTitle} ({peers.length})</span>
              </div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                <span style={{ fontSize: 11, color: 'var(--ink-muted)' }}>{t.fleetSub}</span>
                <button
                  className="btn-pill btn-accent"
                  style={{ height: 28, padding: '0 12px', fontSize: 11 }}
                  onClick={onOpenProjectDrawer}
                >
                  <Monitor size={12} />
                  <span>{t.projectBtn} (Win+P)</span>
                </button>
              </div>
            </div>

            {peers.length === 0 ? (
              <div style={{ fontSize: 12, color: 'var(--ink-muted)' }}>{t.fleetEmpty}</div>
            ) : (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                {peers.map((p) => {
                  const isSelected = peer?.peerId === p.peerId;
                  return (
                    <div
                      key={p.peerId}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        gap: 10,
                        padding: '10px 12px',
                        borderRadius: 14,
                        background: isSelected ? '#0B0B0B' : 'var(--bg-canvas)',
                        color: isSelected ? '#FFFFFF' : 'var(--ink-primary)',
                        border: '1px solid var(--border-hairline)',
                        cursor: 'pointer',
                      }}
                      onClick={() => onSelectPeer(p.peerId)}
                    >
                      <div>
                        <div style={{ fontSize: 12.5, fontWeight: 600 }}>
                          Monitor #{p.displaySlot} · {p.deviceName}{' '}
                          <span style={{ fontSize: 10.5, color: 'var(--accent)', fontWeight: 600 }}>
                            {p.projectMode === 'second_only'
                              ? '2ND ONLY'
                              : p.projectMode === 'extend' || p.displayMode === 'extend'
                                ? 'EXTENDED'
                                : p.projectMode === 'duplicate'
                                  ? 'DUPLICATE'
                                  : 'STANDBY'}
                          </span>
                        </div>
                        <div
                          style={{
                            fontSize: 11,
                            opacity: 0.72,
                            fontFamily: 'var(--font-mono)',
                          }}
                        >
                          {p.remoteIp} · {p.screenWidth}×{p.screenHeight} · {p.transport.toUpperCase()} · {p.estimatedMbps} Mbps
                        </div>
                      </div>
                      <div style={{ display: 'flex', gap: 6 }}>
                        <button
                          className={`btn-pill ${p.displayMode === 'extend' ? 'btn-accent' : 'btn-light'}`}
                          style={{ height: 28, padding: '0 11px', fontSize: 11 }}
                          onClick={(e) => {
                            e.stopPropagation();
                            onAssignExtended(p, p.displayMode === 'extend' ? 'mirror' : 'extend');
                          }}
                        >
                          {p.displayMode === 'extend' ? t.switchMirror : `${t.extendSlot} #${p.displaySlot}`}
                        </button>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </div>

        {/* Right: Global ID, Network Bonding Mesh, LAN QR & USB Direct */}
        <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
          {/* Multi-Hardware Network Bonding & Sharing Mesh Card */}
          <div className="pair-card" style={{ gap: 12, padding: 18 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 13, fontWeight: 600 }}>
                <Network size={15} color="var(--accent)" />
                <span>{t.meshTitle}</span>
              </div>
              <button
                className={`btn-pill ${mesh?.enabled ? 'btn-accent' : 'btn-light'}`}
                style={{ height: 28, padding: '0 12px', fontSize: 11 }}
                onClick={() => onToggleMesh(!mesh?.enabled)}
              >
                {mesh?.enabled ? t.meshActive : t.meshPaused}
              </button>
            </div>

            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline' }}>
              <div>
                <div style={{ fontSize: 22, fontWeight: 700, fontVariantNumeric: 'tabular-nums' }}>
                  {mesh?.totalCombinedMbps || 0} <span style={{ fontSize: 12, fontWeight: 500 }}>{t.mbpsCombined}</span>
                </div>
                <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)' }}>
                  {mesh?.activeHelperCount || 0} {t.helpersBoosting}{' '}
                  <span style={{ fontFamily: 'var(--font-mono)' }}>
                    {mesh?.proxyHost || '127.0.0.1'}:{mesh?.proxyPort || 19845}
                  </span>
                </div>
              </div>
            </div>

            {mesh && mesh.nodes.length > 0 && (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                {mesh.nodes.map((node) => (
                  <div
                    key={node.nodeId}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      padding: '7px 10px',
                      borderRadius: 10,
                      background: 'var(--bg-canvas)',
                      border: '1px solid var(--border-hairline)',
                      fontSize: 11.5,
                    }}
                  >
                    <div>
                      <strong>{node.name}</strong>{' '}
                      <span style={{ color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)', fontSize: 10.5 }}>
                        {node.ip}
                      </span>{' '}
                      <span style={{ color: 'var(--ink-muted)' }}>
                        ({node.interfaces.join(' + ')})
                      </span>
                    </div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <span style={{ fontFamily: 'var(--font-mono)' }}>{node.estimatedMbps}M</span>
                      {node.transport === 'cloud' ? (
                        <span style={{ fontSize: 10.5, color: 'var(--ink-muted)' }}>{t.wanExcluded}</span>
                      ) : node.role === 'primary' ? (
                        <span style={{ fontSize: 10.5, fontWeight: 700, color: 'var(--accent)' }}>PRIMARY</span>
                      ) : (
                        <button
                          className="btn-pill btn-light"
                          style={{ height: 24, padding: '0 8px', fontSize: 10.5 }}
                          onClick={() => onSetPrimaryMeshNode(node.nodeId)}
                          title={t.setPrimary}
                        >
                          {t.setPrimary}
                        </button>
                      )}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>

          {/* Pairing, Global ID & USB Card */}
          <div className="pair-card" style={{ gap: 14, padding: 18 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <span className="editorial-kicker">
                <span className="tri-left" />
                <span>{t.globalIdKicker}</span>
                <span className="tri-right" />
              </span>
              <span
                style={{
                  fontSize: 11,
                  fontWeight: 600,
                  color: relayConnected ? 'var(--accent)' : 'var(--ink-muted)',
                  display: 'inline-flex',
                  alignItems: 'center',
                  gap: 5,
                }}
              >
                <Globe size={12} />
                {relayConnected ? t.onlineWorldwide : t.localDirectP2p}
              </span>
            </div>

            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
              <span className="mono-badge" style={{ fontSize: 15, fontWeight: 700, letterSpacing: '0.08em' }}>
                {deviceId}
              </span>
              <button
                className="btn-pill btn-light"
                style={{ height: 32, padding: '0 10px', fontSize: 11 }}
                onClick={handleCopyId}
              >
                {copiedId ? <Check size={12} /> : <Copy size={12} />}
                <span>{copiedId ? t.copied : t.copyId}</span>
              </button>
            </div>

            <div style={{ display: 'flex', gap: 6 }}>
              <input
                className="minimal-input"
                style={{ flex: 1, height: 32, fontSize: 11.5 }}
                value={relayInput}
                onChange={(e) => setRelayInput(e.target.value)}
                placeholder="Cloud Relay URL (e.g. https://duo-relay.onrender.com)"
              />
              <button
                className="btn-pill btn-dark"
                style={{ height: 32, padding: '0 12px', fontSize: 11.5 }}
                disabled={relaySaving}
                onClick={() => void handleConnectRelay()}
              >
                {relaySaving ? '...' : t.linkRelay}
              </button>
            </div>

            <div className="divider-line" />

            <div className="qr-frame">
              {qrDataUrl ? <img src={qrDataUrl} alt="DUO Pairing QR" className="qr-img" style={{ width: 84, height: 84 }} /> : <div className="qr-img" style={{ width: 84, height: 84 }} />}
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                <div style={{ fontSize: 12, color: 'var(--ink-secondary)' }}>{t.lanDirectHost}</div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                  <span className="mono-badge" style={{ fontSize: 11.5 }}>{addressText}</span>
                  <button className="btn-pill btn-light" style={{ height: 28, padding: '0 8px' }} onClick={handleCopy}>
                    {copied ? <Check size={12} /> : <Copy size={12} />}
                  </button>
                </div>
              </div>
            </div>

            <div className="divider-line" />

            <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, fontWeight: 600 }}>
                  <Usb size={13} />
                  <span>{t.adbUsbDevices} ({adbDevices.length})</span>
                </div>
                <button className="win-btn" onClick={onRefreshAdb} title="Refresh ADB">
                  <RefreshCw size={12} />
                </button>
              </div>
              {adbDevices.slice(0, 3).map((dev) => (
                <div
                  key={dev.serial}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    padding: '6px 10px',
                    borderRadius: 10,
                    background: 'var(--bg-canvas)',
                    border: '1px solid var(--border-hairline)',
                    fontSize: 11.5,
                  }}
                >
                  <span>
                    <strong>{dev.model}</strong> <span style={{ color: 'var(--ink-muted)' }}>{dev.serial}</span>
                  </span>
                  <button
                    className={`btn-pill ${dev.usbBridged ? 'btn-accent' : 'btn-dark'}`}
                    style={{ height: 24, padding: '0 10px', fontSize: 10.5 }}
                    disabled={usbBusy || dev.state !== 'device'}
                    onClick={() => void handleUsb(dev.serial)}
                  >
                    {dev.usbBridged ? t.activeBtn : t.bridgeBtn}
                  </button>
                </div>
              ))}
              {usbStatus && <div style={{ fontSize: 11, color: 'var(--accent)' }}>{usbStatus}</div>}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
};
