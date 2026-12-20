import fs from 'fs';
import path from 'path';
import koffi from 'koffi';
import {
  DUO_ADAPTIVE_BONDING_ENABLED_DEFAULT,
  DUO_ADAPTIVE_BONDING_FLAG_NAME,
  DUO_TRUE_BONDING_VPS_ENABLED_DEFAULT,
  DUO_TRUE_BONDING_VPS_FLAG_NAME,
  isAdaptiveBondingEnabled,
  isTrueBondingVPSEnabled,
} from './featureFlag';

export interface AdaptiveBondingStubStatus {
  flagName: string;
  defaultEnabled: boolean;
  enabled: boolean;
  dllLoaded: boolean;
  dllPath: string | null;
  coreVersion: string | null;
  coreStatusJson: string | null;
}

export interface BondingCallResult<T = unknown> {
  ok: boolean;
  data?: T;
  error?: string;
}

/**
 * Resolves a DUO Adaptive Bonding runtime binary (`duo_bonding.dll`, `duo-watchdog.exe`, `wintun.dll`).
 * When packaged (`app.isPackaged === true`), strictly prioritizes `process.resourcesPath/bonding/<file>`.
 */
export function resolveBundledBondingFile(fileName: string): string | null {
  let isPackaged = false;
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const electron = require('electron');
    isPackaged = Boolean(electron && electron.app && electron.app.isPackaged);
  } catch {
    isPackaged = false;
  }

  const packagedPath = process.resourcesPath
    ? path.join(process.resourcesPath, 'bonding', fileName)
    : '';
  const buildPath = path.resolve(__dirname, '..', '..', 'build', 'bonding', fileName);
  const devDistPath = path.resolve(__dirname, '..', '..', '..', 'core-bonding', 'dist', 'windows', fileName);

  const candidates = isPackaged
    ? [packagedPath, buildPath, devDistPath]
    : [devDistPath, buildPath, packagedPath];

  for (const c of candidates) {
    if (c && fs.existsSync(c)) return c;
  }
  return null;
}

/**
 * Milestone 1-4 FFI bridge to core-bonding (duo_bonding.dll).
 * Strictly dormant while DUO_ADAPTIVE_BONDING_ENABLED=false; contains NO Wintun
 * or routing mutations until explicitly started with Administrator elevation.
 */
export class AdaptiveBondingBridge {
  private lib: ReturnType<typeof koffi.load> | null = null;
  private dllPath: string | null = null;
  private ownedStrType: ReturnType<typeof koffi.disposable> | null = null;

  public resolveDllPath(): string | null {
    return resolveBundledBondingFile('duo_bonding.dll');
  }

  public resolveWintunPath(): string | null {
    return resolveBundledBondingFile('wintun.dll');
  }

  public resolveWatchdogPath(): string | null {
    return resolveBundledBondingFile('duo-watchdog.exe');
  }

  private ensureLoaded(): boolean {
    const found = this.resolveDllPath();
    if (!found) return false;
    if (!this.lib || this.dllPath !== found) {
      this.lib = koffi.load(found);
      this.dllPath = found;
      const freeStr = this.lib.func('DuoBonding_FreeString', 'void', ['void*']);
      this.ownedStrType = koffi.disposable(`DuoOwnedStr_${Date.now()}`, 'str', (ptr: unknown) => {
        if (ptr) freeStr(ptr);
      });
    }
    return true;
  }

  private parseJson<T>(raw: unknown): BondingCallResult<T> {
    try {
      return JSON.parse(String(raw || '{}')) as BondingCallResult<T>;
    } catch {
      return { ok: false, error: 'Invalid JSON from duo_bonding.dll' };
    }
  }

  public probeSkeleton(forceLoadForTest = false): AdaptiveBondingStubStatus {
    const enabled = isAdaptiveBondingEnabled();
    if (!enabled && !forceLoadForTest) {
      return {
        flagName: DUO_ADAPTIVE_BONDING_FLAG_NAME,
        defaultEnabled: DUO_ADAPTIVE_BONDING_ENABLED_DEFAULT,
        enabled: false,
        dllLoaded: false,
        dllPath: this.resolveDllPath(),
        coreVersion: null,
        coreStatusJson: null,
      };
    }

    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return {
        flagName: DUO_ADAPTIVE_BONDING_FLAG_NAME,
        defaultEnabled: DUO_ADAPTIVE_BONDING_ENABLED_DEFAULT,
        enabled,
        dllLoaded: false,
        dllPath: null,
        coreVersion: null,
        coreStatusJson: null,
      };
    }

    const getVersion = this.lib.func('DuoBonding_GetVersion', this.ownedStrType, []);
    const getStatusJson = this.lib.func('DuoBonding_GetStatusJson', this.ownedStrType, []);

