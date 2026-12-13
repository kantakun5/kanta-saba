const EVENT_COLORS = Object.freeze({
  fishing: '#247870',
  hunt: '#8c2d38',
  mob: '#6e4494',
  trader: '#a66321',
  default: '#d4a23c',
});

const EVENT_LABELS = Object.freeze({
  fishing: '釣',
  hunt: '狩',
  mob: '虹',
  trader: '商',
  default: '★',
});

function clamp(v, min, max) {
  return Math.max(min, Math.min(max, v));
}

export function createRenderer2D(canvas, callbacks = {}) {
  const ctx = canvas.getContext('2d');
  if (!ctx) {
    return null;
  }

  let active = false;
  let worldName = 'world';
  let centerX = 0;
  let centerZ = 0;
  let pixelsPerBlock = 2.5;
  let actors = [];
  let events = [];
  let jukeboxes = [];
  let eventFilter = 'all';
  let dragging = false;
  let dragMoved = false;
  let lastClientX = 0;
  let lastClientY = 0;
  let rafId = 0;
  let needsRedraw = true;

  // Optional section surface color hints cached from FM3D top faces: Map<"cx,cz", Map<"lx,lz", {y, rgb}>>
  const chunkTopCache = new Map();
  const hitActors = [];

  function resize() {
    const rect = canvas.getBoundingClientRect();
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const w = Math.max(1, Math.floor(rect.width * dpr));
    const h = Math.max(1, Math.floor(rect.height * dpr));
    if (canvas.width !== w || canvas.height !== h) {
      canvas.width = w;
      canvas.height = h;
      needsRedraw = true;
    }
  }

  function worldToScreen(wx, wz, width, height) {
    return {
      sx: width * 0.5 + (wx - centerX) * pixelsPerBlock,
      sy: height * 0.5 + (wz - centerZ) * pixelsPerBlock,
    };
  }

  function screenToWorld(sx, sy, width, height) {
    return {
      wx: centerX + (sx - width * 0.5) / pixelsPerBlock,
      wz: centerZ + (sy - height * 0.5) / pixelsPerBlock,
    };
  }

  function drawGrid(width, height) {
    const chunkPx = 16 * pixelsPerBlock;
    const topLeft = screenToWorld(0, 0, width, height);
    const botRight = screenToWorld(width, height, width, height);
    const minCx = Math.floor(topLeft.wx / 16) - 1;
    const maxCx = Math.floor(botRight.wx / 16) + 1;
    const minCz = Math.floor(topLeft.wz / 16) - 1;
    const maxCz = Math.floor(botRight.wz / 16) + 1;

    // Draw cached chunk terrain footprints when available
    for (let cz = minCz; cz <= maxCz; cz++) {
      for (let cx = minCx; cx <= maxCx; cx++) {
        const key = `${cx},${cz}`;
        const tile = chunkTopCache.get(key);
        if (!tile) {
          continue;
        }
        const { sx, sy } = worldToScreen(cx * 16, cz * 16, width, height);
        if (pixelsPerBlock < 1.2) {
          ctx.fillStyle = tile.avgCss;
          ctx.fillRect(sx, sy, chunkPx + 0.5, chunkPx + 0.5);
        } else {
          const cell = pixelsPerBlock;
          for (let i = 0; i < 256; i++) {
            const c = tile.colors[i];
            if (!c) {
              continue;
            }
            const lx = i & 15;
            const lz = i >> 4;
            ctx.fillStyle = c;
            ctx.fillRect(sx + lx * cell, sy + lz * cell, cell + 0.5, cell + 0.5);
          }
        }
      }
    }

    if (chunkPx >= 8) {
      ctx.strokeStyle = 'rgba(212, 162, 60, 0.12)';
      ctx.lineWidth = 1;
      ctx.beginPath();
      for (let cx = minCx; cx <= maxCx + 1; cx++) {
        const { sx } = worldToScreen(cx * 16, 0, width, height);
        ctx.moveTo(Math.round(sx) + 0.5, 0);
        ctx.lineTo(Math.round(sx) + 0.5, height);
      }
      for (let cz = minCz; cz <= maxCz + 1; cz++) {
        const { sy } = worldToScreen(0, cz * 16, width, height);
        ctx.moveTo(0, Math.round(sy) + 0.5);
        ctx.lineTo(width, Math.round(sy) + 0.5);
      }
      ctx.stroke();
    }

    // Origin axes
    const origin = worldToScreen(0, 0, width, height);
    ctx.strokeStyle = 'rgba(212, 162, 60, 0.35)';
    ctx.lineWidth = 1.5;
    ctx.beginPath();
    ctx.moveTo(origin.sx, 0);
    ctx.lineTo(origin.sx, height);
    ctx.moveTo(0, origin.sy);
    ctx.lineTo(width, origin.sy);
    ctx.stroke();
  }

  function drawEvents(width, height, dpr) {
    for (const ev of events) {
      const evWorld = ev.worldName || ev.world;
      if (ev.locationVisible === false || (evWorld && evWorld !== worldName)) {
        continue;
      }
      const cat = String(ev.category || 'default').toLowerCase();
      if (eventFilter !== 'all' && cat !== eventFilter) {
        continue;
      }
      const { sx, sy } = worldToScreen(Number(ev.x || 0), Number(ev.z || 0), width, height);
      const color = EVENT_COLORS[cat] || EVENT_COLORS.default;
      const radiusBlocks = Number(ev.radius || 0);
      if (radiusBlocks > 0) {
        ctx.save();
        ctx.strokeStyle = color;
        ctx.fillStyle = `${color}33`;
        ctx.lineWidth = 1.5 * dpr;
        ctx.beginPath();
        ctx.arc(sx, sy, radiusBlocks * pixelsPerBlock, 0, Math.PI * 2);
        ctx.fill();
        ctx.stroke();
        ctx.restore();
      }
      ctx.save();
      ctx.fillStyle = color;
      ctx.strokeStyle = '#1b1917';
      ctx.lineWidth = 2 * dpr;
      ctx.beginPath();
      ctx.arc(sx, sy, 9 * dpr, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      ctx.fillStyle = '#f3efe8';
      ctx.font = `bold ${Math.round(10 * dpr)}px sans-serif`;
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.fillText(EVENT_LABELS[cat] || EVENT_LABELS.default, sx, sy + 0.5);
      ctx.restore();
    }
  }

  function drawJukeboxes(width, height, dpr) {
    for (const jb of jukeboxes) {
      const jbWorld = jb.worldName || jb.world;
      if (jbWorld && jbWorld !== worldName) {
        continue;
      }
      if (jb.x == null || jb.z == null) {
        continue;
      }
      const { sx, sy } = worldToScreen(Number(jb.x), Number(jb.z), width, height);
      const radius = Number(jb.maxRange ?? jb.radius ?? 32) * pixelsPerBlock;
      ctx.save();
      ctx.strokeStyle = 'rgba(212, 162, 60, 0.5)';
      ctx.setLineDash([4 * dpr, 4 * dpr]);
      ctx.lineWidth = 1.5 * dpr;
      ctx.beginPath();
      ctx.arc(sx, sy, Math.max(12 * dpr, radius), 0, Math.PI * 2);
      ctx.stroke();
      ctx.setLineDash([]);

      ctx.fillStyle = '#262320';
      ctx.strokeStyle = '#d4a23c';
      ctx.lineWidth = 2 * dpr;
      ctx.beginPath();
      ctx.arc(sx, sy, 8 * dpr, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      ctx.fillStyle = '#d4a23c';
      ctx.font = `bold ${Math.round(11 * dpr)}px sans-serif`;
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.fillText('♪', sx, sy + 0.5);
      ctx.restore();
    }
  }

  function drawActors(width, height, dpr) {
    hitActors.length = 0;
    for (const actor of actors) {
      if (actor.restrictedBadge || actor.mappedWorld === false) {
        continue;
      }
      if (actor.world && actor.world !== worldName) {
        continue;
      }
      if (actor.x == null || actor.z == null) {
        continue;
      }
      const { sx, sy } = worldToScreen(actor.x, actor.z, width, height);
      const approx = Boolean(actor.approximate || actor.flagBits?.approximate);
      const inParty = Boolean(actor.inParty || actor.flagBits?.inParty);
      const isSelf = Boolean(actor.self || actor.flagBits?.self);

      if (approx) {
        const r = Math.max(18 * dpr, 50 * pixelsPerBlock);
        ctx.save();
        const grad = ctx.createRadialGradient(sx, sy, r * 0.15, sx, sy, r);
        grad.addColorStop(0, 'rgba(212, 162, 60, 0.28)');
        grad.addColorStop(1, 'rgba(212, 162, 60, 0.03)');
        ctx.fillStyle = grad;
        ctx.strokeStyle = 'rgba(212, 162, 60, 0.55)';
        ctx.setLineDash([5 * dpr, 4 * dpr]);
        ctx.lineWidth = 1.5 * dpr;
        ctx.beginPath();
        ctx.arc(sx, sy, r, 0, Math.PI * 2);
        ctx.fill();
        ctx.stroke();
        ctx.setLineDash([]);
        ctx.fillStyle = '#f3efe8';
        ctx.font = `${Math.round(11 * dpr)}px sans-serif`;
        ctx.textAlign = 'center';
        ctx.fillText(`${actor.name || 'Player'} (約100m)`, sx, sy - r - 5 * dpr);
        ctx.restore();
        continue;
      }

      const fill = isSelf ? '#d4a23c' : inParty ? '#4cc348' : '#f3efe8';
      const yawRad = ((Number(actor.headYawDeg ?? actor.yawDeg ?? 0) + 180) * Math.PI) / 180;
      const size = 7 * dpr;
      ctx.save();
      ctx.translate(sx, sy);
      ctx.rotate(yawRad);
      ctx.fillStyle = fill;
      ctx.strokeStyle = '#1b1917';
      ctx.lineWidth = 2 * dpr;
      ctx.beginPath();
      ctx.moveTo(0, -size * 1.35);
      ctx.lineTo(size * 0.9, size);
      ctx.lineTo(0, size * 0.45);
      ctx.lineTo(-size * 0.9, size);
      ctx.closePath();
      ctx.fill();
      ctx.stroke();
      ctx.restore();

      ctx.save();
      ctx.fillStyle = '#f3efe8';
      ctx.strokeStyle = '#151311';
      ctx.lineWidth = 3 * dpr;
      ctx.font = `600 ${Math.round(11 * dpr)}px sans-serif`;
      ctx.textAlign = 'center';
      const label = actor.name || actor.uuid?.slice(0, 8) || 'Player';
      ctx.strokeText(label, sx, sy + 18 * dpr);
      ctx.fillText(label, sx, sy + 18 * dpr);
      ctx.restore();

      hitActors.push({ uuid: actor.uuid, sx, sy, radius: 14 * dpr });
    }
  }

  function renderFrame() {
    rafId = 0;
    if (!active) {
      return;
    }
    resize();
    const width = canvas.width;
    const height = canvas.height;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);

    ctx.fillStyle = worldName.includes('nether') ? '#201313' : worldName.includes('end') ? '#17151f' : '#141715';
    ctx.fillRect(0, 0, width, height);

    drawGrid(width, height);
    drawEvents(width, height, dpr);
    drawJukeboxes(width, height, dpr);
    drawActors(width, height, dpr);
    needsRedraw = false;
  }

  function scheduleDraw() {
    needsRedraw = true;
    if (active && !rafId) {
      rafId = window.requestAnimationFrame(renderFrame);
    }
  }

  function onPointerDown(ev) {
    if (!active) {
      return;
    }
    dragging = true;
    dragMoved = false;
    lastClientX = ev.clientX;
    lastClientY = ev.clientY;
    canvas.setPointerCapture?.(ev.pointerId);
  }

  function onPointerMove(ev) {
    if (!active) {
      return;
    }
    const rect = canvas.getBoundingClientRect();
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    if (dragging) {
      const dx = (ev.clientX - lastClientX) * dpr;
      const dy = (ev.clientY - lastClientY) * dpr;
      if (Math.abs(dx) > 2 || Math.abs(dy) > 2) {
        dragMoved = true;
      }
      lastClientX = ev.clientX;
      lastClientY = ev.clientY;
      centerX -= dx / pixelsPerBlock;
      centerZ -= dy / pixelsPerBlock;
      callbacks.onViewportMove?.(centerX, centerZ);
      scheduleDraw();
      return;
    }
    const sx = (ev.clientX - rect.left) * dpr;
    const sy = (ev.clientY - rect.top) * dpr;
    const { wx, wz } = screenToWorld(sx, sy, canvas.width, canvas.height);
    callbacks.onCursorMove?.(Math.round(wx), 64, Math.round(wz));
  }

  function onPointerUp(ev) {
    if (!active) {
      return;
    }
    if (dragging && !dragMoved) {
      const rect = canvas.getBoundingClientRect();
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      const sx = (ev.clientX - rect.left) * dpr;
      const sy = (ev.clientY - rect.top) * dpr;
      for (let i = hitActors.length - 1; i >= 0; i--) {
        const h = hitActors[i];
        if (Math.hypot(sx - h.sx, sy - h.sy) <= h.radius) {
          callbacks.onSelectActor?.(h.uuid);
          break;
        }
      }
    }
    dragging = false;
  }

  function onWheel(ev) {
    if (!active) {
      return;
    }
    ev.preventDefault();
    const factor = ev.deltaY < 0 ? 1.15 : 1 / 1.15;
    pixelsPerBlock = clamp(pixelsPerBlock * factor, 0.25, 24);
    scheduleDraw();
  }

  canvas.addEventListener('pointerdown', onPointerDown);
  canvas.addEventListener('pointermove', onPointerMove);
  canvas.addEventListener('pointerup', onPointerUp);
  canvas.addEventListener('pointercancel', onPointerUp);
  canvas.addEventListener('wheel', onWheel, { passive: false });

  return {
    setActive(flag) {
      active = Boolean(flag);
      canvas.hidden = !active;
      if (active) {
        scheduleDraw();
      } else if (rafId) {
        window.cancelAnimationFrame(rafId);
        rafId = 0;
      }
    },
    setWorld(world) {
      if (world && world !== worldName) {
        worldName = world;
        chunkTopCache.clear();
        scheduleDraw();
      }
    },
    setCenter(x, z) {
      if (Number.isFinite(x) && Number.isFinite(z)) {
        centerX = x;
        centerZ = z;
        scheduleDraw();
      }
    },
    getCenter() {
      return { x: centerX, z: centerZ };
    },
    setEventFilter(filter) {
      eventFilter = filter || 'all';
      scheduleDraw();
    },
    updateState({ actors: nextActors, events: nextEvents, jukeboxes: nextJukeboxes }) {
      if (nextActors) actors = nextActors;
      if (nextEvents) events = nextEvents;
      if (nextJukeboxes) jukeboxes = nextJukeboxes;
      scheduleDraw();
    },
    ingestSectionForTile(decoded) {
      const key = `${decoded.chunkX},${decoded.chunkZ}`;
      let tile = chunkTopCache.get(key);
      if (!tile) {
        tile = {
          heights: new Int32Array(256).fill(-99999),
          colors: new Array(256).fill(null),
          colorRgbs: new Int32Array(256).fill(-1),
          avgCss: '#2c3528',
        };
        chunkTopCache.set(key, tile);
      }
      let changed = false;
      const baseY = decoded.sectionY * 16;
      for (const q of decoded.opaqueQuads) {
        if (q.direction !== 4) continue; // UP faces only
        const wy = baseY + q.plane;
        const r = (q.biomeColorRgb >> 16) & 0xff;
        const g = (q.biomeColorRgb >> 8) & 0xff;
        const b = q.biomeColorRgb & 0xff;
        const shade = Math.min(255, Math.max(96, 175 + ((wy - 64) >> 1)));
        const cr = Math.round((r * shade) / 255);
        const cg = Math.round((g * shade) / 255);
        const cb = Math.round((b * shade) / 255);
        const css = `rgb(${cr},${cg},${cb})`;
        const packed = (cr << 16) | (cg << 8) | cb;
        for (let dz = 0; dz < q.height; dz++) {
          for (let dx = 0; dx < q.width; dx++) {
            const lx = q.u + dx;
            const lz = q.v + dz;
            const idx = (lz << 4) | lx;
            if (wy >= tile.heights[idx]) {
              tile.heights[idx] = wy;
              tile.colors[idx] = css;
              tile.colorRgbs[idx] = packed;
              changed = true;
            }
          }
        }
      }
      if (changed) {
        let sumR = 0;
        let sumG = 0;
        let sumB = 0;
        let count = 0;
        for (let i = 0; i < 256; i++) {
          const rgb = tile.colorRgbs[i];
          if (rgb >= 0) {
            sumR += (rgb >> 16) & 0xff;
            sumG += (rgb >> 8) & 0xff;
            sumB += rgb & 0xff;
            count++;
          }
        }
        if (count > 0) {
          tile.avgCss = `rgb(${Math.round(sumR / count)},${Math.round(sumG / count)},${Math.round(sumB / count)})`;
        }
        scheduleDraw();
      }
    },
    pruneChunksOutside(centerCx, centerCz, maxRadius) {
      for (const key of chunkTopCache.keys()) {
        const [cxStr, czStr] = key.split(',');
        const cx = Number(cxStr);
        const cz = Number(czStr);
        if (Math.abs(cx - centerCx) > maxRadius || Math.abs(cz - centerCz) > maxRadius) {
          chunkTopCache.delete(key);
        }
      }
    },
    resize() {
      scheduleDraw();
    },
    dispose() {
      active = false;
      if (rafId) {
        window.cancelAnimationFrame(rafId);
        rafId = 0;
      }
      canvas.removeEventListener('pointerdown', onPointerDown);
      canvas.removeEventListener('pointermove', onPointerMove);
      canvas.removeEventListener('pointerup', onPointerUp);
      canvas.removeEventListener('pointercancel', onPointerUp);
      canvas.removeEventListener('wheel', onWheel);
      chunkTopCache.clear();
    },
  };
}
