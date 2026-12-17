import React, { useState } from 'react';
import { CheckCircle2, Globe, Mail, MessageCircle, Phone, Send, Settings2, ShieldCheck } from 'lucide-react';
import { DuoStrings } from '../i18n';
import { AuthChannel, AuthStateSnapshot, VerifiedSession } from '../types';

interface AuthViewProps {
  t: DuoStrings;
  authState: AuthStateSnapshot;
  onVerified: (session: VerifiedSession) => void;
  onRelayUpdated: () => void;
}

const CHANNELS: { id: AuthChannel; label: string; placeholder: string; hint: string; icon: React.ReactNode }[] = [
  {
    id: 'email',
    label: 'Email',
    placeholder: 'you@example.com',
    hint: 'Receive a 6-digit verification code via Email (SMTP).',
    icon: <Mail size={14} />,
  },
  {
    id: 'phone',
    label: 'Phone',
    placeholder: '+84901234567',
    hint: 'Receive a 6-digit SMS code (Twilio / eSMS.vn / Webhook).',
    icon: <Phone size={14} />,
  },
  {
    id: 'telegram',
    label: 'Telegram',
    placeholder: '@username or Chat ID',
    hint: 'Receive instant OTP directly from your DUO Telegram Bot.',
    icon: <Send size={14} />,
  },
  {
    id: 'zalo',
    label: 'Zalo',
    placeholder: '0901234567 or Zalo User ID',
    hint: 'Receive instant OTP via Zalo ZNS / Zalo Official Account.',
    icon: <MessageCircle size={14} />,
  },
];

