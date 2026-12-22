import { spawn, ChildProcessWithoutNullStreams } from 'child_process';
import { duoLogger } from './duoLogger';

const AUDIO_MAGIC = 0x44554f41; // "DUOA"
const SAMPLE_RATE = 48000;
const CHANNELS = 2;
const CHUNK_FRAMES = 960; // 20ms @ 48kHz (50 pkt/sec)
const CHUNK_BYTES = CHUNK_FRAMES * CHANNELS * 2; // 3840 bytes

/**
 * Windows 10 (2004+) / Windows 11 Pre-Master-Volume WASAPI Process Loopback Helper.
 *
 * Uses `ActivateAudioInterfaceAsync("VAD\\Process_Loopback", ...)` with
 * `PROCESS_LOOPBACK_MODE_EXCLUDE_TARGET_PROCESS_TREE` (excluding DUO's own PID).
 * Because Windows Process Loopback taps all application audio streams BEFORE
 * `IAudioEndpointVolume` (Windows Master Volume & Mute), muting or lowering the Host PC
 * speakers to 0% NEVER affects or silences audio streamed to connected Android/PC devices!
 *
 * - stderr carries control/status lines: `READY\n` or `ERR:...\n`
 * - stdout carries 100% pure binary 48kHz 16-bit Stereo PCM frames.
 */
