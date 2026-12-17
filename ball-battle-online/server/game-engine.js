"use strict";

// 权威游戏逻辑：与 Android/浏览器单机版机制保持一致，但运行在服务器上。
// 客户端只上报输入并渲染快照，避免双端各算各的导致不同步。

const CFG = {
  WORLD: 3200,
  PELLETS: 720,
  VIRUSES: 20,
  BOTS: 6,
  START_MASS: 42,
  PELLET_MASS: 1,
  VIRUS_MASS: 68,
  EJECT_MASS: 14,
  EJECT_LOSS: 14,
  EJECT_MIN_MASS: 32,
  EJECT_SPEED: 520,
  EJECT_LOCK: 250,
  EJECT_INTERVAL: 110,
  MIN_SPLIT: 36,
  MAX_CELLS: 16,
  SPLIT_SPEED: 640,
  MERGE_DELAY: 4000,
  MERGE_ANIM_DUR: 0.55,
  EAT_RATIO: 1.12,
  DECAY_START: 220,
  COLORS: ['#2e7cf6', '#ef5350', '#4caf50', '#9c27b0', '#ff9800', '#00bcd4',
           '#e91e63', '#3f51b5', '#cddc39', '#795548', '#009688', '#ff7043'],
  FOOD: ['#ffb74d', '#81d4fa', '#ce93d8', '#aed581', '#ff8a80', '#90caf9']
};

const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
const rand = (a, b) => a + Math.random() * (b - a);
const dist = (x1, y1, x2, y2) => Math.hypot(x1 - x2, y1 - y2);
const rOf = m => Math.max(7, Math.sqrt(m) * 4);
const speedOf = m => clamp(215 / (1 + m * 0.001), 72, 240);

