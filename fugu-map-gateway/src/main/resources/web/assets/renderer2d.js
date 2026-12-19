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

// B-242h W1 + Patrol-3 P1: place player-name labels with a hard guarantee
// that returned label rects never overlap each other. Pure layout helper so
// it can be unit-tested in Node; the caller supplies text widths (canvas
// measureText in the browser, a stub in tests).
// Algorithm:
//  1. Sanitize inputs (null/non-finite entries or reserved rects are
//     skipped; actors anchored far off-canvas get no label instead of a
//     rect clamped onto the canvas edge).
//  2. Greedily place each label at the first staggered candidate rect
//     (vertical slots, then horizontal shifts) that overlaps neither an
//     already-placed label nor a reserved rect, clamped inside the canvas.
//  3. Labels with no free candidate collapse into one cluster label
//     ("<first> ほかN名"). The cluster takes the candidate conflicting with
//     the fewest placed labels (preferring candidates that also avoid the
//     reserved rects); conflicting placed labels are evicted and merged
//     into the cluster's memberKeys. So the cluster rect overlaps no
//     remaining label by construction, on any canvas size / actor count.
export function resolveActorLabelLayout(entries, canvasWidth, canvasHeight, dpr, measureTextWidth, reservedRects = []) {
  const scale = Number.isFinite(dpr) && dpr > 0 ? dpr : 1;
  const fontPx = 11 * scale;
  const labelH = 13 * scale;
  const pad = 2 * scale;
  const rawWidth = Number(canvasWidth);
  const rawHeight = Number(canvasHeight);
  const width = Number.isFinite(rawWidth) && rawWidth > 0 ? rawWidth : 1;
  const height = Number.isFinite(rawHeight) && rawHeight > 0 ? rawHeight : 1;
  // A label wider than the canvas keeps its rect inside the canvas; the
  // (clipped) text itself is drawn centered on drawX regardless.
  const maxRectWidth = Math.max(1, width - 2 * pad);

  function sanitizeRect(r) {
    if (!r || typeof r !== 'object') {
      return null;
    }
    const x = Number(r.x);
    const y = Number(r.y);
    const w = Number(r.width);
    const h = Number(r.height);
    if (!Number.isFinite(x) || !Number.isFinite(y) || !Number.isFinite(w) || !Number.isFinite(h) || w <= 0 || h <= 0) {
      return null;
    }
    return { x, y, width: w, height: h };
  }

  const reserved = (Array.isArray(reservedRects) ? reservedRects : []).map(sanitizeRect).filter(Boolean);
  const placedLabels = [];
  const unresolved = [];

  function rectsOverlap(a, b) {
    return (
      a.x < b.x + b.width + pad &&
      a.x + a.width + pad > b.x &&
      a.y < b.y + b.height + pad &&
      a.y + a.height + pad > b.y
    );
  }

  function overlapsAny(rect, list) {
    return list.some((p) => rectsOverlap(rect, p));
  }

  function measureWidth(text) {
    let w = NaN;
    if (typeof measureTextWidth === 'function') {
      try {
        w = Number(measureTextWidth(text));
      } catch (_err) {
        w = NaN;
      }
    }
    if (!Number.isFinite(w) || w <= 0) {
      w = text.length * fontPx * 0.6;
    }
    return Math.min(w, maxRectWidth);
  }

  function clampedRect(labelWidth, centerX, baselineY) {
    const x = clamp(centerX - labelWidth / 2, pad, Math.max(pad, width - labelWidth - pad));
    const y = clamp(baselineY - fontPx, pad, Math.max(pad, height - labelH - pad));
    return { x, y, width: labelWidth, height: labelH, drawX: x + labelWidth / 2, drawY: y + fontPx };
  }

  function candidateRects(labelWidth, sx, sy) {
    const baselines = [];
    for (let i = 0; i < 10; i++) {
      baselines.push(sy + (18 + i * 18) * scale);
      baselines.push(sy - (13 + i * 18) * scale);
    }
    const shifts = [0];
    for (const mag of [10, 20, 30, 45, 60]) {
      shifts.push(-mag * scale, mag * scale);
    }
    const rects = [];
    for (const dx of shifts) {
      for (const baselineY of baselines) {
        rects.push(clampedRect(labelWidth, sx + dx, baselineY));
      }
    }
    return rects;
  }

  function findPlacement(labelWidth, sx, sy) {
    for (const rect of candidateRects(labelWidth, sx, sy)) {
      if (!overlapsAny(rect, reserved) && !overlapsAny(rect, placedLabels)) {
        return rect;
      }
    }
    return null;
  }

  function keyOf(entry, index) {
    return entry.key !== undefined && entry.key !== null ? entry.key : `${entry.label}#${index}`;
  }

  const offCanvasMargin = 24 * scale;
  (Array.isArray(entries) ? entries : []).forEach((entry, index) => {
    if (!entry || typeof entry !== 'object') {
      return;
    }
    const label = entry.label === null || entry.label === undefined ? '' : String(entry.label);
    const sx = Number(entry.sx);
    const sy = Number(entry.sy);
    if (!label || !Number.isFinite(sx) || !Number.isFinite(sy)) {
      return;
    }
    // Actors anchored well outside the viewport get no label (their arrow /
    // hit area is drawn by the caller); clamping them onto the edge would
    // pile several names along the border.
    if (sx < -offCanvasMargin || sx > width + offCanvasMargin || sy < -offCanvasMargin || sy > height + offCanvasMargin) {
      return;
    }
    const labelWidth = measureWidth(label);
    const placement = findPlacement(labelWidth, sx, sy);
    if (placement) {
      const key = keyOf(entry, index);
      placedLabels.push({
        key,
        label,
        sx,
        sy,
        ...placement,
        cluster: false,
        memberKeys: [key],
      });
    } else {
      unresolved.push({ key: keyOf(entry, index), label, sx, sy, labelWidth });
    }
  });

  if (unresolved.length > 0) {
    const first = unresolved[0];
    // Size the cluster rect for the largest possible member count
    // (unresolved + every placed label that eviction might merge in), so
    // the final ほかN名 text never needs a wider rect than searched for.
    const maxMembers = unresolved.length + placedLabels.length;
    const provisionalLabel = maxMembers > 1 ? `${first.label} ほか${maxMembers - 1}名` : first.label;
    const clusterWidth = measureWidth(provisionalLabel);
    const candidates = candidateRects(clusterWidth, first.sx, first.sy);
    let chosen = null;
    let chosenConflicts = null;
    for (const avoidReserved of [true, false]) {
      for (const rect of candidates) {
        if (avoidReserved && overlapsAny(rect, reserved)) {
          continue;
        }
        const conflicts = placedLabels.filter((placed) => rectsOverlap(rect, placed));
        if (!chosen || conflicts.length < chosenConflicts.length) {
          chosen = rect;
          chosenConflicts = conflicts;
          if (conflicts.length === 0) {
            break;
          }
        }
      }
      if (chosen) {
        break;
      }
    }
    // Candidates are always generated, so `chosen` exists; evicting its
    // conflicts guarantees the cluster overlaps no remaining label.
    const evictedKeys = chosenConflicts.flatMap((placed) => placed.memberKeys);
    for (const evicted of chosenConflicts) {
      placedLabels.splice(placedLabels.indexOf(evicted), 1);
    }
    const memberKeys = [...unresolved.map((u) => u.key), ...evictedKeys];
    const clusterLabel = memberKeys.length > 1 ? `${first.label} ほか${memberKeys.length - 1}名` : first.label;
    placedLabels.push({
      key: first.key,
      label: clusterLabel,
      sx: first.sx,
      sy: first.sy,
      ...chosen,
      cluster: memberKeys.length > 1,
      memberKeys,
    });
  }

  return placedLabels;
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
    const labelFont = `600 ${Math.round(11 * dpr)}px sans-serif`;
    const visible = [];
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
      visible.push({
        actor,
        sx,
        sy,
        approx: Boolean(actor.approximate || actor.flagBits?.approximate),
        inParty: Boolean(actor.inParty || actor.flagBits?.inParty),
        isSelf: Boolean(actor.self || actor.flagBits?.self),
        label: actor.name || actor.uuid?.slice(0, 8) || 'Player',
      });
    }

    // Approximate-position halos first; reserve their label rects so precise
    // name labels below never paint over them.
    const reservedRects = [];
    for (const entry of visible) {
      if (!entry.approx) {
        continue;
      }
      const { actor, sx, sy } = entry;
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
      const haloLabel = `${actor.name || entry.label || 'Player'} (約100m)`;
      const haloBaselineY = sy - r - 5 * dpr;
      ctx.fillText(haloLabel, sx, haloBaselineY);
      const haloW = ctx.measureText(haloLabel).width;
      reservedRects.push({
        x: sx - haloW / 2,
        y: haloBaselineY - 11 * dpr,
        width: haloW,
        height: 13 * dpr,
      });
      ctx.restore();
    }

    const precise = [];
    for (const entry of visible) {
      if (entry.approx) {
        continue;
      }
      precise.push(entry);
      const { actor, sx, sy } = entry;
      const fill = entry.isSelf ? '#d4a23c' : entry.inParty ? '#4cc348' : '#f3efe8';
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

      hitActors.push({ uuid: actor.uuid, sx, sy, radius: 14 * dpr });
    }

    if (precise.length === 0) {
      return;
    }

    // B-242h W1: stagger/clamp name labels so close players stay readable
    // (e.g. fugubot1/fugubot2 no longer merge into one smudge) and labels
    // never clip at the canvas edge. Hit areas above are unchanged.
    ctx.save();
    const placedLabels = resolveActorLabelLayout(
      precise.map((entry, i) => ({
        key: entry.actor.uuid || `${entry.label}#${i}`,
        label: entry.label,
        sx: entry.sx,
        sy: entry.sy,
      })),
      width,
      height,
      dpr,
      (text) => {
        ctx.font = labelFont;
        return ctx.measureText(text).width;
      },
      reservedRects
    );
    ctx.font = labelFont;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'alphabetic';
    for (const placed of placedLabels) {
      const labelCenterY = placed.drawY - 11 * dpr * 0.5;
      if (Math.hypot(placed.drawX - placed.sx, labelCenterY - placed.sy) > 26 * dpr) {
        ctx.save();
        ctx.strokeStyle = 'rgba(243, 239, 232, 0.55)';
        ctx.lineWidth = 1 * dpr;
        ctx.beginPath();
        ctx.moveTo(placed.sx, placed.sy);
        ctx.lineTo(placed.drawX, placed.drawY - 2 * dpr);
        ctx.stroke();
        ctx.restore();
      }
      ctx.fillStyle = '#f3efe8';
      ctx.strokeStyle = '#151311';
      ctx.lineWidth = 3 * dpr;
      ctx.strokeText(placed.label, placed.drawX, placed.drawY);
      ctx.fillText(placed.label, placed.drawX, placed.drawY);
    }
    ctx.restore();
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

    // B-242h W2: empty/unloaded ground uses the calm dark-stone tone
    // (#1F1E1C family) instead of a near-black hole.
    ctx.fillStyle = worldName.includes('nether') ? '#251B19' : worldName.includes('end') ? '#1E1C26' : '#1F1E1C';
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
