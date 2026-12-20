import fs from 'fs';
import path from 'path';
import koffi from 'koffi';
import {
  DUO_ADAPTIVE_BONDING_ENABLED_DEFAULT,
  DUO_ADAPTIVE_BONDING_FLAG_NAME,
  isAdaptiveBondingEnabled,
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
 * Milestone 1 FFI bridge to core-bonding (duo_bonding.dll).
 * Strictly dormant while DUO_ADAPTIVE_BONDING_ENABLED=false; contains NO Wintun,
 * NO routing mutations, and NO interaction with legacy DuoNetMesh.
 */
export class AdaptiveBondingBridge {
  private lib: ReturnType<typeof koffi.load> | null = null;
  private dllPath: string | null = null;
  private ownedStrType: ReturnType<typeof koffi.disposable> | null = null;

  public resolveDllPath(): string | null {
    const candidates = [
      path.resolve(__dirname, '..', '..', 'build', 'bonding', 'duo_bonding.dll'),
      path.resolve(process.resourcesPath || '', 'bonding', 'duo_bonding.dll'),
      path.resolve(__dirname, '..', '..', '..', 'core-bonding', 'dist', 'windows', 'duo_bonding.dll'),
    ];
    for (const c of candidates) {
      if (c && fs.existsSync(c)) return c;
    }
    return null;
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

  public emergencyOff(): number {
    if (!this.lib) return 0;
    const fn = this.lib.func('DuoBonding_EmergencyOff', 'int', []);
    return Number(fn());
  }
}
