import { execFile } from 'child_process';
import { BrowserWindow, desktopCapturer, globalShortcut, screen, shell } from 'electron';
import fs from 'fs';
import net from 'net';
import os from 'os';
import path from 'path';
import { duoLogger } from './duoLogger';
import {
  applyWindowsDisplayTopology,
  applyWindowsOsDisplayPositions,
  getWin32ActiveDisplays,
  getWin32CursorPos,
  setWindowExcludeFromCapture,
  setWindowsDisplayResolution,
  Win32ActiveDisplay,
} from './win32Input';

export type ProjectMode = 'source_only' | 'duplicate' | 'extend' | 'second_only' | 'kvm';

export interface OsDisplayInfo {
  id: string;
  electronId: number;
  index: number; // 1 = Monitor #1, 2 = Monitor #2, ...
  label: string;
  osDeviceName: string; // e.g. '\\.\DISPLAY1', '\\.\DISPLAY61'
  isPrimary: boolean;
  x: number;
  y: number;
  width: number;
  height: number;
  refreshRate: number;
  scaleFactor: number;
  dipX?: number;
  dipY?: number;
  sourceId: string;
}

export interface VddStatusSnapshot {
  driverInstalled: boolean;
  driverActive: boolean;
  driverName: string;
  osDisplayCount: number;
  osDisplays: OsDisplayInfo[];
  scriptAvailable: boolean;
}

export interface DisplayNode {
  deviceId: string;
  customName: string;
  deviceName: string;
  displayIndex: number; // 1 = Primary Host, 2 = Display #2, 3 = Display #3, ..., N = Display #N
  width: number;
  height: number;
  refreshRate: number;
  x: number;
  y: number;
  platform: 'windows' | 'android';
  isPrimary: boolean;
  connected: boolean;
  mode: ProjectMode;
  backingType: 'os_monitor' | 'virtual_workspace' | 'presentation' | 'kvm_input';
  minFps?: number;
  liveFps?: number;
  streamWidth?: number;
  streamHeight?: number;
  osDisplayId?: number;
  osDeviceName?: string;
  sourceId?: string;
}

export interface VirtualDisplaySlot {
  slotIndex: number; // 2 = Monitor #2, 3 = Monitor #3, ...
  peerId: string;
  peerName: string;
  customName: string;
  label: string;
  mode: 'mirror' | 'extend';
  projectMode: ProjectMode;
  width: number;
  height: number;
  refreshRate: number;
  x: number;
  y: number;
  position: 'right' | 'left' | 'top' | 'bottom';
  sourceId: string;
  osDisplayId?: number;
  osDeviceName?: string;
  desiredWidth?: number;
  desiredHeight?: number;
  backingType: 'os_monitor' | 'virtual_workspace' | 'kvm_input';
  isRealOsMonitor: boolean;
}

interface PersistedDisplayPrefs {
  aliases: Record<string, string>;
  positions: Record<string, { x: number; y: number }>;
  knownSpecs?: Record<string, { width: number; height: number; refreshRate: number }>;
  minFpsPrefs?: Record<string, number>;
}

/**
 * True Multi-Display Extend Manager (N Real Independent Windows OS Monitors — Windows Settings Style!):
 * - Display #1 = Host Primary Display anchored at (0, 0).
 * - Display #2, #3, #4, ..., #N = REAL Windows OS Extended Monitors (\\.\DISPLAY62, \\.\DISPLAY63, ...)
 *   created on-the-fly via MttVDD Named Pipe (\\.\pipe\MTTVirtualDisplayPipe — ZERO UAC, ZERO fake windows!).
 * - Users can freely drag real Windows application windows (Chrome, VS Code, Explorer, etc.) & mouse cursor
 *   across Display #1 <-> #2 <-> #3 <-> #4 seamlessly!
 * - NEVER assigns two extended clients to the same OS Display!
 * - Supports persistent Custom Aliases (by deviceId), Drag & Drop virtual coordinate matrix
 *   with Win32 ChangeDisplaySettingsExW OS repositioning, and 3-second Identify overlays!
 */
export class ExtendedDisplayManager {
  private slots = new Map<string, VirtualDisplaySlot>();
  private identifyWindows: BrowserWindow[] = [];
  private identifyTimer: NodeJS.Timeout | null = null;
  private blankCurtainWin: BrowserWindow | null = null;
  private escapeShortcutRegistered = false;
  private lastNativeTopology: 'internal' | 'clone' | 'extend' | 'external' = 'internal';
  private prefsPath: string;
  private prefs: PersistedDisplayPrefs;
  private applyLock: Promise<unknown> = Promise.resolve();
  private peerEpochs = new Map<string, number>();
  private cachedWinNames: {
    sig: string;
    ts: number;
    data: Array<{ deviceName: string; x: number; y: number; width: number; height: number; primary: boolean }>;
  } | null = null;
  private winNamesInFlight: Promise<
    Array<{ deviceName: string; x: number; y: number; width: number; height: number; primary: boolean }>
  > | null = null;
  private cachedPnp: { ts: number; data: { installed: boolean; active: boolean; name: string } } | null = null;
  private pnpInFlight: Promise<{ installed: boolean; active: boolean; name: string }> | null = null;

  // 2x2 corner DWM flush helpers + 60Hz Extend cursor stream (fixes invisible hardware cursor on portrait/MttVDD monitors like MNA-AL00!)
  private cursorHelpers = new Map<string, { win: BrowserWindow; phase: number; lastPulseMs: number; tailTimers: NodeJS.Timeout[] }>();
  private cursorWatchTimer: NodeJS.Timeout | null = null;
  private cursorWatchMonitors: Array<{
    deviceName: string;
    peerId?: string;
    x: number;
    y: number;
    width: number;
    height: number;
    isPrimary: boolean;
  }> = [];
  private lastCursorDev: string | null = null;
  private lastCursorPeerId: string | null = null;
  private lastCursorX = -999999;
  private lastCursorY = -999999;
  private cursorHelperSyncLock: Promise<void> = Promise.resolve();
  private extendCursorHandler:
    | ((peerId: string, payload: { visible: boolean; nx: number; ny: number; shape: 'arrow'; scale: number }) => void)
    | null = null;

  public setExtendCursorHandler(
    cb: (peerId: string, payload: { visible: boolean; nx: number; ny: number; shape: 'arrow'; scale: number }) => void
  ): void {
    this.extendCursorHandler = cb;
  }

  constructor(userDataDir?: string) {
    const baseDir = userDataDir || path.join(os.homedir(), '.duo-remote');
    fs.mkdirSync(baseDir, { recursive: true });
    this.prefsPath = path.join(baseDir, 'display-layout.json');
    this.prefs = this.loadPrefs();
  }

  private loadPrefs(): PersistedDisplayPrefs {
    try {
      if (fs.existsSync(this.prefsPath)) {
        const parsed = JSON.parse(fs.readFileSync(this.prefsPath, 'utf8'));
        return {
          aliases: parsed.aliases && typeof parsed.aliases === 'object' ? parsed.aliases : {},
          positions: parsed.positions && typeof parsed.positions === 'object' ? parsed.positions : {},
        };
      }
    } catch {
      // regenerate cleanly
    }
    return { aliases: {}, positions: {} };
  }

  private savePrefs(): void {
    try {
      fs.writeFileSync(this.prefsPath, JSON.stringify(this.prefs, null, 2), 'utf8');
    } catch {
      // ignore
    }
  }

  public getAlias(deviceId: string, fallbackName: string): string {
    const custom = this.prefs.aliases[deviceId]?.trim();
    return custom || fallbackName;
  }

  public getDisplayMinFps(deviceId: string): number {
    const val = this.prefs.minFpsPrefs?.[deviceId];
    if (typeof val === 'number' && val >= 0 && val <= 120) return Math.round(val);
    return 0; // 0 = Auto (optimizes highest resolution keeping >= 20 FPS!)
  }

  public setDisplayMinFps(deviceId: string, minFps: number): { ok: boolean; deviceId: string; minFps: number } {
    if (!this.prefs.minFpsPrefs) this.prefs.minFpsPrefs = {};
    const clean = minFps <= 0 ? 0 : Math.max(10, Math.min(120, Math.round(minFps)));
    this.prefs.minFpsPrefs[deviceId] = clean;
    this.savePrefs();
    return { ok: true, deviceId, minFps: clean };
  }

  public syncSlotMode(deviceId: string, projectMode: ProjectMode): void {
    const slot = this.slots.get(deviceId);
    if (slot) {
      slot.projectMode = projectMode;
      slot.mode = projectMode === 'extend' ? 'extend' : 'mirror';
    }
  }

  public setCustomAlias(deviceId: string, customName: string): { ok: boolean; deviceId: string; customName: string } {
    const trimmed = customName.trim().slice(0, 48);
    if (!trimmed) {
      delete this.prefs.aliases[deviceId];
    } else {
      this.prefs.aliases[deviceId] = trimmed;
    }
    this.savePrefs();

    const slot = this.slots.get(deviceId);
    if (slot) {
      slot.customName = trimmed || slot.peerName;
      slot.label = `Monitor #${slot.slotIndex} · ${slot.customName} (${slot.width}×${slot.height})`;
    }
    duoLogger.info('project', `Updated display alias for ${deviceId} -> "${trimmed || '(default)'}"`);
    return { ok: true, deviceId, customName: trimmed };
  }

  public getAllAliases(): Record<string, string> {
    return { ...this.prefs.aliases };
  }

  public getSlots(): VirtualDisplaySlot[] {
    return Array.from(this.slots.values()).sort((a, b) => a.slotIndex - b.slotIndex);
  }

  public isPrimaryBlankActive(): boolean {
    return Boolean(this.blankCurtainWin && !this.blankCurtainWin.isDestroyed());
  }

  private resolveVddScriptPath(): string | null {
    const candidates = [
      path.join(process.resourcesPath || '', 'vdd', 'install-vdd.ps1'),
      path.join(__dirname, '..', 'build', 'vdd', 'install-vdd.ps1'),
      path.join(process.cwd(), 'build', 'vdd', 'install-vdd.ps1'),
    ];
    for (const c of candidates) {
      if (c && fs.existsSync(c)) return c;
    }
    return null;
  }

