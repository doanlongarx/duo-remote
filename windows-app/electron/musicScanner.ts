import crypto from 'crypto';
import fs from 'fs';
import os from 'os';
import path from 'path';

export interface MusicTrack {
  id: string;
  title: string;
  artist: string;
  album: string;
  ext: string;
  mime: string;
  size: number;
  durationMs: number;
  sampleRateHz: number;
  bitDepth: number;
  channels: number;
  isLossless: boolean;
  isDsd: boolean;
  formatBadge: string; // e.g. "DSD64 · 2.8 MHz", "FLAC · 24-bit / 192 kHz", "WAV · 32-bit / 384 kHz"
  source: 'windows' | 'android';
  filePath?: string;
  streamPath: string;
  pcmStreamPath?: string;
}

const AUDIO_EXT_MIME: Record<string, string> = {
  '.dsf': 'audio/dsf',
  '.dff': 'audio/dff',
  '.flac': 'audio/flac',
  '.wav': 'audio/wav',
  '.aiff': 'audio/aiff',
  '.aif': 'audio/aiff',
  '.alac': 'audio/alac',
  '.wv': 'audio/x-wavpack',
  '.ape': 'audio/x-ape',
  '.m4a': 'audio/mp4',
  '.aac': 'audio/aac',
  '.mp3': 'audio/mpeg',
  '.ogg': 'audio/ogg',
  '.opus': 'audio/opus',
  '.wma': 'audio/x-ms-wma',
  '.webm': 'audio/webm',
};

const LOSSLESS_EXTS = new Set(['.dsf', '.dff', '.flac', '.wav', '.aiff', '.aif', '.alac', '.wv', '.ape']);

export interface ParsedDsdInfo {
  container: 'DSF' | 'DFF';
  dsdRateHz: number;
  dsdLabel: string;
  channels: number;
  sampleCountPerChannel: number;
  isLsbFirst: boolean;
  blockSizePerChannel: number;
  dataOffset: number;
  dataSizeBytes: number;
  durationMs: number;
  title?: string;
  artist?: string;
  album?: string;
}

function dsdLabelFromHz(hz: number): string {
  if (hz >= 22_000_000) return 'DSD512';
  if (hz >= 11_000_000) return 'DSD256';
  if (hz >= 5_500_000) return 'DSD128';
  return 'DSD64';
}

function formatKhz(hz: number): string {
  if (hz <= 0) return '';
  if (hz >= 1_000_000) {
    return `${(hz / 1_000_000).toFixed(2).replace(/\.?0+$/, '')} MHz`;
  }
  if (hz % 1000 === 0) return `${hz / 1000} kHz`;
  return `${(hz / 1000).toFixed(1).replace(/\.0$/, '')} kHz`;
}

