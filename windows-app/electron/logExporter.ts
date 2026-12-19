import crypto from 'crypto';
import { clipboard } from 'electron';
import fs from 'fs';
import os from 'os';
import path from 'path';
import { WindowsAuthStore } from './authStore';
import { DuoLogEntry, duoLogger } from './duoLogger';
import { Api, TelegramClient } from 'telegram';
import { StringSession } from 'telegram/sessions';

const DEFAULT_TG_API_ID = 32443170;
const DEFAULT_TG_API_HASH = '29378c8e00cae3e4e3b6b13eed7c97cc';

function normalizePhoneE164(raw: string): string {
  const digits = (raw || '').replace(/[^\d+]/g, '').trim();
  if (!digits) return '';
  if (digits.startsWith('+')) return digits;
  if (digits.startsWith('00')) return `+${digits.slice(2)}`;
  if (digits.startsWith('0')) return `+84${digits.slice(1)}`;
  if (digits.startsWith('84')) return `+${digits}`;
  return `+${digits}`;
}

export interface TelegramLogSession {
  authMode?: 'phone' | 'bot';
  phone?: string;
  stringSession?: string;
  botToken: string;
  botUsername: string;
  chatId: string;
  userName: string;
  firstName: string;
  loggedInAt: number;
}

export interface AntigravityBridgeConfig {
  lsAddress: string;
  csrfToken: string;
  projectId: string;
}

interface PersistedIntegrations {
  telegram: TelegramLogSession;
  antigravity: AntigravityBridgeConfig;
}

export interface LogIntegrationsStatus {
  antigravity: {
    connected: boolean;
    source: 'env' | 'saved' | 'none';
    lsAddress: string;
    projectId: string;
    inboxDir: string;
  };
  telegram: {
    loggedIn: boolean;
    authMode: 'phone' | 'bot';
    phone: string;
    hasPhoneSession: boolean;
    hasBotToken: boolean;
    botUsername: string;
    chatId: string;
    userName: string;
    firstName: string;
    loggedInAt: number;
  };
}

export interface PeerLogFetcher {
  (): Promise<{ deviceName: string; ip: string; os: string; text: string; errorCount: number; warnCount: number }[]>;
}

function fmtLogTs(ts: number): string {
  const d = new Date(ts);
  const pad = (n: number, l = 2) => String(n).padStart(l, '0');
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`;
}

function fileStamp(): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}-${pad(d.getHours())}${pad(d.getMinutes())}${pad(d.getSeconds())}`;
}

function sanitizeFilePart(s: string): string {
  return (s || 'device').replace(/[^a-zA-Z0-9._-]+/g, '_').slice(0, 32) || 'device';
}

export class DuoLogExporter {
  private filePath: string;
  private state: PersistedIntegrations;
  private authStore: WindowsAuthStore | null;
  private peerLogFetcher?: PeerLogFetcher;
  private inboxDir: string;
  private workspaceInboxDir: string | null = null;
  private pendingTgClient: TelegramClient | null = null;
  private pendingTgPhone = '';
  private pendingTgCodeHash = '';

  constructor(userDataDir: string, authStore: WindowsAuthStore | null) {
    fs.mkdirSync(userDataDir, { recursive: true });
    this.filePath = path.join(userDataDir, 'log-integrations.json');
    this.authStore = authStore;
    this.inboxDir = path.join(os.homedir(), 'Downloads', 'DUO', 'antigravity-inbox');
    fs.mkdirSync(this.inboxDir, { recursive: true });

    // If running inside the workspace repository, mirror reports into workspace logs/antigravity-inbox too
    const candidates = [
      path.resolve(__dirname, '..', '..', 'logs', 'antigravity-inbox'),
      'd:\\Remote Desktop - Android\\logs\\antigravity-inbox',
    ];
    for (const c of candidates) {
      const parent = path.dirname(path.dirname(c));
      if (fs.existsSync(parent)) {
        try {
          fs.mkdirSync(c, { recursive: true });
          this.workspaceInboxDir = c;
          break;
        } catch {
          // ignore
        }
      }
    }

    this.state = this.load();
    this.captureEnvAntigravityConfig();
  }

  public setPeerLogFetcher(fetcher: PeerLogFetcher): void {
    this.peerLogFetcher = fetcher;
  }

