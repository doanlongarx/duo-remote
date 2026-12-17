import { execFile } from 'child_process';
import { BrowserWindow, desktopCapturer, globalShortcut, screen, shell } from 'electron';
import fs from 'fs';
import os from 'os';
import path from 'path';
import { duoLogger } from './duoLogger';
import { applyWindowsDisplayTopology, applyWindowsOsDisplayPositions, setWindowExcludeFromCapture } from './win32Input';

export type ProjectMode = 'source_only' | 'duplicate' | 'extend' | 'second_only';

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
  backingType: 'os_monitor' | 'virtual_workspace' | 'presentation';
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
  backingType: 'os_monitor' | 'virtual_workspace';
  isRealOsMonitor: boolean;
}

interface PersistedDisplayPrefs {
  aliases: Record<string, string>;
  positions: Record<string, { x: number; y: number }>;
}

/**
 * True Multi-Display Extend Manager (N Independent Displays — Windows Settings Style!):
 * - Display #1 = Host Primary Display anchored at (0, 0).
 * - Display #2, #3, #4, ..., #N = Strictly independent workspaces keyed by unique deviceId.
 * - NEVER assigns two extended clients to the same OS Display!
 *   - Uses exclusive real OS monitors (MttVDD / physical displays) whenever available.
 *   - Automatically allocates a dedicated independent Virtual Workspace window (with its own
 *     unique capture sourceId, H.264 encoder & input pipeline) if N exceeds active OS monitors.
 * - Supports persistent Custom Aliases (by deviceId), Drag & Drop virtual coordinate matrix
 *   with Win32 ChangeDisplaySettingsExW OS repositioning, and 3-second Identify overlays!
 */
export class ExtendedDisplayManager {
  private slots = new Map<string, VirtualDisplaySlot>();
  private workspaceWindows = new Map<string, BrowserWindow>();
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
      slot.label =
        slot.backingType === 'os_monitor'
          ? `Monitor #${slot.slotIndex} · ${slot.customName} (${slot.width}×${slot.height})`
          : `Workspace #${slot.slotIndex} · ${slot.customName} (${slot.width}×${slot.height})`;
      const wsWin = this.workspaceWindows.get(deviceId);
      if (wsWin && !wsWin.isDestroyed()) {
        wsWin.setTitle(`DUO Display #${slot.slotIndex} — ${slot.customName}`);
        void wsWin.webContents.executeJavaScript(
          `window.__duoUpdateWorkspace && window.__duoUpdateWorkspace(${JSON.stringify({
            displayIndex: slot.slotIndex,
            customName: slot.customName,
            width: slot.width,
            height: slot.height,
          })})`
        ).catch(() => {});
      }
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