const PROCESS_LOOPBACK_PS_SCRIPT = `
param([uint32]$ExcludePid)
$ErrorActionPreference = 'Stop'
$code = @"
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

public static class DuoWasapiProcessLoopback {
    const string VIRTUAL_AUDIO_DEVICE_PROCESS_LOOPBACK = "VAD\\\\Process_Loopback";
    static readonly Guid IID_IAudioClient = new Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2");
    static readonly Guid IID_IAudioCaptureClient = new Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317");

    [StructLayout(LayoutKind.Sequential)]
    struct AUDIOCLIENT_PROCESS_LOOPBACK_PARAMS {
        public uint TargetProcessId;
        public uint ProcessLoopbackMode; // 0 = INCLUDE, 1 = EXCLUDE_TARGET_PROCESS_TREE
    }
    [StructLayout(LayoutKind.Sequential)]
    struct AUDIOCLIENT_ACTIVATION_PARAMS {
        public uint ActivationType; // 1 = PROCESS_LOOPBACK
        public AUDIOCLIENT_PROCESS_LOOPBACK_PARAMS ProcessLoopbackParams;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct BLOB {
        public uint cbSize;
        public IntPtr pBlobData;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct PROPVARIANT {
        public ushort vt;
        public ushort r1, r2, r3;
        public BLOB blob;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct WAVEFORMATEX {
        public ushort wFormatTag, nChannels;
        public uint nSamplesPerSec, nAvgBytesPerSec;
        public ushort nBlockAlign, wBitsPerSample, cbSize;
    }

    [ComImport, Guid("94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAgileObject {}

    [ComImport, Guid("41D949AB-9862-444A-80F6-C261334DA5EB"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IActivateAudioInterfaceCompletionHandler {
        void ActivateCompleted([MarshalAs(UnmanagedType.Interface)] IActivateAudioInterfaceAsyncOperation op);
    }

    [ComImport, Guid("72A22D78-CDE4-431D-B8CC-843A71199B6D"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IActivateAudioInterfaceAsyncOperation {
        void GetActivateResult(out int activateResult, [MarshalAs(UnmanagedType.IUnknown)] out object activatedInterface);
    }

    [ComImport, Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioClient {
        int Initialize(int ShareMode, uint StreamFlags, long hnsBufferDuration, long hnsPeriodicity, ref WAVEFORMATEX pFormat, IntPtr AudioSessionGuid);
        int GetBufferSize(out uint pNumBufferFrames);
        int GetStreamLatency(out long phnsLatency);
        int GetCurrentPadding(out uint pNumPaddingFrames);
        int IsFormatSupported(int ShareMode, ref WAVEFORMATEX pFormat, out IntPtr ppClosestMatch);
        int GetMixFormat(out IntPtr ppDeviceFormat);
        int GetDevicePeriod(out long phnsDefaultDevicePeriod, out long phnsMinimumDevicePeriod);
        int Start();
        int Stop();
        int Reset();
        int SetEventHandle(IntPtr eventHandle);
        int GetService(ref Guid riid, [MarshalAs(UnmanagedType.IUnknown)] out object ppv);
    }

    [ComImport, Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioCaptureClient {
        int GetBuffer(out IntPtr ppData, out uint pNumFramesToRead, out uint pdwFlags, out ulong pu64DevicePosition, out ulong pu64QPCPosition);
        int ReleaseBuffer(uint NumFramesRead);
        int GetNextPacketSize(out uint pNumFramesInNextPacket);
    }

    [DllImport("Mmdevapi.dll", ExactSpelling = true, PreserveSig = false)]
    static extern void ActivateAudioInterfaceAsync(
        [MarshalAs(UnmanagedType.LPWStr)] string path,
        [MarshalAs(UnmanagedType.LPStruct)] Guid riid,
        ref PROPVARIANT ap,
        [MarshalAs(UnmanagedType.Interface)] IActivateAudioInterfaceCompletionHandler h,
        [MarshalAs(UnmanagedType.Interface)] out IActivateAudioInterfaceAsyncOperation op
    );

    class Handler : IActivateAudioInterfaceCompletionHandler, IAgileObject {
        public ManualResetEventSlim Done = new ManualResetEventSlim(false);
        public int Hr = -1;
        public object Obj = null;
        public void ActivateCompleted(IActivateAudioInterfaceAsyncOperation op) {
            op.GetActivateResult(out Hr, out Obj);
            Done.Set();
        }
    }

    static volatile bool running = true;

    public static void Run(uint excludePid) {
        var stdinThread = new Thread(() => {
            try {
                while (true) {
                    string line = Console.In.ReadLine();
                    if (line == null || line.Trim() == "STOP") {
                        running = false;
                        break;
                    }
                }
            } catch {
                running = false;
            }
        });
        stdinThread.IsBackground = true;
        stdinThread.Start();

        var worker = new Thread(() => {
            var ap = new AUDIOCLIENT_ACTIVATION_PARAMS {
                ActivationType = 1,
                ProcessLoopbackParams = new AUDIOCLIENT_PROCESS_LOOPBACK_PARAMS {
                    TargetProcessId = excludePid,
                    ProcessLoopbackMode = 1
                }
            };
            IntPtr pAp = Marshal.AllocHGlobal(Marshal.SizeOf(ap));
            try {
                Marshal.StructureToPtr(ap, pAp, false);
                var pv = new PROPVARIANT {
                    vt = 65,
                    blob = new BLOB { cbSize = (uint)Marshal.SizeOf(ap), pBlobData = pAp }
                };
                var h = new Handler();
                IActivateAudioInterfaceAsyncOperation op;
                ActivateAudioInterfaceAsync(VIRTUAL_AUDIO_DEVICE_PROCESS_LOOPBACK, IID_IAudioClient, ref pv, h, out op);
                if (!h.Done.Wait(4000) || h.Hr != 0 || h.Obj == null) {
                    Console.Error.WriteLine("ERR:ACTIVATE_0x" + h.Hr.ToString("X8"));
                    Console.Error.Flush();
                    return;
                }
                var ac = (IAudioClient)h.Obj;
                var wf = new WAVEFORMATEX {
                    wFormatTag = 1,
                    nChannels = 2,
                    nSamplesPerSec = 48000,
                    wBitsPerSample = 16,
                    nBlockAlign = 4,
                    nAvgBytesPerSec = 192000,
                    cbSize = 0
                };
                // AUDCLNT_STREAMFLAGS_LOOPBACK (0x20000) | AUTOCONVERTPCM (0x80000000) | SRC_DEFAULT_QUALITY (0x08000000)
                int hrInit = ac.Initialize(0, 0x88020000u, 200000, 0, ref wf, IntPtr.Zero);
                if (hrInit != 0) {
                    Console.Error.WriteLine("ERR:INIT_0x" + hrInit.ToString("X8"));
                    Console.Error.Flush();
                    return;
                }
                Guid capId = IID_IAudioCaptureClient;
                object capObj;
                int hrSvc = ac.GetService(ref capId, out capObj);
                if (hrSvc != 0 || capObj == null) {
                    Console.Error.WriteLine("ERR:SVC_0x" + hrSvc.ToString("X8"));
                    Console.Error.Flush();
                    return;
                }
                var cap = (IAudioCaptureClient)capObj;
                int hrStart = ac.Start();
                if (hrStart != 0) {
                    Console.Error.WriteLine("ERR:START_0x" + hrStart.ToString("X8"));
                    Console.Error.Flush();
                    return;
                }

                Console.Error.WriteLine("READY");
                Console.Error.Flush();

                Stream stdout = Console.OpenStandardOutput();
                byte[] copyBuf = new byte[19200];
                byte[] zeroBuf = new byte[3840];

                while (running) {
                    uint pkt;
                    bool gotAny = false;
                    while (running && cap.GetNextPacketSize(out pkt) == 0 && pkt > 0) {
                        IntPtr ptr;
                        uint frames;
                        uint flags;
                        ulong dp, qp;
                        int hrGet = cap.GetBuffer(out ptr, out frames, out flags, out dp, out qp);
                        if (hrGet != 0) break;
                        try {
                            if (frames > 0) {
                                int byteCount = (int)frames * 4;
                                if ((flags & 2) != 0 || ptr == IntPtr.Zero) {
                                    // AUDCLNT_BUFFERFLAGS_SILENT
                                    int rem = byteCount;
                                    while (rem > 0) {
                                        int step = Math.Min(rem, zeroBuf.Length);
                                        stdout.Write(zeroBuf, 0, step);
                                        rem -= step;
                                    }
                                } else {
                                    if (byteCount > copyBuf.Length) copyBuf = new byte[byteCount];
                                    Marshal.Copy(ptr, copyBuf, 0, byteCount);
                                    stdout.Write(copyBuf, 0, byteCount);
                                }
                                gotAny = true;
                            }
                        } finally {
                            cap.ReleaseBuffer(frames);
                        }
                    }
                    if (gotAny) {
                        stdout.Flush();
                    } else {
                        Thread.Sleep(5);
                    }
                }
                try { ac.Stop(); } catch {}
            } catch (Exception ex) {
                Console.Error.WriteLine("ERR:" + ex.Message);
                Console.Error.Flush();
            } finally {
                Marshal.FreeHGlobal(pAp);
            }
        });
        worker.SetApartmentState(ApartmentState.MTA);
        worker.Priority = ThreadPriority.AboveNormal;
        worker.Start();
        worker.Join();
    }
}
"@
Add-Type -TypeDefinition $code -Language CSharp
[DuoWasapiProcessLoopback]::Run($ExcludePid)
`;

