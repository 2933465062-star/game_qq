"use strict";

// 本地权威联机服务器：Node 内置模块实现，无需 npm install。
// 浏览器和安卓 APK 都连接这里的 WebSocket，服务器跑游戏逻辑并广播快照。

const http = require('http');
const fs = require('fs');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const { createEngine, CFG } = require('./game-engine');

const PORT = Number(process.env.PORT) || 8787;
const WS_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';
const MAX_PAYLOAD = 2 * 1024 * 1024;

class WSConn {
  constructor(socket, req) {
    this.socket = socket;
    this.buffer = Buffer.alloc(0);
    this.fragments = [];
    this.handlers = { message: [], close: [] };
    this.closed = false;
    this.playerId = 0;
    this.playerName = '';

    const key = req.headers['sec-websocket-key'];
    const accept = crypto.createHash('sha1').update(key + WS_GUID).digest('base64');
    socket.write(
      'HTTP/1.1 101 Switching Protocols\r\n' +
      'Upgrade: websocket\r\n' +
      'Connection: Upgrade\r\n' +
      'Sec-WebSocket-Accept: ' + accept + '\r\n' +
      '\r\n'
    );

    socket.on('data', chunk => this._onData(chunk));
    socket.on('close', () => this._markClosed());
    socket.on('error', () => this._markClosed());
  }

  on(event, cb) {
    if (this.handlers[event]) this.handlers[event].push(cb);
  }

  _emit(event, arg) {
    for (const cb of this.handlers[event] || []) {
      try { cb(arg); } catch (e) { console.error('WS handler error:', e); }
    }
  }

  _markClosed() {
    if (this.closed) return;
    this.closed = true;
    this._emit('close');
  }

  _onData(chunk) {
    this.buffer = Buffer.concat([this.buffer, chunk]);
    while (this.buffer.length >= 2) {
      const b0 = this.buffer[0];
      const b1 = this.buffer[1];
      const fin = (b0 & 0x80) !== 0;
      const opcode = b0 & 0x0f;
      let len = b1 & 0x7f;
      let offset = 2;

      if (len === 126) {
        if (this.buffer.length < 4) return;
        len = this.buffer.readUInt16BE(2);
        offset = 4;
      } else if (len === 127) {
        if (this.buffer.length < 10) return;
        const big = this.buffer.readBigUInt64BE(2);
        if (big > BigInt(MAX_PAYLOAD)) { this.close(); return; }
        len = Number(big);
        offset = 10;
      }

      const masked = (b1 & 0x80) !== 0;
      let mask = null;
      if (masked) {
        if (this.buffer.length < offset + 4) return;
        mask = this.buffer.slice(offset, offset + 4);
        offset += 4;
      }
      if (len > MAX_PAYLOAD) { this.close(); return; }
      if (this.buffer.length < offset + len) return;

      const payload = Buffer.from(this.buffer.slice(offset, offset + len));
      if (mask) {
        for (let i = 0; i < len; i++) payload[i] ^= mask[i % 4];
      }
      this.buffer = this.buffer.slice(offset + len);

      if (opcode === 0x8) { this.close(); return; }
      if (opcode === 0x9) { this._sendFrame(0xA, payload); continue; }
      if (opcode === 0xA) continue;

      if (opcode === 0x1) this.fragments = [payload];
      else if (opcode === 0x0) {
        if (!this.fragments.length) continue;
        this.fragments.push(payload);
      } else continue;

      if (fin) {
        const text = Buffer.concat(this.fragments).toString('utf8');
        this.fragments = [];
        this._emit('message', text);
      }
    }
  }

  _sendFrame(opcode, payload) {
    if (this.closed) return;
    const len = payload.length;
    let header;
    if (len < 126) {
      header = Buffer.alloc(2);
      header[0] = 0x80 | opcode;
      header[1] = len;
    } else if (len < 65536) {
      header = Buffer.alloc(4);
      header[0] = 0x80 | opcode;
      header[1] = 126;
      header.writeUInt16BE(len, 2);
    } else {
      header = Buffer.alloc(10);
      header[0] = 0x80 | opcode;
      header[1] = 127;
      header.writeBigUInt64BE(BigInt(len), 2);
    }
    this.socket.write(Buffer.concat([header, payload]));
  }

  sendRaw(text) {
    this._sendFrame(0x1, Buffer.from(text, 'utf8'));
  }

  send(obj) {
    this.sendRaw(JSON.stringify(obj));
  }

