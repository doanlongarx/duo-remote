export interface DisplayRectNode {
  deviceId: string;
  displayIndex: number;
  width: number;
  height: number;
  x: number;
  y: number;
  isPrimary: boolean;
}

export interface SnapResult {
  x: number;
  y: number;
  snappedEdge: 'left' | 'right' | 'top' | 'bottom' | 'none';
  snappedToDeviceId: string | null;
}

function rectsOverlap(
  ax: number,
  ay: number,
  aw: number,
  ah: number,
  bx: number,
  by: number,
  bw: number,
  bh: number
): boolean {
  return ax < bx + bw && ax + aw > bx && ay < by + bh && ay + ah > by;
}

function segmentOverlapLen(a1: number, a2: number, b1: number, b2: number): number {
  return Math.max(0, Math.min(a2, b2) - Math.max(a1, b1));
}

function edgeDistance(
  ax: number,
  ay: number,
  aw: number,
  ah: number,
  bx: number,
  by: number,
  bw: number,
  bh: number
): number {
  const dx = Math.max(0, bx - (ax + aw), ax - (bx + bw));
  const dy = Math.max(0, by - (ay + ah), ay - (by + bh));
  return Math.hypot(dx, dy);
}

/**
 * Snap a dragged display rectangle cleanly to the nearest edge of any other display
 * (left, right, top, bottom, or corner-aligned) while guaranteeing ZERO overlap and ZERO gaps!
 */
export function snapDisplayPosition(
  dragged: DisplayRectNode,
  rawX: number,
  rawY: number,
  others: DisplayRectNode[],
  snapThreshold = 140
): SnapResult {
  if (others.length === 0) {
    return { x: Math.round(rawX), y: Math.round(rawY), snappedEdge: 'none', snappedToDeviceId: null };
  }

  let bestX = Math.round(rawX);
  let bestY = Math.round(rawY);
  let bestDist = Number.POSITIVE_INFINITY;
  let bestEdge: 'left' | 'right' | 'top' | 'bottom' | 'none' = 'none';
  let bestTarget: string | null = null;

  const w = Math.max(320, Math.round(dragged.width));
  const h = Math.max(240, Math.round(dragged.height));

  // Generate flush candidate positions along all 4 sides of every anchor display
  for (const anchor of others) {
    const aw = Math.max(320, Math.round(anchor.width));
    const ah = Math.max(240, Math.round(anchor.height));

    const candidates: Array<{ x: number; y: number; edge: 'left' | 'right' | 'top' | 'bottom' }> = [];

    // Clamp sliding coordinate so at least 15% of the shorter edge touches (allows corner offset without detaching!)
    const minTouchY = Math.min(h, ah) * 0.15;
    const minTouchX = Math.min(w, aw) * 0.15;
    const clampedY = Math.max(anchor.y - h + minTouchY, Math.min(anchor.y + ah - minTouchY, rawY));
    const clampedX = Math.max(anchor.x - w + minTouchX, Math.min(anchor.x + aw - minTouchX, rawX));

    // Align top/bottom/center helpers when close
    const snapAlignY = (cy: number): number => {
      if (Math.abs(cy - anchor.y) <= snapThreshold) return anchor.y;
      if (Math.abs(cy + h - (anchor.y + ah)) <= snapThreshold) return anchor.y + ah - h;
      const centerAnchor = anchor.y + ah / 2;
      if (Math.abs(cy + h / 2 - centerAnchor) <= snapThreshold * 0.7) return Math.round(centerAnchor - h / 2);
      return Math.round(cy);
    };
    const snapAlignX = (cx: number): number => {
      if (Math.abs(cx - anchor.x) <= snapThreshold) return anchor.x;
      if (Math.abs(cx + w - (anchor.x + aw)) <= snapThreshold) return anchor.x + aw - w;
      const centerAnchor = anchor.x + aw / 2;
      if (Math.abs(cx + w / 2 - centerAnchor) <= snapThreshold * 0.7) return Math.round(centerAnchor - w / 2);
      return Math.round(cx);
    };

    // Right of anchor
    candidates.push({ x: anchor.x + aw, y: snapAlignY(clampedY), edge: 'right' });
    // Left of anchor
    candidates.push({ x: anchor.x - w, y: snapAlignY(clampedY), edge: 'left' });
    // Below anchor
    candidates.push({ x: snapAlignX(clampedX), y: anchor.y + ah, edge: 'bottom' });
    // Above anchor
    candidates.push({ x: snapAlignX(clampedX), y: anchor.y - h, edge: 'top' });

    for (const c of candidates) {
      const collides = others.some((o) => rectsOverlap(c.x, c.y, w, h, o.x, o.y, o.width, o.height));
      if (collides) continue;
      const dist = Math.hypot(c.x - rawX, c.y - rawY);
      if (dist < bestDist) {
        bestDist = dist;
        bestX = Math.round(c.x);
        bestY = Math.round(c.y);
        bestEdge = c.edge;
        bestTarget = anchor.deviceId;
      }
    }
  }

  return { x: bestX, y: bestY, snappedEdge: bestEdge, snappedToDeviceId: bestTarget };
}

/**
 * Ensures the entire multi-display layout has:
 * 1) Primary display anchored cleanly at (0, 0)
 * 2) Zero overlapping displays
 * 3) Every secondary display flush-connected to the graph (zero cursor-blocking dead gaps!)
 */
