import React, { useEffect, useState } from 'react';
import {
  Check,
  DownloadCloud,
  ExternalLink,
  FileText,
  FolderOpen,
  Globe,
  HelpCircle,
  Monitor,
  Moon,
  MousePointer,
  Plus,
  Power,
  RefreshCw,
  RotateCcw,
  Settings,
  Shield,
  Sun,
  Trash2,
  Volume2,
  Wifi,
  X,
} from 'lucide-react';
import { AppLangCode, AppLangPref, DuoStrings, LANG_OPTIONS } from '../i18n';
import {
  DuoLogEntry,
  HostInfo,
  KvmButtonAction,
  KvmButtonBinding,
  KvmMouseSettings,
  OnlineUpdateInfo,
  UiMode,
  VddStatusSnapshot,
} from '../types';
import { LogsView } from './LogsView';

export type ThemeMode = 'light' | 'dark' | 'system';
export type SettingsTabId = 'permissions' | 'kvm_mouse' | 'update' | 'logs' | 'language' | 'appearance';

const KVM_ACTION_OPTIONS: Array<{ value: KvmButtonAction; label: string }> = [
  { value: 'default', label: 'Mặc định theo hệ thống' },
  { value: 'back', label: 'Quay lại (Back)' },
  { value: 'home', label: 'Màn hình chính (Home)' },
  { value: 'recents', label: 'Đa nhiệm (Recents / Alt+Tab)' },
  { value: 'return_host', label: 'Đưa chuột về Host ngay' },
  { value: 'next_screen', label: 'Chuyển sang màn hình kế tiếp' },
  { value: 'volume_up', label: 'Tăng âm lượng' },
  { value: 'volume_down', label: 'Giảm âm lượng' },
  { value: 'volume_mute', label: 'Tắt / Bật tiếng' },
  { value: 'media_play_pause', label: 'Phát / Tạm dừng nhạc' },
  { value: 'media_next', label: 'Chuyển bài tiếp theo' },
  { value: 'media_prev', label: 'Lùi bài trước' },
  { value: 'screenshot', label: 'Chụp màn hình' },
  { value: 'notifications', label: 'Mở thanh thông báo' },
  { value: 'quick_settings', label: 'Mở Cài đặt nhanh' },
  { value: 'copy', label: 'Sao chép (Ctrl + C)' },
  { value: 'paste', label: 'Dán (Ctrl + V)' },
  { value: 'cut', label: 'Cắt (Ctrl + X)' },
  { value: 'undo', label: 'Hoàn tác (Ctrl + Z)' },
  { value: 'enter', label: 'Enter / OK' },
  { value: 'none', label: 'Tắt (Không thực hiện)' },
];

export const DEFAULT_UI_KVM_MOUSE_SETTINGS: KvmMouseSettings = {
  pointerSpeed: 1.0,
  scrollSpeed: 1.0,
  bindings: [
    { buttonId: 'mouse:middle', label: 'Nút giữa (Nhấn con lăn)', action: 'home', builtin: true },
    { buttonId: 'mouse:xbutton1', label: 'Nút phụ 1 (Back / Hông trái)', action: 'back', builtin: true },
    { buttonId: 'mouse:xbutton2', label: 'Nút phụ 2 (Forward / Hông phải)', action: 'recents', builtin: true },
    { buttonId: 'mouse:tilt_left', label: 'Gạt con lăn trái (Tilt Left)', action: 'default', builtin: true },
    { buttonId: 'mouse:tilt_right', label: 'Gạt con lăn phải (Tilt Right)', action: 'default', builtin: true },
  ],
};

interface SettingsModalProps {
  open: boolean;
  activeTab: SettingsTabId;
  onChangeTab: (tab: SettingsTabId) => void;
  onClose: () => void;
  t: DuoStrings;
  host: HostInfo | null;
  vddStatus: VddStatusSnapshot | null;
  installingVdd: boolean;
  onInstallVdd: () => void;
  onOpenWinDisplaySettings: () => void;
  onOpenDownloads: () => void;
  updateInfo: OnlineUpdateInfo | null;
  updateBannerMsg: string;
  downloadingExe: boolean;
  downloadExePercent?: number;
  downloadedExePath?: string;
  onCheckUpdate: () => void;
  onDownloadExeUpdate: () => void;
  onOpenDownloadedExe?: () => void;
  logs: DuoLogEntry[];
  onRefreshLogs: () => Promise<void>;
  onClearLogs: () => Promise<void>;
  onOpenLogFile: () => void;
  langPref: AppLangPref;
  effectiveLang: AppLangCode;
  syncLangAll: boolean;
  onChangeLang: (pref: AppLangPref) => void;
  onToggleSyncLangAll: (sync: boolean) => void;
  themeMode?: ThemeMode;
  onChangeThemeMode?: (mode: ThemeMode) => void;
  uiMode?: UiMode;
  onChangeUiMode?: (mode: UiMode) => void;
  startupEnabled?: boolean;
  onToggleStartup?: (enabled: boolean) => void;
  spatialCardTransparencyPct?: number;
  onChangeSpatialCardTransparency?: (pct: number) => void;
  kvmMouseSettings?: KvmMouseSettings;
  onChangeKvmMouseSettings?: (next: KvmMouseSettings) => void;
  onOpenGuide?: () => void;
  onOpenNetworkSpeed?: () => void;
  onOpenSendInstaller?: () => void;
  onToggleScreenOff?: () => void;
}

interface WinPermissionRow {
  id: string;
  icon: React.ReactNode;
  title: string;
  subtitle: string;
  granted: boolean;
  actionLabel?: string;
  onAction?: () => void;
}

