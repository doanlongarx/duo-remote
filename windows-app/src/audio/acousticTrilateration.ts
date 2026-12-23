import type { SpeakerPositionRole } from './spatialAudioEngine';

const MIN_DISTANCE_M = 0.1;
const MAX_DISTANCE_M = 10.0;

function clamp(val: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, val));
}

function snapMeters(val: number): number {
  return Math.round(val * 10) / 10;
}

function classifyRole(xMeters: number, yMeters: number): SpeakerPositionRole {
  const x = Number.isFinite(xMeters) ? xMeters : 0;
  const y = Number.isFinite(yMeters) ? yMeters : 1;
  const angleDeg = (Math.atan2(x, y) * 180) / Math.PI;
  const absAngle = Math.abs(angleDeg);
  if (absAngle <= 18) return 'Centre';
  if (absAngle <= 65) return angleDeg < 0 ? 'Front Left' : 'Front Right';
  if (absAngle <= 120) return angleDeg < 0 ? 'Surround Left' : 'Surround Right';
  return angleDeg < 0 ? 'Rear Left' : 'Rear Right';
}

export interface PeerRangingGeometryInput {
  deviceId: string;
  name: string;
  /** Validated Host-to-Peer center distance in meters (> 0 if ok) */
  distanceM: number;
  /** Optional Host Left-speaker to Peer distance (m) */
  distLM?: number | null;
  /** Optional Host Right-speaker to Peer distance (m) */
  distRM?: number | null;
  /** Previous 2D coordinates on the canvas (used for Front/Back continuity & fallback) */
  prevX?: number;
  prevY?: number;
  /** Whether prevX/prevY came from a real user drag or previous measurement */
  hasManualPrior?: boolean;
}

export interface PairwiseDistanceEdge {
  idA: string;
  idB: string;
  distanceM: number;
  weight?: number;
  spreadCm?: number;
}

export interface SpatialLayout2DInput {
  hostId: string;
  /**
   * 'landscape': Left/Right speakers sit on -X/+X axis (all PCs/Laptops and landscape Android).
   * 'portrait': Stereo earpiece/bottom speakers sit on +Y/-Y axis (portrait Android phone/tablet).
   */
  hostOrientation?: 'landscape' | 'portrait';
  /** Default physical spacing between Host L and R speakers (m). Auto-refined when >=2 stereo peers exist. */
  defaultStereoBaselineM?: number;
  peers: PeerRangingGeometryInput[];
  pairwiseDistances: PairwiseDistanceEdge[];
}

export type DirectionSolveMethod = 'trilateration_2d' | 'stereo_tdoa' | 'distance_only';

export interface SolvedPeerPosition2D {
  deviceId: string;
  name: string;
  xMeters: number;
  yMeters: number;
  distanceM: number;
  /** Azimuth in degrees: 0° = Centre (+Y), -90° = Left (-X), +90° = Right (+X), ±180° = Rear (-Y) */
  azimuthDeg: number;
  role: SpeakerPositionRole;
  method: DirectionSolveMethod;
}

export interface SpatialLayout2DResult {
  positions: SolvedPeerPosition2D[];
  solvedByTrilateration: boolean;
  anchorCount: number;
  pairwiseCount: number;
  rmsErrorCm: number;
  estimatedBaselineM: number;
}

/**
 * Symmetric Jacobi eigensolver for small N x N matrices (N <= 16).
 * Returns eigenvalues sorted descending along with corresponding unit eigenvectors.
 */
