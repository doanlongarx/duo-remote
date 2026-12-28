import { app, powerMonitor } from 'electron';
import { execFile } from 'child_process';
import fs from 'fs';
import http from 'http';
import path from 'path';
import { duoLogger } from './duoLogger';

export interface SecureDesktopState {
  active: boolean;
  desktop: string;
  screenLocked: boolean;
  serviceInstalled: boolean;
  serviceRunning: boolean;
  agentReachable: boolean;
  isSystemAgent: boolean;
  width: number;
  height: number;
}

export interface SecureDesktopFrameResult {
  ok: boolean;
  jpegBytes?: Uint8Array;
  width: number;
  height: number;
  desktop: string;
  secureDesktop: boolean;
}

const AGENT_HOST = '127.0.0.1';
const AGENT_PORT = 19847;
const SERVICE_NAME = 'DUOSecureDesktopSvc';
const PROGRAM_DATA_DIR = path.join(process.env.ProgramData || 'C:\\ProgramData', 'DUO');
const INSTALLED_EXE_PATH = path.join(PROGRAM_DATA_DIR, 'duo-secure-desktop.exe');

function resolveBundledSecureDesktopExe(): string {
  const candidates = [
    path.join(process.resourcesPath || '', 'secure-desktop', 'duo-secure-desktop.exe'),
    path.join(__dirname, '..', 'build', 'secure-desktop', 'duo-secure-desktop.exe'),
    path.join(app.getAppPath(), 'build', 'secure-desktop', 'duo-secure-desktop.exe'),
    INSTALLED_EXE_PATH,
  ];
  for (const p of candidates) {
    if (p && fs.existsSync(p)) return p;
  }
  return candidates[0];
}

function runPowerShell(script: string, timeoutMs = 10_000): Promise<{ ok: boolean; stdout: string; stderr: string }> {
  return new Promise((resolve) => {
    const encoded = Buffer.from(script, 'utf16le').toString('base64');
    execFile(
      'powershell.exe',
      ['-NoProfile', '-NonInteractive', '-EncodedCommand', encoded],
      { timeout: timeoutMs, windowsHide: true },
      (err, stdout, stderr) => {
        resolve({
          ok: !err,
          stdout: String(stdout || '').trim(),
          stderr: String(stderr || '').trim(),
        });
      }
    );
  });
}

function httpGetBuffer(
  urlPath: string,
  timeoutMs = 1200
): Promise<{ status: number; headers: http.IncomingHttpHeaders; body: Buffer } | null> {
  return new Promise((resolve) => {
    const req = http.request(
      {
        hostname: AGENT_HOST,
        port: AGENT_PORT,
        path: urlPath,
        method: 'GET',
        timeout: timeoutMs,
      },
      (res) => {
        const chunks: Buffer[] = [];
        res.on('data', (c: Buffer) => chunks.push(c));
        res.on('end', () => {
          resolve({
            status: res.statusCode || 0,
            headers: res.headers,
            body: Buffer.concat(chunks),
          });
        });
      }
    );
    req.on('timeout', () => {
      req.destroy();
      resolve(null);
    });
    req.on('error', () => resolve(null));
    req.end();
  });
}

function httpPostJson(urlPath: string, payload: Record<string, unknown>, timeoutMs = 600): Promise<boolean> {
  return new Promise((resolve) => {
    const raw = Buffer.from(JSON.stringify(payload), 'utf8');
    const req = http.request(
      {
        hostname: AGENT_HOST,
        port: AGENT_PORT,
        path: urlPath,
        method: 'POST',
        timeout: timeoutMs,
        headers: {
          'Content-Type': 'application/json',
          'Content-Length': raw.length,
        },
      },
      (res) => {
        res.resume();
        resolve((res.statusCode || 0) === 200);
      }
    );
    req.on('timeout', () => {
      req.destroy();
      resolve(false);
    });
    req.on('error', () => resolve(false));
    req.write(raw);
    req.end();
  });
}

export class SecureDesktopBridge {
  private state: SecureDesktopState = {
    active: false,
    desktop: 'Default',
    screenLocked: false,
    serviceInstalled: false,
    serviceRunning: false,
    agentReachable: false,
    isSystemAgent: false,
    width: 1920,
    height: 1080,
  };
  private pollTimer: NodeJS.Timeout | null = null;
  private listeners = new Set<(s: SecureDesktopState) => void>();
  private lastSvcInspectMs = 0;
  private started = false;

  public getState(): SecureDesktopState {
    return { ...this.state };
  }

  public isSecureDesktopActive(): boolean {
    return this.state.active || this.state.screenLocked;
  }

  public onStateChanged(cb: (s: SecureDesktopState) => void): () => void {
    this.listeners.add(cb);
    return () => this.listeners.delete(cb);
  }