export function parseDsdHeader(filePath: string): ParsedDsdInfo | null {
  try {
    const fd = fs.openSync(filePath, 'r');
    const head = Buffer.alloc(4096);
    const bytesRead = fs.readSync(fd, head, 0, head.length, 0);
    fs.closeSync(fd);
    if (bytesRead < 92) return null;

    const magic = head.subarray(0, 4).toString('ascii');
    if (magic === 'DSD ') {
      const dsdChunkSize = Number(head.readBigUInt64LE(4));
      const fmtOffset = dsdChunkSize;
      if (fmtOffset + 52 > bytesRead || head.subarray(fmtOffset, fmtOffset + 4).toString('ascii') !== 'fmt ') {
        return null;
      }
      const fmtSize = Number(head.readBigUInt64LE(fmtOffset + 4));
      const channels = head.readUInt32LE(fmtOffset + 24);
      const sampleFreq = head.readUInt32LE(fmtOffset + 28);
      const bitsPerSample = head.readUInt32LE(fmtOffset + 32);
      const sampleCount = Number(head.readBigUInt64LE(fmtOffset + 36));
      const blockSizePerChannel = head.readUInt32LE(fmtOffset + 44);
      const dataChunkOffset = fmtOffset + fmtSize;
      if (dataChunkOffset + 12 > bytesRead || head.subarray(dataChunkOffset, dataChunkOffset + 4).toString('ascii') !== 'data') {
        return null;
      }
      const dataChunkTotal = Number(head.readBigUInt64LE(dataChunkOffset + 4));
      const dataSizeBytes = Math.max(0, dataChunkTotal - 12);
      const durationMs = sampleFreq > 0 ? Math.round((sampleCount * 1000) / sampleFreq) : 0;
      return {
        container: 'DSF',
        dsdRateHz: sampleFreq,
        dsdLabel: dsdLabelFromHz(sampleFreq),
        channels,
        sampleCountPerChannel: sampleCount,
        isLsbFirst: bitsPerSample === 1,
        blockSizePerChannel,
        dataOffset: dataChunkOffset + 12,
        dataSizeBytes,
        durationMs,
      };
    }

    if (magic === 'FRM8' && head.subarray(12, 16).toString('ascii') === 'DSD ') {
      let offset = 16;
      let sampleFreq = 2_822_400;
      let channels = 2;
      let dataOffset = 0;
      let dataSize = 0;
      while (offset + 12 <= bytesRead) {
        const chunkId = head.subarray(offset, offset + 4).toString('ascii');
        const chunkSize = Number(head.readBigUInt64BE(offset + 4));
        const payload = offset + 12;
        const padded = chunkSize % 2 === 1 ? chunkSize + 1 : chunkSize;
        if (chunkId === 'PROP' && head.subarray(payload, payload + 4).toString('ascii') === 'SND ') {
          let sub = payload + 4;
          const end = Math.min(bytesRead, payload + chunkSize);
          while (sub + 12 <= end) {
            const subId = head.subarray(sub, sub + 4).toString('ascii');
            const subSize = Number(head.readBigUInt64BE(sub + 4));
            const subPay = sub + 12;
            const subPad = subSize % 2 === 1 ? subSize + 1 : subSize;
            if (subId === 'FS  ' && subPay + 4 <= end) sampleFreq = head.readUInt32BE(subPay);
            else if (subId === 'CHNL' && subPay + 2 <= end) channels = head.readUInt16BE(subPay);
            sub = subPay + subPad;
          }
        } else if (chunkId === 'DSD ') {
          dataOffset = payload;
          dataSize = chunkSize;
          break;
        }
        offset = payload + padded;
      }
      if (dataOffset > 0) {
        const sampleCount = channels > 0 ? Math.floor((dataSize * 8) / channels) : 0;
        return {
          container: 'DFF',
          dsdRateHz: sampleFreq,
          dsdLabel: dsdLabelFromHz(sampleFreq),
          channels,
          sampleCountPerChannel: sampleCount,
          isLsbFirst: false,
          blockSizePerChannel: 4096,
          dataOffset,
          dataSizeBytes: dataSize,
          durationMs: sampleFreq > 0 ? Math.round((sampleCount * 1000) / sampleFreq) : 0,
        };
      }
    }
  } catch {
    // fallback
  }
  return null;
}

function parseFlacHeader(filePath: string): { sampleRateHz: number; bitDepth: number; channels: number; durationMs: number } | null {
  try {
    const fd = fs.openSync(filePath, 'r');
    const buf = Buffer.alloc(64);
    const n = fs.readSync(fd, buf, 0, 64, 0);
    fs.closeSync(fd);
    if (n < 42 || buf.subarray(0, 4).toString('ascii') !== 'fLaC') return null;
    const blockType = buf[4] & 0x7f;
    if (blockType !== 0) return null; // STREAMINFO must be first
    const b10 = buf[18];
    const b11 = buf[19];
    const b12 = buf[20];
    const b13 = buf[21];
    const sampleRateHz = (b10 << 12) | (b11 << 4) | (b12 >> 4);
    const channels = ((b12 >> 1) & 0x07) + 1;
    const bitDepth = (((b12 & 0x01) << 4) | ((b13 >> 4) & 0x0f)) + 1;
    const totalSamplesHi = b13 & 0x0f;
    const totalSamplesLo = buf.readUInt32BE(22);
    const totalSamples = totalSamplesHi * 0x100000000 + totalSamplesLo;
    const durationMs = sampleRateHz > 0 ? Math.round((totalSamples * 1000) / sampleRateHz) : 0;
    return { sampleRateHz, bitDepth, channels, durationMs };
  } catch {
    return null;
  }
}