function symmetricJacobiEigen(mat: number[][]): { values: number[]; vectors: number[][] } {
  const n = mat.length;
  const a = mat.map((row) => row.slice());
  const v: number[][] = Array.from({ length: n }, (_, i) =>
    Array.from({ length: n }, (_, j) => (i === j ? 1 : 0))
  );

  for (let iter = 0; iter < 120; iter++) {
    let p = 0;
    let q = 1;
    let maxOff = 0;
    for (let i = 0; i < n; i++) {
      for (let j = i + 1; j < n; j++) {
        const val = Math.abs(a[i][j]);
        if (val > maxOff) {
          maxOff = val;
          p = i;
          q = j;
        }
      }
    }
    if (maxOff < 1e-11) break;

    const app = a[p][p];
    const aqq = a[q][q];
    const apq = a[p][q];
    const tau = (aqq - app) / (2 * apq);
    const t = tau >= 0 ? 1 / (tau + Math.sqrt(1 + tau * tau)) : -1 / (-tau + Math.sqrt(1 + tau * tau));
    const c = 1 / Math.sqrt(1 + t * t);
    const s = t * c;

    a[p][p] = app - t * apq;
    a[q][q] = aqq + t * apq;
    a[p][q] = 0;
    a[q][p] = 0;

    for (let k = 0; k < n; k++) {
      if (k === p || k === q) continue;
      const akp = a[k][p];
      const akq = a[k][q];
      a[k][p] = c * akp - s * akq;
      a[p][k] = a[k][p];
      a[k][q] = s * akp + c * akq;
      a[q][k] = a[k][q];
    }
    for (let k = 0; k < n; k++) {
      const vkp = v[k][p];
      const vkq = v[k][q];
      v[k][p] = c * vkp - s * vkq;
      v[k][q] = s * vkp + c * vkq;
    }
  }

  const indices = Array.from({ length: n }, (_, i) => i).sort((i, j) => a[j][j] - a[i][i]);
  return {
    values: indices.map((i) => a[i][i]),
    vectors: indices.map((col) => Array.from({ length: n }, (_, row) => v[row][col])),
  };
}

/**
 * Fill missing entries in the symmetric N x N distance matrix using shortest-path upper bounds
 * (Floyd-Warshall) so Classical MDS always has a clean, finite starting matrix.
 */
function completeDistanceMatrix(n: number, dist: number[][]): number[][] {
  const out = dist.map((row) => row.slice());
  for (let i = 0; i < n; i++) out[i][i] = 0;

  // Floyd-Warshall upper bound for any missing link
  const sp = out.map((row) => row.map((v) => (v > 0 ? v : 1e9)));
  for (let i = 0; i < n; i++) sp[i][i] = 0;
  for (let k = 0; k < n; k++) {
    for (let i = 0; i < n; i++) {
      for (let j = 0; j < n; j++) {
        if (sp[i][k] + sp[k][j] < sp[i][j]) {
          sp[i][j] = sp[i][k] + sp[k][j];
        }
      }
    }
  }
  for (let i = 0; i < n; i++) {
    for (let j = i + 1; j < n; j++) {
      if (!(out[i][j] > 0)) {
        // Use 0.85 * shortest-path upper bound as a non-collinear initial guess
        const est = sp[i][j] < 1e8 ? sp[i][j] * 0.85 : 1.5;
        out[i][j] = est;
        out[j][i] = est;
      }
    }
  }
  return out;
}

/**
 * Classical 2D Multidimensional Scaling (MDS) with node 0 (Host) pinned at (0, 0).
 */
function classicalMds2D(distMatrix: number[][]): { coords: Array<[number, number]>; lambda1: number; lambda2: number } {
  const n = distMatrix.length;
  const d2: number[][] = Array.from({ length: n }, (_, i) =>
    Array.from({ length: n }, (_, j) => distMatrix[i][j] * distMatrix[i][j])
  );

  const rowMean = d2.map((row) => row.reduce((s, v) => s + v, 0) / n);
  const grandMean = rowMean.reduce((s, v) => s + v, 0) / n;

  const b: number[][] = Array.from({ length: n }, (_, i) =>
    Array.from({ length: n }, (_, j) => -0.5 * (d2[i][j] - rowMean[i] - rowMean[j] + grandMean))
  );

  const eig = symmetricJacobiEigen(b);
  const l1 = Math.max(0, eig.values[0] || 0);
  const l2 = Math.max(0, eig.values[1] || 0);
  const s1 = Math.sqrt(l1);
  const s2 = Math.sqrt(l2);

  const raw: Array<[number, number]> = Array.from({ length: n }, (_, i) => [
    s1 * (eig.vectors[0]?.[i] ?? 0),
    s2 * (eig.vectors[1]?.[i] ?? 0),
  ]);

  // Translate so Host (node 0) is at (0, 0)
  const hx = raw[0][0];
  const hy = raw[0][1];
  return {
    coords: raw.map(([x, y]) => [x - hx, y - hy]),
    lambda1: l1,
    lambda2: l2,
  };
}