  private emitIfChanged(next: SecureDesktopState): void {
    const prev = this.state;
    const changed =
      prev.active !== next.active ||
      prev.desktop !== next.desktop ||
      prev.screenLocked !== next.screenLocked ||
      prev.serviceInstalled !== next.serviceInstalled ||
      prev.serviceRunning !== next.serviceRunning ||
      prev.agentReachable !== next.agentReachable ||
      prev.isSystemAgent !== next.isSystemAgent;
    this.state = next;
    if (changed) {
      if (prev.active !== next.active) {
        duoLogger.info(
          'video',
          `Windows Secure Desktop transition -> active=${next.active} (desktop=${next.desktop}, locked=${next.screenLocked}, agent=${next.agentReachable}, system=${next.isSystemAgent})`
        );
      }
      const snap = { ...next };
      for (const cb of this.listeners) {
        try {
          cb(snap);
        } catch {
          // ignore
        }
      }
    }
  }

  public start(): void {
    if (this.started || process.platform !== 'win32') return;
    this.started = true;

    powerMonitor.on('lock-screen', () => {
      this.emitIfChanged({
        ...this.state,
        screenLocked: true,
        active: true,
        desktop: 'Winlogon',
      });
      void this.pollNow();
    });

    powerMonitor.on('unlock-screen', () => {
      this.emitIfChanged({
        ...this.state,
        screenLocked: false,
        active: false,
        desktop: 'Default',
      });
      void this.pollNow();
    });

    void this.inspectServiceOnce();
    void this.pollNow();
    this.pollTimer = setInterval(() => {
      void this.pollNow();
    }, 900);
  }

  public stop(): void {
    if (this.pollTimer) {
      clearInterval(this.pollTimer);
      this.pollTimer = null;
    }
    this.started = false;
  }

  public async inspectServiceOnce(): Promise<SecureDesktopState> {
    if (process.platform !== 'win32') return this.getState();
    this.lastSvcInspectMs = Date.now();
    const res = await runPowerShell(
      `$s = Get-Service -Name "${SERVICE_NAME}" -ErrorAction SilentlyContinue; if ($null -eq $s) { '{"installed":false,"running":false}' } else { ('{"installed":true,"running":' + ($s.Status -eq 'Running').ToString().ToLower() + '}') }`,
      4000
    );
    let installed = this.state.serviceInstalled;
    let running = this.state.serviceRunning;
    if (res.ok && res.stdout) {
      try {
        const p = JSON.parse(res.stdout) as { installed?: boolean; running?: boolean };
        installed = Boolean(p.installed);
        running = Boolean(p.running);
      } catch {
        // ignore
      }
    }
    this.emitIfChanged({
      ...this.state,
      serviceInstalled: installed,
      serviceRunning: running,
    });
    return this.getState();
  }

  public async pollNow(): Promise<SecureDesktopState> {
    if (process.platform !== 'win32') return this.getState();
    const resp = await httpGetBuffer('/status', 450);
    if (resp && resp.status === 200) {
      try {
        const j = JSON.parse(resp.body.toString('utf8')) as {
          desktop?: string;
          secureDesktop?: boolean;
          width?: number;
          height?: number;
          isSystem?: boolean;
        };
        const desktop = String(j.desktop || 'Default');
        const agentSecure = Boolean(j.secureDesktop);
        const active = this.state.screenLocked || agentSecure;
        this.emitIfChanged({
          ...this.state,
          active,
          desktop: active && desktop === 'Default' ? 'Winlogon' : desktop,
          agentReachable: true,
          isSystemAgent: Boolean(j.isSystem),
          serviceInstalled: this.state.serviceInstalled || Boolean(j.isSystem),
          serviceRunning: this.state.serviceRunning || Boolean(j.isSystem),
          width: Number(j.width || this.state.width || 1920),
          height: Number(j.height || this.state.height || 1080),
        });
        return this.getState();
      } catch {
        // ignore malformed status
      }
    }
    if (Date.now() - this.lastSvcInspectMs > 30_000) {
      void this.inspectServiceOnce();
    }
    this.emitIfChanged({
      ...this.state,
      active: this.state.screenLocked,
      desktop: this.state.screenLocked ? 'Winlogon' : 'Default',
      agentReachable: false,
      isSystemAgent: false,
    });
    return this.getState();
  }

  public async fetchFrame(maxWidth = 1280, quality = 72): Promise<SecureDesktopFrameResult> {
    const w = Math.max(320, Math.min(2560, Math.round(maxWidth || 1280)));
    const q = Math.max(40, Math.min(90, Math.round(quality || 72)));
    const resp = await httpGetBuffer(`/frame.jpg?w=${w}&q=${q}`, 1400);
    if (!resp || resp.status !== 200 || resp.body.length < 100) {
      return {
        ok: false,
        width: this.state.width,
        height: this.state.height,
        desktop: this.state.desktop,
        secureDesktop: this.isSecureDesktopActive(),
      };
    }
    const desktop = String(resp.headers['x-duo-desktop'] || this.state.desktop || 'Winlogon');
    const sec = String(resp.headers['x-duo-secure'] || '') === '1';
    const outW = Number(resp.headers['x-duo-width'] || this.state.width || 1280);
    const outH = Number(resp.headers['x-duo-height'] || this.state.height || 720);
    return {
      ok: true,
      jpegBytes: new Uint8Array(resp.body.buffer, resp.body.byteOffset, resp.body.byteLength),
      width: outW,
      height: outH,
      desktop,
      secureDesktop: sec || this.state.screenLocked,
    };
  }