  private load(): PersistedIntegrations {
    const empty: PersistedIntegrations = {
      telegram: {
        authMode: 'phone',
        phone: '',
        stringSession: '',
        botToken: '',
        botUsername: '',
        chatId: '',
        userName: '',
        firstName: '',
        loggedInAt: 0,
      },
      antigravity: {
        lsAddress: '',
        csrfToken: '',
        projectId: '',
      },
    };
    try {
      if (fs.existsSync(this.filePath)) {
        const parsed = JSON.parse(fs.readFileSync(this.filePath, 'utf8'));
        return {
          telegram: { ...empty.telegram, ...(parsed.telegram || {}) },
          antigravity: { ...empty.antigravity, ...(parsed.antigravity || {}) },
        };
      }
    } catch {
      // regenerate cleanly
    }
    return empty;
  }

  private save(): void {
    try {
      fs.writeFileSync(this.filePath, JSON.stringify(this.state, null, 2), 'utf8');
    } catch (err) {
      duoLogger.warn('system', `Failed to save log integrations: ${err instanceof Error ? err.message : String(err)}`);
    }
  }

  private captureEnvAntigravityConfig(): void {
    const envAddr = (process.env.ANTIGRAVITY_LS_ADDRESS || '').trim();
    const envToken = (process.env.ANTIGRAVITY_CSRF_TOKEN || '').trim();
    const envProj = (process.env.ANTIGRAVITY_PROJECT_ID || '').trim();
    if (envAddr && envToken) {
      // Persist latest active Antigravity bridge metadata in local %APPDATA%\DUO so standalone launches can still check it
      this.state.antigravity = {
        lsAddress: envAddr,
        csrfToken: envToken,
        projectId: envProj || this.state.antigravity.projectId,
      };
      this.save();
    }
  }

  private resolveAntigravityConfig(): { lsAddress: string; csrfToken: string; projectId: string; source: 'env' | 'saved' | 'none' } {
    const envAddr = (process.env.ANTIGRAVITY_LS_ADDRESS || '').trim();
    const envToken = (process.env.ANTIGRAVITY_CSRF_TOKEN || '').trim();
    const envProj = (process.env.ANTIGRAVITY_PROJECT_ID || '').trim();
    if (envAddr && envToken) {
      return {
        lsAddress: envAddr,
        csrfToken: envToken,
        projectId: envProj || this.state.antigravity.projectId || '',
        source: 'env',
      };
    }
    if (this.state.antigravity.lsAddress && this.state.antigravity.csrfToken) {
      return {
        lsAddress: this.state.antigravity.lsAddress,
        csrfToken: this.state.antigravity.csrfToken,
        projectId: this.state.antigravity.projectId || '',
        source: 'saved',
      };
    }
    return { lsAddress: '', csrfToken: '', projectId: '', source: 'none' };
  }

  private resolveTelegramToken(): string {
    return (
      this.state.telegram.botToken.trim() ||
      this.authStore?.getProviders().telegramBotToken?.trim() ||
      ''
    );
  }

  private resolveTelegramApi(): { apiId: number; apiHash: string } {
    const envId = Number(process.env.TELEGRAM_API_ID || 0);
    const envHash = (process.env.TELEGRAM_API_HASH || '').trim();
    if (envId > 0 && envHash) return { apiId: envId, apiHash: envHash };
    return { apiId: DEFAULT_TG_API_ID, apiHash: DEFAULT_TG_API_HASH };
  }

  public getStatus(): LogIntegrationsStatus {
    const ag = this.resolveAntigravityConfig();
    const token = this.resolveTelegramToken();
    const tg = this.state.telegram;
    const hasPhoneSession = Boolean((tg.stringSession || '').trim());
    const authMode: 'phone' | 'bot' = hasPhoneSession ? 'phone' : (tg.authMode || (token && tg.chatId ? 'bot' : 'phone'));
    return {
      antigravity: {
        connected: Boolean(ag.lsAddress && ag.csrfToken),
        source: ag.source,
        lsAddress: ag.lsAddress,
        projectId: ag.projectId,
        inboxDir: this.workspaceInboxDir || this.inboxDir,
      },
      telegram: {
        loggedIn: hasPhoneSession || Boolean(token && tg.chatId),
        authMode,
        phone: tg.phone || '',
        hasPhoneSession,
        hasBotToken: Boolean(token),
        botUsername: tg.botUsername || this.authStore?.getProviders().telegramBotUsername || '',
        chatId: tg.chatId,
        userName: tg.userName,
        firstName: tg.firstName,
        loggedInAt: tg.loggedInAt,
      },
    };
  }