    const coreVersion = (getVersion() as string | null) || null;
    const coreStatusJson = (getStatusJson() as string | null) || null;

    return {
      flagName: DUO_ADAPTIVE_BONDING_FLAG_NAME,
      defaultEnabled: DUO_ADAPTIVE_BONDING_ENABLED_DEFAULT,
      enabled,
      dllLoaded: true,
      dllPath: this.dllPath,
      coreVersion,
      coreStatusJson,
    };
  }

  public initTrustStore(filePath: string): BondingCallResult {
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_InitTrustStore', this.ownedStrType, ['str']);
    return this.parseJson(fn(filePath));
  }

  public syncApprovedPeerToCore(peerId: string, deviceName: string, osName: string, method: string, secretHex: string): BondingCallResult {
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_ApprovePeer', this.ownedStrType, ['str', 'str', 'str', 'str', 'str']);
    return this.parseJson(fn(peerId, deviceName, osName, method, secretHex));
  }

  public startHostTunnel(listenAddr = '0.0.0.0:19846'): BondingCallResult<{ addr: string }> {
    if (!isAdaptiveBondingEnabled()) {
      return { ok: false, error: 'DUO_ADAPTIVE_BONDING_ENABLED is false' };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_StartHostTunnel', this.ownedStrType, ['str']);
    return this.parseJson<{ addr: string }>(fn(listenAddr));
  }

  public stopHostTunnel(): BondingCallResult {
    if (!this.lib || !this.ownedStrType) return { ok: true };
    const fn = this.lib.func('DuoBonding_StopHostTunnel', this.ownedStrType, []);
    return this.parseJson(fn());
  }

  public listHostLocalPaths(forceLoadForTest = false): BondingCallResult<unknown[]> {
    if (!isAdaptiveBondingEnabled() && !forceLoadForTest) {
      return { ok: false, error: 'DUO_ADAPTIVE_BONDING_ENABLED is false' };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_ListHostLocalPathsJson', this.ownedStrType, []);
    try {
      return { ok: true, data: JSON.parse(String(fn() || '[]')) as unknown[] };
    } catch {
      return { ok: false, error: 'Invalid local paths JSON' };
    }
  }

  public getSchedulerSnapshot(forceLoadForTest = false): BondingCallResult<Record<string, unknown>> {
    if (!isAdaptiveBondingEnabled() && !forceLoadForTest) {
      return { ok: false, error: 'DUO_ADAPTIVE_BONDING_ENABLED is false' };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_GetSchedulerSnapshotJson', this.ownedStrType, []);
    try {
      return { ok: true, data: JSON.parse(String(fn() || '{}')) as Record<string, unknown> };
    } catch {
      return { ok: false, error: 'Invalid scheduler JSON' };
    }
  }

  public setSchedulerConfig(goodputCapPct = 0.9, bloatThresholdMs = 18): BondingCallResult {
    if (!isAdaptiveBondingEnabled()) {
      return { ok: false, error: 'DUO_ADAPTIVE_BONDING_ENABLED is false' };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_SetSchedulerConfig', this.ownedStrType, ['double', 'double']);
    return this.parseJson(fn(goodputCapPct, bloatThresholdMs));
  }

  public evaluateWorkerDedup(
    hostWan: { publicIp: string; defaultGateway: string; transport: string },
    workerWan: {
      workerId: string;
      deviceModel?: string;
      wanTransport: string;
      publicIp: string;
      defaultGateway: string;
      selfTestOk: boolean;
      selfTestReason?: string;
    },
    forceLoadForTest = false
  ): BondingCallResult<Record<string, unknown>> {
    if (!isAdaptiveBondingEnabled() && !forceLoadForTest) {
      return { ok: false, error: 'DUO_ADAPTIVE_BONDING_ENABLED is false' };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_EvaluateWorkerDedupJson', this.ownedStrType, ['str', 'str']);
    return this.parseJson<Record<string, unknown>>(fn(JSON.stringify(hostWan), JSON.stringify(workerWan)));
  }

  public startWorkerTunnelWithWanIf(opts: {
    hostAddr: string;
    workerId: string;
    deviceName: string;
    secretHex: string;
    hostIfIndex?: number;
    wanIfIndex: number;
    wanTransport: string;
    publicIp?: string;
    defaultGateway?: string;
  }): BondingCallResult {
    if (!isAdaptiveBondingEnabled()) {
      return { ok: false, error: 'DUO_ADAPTIVE_BONDING_ENABLED is false' };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_StartWorkerTunnelOptionsJson', this.ownedStrType, ['str']);
    return this.parseJson(
      fn(
        JSON.stringify({
          ...opts,
          osName: 'windows',
          selfTestOk: true,
          thermalCapPct: 1.0,
        })
      )
    );
  }

  public isWindowsAdmin(forceLoadForTest = false): boolean {
    if (!isAdaptiveBondingEnabled() && !forceLoadForTest) {
      return false;
    }
    if (!this.ensureLoaded() || !this.lib) return false;
    const fn = this.lib.func('DuoBonding_IsWindowsAdmin', 'int', []);
    return Number(fn()) === 1;
  }

  public startWindowsHostTun(opts: {
    adapterName?: string;
    wintunDllPath?: string;
    mtu?: number;
    stateDir?: string;
    workerIps?: string[];
    controlEndpoints?: string[];
    vpsIps?: string[];
    upstreamDns?: string;
  } = {}): BondingCallResult<Record<string, unknown>> {
    if (!isAdaptiveBondingEnabled()) {
      return { ok: false, error: 'DUO_ADAPTIVE_BONDING_ENABLED is false' };
    }
    if (!this.isWindowsAdmin(true)) {
      return {
        ok: false,
        error: 'Cần quyền Administrator (UAC) để bật chế độ Gộp mạng Wintun trên bản Portable; giữ nguyên Direct Mode.',
      };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const payload = {
      ...opts,
      wintunDllPath: opts.wintunDllPath || this.resolveWintunPath() || undefined,
    };
    const fn = this.lib.func('DuoBonding_StartWindowsHostTunJson', this.ownedStrType, ['str']);
    return this.parseJson<Record<string, unknown>>(fn(JSON.stringify(payload)));
  }

  public stopHostTun(): BondingCallResult {
    if (!this.lib || !this.ownedStrType) return { ok: true };
    const fn = this.lib.func('DuoBonding_StopHostTun', this.ownedStrType, []);
    return this.parseJson(fn());
  }

  public getPacketEngineStats(forceLoadForTest = false): BondingCallResult<Record<string, unknown>> {
    if (!isAdaptiveBondingEnabled() && !forceLoadForTest) {
      return { ok: false, error: 'DUO_ADAPTIVE_BONDING_ENABLED is false' };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_GetPacketEngineStatsJson', this.ownedStrType, []);
    try {
      return { ok: true, data: JSON.parse(String(fn() || '{}')) as Record<string, unknown> };
    } catch {
      return { ok: false, error: 'Invalid packet engine stats JSON' };
    }
  }

  public startVPSTrueBonding(opts: {
    vpsAddr: string;
    pskHex: string;
    workerNextHops?: string[];
  }): BondingCallResult<Record<string, unknown>> {
    if (!isTrueBondingVPSEnabled()) {
      return { ok: false, error: `${DUO_TRUE_BONDING_VPS_FLAG_NAME} is false` };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_StartVPSTrueBondingJson', this.ownedStrType, ['str']);
    return this.parseJson<Record<string, unknown>>(
      fn(JSON.stringify({ ...opts, allowWhenFlagOff: true }))
    );
  }

  public stopVPSTrueBonding(): BondingCallResult<Record<string, unknown>> {
    if (!this.lib || !this.ownedStrType) {
      return {
        ok: true,
        data: {
          flagName: DUO_TRUE_BONDING_VPS_FLAG_NAME,
          defaultEnabled: DUO_TRUE_BONDING_VPS_ENABLED_DEFAULT,
          enabled: false,
          mode: 'Direct',
          reason: 'disabled',
        },
      };
    }
    const fn = this.lib.func('DuoBonding_StopVPSTrueBonding', this.ownedStrType, []);
    return this.parseJson<Record<string, unknown>>(fn());
  }

  public getVPSStatus(forceLoadForTest = false): BondingCallResult<Record<string, unknown>> {
    if (!isTrueBondingVPSEnabled() && !forceLoadForTest && !this.lib) {
      return {
        ok: true,
        data: {
          flagName: DUO_TRUE_BONDING_VPS_FLAG_NAME,
          defaultEnabled: DUO_TRUE_BONDING_VPS_ENABLED_DEFAULT,
          enabled: false,
          mode: 'Direct',
          reason: 'disabled',
          vpsHealthy: false,
          avgRttMs: 0,
          lossRate: 0,
          reorderHoldMs: 10,
          reorderSkipped: 0,
        },
      };
    }
    if (!this.ensureLoaded() || !this.lib || !this.ownedStrType) {
      return { ok: false, error: 'duo_bonding.dll not available' };
    }
    const fn = this.lib.func('DuoBonding_GetVPSStatusJson', this.ownedStrType, []);
    try {
      return { ok: true, data: JSON.parse(String(fn() || '{}')) as Record<string, unknown> };
    } catch {
      return { ok: false, error: 'Invalid VPS status JSON' };
    }
  }

  public emergencyOff(): number {
    if (!this.lib) return 0;
    const fn = this.lib.func('DuoBonding_EmergencyOff', 'int', []);
    return Number(fn());
  }
}