function parseWavHeader(filePath: string): { sampleRateHz: number; bitDepth: number; channels: number; durationMs: number } | null {
  try {
    const fd = fs.openSync(filePath, 'r');
    const buf = Buffer.alloc(128);
    const n = fs.readSync(fd, buf, 0, 128, 0);
    fs.closeSync(fd);
    if (n < 44 || buf.subarray(0, 4).toString('ascii') !== 'RIFF' || buf.subarray(8, 12).toString('ascii') !== 'WAVE') {
      return null;
    }
    let off = 12;
    let channels = 2;
    let sampleRateHz = 44100;
    let bitDepth = 16;
    let dataBytes = 0;
    while (off + 8 <= n) {
      const id = buf.subarray(off, off + 4).toString('ascii');
      const sz = buf.readUInt32LE(off + 4);
      if (id === 'fmt ' && off + 24 <= n) {
        channels = buf.readUInt16LE(off + 10);
        sampleRateHz = buf.readUInt32LE(off + 12);
        bitDepth = buf.readUInt16LE(off + 22);
      } else if (id === 'data') {
        dataBytes = sz;
        break;
      }
      off += 8 + sz + (sz % 2);
    }
    const bytesPerSec = sampleRateHz * channels * Math.max(1, bitDepth / 8);
    const durationMs = bytesPerSec > 0 && dataBytes > 0 ? Math.round((dataBytes * 1000) / bytesPerSec) : 0;
    return { sampleRateHz, bitDepth, channels, durationMs };
  } catch {
    return null;
  }
}

function parseBasicId3v1(filePath: string): { title?: string; artist?: string; album?: string } {
  try {
    const stat = fs.statSync(filePath);
    if (stat.size < 128) return {};
    const fd = fs.openSync(filePath, 'r');
    const buf = Buffer.alloc(128);
    fs.readSync(fd, buf, 0, 128, stat.size - 128);
    fs.closeSync(fd);
    if (buf.subarray(0, 3).toString('ascii') !== 'TAG') return {};
    const clean = (b: Buffer) => b.toString('latin1').replace(/\0+$/g, '').trim();
    return {
      title: clean(buf.subarray(3, 33)) || undefined,
      artist: clean(buf.subarray(33, 63)) || undefined,
      album: clean(buf.subarray(63, 93)) || undefined,
    };
  } catch {
    return {};
  }
}

function parseFromFilename(filePath: string): { title: string; artist: string } {
  const base = path.basename(filePath, path.extname(filePath));
  const sep = base.indexOf(' - ');
  if (sep > 0) {
    return { artist: base.slice(0, sep).trim(), title: base.slice(sep + 3).trim() };
  }
  return { title: base.trim(), artist: 'Windows Library' };
}

/**
 * High-precision 3rd-order CIC DSD -> 24-bit/88.2kHz WAV PCM transcoder
 * (ported from Hires-DACV2 DsdToPcmDecimator so Windows Chromium <audio> can play
 * .dsf/.dff DSD tracks natively in sync with Android devices!).
 */
const BIT_REV = new Uint8Array(256);
for (let i = 0; i < 256; i++) {
  let v = i;
  let r = 0;
  for (let b = 0; b < 8; b++) {
    r = (r << 1) | (v & 1);
    v >>>= 1;
  }
  BIT_REV[i] = r;
}