function createEngine() {
  const engine = {
    timeMs: 0,
    players: [],
    pellets: [],
    viruses: [],
    ejects: [],
    respawn: new Map(),
    nextId: 1,
    dirtyPellets: new Set()
  };

  engine.playerById = id => engine.players.find(p => p.id === id);

  function randomPellet() {
    const p = { x: rand(0, CFG.WORLD), y: rand(0, CFG.WORLD) };
    return { x: p.x, y: p.y, color: CFG.FOOD[(Math.random() * CFG.FOOD.length) | 0], shape: (Math.random() * 3) | 0 };
  }

  function newVirus() {
    return { x: rand(0, CFG.WORLD), y: rand(0, CFG.WORLD) };
  }

  function randomSpawn(nearCenter) {
    if (nearCenter) {
      return { x: CFG.WORLD / 2 + rand(-140, 140), y: CFG.WORLD / 2 + rand(-140, 140) };
    }
    let x = 0, y = 0, guard = 0;
    do {
      x = rand(0, CFG.WORLD);
      y = rand(0, CFG.WORLD);
      guard++;
    } while (dist(x, y, CFG.WORLD / 2, CFG.WORLD / 2) < 520 && guard < 50);
    return { x, y };
  }

  function makeCell(x, y, mass, owner, vx = 0, vy = 0, delay = 0) {
    return {
      x, y, mass, ownerId: owner.id, color: owner.color, name: owner.name,
      vx, vy, fx: 1, fy: 0,
      mergeAt: engine.timeMs + delay,
      mergingInto: null, mergeFromX: 0, mergeFromY: 0, mergeT: 0, mergeStartMass: 0
    };
  }

  engine.addPlayer = function (name, bot = false) {
    const id = engine.nextId++;
    const p = {
      id,
      name: String(name || '玩家').slice(0, 10),
      color: CFG.COLORS[(id - 1) % CFG.COLORS.length],
      bot,
      cells: [],
      dirX: 0,
      dirY: 0,
      score: 0,
      wantSplit: false,
      wantEject: false,
      ejectHeld: false,
      lastEjectAt: 0,
      botThinkAt: 0
    };
    const pos = randomSpawn(!bot);
    const mass = bot ? CFG.START_MASS + rand(0, 120) : CFG.START_MASS;
    p.cells.push(makeCell(pos.x, pos.y, mass, p));
    engine.players.push(p);
    return p;
  };

  engine.removePlayer = function (id) {
    engine.players = engine.players.filter(p => p.id !== id);
    engine.respawn.delete(id);
  };

  function centerOf(cells) {
    let m = 0, x = 0, y = 0;
    for (const c of cells) { x += c.x * c.mass; y += c.y * c.mass; m += c.mass; }
    return m > 0 ? { x: x / m, y: y / m } : { x: CFG.WORLD / 2, y: CFG.WORLD / 2 };
  }

  function faceOf(c, p) {
    const len = Math.hypot(p.dirX, p.dirY);
    if (len >= 0.05) return { x: p.dirX / len, y: p.dirY / len };
    const cc = centerOf(p.cells);
    const gx = cc.x - c.x, gy = cc.y - c.y, gd = Math.hypot(gx, gy);
    if (gd > 1) return { x: gx / gd, y: gy / gd };
    return { x: c.fx || 1, y: c.fy || 0 };
  }

  function split(p) {
    const snap = [...p.cells];
    for (const c of snap) {
      if (p.cells.length >= CFG.MAX_CELLS) break;
      if (c.mass < CFG.MIN_SPLIT) continue;
      const half = c.mass / 2;
      c.mass = half;
      const f = faceOf(c, p);
      const off = rOf(c.mass) * 0.7;
      const nc = makeCell(c.x + f.x * off, c.y + f.y * off, half, p,
        f.x * CFG.SPLIT_SPEED, f.y * CFG.SPLIT_SPEED, CFG.MERGE_DELAY);
      nc.fx = f.x; nc.fy = f.y;
      p.cells.push(nc);
      c.mergeAt = engine.timeMs + CFG.MERGE_DELAY;
    }
  }

  function eject(p) {
    for (const c of p.cells) {
      if (c.mass < CFG.EJECT_MIN_MASS) continue;
      const f = faceOf(c, p);
      c.mass -= CFG.EJECT_LOSS;
      engine.ejects.push({
        x: c.x + f.x * (rOf(c.mass) + 6),
        y: c.y + f.y * (rOf(c.mass) + 6),
        vx: f.x * CFG.EJECT_SPEED,
        vy: f.y * CFG.EJECT_SPEED,
        color: p.color,
        ownerId: p.id,
        mass: CFG.EJECT_MASS,
        createdAt: engine.timeMs
      });
    }
  }

  function forceBurst(c, owner) {
    const room = CFG.MAX_CELLS - owner.cells.length + 1;
    const n = clamp(room, 1, 5);
    if (n <= 1) return;
    const share = c.mass / n;
    c.mass = share;
    let dx = owner.dirX, dy = owner.dirY;
    const len = Math.hypot(dx, dy);
    if (len < 0.05) { dx = 1; dy = 0; } else { dx /= len; dy /= len; }
    const base = Math.atan2(dy, dx);
    for (let i = 1; i < n; i++) {
      const a = base + (Math.PI * 2 * i / n) * 0.55 - (Math.PI * (n - 2)) * 0.275;
      owner.cells.push(makeCell(
        c.x + Math.cos(a) * rOf(c.mass) * 0.8,
        c.y + Math.sin(a) * rOf(c.mass) * 0.8,
        share, owner,
        Math.cos(a) * CFG.SPLIT_SPEED * 0.85,
        Math.sin(a) * CFG.SPLIT_SPEED * 0.85,
        CFG.MERGE_DELAY
      ));
    }
    c.vx = dx * CFG.SPLIT_SPEED * 0.85;
    c.vy = dy * CFG.SPLIT_SPEED * 0.85;
    c.mergeAt = engine.timeMs + CFG.MERGE_DELAY;
  }

  function mergeOwnCells(dt) {
    for (const p of engine.players) {
      if (p.cells.length < 2) continue;
      for (const small of p.cells) {
        if (small.mergingInto || engine.timeMs < small.mergeAt) continue;
        for (const big of p.cells) {
          if (big === small || big.mergingInto || big.mass < small.mass * 0.98) continue;
          const d = dist(small.x, small.y, big.x, big.y);
          if (d < rOf(big.mass) * 0.82) {
            small.mergingInto = big;
            small.mergeFromX = small.x;
            small.mergeFromY = small.y;
            small.mergeStartMass = small.mass;
            small.mergeT = 0;
            break;
          }
        }
      }
    }
    for (const p of engine.players) {
      for (let i = p.cells.length - 1; i >= 0; i--) {
        const s = p.cells[i];
        const big = s.mergingInto;
        if (!big) continue;
        s.mergeT += dt / CFG.MERGE_ANIM_DUR;
        const t = clamp(s.mergeT, 0, 1);
        const e = t * t * (3 - 2 * t);
        s.x = s.mergeFromX + (big.x - s.mergeFromX) * e;
        s.y = s.mergeFromY + (big.y - s.mergeFromY) * e;
        const newMass = s.mergeStartMass * (1 - e);
        big.mass += (s.mass - newMass);
        s.mass = newMass;
        if (t >= 1) {
          big.mass += s.mass;
          p.cells.splice(i, 1);
        }
      }
    }
  }

  function botThink(p) {
    p.botThinkAt = engine.timeMs + rand(120, 260);
    let main = null;
    for (const c of p.cells) if (!main || c.mass > main.mass) main = c;
    if (!main) return;
    const cc = centerOf(p.cells);
    let tx = 0, ty = 0, tw = 0, px = 0, py = 0, pw = 0;
    for (const q of engine.players) {
      if (q.id === p.id) continue;
      for (const c of q.cells) {
        const d = dist(c.x, c.y, cc.x, cc.y);
        if (d > 900 || d < 0.01) continue;
        const w = 1000 / d;
        if (c.mass > main.mass * CFG.EAT_RATIO) {
          tx -= (c.x - cc.x) / d * w; ty -= (c.y - cc.y) / d * w; tw += w;
        } else if (main.mass > c.mass * CFG.EAT_RATIO * 1.15) {
          px += (c.x - cc.x) / d * w; py += (c.y - cc.y) / d * w; pw += w;
        }
      }
    }
    const step = Math.max(1, (CFG.PELLETS / 90) | 0);
    for (let i = 0; i < CFG.PELLETS; i += step) {
      const f = engine.pellets[i];
      const d = dist(f.x, f.y, cc.x, cc.y);
      if (d > 1 && d < 700) {
        const w = 220 / d;
        px += (f.x - cc.x) / d * w; py += (f.y - cc.y) / d * w; pw += w;
      }
    }
    if (tw > pw * 1.2 && tw > 0) { p.dirX = tx; p.dirY = ty; }
    else if (pw > 0) {
      p.dirX = px; p.dirY = py;
      if (main.mass > 180 && pw > 6 && Math.random() < 0.04) p.wantSplit = true;
    } else {
      const a = Math.atan2(cc.y - CFG.WORLD / 2, cc.x - CFG.WORLD / 2) + rand(-0.5, 0.5);
      p.dirX = Math.cos(a); p.dirY = Math.sin(a);
    }
    if (Math.random() < 0.004) p.wantEject = true;
  }

  engine.update = function (dt) {
    const step = clamp(dt, 0, 0.05);
    engine.timeMs += step * 1000;

    for (const p of engine.players) {
      if (p.wantSplit) { split(p); p.wantSplit = false; }
      const due = p.wantEject || (p.ejectHeld && engine.timeMs - p.lastEjectAt >= CFG.EJECT_INTERVAL);
      if (due) { eject(p); p.lastEjectAt = engine.timeMs; p.wantEject = false; }
    }

    const decay = Math.exp(-3.2 * step);
    for (const p of engine.players) {
      if (!p.cells.length) continue;
      const raw = Math.hypot(p.dirX, p.dirY);
      const len = raw > 1 ? raw : 1;
      const dx = p.dirX / len, dy = p.dirY / len;
      const power = Math.min(1, raw);
      let main = p.cells[0];
      for (const c of p.cells) if (c.mass > main.mass) main = c;
      for (const c of p.cells) {
        if (c.mergingInto) continue;
        const sp = speedOf(c.mass) * power;
        c.x += (dx * sp + c.vx) * step;
        c.y += (dy * sp + c.vy) * step;
        if (c !== main) {
          const gx = main.x - c.x, gy = main.y - c.y, gd = Math.hypot(gx, gy);
          if (gd > 1) {
            const massBonus = clamp(main.mass / c.mass, 0.6, 2.2);
            const gsp = speedOf(c.mass) * 0.42 * massBonus;
            const gs = Math.min(gsp, gd * 2.6);
            c.x += gx / gd * gs * step;
            c.y += gy / gd * gs * step;
          }
        }
        const f = faceOf(c, p);
        c.fx = f.x; c.fy = f.y;
        c.vx *= decay; c.vy *= decay;
        if (c.mass > CFG.DECAY_START) c.mass -= c.mass * 0.0016 * step;
        c.x = clamp(c.x, rOf(c.mass), CFG.WORLD - rOf(c.mass));
        c.y = clamp(c.y, rOf(c.mass), CFG.WORLD - rOf(c.mass));
      }
    }

    // 冷却期分身有体积，不能重叠；冷却结束后才允许滑入融合
    for (const p of engine.players) {
      const cs = p.cells;
      for (let i = 0; i < cs.length; i++) {
        for (let j = i + 1; j < cs.length; j++) {
          const a = cs[i], b = cs[j];
          if (a.mergingInto || b.mergingInto) continue;
          if (engine.timeMs >= a.mergeAt && engine.timeMs >= b.mergeAt) continue;
          let dx = b.x - a.x, dy = b.y - a.y, d = Math.hypot(dx, dy);
          if (d < 0.01) { dx = 1; dy = 0; d = 0.01; }
          const minD = (rOf(a.mass) + rOf(b.mass)) * 0.92;
          if (d < minD) {
            const push = (minD - d) * 0.5, ux = dx / d, uy = dy / d;
            a.x -= ux * push; a.y -= uy * push;
            b.x += ux * push; b.y += uy * push;
          }
        }
      }
    }

    for (let i = engine.ejects.length - 1; i >= 0; i--) {
      const e = engine.ejects[i];
      e.x += e.vx * step; e.y += e.vy * step;
      e.vx *= decay; e.vy *= decay;
      if (e.x < 0 || e.y < 0 || e.x > CFG.WORLD || e.y > CFG.WORLD) engine.ejects.splice(i, 1);
    }

    const all = [];
    for (const p of engine.players) all.push(...p.cells);
    const ownerOf = new Map(engine.players.map(p => [p.id, p]));
    const eaten = new Set();

    for (const c of all) {
      if (eaten.has(c) || c.mergingInto) continue;
      for (let i = 0; i < engine.pellets.length; i++) {
        const f = engine.pellets[i];
        if (Math.abs(f.x - c.x) > rOf(c.mass) || Math.abs(f.y - c.y) > rOf(c.mass)) continue;
        if (dist(f.x, f.y, c.x, c.y) < rOf(c.mass) - 3) {
          c.mass += CFG.PELLET_MASS;
          const o = ownerOf.get(c.ownerId);
          if (o) o.score += CFG.PELLET_MASS;
          engine.pellets[i] = randomPellet();
          engine.dirtyPellets.add(i);
        }
      }
    }

    for (let i = engine.ejects.length - 1; i >= 0; i--) {
      const e = engine.ejects[i];
      let consumed = false;
      for (const c of all) {
        if (eaten.has(c) || c.mergingInto) continue;
        if (e.ownerId === c.ownerId && engine.timeMs - e.createdAt < CFG.EJECT_LOCK) continue;
        if (c.mass < e.mass * CFG.EAT_RATIO) continue;
        if (dist(e.x, e.y, c.x, c.y) < rOf(c.mass) - rOf(e.mass) * 0.4) {
          c.mass += e.mass;
          const o = ownerOf.get(c.ownerId);
          if (o) o.score += e.mass;
          consumed = true;
          break;
        }
      }
      if (consumed) engine.ejects.splice(i, 1);
    }

    for (const a of all) {
      if (eaten.has(a) || a.mergingInto) continue;
      for (const b of all) {
        if (a === b || eaten.has(b) || b.mergingInto || a.ownerId === b.ownerId) continue;
        if (a.mass <= b.mass * CFG.EAT_RATIO) continue;
        if (dist(a.x, a.y, b.x, b.y) < rOf(a.mass) - rOf(b.mass) * 0.55) {
          a.mass += b.mass;
          const o = ownerOf.get(a.ownerId);
          if (o) o.score += b.mass;
          eaten.add(b);
        }
      }
    }

    const vr = rOf(CFG.VIRUS_MASS);
    for (let vi = 0; vi < engine.viruses.length; vi++) {
      const v = engine.viruses[vi];
      for (const c of all) {
        if (eaten.has(c) || c.mergingInto) continue;
        if (dist(c.x, c.y, v.x, v.y) > rOf(c.mass) + vr * 0.75) continue;
        if (c.mass >= CFG.VIRUS_MASS * 0.8) {
          const o = ownerOf.get(c.ownerId);
          if (o) {
            c.mass += CFG.VIRUS_MASS * 0.45;
            o.score += CFG.VIRUS_MASS * 0.45;
            forceBurst(c, o);
          }
          engine.viruses[vi] = newVirus();
        }
        break;
      }
    }

    for (const p of engine.players) p.cells = p.cells.filter(c => !eaten.has(c));
    mergeOwnCells(step);
    for (const p of engine.players) if (p.bot && engine.timeMs >= p.botThinkAt) botThink(p);

    for (const p of engine.players) {
      if (p.cells.length === 0 && !engine.respawn.has(p.id)) {
        if (p.bot) p.score = 0;
        engine.respawn.set(p.id, engine.timeMs + 3000);
      }
    }
    for (const [id, at] of engine.respawn) {
      if (engine.timeMs < at) continue;
      const p = engine.playerById(id);
      if (p) {
        const pos = randomSpawn(!p.bot);
        p.cells.push(makeCell(pos.x, pos.y, CFG.START_MASS, p));
      }
      engine.respawn.delete(id);
    }
  };

  engine.allPellets = function () {
    return engine.pellets.map((p, i) => ({ i, x: p.x, y: p.y, color: p.color, shape: p.shape }));
  };

  engine.snapshot = function () {
    const players = engine.players.map(p => ({
      id: p.id,
      name: p.name,
      color: p.color,
      bot: p.bot,
      score: Math.round(p.score),
      dead: p.cells.length === 0,
      cells: p.cells.map(c => ({
        x: Math.round(c.x * 10) / 10,
        y: Math.round(c.y * 10) / 10,
        mass: Math.round(c.mass * 10) / 10,
        fx: Math.round(c.fx * 1000) / 1000,
        fy: Math.round(c.fy * 1000) / 1000,
        fade: c.mergingInto ? clamp(1 - c.mergeT * 0.75, 0.25, 1) : 1
      }))
    }));
    const ejects = engine.ejects.map(e => ({
      x: Math.round(e.x * 10) / 10,
      y: Math.round(e.y * 10) / 10,
      mass: e.mass,
      color: e.color,
      ownerId: e.ownerId
    }));
    const viruses = engine.viruses.map(v => ({ x: Math.round(v.x * 10) / 10, y: Math.round(v.y * 10) / 10 }));
    const pellets = [...engine.dirtyPellets].map(i => ({ i, ...engine.pellets[i] }));
    engine.dirtyPellets.clear();
    return { type: 'state', t: Math.floor(engine.timeMs), players, ejects, viruses, pellets };
  };

  const botNames = ['小蓝', '大火', '绿巨人', '紫龙', '橙子', '闪电', '粉红豹', '深海', '柠檬', '大地', '岩浆'];
  for (let i = 0; i < CFG.BOTS; i++) engine.addPlayer(botNames[i % botNames.length], true);
  for (let i = 0; i < CFG.PELLETS; i++) engine.pellets.push(randomPellet());
  for (let i = 0; i < CFG.VIRUSES; i++) engine.viruses.push(newVirus());

  return engine;
}

module.exports = { CFG, createEngine };