  // ===== TELEGRAM MTProto PHONE LOGIN (ported from Hires-DACV2, sends .txt to Saved Messages) =====
  public async startTelegramPhoneLogin(rawPhone: string): Promise<{
    ok: boolean;
    stage?: 'wait_code' | 'ready';
    phone?: string;
    status?: LogIntegrationsStatus;
    error?: string;
  }> {
    const phone = normalizePhoneE164(rawPhone);
    if (!phone || phone.replace(/\D/g, '').length < 8) {
      return { ok: false, error: 'Số điện thoại không hợp lệ (ví dụ: 0912345678 hoặc +84912345678).' };
    }
    try {
      const { apiId, apiHash } = this.resolveTelegramApi();
      if (this.pendingTgClient) {
        try { await this.pendingTgClient.disconnect(); } catch { /* ignore */ }
        this.pendingTgClient = null;
      }
      const client = new TelegramClient(new StringSession(''), apiId, apiHash, {
        connectionRetries: 3,
      });
      await client.connect();
      const sendRes = await client.sendCode({ apiId, apiHash }, phone);
      this.pendingTgClient = client;
      this.pendingTgPhone = phone;
      this.pendingTgCodeHash = sendRes.phoneCodeHash;
      duoLogger.info('network', 'Telegram OTP requested via phone login');
      return { ok: true, stage: 'wait_code', phone, status: this.getStatus() };
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      duoLogger.warn('network', `Telegram phone login sendCode failed: ${msg}`);
      return { ok: false, error: `Không gửi được mã Telegram: ${msg}` };
    }
  }

  public async submitTelegramPhoneCode(rawCode: string): Promise<{
    ok: boolean;
    stage?: 'wait_password' | 'ready';
    passwordHint?: string;
    status?: LogIntegrationsStatus;
    error?: string;
  }> {
    const code = (rawCode || '').replace(/\s+/g, '').trim();
    const client = this.pendingTgClient;
    if (!client || !this.pendingTgPhone || !this.pendingTgCodeHash) {
      return { ok: false, error: 'Phiên nhập OTP đã hết hạn. Vui lòng gửi lại mã.' };
    }
    if (!code) {
      return { ok: false, error: 'Vui lòng nhập mã xác nhận Telegram.' };
    }
    try {
      await client.invoke(
        new Api.auth.SignIn({
          phoneNumber: this.pendingTgPhone,
          phoneCodeHash: this.pendingTgCodeHash,
          phoneCode: code,
        })
      );
      return await this.finalizePendingPhoneSession(client);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (msg.includes('SESSION_PASSWORD_NEEDED')) {
        let hint = '';
        try {
          const pw = await client.invoke(new Api.account.GetPassword());
          hint = pw.hint || '';
        } catch {
          // ignore
        }
        return { ok: true, stage: 'wait_password', passwordHint: hint, status: this.getStatus() };
      }
      return { ok: false, error: `Mã xác nhận không đúng hoặc hết hạn: ${msg}` };
    }
  }

  public async submitTelegramPassword(password: string): Promise<{
    ok: boolean;
    stage?: 'ready';
    status?: LogIntegrationsStatus;
    error?: string;
  }> {
    const client = this.pendingTgClient;
    if (!client) {
      return { ok: false, error: 'Phiên đăng nhập Telegram đã hết hạn. Vui lòng thử lại.' };
    }
    if (!password) {
      return { ok: false, error: 'Vui lòng nhập mật khẩu 2FA Telegram.' };
    }
    try {
      const { apiId, apiHash } = this.resolveTelegramApi();
      await client.signInWithPassword(
        { apiId, apiHash },
        {
          password: async () => password,
          onError: (e: Error) => { throw e; },
        }
      );
      return await this.finalizePendingPhoneSession(client);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      return { ok: false, error: `Mật khẩu 2FA không đúng: ${msg}` };
    }
  }

  private async finalizePendingPhoneSession(client: TelegramClient): Promise<{
    ok: boolean;
    stage: 'ready';
    status: LogIntegrationsStatus;
  }> {
    const me = (await client.getMe()) as { id?: { toString(): string }; username?: string; firstName?: string };
    const sessionStr = String((client.session as unknown as { save: () => string | void }).save() ?? '');
    this.state.telegram = {
      ...this.state.telegram,
      authMode: 'phone',
      phone: this.pendingTgPhone,
      stringSession: sessionStr,
      chatId: 'me',
      userName: me?.username || '',
      firstName: me?.firstName || 'Saved Messages',
      loggedInAt: Date.now(),
    };
    this.save();
    this.pendingTgClient = null;
    this.pendingTgCodeHash = '';
    try { await client.disconnect(); } catch { /* ignore */ }
    duoLogger.info('network', `Telegram phone login success (${this.state.telegram.userName ? '@' + this.state.telegram.userName : this.state.telegram.firstName})`);
    return { ok: true, stage: 'ready', status: this.getStatus() };
  }

