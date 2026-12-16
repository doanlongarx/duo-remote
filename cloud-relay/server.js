const crypto = require('crypto');
const http = require('http');
const path = require('path');
const { URL } = require('url');
const { WebSocket, WebSocketServer } = require('ws');
const { DuoAuthEngine } = require('./authEngine');

const PORT = Number(process.env.PORT || 19850);
const authEngine = new DuoAuthEngine(path.join(__dirname, 'data'));

// Room registry keyed by normalized 9-digit deviceId (digits only, e.g. "482915730")
// room -> { deviceId, hostName, hostUserId, screenWidth, screenHeight, hostControl, peerControl, hostVideo, peerVideo, hostAudio, peerAudio, hostHttp, updatedAt }
const rooms = new Map();
// Pending proxied HTTP requests over hostHttp WS: reqId -> { res, started }
const pendingHttpProxies = new Map();

function normalizeRoomId(raw) {
  return String(raw || '').replace(/[^0-9a-zA-Z]/g, '').toUpperCase();
}

function getOrCreateRoom(roomKey) {
  let room = rooms.get(roomKey);
  if (!room) {
    room = {
      roomKey,
      deviceId: roomKey.length === 9 ? `${roomKey.slice(0, 3)}-${roomKey.slice(3, 6)}-${roomKey.slice(6, 9)}` : roomKey,
      hostName: 'Windows PC',
      hostUserId: null,
      screenWidth: 1920,
      screenHeight: 1080,
      hostControl: null,
      peerControl: null,
      hostVideo: null,
      peerVideo: null,
      hostAudio: null,
      peerAudio: null,
      hostHttp: null,
      updatedAt: Date.now(),
    };
    rooms.set(roomKey, room);
  }
  return room;
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (c) => {
      size += c.length;
      if (size > 1024 * 1024) {
        reject(new Error('Body too large'));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => {
      try {
        resolve(chunks.length ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : {});
      } catch (e) {
        reject(e);
      }
    });
    req.on('error', reject);
  });
}

function sendJson(res, status, data) {
  res.writeHead(status, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(data));
}

const wssControl = new WebSocketServer({ noServer: true, perMessageDeflate: false });
const wssVideo = new WebSocketServer({ noServer: true, perMessageDeflate: false, maxPayload: 16 * 1024 * 1024 });
const wssAudio = new WebSocketServer({ noServer: true, perMessageDeflate: false, maxPayload: 1024 * 1024 });
const wssHttpTunnel = new WebSocketServer({ noServer: true, perMessageDeflate: false, maxPayload: 16 * 1024 * 1024 });