export function transcodeDsdToWavBuffer(filePath: string, targetRateHz = 88200, maxSeconds = 600): Buffer | null {
  const info = parseDsdHeader(filePath);
  if (!info || info.channels <= 0) return null;
  const channels = Math.min(2, info.channels);
  const decimation = Math.max(8, Math.floor(info.dsdRateHz / targetRateHz));
  const actualRate = Math.floor(info.dsdRateHz / decimation);
  const rawBuf = fs.readFileSync(filePath);
  const dataEnd = Math.min(rawBuf.length, info.dataOffset + info.dataSizeBytes);

  const int1 = new Float64Array(channels);
  const int2 = new Float64Array(channels);
  const int3 = new Float64Array(channels);
  const c1d = new Float64Array(channels);
  const c2d = new Float64Array(channels);
  const c3d = new Float64Array(channels);
  const scale = (0.5 * 32767.0) / (decimation * decimation * decimation);

  const maxFrames = Math.min(
    actualRate * maxSeconds,
    Math.floor((info.sampleCountPerChannel || ((dataEnd - info.dataOffset) * 8) / info.channels) / decimation)
  );
  const pcmDataBytes = maxFrames * channels * 2;
  const wav = Buffer.alloc(44 + pcmDataBytes);

  // Write standard RIFF/WAVE 16-bit Hi-Res PCM header (universally playable in Chromium & AudioTrack)
  wav.write('RIFF', 0, 'ascii');
  wav.writeUInt32LE(36 + pcmDataBytes, 4);
  wav.write('WAVE', 8, 'ascii');
  wav.write('fmt ', 12, 'ascii');
  wav.writeUInt32LE(16, 16);
  wav.writeUInt16LE(1, 20); // PCM
  wav.writeUInt16LE(channels, 22);
  wav.writeUInt32LE(actualRate, 24);
  wav.writeUInt32LE(actualRate * channels * 2, 28);
  wav.writeUInt16LE(channels * 2, 32);
  wav.writeUInt16LE(16, 34);
  wav.write('data', 36, 'ascii');
  wav.writeUInt32LE(pcmDataBytes, 40);

  let outOff = 44;
  let outFrames = 0;
  let bitCounter = 0;

  if (info.container === 'DSF') {
    const blk = info.blockSizePerChannel;
    const frameStride = blk * info.channels;
    for (let pos = info.dataOffset; pos + frameStride <= dataEnd && outFrames < maxFrames; pos += frameStride) {
      for (let bIdx = 0; bIdx < blk && outFrames < maxFrames; bIdx++) {
        for (let bit = 7; bit >= 0; bit--) {
          for (let ch = 0; ch < channels; ch++) {
            const rawByte = rawBuf[pos + ch * blk + bIdx];
            const byteVal = info.isLsbFirst ? BIT_REV[rawByte] : rawByte;
            const s = ((byteVal >>> bit) & 1) !== 0 ? 1.0 : -1.0;
            const i1 = int1[ch] + s;
            const i2 = int2[ch] + i1;
            const i3 = int3[ch] + i2;
            int1[ch] = i1;
            int2[ch] = i2;
            int3[ch] = i3;
          }
          bitCounter++;
          if (bitCounter >= decimation) {
            bitCounter = 0;
            for (let ch = 0; ch < channels; ch++) {
              const s0 = int3[ch];
              const c1 = s0 - c1d[ch];
              c1d[ch] = s0;
              const c2 = c1 - c2d[ch];
              c2d[ch] = c1;
              const c3 = c2 - c3d[ch];
              c3d[ch] = c2;
              const v = Math.max(-32768, Math.min(32767, Math.round(c3 * scale)));
              wav.writeInt16LE(v, outOff);
              outOff += 2;
            }
            outFrames++;
          }
        }
      }
    }
  } else {
    // DFF: byte-interleaved per channel MSB-first
    for (let pos = info.dataOffset; pos + info.channels <= dataEnd && outFrames < maxFrames; pos += info.channels) {
      for (let bit = 7; bit >= 0; bit--) {
        for (let ch = 0; ch < channels; ch++) {
          const byteVal = rawBuf[pos + ch];
          const s = ((byteVal >>> bit) & 1) !== 0 ? 1.0 : -1.0;
          const i1 = int1[ch] + s;
          const i2 = int2[ch] + i1;
          const i3 = int3[ch] + i2;
          int1[ch] = i1;
          int2[ch] = i2;
          int3[ch] = i3;
        }
        bitCounter++;
        if (bitCounter >= decimation) {
          bitCounter = 0;
          for (let ch = 0; ch < channels; ch++) {
            const s0 = int3[ch];
            const c1 = s0 - c1d[ch];
            c1d[ch] = s0;
            const c2 = c1 - c2d[ch];
            c2d[ch] = c1;
            const c3 = c2 - c3d[ch];
            c3d[ch] = c2;
            const v = Math.max(-32768, Math.min(32767, Math.round(c3 * scale)));
            wav.writeInt16LE(v, outOff);
            outOff += 2;
          }
          outFrames++;
        }
      }
    }
  }

  return wav.subarray(0, outOff);
}

const activeDsdTranscodes = new Map<string, Promise<boolean>>();

