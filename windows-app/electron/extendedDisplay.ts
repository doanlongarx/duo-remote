import { BrowserWindow, desktopCapturer, globalShortcut, screen } from 'electron';
import { setWindowExcludeFromCapture } from './win32Input';

export type ProjectMode = 'source_only' | 'duplicate' | 'extend' | 'second_only';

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
}

/**
 * Manages Windows-style Project modes (PC Screen Only, Duplicate, Extend, Second Screen Only)
 * and Multi-Display Extended Monitors (Monitor #2, #3, ..., #N).
 */
export class ExtendedDisplayManager {
  private slots = new Map<string, VirtualDisplaySlot>();
  private virtualWindows = new Map<string, BrowserWindow>();
  private blankCurtainWin: BrowserWindow | null = null;
  private blankCurtainExcludedFromCapture = false;
  private escapeShortcutRegistered = false;

  public getSlots(): VirtualDisplaySlot[] {
    return Array.from(this.slots.values()).sort((a, b) => a.slotIndex - b.slotIndex);
  }

  public isPrimaryBlankActive(): boolean {
    return Boolean(this.blankCurtainWin && !this.blankCurtainWin.isDestroyed());
  }

  /**
   * "Second screen only" (Chỉ màn hình phụ):
   * Covers the physical Windows primary monitor with a pure-black click-through curtain
   * that is EXCLUDED from Desktop Duplication / WGC capture (WDA_EXCLUDEFROMCAPTURE = 0x11),
   * so Android receives the full bright interactive desktop underneath while the physical PC
   * screen stays dark & private. Pressing Esc (or switching Project Mode) restores immediately!
   */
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
      webPreferences: {
        contextIsolation: true,
        nodeIntegration: false,
      },
    });

    // Click-through so all mouse/touch events from Android pass straight into the desktop underneath!
    curtain.setIgnoreMouseEvents(true);
    curtain.setAlwaysOnTop(true, 'screen-saver');

    const safePeer = peerName.replace(/[<>&"']/g, '');
    const html = `<!doctype html><html><head><meta charset="utf-8"><style>
      html,body{margin:0;width:100%;height:100%;background:#000;color:#2E2E2E;font-family:'Segoe UI',Inter,sans-serif;display:flex;align-items:flex-end;justify-content:center;overflow:hidden;user-select:none}
      .hint{margin-bottom:28px;padding:8px 16px;border-radius:999px;border:1px solid #1C1C1C;background:#080808;font-size:12px;letter-spacing:.03em;color:#525252}
      .hint b{color:#8A4524;font-weight:600}
    </style></head><body><div class="hint">DUO · <b>Second Screen Only</b> (${safePeer}) · Press <b>Esc</b> or <b>Ctrl+Shift+P</b> to restore PC screen</div></body></html>`;

    await curtain.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`);

    // Apply Win32 WDA_EXCLUDEFROMCAPTURE (0x11) BEFORE showing so desktopCapturer NEVER captures black!
    const excluded = setWindowExcludeFromCapture(curtain.getNativeWindowHandle(), true);
    this.blankCurtainExcludedFromCapture = excluded;

    if (excluded) {
      curtain.showInactive();
      this.blankCurtainWin = curtain;
    } else {
      // Safety fallback: if Windows version doesn't support WDA_EXCLUDEFROMCAPTURE,
      // never risk blacking out the captured stream!
      curtain.close();
      this.blankCurtainWin = null;
      return { active: false, excludedFromCapture: false };
    }

    curtain.on('closed', () => {
      if (this.blankCurtainWin === curtain) {
        this.blankCurtainWin = null;
      }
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
    this.blankCurtainExcludedFromCapture = false;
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
   * Resolves the real Windows desktop rectangle (in physical pixels) of an Extended Monitor
   * so touches/mouse clicks from Android Monitor #2, #3, ..., #N land inside that exact monitor!
   */
  public getTargetRectForPeer(peerId: string): { x: number; y: number; width: number; height: number } | undefined {
    const slot = this.slots.get(peerId);
    if (!slot || slot.mode !== 'extend') return undefined;
    const win = this.virtualWindows.get(peerId);
    if (win && !win.isDestroyed()) {
      const dipBounds = win.getBounds();
      const disp = screen.getDisplayMatching(dipBounds);
      const sf = disp.scaleFactor || 1;
      return {
        x: Math.round(dipBounds.x * sf),
        y: Math.round(dipBounds.y * sf),
        width: Math.max(1, Math.round(dipBounds.width * sf)),
        height: Math.max(1, Math.round(dipBounds.height * sf)),
      };
    }
    const allDisplays = screen.getAllDisplays();
    const targetDisplay = allDisplays[slot.slotIndex - 1];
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

  public async assignDisplayToPeer(opts: {
    peerId: string;
    peerName: string;
    mode: 'mirror' | 'extend';
    projectMode?: ProjectMode;
    width: number;
    height: number;
    position?: 'right' | 'left' | 'top' | 'bottom';
  }): Promise<VirtualDisplaySlot> {
    const existing = this.slots.get(opts.peerId);
    const slotIndex = existing?.slotIndex || this.nextFreeSlotIndex();
    const resolvedProjectMode: ProjectMode = opts.projectMode || (opts.mode === 'extend' ? 'extend' : 'duplicate');
    const label =
      resolvedProjectMode === 'extend'
        ? `Monitor #${slotIndex} (Extended)`
        : resolvedProjectMode === 'second_only'
          ? `Monitor #${slotIndex} (Second Screen Only)`
          : resolvedProjectMode === 'source_only'
            ? `Standby · ${opts.peerName}`
            : `Duplicate · ${opts.peerName}`;

    let sourceId = '';
    const screenSources = await desktopCapturer.getSources({ types: ['screen'] });
    const allDisplays = screen.getAllDisplays();

    if (opts.mode === 'mirror' || resolvedProjectMode === 'source_only') {
      this.closeVirtualWindow(opts.peerId);
      sourceId = screenSources[0]?.id || '';
    } else {
      // Check if an unused physical or OS Virtual Display (e.g. Display #2, #3) exists!
      const usedSourceIds = new Set(
        Array.from(this.slots.values())
          .filter((s) => s.peerId !== opts.peerId)
          .map((s) => s.sourceId)
      );
      const freeOsScreen = screenSources.slice(1).find((s) => !usedSourceIds.has(s.id));

      if (freeOsScreen && allDisplays.length >= slotIndex) {
        this.closeVirtualWindow(opts.peerId);
        sourceId = freeOsScreen.id;
      } else {
        // Spawn a crisp dedicated Virtual Extended Display Window (instant Monitor #2, #3, ..., #N!)
        sourceId = await this.ensureVirtualExtendedWindow(
          opts.peerId,
          slotIndex,
          opts.peerName,
          opts.width,
          opts.height,
          opts.position || 'right'
        );
      }
    }

    const slot: VirtualDisplaySlot = {
      slotIndex,
      peerId: opts.peerId,
      peerName: opts.peerName,
      label,
      mode: opts.mode,
      projectMode: resolvedProjectMode,
      width: opts.width,
      height: opts.height,
      position: opts.position || 'right',
      sourceId,
    };
    this.slots.set(opts.peerId, slot);
    return slot;
  }

  public focusVirtualWindow(peerId: string): boolean {
    const win = this.virtualWindows.get(peerId);
    if (win && !win.isDestroyed()) {
      if (win.isMinimized()) win.restore();
      win.show();
      win.focus();
      return true;
    }
    return false;
  }

  private async ensureVirtualExtendedWindow(
    peerId: string,
    slotIndex: number,
    peerName: string,
    width: number,
    height: number,
    position: 'right' | 'left' | 'top' | 'bottom'
  ): Promise<string> {
    let win = this.virtualWindows.get(peerId);
    const title = `DUO Monitor #${slotIndex} — ${peerName}`;

    if (!win || win.isDestroyed()) {
      const primary = screen.getPrimaryDisplay().workArea;
      const winW = Math.min(1180, Math.max(640, Math.round(width * 0.56)));
      const winH = Math.min(700, Math.max(400, Math.round(height * 0.56)));
      const posX =
        position === 'left'
          ? primary.x + 16
          : position === 'right'
            ? Math.max(primary.x + 16, primary.x + primary.width - winW - 16)
            : primary.x + Math.round((primary.width - winW) / 2);
      const posY =
        position === 'top'
          ? primary.y + 16
          : position === 'bottom'
            ? Math.max(primary.y + 16, primary.y + primary.height - winH - 16)
            : primary.y + Math.round((primary.height - winH) / 2);

      win = new BrowserWindow({
        x: posX,
        y: posY,
        width: winW,
        height: winH,
        title,
        backgroundColor: '#F6F4F0',
        autoHideMenuBar: true,
        show: true,
        webPreferences: {
          contextIsolation: true,
          nodeIntegration: false,
          backgroundThrottling: false,
        },
      });
      const safeName = peerName.replace(/[<>&"']/g, '');
      const html = `<!doctype html><html><head><meta charset="utf-8"><title>${title}</title>
      <style>
        html,body{margin:0;height:100%;font-family:Inter,'Segoe UI',sans-serif;background:#F6F4F0;color:#0A0A0A;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px;text-align:center;user-select:none;overflow:hidden}
        .pill{display:inline-flex;align-items:center;gap:8px;padding:7px 16px;border-radius:999px;background:#0A0A0A;color:#FFF;font-size:12px;font-weight:600;letter-spacing:.04em}
        .dot{width:8px;height:8px;border-radius:50%;background:#D95D24}
        h2{margin:0;font-size:22px;font-weight:600;letter-spacing:-0.02em}
        p{margin:0;max-width:360px;font-size:13px;color:#5F5C57;line-height:1.5}
      </style></head><body>
        <div class="pill"><span class="dot"></span><span>Màn hình phụ #${slotIndex} · ${safeName}</span></div>
        <h2>Kéo cửa sổ ứng dụng vào đây</h2>
        <p>Mọi cửa sổ đặt trong khung này được chiếu độc lập sang <b>${safeName}</b>.</p>
      </body></html>`;
      await win.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`);
      await new Promise((r) => setTimeout(r, 150));
      win.on('closed', () => {
        this.virtualWindows.delete(peerId);
        this.slots.delete(peerId);
      });
      this.virtualWindows.set(peerId, win);
    }

    const winSources = await desktopCapturer.getSources({ types: ['window'] });
    const found =
      winSources.find((s) => s.name.includes(`Monitor #${slotIndex}`)) ||
      winSources.find((s) => s.name.includes('DUO Monitor')) ||
      winSources[0];
    return found?.id || '';
  }

  public removePeer(peerId: string): void {
    this.closeVirtualWindow(peerId);
    this.slots.delete(peerId);
  }

  public closeAll(): void {
    this.disablePrimaryBlankCurtain();
    for (const id of Array.from(this.virtualWindows.keys())) {
      this.closeVirtualWindow(id);
    }
    this.slots.clear();
  }

  private closeVirtualWindow(peerId: string): void {
    const win = this.virtualWindows.get(peerId);
    if (win && !win.isDestroyed()) {
      win.close();
    }
    this.virtualWindows.delete(peerId);
  }

  private nextFreeSlotIndex(): number {
    const used = new Set(Array.from(this.slots.values()).map((s) => s.slotIndex));
    let n = 2;
    while (used.has(n)) n++;
    return n;
  }
}