export const SettingsModal: React.FC<SettingsModalProps> = ({
  open,
  activeTab,
  onChangeTab,
  onClose,
  t,
  host,
  vddStatus,
  installingVdd,
  onInstallVdd,
  onOpenWinDisplaySettings,
  onOpenDownloads,
  updateInfo,
  updateBannerMsg,
  downloadingExe,
  downloadExePercent = 0,
  downloadedExePath = '',
  onCheckUpdate,
  onDownloadExeUpdate,
  onOpenDownloadedExe,
  logs,
  onRefreshLogs,
  onClearLogs,
  onOpenLogFile,
  langPref,
  effectiveLang,
  syncLangAll,
  onChangeLang,
  onToggleSyncLangAll,
  themeMode = 'light',
  onChangeThemeMode,
  uiMode = 'minimal',
  onChangeUiMode,
  startupEnabled = false,
  onToggleStartup,
  spatialCardTransparencyPct = 50,
  onChangeSpatialCardTransparency,
  kvmMouseSettings = DEFAULT_UI_KVM_MOUSE_SETTINGS,
  onChangeKvmMouseSettings,
  onOpenGuide,
  onOpenNetworkSpeed,
  onOpenSendInstaller,
  onToggleScreenOff,
}) => {
  const [learningButton, setLearningButton] = useState(false);
  const [learnStatusText, setLearnStatusText] = useState('');
  const [secureDesktopReady, setSecureDesktopReady] = useState(false);
  const [installingSecureDesktop, setInstallingSecureDesktop] = useState(false);
  const [secureDesktopErr, setSecureDesktopErr] = useState('');

  useEffect(() => {
    if (!open || activeTab !== 'permissions') return;
    let alive = true;
    void window.duo?.getSecureDesktopState?.().then((st) => {
      if (alive && st) setSecureDesktopReady(Boolean(st.serviceRunning || st.agentReachable));
    });
    const unsub = window.duo?.onSecureDesktopState?.((st) => {
      if (alive && st) setSecureDesktopReady(Boolean(st.serviceRunning || st.agentReachable));
    });
    return () => {
      alive = false;
      unsub?.();
    };
  }, [open, activeTab]);

  const handleInstallSecureDesktop = async () => {
    if (installingSecureDesktop) return;
    setInstallingSecureDesktop(true);
    setSecureDesktopErr('');
    try {
      const res = await window.duo?.installSecureDesktopService?.();
      if (res?.ok) {
        setSecureDesktopReady(true);
      } else if (res?.error) {
        setSecureDesktopErr(res.error);
      }
    } finally {
      setInstallingSecureDesktop(false);
    }
  };

  useEffect(() => {
    if (!open || activeTab !== 'kvm_mouse') {
      if (learningButton) {
        setLearningButton(false);
        void window.duo?.stopLearnKvmButton?.();
      }
      return;
    }
    const unsub = window.duo?.onKvmButtonLearned?.((res) => {
      setLearningButton(false);
      if (!res || !res.buttonId) {
        setLearnStatusText('Đã hủy nhận diện nút.');
        window.setTimeout(() => setLearnStatusText(''), 2500);
        return;
      }
      const exists = kvmMouseSettings.bindings.some((b) => b.buttonId === res.buttonId);
      const nextBindings: KvmButtonBinding[] = exists
        ? kvmMouseSettings.bindings
        : [
            ...kvmMouseSettings.bindings,
            { buttonId: res.buttonId, label: res.label || res.buttonId, action: 'back', builtin: false },
          ];
      onChangeKvmMouseSettings?.({ ...kvmMouseSettings, bindings: nextBindings });
      setLearnStatusText(
        exists
          ? `Đã nhận diện nút "${res.label}" — hãy chọn chức năng trong danh sách bên dưới.`
          : `Đã thêm nút mới "${res.label}" — hãy chọn chức năng muốn gán!`
      );
      window.setTimeout(() => setLearnStatusText(''), 4500);
    });
    return () => {
      unsub?.();
    };
  }, [open, activeTab, learningButton, kvmMouseSettings, onChangeKvmMouseSettings]);

  if (!open) return null;

  const vddReady = Boolean(vddStatus?.driverInstalled || (vddStatus?.osDisplayCount || 1) >= 2);
  const lanReady = Boolean(host?.primaryIp);
  const errorCount = logs.filter((l) => l.level === 'error').length;

  const permRows: WinPermissionRow[] = [
    {
      id: 'lan',
      icon: <Wifi size={17} />,
      title: '1. Kết nối mạng LAN & Hub Server (:19840)',
      subtitle: lanReady
        ? `Máy chủ cục bộ đang mở tại ${host?.primaryIp}:${host?.port || 19840}`
        : 'Chưa khởi chạy máy chủ cục bộ LAN/Wi-Fi.',
      granted: lanReady,
    },
    {
      id: 'kvm',
      icon: <MousePointer size={17} />,
      title: '2. Điều khiển chuột, bàn phím & KVM đa màn hình',
      subtitle: 'Quyền SendInput / Hook sự kiện chuột phím sang các màn hình & thiết bị Android.',
      granted: true,
    },
    {
      id: 'vdd',
      icon: <Monitor size={17} />,
      title: '3. Driver Màn hình Ảo (Mở rộng Extend đa màn hình)',
      subtitle: vddReady
        ? `Sẵn sàng (${vddStatus?.osDisplayCount || 2} màn hình Windows đang hoạt động).`
        : 'Cần cài Virtual Display Driver để mở rộng nhiều màn hình độc lập.',
      granted: vddReady,
      actionLabel: vddReady ? 'Cài đặt hiển thị' : installingVdd ? 'Đang cài...' : 'Cấp / Cài Driver',
      onAction: vddReady ? onOpenWinDisplaySettings : onInstallVdd,
    },
    {
      id: 'audio',
      icon: <Volume2 size={17} />,
      title: '4. Âm thanh Hi-Res & Chạy ẩn khay hệ thống (System Tray)',
      subtitle: 'Cho phép phát nhạc đa phòng đồng bộ & chạy nền không ngắt KVM.',
      granted: true,
    },
    {
      id: 'files',
      icon: <FolderOpen size={17} />,
      title: '5. Quyền đọc/ghi Tệp tin & Thư mục Tải về',
      subtitle: host?.downloadsDir || 'Downloads/DUO',
      granted: Boolean(host?.downloadsDir),
      actionLabel: 'Mở thư mục',
      onAction: onOpenDownloads,
    },
    {
      id: 'secure_desktop',
      icon: <Shield size={17} />,
      title: '6. Hiển thị & mở khóa Màn hình đăng nhập Windows (Winlogon)',
      subtitle: secureDesktopReady
        ? 'Dịch vụ hệ thống DUO đang chạy — Android thấy và gõ mật khẩu được cả khi Windows khóa màn hình.'
        : secureDesktopErr || 'Cài 1 chạm dịch vụ DUO (quyền Admin) để Android không bị đen màn hình khi Windows ở màn hình đăng nhập/khóa.',
      granted: secureDesktopReady,
      actionLabel: secureDesktopReady ? 'Đang hoạt động' : installingSecureDesktop ? 'Đang bật...' : 'Bật ngay (1 chạm)',
      onAction: secureDesktopReady ? undefined : () => { void handleInstallSecureDesktop(); },
    },
  ];

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        background: 'rgba(11, 11, 11, 0.54)',
        backdropFilter: 'blur(6px)',
        zIndex: 150,
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 20,
      }}
      onClick={onClose}
    >
      <div
        onClick={(e) => e.stopPropagation()}
        style={{
          width: 920,
          maxWidth: '94vw',
          height: '84vh',
          maxHeight: 760,
          background: 'var(--bg-canvas)',
          border: '1px solid var(--border-hairline)',
          borderRadius: 24,
          boxShadow: '0 28px 72px rgba(0, 0, 0, 0.34)',
          display: 'flex',
          flexDirection: 'column',
          overflow: 'hidden',
        }}
      >
        {/* Header */}
        <div
          style={{
            padding: '16px 22px',
            background: '#FFFFFF',
            borderBottom: '1px solid var(--border-hairline)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 12,
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <div
              style={{
                width: 34,
                height: 34,
                borderRadius: '50%',
                background: '#0B0B0B',
                color: '#FFFFFF',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
              }}
            >
              <Settings size={16} color="#D95D24" />
            </div>
            <div>
              <div style={{ fontSize: 16, fontWeight: 700, color: '#0B0B0B' }}>Cài đặt DUO</div>
              <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>
                Quyền · Cài đặt chuột KVM · Giao diện tối · Khởi động · Cập nhật · Nhật ký · Ngôn ngữ
              </div>
            </div>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            {onOpenGuide && (
              <button
                type="button"
                className="btn-pill"
                style={{
                  height: 32,
                  padding: '0 12px',
                  fontSize: 12,
                  fontWeight: 600,
                  border: '1px solid var(--border-hairline)',
                  background: '#0B0B0D',
                  color: '#FFFFFF',
                  display: 'inline-flex',
                  alignItems: 'center',
                  gap: 6,
                }}
                onClick={() => {
                  onClose();
                  onOpenGuide();
                }}
                title={t.guideTooltip}
              >
                <HelpCircle size={14} color="#D95D24" />
                <span>Hướng dẫn</span>
              </button>
            )}
            <button
              type="button"
              className="win-btn"
              style={{
                width: 32,
                height: 32,
                borderRadius: '50%',
                border: '1px solid var(--border-hairline)',
                background: '#FFFFFF',
              }}
              onClick={onClose}
              title={t.dismiss}
            >
              <X size={15} />
            </button>
          </div>
        </div>

        {/* Settings Tab Strip */}
        <div
          style={{
            padding: '12px 22px',
            background: '#FFFFFF',
            borderBottom: '1px solid var(--border-hairline)',
            display: 'flex',
            alignItems: 'center',
            gap: 8,
            flexWrap: 'wrap',
          }}
        >
          {(
            [
              { id: 'permissions' as const, icon: <Shield size={13} />, label: 'Quyền của ứng dụng' },
              { id: 'kvm_mouse' as const, icon: <MousePointer size={13} />, label: 'Cài đặt chuột KVM' },
              {
                id: 'update' as const,
                icon: <DownloadCloud size={13} />,
                label: updateInfo?.updateAvailable
                  ? `Cập nhật (v${updateInfo.latestVersion})`
                  : 'Cập nhật',
                badge: Boolean(updateInfo?.updateAvailable),
              },
              {
                id: 'logs' as const,
                icon: <FileText size={13} />,
                label: errorCount > 0 ? `${t.navLogs} (${errorCount})` : t.navLogs,
                badge: errorCount > 0,
              },
              {
                id: 'language' as const,
                icon: <Globe size={13} />,
                label: `${t.languageLabel} (${langPref === 'auto' ? `AUTO·${effectiveLang.toUpperCase()}` : effectiveLang.toUpperCase()})`,
              },
              {
                id: 'appearance' as const,
                icon: themeMode === 'dark' ? <Moon size={13} /> : <Sun size={13} />,
                label: 'Giao diện & Hệ thống',
              },
            ]
          ).map((tab) => {
            const active = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                className="btn-pill"
                onClick={() => onChangeTab(tab.id)}
                style={{
                  height: 36,
                  padding: '0 16px',
                  fontSize: 12.5,
                  fontWeight: 700,
                  background: active ? '#0B0B0B' : 'var(--bg-canvas)',
                  color: active ? '#FFFFFF' : '#0B0B0B',
                  border: active ? '1px solid #D95D24' : '1px solid var(--border-hairline)',
                }}
              >
                {tab.icon}
                <span>{tab.label}</span>
                {tab.badge && (
                  <span
                    style={{
                      width: 7,
                      height: 7,
                      borderRadius: '50%',
                      background: '#D95D24',
                      display: 'inline-block',
                    }}
                  />
                )}
              </button>
            );
          })}
        </div>

        {/* Body */}
        <div style={{ flex: 1, overflowY: 'auto', padding: activeTab === 'logs' ? '14px 20px' : '18px 22px' }}>
          {activeTab === 'permissions' && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              {/* Explicit DUO Palette Legend: Orange = Granted, Gray/Black = Not Granted */}
              <div
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: 18,
                  padding: '10px 14px',
                  borderRadius: 14,
                  background: '#FFFFFF',
                  border: '1px solid var(--border-hairline)',
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 12, fontWeight: 700, color: '#D95D24' }}>
                  <span style={{ width: 9, height: 9, borderRadius: '50%', background: '#D95D24', display: 'inline-block' }} />
                  <span>Màu cam: Đã cấp quyền</span>
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 12, fontWeight: 600, color: '#5F5C57' }}>
                  <span style={{ width: 9, height: 9, borderRadius: '50%', background: '#0B0B0B', display: 'inline-block' }} />
                  <span>Màu ghi / đen: Chưa cấp</span>
                </div>
              </div>

              {permRows.map((row) => (
                <div
                  key={row.id}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    gap: 14,
                    padding: '14px 16px',
                    borderRadius: 18,
                    background: row.granted ? '#FFFFFF' : '#F3F0EB',
                    border: row.granted ? '1.5px solid #D95D24' : '1px solid #C9C4BC',
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                    <div
                      style={{
                        width: 40,
                        height: 40,
                        borderRadius: '50%',
                        background: row.granted ? 'rgba(217, 93, 36, 0.14)' : '#E3DFD7',
                        color: row.granted ? '#D95D24' : '#2B2926',
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        flexShrink: 0,
                      }}
                    >
                      {row.granted ? <Check size={17} strokeWidth={2.6} /> : row.icon}
                    </div>
                    <div>
                      <div
                        style={{
                          fontSize: 13.5,
                          fontWeight: 700,
                          color: row.granted ? '#0B0B0B' : '#2B2926',
                        }}
                      >
                        {row.title}
                      </div>
                      <div
                        style={{
                          fontSize: 12,
                          color: row.granted ? 'var(--ink-secondary)' : '#7D7870',
                          marginTop: 2,
                        }}
                      >
                        {row.subtitle}
                      </div>
                    </div>
                  </div>

                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                    {row.onAction && (
                      <button
                        type="button"
                        className="btn-pill"
                        disabled={row.id === 'vdd' && installingVdd}
                        onClick={row.onAction}
                        style={{
                          height: 32,
                          padding: '0 12px',
                          fontSize: 11.5,
                          fontWeight: 600,
                          background: row.granted ? '#FFFFFF' : '#0B0B0B',
                          color: row.granted ? '#0B0B0B' : '#FFFFFF',
                          border: '1px solid var(--border-hairline)',
                        }}
                      >
                        {row.actionLabel}
                      </button>
                    )}
                    <span
                      style={{
                        padding: '6px 12px',
                        borderRadius: 99,
                        fontSize: 11.5,
                        fontWeight: 700,
                        background: row.granted ? '#D95D24' : '#2B2926',
                        color: '#FFFFFF',
                      }}
                    >
                      {row.granted ? 'Đã cấp' : 'Chưa cấp'}
                    </span>
                  </div>
                </div>
              ))}
            </div>
          )}

          {activeTab === 'update' && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
              <div
                style={{
                  background: '#FFFFFF',
                  border: '1px solid var(--border-hairline)',
                  borderRadius: 20,
                  padding: 20,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 12,
                }}
              >
                <div style={{ fontSize: 11, fontWeight: 700, letterSpacing: '0.1em', color: '#D95D24', fontFamily: 'var(--font-mono)' }}>
                  ONLINE AUTO-UPDATER · PHIÊN BẢN HIỆN TẠI v{updateInfo?.currentVersion || host?.version || '6.5.0'}
                </div>
                <div style={{ fontSize: 18, fontWeight: 700, color: '#0B0B0B' }}>
                  {updateInfo?.updateAvailable
                    ? `Có bản mới DUO v${updateInfo.latestVersion} (.exe)`
                    : t.upToDate}
                </div>
                {updateInfo?.releaseNotes && (
                  <div
                    style={{
                      fontSize: 12.5,
                      color: 'var(--ink-secondary)',
                      lineHeight: 1.55,
                      whiteSpace: 'pre-wrap',
                      background: 'var(--bg-canvas)',
                      padding: 12,
                      borderRadius: 12,
                      border: '1px solid var(--border-hairline)',
                    }}
                  >
                    {updateInfo.releaseNotes}
                  </div>
                )}
                {updateBannerMsg && (
                  <div
                    style={{
                      fontSize: 12.5,
                      fontWeight: 600,
                      color: '#D95D24',
                      background: 'rgba(217, 93, 36, 0.1)',
                      padding: '8px 12px',
                      borderRadius: 10,
                    }}
                  >
                    {updateBannerMsg}
                  </div>
                )}
                <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap', marginTop: 4 }}>
                  <button
                    type="button"
                    className="btn-pill"
                    style={{
                      height: 40,
                      padding: '0 18px',
                      fontSize: 12.5,
                      fontWeight: 700,
                      background: '#000000',
                      color: '#D95D24',
                      border: '1px solid #D95D24',
                    }}
                    onClick={onCheckUpdate}
                  >
                    <RefreshCw size={13} color="#D95D24" />
                    <span>Kiểm tra bản mới</span>
                  </button>
                  {updateInfo?.updateAvailable && (
                    <button
                      type="button"
                      className="btn-pill btn-accent"
                      style={{ height: 40, padding: '0 18px', fontSize: 12.5, fontWeight: 700 }}
                      disabled={downloadingExe}
                      onClick={onDownloadExeUpdate}
                    >
                      <DownloadCloud size={14} />
                      <span>
                        {downloadingExe
                          ? `Đang tải... ${Math.max(0, Math.min(100, Math.round(downloadExePercent)))}%`
                          : `${t.downloadExeNow} (${updateInfo.windowsAssetName || `DUO-Setup-${updateInfo.latestVersion}.exe`})`}
                      </span>
                    </button>
                  )}
                  {!downloadingExe && downloadedExePath && onOpenDownloadedExe && (
                    <button
                      type="button"
                      className="btn-pill btn-accent"
                      style={{ height: 40, padding: '0 18px', fontSize: 12.5, fontWeight: 700 }}
                      onClick={onOpenDownloadedExe}
                    >
                      <ExternalLink size={14} />
                      <span>Mở ngay</span>
                    </button>
                  )}
                  {updateInfo?.htmlUrl && (
                    <button
                      type="button"
                      className="btn-pill btn-light"
                      style={{ height: 40, padding: '0 14px', fontSize: 12 }}
                      onClick={() => void window.duo?.openExternalUrl(updateInfo.htmlUrl)}
                    >
                      <ExternalLink size={13} />
                      <span>GitHub Release</span>
                    </button>
                  )}
                </div>
              </div>
            </div>
          )}

          {activeTab === 'logs' && (
            <LogsView
              t={t}
              logs={logs}
              onRefresh={onRefreshLogs}
              onClear={onClearLogs}
              onOpenLogFile={onOpenLogFile}
            />
          )}

          {activeTab === 'appearance' && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
              {/* Minimalist Super Device vs Advanced Full UI Selector */}
              <div
                style={{
                  background: 'var(--bg-surface)',
                  border: '1px solid var(--border-hairline)',
                  borderRadius: 20,
                  padding: 18,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 12,
                }}
              >
                <div style={{ fontSize: 11, fontWeight: 700, letterSpacing: '0.09em', textTransform: 'uppercase', color: 'var(--accent)', fontFamily: 'var(--font-mono)' }}>
                  PHONG CÁCH GIAO DIỆN (TINH GIẢN / NÂNG CAO)
                </div>
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                  {(
                    [
                      {
                        id: 'minimal' as UiMode,
                        label: 'Tinh giản (Mặc định)',
                        desc: 'Kiểu Super Device tối giản — chạm hoặc kéo thiết bị vào tâm để tự chọn kết nối mượt nhất (USB → LAN → RDP/DUO).',
                      },
                      {
                        id: 'advanced' as UiMode,
                        label: 'Nâng cao (Đầy đủ)',
                        desc: 'Mở toàn bộ giao diện chi tiết cũ (Mã 9 số, IP thủ công, Bố trí màn hình, KVM, HotspotSync, Đo sóng âm...).',
                      },
                    ]
                  ).map((opt) => {
                    const selected = uiMode === opt.id;
                    return (
                      <button
                        key={opt.id}
                        type="button"
                        onClick={() => onChangeUiMode?.(opt.id)}
                        style={{
                          display: 'flex',
                          flexDirection: 'column',
                          alignItems: 'flex-start',
                          gap: 6,
                          padding: '14px 16px',
                          borderRadius: 16,
                          border: selected ? '2px solid var(--accent)' : '1px solid var(--border-hairline)',
                          background: selected ? 'var(--accent-soft)' : 'var(--bg-canvas)',
                          color: 'var(--ink-primary)',
                          cursor: 'pointer',
                          textAlign: 'left',
                        }}
                      >
                        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', width: '100%' }}>
                          <span style={{ fontSize: 13.5, fontWeight: 700 }}>{opt.label}</span>
                          {selected && <Check size={15} color="var(--accent)" />}
                        </div>
                        <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)', lineHeight: 1.45 }}>{opt.desc}</div>
                      </button>
                    );
                  })}
                </div>

                {/* Quick utilities moved cleanly out of the minimal titlebar */}
                {(onOpenNetworkSpeed || onOpenSendInstaller || onToggleScreenOff) && (
                  <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', paddingTop: 4 }}>
                    {onOpenSendInstaller && (
                      <button
                        type="button"
                        className="btn-pill btn-light"
                        style={{ height: 32, padding: '0 12px', fontSize: 11.5 }}
                        onClick={() => {
                          onClose();
                          onOpenSendInstaller();
                        }}
                      >
                        Gửi bộ cài DUO
                      </button>
                    )}
                    {onOpenNetworkSpeed && (
                      <button
                        type="button"
                        className="btn-pill btn-light"
                        style={{ height: 32, padding: '0 12px', fontSize: 11.5 }}
                        onClick={() => {
                          onClose();
                          onOpenNetworkSpeed();
                        }}
                      >
                        Đo tốc độ mạng
                      </button>
                    )}
                    {onToggleScreenOff && (
                      <button
                        type="button"
                        className="btn-pill btn-light"
                        style={{ height: 32, padding: '0 12px', fontSize: 11.5 }}
                        onClick={() => {
                          onClose();
                          onToggleScreenOff();
                        }}
                      >
                        Tắt màn hình nghe nhạc
                      </button>
                    )}
                  </div>
                )}
              </div>

              {/* Dark Mode Selector */}
              <div
                style={{
                  background: 'var(--bg-surface)',
                  border: '1px solid var(--border-hairline)',
                  borderRadius: 20,
                  padding: 18,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 12,
                }}
              >
                <div style={{ fontSize: 11, fontWeight: 700, letterSpacing: '0.09em', textTransform: 'uppercase', color: 'var(--accent)', fontFamily: 'var(--font-mono)' }}>
                  CHẾ ĐỘ GIAO DIỆN (DARK MODE)
                </div>
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 10 }}>
                  {(
                    [
                      { id: 'light' as const, label: 'Sáng (Light)', desc: 'Nền kem ấm tối giản', icon: <Sun size={16} /> },
                      { id: 'dark' as const, label: 'Tối (Dark)', desc: 'Nền than tối dịu mắt', icon: <Moon size={16} /> },
                      { id: 'system' as const, label: 'Theo hệ thống', desc: 'Tự đồng bộ Windows', icon: <Monitor size={16} /> },
                    ]
                  ).map((opt) => {
                    const selected = themeMode === opt.id;
                    return (
                      <button
                        key={opt.id}
                        type="button"
                        onClick={() => onChangeThemeMode?.(opt.id)}
                        style={{
                          display: 'flex',
                          flexDirection: 'column',
                          alignItems: 'flex-start',
                          gap: 6,
                          padding: '14px 16px',
                          borderRadius: 16,
                          border: selected ? '2px solid var(--accent)' : '1px solid var(--border-hairline)',
                          background: selected ? 'var(--accent-soft)' : 'var(--bg-canvas)',
                          color: 'var(--ink-primary)',
                          cursor: 'pointer',
                          textAlign: 'left',
                        }}
                      >
                        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', width: '100%' }}>
                          <span style={{ color: selected ? 'var(--accent)' : 'var(--ink-secondary)' }}>{opt.icon}</span>
                          {selected && <Check size={14} color="var(--accent)" />}
                        </div>
                        <div style={{ fontSize: 13, fontWeight: 700 }}>{opt.label}</div>
                        <div style={{ fontSize: 11, color: 'var(--ink-muted)' }}>{opt.desc}</div>
                      </button>
                    );
                  })}
                </div>
              </div>

              {/* 2D Spatial Speaker Card Transparency */}
              <div
                style={{
                  background: 'var(--bg-surface)',
                  border: '1px solid var(--border-hairline)',
                  borderRadius: 20,
                  padding: 18,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 12,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
                  <div>
                    <div
                      style={{
                        fontSize: 11,
                        fontWeight: 700,
                        letterSpacing: '0.09em',
                        textTransform: 'uppercase',
                        color: 'var(--accent)',
                        fontFamily: 'var(--font-mono)',
                      }}
                    >
                      BỐ TRÍ LOA 2D · ĐỘ TRONG SUỐT THẺ THIẾT BỊ
                    </div>
                    <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)', marginTop: 3 }}>
                      Chỉnh độ trong suốt nền thẻ các thiết bị xung quanh (mặc định 50%). Vị trí tai nghe (0,0) luôn giữ nền đen đặc.
                    </div>
                  </div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                    <span
                      style={{
                        fontFamily: 'var(--font-mono)',
                        fontSize: 13,
                        fontWeight: 700,
                        color: 'var(--accent)',
                        minWidth: 42,
                        textAlign: 'right',
                      }}
                    >
                      {Math.round(spatialCardTransparencyPct)}%
                    </span>
                    <button
                      type="button"
                      className="btn-pill btn-light"
                      style={{ height: 28, padding: '0 10px', fontSize: 11 }}
                      onClick={() => onChangeSpatialCardTransparency?.(50)}
                    >
                      Mặc định 50%
                    </button>
                  </div>
                </div>

                <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                  <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>0% (Đặc)</span>
                  <input
                    type="range"
                    className="duo-slider"
                    min={0}
                    max={100}
                    step={5}
                    value={Math.max(0, Math.min(100, Math.round(spatialCardTransparencyPct)))}
                    onChange={(e) => onChangeSpatialCardTransparency?.(Number(e.target.value))}
                    style={{ flex: 1 }}
                  />
                  <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>100%</span>
                </div>

                {/* Live Mini Preview */}
                <div
                  className="duo-arrangement-canvas"
                  style={{
                    height: 68,
                    borderRadius: 12,
                    background: '#34343B',
                    backgroundImage: 'radial-gradient(rgba(255,255,255,0.16) 1px, transparent 1px)',
                    backgroundSize: '14px 14px',
                    border: '1px solid #4B4B56',
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                    gap: 18,
                    padding: '0 14px',
                  }}
                >
                  <div
                    style={{
                      width: 38,
                      height: 38,
                      borderRadius: '50%',
                      background: '#0B0B0B',
                      border: '2px solid #D95D24',
                      color: '#FFFFFF',
                      display: 'flex',
                      flexDirection: 'column',
                      alignItems: 'center',
                      justifyContent: 'center',
                      fontSize: 8.5,
                      fontWeight: 700,
                      flexShrink: 0,
                    }}
                  >
                    <span>0,0</span>
                  </div>
                  <div
                    style={{
                      padding: '6px 12px',
                      borderRadius: 10,
                      background: `rgba(17, 17, 20, ${Math.max(0, Math.min(1, (100 - spatialCardTransparencyPct) / 100))})`,
                      border: '1.5px solid #D95D24',
                      color: '#FFFFFF',
                      fontSize: 11,
                      fontWeight: 700,
                      backdropFilter: 'blur(4px)',
                    }}
                  >
                    Thiết bị loa · Trong suốt {Math.round(spatialCardTransparencyPct)}%
                  </div>
                </div>
              </div>

              {/* Startup with Windows Toggle */}
              <div
                style={{
                  background: 'var(--bg-surface)',
                  border: '1px solid var(--border-hairline)',
                  borderRadius: 20,
                  padding: 18,
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'space-between',
                  gap: 16,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                  <div
                    style={{
                      width: 38,
                      height: 38,
                      borderRadius: '50%',
                      background: startupEnabled ? 'var(--accent)' : 'var(--bg-subtle)',
                      color: startupEnabled ? '#FFFFFF' : 'var(--ink-secondary)',
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      flexShrink: 0,
                    }}
                  >
                    <Power size={18} />
                  </div>
                  <div>
                    <div style={{ fontSize: 13.5, fontWeight: 700, color: 'var(--ink-primary)' }}>
                      Khởi động cùng Windows (Startup)
                    </div>
                    <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)' }}>
                      Tự chạy ẩn ở khay hệ thống ngay khi mở máy, luôn sẵn sàng nhận kết nối & KVM tức thì.
                    </div>
                  </div>
                </div>
                <button
                  type="button"
                  className={`btn-pill ${startupEnabled ? 'btn-accent' : 'btn-light'}`}
                  style={{ height: 36, padding: '0 18px', fontSize: 12.5, flexShrink: 0 }}
                  onClick={() => onToggleStartup?.(!startupEnabled)}
                >
                  {startupEnabled ? 'Đang bật' : 'Đang tắt'}
                </button>
              </div>
            </div>
          )}

          {activeTab === 'kvm_mouse' && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
              {/* Unified Header + Reset */}
              <div
                style={{
                  background: 'var(--bg-surface)',
                  border: '1px solid var(--border-hairline)',
                  borderRadius: 20,
                  padding: 18,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 16,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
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
                      <MousePointer size={18} />
                    </div>
                    <div>
                      <div style={{ fontSize: 14.5, fontWeight: 800, color: 'var(--ink-primary)' }}>
                        Cài đặt chuột KVM
                      </div>
                      <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)' }}>
                        Tốc độ con trỏ & con lăn mặc định 1.0× chuẩn Windows · Gán chức năng cho chuột nhiều nút & thiết bị ngoại vi.
                      </div>
                    </div>
                  </div>
                  <button
                    type="button"
                    className="btn-pill btn-light"
                    style={{ height: 32, padding: '0 12px', fontSize: 11.5, gap: 6 }}
                    onClick={() => onChangeKvmMouseSettings?.({ ...DEFAULT_UI_KVM_MOUSE_SETTINGS, bindings: DEFAULT_UI_KVM_MOUSE_SETTINGS.bindings.map((b) => ({ ...b })) })}
                  >
                    <RotateCcw size={13} />
                    <span>Mặc định chuẩn Windows</span>
                  </button>
                </div>

                {/* 1. Pointer Speed */}
                <div
                  style={{
                    padding: 14,
                    borderRadius: 14,
                    background: 'var(--bg-canvas)',
                    border: '1px solid var(--border-hairline)',
                    display: 'flex',
                    flexDirection: 'column',
                    gap: 8,
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
                    <div>
                      <div style={{ fontSize: 13, fontWeight: 700, color: 'var(--ink-primary)' }}>
                        1. Tốc độ con trỏ chuột KVM
                      </div>
                      <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>
                        Mặc định 1.0× khớp tốc độ chuột gốc trên Windows.
                      </div>
                    </div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <span style={{ fontFamily: 'var(--font-mono)', fontSize: 13, fontWeight: 800, color: '#D95D24', minWidth: 42, textAlign: 'right' }}>
                        {kvmMouseSettings.pointerSpeed.toFixed(1)}×
                      </span>
                      <button
                        type="button"
                        className="btn-pill btn-light"
                        style={{ height: 26, padding: '0 10px', fontSize: 10.5 }}
                        onClick={() => onChangeKvmMouseSettings?.({ ...kvmMouseSettings, pointerSpeed: 1.0 })}
                      >
                        1.0×
                      </button>
                    </div>
                  </div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
                    <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>0.3×</span>
                    <input
                      type="range"
                      className="duo-slider"
                      min={0.3}
                      max={3.0}
                      step={0.1}
                      value={Math.max(0.3, Math.min(3.0, Number(kvmMouseSettings.pointerSpeed.toFixed(1))))}
                      onChange={(e) => onChangeKvmMouseSettings?.({ ...kvmMouseSettings, pointerSpeed: Number(e.target.value) })}
                      style={{ flex: 1 }}
                    />
                    <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>3.0×</span>
                  </div>
                </div>

                {/* 2. Scroll Wheel Speed */}
                <div
                  style={{
                    padding: 14,
                    borderRadius: 14,
                    background: 'var(--bg-canvas)',
                    border: '1px solid var(--border-hairline)',
                    display: 'flex',
                    flexDirection: 'column',
                    gap: 8,
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
                    <div>
                      <div style={{ fontSize: 13, fontWeight: 700, color: 'var(--ink-primary)' }}>
                        2. Tốc độ con lăn chuột KVM
                      </div>
                      <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>
                        Mặc định 1.0× giống tốc độ cuộn con lăn chuẩn trên Windows (~3 dòng mỗi nấc).
                      </div>
                    </div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <span style={{ fontFamily: 'var(--font-mono)', fontSize: 13, fontWeight: 800, color: '#D95D24', minWidth: 42, textAlign: 'right' }}>
                        {kvmMouseSettings.scrollSpeed.toFixed(1)}×
                      </span>
                      <button
                        type="button"
                        className="btn-pill btn-light"
                        style={{ height: 26, padding: '0 10px', fontSize: 10.5 }}
                        onClick={() => onChangeKvmMouseSettings?.({ ...kvmMouseSettings, scrollSpeed: 1.0 })}
                      >
                        1.0×
                      </button>
                    </div>
                  </div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
                    <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>0.3×</span>
                    <input
                      type="range"
                      className="duo-slider"
                      min={0.3}
                      max={3.0}
                      step={0.1}
                      value={Math.max(0.3, Math.min(3.0, Number(kvmMouseSettings.scrollSpeed.toFixed(1))))}
                      onChange={(e) => onChangeKvmMouseSettings?.({ ...kvmMouseSettings, scrollSpeed: Number(e.target.value) })}
                      style={{ flex: 1 }}
                    />
                    <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>3.0×</span>
                  </div>
                </div>

                {/* 3. Multi-Button Mouse & Peripheral Bindings */}
                <div
                  style={{
                    padding: 14,
                    borderRadius: 14,
                    background: 'var(--bg-canvas)',
                    border: '1px solid var(--border-hairline)',
                    display: 'flex',
                    flexDirection: 'column',
                    gap: 10,
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
                    <div>
                      <div style={{ fontSize: 13, fontWeight: 700, color: 'var(--ink-primary)' }}>
                        3. Gán phím chức năng cho chuột nhiều nút & thiết bị ngoại vi
                      </div>
                      <div style={{ fontSize: 11, color: 'var(--ink-secondary)' }}>
                        Hỗ trợ nút hông (Side Back/Forward), nút giữa, gạt con lăn trái/phải và mọi nút phụ trên chuột gaming / bàn phím macro.
                      </div>
                    </div>
                    <button
                      type="button"
                      className={`btn-pill ${learningButton ? 'btn-dark' : 'btn-accent'}`}
                      style={{ height: 34, padding: '0 14px', fontSize: 12, fontWeight: 700, gap: 6 }}
                      onClick={() => {
                        if (learningButton) {
                          setLearningButton(false);
                          void window.duo?.stopLearnKvmButton?.();
                        } else {
                          setLearningButton(true);
                          setLearnStatusText('Hãy nhấn nút bất kỳ trên chuột nhiều nút hoặc thiết bị ngoại vi (nhấn Esc để hủy)...');
                          void window.duo?.startLearnKvmButton?.();
                        }
                      }}
                    >
                      <Plus size={14} />
                      <span>{learningButton ? 'Đang chờ nhấn nút... (Hủy)' : 'Thêm / Học nút ngoại vi'}</span>
                    </button>
                  </div>

                  {learnStatusText && (
                    <div
                      style={{
                        padding: '8px 12px',
                        borderRadius: 10,
                        background: learningButton ? 'rgba(217, 93, 36, 0.14)' : 'var(--bg-surface)',
                        border: '1px solid #D95D24',
                        color: 'var(--ink-primary)',
                        fontSize: 11.5,
                        fontWeight: 600,
                      }}
                    >
                      {learnStatusText}
                    </div>
                  )}

                  <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                    {kvmMouseSettings.bindings.map((b) => (
                      <div
                        key={b.buttonId}
                        style={{
                          display: 'flex',
                          alignItems: 'center',
                          justifyContent: 'space-between',
                          gap: 10,
                          padding: '9px 12px',
                          borderRadius: 12,
                          background: 'var(--bg-surface)',
                          border: '1px solid var(--border-hairline)',
                          flexWrap: 'wrap',
                        }}
                      >
                        <div style={{ display: 'flex', flexDirection: 'column', gap: 2, minWidth: 180, flex: 1 }}>
                          <span style={{ fontSize: 12.5, fontWeight: 700, color: 'var(--ink-primary)' }}>{b.label}</span>
                          <span style={{ fontSize: 10, fontFamily: 'var(--font-mono)', color: 'var(--ink-muted)' }}>{b.buttonId}</span>
                        </div>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                          <select
                            value={b.action}
                            onChange={(e) => {
                              const nextAction = e.target.value as KvmButtonAction;
                              const updated = kvmMouseSettings.bindings.map((item) =>
                                item.buttonId === b.buttonId ? { ...item, action: nextAction } : item
                              );
                              onChangeKvmMouseSettings?.({ ...kvmMouseSettings, bindings: updated });
                            }}
                            style={{
                              height: 32,
                              padding: '0 10px',
                              borderRadius: 10,
                              border: '1px solid var(--border-hairline)',
                              background: 'var(--bg-canvas)',
                              color: 'var(--ink-primary)',
                              fontSize: 12,
                              fontWeight: 600,
                              minWidth: 210,
                              cursor: 'pointer',
                            }}
                          >
                            {KVM_ACTION_OPTIONS.map((opt) => (
                              <option key={opt.value} value={opt.value}>
                                {opt.label}
                              </option>
                            ))}
                          </select>
                          {!b.builtin && (
                            <button
                              type="button"
                              className="btn-pill btn-light"
                              style={{ width: 32, height: 32, padding: 0, justifyContent: 'center' }}
                              title="Xóa nút đã gán"
                              onClick={() => {
                                const updated = kvmMouseSettings.bindings.filter((item) => item.buttonId !== b.buttonId);
                                onChangeKvmMouseSettings?.({ ...kvmMouseSettings, bindings: updated });
                              }}
                            >
                              <Trash2 size={13} color="#D95D24" />
                            </button>
                          )}
                        </div>
                      </div>
                    ))}
                  </div>
                </div>
              </div>
            </div>
          )}

          {activeTab === 'language' && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div
                style={{
                  background: '#FFFFFF',
                  border: '1px solid var(--border-hairline)',
                  borderRadius: 20,
                  padding: 18,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 8,
                }}
              >
                <div style={{ fontSize: 11, fontWeight: 700, letterSpacing: '0.09em', textTransform: 'uppercase', color: '#D95D24', fontFamily: 'var(--font-mono)' }}>
                  {t.languageLabel}
                </div>
                {LANG_OPTIONS.map((opt) => {
                  const selected = langPref === opt.code;
                  return (
                    <button
                      key={opt.code}
                      type="button"
                      onClick={() => onChangeLang(opt.code)}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        padding: '10px 14px',
                        borderRadius: 12,
                        border: selected ? '1.5px solid #D95D24' : '1px solid var(--border-hairline)',
                        background: selected ? '#0B0B0B' : 'var(--bg-canvas)',
                        color: selected ? '#FFFFFF' : '#0B0B0B',
                        fontSize: 13,
                        fontWeight: selected ? 700 : 500,
                        cursor: 'pointer',
                        textAlign: 'left',
                      }}
                    >
                      <span>{opt.code === 'auto' ? t.autoSystem : opt.nativeLabel}</span>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 8, fontSize: 11.5 }}>
                        <span>{opt.shortLabel}</span>
                        {selected && <Check size={14} color="#D95D24" />}
                      </span>
                    </button>
                  );
                })}
                <label
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 8,
                    paddingTop: 6,
                    fontSize: 12.5,
                    color: 'var(--ink-secondary)',
                    cursor: 'pointer',
                  }}
                >
                  <input
                    type="checkbox"
                    checked={syncLangAll}
                    onChange={(e) => onToggleSyncLangAll(e.target.checked)}
                  />
                  <span>{t.syncAllDevices}</span>
                </label>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
};
