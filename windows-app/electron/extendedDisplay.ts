import { execFile } from 'child_process';
import { BrowserWindow, desktopCapturer, globalShortcut, screen, shell } from 'electron';
import fs from 'fs';
import path from 'path';
import { applyWindowsDisplayTopology, setWindowExcludeFromCapture } from './win32Input';

export type ProjectMode = 'source_only' | 'duplicate' | 'extend' | 'second_only';

export interface OsDisplayInfo {
  id: string;
  electronId: number;
  index: number; // 1 = Monitor #1, 2 = Monitor #2, ...
  label: string;
  isPrimary: boolean;
  x: number;
  y: number;
  width: number;
  height: number;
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

export interface VirtualDisplaySlot {
  slotIndex: number; // 2 = Monitor #2, 3 = Monitor #3, ...
  peerId: string;
  peerName: string;
  label: string;
  mode: 'mirror' | 'extend';
  projectMode: ProjectMode;
  width: number;
  height: number;
  position: 'right' | 'left' | 'top' | 'bottom';
  sourceId: string;
  osDisplayId?: number;
  isRealOsMonitor: boolean;
}

/**
 * Real Windows OS Multi-Display & Native Win+P Project Manager (identical to spacedesk!):
 * - Uses bundled signed Windows Indirect Display Driver (MttVDD) so Monitor #2, #3, #N appear
 *   as genuine Windows OS monitors in Windows Display Settings.
 * - Mouse cursor glides natively across monitor edges & windows drag seamlessly across screens!
 * - Calls Win32 SetDisplayConfig (SDC_TOPOLOGY_INTERNAL / CLONE / EXTEND / EXTERNAL) for real Win+P!
 */
export class ExtendedDisplayManager {
  private slots = new Map<string, VirtualDisplaySlot>();
  private blankCurtainWin: BrowserWindow | null = null;
  private escapeShortcutRegistered = false;
  private lastNativeTopology: 'internal' | 'clone' | 'extend' | 'external' = 'internal';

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

  public async getOsDisplays(): Promise<OsDisplayInfo[]> {
    const displays = screen.getAllDisplays();
    const primary = screen.getPrimaryDisplay();
    let sources: Electron.DesktopCapturerSource[] = [];
    try {
      sources = await desktopCapturer.getSources({ types: ['screen'] });
    } catch {
      sources = [];
    }

    // Sort so Primary Monitor is always #1, followed by Extended Monitors #2, #3, ... left-to-right
    const sorted = [...displays].sort((a, b) => {
      if (a.id === primary.id) return -1;
      if (b.id === primary.id) return 1;
      return a.bounds.x - b.bounds.x || a.bounds.y - b.bounds.y;
    });

    return sorted.map((d, idx) => {
      const matched =
        sources.find((s) => String(s.display_id) === String(d.id)) ||
        sources[idx] ||
        sources[0];
      const sf = d.scaleFactor || 1;
      return {
        id: String(d.id),
        electronId: d.id,
        index: idx + 1,
        label: d.label || (d.id === primary.id ? `Monitor #1 (Primary)` : `Monitor #${idx + 1} (Extended)`),
        isPrimary: d.id === primary.id,
        x: Math.round(d.bounds.x * sf),
        y: Math.round(d.bounds.y * sf),
        width: Math.round(d.bounds.width * sf),
        height: Math.round(d.bounds.height * sf),
        scaleFactor: sf,
        sourceId: matched?.id || '',
      };
    });
  }