  public updateAntigravityConfig(cfg: Partial<AntigravityBridgeConfig>): LogIntegrationsStatus {
    if (typeof cfg.lsAddress === 'string') this.state.antigravity.lsAddress = cfg.lsAddress.trim();
    if (typeof cfg.csrfToken === 'string' && cfg.csrfToken.trim()) this.state.antigravity.csrfToken = cfg.csrfToken.trim();
    if (typeof cfg.projectId === 'string') this.state.antigravity.projectId = cfg.projectId.trim();
    this.save();
    return this.getStatus();
  }

  public formatEntriesToText(
    entries: DuoLogEntry[],
    meta: { deviceName: string; os: string; version: string; extraNote?: string }
  ): { text: string; errorCount: number; warnCount: number } {
    const errorCount = entries.filter((e) => e.level === 'error').length;
    const warnCount = entries.filter((e) => e.level === 'warn').length;
    const header = [
      '============================================================',
      `DUO REMOTE DIAGNOSTIC LOGS · v${meta.version}`,
      `Device: ${meta.deviceName} (${meta.os})`,
      `Exported: ${new Date().toISOString()}`,
      `Summary: ${entries.length} entries | ${errorCount} errors | ${warnCount} warnings`,
      meta.extraNote ? `Note: ${meta.extraNote}` : '',
      '============================================================',
      '',
    ]
      .filter(Boolean)
      .join('\n');

    const body = entries
      .map(
        (e) =>
          `[${fmtLogTs(e.ts)}] [${e.level.toUpperCase()}] [${e.category}/${e.source}] ${e.message}${
            e.data && Object.keys(e.data).length > 0 ? ` | ${JSON.stringify(e.data)}` : ''
          }`
      )
      .join('\n');

    return { text: `${header}${body}\n`, errorCount, warnCount };
  }

  private async buildReportBundle(opts?: {
    customLogText?: string;
    deviceName?: string;
    os?: string;
    version?: string;
    errorCount?: number;
    warnCount?: number;
    includeConnectedPeers?: boolean;
    note?: string;
  }): Promise<{
    deviceName: string;
    osName: string;
    version: string;
    fullText: string;
    errorCount: number;
    warnCount: number;
    totalLines: number;
    fileName: string;
  }> {
    const deviceName = opts?.deviceName || os.hostname();
    const osName = opts?.os || 'windows';
    const version = opts?.version || '6.4.2';

    let mainText = '';
    let errorCount = opts?.errorCount ?? 0;
    let warnCount = opts?.warnCount ?? 0;

    if (opts?.customLogText && opts.customLogText.trim().length > 0) {
      mainText = opts.customLogText.trim() + '\n';
      if (opts.errorCount === undefined) {
        errorCount = (mainText.match(/\[ERROR\]/gi) || []).length;
      }
      if (opts.warnCount === undefined) {
        warnCount = (mainText.match(/\[WARN\]/gi) || []).length;
      }
    } else {
      const entries = duoLogger.getLogs({ limit: 800 });
      const formatted = this.formatEntriesToText(entries, {
        deviceName,
        os: osName,
        version,
        extraNote: opts?.note,
      });
      mainText = formatted.text;
      errorCount = formatted.errorCount;
      warnCount = formatted.warnCount;
    }

    let fleetSection = '';
    let mergedPeerCount = 0;
    if (opts?.includeConnectedPeers && this.peerLogFetcher) {
      try {
        const peerLogs = await this.peerLogFetcher();
        for (const pl of peerLogs) {
          errorCount += pl.errorCount;
          warnCount += pl.warnCount;
          mergedPeerCount++;
          fleetSection += `\n\n-------------------- PEER: ${pl.deviceName} (${pl.os} · ${pl.ip}) --------------------\n${pl.text}`;
        }
      } catch {
        // non-fatal
      }
    }

    const fullText = `${mainText}${fleetSection}`.trim() + '\n';
    const totalLines = fullText.split('\n').length;
    const prefix = opts?.includeConnectedPeers && mergedPeerCount > 0 ? 'DUO-Merged-Logs' : 'DUO-Logs';
    const fileName = `${prefix}-${sanitizeFilePart(deviceName)}-${fileStamp()}.txt`;

    return { deviceName, osName, version, fullText, errorCount, warnCount, totalLines, fileName };
  }

