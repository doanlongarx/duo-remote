import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowDown,
  ArrowDownLeft,
  ArrowUp,
  ArrowUpRight,
  Bluetooth,
  Check,
  Copy,
  FolderOpen,
  Laptop,
  Package,
  RefreshCw,
  Scissors,
  Send,
  Share2,
  Smartphone,
  Trash2,
  Upload,
  X,
} from 'lucide-react';
import { DuoStrings } from '../i18n';
import { BluetoothTarget, DiscoveredAndroidDevice, FileTransferItem, PeerInfo } from '../types';
import { SendAppModal } from './SendAppModal';

interface FilesViewProps {
  t: DuoStrings;
  peer: PeerInfo | null;
  peers: PeerInfo[];
  discoveredDevices: DiscoveredAndroidDevice[];
  downloadsDir: string;
  transfers: FileTransferItem[];
  onPickAndSend: () => void;
  onPickAndSendToPeers?: (targetPeerIds: string[]) => void;
  onDropFiles: (paths: string[], targetPeerIds?: string[]) => void;
  onOpenDownloads: () => void;
  onSelectDownloadsFolder?: () => void;
  onResetDownloadsFolder?: () => void;
  onOpenFile?: (filePath: string) => void;
  onRevealFile: (filePath: string) => void;
  onShareFileNearby?: (filePath: string) => void;
  onSendFileViaBluetooth?: (filePath: string, btAddress?: string) => void;
  onPickAndSendBluetooth?: (btAddress?: string, btName?: string) => void;
  onOpenSendInstaller?: () => void;
  onPushInstallerToBtTarget?: (bt: BluetoothTarget) => void;
  onCopyFilesClipboard?: (filePaths: string[], mode: 'copy' | 'cut') => Promise<{ ok: boolean; count: number; error?: string }>;
  onResumeTransfer?: (id: string) => void;
  onDeleteTransfers?: (ids: string[]) => void;
  onClearTransfers?: () => void;
}

type FileSortKey = 'name' | 'date' | 'type' | 'size';

function getFileExtType(name: string): string {
  const dot = name.lastIndexOf('.');
  if (dot <= 0 || dot === name.length - 1) return '';
  return name.slice(dot + 1).toLowerCase();
}

