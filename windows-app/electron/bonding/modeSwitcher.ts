import { ChildProcess, execFile, spawn } from 'child_process';
import fs from 'fs';
import net from 'net';
import { ANDROID_MESH_PROXY_PORT, DuoNetMesh, MESH_PROXY_PORT } from '../netMesh';
import { AdaptiveBondingBridge, resolveBundledBondingFile } from './bondingBridge';
import { DUO_ADAPTIVE_BONDING_FLAG_NAME, isAdaptiveBondingEnabled } from './featureFlag';

export interface ModeSwitchResult {
  ok: boolean;
  adaptiveBondingEnabled: boolean;
  legacyNetMeshRunning: boolean;
  port19843Free: boolean;
  port19845Free: boolean;
  wintunActive?: boolean;
  watchdogPid?: number | null;
  statePath?: string | null;
  message?: string;
  error?: string;
}

export function checkTcpPortFree(port: number, host = '0.0.0.0'): Promise<boolean> {
  return new Promise((resolve) => {
    const tester = net.createServer();
    tester.once('error', () => resolve(false));
    tester.once('listening', () => {
      tester.close(() => resolve(true));
    });
    tester.listen(port, host);
  });
}

async function waitPortFree(port: number, timeoutMs = 2000): Promise<boolean> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await checkTcpPortFree(port)) return true;
    await new Promise((r) => setTimeout(r, 40));
  }
  return checkTcpPortFree(port);
}

/**
 * Coordinates clean, race-free switching between legacy DuoNetMesh (:19845 / :19843)
 * and DUO Adaptive Bonding (Wintun + gVisor netstack + Watchdog Fail-Open).
 *
 * Guarantees:
 * - When DUO_ADAPTIVE_BONDING_ENABLED=false: keeps DuoNetMesh intact (zero regression).
 * - When DUO_ADAPTIVE_BONDING_ENABLED=true: stops DuoNetMesh FIRST and verifies :19845 and :19843
 *   are completely released before starting Bonding Engine.
 * - Independent Emergency Off immediately shuts down TUN/tunnels and restores Direct Mode.
 */
export class BondingModeSwitcher {
  private chain: Promise<unknown> = Promise.resolve();
  private active = false;
  private watchdogProc: ChildProcess | null = null;
  private activeStatePath: string | null = null;
  private auxLegacyStopper?: () => Promise<void>;
  private auxLegacyStarter?: () => Promise<void>;
  private readonly meshPort: number;
  private readonly androidPort: number;
  private readonly onStartCoreEngine?: () => Promise<{
    ok: boolean;
    wintunActive?: boolean;
    statePath?: string;
    hbPath?: string;
    message?: string;
    error?: string;
  }>;

  constructor(
    private readonly netMesh: DuoNetMesh,
    private readonly bridge: AdaptiveBondingBridge,
    opts?: {
      stopAuxPort19843?: () => Promise<void>;
      startAuxPort19843?: () => Promise<void>;
      meshPort?: number;
      androidPort?: number;
      onStartCoreEngine?: () => Promise<{
        ok: boolean;
        wintunActive?: boolean;
        statePath?: string;
        hbPath?: string;
        message?: string;
        error?: string;
      }>;
    }
  ) {
    this.auxLegacyStopper = opts?.stopAuxPort19843;
    this.auxLegacyStarter = opts?.startAuxPort19843;
    this.meshPort = opts?.meshPort ?? netMesh.getProxyPort();
    this.androidPort = opts?.androidPort ?? ANDROID_MESH_PROXY_PORT;
    this.onStartCoreEngine = opts?.onStartCoreEngine;
  }

  public isActive(): boolean {
    return this.active;
  }

  public resolveWatchdogPath(): string | null {
    return resolveBundledBondingFile('duo-watchdog.exe');
  }

  private spawnWatchdogSupervisor(statePath: string, hbPath: string): number | null {
    this.stopWatchdogSupervisor();
    const wd = this.resolveWatchdogPath();
    if (!wd) return null;
    try {
      const child = spawn(
        wd,
        ['--supervise', '--state', statePath, '--heartbeat', hbPath, '--timeout-ms', '3000'],
        {
          detached: true,
          stdio: 'ignore',
          windowsHide: true,
        }
      );
      child.unref();
      this.watchdogProc = child;
      return child.pid ?? null;
    } catch {
      return null;
    }
  }