  private persistReportTxt(fileName: string, content: string): string {
    const primaryPath = path.join(this.inboxDir, fileName);
    fs.writeFileSync(primaryPath, content, 'utf8');
    if (this.workspaceInboxDir) {
      try {
        const wsPath = path.join(this.workspaceInboxDir, fileName);
        fs.writeFileSync(wsPath, content, 'utf8');
        return wsPath;
      } catch {
        // fallback to Downloads path
      }
    }
    return primaryPath;
  }

  /**
   * Send diagnostic logs directly to Antigravity via official ConversationService/CreateConversation
   * (with automatic .txt archival + clipboard fallback if Antigravity LS is offline).
   */
  public async sendToAntigravity(opts?: {
    customLogText?: string;
    deviceName?: string;
    os?: string;
    version?: string;
    errorCount?: number;
    warnCount?: number;
    includeConnectedPeers?: boolean;
    note?: string;
  }): Promise<{
    ok: boolean;
    mode: 'antigravity_api' | 'saved_and_copied';
    conversationId?: string;
    savedPath: string;
    fileName: string;
    errorCount: number;
    warnCount: number;
    totalLines: number;
    message: string;
    error?: string;
  }> {
    const bundle = await this.buildReportBundle(opts);
    const savedPath = this.persistReportTxt(bundle.fileName, bundle.fullText);

    // Keep prompt excerpt crisp while linking the full saved .txt file on disk
    const maxChars = 16000;
    const excerpt =
      bundle.fullText.length > maxChars
        ? `${bundle.fullText.slice(0, 2000)}\n...\n[Truncated ${bundle.fullText.length - maxChars} chars — see full file at ${savedPath}]\n...\n${bundle.fullText.slice(-13500)}`
        : bundle.fullText;

    const promptText = [
      `Nhật ký chẩn đoán được gửi trực tiếp từ ứng dụng DUO v${bundle.version} (${bundle.deviceName} · ${bundle.osName}).`,
      `• File .txt đầy đủ đã lưu tại: ${savedPath}`,
      `• Thống kê: ${bundle.totalLines} dòng | ${bundle.errorCount} lỗi (ERROR) | ${bundle.warnCount} cảnh báo (WARN)`,
      opts?.note ? `• Ghi chú người dùng: ${opts.note}` : '',
      '',
      'Hãy kiểm tra log bên dưới, tìm nguyên nhân gốc rễ các lỗi/cảnh báo (nếu có) và sửa ngay giúp tôi:',
      '',
      '```text',
      excerpt,
      '```',
    ]
      .filter((x) => x !== undefined)
      .join('\n');

    const ag = this.resolveAntigravityConfig();
    if (ag.lsAddress && ag.csrfToken) {
      try {
        const body: Record<string, unknown> = {
          title: `DUO Log — ${bundle.deviceName} (${bundle.errorCount} lỗi · ${bundle.warnCount} cảnh báo)`,
          tags: ['duo-logs', 'live-diagnostics'],
          prompt: [{ text: promptText }],
        };
        if (ag.projectId) body.projectId = ag.projectId;

        const resp = await fetch(
          `http://${ag.lsAddress}/product.v1.ConversationService/CreateConversation`,
          {
            method: 'POST',
            headers: {
              'Content-Type': 'application/json',
              'Connect-Protocol-Version': '1',
              'x-antigravity-csrf-token': ag.csrfToken,
            },
            body: JSON.stringify(body),
            signal: AbortSignal.timeout(12000),
          }
        );

        if (resp.ok) {
          const json = (await resp.json()) as { conversation?: { id?: string } };
          const convId = json?.conversation?.id || '';
          duoLogger.info('system', `Sent diagnostic logs straight to Antigravity`, {
            conversationId: convId,
            device: bundle.deviceName,
            errors: bundle.errorCount,
            savedPath,
          });
          return {
            ok: true,
            mode: 'antigravity_api',
            conversationId: convId,
            savedPath,
            fileName: bundle.fileName,
            errorCount: bundle.errorCount,
            warnCount: bundle.warnCount,
            totalLines: bundle.totalLines,
            message: convId
              ? `Đã gửi thẳng tới Antigravity! (ID: ${convId.slice(0, 8)}…)`
              : 'Đã gửi thẳng tới Antigravity!',
          };
        } else {
          const errTxt = await resp.text().catch(() => `HTTP ${resp.status}`);
          duoLogger.warn('system', `Antigravity API returned ${resp.status}, falling back to inbox + clipboard`, {
            detail: errTxt.slice(0, 200),
          });
        }
      } catch (err) {
        duoLogger.warn(
          'system',
          `Antigravity LS unreachable (${err instanceof Error ? err.message : String(err)}), saved to inbox + clipboard`
        );
      }
    }

    // Reliable fallback: saved .txt report + ready-to-paste prompt in clipboard
    try {
      clipboard.writeText(promptText);
    } catch {
      // ignore if clipboard unavailable
    }
    duoLogger.info('system', `Saved Antigravity log bundle to ${savedPath} and copied prompt`);
    return {
      ok: true,
      mode: 'saved_and_copied',
      savedPath,
      fileName: bundle.fileName,
      errorCount: bundle.errorCount,
      warnCount: bundle.warnCount,
      totalLines: bundle.totalLines,
      message: `Đã lưu file ${bundle.fileName} & sao chép sẵn prompt cho Antigravity!`,
    };
  }

