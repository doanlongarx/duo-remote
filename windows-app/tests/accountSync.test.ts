import test from 'node:test';
import assert from 'node:assert/strict';
import {
  normalizeAccountIdentifier,
  computeAccountTopicHash,
  deriveAccountKey,
  encryptAccountEnvelope,
  decryptAccountEnvelope,
} from '../electron/accountSync';

test('AccountSync: Gmail & Phone normalization matches across formats', () => {
  const e1 = normalizeAccountIdentifier('email', '  User.Name@Gmail.COM ');
  assert.equal(e1.ok, true);
  if (e1.ok) {
    assert.equal(e1.canonical, 'email:user.name@gmail.com');
    assert.equal(e1.display, 'user.name@gmail.com');
  }

  const badEmail = normalizeAccountIdentifier('email', 'not-an-email');
  assert.equal(badEmail.ok, false);

  const p1 = normalizeAccountIdentifier('phone', '0901 234 567');
  const p2 = normalizeAccountIdentifier('phone', '+84 901-234-567');
  const p3 = normalizeAccountIdentifier('phone', '84901234567');
  const p4 = normalizeAccountIdentifier('phone', '0084 901 234 567');
  assert.equal(p1.ok, true);
  assert.equal(p2.ok, true);
  assert.equal(p3.ok, true);
  assert.equal(p4.ok, true);
  if (p1.ok && p2.ok && p3.ok && p4.ok) {
    assert.equal(p1.canonical, 'phone:84901234567');
    assert.equal(p2.canonical, p1.canonical);
    assert.equal(p3.canonical, p1.canonical);
    assert.equal(p4.canonical, p1.canonical);
  }

  const badPhone = normalizeAccountIdentifier('phone', '12345');
  assert.equal(badPhone.ok, false);
});

test('AccountSync: Topic hash & AES-256-GCM encrypt/decrypt roundtrip + wrong password rejected', () => {
  const canonical = 'email:test.duo@gmail.com';
  const hash = computeAccountTopicHash(canonical);
  assert.equal(hash.length, 32);
  assert.equal(hash, computeAccountTopicHash(canonical));

  const key = deriveAccountKey(canonical, 'my-secret-sync-pw');
  assert.equal(key.length, 32);

  const payload = {
    themeMode: 'dark',
    language: 'vi',
    showBatteryOverlay: false,
    spatialCardOpacity: 65,
    updatedAt: 1798260000000,
    updatedBy: 'win-772332932',
  };
  const env = encryptAccountEnvelope(canonical, 'my-secret-sync-pw', payload);
  const decOk = decryptAccountEnvelope<typeof payload>(canonical, 'my-secret-sync-pw', env);
  assert.equal(decOk.ok, true);
  if (decOk.ok) {
    assert.equal(decOk.data.themeMode, 'dark');
    assert.equal(decOk.data.language, 'vi');
    assert.equal(decOk.data.spatialCardOpacity, 65);
  }

  const decWrong = decryptAccountEnvelope(canonical, 'wrong-password', env);
  assert.equal(decWrong.ok, false);
  if (!decWrong.ok) {
    assert.equal(decWrong.reason, 'wrong_password');
  }

  const decBad = decryptAccountEnvelope(canonical, 'my-secret-sync-pw', 'not-json');
  assert.equal(decBad.ok, false);
  if (!decBad.ok) {
    assert.equal(decBad.reason, 'invalid');
  }
});
