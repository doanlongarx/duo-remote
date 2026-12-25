import React, { useEffect, useRef, useState } from 'react';
import { Check, LayoutGrid, Maximize2, Monitor, Smartphone, X } from 'lucide-react';
import { DisplayNode, PeerInfo } from '../types';

interface AndroidScreenPickerModalProps {
  open: boolean;
  peers: PeerInfo[];
  displayNodes: DisplayNode[];
  activePeerId?: string | null;
  onConfirm: (selectedPeerIds: string[]) => void;
  onCancel: () => void;
}

/**
 * Screen selector modal displayed when choosing "Điều khiển Android":
 * lets the user control a single Android screen or multiple Android screens
 * simultaneously in an auto-arranged fullscreen grid on the host display.
 */
export const AndroidScreenPickerModal: React.FC<AndroidScreenPickerModalProps> = ({
  open,
  peers,
  displayNodes,
  activePeerId,
  onConfirm,
  onCancel,
}) => {
  const androidPeers = peers.filter((p) => p.os === 'android');
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const wasOpenRef = useRef(false);

  // Initialize selection ONLY when the modal transitions closed -> open; while open, preserve the user's
  // picks and only prune peers that actually disconnected (never jump selection on telemetry updates!).
  useEffect(() => {
    if (!open) {
      wasOpenRef.current = false;
      return;
    }
    const onlineIds = new Set(androidPeers.map((p) => p.peerId));
    if (!wasOpenRef.current) {
      wasOpenRef.current = true;
      if (androidPeers.length === 0) {
        setSelectedIds([]);
        return;
      }
      const defaultId =
        activePeerId && onlineIds.has(activePeerId)
          ? activePeerId
          : androidPeers[0].peerId;
      setSelectedIds([defaultId]);
    } else {
      setSelectedIds((prev) => {
        const kept = prev.filter((id) => onlineIds.has(id));
        if (kept.length > 0) return kept.length === prev.length ? prev : kept;
        return androidPeers.length > 0 ? [androidPeers[0].peerId] : [];
      });
    }
  }, [open, activePeerId, peers]);

  if (!open) return null;

  const isMulti = selectedIds.length > 1;
  const togglePeer = (peerId: string) => {
    setSelectedIds((prev) =>
      prev.includes(peerId) ? prev.filter((id) => id !== peerId) : [...prev, peerId]
    );
  };

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 1200,
        background: 'rgba(11, 11, 11, 0.56)',
        backdropFilter: 'blur(6px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 20,
      }}
      onClick={onCancel}
    >
      <div
        style={{
          width: 'min(560px, 100%)',
          background: '#FFFFFF',
          borderRadius: 22,
          border: '1px solid #E2DDD4',
          boxShadow: '0 24px 64px rgba(0,0,0,0.28)',
          padding: 22,
          display: 'flex',
          flexDirection: 'column',
          gap: 16,
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12 }}>
          <div>
            <div style={{ fontSize: 11, fontWeight: 700, letterSpacing: '0.08em', color: '#D95D24', textTransform: 'uppercase' }}>
              ĐIỀU KHIỂN ANDROID
            </div>
            <h3 style={{ margin: '4px 0 0', fontSize: 19, fontWeight: 800, color: '#0B0B0B' }}>
              Chọn 1 màn hình hoặc đa màn hình
            </h3>
            <p style={{ margin: '4px 0 0', fontSize: 12.5, color: '#6E6B64', lineHeight: 1.45 }}>
              Khi chọn nhiều thiết bị, DUO tự chia ô ngang hoặc dọc tối ưu vừa khít màn hình chính và tự bật toàn màn hình.
            </p>
          </div>
          <button
            type="button"
            onClick={onCancel}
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

        {/* Mode quick presets: 1 Screen vs Multi-Screen All */}
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          <button
            type="button"
            className={`btn-pill ${!isMulti && selectedIds.length === 1 ? 'btn-dark' : 'btn-light'}`}
            style={{ height: 32, padding: '0 13px', fontSize: 11.5 }}
            onClick={() => {
              if (androidPeers.length > 0) setSelectedIds([androidPeers[0].peerId]);
            }}
          >
            <Monitor size={13} />
            <span>1 màn hình</span>
          </button>
          {androidPeers.length > 1 && (
            <button
              type="button"
              className={`btn-pill ${isMulti ? 'btn-accent' : 'btn-light'}`}
              style={{ height: 32, padding: '0 13px', fontSize: 11.5 }}
              onClick={() => setSelectedIds(androidPeers.map((p) => p.peerId))}
            >
              <LayoutGrid size={13} />
              <span>Đa màn hình ({androidPeers.length} máy)</span>
            </button>
          )}
        </div>

        {/* Device selection cards */}
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8, maxHeight: 280, overflowY: 'auto' }}>
          {androidPeers.length === 0 ? (
            <div style={{ padding: 20, textAlign: 'center', color: '#78746C', fontSize: 13 }}>
              Chưa có thiết bị Android nào đang kết nối. Hãy kết nối thiết bị ở mục Kết nối.
            </div>
          ) : (
            androidPeers.map((p) => {
              const node = displayNodes.find((n) => n.deviceId === p.peerId);
              const alias = node?.customName || p.deviceName;
              const slot = node?.displayIndex || p.displaySlot;
              const checked = selectedIds.includes(p.peerId);
              const isPortrait = p.screenHeight > p.screenWidth;
              return (
                <button
                  key={p.peerId}
                  type="button"
                  onClick={() => togglePeer(p.peerId)}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    gap: 12,
                    padding: '11px 13px',
                    borderRadius: 14,
                    border: checked ? '1.8px solid #D95D24' : '1px solid #E4E0D8',
                    background: checked ? '#FFF6F1' : '#FAF8F5',
                    cursor: 'pointer',
                    textAlign: 'left',
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
                    <div
                      style={{
                        width: 30,
                        height: 30,
                        borderRadius: '50%',
                        background: checked ? '#D95D24' : '#0B0B0B',
                        color: '#FFFFFF',
                        display: 'inline-flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        fontWeight: 800,
                        fontSize: 12,
                        flexShrink: 0,
                      }}
                    >
                      {slot}
                    </div>
                    <div style={{ minWidth: 0 }}>
                      <div style={{ fontSize: 13.5, fontWeight: 700, color: '#0B0B0B', display: 'flex', alignItems: 'center', gap: 6 }}>
                        <Smartphone size={13} color={checked ? '#D95D24' : '#55524B'} />
                        <span>{alias}</span>
                      </div>
                      <div style={{ fontSize: 11, color: '#6E6B64', fontFamily: 'var(--font-mono)', marginTop: 2 }}>
                        {p.screenWidth}×{p.screenHeight} ({isPortrait ? 'Dọc' : 'Ngang'}) · {p.remoteIp}
                        {p.rttMs > 0 ? ` · ${p.rttMs}ms` : ''}
                      </div>
                    </div>
                  </div>
                  <div
                    style={{
                      width: 22,
                      height: 22,
                      borderRadius: 7,
                      border: checked ? 'none' : '1.5px solid #CFC9BE',
                      background: checked ? '#D95D24' : '#FFFFFF',
                      color: '#FFFFFF',
                      display: 'inline-flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      flexShrink: 0,
                    }}
                  >
                    {checked && <Check size={14} strokeWidth={3} />}
                  </div>
                </button>
              );
            })
          )}
        </div>

        {/* OK / Cancel Footer */}
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
          <div style={{ fontSize: 11.5, color: '#6E6B64' }}>
            Đã chọn: <strong style={{ color: '#0B0B0B' }}>{selectedIds.length}</strong> màn hình
          </div>
          <div style={{ display: 'flex', gap: 8 }}>
            <button type="button" className="btn-pill btn-light" style={{ height: 38, padding: '0 16px' }} onClick={onCancel}>
              Hủy
            </button>
            <button
              type="button"
              className="btn-pill btn-accent"
              style={{ height: 38, padding: '0 20px', fontWeight: 700 }}
              disabled={selectedIds.length === 0}
              onClick={() => onConfirm(selectedIds)}
            >
              <Maximize2 size={13} />
              <span>OK ({selectedIds.length}) · Toàn màn hình</span>
            </button>
          </div>
        </div>
      </div>
    </div>
  );
};