  /**
   * Step 1 of Telegram Login: Validate Bot Token via getMe and generate 1-click Telegram deep link!
   */
  public async startTelegramLogin(rawBotToken?: string): Promise<{
    ok: boolean;
    botUsername?: string;
    botName?: string;
    deepLink?: string;
    nonce?: string;
    offset?: number;
    error?: string;
  }> {
    const token = (rawBotToken || '').trim() || this.resolveTelegramToken();
    if (!token || !token.includes(':')) {
      return { ok: false, error: 'Vui lòng nhập Telegram Bot Token hợp lệ (tạo tại @BotFather).' };
    }
    try {
      const meRes = await fetch(`https://api.telegram.org/bot${token}/getMe`, {
        signal: AbortSignal.timeout(10000),
      });
      const meJson = (await meRes.json()) as {
        ok?: boolean;
        description?: string;
        result?: { username?: string; first_name?: string };
      };
      if (!meJson.ok || !meJson.result?.username) {
        return { ok: false, error: meJson.description || 'Bot Token không hợp lệ hoặc bị từ chối bởi Telegram.' };
      }

      const botUsername = meJson.result.username;
      const botName = meJson.result.first_name || botUsername;
      this.state.telegram.botToken = token;
      this.state.telegram.botUsername = botUsername;
      this.save();
      this.authStore?.updateProviders({ telegramBotToken: token, telegramBotUsername: botUsername });

      // Grab current update offset so we only watch NEW /start messages
      let nextOffset = 0;
      try {
        const updRes = await fetch(`https://api.telegram.org/bot${token}/getUpdates?limit=1&offset=-1`, {
          signal: AbortSignal.timeout(6000),
        });
        const updJson = (await updRes.json()) as { ok?: boolean; result?: { update_id: number }[] };
        if (updJson.ok && updJson.result && updJson.result.length > 0) {
          nextOffset = updJson.result[updJson.result.length - 1].update_id + 1;
        }
      } catch {
        // non-fatal
      }

      const nonce = `duo_${crypto.randomBytes(4).toString('hex')}`;
      const deepLink = `https://t.me/${botUsername}?start=${nonce}`;
      duoLogger.info('network', `Telegram login started via @${botUsername}`);
      return {
        ok: true,
        botUsername,
        botName,
        deepLink,
        nonce,
        offset: nextOffset,
      };
    } catch (err) {
      return { ok: false, error: `Không kết nối được Telegram API: ${err instanceof Error ? err.message : String(err)}` };
    }
  }

  /**
   * Step 2 of Telegram Login: Poll getUpdates until user clicks Start in Telegram!
   */
  public async pollTelegramLogin(
    nonce: string,
    offset = 0
  ): Promise<{ ok: boolean; loggedIn: boolean; nextOffset: number; status: LogIntegrationsStatus; error?: string }> {
    const token = this.resolveTelegramToken();
    if (!token) {
      return { ok: false, loggedIn: false, nextOffset: offset, status: this.getStatus(), error: 'Missing bot token' };
    }
    try {
      const url = `https://api.telegram.org/bot${token}/getUpdates?timeout=1&offset=${offset}`;
      const res = await fetch(url, { signal: AbortSignal.timeout(8000) });
      const json = (await res.json()) as {
        ok?: boolean;
        description?: string;
        result?: Array<{
          update_id: number;
          message?: {
            text?: string;
            chat?: { id: number | string; username?: string; first_name?: string; title?: string };
            from?: { username?: string; first_name?: string };
          };
        }>;
      };
      if (!json.ok) {
        return {
          ok: false,
          loggedIn: false,
          nextOffset: offset,
          status: this.getStatus(),
          error: json.description || 'Telegram getUpdates failed',
        };
      }

      let nextOffset = offset;
      const updates = json.result || [];
      let matchedChat: { id: string; userName: string; firstName: string } | null = null;

      for (const u of updates) {
        if (u.update_id >= nextOffset) nextOffset = u.update_id + 1;
        const msg = u.message;
        const chat = msg?.chat;
        if (!chat?.id) continue;
        const text = (msg?.text || '').trim();
        // Match exact deep-link nonce first, or any /start message sent after login started
        if (text.includes(nonce) || (offset > 0 && text.startsWith('/start'))) {
          matchedChat = {
            id: String(chat.id),
            userName: msg?.from?.username || chat.username || '',
            firstName: msg?.from?.first_name || chat.first_name || chat.title || 'Telegram User',
          };
          break;
        }
      }

      if (matchedChat) {
        this.state.telegram.chatId = matchedChat.id;
        this.state.telegram.userName = matchedChat.userName;
        this.state.telegram.firstName = matchedChat.firstName;
        this.state.telegram.loggedInAt = Date.now();
        this.save();

        // Send friendly confirmation back to user's Telegram chat
        void fetch(`https://api.telegram.org/bot${token}/sendMessage`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            chat_id: matchedChat.id,
            text: `✅ Đăng nhập DUO Remote Logs thành công!\n• Thiết bị: ${os.hostname()} (Windows)\n• Từ giờ bạn có thể gửi file nhật ký (.txt) thẳng vào chat này.`,
          }),
        }).catch(() => {});

