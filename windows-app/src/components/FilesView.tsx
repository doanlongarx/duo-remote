import React, { useRef, useState } from 'react';
import { ArrowDownLeft, ArrowUpRight, Check, FolderOpen, Trash2, Upload, X } from 'lucide-react';
import { DuoStrings } from '../i18n';
import { FileTransferItem, PeerInfo } from '../types';

interface FilesViewProps {
  t: DuoStrings;
  peer: PeerInfo | null;
  downloadsDir: string;
  transfers: FileTransferItem[];
  onPickAndSend: () => void;
  onDropFiles: (paths: string[]) => void;
  onOpenDownloads: () => void;
  onSelectDownloadsFolder?: () => void;
  onResetDownloadsFolder?: () => void;
  onOpenFile?: (filePath: string) => void;
  onRevealFile: (filePath: string) => void;
  onDeleteTransfers?: (ids: string[]) => void;
  onClearTransfers?: () => void;
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

export const FilesView: React.FC<FilesViewProps> = ({
  t,
  peer,
  downloadsDir,
  transfers,
  onPickAndSend,
  onDropFiles,
  onOpenDownloads,
  onSelectDownloadsFolder,
  onResetDownloadsFolder,
  onOpenFile,
  onRevealFile,
  onDeleteTransfers,
  onClearTransfers,
}) => {
  const [dragging, setDragging] = useState(false);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [selectionMode, setSelectionMode] = useState(false);
  const [slideSelectArmed, setSlideSelectArmed] = useState(false);
  const [slideAnchorIdx, setSlideAnchorIdx] = useState<number>(-1);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [statusNote, setStatusNote] = useState('');

  const listRef = useRef<HTMLDivElement | null>(null);
  const holdTimerRef = useRef<number | null>(null);
  const holdFiredRef = useRef(false);

  const focusTransferAt = (idx: number) => {
    const el = listRef.current?.querySelector<HTMLElement>(`[data-transfer-idx="${idx}"]`);
    el?.focus();
  };

  const exitSelectionMode = () => {
    setSelectionMode(false);
    setSlideSelectArmed(false);
    setSlideAnchorIdx(-1);
    setSelectedIds(new Set());
    setStatusNote('');
  };

  const enterSelectionModeAt = (idx: number, id: string) => {
    setSelectionMode(true);
    setSlideSelectArmed(true);
    setSlideAnchorIdx(idx);
    setSelectedIds((prev) => new Set(prev).add(id));
    setStatusNote('Đang trượt chọn nhiều tệp (↑/↓ để quét chọn · Enter chốt · Esc hủy)');
  };

  const sweepToIndex = (targetIdx: number) => {
    const anchor = slideAnchorIdx >= 0 ? slideAnchorIdx : targetIdx;
    const lo = Math.min(anchor, targetIdx);
    const hi = Math.max(anchor, targetIdx);
    const range = transfers.slice(lo, hi + 1).map((x) => x.id);
    setSelectedIds((prev) => new Set([...prev, ...range]));
  };

  const startHold = (idx: number, id: string) => {
    if (holdTimerRef.current) window.clearTimeout(holdTimerRef.current);
    holdFiredRef.current = false;
    holdTimerRef.current = window.setTimeout(() => {
      holdFiredRef.current = true;
      enterSelectionModeAt(idx, id);
    }, 460);
  };

  const cancelHold = () => {
    if (holdTimerRef.current) {
      window.clearTimeout(holdTimerRef.current);
      holdTimerRef.current = null;
    }
  };

  const handleRowActivate = (item: FileTransferItem) => {
    setSelectedId(item.id);
    if (item.localPath) {
      if (onOpenFile) onOpenFile(item.localPath);
      else onRevealFile(item.localPath);
    } else if (item.direction === 'incoming') {
      onOpenDownloads();
    }
  };

  const handleDrop = (ev: React.DragEvent<HTMLDivElement>) => {
    ev.preventDefault();
    setDragging(false);
    const paths: string[] = [];
    for (const file of Array.from(ev.dataTransfer.files)) {
      try {
        const p = window.duo?.getPathForFile(file);
        if (p) paths.push(p);
      } catch {
        // ignore
      }
    }
    if (paths.length > 0) onDropFiles(paths);
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0 }}>
      <div className="section-header-row">
        <div>
          <div className="editorial-kicker" style={{ marginBottom: 12 }}>
            <span className="tri-left" />
            <span>{t.filesKicker}</span>
            <span className="tri-right" />
          </div>
          <h1 className="editorial-headline">
            {t.filesHeadline1}
            <strong>{t.filesHeadlineBold1}</strong>
            {t.filesHeadline2}
            <strong>{t.filesHeadlineBold2}</strong>
          </h1>
        </div>
        <div className="editorial-index">
          <span>03</span>
          <span className="rule" />
          <span className="total">04</span>
        </div>
      </div>

