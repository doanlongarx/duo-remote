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

/**
 * Milestone 0 skeleton FFI bridge to core-bonding (duo_bonding.dll).
 * Strictly dormant while DUO_ADAPTIVE_BONDING_ENABLED=false; contains NO Wintun,
 * NO routing mutations, and NO interaction with legacy DuoNetMesh.
 */
export class AdaptiveBondingBridge {
  private lib: ReturnType<typeof koffi.load> | null = null;
  private dllPath: string | null = null;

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

    const found = this.resolveDllPath();
    if (!found) {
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

    if (!this.lib || this.dllPath !== found) {
      this.lib = koffi.load(found);
      this.dllPath = found;
    }

    const freeStr = this.lib.func('DuoBonding_FreeString', 'void', ['void*']);
    const ownedStr = koffi.disposable('DuoOwnedStr_' + Date.now(), 'str', (ptr: unknown) => {
      if (ptr) freeStr(ptr);
    });
    const getVersion = this.lib.func('DuoBonding_GetVersion', ownedStr, []);
    const getStatusJson = this.lib.func('DuoBonding_GetStatusJson', ownedStr, []);

    const coreVersion = (getVersion() as string | null) || null;
    const coreStatusJson = (getStatusJson() as string | null) || null;

    return {
      flagName: DUO_ADAPTIVE_BONDING_FLAG_NAME,
      defaultEnabled: DUO_ADAPTIVE_BONDING_ENABLED_DEFAULT,
      enabled,
      dllLoaded: true,
      dllPath: found,
      coreVersion,
      coreStatusJson,
    };
  }
}
