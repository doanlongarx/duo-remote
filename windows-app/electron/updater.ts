import fs from 'fs';
import os from 'os';
import path from 'path';
import { Readable } from 'stream';

export const APP_VERSION = '6.14.10';
export const GITHUB_REPO = 'doanlongarx/duo-remote';

export interface OnlineUpdateInfo {
  currentVersion: string;
  latestVersion: string;
  updateAvailable: boolean;
  releaseName: string;
  releaseNotes: string;
  htmlUrl: string;
  publishedAt: string;
  apkDownloadUrl: string;
  windowsDownloadUrl: string;
  windowsAssetName: string;
  error?: string;
}

export interface UpdateDownloadProgress {
  status: 'downloading' | 'waiting_network' | 'done' | 'error';
  percent: number;
  downloadedBytes: number;
  totalBytes: number;
  resumedFromBytes: number;
  message: string;
}

interface UpdateMeta {
  url: string;
  expectedSize: number;
  etag: string;
}

export function compareSemVer(a: string, b: string): number {
  const pa = a.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  const pb = b.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  for (let i = 0; i < 3; i++) {
    const diff = (pa[i] || 0) - (pb[i] || 0);
    if (diff !== 0) return diff;
  }
  return 0;
}

function parseContentRange(header: string | null): { start: number; end: number; total: number } | null {
  if (!header) return null;
  const full = /bytes\s+(\d+)-(\d+)\/(\d+|\*)/i.exec(header);
  if (full) {
    return {
      start: parseInt(full[1], 10),
      end: parseInt(full[2], 10),
      total: full[3] === '*' ? -1 : parseInt(full[3], 10),
    };
  }
  const star = /bytes\s+\*\/(\d+)/i.exec(header);
  if (star) {
    return { start: -1, end: -1, total: parseInt(star[1], 10) };
  }
  return null;
}

function verifyDownloadedBinary(filePath: string, expectedSize: number, fileName: string): boolean {
  try {
    if (!fs.existsSync(filePath)) return false;
    const stat = fs.statSync(filePath);
    if (stat.size < 4096) return false;
    if (expectedSize > 0 && stat.size !== expectedSize) return false;
    if (/\.exe$/i.test(fileName)) {
      const fd = fs.openSync(filePath, 'r');
      const hdr = Buffer.alloc(2);
      const read = fs.readSync(fd, hdr, 0, 2, 0);
      fs.closeSync(fd);
      if (read < 2 || hdr[0] !== 0x4d || hdr[1] !== 0x5a) return false; // PE 'MZ' magic
    }
    return true;
  } catch {
    return false;
  }
}

function readUpdateMeta(metaPath: string): UpdateMeta | null {
  try {
    if (!fs.existsSync(metaPath)) return null;
    const raw = JSON.parse(fs.readFileSync(metaPath, 'utf-8')) as Partial<UpdateMeta>;
    return {
      url: String(raw.url || ''),
      expectedSize: Number(raw.expectedSize || -1),
      etag: String(raw.etag || ''),
    };
  } catch {
    return null;
  }
}

function writeUpdateMeta(metaPath: string, meta: UpdateMeta): void {
  try {
    fs.writeFileSync(metaPath, JSON.stringify(meta), 'utf-8');
  } catch {
    // ignore
  }
}

export async function checkOnlineUpdate(repo = GITHUB_REPO): Promise<OnlineUpdateInfo> {
  const fallback: OnlineUpdateInfo = {
    currentVersion: APP_VERSION,
    latestVersion: APP_VERSION,
    updateAvailable: false,
    releaseName: `DUO v${APP_VERSION}`,
    releaseNotes: '',
    htmlUrl: `https://github.com/${repo}/releases`,
    publishedAt: '',
    apkDownloadUrl: '',
    windowsDownloadUrl: '',
    windowsAssetName: '',
  };

  try {
    const res = await fetch(`https://api.github.com/repos/${repo}/releases/latest`, {
      headers: {
        Accept: 'application/vnd.github+json',
        'User-Agent': `DUO-Remote/${APP_VERSION}`,
      },
    });
    if (!res.ok) {
      return { ...fallback, error: `GitHub Releases HTTP ${res.status}` };
    }
    const json = (await res.json()) as {
      tag_name?: string;
      name?: string;
      body?: string;
      html_url?: string;
      published_at?: string;
      assets?: Array<{ name: string; browser_download_url: string }>;
    };
    const latestTag = json.tag_name || APP_VERSION;
    const latestClean = latestTag.replace(/^v/i, '');
    const assets = json.assets || [];
    const apk = assets.find((a) => a.name.toLowerCase().endsWith('.apk'));
    // Always prioritize Windows .exe releases (Setup installer .exe first, then Portable .exe, then any .exe)
    const winAsset =
      assets.find((a) => /setup.*\.exe$/i.test(a.name)) ||
      assets.find((a) => a.name.toLowerCase().endsWith('.exe')) ||
      assets.find((a) => /\.(msi|zip)$/i.test(a.name));

    return {
      currentVersion: APP_VERSION,
      latestVersion: latestClean,
      updateAvailable: compareSemVer(latestClean, APP_VERSION) > 0,
      releaseName: json.name || latestTag,
      releaseNotes: json.body || '',
      htmlUrl: json.html_url || fallback.htmlUrl,
      publishedAt: json.published_at || '',
      apkDownloadUrl: apk?.browser_download_url || '',
      windowsDownloadUrl: winAsset?.browser_download_url || json.html_url || '',
      windowsAssetName: winAsset?.name || `DUO-Setup-${latestClean}.exe`,
    };
  } catch (err) {
    return {
      ...fallback,
      error: err instanceof Error ? err.message : 'Unable to check GitHub updates',
    };
  }
}

