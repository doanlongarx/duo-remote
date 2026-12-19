import React, { useState } from 'react';
import {
  Columns,
  Copy,
  Download,
  Monitor,
  MonitorSmartphone,
  MousePointer2,
  Smartphone,
  Usb,
  X,
} from 'lucide-react';
import { PeerInfo, ProjectMode, UsbAttachEvent } from '../types';

interface UsbConnectModalProps {
  modeChooserPeer: PeerInfo | null;
  usbEvent: UsbAttachEvent | null;
  onSelectMode: (mode: ProjectMode | 'kvm' | 'device_control', peer: PeerInfo) => void;
  onInstallUsbApk: (serial: string) => Promise<{ ok: boolean; error?: string }>;
  onClaimHost?: (serial?: string) => void;
  onDismiss: () => void;
}

/**
 * Automatic USB / Type-C Attach & Mode Chooser Dialog on Windows Host:
 * - If secondary device does NOT have DUO: confirms USB file push & offers instant 1-click USB install.
 * - If secondary device HAS DUO & user accepted: presents Duplicate / Extend / Second Screen Only / KVM / Device Control (Floating Split-Screen Window).
 */
export const UsbConnectModal: React.FC<UsbConnectModalProps> = ({
  modeChooserPeer,
  usbEvent,
  onSelectMode,
  onInstallUsbApk,
  onClaimHost,
  onDismiss,
}) => {
  const [installing, setInstalling] = useState(false);
  const [installMsg, setInstallMsg] = useState('');

  if (!modeChooserPeer && (!usbEvent || usbEvent.status === 'connected')) return null;

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 1300,
        background: 'rgba(11, 11, 11, 0.56)',
        backdropFilter: 'blur(6px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 20,
      }}
      onClick={onDismiss}
    >
      <div
        style={{
          width: 'min(540px, 100%)',
          background: '#FFFFFF',
          borderRadius: 24,
          border: '1px solid #E2DDD4',
          boxShadow: '0 26px 70px rgba(0,0,0,0.28)',
          padding: 22,
          display: 'flex',
          flexDirection: 'column',
          gap: 14,
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12 }}>
          <div>
            <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 11, fontWeight: 800, letterSpacing: '0.09em', color: '#D95D24', textTransform: 'uppercase' }}>
              <Usb size={13} />
              <span>{modeChooserPeer ? 'USB / TYPE-C ĐÃ ĐỒNG Ý KẾT NỐI' : 'PHÁT HIỆN THIẾT BỊ USB / TYPE-C'}</span>
            </div>
            <h3 style={{ margin: '4px 0 0', fontSize: 18, fontWeight: 800, color: '#0B0B0B' }}>
              {modeChooserPeer
                ? `Chọn chế độ cho ${modeChooserPeer.deviceName}`
                : `${usbEvent?.model || 'Thiết bị mới'} qua cáp USB / Type-C`}
            </h3>
          </div>
          <button
            type="button"
            onClick={onDismiss}
            style={{
              width: 30,
              height: 30,
              borderRadius: '50%',
              border: '1px solid #E2DDD4',
              background: '#F6F4F0',
              color: '#0B0B0B',
              display: 'inline-flex',
              alignItems: 'center',
              justifyContent: 'center',
              cursor: 'pointer',
              flexShrink: 0,
            }}
          >
            <X size={15} />
          </button>
        </div>

        {modeChooserPeer ? (
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 10 }}>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 48, justifyContent: 'flex-start', padding: '0 14px', borderRadius: 14, gap: 10 }}
              onClick={() => onSelectMode('duplicate', modeChooserPeer)}
            >
              <Copy size={16} color="#0B0B0B" />
              <div style={{ textAlign: 'left' }}>
                <div style={{ fontSize: 12.5, fontWeight: 700 }}>Nhân đôi (Duplicate)</div>
                <div style={{ fontSize: 10, color: '#6E6B64' }}>Hiển thị giống màn hình chính</div>
              </div>
            </button>

            <button
              type="button"
              className="btn-pill btn-accent"
              style={{ height: 48, justifyContent: 'flex-start', padding: '0 14px', borderRadius: 14, gap: 10 }}
              onClick={() => onSelectMode('extend', modeChooserPeer)}
            >
              <Columns size={16} />
              <div style={{ textAlign: 'left' }}>
                <div style={{ fontSize: 12.5, fontWeight: 700 }}>Mở rộng (Extend)</div>
                <div style={{ fontSize: 10, opacity: 0.9 }}>Màn hình làm việc thứ #{modeChooserPeer.displaySlot}</div>
              </div>
            </button>

            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 48, justifyContent: 'flex-start', padding: '0 14px', borderRadius: 14, gap: 10 }}
              onClick={() => onSelectMode('second_only', modeChooserPeer)}
            >
              <Monitor size={16} color="#0B0B0B" />
              <div style={{ textAlign: 'left' }}>
                <div style={{ fontSize: 12.5, fontWeight: 700 }}>Chỉ màn hình phụ</div>
                <div style={{ fontSize: 10, color: '#6E6B64' }}>Second screen Only</div>
              </div>
            </button>

            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 48, justifyContent: 'flex-start', padding: '0 14px', borderRadius: 14, gap: 10 }}
              onClick={() => onSelectMode('kvm', modeChooserPeer)}
            >
              <MousePointer2 size={16} color="#D95D24" />
              <div style={{ textAlign: 'left' }}>
                <div style={{ fontSize: 12.5, fontWeight: 700 }}>Chuột chung (KVM)</div>
                <div style={{ fontSize: 10, color: '#6E6B64' }}>Di chuột & phím sang máy phụ</div>
              </div>
            </button>

            <button
              type="button"
              className="btn-pill btn-dark"
              style={{ gridColumn: '1 / -1', height: 54, justifyContent: 'flex-start', padding: '0 16px', borderRadius: 16, gap: 12 }}
              onClick={() => onSelectMode('device_control', modeChooserPeer)}
            >
              <MonitorSmartphone size={18} color="#D95D24" />
              <div style={{ textAlign: 'left' }}>
                <div style={{ fontSize: 13.5, fontWeight: 800 }}>Điều khiển thiết bị (Cửa sổ nổi co kéo · Chia màn hình · Fullscreen)</div>
                <div style={{ fontSize: 10.5, color: '#CCCCCC' }}>Mở cửa sổ riêng điều khiển {modeChooserPeer.deviceName} ngay trên màn hình Host</div>
              </div>
            </button>
          </div>
        ) : usbEvent?.status === 'needs_install' ? (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ padding: 14, borderRadius: 14, background: '#FFF5EF', border: '1px solid rgba(217,93,36,0.4)', fontSize: 13, color: '#0B0B0B', lineHeight: 1.5 }}>
              {usbEvent.message}
              {usbEvent.pushedFile && (
                <div style={{ marginTop: 6, fontSize: 11, fontFamily: 'var(--font-mono)', color: '#D95D24' }}>
                  File đã đẩy qua USB: {usbEvent.pushedFile}
                </div>
              )}
            </div>
            {installMsg && <div style={{ fontSize: 12, fontWeight: 600, color: '#D95D24' }}>{installMsg}</div>}
            <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end' }}>
              <button
                type="button"
                className="btn-pill btn-accent"
                style={{ height: 38, padding: '0 16px', fontSize: 12.5 }}
                disabled={installing}
                onClick={async () => {
                  setInstalling(true);
                  setInstallMsg('Đang cài đặt APK qua USB...');
                  const res = await onInstallUsbApk(usbEvent.serial);
                  setInstalling(false);
                  setInstallMsg(res.ok ? 'Đã cài xong DUO và đang mở ứng dụng trên thiết bị!' : `Lỗi: ${res.error || 'Chưa cấp quyền USB'}`);
                }}
              >
                <Download size={14} />
                <span>{installing ? 'Đang cài qua USB...' : 'Cài đặt ngay qua USB'}</span>
              </button>
              <button type="button" className="btn-pill btn-light" style={{ height: 38, padding: '0 14px', fontSize: 12 }} onClick={onDismiss}>
                Để người dùng tự bấm trên máy phụ
              </button>
            </div>
          </div>
        ) : (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 12, padding: 14, borderRadius: 14, background: 'var(--bg-subtle)', border: '1px solid var(--border-hairline)' }}>
              <Smartphone size={20} color="#D95D24" />
              <div style={{ fontSize: 13, color: 'var(--ink-primary)', lineHeight: 1.45 }}>
                {usbEvent?.message}
                <div style={{ fontSize: 11, color: 'var(--ink-secondary)', marginTop: 4 }}>
                  Thiết bị nào nhấn <strong>&quot;Tôi là Host&quot;</strong> sẽ giữ vai trò Host điều khiển & hiển thị lên thiết bị còn lại.
                </div>
              </div>
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ height: 42, justifyContent: 'center', fontSize: 13, fontWeight: 700 }}
                onClick={onDismiss}
              >
                Từ chối
              </button>
              <button
                type="button"
                className="btn-pill btn-accent"
                style={{ height: 42, justifyContent: 'center', fontSize: 13, fontWeight: 700 }}
                onClick={() => onClaimHost?.(usbEvent?.serial)}
              >
                Tôi là Host
              </button>
            </div>
          </div>
        )}
      </div>
    </div>
  );
};
