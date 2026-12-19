import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Check,
  Copy,
  ExternalLink,
  FileText,
  FolderOpen,
  Loader2,
  LogIn,
  LogOut,
  RefreshCw,
  Send,
  Sparkles,
  Trash2,
  X,
} from 'lucide-react';
import { DuoStrings } from '../i18n';
import { DuoLogEntry, LogIntegrationsStatus } from '../types';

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

  // Integrations state (Antigravity + Telegram .txt)
  const [integrations, setIntegrations] = useState<LogIntegrationsStatus | null>(null);
  const [includePeers, setIncludePeers] = useState(true);
  const [sendingAg, setSendingAg] = useState(false);
  const [sendingTg, setSendingTg] = useState(false);
  const [mergingLogs, setMergingLogs] = useState(false);
  const [statusBanner, setStatusBanner] = useState<{
    kind: 'ok' | 'err' | 'info';
    text: string;
    savedPath?: string;
  } | null>(null);

  // Telegram Login modal state (Default: Phone + OTP + 2FA like Hires-DAC!)
  const [tgModalOpen, setTgModalOpen] = useState(false);
  const [tgLoginTab, setTgLoginTab] = useState<'phone' | 'bot'>('phone');
  const [tgPhone, setTgPhone] = useState('');
  const [tgOtpCode, setTgOtpCode] = useState('');
  const [tg2faPassword, setTg2faPassword] = useState('');
  const [tg2faHint, setTg2faHint] = useState('');
  const [tgPhoneStage, setTgPhoneStage] = useState<'enter_phone' | 'wait_code' | 'wait_password'>('enter_phone');
  const [tgBotToken, setTgBotToken] = useState('');
  const [tgChatId, setTgChatId] = useState('');
  const [tgDeepLink, setTgDeepLink] = useState('');
  const [tgBotUser, setTgBotUser] = useState('');
  const [tgPolling, setTgPolling] = useState(false);
  const [tgLoginBusy, setTgLoginBusy] = useState(false);
  const [tgLoginMsg, setTgLoginMsg] = useState('');
  const [tgPendingSendAfterLogin, setTgPendingSendAfterLogin] = useState(false);
  const pollTimerRef = useRef<number | null>(null);

  const stopPolling = () => {
    if (pollTimerRef.current !== null) {
      window.clearInterval(pollTimerRef.current);
      pollTimerRef.current = null;
    }
    setTgPolling(false);
  };

  const refreshIntegrations = async () => {
    try {
      const st = await window.duo?.getLogIntegrations?.();
      if (st) {
        setIntegrations(st);
        if (st.telegram.chatId && !tgChatId) setTgChatId(st.telegram.chatId);
      }
    } catch {
      // ignore
    }
  };

  useEffect(() => {
    void refreshIntegrations();
    return () => stopPolling();
  }, []);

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

  const buildFilteredText = () => {
    return filtered
      .slice(0, 400)
      .map(
        (e) =>
          `[${fmtTs(e.ts)}] [${e.level.toUpperCase()}] [${e.category}/${e.source}] ${e.message}${
            e.data && Object.keys(e.data).length > 0 ? ` | ${JSON.stringify(e.data)}` : ''
          }`
      )
      .join('\n');
  };

  const handleCopy = () => {
    void navigator.clipboard.writeText(buildFilteredText());
    setCopied(true);
    setTimeout(() => setCopied(false), 1600);
  };

  const handleSendAntigravity = async () => {
    if (sendingAg) return;
    setSendingAg(true);
    setStatusBanner({ kind: 'info', text: 'Đang gom nhật ký và gửi thẳng tới Antigravity...' });
    try {
      const isFiltered = cat !== 'all' || levelFilter !== 'all' || query.trim().length > 0;
      const res = await window.duo?.sendLogsToAntigravity?.({
        customLogText: isFiltered ? buildFilteredText() : undefined,
        includeConnectedPeers: includePeers,
      });
      if (res?.ok) {
        setStatusBanner({
          kind: 'ok',
          text: res.message || 'Đã gửi thẳng tới Antigravity!',
          savedPath: res.savedPath,
        });
      } else {
        setStatusBanner({ kind: 'err', text: res?.error || 'Không thể gửi log tới Antigravity.' });
      }
      void refreshIntegrations();
    } catch (err) {
      setStatusBanner({ kind: 'err', text: err instanceof Error ? err.message : String(err) });
    } finally {
      setSendingAg(false);
    }
  };

  const executeMergeAllLogsToTelegram = async () => {
    if (mergingLogs) return;
    setMergingLogs(true);
    setStatusBanner({ kind: 'info', text: 'Đang gộp Log từ toàn bộ thiết bị cùng kết nối...' });
    try {
      const res = await window.duo?.sendLogsToTelegram?.({
        includeConnectedPeers: true,
        note: 'Gộp Log toàn bộ thiết bị kết nối',
      });
      if (res?.needsLogin) {
        setTgPendingSendAfterLogin(true);
        setTgModalOpen(true);
        setStatusBanner({ kind: 'info', text: 'Vui lòng đăng nhập Telegram để gửi file gộp Log (.txt).' });
      } else if (res?.ok) {
        setStatusBanner({
          kind: 'ok',
          text: `Đã gộp đủ Log toàn bộ thiết bị (${res.fileName || 'logs.txt'}) & gửi tới Telegram (${res.sentTo || 'OK'})!`,
          savedPath: res.savedPath,
        });
      } else {
        setStatusBanner({ kind: 'err', text: res?.error || 'Gộp Log / gửi Telegram thất bại.' });
      }
    } catch (err) {
      setStatusBanner({ kind: 'err', text: err instanceof Error ? err.message : String(err) });
    } finally {
      setMergingLogs(false);
    }
  };

  const executeSendTelegramTxt = async () => {
    if (sendingTg) return;
    setSendingTg(true);
    setStatusBanner({ kind: 'info', text: 'Đang tạo file .txt và gửi qua Telegram...' });
    try {
      const isFiltered = cat !== 'all' || levelFilter !== 'all' || query.trim().length > 0;
      const res = await window.duo?.sendLogsToTelegram?.({
        customLogText: isFiltered ? buildFilteredText() : undefined,
        includeConnectedPeers: includePeers,
      });
      if (res?.needsLogin) {
        setTgPendingSendAfterLogin(true);
        setTgModalOpen(true);
        setStatusBanner({ kind: 'info', text: 'Vui lòng đăng nhập Telegram để gửi file nhật ký (.txt).' });
      } else if (res?.ok) {
        setStatusBanner({
          kind: 'ok',
          text: `Đã gửi file ${res.fileName || 'logs.txt'} tới Telegram (${res.sentTo || 'OK'})!`,
          savedPath: res.savedPath,
        });
      } else {
        setStatusBanner({ kind: 'err', text: res?.error || 'Gửi Telegram thất bại.' });
      }
    } catch (err) {
      setStatusBanner({ kind: 'err', text: err instanceof Error ? err.message : String(err) });
    } finally {
      setSendingTg(false);
    }
  };

  const handleClickTelegramBtn = () => {
    if (!integrations?.telegram.loggedIn) {
      setTgPendingSendAfterLogin(true);
      setTgLoginMsg('');
      setTgModalOpen(true);
      return;
    }
    void executeSendTelegramTxt();
  };

  const handleStartTelegramDeepLink = async () => {
    stopPolling();
    setTgLoginBusy(true);
    setTgLoginMsg('Đang xác thực Telegram Bot Token...');
    try {
      const res = await window.duo?.startTelegramLogLogin?.(tgBotToken.trim() || undefined);
      if (!res?.ok || !res.nonce) {
        setTgLoginMsg(res?.error || 'Không khởi tạo được đăng nhập Telegram.');
        setTgLoginBusy(false);
        return;
      }
      setTgBotUser(res.botUsername || '');
      setTgDeepLink(res.deepLink || '');
      setTgLoginMsg(
        `Đã mở Telegram (@${res.botUsername}). Hãy bấm nút START (Bắt đầu) trong Telegram — DUO đang tự động chờ xác nhận...`
      );
      setTgLoginBusy(false);
      setTgPolling(true);

      let curOffset = res.offset || 0;
      const nonce = res.nonce;
      const deadline = Date.now() + 90_000;

      pollTimerRef.current = window.setInterval(async () => {
        if (Date.now() > deadline) {
          stopPolling();
          setTgLoginMsg('Hết thời gian chờ (90 giây). Bạn có thể bấm lại nút Đăng nhập Telegram.');
          return;
        }
        try {
          const poll = await window.duo?.pollTelegramLogLogin?.(nonce, curOffset);
          if (poll && typeof poll.nextOffset === 'number') curOffset = poll.nextOffset;
          if (poll?.loggedIn) {
            stopPolling();
            if (poll.status) setIntegrations(poll.status);
            setTgLoginMsg('✓ Đăng nhập Telegram thành công!');
            setTgModalOpen(false);
            if (tgPendingSendAfterLogin) {
              setTgPendingSendAfterLogin(false);
              void executeSendTelegramTxt();
            }
          }
        } catch {
          // retry next tick
        }
      }, 2200);
    } catch (err) {
      setTgLoginMsg(err instanceof Error ? err.message : String(err));
      setTgLoginBusy(false);
    }
  };

  const handleRequestPhoneOtp = async () => {
    setTgLoginBusy(true);
    setTgLoginMsg('Đang gửi mã xác nhận OTP tới ứng dụng Telegram...');
    try {
      const res = await window.duo?.startTelegramPhoneLogin?.(tgPhone.trim());
      if (!res?.ok) {
        setTgLoginMsg(res?.error || 'Không gửi được mã Telegram.');
      } else {
        setTgPhone(res.phone || tgPhone.trim());
        setTgPhoneStage('wait_code');
        setTgLoginMsg(`Đã gửi mã OTP tới Telegram của số ${res.phone || tgPhone.trim()}. Hãy kiểm tra ứng dụng Telegram.`);
      }
    } catch (err) {
      setTgLoginMsg(err instanceof Error ? err.message : String(err));
    } finally {
      setTgLoginBusy(false);
    }
  };

  const handleSubmitPhoneOtp = async () => {
    setTgLoginBusy(true);
    setTgLoginMsg('Đang xác thực mã OTP...');
    try {
      const res = await window.duo?.submitTelegramPhoneCode?.(tgOtpCode.trim());
      if (!res?.ok) {
        setTgLoginMsg(res?.error || 'Mã OTP không đúng.');
      } else if (res.stage === 'wait_password') {
        setTg2faHint(res.passwordHint || '');
        setTgPhoneStage('wait_password');
        setTgLoginMsg(`Tài khoản bật mật khẩu 2FA${res.passwordHint ? ` (Gợi ý: ${res.passwordHint})` : ''}. Vui lòng nhập mật khẩu.`);
      } else {
        if (res.status) setIntegrations(res.status);
        setTgPhoneStage('enter_phone');
        setTgOtpCode('');
        setTg2faPassword('');
        setTgLoginMsg('✓ Đăng nhập Telegram thành công!');
        if (tgPendingSendAfterLogin) {
          setTgPendingSendAfterLogin(false);
          setTgModalOpen(false);
          void executeSendTelegramTxt();
        }
      }
    } catch (err) {
      setTgLoginMsg(err instanceof Error ? err.message : String(err));
    } finally {
      setTgLoginBusy(false);
    }
  };

  const handleSubmitPhonePassword = async () => {
    setTgLoginBusy(true);
    setTgLoginMsg('Đang kiểm tra mật khẩu 2FA...');
    try {
      const res = await window.duo?.submitTelegramPassword?.(tg2faPassword);
      if (!res?.ok) {
        setTgLoginMsg(res?.error || 'Mật khẩu 2FA không đúng.');
      } else {
        if (res.status) setIntegrations(res.status);
        setTgPhoneStage('enter_phone');
        setTgOtpCode('');
        setTg2faPassword('');
        setTgLoginMsg('✓ Đăng nhập Telegram thành công!');
        if (tgPendingSendAfterLogin) {
          setTgPendingSendAfterLogin(false);
          setTgModalOpen(false);
          void executeSendTelegramTxt();
        }
      }
    } catch (err) {
      setTgLoginMsg(err instanceof Error ? err.message : String(err));
    } finally {
      setTgLoginBusy(false);
    }
  };

  const handleManualTelegramSave = async () => {
    stopPolling();
    setTgLoginBusy(true);
    setTgLoginMsg('Đang kiểm tra Bot Token & Chat ID...');
    try {
      const res = await window.duo?.saveManualTelegramLogLogin?.(tgBotToken.trim(), tgChatId.trim());
      if (res?.ok && res.status) {
        setIntegrations(res.status);
        setTgLoginMsg('✓ Đã lưu tài khoản Telegram thành công!');
        setTgModalOpen(false);
        if (tgPendingSendAfterLogin) {
          setTgPendingSendAfterLogin(false);
          void executeSendTelegramTxt();
        }
      } else {
        setTgLoginMsg(res?.error || 'Không thể lưu tài khoản Telegram.');
      }
    } catch (err) {
      setTgLoginMsg(err instanceof Error ? err.message : String(err));
    } finally {
      setTgLoginBusy(false);
    }
  };

  const handleTelegramLogout = async () => {
    stopPolling();
    const st = await window.duo?.logoutTelegramLogs?.(false);
    if (st) setIntegrations(st);
    setTgDeepLink('');
    setTgLoginMsg('Đã đăng xuất Telegram.');
  };

  const tgLabel = integrations?.telegram.loggedIn
    ? integrations.telegram.userName
      ? `@${integrations.telegram.userName}`
      : integrations.telegram.firstName || integrations.telegram.chatId
    : '';

  return (
    <div style={{ display: 'flex', flexDirection: 'column', flex: 1, minHeight: 0, gap: 12, position: 'relative' }}>
      <div className="section-header-row" style={{ marginBottom: 0, flexWrap: 'wrap', gap: 10 }}>
        <div>
          <div className="editorial-kicker" style={{ marginBottom: 6 }}>
            <span className="tri-left" />
            <span>
              LIVE TELEMETRY · :19840/API/LOGS
              {integrations?.antigravity.connected ? ` · ANTIGRAVITY READY` : ''}
            </span>
            <span className="tri-right" />
          </div>
          <h1 className="editorial-headline" style={{ fontSize: 26 }}>
            {t.logsTitle} <strong>({filtered.length})</strong>
          </h1>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 7, flexWrap: 'wrap' }}>
          {/* Direct Send to Antigravity Button */}
          <button
            className="btn-pill btn-accent"
            style={{ height: 34, padding: '0 13px', fontSize: 12, fontWeight: 700 }}
            disabled={sendingAg}
            onClick={() => void handleSendAntigravity()}
            title={
              integrations?.antigravity.connected
                ? `Kết nối trực tiếp Antigravity (${integrations.antigravity.lsAddress})`
                : 'Lưu file log .txt vào Antigravity inbox & sao chép sẵn prompt'
            }
          >
            {sendingAg ? <Loader2 size={13} className="spin" /> : <Sparkles size={13} />}
            <span>{t.sendToAntigravity}</span>
            {integrations?.antigravity.connected && (
              <span
                style={{
                  width: 6,
                  height: 6,
                  borderRadius: '50%',
                  background: '#9CFF9E',
                  display: 'inline-block',
                }}
              />
            )}
          </button>

          {/* Merge All Connected Devices Logs -> 1 .txt -> Notify & Send Telegram */}
          <button
            className="btn-pill"
            style={{
              height: 34,
              padding: '0 13px',
              fontSize: 12,
              fontWeight: 700,
              background: '#2AABEE',
              color: '#FFFFFF',
              border: 'none',
            }}
            disabled={mergingLogs}
            onClick={() => void executeMergeAllLogsToTelegram()}
            title="Gộp toàn bộ log của tất cả thiết bị đang kết nối vào chung 1 file .txt rồi gửi Telegram"
          >
            {mergingLogs ? <Loader2 size={13} className="spin" /> : <FileText size={13} />}
            <span>{mergingLogs ? 'Đang gộp...' : 'Gộp Log'}</span>
          </button>

          {/* Send Telegram (.txt) Button */}
          <button
            className="btn-pill btn-dark"
            style={{ height: 34, padding: '0 13px', fontSize: 12, fontWeight: 600 }}
            disabled={sendingTg}
            onClick={handleClickTelegramBtn}
          >
            {sendingTg ? <Loader2 size={13} className="spin" /> : <Send size={13} />}
            <span>{t.sendToTelegramTxt}</span>
          </button>

          {/* Telegram Login / Account Pill */}
          <button
            className="btn-pill btn-light"
            style={{
              height: 34,
              padding: '0 11px',
              fontSize: 11.5,
              borderColor: integrations?.telegram.loggedIn ? '#2AABEE' : undefined,
            }}
            onClick={() => {
              setTgPendingSendAfterLogin(false);
              setTgLoginMsg('');
              setTgModalOpen(true);
            }}
            title={integrations?.telegram.loggedIn ? `Đã đăng nhập Telegram (${tgLabel})` : 'Đăng nhập Telegram để gửi file .txt'}
          >
            <LogIn size={13} color={integrations?.telegram.loggedIn ? '#2AABEE' : undefined} />
            <span>{integrations?.telegram.loggedIn ? tgLabel : t.telegramLogin}</span>
          </button>

          <button className="btn-pill btn-light" style={{ height: 34, padding: '0 10px', fontSize: 12 }} onClick={onRefresh} title="Refresh">
            <RefreshCw size={13} />
          </button>
          <button className="btn-pill btn-light" style={{ height: 34, padding: '0 10px', fontSize: 12 }} onClick={handleCopy}>
            {copied ? <Check size={13} color="var(--accent)" /> : <Copy size={13} />}
            <span>{copied ? t.copied : t.copyLogs}</span>
          </button>
          <button className="btn-pill btn-light" style={{ height: 34, padding: '0 10px', fontSize: 12 }} onClick={onOpenLogFile} title={t.openLogFile}>
            <FolderOpen size={13} />
          </button>
          <button className="btn-pill btn-light" style={{ height: 34, padding: '0 10px', fontSize: 12 }} onClick={onClear} title={t.clearLogs}>
            <Trash2 size={13} />
          </button>
        </div>
      </div>

      {/* Live Action Feedback Banner */}
      {statusBanner && (
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 10,
            padding: '8px 14px',
            borderRadius: 12,
            fontSize: 12,
            background:
              statusBanner.kind === 'ok'
                ? 'rgba(46, 160, 67, 0.12)'
                : statusBanner.kind === 'err'
                  ? 'rgba(217, 93, 36, 0.14)'
                  : 'rgba(11, 11, 11, 0.06)',
            border: `1px solid ${
              statusBanner.kind === 'ok'
                ? 'rgba(46, 160, 67, 0.35)'
                : statusBanner.kind === 'err'
                  ? 'rgba(217, 93, 36, 0.4)'
                  : 'var(--hairline)'
            }`,
            color: 'var(--ink-primary)',
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
            <FileText size={14} color={statusBanner.kind === 'err' ? '#D95D24' : '#2EA043'} />
            <span style={{ fontWeight: 600, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              {statusBanner.text}
            </span>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
            {statusBanner.savedPath && (
              <button
                className="btn-pill btn-light"
                style={{ height: 26, padding: '0 10px', fontSize: 11 }}
                onClick={() => void window.duo?.revealFile?.(statusBanner.savedPath!)}
              >
                <FolderOpen size={12} />
                <span>Mở file .txt</span>
              </button>
            )}
            <button
              className="btn-pill btn-light"
              style={{ height: 26, width: 26, padding: 0, justifyContent: 'center' }}
              onClick={() => setStatusBanner(null)}
            >
              <X size={12} />
            </button>
          </div>
        </div>
      )}

      {/* Category, Fleet-Include Toggle & Severity Filter Bar */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 }}>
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
              <button
                key={c.id}
                className={cat === c.id ? 'active' : ''}
                style={{ padding: '5px 10px', fontSize: 11.5 }}
                onClick={() => setCat(c.id)}
              >
                {c.label}
              </button>
            ))}
          </div>
        </div>

        <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
          <label
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: 6,
              fontSize: 11.5,
              color: 'var(--ink-secondary)',
              cursor: 'pointer',
              userSelect: 'none',
            }}
          >
            <input
              type="checkbox"
              checked={includePeers}
              onChange={(e) => setIncludePeers(e.target.checked)}
              style={{ accentColor: 'var(--accent)' }}
            />
            <span>{t.includeAllPeersLogs}</span>
          </label>
          <input
            className="minimal-input"
            style={{ width: 210, height: 30, fontSize: 12 }}
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Filter logs..."
          />
        </div>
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

      {/* Telegram Login & .txt Export Modal */}
      {tgModalOpen && (
        <div
          style={{
            position: 'fixed',
            inset: 0,
            background: 'rgba(11,11,11,0.48)',
            backdropFilter: 'blur(6px)',
            zIndex: 90,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: 20,
          }}
          onClick={() => {
            stopPolling();
            setTgModalOpen(false);
          }}
        >
          <div
            style={{
              width: 470,
              maxWidth: '94vw',
              background: 'var(--canvas)',
              border: '1px solid var(--hairline)',
              borderRadius: 24,
              padding: 22,
              boxShadow: '0 24px 60px rgba(0,0,0,0.28)',
              display: 'flex',
              flexDirection: 'column',
              gap: 14,
            }}
            onClick={(e) => e.stopPropagation()}
          >
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
              <div>
                <div className="editorial-kicker" style={{ marginBottom: 4 }}>
                  <span className="tri-left" />
                  <span>TELEGRAM LOGS · FILE .TXT</span>
                  <span className="tri-right" />
                </div>
                <h2 style={{ margin: 0, fontSize: 19, fontWeight: 700, color: 'var(--ink-primary)' }}>
                  {t.telegramLogin}
                </h2>
              </div>
              <button
                className="btn-pill btn-light"
                style={{ width: 32, height: 32, padding: 0, justifyContent: 'center' }}
                onClick={() => {
                  stopPolling();
                  setTgModalOpen(false);
                }}
              >
                <X size={15} />
              </button>
            </div>

            {integrations?.telegram.loggedIn ? (
              <div
                style={{
                  background: '#FFFFFF',
                  border: '1px solid rgba(42,171,238,0.4)',
                  borderRadius: 16,
                  padding: 14,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 8,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
                  <div>
                    <div style={{ fontSize: 13.5, fontWeight: 700, color: 'var(--ink-primary)' }}>
                      ✓ Đã đăng nhập: {tgLabel}
                    </div>
                    <div style={{ fontSize: 11.5, color: 'var(--ink-muted)', marginTop: 2 }}>
                      Bot: @{integrations.telegram.botUsername || 'bot'} · Chat ID: {integrations.telegram.chatId}
                    </div>
                  </div>
                  <button
                    className="btn-pill btn-light"
                    style={{ height: 30, padding: '0 10px', fontSize: 11.5 }}
                    onClick={() => void handleTelegramLogout()}
                  >
                    <LogOut size={12} />
                    <span>{t.telegramLogout}</span>
                  </button>
                </div>

                <button
                  className="btn-pill btn-accent"
                  style={{ height: 38, justifyContent: 'center', fontWeight: 700, fontSize: 13 }}
                  disabled={sendingTg}
                  onClick={() => {
                    setTgModalOpen(false);
                    void executeSendTelegramTxt();
                  }}
                >
                  <Send size={14} />
                  <span>{t.sendToTelegramTxt}</span>
                </button>
              </div>
            ) : (
              <>
                <div className="segmented" style={{ width: '100%' }}>
                  <button
                    type="button"
                    className={tgLoginTab === 'phone' ? 'active' : ''}
                    style={{ flex: 1, fontSize: 12 }}
                    onClick={() => { setTgLoginTab('phone'); setTgLoginMsg(''); }}
                  >
                    Số điện thoại (như Hires-DAC)
                  </button>
                  <button
                    type="button"
                    className={tgLoginTab === 'bot' ? 'active' : ''}
                    style={{ flex: 1, fontSize: 12 }}
                    onClick={() => { setTgLoginTab('bot'); setTgLoginMsg(''); }}
                  >
                    Bot Token
                  </button>
                </div>

                {tgLoginTab === 'phone' ? (
                  <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                    <div style={{ fontSize: 12, color: 'var(--ink-secondary)', lineHeight: 1.5 }}>
                      Đăng nhập bằng <strong>số điện thoại Telegram</strong> (dùng chung API Hires-DAC). File nhật ký <code>.txt</code> sẽ gửi thẳng vào <strong>Saved Messages (Tin nhắn đã lưu)</strong>.
                    </div>

                    {tgPhoneStage === 'enter_phone' && (
                      <>
                        <input
                          className="minimal-input"
                          value={tgPhone}
                          onChange={(e) => setTgPhone(e.target.value)}
                          placeholder="+84912345678 hoặc 0912345678"
                          style={{ height: 38, fontSize: 13, fontFamily: 'var(--font-mono)' }}
                        />
                        <button
                          className="btn-pill btn-dark"
                          style={{ height: 40, justifyContent: 'center', fontSize: 13, fontWeight: 700 }}
                          disabled={tgLoginBusy || !tgPhone.trim()}
                          onClick={() => void handleRequestPhoneOtp()}
                        >
                          {tgLoginBusy ? <Loader2 size={14} className="spin" /> : <Send size={14} />}
                          <span>Gửi mã OTP Telegram</span>
                        </button>
                      </>
                    )}

                    {tgPhoneStage === 'wait_code' && (
                      <>
                        <input
                          className="minimal-input"
                          value={tgOtpCode}
                          onChange={(e) => setTgOtpCode(e.target.value)}
                          placeholder="Nhập mã OTP từ Telegram (VD: 12345)"
                          style={{ height: 38, fontSize: 13, fontFamily: 'var(--font-mono)' }}
                        />
                        <div style={{ display: 'flex', gap: 8 }}>
                          <button
                            className="btn-pill btn-light"
                            style={{ height: 38, padding: '0 14px', fontSize: 12 }}
                            onClick={() => { setTgPhoneStage('enter_phone'); setTgOtpCode(''); }}
                          >
                            Đổi số
                          </button>
                          <button
                            className="btn-pill btn-accent"
                            style={{ flex: 1, height: 38, justifyContent: 'center', fontSize: 13, fontWeight: 700 }}
                            disabled={tgLoginBusy || !tgOtpCode.trim()}
                            onClick={() => void handleSubmitPhoneOtp()}
                          >
                            {tgLoginBusy ? <Loader2 size={14} className="spin" /> : <Check size={14} />}
                            <span>Xác nhận OTP</span>
                          </button>
                        </div>
                      </>
                    )}

                    {tgPhoneStage === 'wait_password' && (
                      <>
                        <input
                          className="minimal-input"
                          type="password"
                          value={tg2faPassword}
                          onChange={(e) => setTg2faPassword(e.target.value)}
                          placeholder={tg2faHint ? `Mật khẩu 2FA (Gợi ý: ${tg2faHint})` : 'Nhập mật khẩu 2FA Telegram'}
                          style={{ height: 38, fontSize: 13 }}
                        />
                        <button
                          className="btn-pill btn-accent"
                          style={{ height: 38, justifyContent: 'center', fontSize: 13, fontWeight: 700 }}
                          disabled={tgLoginBusy || !tg2faPassword}
                          onClick={() => void handleSubmitPhonePassword()}
                        >
                          {tgLoginBusy ? <Loader2 size={14} className="spin" /> : <Check size={14} />}
                          <span>Xác nhận mật khẩu 2FA</span>
                        </button>
                      </>
                    )}
                  </div>
                ) : (
                <>
                <div style={{ fontSize: 12, color: 'var(--ink-secondary)', lineHeight: 1.5 }}>
                  Nhập <strong>Telegram Bot Token</strong> (tạo miễn phí trong 10 giây tại{' '}
                  <button
                    style={{
                      background: 'none',
                      border: 'none',
                      padding: 0,
                      color: '#D95D24',
                      fontWeight: 700,
                      cursor: 'pointer',
                      textDecoration: 'underline',
                    }}
                    onClick={() => void window.duo?.openExternalUrl?.('https://t.me/BotFather')}
                  >
                    @BotFather
                  </button>
                  ), rồi bấm <strong>Đăng nhập qua Telegram</strong> — chỉ cần bấm <strong>Start</strong> trong Telegram là xong.
                </div>

                <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                  <label style={{ fontSize: 11.5, fontWeight: 600, color: 'var(--ink-primary)' }}>
                    Telegram Bot Token {integrations?.telegram.hasBotToken ? '(Đã lưu sẵn — để trống để dùng lại)' : ''}
                  </label>
                  <input
                    className="minimal-input"
                    type="password"
                    value={tgBotToken}
                    onChange={(e) => setTgBotToken(e.target.value)}
                    placeholder={
                      integrations?.telegram.hasBotToken
                        ? 'Đã có Bot Token (nhập mới nếu muốn đổi)'
                        : '123456789:AAHxxxxxxxxxxxxxxxxxxxxxxxx'
                    }
                    style={{ height: 38, fontSize: 12.5, fontFamily: 'var(--font-mono)' }}
                  />
                </div>

                <button
                  className="btn-pill btn-dark"
                  style={{ height: 40, justifyContent: 'center', fontSize: 13, fontWeight: 700 }}
                  disabled={tgLoginBusy || tgPolling}
                  onClick={() => void handleStartTelegramDeepLink()}
                >
                  {tgLoginBusy || tgPolling ? <Loader2 size={14} className="spin" /> : <ExternalLink size={14} />}
                  <span>
                    {tgPolling
                      ? `Đang chờ bấm START trên @${tgBotUser}...`
                      : 'Mở Telegram để đăng nhập tự động (1 chạm)'}
                  </span>
                </button>

                {tgDeepLink && (
                  <div style={{ fontSize: 11.5, color: 'var(--ink-secondary)', textAlign: 'center' }}>
                    Nếu Telegram không tự mở:{' '}
                    <button
                      style={{
                        background: 'none',
                        border: 'none',
                        padding: 0,
                        color: '#2AABEE',
                        fontWeight: 700,
                        cursor: 'pointer',
                        textDecoration: 'underline',
                      }}
                      onClick={() => void window.duo?.openExternalUrl?.(tgDeepLink)}
                    >
                      {tgDeepLink}
                    </button>
                  </div>
                )}

                <div
                  style={{
                    borderTop: '1px solid var(--hairline)',
                    paddingTop: 12,
                    display: 'flex',
                    flexDirection: 'column',
                    gap: 8,
                  }}
                >
                  <div style={{ fontSize: 11.5, fontWeight: 600, color: 'var(--ink-muted)' }}>
                    Hoặc nhập trực tiếp Chat ID (cá nhân / nhóm Telegram):
                  </div>
                  <div style={{ display: 'flex', gap: 8 }}>
                    <input
                      className="minimal-input"
                      value={tgChatId}
                      onChange={(e) => setTgChatId(e.target.value)}
                      placeholder="VD: 123456789 hoặc -100123456789"
                      style={{ flex: 1, height: 36, fontSize: 12, fontFamily: 'var(--font-mono)' }}
                    />
                    <button
                      className="btn-pill btn-light"
                      style={{ height: 36, padding: '0 14px', fontSize: 12, fontWeight: 600 }}
                      disabled={tgLoginBusy || !tgChatId.trim()}
                      onClick={() => void handleManualTelegramSave()}
                    >
                      Lưu Chat ID
                    </button>
                  </div>
                </div>
                </>
                )}
              </>
            )}

            {tgLoginMsg && (
              <div
                style={{
                  fontSize: 12,
                  padding: '8px 12px',
                  borderRadius: 10,
                  background: 'rgba(11,11,11,0.05)',
                  color: 'var(--ink-primary)',
                }}
              >
                {tgLoginMsg}
              </div>
            )}
          </div>
        </div>
      )}
    </div>
  );
};
