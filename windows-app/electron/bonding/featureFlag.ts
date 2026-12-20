export const DUO_ADAPTIVE_BONDING_FLAG_NAME = 'DUO_ADAPTIVE_BONDING_ENABLED';

/**
 * Compile-time default MUST remain false until Phase 1 passes acceptance criteria.
 * When false, legacy DuoNetMesh remains completely untouched.
 */
export const DUO_ADAPTIVE_BONDING_ENABLED_DEFAULT = false;

export function isAdaptiveBondingEnabled(): boolean {
  const raw = (process.env[DUO_ADAPTIVE_BONDING_FLAG_NAME] || '').trim().toLowerCase();
  return raw === '1' || raw === 'true' || raw === 'yes';
}
