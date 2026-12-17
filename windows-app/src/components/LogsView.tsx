import React, { useMemo, useState } from 'react';
import { Check, Copy, FolderOpen, RefreshCw, Trash2 } from 'lucide-react';
import { DuoStrings } from '../i18n';
import { DuoLogEntry } from '../types';

interface LogsViewProps {
  t: DuoStrings;
  logs: DuoLogEntry[];
  onRefresh: () => void;
  onClear: () => void;
  onOpenLogFile: () => void;
}

const CATEGORIES = [
  { id: 'all', label: 'All' },
  { id: 'audio', label: 'Audio' },
  { id: 'video', label: 'Video' },
  { id: 'control', label: 'Control' },
  { id: 'project', label: 'Project' },
  { id: 'files', label: 'Files' },
  { id: 'network', label: 'Network' },
  { id: 'system', label: 'System' },
];

function fmtTs(ts: number): string {
  const d = new Date(ts);
  const pad = (n: number, l = 2) => String(n).padStart(l, '0');
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`;
}

export const LogsView: React.FC<LogsViewProps> = ({ t, logs, onRefresh, onClear, onOpenLogFile }) => {
  const [cat, setCat] = useState('all');
  const [levelFilter, setLevelFilter] = useState<'all' | 'warn_err'>('all');
  const [query, setQuery] = useState('');
  const [copied, setCopied] = useState(false);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return [...logs]
      .reverse()
      .filter((e) => (cat === 'all' ? true : e.category === cat))
      .filter((e) => (levelFilter === 'all' ? true : e.level === 'warn' || e.level === 'error'))
      .filter((e) => {
        if (!q) return true;
        return (
          e.message.toLowerCase().includes(q) ||
          e.category.toLowerCase().includes(q) ||
          JSON.stringify(e.data || '').toLowerCase().includes(q)
        );
      });
  }, [cat, levelFilter, logs, query]);

  const errCount = useMemo(() => logs.filter((l) => l.level === 'error' || l.level === 'warn').length, [logs]);

  const handleCopy = () => {
    const text = filtered
      .slice(0, 300)
      .map(
        (e) =>
          `[${fmtTs(e.ts)}] [${e.level.toUpperCase()}] [${e.category}/${e.source}] ${e.message}${
            e.data ? ` | ${JSON.stringify(e.data)}` : ''
          }`
      )
      .join('\n');
    void navigator.clipboard.writeText(text);
    setCopied(true);
    setTimeout(() => setCopied(false), 1600);
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0, gap: 14 }}>
      <div className="section-header-row" style={{ marginBottom: 0 }}>
        <div>
          <div className="editorial-kicker" style={{ marginBottom: 8 }}>
            <span className="tri-left" />
            <span>LIVE TELEMETRY · HTTP :19840/API/LOGS</span>
            <span className="tri-right" />
          </div>
          <h1 className="editorial-headline" style={{ fontSize: 28 }}>
            {t.logsTitle} <strong>({filtered.length})</strong>
          </h1>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <button className="btn-pill btn-light" style={{ height: 34, padding: '0 12px', fontSize: 12 }} onClick={onRefresh}>
            <RefreshCw size={13} />
            <span>Refresh</span>
          </button>
          <button className="btn-pill btn-light" style={{ height: 34, padding: '0 12px', fontSize: 12 }} onClick={handleCopy}>
            {copied ? <Check size={13} color="var(--accent)" /> : <Copy size={13} />}
            <span>{copied ? t.copied : t.copyLogs}</span>
          </button>
          <button className="btn-pill btn-light" style={{ height: 34, padding: '0 12px', fontSize: 12 }} onClick={onOpenLogFile}>
            <FolderOpen size={13} />
            <span>{t.openLogFile}</span>
          </button>
          <button className="btn-pill btn-dark" style={{ height: 34, padding: '0 12px', fontSize: 12 }} onClick={onClear}>
            <Trash2 size={13} />
            <span>{t.clearLogs}</span>
          </button>
        </div>
      </div>

      {/* Category & Severity Filter Bar */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
          <button
            className={`btn-pill ${levelFilter === 'warn_err' ? 'btn-accent' : 'btn-light'}`}
            style={{ height: 30, padding: '0 12px', fontSize: 11.5 }}
            onClick={() => setLevelFilter((v) => (v === 'all' ? 'warn_err' : 'all'))}
          >
            <span>Warn / Error ({errCount})</span>
          </button>
          <div className="segmented">
            {CATEGORIES.map((c) => (
              <button key={c.id} className={cat === c.id ? 'active' : ''} style={{ padding: '5px 10px', fontSize: 11.5 }} onClick={() => setCat(c.id)}>
                {c.label}
              </button>
            ))}
          </div>
        </div>

        <input
          className="minimal-input"
          style={{ width: 240, height: 32, fontSize: 12 }}
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          placeholder="Filter logs..."
        />
      </div>

      {/* Dark Monospace Live Log Console */}
      <div
        style={{
          flex: 1,
          minHeight: 0,
          overflowY: 'auto',
          background: '#0F0F0F',
          color: '#EFECE6',
          borderRadius: 20,
          border: '1px solid #242424',
          padding: 14,
          fontFamily: 'var(--font-mono)',
          fontSize: 12,
          display: 'flex',
          flexDirection: 'column',
          gap: 6,
        }}
      >
        {filtered.length === 0 ? (
          <div style={{ margin: 'auto', color: '#8A8782' }}>No log entries matching filter.</div>
        ) : (
          filtered.map((entry) => {
            const lvlColor =
              entry.level === 'error' ? '#FF6B57' : entry.level === 'warn' ? '#FFB74D' : '#6DD47E';
            return (
              <div
                key={entry.id}
                style={{
                  background: '#171717',
                  borderRadius: 10,
                  padding: '7px 10px',
                  borderLeft: `3px solid ${lvlColor}`,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 2,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                    <span style={{ color: lvlColor, fontWeight: 700, fontSize: 10.5 }}>
                      {entry.level.toUpperCase()}
                    </span>
                    <span style={{ color: '#D95D24', fontSize: 11 }}>
                      [{entry.category}/{entry.source}]
                    </span>
                    <span style={{ color: '#F5F2EC' }}>{entry.message}</span>
                  </div>
                  <span style={{ color: '#7D7A74', fontSize: 10.5, flexShrink: 0 }}>{fmtTs(entry.ts)}</span>
                </div>
                {entry.data && Object.keys(entry.data).length > 0 && (
                  <div style={{ color: '#9D9991', fontSize: 11, wordBreak: 'break-all' }}>
                    {JSON.stringify(entry.data)}
                  </div>
                )}
              </div>
            );
          })
        )}
      </div>
    </div>
  );
};