/**
 * Weighted nonlinear least-squares trilateration refinement (SMACOF / Gauss-Newton hybrid)
 * minimizing sum w_ij * (||p_i - p_j|| - d_ij)^2 over ONLY measured links, pinning Host at (0, 0).
 */
function refineTrilateration2D(
  initial: Array<[number, number]>,
  edges: Array<{ i: number; j: number; d: number; w: number }>
): { coords: Array<[number, number]>; rmsErrorM: number } {
  const n = initial.length;
  const pts: Array<[number, number]> = initial.map(([x, y]) => [x, y]);
  pts[0] = [0, 0];

  // If initial embedding collapsed to 1D (collinear MDS), nudge non-Host nodes slightly off-axis
  // so iterative trilateration can escape saddle points.
  let maxY = 0;
  for (let i = 1; i < n; i++) maxY = Math.max(maxY, Math.abs(pts[i][1]));
  if (maxY < 1e-4) {
    for (let i = 1; i < n; i++) {
      pts[i][1] = (i % 2 === 0 ? 1 : -1) * 0.15;
    }
  }

  const calcEnergy = (p: Array<[number, number]>): number => {
    let e = 0;
    for (const edge of edges) {
      const dist = Math.hypot(p[edge.i][0] - p[edge.j][0], p[edge.i][1] - p[edge.j][1]);
      const err = dist - edge.d;
      e += edge.w * err * err;
    }
    return e;
  };

  let curEnergy = calcEnergy(pts);
  let step = 0.55;

  for (let iter = 0; iter < 160; iter++) {
    const gx = new Float64Array(n);
    const gy = new Float64Array(n);
    const wSum = new Float64Array(n);

    for (const edge of edges) {
      const dx = pts[edge.i][0] - pts[edge.j][0];
      const dy = pts[edge.i][1] - pts[edge.j][1];
      const dist = Math.hypot(dx, dy);
      if (dist < 1e-6) continue;
      const factor = (edge.w * (dist - edge.d)) / dist;
      gx[edge.i] += factor * dx;
      gy[edge.i] += factor * dy;
      gx[edge.j] -= factor * dx;
      gy[edge.j] -= factor * dy;
      wSum[edge.i] += edge.w;
      wSum[edge.j] += edge.w;
    }

    const cand: Array<[number, number]> = pts.map(([x, y]) => [x, y]);
    let maxMove = 0;
    for (let i = 1; i < n; i++) {
      if (wSum[i] <= 0) continue;
      const mx = (step * gx[i]) / wSum[i];
      const my = (step * gy[i]) / wSum[i];
      cand[i][0] -= mx;
      cand[i][1] -= my;
      maxMove = Math.max(maxMove, Math.hypot(mx, my));
    }

    const nextEnergy = calcEnergy(cand);
    if (nextEnergy <= curEnergy) {
      for (let i = 1; i < n; i++) pts[i] = cand[i];
      curEnergy = nextEnergy;
      step = Math.min(0.85, step * 1.05);
      if (maxMove < 1e-5) break;
    } else {
      step *= 0.5;
      if (step < 1e-4) break;
    }
  }

  let sqErr = 0;
  let totalW = 0;
  for (const edge of edges) {
    const dist = Math.hypot(pts[edge.i][0] - pts[edge.j][0], pts[edge.i][1] - pts[edge.j][1]);
    const err = dist - edge.d;
    sqErr += edge.w * err * err;
    totalW += edge.w;
  }
  const rmsErrorM = totalW > 0 ? Math.sqrt(sqErr / totalW) : 0;
  return { coords: pts, rmsErrorM };
}