  /**
   * Forwards input ONLY when Windows is currently on the Lock / Login / UAC Secure Desktop
   * AND the SYSTEM Secure Desktop agent is reachable on 127.0.0.1:19847.
   * On normal Default desktop this returns `false` immediately so standard Win32 input runs untouched.
   */
  public forwardInputIfSecureDesktop(msg: Record<string, unknown>): boolean {
    if (!this.isSecureDesktopActive() || !this.state.agentReachable) {
      return false;
    }
    const type = String(msg.type || '');
    let payload: Record<string, unknown> = msg;
    if (type === 'touch') {
      const act = String(msg.action || '');
      const tx = Number(msg.x || 0.5);
      const ty = Number(msg.y || 0.5);
      if (act === 'down') {
        payload = { type: 'mouse_button', button: 'left', action: 'down', x: tx, y: ty };
      } else if (act === 'move') {
        payload = { type: 'mouse_move', x: tx, y: ty };
      } else {
        payload = { type: 'mouse_button', button: 'left', action: 'up', x: tx, y: ty };
      }
    }
    void httpPostJson('/input', payload, 450);
    return true;
  }

  /**
   * 1-click standard UAC installation of DUOSecureDesktopSvc into C:\ProgramData\DUO\duo-secure-desktop.exe
   * so both DUO-Setup and DUO-Portable can display & unlock the Windows Lock/Login Screen seamlessly.
   */
  public async installService(): Promise<{ ok: boolean; state: SecureDesktopState; error?: string }> {
    if (process.platform !== 'win32') {
      return { ok: false, state: this.getState(), error: 'Chỉ hỗ trợ trên Windows.' };
    }
    const srcExe = resolveBundledSecureDesktopExe();
    if (!fs.existsSync(srcExe)) {
      return {
        ok: false,
        state: this.getState(),
        error: `Không tìm thấy tệp dịch vụ (${srcExe}).`,
      };
    }

    const escSrc = srcExe.replace(/'/g, "''");
    const escDstDir = PROGRAM_DATA_DIR.replace(/'/g, "''");
    const escDstExe = INSTALLED_EXE_PATH.replace(/'/g, "''");

    const innerCmd = [
      `New-Item -ItemType Directory -Path '${escDstDir}' -Force | Out-Null`,
      `sc.exe stop ${SERVICE_NAME} | Out-Null`,
      'Start-Sleep -Milliseconds 450',
      `Copy-Item -Path '${escSrc}' -Destination '${escDstExe}' -Force`,
      `sc.exe delete ${SERVICE_NAME} | Out-Null`,
      'Start-Sleep -Milliseconds 350',
      `sc.exe create ${SERVICE_NAME} binPath= "\\"${escDstExe}\\" --service" start= auto DisplayName= "DUO Secure Desktop Helper" | Out-Null`,
      `sc.exe description ${SERVICE_NAME} "Allows DUO Remote Desktop to display and interact with the Windows Lock and Login screen." | Out-Null`,
      `sc.exe failure ${SERVICE_NAME} reset= 86400 actions= restart/3000/restart/3000/restart/5000 | Out-Null`,
      `sc.exe start ${SERVICE_NAME} | Out-Null`,
    ].join('; ');

    const encodedInner = Buffer.from(innerCmd, 'utf16le').toString('base64');
    const runOrElevate = `
$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if ($isAdmin) {
  & powershell.exe -NoProfile -NonInteractive -EncodedCommand ${encodedInner}
} else {
  Start-Process -FilePath "powershell.exe" -ArgumentList "-NoProfile -NonInteractive -EncodedCommand ${encodedInner}" -Verb RunAs -Wait
}
`;
    const run = await runPowerShell(runOrElevate, 35_000);
    await new Promise((r) => setTimeout(r, 1400));
    await this.inspectServiceOnce();
    const after = await this.pollNow();
    if (after.serviceRunning || after.agentReachable) {
      duoLogger.info('system', 'DUOSecureDesktopSvc installed and running — Windows Lock/Login Screen capture ready!');
      return { ok: true, state: after };
    }
    return {
      ok: false,
      state: after,
      error: run.ok
        ? 'Chưa khởi động được dịch vụ DUOSecureDesktopSvc. Vui lòng thử lại với quyền Administrator.'
        : 'Bạn đã hủy hộp thoại xác nhận quyền Admin (UAC).',
    };
  }
}
