import os from 'os';
import {
  enableUsbBridge,
  isDuoInstalledViaAdb,
  listAdbDevices,
  pushFileAndPromptInstallViaUsbAdb,
  releaseUsbPortMapping,
  wakeAndroidViaAdb,
} from './adbBridge';
import { duoLogger } from './duoLogger';
import { resolveLocalInstaller } from './installerPush';

export interface UsbAttachEvent {
  serial: string;
  model: string;
  os: 'android' | 'windows';
  duoInstalled: boolean;
  pushedFile?: string;
  status: 'prompting_connect' | 'needs_install' | 'connected';
  message: string;
}

/**
 * Monitors physical USB / Type-C Android attachments & USB-C link interfaces.
 * - Sets up bidirectional ADB tunnels (`reverse :19840` + `forward :19841/:19843`) for 100% offline USB operation.
 * - Auto-heals tunnels if ADB restarts or cable briefly reconnects while peer is not yet connected.
 * - Supports instant 1-click "Tôi là Host" auto-connect nudge without requiring Wi-Fi or Internet.
 */
export class UsbHotplugMonitor {
  private timer: NodeJS.Timeout | null = null;
  private knownUsbSerials = new Set<string>();
  private suppressedAutoConnectSerials = new Set<string>();
  private lastHealMs = new Map<string, number>();
  private scanning = false;
  private httpPort: number;
  private onEvent: (ev: UsbAttachEvent) => void;
  private onTopologyChanged?: () => void;
  private onUsbSerialUnplugged?: (serial: string) => void;
  private hasUsbPeerConnected: (serial: string) => boolean;
  private isHostLocked: () => boolean;

  constructor(opts: {
    httpPort?: number;
    hasUsbPeerConnected: (serial: string) => boolean;
    isHostLocked?: () => boolean;
    onTopologyChanged?: () => void;
    onUsbSerialUnplugged?: (serial: string) => void;
    onEvent: (ev: UsbAttachEvent) => void;
  }) {
    this.httpPort = opts.httpPort || 19840;
    this.hasUsbPeerConnected = opts.hasUsbPeerConnected;
    this.isHostLocked = opts.isHostLocked || (() => false);
    this.onTopologyChanged = opts.onTopologyChanged;
    this.onUsbSerialUnplugged = opts.onUsbSerialUnplugged;
    this.onEvent = opts.onEvent;
  }

  public start(): void {
    if (this.timer) return;
    // Fast initial scan (1.2s) so already-plugged USB/Type-C devices connect immediately on app launch
    setTimeout(() => void this.poll(), 1200);
    this.timer = setInterval(() => void this.poll(), 2500);
  }

