import crypto from 'crypto';
import fs from 'fs';
import os from 'os';
import path from 'path';

export type AuthChannel = 'email' | 'phone' | 'telegram' | 'zalo';

export interface VerifiedSession {
  userId: string;
  channel: AuthChannel;
  target: string;
  deviceId: string;
  deviceName: string;
  token: string;
  verifiedAt: number;
}

export interface AuthProviderConfig {
  smtpHost: string;
  smtpPort: number;
  smtpSecure: boolean;
  smtpUser: string;
  smtpPass: string;
  smtpFrom: string;
  smsProvider: string;
  twilioAccountSid: string;
  twilioAuthToken: string;
  twilioFrom: string;
  esmsApiKey: string;
  esmsSecretKey: string;
  esmsBrandname: string;
  smsWebhookUrl: string;
  telegramBotToken: string;
  telegramBotUsername: string;
  zaloOaAccessToken: string;
  zaloZnsTemplateId: string;
}

export interface PersistedAuthState {
  secret: string;
  deviceId: string;
  relayUrl: string;
  session: VerifiedSession | null;
  providers: AuthProviderConfig;
  customDownloadsDir?: string;
  internetRemoteEnabled?: boolean;
  internetRemotePassword?: string;
  keepAwakeEnabled?: boolean;
}

const DEFAULT_PROVIDERS: AuthProviderConfig = {
  smtpHost: '',
  smtpPort: 587,
  smtpSecure: false,
  smtpUser: '',
  smtpPass: '',
  smtpFrom: 'DUO Remote <no-reply@duo-remote.local>',
  smsProvider: '',
  twilioAccountSid: '',
  twilioAuthToken: '',
  twilioFrom: '',
  esmsApiKey: '',
  esmsSecretKey: '',
  esmsBrandname: '',
  smsWebhookUrl: '',
  telegramBotToken: '',
  telegramBotUsername: '',
  zaloOaAccessToken: '',
  zaloZnsTemplateId: '',
};

interface PendingChallenge {
  channel: AuthChannel;
  target: string;
  code: string;
  deviceName: string;
  expiresAt: number;
  attempts: number;
}

function b64url(input: Buffer | string): string {
  return Buffer.from(input)
    .toString('base64')
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/g, '');
}

function genDeviceId(): string {
  const a = crypto.randomInt(100, 999);
  const b = crypto.randomInt(100, 999);
  const c = crypto.randomInt(100, 999);
  return `${a}-${b}-${c}`;
}

function genInternetPassword(length = 10): string {
  const alphabet = 'abcdefghjkmnpqrstuvwxyz23456789';
  let out = '';
  for (let i = 0; i < length; i++) {
    out += alphabet[crypto.randomInt(0, alphabet.length)];
  }
  return out;
}

export class WindowsAuthStore {
  private filePath: string;
  private state: PersistedAuthState;
  private challenges = new Map<string, PendingChallenge>();

  constructor(dataDir: string) {
    fs.mkdirSync(dataDir, { recursive: true });
    this.filePath = path.join(dataDir, 'duo-auth.json');
    this.state = this.load();
  }