  public async getVddStatus(): Promise<VddStatusSnapshot> {
    const osDisplays = await this.getOsDisplays();
    const scriptPath = this.resolveVddScriptPath();

    const pnpCheck = await new Promise<{ installed: boolean; active: boolean; name: string }>((resolve) => {
      const psCmd =
        "$d = Get-PnpDevice -Class Display -ErrorAction SilentlyContinue | Where-Object { $_.InstanceId -like '*MTTVDD*' -or $_.FriendlyName -like '*Virtual Display Driver*' -or $_.FriendlyName -like '*IddSampleDriver*' } | Select-Object -First 1; if ($d) { Write-Output \"$($d.Status)|$($d.FriendlyName)\" } else { Write-Output 'NONE' }";
      execFile(
        'powershell.exe',
        ['-NoProfile', '-Command', psCmd],
        { timeout: 4500, windowsHide: true },
        (err, stdout) => {
          if (err) {
            resolve({ installed: false, active: false, name: '' });
            return;
          }
          const line = (stdout || '').trim();
          if (!line || line === 'NONE') {
            resolve({ installed: false, active: false, name: '' });
            return;
          }
          const [status, name] = line.split('|');
          resolve({
            installed: true,
            active: (status || '').toUpperCase() === 'OK',
            name: name || 'Virtual Display Driver',
          });
        }
      );
    });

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
   * 1-Click Elevated Install of the bundled signed Windows Indirect Display Driver (MttVDD).
   * Prompts standard Windows UAC once, creates real OS Monitor #2/#3 in ~5 seconds (NO reboot!).
   */
  public async installVddDriver(monitorCount = 2): Promise<{ ok: boolean; error?: string; status?: VddStatusSnapshot }> {
    const scriptPath = this.resolveVddScriptPath();
    if (!scriptPath) {
      return { ok: false, error: 'Bundled Virtual Display Driver script not found.' };
    }
    const count = Math.max(1, Math.min(4, monitorCount));
    const escapedScript = scriptPath.replace(/'/g, "''");
    const cmd = `Start-Process powershell.exe -Verb RunAs -Wait -ArgumentList '-NoProfile -ExecutionPolicy Bypass -File "${escapedScript}" -Action install -Count ${count}'`;

    return new Promise((resolve) => {
      execFile('powershell.exe', ['-NoProfile', '-Command', cmd], { timeout: 60000, windowsHide: true }, async (err) => {
        if (err) {
          resolve({ ok: false, error: err.message });
          return;
        }
        // After installing driver, immediately switch Windows to Extend so Monitor #2 activates!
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
    const safeCount = Math.max(1, Math.min(4, count));
    const escapedScript = scriptPath.replace(/'/g, "''");
    const cmd = `Start-Process powershell.exe -Verb RunAs -Wait -ArgumentList '-NoProfile -ExecutionPolicy Bypass -File "${escapedScript}" -Action setcount -Count ${safeCount}'`;
    return new Promise((resolve) => {
      execFile('powershell.exe', ['-NoProfile', '-Command', cmd], { timeout: 30000, windowsHide: true }, async (err) => {
        if (err) {
          resolve({ ok: false });
          return;
        }
        await applyWindowsDisplayTopology('extend');
        await new Promise((r) => setTimeout(r, 700));
        resolve({ ok: true, status: await this.getVddStatus() });
      });
    });
  }

  public openWindowsDisplaySettings(): void {
    void shell.openExternal('ms-settings:display');
  }

  /**
   * Resolves the EXACT real Windows OS monitor rectangle (in physical pixels) for a connected peer
   * so touches/mouse clicks from Android or PC #2 land pixel-accurately inside Monitor #2, #3, ..., #N!
   */
  public getTargetRectForPeer(peerId: string): { x: number; y: number; width: number; height: number } | undefined {
    const slot = this.slots.get(peerId);
    if (!slot || slot.mode !== 'extend') return undefined;

    const allDisplays = screen.getAllDisplays();
    const primary = screen.getPrimaryDisplay();
    let targetDisplay =
      (slot.osDisplayId !== undefined && allDisplays.find((d) => d.id === slot.osDisplayId)) ||
      allDisplays.filter((d) => d.id !== primary.id)[slot.slotIndex - 2];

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
   * Applies REAL Windows Project Mode (exact same behavior as Windows Win+P + spacedesk!):
   * - source_only (PC screen only): SetDisplayConfig(INTERNAL) + stop remote display
   * - duplicate   (Duplicate):      SetDisplayConfig(CLONE) + mirror Monitor #1
   * - extend      (Extend):         SetDisplayConfig(EXTEND) + stream real OS Monitor #2/#3/#N!
   * - second_only (Second only):    SetDisplayConfig(EXTERNAL) when real VDD present (or WDA_EXCLUDEFROMCAPTURE curtain)
   */
  public async applyWindowsProject(opts: {
    peerId: string;
    peerName: string;
    mode: ProjectMode;
    width: number;
    height: number;
    position?: 'right' | 'left' | 'top' | 'bottom';
    onRestoreRequested: () => void;
  }): Promise<{
    mode: ProjectMode;
    slot: VirtualDisplaySlot | null;
    curtainActive: boolean;
    excludedFromCapture: boolean;
    needsVddDriver: boolean;
    nativeTopologyApplied: boolean;
    osDisplayCount: number;
  }> {
    const existing = this.slots.get(opts.peerId);
    const slotIndex = existing?.slotIndex || this.nextFreeSlotIndex();

    // Always dismiss fallback curtain first
    this.disablePrimaryBlankCurtain();

    if (opts.mode === 'source_only') {
      this.slots.delete(opts.peerId);
      const status = await this.getVddStatus();
      let nativeOk = false;
      if (status.driverInstalled || status.osDisplayCount >= 2 || this.lastNativeTopology !== 'internal') {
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
      const status = await this.getVddStatus();
      let nativeOk = false;
      if (status.driverInstalled || status.osDisplayCount >= 2) {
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
        label: `Duplicate · ${opts.peerName}`,
        mode: 'mirror',
        projectMode: 'duplicate',
        width: opts.width,
        height: opts.height,
        position: opts.position || 'right',
        sourceId: primary?.sourceId || '',
        osDisplayId: primary?.electronId,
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
      // First trigger REAL Windows OS Extend topology (activates installed MttVDD / 2nd monitor!)
      const topoRes = await applyWindowsDisplayTopology('extend');
      if (topoRes.ok) {
        this.lastNativeTopology = 'extend';
        await new Promise((res) => setTimeout(res, 450));
      }

      const displays = await this.getOsDisplays();
      const secondaryDisplays = displays.filter((d) => !d.isPrimary);

      if (secondaryDisplays.length === 0) {
        // No 2nd OS display yet -> clearly tell UI to offer 1-click Virtual Display Driver install!
        return {
          mode: 'extend',
          slot: null,
          curtainActive: false,
          excludedFromCapture: false,
          needsVddDriver: true,
          nativeTopologyApplied: false,
          osDisplayCount: displays.length,
        };
      }

      // Assign a dedicated real OS secondary display (Monitor #2, #3, ..., #N) to this peer!
      const usedDisplayIds = new Set(
        Array.from(this.slots.values())
          .filter((s) => s.peerId !== opts.peerId && s.mode === 'extend' && s.osDisplayId !== undefined)
          .map((s) => s.osDisplayId!)
      );
      const chosen =
        secondaryDisplays.find((d) => !usedDisplayIds.has(d.electronId)) ||
        secondaryDisplays[Math.min(slotIndex - 2, secondaryDisplays.length - 1)] ||
        secondaryDisplays[0];

      const slot: VirtualDisplaySlot = {
        slotIndex: chosen.index,
        peerId: opts.peerId,
        peerName: opts.peerName,
        label: `Monitor #${chosen.index} (${chosen.width}×${chosen.height})`,
        mode: 'extend',
        projectMode: 'extend',
        width: chosen.width,
        height: chosen.height,
        position: opts.position || 'right',
        sourceId: chosen.sourceId,
        osDisplayId: chosen.electronId,
        isRealOsMonitor: true,
      };
      this.slots.set(opts.peerId, slot);

      return {
        mode: 'extend',
        slot,
        curtainActive: false,
        excludedFromCapture: false,
        needsVddDriver: false,
        nativeTopologyApplied: true,
        osDisplayCount: displays.length,
      };
    }

    // === SECOND SCREEN ONLY ===
    const status = await this.getVddStatus();
    if (status.driverInstalled || status.osDisplayCount >= 2) {
      // TRUE OS-LEVEL "Second screen only" (turns off laptop display natively via SetDisplayConfig EXTERNAL!)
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
          label: `Second Screen Only · ${opts.peerName}`,
          mode: 'mirror',
          projectMode: 'second_only',
          width: activeExt?.width || opts.width,
          height: activeExt?.height || opts.height,
          position: opts.position || 'right',
          sourceId: activeExt?.sourceId || '',
          osDisplayId: activeExt?.electronId,
          isRealOsMonitor: true,
        };
        this.slots.set(opts.peerId, slot);

        // Register emergency Escape restore so user can always restore primary PC monitor in 1 keypress!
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

    // Graceful Fallback when VDD is not installed yet: stream Primary + WDA_EXCLUDEFROMCAPTURE black curtain!
    const displays = await this.getOsDisplays();
    const primary = displays[0];
    const slot: VirtualDisplaySlot = {
      slotIndex,
      peerId: opts.peerId,
      peerName: opts.peerName,
      label: `Second Screen Only · ${opts.peerName}`,
      mode: 'mirror',
      projectMode: 'second_only',
      width: opts.width,
      height: opts.height,
      position: opts.position || 'right',
      sourceId: primary?.sourceId || '',
      osDisplayId: primary?.electronId,
      isRealOsMonitor: true,
    };
    this.slots.set(opts.peerId, slot);
    const curtain = await this.enablePrimaryBlankCurtain(opts.peerName, opts.onRestoreRequested);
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
      try { this.blankCurtainWin.close(); } catch { /* ignore */ }
    }
    this.blankCurtainWin = null;
  }

  private unregisterEscapeRestore(): void {
    if (this.escapeShortcutRegistered) {
      try { globalShortcut.unregister('Escape'); } catch { /* ignore */ }
      this.escapeShortcutRegistered = false;
    }
  }

  public removePeer(peerId: string): void {
    this.slots.delete(peerId);
  }

  public closeAll(): void {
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