function getAppPackageBadge(name: string): string | null {
  const ext = getFileExtType(name);
  if (ext === 'apk' || ext === 'apks' || ext === 'xapk' || ext === 'apkm' || ext === 'aab') {
    return ext.toUpperCase();
  }
  return null;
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
  peers,
  discoveredDevices,
  downloadsDir,
  transfers,
  onPickAndSend,
  onPickAndSendToPeers,
  onDropFiles,
  onOpenDownloads,
  onSelectDownloadsFolder,
  onResetDownloadsFolder,
  onOpenFile,
  onRevealFile,
  onShareFileNearby,
  onSendFileViaBluetooth,
  onPickAndSendBluetooth,
  onOpenSendInstaller,
  onPushInstallerToBtTarget,
  onCopyFilesClipboard,
  onResumeTransfer,
  onDeleteTransfers,
  onClearTransfers,
}) => {
  const [dragging, setDragging] = useState(false);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [selectionMode, setSelectionMode] = useState(false);
  const [slideSelectArmed, setSlideSelectArmed] = useState(false);
  const [slideAnchorIdx, setSlideAnchorIdx] = useState<number>(-1);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [selectedTargetIds, setSelectedTargetIds] = useState<Set<string>>(new Set());
  const [btDevices, setBtDevices] = useState<BluetoothTarget[]>([]);
  const [scanningBt, setScanningBt] = useState(false);
  const [showWaitingBtFiles, setShowWaitingBtFiles] = useState(false);
  const [contextMenu, setContextMenu] = useState<{ x: number; y: number; item: FileTransferItem } | null>(null);
  const [statusNote, setStatusNote] = useState('');
  const [showSendAppModal, setShowSendAppModal] = useState(false);
  const [sortBy, setSortBy] = useState<FileSortKey>('date');
  const [sortAsc, setSortAsc] = useState(false);

  const sortedTransfers = useMemo(() => {
    const arr = [...transfers];
    const dir = sortAsc ? 1 : -1;
    arr.sort((a, b) => {
      let cmp = 0;
      switch (sortBy) {
        case 'name':
          cmp = (a.name || '').localeCompare(b.name || '', undefined, { sensitivity: 'base' });
          break;
        case 'type':
          cmp = getFileExtType(a.name || '').localeCompare(getFileExtType(b.name || ''), undefined, { sensitivity: 'base' });
          break;
        case 'size':
          cmp = (a.size || 0) - (b.size || 0);
          break;
        case 'date':
        default:
          cmp = (a.createdAt || 0) - (b.createdAt || 0);
          break;
      }
      if (cmp === 0) {
        return (a.name || '').localeCompare(b.name || '', undefined, { sensitivity: 'base' });
      }
      return cmp * dir;
    });
    return arr;
  }, [transfers, sortBy, sortAsc]);

  const handleSortClick = (key: FileSortKey) => {
    if (sortBy === key) {
      setSortAsc((prev) => !prev);
    } else {
      setSortBy(key);
      setSortAsc(key === 'name' || key === 'type');
    }
  };

  const listRef = useRef<HTMLDivElement | null>(null);
  const holdTimerRef = useRef<number | null>(null);
  const holdFiredRef = useRef(false);

  const duoTargets = useMemo(() => {
    const out: Array<{ id: string; name: string; ip: string; os: 'android' | 'windows'; slot: number; connected: boolean }> = [];
    for (const p of peers) {
      out.push({ id: p.peerId, name: p.deviceName, ip: p.remoteIp, os: p.os, slot: p.displaySlot, connected: true });
    }
    if (out.length === 0 && peer) {
      out.push({ id: peer.peerId, name: peer.deviceName, ip: peer.remoteIp, os: peer.os, slot: peer.displaySlot, connected: true });
    }
    return out;
  }, [peers, peer]);

  const nonDuoDiscovered = useMemo(
    () => discoveredDevices.filter((d) => !d.duoInstalled && d.online && !duoTargets.some((tItem) => tItem.ip === d.ip)),
    [discoveredDevices, duoTargets]
  );

  useEffect(() => {
    if (!contextMenu) return;
    const close = () => setContextMenu(null);
    window.addEventListener('click', close);
    return () => window.removeEventListener('click', close);
  }, [contextMenu]);

  useEffect(() => {
    void window.duo?.getCachedBluetoothDevices?.().then((list) => {
      if (Array.isArray(list)) setBtDevices(list);
    });
  }, []);

  const refreshBluetoothList = async () => {
    setScanningBt(true);
    try {
      const list = await window.duo?.scanBluetoothDevices?.();
      if (Array.isArray(list)) setBtDevices(list);
    } finally {
      setScanningBt(false);
    }
  };

  const toggleTargetPeer = (peerId: string) => {
    setSelectedTargetIds((prev) => {
      const next = new Set(prev);
      if (next.has(peerId)) next.delete(peerId);
      else next.add(peerId);
      return next;
    });
  };

  const resolvedBatchTargets = (): string[] => {
    const checked = Array.from(selectedTargetIds).filter((id) => duoTargets.some((d) => d.id === id));
    if (checked.length > 0) return checked;
    if (peer) return [peer.peerId];
    return duoTargets.map((d) => d.id);
  };

  const triggerSendFiles = () => {
    const targets = resolvedBatchTargets();
    if (targets.length === 0) {
      setStatusNote('Chưa kết nối thiết bị DUO — dùng Bluetooth lân cận hoặc kết nối mục 01');
      return;
    }
    if (onPickAndSendToPeers && peers.length > 0) {
      onPickAndSendToPeers(targets);
    } else {
      onPickAndSend();
    }
  };

  const handleClipboardAction = async (item: FileTransferItem, mode: 'copy' | 'cut') => {
    if (!item.localPath || !onCopyFilesClipboard) return;
    const res = await onCopyFilesClipboard([item.localPath], mode);
    if (res.ok) {
      setStatusNote(
        mode === 'cut'
          ? `Đã cắt "${item.name}" vào Clipboard Windows (Ctrl+V để di chuyển)`
          : `Đã sao chép "${item.name}" vào Clipboard Windows (Ctrl+V để dán)`
      );
    } else {
      setStatusNote(res.error || 'Không thể thao tác Clipboard');
    }
  };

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
    const range = sortedTransfers.slice(lo, hi + 1).map((x) => x.id);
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
    if (paths.length > 0) onDropFiles(paths, resolvedBatchTargets());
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
            onClick={triggerSendFiles}
            title={t.selectFiles}
            style={{
              width: 60,
              height: 60,
              borderRadius: '50%',
              background: duoTargets.length > 0 ? '#0A0A0A' : '#4A4742',
              color: '#FFFFFF',
              border: 'none',
              cursor: 'pointer',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            <Upload size={22} strokeWidth={1.6} />
          </button>
          <div style={{ fontSize: 16, fontWeight: 600 }}>{t.dropFilesHere}</div>
          <div style={{ fontSize: 12, color: 'var(--ink-secondary)', maxWidth: 320, lineHeight: 1.45 }}>
            {duoTargets.length > 0
              ? `${duoTargets.length} thiết bị DUO sẵn sàng · LAN · USB 0ms · Direct P2P`
              : 'LAN · USB 0ms · Direct P2P · Bluetooth / Nearby'}
          </div>

          <div style={{ display: 'flex', flexWrap: 'wrap', justifyContent: 'center', gap: 6, marginTop: 4 }}>
            <button className="btn-pill btn-dark" onClick={triggerSendFiles}>
              {selectedTargetIds.size > 0
                ? `Gửi tới ${selectedTargetIds.size} máy DUO`
                : t.selectFiles}
            </button>
            <button
              type="button"
              className="btn-pill btn-accent"
              onClick={() => setShowSendAppModal(true)}
              title="Gửi App (APK / APKS / XAPK / APKM / AAB) — tự trích xuất & mở cài đặt trên thiết bị nhận"
            >
              <Package size={14} />
              <span>Gửi App</span>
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

          {/* Left Panel Target Device Lists: DUO Peers (single or multi-select) + Non-DUO / Bluetooth Devices */}
          <div
            style={{
              width: '100%',
              marginTop: 10,
              paddingTop: 10,
              borderTop: '1px solid var(--border-hairline)',
              display: 'flex',
              flexDirection: 'column',
              gap: 8,
              textAlign: 'left',
              maxHeight: 230,
              overflowY: 'auto',
            }}
          >
            {/* 1. Devices with DUO installed */}
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6 }}>
              <span style={{ fontSize: 11, fontWeight: 700, color: 'var(--ink-secondary)', textTransform: 'uppercase' }}>
                Thiết bị có DUO ({duoTargets.length})
              </span>
              {duoTargets.length > 1 && (
                <button
                  type="button"
                  className="btn-pill btn-light"
                  style={{ height: 22, padding: '0 8px', fontSize: 10.5 }}
                  onClick={() => {
                    if (selectedTargetIds.size >= duoTargets.length) setSelectedTargetIds(new Set());
                    else setSelectedTargetIds(new Set(duoTargets.map((d) => d.id)));
                  }}
                >
                  {selectedTargetIds.size >= duoTargets.length ? 'Bỏ chọn tất cả' : 'Chọn tất cả'}
                </button>
              )}
            </div>

            {duoTargets.map((d) => {
              const checked = selectedTargetIds.has(d.id);
              return (
                <div
                  key={d.id}
                  className={`duo-file-target-row${checked ? ' checked' : ''}`}
                  onClick={() => toggleTargetPeer(d.id)}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    gap: 8,
                    padding: '6px 9px',
                    borderRadius: 10,
                    background: checked ? '#FFF4EE' : '#FAF8F5',
                    border: checked ? '1.2px solid #D95D24' : '1px solid #E4E0D8',
                    cursor: 'pointer',
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0, flex: 1 }}>
                    <span
                      className={`duo-file-target-check${checked ? ' checked' : ''}`}
                      style={{
                        width: 16,
                        height: 16,
                        borderRadius: 5,
                        background: checked ? '#D95D24' : '#FFFFFF',
                        border: checked ? 'none' : '1px solid #CFC9BE',
                        color: '#FFFFFF',
                        display: 'inline-flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        flexShrink: 0,
                      }}
                    >
                      {checked && <Check size={11} strokeWidth={3} />}
                    </span>
                    {d.os === 'windows' ? <Laptop size={13} /> : <Smartphone size={13} color="#D95D24" />}
                    <div style={{ minWidth: 0 }}>
                      <div style={{ fontSize: 11.5, fontWeight: 700, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        #{d.slot} · {d.name}
                      </div>
                      <div style={{ fontSize: 10, color: 'var(--ink-muted)', fontFamily: 'var(--font-mono)' }}>{d.ip}</div>
                    </div>
                  </div>
                  <button
                    type="button"
                    className="btn-pill btn-dark"
                    style={{ height: 24, padding: '0 9px', fontSize: 10.5 }}
                    onClick={(e) => {
                      e.stopPropagation();
                      if (onPickAndSendToPeers && peers.length > 0) onPickAndSendToPeers([d.id]);
                      else onPickAndSend();
                    }}
                  >
                    <Send size={10} />
                    <span>Gửi</span>
                  </button>
                </div>
              );
            })}

            {/* 2. Non-DUO / Nearby Bluetooth targets */}
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6, marginTop: 4 }}>
              <span style={{ fontSize: 11, fontWeight: 700, color: 'var(--ink-secondary)', textTransform: 'uppercase' }}>
                Thiết bị ngoài DUO / Bluetooth ({btDevices.length + nonDuoDiscovered.length})
              </span>
              <div style={{ display: 'flex', gap: 4 }}>
                <button
                  type="button"
                  className="btn-pill btn-light"
                  style={{ height: 22, padding: '0 8px', fontSize: 10 }}
                  disabled={scanningBt}
                  onClick={() => void refreshBluetoothList()}
                >
                  <RefreshCw size={10} />
                  <span>{scanningBt ? '...' : 'Quét BT'}</span>
                </button>
                {onOpenSendInstaller && (
                  <button
                    type="button"
                    className="btn-pill btn-accent"
                    style={{ height: 22, padding: '0 8px', fontSize: 10 }}
                    onClick={onOpenSendInstaller}
                  >
                    <Send size={10} />
                    <span>Đẩy cài DUO</span>
                  </button>
                )}
              </div>
            </div>

            {btDevices.length === 0 && nonDuoDiscovered.length === 0 ? (
              <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                {onPickAndSendBluetooth && (
                  <button
                    type="button"
                    className="btn-pill btn-light"
                    style={{ height: 28, padding: '0 10px', fontSize: 11 }}
                    onClick={() => onPickAndSendBluetooth()}
                  >
                    <Bluetooth size={12} color="#D95D24" />
                    <span>Gửi tệp qua Bluetooth</span>
                  </button>
                )}
              </div>
            ) : (
              (() => {
                const readyBt = btDevices.filter((b) => b.ready);
                const waitingBt = btDevices.filter((b) => !b.ready);
                const renderBtRow = (bt: BluetoothTarget, isReady: boolean) => (
                  <div
                    key={bt.id}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      gap: 6,
                      padding: '6px 9px',
                      borderRadius: 10,
                      background: isReady ? '#FFF5EF' : '#ECEAE5',
                      border: isReady ? '1.25px solid rgba(217, 93, 36, 0.55)' : '1px solid #DCD9D2',
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0, flex: 1 }}>
                      {bt.deviceType === 'windows' ? (
                        <Laptop size={13} color={isReady ? '#D95D24' : '#7A766E'} />
                      ) : (
                        <Smartphone size={13} color={isReady ? '#D95D24' : '#7A766E'} />
                      )}
                      <div style={{ minWidth: 0 }}>
                        <div style={{ fontSize: 11.5, fontWeight: 600, color: isReady ? '#0B0B0B' : '#5A5751', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                          {bt.name}
                        </div>
                        <div style={{ fontSize: 9.5, color: isReady ? '#D95D24' : '#8E8A82', fontFamily: 'var(--font-mono)' }}>
                          {isReady ? 'Sẵn sàng' : 'Không sẵn sàng'} · {bt.address}
                        </div>
                      </div>
                    </div>
                    <div style={{ display: 'flex', gap: 4 }}>
                      {onPickAndSendBluetooth && (
                        <button
                          type="button"
                          className="btn-pill btn-light"
                          style={{ height: 24, padding: '0 8px', fontSize: 10 }}
                          onClick={() => onPickAndSendBluetooth(bt.address, bt.name)}
                          title={`Đẩy thẳng tệp qua Bluetooth OBEX tới ${bt.name}`}
                        >
                          <Bluetooth size={10} />
                          <span>Tệp BT</span>
                        </button>
                      )}
                      {(onPushInstallerToBtTarget || onOpenSendInstaller) && (
                        <button
                          type="button"
                          className="btn-pill"
                          style={{
                            height: 24,
                            padding: '0 8px',
                            fontSize: 10,
                            background: isReady ? '#D95D24' : '#8E8A82',
                            color: isReady ? '#0B0B0B' : '#FFFFFF',
                            border: 'none',
                          }}
                          onClick={() => {
                            if (onPushInstallerToBtTarget) onPushInstallerToBtTarget(bt);
                            else onOpenSendInstaller?.();
                          }}
                          title={`Đẩy thẳng bộ cài DUO qua Bluetooth OBEX tới ${bt.name}`}
                        >
                          <span>Cài DUO</span>
                        </button>
                      )}
                    </div>
                  </div>
                );
                return (
                  <>
                    {readyBt.slice(0, 6).map((bt) => renderBtRow(bt, true))}
                    {waitingBt.length > 0 && (
                      <div style={{ borderRadius: 10, background: '#F2F1EE', border: '1px solid #E2DFD8', overflow: 'hidden' }}>
                        <button
                          type="button"
                          onClick={() => setShowWaitingBtFiles((v) => !v)}
                          style={{
                            width: '100%',
                            padding: '6px 9px',
                            border: 'none',
                            background: 'transparent',
                            display: 'flex',
                            alignItems: 'center',
                            justifyContent: 'space-between',
                            cursor: 'pointer',
                            fontSize: 10.5,
                            fontWeight: 600,
                            color: '#7A766E',
                          }}
                        >
                          <span>Danh sách chờ Bluetooth ({waitingBt.length})</span>
                          <span>{showWaitingBtFiles ? 'Thu gọn' : 'Mở xem'}</span>
                        </button>
                        {showWaitingBtFiles && (
                          <div style={{ display: 'flex', flexDirection: 'column', gap: 5, padding: '0 6px 6px' }}>
                            {waitingBt.map((bt) => renderBtRow(bt, false))}
                          </div>
                        )}
                      </div>
                    )}
                  </>
                );
              })()
            )}
          </div>

          <div style={{ fontSize: 11, color: 'var(--ink-muted)', marginTop: 4, wordBreak: 'break-all' }}>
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

          {transfers.length > 0 && (
            <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap', marginBottom: 4 }}>
              <span style={{ fontSize: 10.5, color: 'var(--ink-muted)', fontWeight: 600 }}>Sắp xếp:</span>
              {([
                { key: 'name', label: 'Name' },
                { key: 'date', label: 'Date modified' },
                { key: 'type', label: 'Type' },
                { key: 'size', label: 'Size' },
              ] as Array<{ key: FileSortKey; label: string }>).map((opt) => {
                const active = sortBy === opt.key;
                return (
                  <button
                    key={opt.key}
                    type="button"
                    className={`btn-pill ${active ? 'btn-accent' : 'btn-light'}`}
                    style={{ height: 24, padding: '0 9px', fontSize: 10.5, gap: 4 }}
                    onClick={() => handleSortClick(opt.key)}
                  >
                    <span>{opt.label}</span>
                    {active && (sortAsc ? <ArrowUp size={10} /> : <ArrowDown size={10} />)}
                  </button>
                );
              })}
            </div>
          )}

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
            sortedTransfers.map((item, idx) => {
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
                  onContextMenu={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    cancelHold();
                    setSelectedId(item.id);
                    setContextMenu({ x: e.clientX, y: e.clientY, item });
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
                      const next = Math.min(sortedTransfers.length - 1, idx + 1);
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
                            display: 'flex',
                            alignItems: 'center',
                            gap: 6,
                            fontSize: 13,
                            fontWeight: 600,
                            overflow: 'hidden',
                            textOverflow: 'ellipsis',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {item.name}
                          </span>
                          {(() => {
                            const appBadge = getAppPackageBadge(item.name);
                            if (!appBadge) return null;
                            return (
                              <span
                                style={{
                                  flexShrink: 0,
                                  padding: '1px 6px',
                                  borderRadius: 6,
                                  fontSize: 10,
                                  fontWeight: 700,
                                  background: appBadge === 'AAB' ? 'rgba(136,136,136,0.18)' : 'rgba(217,93,36,0.14)',
                                  color: appBadge === 'AAB' ? 'var(--ink-secondary)' : 'var(--accent)',
                                }}
                              >
                                {appBadge}
                              </span>
                            );
                          })()}
                        </div>
                        <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)', fontVariantNumeric: 'tabular-nums' }}>
                          {item.direction === 'outgoing' ? 'Windows → Android' : 'Android → Windows'} ·{' '}
                          {formatBytes(item.transferred)} / {formatBytes(item.size)}
                          {item.speedBps > 0 && ` · ${formatBytes(item.speedBps)}/s`}
                        </div>
                      </div>
                    </div>

                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                      {(item.status === 'paused' || item.status === 'error') && onResumeTransfer && (
                        <button
                          type="button"
                          className="btn-pill btn-accent"
                          title="Tiếp tục truyền từ đoạn đang dừng"
                          style={{ height: 24, padding: '0 9px', fontSize: 10.5, fontWeight: 700, gap: 4 }}
                          onClick={(e) => {
                            e.stopPropagation();
                            onResumeTransfer(item.id);
                          }}
                        >
                          <RefreshCw size={11} />
                          <span>Tiếp tục</span>
                        </button>
                      )}
                      <span
                        style={{
                          fontSize: 11.5,
                          fontWeight: 600,
                          color:
                            item.status === 'error'
                              ? '#C0392B'
                              : item.status === 'done' || item.status === 'paused'
                                ? 'var(--accent)'
                                : 'var(--ink-primary)',
                        }}
                      >
                        {item.status === 'done'
                          ? t.doneLabel
                          : item.status === 'paused'
                            ? `Chờ mạng ${pct}%`
                            : item.status === 'error'
                              ? t.failedLabel
                              : `${pct}%`}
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
                          <div style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
                            {onShareFileNearby && (
                              <button
                                className="btn-pill btn-light"
                                style={{ height: 28, padding: '0 9px', fontSize: 11 }}
                                title="Chia sẻ tới ứng dụng khác / Nearby Sharing"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  onShareFileNearby(item.localPath);
                                }}
                              >
                                <Share2 size={11} />
                                <span>Chia sẻ</span>
                              </button>
                            )}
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
                          </div>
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

      {showSendAppModal && (
        <SendAppModal
          peers={peers}
          selectedTargetIds={Array.from(selectedTargetIds)}
          onClose={() => setShowSendAppModal(false)}
          onSendLocalAppPaths={(filePaths, targetPeerIds) => {
            onDropFiles(filePaths, targetPeerIds);
          }}
        />
      )}

      {/* Windows Right-Click Context Menu: Copy, Cut, Share, Delete */}
      {contextMenu && (
        <div
          onClick={(e) => e.stopPropagation()}
          style={{
            position: 'fixed',
            left: Math.min(contextMenu.x, Math.max(20, window.innerWidth - 220)),
            top: Math.min(contextMenu.y, Math.max(20, window.innerHeight - 210)),
            zIndex: 1300,
            minWidth: 205,
            background: '#FFFFFF',
            borderRadius: 14,
            border: '1px solid #DDD7CC',
            boxShadow: '0 18px 44px rgba(0,0,0,0.22)',
            padding: 6,
            display: 'flex',
            flexDirection: 'column',
            gap: 2,
          }}
        >
          <div style={{ padding: '5px 9px', fontSize: 10.5, fontWeight: 700, color: '#6E6B64', borderBottom: '1px solid #F0ECE4', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis', maxWidth: 210 }}>
            {contextMenu.item.name}
          </div>
          {contextMenu.item.localPath && (
            <>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ justifyContent: 'flex-start', borderRadius: 9, border: 'none', height: 32, padding: '0 10px', fontSize: 12 }}
                onClick={() => {
                  const target = contextMenu.item;
                  setContextMenu(null);
                  void handleClipboardAction(target, 'copy');
                }}
              >
                <Copy size={13} />
                <span>Sao chép (Copy)</span>
              </button>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ justifyContent: 'flex-start', borderRadius: 9, border: 'none', height: 32, padding: '0 10px', fontSize: 12 }}
                onClick={() => {
                  const target = contextMenu.item;
                  setContextMenu(null);
                  void handleClipboardAction(target, 'cut');
                }}
              >
                <Scissors size={13} />
                <span>Cắt (Cut)</span>
              </button>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ justifyContent: 'flex-start', borderRadius: 9, border: 'none', height: 32, padding: '0 10px', fontSize: 12 }}
                onClick={() => {
                  const lp = contextMenu.item.localPath;
                  setContextMenu(null);
                  onShareFileNearby?.(lp);
                }}
              >
                <Share2 size={13} />
                <span>Chia sẻ (Nearby / Khác)</span>
              </button>
              <button
                type="button"
                className="btn-pill btn-light"
                style={{ justifyContent: 'flex-start', borderRadius: 9, border: 'none', height: 32, padding: '0 10px', fontSize: 12 }}
                onClick={() => {
                  const lp = contextMenu.item.localPath;
                  setContextMenu(null);
                  onSendFileViaBluetooth?.(lp);
                }}
              >
                <Bluetooth size={13} color="#D95D24" />
                <span>Gửi qua Bluetooth</span>
              </button>
            </>
          )}
          <button
            type="button"
            className="btn-pill btn-light"
            style={{ justifyContent: 'flex-start', borderRadius: 9, border: 'none', height: 32, padding: '0 10px', fontSize: 12, color: '#C0392B', fontWeight: 600 }}
            onClick={() => {
              const id = contextMenu.item.id;
              setContextMenu(null);
              onDeleteTransfers?.([id]);
            }}
          >
            <Trash2 size={13} />
            <span>Xóa tệp</span>
          </button>
        </div>
      )}
    </div>
  );
};
