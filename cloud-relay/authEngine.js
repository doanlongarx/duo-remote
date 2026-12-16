const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

let nodemailer = null;
try {
  nodemailer = require('nodemailer');
} catch {
  // Optional if running inside environments without nodemailer
}

function loadEnvFile(envPath) {
  if (!fs.existsSync(envPath)) return;
  const lines = fs.readFileSync(envPath, 'utf8').split(/\r?\n/);
  for (const raw of lines) {
    const line = raw.trim();
    if (!line || line.startsWith('#')) continue;
    const eq = line.indexOf('=');
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    const val = line.slice(eq + 1).trim().replace(/^["']|["']$/g, '');
    if (!process.env[key]) process.env[key] = val;
  }
}

function base64UrlEncode(buf) {
  return Buffer.from(buf)
    .toString('base64')
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/g, '');
}

function base64UrlDecode(str) {
  const pad = str.length % 4 === 0 ? '' : '='.repeat(4 - (str.length % 4));
  return Buffer.from(str.replace(/-/g, '+').replace(/_/g, '/') + pad, 'base64');
}

class DuoAuthEngine {
  constructor(dataDir, initialProviders = {}) {
    loadEnvFile(path.join(dataDir, '..', '.env'));
    this.dataDir = dataDir;
    fs.mkdirSync(this.dataDir, { recursive: true });
    this.storePath = path.join(this.dataDir, 'auth-store.json');

    this.store = this.loadStore();
    if (!this.store.secret) {
      this.store.secret = process.env.AUTH_SECRET || crypto.randomBytes(32).toString('hex');
      this.saveStore();
    }
    this.providers = {
      smtpHost: process.env.SMTP_HOST || initialProviders.smtpHost || '',
      smtpPort: Number(process.env.SMTP_PORT || initialProviders.smtpPort || 587),
      smtpSecure: String(process.env.SMTP_SECURE || initialProviders.smtpSecure || 'false') === 'true',
      smtpUser: process.env.SMTP_USER || initialProviders.smtpUser || '',
      smtpPass: process.env.SMTP_PASS || initialProviders.smtpPass || '',
      smtpFrom: process.env.SMTP_FROM || initialProviders.smtpFrom || 'DUO Remote <no-reply@duo-remote.local>',
      smsProvider: process.env.SMS_PROVIDER || initialProviders.smsProvider || '',
      twilioAccountSid: process.env.TWILIO_ACCOUNT_SID || initialProviders.twilioAccountSid || '',
      twilioAuthToken: process.env.TWILIO_AUTH_TOKEN || initialProviders.twilioAuthToken || '',
      twilioFrom: process.env.TWILIO_FROM || initialProviders.twilioFrom || '',
      esmsApiKey: process.env.ESMS_API_KEY || initialProviders.esmsApiKey || '',
      esmsSecretKey: process.env.ESMS_SECRET_KEY || initialProviders.esmsSecretKey || '',
      esmsBrandname: process.env.ESMS_BRANDNAME || initialProviders.esmsBrandname || '',
      smsWebhookUrl: process.env.SMS_WEBHOOK_URL || initialProviders.smsWebhookUrl || '',
      telegramBotToken: process.env.TELEGRAM_BOT_TOKEN || initialProviders.telegramBotToken || '',
      telegramBotUsername: process.env.TELEGRAM_BOT_USERNAME || initialProviders.telegramBotUsername || '',
      zaloOaAccessToken: process.env.ZALO_OA_ACCESS_TOKEN || initialProviders.zaloOaAccessToken || '',
      zaloZnsTemplateId: process.env.ZALO_ZNS_TEMPLATE_ID || initialProviders.zaloZnsTemplateId || '',
      ...(this.store.providers || {}),
    };

    // Pending OTPs in memory: challengeId -> { channel, target, code, expiresAt, attempts }
    this.challenges = new Map();
  }

  loadStore() {
    try {
      if (fs.existsSync(this.storePath)) {
        return JSON.parse(fs.readFileSync(this.storePath, 'utf8'));
      }
    } catch {
      // reset corrupt store
    }
    return { secret: '', users: {}, devices: {}, providers: {} };
  }

  saveStore() {
    try {
      fs.writeFileSync(this.storePath, JSON.stringify(this.store, null, 2));
    } catch (err) {
      console.error('[Auth] Failed saving store:', err);
    }
  }

  updateProviders(next) {
    this.providers = { ...this.providers, ...next };
    this.store.providers = this.providers;
    this.saveStore();
    return this.getProviderStatus();
  }

  getProviderStatus() {
    return {
      email: Boolean(this.providers.smtpHost && this.providers.smtpUser && this.providers.smtpPass),
      phone: Boolean(
        (this.providers.twilioAccountSid && this.providers.twilioAuthToken && this.providers.twilioFrom) ||
          (this.providers.esmsApiKey && this.providers.esmsSecretKey) ||
          this.providers.smsWebhookUrl
      ),
      telegram: Boolean(this.providers.telegramBotToken),
      zalo: Boolean(this.providers.zaloOaAccessToken),
      telegramBotUsername: this.providers.telegramBotUsername || '',
    };
  }

  getSanitizedProviderConfig() {
    return {
      smtpHost: this.providers.smtpHost,
      smtpPort: this.providers.smtpPort,
      smtpSecure: this.providers.smtpSecure,
      smtpUser: this.providers.smtpUser,
      smtpFrom: this.providers.smtpFrom,
      hasSmtpPass: Boolean(this.providers.smtpPass),
      smsProvider: this.providers.smsProvider,
      twilioAccountSid: this.providers.twilioAccountSid,
      twilioFrom: this.providers.twilioFrom,
      hasTwilioToken: Boolean(this.providers.twilioAuthToken),
      esmsBrandname: this.providers.esmsBrandname,
      hasEsmsKeys: Boolean(this.providers.esmsApiKey && this.providers.esmsSecretKey),
      smsWebhookUrl: this.providers.smsWebhookUrl,
      telegramBotUsername: this.providers.telegramBotUsername,
      hasTelegramToken: Boolean(this.providers.telegramBotToken),
      zaloZnsTemplateId: this.providers.zaloZnsTemplateId,
      hasZaloToken: Boolean(this.providers.zaloOaAccessToken),
    };
  }

  normalizeTarget(channel, rawTarget) {
    const clean = String(rawTarget || '').trim();
    if (channel === 'email') return clean.toLowerCase();
    if (channel === 'phone') return clean.replace(/[\s\-()]/g, '');
    if (channel === 'telegram') return clean.replace(/^@/, '');
    if (channel === 'zalo') return clean.replace(/[\s\-()]/g, '');
    return clean;
  }

  validateTarget(channel, target) {
    if (!target || target.length < 3) return 'Please enter a valid recipient identifier.';
    if (channel === 'email' && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(target)) {
      return 'Invalid email address format.';
    }
    if (channel === 'phone' && !/^\+?\d{8,15}$/.test(target)) {
      return 'Invalid phone number (use 8-15 digits, e.g. +84901234567).';
    }
    if (channel === 'zalo' && !/^(\+?\d{8,15}|[a-zA-Z0-9_.\-]{4,64})$/.test(target)) {
      return 'Enter your Zalo phone number or Zalo User ID.';
    }
    return null;
  }

  async requestOtp(channel, rawTarget, deviceName = 'Device') {
    const validChannels = ['email', 'phone', 'telegram', 'zalo'];
    if (!validChannels.includes(channel)) {
      return { ok: false, error: 'Unsupported verification channel. Use email, phone, telegram, or zalo.' };
    }

    const target = this.normalizeTarget(channel, rawTarget);
    const validationError = this.validateTarget(channel, target);
    if (validationError) return { ok: false, error: validationError };

    const code = String(crypto.randomInt(100000, 999999));
    const challengeId = crypto.randomBytes(12).toString('hex');
    const expiresAt = Date.now() + 5 * 60 * 1000;

    this.challenges.set(challengeId, {
      channel,
      target,
      code,
      deviceName,
      expiresAt,
      attempts: 0,
    });

    // Prune expired challenges
    for (const [cid, item] of this.challenges.entries()) {
      if (item.expiresAt < Date.now()) this.challenges.delete(cid);
    }

    const delivery = await this.dispatchOtp(channel, target, code, deviceName);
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
      // Only populated when running in self-hosted sandbox mode (external API token not yet configured)
      sandboxCode: delivery.sandboxCode,
    };
  }

  async dispatchOtp(channel, target, code, deviceName) {
    const textMsg = `[DUO Remote] Ma xac thuc dang nhap lan dau cho ${deviceName}: ${code} (hieu luc 5 phut).`;

    if (channel === 'email') {
      if (nodemailer && this.providers.smtpHost && this.providers.smtpUser && this.providers.smtpPass) {
        try {
          const transporter = nodemailer.createTransport({
            host: this.providers.smtpHost,
            port: this.providers.smtpPort || 587,
            secure: Boolean(this.providers.smtpSecure),
            auth: { user: this.providers.smtpUser, pass: this.providers.smtpPass },
          });
          await transporter.sendMail({
            from: this.providers.smtpFrom,
            to: target,
            subject: `DUO Remote — Verification Code: ${code}`,
            text: textMsg,
            html: `<div style="font-family:Inter,Arial,sans-serif;background:#F6F4F0;padding:32px;color:#0A0A0A;">
              <div style="max-width:440px;margin:0 auto;background:#FFF;border-radius:20px;padding:28px;border:1px solid #E4E0D8;">
                <p style="font-size:11px;letter-spacing:2px;color:#D95D24;font-weight:700;margin:0 0 12px;">DUO REMOTE VERIFICATION</p>
                <h2 style="margin:0 0 10px;font-weight:600;">First-Time Device Sign-In</h2>
                <p style="font-size:13px;color:#5F5C57;line-height:1.5;">Use this 6-digit code to verify <b>${deviceName}</b>:</p>
                <div style="font-size:32px;font-weight:700;letter-spacing:8px;background:#0A0A0A;color:#FFF;padding:16px;border-radius:14px;text-align:center;margin:18px 0;">${code}</div>
                <p style="font-size:12px;color:#9A968F;margin:0;">Expires in 5 minutes. Ignore if you did not request this.</p>
              </div>
            </div>`,
          });
          return { ok: true, mode: 'live', message: `OTP sent via Email to ${target}` };
        } catch (err) {
          return { ok: false, error: `SMTP delivery failed: ${err.message}` };
        }
      }
      return {
        ok: true,
        mode: 'self_host_sandbox',
        sandboxCode: code,
        message: 'Self-Host Mode (configure SMTP in Relay Settings for live Email delivery)',
      };
    }

    if (channel === 'phone') {
      if (this.providers.twilioAccountSid && this.providers.twilioAuthToken && this.providers.twilioFrom) {
        try {
          const auth = Buffer.from(`${this.providers.twilioAccountSid}:${this.providers.twilioAuthToken}`).toString('base64');
          const form = new URLSearchParams({
            To: target.startsWith('+') ? target : `+${target}`,
            From: this.providers.twilioFrom,
            Body: textMsg,
          });
          const res = await fetch(
            `https://api.twilio.com/2010-04-01/Accounts/${this.providers.twilioAccountSid}/Messages.json`,
            {
              method: 'POST',
              headers: { Authorization: `Basic ${auth}`, 'Content-Type': 'application/x-www-form-urlencoded' },
              body: form,
            }
          );
          if (!res.ok) throw new Error(`Twilio HTTP ${res.status}`);
          return { ok: true, mode: 'live', message: `SMS OTP sent via Twilio to ${target}` };
        } catch (err) {
          return { ok: false, error: `Twilio SMS failed: ${err.message}` };
        }
      }
      if (this.providers.esmsApiKey && this.providers.esmsSecretKey) {
        try {
          const res = await fetch('https://rest.esms.vn/MainService.svc/json/SendMultipleMessage_V4_post_json/', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              ApiKey: this.providers.esmsApiKey,
              SecretKey: this.providers.esmsSecretKey,
              Phone: target,
              Content: textMsg,
              Brandname: this.providers.esmsBrandname || 'Baotrixemay',
              SmsType: '2',
            }),
          });
          if (!res.ok) throw new Error(`eSMS HTTP ${res.status}`);
          return { ok: true, mode: 'live', message: `SMS OTP sent via eSMS to ${target}` };
        } catch (err) {
          return { ok: false, error: `eSMS delivery failed: ${err.message}` };
        }
      }
      if (this.providers.smsWebhookUrl) {
        try {
          const res = await fetch(this.providers.smsWebhookUrl, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ phone: target, code, message: textMsg, deviceName }),
          });
          if (!res.ok) throw new Error(`SMS Webhook HTTP ${res.status}`);
          return { ok: true, mode: 'live', message: `SMS OTP dispatched to ${target}` };
        } catch (err) {
          return { ok: false, error: `SMS webhook failed: ${err.message}` };
        }
      }
      return {
        ok: true,
        mode: 'self_host_sandbox',
        sandboxCode: code,
        message: 'Self-Host Mode (configure Twilio / eSMS / Webhook in Relay Settings for live SMS)',
      };
    }

    if (channel === 'telegram') {
      if (this.providers.telegramBotToken) {
        try {
          let chatId = target;
          // If user supplied @username instead of numeric chat_id, check recent bot updates to resolve chat_id
          if (!/^-?\d+$/.test(chatId)) {
            const updatesRes = await fetch(
              `https://api.telegram.org/bot${this.providers.telegramBotToken}/getUpdates?limit=50`
            );
            const updatesJson = await updatesRes.json();
            const match = (updatesJson.result || []).find((u) => {
              const uName = u.message?.from?.username || u.message?.chat?.username || '';
              return uName.toLowerCase() === chatId.toLowerCase();
            });
            if (match?.message?.chat?.id) {
              chatId = String(match.message.chat.id);
            } else {
              return {
                ok: false,
                error: `Open @${this.providers.telegramBotUsername || 'your DUO bot'} on Telegram and tap /start first, or enter your numeric Telegram Chat ID.`,
              };
            }
          }
          const sendRes = await fetch(`https://api.telegram.org/bot${this.providers.telegramBotToken}/sendMessage`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              chat_id: chatId,
              text: `🔐 *DUO Remote — Verification Code*\n\nDevice: *${deviceName}*\nOTP Code: \`${code}\`\n\nValid for 5 minutes.`,
              parse_mode: 'Markdown',
            }),
          });
          const sendJson = await sendRes.json();
          if (!sendJson.ok) throw new Error(sendJson.description || 'Telegram API error');
          return { ok: true, mode: 'live', message: `OTP sent via Telegram Bot to ${target}` };
        } catch (err) {
          return { ok: false, error: `Telegram delivery failed: ${err.message}` };
        }
      }
      return {
        ok: true,
        mode: 'self_host_sandbox',
        sandboxCode: code,
        message: 'Self-Host Mode (add Telegram Bot Token in Relay Settings for live Telegram OTP)',
      };
    }

    if (channel === 'zalo') {
      if (this.providers.zaloOaAccessToken) {
        try {
          const isPhone = /^\+?\d{8,15}$/.test(target);
          if (isPhone && this.providers.zaloZnsTemplateId) {
            const normalizedPhone = target.startsWith('0') ? `84${target.slice(1)}` : target.replace(/^\+/, '');
            const res = await fetch('https://business.openapi.zalo.me/message/template', {
              method: 'POST',
              headers: {
                'Content-Type': 'application/json',
                access_token: this.providers.zaloOaAccessToken,
              },
              body: JSON.stringify({
                phone: normalizedPhone,
                template_id: this.providers.zaloZnsTemplateId,
                template_data: { otp: code },
                tracking_id: `duo_${Date.now()}`,
              }),
            });
            const j = await res.json();
            if (j.error && j.error !== 0) throw new Error(j.message || `Zalo ZNS error ${j.error}`);
            return { ok: true, mode: 'live', message: `OTP sent via Zalo ZNS to ${target}` };
          } else {
            const res = await fetch('https://openapi.zalo.me/v3.0/oa/message/cs', {
              method: 'POST',
              headers: {
                'Content-Type': 'application/json',
                access_token: this.providers.zaloOaAccessToken,
              },
              body: JSON.stringify({
                recipient: { user_id: target },
                message: { text: textMsg },
              }),
            });
            const j = await res.json();
            if (j.error && j.error !== 0) throw new Error(j.message || `Zalo OA error ${j.error}`);
            return { ok: true, mode: 'live', message: `OTP sent via Zalo OA to ${target}` };
          }
        } catch (err) {
          return { ok: false, error: `Zalo delivery failed: ${err.message}` };
        }
      }
      return {
        ok: true,
        mode: 'self_host_sandbox',
        sandboxCode: code,
        message: 'Self-Host Mode (add Zalo OA Access Token in Relay Settings for live Zalo OTP)',
      };
    }

    return { ok: false, error: 'Unsupported channel' };
  }

  verifyOtp(challengeId, code, deviceId, deviceName = 'Device', osName = 'unknown') {
    const ch = this.challenges.get(challengeId);
    if (!ch) return { ok: false, error: 'Verification challenge expired or not found.' };
    if (Date.now() > ch.expiresAt) {
      this.challenges.delete(challengeId);
      return { ok: false, error: 'Verification code expired. Please request a new code.' };
    }
    ch.attempts += 1;
    if (ch.attempts > 5) {
      this.challenges.delete(challengeId);
      return { ok: false, error: 'Too many incorrect attempts. Request a new code.' };
    }
    if (String(code || '').trim() !== ch.code) {
      return { ok: false, error: 'Incorrect 6-digit verification code.' };
    }

    this.challenges.delete(challengeId);

    const accountKey = `${ch.channel}:${ch.target}`;
    const existing = this.store.users[accountKey] || {
      userId: crypto.createHash('sha256').update(accountKey).digest('hex').slice(0, 16),
      channel: ch.channel,
      target: ch.target,
      createdAt: Date.now(),
      devices: [],
    };

    const assignedDeviceId = deviceId || this.generateDeviceId();
    const now = Date.now();
    const devEntry = {
      deviceId: assignedDeviceId,
      deviceName,
      os: osName,
      verifiedAt: now,
    };
    existing.devices = [
      devEntry,
      ...existing.devices.filter((d) => d.deviceId !== assignedDeviceId),
    ].slice(0, 20);
    this.store.users[accountKey] = existing;
    this.store.devices[assignedDeviceId] = {
      ...devEntry,
      userId: existing.userId,
      accountKey,
    };
    this.saveStore();

    const token = this.signToken({
      uid: existing.userId,
      ch: ch.channel,
      tgt: ch.target,
      did: assignedDeviceId,
      iat: now,
      exp: now + 365 * 24 * 60 * 60 * 1000, // 1 year trusted first-time auth
    });

    return {
      ok: true,
      token,
      session: {
        userId: existing.userId,
        channel: ch.channel,
        target: ch.target,
        deviceId: assignedDeviceId,
        deviceName,
        verifiedAt: now,
      },
    };
  }

  signToken(payload) {
    const body = base64UrlEncode(JSON.stringify(payload));
    const sig = base64UrlEncode(
      crypto.createHmac('sha256', this.store.secret).update(body).digest()
    );
    return `duo.v1.${body}.${sig}`;
  }

  verifyToken(token) {
    if (!token || typeof token !== 'string') return null;
    const parts = token.split('.');
    if (parts.length !== 4 || parts[0] !== 'duo' || parts[1] !== 'v1') return null;
    const [, , body, sig] = parts;
    const expected = base64UrlEncode(
      crypto.createHmac('sha256', this.store.secret).update(body).digest()
    );
    if (sig.length !== expected.length) return null;
    if (!crypto.timingSafeEqual(Buffer.from(sig), Buffer.from(expected))) return null;
    try {
      const payload = JSON.parse(base64UrlDecode(body).toString('utf8'));
      if (payload.exp && Date.now() > payload.exp) return null;
      return payload;
    } catch {
      return null;
    }
  }

  generateDeviceId() {
    const a = crypto.randomInt(100, 999);
    const b = crypto.randomInt(100, 999);
    const c = crypto.randomInt(100, 999);
    return `${a}-${b}-${c}`;
  }
}

module.exports = { DuoAuthEngine };
