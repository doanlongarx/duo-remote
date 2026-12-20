import React, { useState } from 'react';
import { QrCode, ShieldCheck, X } from 'lucide-react';
import { BondingPairPrompt, BondingPairQrSnapshot } from '../types';

interface BondingPairModalProps {
  prompt: BondingPairPrompt | null;
  qr: BondingPairQrSnapshot | null;
  onResolve: (requestId: string, approved: boolean) => void;
  onGenerateQr: () => Promise<void>;
  onCloseQr: () => void;
}

/**
 * 1-Tap Host Consent Dialog ("Cho phép ghép mạng") + Fallback QR for Adaptive Bonding Pairing Secret.
 */
export const BondingPairModal: React.FC<BondingPairModalProps> = ({
  prompt,
  qr,
  onResolve,
  onGenerateQr,
  onCloseQr,
}) => {
  const [busyQr, setBusyQr] = useState(false);

  if (!prompt && !qr) return null;

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 10020,
        background: 'rgba(11, 11, 11, 0.52)',
        backdropFilter: 'blur(6px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 20,
      }}
    >
      <div
        style={{
          width: 440,
          maxWidth: '100%',
          background: 'var(--bg-surface)',
          color: 'var(--ink-primary)',
          border: '1.5px solid var(--accent)',
          borderRadius: 22,
          padding: 22,
          boxShadow: '0 24px 70px rgba(0,0,0,0.28)',
          display: 'flex',
          flexDirection: 'column',
          gap: 14,
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, color: 'var(--accent)', fontWeight: 700, fontSize: 12, fontFamily: 'var(--font-mono)' }}>
            <ShieldCheck size={16} />
            <span>DUO ADAPTIVE BONDING · GHÉP MẠNG</span>
          </div>
          <button
            type="button"
            className="win-btn"
            onClick={() => {
              if (prompt) onResolve(prompt.requestId, false);
              onCloseQr();
            }}
            title="Đóng"
          >
            <X size={14} />
          </button>
        </div>

        {prompt && (
          <>
            <div style={{ fontSize: 16, fontWeight: 700, lineHeight: 1.35 }}>
              Cho phép thiết bị <strong>{prompt.deviceName}</strong> ghép mạng với máy này?
            </div>
            <div style={{ fontSize: 12.5, color: 'var(--ink-secondary)', lineHeight: 1.5 }}>
              Địa chỉ: <code>{prompt.remoteIp}</code> ({prompt.os.toUpperCase()}) · Khóa phiên HKDF + ChaCha20-Poly1305 sẽ được cấp riêng sau khi bạn xác nhận 1 lần.
            </div>
            <div style={{ display: 'flex', gap: 10, marginTop: 4 }}>
              <button
                type="button"
                className="btn-pill btn-accent"
                style={{ flex: 1, height: 40, fontWeight: 700 }}
                onClick={() => onResolve(prompt.requestId, true)}
              >
                Cho phép ghép mạng
              </button>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ height: 40, padding: '0 16px' }}
                onClick={() => onResolve(prompt.requestId, false)}
              >
                Từ chối
              </button>
            </div>
          </>
        )}

        <div style={{ borderTop: '1px solid var(--border-hairline)', paddingTop: 12, display: 'flex', flexDirection: 'column', gap: 10 }}>
          {!qr ? (
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ alignSelf: 'flex-start', height: 32, fontSize: 12 }}
              disabled={busyQr}
              onClick={async () => {
                setBusyQr(true);
                try {
                  await onGenerateQr();
                } finally {
                  setBusyQr(false);
                }
              }}
            >
              <QrCode size={14} />
              <span>{busyQr ? 'Đang tạo mã QR...' : 'Hiện mã QR dự phòng (hiệu lực 3 phút)'}</span>
            </button>
          ) : (
            <div style={{ display: 'flex', alignItems: 'center', gap: 14 }}>
              {qr.qrDataUrl && (
                <img
                  src={qr.qrDataUrl}
                  alt="DUO Bonding Pair QR"
                  style={{ width: 128, height: 128, borderRadius: 12, background: '#FFFFFF', padding: 6 }}
                />
              )}
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6, fontSize: 12, color: 'var(--ink-secondary)' }}>
                <div style={{ fontWeight: 700, color: 'var(--ink-primary)' }}>Mã QR ghép mạng dự phòng (dùng 1 lần)</div>
                <div>Host: <code>{qr.hostIp}:{qr.bondingPort}</code></div>
                <div style={{ fontSize: 11, color: 'var(--ink-muted)' }}>
                  Quét mã trên Android DUO để nhận khóa pairingSecret và tự kết nối tunnel mã hóa về Host.
                </div>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
};
