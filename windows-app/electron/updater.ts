import fs from 'fs';
import os from 'os';
import path from 'path';

export const APP_VERSION = '6.11.30';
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

export function compareSemVer(a: string, b: string): number {
  const pa = a.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  const pb = b.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  for (let i = 0; i < 3; i++) {
    const diff = (pa[i] || 0) - (pb[i] || 0);
    if (diff !== 0) return diff;
  }
  return 0;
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

export async function downloadUpdateAsset(downloadUrl: string, fileName: string): Promise<{ ok: boolean; filePath?: string; error?: string }> {
  try {
    const dir = path.join(os.homedir(), 'Downloads', 'DUO', 'Updates');
    fs.mkdirSync(dir, { recursive: true });
    const dest = path.join(dir, fileName.replace(/[^a-zA-Z0-9._-]/g, '_'));
    const res = await fetch(downloadUrl, {
      headers: { 'User-Agent': `DUO-Remote/${APP_VERSION}` },
    });
    if (!res.ok) return { ok: false, error: `HTTP ${res.status}` };
    const buf = Buffer.from(await res.arrayBuffer());
    fs.writeFileSync(dest, buf);
    return { ok: true, filePath: dest };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : 'Download failed' };
  }
}