  /**
   * Queries Win32 display device names (\\.\DISPLAY1, \\.\DISPLAY61, ...) and matches them
   * to Electron's Display list by physical bounds so Win32 ChangeDisplaySettingsExW can move them!
   */
  private queryWindowsDisplayDeviceNames(forceRefresh = false): Promise<
    Array<{ deviceName: string; x: number; y: number; width: number; height: number; primary: boolean }>
  > {
    if (process.platform !== 'win32') return Promise.resolve([]);
    const sig = screen
      .getAllDisplays()
      .map((d) => `${d.id}:${d.bounds.x},${d.bounds.y},${d.bounds.width}x${d.bounds.height}`)
      .join('|');
    if (!forceRefresh && this.cachedWinNames && this.cachedWinNames.sig === sig && Date.now() - this.cachedWinNames.ts < 30_000) {
      return Promise.resolve(this.cachedWinNames.data);
    }
    if (this.winNamesInFlight) return this.winNamesInFlight;

    this.winNamesInFlight = new Promise((resolve) => {
      const ps = `
        Add-Type -AssemblyName System.Windows.Forms
        $arr = [System.Windows.Forms.Screen]::AllScreens | ForEach-Object {
          [PSCustomObject]@{
            deviceName = $_.DeviceName
            x = $_.Bounds.X
            y = $_.Bounds.Y
            width = $_.Bounds.Width
            height = $_.Bounds.Height
            primary = $_.Primary
          }
        }
        $arr | ConvertTo-Json -Compress
      `;
      execFile(
        'powershell.exe',
        ['-NoProfile', '-NonInteractive', '-Command', ps],
        { timeout: 4000, windowsHide: true },
        (err, stdout) => {
          this.winNamesInFlight = null;
          if (err || !stdout.trim()) {
            resolve(this.cachedWinNames?.data || []);
            return;
          }
          try {
            const parsed = JSON.parse(stdout.trim());
            const list = (Array.isArray(parsed) ? parsed : [parsed]).filter((x) => x && x.deviceName);
            this.cachedWinNames = { sig, ts: Date.now(), data: list };
            resolve(list);
          } catch {
            resolve(this.cachedWinNames?.data || []);
          }
        }
      );
    });
    return this.winNamesInFlight;
  }

  public async getOsDisplays(_awaitWinNames = false): Promise<OsDisplayInfo[]> {
    const displays = screen.getAllDisplays();
    const primary = screen.getPrimaryDisplay();
    const winDisplays: Win32ActiveDisplay[] = process.platform === 'win32' ? getWin32ActiveDisplays() : [];
    const sources = await desktopCapturer
      .getSources({ types: ['screen'], thumbnailSize: { width: 1, height: 1 } })
      .catch(() => [] as Electron.DesktopCapturerSource[]);

    // Primary path on Windows: pair Win32 DEVMODEW truth (zero DPI-multiplication distortion!) with Electron displays & capture sources
    if (winDisplays.length > 0) {
      const usedElectronIds = new Set<number>();
      const usedSourceIds = new Set<string>();

      const pickElectronDisplay = (w: Win32ActiveDisplay): Electron.Display | undefined => {
        if (w.isPrimary) {
          if (!usedElectronIds.has(primary.id)) {
            usedElectronIds.add(primary.id);
            return primary;
          }
        }
        const candidates = displays.filter((d) => !usedElectronIds.has(d.id));
        if (candidates.length === 0) return undefined;

        let best = candidates[0];
        let bestScore = Number.POSITIVE_INFINITY;
        for (const d of candidates) {
          const sf = d.scaleFactor || 1;
          const distDirect = Math.hypot(d.bounds.x - w.x, d.bounds.y - w.y);
          const distScaled = Math.hypot(d.bounds.x * sf - w.x, d.bounds.y * sf - w.y);
          const sizeDiffDirect = Math.abs(d.bounds.width - w.width) + Math.abs(d.bounds.height - w.height);
          const sizeDiffScaled = Math.abs(d.bounds.width * sf - w.width) + Math.abs(d.bounds.height * sf - w.height);
          const score = Math.min(distDirect + sizeDiffDirect * 0.25, distScaled + sizeDiffScaled * 0.25);
          if (score < bestScore) {
            bestScore = score;
            best = d;
          }
        }
        usedElectronIds.add(best.id);
        return best;
      };

      const orderedWin = [...winDisplays].sort((a, b) => {
        if (a.isPrimary !== b.isPrimary) return a.isPrimary ? -1 : 1;
        return a.x - b.x || a.y - b.y;
      });

      return orderedWin.map((w, idx) => {
        const d = pickElectronDisplay(w);
        const matchedSrc =
          (d ? sources.find((s) => !usedSourceIds.has(s.id) && String(s.display_id) === String(d.id)) : undefined) ||
          sources.find((s, i) => !usedSourceIds.has(s.id) && i === idx) ||
          sources.find((s) => !usedSourceIds.has(s.id)) ||
          sources[idx] ||
          sources[0];
        if (matchedSrc?.id) usedSourceIds.add(matchedSrc.id);

        return {
          id: String(d?.id ?? w.deviceName),
          electronId: d?.id ?? 9000 + idx,
          index: idx + 1,
          label: d?.label || (w.isPrimary ? 'Monitor #1 (Primary)' : `Monitor #${idx + 1} (${w.deviceName})`),
          osDeviceName: w.deviceName,
          isPrimary: w.isPrimary,
          x: w.x,
          y: w.y,
          width: w.width,
          height: w.height,
          refreshRate: w.refreshRate || Math.round(d?.displayFrequency || 60),
          scaleFactor: d?.scaleFactor || 1,
          dipX: d?.bounds.x ?? Math.round(w.x / (d?.scaleFactor || 1)),
          dipY: d?.bounds.y ?? Math.round(w.y / (d?.scaleFactor || 1)),
          sourceId: matchedSrc?.id || '',
        };
      });
    }

    const sorted = [...displays].sort((a, b) => {
      if (a.id === primary.id) return -1;
      if (b.id === primary.id) return 1;
      return a.bounds.x - b.bounds.x || a.bounds.y - b.bounds.y;
    });

    const usedSourceIds = new Set<string>();
    return sorted.map((d, idx) => {
      const matchedSrc =
        sources.find((s) => !usedSourceIds.has(s.id) && String(s.display_id) === String(d.id)) ||
        sources.find((s, i) => !usedSourceIds.has(s.id) && i === idx) ||
        sources.find((s) => !usedSourceIds.has(s.id)) ||
        sources[idx] ||
        sources[0];
      if (matchedSrc?.id) usedSourceIds.add(matchedSrc.id);
      const sf = d.scaleFactor || 1;
      return {
        id: String(d.id),
        electronId: d.id,
        index: idx + 1,
        label: d.label || (d.id === primary.id ? 'Monitor #1 (Primary)' : `Monitor #${idx + 1} (Extended)`),
        osDeviceName: `\\\\.\\DISPLAY${idx + 1}`,
        isPrimary: d.id === primary.id,
        x: Math.round(d.bounds.x),
        y: Math.round(d.bounds.y),
        width: Math.round(d.bounds.width * sf),
        height: Math.round(d.bounds.height * sf),
        refreshRate: Math.round(d.displayFrequency || 60),
        scaleFactor: sf,
        dipX: d.bounds.x,
        dipY: d.bounds.y,
        sourceId: matchedSrc?.id || '',
      };
    });
  }

  public async getVddStatus(): Promise<VddStatusSnapshot> {
    const osDisplays = await this.getOsDisplays(false);
    const scriptPath = this.resolveVddScriptPath();

    let pnpCheck: { installed: boolean; active: boolean; name: string };
    if (this.cachedPnp && Date.now() - this.cachedPnp.ts < 30_000) {
      pnpCheck = this.cachedPnp.data;
    } else {
      if (!this.pnpInFlight) {
        this.pnpInFlight = new Promise<{ installed: boolean; active: boolean; name: string }>((resolve) => {
          const psCmd =
            "$d = Get-PnpDevice -Class Display -ErrorAction SilentlyContinue | Where-Object { $_.InstanceId -like '*MTTVDD*' -or $_.FriendlyName -like '*Virtual Display Driver*' -or $_.FriendlyName -like '*IddSampleDriver*' } | Select-Object -First 1; if ($d) { Write-Output \"$($d.Status)|$($d.FriendlyName)\" } else { Write-Output 'NONE' }";
          execFile(
            'powershell.exe',
            ['-NoProfile', '-Command', psCmd],
            { timeout: 4500, windowsHide: true },
            (err, stdout) => {
              this.pnpInFlight = null;
              if (err) {
                resolve(this.cachedPnp?.data || { installed: false, active: false, name: '' });
                return;
              }
              const line = (stdout || '').trim();
              if (!line || line === 'NONE') {
                const res = { installed: false, active: false, name: '' };
                this.cachedPnp = { ts: Date.now(), data: res };
                resolve(res);
                return;
              }
              const [status, name] = line.split('|');
              const res = {
                installed: true,
                active: (status || '').toUpperCase() === 'OK',
                name: name || 'Virtual Display Driver',
              };
              this.cachedPnp = { ts: Date.now(), data: res };
              resolve(res);
            }
          );
        });
      }
      pnpCheck = await this.pnpInFlight;
    }

    return {
      driverInstalled: pnpCheck.installed,
      driverActive: pnpCheck.active,
      driverName: pnpCheck.name,
      osDisplayCount: osDisplays.length,
      osDisplays,
      scriptAvailable: Boolean(scriptPath),
    };
  }

