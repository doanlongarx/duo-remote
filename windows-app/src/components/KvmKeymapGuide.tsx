import React from 'react';
import { Keyboard } from 'lucide-react';

export interface CustomKeyBinding {
  kind: string;
  action: string;
  label: string;
}

export const KVM_KEYMAP_ENTRIES: Array<[string, string]> = [
  ['↑ ↓ ← →', 'Điều hướng D-Pad'],
  ['Enter', 'OK / Mở app đang chọn'],
  ['Insert / Esc', 'Lùi (Back) · Home / Tắt app'],
  ['Backspace / Del', 'Xóa ký tự (như Windows)'],
  ['Cuộn (Bản đồ)', 'Phóng to / Thu nhỏ (Zoom)'],
  ['Tab · Alt/Win+Tab', 'Đa nhiệm (←/→, Enter, Esc)'],
  ['Home / End', 'Play/Pause · Dừng nhạc/video'],
  ['PgUp / PgDn', 'Chuyển bài (nhấn) · Tua (giữ)'],
  ['PrtSc · Windows', 'Chụp ảnh màn hình · Giọng nói'],
  ['F1 / F2 / F3', 'Tắt tiếng / Giảm / Tăng âm'],
  ['F4 / F5 / F6', 'Mic · Giảm / Tăng sáng'],
  ['F7 · Alt+F4', 'Xoay màn · Tắt app hiện tại'],
  ['Ctrl+C/X/V/Z', 'Chép / Cắt / Dán / Hoàn tác'],
  ['Ctrl+S/N/O/P', 'Lưu / Mới / Mở tệp / In'],
  ['Win+E · Win+I', 'Quản lý tệp · Cài đặt'],
  ['F8–F12', 'Tự thêm hoặc Tự học D-Pad'],
  ['Chữ / Số / Ký tự', 'Giữ nguyên nhập liệu gốc'],
];

const F_CUSTOM_PRESETS: Array<{ kind: string; action: string; label: string }> = [
  { kind: 'android_action', action: 'recents', label: 'Đa nhiệm' },
  { kind: 'android_action', action: 'take_screenshot', label: 'Chụp màn' },
  { kind: 'android_action', action: 'notifications', label: 'Thông báo' },
  { kind: 'android_action', action: 'quick_settings', label: 'Cài đặt nhanh' },
  { kind: 'android_action', action: 'power', label: 'Menu nguồn' },
];

interface KvmKeymapGuideProps {
  customKeys?: Record<string, CustomKeyBinding>;
  learningSlot?: string;
  peerConnected?: boolean;
  onStartLearnDpad?: (slot: string) => void;
  onAssignPreset?: (slot: string, kind: string, action: string, label: string) => void;
  compact?: boolean;
}

export const KvmKeymapGuide: React.FC<KvmKeymapGuideProps> = ({
  customKeys = {},
  learningSlot = '',
  peerConnected = false,
  onStartLearnDpad,
  onAssignPreset,
  compact = false,
}) => {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: compact ? 8 : 12 }}>
      <div
        style={{
          display: 'grid',
          gridTemplateColumns: compact ? 'repeat(3, minmax(0, 1fr))' : 'repeat(3, minmax(0, 1fr))',
          gap: compact ? 6 : 8,
        }}
      >
        {KVM_KEYMAP_ENTRIES.map(([keyCombo, desc]) => (
          <div
            key={keyCombo}
            style={{
              padding: compact ? '6px 8px' : '8px 10px',
              borderRadius: 11,
              background: '#F6F4F0',
              border: '1px solid #E4E0D8',
              display: 'flex',
              flexDirection: 'column',
              gap: 2,
            }}
          >
            <span
              style={{
                fontSize: compact ? 10.5 : 11,
                fontWeight: 700,
                fontFamily: 'var(--font-mono)',
                color: '#0B0B0B',
              }}
            >
              {keyCombo}
            </span>
            <span style={{ fontSize: compact ? 10.5 : 11, color: '#5F5C57' }}>{desc}</span>
          </div>
        ))}
      </div>

      {!compact && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          <div
            style={{
              display: 'flex',
              alignItems: 'center',
              gap: 6,
              fontSize: 11,
              fontWeight: 700,
              color: learningSlot ? '#D95D24' : '#5F5C57',
              letterSpacing: '0.06em',
            }}
          >
            <Keyboard size={13} color="#D95D24" />
              <span>
                {learningSlot
                  ? `ĐANG HỌC CHO ${learningSlot} — Hãy bấm 1 nút trên D-Pad Android...`
                  : 'PHÍM TÙY CHỌN F8–F12 (TỰ THÊM HOẶC TỰ HỌC TỪ D-PAD)'}
              </span>
            </div>

            <div
              style={{
                display: 'grid',
                gridTemplateColumns: 'repeat(2, minmax(0, 1fr))',
                gap: 8,
              }}
            >
              {(['F8', 'F9', 'F10', 'F11', 'F12'] as const).map((slot) => {
              const cur = customKeys[slot] || { kind: 'unassigned', action: '', label: 'Chưa gán (Tự học D-Pad)' };
              const isLearning = learningSlot === slot;
              return (
                <div
                  key={slot}
                  style={{
                    padding: '9px 10px',
                    borderRadius: 12,
                    background: isLearning ? '#FFF4EE' : '#F6F4F0',
                    border: `1px solid ${isLearning ? '#D95D24' : '#E4E0D8'}`,
                    display: 'flex',
                    flexDirection: 'column',
                    gap: 6,
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6, minWidth: 0 }}>
                      <span style={{ fontFamily: 'var(--font-mono)', fontWeight: 700, fontSize: 11.5, color: '#D95D24' }}>
                        {slot}
                      </span>
                      <span
                        style={{
                          fontSize: 11,
                          fontWeight: 600,
                          color: '#0B0B0B',
                          overflow: 'hidden',
                          textOverflow: 'ellipsis',
                          whiteSpace: 'nowrap',
                        }}
                      >
                        {isLearning ? 'Chờ bấm nút D-Pad...' : cur.label}
                      </span>
                    </div>
                    <button
                      type="button"
                      disabled={!peerConnected}
                      onClick={() => onStartLearnDpad?.(slot)}
                      style={{
                        border: 'none',
                        borderRadius: 999,
                        padding: '3px 9px',
                        fontSize: 10,
                        fontWeight: 700,
                        background: isLearning ? '#D95D24' : '#0B0B0B',
                        color: '#FFFFFF',
                        cursor: peerConnected ? 'pointer' : 'not-allowed',
                        opacity: peerConnected ? 1 : 0.45,
                        flexShrink: 0,
                      }}
                    >
                      {isLearning ? 'Đang chờ...' : 'Học D-Pad'}
                    </button>
                  </div>

                  <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4 }}>
                    {F_CUSTOM_PRESETS.map((p) => {
                      const active = cur.kind === p.kind && cur.action === p.action;
                      return (
                        <button
                          key={p.action}
                          type="button"
                          disabled={!peerConnected}
                          onClick={() => onAssignPreset?.(slot, p.kind, p.action, p.label)}
                          style={{
                            border: '1px solid #E4E0D8',
                            borderRadius: 999,
                            padding: '2px 8px',
                            fontSize: 10,
                            background: active ? '#D95D24' : '#FFFFFF',
                            color: active ? '#FFFFFF' : '#0B0B0B',
                            cursor: peerConnected ? 'pointer' : 'not-allowed',
                            opacity: peerConnected ? 1 : 0.45,
                          }}
                        >
                          {p.label}
                        </button>
                      );
                    })}
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
};