  close() {
    if (this.closed) return;
    try { this._sendFrame(0x8, Buffer.alloc(0)); } catch (_) {}
    this._markClosed();
    try { this.socket.end(); } catch (_) {}
  }
}

const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
const engine = createEngine();
const conns = new Set();

function broadcast(obj) {
  const text = JSON.stringify(obj);
  for (const c of conns) c.sendRaw(text);
}

function handleMessage(conn, raw) {
  let msg;
  try { msg = JSON.parse(raw); } catch (_) { return; }
  if (!msg || typeof msg !== 'object') return;

  if (msg.type === 'join') {
    if (conn.playerId) return;
    const p = engine.addPlayer(msg.name || '玩家', false);
    conn.playerId = p.id;
    conn.playerName = p.name;
    conn.send({
      type: 'init',
      id: p.id,
      name: p.name,
      world: CFG.WORLD,
      pellets: engine.allPellets(),
      viruses: engine.viruses
    });
    broadcast({ type: 'system', text: p.name + ' 加入了房间' });
    return;
  }

  if (msg.type === 'input' && conn.playerId) {
    const p = engine.playerById(conn.playerId);
    if (!p) return;
    p.dirX = clamp(Number(msg.dx) || 0, -1, 1);
    p.dirY = clamp(Number(msg.dy) || 0, -1, 1);
    if (msg.split === true) p.wantSplit = true;
    if (msg.eject === true) p.wantEject = true;
    p.ejectHeld = msg.ejectHeld === true;
  }
}

const webPath = path.join(__dirname, '..', 'web', 'index.html');
const apkCandidates = [
  path.join(__dirname, '..', 'release', 'BallBattle-online.apk'),
  path.join(__dirname, '..', 'app', 'build', 'outputs', 'apk', 'debug', 'app-debug.apk')
];
const apkPath = apkCandidates.find(p => fs.existsSync(p)) || apkCandidates[0];
let previewHtml = fs.readFileSync(webPath, 'utf8');
previewHtml = previewHtml.replace(
  '</head>',
  '<script>window.NET_WS_URL = "ws://" + location.host;</script></head>'
);

const server = http.createServer((req, res) => {
  const url = (req.url || '/').split('?')[0];
  if (url === '/' || url === '/index.html') {
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    res.end(previewHtml);
    return;
  }
  if (url === '/apk') {
    if (!fs.existsSync(apkPath)) {
      res.writeHead(404); res.end('APK not built yet'); return;
    }
    const stat = fs.statSync(apkPath);
    res.writeHead(200, {
      'Content-Type': 'application/vnd.android.package-archive',
      'Content-Length': stat.size
    });
    fs.createReadStream(apkPath).pipe(res);
    return;
  }
  res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
  res.end('Not found');
});

server.on('upgrade', (req, socket) => {
  const upgrade = String(req.headers.upgrade || '').toLowerCase();
  const key = req.headers['sec-websocket-key'];
  if (upgrade !== 'websocket' || !key) { socket.destroy(); return; }
  const conn = new WSConn(socket, req);
  conns.add(conn);
  conn.on('message', text => handleMessage(conn, text));
  conn.on('close', () => {
    if (conn.playerId) {
      engine.removePlayer(conn.playerId);
      broadcast({ type: 'system', text: conn.playerName + ' 离开了房间' });
    }
    conns.delete(conn);
  });
  conn.send({ type: 'hello', world: CFG.WORLD, players: engine.players.length });
});

let lastTick = Date.now();
let lastBroadcast = 0;
setInterval(() => {
  const now = Date.now();
  const dt = (now - lastTick) / 1000;
  lastTick = now;
  engine.update(dt);
  if (now - lastBroadcast >= 50) {
    const state = engine.snapshot();
    for (const c of conns) c.sendRaw(JSON.stringify(state));
    lastBroadcast = now;
  }
}, 1000 / 60);

server.listen(PORT, () => {
  console.log('BallBattle WebSocket server ready on port ' + PORT);
  console.log('Browser client: http://localhost:' + PORT + '/');
  console.log('WebSocket:      ws://localhost:' + PORT);
  const nets = os.networkInterfaces();
  for (const list of Object.values(nets)) {
    for (const item of list || []) {
      if (item.family === 'IPv4' && !item.internal) {
        console.log('LAN:            http://' + item.address + ':' + PORT + '/  |  ws://' + item.address + ':' + PORT);
      }
    }
  }
});

process.on('SIGINT', () => server.close(() => process.exit(0)));