/**
 * Helper: estimate 1-peer (x, y) from Host stereo L/R distances alone when trilateration has < 3 anchors.
 */
function solveSinglePeerStereo(
  peer: PeerRangingGeometryInput,
  baselineM: number,
  hostOrientation: 'landscape' | 'portrait'
): { x: number; y: number; method: DirectionSolveMethod } {
  const d = clamp(peer.distanceM, MIN_DISTANCE_M, MAX_DISTANCE_M);
  const hasStereo =
    typeof peer.distLM === 'number' &&
    typeof peer.distRM === 'number' &&
    peer.distLM > 0.05 &&
    peer.distRM > 0.05 &&
    Math.abs(peer.distLM - peer.distRM) <= Math.max(0.28, baselineM * 1.1);

  if (hasStereo) {
    const dL = peer.distLM as number;
    const dR = peer.distRM as number;
    // Exact hyperbola asymptote: dL^2 - dR^2 = 2 * b * axisCoord
    const rawAxis = clamp((dL * dL - dR * dR) / (2 * baselineM), -d, d);
    const orthoMag = Math.sqrt(Math.max(0, d * d - rawAxis * rawAxis));

    if (hostOrientation === 'portrait') {
      // Portrait phone/tablet: earpiece (L) is top (+Y), bottom speaker (R) is bottom (-Y)
      const y = -rawAxis; // closer to top (dL < dR) => y > 0 (+Y Centre)
      const xSign = typeof peer.prevX === 'number' && peer.prevX < -0.15 ? -1 : 1;
      return { x: xSign * orthoMag, y, method: 'stereo_tdoa' };
    }
    // Landscape PC/Laptop/Tablet: Left speaker at (-b/2, 0), Right speaker at (+b/2, 0)
    // Closer to Left (dL < dR) => rawAxis < 0 => x < 0 (Left!)
    const x = rawAxis;
    // Keep Rear sign ONLY if user explicitly dragged speaker into Rear half previously
    const ySign = peer.hasManualPrior && typeof peer.prevY === 'number' && peer.prevY < -0.25 ? -1 : 1;
    return { x, y: ySign * orthoMag, method: 'stereo_tdoa' };
  }

  // Fallback: keep existing direction vector, update only radius
  const px = typeof peer.prevX === 'number' && Number.isFinite(peer.prevX) ? peer.prevX : 0;
  const py = typeof peer.prevY === 'number' && Number.isFinite(peer.prevY) ? peer.prevY : 1;
  const cur = Math.hypot(px, py);
  if (cur < 1e-4) {
    return { x: 0, y: d, method: 'distance_only' };
  }
  return { x: (px / cur) * d, y: (py / cur) * d, method: 'distance_only' };
}

/**
 * Full 2D Acoustic Localization & Direction Solver for DUO Spatial Audio.
 *
 * Coordinate frame (exact DUO & user specification):
 * - Origin (0, 0): Listener / Host reference position.
 * - +Y (0°, Centre): straight ahead from user looking toward the Host screen (Laptop/PC or Android).
 * - -X (-90°, Left): left side of Host screen; +X (+90°, Right): right side of Host screen.
 * - -Y (±180°, Rear): behind the user.
 *
 * When >= 3 non-collinear devices have pairwise BeepBeep distances (Host + >=2 peers):
 * 1) Classical MDS builds the exact rigid 2D constellation,
 * 2) Weighted nonlinear trilateration minimizes sum w_ij (||p_i - p_j|| - d_ij)^2,
 * 3) Host stereo L/R differences (d_L^2 - d_R^2)/2 analytically align the constellation's Left-Right
 *    axis (solving both global rotation phi and physical speaker spacing b automatically!),
 * 4) Front/Back (+Y vs -Y) is disambiguated via portrait top/bottom stereo cue (if portrait Android),
 *    existing user layout continuity, or front-weighted acoustic centroid.
 */
