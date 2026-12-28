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
    hardwareSerial: 'SWE0223427006901',
    isWifiAdb: false,
    wifiIp: '192.168.1.55',
    duoPeerId: 'and-p60',
    state: 'device',
    model: 'Huawei P60 Pro',
    usbBridged: false,
  };
  const lan: DiscoveredAndroidDevice = {
    id: 'and-p60',
    name: 'Huawei P60 Pro',
    ip: '192.168.1.55',
    port: 19841,
    screenWidth: 1220,
    screenHeight: 2700,
    screenOn: true,
    connected: true,
    lastSeenMs: Date.now(),
    online: true,
    os: 'android',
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

test('SuperDevice: Mipad 5 via ADB Wi-Fi (M2105K81AC) + LAN alias (Mipad 5) + Account Sync merges into 1 device (route=lan)', () => {
  const adbWifi: AdbDevice = {
    serial: '192.168.1.147:5555',
    hardwareSerial: '64f97dd3',
    isWifiAdb: true,
    wifiIp: '192.168.1.147',
    duoPeerId: 'and-7185241b',
    state: 'device',
    model: 'M2105K81AC',
    usbBridged: false,
  };
  const lanAlias: DiscoveredAndroidDevice = {
    id: 'and-7185241b',
    name: 'Mipad 5',
    deviceModel: 'M2105K81AC',
    ip: '192.168.1.147',
    port: 19843,
    screenWidth: 1600,
    screenHeight: 2560,
    screenOn: true,
    connected: false,
    online: true,
    os: 'android',
    lastSeenMs: Date.now(),
  };
  const acctRawModel: SyncedAccountDevice = {
    deviceKey: 'and-7185241b',
    deviceId: 'and-7185241b',
    deviceName: 'M2105K81AC',
    os: 'android',
    lanIp: '192.168.1.147',
    port: 19843,
    screenWidth: 1600,
    screenHeight: 2560,
    online: true,
    updatedAt: Date.now(),
  };

  const list = buildWindowsSuperDevices({
    peers: [],
    adbDevices: [adbWifi],
    discoveredDevices: [lanAlias],
    accountDevices: [acctRawModel],
  });

  assert.equal(list.length, 1);
  assert.equal(list[0].name, 'Mipad 5');
  assert.equal(list[0].route, 'lan');
  assert.equal(list[0].hardwareSerial, '64f97dd3');
  assert.equal(list[0].adbSerial, undefined);
});

test('SuperDevice: Huawei P60 pro (offline LAN alias) + MNA-AL00 (4G Account Sync same peerId) merges into 1 device', () => {
  const lanOffline: DiscoveredAndroidDevice = {
    id: 'and-83e0032d',
    name: 'Huawei P60 pro',
    deviceModel: 'MNA-AL00',
    ip: '192.168.1.99',
    port: 19843,
    screenWidth: 1220,
    screenHeight: 2700,
    screenOn: false,
    connected: false,
    online: false,
    os: 'android',
    lastSeenMs: Date.now() - 60_000,
  };
  const acct4g: SyncedAccountDevice = {
    deviceKey: 'and-83e0032d',
    deviceId: 'and-83e0032d',
    deviceName: 'MNA-AL00',
    os: 'android',
    lanIp: '10.42.0.18',
    port: 19843,
    screenWidth: 1220,
    screenHeight: 2700,
    tunnelUrl: 'https://demo.trycloudflare.com',
    internetToken: 'tok',
    online: true,
    updatedAt: Date.now(),
  };

  const list = buildWindowsSuperDevices({
    peers: [],
    adbDevices: [],
    discoveredDevices: [lanOffline],
    accountDevices: [acct4g],
  });

  assert.equal(list.length, 1);
  assert.equal(list[0].name, 'Huawei P60 pro');
  assert.equal(list[0].online, true);
  assert.equal(list[0].route, 'internet_duo');
});

test('SuperDevice: Twin physical devices of SAME model (2x HTC 5G Hub) with distinct serial/peerId NEVER merge', () => {
  const hub1: DiscoveredAndroidDevice = {
    id: 'and-a19e93c3',
    name: 'HTC 5G Hub',
    deviceModel: 'HTC 5G Hub',
    hardwareSerial: 'HT93A000111',
    ip: '192.168.1.33',
    port: 19843,
    screenWidth: 2560,
    screenHeight: 1440,
    screenOn: true,
    connected: false,
    online: true,
    os: 'android',
    lastSeenMs: Date.now(),
  };
  const hub2: DiscoveredAndroidDevice = {
    id: 'and-6398a93f',
    name: 'HTC 5G Hub',
    deviceModel: 'HTC 5G Hub',
    hardwareSerial: 'HT93B000222',
    ip: '192.168.1.32',
    port: 19843,
    screenWidth: 2560,
    screenHeight: 1440,
    screenOn: false,
    connected: false,
    online: false,
    os: 'android',
    lastSeenMs: Date.now() - 1000,
  };
  const usbHub2: AdbDevice = {
    serial: 'HT93B000222',
    hardwareSerial: 'HT93B000222',
    isWifiAdb: false,
    state: 'device',
    model: 'HTC 5G Hub',
    usbBridged: false,
  };

  const list = buildWindowsSuperDevices({
    peers: [],
    adbDevices: [usbHub2],
    discoveredDevices: [hub1, hub2],
    accountDevices: [],
  });

  assert.equal(list.length, 2);
  const byPeer = new Map(list.map((n) => [n.canonicalPeerId, n]));
  assert.equal(byPeer.get('and-a19e93c3')?.route, 'lan');
  assert.equal(byPeer.get('and-6398a93f')?.route, 'usb');
  assert.equal(byPeer.get('and-6398a93f')?.adbSerial, 'HT93B000222');
});