      <div className="files-layout">
        <div
          className={`drop-zone ${dragging ? 'dragging' : ''}`}
          tabIndex={0}
          role="button"
          onKeyDown={(e) => {
            if (e.target !== e.currentTarget) return;
            if (e.key === 'Enter' || e.key === ' ') {
              e.preventDefault();
              if (peer) onPickAndSend();
            } else if (e.key === 'ArrowRight' && transfers.length > 0) {
              e.preventDefault();
              focusTransferAt(0);
            }
          }}
          onDragOver={(e) => {
            e.preventDefault();
            setDragging(true);
          }}
          onDragLeave={() => setDragging(false)}
          onDrop={handleDrop}
        >
          <button
            type="button"
            onClick={() => {
              if (peer) onPickAndSend();
              else setStatusNote('Chưa kết nối thiết bị — hãy kết nối ở mục 01 trước');
            }}
            title={t.selectFiles}
            style={{
              width: 68,
              height: 68,
              borderRadius: '50%',
              background: peer ? '#0A0A0A' : '#4A4742',
              color: '#FFFFFF',
              border: 'none',
              cursor: 'pointer',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            <Upload size={24} strokeWidth={1.6} />
          </button>
          <div style={{ fontSize: 17, fontWeight: 600 }}>{t.dropFilesHere}</div>
          <div style={{ fontSize: 12.5, color: 'var(--ink-secondary)', maxWidth: 280, lineHeight: 1.5 }}>
            {peer
              ? `Monitor #${peer.displaySlot} (${peer.deviceName} · ${peer.remoteIp})`
              : 'LAN · USB 0ms · Direct P2P · Global WAN'}
          </div>

          <div style={{ display: 'flex', flexWrap: 'wrap', justifyContent: 'center', gap: 8, marginTop: 8 }}>
            <button
              className="btn-pill btn-dark"
              onClick={() => {
                if (peer) onPickAndSend();
                else setStatusNote('Chưa kết nối thiết bị — hãy kết nối ở mục 01 trước');
              }}
            >
              {t.selectFiles}
            </button>
            <button className="btn-pill btn-ghost" onClick={onOpenDownloads}>
              <FolderOpen size={14} />
              <span>{t.downloadsBtn}</span>
            </button>
            {onSelectDownloadsFolder && (
              <button className="btn-pill btn-light" onClick={onSelectDownloadsFolder}>
                <span>Đổi thư mục lưu</span>
              </button>
            )}
            {onResetDownloadsFolder && !downloadsDir.replace(/\\/g, '/').endsWith('Downloads/DUO') && (
              <button className="btn-pill btn-light" onClick={onResetDownloadsFolder}>
                <span>Mặc định Downloads</span>
              </button>
            )}
          </div>

          <div style={{ fontSize: 11, color: 'var(--ink-muted)', marginTop: 8, wordBreak: 'break-all' }}>
            {t.savedTo} {downloadsDir}
          </div>
        </div>

        <div className="transfer-list" ref={listRef}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 4, gap: 8 }}>
            <div>
              <span style={{ fontSize: 13.5, fontWeight: 600 }}>{t.transferActivity}</span>
              <div style={{ fontSize: 11, color: statusNote ? 'var(--accent)' : 'var(--ink-muted)' }}>
                {statusNote ||
                  (transfers.length > 0
                    ? 'Enter/Click: Mở tệp · Giữ OK / Nhấn giữ: Hiện ✕ & trượt ↑/↓ chọn nhiều tệp xóa'
                    : '')}
              </div>
            </div>
            <span style={{ fontSize: 11.5, color: 'var(--ink-muted)', fontVariantNumeric: 'tabular-nums' }}>
              {transfers.length} {t.itemsCount}
            </span>
          </div>