const server = http.createServer(async (req, res) => {
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
  res.setHeader(
    'Access-Control-Allow-Headers',
    'Content-Type, Authorization, Range, X-File-Name, X-File-Size, X-Transfer-Id'
  );
  if (req.method === 'OPTIONS') {
    res.writeHead(204);
    res.end();
    return;
  }

  const parsed = new URL(req.url || '/', `http://localhost:${PORT}`);
  const pathname = parsed.pathname;

  if (req.method === 'GET' && pathname === '/health') {
    sendJson(res, 200, {
      ok: true,
      service: 'duo-cloud-relay',
      version: '1.0.0',
      onlineHosts: Array.from(rooms.values()).filter((r) => r.hostControl?.readyState === WebSocket.OPEN).length,
      providers: authEngine.getProviderStatus(),
    });
    return;
  }

  // ===== FIRST-TIME MULTI-CHANNEL AUTH API =====
  if (req.method === 'GET' && pathname === '/api/auth/providers') {
    sendJson(res, 200, {
      ok: true,
      status: authEngine.getProviderStatus(),
      config: authEngine.getSanitizedProviderConfig(),
    });
    return;
  }

  if (req.method === 'POST' && pathname === '/api/auth/providers') {
    try {
      const body = await readJsonBody(req);
      const status = authEngine.updateProviders(body);
      sendJson(res, 200, { ok: true, status });
    } catch (err) {
      sendJson(res, 400, { ok: false, error: err.message });
    }
    return;
  }

  if (req.method === 'POST' && pathname === '/api/auth/request-otp') {
    try {
      const body = await readJsonBody(req);
      const result = await authEngine.requestOtp(body.channel, body.target, body.deviceName || 'Device');
      sendJson(res, result.ok ? 200 : 400, result);
    } catch (err) {
      sendJson(res, 400, { ok: false, error: err.message });
    }
    return;
  }

  if (req.method === 'POST' && pathname === '/api/auth/verify-otp') {
    try {
      const body = await readJsonBody(req);
      const result = authEngine.verifyOtp(
        body.challengeId,
        body.code,
        body.deviceId,
        body.deviceName || 'Device',
        body.os || 'unknown'
      );
      sendJson(res, result.ok ? 200 : 400, result);
    } catch (err) {
      sendJson(res, 400, { ok: false, error: err.message });
    }
    return;
  }

  if (req.method === 'GET' && pathname === '/api/auth/me') {
    const authHeader = String(req.headers.authorization || '');
    const token = authHeader.startsWith('Bearer ') ? authHeader.slice(7) : parsed.searchParams.get('token');
    const claims = authEngine.verifyToken(token);
    if (!claims) {
      sendJson(res, 401, { ok: false, error: 'Invalid or expired session' });
      return;
    }
    sendJson(res, 200, {
      ok: true,
      session: {
        userId: claims.uid,
        channel: claims.ch,
        target: claims.tgt,
        deviceId: claims.did,
      },
    });
    return;
  }

  // List online Windows hosts belonging to this authenticated user (or lookup by room ID)
  if (req.method === 'GET' && pathname === '/api/relay/hosts') {
    const authHeader = String(req.headers.authorization || '');
    const token = authHeader.startsWith('Bearer ') ? authHeader.slice(7) : parsed.searchParams.get('token');
    const claims = authEngine.verifyToken(token);
    const list = [];
    for (const r of rooms.values()) {
      if (r.hostControl?.readyState !== WebSocket.OPEN) continue;
      if (claims && r.hostUserId && r.hostUserId !== claims.uid) continue;
      list.push({
        deviceId: r.deviceId,
        roomKey: r.roomKey,
        hostName: r.hostName,
        screenWidth: r.screenWidth,
        screenHeight: r.screenHeight,
        online: true,
      });
    }
    sendJson(res, 200, { ok: true, hosts: list });
    return;
  }

  // ===== GLOBAL HTTP FILE & MUSIC PROXY OVER RELAY =====
  // Routes /relay/proxy/:roomKey/<rest> directly to Windows Host's local HTTP server!
  if (pathname.startsWith('/relay/proxy/')) {
    const sub = pathname.slice('/relay/proxy/'.length);
    const slashIdx = sub.indexOf('/');
    const roomKey = normalizeRoomId(slashIdx >= 0 ? sub.slice(0, slashIdx) : sub);
    const targetPath = (slashIdx >= 0 ? sub.slice(slashIdx) : '/') + (parsed.search || '');
    const room = rooms.get(roomKey);

    if (!room || !room.hostHttp || room.hostHttp.readyState !== WebSocket.OPEN) {
      sendJson(res, 503, { ok: false, error: 'Windows host offline on global relay' });
      return;
    }

    const reqId = crypto.randomBytes(8).toString('hex');
    pendingHttpProxies.set(reqId, { res, headersSent: false });

    const forwardHeaders = {};
    for (const key of ['content-type', 'content-length', 'range', 'x-file-name', 'x-file-size', 'x-transfer-id']) {
      if (req.headers[key]) forwardHeaders[key] = req.headers[key];
    }

    room.hostHttp.send(
      JSON.stringify({
        type: 'http_req_start',
        reqId,
        method: req.method,
        path: targetPath,
        headers: forwardHeaders,
      })
    );

    req.on('data', (chunk) => {
      if (room.hostHttp?.readyState === WebSocket.OPEN) {
        const idBuf = Buffer.from(reqId, 'ascii'); // 16 bytes
        const frame = Buffer.concat([Buffer.from([0x01]), idBuf, chunk]);
        room.hostHttp.send(frame, { binary: true });
      }
    });

    req.on('end', () => {
      if (room.hostHttp?.readyState === WebSocket.OPEN) {
        room.hostHttp.send(JSON.stringify({ type: 'http_req_end', reqId }));
      }
    });

    res.on('close', () => {
      if (pendingHttpProxies.has(reqId)) {
        pendingHttpProxies.delete(reqId);
        if (room.hostHttp?.readyState === WebSocket.OPEN) {
          room.hostHttp.send(JSON.stringify({ type: 'http_req_abort', reqId }));
        }
      }
    });
    return;
  }

  sendJson(res, 404, { ok: false, error: 'Not found' });
});

