import React, { useEffect, useState } from 'react';
import {
  Battery,
  BatteryCharging,
  Gauge,
  Minus,
  Monitor,
  MonitorOff,
  Radio,
  Send,
  Settings,
  Square,
  Unplug,
  Usb,
  UserCheck,
  Wifi,
  X,
} from 'lucide-react';
import { DuoStrings } from '../i18n';
import { AccountSyncSnapshot, NavSection, NetworkSpeedSnapshot, OnlineUpdateInfo, PeerInfo, ProjectMode, UiMode, WindowsBatterySnapshot } from '../types';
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
  remotePcConnected?: boolean;
  remotePcHostIp?: string;
  softApActive?: boolean;
  hasExternalNetwork?: boolean;
  uiMode?: UiMode;
  accountSync?: AccountSyncSnapshot | null;
  onOpenAccountModal?: () => void;
  hasActiveControlSession?: boolean;
  onLogoSpeedTest?: () => void;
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
  remotePcConnected = false,
  remotePcHostIp = '',
  softApActive = false,
  hasExternalNetwork = true,
  uiMode = 'minimal',
  accountSync = null,
  onOpenAccountModal,
  hasActiveControlSession = false,
  onLogoSpeedTest,
}) => {
  const [winSize, setWinSize] = useState<{ w: number; h: number }>(() =>
    typeof window !== 'undefined' ? { w: window.innerWidth, h: window.innerHeight } : { w: 1280, h: 800 }
  );
  const [clockText, setClockText] = useState<string>(() => {
    const d = new Date();
    return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
  });

  useEffect(() => {
    const onResize = () => setWinSize({ w: window.innerWidth, h: window.innerHeight });
    window.addEventListener('resize', onResize);
    const tickClock = () => {
      const d = new Date();
      setClockText(`${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`);
    };
    const timer = window.setInterval(tickClock, 15_000);
    return () => {
      window.removeEventListener('resize', onResize);
      window.clearInterval(timer);
    };
  }, []);

  const isPortraitWin = winSize.h > winSize.w;
  const stackStatusUnderVersion = isPortraitWin || winSize.w < 1180;

  const isHotspotIp = (ip?: string): boolean => {
    const s = (ip || '').trim();
    return s.startsWith('192.168.137.') || s.startsWith('192.168.43.') || s.startsWith('192.168.49.');
  };

  let usbCount = 0;
  let wifiCount = 0;
  let hotspotCount = 0;
  for (const p of peers) {
    if (p.transport === 'usb' || p.remoteIp === '127.0.0.1' || p.remoteIp === 'localhost') {
      usbCount++;
    } else if (p.transport === 'p2p' || isHotspotIp(p.remoteIp) || (softApActive && !hasExternalNetwork)) {
      hotspotCount++;
    } else {
      wifiCount++;
    }
  }
  if (remotePcConnected) {
    const rip = (remotePcHostIp || '').trim();
    if (rip === '127.0.0.1' || rip === 'localhost') {
      usbCount++;
    } else if (isHotspotIp(rip) || (!hasExternalNetwork && rip !== '')) {
      hotspotCount++;
    } else {
      wifiCount++;
    }
  }
  const totalTransportConnections = usbCount + wifiCount + hotspotCount;

  const navItems: { id: NavSection; num: string; label: string }[] = [
    { id: 'connect', num: '01', label: t.navConnect },
    { id: 'display', num: '02', label: t.navDisplay },
    { id: 'files', num: '03', label: t.navFiles },
    { id: 'music', num: '04', label: t.navMusic },
  ];

  const gaugeColor = speedColorForScore(networkSpeed.score);
  const isConnected = totalTransportConnections > 0;
  const gearBg = updateInfo?.updateAvailable
    ? '#D95D24'
    : isPortraitWin
      ? isConnected
        ? '#D95D24'
        : '#8E8A82'
      : 'var(--bg-surface)';
  const gearFg = updateInfo?.updateAvailable || isPortraitWin ? '#FFFFFF' : 'var(--ink-primary)';

  const statusIconSize = stackStatusUnderVersion ? 10 : 12;
  const statusFontSize = stackStatusUnderVersion ? 9.5 : 10.5;
  const statusOrange = '#D95D24';
  const statusGray = '#8E8A82';

  const renderTransportStatus = () => (
    <span
      className="duo-transport-status"
      style={{
        display: 'inline-flex',
        alignItems: 'center',
        gap: stackStatusUnderVersion ? 5 : 7,
        lineHeight: 1,
        fontFamily: 'var(--font-mono)',
        fontSize: statusFontSize,
        fontWeight: 700,
      }}
    >
      {!isHost ? (
        remotePcConnected ? (
          usbCount > 0 ? (
            <span
              style={{ display: 'inline-flex', alignItems: 'center', color: statusOrange }}
              title="Thiết bị phụ đã kết nối với Host qua USB / Type-C"
            >
              <Usb size={statusIconSize} strokeWidth={2.3} color={statusOrange} />
            </span>
          ) : hotspotCount > 0 ? (
            <span
              style={{ display: 'inline-flex', alignItems: 'center', color: statusOrange }}
              title="Thiết bị phụ đã kết nối với Host qua Hotspot"
            >
              <Radio size={statusIconSize} strokeWidth={2.3} color={statusOrange} />
            </span>
          ) : (
            <span
              style={{ display: 'inline-flex', alignItems: 'center', color: statusOrange }}
              title="Thiết bị phụ đã kết nối với Host qua Wi-Fi"
            >
              <Wifi size={statusIconSize} strokeWidth={2.3} color={statusOrange} />
            </span>
          )
        ) : (
          <span
            style={{ display: 'inline-flex', alignItems: 'center', color: statusGray }}
            title="Chưa có kết nối"
          >
            <Unplug size={statusIconSize} strokeWidth={2.2} color={statusGray} />
          </span>
        )
      ) : totalTransportConnections === 0 ? (
        <span
          style={{ display: 'inline-flex', alignItems: 'center', color: statusGray }}
          title="Chưa có kết nối"
        >
          <Unplug size={statusIconSize} strokeWidth={2.2} color={statusGray} />
        </span>
      ) : (
        <>
          {usbCount > 0 && (
            <span
              style={{ display: 'inline-flex', alignItems: 'center', gap: 2, color: statusOrange }}
              title={`USB / Type-C: ${usbCount} thiết bị`}
            >
              <Usb size={statusIconSize} strokeWidth={2.2} color={statusOrange} />
              <span>{usbCount}</span>
            </span>
          )}
          {wifiCount > 0 && (
            <span
              style={{ display: 'inline-flex', alignItems: 'center', gap: 2, color: statusOrange }}
              title={`Wi-Fi / LAN: ${wifiCount} thiết bị`}
            >
              <Wifi size={statusIconSize} strokeWidth={2.2} color={statusOrange} />
              <span>{wifiCount}</span>
            </span>
          )}
          {hotspotCount > 0 && (
            <span
              style={{ display: 'inline-flex', alignItems: 'center', gap: 2, color: statusOrange }}
              title={`Hotspot (không có Internet): ${hotspotCount} thiết bị`}
            >
              <Radio size={statusIconSize} strokeWidth={2.2} color={statusOrange} />
              <span>{hotspotCount}</span>
            </span>
          )}
        </>
      )}
    </span>
  );

  if (uiMode === 'minimal') {
    const minimalNav: { id: NavSection; label: string }[] = [
      { id: 'connect', label: 'Thiết bị' },
      { id: 'music', label: 'Âm thanh' },
      { id: 'files', label: 'Tệp tin' },
    ];
    return (
      <header className="duo-titlebar" style={{ borderBottomColor: 'transparent', background: 'transparent' }}>
        <div className="duo-brand">
          <button
            type="button"
            onClick={() => onLogoSpeedTest?.()}
            title="Ấn vào logo DUO để đo tốc độ & cường độ mạng (tự ẩn sau 2 giây)"
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 8,
              background: 'transparent',
              border: 'none',
              padding: '2px 4px',
              margin: '-2px -4px',
              borderRadius: 999,
              cursor: 'pointer',
              color: 'inherit',
            }}
          >
            <div className={`duo-logo-mark${isHost ? ' is-host' : ''}`} aria-hidden="true">
              <span className="dot-dark" />
              <span
                className="dot-light"
                style={isHost ? { background: 'var(--accent)', borderColor: 'var(--accent)' } : undefined}
              />
            </div>
            <span className="duo-wordmark">DUO</span>
          </button>
          <div
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 6,
              marginLeft: 2,
              color: 'var(--ink-muted)',
              fontFamily: 'var(--font-mono)',
              userSelect: 'none',
            }}
          >
            <span style={{ fontSize: 10, fontWeight: 500, lineHeight: 1 }}>
              v{updateInfo?.currentVersion || '6.14.0'}
            </span>
            <div
              style={{
                display: 'flex',
                flexDirection: 'column',
                alignItems: 'flex-start',
                justifyContent: 'center',
                lineHeight: 1.08,
                fontSize: 8.5,
                fontWeight: 500,
                gap: 1,
                opacity: 0.92,
              }}
            >
              <span>{clockText}</span>
              {battery.hasBattery && (
                <span>
                  {battery.charging ? '⚡' : ''}
                  {battery.percent}%
                </span>
              )}
            </div>
          </div>
        </div>

        <nav className="duo-nav" aria-label="Primary navigation" style={{ gap: 4 }}>
          {minimalNav.map((item) => (
            <button
              key={item.id}
              className={`duo-nav-btn ${section === item.id ? 'active' : ''}`}
              style={{ padding: '0 15px', fontSize: 12.5 }}
              onClick={() => onSelectSection(item.id)}
            >
              <span>{item.label}</span>
            </button>
          ))}
        </nav>

        <div className="duo-titlebar-right" style={{ gap: 8 }}>
          {onOpenAccountModal && (
            <button
              type="button"
              className="status-pill"
              style={{
                cursor: 'pointer',
                padding: '0 11px',
                gap: 6,
                borderColor: accountSync?.signedIn ? 'rgba(217, 93, 36, 0.35)' : 'var(--border-hairline)',
                background: 'var(--bg-surface)',
                color: 'var(--ink-primary)',
                maxWidth: 190,
              }}
              onClick={onOpenAccountModal}
              title={accountSync?.signedIn ? `Đã đồng bộ: ${accountSync.identifier}` : 'Đăng nhập Gmail / SĐT để đồng bộ thiết bị'}
            >
              {accountSync?.signedIn ? (
                <>
                  <span className="status-dot online" />
                  <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', fontSize: 11.5, fontWeight: 600 }}>
                    {accountSync.identifier}
                  </span>
                </>
              ) : (
                <>
                  <UserCheck size={13} color="var(--accent)" />
                  <span style={{ fontSize: 11.5, fontWeight: 600 }}>Đăng nhập</span>
                </>
              )}
            </button>
          )}

          <button
            className="win-btn"
            style={{
              position: 'relative',
              border: '1px solid var(--border-hairline)',
              background: updateInfo?.updateAvailable ? '#D95D24' : 'var(--bg-surface)',
              color: updateInfo?.updateAvailable ? '#FFFFFF' : 'var(--ink-primary)',
            }}
            onClick={onOpenSettings}
            title="Cài đặt (Chuyển giao diện Nâng cao · Giao diện · Cập nhật · Quyền)"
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
  }

  return (
    <header className="duo-titlebar">
      <div className="duo-brand">
        <button
          type="button"
          onClick={() => onLogoSpeedTest?.()}
          title="Ấn vào logo DUO để đo tốc độ & cường độ mạng (tự ẩn sau 2 giây)"
          style={{
            display: 'inline-flex',
            alignItems: 'center',
            gap: 8,
            background: 'transparent',
            border: 'none',
            padding: '2px 4px',
            margin: '-2px -4px',
            borderRadius: 999,
            cursor: 'pointer',
            color: 'inherit',
          }}
        >
          <div className={`duo-logo-mark${isHost ? ' is-host' : ''}`} aria-hidden="true" title={isHost ? 'Thiết bị này đang là Host' : 'Thiết bị phụ (Client)'}>
            <span className="dot-dark" />
            <span
              className="dot-light"
              style={isHost ? { background: 'var(--accent)', borderColor: 'var(--accent)' } : undefined}
            />
          </div>
          <span className="duo-wordmark">DUO</span>
        </button>
        {stackStatusUnderVersion ? (
          <div
            style={{
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'flex-start',
              justifyContent: 'center',
              gap: 2,
              lineHeight: 1.05,
            }}
          >
            <span className="duo-version-tag" style={{ fontSize: 10, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)', lineHeight: 1 }}>
              v{updateInfo?.currentVersion || '6.5.0'}
            </span>
            {renderTransportStatus()}
          </div>
        ) : (
          <>
            <span className="duo-version-tag" style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>
              v{updateInfo?.currentVersion || '6.5.0'}
            </span>
            {renderTransportStatus()}
          </>
        )}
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
