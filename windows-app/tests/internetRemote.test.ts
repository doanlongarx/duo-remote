import test from 'node:test';
import assert from 'node:assert/strict';
import {
  computeRendezvousTopicHash,
  decryptBeaconPayload,
  encryptBeaconPayload,
  formatDeviceIdSpaced,
  generateRemotePassword,
  normalizeDeviceIdDigits,
} from '../electron/internetRemote';
import { buildRdpProfileContent } from '../electron/rdpManager';

test('Device ID formatting and normalization handles spaces and dashes', () => {
  assert.equal(normalizeDeviceIdDigits('699 480 923'), '699480923');
  assert.equal(normalizeDeviceIdDigits('699-480-923'), '699480923');
  assert.equal(formatDeviceIdSpaced('699-480-923'), '699 480 923');
  assert.equal(formatDeviceIdSpaced('699480923'), '699 480 923');
});

test('AES-256-GCM beacon encrypt/decrypt round-trips and rejects wrong password', () => {
  const id = '772-332-932';
  const pw = generateRemotePassword(10);
  assert.equal(pw.length, 10);

  const hashA = computeRendezvousTopicHash('772-332-932');
  const hashB = computeRendezvousTopicHash('772 332 932');
  assert.equal(hashA, hashB);
  assert.equal(hashA.length, 32);

  const env = encryptBeaconPayload(id, pw, {
    v: 1,
    url: 'https://test-duo-123.trycloudflare.com',
    token: 'abcdef0123456789abcdef0123456789',
    deviceName: 'Administrator',
    os: 'windows',
  });

  const okRes = decryptBeaconPayload('772 332 932', pw, env);
  assert.equal(okRes.ok, true);
  if (okRes.ok) {
    assert.equal(okRes.data.url, 'https://test-duo-123.trycloudflare.com');
    assert.equal(okRes.data.token, 'abcdef0123456789abcdef0123456789');
  }

  const badRes = decryptBeaconPayload('772 332 932', pw + 'x', env);
  assert.equal(badRes.ok, false);
  if (!badRes.ok) {
    assert.equal(badRes.reason, 'wrong_password');
  }
});

test('RDP profile configures native UDP for Direct LAN/VPN and TCP-only for 4G TLS bridge', () => {
  const direct = buildRdpProfileContent({
    address: '100.64.1.20:3389',
    username: 'ADMIN',
    useDirectUdp: true,
  });
  assert.ok(direct.includes('full address:s:100.64.1.20:3389'));
  assert.ok(direct.includes('username:s:ADMIN'));
  assert.ok(direct.includes('use udp:i:1'));
  assert.ok(direct.includes('enablecredsspsupport:i:1'));

  const tunneled = buildRdpProfileContent({
    address: '127.0.0.1:41234',
    username: 'ADMIN',
    useDirectUdp: false,
  });
  assert.ok(tunneled.includes('full address:s:127.0.0.1:41234'));
  assert.ok(tunneled.includes('use udp:i:0'));
});
