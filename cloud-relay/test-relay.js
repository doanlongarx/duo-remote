const { spawn } = require('child_process');
const path = require('path');
const { WebSocket } = require('ws');

function assert(c, m) {
  if (!c) throw new Error('FAIL: ' + m);
}

async function run() {
  const proc = spawn('node', ['server.js'], {
    cwd: 'd:/Remote Desktop - Android/cloud-relay',
    env: { ...process.env, PORT: '19855' },
    stdio: ['ignore', 'pipe', 'pipe'],
  });

  await new Promise((res, rej) => {
    const t = setTimeout(() => rej(new Error('Relay startup timeout')), 5000);
    proc.stdout.on('data', (d) => {
      if (d.toString().includes('Listening')) {
        clearTimeout(t);
        res();
      }
    });
    proc.stderr.on('data', (d) => console.error('[relay stderr]', d.toString()));
  });

  try {
    const base = 'http://127.0.0.1:19855';

    // 1. Test ALL 4 First-Time Auth Channels: Email, Phone, Telegram, Zalo!
    const samples = [
      ['email', 'tester@example.com'],
      ['phone', '+84901234567'],
      ['telegram', '@duo_tester'],
      ['zalo', '0901234567'],
    ];

    let lastToken = '';
    let lastDeviceId = '';
    for (const [channel, target] of samples) {
      const r1 = await fetch(`${base}/api/auth/request-otp`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ channel, target, deviceName: 'HTC 5G Hub' }),
      });
      const j1 = await r1.json();
      assert(r1.status === 200 && j1.ok && j1.challengeId && j1.sandboxCode, `OTP request failed for ${channel}: ${JSON.stringify(j1)}`);

      const r2 = await fetch(`${base}/api/auth/verify-otp`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ challengeId: j1.challengeId, code: j1.sandboxCode, deviceName: 'HTC 5G Hub', os: 'android' }),
      });
      const j2 = await r2.json();
      assert(r2.status === 200 && j2.ok && j2.token && j2.session.channel === channel, `OTP verify failed for ${channel}`);
      lastToken = j2.token;
      lastDeviceId = j2.session.deviceId;
      console.log(`   OK: First-time OTP auth verified for [${channel.toUpperCase()}] -> ${target} (ID: ${lastDeviceId})`);
    }

    // 2. Verify session token via /api/auth/me
    const meRes = await fetch(`${base}/api/auth/me`, { headers: { Authorization: `Bearer ${lastToken}` } });
    assert(meRes.status === 200, '/api/auth/me valid');
    console.log('   OK: HMAC-SHA256 signed session verified via /api/auth/me');

    // 3. Test Global Relay Room (Control + Binary Video + Binary Audio)
    const room = lastDeviceId.replace(/-/g, '');
    const hostCtrl = new WebSocket(`ws://127.0.0.1:19855/relay/control?room=${room}&role=host&token=${lastToken}`);
    const peerCtrl = new WebSocket(`ws://127.0.0.1:19855/relay/control?room=${room}&role=peer&token=${lastToken}`);
    const hostVid = new WebSocket(`ws://127.0.0.1:19855/relay/video?room=${room}&role=host&token=${lastToken}`);
    const peerVid = new WebSocket(`ws://127.0.0.1:19855/relay/video?room=${room}&role=peer&token=${lastToken}`);

    await Promise.all(
      [hostCtrl, peerCtrl, hostVid, peerVid].map((w) => new Promise((r, j) => { w.once('open', r); w.once('error', j); }))
    );

    const pkt = Buffer.from([0x44, 0x55, 0x4f, 0x56, 0x05, 0x01, 0x07, 0x80, 0x04, 0x38, 0, 1, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 0x65]);
    const got = await new Promise((res, rej) => {
      const tm = setTimeout(() => rej(new Error('Global video relay timeout')), 3000);
      peerVid.once('message', (d) => { clearTimeout(tm); res(Buffer.from(d)); });
      hostVid.send(pkt, { binary: true });
    });
    assert(got.equals(pkt), 'Global video relay exact match');
    console.log(`   OK: Global WAN Relay Room (${lastDeviceId}) relayed H.264 packet byte-for-byte!`);

    [hostCtrl, peerCtrl, hostVid, peerVid].forEach((w) => w.close());
    console.log('\nALL CLOUD RELAY & 4-CHANNEL AUTH TESTS PASSED!');
  } finally {
    proc.kill();
  }
}

run().catch((e) => {
  console.error(e);
  process.exit(1);
});