  /**
   * Builds the complete Multi-Display Node graph (Display #1 = Host Primary, Display #2..#N = Connected Peers)
   * with persistent custom aliases and exact non-overlapping coordinates for the Display Arrangement UI!
   */
  public async buildDisplayLayout(
    connectedPeers: Array<{
      peerId: string;
      deviceName: string;
      os: 'android' | 'windows';
      screenWidth: number;
      screenHeight: number;
      refreshRate?: number;
      displaySlot: number;
      projectMode: ProjectMode;
    }>
  ): Promise<DisplayNode[]> {
    const osDisplays = await this.getOsDisplays(false);
    const primaryOs = osDisplays.find((d) => d.isPrimary) || osDisplays[0];
    const primaryW = primaryOs?.width || 1920;
    const primaryH = primaryOs?.height || 1080;

    const nodes: DisplayNode[] = [
      {
        deviceId: 'windows-host',
        customName: this.getAlias('windows-host', os.hostname()),
        deviceName: os.hostname(),
        displayIndex: 1,
        width: primaryW,
        height: primaryH,
        refreshRate: primaryOs?.refreshRate || 60,
        x: 0,
        y: 0,
        platform: 'windows',
        isPrimary: true,
        connected: true,
        mode: 'source_only',
        backingType: 'os_monitor',
        osDisplayId: primaryOs?.electronId,
        osDeviceName: primaryOs?.osDeviceName,
        sourceId: primaryOs?.sourceId,
      },
    ];

    const placedRects: Array<{ x: number; y: number; width: number; height: number }> = [
      { x: 0, y: 0, width: primaryW, height: primaryH },
    ];
    let nextRightEdge = primaryW;
    const sortedPeers = [...connectedPeers].sort((a, b) => a.displaySlot - b.displaySlot);
    this.reconcileActiveSlotsWithOs(osDisplays);

    const isActiveLayoutMode = (m: ProjectMode) => m === 'extend' || m === 'kvm';
    const passiveNodesToPlace: Array<{
      peerId: string;
      deviceName: string;
      os: 'android' | 'windows';
      w: number;
      h: number;
      displayIndex: number;
      refreshRate: number;
      mode: ProjectMode;
      osDisplayId?: number;
      osDeviceName?: string;
      sourceId?: string;
    }> = [];

    let specChanged = false;
    for (const p of sortedPeers) {
      const slot = this.slots.get(p.peerId);
      // Always honor latest peer.projectMode so Display Arrangement pills switch immediately & never stick on stale slot mode!
      const effectiveMode = p.projectMode || slot?.projectMode || 'source_only';
      if (slot && slot.projectMode !== effectiveMode) {
        slot.projectMode = effectiveMode;
      }
      const osMon = slot && effectiveMode === 'extend' ? this.findSlotOsMonitor(slot, osDisplays) : undefined;
      if (!this.prefs.knownSpecs) this.prefs.knownSpecs = {};
      const reportedW = p.screenWidth && p.screenWidth >= 320 ? p.screenWidth : 0;
      const reportedH = p.screenHeight && p.screenHeight >= 240 ? p.screenHeight : 0;
      const reportedHz = p.refreshRate && p.refreshRate >= 30 && p.refreshRate <= 240 ? Math.round(p.refreshRate) : 0;
      const prevSpec = this.prefs.knownSpecs[p.peerId];
      if (reportedW && reportedH && (!prevSpec || prevSpec.width !== reportedW || prevSpec.height !== reportedH || (reportedHz && prevSpec.refreshRate !== reportedHz))) {
        this.prefs.knownSpecs[p.peerId] = {
          width: reportedW,
          height: reportedH,
          refreshRate: reportedHz || prevSpec?.refreshRate || 60,
        };
        specChanged = true;
      }
      const stableSpec = this.prefs.knownSpecs[p.peerId];
      // Always display each secondary device's real consistent hardware resolution & refresh rate (NEVER randomly overwrite with VDD slot mode!)
      const w = stableSpec?.width || reportedW || osMon?.width || slot?.width || 1920;
      const h = stableSpec?.height || reportedH || osMon?.height || slot?.height || 1080;
      const hz = stableSpec?.refreshRate || reportedHz || osMon?.refreshRate || slot?.refreshRate || 60;
      const displayIndex = slot?.slotIndex || p.displaySlot || nodes.length + passiveNodesToPlace.length + 1;

      if (!isActiveLayoutMode(effectiveMode)) {
        // Defer inactive (source_only / duplicate) peers until after active Extend/KVM displays collapse gaps,
        // so disabling/turning off display #2 never ghosts and blocks #3 from snapping cleanly onto #1.
        passiveNodesToPlace.push({
          peerId: p.peerId,
          deviceName: p.deviceName,
          os: p.os,
          w,
          h,
          displayIndex,
          refreshRate: hz,
          mode: effectiveMode,
          osDisplayId: osMon?.electronId ?? slot?.osDisplayId,
          osDeviceName: osMon?.osDeviceName ?? slot?.osDeviceName,
          sourceId: osMon?.sourceId ?? slot?.sourceId,
        });
        continue;
      }

      const savedPos = this.prefs.positions[p.peerId];
      let x: number;
      let y: number;
      if (osMon && !osMon.isPrimary) {
        // Always reflect actual physical Win32 monitor coordinates when backed by an active OS monitor
        x = osMon.x;
        y = osMon.y;
      } else if (
        savedPos &&
        !placedRects.some((r) => savedPos.x < r.x + r.width && savedPos.x + w > r.x && savedPos.y < r.y + r.height && savedPos.y + h > r.y)
      ) {
        x = savedPos.x;
        y = savedPos.y;
      } else {
        x = nextRightEdge;
        y = 0;
      }
      placedRects.push({ x, y, width: w, height: h });
      nextRightEdge = Math.max(nextRightEdge, x + w);

      nodes.push({
        deviceId: p.peerId,
        customName: this.getAlias(p.peerId, p.deviceName),
        deviceName: p.deviceName,
        displayIndex,
        width: w,
        height: h,
        refreshRate: hz,
        x,
        y,
        platform: p.os,
        isPrimary: false,
        connected: true,
        mode: effectiveMode,
        backingType: effectiveMode === 'kvm' ? 'kvm_input' : 'os_monitor',
        minFps: this.getDisplayMinFps(p.peerId),
        osDisplayId: effectiveMode === 'kvm' ? undefined : (osMon?.electronId ?? slot?.osDisplayId),
        osDeviceName: effectiveMode === 'kvm' ? undefined : (osMon?.osDeviceName ?? slot?.osDeviceName),
        sourceId: effectiveMode === 'kvm' ? '' : (osMon?.sourceId ?? slot?.sourceId),
      });
    }

    // Ensure every active (extend / kvm) display remains edge-connected to Primary #1!
    // If a bridging screen #2 exited or switched off and left #3/#4 stranded across a gap, collapse cleanly onto nearest edge.
    const isTouching = (a: DisplayNode, b: DisplayNode): boolean => {
      const horizTouch = Math.abs(a.x + a.width - b.x) <= 4 || Math.abs(b.x + b.width - a.x) <= 4;
      const vertOverlap = Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y) >= 8;
      const vertTouch = Math.abs(a.y + a.height - b.y) <= 4 || Math.abs(b.y + b.height - a.y) <= 4;
      const horizOverlap = Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x) >= 8;
      return (horizTouch && vertOverlap) || (vertTouch && horizOverlap);
    };
    const overlapsAny = (x: number, y: number, w: number, h: number, skipId: string, pool: DisplayNode[]): boolean =>
      pool.some((r) => r.deviceId !== skipId && x < r.x + r.width && x + w > r.x && y < r.y + r.height && y + h > r.y);

    const activePool = nodes.filter((n) => n.isPrimary || isActiveLayoutMode(n.mode));
    if (activePool.length > 1) {
      const computeReachable = (): Set<string> => {
        const seen = new Set<string>(['windows-host']);
        const q = [nodes[0]];
        while (q.length > 0) {
          const cur = q.shift()!;
          for (const cand of activePool) {
            if (!seen.has(cand.deviceId) && isTouching(cur, cand)) {
              seen.add(cand.deviceId);
              q.push(cand);
            }
          }
        }
        return seen;
      };

      let reachable = computeReachable();
      const stranded = activePool.filter((n) => !reachable.has(n.deviceId));
      // Sort stranded nodes closest to origin first so chains (#3 -> #4) snap sequentially!
      stranded.sort((a, b) => Math.abs(a.x) - Math.abs(b.x));
      let prefsDirty = false;
      for (const sNode of stranded) {
        if (reachable.has(sNode.deviceId)) continue;
        // Skip physically OS-backed extend monitors (Windows owns their coordinates)
        if (sNode.mode === 'extend' && sNode.osDeviceName) continue;
        const reachNodes = activePool.filter((n) => reachable.has(n.deviceId));
        const preferLeft = sNode.x < 0;
        const candidates: Array<{ x: number; y: number }> = [];
        for (const anchor of reachNodes) {
          const cy = Math.max(anchor.y - sNode.height + 64, Math.min(anchor.y + anchor.height - 64, sNode.y));
          if (preferLeft) {
            candidates.push({ x: anchor.x - sNode.width, y: cy });
            candidates.push({ x: anchor.x + anchor.width, y: cy });
          } else {
            candidates.push({ x: anchor.x + anchor.width, y: cy });
            candidates.push({ x: anchor.x - sNode.width, y: cy });
          }
          candidates.push({ x: anchor.x, y: anchor.y + anchor.height });
          candidates.push({ x: anchor.x, y: anchor.y - sNode.height });
        }
        const valid = candidates.filter((c) => !overlapsAny(c.x, c.y, sNode.width, sNode.height, sNode.deviceId, activePool));
        if (valid.length > 0) {
          valid.sort((a, b) => Math.hypot(a.x - sNode.x, a.y - sNode.y) - Math.hypot(b.x - sNode.x, b.y - sNode.y));
          sNode.x = valid[0].x;
          sNode.y = valid[0].y;
          this.prefs.positions[sNode.deviceId] = { x: sNode.x, y: sNode.y };
          const slotRef = this.slots.get(sNode.deviceId);
          if (slotRef) {
            slotRef.x = sNode.x;
            slotRef.y = sNode.y;
          }
          prefsDirty = true;
          reachable = computeReachable();
        }
      }
      if (prefsDirty) this.savePrefs();
    }
    if (specChanged) this.savePrefs();

    // Place inactive (source_only / duplicate) peers in non-overlapping rects after active layout finalized
    const finalActiveRects = nodes.map((n) => ({ x: n.x, y: n.y, width: n.width, height: n.height }));
    let finalRightEdge = Math.max(primaryW, ...nodes.map((n) => n.x + n.width));
    for (const p of passiveNodesToPlace) {
      const savedPos = this.prefs.positions[p.peerId];
      let x: number;
      let y: number;
      if (
        savedPos &&
        !finalActiveRects.some((r) => savedPos.x < r.x + r.width && savedPos.x + p.w > r.x && savedPos.y < r.y + r.height && savedPos.y + p.h > r.y)
      ) {
        x = savedPos.x;
        y = savedPos.y;
      } else {
        x = finalRightEdge;
        y = 0;
      }
      finalActiveRects.push({ x, y, width: p.w, height: p.h });
      finalRightEdge = Math.max(finalRightEdge, x + p.w);
      nodes.push({
        deviceId: p.peerId,
        customName: this.getAlias(p.peerId, p.deviceName),
        deviceName: p.deviceName,
        displayIndex: p.displayIndex,
        width: p.w,
        height: p.h,
        refreshRate: p.refreshRate,
        x,
        y,
        platform: p.os,
        isPrimary: false,
        connected: true,
        mode: p.mode,
        backingType: 'os_monitor',
        minFps: this.getDisplayMinFps(p.peerId),
        osDisplayId: p.osDisplayId,
        osDeviceName: p.osDeviceName,
        sourceId: p.sourceId,
      });
    }
    nodes.sort((a, b) => (a.isPrimary ? -1 : b.isPrimary ? 1 : a.displayIndex - b.displayIndex));

    return nodes;
  }

  private findSlotOsMonitor(
    slot: VirtualDisplaySlot,
    osDisplays: OsDisplayInfo[],
    excludedElectronIds?: Set<number>
  ): OsDisplayInfo | undefined {
    const secondaries = osDisplays.filter((d) => !d.isPrimary && (!excludedElectronIds || !excludedElectronIds.has(d.electronId)));
    if (slot.osDeviceName) {
      const target = slot.osDeviceName.toUpperCase();
      const byDev = secondaries.find((d) => d.osDeviceName.toUpperCase() === target);
      if (byDev) return byDev;
    }
    if (slot.osDisplayId !== undefined) {
      const byId = secondaries.find((d) => d.electronId === slot.osDisplayId);
      if (byId) return byId;
    }
    return undefined;
  }

  /**
   * Re-binds active extend slots when MttVDD re-enumerates virtual monitors (e.g. DISPLAY62..64 -> DISPLAY65..68)
   * after SETDISPLAYCOUNT increases display count.
   */
  private reconcileActiveSlotsWithOs(osDisplays: OsDisplayInfo[]): void {
    const activeSlots = Array.from(this.slots.values())
      .filter((s) => s.mode === 'extend' && s.backingType === 'os_monitor')
      .sort((a, b) => a.slotIndex - b.slotIndex);
    const secondaries = osDisplays.filter((d) => !d.isPrimary);
    if (activeSlots.length === 0 || secondaries.length === 0) return;

    const usedElectronIds = new Set<number>();
    const unmatchedSlots: VirtualDisplaySlot[] = [];

    for (const slot of activeSlots) {
      const matched = this.findSlotOsMonitor(slot, osDisplays, usedElectronIds);
      if (matched) {
        usedElectronIds.add(matched.electronId);
        slot.osDisplayId = matched.electronId;
        slot.osDeviceName = matched.osDeviceName;
        slot.sourceId = matched.sourceId || slot.sourceId;
        slot.width = matched.width;
        slot.height = matched.height;
        slot.refreshRate = matched.refreshRate;
        slot.x = matched.x;
        slot.y = matched.y;
      } else {
        unmatchedSlots.push(slot);
      }
    }

    if (unmatchedSlots.length > 0) {
      const freeSecondaries = secondaries.filter((d) => !usedElectronIds.has(d.electronId));
      unmatchedSlots.forEach((slot, idx) => {
        const osMon = freeSecondaries[idx];
        if (!osMon) return;
        usedElectronIds.add(osMon.electronId);
        duoLogger.info(
          'project',
          `Rebound slot #${slot.slotIndex} (${slot.customName}) -> ${osMon.osDeviceName} (${osMon.width}x${osMon.height})`
        );
        slot.osDisplayId = osMon.electronId;
        slot.osDeviceName = osMon.osDeviceName;
        slot.sourceId = osMon.sourceId || slot.sourceId;
        slot.width = osMon.width;
        slot.height = osMon.height;
        slot.refreshRate = osMon.refreshRate;
        slot.x = osMon.x;
        slot.y = osMon.y;
      });
    }
  }

  private computeDefaultNonOverlappingPos(
    width: number,
    height: number,
    position: 'left' | 'right' | 'top' | 'bottom',
    occupied: Array<{ x: number; y: number; width: number; height: number }>
  ): { x: number; y: number } {
    const overlapsAny = (x: number, y: number) =>
      occupied.some((r) => x < r.x + r.width && x + width > r.x && y < r.y + r.height && y + height > r.y);

    let minX = 0;
    let maxRight = 0;
    let minY = 0;
    let maxBottom = 0;
    for (const r of occupied) {
      minX = Math.min(minX, r.x);
      maxRight = Math.max(maxRight, r.x + r.width);
      minY = Math.min(minY, r.y);
      maxBottom = Math.max(maxBottom, r.y + r.height);
    }

    if (position === 'left') {
      const cx = minX - width;
      if (!overlapsAny(cx, 0)) return { x: cx, y: 0 };
      return { x: minX - width, y: 0 };
    }
    if (position === 'top') {
      const cy = minY - height;
      if (!overlapsAny(0, cy)) return { x: 0, y: cy };
      return { x: 0, y: minY - height };
    }
    if (position === 'bottom') {
      const cy = maxBottom;
      if (!overlapsAny(0, cy)) return { x: 0, y: cy };
      return { x: 0, y: maxBottom };
    }
    return { x: maxRight, y: 0 };
  }

  /**
   * Re-applies desired resolutions AND saved/requested Win32 positions to ALL active extend OS monitors.
   */
  private async syncActiveSlotsToOs(applyPositions = true): Promise<OsDisplayInfo[]> {
    let displays = await this.getOsDisplays(true);
    this.reconcileActiveSlotsWithOs(displays);

    const activeSlots = Array.from(this.slots.values())
      .filter((s) => s.mode === 'extend' && s.backingType === 'os_monitor')
      .sort((a, b) => a.slotIndex - b.slotIndex);
    if (activeSlots.length === 0) return displays;

    // Step 1: Restore any slot whose virtual display was reset to default 1280x720 by MttVDD hotplug
    let resChanged = false;
    for (const slot of activeSlots) {
      const osMon = this.findSlotOsMonitor(slot, displays);
      const targetW = slot.desiredWidth || slot.width;
      const targetH = slot.desiredHeight || slot.height;
      if (
        osMon?.osDeviceName &&
        targetW > 0 &&
        targetH > 0 &&
        (osMon.width <= 1280 || (targetH > targetW) !== (osMon.height > osMon.width)) &&
        (osMon.width !== targetW || osMon.height !== targetH)
      ) {
        const res = setWindowsDisplayResolution(osMon.osDeviceName, targetW, targetH);
        if (res.ok) resChanged = true;
      }
    }
    if (resChanged) {
      await new Promise((r) => setTimeout(r, 220));
      displays = await this.getOsDisplays(true);
      this.reconcileActiveSlotsWithOs(displays);
    }

    if (!applyPositions) return displays;

    // Step 2: Commit exact Win32 positions (Primary at 0,0 + each active Extend monitor at its saved or non-overlapping pos)
    const primaryOs = displays.find((d) => d.isPrimary) || displays[0];
    if (!primaryOs?.osDeviceName) return displays;

    const placed: Array<{ x: number; y: number; width: number; height: number }> = [
      { x: 0, y: 0, width: primaryOs.width, height: primaryOs.height },
    ];
    const winPositions: Array<{ deviceName: string; x: number; y: number; isPrimary?: boolean }> = [
      { deviceName: primaryOs.osDeviceName, x: 0, y: 0, isPrimary: true },
    ];

    let needsMove = false;
    for (const slot of activeSlots) {
      const osMon = this.findSlotOsMonitor(slot, displays);
      if (!osMon?.osDeviceName) continue;
      const w = osMon.width;
      const h = osMon.height;
      const saved = this.prefs.positions[slot.peerId];
      let targetX = saved ? Math.round(saved.x) : slot.x;
      let targetY = saved ? Math.round(saved.y) : slot.y;

      const overlaps = placed.some(
        (r) => targetX < r.x + r.width && targetX + w > r.x && targetY < r.y + r.height && targetY + h > r.y
      );
      if (overlaps) {
        const fallback = this.computeDefaultNonOverlappingPos(w, h, slot.position || 'right', placed);
        targetX = fallback.x;
        targetY = fallback.y;
        this.prefs.positions[slot.peerId] = { x: targetX, y: targetY };
      }

      placed.push({ x: targetX, y: targetY, width: w, height: h });
      winPositions.push({ deviceName: osMon.osDeviceName, x: targetX, y: targetY, isPrimary: false });
      if (Math.abs(osMon.x - targetX) > 2 || Math.abs(osMon.y - targetY) > 2) {
        needsMove = true;
      }
    }

    if (needsMove && winPositions.length >= 2) {
      const moveRes = applyWindowsOsDisplayPositions(winPositions);
      await new Promise((r) => setTimeout(r, 180));
      displays = await this.getOsDisplays(true);
      this.reconcileActiveSlotsWithOs(displays);
      duoLogger.info(
        'project',
        `Synced Win32 extended monitor positions (moved=${moveRes.appliedCount}, ok=${moveRes.ok}${moveRes.error ? ', err=' + moveRes.error : ''})`
      );
    }

    for (const slot of activeSlots) {
      const osMon = this.findSlotOsMonitor(slot, displays);
      if (osMon) {
        slot.osDisplayId = osMon.electronId;
        slot.osDeviceName = osMon.osDeviceName;
        slot.sourceId = osMon.sourceId || slot.sourceId;
        slot.width = osMon.width;
        slot.height = osMon.height;
        slot.refreshRate = osMon.refreshRate;
        slot.x = osMon.x;
        slot.y = osMon.y;
      }
    }
    return displays;
  }

  /**
   * Commits user-arranged (x, y) display coordinates from the Drag & Drop Arrangement UI:
   * 1) Persists saved positions by deviceId
   * 2) Updates internal Virtual Coordinate Matrix for every active slot
   * 3) Calls Win32 ChangeDisplaySettingsExW to physically move real Windows OS monitors!
   */
  public getSlotForPeer(peerId: string): VirtualDisplaySlot | undefined {
    return this.slots.get(peerId);
  }

  public async applyDisplayLayout(
    layoutNodes: Array<{ deviceId: string; x: number; y: number; isPrimary?: boolean }>
  ): Promise<{ ok: boolean; osAppliedCount: number; error?: string }> {
    const primaryNode = layoutNodes.find((n) => n.isPrimary || n.deviceId === 'windows-host');
    const shiftX = primaryNode ? Math.round(primaryNode.x) : 0;
    const shiftY = primaryNode ? Math.round(primaryNode.y) : 0;

    let osDisplays = await this.getOsDisplays(true);
    this.reconcileActiveSlotsWithOs(osDisplays);
    const primaryOs = osDisplays.find((d) => d.isPrimary) || osDisplays[0];
    const winPositions: Array<{ deviceName: string; x: number; y: number; isPrimary?: boolean }> = [];

    if (primaryOs?.osDeviceName) {
      winPositions.push({ deviceName: primaryOs.osDeviceName, x: 0, y: 0, isPrimary: true });
    }

    const usedWinDevs = new Set<string>(primaryOs?.osDeviceName ? [primaryOs.osDeviceName.toUpperCase()] : []);
    const unslottedItems: Array<{ deviceId: string; x: number; y: number }> = [];

    for (const item of layoutNodes) {
      if (item.deviceId === 'windows-host' || item.isPrimary) continue;
      const nx = Math.round(item.x - shiftX);
      const ny = Math.round(item.y - shiftY);
      this.prefs.positions[item.deviceId] = { x: nx, y: ny };

      const slot = this.slots.get(item.deviceId);
      if (slot && slot.projectMode !== 'kvm') {
        slot.x = nx;
        slot.y = ny;
        if (nx < 0) slot.position = 'left';
        else if (ny < 0) slot.position = 'top';
        else if (ny >= (primaryOs?.height || 1080)) slot.position = 'bottom';
        else slot.position = 'right';

        const osMon = this.findSlotOsMonitor(slot, osDisplays);
        if (osMon?.osDeviceName && !usedWinDevs.has(osMon.osDeviceName.toUpperCase())) {
          usedWinDevs.add(osMon.osDeviceName.toUpperCase());
          winPositions.push({ deviceName: osMon.osDeviceName, x: nx, y: ny, isPrimary: false });
        }
      } else if (slot && slot.projectMode === 'kvm') {
        slot.x = nx;
        slot.y = ny;
      } else {
        unslottedItems.push({ deviceId: item.deviceId, x: nx, y: ny });
      }
    }

    // Also map unslotted layout nodes if Windows already has extra attached secondary OS monitors
    const freeSecondaryOs = osDisplays.filter((d) => !d.isPrimary && !usedWinDevs.has(d.osDeviceName.toUpperCase()));
    unslottedItems.forEach((item, idx) => {
      const osMon = freeSecondaryOs[idx];
      if (osMon?.osDeviceName && !usedWinDevs.has(osMon.osDeviceName.toUpperCase())) {
        usedWinDevs.add(osMon.osDeviceName.toUpperCase());
        winPositions.push({ deviceName: osMon.osDeviceName, x: item.x, y: item.y, isPrimary: false });
      }
    });

    this.savePrefs();

    let osAppliedCount = 0;
    let errMsg: string | undefined;
    let moveOk = true;
    if (winPositions.length >= 2) {
      const res = applyWindowsOsDisplayPositions(winPositions);
      osAppliedCount = res.appliedCount;
      moveOk = res.ok;
      if (!res.ok) errMsg = res.error;

      await new Promise((r) => setTimeout(r, 180));
      osDisplays = await this.getOsDisplays(true);
      this.reconcileActiveSlotsWithOs(osDisplays);
    }
    void this.syncCursorHelpers(osDisplays);

    duoLogger.info(
      'project',
      `Applied multi-display arrangement (${layoutNodes.length} displays, Win32 moved=${osAppliedCount}, ok=${moveOk}${errMsg ? ', err=' + errMsg : ''})`
    );
    return { ok: moveOk, osAppliedCount, error: errMsg };
  }

  private pulseMonitorCorner(devName: string | null | undefined, minIntervalMs = 24): void {
    if (!devName) return;
    const key = devName.toUpperCase();
    const entry = this.cursorHelpers.get(key);
    if (!entry || entry.win.isDestroyed()) return;
    const now = Date.now();
    if (now - entry.lastPulseMs < minIntervalMs) return;
    entry.lastPulseMs = now;
    entry.phase = entry.phase ? 0 : 1;
    const bg = entry.phase ? 'rgba(1,1,1,0.02)' : 'rgba(2,2,2,0.02)';
    void entry.win.webContents
      .executeJavaScript(`document.body.style.background='${bg}';`)
      .catch(() => {});
  }

  private scheduleMonitorExitFlush(devName: string): void {
    const key = devName.toUpperCase();
    const entry = this.cursorHelpers.get(key);
    if (!entry) return;
    for (const t of entry.tailTimers) clearTimeout(t);
    entry.tailTimers = [];
    this.pulseMonitorCorner(key, 0);
    entry.tailTimers.push(setTimeout(() => this.pulseMonitorCorner(key, 0), 50));
    entry.tailTimers.push(setTimeout(() => this.pulseMonitorCorner(key, 0), 115));
  }

  private scheduleMonitorActiveFlush(devName: string): void {
    const key = devName.toUpperCase();
    const entry = this.cursorHelpers.get(key);
    if (!entry) return;
    for (const t of entry.tailTimers) clearTimeout(t);
    entry.tailTimers = [];
    this.pulseMonitorCorner(key, 24);
    entry.tailTimers.push(setTimeout(() => this.pulseMonitorCorner(key, 0), 65));
    entry.tailTimers.push(setTimeout(() => this.pulseMonitorCorner(key, 0), 130));
  }

  private findMonitorAtPoint(x: number, y: number): string | null {
    for (const m of this.cursorWatchMonitors) {
      if (x >= m.x && x < m.x + m.width && y >= m.y && y < m.y + m.height) {
        return m.deviceName.toUpperCase();
      }
    }
    return null;
  }

  private emitExtendCursor(
    mon: { peerId?: string; x: number; y: number; width: number; height: number; isPrimary: boolean } | undefined,
    pt: { x: number; y: number }
  ): void {
    if (!this.extendCursorHandler || !mon || mon.isPrimary || !mon.peerId) return;
    const nx = Math.max(0, Math.min(1, (pt.x - mon.x) / Math.max(1, mon.width - 1)));
    const ny = Math.max(0, Math.min(1, (pt.y - mon.y) / Math.max(1, mon.height - 1)));
    this.extendCursorHandler(mon.peerId, {
      visible: true,
      nx,
      ny,
      shape: 'arrow',
      scale: 1.0,
    });
  }

  private hideExtendCursorForPeer(peerId: string | null | undefined): void {
    if (!this.extendCursorHandler || !peerId) return;
    this.extendCursorHandler(peerId, {
      visible: false,
      nx: 0.5,
      ny: 0.5,
      shape: 'arrow',
      scale: 1.0,
    });
  }

  private startCursorWatchLoop(): void {
    if (this.cursorWatchTimer || process.platform !== 'win32') return;
    this.cursorWatchTimer = setInterval(() => {
      if (this.cursorWatchMonitors.length === 0) return;
      const pt = getWin32CursorPos();
      if (!pt) return;
      const curDev = this.findMonitorAtPoint(pt.x, pt.y);
      const curMon = curDev
        ? this.cursorWatchMonitors.find((mon) => mon.deviceName.toUpperCase() === curDev)
        : undefined;
      const curPeerId = curMon && !curMon.isPrimary ? curMon.peerId || null : null;
      const moved = pt.x !== this.lastCursorX || pt.y !== this.lastCursorY;

      if (curDev !== this.lastCursorDev || curPeerId !== this.lastCursorPeerId) {
        if (this.lastCursorPeerId && this.lastCursorPeerId !== curPeerId) {
          this.hideExtendCursorForPeer(this.lastCursorPeerId);
        }
        if (this.lastCursorDev) {
          this.scheduleMonitorExitFlush(this.lastCursorDev);
        }
        if (curDev) {
          this.scheduleMonitorExitFlush(curDev);
        }
        this.lastCursorDev = curDev;
        this.lastCursorPeerId = curPeerId;
        this.lastCursorX = pt.x;
        this.lastCursorY = pt.y;
        if (curMon && !curMon.isPrimary) {
          this.emitExtendCursor(curMon, pt);
        }
        return;
      }

      if (moved && curDev) {
        this.lastCursorX = pt.x;
        this.lastCursorY = pt.y;
        if (curMon && !curMon.isPrimary) {
          this.scheduleMonitorActiveFlush(curDev);
          this.emitExtendCursor(curMon, pt);
        }
      }
    }, 16);
  }

  private stopCursorWatchLoop(): void {
    if (this.cursorWatchTimer) {
      clearInterval(this.cursorWatchTimer);
      this.cursorWatchTimer = null;
    }
    if (this.lastCursorPeerId) {
      this.hideExtendCursorForPeer(this.lastCursorPeerId);
    }
    this.lastCursorDev = null;
    this.lastCursorPeerId = null;
    this.lastCursorX = -999999;
    this.lastCursorY = -999999;
  }

  private clearCursorHelpers(): void {
    this.stopCursorWatchLoop();
    for (const entry of this.cursorHelpers.values()) {
      for (const t of entry.tailTimers) clearTimeout(t);
      if (!entry.win.isDestroyed()) {
        try {
          entry.win.close();
        } catch {
          // ignore
        }
      }
    }
    this.cursorHelpers.clear();
    this.cursorWatchMonitors = [];
  }

  private syncCursorHelpers(preloadedDisplays?: OsDisplayInfo[]): Promise<void> {
    const run = async () => {
      if (process.platform !== 'win32') return;
      const activeExtends = Array.from(this.slots.values()).filter(
        (s) => s.mode === 'extend' && s.backingType === 'os_monitor'
      );
      if (activeExtends.length === 0) {
        this.clearCursorHelpers();
        return;
      }

      const osDisplays = preloadedDisplays || (await this.getOsDisplays(false));
      const neededMonitors = new Map<string, { info: OsDisplayInfo; peerId?: string }>();
      const primaryOs = osDisplays.find((d) => d.isPrimary);
      if (primaryOs?.osDeviceName) neededMonitors.set(primaryOs.osDeviceName.toUpperCase(), { info: primaryOs });
      for (const slot of activeExtends) {
        const osMon = this.findSlotOsMonitor(slot, osDisplays);
        if (osMon?.osDeviceName) {
          neededMonitors.set(osMon.osDeviceName.toUpperCase(), { info: osMon, peerId: slot.peerId });
        }
      }

      this.cursorWatchMonitors = Array.from(neededMonitors.values()).map(({ info: d, peerId }) => ({
        deviceName: d.osDeviceName,
        peerId,
        x: d.x,
        y: d.y,
        width: d.width,
        height: d.height,
        isPrimary: d.isPrimary,
      }));

      for (const [key, entry] of Array.from(this.cursorHelpers.entries())) {
        if (!neededMonitors.has(key) || entry.win.isDestroyed()) {
          for (const t of entry.tailTimers) clearTimeout(t);
          if (!entry.win.isDestroyed()) {
            try {
              entry.win.close();
            } catch {
              // ignore
            }
          }
          this.cursorHelpers.delete(key);
        }
      }

      for (const [key, { info: mon }] of neededMonitors.entries()) {
        const dipX = mon.dipX ?? Math.round(mon.x / (mon.scaleFactor || 1));
        const dipY = mon.dipY ?? Math.round(mon.y / (mon.scaleFactor || 1));
        const existing = this.cursorHelpers.get(key);
        if (existing && !existing.win.isDestroyed()) {
          try {
            existing.win.setBounds({ x: dipX, y: dipY, width: 2, height: 2 });
          } catch {
            // ignore
          }
          continue;
        }
        try {
          const helperWin = new BrowserWindow({
            x: dipX,
            y: dipY,
            width: 2,
            height: 2,
            frame: false,
            transparent: true,
            alwaysOnTop: true,
            skipTaskbar: true,
            focusable: false,
            resizable: false,
            movable: false,
            hasShadow: false,
            show: false,
            webPreferences: { contextIsolation: false, nodeIntegration: false, backgroundThrottling: false },
          });
          helperWin.setIgnoreMouseEvents(true);
          helperWin.setAlwaysOnTop(true, 'screen-saver');
          await helperWin.loadURL(
            `data:text/html;charset=utf-8,${encodeURIComponent(
              '<!doctype html><html><body style="margin:0;width:2px;height:2px;background:rgba(1,1,1,0.02)"></body></html>'
            )}`
          );
          if (!helperWin.isDestroyed()) helperWin.showInactive();
          this.cursorHelpers.set(key, { win: helperWin, phase: 0, lastPulseMs: 0, tailTimers: [] });
        } catch {
          // ignore transient window creation failures
        }
      }

      this.startCursorWatchLoop();
    };
    const next = this.cursorHelperSyncLock.then(run, run);
    this.cursorHelperSyncLock = next.catch(() => {});
    return next;
  }

  /**
   * Flashes a huge crisp Identify overlay (Display Index + Custom Name + Resolution/Hz)
   * on EVERY active Windows OS monitor AND every dedicated Workspace window for 3 seconds!
   */
  public async showIdentifyOverlays(nodes: DisplayNode[], durationMs = 3000): Promise<void> {
    this.clearIdentifyOverlays();
    const osDisplays = await this.getOsDisplays(true);

    for (const d of osDisplays) {
      const matchedNode = d.isPrimary
        ? nodes.find((n) => n.isPrimary)
        : nodes.find((n) => n.osDisplayId === d.electronId);
      const num = matchedNode?.displayIndex ?? d.index;
      const title = matchedNode?.customName || d.label;
      const sub = `${d.width} × ${d.height} · ${d.refreshRate} Hz`;

      const sf = d.scaleFactor || 1;
      const dipW = Math.round(d.width / sf);
      const dipH = Math.round(d.height / sf);
      const dipX = Math.round(d.x / sf);
      const dipY = Math.round(d.y / sf);

      const cardW = Math.min(460, Math.max(280, Math.round(dipW * 0.34)));
      const cardH = Math.min(250, Math.max(170, Math.round(dipH * 0.26)));

      const win = new BrowserWindow({
        x: dipX + Math.round((dipW - cardW) / 2),
        y: dipY + Math.round((dipH - cardH) / 2),
        width: cardW,
        height: cardH,
        frame: false,
        transparent: true,
        alwaysOnTop: true,
        skipTaskbar: true,
        resizable: false,
        movable: false,
        focusable: false,
        hasShadow: false,
        show: false,
        webPreferences: { contextIsolation: true, nodeIntegration: false },
      });
      win.setIgnoreMouseEvents(true);
      win.setAlwaysOnTop(true, 'screen-saver');

      const safeTitle = title.replace(/[<>&"']/g, '');
      const html = `<!doctype html><html><head><meta charset="utf-8"><style>
        html,body{margin:0;width:100%;height:100%;background:transparent;display:flex;align-items:center;justify-content:center;font-family:'Segoe UI',Inter,sans-serif;overflow:hidden;user-select:none}
        .card{width:100%;height:100%;box-sizing:border-box;background:rgba(11,11,11,0.92);border:2px solid #D95D24;border-radius:26px;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:6px;color:#F6F4F0;padding:16px}
        .num{font-size:84px;font-weight:800;line-height:0.95;color:#D95D24;letter-spacing:-0.04em}
        .name{font-size:20px;font-weight:700;color:#FFFFFF;max-width:92%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
        .sub{font-size:12px;color:#B8B4AC;font-family:Consolas,monospace}
      </style></head><body><div class="card"><div class="num">${num}</div><div class="name">${safeTitle}</div><div class="sub">${sub}</div></div></body></html>`;

      void win.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`).then(() => {
        if (!win.isDestroyed()) win.showInactive();
      });
      this.identifyWindows.push(win);
    }

    this.identifyTimer = setTimeout(() => this.clearIdentifyOverlays(), durationMs);
  }

  public clearIdentifyOverlays(): void {
    if (this.identifyTimer) {
      clearTimeout(this.identifyTimer);
      this.identifyTimer = null;
    }
    for (const w of this.identifyWindows) {
      if (!w.isDestroyed()) {
        try {
          w.close();
        } catch {
          // ignore
        }
      }
    }
    this.identifyWindows = [];
  }

  /**
   * Sends a live UTF-16LE control command directly to MttVDD's named pipe (\\.\pipe\MTTVirtualDisplayPipe).
   * Dynamically creates/resizes REAL Windows OS extended monitors with ZERO UAC prompt!
   */
  private sendMttVddPipeCommand(command: string): Promise<boolean> {
    if (process.platform !== 'win32') return Promise.resolve(false);
    return new Promise((resolve) => {
      let settled = false;
      const finish = (ok: boolean) => {
        if (!settled) {
          settled = true;
          resolve(ok);
        }
      };
      const timer = setTimeout(() => {
        try {
          sock.destroy();
        } catch {
          // ignore
        }
        finish(false);
      }, 2200);

      const sock = net.createConnection('\\\\.\\pipe\\MTTVirtualDisplayPipe', () => {
        try {
          sock.write(Buffer.from(command, 'utf16le'), () => {
            clearTimeout(timer);
            setTimeout(() => {
              try {
                sock.end();
              } catch {
                // ignore
              }
              finish(true);
            }, 120);
          });
        } catch {
          clearTimeout(timer);
          finish(false);
        }
      });

      sock.on('error', () => {
        clearTimeout(timer);
        // MttVDD immediately closes pipe after executing command; if write already fired, ignore EPIPE
        finish(false);
      });
    });
  }

  /**
   * Keeps C:\VirtualDisplayDriver\vdd_settings.xml synchronized WITHOUT UTF-8 BOM
   * so reboots always preserve the requested virtual monitor count & resolutions.
   */
  private syncVddXmlNoBom(count: number): void {
    try {
      const xmlDest = 'C:\\VirtualDisplayDriver\\vdd_settings.xml';
      const clamped = Math.max(1, Math.min(8, count));
      if (fs.existsSync(xmlDest)) {
        const raw = fs.readFileSync(xmlDest, 'utf8').replace(/^\uFEFF/, '');
        const updated = raw.replace(/<count>\d+<\/count>/, `<count>${clamped}</count>`);
        fs.writeFileSync(xmlDest, updated, 'utf8');
      }
    } catch {
      // ignore if C:\VirtualDisplayDriver is not writable without elevation
    }
  }

  /**
   * Guarantees at least `neededSecondaryCount` REAL Windows OS extended monitors exist
   * by dynamically growing MttVDD over \\.\pipe\MTTVirtualDisplayPipe (ZERO UAC, ZERO fake windows!).
   */
  private async ensureSecondaryOsMonitors(neededSecondaryCount: number): Promise<OsDisplayInfo[]> {
    const target = Math.max(1, Math.min(8, neededSecondaryCount));
    let displays = await this.getOsDisplays(true);
    let secondaryCount = displays.filter((d) => !d.isPrimary).length;
    if (secondaryCount >= target) {
      return displays;
    }

    // Step 1: Ensure OS topology is in Extend mode first (existing VDD monitors may be hidden under Internal/Clone)
    await applyWindowsDisplayTopology('extend');
    this.lastNativeTopology = 'extend';
    await new Promise((r) => setTimeout(r, 450));
    this.cachedWinNames = null;
    displays = await this.getOsDisplays(true);
    secondaryCount = displays.filter((d) => !d.isPrimary).length;
    if (secondaryCount >= target) {
      return displays;
    }

    // Step 2: Dynamically grow real Windows OS monitors via MttVDD Named Pipe (instant, zero UAC!)
    this.syncVddXmlNoBom(target);
    const pipeOk = await this.sendMttVddPipeCommand(`SETDISPLAYCOUNT ${target}`);
    if (pipeOk) {
      duoLogger.info('project', `Requested MttVDD pipe SETDISPLAYCOUNT ${target} for real OS extended monitors`);
      const deadline = Date.now() + 3600;
      while (Date.now() < deadline) {
        await new Promise((r) => setTimeout(r, 250));
        if (screen.getAllDisplays().length - 1 >= target) break;
      }
      await applyWindowsDisplayTopology('extend');
      await new Promise((r) => setTimeout(r, 450));
      this.cachedWinNames = null;
      displays = await this.syncActiveSlotsToOs(true);
    }
    return displays;
  }

  /**
   * 1-Click Elevated Install of the bundled signed Windows Indirect Display Driver (MttVDD).
   * Default count = 4 so up to 4 independent OS virtual monitors are ready out of the box!
   */
  public async installVddDriver(monitorCount = 4): Promise<{ ok: boolean; error?: string; status?: VddStatusSnapshot }> {
    const scriptPath = this.resolveVddScriptPath();
    if (!scriptPath) {
      return { ok: false, error: 'Bundled Virtual Display Driver script not found.' };
    }
    const count = Math.max(1, Math.min(8, monitorCount));
    const escapedScript = scriptPath.replace(/'/g, "''");
    const cmd = `Start-Process powershell.exe -Verb RunAs -Wait -ArgumentList '-NoProfile -ExecutionPolicy Bypass -File "${escapedScript}" -Action install -Count ${count}'`;

    return new Promise((resolve) => {
      execFile('powershell.exe', ['-NoProfile', '-Command', cmd], { timeout: 60000, windowsHide: true }, async (err) => {
        if (err) {
          resolve({ ok: false, error: err.message });
          return;
        }
        await applyWindowsDisplayTopology('extend');
        await new Promise((r) => setTimeout(r, 900));
        this.cachedWinNames = null;
        this.cachedPnp = null;
        const status = await this.getVddStatus();
        resolve({ ok: status.driverInstalled || status.osDisplayCount >= 2, status });
      });
    });
  }

  public async setVddMonitorCount(count: number): Promise<{ ok: boolean; status?: VddStatusSnapshot }> {
    const safeCount = Math.max(1, Math.min(8, count));
    this.syncVddXmlNoBom(safeCount);
    const pipeOk = await this.sendMttVddPipeCommand(`SETDISPLAYCOUNT ${safeCount}`);
    if (pipeOk) {
      const deadline = Date.now() + 3200;
      while (Date.now() < deadline) {
        await new Promise((r) => setTimeout(r, 250));
        if (screen.getAllDisplays().length - 1 === safeCount) break;
      }
      await applyWindowsDisplayTopology('extend');
      await new Promise((r) => setTimeout(r, 450));
      this.cachedWinNames = null;
      return { ok: true, status: await this.getVddStatus() };
    }

    const scriptPath = this.resolveVddScriptPath();
    if (!scriptPath) return { ok: false };
    const escapedScript = scriptPath.replace(/'/g, "''");
    const cmd = `Start-Process powershell.exe -Verb RunAs -Wait -ArgumentList '-NoProfile -ExecutionPolicy Bypass -File "${escapedScript}" -Action setcount -Count ${safeCount}'`;
    return new Promise((resolve) => {
      execFile('powershell.exe', ['-NoProfile', '-Command', cmd], { timeout: 30000, windowsHide: true }, async (err) => {
        if (err) {
          resolve({ ok: false });
          return;
        }
        await applyWindowsDisplayTopology('extend');
        await new Promise((r) => setTimeout(r, 900));
        this.cachedWinNames = null;
        resolve({ ok: true, status: await this.getVddStatus() });
      });
    });
  }

  public openWindowsDisplaySettings(): void {
    void shell.openExternal('ms-settings:display');
  }

  /**
   * Resolves the EXACT target rectangle (in physical pixels) for a connected peer
   * so touches/clicks from Display #2, #3, #4 land accurately inside THAT peer's real Windows OS monitor!
   */
  public getTargetRectForPeer(peerId: string): { x: number; y: number; width: number; height: number } | undefined {
    const slot = this.slots.get(peerId);
    if (!slot || slot.mode !== 'extend') return undefined;

    if (process.platform === 'win32' && slot.osDeviceName) {
      const winList = getWin32ActiveDisplays();
      const winMon = winList.find((w) => w.deviceName.toUpperCase() === slot.osDeviceName!.toUpperCase());
      if (winMon) {
        return {
          x: winMon.x,
          y: winMon.y,
          width: Math.max(1, winMon.width),
          height: Math.max(1, winMon.height),
        };
      }
    }

    const allDisplays = screen.getAllDisplays();
    const targetDisplay =
      slot.osDisplayId !== undefined ? allDisplays.find((d) => d.id === slot.osDisplayId) : undefined;

    if (targetDisplay) {
      const sf = targetDisplay.scaleFactor || 1;
      return {
        x: Math.round(targetDisplay.bounds.x),
        y: Math.round(targetDisplay.bounds.y),
        width: Math.max(1, Math.round(targetDisplay.bounds.width * sf)),
        height: Math.max(1, Math.round(targetDisplay.bounds.height * sf)),
      };
    }
    return undefined;
  }

  /**
   * Applies REAL Windows Project Mode per-peer WITHOUT affecting other connected peers:
   * - source_only: releases ONLY this peer's slot/workspace; only switches OS to INTERNAL if NO other peers are in extend!
   * - duplicate:   mirrors Primary Display #1 cleanly.
   * - extend:      allocates a STRICTLY EXCLUSIVE secondary OS monitor OR dedicated independent Virtual Workspace #N!
   *                NEVER assigns two peers to the same OS Display!
   * - second_only: activates OS EXTERNAL or WDA_EXCLUDEFROMCAPTURE privacy curtain.
   */
  public applyWindowsProject(opts: {
    peerId: string;
    peerName: string;
    mode: ProjectMode;
    width: number;
    height: number;
    preferredSlotIndex?: number;
    position?: 'right' | 'left' | 'top' | 'bottom';
    onRestoreRequested: () => void;
  }): Promise<{
    mode: ProjectMode;
    slot: VirtualDisplaySlot | null;
    curtainActive: boolean;
    excludedFromCapture: boolean;
    needsVddDriver: boolean;
    needsMoreOsMonitors?: boolean;
    awaitingConfirm?: boolean;
    nativeTopologyApplied: boolean;
    osDisplayCount: number;
  }> {
    const startEpoch = this.peerEpochs.get(opts.peerId) || 0;
    const task = this.applyLock.then(() => this.applyWindowsProjectInternal(opts, startEpoch));
    this.applyLock = task.catch(() => undefined);
    return task;
  }

  private async applyWindowsProjectInternal(
    opts: {
      peerId: string;
      peerName: string;
      mode: ProjectMode;
      width: number;
      height: number;
      preferredSlotIndex?: number;
      position?: 'right' | 'left' | 'top' | 'bottom';
      onRestoreRequested: () => void;
    },
    startEpoch: number
  ): Promise<{
    mode: ProjectMode;
    slot: VirtualDisplaySlot | null;
    curtainActive: boolean;
    excludedFromCapture: boolean;
    needsVddDriver: boolean;
    needsMoreOsMonitors?: boolean;
    awaitingConfirm?: boolean;
    nativeTopologyApplied: boolean;
    osDisplayCount: number;
  }> {
    // If this peer already disconnected while waiting in queue, abort cleanly without leaking any window!
    if ((this.peerEpochs.get(opts.peerId) || 0) !== startEpoch) {
      return {
        mode: 'source_only',
        slot: null,
        curtainActive: false,
        excludedFromCapture: false,
        needsVddDriver: false,
        nativeTopologyApplied: false,
        osDisplayCount: screen.getAllDisplays().length,
      };
    }

    const existing = this.slots.get(opts.peerId);
    const usedByOthers = new Set(
      Array.from(this.slots.values())
        .filter((s) => s.peerId !== opts.peerId)
        .map((s) => s.slotIndex)
    );
    const preferred =
      opts.preferredSlotIndex && opts.preferredSlotIndex >= 2 && !usedByOthers.has(opts.preferredSlotIndex)
        ? opts.preferredSlotIndex
        : undefined;
    const slotIndex = existing?.slotIndex || preferred || this.nextFreeSlotIndex();
    const customName = this.getAlias(opts.peerId, opts.peerName);

    this.disablePrimaryBlankCurtain();

    if (opts.mode === 'source_only' || opts.mode === 'kvm') {
      if (opts.mode === 'source_only') {
        this.slots.delete(opts.peerId);
      } else {
        const osDisplays = await this.getOsDisplays(false);
        const primaryOs = osDisplays.find((d) => d.isPrimary) || osDisplays[0];
        const w = Math.max(320, opts.width || 1080);
        const h = Math.max(240, opts.height || 1920);
        const occupiedRects: Array<{ x: number; y: number; width: number; height: number }> = [
          { x: 0, y: 0, width: primaryOs?.width || 1920, height: primaryOs?.height || 1080 },
          ...Array.from(this.slots.values())
            .filter((s) => s.peerId !== opts.peerId)
            .map((s) => ({ x: s.x, y: s.y, width: s.width, height: s.height })),
        ];
        const savedPos = this.prefs.positions[opts.peerId];
        const savedValid =
          savedPos &&
          !occupiedRects.some(
            (r) => savedPos.x < r.x + r.width && savedPos.x + w > r.x && savedPos.y < r.y + r.height && savedPos.y + h > r.y
          );
        const targetPos = savedValid
          ? savedPos!
          : this.computeDefaultNonOverlappingPos(w, h, opts.position || 'right', occupiedRects);
        this.slots.set(opts.peerId, {
          slotIndex,
          peerId: opts.peerId,
          peerName: opts.peerName,
          customName,
          label: `KVM Mouse Share · ${customName}`,
          mode: 'mirror',
          projectMode: 'kvm',
          width: w,
          height: h,
          refreshRate: 60,
          x: targetPos.x,
          y: targetPos.y,
          position: opts.position || 'right',
          sourceId: '',
          backingType: 'kvm_input',
          isRealOsMonitor: false,
        });
      }
      const otherActiveExtends = Array.from(this.slots.values()).filter((s) => s.mode === 'extend');
      const status = await this.getVddStatus();
      let nativeOk = false;
      // Only revert OS topology to internal if NO other extended displays remain active!
      if (
        otherActiveExtends.length === 0 &&
        (status.driverInstalled || status.osDisplayCount >= 2 || this.lastNativeTopology !== 'internal')
      ) {
        const r = await applyWindowsDisplayTopology('internal');
        nativeOk = r.ok;
        this.lastNativeTopology = 'internal';
      }
      void this.syncCursorHelpers();
      const kvmSlot = this.slots.get(opts.peerId) || null;
      if (opts.mode === 'kvm') {
        duoLogger.info('project', `KVM Mouse & Keyboard Share active on #${slotIndex} · ${customName} (${kvmSlot?.width}×${kvmSlot?.height} @ (${kvmSlot?.x},${kvmSlot?.y}))`);
      }
      return {
        mode: opts.mode,
        slot: kvmSlot,
        curtainActive: false,
        excludedFromCapture: false,
        needsVddDriver: false,
        nativeTopologyApplied: nativeOk,
        osDisplayCount: status.osDisplayCount,
      };
    }

    if (opts.mode === 'duplicate') {
      const otherActiveExtends = Array.from(this.slots.values()).filter(
        (s) => s.peerId !== opts.peerId && s.mode === 'extend'
      );
      const status = await this.getVddStatus();
      let nativeOk = false;
      // Do NOT disrupt other active Extend displays with Clone topology!
      if (otherActiveExtends.length === 0 && (status.driverInstalled || status.osDisplayCount >= 2)) {
        const r = await applyWindowsDisplayTopology('clone');
        nativeOk = r.ok;
        this.lastNativeTopology = 'clone';
        await new Promise((res) => setTimeout(res, 250));
      }
      const displays = await this.getOsDisplays();
      const primary = displays[0];
      const slot: VirtualDisplaySlot = {
        slotIndex,
        peerId: opts.peerId,
        peerName: opts.peerName,
        customName,
        label: `Duplicate · ${customName}`,
        mode: 'mirror',
        projectMode: 'duplicate',
        width: opts.width,
        height: opts.height,
        refreshRate: primary?.refreshRate || 60,
        x: 0,
        y: 0,
        position: opts.position || 'right',
        sourceId: primary?.sourceId || '',
        osDisplayId: primary?.electronId,
        osDeviceName: primary?.osDeviceName,
        backingType: 'os_monitor',
        isRealOsMonitor: true,
      };
      this.slots.set(opts.peerId, slot);
      void this.syncCursorHelpers();
      return {
        mode: 'duplicate',
        slot,
        curtainActive: false,
        excludedFromCapture: false,
        needsVddDriver: false,
        nativeTopologyApplied: nativeOk,
        osDisplayCount: displays.length,
      };
    }

    if (opts.mode === 'extend') {
      // Strictly collect OS displays ALREADY exclusively owned by OTHER peers!
      const usedDisplayIds = new Set(
        Array.from(this.slots.values())
          .filter(
            (s) =>
              s.peerId !== opts.peerId &&
              s.mode === 'extend' &&
              s.backingType === 'os_monitor' &&
              s.osDisplayId !== undefined
          )
          .map((s) => s.osDisplayId!)
      );

      // Guarantee enough REAL Windows OS virtual monitors via MttVDD Named Pipe (ZERO UAC, ZERO fake windows!)
      const preDisplays = await this.getOsDisplays(false);
      this.reconcileActiveSlotsWithOs(preDisplays);
      const refreshedUsedIds = new Set(
        Array.from(this.slots.values())
          .filter(
            (s) =>
              s.peerId !== opts.peerId &&
              s.mode === 'extend' &&
              s.backingType === 'os_monitor' &&
              s.osDisplayId !== undefined
          )
          .map((s) => s.osDisplayId!)
      );
      const neededSecondaryCount = Math.max(1, refreshedUsedIds.size + 1);
      let displays = await this.ensureSecondaryOsMonitors(neededSecondaryCount);
      this.reconcileActiveSlotsWithOs(displays);
      let secondaryDisplays = displays.filter((d) => !d.isPrimary);

      const usedAfterIds = new Set(
        Array.from(this.slots.values())
          .filter(
            (s) =>
              s.peerId !== opts.peerId &&
              s.mode === 'extend' &&
              s.backingType === 'os_monitor' &&
              s.osDisplayId !== undefined
          )
          .map((s) => s.osDisplayId!)
      );

      // Keep own previously assigned OS monitor if still available, else pick a strictly FREE secondary OS monitor!
      const refreshedExisting = this.slots.get(opts.peerId);
      const keepOwn =
        refreshedExisting?.backingType === 'os_monitor' && refreshedExisting.osDisplayId !== undefined
          ? secondaryDisplays.find((d) => d.electronId === refreshedExisting.osDisplayId && !usedAfterIds.has(d.electronId))
          : undefined;
      let freeOsDisplay = keepOwn || secondaryDisplays.find((d) => !usedAfterIds.has(d.electronId));

      if (freeOsDisplay) {
        // Match virtual monitor resolution & orientation to connected device cleanly (handles landscape, portrait, ultrawide, 720p..4K)
        const wantW = opts.width || 1920;
        const wantH = opts.height || 1080;
        const orientationMismatch = (wantH > wantW) !== (freeOsDisplay.height > freeOsDisplay.width);
        const significantSizeDiff =
          freeOsDisplay.width <= 1280 ||
          Math.abs(freeOsDisplay.width - Math.min(2560, wantW)) > 320 ||
          Math.abs(freeOsDisplay.height - Math.min(2560, wantH)) > 320;
        if (freeOsDisplay.osDeviceName && (orientationMismatch || significantSizeDiff)) {
          const modeRes = setWindowsDisplayResolution(
            freeOsDisplay.osDeviceName,
            wantW,
            wantH
          );
          if (modeRes.ok) {
            await new Promise((r) => setTimeout(r, 250));
            this.cachedWinNames = null;
            displays = await this.getOsDisplays(true);
            secondaryDisplays = displays.filter((d) => !d.isPrimary);
            freeOsDisplay =
              secondaryDisplays.find((d) => d.osDeviceName === freeOsDisplay!.osDeviceName) ||
              secondaryDisplays.find((d) => d.electronId === freeOsDisplay!.electronId) ||
              freeOsDisplay;
          }
        }

        if ((this.peerEpochs.get(opts.peerId) || 0) !== startEpoch) {
          return {
            mode: 'source_only',
            slot: null,
            curtainActive: false,
            excludedFromCapture: false,
            needsVddDriver: false,
            nativeTopologyApplied: false,
            osDisplayCount: displays.length,
          };
        }

        const primaryOs = displays.find((d) => d.isPrimary) || displays[0];
        const occupiedRects: Array<{ x: number; y: number; width: number; height: number }> = [
          { x: 0, y: 0, width: primaryOs?.width || 1920, height: primaryOs?.height || 1080 },
          ...Array.from(this.slots.values())
            .filter((s) => s.peerId !== opts.peerId && s.mode === 'extend' && s.backingType === 'os_monitor')
            .map((s) => ({ x: s.x, y: s.y, width: s.width, height: s.height })),
        ];
        const savedPos = this.prefs.positions[opts.peerId];
        const savedValid =
          savedPos &&
          !occupiedRects.some(
            (r) =>
              savedPos.x < r.x + r.width &&
              savedPos.x + freeOsDisplay!.width > r.x &&
              savedPos.y < r.y + r.height &&
              savedPos.y + freeOsDisplay!.height > r.y
          );
        const targetPos = savedValid
          ? savedPos!
          : this.computeDefaultNonOverlappingPos(
              freeOsDisplay.width,
              freeOsDisplay.height,
              opts.position || 'right',
              occupiedRects
            );
        if (!savedPos) {
          this.prefs.positions[opts.peerId] = { x: targetPos.x, y: targetPos.y };
          this.savePrefs();
        }

        const slot: VirtualDisplaySlot = {
          slotIndex,
          peerId: opts.peerId,
          peerName: opts.peerName,
          customName,
          label: `Monitor #${slotIndex} · ${customName} (${freeOsDisplay.width}×${freeOsDisplay.height})`,
          mode: 'extend',
          projectMode: 'extend',
          width: freeOsDisplay.width,
          height: freeOsDisplay.height,
          desiredWidth: opts.width || freeOsDisplay.width,
          desiredHeight: opts.height || freeOsDisplay.height,
          refreshRate: freeOsDisplay.refreshRate,
          x: targetPos.x,
          y: targetPos.y,
          position: opts.position || 'right',
          sourceId: freeOsDisplay.sourceId,
          osDisplayId: freeOsDisplay.electronId,
          osDeviceName: freeOsDisplay.osDeviceName,
          backingType: 'os_monitor',
          isRealOsMonitor: true,
        };
        this.slots.set(opts.peerId, slot);
        displays = await this.syncActiveSlotsToOs(true);
        void this.syncCursorHelpers(displays);
        const finalSlot = this.slots.get(opts.peerId) || slot;
        duoLogger.info(
          'project',
          `Allocated exclusive REAL Windows OS Monitor #${slotIndex} (${finalSlot.osDeviceName} ${finalSlot.width}×${finalSlot.height} @ (${finalSlot.x},${finalSlot.y})) -> ${customName}`
        );

        return {
          mode: 'extend',
          slot: finalSlot,
          curtainActive: false,
          excludedFromCapture: false,
          needsVddDriver: false,
          needsMoreOsMonitors: false,
          nativeTopologyApplied: true,
          osDisplayCount: displays.length,
        };
      }

      // No free real Windows OS monitor exists (MttVDD driver not installed on this PC yet).
      // NEVER pop up a fake BrowserWindow! Signal caller to offer 1-click signed MttVDD install.
      duoLogger.warn(
        'project',
        `Real Windows OS monitor unavailable for Display #${slotIndex} (${customName}) — MttVDD driver needed`
      );
      return {
        mode: 'extend',
        slot: null,
        curtainActive: false,
        excludedFromCapture: false,
        needsVddDriver: true,
        needsMoreOsMonitors: true,
        nativeTopologyApplied: false,
        osDisplayCount: displays.length,
      };
    }

    // === SECOND SCREEN ONLY (starts streaming safely FIRST, blanks Primary ONLY after user confirms!) ===
    this.disablePrimaryBlankCurtain();
    const otherActiveExtends = Array.from(this.slots.values()).filter(
      (s) => s.peerId !== opts.peerId && s.mode === 'extend'
    );
    if (otherActiveExtends.length === 0 && this.lastNativeTopology === 'external') {
      await applyWindowsDisplayTopology('internal');
      this.lastNativeTopology = 'internal';
      await new Promise((res) => setTimeout(res, 250));
    }
    const displays = await this.getOsDisplays();
    const primary = displays.find((d) => d.isPrimary) || displays[0];
    const slot: VirtualDisplaySlot = {
      slotIndex,
      peerId: opts.peerId,
      peerName: opts.peerName,
      customName,
      label: `Second Screen Only · ${customName}`,
      mode: 'mirror',
      projectMode: 'second_only',
      width: opts.width,
      height: opts.height,
      refreshRate: primary?.refreshRate || 60,
      x: 0,
      y: 0,
      position: opts.position || 'right',
      sourceId: primary?.sourceId || '',
      osDisplayId: primary?.electronId,
      osDeviceName: primary?.osDeviceName,
      backingType: 'os_monitor',
      isRealOsMonitor: true,
    };
    this.slots.set(opts.peerId, slot);
    return {
      mode: 'second_only',
      slot,
      curtainActive: false,
      excludedFromCapture: false,
      awaitingConfirm: true,
      needsVddDriver: false,
      nativeTopologyApplied: false,
      osDisplayCount: displays.length,
    };
  }

  public async confirmSecondOnlyBlank(opts: {
    peerId: string;
    peerName: string;
    onRestoreRequested: () => void;
  }): Promise<{ ok: boolean; curtainActive: boolean; nativeTopologyApplied: boolean; excludedFromCapture: boolean }> {
    const customName = this.getAlias(opts.peerId, opts.peerName);
    // CRITICAL: Prefer WDA_EXCLUDEFROMCAPTURE privacy curtain instead of SetDisplayConfig(SDC_TOPOLOGY_EXTERNAL).
    // Turning off the primary monitor natively with MttVDD installed kills the exact \\.\DISPLAY1 surface
    // that WindowsScreenSender is capturing and shifts the desktop to an unstreamed virtual display!
    const curtain = await this.enablePrimaryBlankCurtain(customName, opts.onRestoreRequested);
    if (curtain.active && curtain.excludedFromCapture) {
      duoLogger.info(
        'project',
        `Second Screen Only curtain active for ${customName} (primary kept alive for live capture, excludedFromCapture=true)`
      );
      return {
        ok: true,
        curtainActive: true,
        nativeTopologyApplied: false,
        excludedFromCapture: true,
      };
    }

    const status = await this.getVddStatus();
    if (status.driverInstalled || status.osDisplayCount >= 2) {
      const topoRes = await applyWindowsDisplayTopology('external');
      if (topoRes.ok) {
        this.lastNativeTopology = 'external';
        await new Promise((res) => setTimeout(res, 450));
        try {
          this.escapeShortcutRegistered = globalShortcut.register('Escape', () => {
            this.unregisterEscapeRestore();
            void applyWindowsDisplayTopology('extend').then(() => {
              this.lastNativeTopology = 'extend';
              opts.onRestoreRequested();
            });
          });
        } catch {
          // ignore
        }
        return { ok: true, curtainActive: false, nativeTopologyApplied: true, excludedFromCapture: false };
      }
    }

    return {
      ok: false,
      curtainActive: false,
      nativeTopologyApplied: false,
      excludedFromCapture: false,
    };
  }

  public async enablePrimaryBlankCurtain(
    peerName: string,
    onRestoreRequested: () => void
  ): Promise<{ active: boolean; excludedFromCapture: boolean }> {
    this.disablePrimaryBlankCurtain();
    const primary = screen.getPrimaryDisplay();
    const b = primary.bounds;
    const curtain = new BrowserWindow({
      x: b.x,
      y: b.y,
      width: b.width,
      height: b.height,
      frame: false,
      transparent: false,
      backgroundColor: '#000000',
      alwaysOnTop: true,
      skipTaskbar: true,
      resizable: false,
      movable: false,
      focusable: false,
      fullscreenable: false,
      hasShadow: false,
      show: false,
      webPreferences: { contextIsolation: true, nodeIntegration: false },
    });

    curtain.setIgnoreMouseEvents(true);
    curtain.setAlwaysOnTop(true, 'screen-saver');

    const safePeer = peerName.replace(/[<>&"']/g, '');
    const html = `<!doctype html><html><head><meta charset="utf-8"><style>
      html,body{margin:0;width:100%;height:100%;background:#000;color:#444;font-family:'Segoe UI',Inter,sans-serif;display:flex;align-items:flex-end;justify-content:center;overflow:hidden;user-select:none}
      .hint{margin-bottom:28px;padding:8px 16px;border-radius:999px;border:1px solid #1C1C1C;background:#080808;font-size:12px;color:#555}
      .hint b{color:#8A4524}
    </style></head><body><div class="hint">DUO · <b>Second Screen Only</b> (${safePeer}) · Press <b>Esc</b> or <b>Ctrl+Shift+P</b></div></body></html>`;

    await curtain.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`);
    const excluded = setWindowExcludeFromCapture(curtain.getNativeWindowHandle(), true);
    if (excluded) {
      curtain.showInactive();
      this.blankCurtainWin = curtain;
    } else {
      curtain.close();
      this.blankCurtainWin = null;
      return { active: false, excludedFromCapture: false };
    }

    curtain.on('closed', () => {
      if (this.blankCurtainWin === curtain) this.blankCurtainWin = null;
      this.unregisterEscapeRestore();
    });

    try {
      this.escapeShortcutRegistered = globalShortcut.register('Escape', () => {
        this.disablePrimaryBlankCurtain();
        onRestoreRequested();
      });
    } catch {
      this.escapeShortcutRegistered = false;
    }

    return { active: true, excludedFromCapture: excluded };
  }

  public disablePrimaryBlankCurtain(): void {
    this.unregisterEscapeRestore();
    if (this.blankCurtainWin && !this.blankCurtainWin.isDestroyed()) {
      try {
        this.blankCurtainWin.close();
      } catch {
        // ignore
      }
    }
    this.blankCurtainWin = null;
  }

  private unregisterEscapeRestore(): void {
    if (this.escapeShortcutRegistered) {
      try {
        globalShortcut.unregister('Escape');
      } catch {
        // ignore
      }
      this.escapeShortcutRegistered = false;
    }
  }

  /**
   * Releases ONLY the disconnected peer's OS monitor slot.
   * NEVER touches, resets, or renumbers any other connected peer's display!
   */
  public removePeer(peerId: string): boolean {
    this.peerEpochs.set(peerId, (this.peerEpochs.get(peerId) || 0) + 1);
    const existed = this.slots.has(peerId);
    this.slots.delete(peerId);
    if (existed) {
      void this.syncCursorHelpers();
      duoLogger.info('project', `Released independent OS monitor slot for disconnected peer ${peerId} (remaining slots: ${this.slots.size})`);
    }
    return existed;
  }

  public closeAll(): void {
    this.clearCursorHelpers();
    this.clearIdentifyOverlays();
    this.disablePrimaryBlankCurtain();
    if (this.lastNativeTopology === 'external') {
      void applyWindowsDisplayTopology('internal');
    }
    this.slots.clear();
  }

  private nextFreeSlotIndex(): number {
    const used = new Set(Array.from(this.slots.values()).map((s) => s.slotIndex));
    let n = 2;
    while (used.has(n)) n++;
    return n;
  }
}
