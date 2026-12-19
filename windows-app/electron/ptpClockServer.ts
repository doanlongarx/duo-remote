import dgram from 'dgram';
import { duoLogger } from './duoLogger';

export const PTP_PORT = 19844;
export const PTP_REQ_MAGIC = 0x50545051; // "PTPQ"
export const PTP_RES_MAGIC = 0x50545052; // "PTPR"

// Monotonic high-resolution anchor shared across Windows Electron Main & Renderer
const PTP_ANCHOR_NS: bigint = process.hrtime.bigint();

export function getHostMonoUsBig(): bigint {
  return (process.hrtime.bigint() - PTP_ANCHOR_NS) / 1000n;
}

export function getHostMonoUs(): number {
  return Number(getHostMonoUsBig());
}

/**
 * Lightweight IEEE-1588 PTPv2 / NTP-style 4-timestamp Microsecond UDP Server (:19844).
 * Stamps kernel-adjacent monotonic t2 on arrival and t3 immediately prior to transmit
 * so LAN/USB/Wi-Fi Direct receivers achieve ±50-250 µs clock lock & crystal skew (ppm) estimation.
 */
export class PtpClockServer {
  private socket: dgram.Socket | null = null;
  private bound = false;

  public start(): void {
    if (this.socket) return;
    try {
      const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      sock.on('error', (err) => {
        duoLogger.warn('audio', `PTP UDP :${PTP_PORT} socket warning: ${err.message}`);
      });
      sock.on('message', (msg, rinfo) => {
        const t2 = getHostMonoUsBig();
        if (msg.length < 16) return;
        const magic = msg.readUInt32BE(0);
        if (magic !== PTP_REQ_MAGIC) return;
        const seq = msg.readUInt32BE(4);
        const t1 = msg.readBigInt64BE(8);

        const out = Buffer.allocUnsafe(36);
        out.writeUInt32BE(PTP_RES_MAGIC, 0);
        out.writeUInt32BE(seq, 4);
        out.writeBigInt64BE(t1, 8);
        out.writeBigInt64BE(t2, 16);
        const t3 = getHostMonoUsBig();
        out.writeBigInt64BE(t3, 24);
        out.writeUInt32BE(0, 32);

        try {
          sock.send(out, rinfo.port, rinfo.address);
        } catch {
          // ignore transient send error
        }
      });
      sock.bind(PTP_PORT, '0.0.0.0', () => {
        this.bound = true;
        duoLogger.info('audio', `PTP microsecond clock server active on UDP :${PTP_PORT}`);
      });
      this.socket = sock;
    } catch (err) {
      duoLogger.warn('audio', 'Failed to start PTP UDP server', {
        err: err instanceof Error ? err.message : String(err),
      });
    }
  }

  public isRunning(): boolean {
    return this.bound && this.socket !== null;
  }

  public stop(): void {
    this.bound = false;
    try {
      this.socket?.close();
    } catch {
      // ignore
    }
    this.socket = null;
  }
}
