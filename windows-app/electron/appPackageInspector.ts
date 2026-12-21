import fs from 'fs';
import path from 'path';

export type AppPackageFormat = 'APK' | 'AAB' | 'APKS' | 'XAPK' | 'APKM';

export interface InspectedAppPackage {
  filePath: string;
  fileName: string;
  format: AppPackageFormat;
  sizeBytes: number;
  apkCount: number;
  obbCount: number;
  hasManifest: boolean;
  isAabBundle: boolean;
  installableDirectly: boolean;
  summary: string;
}

export function detectAppFormatByFileName(fileName: string): AppPackageFormat | null {
  const ext = path.extname(fileName || '').toLowerCase().replace(/^\./, '');
  switch (ext) {
    case 'apk':
      return 'APK';
    case 'aab':
      return 'AAB';
    case 'apks':
      return 'APKS';
    case 'xapk':
      return 'XAPK';
    case 'apkm':
      return 'APKM';
    default:
      return null;
  }
}

/**
 * Fast, zero-dependency ZIP Central Directory reader (reads only the tail of the file,
 * so even 2 GB XAPK/APKS game archives are inspected in < 2 ms without decompressing).
 */
export function listZipEntryNames(filePath: string): string[] {
  const stat = fs.statSync(filePath);
  const fileSize = stat.size;
  if (fileSize < 22) return [];

  const tailLen = Math.min(fileSize, 65557);
  const tailBuf = Buffer.alloc(tailLen);
  const fd = fs.openSync(filePath, 'r');
  try {
    fs.readSync(fd, tailBuf, 0, tailLen, fileSize - tailLen);
    // Locate End of Central Directory signature 0x06054b50 from back
    let eocdPos = -1;
    for (let i = tailLen - 22; i >= 0; i--) {
      if (
        tailBuf[i] === 0x50 &&
        tailBuf[i + 1] === 0x4b &&
        tailBuf[i + 2] === 0x05 &&
        tailBuf[i + 3] === 0x06
      ) {
        eocdPos = i;
        break;
      }
    }
    if (eocdPos < 0) return [];

    const cdSize = tailBuf.readUInt32LE(eocdPos + 12);
    const cdOffset = tailBuf.readUInt32LE(eocdPos + 16);
    if (cdSize === 0 || cdSize > 32 * 1024 * 1024 || cdOffset + cdSize > fileSize) {
      return [];
    }

    const cdBuf = Buffer.alloc(cdSize);
    fs.readSync(fd, cdBuf, 0, cdSize, cdOffset);

    const names: string[] = [];
    let off = 0;
    while (off + 46 <= cdBuf.length) {
      if (
        cdBuf[off] !== 0x50 ||
        cdBuf[off + 1] !== 0x4b ||
        cdBuf[off + 2] !== 0x01 ||
        cdBuf[off + 3] !== 0x02
      ) {
        break;
      }
      const nameLen = cdBuf.readUInt16LE(off + 28);
      const extraLen = cdBuf.readUInt16LE(off + 30);
      const commentLen = cdBuf.readUInt16LE(off + 32);
      if (off + 46 + nameLen > cdBuf.length) break;
      const name = cdBuf.toString('utf8', off + 46, off + 46 + nameLen);
      names.push(name);
      off += 46 + nameLen + extraLen + commentLen;
    }
    return names;
  } finally {
    fs.closeSync(fd);
  }
}

export function classifyZipEntries(entryNames: string[]): {
  apkCount: number;
  obbCount: number;
  hasXapkManifest: boolean;
  hasApkmInfo: boolean;
  isAabBundle: boolean;
} {
  let apkCount = 0;
  let obbCount = 0;
  let hasXapkManifest = false;
  let hasApkmInfo = false;
  let hasBundleConfig = false;
  let hasBaseManifestPb = false;

  for (const raw of entryNames) {
    const norm = raw.replace(/\\/g, '/').replace(/^\/+/, '');
    if (!norm || norm.endsWith('/') || norm.startsWith('__MACOSX/')) continue;
    const lower = norm.toLowerCase();
    const base = lower.split('/').pop() || '';
    if (lower.endsWith('.apk')) apkCount++;
    else if (lower.endsWith('.obb')) obbCount++;
    else if (base === 'manifest.json') hasXapkManifest = true;
    else if (base === 'info.json') hasApkmInfo = true;
    else if (base === 'bundleconfig.pb') hasBundleConfig = true;
    else if (lower === 'base/manifest/androidmanifest.xml') hasBaseManifestPb = true;
  }

  return {
    apkCount,
    obbCount,
    hasXapkManifest,
    hasApkmInfo,
    isAabBundle: hasBundleConfig || (hasBaseManifestPb && apkCount === 0),
  };
}

export function inspectAppPackageFile(filePath: string): InspectedAppPackage | null {
  if (!filePath || !fs.existsSync(filePath)) return null;
  const fileName = path.basename(filePath);
  const format = detectAppFormatByFileName(fileName);
  if (!format) return null;

  const stat = fs.statSync(filePath);
  const entries = listZipEntryNames(filePath);
  const cls = classifyZipEntries(entries);

  if (format === 'APK') {
    return {
      filePath,
      fileName,
      format,
      sizeBytes: stat.size,
      apkCount: 1,
      obbCount: 0,
      hasManifest: entries.some((e) => e.toLowerCase() === 'androidmanifest.xml'),
      isAabBundle: false,
      installableDirectly: true,
      summary: 'APK đơn lẻ — cài đặt trực tiếp trên Android',
    };
  }

  if (format === 'AAB' || cls.isAabBundle) {
    return {
      filePath,
      fileName,
      format: 'AAB',
      sizeBytes: stat.size,
      apkCount: cls.apkCount,
      obbCount: cls.obbCount,
      hasManifest: true,
      isAabBundle: true,
      installableDirectly: false,
      summary: 'Gói nhà phát triển AAB (nộp Play Store, chưa ký — Android không cài trực tiếp được)',
    };
  }

  const parts: string[] = [];
  if (cls.apkCount > 0) parts.push(`${cls.apkCount} APK`);
  if (cls.obbCount > 0) parts.push(`${cls.obbCount} OBB`);
  const detail = parts.length > 0 ? parts.join(' + ') : 'Gói chia nhỏ';
  return {
    filePath,
    fileName,
    format,
    sizeBytes: stat.size,
    apkCount: cls.apkCount,
    obbCount: cls.obbCount,
    hasManifest: cls.hasXapkManifest || cls.hasApkmInfo,
    isAabBundle: false,
    installableDirectly: cls.apkCount > 0,
    summary: `Gói ${format} (${detail}) — DUO cài đồng bộ trực tiếp trên máy nhận`,
  };
}