server.on('connection', (sock) => {
  sock.setNoDelay(true);
  sock.setKeepAlive(true, 10000);
});

server.on('upgrade', (req, socket, head) => {
  if (typeof socket.setNoDelay === 'function') socket.setNoDelay(true);
  const parsed = new URL(req.url || '/', `http://localhost:${PORT}`);
  const pathname = parsed.pathname;
  const roomKey = normalizeRoomId(parsed.searchParams.get('room'));
  const role = parsed.searchParams.get('role') === 'host' ? 'host' : 'peer';
  const token = parsed.searchParams.get('token') || '';
  const claims = authEngine.verifyToken(token);

  if (!roomKey) {
    socket.destroy();
    return;
  }

  const room = getOrCreateRoom(roomKey);

  if (pathname === '/relay/control') {
    wssControl.handleUpgrade(req, socket, head, (ws) => {
      handleRelayControl(ws, room, role, claims);
    });
  } else if (pathname === '/relay/video') {
    wssVideo.handleUpgrade(req, socket, head, (ws) => {
      handleRelayBinary(ws, room, role, 'Video', 500_000, true);
    });
  } else if (pathname === '/relay/audio') {
    wssAudio.handleUpgrade(req, socket, head, (ws) => {
      handleRelayBinary(ws, room, role, 'Audio', 48_000, false);
    });
  } else if (pathname === '/relay/http' && role === 'host') {
    wssHttpTunnel.handleUpgrade(req, socket, head, (ws) => {
      handleHostHttpTunnel(ws, room);
    });
  } else {
    socket.destroy();
  }
});

function handleRelayControl(ws, room, role, claims) {
  if (role === 'host') {
    if (room.hostControl && room.hostControl !== ws) {
      try { room.hostControl.close(); } catch { /* ignore */ }
    }
    room.hostControl = ws;
    if (claims?.uid) room.hostUserId = claims.uid;
    room.updatedAt = Date.now();
    ws.send(JSON.stringify({ type: 'relay_ready', deviceId: room.deviceId, roomKey: room.roomKey }));

    ws.on('message', (data) => {
      const text = data.toString();
      try {
        const msg = JSON.parse(text);
        if (msg.type === 'relay_host_meta') {
          room.hostName = msg.deviceName || room.hostName;
          room.screenWidth = Number(msg.screenWidth || room.screenWidth);
          room.screenHeight = Number(msg.screenHeight || room.screenHeight);
          return;
        }
        if (msg.type === 'relay_keepalive') {
          ws.send(JSON.stringify({ type: 'relay_keepalive_ack', t: msg.t }));
          return;
        }
      } catch { /* forward raw */ }

      if (room.peerControl && room.peerControl.readyState === WebSocket.OPEN) {
        room.peerControl.send(text);
      }
    });

    ws.on('close', () => {
      if (room.hostControl === ws) {
        room.hostControl = null;
        if (room.peerControl?.readyState === WebSocket.OPEN) {
          room.peerControl.send(JSON.stringify({ type: 'relay_host_offline' }));
        }
      }
    });
  } else {
    if (room.peerControl && room.peerControl !== ws) {
      try { room.peerControl.close(); } catch { /* ignore */ }
    }
    room.peerControl = ws;
    room.updatedAt = Date.now();

    if (room.hostControl?.readyState === WebSocket.OPEN) {
      room.hostControl.send(JSON.stringify({ type: 'relay_peer_joined', transport: 'cloud' }));
    } else {
      ws.send(JSON.stringify({ type: 'relay_host_offline' }));
    }

    ws.on('message', (data) => {
      const text = data.toString();
      if (room.hostControl && room.hostControl.readyState === WebSocket.OPEN) {
        room.hostControl.send(text);
      }
    });

    ws.on('close', () => {
      if (room.peerControl === ws) {
        room.peerControl = null;
        if (room.hostControl?.readyState === WebSocket.OPEN) {
          room.hostControl.send(JSON.stringify({ type: 'relay_peer_left' }));
        }
      }
    });
  }
}

