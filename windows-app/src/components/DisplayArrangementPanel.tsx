import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Check,
  Eye,
  Laptop,
  Layers,
  Loader2,
  Monitor,
  Pencil,
  Power,
  RotateCcw,
  Smartphone,
  X,
} from 'lucide-react';
import { DisplayNode, PowerAction, ProjectMode } from '../types';
import { PowerControlModal } from './PowerControlModal';
import {
  normalizeDisplayLayout,
  snapDisplayPosition,
  validateDisplayLayout,
} from '../utils/displayLayoutMath';

interface DisplayArrangementPanelProps {
  nodes: DisplayNode[];
  selectedDeviceId: string;
  onSelectDevice: (deviceId: string) => void;
  onApplyLayout: (nodes: DisplayNode[]) => Promise<void>;
  onRenameAlias: (deviceId: string, customName: string) => Promise<void>;
  onIdentify: () => Promise<void>;
  onSetDeviceMode: (deviceId: string, mode: ProjectMode) => Promise<void>;
  onSetDeviceMinFps?: (deviceId: string, minFps: number) => Promise<void>;
  onExtendAll?: () => Promise<void>;
  onKvmAll?: () => Promise<void>;
  onSendPowerCommand?: (opts: {
    targetPeerId: string;
    action: PowerAction;
    delaySec?: number;
  }) => Promise<{ ok: boolean; message: string; scheduledFor?: number }>;
  kvmFocusedDeviceId?: string;
  loadingDevices?: Record<string, string>;
  onClose?: () => void;
}

