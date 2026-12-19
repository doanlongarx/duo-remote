import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  LayoutGrid,
  Maximize2,
  Minimize2,
  Pin,
  PinOff,
  Plus,
  X,
} from 'lucide-react';
import { getStrings, loadSavedLangPref, resolveEffectiveLang } from '../i18n';
import { PeerInfo } from '../types';
import { computeOptimalMultiGrid } from '../utils/androidInput';
import { AndroidScreenCell } from './AndroidScreenCell';

const HUB_WS = 'ws://127.0.0.1:19840';

/**
 * Resizable, draggable, always-on-top-toggleable & fullscreen-capable Floating Device Control Window
 * with native Split-Screen support for controlling 1..N Android/secondary screens alongside desktop apps.
 */
export const FloatingControlWindow: React.FC = () => {
  const langPref = loadSavedLangPref();
  const effectiveLang = resolveEffectiveLang(langPref, navigator.language || 'vi');
  const t = getStrings(effectiveLang);

  const initialPeers = useMemo(() => {
    const hash = window.location.hash || '';
    const qIdx = hash.indexOf('?');
    if (qIdx < 0) return [];
    const params = new URLSearchParams(hash.slice(qIdx));
    const raw = params.get('peers') || '';
    return raw.split(',').map((s) => s.trim()).filter(Boolean);
  }, []);

  const [peers, setPeers] = useState<PeerInfo[]>([]);
  const [selectedIds, setSelectedIds] = useState<string[]>(initialPeers);
  const [lockedScreens, setLockedScreens] = useState<Record<string, boolean>>({});
  const [liveDims, setLiveDims] = useState<Record<string, { w: number; h: number }>>({});
  const [pinned, setPinned] = useState(true);
  const [fullscreen, setFullscreen] = useState(false);
  const [showSplitMenu, setShowSplitMenu] = useState(false);
  const [stageSize, setStageSize] = useState({ w: 460, h: 760 });
  const stageRef = useRef<HTMLDivElement | null>(null);
  const controlWsRef = useRef<WebSocket | null>(null);

  const sendControl = useCallback((msg: Record<string, unknown>) => {
    const ws = controlWsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(msg));
    }
  }, []);

  useEffect(() => {
    const el = stageRef.current;
    if (!el) return;
    const ro = new ResizeObserver((entries) => {
      for (const e of entries) {
        if (e.contentRect.width > 40 && e.contentRect.height > 40) {
          setStageSize({ w: Math.round(e.contentRect.width), h: Math.round(e.contentRect.height) });
        }
      }
    });
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  useEffect(() => {
    let alive = true;
    const connect = () => {
      if (!alive) return;
      const ws = new WebSocket(`${HUB_WS}/ws/control?role=local`);
      controlWsRef.current = ws;
      ws.onmessage = (ev) => {
        try {
          const msg = JSON.parse(String(ev.data)) as Record<string, unknown>;
          if (msg.type === 'hub_snapshot' || msg.type === 'peers_state' || msg.type === 'peer_state') {
            const list = Array.isArray(msg.peers) ? (msg.peers as PeerInfo[]) : [];
            setPeers(list);
            setSelectedIds((prev) => {
              const aliveIds = new Set(list.map((p) => p.peerId));
              const kept = prev.filter((id) => aliveIds.has(id));
              if (kept.length > 0) return kept;
              const firstAnd = list.find((p) => p.os === 'android') || list[0];
              return firstAnd ? [firstAnd.peerId] : [];
            });
          }
        } catch {
          // ignore
        }
      };
      ws.onclose = () => {
        if (alive) setTimeout(connect, 1000);
      };
    };
    connect();
    return () => {
      alive = false;
      try {
        controlWsRef.current?.close();
      } catch {
        // ignore
      }
    };
  }, []);

  // Automatically request Android stream on newly selected peers so screens render immediately!
  const startedRef = useRef<Set<string>>(new Set());
  useEffect(() => {
    for (const pid of selectedIds) {
      if (startedRef.current.has(pid)) continue;
      const peerObj = peers.find((p) => p.peerId === pid);
      if (!peerObj) continue;
      startedRef.current.add(pid);
      sendControl({
        type: 'stream_start',
        targetPeerId: pid,
        direction: 'android_to_win',
        mode: 'auto',
        width: peerObj.screenWidth || 1080,
        height: peerObj.screenHeight || 1920,
        fps: 60,
        bitrateMbps: 16,
        includeAudio: false,
        viewerWidth: window.innerWidth,
        viewerHeight: window.innerHeight,
      });
    }
  }, [selectedIds, peers, sendControl]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'F11') {
        e.preventDefault();
        void window.duo?.toggleFloatingFullscreen?.().then((r) => {
          if (r) setFullscreen(r.fullscreen);
        });
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const activePeers = useMemo(
    () =>
      selectedIds
        .map((id) => peers.find((p) => p.peerId === id))
        .filter((p): p is PeerInfo => Boolean(p)),
    [selectedIds, peers]
  );

  const grid = useMemo(
    () =>
      computeOptimalMultiGrid(
        stageSize.w,
        stageSize.h,
        activePeers.map((p) => {
          const w = liveDims[p.peerId]?.w || p.screenWidth || 1080;
          const h = liveDims[p.peerId]?.h || p.screenHeight || 1920;
          return w / Math.max(1, h);
        })
      ),
    [activePeers, liveDims, stageSize]
  );

  const togglePeerInSplit = (pid: string) => {
    setSelectedIds((prev) =>
      prev.includes(pid) ? (prev.length > 1 ? prev.filter((x) => x !== pid) : prev) : [...prev, pid]
    );
  };

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        background: '#0D0D0D',
        color: '#FFFFFF',
        display: 'flex',
        flexDirection: 'column',
        border: fullscreen ? 'none' : '1px solid rgba(255,255,255,0.16)',
        borderRadius: fullscreen ? 0 : 12,
        overflow: 'hidden',
      }}
    >
      {/* Draggable Floating Header */}
      <div
        style={{
          height: 38,
          padding: '0 10px',
          background: '#161616',
          borderBottom: '1px solid rgba(255,255,255,0.12)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 8,
          WebkitAppRegion: 'drag',
          flexShrink: 0,
        } as React.CSSProperties}
        onDoubleClick={() =>
          void window.duo?.toggleFloatingFullscreen?.().then((r) => {
            if (r) setFullscreen(r.fullscreen);
          })
        }
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0 }}>
          <span style={{ width: 8, height: 8, borderRadius: '50%', background: '#D95D24', flexShrink: 0 }} />
          <span style={{ fontSize: 12, fontWeight: 700, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
            {activePeers.length > 0
              ? `Điều khiển (${activePeers.length}): ${activePeers.map((p) => p.deviceName).join(' · ')}`
              : 'Cửa sổ điều khiển thiết bị'}
          </span>
        </div>

        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 5,
            WebkitAppRegion: 'no-drag',
          } as React.CSSProperties}
        >
          <button
            type="button"
            onClick={() => setShowSplitMenu((v) => !v)}
            title="Chia màn hình · Thêm/bớt thiết bị"
            style={{
              height: 26,
              padding: '0 9px',
              borderRadius: 99,
              border: '1px solid rgba(255,255,255,0.16)',
              background: showSplitMenu ? '#D95D24' : 'rgba(255,255,255,0.08)',
              color: '#FFFFFF',
              fontSize: 11,
              fontWeight: 600,
              display: 'inline-flex',
              alignItems: 'center',
              gap: 4,
              cursor: 'pointer',
            }}
          >
            <LayoutGrid size={12} />
            <span>Chia màn hình ({activePeers.length})</span>
          </button>

          <button
            type="button"
            onClick={() => {
              const next = !pinned;
              setPinned(next);
              void window.duo?.setFloatingAlwaysOnTop?.(next);
            }}
            title={pinned ? 'Bỏ ghim trên cùng' : 'Ghim cửa sổ nổi trên cùng'}
            style={{
              width: 26,
              height: 26,
              borderRadius: '50%',
              border: '1px solid rgba(255,255,255,0.16)',
              background: pinned ? 'rgba(217,93,36,0.22)' : 'rgba(255,255,255,0.08)',
              color: pinned ? '#FF8B57' : '#CCCCCC',
              display: 'inline-flex',
              alignItems: 'center',
              justifyContent: 'center',
              cursor: 'pointer',
            }}
          >
            {pinned ? <Pin size={12} /> : <PinOff size={12} />}
          </button>

          <button
            type="button"
            onClick={() =>
              void window.duo?.toggleFloatingFullscreen?.().then((r) => {
                if (r) setFullscreen(r.fullscreen);
              })
            }
            title={fullscreen ? 'Thu nhỏ cửa sổ' : 'Mở rộng Toàn màn hình (F11)'}
            style={{
              width: 26,
              height: 26,
              borderRadius: '50%',
              border: '1px solid rgba(255,255,255,0.16)',
              background: 'rgba(255,255,255,0.08)',
              color: '#FFFFFF',
              display: 'inline-flex',
              alignItems: 'center',
              justifyContent: 'center',
              cursor: 'pointer',
            }}
          >
            {fullscreen ? <Minimize2 size={12} /> : <Maximize2 size={12} />}
          </button>

          <button
            type="button"
            onClick={() => void window.duo?.closeFloatingControlWindow?.()}
            title="Đóng cửa sổ điều khiển"
            style={{
              width: 26,
              height: 26,
              borderRadius: '50%',
              border: '1px solid rgba(255,255,255,0.16)',
              background: 'rgba(255,59,48,0.24)',
              color: '#FFFFFF',
              display: 'inline-flex',
              alignItems: 'center',
              justifyContent: 'center',
              cursor: 'pointer',
            }}
          >
            <X size={12} />
          </button>
        </div>
      </div>

      {/* Split-Screen Peer Picker Strip */}
      {showSplitMenu && (
        <div
          style={{
            padding: '8px 10px',
            background: '#1E1E1E',
            borderBottom: '1px solid rgba(255,255,255,0.12)',
            display: 'flex',
            flexWrap: 'wrap',
            gap: 6,
            alignItems: 'center',
          }}
        >
          <span style={{ fontSize: 11, color: '#AAA', fontWeight: 600 }}>Chọn các thiết bị chia ô:</span>
          {peers.filter((p) => p.os === 'android').map((p) => {
            const on = selectedIds.includes(p.peerId);
            return (
              <button
                key={p.peerId}
                type="button"
                onClick={() => togglePeerInSplit(p.peerId)}
                style={{
                  height: 25,
                  padding: '0 10px',
                  borderRadius: 99,
                  border: on ? '1px solid #D95D24' : '1px solid rgba(255,255,255,0.18)',
                  background: on ? '#D95D24' : 'rgba(255,255,255,0.06)',
                  color: '#FFFFFF',
                  fontSize: 11,
                  fontWeight: 600,
                  display: 'inline-flex',
                  alignItems: 'center',
                  gap: 4,
                  cursor: 'pointer',
                }}
              >
                <Plus size={11} style={{ transform: on ? 'rotate(45deg)' : 'none' }} />
                <span>#{p.displaySlot} {p.deviceName}</span>
              </button>
            );
          })}
        </div>
      )}

      {/* Multi-Screen / Single Resizable Canvas Grid */}
      <div
        ref={stageRef}
        style={{
          flex: 1,
          minHeight: 0,
          display: 'grid',
          gridTemplateColumns: `repeat(${grid.cols}, minmax(0, 1fr))`,
          gridTemplateRows: `repeat(${grid.rows}, minmax(0, 1fr))`,
          gap: activePeers.length > 1 ? 6 : 0,
          padding: activePeers.length > 1 ? 6 : 0,
          background: '#080808',
        }}
      >
        {activePeers.length === 0 ? (
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', color: '#9E9B94', fontSize: 13 }}>
            Đang chờ kết nối màn hình thiết bị...
          </div>
        ) : (
          activePeers.map((p) => (
            <AndroidScreenCell
              key={p.peerId}
              peer={p}
              displayIndex={p.displaySlot}
              customName={p.deviceName}
              locked={Boolean(lockedScreens[p.peerId])}
              showBatteryOverlay={true}
              t={t}
              onToggleLock={(id) => setLockedScreens((prev) => ({ ...prev, [id]: !prev[id] }))}
              onCloseScreen={(id) => {
                if (selectedIds.length <= 1) {
                  void window.duo?.closeFloatingControlWindow?.();
                } else {
                  setSelectedIds((prev) => prev.filter((x) => x !== id));
                }
              }}
              onRotateScreen={(id) => {
                sendControl({ type: 'rotate_screen', targetPeerId: id, rotation: 'next' });
              }}
              onSendControl={sendControl}
              onVideoDimensions={(id, w, h) =>
                setLiveDims((prev) => ({ ...prev, [id]: { w, h } }))
              }
            />
          ))
        )}
      </div>
    </div>
  );
};
