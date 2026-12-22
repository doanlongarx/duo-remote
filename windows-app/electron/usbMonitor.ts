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
 * - If DUO is already installed: opens USB bridge + sends interactive connect consent prompt to the secondary screen.
 * - If DUO is NOT installed: pushes APK/installer over USB & prompts on secondary device to accept/install.
 */
export class UsbHotplugMonitor {
  private timer: NodeJS.Timeout | null = null;
  private knownUsbSerials = new Set<string>();
  private scanning = false;
  private httpPort: number;
  private onEvent: (ev: UsbAttachEvent) => void;
  private hasUsbPeerConnected: (serial: string) => boolean;

  constructor(opts: {
    httpPort?: number;
    hasUsbPeerConnected: (serial: string) => boolean;
    onEvent: (ev: UsbAttachEvent) => void;
  }) {
    this.httpPort = opts.httpPort || 19840;
    this.hasUsbPeerConnected = opts.hasUsbPeerConnected;
    this.onEvent = opts.onEvent;
  }

  public start(): void {
    if (this.timer) return;
    // Baseline check after 2.5s so existing cables trigger smoothly too, then poll every 2.8s
    setTimeout(() => void this.poll(), 2500);
    this.timer = setInterval(() => void this.poll(), 2800);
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

  public async triggerManualUsbCheck(): Promise<UsbAttachEvent[]> {
    const out: UsbAttachEvent[] = [];
    const devices = await listAdbDevices();
    const usbOnly = devices.filter((d) => d.state === 'device' && !d.serial.includes(':'));
    for (const d of usbOnly) {
      this.knownUsbSerials.delete(d.serial);
      const ev = await this.handleNewUsbAndroid(d.serial, d.model);
      if (ev) out.push(ev);
    }
    return out;
  }

  private async poll(): Promise<void> {
    if (this.scanning) return;
    this.scanning = true;
    try {
      const devices = await listAdbDevices();
      const usbOnly = devices.filter((d) => d.state === 'device' && !d.serial.includes(':'));
      const activeSet = new Set(usbOnly.map((d) => d.serial));

      // Remove unplugged devices so replugging prompts freshly and frees their USB port allocation
      for (const prev of Array.from(this.knownUsbSerials)) {
        if (!activeSet.has(prev)) {
          this.knownUsbSerials.delete(prev);
          releaseUsbPortMapping(prev);
        }
      }

      for (const dev of usbOnly) {
        if (this.knownUsbSerials.has(dev.serial)) continue;
        this.knownUsbSerials.add(dev.serial);
        await this.handleNewUsbAndroid(dev.serial, dev.model);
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
    const installed = await isDuoInstalledViaAdb(serial);

    if (installed) {
      const alreadyConnected = this.hasUsbPeerConnected(serial);
      if (!alreadyConnected) {
        await wakeAndroidViaAdb(serial, '127.0.0.1', {
          usb_prompt: '1',
          host_name: hostName,
          usb_serial: serial,
        });
      }
      const ev: UsbAttachEvent = {
        serial,
        model: model || serial,
        os: 'android',
        duoInstalled: true,
        status: alreadyConnected ? 'connected' : 'prompting_connect',
        message: alreadyConnected
          ? `${model} đã kết nối qua USB/Type-C — chọn chế độ trình chiếu hoặc điều khiển ngay.`
          : `Đã phát hiện ${model} qua USB/Type-C — đang hỏi xác nhận kết nối trên thiết bị phụ...`,
      };
      duoLogger.info('network', ev.message, { serial, model, duoInstalled: true });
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
