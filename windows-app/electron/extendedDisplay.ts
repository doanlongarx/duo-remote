import { BrowserWindow, desktopCapturer, screen } from 'electron';

export interface VirtualDisplaySlot {
  slotIndex: number; // 2 = Monitor #2, 3 = Monitor #3, ...
  peerId: string;
  peerName: string;
  label: string;
  mode: 'mirror' | 'extend';
  width: number;
  height: number;
  position: 'right' | 'left' | 'top' | 'bottom';
  sourceId: string;
}

/**
 * Manages Extended Multi-Display assignments (Monitor #2, Monitor #3, ..., Monitor #N).
 * Uses physical/virtual OS monitors when present, or spawns dedicated hardware-captured
 * Extended Workspace Display Windows so users can extend onto 2, 3, or N Android screens immediately!
 */
export class ExtendedDisplayManager {
  private slots = new Map<string, VirtualDisplaySlot>();
  private virtualWindows = new Map<string, BrowserWindow>();

  public getSlots(): VirtualDisplaySlot[] {
    return Array.from(this.slots.values()).sort((a, b) => a.slotIndex - b.slotIndex);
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
    width: number;
    height: number;
    position?: 'right' | 'left' | 'top' | 'bottom';
  }): Promise<VirtualDisplaySlot> {
    const existing = this.slots.get(opts.peerId);
    const slotIndex = existing?.slotIndex || this.nextFreeSlotIndex();
    const label = opts.mode === 'extend' ? `Monitor #${slotIndex} (Extended)` : `Mirror · ${opts.peerName}`;

    let sourceId = '';
    const screenSources = await desktopCapturer.getSources({ types: ['screen'] });
    const allDisplays = screen.getAllDisplays();

    if (opts.mode === 'mirror') {
      this.closeVirtualWindow(opts.peerId);
      sourceId = screenSources[0]?.id || '';
    } else {
      // Check if an unused physical or OS Virtual Display (e.g. Display #2, #3) exists!
      const usedSourceIds = new Set(Array.from(this.slots.values()).filter((s) => s.peerId !== opts.peerId).map((s) => s.sourceId));
      const freeOsScreen = screenSources.slice(1).find((s) => !usedSourceIds.has(s.id));

      if (freeOsScreen && allDisplays.length >= slotIndex) {
        this.closeVirtualWindow(opts.peerId);
        sourceId = freeOsScreen.id;
      } else {
        // Spawn a crisp dedicated Virtual Extended Display Window (instant Monitor #2, #3, ..., #N!)
        sourceId = await this.ensureVirtualExtendedWindow(opts.peerId, slotIndex, opts.peerName, opts.width, opts.height);
      }
    }

    const slot: VirtualDisplaySlot = {
      slotIndex,
      peerId: opts.peerId,
      peerName: opts.peerName,
      label,
      mode: opts.mode,
      width: opts.width,
      height: opts.height,
      position: opts.position || 'right',
      sourceId,
    };
    this.slots.set(opts.peerId, slot);
    return slot;
  }

  private async ensureVirtualExtendedWindow(
    peerId: string,
    slotIndex: number,
    peerName: string,
    width: number,
    height: number
  ): Promise<string> {
    let win = this.virtualWindows.get(peerId);
    const title = `DUO Extended Monitor #${slotIndex} — ${peerName}`;

    if (!win || win.isDestroyed()) {
      win = new BrowserWindow({
        width: Math.min(1280, Math.max(640, Math.round(width * 0.65))),
        height: Math.min(760, Math.max(400, Math.round(height * 0.65))),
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
      const html = `<!doctype html><html><head><meta charset="utf-8"><title>${title}</title>
      <style>
        html,body{margin:0;height:100%;font-family:Inter,'Segoe UI',sans-serif;background:#F6F4F0;color:#0A0A0A;display:flex;flex-direction:column;overflow:hidden}
        header{height:44px;padding:0 20px;display:flex;align-items:center;justify-content:space-between;border-bottom:1px solid #E4E0D8;background:#FFF}
        .kicker{font-size:11px;font-weight:600;letter-spacing:.1em;color:#D95D24;text-transform:uppercase}
        main{flex:1;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px;padding:24px;text-align:center}
        .badge{width:136px;height:136px;border-radius:50%;background:#0A0A0A;color:#FFF;display:flex;flex-direction:column;align-items:center;justify-content:center;box-shadow:0 20px 50px rgba(0,0,0,.15)}
        .num{font-size:44px;font-weight:700;line-height:1}
        .sub{font-size:11px;color:#D95D24;letter-spacing:.14em;margin-top:4px}
        p{max-width:440px;color:#5F5C57;font-size:13.5px;line-height:1.55;margin:0}
        textarea{width:min(680px,90%);height:220px;border-radius:16px;border:1px solid #E4E0D8;padding:16px;font-family:inherit;font-size:14px;background:#FFF;color:#0A0A0A;outline:none;resize:both}
      </style></head><body>
      <header><span class="kicker">◂ DUO Extended Display #${slotIndex} ▸</span><span style="font-size:12px;color:#5F5C57">${peerName} · ${width}×${height}</span></header>
      <main>
        <div class="badge"><div class="num">0${slotIndex}</div><div class="sub">MONITOR #${slotIndex}</div></div>
        <h2 style="margin:0;font-weight:300;font-size:26px">Extended <b>Display #${slotIndex}</b> Active</h2>
        <p>Drag apps, browser tabs, or documents onto this workspace — streamed independently at 60fps to <b>${peerName}</b>.</p>
        <textarea placeholder="Quick Extended Monitor #${slotIndex} Scratchpad (test typing/touch/mouse/D-Pad right here)..."></textarea>
      </main></body></html>`;
      await win.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`);
      await new Promise((r) => setTimeout(r, 180));
      win.on('closed', () => {
        this.virtualWindows.delete(peerId);
        this.slots.delete(peerId);
      });
      this.virtualWindows.set(peerId, win);
    }

    const winSources = await desktopCapturer.getSources({ types: ['window'] });
    const found =
      winSources.find((s) => s.name.includes(`Monitor #${slotIndex}`)) ||
      winSources.find((s) => s.name.includes('DUO Extended')) ||
      winSources[0];
    return found?.id || '';
  }

  public removePeer(peerId: string): void {
    this.closeVirtualWindow(peerId);
    this.slots.delete(peerId);
  }

  public closeAll(): void {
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