          {selectionMode && transfers.length > 0 && (
            <div
              style={{
                display: 'flex',
                flexWrap: 'wrap',
                gap: 6,
                padding: 8,
                borderRadius: 12,
                background: '#FFF4EE',
                border: '1px solid rgba(217, 93, 36, 0.45)',
                marginBottom: 4,
              }}
            >
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ height: 30, padding: '0 10px', fontSize: 11.5 }}
                onClick={() => {
                  setSlideSelectArmed(false);
                  if (selectedIds.size >= transfers.length) setSelectedIds(new Set());
                  else setSelectedIds(new Set(transfers.map((x) => x.id)));
                }}
              >
                {selectedIds.size >= transfers.length ? 'Bỏ chọn hết' : 'Chọn tất cả'}
              </button>
              <button
                type="button"
                className="btn-pill btn-accent"
                disabled={selectedIds.size === 0}
                style={{ height: 30, padding: '0 12px', fontSize: 11.5, fontWeight: 700 }}
                onClick={() => {
                  const ids = Array.from(selectedIds);
                  exitSelectionMode();
                  onDeleteTransfers?.(ids);
                }}
              >
                <Trash2 size={12} />
                <span>Xóa đã chọn ({selectedIds.size})</span>
              </button>
              <button
                type="button"
                className="btn-pill btn-dark"
                style={{ height: 30, padding: '0 12px', fontSize: 11.5, fontWeight: 700 }}
                onClick={() => {
                  exitSelectionMode();
                  onClearTransfers?.();
                }}
              >
                <span>Xóa toàn bộ</span>
              </button>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ height: 30, padding: '0 10px', fontSize: 11.5 }}
                onClick={exitSelectionMode}
              >
                <span>Hủy</span>
              </button>
            </div>
          )}

          {transfers.length === 0 ? (
            <div
              style={{
                flex: 1,
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                color: 'var(--ink-muted)',
                fontSize: 13,
              }}
            >
              {t.noTransfersYet}
            </div>
          ) : (
            transfers.map((item, idx) => {
              const pct = item.size > 0 ? Math.min(100, Math.round((item.transferred / item.size) * 100)) : 0;
              const isChecked = selectedIds.has(item.id);
              const isSelected = isChecked || selectedId === item.id;
              return (
                <div
                  key={item.id}
                  data-transfer-idx={idx}
                  tabIndex={0}
                  role="button"
                  aria-selected={isSelected}
                  className={`transfer-row ${isSelected ? 'selected' : ''}`}
                  onMouseDown={(e) => {
                    if (e.button === 0) startHold(idx, item.id);
                  }}
                  onMouseUp={cancelHold}
                  onMouseLeave={cancelHold}
                  onTouchStart={() => startHold(idx, item.id)}
                  onTouchEnd={cancelHold}
                  onTouchCancel={cancelHold}
                  onClick={() => {
                    if (holdFiredRef.current) {
                      holdFiredRef.current = false;
                      return;
                    }
                    if (selectionMode) {
                      if (slideSelectArmed) {
                        setSlideSelectArmed(false);
                        setStatusNote(`Đã chốt chọn ${selectedIds.size} tệp`);
                      } else {
                        setSelectedIds((prev) => {
                          const next = new Set(prev);
                          if (next.has(item.id)) next.delete(item.id);
                          else next.add(item.id);
                          return next;
                        });
                      }
                    } else {
                      handleRowActivate(item);
                    }
                  }}
                  onKeyUp={(e) => {
                    if (e.key === 'Enter' || e.key === ' ') cancelHold();
                  }}
                  onKeyDown={(e) => {
                    if (e.key === 'Escape' && selectionMode) {
                      e.preventDefault();
                      exitSelectionMode();
                      return;
                    }
                    if (e.key === 'ArrowDown') {
                      e.preventDefault();
                      const next = Math.min(transfers.length - 1, idx + 1);
                      if (selectionMode && (slideSelectArmed || e.shiftKey)) sweepToIndex(next);
                      focusTransferAt(next);
                    } else if (e.key === 'ArrowUp') {
                      e.preventDefault();
                      const prev = Math.max(0, idx - 1);
                      if (selectionMode && (slideSelectArmed || e.shiftKey)) sweepToIndex(prev);
                      focusTransferAt(prev);
                    } else if ((e.key === 'Enter' || e.key === ' ') && e.target === e.currentTarget) {
                      e.preventDefault();
                      if (!e.repeat) startHold(idx, item.id);
                      else return;
                    }
                  }}
                >
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
                      {selectionMode ? (
                        <span
                          style={{
                            width: 24,
                            height: 24,
                            borderRadius: '50%',
                            background: isChecked ? '#D95D24' : '#FFFFFF',
                            color: '#FFFFFF',
                            border: `1.5px solid ${isChecked ? '#D95D24' : 'var(--border-hairline)'}`,
                            display: 'inline-flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            flexShrink: 0,
                          }}
                        >
                          {isChecked && <Check size={13} />}
                        </span>
                      ) : (
                        <span
                          style={{
                            width: 28,
                            height: 28,
                            borderRadius: '50%',
                            background: item.direction === 'outgoing' ? '#0B0B0B' : '#FFFFFF',
                            color: item.direction === 'outgoing' ? '#FFFFFF' : '#0B0B0B',
                            border: '1px solid var(--border-hairline)',
                            display: 'inline-flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            flexShrink: 0,
                          }}
                        >
                          {item.direction === 'outgoing' ? <ArrowUpRight size={14} /> : <ArrowDownLeft size={14} />}
                        </span>
                      )}
                      <div style={{ minWidth: 0 }}>
                        <div
                          style={{
                            fontSize: 13,
                            fontWeight: 600,
                            overflow: 'hidden',
                            textOverflow: 'ellipsis',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          {item.name}
                        </div>
                        <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)', fontVariantNumeric: 'tabular-nums' }}>
                          {item.direction === 'outgoing' ? 'Windows → Android' : 'Android → Windows'} ·{' '}
                          {formatBytes(item.transferred)} / {formatBytes(item.size)}
                          {item.speedBps > 0 && ` · ${formatBytes(item.speedBps)}/s`}
                        </div>
                      </div>
                    </div>

                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                      <span
                        style={{
                          fontSize: 11.5,
                          fontWeight: 600,
                          color: item.status === 'error' ? '#C0392B' : item.status === 'done' ? 'var(--accent)' : 'var(--ink-primary)',
                        }}
                      >
                        {item.status === 'done' ? t.doneLabel : item.status === 'error' ? t.failedLabel : `${pct}%`}
                      </span>
                      {selectionMode ? (
                        <button
                          type="button"
                          className="btn-pill btn-accent"
                          title="Xóa tệp"
                          style={{ width: 28, height: 28, padding: 0, borderRadius: '50%' }}
                          onClick={(e) => {
                            e.stopPropagation();
                            onDeleteTransfers?.([item.id]);
                            if (transfers.length <= 1) exitSelectionMode();
                          }}
                        >
                          <X size={13} />
                        </button>
                      ) : (
                        item.status === 'done' &&
                        item.localPath && (
                          <button
                            className="btn-pill btn-light"
                            style={{ height: 28, padding: '0 10px', fontSize: 11 }}
                            onClick={(e) => {
                              e.stopPropagation();
                              onRevealFile(item.localPath);
                            }}
                          >
                            {t.revealBtn}
                          </button>
                        )
                      )}
                    </div>
                  </div>
                  <div className="progress-track">
                    <div className="progress-fill" style={{ width: `${item.status === 'done' ? 100 : pct}%` }} />
                  </div>
                </div>
              );
            })
          )}
        </div>
      </div>
    </div>
  );
};