export const AuthView: React.FC<AuthViewProps> = ({ t, authState, onVerified, onRelayUpdated }) => {
  const [channel, setChannel] = useState<AuthChannel>('email');
  const [target, setTarget] = useState('');
  const [challengeId, setChallengeId] = useState('');
  const [otpCode, setOtpCode] = useState('');
  const [deliveryMsg, setDeliveryMsg] = useState('');
  const [sandboxCode, setSandboxCode] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const [showConfig, setShowConfig] = useState(false);
  const [relayUrl, setRelayUrl] = useState(authState.relayUrl || '');
  const [smtpHost, setSmtpHost] = useState('');
  const [smtpUser, setSmtpUser] = useState('');
  const [smtpPass, setSmtpPass] = useState('');
  const [telegramBotToken, setTelegramBotToken] = useState('');
  const [telegramBotUsername, setTelegramBotUsername] = useState('');
  const [zaloOaAccessToken, setZaloOaAccessToken] = useState('');
  const [zaloZnsTemplateId, setZaloZnsTemplateId] = useState('');
  const [esmsApiKey, setEsmsApiKey] = useState('');
  const [esmsSecretKey, setEsmsSecretKey] = useState('');
  const [configSavedMsg, setConfigSavedMsg] = useState('');

  const activeChannel = CHANNELS.find((c) => c.id === channel)!;

  const handleRequestOtp = async () => {
    setBusy(true);
    setError('');
    setDeliveryMsg('');
    setSandboxCode('');
    const res = await window.duo.requestOtp(channel, target);
    setBusy(false);
    if (!res.ok) {
      setError(res.error || 'Failed to request verification code');
      return;
    }
    setChallengeId(res.challengeId || '');
    setDeliveryMsg(res.message || 'Verification code sent.');
    if (res.sandboxCode) {
      setSandboxCode(res.sandboxCode);
    }
  };

  const handleVerifyOtp = async () => {
    setBusy(true);
    setError('');
    const res = await window.duo.verifyOtp(challengeId, otpCode);
    setBusy(false);
    if (!res.ok || !res.session) {
      setError(res.error || 'Verification failed');
      return;
    }
    onVerified({ ...res.session, token: res.token || res.session.token });
  };

  const handleSaveProviders = async () => {
    setConfigSavedMsg('');
    if (relayUrl.trim() !== authState.relayUrl) {
      await window.duo.setRelayUrl(relayUrl.trim());
    }
    const patch: Record<string, unknown> = {};
    if (smtpHost) patch.smtpHost = smtpHost;
    if (smtpUser) patch.smtpUser = smtpUser;
    if (smtpPass) patch.smtpPass = smtpPass;
    if (telegramBotToken) patch.telegramBotToken = telegramBotToken;
    if (telegramBotUsername) patch.telegramBotUsername = telegramBotUsername;
    if (zaloOaAccessToken) patch.zaloOaAccessToken = zaloOaAccessToken;
    if (zaloZnsTemplateId) patch.zaloZnsTemplateId = zaloZnsTemplateId;
    if (esmsApiKey) patch.esmsApiKey = esmsApiKey;
    if (esmsSecretKey) patch.esmsSecretKey = esmsSecretKey;
    if (Object.keys(patch).length > 0) {
      await window.duo.updateAuthProviders(patch);
    }
    onRelayUpdated();
    setConfigSavedMsg('Saved! Live provider / global relay settings applied.');
  };

  return (
    <div style={{ flex: 1, display: 'flex', flexDirection: 'column', minHeight: 0, overflow: 'auto' }}>
      <div className="section-header-row">
        <div>
          <div className="editorial-kicker" style={{ marginBottom: 12 }}>
            <span className="tri-left" />
            <span>{t.authKicker}</span>
            <span className="tri-right" />
          </div>
          <h1 className="editorial-headline">
            {t.authHeadline1}
            <strong>{t.authHeadlineBold1}</strong>
            {t.authHeadline2}
            <strong>{t.authHeadlineBold2}</strong>
          </h1>
        </div>
        <div className="editorial-index">
          <span>00</span>
          <span className="rule" />
          <span className="total">AUTH</span>
        </div>
      </div>

      <div className="hub-layout" style={{ alignItems: 'start' }}>
        {/* Left: Editorial Overlapping Identity Visual */}
        <div className="circles-stage" style={{ height: 430 }}>
          <div className="hero-circle hero-circle-dark">
            <div className="circle-tag">Trusted Host ID</div>
            <h2 className="circle-title" style={{ fontFamily: 'var(--font-mono)', letterSpacing: '0.06em' }}>
              {authState.deviceId || '000-000-000'}
            </h2>
            <p className="circle-desc">
              Your permanent 9-digit Global ID. Sign in once via Email, Phone, Telegram, or Zalo to unlock worldwide encrypted remote access.
            </p>
            <div className="circle-meta" style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <ShieldCheck size={14} color="var(--accent)" />
              <span>HMAC-SHA256 Signed Trust</span>
            </div>
          </div>

          <div className="hero-circle hero-circle-light">
            <div className="circle-tag">Global Anywhere</div>
            <h2 className="circle-title">4 Channels</h2>
            <p className="circle-desc">
              Verify via Mail, SMS Phone, Telegram Bot, or Zalo OA/ZNS — works over LAN Wi-Fi, USB 0ms, or anywhere on Earth with internet.
            </p>
            <div className="circle-meta" style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <Globe size={14} color="var(--accent)" />
              <span>{authState.relayUrl ? 'Cloud Relay Ready' : 'LAN + Cloud Relay Ready'}</span>
            </div>
          </div>
        </div>

        {/* Right: Multi-Channel OTP Verification Card */}
        <div className="pair-card" style={{ gap: 16 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
            <span className="editorial-kicker">
              <span className="tri-left" />
              <span>{t.selectChannel}</span>
              <span className="tri-right" />
            </span>
            <button
              className="btn-pill btn-light"
              style={{ height: 30, padding: '0 10px', fontSize: 11.5 }}
              onClick={() => setShowConfig(!showConfig)}
            >
              <Settings2 size={13} />
              <span>{showConfig ? 'Hide Config' : 'Relay & API Keys'}</span>
            </button>
          </div>

          {/* 4 Channel Selector Pills */}
          <div className="segmented" style={{ display: 'grid', gridTemplateColumns: 'repeat(4, 1fr)' }}>
            {CHANNELS.map((c) => (
              <button
                key={c.id}
                className={channel === c.id ? 'active' : ''}
                style={{ display: 'inline-flex', alignItems: 'center', justifyContent: 'center', gap: 5 }}
                onClick={() => {
                  setChannel(c.id);
                  setChallengeId('');
                  setOtpCode('');
                  setSandboxCode('');
                  setError('');
                  setDeliveryMsg('');
                }}
              >
                {c.icon}
                <span>{c.label}</span>
              </button>
            ))}
          </div>

          <div style={{ fontSize: 12, color: 'var(--ink-secondary)' }}>{activeChannel.hint}</div>

          <div style={{ display: 'flex', gap: 8 }}>
            <input
              className="minimal-input"
              style={{ flex: 1, height: 40 }}
              value={target}
              onChange={(e) => setTarget(e.target.value)}
              placeholder={activeChannel.placeholder}
            />
            <button
              className="btn-pill btn-dark"
              style={{ height: 40 }}
              disabled={busy || !target.trim()}
              onClick={() => void handleRequestOtp()}
            >
              {busy ? '...' : challengeId ? t.sendOtp : t.sendOtp}
            </button>
          </div>

          {deliveryMsg && (
            <div
              style={{
                padding: '10px 12px',
                borderRadius: 12,
                background: 'var(--bg-canvas)',
                border: '1px solid var(--border-hairline)',
                fontSize: 12,
                color: 'var(--ink-secondary)',
                display: 'flex',
                flexDirection: 'column',
                gap: 6,
              }}
            >
              <div style={{ display: 'flex', alignItems: 'center', gap: 6, color: 'var(--ink-primary)', fontWeight: 600 }}>
                <CheckCircle2 size={14} color="var(--accent)" />
                <span>{deliveryMsg}</span>
              </div>
              {sandboxCode && (
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
                  <span>Local verification OTP:</span>
                  <button
                    className="mono-badge"
                    style={{ cursor: 'pointer', fontWeight: 700, color: 'var(--accent)' }}
                    onClick={() => setOtpCode(sandboxCode)}
                    title="Click to autofill OTP"
                  >
                    {sandboxCode} (Tap to fill)
                  </button>
                </div>
              )}
            </div>
          )}

          {challengeId && (
            <div style={{ display: 'flex', gap: 8 }}>
              <input
                className="minimal-input"
                style={{
                  flex: 1,
                  height: 42,
                  fontFamily: 'var(--font-mono)',
                  fontSize: 16,
                  letterSpacing: '0.25em',
                  textAlign: 'center',
                }}
                maxLength={6}
                value={otpCode}
                onChange={(e) => setOtpCode(e.target.value.replace(/\D/g, ''))}
                placeholder="000000"
              />
              <button
                className="btn-pill btn-accent"
                style={{ height: 42, padding: '0 22px' }}
                disabled={busy || otpCode.length < 6}
                onClick={() => void handleVerifyOtp()}
              >
                {t.verifyContinue}
              </button>
            </div>
          )}

          {error && <div style={{ fontSize: 12, color: '#C0392B', fontWeight: 500 }}>{error}</div>}

          {/* Optional Live Provider & Cloud Relay Configuration */}
          {showConfig && (
            <div
              style={{
                borderTop: '1px solid var(--border-hairline)',
                paddingTop: 14,
                display: 'flex',
                flexDirection: 'column',
                gap: 8,
              }}
            >
              <div style={{ fontSize: 12, fontWeight: 600 }}>Global Cloud Relay URL (Remote Anywhere)</div>
              <input
                className="minimal-input"
                value={relayUrl}
                onChange={(e) => setRelayUrl(e.target.value)}
                placeholder="https://your-duo-relay.onrender.com (or http://IP:19850)"
              />

              <div style={{ fontSize: 11.5, fontWeight: 600, marginTop: 4 }}>Live OTP Delivery Keys (Optional)</div>
              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 6 }}>
                <input
                  className="minimal-input"
                  value={smtpHost}
                  onChange={(e) => setSmtpHost(e.target.value)}
                  placeholder="SMTP Host (smtp.gmail.com)"
                />
                <input
                  className="minimal-input"
                  value={smtpUser}
                  onChange={(e) => setSmtpUser(e.target.value)}
                  placeholder="SMTP Email User"
                />
                <input
                  className="minimal-input"
                  type="password"
                  value={smtpPass}
                  onChange={(e) => setSmtpPass(e.target.value)}
                  placeholder="SMTP App Password"
                />
                <input
                  className="minimal-input"
                  value={telegramBotToken}
                  onChange={(e) => setTelegramBotToken(e.target.value)}
                  placeholder="Telegram Bot Token"
                />
                <input
                  className="minimal-input"
                  value={telegramBotUsername}
                  onChange={(e) => setTelegramBotUsername(e.target.value)}
                  placeholder="Telegram @BotUsername"
                />
                <input
                  className="minimal-input"
                  value={zaloOaAccessToken}
                  onChange={(e) => setZaloOaAccessToken(e.target.value)}
                  placeholder="Zalo OA Access Token"
                />
                <input
                  className="minimal-input"
                  value={zaloZnsTemplateId}
                  onChange={(e) => setZaloZnsTemplateId(e.target.value)}
                  placeholder="Zalo ZNS Template ID"
                />
                <input
                  className="minimal-input"
                  value={esmsApiKey}
                  onChange={(e) => setEsmsApiKey(e.target.value)}
                  placeholder="SMS API Key (eSMS)"
                />
                <input
                  className="minimal-input"
                  type="password"
                  value={esmsSecretKey}
                  onChange={(e) => setEsmsSecretKey(e.target.value)}
                  placeholder="SMS Secret Key"
                />
              </div>

              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginTop: 4 }}>
                <span style={{ fontSize: 11, color: 'var(--accent)' }}>{configSavedMsg}</span>
                <button
                  className="btn-pill btn-dark"
                  style={{ height: 32, padding: '0 14px', fontSize: 11.5 }}
                  onClick={() => void handleSaveProviders()}
                >
                  Save Settings
                </button>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
};
