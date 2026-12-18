import React, { useRef, useState } from 'react';
import { ArrowDownLeft, ArrowUpRight, FolderOpen, Upload } from 'lucide-react';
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
  onRevealFile: (filePath: string) => void;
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
  onRevealFile,
}) => {
  const [dragging, setDragging] = useState(false);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const listRef = useRef<HTMLDivElement | null>(null);

  const focusTransferAt = (idx: number) => {
    const el = listRef.current?.querySelector<HTMLElement>(`[data-transfer-idx="${idx}"]`);
    el?.focus();
  };

  const handleRowActivate = (item: FileTransferItem) => {
    setSelectedId(item.id);
    if (item.localPath) {
      onRevealFile(item.localPath);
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
          onDragOver={(e) => {
            e.preventDefault();
            setDragging(true);
          }}
          onDragLeave={() => setDragging(false)}
          onDrop={handleDrop}
        >
          <div
            style={{
              width: 68,
              height: 68,
              borderRadius: '50%',
              background: '#0A0A0A',
              color: '#FFFFFF',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            <Upload size={24} strokeWidth={1.6} />
          </div>
          <div style={{ fontSize: 17, fontWeight: 600 }}>{t.dropFilesHere}</div>
          <div style={{ fontSize: 12.5, color: 'var(--ink-secondary)', maxWidth: 280, lineHeight: 1.5 }}>
            {peer
              ? `Monitor #${peer.displaySlot} (${peer.deviceName} · ${peer.remoteIp})`
              : 'LAN · USB 0ms · Direct P2P · Global WAN'}
          </div>

          <div style={{ display: 'flex', gap: 10, marginTop: 8 }}>
            <button className="btn-pill btn-dark" disabled={!peer} onClick={onPickAndSend}>
              {t.selectFiles}
            </button>
            <button className="btn-pill btn-ghost" onClick={onOpenDownloads}>
              <FolderOpen size={14} />
              <span>{t.downloadsBtn}</span>
            </button>
          </div>

          <div style={{ fontSize: 11, color: 'var(--ink-muted)', marginTop: 8, wordBreak: 'break-all' }}>
            {t.savedTo} {downloadsDir}
          </div>
        </div>

        <div className="transfer-list" ref={listRef}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 4 }}>
            <span style={{ fontSize: 13.5, fontWeight: 600 }}>{t.transferActivity}</span>
            <span style={{ fontSize: 11.5, color: 'var(--ink-muted)', fontVariantNumeric: 'tabular-nums' }}>
              {transfers.length} {t.itemsCount}
            </span>
          </div>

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
              const isSelected = selectedId === item.id;
              return (
                <div
                  key={item.id}
                  data-transfer-idx={idx}
                  tabIndex={0}
                  role="button"
                  aria-selected={isSelected}
                  className={`transfer-row ${isSelected ? 'selected' : ''}`}
                  onClick={() => handleRowActivate(item)}
                  onKeyDown={(e) => {
                    if (e.key === 'ArrowDown') {
                      e.preventDefault();
                      focusTransferAt(Math.min(transfers.length - 1, idx + 1));
                    } else if (e.key === 'ArrowUp') {
                      e.preventDefault();
                      focusTransferAt(Math.max(0, idx - 1));
                    } else if (e.key === 'Enter' || e.key === ' ') {
                      e.preventDefault();
                      handleRowActivate(item);
                    }
                  }}
                >
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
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

                    <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexShrink: 0 }}>
                      <span
                        style={{
                          fontSize: 11.5,
                          fontWeight: 600,
                          color: item.status === 'error' ? '#C0392B' : item.status === 'done' ? 'var(--accent)' : 'var(--ink-primary)',
                        }}
                      >
                        {item.status === 'done' ? t.doneLabel : item.status === 'error' ? t.failedLabel : `${pct}%`}
                      </span>
                      {item.status === 'done' && item.localPath && (
                        <button
                          className="btn-pill btn-light"
                          style={{ height: 28, padding: '0 10px', fontSize: 11 }}
                          onClick={(e) => {
                            e.stopPropagation();
                            handleRowActivate(item);
                          }}
                        >
                          {t.revealBtn}
                        </button>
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