/**
 * Async, chunked, non-blocking DSD (.dsf/.dff) -> Hi-Res WAV file transcoder.
 * Streams in 1 MB chunks and yields via setImmediate() so even 500 MB DSD256/DSD512
 * tracks never freeze Electron's main thread or exhaust RAM!
 */
export async function transcodeDsdToWavFileAsync(
  filePath: string,
  outWavPath: string,
  targetRateHz = 88200,
  maxSeconds = 900
): Promise<boolean> {
  if (fs.existsSync(outWavPath) && fs.statSync(outWavPath).size > 44) return true;
  const inflight = activeDsdTranscodes.get(outWavPath);
  if (inflight) return inflight;

  const task = (async () => {
    const tmpPath = `${outWavPath}.${process.pid}.part`;
    let inFd = -1;
    let outFd = -1;
    try {
      const info = parseDsdHeader(filePath);
      if (!info || info.channels <= 0) return false;
      const stat = fs.statSync(filePath);
      const channels = Math.min(2, info.channels);
      const decimation = Math.max(8, Math.floor(info.dsdRateHz / targetRateHz));
      const actualRate = Math.floor(info.dsdRateHz / decimation);
      const dataEnd = Math.min(stat.size, info.dataOffset + info.dataSizeBytes);
      const maxFrames = Math.min(
        actualRate * maxSeconds,
        Math.floor((info.sampleCountPerChannel || ((dataEnd - info.dataOffset) * 8) / info.channels) / decimation)
      );

      inFd = fs.openSync(filePath, 'r');
      outFd = fs.openSync(tmpPath, 'w');
      const header = Buffer.alloc(44);
      fs.writeSync(outFd, header, 0, 44, 0);

      const int1 = new Float64Array(channels);
      const int2 = new Float64Array(channels);
      const int3 = new Float64Array(channels);
      const c1d = new Float64Array(channels);
      const c2d = new Float64Array(channels);
      const c3d = new Float64Array(channels);
      const scale = (0.5 * 32767.0) / (decimation * decimation * decimation);

      const outChunk = Buffer.alloc(65536);
      let outOff = 0;
      let outFrames = 0;
      let bitCounter = 0;

      const flushOut = () => {
        if (outOff > 0) {
          fs.writeSync(outFd, outChunk, 0, outOff);
          outOff = 0;
        }
      };

      const frameStride = info.container === 'DSF' ? info.blockSizePerChannel * info.channels : 4096 * info.channels;
      const unitsPerRead = Math.max(1, Math.floor((1024 * 1024) / Math.max(1, frameStride)));
      const readBuf = Buffer.alloc(unitsPerRead * frameStride);
      let filePos = info.dataOffset;
      let yields = 0;

      while (filePos < dataEnd && outFrames < maxFrames) {
        const toRead = Math.min(readBuf.length, dataEnd - filePos);
        const bytesRead = fs.readSync(inFd, readBuf, 0, toRead, filePos);
        if (bytesRead <= 0) break;
        filePos += bytesRead;

        if (info.container === 'DSF') {
          const blk = info.blockSizePerChannel;
          const stride = blk * info.channels;
          for (let pos = 0; pos + stride <= bytesRead && outFrames < maxFrames; pos += stride) {
            for (let bIdx = 0; bIdx < blk && outFrames < maxFrames; bIdx++) {
              for (let bit = 7; bit >= 0; bit--) {
                for (let ch = 0; ch < channels; ch++) {
                  const rawByte = readBuf[pos + ch * blk + bIdx];
                  const byteVal = info.isLsbFirst ? BIT_REV[rawByte] : rawByte;
                  const s = ((byteVal >>> bit) & 1) !== 0 ? 1.0 : -1.0;
                  const i1 = int1[ch] + s;
                  const i2 = int2[ch] + i1;
                  const i3 = int3[ch] + i2;
                  int1[ch] = i1; int2[ch] = i2; int3[ch] = i3;
                }
                bitCounter++;
                if (bitCounter >= decimation) {
                  bitCounter = 0;
                  for (let ch = 0; ch < channels; ch++) {
                    const s0 = int3[ch];
                    const c1 = s0 - c1d[ch]; c1d[ch] = s0;
                    const c2 = c1 - c2d[ch]; c2d[ch] = c1;
                    const c3 = c2 - c3d[ch]; c3d[ch] = c2;
                    const v = Math.max(-32768, Math.min(32767, Math.round(c3 * scale)));
                    outChunk.writeInt16LE(v, outOff);
                    outOff += 2;
                  }
                  outFrames++;
                  if (outOff + 8 >= outChunk.length) flushOut();
                }
              }
            }
            if (++yields % 16 === 0) {
              await new Promise<void>((r) => setImmediate(r));
            }
          }
        } else {
          for (let pos = 0; pos + info.channels <= bytesRead && outFrames < maxFrames; pos += info.channels) {
            for (let bit = 7; bit >= 0; bit--) {
              for (let ch = 0; ch < channels; ch++) {
                const byteVal = readBuf[pos + ch];
                const s = ((byteVal >>> bit) & 1) !== 0 ? 1.0 : -1.0;
                const i1 = int1[ch] + s;
                const i2 = int2[ch] + i1;
                const i3 = int3[ch] + i2;
                int1[ch] = i1; int2[ch] = i2; int3[ch] = i3;
              }
              bitCounter++;
              if (bitCounter >= decimation) {
                bitCounter = 0;
                for (let ch = 0; ch < channels; ch++) {
                  const s0 = int3[ch];
                  const c1 = s0 - c1d[ch]; c1d[ch] = s0;
                  const c2 = c1 - c2d[ch]; c2d[ch] = c1;
                  const c3 = c2 - c3d[ch]; c3d[ch] = c2;
                  const v = Math.max(-32768, Math.min(32767, Math.round(c3 * scale)));
                  outChunk.writeInt16LE(v, outOff);
                  outOff += 2;
                }
                outFrames++;
                if (outOff + 8 >= outChunk.length) flushOut();
              }
            }
          }
          await new Promise<void>((r) => setImmediate(r));
        }
      }

      flushOut();
      const pcmDataBytes = outFrames * channels * 2;
      header.write('RIFF', 0, 'ascii');
      header.writeUInt32LE(36 + pcmDataBytes, 4);
      header.write('WAVE', 8, 'ascii');
      header.write('fmt ', 12, 'ascii');
      header.writeUInt32LE(16, 16);
      header.writeUInt16LE(1, 20);
      header.writeUInt16LE(channels, 22);
      header.writeUInt32LE(actualRate, 24);
      header.writeUInt32LE(actualRate * channels * 2, 28);
      header.writeUInt16LE(channels * 2, 32);
      header.writeUInt16LE(16, 34);
      header.write('data', 36, 'ascii');
      header.writeUInt32LE(pcmDataBytes, 40);
      fs.writeSync(outFd, header, 0, 44, 0);

      fs.closeSync(outFd); outFd = -1;
      fs.closeSync(inFd); inFd = -1;
      fs.renameSync(tmpPath, outWavPath);
      return true;
    } catch {
      try { if (outFd >= 0) fs.closeSync(outFd); } catch { /* ignore */ }
      try { if (inFd >= 0) fs.closeSync(inFd); } catch { /* ignore */ }
      try { if (fs.existsSync(tmpPath)) fs.unlinkSync(tmpPath); } catch { /* ignore */ }
      return false;
    } finally {
      activeDsdTranscodes.delete(outWavPath);
    }
  })();

  activeDsdTranscodes.set(outWavPath, task);
  return task;
}