/**
 * Crash-safe, HTTP Range resumable update downloader:
 * - Streams to `<dest>.part` + `<dest>.meta.json` instead of buffering the full EXE in RAM.
 * - Automatically resumes from the exact saved byte offset (`Range: bytes=N-` + `If-Range: ETag`)
 *   whenever internet drops or the download is restarted later.
 * - Verifies exact Content-Length & PE 'MZ' binary header before atomic rename to final `.exe`.
 */
export async function downloadUpdateAsset(
  downloadUrl: string,
  fileName: string,
  onProgress?: (p: UpdateDownloadProgress) => void
): Promise<{ ok: boolean; filePath?: string; resumedFromBytes?: number; error?: string }> {
  try {
    const dir = path.join(os.homedir(), 'Downloads', 'DUO', 'Updates');
    fs.mkdirSync(dir, { recursive: true });
    const safeName = fileName.replace(/[^a-zA-Z0-9._-]/g, '_');
    const dest = path.join(dir, safeName);
    const partPath = `${dest}.part`;
    const metaPath = `${dest}.meta.json`;

    let meta = readUpdateMeta(metaPath);
    if (meta && meta.url !== downloadUrl) {
      try { fs.unlinkSync(partPath); } catch { /* ignore */ }
      try { fs.unlinkSync(metaPath); } catch { /* ignore */ }
      meta = null;
    }

    let expectedSize = meta?.expectedSize ?? -1;
    let savedEtag = meta?.etag ?? '';

    // Fast path: already completely downloaded & verified earlier!
    if (fs.existsSync(dest) && verifyDownloadedBinary(dest, expectedSize, safeName)) {
      const sz = fs.statSync(dest).size;
      onProgress?.({
        status: 'done',
        percent: 100,
        downloadedBytes: sz,
        totalBytes: sz,
        resumedFromBytes: sz,
        message: `Đã tải sẵn ${safeName} (100%)`,
      });
      return { ok: true, filePath: dest, resumedFromBytes: sz };
    }

    const initialPartSize = fs.existsSync(partPath) ? fs.statSync(partPath).size : 0;
    const maxAttempts = 18;
    let completed = false;

    for (let attempt = 1; attempt <= maxAttempts && !completed; attempt++) {
      let resumeOffset = fs.existsSync(partPath) ? fs.statSync(partPath).size : 0;
      if (expectedSize > 0 && resumeOffset > expectedSize) {
        try { fs.unlinkSync(partPath); } catch { /* ignore */ }
        resumeOffset = 0;
      }
      if (expectedSize > 0 && resumeOffset === expectedSize && verifyDownloadedBinary(partPath, expectedSize, safeName)) {
        completed = true;
        break;
      }

      try {
        const headers: Record<string, string> = {
          'User-Agent': `DUO-Remote/${APP_VERSION}`,
          'Accept-Encoding': 'identity',
        };
        if (resumeOffset > 0) {
          headers['Range'] = `bytes=${resumeOffset}-`;
          if (savedEtag) headers['If-Range'] = savedEtag;
          const pct = expectedSize > 0 ? Math.min(99, Math.round((resumeOffset / expectedSize) * 100)) : 0;
          onProgress?.({
            status: 'downloading',
            percent: pct,
            downloadedBytes: resumeOffset,
            totalBytes: Math.max(expectedSize, resumeOffset),
            resumedFromBytes: resumeOffset,
            message: `Đang tải tiếp ${safeName} từ ${pct}%...`,
          });
        }

        const res = await fetch(downloadUrl, { headers });
        if (res.status === 416) {
          const cr = parseContentRange(res.headers.get('content-range'));
          if (cr && cr.total > 0 && resumeOffset === cr.total && verifyDownloadedBinary(partPath, cr.total, safeName)) {
            expectedSize = cr.total;
            completed = true;
            break;
          }
          try { fs.unlinkSync(partPath); } catch { /* ignore */ }
          try { fs.unlinkSync(metaPath); } catch { /* ignore */ }
          expectedSize = -1;
          savedEtag = '';
          continue;
        }
        if (!res.ok) {
          throw new Error(`HTTP ${res.status}`);
        }
        if (!res.body) {
          throw new Error('Empty response body');
        }

        const etag = res.headers.get('etag') || '';
        if (etag) savedEtag = etag;
        const contentLen = Number(res.headers.get('content-length') || -1);

        let append = false;
        let received = 0;
        if (res.status === 206 && resumeOffset > 0) {
          const cr = parseContentRange(res.headers.get('content-range'));
          if (cr && cr.start === resumeOffset) {
            append = true;
            received = resumeOffset;
            if (cr.total > 0) expectedSize = cr.total;
            else if (contentLen > 0) expectedSize = resumeOffset + contentLen;
          } else {
            append = false;
            received = 0;
            expectedSize = contentLen;
          }
        } else {
          // 200 OK -> truncate cleanly, never append a full body onto an old part!
          append = false;
          received = 0;
          expectedSize = contentLen;
        }

        writeUpdateMeta(metaPath, { url: downloadUrl, expectedSize, etag: savedEtag });

        const out = fs.createWriteStream(partPath, { flags: append ? 'a' : 'w', highWaterMark: 256 * 1024 });
        const nodeStream = Readable.fromWeb(res.body as unknown as import('stream/web').ReadableStream);
        let lastEmit = 0;

        await new Promise<void>((resolve, reject) => {
          nodeStream.on('data', (chunk: Buffer) => {
            received += chunk.length;
            const now = Date.now();
            if (now - lastEmit > 160) {
              lastEmit = now;
              const pct = expectedSize > 0 ? Math.min(99, Math.round((received / expectedSize) * 100)) : 0;
              onProgress?.({
                status: 'downloading',
                percent: pct,
                downloadedBytes: received,
                totalBytes: Math.max(expectedSize, received),
                resumedFromBytes: initialPartSize,
                message: `Đang tải ${safeName} · ${pct}%`,
              });
            }
          });
          nodeStream.on('error', (err) => {
            out.destroy();
            reject(err);
          });
          out.on('error', (err) => {
            nodeStream.destroy();
            reject(err);
          });
          out.on('finish', () => resolve());
          nodeStream.pipe(out);
        });

        if (expectedSize <= 0 || received === expectedSize) {
          completed = true;
        } else {
          const pct = Math.min(99, Math.round((received / expectedSize) * 100));
          onProgress?.({
            status: 'waiting_network',
            percent: pct,
            downloadedBytes: received,
            totalBytes: expectedSize,
            resumedFromBytes: initialPartSize,
            message: `Mất mạng tại ${pct}% — Đang tự tải tiếp khi có mạng...`,
          });
          await new Promise((r) => setTimeout(r, Math.min(6000, 2000 * attempt)));
        }
      } catch (err) {
        const saved = fs.existsSync(partPath) ? fs.statSync(partPath).size : 0;
        const pct = expectedSize > 0 ? Math.min(99, Math.round((saved / expectedSize) * 100)) : 0;
        if (attempt >= maxAttempts) {
          const msg = `Tạm dừng tại ${pct}% (${err instanceof Error ? err.message : 'mất mạng'}) — Bấm tải lại để tải tiếp`;
          onProgress?.({
            status: 'error',
            percent: pct,
            downloadedBytes: saved,
            totalBytes: Math.max(expectedSize, saved),
            resumedFromBytes: initialPartSize,
            message: msg,
          });
          return { ok: false, error: msg };
        }
        onProgress?.({
          status: 'waiting_network',
          percent: pct,
          downloadedBytes: saved,
          totalBytes: Math.max(expectedSize, saved),
          resumedFromBytes: initialPartSize,
          message: `Mất mạng tại ${pct}% — Đang chờ mạng để tải tiếp...`,
        });
        await new Promise((r) => setTimeout(r, Math.min(6000, 2000 * attempt)));
      }
    }

    if (!completed || !verifyDownloadedBinary(partPath, expectedSize, safeName)) {
      try { fs.unlinkSync(partPath); } catch { /* ignore */ }
      try { fs.unlinkSync(metaPath); } catch { /* ignore */ }
      return { ok: false, error: 'Tệp cập nhật tải về không khớp dung lượng/chữ ký EXE — vui lòng tải lại.' };
    }

    if (fs.existsSync(dest)) {
      try { fs.unlinkSync(dest); } catch { /* ignore */ }
    }
    fs.renameSync(partPath, dest);
    try { fs.unlinkSync(metaPath); } catch { /* ignore */ }
    const finalSize = fs.statSync(dest).size;
    onProgress?.({
      status: 'done',
      percent: 100,
      downloadedBytes: finalSize,
      totalBytes: finalSize,
      resumedFromBytes: initialPartSize,
      message: `Đã tải xong ${safeName} (100%)`,
    });
    return { ok: true, filePath: dest, resumedFromBytes: initialPartSize };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : 'Download failed' };
  }
}