        duoLogger.info('network', `Telegram logged in as ${matchedChat.userName ? '@' + matchedChat.userName : matchedChat.firstName}`, {
          chatId: matchedChat.id,
        });
        return { ok: true, loggedIn: true, nextOffset, status: this.getStatus() };
      }

      return { ok: true, loggedIn: false, nextOffset, status: this.getStatus() };
    } catch (err) {
      return {
        ok: false,
        loggedIn: false,
        nextOffset: offset,
        status: this.getStatus(),
        error: err instanceof Error ? err.message : String(err),
      };
    }
  }

  /**
   * Direct manual login with Bot Token + Chat ID (for power users or Telegram Groups/Channels)
   */
  public async saveManualTelegramLogin(
    rawBotToken: string,
    rawChatId: string
  ): Promise<{ ok: boolean; status: LogIntegrationsStatus; error?: string }> {
    const token = rawBotToken.trim() || this.resolveTelegramToken();
    const chatId = rawChatId.trim();
    if (!token || !token.includes(':')) {
      return { ok: false, status: this.getStatus(), error: 'Bot Token không hợp lệ.' };
    }
    if (!chatId) {
      return { ok: false, status: this.getStatus(), error: 'Vui lòng nhập Chat ID.' };
    }

    try {
      const meRes = await fetch(`https://api.telegram.org/bot${token}/getMe`, { signal: AbortSignal.timeout(8000) });
      const meJson = (await meRes.json()) as { ok?: boolean; description?: string; result?: { username?: string } };
      if (!meJson.ok || !meJson.result?.username) {
        return { ok: false, status: this.getStatus(), error: meJson.description || 'Bot Token không hợp lệ.' };
      }

      let userName = '';
      let firstName = `Chat ${chatId}`;
      try {
        const chatRes = await fetch(
          `https://api.telegram.org/bot${token}/getChat?chat_id=${encodeURIComponent(chatId)}`,
          { signal: AbortSignal.timeout(6000) }
        );
        const chatJson = (await chatRes.json()) as {
          ok?: boolean;
          result?: { username?: string; first_name?: string; title?: string };
        };
        if (chatJson.ok && chatJson.result) {
          userName = chatJson.result.username || '';
          firstName = chatJson.result.first_name || chatJson.result.title || firstName;
        }
      } catch {
        // non-fatal
      }

      this.state.telegram = {
        botToken: token,
        botUsername: meJson.result.username,
        chatId,
        userName,
        firstName,
        loggedInAt: Date.now(),
      };
      this.save();
      this.authStore?.updateProviders({ telegramBotToken: token, telegramBotUsername: meJson.result.username });

      duoLogger.info('network', `Telegram login saved manually (${userName ? '@' + userName : chatId})`);
      return { ok: true, status: this.getStatus() };
    } catch (err) {
      return {
        ok: false,
        status: this.getStatus(),
        error: `Lỗi kết nối Telegram: ${err instanceof Error ? err.message : String(err)}`,
      };
    }
  }

  public logoutTelegram(clearBotToken = false): LogIntegrationsStatus {
    this.state.telegram.authMode = 'phone';
    this.state.telegram.phone = '';
    this.state.telegram.stringSession = '';
    this.state.telegram.chatId = '';
    this.state.telegram.userName = '';
    this.state.telegram.firstName = '';
    this.state.telegram.loggedInAt = 0;
    if (this.pendingTgClient) {
      void this.pendingTgClient.disconnect().catch(() => {});
      this.pendingTgClient = null;
    }
    this.pendingTgPhone = '';
    this.pendingTgCodeHash = '';
    if (clearBotToken) {
      this.state.telegram.botToken = '';
      this.state.telegram.botUsername = '';
    }
    this.save();
    duoLogger.info('network', 'Logged out of Telegram log exporter');
    return this.getStatus();
  }

  /**
   * Export diagnostic logs as a real .txt file and upload directly via Telegram Bot API sendDocument!
   */
  public async sendLogsTxtToTelegram(opts?: {
    customLogText?: string;
    deviceName?: string;
    os?: string;
    version?: string;
    errorCount?: number;
    warnCount?: number;
    includeConnectedPeers?: boolean;
    note?: string;
  }): Promise<{
    ok: boolean;
    needsLogin?: boolean;
    fileName?: string;
    savedPath?: string;
    sentTo?: string;
    messageId?: number;
    error?: string;
  }> {
    const sessionStr = (this.state.telegram.stringSession || '').trim();
    const token = this.resolveTelegramToken();
    const chatId = this.state.telegram.chatId.trim();
    if (!sessionStr && (!token || !chatId)) {
      return {
        ok: false,
        needsLogin: true,
        error: 'Chưa đăng nhập Telegram. Vui lòng đăng nhập bằng số điện thoại Telegram trước khi gửi file .txt.',
      };
    }

    const bundle = await this.buildReportBundle(opts);
    const savedPath = this.persistReportTxt(bundle.fileName, bundle.fullText);

    const caption = [
      `📋 DUO v${bundle.version} Diagnostic Logs`,
      `• Thiết bị: ${bundle.deviceName} (${bundle.osName})`,
      `• Thống kê: ${bundle.totalLines} dòng | ${bundle.errorCount} lỗi | ${bundle.warnCount} cảnh báo`,
      opts?.note ? `• Ghi chú: ${opts.note}` : '',
    ]
      .filter(Boolean)
      .join('\n')
      .slice(0, 1000);

    // Preferred mode: Phone login MTProto session -> send straight to Saved Messages ("me")!
    if (sessionStr) {
      let client: TelegramClient | null = null;
      try {
        const { apiId, apiHash } = this.resolveTelegramApi();
        client = new TelegramClient(new StringSession(sessionStr), apiId, apiHash, { connectionRetries: 3 });
        await client.connect();
        await client.sendFile('me', { file: savedPath, caption });
        const sentTo = this.state.telegram.userName
          ? `@${this.state.telegram.userName} (Saved Messages)`
          : 'Saved Messages';
        duoLogger.info('network', `Sent ${bundle.fileName} to Telegram Saved Messages`);
        return { ok: true, fileName: bundle.fileName, savedPath, sentTo };
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err);
        duoLogger.error('network', `Telegram MTProto sendFile error: ${msg}`);
        return { ok: false, fileName: bundle.fileName, savedPath, error: msg };
      } finally {
        if (client) {
          try { await client.disconnect(); } catch { /* ignore */ }
        }
      }
    }

    try {
      const form = new FormData();
      form.append('chat_id', chatId);
      form.append('caption', caption);
      const blob = new Blob([bundle.fullText], { type: 'text/plain; charset=utf-8' });
      form.append('document', blob, bundle.fileName);

      const res = await fetch(`https://api.telegram.org/bot${token}/sendDocument`, {
        method: 'POST',
        body: form,
        signal: AbortSignal.timeout(20000),
      });
      const json = (await res.json()) as {
        ok?: boolean;
        description?: string;
        result?: { message_id?: number };
      };
      if (!json.ok) {
        const errMsg = json.description || `Telegram HTTP ${res.status}`;
        duoLogger.error('network', `Failed to send .txt logs to Telegram: ${errMsg}`);
        return { ok: false, fileName: bundle.fileName, savedPath, error: errMsg };
      }

      const sentTo = this.state.telegram.userName
        ? `@${this.state.telegram.userName}`
        : this.state.telegram.firstName || chatId;

      duoLogger.info('network', `Sent ${bundle.fileName} to Telegram (${sentTo})`, {
        messageId: json.result?.message_id,
        lines: bundle.totalLines,
      });
      return {
        ok: true,
        fileName: bundle.fileName,
        savedPath,
        sentTo,
        messageId: json.result?.message_id,
      };
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      duoLogger.error('network', `Telegram sendDocument error: ${msg}`);
      return { ok: false, fileName: bundle.fileName, savedPath, error: msg };
    }
  }
}