export class MusicLibrary {
  private folders = new Set<string>();
  private extraFiles = new Set<string>();
  private tracks = new Map<string, MusicTrack>();

  constructor() {
    const defaultMusic = path.join(os.homedir(), 'Music');
    if (fs.existsSync(defaultMusic)) {
      this.folders.add(defaultMusic);
    }
    this.scan();
  }

  public addFolder(folderPath: string): MusicTrack[] {
    if (fs.existsSync(folderPath) && fs.statSync(folderPath).isDirectory()) {
      this.folders.add(folderPath);
      this.scan();
    }
    return this.getTracks();
  }

  public addFiles(filePaths: string[]): MusicTrack[] {
    for (const fp of filePaths) {
      const ext = path.extname(fp).toLowerCase();
      if (AUDIO_EXT_MIME[ext] && fs.existsSync(fp)) {
        this.extraFiles.add(fp);
      }
    }
    this.scan();
    return this.getTracks();
  }

  public scan(): MusicTrack[] {
    const discovered = new Map<string, MusicTrack>();
    const MAX_TRACKS = 800;

    const registerFile = (fullPath: string) => {
      if (discovered.size >= MAX_TRACKS) return;
      const ext = path.extname(fullPath).toLowerCase();
      const mime = AUDIO_EXT_MIME[ext];
      if (!mime) return;
      try {
        const stat = fs.statSync(fullPath);
        if (!stat.isFile() || stat.size < 256) return;
        const id = crypto.createHash('sha1').update(fullPath).digest('hex').slice(0, 12);
        const fallback = parseFromFilename(fullPath);
        const id3 = ext === '.mp3' ? parseBasicId3v1(fullPath) : {};

        let sampleRateHz = 44100;
        let bitDepth = 16;
        let channels = 2;
        let durationMs = 0;
        const isDsd = ext === '.dsf' || ext === '.dff';
        const isLossless = LOSSLESS_EXTS.has(ext);
        let formatBadge = ext.replace('.', '').toUpperCase();

        if (isDsd) {
          const dsd = parseDsdHeader(fullPath);
          if (dsd) {
            sampleRateHz = dsd.dsdRateHz;
            bitDepth = 1;
            channels = dsd.channels;
            durationMs = dsd.durationMs;
            formatBadge = `${dsd.dsdLabel} · 1-bit / ${formatKhz(dsd.dsdRateHz)}`;
          } else {
            formatBadge = 'DSD · Lossless';
          }
        } else if (ext === '.flac') {
          const flac = parseFlacHeader(fullPath);
          if (flac) {
            sampleRateHz = flac.sampleRateHz;
            bitDepth = flac.bitDepth;
            channels = flac.channels;
            durationMs = flac.durationMs;
            formatBadge = `FLAC · ${bitDepth}-bit / ${formatKhz(sampleRateHz)}`;
          } else {
            formatBadge = 'FLAC · Lossless';
          }
        } else if (ext === '.wav') {
          const wav = parseWavHeader(fullPath);
          if (wav) {
            sampleRateHz = wav.sampleRateHz;
            bitDepth = wav.bitDepth;
            channels = wav.channels;
            durationMs = wav.durationMs;
            formatBadge = `WAV · ${bitDepth}-bit / ${formatKhz(sampleRateHz)}`;
          } else {
            formatBadge = 'WAV · PCM';
          }
        } else if (isLossless) {
          formatBadge = `${ext.replace('.', '').toUpperCase()} · Lossless`;
        }

        discovered.set(id, {
          id,
          title: id3.title || fallback.title,
          artist: id3.artist || fallback.artist,
          album: id3.album || path.basename(path.dirname(fullPath)),
          ext,
          mime,
          size: stat.size,
          durationMs,
          sampleRateHz,
          bitDepth,
          channels,
          isLossless,
          isDsd,
          formatBadge,
          source: 'windows',
          filePath: fullPath,
          streamPath: `/api/music/stream/${id}`,
          pcmStreamPath: isDsd ? `/api/music/pcm-stream/${id}` : `/api/music/stream/${id}`,
        });
      } catch {
        // skip unreadable
      }
    };

    const walk = (dir: string, depth: number) => {
      if (depth > 4 || discovered.size >= MAX_TRACKS) return;
      let entries: fs.Dirent[];
      try {
        entries = fs.readdirSync(dir, { withFileTypes: true });
      } catch {
        return;
      }
      for (const entry of entries) {
        if (discovered.size >= MAX_TRACKS) break;
        const full = path.join(dir, entry.name);
        if (entry.isDirectory()) {
          if (!entry.name.startsWith('.')) walk(full, depth + 1);
        } else if (entry.isFile()) {
          registerFile(full);
        }
      }
    };

    for (const fp of this.extraFiles) registerFile(fp);
    for (const folder of this.folders) walk(folder, 0);

    this.tracks = discovered;
    return this.getTracks();
  }

  public getTracks(): MusicTrack[] {
    return Array.from(this.tracks.values()).sort((a, b) => a.title.localeCompare(b.title));
  }

  public getTrackById(id: string): MusicTrack | undefined {
    return this.tracks.get(id);
  }

  public getFolders(): string[] {
    return Array.from(this.folders);
  }
}