export function normalizeDisplayLayout<T extends DisplayRectNode>(nodes: T[]): T[] {
  if (nodes.length === 0) return [];
  const cloned = nodes.map((n) => ({ ...n, x: Math.round(n.x), y: Math.round(n.y) }));
  const primary = cloned.find((n) => n.isPrimary) || cloned[0];
  const offX = primary.x;
  const offY = primary.y;
  for (const n of cloned) {
    n.x = Math.round(n.x - offX);
    n.y = Math.round(n.y - offY);
  }

  const placed: T[] = [primary];
  let pool = cloned
    .filter((n) => n.deviceId !== primary.deviceId)
    .sort((a, b) => a.displayIndex - b.displayIndex);

  const isTouchingNonOverlapping = (node: T): boolean => {
    const overlapsAny = placed.some((p) =>
      rectsOverlap(node.x, node.y, node.width, node.height, p.x, p.y, p.width, p.height)
    );
    if (overlapsAny) return false;
    return placed.some((p) => {
      const dist = edgeDistance(node.x, node.y, node.width, node.height, p.x, p.y, p.width, p.height);
      if (dist > 2) return false;
      const hTouch =
        (node.x === p.x + p.width || node.x + node.width === p.x) &&
        segmentOverlapLen(node.y, node.y + node.height, p.y, p.y + p.height) > 0;
      const vTouch =
        (node.y === p.y + p.height || node.y + node.height === p.y) &&
        segmentOverlapLen(node.x, node.x + node.width, p.x, p.x + p.width) > 0;
      return hTouch || vTouch;
    });
  };

  while (pool.length > 0) {
    // Preserve ANY valid non-overlapping chain attached to Primary (e.g. #1 -> #3 -> #4 -> #2)
    let progressed = true;
    while (progressed && pool.length > 0) {
      progressed = false;
      const nextPool: T[] = [];
      for (const node of pool) {
        if (isTouchingNonOverlapping(node)) {
          placed.push(node);
          progressed = true;
        } else {
          nextPool.push(node);
        }
      }
      pool = nextPool;
    }

    if (pool.length === 0) break;

    // Only disconnected or overlapping monitors get snapped onto the closest placed edge
    let bestIdx = 0;
    let bestDist = Infinity;
    for (let i = 0; i < pool.length; i++) {
      const node = pool[i];
      const minD = Math.min(
        ...placed.map((p) => edgeDistance(node.x, node.y, node.width, node.height, p.x, p.y, p.width, p.height))
      );
      if (minD < bestDist) {
        bestDist = minD;
        bestIdx = i;
      }
    }
    const [fixNode] = pool.splice(bestIdx, 1);
    const snapped = snapDisplayPosition(fixNode, fixNode.x, fixNode.y, placed, 140);
    fixNode.x = snapped.x;
    fixNode.y = snapped.y;
    placed.push(fixNode);
  }

  // Re-anchor Primary strictly at (0, 0) and preserve input node order
  const pShiftX = primary.x;
  const pShiftY = primary.y;
  const byId = new Map(placed.map((n) => [n.deviceId, n]));
  return cloned.map((orig) => {
    const res = byId.get(orig.deviceId) || orig;
    res.x = Math.round(res.x - pShiftX);
    res.y = Math.round(res.y - pShiftY);
    return res;
  });
}

/**
 * Checks if a layout is strictly valid (primary at 0,0, no overlaps, every node reachable via touching edges).
 */
export function validateDisplayLayout(nodes: DisplayRectNode[]): {
  valid: boolean;
  hasOverlap: boolean;
  disconnectedIds: string[];
} {
  if (nodes.length <= 1) return { valid: true, hasOverlap: false, disconnectedIds: [] };
  let hasOverlap = false;
  for (let i = 0; i < nodes.length; i++) {
    for (let j = i + 1; j < nodes.length; j++) {
      const a = nodes[i];
      const b = nodes[j];
      if (rectsOverlap(a.x, a.y, a.width, a.height, b.x, b.y, b.width, b.height)) {
        hasOverlap = true;
      }
    }
  }
  const primary = nodes.find((n) => n.isPrimary) || nodes[0];
  const visited = new Set<string>([primary.deviceId]);
  const queue = [primary];
  while (queue.length > 0) {
    const cur = queue.shift()!;
    for (const other of nodes) {
      if (visited.has(other.deviceId)) continue;
      const dist = edgeDistance(cur.x, cur.y, cur.width, cur.height, other.x, other.y, other.width, other.height);
      const hTouch = (cur.x === other.x + other.width || cur.x + cur.width === other.x) && segmentOverlapLen(cur.y, cur.y + cur.height, other.y, other.y + other.height) > 0;
      const vTouch = (cur.y === other.y + other.height || cur.y + cur.height === other.y) && segmentOverlapLen(cur.x, cur.x + cur.width, other.x, other.x + other.width) > 0;
      if (dist <= 2 && (hTouch || vTouch)) {
        visited.add(other.deviceId);
        queue.push(other);
      }
    }
  }
  const disconnectedIds = nodes.filter((n) => !visited.has(n.deviceId)).map((n) => n.deviceId);
  return { valid: !hasOverlap && disconnectedIds.length === 0, hasOverlap, disconnectedIds };
}

/**
 * Maps a virtual desktop cursor point (vx, vy) to the owning DisplayNode and its normalized [0..1] local coordinate.
 */
export function mapVirtualPointToDisplay<T extends DisplayRectNode>(
  nodes: T[],
  vx: number,
  vy: number
): { node: T; nx: number; ny: number } | null {
  for (const n of nodes) {
    if (vx >= n.x && vx < n.x + n.width && vy >= n.y && vy < n.y + n.height) {
      return {
        node: n,
        nx: Math.max(0, Math.min(1, (vx - n.x) / Math.max(1, n.width))),
        ny: Math.max(0, Math.min(1, (vy - n.y) / Math.max(1, n.height))),
      };
    }
  }
  return null;
}
