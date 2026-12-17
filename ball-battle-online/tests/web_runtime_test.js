// Headless runtime test: mock DOM + Canvas2D, execute preview game script for N frames.
const fs = require('fs');
const vm = require('vm');
const path = require('path');

const html = fs.readFileSync(path.join(__dirname, '..', 'web', 'index.html'), 'utf8');
const code = html.match(/<script>([\s\S]*?)<\/script>/)[1];

const noop = () => {};
const ctxMock = new Proxy({
  setTransform: noop, fillRect: noop, clearRect: noop, beginPath: noop,
  moveTo: noop, lineTo: noop, arc: noop, arcTo: noop, closePath: noop,
  fill: noop, stroke: noop, strokeRect: noop, fillText: noop, save: noop, restore: noop,
  createRadialGradient: () => ({ addColorStop: noop }),
}, { get: (t, k) => (k in t ? t[k] : (typeof k === 'string' && k.startsWith('measure') ? () => ({ width: 10 }) : noop)), set: () => true });

const canvasMock = {
  clientWidth: 1280, clientHeight: 720, width: 1280, height: 720,
  getContext: () => ctxMock, addEventListener: noop, setPointerCapture: noop,
  getBoundingClientRect: () => ({ left: 0, top: 0 }),
};
const btnMock = { onclick: null };
const documentMock = {
  getElementById: (id) => (id === 'cv' ? canvasMock : btnMock),
};

let rafCb = null;
let frames = 0;
const sandbox = {
  console, Math, Date, performance: { now: () => frames * 16.7 },
  devicePixelRatio: 1,
  document: documentMock,
  addEventListener: noop,
  requestAnimationFrame: (cb) => { rafCb = cb; },
};
sandbox.window = sandbox;
vm.createContext(sandbox);

try {
  vm.runInContext(code, sandbox, { filename: 'preview/index.html' });
} catch (e) {
  console.error('SCRIPT INIT ERROR:', e.stack);
  process.exit(1);
}

const errors = [];
for (let i = 0; i < 600; i++) {
  frames++;
  const cb = rafCb;
  rafCb = null;
  if (!cb) { errors.push('no raf at frame ' + i); break; }
  try { cb(frames * 16.7); } catch (e) { errors.push('frame ' + i + ': ' + e.message); break; }
}

const read = (expr) => vm.runInContext(expr, sandbox);
try {
  read('me.wantSplit = true; me.wantEject = true;');
  const cb = rafCb; rafCb = null;
  if (cb) cb(++frames * 16.7);
} catch (e) { errors.push('input: ' + e.message); }

if (errors.length) {
  console.error('RUNTIME ERRORS:\n' + errors.join('\n'));
  process.exit(1);
}
console.log('PREVIEW RUNTIME OK | frames=' + frames +
  ' | mass=' + Math.floor(read('totalMass(me)')) +
  ' | score=' + Math.floor(read('me.score')) +
  ' | bots=' + read('players.length - 1') +
  ' | gameOver=' + read('gameover' in sandbox ? 'gameover' : 'gameOver'));