export function packDuoaAudioPacket(pcmBytes: Buffer, timestampUs: number, winToAnd = true): Buffer {
  const out = Buffer.allocUnsafe(16 + pcmBytes.length);
  out.writeUInt32BE(AUDIO_MAGIC, 0);
  out.writeUInt8(winToAnd ? 1 : 0, 4);
  out.writeUInt8(CHANNELS, 5);
  out.writeUInt16BE(SAMPLE_RATE, 6);
  out.writeBigInt64BE(BigInt(Math.max(0, Math.round(timestampUs))), 8);
  pcmBytes.copy(out, 16);
  return out;
}

export class WasapiProcessLoopbackCapture {
  private proc: ChildProcessWithoutNullStreams | null = null;
  private active = false;
  private accum: Buffer = Buffer.alloc(0);
  private lastSoundMs = 0;
  private lastLevelEmitMs = 0;

  public isActive(): boolean {
    return this.active && this.proc !== null;
  }

  public async start(
    onPacket: (packet: Buffer) => void,
    onLevel?: (peak: number) => void
  ): Promise<{ ok: boolean; error?: string }> {
    if (process.platform !== 'win32') {
      return { ok: false, error: 'Only supported on Windows 10/11' };
    }
    this.stop();

    const encoded = Buffer.from(PROCESS_LOOPBACK_PS_SCRIPT, 'utf16le').toString('base64');
    const excludePid = process.pid >>> 0;

    return new Promise((resolve) => {
      let settled = false;
      const finish = (res: { ok: boolean; error?: string }) => {
        if (!settled) {
          settled = true;
          resolve(res);
        }
      };

      const child = spawn(
        'powershell.exe',
        [
          '-NoProfile',
          '-ExecutionPolicy',
          'Bypass',
          '-Command',
          `& { $b=[Convert]::FromBase64String('${encoded}'); $s=[Text.Encoding]::Unicode.GetString($b); & ([ScriptBlock]::Create($s)) -ExcludePid ${excludePid} }`,
        ],
        { windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] }
      );
      this.proc = child;
      this.accum = Buffer.alloc(0);
      this.lastSoundMs = Date.now();
      this.lastLevelEmitMs = 0;

      let errBuf = '';
      const timeout = setTimeout(() => {
        if (!settled && this.proc === child) {
          this.stop();
          finish({ ok: false, error: errBuf.trim() || 'Timeout starting WASAPI Process Loopback' });
        }
      }, 9000);

      child.stderr.on('data', (chunk: Buffer) => {
        errBuf += chunk.toString('utf8');
        const lines = errBuf.split(/\r?\n/);
        errBuf = lines.pop() || '';
        for (const raw of lines) {
          const line = raw.trim();
          if (line === 'READY') {
            clearTimeout(timeout);
            this.active = true;
            duoLogger.info(
              'audio',
              `Started Pre-Master-Volume WASAPI Process Loopback @ 48kHz (excludePid=${excludePid}) — Host volume independent from connected speakers!`
            );
            finish({ ok: true });
          } else if (line.startsWith('ERR:')) {
            clearTimeout(timeout);
            const msg = line.slice(4);
            duoLogger.warn('audio', `WASAPI Process Loopback error: ${msg}`);
            this.stop();
            finish({ ok: false, error: msg });
          }
        }
      });

      child.stdout.on('data', (chunk: Buffer) => {
        if (!this.active || this.proc !== child) return;
        this.accum = this.accum.length > 0 ? Buffer.concat([this.accum, chunk]) : chunk;
        let offset = 0;
        while (this.accum.length - offset >= CHUNK_BYTES) {
          const slice = this.accum.subarray(offset, offset + CHUNK_BYTES);
          offset += CHUNK_BYTES;

          let maxAbs = 0;
          for (let i = 0; i < CHUNK_BYTES; i += 2) {
            const s = slice.readInt16LE(i);
            const a = s < 0 ? -s : s;
            if (a > maxAbs) maxAbs = a;
          }
          const peak = Math.min(1, maxAbs / 32768);
          const nowMs = Date.now();
          if (nowMs - this.lastLevelEmitMs >= 80) {
            this.lastLevelEmitMs = nowMs;
            onLevel?.(peak);
          }

          if (peak > 0.00015) {
            this.lastSoundMs = nowMs;
          } else if (nowMs - this.lastSoundMs > 1200) {
            // Skip pure silence after 1.2s hang-time so idle streams don't waste Wi-Fi bandwidth
            continue;
          }

          const packet = packDuoaAudioPacket(slice, Number(process.hrtime.bigint() / 1000n), true);
          onPacket(packet);
        }
        if (offset > 0) {
          this.accum = offset === this.accum.length ? Buffer.alloc(0) : Buffer.from(this.accum.subarray(offset));
        }
      });

      child.on('exit', () => {
        clearTimeout(timeout);
        if (this.proc === child) {
          this.proc = null;
          this.active = false;
          this.accum = Buffer.alloc(0);
          onLevel?.(0);
          finish({ ok: false, error: errBuf.trim() || 'WASAPI Process Loopback exited' });
        }
      });
    });
  }

  public stop(): void {
    const child = this.proc;
    this.proc = null;
    this.active = false;
    this.accum = Buffer.alloc(0);
    if (child) {
      try {
        child.stdin.write('STOP\n');
        child.stdin.end();
      } catch {
        // ignore
      }
      setTimeout(() => {
        try {
          if (!child.killed) child.kill();
        } catch {
          // ignore
        }
      }, 600);
    }
  }
}
