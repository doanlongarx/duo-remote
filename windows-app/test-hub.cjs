const fs = require('fs');
const http = require('http');
const os = require('os');
const path = require('path');
const { WebSocket } = require('ws');
const { DuoHubServer, HUB_PORT } = require('./dist-electron/hubServer');
const win32 = require('./dist-electron/win32Input');

function assert(cond, msg) {
  if (!cond) throw new Error('ASSERTION FAILED: ' + msg);
}

async function run() {
  console.log('1) Checking Win32 SendInput FFI...');
  assert(win32.getInputStructSize() === 40, 'Expected x64 INPUT size 40');
  const bounds = win32.getScreenBounds();
  assert(bounds.width > 0 && bounds.height > 0, 'Valid screen bounds');
  console.log(`   OK: INPUT_SIZE=40, display=${bounds.width}x${bounds.height}`);

  console.log('2) Starting DuoHubServer...');
  const hub = new DuoHubServer();
  await hub.start();

  try {
    // Test /api/info
    const infoRes = await fetch(`http://127.0.0.1:${HUB_PORT}/api/info`);
    assert(infoRes.status === 200, '/api/info status 200');
    const info = await infoRes.json();
    assert(info.port === HUB_PORT, 'Info port matches');
    console.log(`   OK: /api/info host=${info.deviceName} ip=${info.primaryIp}`);

    // Connect local + peer control, video, audio WS
    const localControl = new WebSocket(`ws://127.0.0.1:${HUB_PORT}/ws/control?role=local`);
    const peerControl = new WebSocket(`ws://127.0.0.1:${HUB_PORT}/ws/control?role=peer`);
    const localVideo = new WebSocket(`ws://127.0.0.1:${HUB_PORT}/ws/video?role=local`);
    const peerVideo = new WebSocket(`ws://127.0.0.1:${HUB_PORT}/ws/video?role=peer`);
    const localAudio = new WebSocket(`ws://127.0.0.1:${HUB_PORT}/ws/audio?role=local`);
    const peerAudio = new WebSocket(`ws://127.0.0.1:${HUB_PORT}/ws/audio?role=peer`);

    await Promise.all(
      [localControl, peerControl, localVideo, peerVideo, localAudio, peerAudio].map(
        (ws) => new Promise((res, rej) => { ws.once('open', res); ws.once('error', rej); })
      )
    );
    console.log('3) OK: All 6 WebSocket channels (Control/Video/Audio x Local/Peer) connected.');

    // Test real RTT ping/pong local -> peer -> local
    const rttMs = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Ping timeout')), 3000);
      peerControl.on('message', (raw) => {
        const msg = JSON.parse(raw.toString());
        if (msg.type === 'ping') {
          peerControl.send(JSON.stringify({ type: 'pong', t: msg.t }));
        }
      });
      localControl.on('message', (raw) => {
        const msg = JSON.parse(raw.toString());
        if (msg.type === 'pong') {
          clearTimeout(timer);
          resolve(Date.now() - msg.t);
        }
      });
      localControl.send(JSON.stringify({ type: 'ping', t: Date.now() }));
    });
    console.log(`4) OK: End-to-end Control RTT ping/pong = ${rttMs}ms`);

    // Test binary video relay (DUOV header + payload)
    const videoPayload = Buffer.alloc(20 + 1024);
    videoPayload.writeUInt32BE(0x44554f56, 0);
    videoPayload[4] = 0x05; // keyframe + Win->And
    videoPayload[5] = 1;
    videoPayload.writeUInt16BE(1920, 6);
    videoPayload.writeUInt16BE(1080, 8);
    const videoRelayed = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Video relay timeout')), 3000);
      peerVideo.once('message', (data) => {
        clearTimeout(timer);
        resolve(Buffer.from(data));
      });
      localVideo.send(videoPayload, { binary: true });
    });
    assert(videoRelayed.equals(videoPayload), 'Video frame byte-exact relay');
    console.log(`5) OK: Binary H.264 video frame relayed (${videoRelayed.length} bytes, zero corruption)`);

    // Test binary 48kHz PCM audio relay (DUOA header + 1920 bytes)
    const audioPayload = Buffer.alloc(16 + 1920);
    audioPayload.writeUInt32BE(0x44554f41, 0);
    audioPayload[4] = 1;
    audioPayload[5] = 2;
    audioPayload.writeUInt16BE(48000, 6);
    const audioRelayed = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Audio relay timeout')), 3000);
      peerAudio.once('message', (data) => {
        clearTimeout(timer);
        resolve(Buffer.from(data));
      });
      localAudio.send(audioPayload, { binary: true });
    });
    assert(audioRelayed.equals(audioPayload), 'Audio frame byte-exact relay');
    console.log(`6) OK: Binary 48kHz PCM audio frame relayed (${audioRelayed.length} bytes)`);

    // Test File Upload (Android -> Windows) & File Download (Windows -> Android)
    const sampleBuf = Buffer.from('DUO-FILE-TRANSFER-INTEGRITY-TEST-'.repeat(2048));
    const upRes = await fetch(`http://127.0.0.1:${HUB_PORT}/api/files/upload`, {
      method: 'POST',
      headers: {
        'X-File-Name': encodeURIComponent('duo_test_sample.bin'),
        'X-File-Size': String(sampleBuf.length),
      },
      body: sampleBuf,
    });
    assert(upRes.status === 200, 'Upload HTTP 200');
    const upJson = await upRes.json();
    const savedPath = path.join(hub.downloadsDir, upJson.savedAs);
    assert(fs.readFileSync(savedPath).equals(sampleBuf), 'Uploaded file matches byte-for-byte');
    console.log(`7) OK: Android->Windows binary file upload verified (${sampleBuf.length} bytes)`);

    const offer = hub.queueOutgoingFile(savedPath);
    assert(offer && offer.id, 'Queued outgoing file');
    const dlRes = await fetch(`http://127.0.0.1:${HUB_PORT}/api/files/download/${offer.id}`);
    assert(dlRes.status === 200, 'Download HTTP 200');
    const dlBuf = Buffer.from(await dlRes.arrayBuffer());
    assert(dlBuf.equals(sampleBuf), 'Downloaded file matches byte-for-byte');
    console.log(`8) OK: Windows->Android binary file download verified (${dlBuf.length} bytes)`);

    // Cleanup temp test file
    fs.unlinkSync(savedPath);

    // Test Music HTTP 206 Range Streaming
    const fakeWav = path.join(os.tmpdir(), 'duo_range_test.wav');
    const wavData = Buffer.alloc(4096, 0x42);
    fs.writeFileSync(fakeWav, wavData);
    const tracks = hub.musicLibrary.addFiles([fakeWav]);
    const added = tracks.find((t) => t.title.includes('duo_range_test'));
    assert(added, 'Added test audio track');
    const rangeRes = await fetch(`http://127.0.0.1:${HUB_PORT}${added.streamPath}`, {
      headers: { Range: 'bytes=100-599' },
    });
    assert(rangeRes.status === 206, 'Expected HTTP 206 Partial Content');
    const partial = Buffer.from(await rangeRes.arrayBuffer());
    assert(partial.length === 500, 'Expected exact 500-byte range');
    fs.unlinkSync(fakeWav);
    console.log('9) OK: Music HTTP 206 Partial Content range streaming verified (500 bytes)');

    [localControl, peerControl, localVideo, peerVideo, localAudio, peerAudio].forEach((ws) => ws.close());
    console.log('\nALL WINDOWS HUB INTEGRATION TESTS PASSED!');
  } finally {
    hub.stop();
  }
}

run().catch((err) => {
  console.error(err);
  process.exit(1);
});
