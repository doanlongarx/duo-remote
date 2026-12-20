import React, { useCallback, useEffect, useState } from 'react';
import { Activity, AlertTriangle, ChevronDown, ChevronUp, Power, ShieldAlert, ShieldCheck, Wifi } from 'lucide-react';

interface PathTelemetryItem {
  pathId: string;
  kind: 'local' | 'worker';
  displayName: string;
  transport: string;
  active: boolean;
  excludedReason?: string;
  wanBytesPerSec?: number;
  linkBytesPerSec?: number;
  currentRttMs?: number;
  baselineRttMs?: number;
  lossRate?: number;
  thermalCapPct?: number;
  dataCapReached?: boolean;
  weight?: number;
  effectiveCapBps?: number;
  bloatActive?: boolean;
}

interface LocalPathItem {
  pathId: string;
  name: string;
  ipv4: string;
  transport: string;
  isUp: boolean;
}

const WARNING_KEY = 'duo_bonding_carrier_warning_accepted_v1';

/**
 * Compact Adaptive Bonding (gVisor + Wintun + Scheduler + Emergency Off) control panel
 * embedded cleanly inside DUO's existing HubView.
 * Strictly OFF by default (`DUO_ADAPTIVE_BONDING_ENABLED = false`).
 */
export const AdaptiveBondingPanel: React.FC = () => {
  const [enabled, setEnabled] = useState(false);
  const [expanded, setExpanded] = useState(false);
  const [busy, setBusy] = useState(false);
  const [showCostWarning, setShowCostWarning] = useState(false);
  const [statusMessage, setStatusMessage] = useState<string>('');
  const [adminStatus, setAdminStatus] = useState<{ isAdmin: boolean; message: string } | null>(null);
  const [localPaths, setLocalPaths] = useState<LocalPathItem[]>([]);
  const [schedPaths, setSchedPaths] = useState<PathTelemetryItem[]>([]);
  const [goodputCapPct, setGoodputCapPct] = useState<number>(90);
  const [packetStats, setPacketStats] = useState<Record<string, unknown> | null>(null);

  const refreshTelemetry = useCallback(async () => {
    try {
      const [adm, locals, sched, pkt] = await Promise.all([
        window.duo.getBondingAdminStatus?.() ?? Promise.resolve(null),
        window.duo.getBondingLocalPaths?.() ?? Promise.resolve([]),
        window.duo.getBondingScheduler?.() ?? Promise.resolve(null),
        window.duo.getBondingPacketStats?.() ?? Promise.resolve(null),
      ]);
      if (adm) setAdminStatus(adm);
      if (Array.isArray(locals)) setLocalPaths(locals);
      if (sched?.ok && sched.data) {
        const paths = (sched.data.paths as PathTelemetryItem[]) || [];
        setSchedPaths(paths);
        const gc = sched.data.guardConfig as { GoodputCapPct?: number } | undefined;
        if (gc?.GoodputCapPct) setGoodputCapPct(Math.round(gc.GoodputCapPct * 100));
      }
      if (pkt?.ok && pkt.data) setPacketStats(pkt.data);
    } catch {
      // non-fatal telemetry poll error
    }
  }, []);

  useEffect(() => {
    if (!expanded && !enabled) return;
    void refreshTelemetry();
    const id = setInterval(() => void refreshTelemetry(), 2000);
    return () => clearInterval(id);
  }, [expanded, enabled, refreshTelemetry]);

  const applyToggle = async (next: boolean) => {
    setBusy(true);
    setStatusMessage('');
    try {
      const res = await window.duo.setAdaptiveBondingMode?.(next);
      if (res?.ok) {
        setEnabled(Boolean(res.adaptiveBondingEnabled));
        setStatusMessage(
          next
            ? res.message ||
                'Đã bật Adaptive Bonding (đã nhả sạch port DuoNetMesh cũ :19843 / :19845).'
            : 'Đã tắt Adaptive Bonding — khôi phục Direct Mode & DuoNetMesh cũ.'
        );
      } else {
        setEnabled(false);
        setStatusMessage(res?.error || 'Không thể chuyển trạng thái Adaptive Bonding.');
      }
      await refreshTelemetry();
    } finally {
      setBusy(false);
    }
  };

  const handleToggleClick = () => {
    if (busy) return;
    if (enabled) {
      void applyToggle(false);
      return;
    }
    const accepted = localStorage.getItem(WARNING_KEY) === '1';
    if (!accepted) {
      setShowCostWarning(true);
      return;
    }
    void applyToggle(true);
  };

  const handleEmergencyOff = async () => {
    setBusy(true);
    try {
      await window.duo.bondingEmergencyOff?.();
      await window.duo.setAdaptiveBondingMode?.(false);
      setEnabled(false);
      setStatusMessage('EMERGENCY OFF: Đã ngắt toàn bộ tunnel, gỡ route ảo và trả về Direct Mode ngay lập tức.');
      await refreshTelemetry();
    } finally {
      setBusy(false);
    }
  };

  const formatMbps = (bps?: number) => {
    if (!bps || bps <= 0) return '0.0';
    return ((bps * 8) / 1_000_000).toFixed(1);
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          flexWrap: 'wrap',
          gap: 8,
          paddingTop: 8,
          borderTop: '1px dashed var(--border-hairline)',
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          <button
            type="button"
            disabled={busy}
            className={`btn-pill ${enabled ? 'btn-accent' : 'btn-light'}`}
            style={{ height: 30, padding: '0 12px', fontSize: 11.5, fontWeight: 700 }}
            onClick={handleToggleClick}
            title="Cờ DUO_ADAPTIVE_BONDING_ENABLED (mặc định OFF)"
          >
            <Activity size={13} />
            <span>Adaptive Bonding: {enabled ? 'ON' : 'OFF'}</span>
          </button>

          <button
            type="button"
            disabled={busy}
            className="btn-pill"
            style={{
              height: 30,
              padding: '0 12px',
              fontSize: 11.5,
              fontWeight: 700,
              background: '#D92D20',
              color: '#FFFFFF',
              border: 'none',
            }}
            onClick={() => void handleEmergencyOff()}
            title="Tắt khẩn cấp độc lập Scheduler — khôi phục Direct Mode tức thì"
          >
            <Power size={13} />
            <span>Emergency Off</span>
          </button>

          {adminStatus && !adminStatus.isAdmin && (
            <span
              style={{
                display: 'inline-flex',
                alignItems: 'center',
                gap: 4,
                fontSize: 11,
                color: '#B54708',
                fontFamily: 'var(--font-mono)',
              }}
            >
              <ShieldAlert size={12} />
              <span>Direct Mode (cần quyền Admin cho Wintun)</span>
            </span>
          )}
        </div>

        <button
          type="button"
          className="btn-pill btn-light"
          style={{ height: 28, padding: '0 10px', fontSize: 11 }}
          onClick={() => setExpanded((v) => !v)}
        >
          <span>{expanded ? 'Ẩn Telemetry Path' : 'Xem Telemetry Path'}</span>
          {expanded ? <ChevronUp size={12} /> : <ChevronDown size={12} />}
        </button>
      </div>

      {statusMessage && (
        <div
          style={{
            fontSize: 11.5,
            padding: '7px 10px',
            borderRadius: 10,
            background: 'var(--bg-subtle, rgba(0,0,0,0.04))',
            color: 'var(--ink-secondary)',
            fontFamily: 'var(--font-mono)',
          }}
        >
          {statusMessage}
        </div>
      )}

      {showCostWarning && (
        <div
          style={{
            padding: 12,
            borderRadius: 14,
            border: '1.5px solid var(--accent)',
            background: 'var(--bg-surface)',
            display: 'flex',
            flexDirection: 'column',
            gap: 8,
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontWeight: 700, fontSize: 12.5, color: 'var(--accent)' }}>
            <AlertTriangle size={14} />
            <span>Cảnh báo cước dữ liệu 4G/5G (lần đầu bật)</span>
          </div>
          <div style={{ fontSize: 12, color: 'var(--ink-secondary)', lineHeight: 1.45 }}>
            Bật <strong>DUO Adaptive Bonding</strong> sẽ tự động tắt <code>DuoNetMesh</code> cũ (giải phóng port <code>:19843</code>/<code>:19845</code>) và gộp tối đa <strong>{goodputCapPct}%</strong> băng thông từ các thiết bị Worker 4G/5G (có thể phát sinh cước data di động trên điện thoại Worker). Nút <strong>Emergency Off</strong> luôn sẵn sàng trả mạng về Direct Mode ngay lập tức.
          </div>
          <div style={{ display: 'flex', gap: 8 }}>
            <button
              type="button"
              className="btn-pill btn-accent"
              style={{ height: 32, padding: '0 14px', fontSize: 12, fontWeight: 700 }}
              onClick={() => {
                localStorage.setItem(WARNING_KEY, '1');
                setShowCostWarning(false);
                void applyToggle(true);
              }}
            >
              Tôi hiểu, bật Gộp mạng
            </button>
            <button
              type="button"
              className="btn-pill btn-light"
              style={{ height: 32, padding: '0 12px', fontSize: 12 }}
              onClick={() => setShowCostWarning(false)}
            >
              Hủy
            </button>
          </div>
        </div>
      )}

      {expanded && (
        <div
          style={{
            display: 'flex',
            flexDirection: 'column',
            gap: 8,
            padding: 10,
            borderRadius: 12,
            border: '1px solid var(--border-hairline)',
            background: 'var(--bg-subtle, rgba(0,0,0,0.02))',
            fontSize: 11.5,
          }}
        >
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontFamily: 'var(--font-mono)', color: 'var(--ink-muted)' }}>
            <span>LOCAL PATHS &amp; WORKERS · BUFFERBLOAT CAP {goodputCapPct}%</span>
            {packetStats && (
              <span>
                gVisor TUN: {packetStats.active ? 'ACTIVE' : 'STANDBY'}
              </span>
            )}
          </div>

          {schedPaths.length > 0 ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
              {schedPaths.map((p) => (
                <div
                  key={p.pathId}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    flexWrap: 'wrap',
                    gap: 8,
                    padding: '6px 10px',
                    borderRadius: 10,
                    background: 'var(--bg-surface)',
                    border: `1px solid ${p.active ? 'var(--border-hairline)' : '#F04438'}`,
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                    {p.active ? <ShieldCheck size={13} color="var(--accent)" /> : <ShieldAlert size={13} color="#F04438" />}
                    <strong>{p.displayName || p.pathId}</strong>
                    <span style={{ fontFamily: 'var(--font-mono)', fontSize: 10.5, color: 'var(--ink-muted)' }}>
                      [{p.kind.toUpperCase()} · {p.transport}]
                    </span>
                  </div>
                  <div style={{ display: 'flex', gap: 10, fontFamily: 'var(--font-mono)', fontSize: 11 }}>
                    <span>WAN: {formatMbps(p.wanBytesPerSec)} Mbps</span>
                    <span>RTT: {(p.currentRttMs ?? 0).toFixed(1)} ms</span>
                    <span>Cap: {formatMbps(p.effectiveCapBps)} Mbps</span>
                    {p.bloatActive && <span style={{ color: '#F79009', fontWeight: 700 }}>BLOAT GUARD</span>}
                    {p.excludedReason && <span style={{ color: '#F04438' }}>{p.excludedReason}</span>}
                  </div>
                </div>
              ))}
            </div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
              {localPaths.map((lp) => (
                <div key={lp.pathId} style={{ display: 'flex', alignItems: 'center', gap: 8, fontFamily: 'var(--font-mono)' }}>
                  <Wifi size={12} color="var(--accent)" />
                  <span>{lp.name} ({lp.transport})</span>
                  <span style={{ color: 'var(--ink-muted)' }}>{lp.ipv4}</span>
                </div>
              ))}
              {localPaths.length === 0 && (
                <span style={{ color: 'var(--ink-muted)' }}>Chưa có Path nào được đăng ký.</span>
              )}
            </div>
          )}
        </div>
      )}
    </div>
  );
};
