import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  classifyZipEntries,
  detectAppFormatByFileName,
  inspectAppPackageFile,
  listZipEntryNames,
} from '../electron/appPackageInspector.ts';

/**
 * Builds a minimal valid uncompressed (STORED) ZIP archive containing the given entry names.
 */
function buildStoredZip(entryNames: string[]): Buffer {
  const localChunks: Buffer[] = [];
  const cdChunks: Buffer[] = [];
  let offset = 0;

  for (const name of entryNames) {
    const nameBuf = Buffer.from(name, 'utf8');
    const dataBuf = Buffer.from('DUO', 'utf8');

    const localHdr = Buffer.alloc(30);
    localHdr.writeUInt32LE(0x04034b50, 0); // local file header sig
    localHdr.writeUInt16LE(20, 4); // version needed
    localHdr.writeUInt16LE(0, 6); // flags
    localHdr.writeUInt16LE(0, 8); // compression: STORED
    localHdr.writeUInt16LE(0, 10);
    localHdr.writeUInt16LE(0, 12);
    localHdr.writeUInt32LE(0, 14); // crc32 (not needed for listing)
    localHdr.writeUInt32LE(dataBuf.length, 18);
    localHdr.writeUInt32LE(dataBuf.length, 22);
    localHdr.writeUInt16LE(nameBuf.length, 26);
    localHdr.writeUInt16LE(0, 28);
    localChunks.push(localHdr, nameBuf, dataBuf);

    const cdHdr = Buffer.alloc(46);
    cdHdr.writeUInt32LE(0x02014b50, 0); // central dir sig
    cdHdr.writeUInt16LE(20, 4);
    cdHdr.writeUInt16LE(20, 6);
    cdHdr.writeUInt16LE(0, 8);
    cdHdr.writeUInt16LE(0, 10);
    cdHdr.writeUInt16LE(0, 12);
    cdHdr.writeUInt16LE(0, 14);
    cdHdr.writeUInt32LE(0, 16);
    cdHdr.writeUInt32LE(dataBuf.length, 20);
    cdHdr.writeUInt32LE(dataBuf.length, 24);
    cdHdr.writeUInt16LE(nameBuf.length, 28);
    cdHdr.writeUInt16LE(0, 30);
    cdHdr.writeUInt16LE(0, 32);
    cdHdr.writeUInt16LE(0, 34);
    cdHdr.writeUInt16LE(0, 36);
    cdHdr.writeUInt32LE(0, 38);
    cdHdr.writeUInt32LE(offset, 42);
    cdChunks.push(cdHdr, nameBuf);

    offset += localHdr.length + nameBuf.length + dataBuf.length;
  }

  const cdBuf = Buffer.concat(cdChunks);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(entryNames.length, 8);
  eocd.writeUInt16LE(entryNames.length, 10);
  eocd.writeUInt32LE(cdBuf.length, 12);
  eocd.writeUInt32LE(offset, 16);
  eocd.writeUInt16LE(0, 20);

  return Buffer.concat([...localChunks, cdBuf, eocd]);
}

test('detectAppFormatByFileName recognizes all 5 Android package formats', () => {
  assert.equal(detectAppFormatByFileName('DUO.apk'), 'APK');
  assert.equal(detectAppFormatByFileName('app-release.AAB'), 'AAB');
  assert.equal(detectAppFormatByFileName('Zalo_v24.apks'), 'APKS');
  assert.equal(detectAppFormatByFileName('PUBG.xapk'), 'XAPK');
  assert.equal(detectAppFormatByFileName('YouTube_19.apkm'), 'APKM');
  assert.equal(detectAppFormatByFileName('notes.txt'), null);
});

test('classifyZipEntries accurately distinguishes AAB, APKS, XAPK, and APKM', () => {
  const aab = classifyZipEntries(['BundleConfig.pb', 'base/manifest/AndroidManifest.xml', 'base/dex/classes.dex']);
  assert.equal(aab.isAabBundle, true);
  assert.equal(aab.apkCount, 0);

  const apks = classifyZipEntries(['base.apk', 'split_config.arm64_v8a.apk', 'split_config.vi.apk']);
  assert.equal(apks.isAabBundle, false);
  assert.equal(apks.apkCount, 3);
  assert.equal(apks.obbCount, 0);

  const xapk = classifyZipEntries([
    'manifest.json',
    'com.game.test.apk',
    'config.arm64_v8a.apk',
    'Android/obb/com.game.test/main.100.com.game.test.obb',
  ]);
  assert.equal(xapk.hasXapkManifest, true);
  assert.equal(xapk.apkCount, 2);
  assert.equal(xapk.obbCount, 1);

  const apkm = classifyZipEntries(['info.json', 'base.apk', 'split_config.xxhdpi.apk']);
  assert.equal(apkm.hasApkmInfo, true);
  assert.equal(apkm.apkCount, 2);
});

test('listZipEntryNames and inspectAppPackageFile read real ZIP Central Directory', () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'duo-app-pkg-'));
  try {
    const xapkPath = path.join(tmpDir, 'DemoGame.xapk');
    fs.writeFileSync(
      xapkPath,
      buildStoredZip([
        'manifest.json',
        'base.apk',
        'config.arm64_v8a.apk',
        'Android/obb/com.demo.game/main.1.com.demo.game.obb',
      ])
    );

    const names = listZipEntryNames(xapkPath);
    assert.equal(names.length, 4);

    const xapkInfo = inspectAppPackageFile(xapkPath);
    assert.equal(xapkInfo.format, 'XAPK');
    assert.equal(xapkInfo.apkCount, 2);
    assert.equal(xapkInfo.obbCount, 1);
    assert.equal(xapkInfo.installableDirectly, true);
    assert.equal(xapkInfo.isAabBundle, false);

    const aabPath = path.join(tmpDir, 'DeveloperApp.aab');
    fs.writeFileSync(
      aabPath,
      buildStoredZip(['BundleConfig.pb', 'base/manifest/AndroidManifest.xml'])
    );

    const aabInfo = inspectAppPackageFile(aabPath);
    assert.equal(aabInfo.format, 'AAB');
    assert.equal(aabInfo.isAabBundle, true);
    assert.equal(aabInfo.installableDirectly, false);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});