  private load(): PersistedAuthState {
    try {
      if (fs.existsSync(this.filePath)) {
        const parsed = JSON.parse(fs.readFileSync(this.filePath, 'utf8'));
        const hasValidPw =
          typeof parsed.internetRemotePassword === 'string' && parsed.internetRemotePassword.trim().length >= 6;
        const migrated: PersistedAuthState = {
          secret: parsed.secret || crypto.randomBytes(32).toString('hex'),
          deviceId: parsed.deviceId || genDeviceId(),
          relayUrl: typeof parsed.relayUrl === 'string' ? parsed.relayUrl : '',
          session: parsed.session || null,
          providers: { ...DEFAULT_PROVIDERS, ...(parsed.providers || {}) },
          customDownloadsDir: typeof parsed.customDownloadsDir === 'string' ? parsed.customDownloadsDir : '',
          internetRemoteEnabled: typeof parsed.internetRemoteEnabled === 'boolean' ? parsed.internetRemoteEnabled : true,
          internetRemotePassword: hasValidPw ? parsed.internetRemotePassword.trim() : genInternetPassword(10),
          keepAwakeEnabled: typeof parsed.keepAwakeEnabled === 'boolean' ? parsed.keepAwakeEnabled : false,
        };
        if (!hasValidPw || typeof parsed.internetRemoteEnabled !== 'boolean') {
          this.save(migrated);
        }
        return migrated;
      }
    } catch {
      // regenerate cleanly
    }
    const fresh: PersistedAuthState = {
      secret: crypto.randomBytes(32).toString('hex'),
      deviceId: genDeviceId(),
      relayUrl: '',
      session: null,
      providers: { ...DEFAULT_PROVIDERS },
      internetRemoteEnabled: true,
      internetRemotePassword: genInternetPassword(10),
      keepAwakeEnabled: false,
    };
    this.save(fresh);
    return fresh;
  }

  private save(next: PersistedAuthState = this.state): void {
    this.state = next;
    try {
      fs.writeFileSync(this.filePath, JSON.stringify(next, null, 2));
    } catch (err) {
      console.error('[AuthStore] Save failed:', err);
    }
  }

  public getDeviceId(): string {
    return this.state.deviceId;
  }

  public getRelayUrl(): string {
    return this.state.relayUrl;
  }

  public setRelayUrl(url: string): string {
    this.state.relayUrl = url.trim().replace(/\/+$/, '');
    this.save();
    return this.state.relayUrl;
  }

  public getSession(): VerifiedSession | null {
    return this.state.session;
  }

  public setSession(session: VerifiedSession | null): void {
    this.state.session = session;
    this.save();
  }

  public getCustomDownloadsDir(): string {
    return this.state.customDownloadsDir || '';
  }

  public setCustomDownloadsDir(dir: string): string {
    this.state.customDownloadsDir = (dir || '').trim();
    this.save();
    return this.state.customDownloadsDir;
  }

  public getInternetRemoteEnabled(): boolean {
    return this.state.internetRemoteEnabled !== false;
  }

  public setInternetRemoteEnabled(enabled: boolean): boolean {
    this.state.internetRemoteEnabled = Boolean(enabled);
    this.save();
    return this.state.internetRemoteEnabled;
  }

  public getInternetRemotePassword(): string {
    if (!this.state.internetRemotePassword || this.state.internetRemotePassword.length < 6) {
      this.state.internetRemotePassword = genInternetPassword(10);
      this.save();
    }
    return this.state.internetRemotePassword;
  }

  public setInternetRemotePassword(password: string): string {
    const clean = (password || '').trim() || genInternetPassword(10);
    this.state.internetRemotePassword = clean;
    this.save();
    return clean;
  }

  public getKeepAwakeEnabled(): boolean {
    return Boolean(this.state.keepAwakeEnabled);
  }

  public setKeepAwakeEnabled(enabled: boolean): boolean {
    this.state.keepAwakeEnabled = Boolean(enabled);
    this.save();
    return this.state.keepAwakeEnabled;
  }

  public getProviders(): AuthProviderConfig {
    return { ...this.state.providers };
  }

  public getProviderStatus() {
    const p = this.state.providers;
    return {
      email: Boolean(p.smtpHost && p.smtpUser && p.smtpPass),
      phone: Boolean(
        (p.twilioAccountSid && p.twilioAuthToken && p.twilioFrom) ||
          (p.esmsApiKey && p.esmsSecretKey) ||
          p.smsWebhookUrl
      ),
      telegram: Boolean(p.telegramBotToken),
      zalo: Boolean(p.zaloOaAccessToken),
      telegramBotUsername: p.telegramBotUsername || '',
    };
  }