  public async getOsDisplays(awaitWinNames = false): Promise<OsDisplayInfo[]> {
    const displays = screen.getAllDisplays();
    const primary = screen.getPrimaryDisplay();
    const winNamesPromise = this.queryWindowsDisplayDeviceNames(false);
    const [sources, winNames] = await Promise.all([
      desktopCapturer
        .getSources({ types: ['screen'], thumbnailSize: { width: 1, height: 1 } })
        .catch(() => [] as Electron.DesktopCapturerSource[]),
      awaitWinNames ? winNamesPromise : Promise.resolve(this.cachedWinNames?.data || []),
    ]);

    const sorted = [...displays].sort((a, b) => {
      if (a.id === primary.id) return -1;
      if (b.id === primary.id) return 1;
      return a.bounds.x - b.bounds.x || a.bounds.y - b.bounds.y;
    });

    const usedWinNames = new Set<string>();
    return sorted.map((d, idx) => {
      const matchedSrc =
        sources.find((s) => String(s.display_id) === String(d.id)) ||
        sources[idx] ||
        sources[0];
      const sf = d.scaleFactor || 1;
      const physX = Math.round(d.bounds.x * sf);
      const physY = Math.round(d.bounds.y * sf);
      const physW = Math.round(d.bounds.width * sf);
      const physH = Math.round(d.bounds.height * sf);

      // Match Win32 \\.\DISPLAY name by primary flag or closest bounds
      let winDev = winNames.find(
        (w) =>
          !usedWinNames.has(w.deviceName) &&
          ((d.id === primary.id && w.primary) ||
            (Math.abs(w.x - d.bounds.x) <= 4 && Math.abs(w.y - d.bounds.y) <= 4) ||
            (Math.abs(w.x - physX) <= 8 && Math.abs(w.y - physY) <= 8))
      );
      if (!winDev) {
        winDev = winNames.find((w) => !usedWinNames.has(w.deviceName) && w.primary === (d.id === primary.id));
      }
      if (winDev) usedWinNames.add(winDev.deviceName);

      return {
        id: String(d.id),
        electronId: d.id,
        index: idx + 1,
        label: d.label || (d.id === primary.id ? `Monitor #1 (Primary)` : `Monitor #${idx + 1} (Extended)`),
        osDeviceName: winDev?.deviceName || `\\\\.\\DISPLAY${idx + 1}`,
        isPrimary: d.id === primary.id,
        x: physX,
        y: physY,
        width: physW,
        height: physH,
        refreshRate: Math.round(d.displayFrequency || 60),
        scaleFactor: sf,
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

    let nextRightEdge = primaryW;
    const sortedPeers = [...connectedPeers].sort((a, b) => a.displaySlot - b.displaySlot);

    for (const p of sortedPeers) {
      const slot = this.slots.get(p.peerId);
      const osMon = slot?.osDisplayId !== undefined ? osDisplays.find((d) => d.electronId === slot.osDisplayId) : undefined;
      const w = osMon?.width || slot?.width || p.screenWidth || 1920;
      const h = osMon?.height || slot?.height || p.screenHeight || 1080;
      const savedPos = this.prefs.positions[p.peerId];

      let x: number;
      let y: number;
      if (osMon && !osMon.isPrimary) {
        x = savedPos ? savedPos.x : osMon.x;
        y = savedPos ? savedPos.y : osMon.y;
      } else if (savedPos) {
        x = savedPos.x;
        y = savedPos.y;
      } else if (slot) {
        x = slot.x;
        y = slot.y;
      } else {
        x = nextRightEdge;
        y = 0;
      }
      nextRightEdge = Math.max(nextRightEdge, x + w);

      const displayIndex = slot?.slotIndex || p.displaySlot || nodes.length + 1;
      nodes.push({
        deviceId: p.peerId,
        customName: this.getAlias(p.peerId, p.deviceName),
        deviceName: p.deviceName,
        displayIndex,
        width: w,
        height: h,
        refreshRate: osMon?.refreshRate || slot?.refreshRate || 60,
        x,
        y,
        platform: p.os,
        isPrimary: false,
        connected: true,
        mode: slot?.projectMode || p.projectMode || 'source_only',
        backingType: slot?.backingType || (osMon ? 'os_monitor' : 'virtual_workspace'),
        osDisplayId: osMon?.electronId ?? slot?.osDisplayId,
        osDeviceName: osMon?.osDeviceName ?? slot?.osDeviceName,
        sourceId: osMon?.sourceId ?? slot?.sourceId,
      });
    }

    return nodes;
  }

  /**
   * Commits user-arranged (x, y) display coordinates from the Drag & Drop Arrangement UI:
   * 1) Persists saved positions by deviceId
   * 2) Updates internal Virtual Coordinate Matrix for every active slot
   * 3) Calls Win32 ChangeDisplaySettingsExW to physically move real Windows OS monitors!
   */
  public async applyDisplayLayout(
    layoutNodes: Array<{ deviceId: string; x: number; y: number; isPrimary?: boolean }>
  ): Promise<{ ok: boolean; osAppliedCount: number; error?: string }> {
    const primaryNode = layoutNodes.find((n) => n.isPrimary || n.deviceId === 'windows-host');
    const shiftX = primaryNode ? Math.round(primaryNode.x) : 0;
    const shiftY = primaryNode ? Math.round(primaryNode.y) : 0;

    const osDisplays = await this.getOsDisplays(true);
    const primaryOs = osDisplays.find((d) => d.isPrimary) || osDisplays[0];
    const winPositions: Array<{ deviceName: string; x: number; y: number; isPrimary?: boolean }> = [];

    if (primaryOs?.osDeviceName) {
      winPositions.push({ deviceName: primaryOs.osDeviceName, x: 0, y: 0, isPrimary: true });
    }

    const usedWinDevs = new Set<string>(primaryOs?.osDeviceName ? [primaryOs.osDeviceName] : []);

    for (const item of layoutNodes) {
      if (item.deviceId === 'windows-host' || item.isPrimary) continue;
      const nx = Math.round(item.x - shiftX);
      const ny = Math.round(item.y - shiftY);
      this.prefs.positions[item.deviceId] = { x: nx, y: ny };

      const slot = this.slots.get(item.deviceId);
      if (slot) {
        slot.x = nx;
        slot.y = ny;
        // Infer cardinal position label cleanly
        if (nx < 0) slot.position = 'left';
        else if (ny < 0) slot.position = 'top';
        else if (ny >= (primaryOs?.height || 1080)) slot.position = 'bottom';
        else slot.position = 'right';

        const osMon = slot.osDisplayId !== undefined ? osDisplays.find((d) => d.electronId === slot.osDisplayId) : undefined;
        if (osMon?.osDeviceName && !usedWinDevs.has(osMon.osDeviceName)) {
          usedWinDevs.add(osMon.osDeviceName);
          // Scale coordinates cleanly back to physical Windows coordinates
          winPositions.push({ deviceName: osMon.osDeviceName, x: nx, y: ny, isPrimary: false });
        }
      }
    }
    this.savePrefs();

    let osAppliedCount = 0;
    let errMsg: string | undefined;
    if (winPositions.length >= 2) {
      const res = applyWindowsOsDisplayPositions(winPositions);
      osAppliedCount = res.appliedCount;
      if (!res.ok) errMsg = res.error;
    }

    duoLogger.info('project', `Applied multi-display arrangement (${layoutNodes.length} displays, Win32 moved=${osAppliedCount})`);
    return { ok: true, osAppliedCount, error: errMsg };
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

    // Also flash identify badge inside every dedicated virtual_workspace window!
    for (const [peerId, wsWin] of this.workspaceWindows.entries()) {
      if (wsWin.isDestroyed()) continue;
      const n = nodes.find((x) => x.deviceId === peerId);
      if (!n) continue;
      void wsWin.webContents
        .executeJavaScript(
          `window.__duoShowIdentify && window.__duoShowIdentify(${JSON.stringify({
            displayIndex: n.displayIndex,
            customName: n.customName,
            width: n.width,
            height: n.height,
            refreshRate: n.refreshRate,
            durationMs,
          })})`
        )
        .catch(() => {});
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
   * Creates a strictly independent, dedicated virtual workspace BrowserWindow for Display #3, #4, ..., #N
   * whenever the number of connected extended devices exceeds the currently active Windows OS monitors.
   * This guarantees Display #3 NEVER mirrors Display #2!
   */
  private async createDedicatedWorkspaceWindow(opts: {
    peerId: string;
    slotIndex: number;
    customName: string;
    width: number;
    height: number;
  }): Promise<{ win: BrowserWindow; sourceId: string }> {
    this.closeWorkspaceWindow(opts.peerId);
    const winW = Math.max(960, Math.min(1920, Math.round(opts.width)));
    const winH = Math.max(540, Math.min(1200, Math.round(opts.height)));
    const primary = screen.getPrimaryDisplay();

    const winTag = opts.peerId.slice(-6);
    // Place window gently tucked near the edge so desktopCapturer captures it at 60fps cleanly
    const win = new BrowserWindow({
      x: primary.bounds.x + Math.max(20, primary.bounds.width - 140),
      y: primary.bounds.y + 40 + (opts.slotIndex - 2) * 32,
      width: winW,
      height: winH,
      title: `DUO Display #${opts.slotIndex} — ${opts.customName} [${winTag}]`,
      backgroundColor: '#F6F4F0',
      show: true,
      focusable: true,
      skipTaskbar: false,
      webPreferences: { contextIsolation: true, nodeIntegration: false, backgroundThrottling: false },
    });
    win.setMenuBarVisibility(false);

    const safeName = opts.customName.replace(/[<>&"']/g, '');
    const html = `<!doctype html><html><head><meta charset="utf-8"><title>DUO Display #${opts.slotIndex} — ${safeName} [${winTag}]</title><style>
      :root{--canvas:#F6F4F0;--ink:#0B0B0B;--muted:#6D6A64;--accent:#D95D24;--line:#E4E0D8}
      *{box-sizing:border-box}html,body{margin:0;width:100%;height:100%;background:var(--canvas);color:var(--ink);font-family:'Segoe UI',Inter,sans-serif;display:flex;flex-direction:column;overflow:hidden}
      header{height:52px;padding:0 20px;background:#fff;border-bottom:1px solid var(--line);display:flex;align-items:center;justify-content:space-between}
      .badge{display:inline-flex;align-items:center;gap:10px;font-weight:700;font-size:14px}
      .num{width:30px;height:30px;border-radius:50%;background:var(--accent);color:#fff;display:inline-flex;align-items:center;justify-content:center;font-weight:800;font-size:14px}
      .meta{font-family:Consolas,monospace;font-size:12px;color:var(--muted)}
      main{flex:1;display:grid;grid-template-columns:1.1fr 1fr;gap:18px;padding:20px;min-height:0}
      .card{background:#fff;border:1px solid var(--line);border-radius:20px;padding:18px;display:flex;flex-direction:column;gap:10px;min-height:0}
      .kicker{font-size:11px;font-weight:700;letter-spacing:.1em;color:var(--accent);text-transform:uppercase}
      textarea{flex:1;width:100%;border:1px solid var(--line);border-radius:14px;padding:14px;font-family:'Segoe UI',sans-serif;font-size:15px;resize:none;outline:none;background:var(--canvas)}
      .urlbar{display:flex;gap:8px}
      input{flex:1;height:36px;border-radius:99px;border:1px solid var(--line);padding:0 14px;font-size:13px;outline:none}
      button{height:36px;padding:0 16px;border-radius:99px;border:none;background:var(--ink);color:#fff;font-weight:600;cursor:pointer}
      .board{flex:1;border:1px dashed var(--line);border-radius:14px;background:var(--canvas);position:relative;overflow:hidden}
      canvas{width:100%;height:100%;display:block;cursor:crosshair}
      #identify{position:fixed;inset:0;background:rgba(11,11,11,0.86);display:none;align-items:center;justify-content:center;z-index:999}
      #identify .id-box{background:#0B0B0B;border:3px solid #D95D24;border-radius:30px;padding:34px 56px;text-align:center;color:#fff}
      #identify .id-num{font-size:112px;font-weight:800;color:#D95D24;line-height:0.95}
      #identify .id-name{font-size:26px;font-weight:700;margin-top:8px}
      #identify .id-sub{font-size:14px;color:#B8B4AC;font-family:Consolas,monospace;margin-top:6px}
    </style></head><body>
      <header>
        <div class="badge"><span class="num" id="hdrNum">${opts.slotIndex}</span><span id="hdrName">DUO Display #${opts.slotIndex} · ${safeName}</span></div>
        <div class="meta" id="hdrMeta">INDEPENDENT WORKSPACE #${opts.slotIndex} · ${winW}×${winH} · 60Hz</div>
      </header>
      <main>
        <div class="card">
          <div class="kicker">◀ Không gian làm việc độc lập #${opts.slotIndex} ▶</div>
          <div style="font-size:13px;color:var(--muted)">Màn hình này chạy hoàn toàn tách biệt khỏi Display #1 & #2 (luồng video & nhập liệu riêng). Để kéo ứng dụng Windows bất kỳ sang màn hình này, tăng số màn hình MttVDD trong bảng Project.</div>
          <textarea placeholder="Gõ ghi chú độc lập trên Display #${opts.slotIndex} (${safeName})..."></textarea>
        </div>
        <div class="card">
          <div class="kicker">◀ Bảng vẽ & kiểm tra cảm ứng / chuột độc lập #${opts.slotIndex} ▶</div>
          <div class="board"><canvas id="pad"></canvas></div>
          <div style="display:flex;justify-content:space-between;align-items:center">
            <span class="meta" id="coord">Cursor: ready</span>
            <button onclick="clearPad()">Xóa bảng</button>
          </div>
        </div>
      </main>
      <div id="identify"><div class="id-box"><div class="id-num" id="idNum">${opts.slotIndex}</div><div class="id-name" id="idName">${safeName}</div><div class="id-sub" id="idSub">${winW} × ${winH} · 60 Hz</div></div></div>
      <script>
        const cvs = document.getElementById('pad');
        const ctx = cvs.getContext('2d');
        function resize(){ const r=cvs.getBoundingClientRect(); cvs.width=r.width||600; cvs.height=r.height||400; }
        resize(); window.addEventListener('resize', resize);
        let drawing = false;
        cvs.addEventListener('pointerdown', e => { drawing=true; ctx.beginPath(); ctx.moveTo(e.offsetX, e.offsetY); document.getElementById('coord').textContent='Down: '+Math.round(e.offsetX)+','+Math.round(e.offsetY); });
        cvs.addEventListener('pointermove', e => { document.getElementById('coord').textContent='Cursor: '+Math.round(e.offsetX)+','+Math.round(e.offsetY); if(!drawing) return; ctx.strokeStyle='#D95D24'; ctx.lineWidth=3; ctx.lineCap='round'; ctx.lineTo(e.offsetX, e.offsetY); ctx.stroke(); });
        window.addEventListener('pointerup', () => { drawing=false; });
        window.clearPad = () => ctx.clearRect(0,0,cvs.width,cvs.height);
        window.__duoUpdateWorkspace = (info) => {
          document.getElementById('hdrNum').textContent = String(info.displayIndex);
          document.getElementById('hdrName').textContent = 'DUO Display #' + info.displayIndex + ' · ' + info.customName;
          document.getElementById('hdrMeta').textContent = 'INDEPENDENT WORKSPACE #' + info.displayIndex + ' · ' + info.width + '×' + info.height + ' · 60Hz';
        };
        let idTimer = null;
        window.__duoShowIdentify = (info) => {
          document.getElementById('idNum').textContent = String(info.displayIndex);
          document.getElementById('idName').textContent = info.customName;
          document.getElementById('idSub').textContent = info.width + ' × ' + info.height + ' · ' + (info.refreshRate || 60) + ' Hz';
          const el = document.getElementById('identify');
          el.style.display = 'flex';
          if (idTimer) clearTimeout(idTimer);
          idTimer = setTimeout(() => { el.style.display = 'none'; }, info.durationMs || 3000);
        };
      </script>
    </body></html>`;

    await win.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`);
    win.on('closed', () => {
      if (this.workspaceWindows.get(opts.peerId) === win) {
        this.workspaceWindows.delete(opts.peerId);
      }
    });
    this.workspaceWindows.set(opts.peerId, win);

    // Match the exact window capture sourceId from Electron desktopCapturer using unique HWND / peerId tag!
    const mediaId = win.getMediaSourceId();
    let resolvedSourceId = mediaId;
    try {
      const winSources = await desktopCapturer.getSources({
        types: ['window'],
        thumbnailSize: { width: 1, height: 1 },
      });
      const exact = winSources.find(
        (s) => s.id === mediaId || s.name.includes(`[${winTag}]`)
      );
      if (exact) resolvedSourceId = exact.id;
    } catch {
      // keep mediaId
    }

    return { win, sourceId: resolvedSourceId };
  }

  private closeWorkspaceWindow(peerId: string): void {
    const win = this.workspaceWindows.get(peerId);
    if (win && !win.isDestroyed()) {
      try {
        win.close();
      } catch {
        // ignore
      }
    }
    this.workspaceWindows.delete(peerId);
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
        const status = await this.getVddStatus();
        resolve({ ok: status.driverInstalled || status.osDisplayCount >= 2, status });
      });
    });
  }

  public async setVddMonitorCount(count: number): Promise<{ ok: boolean; status?: VddStatusSnapshot }> {
    const scriptPath = this.resolveVddScriptPath();
    if (!scriptPath) return { ok: false };
    const safeCount = Math.max(1, Math.min(8, count));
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
        resolve({ ok: true, status: await this.getVddStatus() });
      });
    });
  }

  public openWindowsDisplaySettings(): void {
    void shell.openExternal('ms-settings:display');
  }

  /**
   * Resolves the EXACT target rectangle (in physical pixels) for a connected peer
   * so touches/clicks from Display #2, #3, #4 land accurately inside THAT peer's own display!
   */
  public getTargetRectForPeer(peerId: string): { x: number; y: number; width: number; height: number } | undefined {
    const slot = this.slots.get(peerId);
    if (!slot || slot.mode !== 'extend') return undefined;

    // If backed by an independent workspace BrowserWindow, return that window's exact physical screen rect!
    if (slot.backingType === 'virtual_workspace') {
      const wsWin = this.workspaceWindows.get(peerId);
      if (wsWin && !wsWin.isDestroyed()) {
        const b = wsWin.getContentBounds();
        const disp = screen.getDisplayMatching(b);
        const sf = disp?.scaleFactor || 1;
        return {
          x: Math.round(b.x * sf),
          y: Math.round(b.y * sf),
          width: Math.max(1, Math.round(b.width * sf)),
          height: Math.max(1, Math.round(b.height * sf)),
        };
      }
      return undefined;
    }

    const allDisplays = screen.getAllDisplays();
    const targetDisplay =
      slot.osDisplayId !== undefined ? allDisplays.find((d) => d.id === slot.osDisplayId) : undefined;

    if (targetDisplay) {
      const sf = targetDisplay.scaleFactor || 1;
      return {
        x: Math.round(targetDisplay.bounds.x * sf),
        y: Math.round(targetDisplay.bounds.y * sf),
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

    if (opts.mode === 'source_only') {
      this.closeWorkspaceWindow(opts.peerId);
      this.slots.delete(opts.peerId);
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
      return {
        mode: 'source_only',
        slot: null,
        curtainActive: false,
        excludedFromCapture: false,
        needsVddDriver: false,
        nativeTopologyApplied: nativeOk,
        osDisplayCount: status.osDisplayCount,
      };
    }

    if (opts.mode === 'duplicate') {
      this.closeWorkspaceWindow(opts.peerId);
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
      if (this.lastNativeTopology !== 'extend') {
        const topoRes = await applyWindowsDisplayTopology('extend');
        if (topoRes.ok) {
          this.lastNativeTopology = 'extend';
          await new Promise((res) => setTimeout(res, 450));
        }
      }

      const displays = await this.getOsDisplays();
      const primary = displays.find((d) => d.isPrimary) || displays[0];
      const secondaryDisplays = displays.filter((d) => !d.isPrimary);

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

      // Keep own previously assigned OS monitor if still available, else pick a strictly FREE secondary OS monitor!
      const keepOwn =
        existing?.backingType === 'os_monitor' && existing.osDisplayId !== undefined
          ? secondaryDisplays.find((d) => d.electronId === existing.osDisplayId && !usedDisplayIds.has(d.electronId))
          : undefined;
      const freeOsDisplay = keepOwn || secondaryDisplays.find((d) => !usedDisplayIds.has(d.electronId));

      if (freeOsDisplay) {
        this.closeWorkspaceWindow(opts.peerId);
        const savedPos = this.prefs.positions[opts.peerId];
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
          refreshRate: freeOsDisplay.refreshRate,
          x: savedPos ? savedPos.x : freeOsDisplay.x,
          y: savedPos ? savedPos.y : freeOsDisplay.y,
          position: opts.position || 'right',
          sourceId: freeOsDisplay.sourceId,
          osDisplayId: freeOsDisplay.electronId,
          osDeviceName: freeOsDisplay.osDeviceName,
          backingType: 'os_monitor',
          isRealOsMonitor: true,
        };
        this.slots.set(opts.peerId, slot);
        duoLogger.info(
          'project',
          `Allocated exclusive OS Monitor #${slotIndex} (${freeOsDisplay.osDeviceName} ${freeOsDisplay.width}×${freeOsDisplay.height}) -> ${customName}`
        );

        return {
          mode: 'extend',
          slot,
          curtainActive: false,
          excludedFromCapture: false,
          needsVddDriver: false,
          needsMoreOsMonitors: false,
          nativeTopologyApplied: true,
          osDisplayCount: displays.length,
        };
      }

      // NO free OS secondary monitor left (either VDD not installed yet, OR Display #2 already owns the only MttVDD monitor!).
      // CRITICAL FIX: NEVER mirror Display #2! Instead, allocate a strictly independent Virtual Workspace #N!
      const rightMost = Math.max(
        primary?.width || 1920,
        ...Array.from(this.slots.values())
          .filter((s) => s.peerId !== opts.peerId)
          .map((s) => s.x + s.width)
      );
      const savedPos = this.prefs.positions[opts.peerId];
      const targetW = Math.max(960, Math.min(1920, opts.width || 1280));
      const targetH = Math.max(540, Math.min(1200, opts.height || 720));
      const { sourceId } = await this.createDedicatedWorkspaceWindow({
        peerId: opts.peerId,
        slotIndex,
        customName,
        width: targetW,
        height: targetH,
      });

      if ((this.peerEpochs.get(opts.peerId) || 0) !== startEpoch) {
        this.closeWorkspaceWindow(opts.peerId);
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

      const slot: VirtualDisplaySlot = {
        slotIndex,
        peerId: opts.peerId,
        peerName: opts.peerName,
        customName,
        label: `Workspace #${slotIndex} · ${customName} (${targetW}×${targetH})`,
        mode: 'extend',
        projectMode: 'extend',
        width: targetW,
        height: targetH,
        refreshRate: 60,
        x: savedPos ? savedPos.x : rightMost,
        y: savedPos ? savedPos.y : 0,
        position: opts.position || 'right',
        sourceId,
        osDisplayId: undefined,
        osDeviceName: undefined,
        backingType: 'virtual_workspace',
        isRealOsMonitor: false,
      };
      this.slots.set(opts.peerId, slot);
      duoLogger.info(
        'project',
        `Allocated independent Virtual Workspace #${slotIndex} (${sourceId}) -> ${customName} (OS secondary monitors in use: ${usedDisplayIds.size}/${secondaryDisplays.length})`
      );

      return {
        mode: 'extend',
        slot,
        curtainActive: false,
        excludedFromCapture: false,
        needsVddDriver: secondaryDisplays.length === 0,
        needsMoreOsMonitors: true,
        nativeTopologyApplied: false,
        osDisplayCount: displays.length,
      };
    }

    // === SECOND SCREEN ONLY ===
    this.closeWorkspaceWindow(opts.peerId);
    const status = await this.getVddStatus();
    if (status.driverInstalled || status.osDisplayCount >= 2) {
      const topoRes = await applyWindowsDisplayTopology('external');
      if (topoRes.ok) {
        this.lastNativeTopology = 'external';
        await new Promise((res) => setTimeout(res, 450));
        const displays = await this.getOsDisplays();
        const activeExt = displays[0];
        const slot: VirtualDisplaySlot = {
          slotIndex,
          peerId: opts.peerId,
          peerName: opts.peerName,
          customName,
          label: `Second Screen Only · ${customName}`,
          mode: 'mirror',
          projectMode: 'second_only',
          width: activeExt?.width || opts.width,
          height: activeExt?.height || opts.height,
          refreshRate: activeExt?.refreshRate || 60,
          x: 0,
          y: 0,
          position: opts.position || 'right',
          sourceId: activeExt?.sourceId || '',
          osDisplayId: activeExt?.electronId,
          osDeviceName: activeExt?.osDeviceName,
          backingType: 'os_monitor',
          isRealOsMonitor: true,
        };
        this.slots.set(opts.peerId, slot);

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

        return {
          mode: 'second_only',
          slot,
          curtainActive: false,
          excludedFromCapture: false,
          needsVddDriver: false,
          nativeTopologyApplied: true,
          osDisplayCount: displays.length,
        };
      }
    }

    const displays = await this.getOsDisplays();
    const primary = displays[0];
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
    const curtain = await this.enablePrimaryBlankCurtain(customName, opts.onRestoreRequested);
    return {
      mode: 'second_only',
      slot,
      curtainActive: curtain.active,
      excludedFromCapture: curtain.excludedFromCapture,
      needsVddDriver: false,
      nativeTopologyApplied: false,
      osDisplayCount: displays.length,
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
   * Releases ONLY the disconnected peer's slot & workspace window.
   * NEVER touches, resets, or renumbers any other connected peer's display!
   */
  public removePeer(peerId: string): boolean {
    this.peerEpochs.set(peerId, (this.peerEpochs.get(peerId) || 0) + 1);
    const existed = this.slots.has(peerId) || this.workspaceWindows.has(peerId);
    this.closeWorkspaceWindow(peerId);
    this.slots.delete(peerId);
    if (existed) {
      duoLogger.info('project', `Released independent display resources for disconnected peer ${peerId} (remaining slots: ${this.slots.size})`);
    }
    return existed;
  }

  public closeAll(): void {
    this.clearIdentifyOverlays();
    this.disablePrimaryBlankCurtain();
    for (const peerId of Array.from(this.workspaceWindows.keys())) {
      this.closeWorkspaceWindow(peerId);
    }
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
