import React from 'react';
import { Network, Usb } from 'lucide-react';
import { MeshMode, MeshSnapshot } from '../types';

interface MeshModeBarProps {
  mesh: MeshSnapshot | null;
  onChangeMode: (mode: MeshMode) => void;
  compact?: boolean;
}

const MODES: Array<{ id: MeshMode; label: string; desc: string }> = [
  { id: 'bond_to_host', label: 'Gộp về Host', desc: 'Gộp toàn bộ đường truyền (LAN/USB/Type-C) về thiết bị chính' },
  { id: 'off', label: 'Không gộp', desc: 'Mỗi thiết bị dùng trực tiếp đường mạng riêng' },
  { id: 'balanced', label: 'Cân bằng đều', desc: 'Chia đều tải mạng cho toàn bộ thiết bị kết nối' },
  { id: 'auto', label: 'Auto tối ưu', desc: 'Tự động tối ưu theo nhu cầu tác vụ từng thiết bị' },
];

export const MeshModeBar: React.FC<MeshModeBarProps> = ({ mesh, onChangeMode, compact = false }) => {
  const currentMode: MeshMode = mesh?.mode || (mesh?.enabled ? 'bond_to_host' : 'off');
  const usbCount = (mesh?.nodes || []).filter((n) => n.transport === 'usb').length;
  const totalMbps = mesh?.totalCombinedMbps || 0;

  return (
    <div
      className="mesh-mode-bar"
      style={{
        display: 'flex',
        alignItems: 'center',
        flexWrap: 'wrap',
        gap: compact ? 6 : 8,
        padding: compact ? '6px 10px' : '8px 12px',
        borderRadius: 14,
        background: 'var(--bg-surface)',
        border: '1px solid var(--border-hairline)',
      }}
    >
      <div
        style={{
          display: 'inline-flex',
          alignItems: 'center',
          gap: 6,
          fontSize: compact ? 11 : 12,
          fontWeight: 600,
          color: currentMode === 'off' ? 'var(--ink-muted)' : 'var(--accent)',
          marginRight: 2,
        }}
      >
        <Network size={compact ? 12 : 14} />
        <span>Mạng</span>
        <span style={{ fontFamily: 'var(--font-mono)', fontSize: compact ? 10 : 11, color: 'var(--ink-secondary)' }}>
          {totalMbps} Mbps
        </span>
        {usbCount > 0 && (
          <span
            title="Đang gộp cả đường truyền USB / Type-C"
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 3,
              padding: '1px 6px',
              borderRadius: 999,
              fontSize: 10,
              background: 'rgba(232, 93, 26, 0.14)',
              color: 'var(--accent)',
            }}
          >
            <Usb size={10} />
            {usbCount}
          </span>
        )}
      </div>
      <div className="segmented" style={{ padding: 2, gap: 2, flexWrap: 'wrap' }}>
        {MODES.map((m) => (
          <button
            key={m.id}
            type="button"
            className={currentMode === m.id ? 'active' : ''}
            style={{
              padding: compact ? '3px 8px' : '4px 10px',
              fontSize: compact ? 10.5 : 11.5,
              borderRadius: 999,
            }}
            title={m.desc}
            onClick={() => onChangeMode(m.id)}
          >
            {m.label}
          </button>
        ))}
      </div>
    </div>
  );
};
