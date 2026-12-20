import React, { useCallback, useEffect, useState } from 'react';
import { Activity, AlertTriangle, ChevronDown, ChevronUp, Cloud, Power, ShieldAlert, ShieldCheck, Wifi } from 'lucide-react';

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
const VPS_ADDR_KEY = 'duo_bonding_vps_addr_v2';
const VPS_PSK_KEY = 'duo_bonding_vps_psk_v2';

interface VPSStatusSnapshot {
  enabled?: boolean;
  mode?: 'Phase2_VPS' | 'Phase1_FlowBalance' | 'Direct' | string;
  reason?: string;
  vpsAddr?: string;
  sessionId?: number;
  vpsHealthy?: boolean;
  avgRttMs?: number;
  lossRate?: number;
  fallbackCount?: number;
  recoveryCount?: number;
  reorderHoldMs?: number;
  reorderInOrder?: number;
  reorderReordered?: number;
  reorderSkipped?: number;
}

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

  // Phase 2 True Bonding via VPS state (strictly OFF by default: DUO_TRUE_BONDING_VPS_ENABLED=false)
  const [vpsEnabled, setVpsEnabled] = useState(false);
  const [vpsBusy, setVpsBusy] = useState(false);
  const [vpsAddr, setVpsAddr] = useState<string>(() => localStorage.getItem(VPS_ADDR_KEY) || '');
  const [vpsPskHex, setVpsPskHex] = useState<string>(() => localStorage.getItem(VPS_PSK_KEY) || '');
  const [vpsQuickImport, setVpsQuickImport] = useState<string>('');
  const [vpsStatus, setVpsStatus] = useState<VPSStatusSnapshot | null>(null);
  const [vpsNote, setVpsNote] = useState<string>('');

  const refreshTelemetry = useCallback(async () => {
    try {
      const [adm, locals, sched, pkt, vps] = await Promise.all([
        window.duo.getBondingAdminStatus?.() ?? Promise.resolve(null),
        window.duo.getBondingLocalPaths?.() ?? Promise.resolve([]),
        window.duo.getBondingScheduler?.() ?? Promise.resolve(null),
        window.duo.getBondingPacketStats?.() ?? Promise.resolve(null),
        window.duo.getVPSBondingStatus?.() ?? Promise.resolve(null),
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
      if (vps?.ok && vps.data) {
        const snap = vps.data as VPSStatusSnapshot;
        setVpsStatus(snap);
        setVpsEnabled(Boolean(snap.enabled));
      }
    } catch {
      // non-fatal telemetry poll error
    }
  }, []);

  useEffect(() => {
    if (!expanded && !enabled && !vpsEnabled) return;
    void refreshTelemetry();
    const id = setInterval(() => void refreshTelemetry(), 2000);
    return () => clearInterval(id);
  }, [expanded, enabled, vpsEnabled, refreshTelemetry]);

  const handleImportVpsConfig = (raw: string) => {
    setVpsQuickImport(raw);
    const trimmed = raw.trim();
    if (!trimmed) return;
    // Support `duo-vps://IP:19850?psk=<64hex>` or JSON config `{ listenAddr/vpsAddr, pskHex }`
    if (trimmed.startsWith('duo-vps://')) {
      try {
        const u = new URL(trimmed);
        const addr = `${u.hostname}:${u.port || '19850'}`;
        const psk = u.searchParams.get('psk') || '';
        if (addr) {
          setVpsAddr(addr);
          localStorage.setItem(VPS_ADDR_KEY, addr);
        }
        if (psk) {
          setVpsPskHex(psk);
          localStorage.setItem(VPS_PSK_KEY, psk);
        }
        setVpsNote(`Đã nhập nhanh cấu hình VPS: ${addr}`);
        return;
      } catch {
        // ignore invalid URI while typing
      }
    }
    if (trimmed.startsWith('{') && trimmed.endsWith('}')) {
      try {
        const obj = JSON.parse(trimmed) as { vpsAddr?: string; listenAddr?: string; pskHex?: string };
        if (obj.vpsAddr || obj.listenAddr) {
          const a = obj.vpsAddr || obj.listenAddr || '';
          setVpsAddr(a);
          localStorage.setItem(VPS_ADDR_KEY, a);
        }
        if (obj.pskHex) {
          setVpsPskHex(obj.pskHex);
          localStorage.setItem(VPS_PSK_KEY, obj.pskHex);
        }
        setVpsNote('Đã nhập cấu hình VPS từ JSON.');
      } catch {
        // ignore invalid JSON while typing
      }
    }
  };

  const handleToggleVPS = async () => {
    if (vpsBusy) return;
    const next = !vpsEnabled;
    setVpsBusy(true);
    setVpsNote('');
    try {
      localStorage.setItem(VPS_ADDR_KEY, vpsAddr.trim());
      localStorage.setItem(VPS_PSK_KEY, vpsPskHex.trim());
      const res = await window.duo.setVPSTrueBondingMode?.({
        enabled: next,
        vpsAddr: vpsAddr.trim(),
        pskHex: vpsPskHex.trim(),
      });
      if (res?.ok) {
        setVpsEnabled(next);
        if (res.data) setVpsStatus(res.data as VPSStatusSnapshot);
        setVpsNote(
          next
            ? 'Đã bật True Bonding qua VPS (route bypass /32 + Fallback tự động đang hoạt động).'
            : 'Đã tắt True Bonding qua VPS — giữ nguyên Giai đoạn 1 / Direct Mode.'
        );
      } else {
        setVpsEnabled(false);
        setVpsNote(res?.error || 'Không thể kết nối duo-vps-relay.');
      }
      await refreshTelemetry();
    } finally {
      setVpsBusy(false);
    }
  };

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
      await window.duo.setVPSTrueBondingMode?.({ enabled: false });
      await window.duo.bondingEmergencyOff?.();
      await window.duo.setAdaptiveBondingMode?.(false);
      setEnabled(false);
      setVpsEnabled(false);
      setStatusMessage('EMERGENCY OFF: Đã ngắt toàn bộ tunnel (GĐ1 + VPS), gỡ route /1 & /32 VPS và trả về Direct Mode ngay lập tức.');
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

          {/* Phase 2: True Bonding via VPS (DUO_TRUE_BONDING_VPS_ENABLED = false by default) */}
          <div
            style={{
              marginTop: 4,
              paddingTop: 10,
              borderTop: '1px dashed var(--border-hairline)',
              display: 'flex',
              flexDirection: 'column',
              gap: 8,
            }}
          >
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                <Cloud size={13} color="var(--accent)" />
                <strong>True Bonding qua VPS (Giai đoạn 2 · Single-stream TCP)</strong>
              </div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                <span
                  style={{
                    fontFamily: 'var(--font-mono)',
                    fontSize: 10.5,
                    padding: '2px 8px',
                    borderRadius: 999,
                    fontWeight: 700,
                    background:
                      vpsStatus?.mode === 'Phase2_VPS'
                        ? 'rgba(18,183,106,0.15)'
                        : vpsStatus?.mode === 'Phase1_FlowBalance'
                          ? 'rgba(247,144,9,0.16)'
                          : 'var(--bg-surface)',
                    color:
                      vpsStatus?.mode === 'Phase2_VPS'
                        ? '#12B76A'
                        : vpsStatus?.mode === 'Phase1_FlowBalance'
                          ? '#F79009'
                          : 'var(--ink-muted)',
                    border: '1px solid var(--border-hairline)',
                  }}
                >
                  {vpsStatus?.mode === 'Phase2_VPS'
                    ? 'Phase2_VPS'
                    : vpsStatus?.mode === 'Phase1_FlowBalance'
                      ? 'Fallback → Phase1'
                      : 'Direct'}
                </span>
                <button
                  type="button"
                  disabled={vpsBusy}
                  className={`btn-pill ${vpsEnabled ? 'btn-accent' : 'btn-light'}`}
                  style={{ height: 26, padding: '0 10px', fontSize: 11, fontWeight: 700 }}
                  onClick={() => void handleToggleVPS()}
                  title="Cờ DUO_TRUE_BONDING_VPS_ENABLED (mặc định OFF)"
                >
                  VPS Bonding: {vpsEnabled ? 'ON' : 'OFF'}
                </button>
              </div>
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1.5fr', gap: 6 }}>
              <input
                type="text"
                value={vpsAddr}
                onChange={(e) => setVpsAddr(e.target.value)}
                placeholder="VPS IP:Port (vd 1.2.3.4:19850)"
                style={{
                  padding: '6px 9px',
                  borderRadius: 8,
                  border: '1px solid var(--border-hairline)',
                  background: 'var(--bg-surface)',
                  color: 'var(--ink-primary)',
                  fontFamily: 'var(--font-mono)',
                  fontSize: 11,
                }}
              />
              <input
                type="password"
                value={vpsPskHex}
                onChange={(e) => setVpsPskHex(e.target.value)}
                placeholder="PSK 256-bit (64 hex từ duo-vps-relay --gen-key)"
                style={{
                  padding: '6px 9px',
                  borderRadius: 8,
                  border: '1px solid var(--border-hairline)',
                  background: 'var(--bg-surface)',
                  color: 'var(--ink-primary)',
                  fontFamily: 'var(--font-mono)',
                  fontSize: 11,
                }}
              />
            </div>

            <input
              type="text"
              value={vpsQuickImport}
              onChange={(e) => handleImportVpsConfig(e.target.value)}
              placeholder="Dán nhanh duo-vps://IP:19850?psk=... hoặc JSON cấu hình từ install-vps.sh"
              style={{
                padding: '5px 9px',
                borderRadius: 8,
                border: '1px dashed var(--border-hairline)',
                background: 'var(--bg-surface)',
                color: 'var(--ink-secondary)',
                fontFamily: 'var(--font-mono)',
                fontSize: 10.5,
              }}
            />

            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 12, fontFamily: 'var(--font-mono)', fontSize: 10.5, color: 'var(--ink-muted)' }}>
              <span>VPS RTT: {(vpsStatus?.avgRttMs ?? 0).toFixed(1)} ms</span>
              <span>Reorder T_hold: {(vpsStatus?.reorderHoldMs ?? 10).toFixed(0)} ms</span>
              <span>Skipped: {vpsStatus?.reorderSkipped ?? 0}</span>
              <span>Fallback: {vpsStatus?.fallbackCount ?? 0} · Recovery: {vpsStatus?.recoveryCount ?? 0}</span>
            </div>

            {vpsNote && (
              <div style={{ fontSize: 11, color: 'var(--accent)', fontFamily: 'var(--font-mono)' }}>
                {vpsNote}
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  );
};