function handleRelayBinary(ws, room, role, kind, maxBufferedBytes, checkKeyframe) {
  const selfField = `${role}${kind}`;
  const targetField = `${role === 'host' ? 'peer' : 'host'}${kind}`;

  if (room[selfField] && room[selfField] !== ws) {
    try { room[selfField].close(); } catch { /* ignore */ }
  }
  room[selfField] = ws;

  ws.on('message', (data, isBinary) => {
    if (!isBinary) return;
    const target = room[targetField];
    if (!target || target.readyState !== WebSocket.OPEN) return;
    const buf = Buffer.isBuffer(data) ? data : Buffer.from(data);
    if (checkKeyframe) {
      const flags = buf.length > 5 ? buf[4] : 0;
      const isCritical = (flags & 0x03) !== 0;
      if (!isCritical && target.bufferedAmount > maxBufferedBytes) return;
    } else if (target.bufferedAmount > maxBufferedBytes) {
      return;
    }
    target.send(buf, { binary: true });
  });

  ws.on('close', () => {
    if (room[selfField] === ws) room[selfField] = null;
  });
}

function handleHostHttpTunnel(ws, room) {
  if (room.hostHttp && room.hostHttp !== ws) {
    try { room.hostHttp.close(); } catch { /* ignore */ }
  }
  room.hostHttp = ws;

  ws.on('message', (data, isBinary) => {
    if (isBinary) {
      const buf = Buffer.isBuffer(data) ? data : Buffer.from(data);
      if (buf.length < 17) return;
      const reqId = buf.subarray(1, 17).toString('ascii');
      const entry = pendingHttpProxies.get(reqId);
      if (entry && !entry.res.writableEnded) {
        entry.res.write(buf.subarray(17));
      }
      return;
    }
    try {
      const msg = JSON.parse(data.toString());
      const entry = pendingHttpProxies.get(msg.reqId);
      if (!entry) return;
      if (msg.type === 'http_res_head') {
        entry.res.writeHead(msg.statusCode || 200, msg.headers || {});
        entry.headersSent = true;
      } else if (msg.type === 'http_res_end') {
        pendingHttpProxies.delete(msg.reqId);
        if (!entry.res.writableEnded) entry.res.end();
      } else if (msg.type === 'http_res_error') {
        pendingHttpProxies.delete(msg.reqId);
        if (!entry.headersSent) entry.res.writeHead(502);
        if (!entry.res.writableEnded) entry.res.end(msg.error || 'Relay proxy error');
      }
    } catch { /* ignore */ }
  });

  ws.on('close', () => {
    if (room.hostHttp === ws) room.hostHttp = null;
  });
}

server.listen(PORT, '0.0.0.0', () => {
  console.log(`[DUO Cloud Relay] Listening on http://0.0.0.0:${PORT}`);
  console.log(`[DUO Cloud Relay] Auth providers:`, authEngine.getProviderStatus());
});
