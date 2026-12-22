import React, { useEffect, useState } from 'react';
import { Battery, BatteryCharging, Gauge, Minus, Monitor, MonitorOff, Send, Settings, Square, X } from 'lucide-react';
import { DuoStrings } from '../i18n';
import { NavSection, NetworkSpeedSnapshot, OnlineUpdateInfo, PeerInfo, ProjectMode, WindowsBatterySnapshot } from '../types';
import { speedColorForScore } from './NetworkSpeedModal';

interface TitleBarProps {
  t: DuoStrings;
  section: NavSection;
  onSelectSection: (s: NavSection) => void;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  rttMs: number;
  updateInfo: OnlineUpdateInfo | null;
  onOpenSettings: () => void;
  networkSpeed: NetworkSpeedSnapshot;
  onOpenNetworkSpeed: () => void;
  battery: WindowsBatterySnapshot;
  onToggleScreenOff: () => void;
  screenOffActive?: boolean;
  projectMode: ProjectMode;
  onOpenProjectDrawer: () => void;
  onOpenSendInstaller: () => void;
  installerSendPercent: number | null;
  errorCount?: number;
  isHost?: boolean;
}

export const TitleBar: React.FC<TitleBarProps> = ({
  t,
  section,
  onSelectSection,
  peer,
  peers,
  rttMs,
  updateInfo,
  onOpenSettings,
  networkSpeed,
  onOpenNetworkSpeed,
  battery,
  onToggleScreenOff,
  screenOffActive = false,
  projectMode,
  onOpenProjectDrawer,
  onOpenSendInstaller,
  installerSendPercent,
  errorCount = 0,
  isHost = true,
}) => {
  const [isPortraitWin, setIsPortraitWin] = useState<boolean>(() =>
    typeof window !== 'undefined' ? window.innerHeight > window.innerWidth : false
  );

  useEffect(() => {
    const onResize = () => setIsPortraitWin(window.innerHeight > window.innerWidth);
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  }, []);

  const navItems: { id: NavSection; num: string; label: string }[] = [
    { id: 'connect', num: '01', label: t.navConnect },
    { id: 'display', num: '02', label: t.navDisplay },
    { id: 'files', num: '03', label: t.navFiles },
    { id: 'music', num: '04', label: t.navMusic },
  ];

  const gaugeColor = speedColorForScore(networkSpeed.score);
  const isConnected = peers.length > 0;
  const gearBg = updateInfo?.updateAvailable
    ? '#D95D24'
    : isPortraitWin
      ? isConnected
        ? '#D95D24'
        : '#8E8A82'
      : 'var(--bg-surface)';
  const gearFg = updateInfo?.updateAvailable || isPortraitWin ? '#FFFFFF' : 'var(--ink-primary)';

  return (
    <header className="duo-titlebar">
      <div className="duo-brand">
        <div className={`duo-logo-mark${isHost ? ' is-host' : ''}`} aria-hidden="true" title={isHost ? 'Thiết bị này đang là Host' : 'Thiết bị phụ (Client)'}>
          <span className="dot-dark" />
          <span
            className="dot-light"
            style={isHost ? { background: 'var(--accent)', borderColor: 'var(--accent)' } : undefined}
          />
        </div>
        <span className="duo-wordmark">DUO</span>
        <span className="duo-version-tag" style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>
          v{updateInfo?.currentVersion || '6.5.0'}
        </span>
      </div>

      <nav className="duo-nav" aria-label="Primary navigation">
        {navItems.map((item) => (
          <button
            key={item.id}
            className={`duo-nav-btn ${section === item.id ? 'active' : ''}`}
            onClick={() => onSelectSection(item.id)}
          >
            <span className="duo-nav-num">{item.num}</span>
            <span>{item.label}</span>
          </button>
        ))}
      </nav>

      <div className="duo-titlebar-right">
        {/* Windows Win+P Style Project Mode Button (icon-only on portrait) */}
        <button
          className="status-pill"
          style={{
            cursor: 'pointer',
            padding: isPortraitWin ? '0 9px' : undefined,
            borderColor: projectMode !== 'source_only' ? 'var(--accent)' : 'var(--border-hairline)',
            background: projectMode !== 'source_only' ? '#0B0B0B' : 'var(--bg-surface)',
            color: projectMode !== 'source_only' ? '#FFFFFF' : 'var(--ink-primary)',
          }}
          onClick={onOpenProjectDrawer}
          title={`${t.projectTitle} (Ctrl+Shift+P)`}
        >
          <Monitor size={14} color={projectMode !== 'source_only' ? '#D95D24' : 'var(--accent)'} style={{ flexShrink: 0 }} />
          {!isPortraitWin && <span className="duo-project-label" style={{ fontWeight: 600 }}>{t.projectBtn}</span>}
        </button>

        {/* Live Network Speedometer Gauge (replaces Language pill; icon turns Gray -> Orange with network quality) */}
        <button
          className="win-btn"
          style={{
            border: `1px solid ${gaugeColor}`,
            background: 'var(--bg-surface)',
            color: gaugeColor,
          }}
          onClick={onOpenNetworkSpeed}
          title={`Kiểm tra tốc độ mạng · ${networkSpeed.ratingLabel} (${networkSpeed.downloadMbps.toFixed(1)} Mbps)`}
        >
          <Gauge size={15} color={gaugeColor} strokeWidth={2.1} />
        </button>

        {/* Screen-Off Audio Mode Button (replaces (?) Guide which moved into Settings) */}
        <button
          className="win-btn"
          style={{
            border: `1px solid ${screenOffActive ? '#D95D24' : 'var(--border-hairline)'}`,
            background: screenOffActive ? '#0B0B0B' : 'var(--bg-surface)',
            color: screenOffActive ? '#D95D24' : 'var(--ink-primary)',
          }}
          onClick={onToggleScreenOff}
          title="Chế độ tắt màn hình (vẫn chạy nền & phát nhạc)"
        >
          <MonitorOff size={14} strokeWidth={1.9} />
        </button>

        <button
          className="win-btn"
          style={{
            position: 'relative',
            border: `1px solid ${isPortraitWin ? gearBg : 'var(--border-hairline)'}`,
            background: gearBg,
            color: gearFg,
          }}
          onClick={onOpenSettings}
          title={
            isConnected
              ? `Đã kết nối (${peers.length} thiết bị) · Cài đặt`
              : 'Chưa kết nối · Cài đặt (Quyền · Cập nhật · Nhật ký)'
          }
        >
          <Settings size={14} strokeWidth={1.9} />
          {(updateInfo?.updateAvailable || errorCount > 0) && (
            <span
              style={{
                position: 'absolute',
                top: 3,
                right: 3,
                width: 6,
                height: 6,
                borderRadius: '50%',
                background: updateInfo?.updateAvailable ? '#FFFFFF' : '#D95D24',
              }}
            />
          )}
        </button>

        {/* Paper-Plane Send DUO Installer Button — morphs into live % during installer transfer */}
        <button
          className="win-btn"
          style={{
            minWidth: installerSendPercent !== null ? 44 : undefined,
            padding: installerSendPercent !== null ? '0 7px' : undefined,
            border: `1px solid ${installerSendPercent !== null ? '#D95D24' : 'var(--border-hairline)'}`,
            background: installerSendPercent !== null ? '#FFF4EE' : 'var(--bg-surface)',
            color: installerSendPercent !== null ? '#D95D24' : 'var(--ink-primary)',
            fontFamily: 'var(--font-mono)',
            fontSize: 11,
            fontWeight: 800,
          }}
          onClick={onOpenSendInstaller}
          title="Gửi bộ cài đặt DUO (Nearby Sharing · Bluetooth mồi + LAN · QR)"
        >
          {installerSendPercent !== null ? `${installerSendPercent}%` : <Send size={13.5} strokeWidth={2} />}
        </button>

        {!isPortraitWin && (
          <div
            className="status-pill status-peer-pill"
            title={
              peers.length > 1
                ? `${peers.length} ${t.devicesConnected}${rttMs > 0 ? ` · ${rttMs}ms` : ''}`
                : peer
                  ? `${peer.deviceName} · ${peer.transport === 'usb' ? 'USB 0ms' : peer.transport === 'p2p' ? 'Wi-Fi Direct' : peer.transport === 'cloud' ? 'Global WAN' : 'LAN'}${rttMs > 0 ? ` · ${rttMs}ms` : ''}`
                  : t.awaitingDevices
            }
          >
            <span className={`status-dot ${peers.length > 0 ? 'online' : ''}`} />
            {peers.length > 1 ? (
              <span>
                {peers.length} {t.devicesConnected}
                {rttMs > 0 ? ` · ${rttMs}ms` : ''}
              </span>
            ) : peer ? (
              <span>
                {peer.deviceName} ·{' '}
                {peer.transport === 'usb'
                  ? 'USB 0ms'
                  : peer.transport === 'p2p'
                    ? 'Wi-Fi Direct'
                    : peer.transport === 'cloud'
                      ? 'Global WAN'
                      : 'LAN'}
                {rttMs > 0 ? ` · ${rttMs}ms` : ''}
              </span>
            ) : (
              <span>{t.awaitingDevices}</span>
            )}
          </div>
        )}

        {/* Local Host Battery % right after Connection Status at top-right */}
        <div
          className="status-pill"
          style={{
            padding: '0 9px',
            gap: 4,
            color: battery.percent <= 20 && !battery.charging ? '#D95D24' : 'var(--ink-primary)',
            fontWeight: 700,
          }}
          title={battery.hasBattery ? `Pin máy: ${battery.percent}%` : `Nguồn AC · ${battery.percent}%`}
        >
          {battery.charging ? (
            <BatteryCharging size={13} color="#D95D24" style={{ flexShrink: 0 }} />
          ) : (
            <Battery size={13} color={battery.percent <= 20 ? '#D95D24' : 'var(--ink-primary)'} style={{ flexShrink: 0 }} />
          )}
          <span style={{ fontSize: 11 }}>{battery.percent}%</span>
        </div>

        <div className="win-controls">
          <button className="win-btn" onClick={() => void window.duo?.minimizeWindow()} title="Minimize">
            <Minus size={14} strokeWidth={1.7} />
          </button>
          <button className="win-btn" onClick={() => void window.duo?.toggleMaximizeWindow()} title="Maximize">
            <Square size={12} strokeWidth={1.7} />
          </button>
          <button className="win-btn close" onClick={() => void window.duo?.closeWindow()} title="Close">
            <X size={14} strokeWidth={1.7} />
          </button>
        </div>
      </div>
    </header>
  );
};
