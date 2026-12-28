import test from 'node:test';
import assert from 'node:assert/strict';
import {
  buildWindowsSuperDevices,
  classifyDeviceFormFactor,
  pickBestWindowsTargetRoute,
} from '../src/utils/superDeviceEngine';
import { AdbDevice, DiscoveredAndroidDevice, PeerInfo, SyncedAccountDevice } from '../src/types';

test('SuperDevice: deduplicates same Android phone seen over USB + LAN + Account Sync and picks USB 0ms', () => {
  const peer: PeerInfo = {
    peerId: 'and-p60',
    connected: true,
    deviceName: 'Huawei P60 Pro',
    os: 'android',
    screenWidth: 1220,
    screenHeight: 2700,
    rotation: 0,
    remoteIp: '192.168.1.55',
    androidHttpPort: 19841,
    meshProxyPort: 19845,
    transport: 'lan',
    displaySlot: 2,
    displayMode: 'mirror',
    audioSyncEnabled: true,
    cachedTracks: {},
    clockOffsetMs: 0,
    rttMs: 4,
    netInterfaces: [],
    estimatedMbps: 400,
    connectedAt: 1000,
  };
  const adb: AdbDevice = {
    serial: 'SWE0223427006901',
    state: 'device',
    model: 'Huawei P60 Pro',
  };
  const lan: DiscoveredAndroidDevice = {
    name: 'Huawei P60 Pro',
    ip: '192.168.1.55',
    port: 19841,
    screenWidth: 1220,
    screenHeight: 2700,
    lastSeenMs: Date.now(),
    online: true,
    os: 'android',
    peerId: 'and-p60',
  };
  const acct: SyncedAccountDevice = {
    deviceKey: 'and-p60',
    deviceId: 'and-p60',
    deviceName: 'Huawei P60 Pro',
    os: 'android',
    lanIp: '192.168.1.55',
    port: 19841,
    screenWidth: 1220,
    screenHeight: 2700,
    online: true,
    updatedAt: Date.now(),
  };

  const list = buildWindowsSuperDevices({
    peers: [peer],
    adbDevices: [adb],
    discoveredDevices: [lan],
    accountDevices: [acct],
  });

  assert.equal(list.length, 1);
  assert.equal(list[0].connected, true);
  assert.equal(list[0].route, 'usb');
  assert.equal(list[0].adbSerial, 'SWE0223427006901');
  assert.equal(list[0].formFactor, 'phone');
});

test('SuperDevice: chooses RDP for remote Windows PC with RDP, DUO for remote Android or non-RDP Windows', () => {
  assert.equal(
    pickBestWindowsTargetRoute({
      hasUsb: false,
      hasLan: false,
      hasDirectVpn: false,
      os: 'windows',
      rdpEnabled: true,
      hasInternetChannel: true,
      online: true,
    }),
    'internet_rdp'
  );
  assert.equal(
    pickBestWindowsTargetRoute({
      hasUsb: false,
      hasLan: false,
      hasDirectVpn: false,
      os: 'windows',
      rdpEnabled: false,
      hasInternetChannel: true,
      online: true,
    }),
    'internet_duo'
  );
  assert.equal(
    pickBestWindowsTargetRoute({
      hasUsb: false,
      hasLan: true,
      hasDirectVpn: true,
      os: 'windows',
      rdpEnabled: true,
      hasInternetChannel: true,
      online: true,
    }),
    'lan'
  );
  assert.equal(
    pickBestWindowsTargetRoute({
      hasUsb: true,
      hasLan: true,
      hasDirectVpn: true,
      os: 'android',
      rdpEnabled: false,
      hasInternetChannel: true,
      online: true,
    }),
    'usb'
  );
});

test('SuperDevice: classifies Laptop, Tablet, TV, and Phone form factors accurately', () => {
  assert.equal(classifyDeviceFormFactor('Administrator', 'windows'), 'laptop');
  assert.equal(classifyDeviceFormFactor('MiTV-AFKR0', 'android'), 'tv');
  assert.equal(classifyDeviceFormFactor('M2105K81AC', 'android'), 'tablet');
  assert.equal(classifyDeviceFormFactor('HUAWEI MatePad Pro', 'android'), 'tablet');
  assert.equal(classifyDeviceFormFactor('HUAWEI P60 Pro', 'android', 1220, 2700), 'phone');
});