  public updateProviders(partial: Partial<AuthProviderConfig>) {
    this.state.providers = { ...this.state.providers, ...partial };
    this.save();
    return this.getProviderStatus();
  }

  public async requestOtp(channel: AuthChannel, rawTarget: string, deviceName = os.hostname()) {
    // If a remote Cloud Relay URL is configured, delegate OTP request to Cloud Relay!
    if (this.state.relayUrl) {
      try {
        const res = await fetch(`${this.state.relayUrl}/api/auth/request-otp`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ channel, target: rawTarget, deviceName }),
        });
        return await res.json();
      } catch (err) {
        return { ok: false, error: `Cloud Relay unreachable: ${err instanceof Error ? err.message : String(err)}` };
      }
    }
    return this.requestOtpLocal(channel, rawTarget, deviceName);
  }

  public async verifyOtp(challengeId: string, code: string, deviceName = os.hostname(), osName = 'windows') {
    if (this.state.relayUrl) {
      try {
        const res = await fetch(`${this.state.relayUrl}/api/auth/verify-otp`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            challengeId,
            code,
            deviceId: this.state.deviceId,
            deviceName,
            os: osName,
          }),
        });
        const data = (await res.json()) as { ok: boolean; token?: string; session?: VerifiedSession; error?: string };
        if (data.ok && data.session && data.token && osName === 'windows') {
          this.setSession({ ...data.session, token: data.token });
        }
        return data;
      } catch (err) {
        return { ok: false, error: `Cloud Relay unreachable: ${err instanceof Error ? err.message : String(err)}` };
      }
    }
    return this.verifyOtpLocal(challengeId, code, deviceName, osName);
  }

  public async requestOtpLocal(channel: AuthChannel, rawTarget: string, deviceName = os.hostname()) {
    const target = String(rawTarget || '').trim();
    if (!target || target.length < 3) {
      return { ok: false, error: 'Please enter a valid recipient address or ID.' };
    }
    if (channel === 'email' && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(target)) {
      return { ok: false, error: 'Invalid email address format.' };
    }
    if (channel === 'phone' && !/^\+?\d{8,15}$/.test(target.replace(/[\s\-()]/g, ''))) {
      return { ok: false, error: 'Invalid phone number (8-15 digits).' };
    }

    const code = String(crypto.randomInt(100000, 999999));
    const challengeId = crypto.randomBytes(12).toString('hex');
    this.challenges.set(challengeId, {
      channel,
      target,
      code,
      deviceName,
      expiresAt: Date.now() + 5 * 60 * 1000,
      attempts: 0,
    });

    const delivery = await this.dispatchLocal(channel, target, code, deviceName);
    if (!delivery.ok) {
      this.challenges.delete(challengeId);
      return delivery;
    }

    return {
      ok: true,
      challengeId,
      channel,
      target,
      expiresInSec: 300,
      deliveryMode: delivery.mode,
      message: delivery.message,
      sandboxCode: delivery.sandboxCode,
    };
  }

  private async dispatchLocal(
    channel: AuthChannel,
    target: string,
    code: string,
    deviceName: string
  ): Promise<{ ok: boolean; mode?: string; message?: string; sandboxCode?: string; error?: string }> {
    const p = this.state.providers;
    const textMsg = `[DUO Remote] Ma xac thuc lan dau cho ${deviceName}: ${code} (hieu luc 5 phut).`;

    if (channel === 'telegram' && p.telegramBotToken) {
      try {
        let chatId = target.replace(/^@/, '');
        if (!/^-?\d+$/.test(chatId)) {
          const uRes = await fetch(`https://api.telegram.org/bot${p.telegramBotToken}/getUpdates?limit=50`);
          const uJson = (await uRes.json()) as { result?: Array<{ message?: { from?: { username?: string }; chat?: { id?: number; username?: string } } }> };
          const found = (uJson.result || []).find((u) => {
            const un = u.message?.from?.username || u.message?.chat?.username || '';
            return un.toLowerCase() === chatId.toLowerCase();
          });
          if (!found?.message?.chat?.id) {
            return {
              ok: false,
              error: `Tap /start in @${p.telegramBotUsername || 'your Telegram bot'} first, or enter your numeric Chat ID.`,
            };
          }
          chatId = String(found.message.chat.id);
        }
        const sRes = await fetch(`https://api.telegram.org/bot${p.telegramBotToken}/sendMessage`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            chat_id: chatId,
            text: `🔐 *DUO Remote — Verification Code*\n\nDevice: *${deviceName}*\nOTP Code: \`${code}\``,
            parse_mode: 'Markdown',
          }),
        });
        const sj = (await sRes.json()) as { ok?: boolean; description?: string };
        if (!sj.ok) throw new Error(sj.description || 'Telegram send error');
        return { ok: true, mode: 'live', message: `OTP sent via Telegram to ${target}` };
      } catch (err) {
        return { ok: false, error: `Telegram failed: ${err instanceof Error ? err.message : String(err)}` };
      }
    }

    if (channel === 'zalo' && p.zaloOaAccessToken) {
      try {
        const clean = target.replace(/[\s\-()]/g, '');
        const isPhone = /^\+?\d{8,15}$/.test(clean);
        if (isPhone && p.zaloZnsTemplateId) {
          const normalized = clean.startsWith('0') ? `84${clean.slice(1)}` : clean.replace(/^\+/, '');
          const res = await fetch('https://business.openapi.zalo.me/message/template', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', access_token: p.zaloOaAccessToken },
            body: JSON.stringify({
              phone: normalized,
              template_id: p.zaloZnsTemplateId,
              template_data: { otp: code },
              tracking_id: `duo_${Date.now()}`,
            }),
          });
          const j = (await res.json()) as { error?: number; message?: string };
          if (j.error && j.error !== 0) throw new Error(j.message || `Zalo ZNS error ${j.error}`);
          return { ok: true, mode: 'live', message: `OTP sent via Zalo ZNS to ${target}` };
        } else {
          const res = await fetch('https://openapi.zalo.me/v3.0/oa/message/cs', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', access_token: p.zaloOaAccessToken },
            body: JSON.stringify({ recipient: { user_id: clean }, message: { text: textMsg } }),
          });
          const j = (await res.json()) as { error?: number; message?: string };
          if (j.error && j.error !== 0) throw new Error(j.message || `Zalo OA error ${j.error}`);
          return { ok: true, mode: 'live', message: `OTP sent via Zalo OA to ${target}` };
        }
      } catch (err) {
        return { ok: false, error: `Zalo failed: ${err instanceof Error ? err.message : String(err)}` };
      }
    }

    if (channel === 'phone') {
      const clean = target.replace(/[\s\-()]/g, '');
      if (p.twilioAccountSid && p.twilioAuthToken && p.twilioFrom) {
        try {
          const auth = Buffer.from(`${p.twilioAccountSid}:${p.twilioAuthToken}`).toString('base64');
          const res = await fetch(
            `https://api.twilio.com/2010-04-01/Accounts/${p.twilioAccountSid}/Messages.json`,
            {
              method: 'POST',
              headers: { Authorization: `Basic ${auth}`, 'Content-Type': 'application/x-www-form-urlencoded' },
              body: new URLSearchParams({ To: clean.startsWith('+') ? clean : `+${clean}`, From: p.twilioFrom, Body: textMsg }),
            }
          );
          if (!res.ok) throw new Error(`Twilio HTTP ${res.status}`);
          return { ok: true, mode: 'live', message: `SMS OTP sent via Twilio to ${clean}` };
        } catch (err) {
          return { ok: false, error: `Twilio SMS failed: ${err instanceof Error ? err.message : String(err)}` };
        }
      }
      if (p.esmsApiKey && p.esmsSecretKey) {
        try {
          const res = await fetch('https://rest.esms.vn/MainService.svc/json/SendMultipleMessage_V4_post_json/', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              ApiKey: p.esmsApiKey,
              SecretKey: p.esmsSecretKey,
              Phone: clean,
              Content: textMsg,
              Brandname: p.esmsBrandname || 'Baotrixemay',
              SmsType: '2',
            }),
          });
          if (!res.ok) throw new Error(`eSMS HTTP ${res.status}`);
          return { ok: true, mode: 'live', message: `SMS OTP sent via eSMS to ${clean}` };
        } catch (err) {
          return { ok: false, error: `eSMS failed: ${err instanceof Error ? err.message : String(err)}` };
        }
      }
      if (p.smsWebhookUrl) {
        try {
          const res = await fetch(p.smsWebhookUrl, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ phone: clean, code, message: textMsg, deviceName }),
          });
          if (!res.ok) throw new Error(`Webhook HTTP ${res.status}`);
          return { ok: true, mode: 'live', message: `SMS OTP sent to ${clean}` };
        } catch (err) {
          return { ok: false, error: `SMS webhook failed: ${err instanceof Error ? err.message : String(err)}` };
        }
      }
    }

    if (channel === 'email' && p.smtpHost && p.smtpUser && p.smtpPass) {
      try {
        // Optional dynamic nodemailer if installed
        // eslint-disable-next-line @typescript-eslint/no-require-imports
        const nodemailer = require('nodemailer');
        const transporter = nodemailer.createTransport({
          host: p.smtpHost,
          port: p.smtpPort || 587,
          secure: Boolean(p.smtpSecure),
          auth: { user: p.smtpUser, pass: p.smtpPass },
        });
        await transporter.sendMail({
          from: p.smtpFrom,
          to: target,
          subject: `DUO Remote — Verification Code: ${code}`,
          text: textMsg,
        });
        return { ok: true, mode: 'live', message: `Email OTP sent to ${target}` };
      } catch (err) {
        return { ok: false, error: `SMTP Email failed: ${err instanceof Error ? err.message : String(err)}` };
      }
    }

    return {
      ok: true,
      mode: 'self_host_sandbox',
      sandboxCode: code,
      message: `Self-Host Mode (configure ${channel.toUpperCase()} credentials in Settings for live external delivery)`,
    };
  }

  public verifyOtpLocal(challengeId: string, code: string, deviceName = os.hostname(), osName = 'windows') {
    const ch = this.challenges.get(challengeId);
    if (!ch) return { ok: false, error: 'Verification challenge expired or not found.' };
    if (Date.now() > ch.expiresAt) {
      this.challenges.delete(challengeId);
      return { ok: false, error: 'Verification code expired.' };
    }
    ch.attempts++;
    if (ch.attempts > 5) {
      this.challenges.delete(challengeId);
      return { ok: false, error: 'Too many invalid attempts.' };
    }
    if (String(code || '').trim() !== ch.code) {
      return { ok: false, error: 'Incorrect 6-digit verification code.' };
    }

    this.challenges.delete(challengeId);
    const now = Date.now();
    const userId = crypto.createHash('sha256').update(`${ch.channel}:${ch.target}`).digest('hex').slice(0, 16);
    const body = b64url(JSON.stringify({ uid: userId, ch: ch.channel, tgt: ch.target, did: this.state.deviceId, iat: now }));
    const sig = b64url(crypto.createHmac('sha256', this.state.secret).update(body).digest());
    const token = `duo.v1.${body}.${sig}`;

    const session: VerifiedSession = {
      userId,
      channel: ch.channel,
      target: ch.target,
      deviceId: this.state.deviceId,
      deviceName,
      token,
      verifiedAt: now,
    };

    if (osName === 'windows') {
      this.setSession(session);
    }

    return { ok: true, token, session };
  }
}