export function solveSpatialLayout2D(input: SpatialLayout2DInput): SpatialLayout2DResult {
  const hostOrientation = input.hostOrientation ?? 'landscape';
  const defaultBaseline = input.defaultStereoBaselineM ?? (hostOrientation === 'landscape' ? 0.28 : 0.18);
  const validPeers = input.peers.filter((p) => Number.isFinite(p.distanceM) && p.distanceM >= MIN_DISTANCE_M);

  if (validPeers.length === 0) {
    return {
      positions: [],
      solvedByTrilateration: false,
      anchorCount: 1,
      pairwiseCount: 0,
      rmsErrorCm: 0,
      estimatedBaselineM: defaultBaseline,
    };
  }

  // Build node list: index 0 = Host, indices 1..M = validPeers
  const nodeIds = [input.hostId, ...validPeers.map((p) => p.deviceId)];
  const idToIdx = new Map<string, number>();
  nodeIds.forEach((id, idx) => idToIdx.set(id, idx));
  const n = nodeIds.length;

  const distMat: number[][] = Array.from({ length: n }, () => new Array<number>(n).fill(0));
  const edges: Array<{ i: number; j: number; d: number; w: number }> = [];

  for (let idx = 0; idx < validPeers.length; idx++) {
    const pIdx = idx + 1;
    const d = clamp(validPeers[idx].distanceM, MIN_DISTANCE_M, MAX_DISTANCE_M);
    distMat[0][pIdx] = d;
    distMat[pIdx][0] = d;
    edges.push({ i: 0, j: pIdx, d, w: 2.0 });
  }

  let pairwiseCount = 0;
  const seenPairs = new Set<string>();
  for (const edge of input.pairwiseDistances) {
    if (!Number.isFinite(edge.distanceM) || edge.distanceM < 0.08 || edge.distanceM > 15.0) continue;
    const ia = idToIdx.get(edge.idA);
    const ib = idToIdx.get(edge.idB);
    if (ia === undefined || ib === undefined || ia === ib || ia === 0 || ib === 0) continue;
    const lo = Math.min(ia, ib);
    const hi = Math.max(ia, ib);
    const key = `${lo}:${hi}`;
    if (seenPairs.has(key)) continue;
    seenPairs.add(key);
    distMat[lo][hi] = edge.distanceM;
    distMat[hi][lo] = edge.distanceM;
    edges.push({ i: lo, j: hi, d: edge.distanceM, w: edge.weight ?? 1.0 });
    pairwiseCount++;
  }

  // Check if we have >= 3 total devices (Host + >= 2 peers) AND at least 1 peer-to-peer distance
  // forming non-collinear triangle(s) for true 2D Trilateration!
  const canTrilaterate = n >= 3 && pairwiseCount >= 1;
  if (canTrilaterate) {
    const fullMat = completeDistanceMatrix(n, distMat);
    const mds = classicalMds2D(fullMat);
    const nonCollinear = mds.lambda1 > 1e-3 && mds.lambda2 / mds.lambda1 > 0.008;

    const refined = refineTrilateration2D(mds.coords, edges);
    // Verify refined constellation isn't degenerate 1D and has reasonable geometric consistency (< 35 cm RMS)
    let spanX = 0;
    let spanY = 0;
    for (let i = 1; i < n; i++) {
      spanX = Math.max(spanX, Math.abs(refined.coords[i][0]));
      spanY = Math.max(spanY, Math.abs(refined.coords[i][1]));
    }
    const is2D = (nonCollinear || (spanX > 0.12 && spanY > 0.12)) && refined.rmsErrorM < 0.35;

    if (is2D) {
      // Stage 3: Align rigid constellation to Host's physical Left-Right (or Portrait Top-Bottom) axis!
      // For each peer i with valid stereo L/R: s_i = (d_L^2 - d_R^2) / 2 ~= b * coord_i
      const stereoObs: Array<{ u: number; v: number; s: number; d: number }> = [];
      for (let idx = 0; idx < validPeers.length; idx++) {
        const p = validPeers[idx];
        if (
          typeof p.distLM === 'number' &&
          typeof p.distRM === 'number' &&
          p.distLM > 0.05 &&
          p.distRM > 0.05 &&
          Math.abs(p.distLM - p.distRM) <= 0.35
        ) {
          const [u, v] = refined.coords[idx + 1];
          const s = (p.distLM * p.distLM - p.distRM * p.distRM) / 2;
          stereoObs.push({ u, v, s, d: p.distanceM });
        }
      }

      let aligned: Array<[number, number]> = refined.coords.map(([u, v]) => [u, v]);
      let estimatedBaselineM = defaultBaseline;

      if (stereoObs.length >= 2) {
        // Solve 2x2 linear least squares: w1 * u_i + w2 * v_i = s_i (normalized by 1/d_i so far speakers don't dominate)
        let a11 = 0, a12 = 0, a22 = 0, b1 = 0, b2 = 0;
        for (const o of stereoObs) {
          const wt = 1 / Math.max(0.5, o.d * o.d);
          a11 += wt * o.u * o.u;
          a12 += wt * o.u * o.v;
          a22 += wt * o.v * o.v;
          b1 += wt * o.u * o.s;
          b2 += wt * o.v * o.s;
        }
        const det = a11 * a22 - a12 * a12;
        if (Math.abs(det) > 1e-8) {
          const w1 = (a22 * b1 - a12 * b2) / det;
          const w2 = (-a12 * b1 + a11 * b2) / det;
          const wNorm = Math.hypot(w1, w2);
          if (wNorm > 0.03) {
            estimatedBaselineM = clamp(wNorm, 0.08, 0.80);
            // Unit vector along +X (landscape) or -Y (portrait, since s = (dTop^2-dBot^2)/2 < 0 at +Y)
            const nx = w1 / wNorm;
            const ny = w2 / wNorm;
            if (hostOrientation === 'portrait') {
              // (nx, ny) points along -Y (Bottom), so +Y = (-nx, -ny), +X = (-ny, nx)
              aligned = refined.coords.map(([u, v]) => [-ny * u + nx * v, -nx * u - ny * v]);
            } else {
              // (nx, ny) points along +X (Right), so +Y = (-ny, nx)
              aligned = refined.coords.map(([u, v]) => [nx * u + ny * v, -ny * u + nx * v]);
            }
          }
        }
      } else if (stereoObs.length === 1) {
        // 1 stereo observation: rotate so that peer hits its stereo X (landscape) or Y (portrait)
        const o = stereoObs[0];
        const r = Math.hypot(o.u, o.v);
        if (r > 0.05) {
          const targetAxis = clamp(o.s / defaultBaseline, -r, r);
          const curAng = Math.atan2(o.v, o.u);
          const targetAng =
            hostOrientation === 'portrait'
              ? Math.atan2(-targetAxis, Math.sqrt(Math.max(0, r * r - targetAxis * targetAxis)))
              : Math.atan2(Math.sqrt(Math.max(0, r * r - targetAxis * targetAxis)), targetAxis);
          const phi = targetAng - curAng;
          const c = Math.cos(phi);
          const s = Math.sin(phi);
          aligned = refined.coords.map(([u, v]) => [c * u - s * v, s * u + c * v]);
        }
      }

      // Stage 4: Resolve binary mirror ambiguity!
      // - Landscape: X-axis is locked by L/R speakers -> only Front/Back mirror (x, y) vs (x, -y) remains!
      // - Portrait: Y-axis is locked by Top/Bottom speakers -> only Left/Right mirror (x, y) vs (-x, y) remains!
      if (hostOrientation === 'landscape') {
        const flipped: Array<[number, number]> = aligned.map(([x, y]) => [x, -y]);
        let scoreNormal = 0;
        let scoreFlip = 0;
        let hasUserPrior = false;
        for (let idx = 0; idx < validPeers.length; idx++) {
          const p = validPeers[idx];
          if (p.hasManualPrior && typeof p.prevY === 'number' && Math.abs(p.prevY) > 0.2) {
            hasUserPrior = true;
            const dNorm = Math.hypot(aligned[idx + 1][0] - (p.prevX ?? 0), aligned[idx + 1][1] - p.prevY);
            const dFlip = Math.hypot(flipped[idx + 1][0] - (p.prevX ?? 0), flipped[idx + 1][1] - p.prevY);
            scoreNormal -= dNorm;
            scoreFlip -= dFlip;
          }
        }
        if (!hasUserPrior) {
          // Default acoustic room prior: near/primary speakers sit in the Front (+Y) hemisphere
          // facing the listener looking at the screen!
          for (let idx = 0; idx < validPeers.length; idx++) {
            const wt = 1 / Math.max(0.4, validPeers[idx].distanceM * validPeers[idx].distanceM);
            scoreNormal += wt * aligned[idx + 1][1];
            scoreFlip += wt * flipped[idx + 1][1];
          }
        }
        if (scoreFlip > scoreNormal) {
          aligned = flipped;
        }
      } else {
        // Portrait: resolve Left/Right flip using prior if available
        const flipped: Array<[number, number]> = aligned.map(([x, y]) => [-x, y]);
        let scoreNormal = 0;
        let scoreFlip = 0;
        for (let idx = 0; idx < validPeers.length; idx++) {
          const p = validPeers[idx];
          if (p.hasManualPrior && typeof p.prevX === 'number' && Math.abs(p.prevX) > 0.2) {
            scoreNormal -= Math.abs(aligned[idx + 1][0] - p.prevX);
            scoreFlip -= Math.abs(flipped[idx + 1][0] - p.prevX);
          }
        }
        if (scoreFlip > scoreNormal) {
          aligned = flipped;
        }
      }

      const positions: SolvedPeerPosition2D[] = validPeers.map((p, idx) => {
        const rawX = aligned[idx + 1][0];
        const rawY = aligned[idx + 1][1];
        // Preserve exact Host-to-Peer measured distance while taking trilaterated 2D direction
        const r = Math.hypot(rawX, rawY);
        const targetDist = clamp(p.distanceM, MIN_DISTANCE_M, MAX_DISTANCE_M);
        const scale = r > 1e-4 ? targetDist / r : 1;
        const xMeters = snapMeters(clamp(rawX * scale, -MAX_DISTANCE_M, MAX_DISTANCE_M));
        const yMeters = snapMeters(clamp(rawY * scale, -MAX_DISTANCE_M, MAX_DISTANCE_M));
        const azimuthDeg = Math.round((Math.atan2(xMeters, yMeters) * 180) / Math.PI);
        return {
          deviceId: p.deviceId,
          name: p.name,
          xMeters,
          yMeters,
          distanceM: Math.round(targetDist * 100) / 100,
          azimuthDeg,
          role: classifyRole(xMeters, yMeters),
          method: 'trilateration_2d',
        };
      });

      return {
        positions,
        solvedByTrilateration: true,
        anchorCount: n,
        pairwiseCount,
        rmsErrorCm: Math.round(refined.rmsErrorM * 1000) / 10,
        estimatedBaselineM: Math.round(estimatedBaselineM * 1000) / 1000,
      };
    }
  }

  // Fallback when < 3 anchors or collinear: Stereo L/R TDOA per peer!
  const positions: SolvedPeerPosition2D[] = validPeers.map((p) => {
    const solved = solveSinglePeerStereo(p, defaultBaseline, hostOrientation);
    const xMeters = snapMeters(clamp(solved.x, -MAX_DISTANCE_M, MAX_DISTANCE_M));
    const yMeters = snapMeters(clamp(solved.y, -MAX_DISTANCE_M, MAX_DISTANCE_M));
    const azimuthDeg = Math.round((Math.atan2(xMeters, yMeters) * 180) / Math.PI);
    return {
      deviceId: p.deviceId,
      name: p.name,
      xMeters,
      yMeters,
      distanceM: Math.round(clamp(p.distanceM, MIN_DISTANCE_M, MAX_DISTANCE_M) * 100) / 100,
      azimuthDeg,
      role: classifyRole(xMeters, yMeters),
      method: solved.method,
    };
  });

  return {
    positions,
    solvedByTrilateration: false,
    anchorCount: n,
    pairwiseCount,
    rmsErrorCm: 0,
    estimatedBaselineM: defaultBaseline,
  };
}