export const DisplayArrangementPanel: React.FC<DisplayArrangementPanelProps> = ({
  nodes,
  selectedDeviceId,
  onSelectDevice,
  onApplyLayout,
  onRenameAlias,
  onIdentify,
  onSetDeviceMode,
  onSetDeviceMinFps,
  onExtendAll,
  onKvmAll,
  onSendPowerCommand,
  kvmFocusedDeviceId,
  loadingDevices,
  onClose,
}) => {
  const [powerModalNode, setPowerModalNode] = useState<DisplayNode | null>(null);
  const [draft, setDraft] = useState<DisplayNode[]>(() => normalizeDisplayLayout(nodes));
  const [dirty, setDirty] = useState(false);
  const [applying, setApplying] = useState(false);
  const [identifying, setIdentifying] = useState(false);
  const [statusMsg, setStatusMsg] = useState('');
  const [editingAliasId, setEditingAliasId] = useState<string | null>(null);
  const [aliasInput, setAliasInput] = useState('');

  // Dragging state
  const canvasBoxRef = useRef<HTMLDivElement | null>(null);
  const [canvasWidth, setCanvasWidth] = useState(960);
  const dragRef = useRef<{
    deviceId: string;
    startClientX: number;
    startClientY: number;
    origX: number;
    origY: number;
    scale: number;
    offsetX: number;
    offsetY: number;
  } | null>(null);
  const [lockedTransform, setLockedTransform] = useState<{ scale: number; offsetX: number; offsetY: number } | null>(null);
  const [draggingId, setDraggingId] = useState<string | null>(null);
  const [snappedTargetId, setSnappedTargetId] = useState<string | null>(null);

  // Always sync non-position fields (mode, minFps, liveFps, stream dims, name, connected) even while dragging/dirty!
  useEffect(() => {
    if (!dirty && !dragRef.current) {
      setDraft(normalizeDisplayLayout(nodes));
    } else if (nodes.length > 0) {
      const byId = new Map(nodes.map((n) => [n.deviceId, n]));
      setDraft((prev) =>
        prev.map((d) => {
          const fresh = byId.get(d.deviceId);
          if (!fresh) return d;
          return {
            ...d,
            mode: fresh.mode,
            connected: fresh.connected,
            customName: fresh.customName,
            deviceName: fresh.deviceName,
            width: fresh.width,
            height: fresh.height,
            refreshRate: fresh.refreshRate,
            backingType: fresh.backingType,
            minFps: fresh.minFps,
            liveFps: fresh.liveFps,
            streamWidth: fresh.streamWidth,
            streamHeight: fresh.streamHeight,
          };
        })
      );
    }
  }, [nodes, dirty]);

  useEffect(() => {
    const el = canvasBoxRef.current;
    if (!el) return;
    const ro = new ResizeObserver((entries) => {
      const r = entries[0]?.contentRect;
      if (r && r.width > 120) {
        setCanvasWidth(r.width);
      }
    });
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  const getNodeStatusText = (n: DisplayNode): string => {
    if (kvmFocusedDeviceId === n.deviceId) return '● KVM FOCUS';
    if (n.isPrimary) return 'PRIMARY';
    if (n.mode === 'extend') return n.backingType === 'os_monitor' ? `EXTEND #${n.displayIndex}` : `WORKSPACE #${n.displayIndex}`;
    if (n.mode === 'kvm') return 'KVM';
    if (n.mode === 'duplicate') return 'DUPLICATE';
    if (n.mode === 'second_only') return 'MÀN PHỤ';
    return 'TẮT / CHỜ';
  };

  // Compute benchmark scale from the frame requiring the most space for its text so ALL frames
  // expand proportionally to fit all text inside the main background frame cleanly.
  const layoutMetrics = useMemo(() => {
    const list = draft.length > 0 ? draft : nodes;
    if (list.length === 0) {
      return {
        scale: 0.12,
        offsetX: 0,
        offsetY: 0,
        canvasHeight: 280,
        isVerticalArrangement: false,
        textScale: 1,
      };
    }

    let minX = Infinity;
    let minY = Infinity;
    let maxX = -Infinity;
    let maxY = -Infinity;
    let benchmarkScale = 0.08;

    for (const n of list) {
      minX = Math.min(minX, n.x);
      minY = Math.min(minY, n.y);
      maxX = Math.max(maxX, n.x + n.width);
      maxY = Math.max(maxY, n.y + n.height);

      const statusTxt = getNodeStatusText(n);
      const nameTxt = (n.customName || n.deviceName || `Display ${n.displayIndex}`).trim();
      const specsTxt = `${n.width}×${n.height} · ${n.refreshRate}Hz`;

      const topRowReqW = 72 + statusTxt.length * 6.4;
      const nameReqW = 28 + nameTxt.length * 7.2;
      const specsReqW = 24 + specsTxt.length * 6.0;
      const modeReqW = n.isPrimary ? 0 : 198;
      const reqW = Math.max(n.isPrimary ? 148 : 198, Math.ceil(Math.max(topRowReqW, nameReqW, specsReqW, modeReqW)));
      const reqH = n.isPrimary ? 122 : 162;

      const sNeedW = reqW / Math.max(320, n.width);
      const sNeedH = reqH / Math.max(240, n.height);
      benchmarkScale = Math.max(benchmarkScale, sNeedW, sNeedH);
    }

    const rawW = Math.max(320, maxX - minX);
    const rawH = Math.max(240, maxY - minY);
    const isVerticalArrangement = list.length >= 2 && rawH > rawW * 0.92;
    const edgePadPx = 32;
    const availW = Math.max(280, canvasWidth - edgePadPx * 2);
    const fitWScale = availW / rawW;
    const comfortScale =
      isVerticalArrangement || list.length >= 4
        ? benchmarkScale * 1.06
        : Math.max(benchmarkScale * 1.06, Math.min(0.19, fitWScale * 0.72));

    const targetScale = Math.min(fitWScale, comfortScale);
    const scale = lockedTransform ? lockedTransform.scale : Math.max(0.035, Math.min(0.22, targetScale));

    const contentH = rawH * scale;
    const baseCanvasH = Math.max(isVerticalArrangement ? 380 : 260, Math.ceil(contentH + edgePadPx * 2));

    const midVirtX = (minX + maxX) / 2;
    const midVirtY = (minY + maxY) / 2;
    const offsetX = lockedTransform ? lockedTransform.offsetX : canvasWidth / 2 - midVirtX * scale;
    const offsetY = lockedTransform ? lockedTransform.offsetY : baseCanvasH / 2 - midVirtY * scale;

    let liveMaxBottomPx = baseCanvasH;
    for (const n of list) {
      const bottom = n.y * scale + offsetY + n.height * scale + edgePadPx;
      if (bottom > liveMaxBottomPx) liveMaxBottomPx = Math.ceil(bottom);
    }

    const textScale = Math.max(0.76, Math.min(1, scale / Math.max(0.01, benchmarkScale)));

    return {
      scale,
      offsetX,
      offsetY,
      canvasHeight: Math.max(baseCanvasH, liveMaxBottomPx),
      isVerticalArrangement,
      textScale,
    };
  }, [draft, nodes, canvasWidth, lockedTransform, kvmFocusedDeviceId]);

  const viewTransform = layoutMetrics;

  const activeNode =
    draft.find((n) => n.deviceId === selectedDeviceId) || draft[0] || null;
  const validation = useMemo(() => validateDisplayLayout(draft), [draft]);

  const handlePointerDownCard = (ev: React.PointerEvent, node: DisplayNode) => {
    if ((ev.target as HTMLElement).closest('button,input')) return;
    ev.stopPropagation();
    onSelectDevice(node.deviceId);
    if (draft.length <= 1) return;
    (ev.currentTarget as HTMLElement).setPointerCapture(ev.pointerId);
    const snapT = { scale: viewTransform.scale, offsetX: viewTransform.offsetX, offsetY: viewTransform.offsetY };
    setLockedTransform(snapT);
    dragRef.current = {
      deviceId: node.deviceId,
      startClientX: ev.clientX,
      startClientY: ev.clientY,
      origX: node.x,
      origY: node.y,
      scale: snapT.scale,
      offsetX: snapT.offsetX,
      offsetY: snapT.offsetY,
    };
    setDraggingId(node.deviceId);
  };

  const handlePointerMoveCard = (ev: React.PointerEvent) => {
    const drag = dragRef.current;
    if (!drag) return;
    const dxVirt = (ev.clientX - drag.startClientX) / Math.max(0.01, drag.scale);
    const dyVirt = (ev.clientY - drag.startClientY) / Math.max(0.01, drag.scale);
    const rawX = drag.origX + dxVirt;
    const rawY = drag.origY + dyVirt;

    setDraft((prev) => {
      const target = prev.find((n) => n.deviceId === drag.deviceId);
      if (!target) return prev;
      const others = prev.filter((n) => n.deviceId !== drag.deviceId);
      const snapped = snapDisplayPosition(target, rawX, rawY, others, 220);
      setSnappedTargetId(snapped.snappedToDeviceId);
      return prev.map((n) =>
        n.deviceId === drag.deviceId ? { ...n, x: snapped.x, y: snapped.y } : n
      );
    });
    setDirty(true);
  };

  const handlePointerUpCard = (ev: React.PointerEvent) => {
    if (!dragRef.current) return;
    try {
      (ev.currentTarget as HTMLElement).releasePointerCapture(ev.pointerId);
    } catch {
      // ignore
    }
    dragRef.current = null;
    setLockedTransform(null);
    setDraggingId(null);
    setSnappedTargetId(null);
    // Re-normalize cleanly so Primary stays at (0,0) with zero gaps or overlaps!
    setDraft((prev) => normalizeDisplayLayout(prev));
  };

  const handleApply = async () => {
    setApplying(true);
    setStatusMsg('');
    try {
      const normalized = normalizeDisplayLayout(draft);
      setDraft(normalized);
      await onApplyLayout(normalized);
      setDirty(false);
      setStatusMsg('✓ Đã áp dụng bố cục đa màn hình & cập nhật tọa độ ảo!');
      setTimeout(() => setStatusMsg(''), 3500);
    } catch (err) {
      setStatusMsg(`Lỗi: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setApplying(false);
    }
  };

  const handleCancel = () => {
    setDraft(normalizeDisplayLayout(nodes));
    setDirty(false);
    setStatusMsg('');
  };

  const handleIdentifyClick = async () => {
    setIdentifying(true);
    try {
      await onIdentify();
      setStatusMsg('Đang hiển thị số thứ tự & tên lên từng màn hình trong 3 giây...');
      setTimeout(() => {
        setIdentifying(false);
        setStatusMsg('');
      }, 3000);
    } catch {
      setIdentifying(false);
    }
  };

  const startEditAlias = (n: DisplayNode) => {
    setEditingAliasId(n.deviceId);
    setAliasInput(n.customName || n.deviceName);
  };

  const commitAlias = async () => {
    if (!editingAliasId) return;
    const id = editingAliasId;
    const val = aliasInput.trim();
    setEditingAliasId(null);
    await onRenameAlias(id, val);
    setDraft((prev) =>
      prev.map((n) => (n.deviceId === id ? { ...n, customName: val || n.deviceName } : n))
    );
  };

  const secondaryCount = draft.filter((n) => !n.isPrimary).length;

  return (
    <div
      style={{
        flexShrink: 0,
        background: '#FFFFFF',
        border: '1px solid var(--border-hairline)',
        borderRadius: 22,
        padding: 18,
        display: 'flex',
        flexDirection: 'column',
        gap: 14,
      }}
    >
      {/* Header Row */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 }}>
        <div>
          <div className="editorial-kicker" style={{ marginBottom: 4 }}>
            <span className="tri-left" />
            <span>DISPLAY ARRANGEMENT · {draft.length} MÀN HÌNH ĐỘC LẬP</span>
            <span className="tri-right" />
          </div>
          <div style={{ fontSize: 16, fontWeight: 700, color: '#0B0B0B' }}>
            Kéo thả sắp xếp vị trí màn hình (Snap-to-Edge)
          </div>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          {secondaryCount >= 2 && onExtendAll && (
            <button
              className="btn-pill btn-accent"
              style={{ height: 32, padding: '0 12px', fontSize: 11.5, fontWeight: 700 }}
              onClick={() => void onExtendAll()}
              title="Bật mở rộng độc lập Display #2, #3, #4... cho mọi thiết bị đang kết nối"
            >
              <Layers size={13} />
              <span>Mở rộng tất cả ({secondaryCount} màn phụ)</span>
            </button>
          )}
          {secondaryCount >= 1 && onKvmAll && (
            <button
              className="btn-pill btn-dark"
              style={{ height: 32, padding: '0 12px', fontSize: 11.5, fontWeight: 700 }}
              onClick={() => void onKvmAll()}
              title="Giữ nguyên màn hình riêng từng thiết bị; dùng 1 chuột, bàn phím & D-Pad điều khiển xuyên biên giới qua lại giữa tất cả"
            >
              <Monitor size={13} />
              <span>Chuột chung KVM ({secondaryCount})</span>
            </button>
          )}
          <button
            className="btn-pill btn-light"
            style={{ height: 32, padding: '0 12px', fontSize: 11.5, fontWeight: 600 }}
            disabled={identifying}
            onClick={() => void handleIdentifyClick()}
          >
            <Eye size={13} color="var(--accent)" />
            <span>{identifying ? 'Đang hiển thị (3s)...' : 'Identify'}</span>
          </button>
          <button
            className="btn-pill btn-light"
            style={{ height: 32, padding: '0 12px', fontSize: 11.5 }}
            disabled={!dirty || applying}
            onClick={handleCancel}
          >
            <RotateCcw size={12} />
            <span>Cancel</span>
          </button>
          <button
            className="btn-pill btn-dark"
            style={{ height: 32, padding: '0 14px', fontSize: 11.5, fontWeight: 700 }}
            disabled={!dirty || applying || !validation.valid}
            onClick={() => void handleApply()}
          >
            <Check size={13} />
            <span>{applying ? 'Applying...' : 'Apply'}</span>
          </button>
          {onClose && (
            <button
              className="btn-pill btn-light"
              style={{ width: 32, height: 32, padding: 0, justifyContent: 'center' }}
              onClick={onClose}
              title="Thu gọn"
            >
              <X size={14} />
            </button>
          )}
        </div>
      </div>

      {/* Interactive Drag & Drop Canvas (Auto-expands vertically & preserves exact benchmark proportions) */}
      <div
        ref={canvasBoxRef}
        className="duo-arrangement-canvas"
        style={{
          position: 'relative',
          height: layoutMetrics.canvasHeight,
          borderRadius: 18,
          background: '#DAD8D3',
          backgroundImage: 'radial-gradient(rgba(11,11,11,0.14) 1px, transparent 1px)',
          backgroundSize: '20px 20px',
          border: '1px solid #BDBAB3',
          overflow: 'hidden',
          userSelect: 'none',
          touchAction: 'none',
          transition: draggingId ? 'none' : 'height 160ms ease',
        }}
      >
        {draft.map((node) => {
          const left = node.x * viewTransform.scale + viewTransform.offsetX;
          const top = node.y * viewTransform.scale + viewTransform.offsetY;
          const wPx = Math.max(40, node.width * viewTransform.scale);
          const hPx = Math.max(36, node.height * viewTransform.scale);
          const isSelected = activeNode?.deviceId === node.deviceId;
          const isDragging = draggingId === node.deviceId;
          const isSnappedAnchor = snappedTargetId === node.deviceId;
          const isEditing = editingAliasId === node.deviceId;
          const ts = layoutMetrics.textScale;
          const loadingModeLabel = loadingDevices?.[node.deviceId] || '';

          return (
            <div
              key={node.deviceId}
              onPointerDown={(e) => handlePointerDownCard(e, node)}
              onPointerMove={handlePointerMoveCard}
              onPointerUp={handlePointerUpCard}
              onPointerCancel={handlePointerUpCard}
              style={{
                position: 'absolute',
                left,
                top,
                width: wPx,
                height: hPx,
                boxSizing: 'border-box',
                borderRadius: 14,
                background: node.isPrimary
                  ? '#0B0B0B'
                  : isSelected
                    ? '#1C1B1A'
                    : '#FFFFFF',
                color: node.isPrimary || isSelected ? '#FFFFFF' : '#0B0B0B',
                border: loadingModeLabel
                  ? '2.5px solid #D95D24'
                  : isDragging
                    ? '2.5px solid #D95D24'
                    : isSnappedAnchor
                      ? '2px dashed #D95D24'
                      : isSelected
                        ? '2px solid #D95D24'
                        : '1.5px solid #CFC9BE',
                boxShadow: isDragging
                  ? '0 18px 40px rgba(217,93,36,0.28)'
                  : isSelected
                    ? '0 10px 26px rgba(0,0,0,0.18)'
                    : '0 4px 12px rgba(0,0,0,0.06)',
                cursor: draft.length > 1 ? (isDragging ? 'grabbing' : 'grab') : 'default',
                zIndex: isDragging ? 40 : isSelected ? 20 : 10,
                padding: hPx < 135 ? '6px 8px' : '9px 11px',
                display: 'flex',
                flexDirection: 'column',
                justifyContent: 'space-between',
                gap: hPx < 135 ? 2 : 4,
                transition: isDragging ? 'none' : 'left 120ms ease, top 120ms ease, width 140ms ease, height 140ms ease, box-shadow 140ms ease',
                overflow: 'hidden',
              }}
            >
              {loadingModeLabel && (
                <div
                  style={{
                    position: 'absolute',
                    inset: 0,
                    zIndex: 30,
                    background: 'rgba(11, 11, 14, 0.76)',
                    backdropFilter: 'blur(2px)',
                    display: 'flex',
                    flexDirection: 'column',
                    alignItems: 'center',
                    justifyContent: 'center',
                    gap: 5,
                    padding: 8,
                    pointerEvents: 'none',
                  }}
                >
                  <Loader2 size={Math.max(20, Math.min(34, Math.round(hPx * 0.24)))} color="#D95D24" strokeWidth={2.6} className="duo-spin" />
                  <span
                    style={{
                      fontSize: Math.max(8.5, 10 * ts),
                      fontWeight: 700,
                      color: '#FFFFFF',
                      textAlign: 'center',
                      lineHeight: 1.2,
                    }}
                  >
                    {loadingModeLabel}
                  </span>
                </div>
              )}
              {/* Top row: Platform icon + status + rename button */}
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 3, width: '100%', minWidth: 0 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 4, minWidth: 0, flex: 1, overflow: 'hidden' }}>
                  {node.platform === 'windows' ? (
                    <Laptop size={11} color={node.isPrimary || isSelected ? '#D95D24' : '#0B0B0B'} style={{ flexShrink: 0 }} />
                  ) : (
                    <Smartphone size={11} color="#D95D24" style={{ flexShrink: 0 }} />
                  )}
                  <span
                    style={{
                      width: 6,
                      height: 6,
                      borderRadius: '50%',
                      background: node.connected ? '#34C759' : '#9E9A92',
                      flexShrink: 0,
                    }}
                  />
                  <span
                    style={{
                      fontSize: Math.max(7.5, 9 * ts),
                      fontWeight: 700,
                      letterSpacing: '0.02em',
                      color:
                        kvmFocusedDeviceId === node.deviceId
                          ? '#34C759'
                          : node.isPrimary || isSelected
                            ? '#B8B4AC'
                            : '#706D67',
                      textTransform: 'uppercase',
                      whiteSpace: 'nowrap',
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                      minWidth: 0,
                    }}
                  >
                    {getNodeStatusText(node)}
                  </span>
                </div>
                {wPx >= 90 && (
                  <button
                    onClick={(e) => {
                      e.stopPropagation();
                      startEditAlias(node);
                    }}
                    title="Đổi tên thiết bị (Custom Alias)"
                    style={{
                      border: 'none',
                      background: node.isPrimary || isSelected ? 'rgba(255,255,255,0.14)' : 'rgba(11,11,11,0.07)',
                      color: node.isPrimary || isSelected ? '#FFFFFF' : '#0B0B0B',
                      width: 18,
                      height: 18,
                      borderRadius: 99,
                      display: 'inline-flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      cursor: 'pointer',
                      flexShrink: 0,
                    }}
                  >
                    <Pencil size={9} />
                  </button>
                )}
              </div>

              {/* Center: Huge Display Number + Device Name / Custom Alias */}
              <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: hPx < 135 ? 1 : 2, textAlign: 'center' }}>
                <div
                  style={{
                    fontSize: hPx > 140 ? 32 : hPx < 135 ? 18 : Math.max(19, Math.round(25 * ts)),
                    fontWeight: 800,
                    lineHeight: 1,
                    color: node.isPrimary || isSelected ? '#D95D24' : '#0B0B0B',
                  }}
                >
                  {node.displayIndex}
                </div>
                {isEditing ? (
                  <div style={{ display: 'flex', alignItems: 'center', gap: 4, width: '100%' }}>
                    <input
                      autoFocus
                      value={aliasInput}
                      onChange={(e) => setAliasInput(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter') void commitAlias();
                        if (e.key === 'Escape') setEditingAliasId(null);
                      }}
                      onBlur={() => void commitAlias()}
                      style={{
                        width: '100%',
                        fontSize: 11,
                        padding: '2px 6px',
                        borderRadius: 6,
                        border: '1px solid #D95D24',
                        background: '#FFFFFF',
                        color: '#0B0B0B',
                        outline: 'none',
                      }}
                    />
                  </div>
                ) : (
                  <div
                    style={{
                      fontSize: Math.max(9.5, 11.5 * ts),
                      fontWeight: 700,
                      maxWidth: '100%',
                      lineHeight: 1.2,
                      wordBreak: 'break-word',
                    }}
                    title={`${node.customName} (${node.deviceName})`}
                  >
                    {node.customName}
                  </div>
                )}
              </div>

              {/* Bottom specs + inline mode controls directly inside each frame (strictly overflow-safe across 1..10 monitors!) */}
              <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: hPx < 145 ? 2 : Math.max(3, Math.round(4 * ts)), width: '100%', minWidth: 0, overflow: 'hidden' }}>
                <div
                  style={{
                    fontSize: hPx < 135 ? 8 : Math.max(7.5, 9 * ts),
                    fontFamily: 'var(--font-mono)',
                    color: node.isPrimary || isSelected ? '#B8B4AC' : '#6A6760',
                    textAlign: 'center',
                    whiteSpace: 'nowrap',
                    maxWidth: '100%',
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                  }}
                >
                  {node.streamWidth && node.streamHeight && (node.mode === 'extend' || node.mode === 'duplicate' || node.mode === 'second_only')
                    ? `${node.streamWidth}×${node.streamHeight} · ${node.refreshRate}Hz`
                    : `${node.width}×${node.height} · ${node.refreshRate}Hz`}
                </div>

                {/* Inline FPS dropdown only when the card has comfortable height & width; compact cards edit FPS in the footer bar below! */}
                {!node.isPrimary && hPx >= 155 && wPx >= 155 && (() => {
                  const targetMin = node.minFps && node.minFps > 0 ? node.minFps : 20;
                  const isAuto = !node.minFps || node.minFps <= 0;
                  const hasLive = typeof node.liveFps === 'number' && node.liveFps > 0;
                  const fpsHealthy = hasLive && (node.liveFps as number) >= targetMin;
                  const fpsColor = !hasLive ? '#B8B4AC' : fpsHealthy ? '#34C759' : '#EA6526';
                  return (
                    <div
                      onPointerDown={(e) => e.stopPropagation()}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        gap: 4,
                        flexWrap: 'nowrap',
                        maxWidth: '100%',
                      }}
                    >
                      <span
                        style={{
                          fontSize: 8.5,
                          fontFamily: 'var(--font-mono)',
                          fontWeight: 700,
                          color: fpsColor,
                          whiteSpace: 'nowrap',
                        }}
                        title="FPS mục tiêu và FPS thực tế đang chạy trên màn hình phụ"
                      >
                        {isAuto ? 'Auto ≥20' : `Min ${targetMin}`}
                        {hasLive ? ` · ${node.liveFps}fps` : ''}
                      </span>
                      <select
                        value={node.minFps && node.minFps > 0 ? node.minFps : 0}
                        onClick={(e) => e.stopPropagation()}
                        onChange={(e) => {
                          e.stopPropagation();
                          const nextVal = Number(e.target.value) || 0;
                          setDraft((prev) =>
                            prev.map((d) => (d.deviceId === node.deviceId ? { ...d, minFps: nextVal } : d))
                          );
                          if (onSetDeviceMinFps) {
                            void onSetDeviceMinFps(node.deviceId, nextVal);
                          } else {
                            void window.duo?.setDisplayMinFps?.(node.deviceId, nextVal);
                          }
                        }}
                        style={{
                          height: 18,
                          fontSize: 8.5,
                          padding: '0 4px',
                          borderRadius: 6,
                          border: '1px solid rgba(255,255,255,0.22)',
                          background: '#1E1E25',
                          color: '#FFFFFF',
                          cursor: 'pointer',
                        }}
                        title="Đặt FPS tối thiểu (hoặc Auto ≥20 FPS để tự tối ưu độ phân giải)"
                      >
                        <option value={0}>Auto (≥20)</option>
                        <option value={15}>15 FPS</option>
                        <option value={20}>20 FPS</option>
                        <option value={24}>24 FPS</option>
                        <option value={30}>30 FPS</option>
                        <option value={45}>45 FPS</option>
                        <option value={60}>60 FPS</option>
                      </select>
                    </div>
                  );
                })()}

                {!node.isPrimary && hPx >= 115 && wPx >= 112 && (
                  <div
                    onPointerDown={(e) => e.stopPropagation()}
                    style={{
                      display: 'flex',
                      flexWrap: 'wrap',
                      justifyContent: 'center',
                      gap: 2,
                      width: '100%',
                    }}
                  >
                    {(
                      [
                        ['extend', 'Extend'],
                        ['kvm', 'KVM'],
                        ['duplicate', 'Duplicate'],
                        ['second_only', 'Màn phụ'],
                        ['source_only', 'Tắt'],
                      ] as Array<[ProjectMode, string]>
                    ).map(([m, label]) => {
                      const activeMode = node.mode === m;
                      const darkCard = isSelected;
                      return (
                        <button
                          key={m}
                          type="button"
                          onClick={(e) => {
                            e.stopPropagation();
                            setDraft((prev) =>
                              prev.map((d) => (d.deviceId === node.deviceId ? { ...d, mode: m } : d))
                            );
                            void onSetDeviceMode(node.deviceId, m);
                          }}
                          style={{
                            border: activeMode
                              ? '1px solid #D95D24'
                              : darkCard
                                ? '1px solid rgba(255,255,255,0.16)'
                                : '1px solid #DDD7CC',
                            background: activeMode
                              ? '#D95D24'
                              : darkCard
                                ? 'rgba(255,255,255,0.08)'
                                : '#F4F1EA',
                            color: activeMode
                              ? '#FFFFFF'
                              : darkCard
                                ? '#E5E1D8'
                                : '#2B2A27',
                            borderRadius: 99,
                            padding: hPx < 145 || wPx < 145 ? '1px 4px' : '2px 6.5px',
                            fontSize: hPx < 145 || wPx < 145 ? 7.8 : Math.max(8, Math.min(9.5, Math.round(9 * ts))),
                            fontWeight: activeMode ? 700 : 600,
                            lineHeight: 1.2,
                            cursor: 'pointer',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          {label}
                        </button>
                      );
                    })}
                  </div>
                )}
              </div>
            </div>
          );
        })}
      </div>

      {/* Selected Display Coordinate & Alias Summary (Mode controls live inside each monitor frame above) */}
      {activeNode && (
        <div
          className="duo-arrangement-footer"
          style={{
            display: 'flex',
            flexDirection: layoutMetrics.isVerticalArrangement ? 'column' : 'row',
            alignItems: layoutMetrics.isVerticalArrangement ? 'stretch' : 'center',
            justifyContent: 'space-between',
            flexWrap: layoutMetrics.isVerticalArrangement ? 'nowrap' : 'wrap',
            gap: layoutMetrics.isVerticalArrangement ? 10 : 10,
            padding: '10px 14px',
            borderRadius: 14,
            background: '#F6F4F0',
            border: '1px solid #E4E0D8',
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap', flex: 1 }}>
            <div
              style={{
                width: 28,
                height: 28,
                borderRadius: '50%',
                background: activeNode.isPrimary ? '#0B0B0B' : '#D95D24',
                color: '#FFFFFF',
                display: 'inline-flex',
                alignItems: 'center',
                justifyContent: 'center',
                fontWeight: 800,
                fontSize: 13,
                flexShrink: 0,
              }}
            >
              {activeNode.displayIndex}
            </div>
            <div style={{ minWidth: 0, flex: 1 }}>
              <div style={{ fontSize: 13, fontWeight: 700, color: '#0B0B0B', display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                <span>{activeNode.customName}</span>
                {activeNode.customName !== activeNode.deviceName && (
                  <span style={{ fontSize: 11, fontWeight: 500, color: 'var(--ink-muted)' }}>
                    ({activeNode.deviceName})
                  </span>
                )}
                <span
                  style={{
                    fontSize: 10,
                    fontWeight: 700,
                    padding: '2px 8px',
                    borderRadius: 99,
                    background: activeNode.mode !== 'source_only' && !activeNode.isPrimary ? '#D95D24' : '#E7E3DB',
                    color: activeNode.mode !== 'source_only' && !activeNode.isPrimary ? '#FFFFFF' : '#4E4B45',
                  }}
                >
                  {getNodeStatusText(activeNode)}
                </span>
                <button
                  className="btn-pill btn-light"
                  style={{ height: 22, padding: '0 8px', fontSize: 10.5 }}
                  onClick={() => startEditAlias(activeNode)}
                >
                  <Pencil size={10} />
                  <span>Đổi tên</span>
                </button>
                {!activeNode.isPrimary && activeNode.connected && (
                  <button
                    className="btn-pill btn-light"
                    style={{ height: 22, padding: '0 8px', fontSize: 10.5, color: 'var(--accent)' }}
                    onClick={() => setPowerModalNode(activeNode)}
                    title="Tắt máy / Khởi động lại / Hẹn giờ thiết bị phụ"
                  >
                    <Power size={10} />
                    <span>Nguồn</span>
                  </button>
                )}
              </div>
              <div style={{ fontSize: 11, fontFamily: 'var(--font-mono)', color: 'var(--ink-secondary)', marginTop: 2, wordBreak: 'break-word' }}>
                {activeNode.width}×{activeNode.height} · {activeNode.refreshRate}Hz · Pos ({activeNode.x}, {activeNode.y}) · ID: {activeNode.deviceId}
              </div>
            </div>
            {!activeNode.isPrimary && (
              <div style={{ display: 'flex', alignItems: 'center', gap: 5, flexWrap: 'wrap' }}>
                <select
                  value={activeNode.minFps && activeNode.minFps > 0 ? activeNode.minFps : 0}
                  onChange={(e) => {
                    const nextVal = Number(e.target.value) || 0;
                    setDraft((prev) =>
                      prev.map((d) => (d.deviceId === activeNode.deviceId ? { ...d, minFps: nextVal } : d))
                    );
                    if (onSetDeviceMinFps) {
                      void onSetDeviceMinFps(activeNode.deviceId, nextVal);
                    } else {
                      void window.duo?.setDisplayMinFps?.(activeNode.deviceId, nextVal);
                    }
                  }}
                  style={{
                    height: 24,
                    fontSize: 10.5,
                    padding: '0 6px',
                    borderRadius: 8,
                    border: '1px solid #D8D2C8',
                    background: '#FFFFFF',
                    color: '#0B0B0B',
                    cursor: 'pointer',
                  }}
                  title="Đặt FPS tối thiểu cho màn hình đang chọn"
                >
                  <option value={0}>FPS: Auto (≥20)</option>
                  <option value={15}>FPS: Min 15</option>
                  <option value={20}>FPS: Min 20</option>
                  <option value={24}>FPS: Min 24</option>
                  <option value={30}>FPS: Min 30</option>
                  <option value={45}>FPS: Min 45</option>
                  <option value={60}>FPS: Min 60</option>
                </select>
                {(
                  [
                    ['extend', 'Extend'],
                    ['kvm', 'KVM'],
                    ['duplicate', 'Duplicate'],
                    ['second_only', 'Màn phụ'],
                    ['source_only', 'Tắt'],
                  ] as Array<[ProjectMode, string]>
                ).map(([m, label]) => {
                  const activeMode = activeNode.mode === m;
                  return (
                    <button
                      key={m}
                      type="button"
                      onClick={() => {
                        setDraft((prev) =>
                          prev.map((d) => (d.deviceId === activeNode.deviceId ? { ...d, mode: m } : d))
                        );
                        void onSetDeviceMode(activeNode.deviceId, m);
                      }}
                      className={`btn-pill ${activeMode ? 'btn-accent' : 'btn-light'}`}
                      style={{ height: 24, padding: '0 9px', fontSize: 10.5 }}
                    >
                      {label}
                    </button>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      )}

      {powerModalNode && (
        <PowerControlModal
          targetPeerId={powerModalNode.deviceId}
          targetName={powerModalNode.customName || powerModalNode.deviceName}
          targetOs={powerModalNode.platform}
          onExecute={(opts) =>
            onSendPowerCommand ? onSendPowerCommand(opts) : window.duo.sendPowerCommand(opts)
          }
          onClose={() => setPowerModalNode(null)}
        />
      )}

      {statusMsg && (
        <div style={{ fontSize: 12, fontWeight: 600, color: '#D95D24' }}>{statusMsg}</div>
      )}
    </div>
  );
};