  private stopWatchdogSupervisor(): void {
    const p = this.watchdogProc;
    this.watchdogProc = null;
    if (p && p.pid) {
      try {
        process.kill(p.pid);
      } catch {
        // already exited
      }
    }
  }

  /**
   * Serialized toggle for DUO_ADAPTIVE_BONDING_ENABLED (safe under rapid repeated toggles).
   */
  public setEnabled(enabled: boolean): Promise<ModeSwitchResult> {
    const run = this.chain.then(() => this.applyToggle(enabled));
    this.chain = run.catch(() => {});
    return run;
  }

  private async applyToggle(enabled: boolean): Promise<ModeSwitchResult> {
    process.env[DUO_ADAPTIVE_BONDING_FLAG_NAME] = enabled ? 'true' : 'false';

    if (enabled) {
      // 1. Stop legacy DuoNetMesh (:19845) & any auxiliary :19843 listener cleanly FIRST.
      await this.netMesh.stopAsync();
      if (this.auxLegacyStopper) {
        await this.auxLegacyStopper();
      }
      const [free19843, free19845] = await Promise.all([
        waitPortFree(this.androidPort, 2000),
        waitPortFree(this.meshPort, 2000),
      ]);
      if (!free19843 || !free19845) {
        this.active = false;
        return {
          ok: false,
          adaptiveBondingEnabled: false,
          legacyNetMeshRunning: this.netMesh.isListening(),
          port19843Free: free19843,
          port19845Free: free19845,
          error: `Không thể giải phóng sạch port cũ (19843=${free19843}, 19845=${free19845})`,
        };
      }
      this.active = true;
      let wintunActive = false;
      let watchdogPid: number | null = null;
      let statePath: string | null = null;
      let message: string | undefined;

      if (this.onStartCoreEngine) {
        const coreRes = await this.onStartCoreEngine();
        wintunActive = Boolean(coreRes.wintunActive);
        statePath = coreRes.statePath || null;
        message = coreRes.message || coreRes.error;
        if (wintunActive && coreRes.statePath && coreRes.hbPath) {
          this.activeStatePath = coreRes.statePath;
          watchdogPid = this.spawnWatchdogSupervisor(coreRes.statePath, coreRes.hbPath);
        }
      }

      return {
        ok: true,
        adaptiveBondingEnabled: true,
        legacyNetMeshRunning: false,
        port19843Free: free19843,
        port19845Free: free19845,
        wintunActive,
        watchdogPid,
        statePath,
        message,
      };
    }

    // Switching OFF -> Immediate Emergency Off + restore legacy DuoNetMesh cleanly.
    await this.emergencyOff();
    await this.netMesh.start();
    if (this.auxLegacyStarter) {
      await this.auxLegacyStarter();
    }
    const [free19843, free19845] = await Promise.all([
      checkTcpPortFree(this.androidPort),
      checkTcpPortFree(this.meshPort),
    ]);
    return {
      ok: true,
      adaptiveBondingEnabled: isAdaptiveBondingEnabled(),
      legacyNetMeshRunning: this.netMesh.isListening(),
      port19843Free: free19843,
      port19845Free: free19845,
      wintunActive: false,
    };
  }

  /**
   * Independent Emergency Off: bypasses Scheduler completely, stops TUN/tunnels in-process,
   * invokes out-of-band duo-watchdog.exe --emergency-off to clear any /1 routes, and terminates supervisor.
   */
  public async emergencyOff(statePath?: string): Promise<{ ok: boolean; code: number }> {
    const code = this.bridge.emergencyOff();
    this.active = false;
    const effectiveState = statePath || this.activeStatePath || undefined;
    this.activeStatePath = null;
    const wd = this.resolveWatchdogPath();
    if (wd && effectiveState && fs.existsSync(effectiveState)) {
      await new Promise<void>((resolve) => {
        execFile(wd, ['--emergency-off', '--state', effectiveState], { timeout: 4000 }, () => resolve());
      });
    }
    this.stopWatchdogSupervisor();
    return { ok: code === 0, code };
  }
}