  public stop(): void {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  public markHandled(serial: string): void {
    if (serial) this.knownUsbSerials.add(serial);
  }

  /**
   * Suppresses automatic USB wake/reconnect for a serial after the user explicitly disconnects it
   * (e.g. dragging it away from Host in Super Device). Automatically cleared when the cable is
   * physically replugged or when the user explicitly reconnects the device.
   */
  public suppressAutoConnect(serial?: string): void {
    const clean = (serial || '').trim();
    if (clean) {
      this.suppressedAutoConnectSerials.add(clean);
      this.knownUsbSerials.add(clean);
      this.lastHealMs.set(clean, Date.now());
      return;
    }
    for (const s of this.knownUsbSerials) {
      this.suppressedAutoConnectSerials.add(s);
      this.lastHealMs.set(s, Date.now());
    }
  }

  public clearAutoConnectSuppression(serial?: string): void {
    const clean = (serial || '').trim();
    if (clean) {
      this.suppressedAutoConnectSerials.delete(clean);
      return;
    }
    this.suppressedAutoConnectSerials.clear();
  }

  public isAutoConnectSuppressed(serial: string): boolean {
    return Boolean(serial && this.suppressedAutoConnectSerials.has(serial.trim()));
  }

  public getSuppressedSerials(): string[] {
    return Array.from(this.suppressedAutoConnectSerials);
  }

  public async triggerManualUsbCheck(): Promise<UsbAttachEvent[]> {
    const out: UsbAttachEvent[] = [];
    this.suppressedAutoConnectSerials.clear();
    const devices = await listAdbDevices();
    const usbOnly = devices.filter((d) => d.state === 'device' && !d.serial.includes(':'));
    for (const d of usbOnly) {
      this.knownUsbSerials.delete(d.serial);
      const ev = await this.handleNewUsbAndroid(d.serial, d.model);
      if (ev) out.push(ev);
    }
    return out;
  }

  /**
   * Called immediately when Windows user clicks "Tôi là Host" or explicitly reconnects a USB device:
   * clears any prior manual-disconnect suppression, re-ensures `adb reverse` + `adb forward`,
   * and instructs the attached USB Android device(s) to auto-connect directly to `127.0.0.1:19840`.
   */
  public async nudgeUsbAutoConnectAll(hostName?: string, targetSerial?: string): Promise<number> {
    this.clearAutoConnectSuppression(targetSerial);
    const label = hostName || os.hostname();
    const devices = await listAdbDevices();
    const usbOnly = devices.filter(
      (d) => d.state === 'device' && !d.serial.includes(':') && (!targetSerial || d.serial === targetSerial)
    );
    let count = 0;
    for (const dev of usbOnly) {
      this.knownUsbSerials.add(dev.serial);
      await enableUsbBridge(dev.serial, this.httpPort, 19841);
      if (!this.hasUsbPeerConnected(dev.serial)) {
        const installed = await isDuoInstalledViaAdb(dev.serial);
        if (installed) {
          await wakeAndroidViaAdb(dev.serial, '127.0.0.1', {
            usb_auto_connect: '1',
            host_locked: '1',
            host_name: label,
            usb_serial: dev.serial,
          });
          count++;
        }
      }
      this.lastHealMs.set(dev.serial, Date.now());
    }
    if (count > 0) {
      duoLogger.info('network', `Sent USB/Type-C auto-connect command to ${count} device(s) over 127.0.0.1:${this.httpPort}`);
    }
    return count;
  }

  private async poll(): Promise<void> {
    if (this.scanning) return;
    this.scanning = true;
    try {
      const devices = await listAdbDevices();
      const usbOnly = devices.filter((d) => d.state === 'device' && !d.serial.includes(':'));
      const activeSet = new Set(usbOnly.map((d) => d.serial));

      // Remove unplugged devices so replugging prompts freshly and frees their USB port allocation
      let topologyChanged = false;
      for (const prev of Array.from(this.knownUsbSerials)) {
        if (!activeSet.has(prev)) {
          this.knownUsbSerials.delete(prev);
          this.suppressedAutoConnectSerials.delete(prev);
          this.lastHealMs.delete(prev);
          releaseUsbPortMapping(prev);
          this.onUsbSerialUnplugged?.(prev);
          topologyChanged = true;
        }
      }
      if (topologyChanged) {
        this.onTopologyChanged?.();
      }

      const now = Date.now();
      for (const dev of usbOnly) {
        if (!this.knownUsbSerials.has(dev.serial)) {
          this.knownUsbSerials.add(dev.serial);
          this.lastHealMs.set(dev.serial, now);
          await this.handleNewUsbAndroid(dev.serial, dev.model);
          continue;
        }
        // Never auto-wake or force-reconnect a USB device that the user proactively disconnected!
        if (this.suppressedAutoConnectSerials.has(dev.serial)) {
          continue;
        }
        // Self-healing USB bridge: if cable is physically plugged in but Android peer has NOT connected yet,
        // periodically re-ensure `adb reverse` / `adb forward` (handles ADB server restarts & cable renegotiation).
        if (!this.hasUsbPeerConnected(dev.serial)) {
          const last = this.lastHealMs.get(dev.serial) || 0;
          if (now - last >= 6000) {
            this.lastHealMs.set(dev.serial, now);
            await enableUsbBridge(dev.serial, this.httpPort, 19841);
            if (this.isHostLocked()) {
              const installed = await isDuoInstalledViaAdb(dev.serial);
              if (installed) {
                await wakeAndroidViaAdb(dev.serial, '127.0.0.1', {
                  usb_auto_connect: '1',
                  host_locked: '1',
                  host_name: os.hostname(),
                  usb_serial: dev.serial,
                });
              }
            }
          }
        }
      }
    } catch {
      // ignore polling hiccups
    } finally {
      this.scanning = false;
    }
  }

  private async handleNewUsbAndroid(serial: string, model: string): Promise<UsbAttachEvent | null> {
    const hostName = os.hostname();
    await enableUsbBridge(serial, this.httpPort, 19841);
    this.onTopologyChanged?.();
    const installed = await isDuoInstalledViaAdb(serial);

    if (installed) {
      const alreadyConnected = this.hasUsbPeerConnected(serial);
      const hostLocked = this.isHostLocked();
      if (!alreadyConnected && !this.suppressedAutoConnectSerials.has(serial)) {
        // Always auto-connect seamlessly when Host is already locked (never re-prompt "Bạn có phải là Host không?")
        const extras: Record<string, string> = hostLocked
          ? { usb_auto_connect: '1', host_locked: '1', host_name: hostName, usb_serial: serial }
          : { usb_prompt: '1', host_name: hostName, usb_serial: serial };
        await wakeAndroidViaAdb(serial, '127.0.0.1', extras);
      }
      const ev: UsbAttachEvent = {
        serial,
        model: model || serial,
        os: 'android',
        duoInstalled: true,
        status: alreadyConnected ? 'connected' : 'prompting_connect',
        message: alreadyConnected
          ? `${model} đã kết nối qua USB/Type-C — chọn chế độ trình chiếu hoặc điều khiển ngay.`
          : hostLocked
            ? `Đã phát hiện ${model} qua USB/Type-C — đang tự động kết nối làm màn hình phụ...`
            : `Đã phát hiện ${model} qua USB/Type-C — nhấn "Tôi là Host" hoặc xác nhận trên thiết bị phụ.`,
      };
      duoLogger.info('network', ev.message, { serial, model, duoInstalled: true, hostLocked });
      this.onEvent(ev);
      return ev;
    }

    // DUO not installed on USB Android device -> push APK over USB & open consent prompt on Android screen!
    const inst = resolveLocalInstaller('android');
    const fileName = inst?.fileName || 'DUO-Installer.apk';
    const installUrl = `http://127.0.0.1:${this.httpPort}/install?from=${encodeURIComponent(hostName)}&usb=1`;
    const pushed = await pushFileAndPromptInstallViaUsbAdb(
      serial,
      inst?.filePath || '',
      fileName,
      installUrl
    );
    const ev: UsbAttachEvent = {
      serial,
      model: model || serial,
      os: 'android',
      duoInstalled: false,
      pushedFile: pushed.ok ? pushed.remotePath : undefined,
      status: 'needs_install',
      message: `${model} qua USB/Type-C chưa cài DUO — đã đẩy ${fileName} sang thiết bị và hiển thị hộp thoại hỏi cài đặt.`,
    };
    duoLogger.info('files', ev.message, { serial, model, pushed });
    this.onEvent(ev);
    return ev;
  }
}
