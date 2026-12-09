#!/usr/bin/env node
/**
 * Deterministic pure-Node PNG generator for B-181 Combat VFX V4 texture atlases.
 * Zero external npm dependencies (uses only built-in node:zlib, node:fs, node:path, node:crypto).
 *
 * Generates 4 byte-identical PNGs into both:
 *   - fugu-companion-fabric/src/client/resources/assets/fugu-companion/textures/vfx/
 *   - distribution/combat-studio/public/textures/vfx/
 *
 * All non-transparent pixels stay strictly within bright neutral RGB [220..255]
 * with rich alpha shaping so both Minecraft vertex tinting and Three.js tinting
 * produce vivid, luminous colors with blazing white cores.
 */

import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import zlib from "node:zlib";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REPO_ROOT = path.resolve(__dirname, "..", "..");

const FABRIC_VFX_DIR = path.join(
  REPO_ROOT,
  "fugu-companion-fabric",
  "src",
  "client",
  "resources",
  "assets",
  "fugu-companion",
  "textures",
  "vfx"
);
const STUDIO_VFX_DIR = path.join(__dirname, "public", "textures", "vfx");

// ---------------------------------------------------------------------------
// Deterministic pure-Node PNG Encoder (RGBA 8-bit, filter 0, zlib level 9)
// ---------------------------------------------------------------------------

const PNG_SIG = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);

const CRC32_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n += 1) {
    let c = n;
    for (let k = 0; k < 8; k += 1) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i += 1) {
    c = CRC32_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

function makeChunk(type, data) {
  const typeBuf = Buffer.from(type, "ascii");
  const lenBuf = Buffer.alloc(4);
  lenBuf.writeUInt32BE(data.length, 0);
  const crcInput = Buffer.concat([typeBuf, data]);
  const crcBuf = Buffer.alloc(4);
  crcBuf.writeUInt32BE(crc32(crcInput), 0);
  return Buffer.concat([lenBuf, typeBuf, data, crcBuf]);
}

function encodePngRgba(width, height, rgba) {
  if (rgba.length !== width * height * 4) {
    throw new Error(`Invalid RGBA buffer length: expected ${width * height * 4}, got ${rgba.length}`);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // color type: RGBA
  ihdr[10] = 0; // compression
  ihdr[11] = 0; // filter
  ihdr[12] = 0; // interlace

  const rowBytes = width * 4;
  const raw = Buffer.alloc((rowBytes + 1) * height);
  for (let y = 0; y < height; y += 1) {
    const dst = y * (rowBytes + 1);
    raw[dst] = 0; // filter type 0 (None)
    const src = y * rowBytes;
    raw.set(rgba.subarray(src, src + rowBytes), dst + 1);
  }
  const compressed = zlib.deflateSync(raw, { level: 9 });
  return Buffer.concat([
    PNG_SIG,
    makeChunk("IHDR", ihdr),
    makeChunk("IDAT", compressed),
    makeChunk("IEND", Buffer.alloc(0)),
  ]);
}

// ---------------------------------------------------------------------------
// Pixel Surface Helpers & Math Utilities
// ---------------------------------------------------------------------------

function clamp(v, lo, hi) {
  return v < lo ? lo : v > hi ? hi : v;
}

function clampByte(v) {
  const n = Math.round(v);
  return n < 0 ? 0 : n > 255 ? 255 : n;
}

function clampLum(v) {
  const n = Math.round(v);
  return n < 220 ? 220 : n > 255 ? 255 : n;
}

function smoothstep(edge0, edge1, x) {
  const t = clamp((x - edge0) / (edge1 - edge0), 0, 1);
  return t * t * (3 - 2 * t);
}

function lerp(a, b, t) {
  return a + (b - a) * t;
}

function hash2i(x, y, seed = 0) {
  let h = (Math.imul(x, 374761393) + Math.imul(y, 668265263) + Math.imul(seed, 1442695041)) | 0;
  h = Math.imul(h ^ (h >>> 13), 1274126177) | 0;
  h = (h ^ (h >>> 16)) >>> 0;
  return h / 4294967296;
}

function periodicNoise1D(u, period, seed) {
  const scaled = (((u % 1) + 1) % 1) * period;
  const i0 = Math.floor(scaled) % period;
  const i1 = (i0 + 1) % period;
  const f = scaled - Math.floor(scaled);
  const t = f * f * (3 - 2 * f);
  return lerp(hash2i(i0, 0, seed), hash2i(i1, 0, seed), t);
}

function periodicNoise2D(u, v, periodX, periodY, seed) {
  const sx = (((u % 1) + 1) % 1) * periodX;
  const sy = v * periodY;
  const x0 = Math.floor(sx) % periodX;
  const x1 = (x0 + 1) % periodX;
  const y0 = Math.floor(sy);
  const y1 = y0 + 1;
  const fx = sx - Math.floor(sx);
  const fy = sy - Math.floor(sy);
  const tx = fx * fx * (3 - 2 * fx);
  const ty = fy * fy * (3 - 2 * fy);
  const a = lerp(hash2i(x0, y0, seed), hash2i(x1, y0, seed), tx);
  const b = lerp(hash2i(x0, y1, seed), hash2i(x1, y1, seed), tx);
  return lerp(a, b, ty);
}

// Row- and column-balanced 4x4 ordered dither matrix (every row & col sums to 30)
const BAYER_4X4 = [
  [0, 12, 3, 15],
  [8, 4, 11, 7],
  [2, 14, 1, 13],
  [10, 6, 9, 5],
];

function createSurface(width, height) {
  const data = new Uint8Array(width * height * 4);

  function set(x, y, lum, alpha) {
    if (x < 0 || x >= width || y < 0 || y >= height) return;
    const a = clampByte(alpha);
    const idx = (y * width + x) * 4;
    if (a === 0) {
      data[idx] = 0;
      data[idx + 1] = 0;
      data[idx + 2] = 0;
      data[idx + 3] = 0;
      return;
    }
    const l = clampLum(lum);
    data[idx] = l;
    data[idx + 1] = l;
    data[idx + 2] = l;
    data[idx + 3] = a;
  }

  function blendMax(x, y, lum, alpha) {
    if (x < 0 || x >= width || y < 0 || y >= height) return;
    const a = clampByte(alpha);
    if (a === 0) return;
    const l = clampLum(lum);
    const idx = (y * width + x) * 4;
    const oldA = data[idx + 3];
    if (oldA === 0) {
      data[idx] = l;
      data[idx + 1] = l;
      data[idx + 2] = l;
      data[idx + 3] = a;
      return;
    }
    const newA = Math.max(oldA, a);
    const newL = a >= oldA ? Math.max(data[idx], l) : Math.max(data[idx], Math.round(lerp(data[idx], l, a / 255)));
    const cl = clampLum(newL);
    data[idx] = cl;
    data[idx + 1] = cl;
    data[idx + 2] = cl;
    data[idx + 3] = newA;
  }

  function drawSegment(x0, y0, x1, y1, halfWidth, lum, alpha, wrapX = 0) {
    const dx = x1 - x0;
    const dy = y1 - y0;
    const len = Math.hypot(dx, dy);
    if (len < 1e-6) return;
    const pad = Math.ceil(halfWidth + 2);
    const minY = Math.max(0, Math.floor(Math.min(y0, y1) - pad));
    const maxY = Math.min(height - 1, Math.ceil(Math.max(y0, y1) + pad));
    const minX = Math.floor(Math.min(x0, x1) - pad);
    const maxX = Math.ceil(Math.max(x0, x1) + pad);
    const lenSq = dx * dx + dy * dy;
    for (let y = minY; y <= maxY; y += 1) {
      for (let gx = minX; gx <= maxX; gx += 1) {
        const px = gx + 0.5;
        const py = y + 0.5;
        const t = clamp(((px - x0) * dx + (py - y0) * dy) / lenSq, 0, 1);
        const cx = x0 + dx * t;
        const cy = y0 + dy * t;
        const d = Math.hypot(px - cx, py - cy);
        if (d <= halfWidth + 1.1) {
          const falloff = 1 - smoothstep(Math.max(0, halfWidth - 0.35), halfWidth + 0.95, d);
          const pa = alpha * falloff;
          if (pa >= 1) {
            const pl = lerp(Math.max(220, lum - 16), lum, falloff);
            const drawX = wrapX > 0 ? ((gx % wrapX) + wrapX) % wrapX : gx;
            if (drawX >= 0 && drawX < width) {
              blendMax(drawX, y, pl, pa);
            }
          }
        }
      }
    }
  }

  return { width, height, data, set, blendMax, drawSegment };
}

// ---------------------------------------------------------------------------
// 1. particle_atlas.png (64x64 = 4x4 grid of 16x16 pixel-art sprites)
// ---------------------------------------------------------------------------

const SPRITE_PALETTE = {
  ".": [0, 0],
  ",": [222, 52],
  ":": [226, 98],
  "-": [230, 142],
  "+": [234, 194],
  o: [224, 236],
  O: [240, 248],
  "#": [248, 255],
  "@": [255, 255],
};

const PARTICLE_SPRITES_16X16 = {
  // Tile 0 (col=0, row=0) SPARK: razor-sharp elongated diamond/needle spark with blazing bright core
  0: [
    ".......::.......",
    ".......O#.......",
    ".......##.......",
    "......:##:......",
    "......O@@O......",
    ".....:O@@O:.....",
    "....:O@@@@O:....",
    "..:-#@@@@@@#-:..",
    "..:-#@@@@@@#-:..",
    "....:O@@@@O:....",
    ".....:O@@O:.....",
    "......O@@O......",
    "......:##:......",
    ".......##.......",
    ".......O#.......",
    ".......::.......",
  ],
  // Tile 1 (col=1, row=0) CROSS: crisp 4-point anime star/cross flash with diagonal twinkle pixels
  1: [
    ".......::.......",
    ".......##.......",
    ".......##.......",
    "...:..:##:..:...",
    "....+.O@@O.+....",
    ".....#@@@@#.....",
    "....#@@@@@@#....",
    ".:#@@@@@@@@@@#:.",
    ".:#@@@@@@@@@@#:.",
    "....#@@@@@@#....",
    ".....#@@@@#.....",
    "....+.O@@O.+....",
    "...:..:##:..:...",
    ".......##.......",
    ".......##.......",
    ".......::.......",
  ],
  // Tile 2 (col=2, row=0) SLASH: curved crescent blade glint arc
  2: [
    "................",
    "..........,:+O..",
    ".......,:+O##@:.",
    ".....:+O##@@@@#.",
    "....+O#@@@@###O.",
    "...O#@@@#O++:-..",
    "..O#@@@O+-:,....",
    ".:#@@@O+:.......",
    ".#@@@#-:........",
    ".#@@@+:.........",
    ".O@@#:..........",
    ".+#@O...........",
    "..O@+...........",
    "..+#-...........",
    "...+:...........",
    "................",
  ],
  // Tile 3 (col=3, row=0) RING: hollow crisp concentric energy ring with 4 cardinal highlights
  3: [
    "................",
    "......:@@:......",
    "....:+@@@@+:....",
    "...+O#O::O#O+...",
    "..+O#:....:#O+..",
    ".+#O:......:O#+.",
    ".:@#:......:#@:.",
    ".@@@:......:@@@.",
    ".@@@:......:@@@.",
    ".:@#:......:#@:.",
    ".+#O:......:O#+.",
    "..+O#:....:#O+..",
    "...+O#O::O#O+...",
    "....:+@@@@+:....",
    "......:@@:......",
    "................",
  ],
  // Tile 4 (col=0, row=1) ARROW: crisp pointed arrow/bolt head + thin shaft + angled fletching pointing UP (+Y), 1px transparent border
  4: [
    "................",
    ".......@@.......",
    "......@@@@......",
    ".....#@@@@#.....",
    "....O#@@@@#O....",
    "...O#@#@@#@#O...",
    "...+#..@@..#+...",
    ".......@@.......",
    ".......@@.......",
    ".......@@.......",
    "......#@@#......",
    ".....#@@@@#.....",
    "....O#@..@#O....",
    "...+#O....O#+...",
    "....:......:....",
    "................",
  ],
  // Tile 5 (col=1, row=1) CHAIN: sharp electric zigzag spark link (zero goggle/loop artifact), 1px transparent border
  5: [
    "................",
    ".........##.....",
    "........#@@O....",
    ".......#@@#.....",
    "......#@@#......",
    ".....#@@@@@O....",
    "....O#@@@@@@#...",
    ".......O#@@#....",
    "......#@@#O.....",
    "...#@@@@@@#O....",
    "....O@@@@@#.....",
    "......#@@#......",
    ".....#@@#.......",
    "....O@@#........",
    ".....##.........",
    "................",
  ],
  // Tile 6 (col=2, row=1) PETAL: sleek slender asymmetric diagonal cherry-blossom petal with subtle tip notch, 1px transparent border
  6: [
    "................",
    "..........:+O...",
    ".........+O#@.+.",
    "........O#@@##O.",
    ".......O#@@@@#O.",
    "......+#@@@@#O:.",
    ".....:+@@@@@#O..",
    ".....O#@@@@#O:..",
    "....+#@@@@#O:...",
    "....O#@@@#O:....",
    "...+#@@@#O:.....",
    "...O#@@#O:......",
    "..:+@@#O:.......",
    "..+O@O+:........",
    "..:+:...........",
    "................",
  ],
  // Tile 7 (col=3, row=1) SKULL: unmistakable 16x16 glowing spectral skull (cranium, 2 hollow eye sockets, nose, cheekbones, 3-tooth jaw)
  7: [
    "................",
    "....:+####+:....",
    "...O#@@@@@@#O...",
    "..O#@@@@@@@@#O..",
    "..#@@@@@@@@@@#..",
    "..#@@@@@@@@@@#..",
    "..#@...@@...@#..",
    "..#@...@@...@#..",
    "..O#O.O@@O.O#O..",
    "...O##O..O##O...",
    "....#@@OO@@#....",
    "....O#@@@@#O....",
    "....O#.@@.#O....",
    "....+#.##.#+....",
    ".....:.::.:.....",
    "................",
  ],
  // Tile 8 (col=0, row=2) RUNE: sharp geometric 4-stroke mystic rune diamond (NO outer square box), 1px transparent border
  8: [
    "................",
    ".......@@.......",
    "......#@@#......",
    ".....#O..O#.....",
    "....#O.@@.O#....",
    "...#O..@@..O#...",
    "..#O..#@@#..O#..",
    ".#@..#@@@@#..@#.",
    ".#@..#@@@@#..@#.",
    "..#O..#@@#..O#..",
    "...#O..@@..O#...",
    "....#O.@@.O#....",
    ".....#O..O#.....",
    "......#@@#......",
    ".......@@.......",
    "................",
  ],
  // Tile 9 (col=1, row=2) SHARD: sharp diagonal crystal/rock splinter polygon (NO outer square frame), 1px transparent border
  9: [
    "................",
    ".........@#.....",
    "........@@@#....",
    ".......@@@@#O...",
    "......@@@@##O...",
    ".....@@@@@##Oo..",
    ".....@@@@###Oo..",
    "....@@@@###OOo..",
    "....@@@###OOo...",
    "....@@###OOo....",
    ".....@@##OO.....",
    ".....@##OO......",
    "......##O.......",
    "......#O........",
    "......O.........",
    "................",
  ],
  // Tile 10 (col=2, row=2) SMOKE: soft dithered layered pixel smoke/dust puff, clean 1px transparent border
  10: [
    "................",
    "......,:--:,....",
    "....:-+O##O+:,..",
    "..:-+O######O-..",
    ".:+O##@@@@###O:.",
    ".:+O#@@@@@@@#O+.",
    ".:+O##@@@@@@##+.",
    ".:-+O###@@@##O+.",
    "..:+OO######OO:.",
    "..:-+OOOOOOOO+-.",
    ".,:--++++++++-:.",
    "..,:--+-+-+-:,..",
    "....,:--:-:,....",
    ".....,.:,.,.....",
    "................",
    "................",
  ],
  // Tile 12 (col=0, row=3) PILLAR_STREAK: tall slender vertical luminous energy lance streak
  12: [
    ".......::.......",
    "......:##:......",
    "......O@@O......",
    ".....:+@@+:.....",
    ".....:O@@O:.....",
    ".....:#@@#:.....",
    ".....O@@@@O.....",
    ".....O@@@@O.....",
    ".....O@@@@O.....",
    ".....O@@@@O.....",
    ".....:#@@#:.....",
    ".....:O@@O:.....",
    ".....:+@@+:.....",
    "......O@@O......",
    "......:##:......",
    ".......::.......",
  ],
  // Tile 13 (col=1, row=3) VORTEX_ARC: sweeping comma-shaped swirl crescent for vortexes
  13: [
    "................",
    ".....,:+OO+:....",
    "...:+O##@@@#O:..",
    "..+O#@@@@@@@#O:.",
    ".:O#@@@@#O##@@+.",
    ".+#@@@@O:.:+#@O.",
    ".O#@@@#:...:+##.",
    ".O#@@#:.....:O+.",
    ".+#@@O.......:-.",
    "..O@@#:.........",
    "..+#@@+.........",
    "...O#@@+:,......",
    "....+O#@@#O-:,..",
    ".....:+O###O+:..",
    ".......:-++-:...",
    "................",
  ],
  // Tile 14 (col=2, row=3) SHOCK_ARC: sharp expanding shockwave wedge arc
  14: [
    "................",
    "................",
    ".....:+##+:.....",
    "...:+O@@@@O+:...",
    "..+O#@@@@@@#O+..",
    ".:O#@@@##@@@#O:.",
    ".+#@@#O++O#@@#+.",
    ".O#@#O-::-O#@#O.",
    ":O#@O-:..:-O@#O:",
    ":+#O-,:..:,-O#+:",
    ".:+-,.:..:.,-+:.",
    "..:,..,..,..,:..",
    "......,..,......",
    "................",
    "................",
    "................",
  ],
};

function buildParticleAtlas() {
  const surf = createSurface(64, 64);

  for (const [indexStr, rows] of Object.entries(PARTICLE_SPRITES_16X16)) {
    const idx = Number(indexStr);
    const ox = (idx % 4) * 16;
    const oy = Math.floor(idx / 4) * 16;
    if (rows.length !== 16) {
      throw new Error(`Particle tile ${idx} must have 16 rows, got ${rows.length}`);
    }
    for (let y = 0; y < 16; y += 1) {
      const row = rows[y];
      if (row.length !== 16) {
        throw new Error(`Particle tile ${idx} row ${y} must have 16 cols, got ${row.length}`);
      }
      for (let x = 0; x < 16; x += 1) {
        const ch = row[x];
        const pair = SPRITE_PALETTE[ch];
        if (!pair) {
          throw new Error(`Unknown palette char '${ch}' in tile ${idx} (${x},${y})`);
        }
        surf.set(ox + x, oy + y, pair[0], pair[1]);
      }
    }
  }

  // Tile 11 (col=3, row=2) ORB: intense glowing energy core sphere with soft radial rim
  {
    const ox = 3 * 16;
    const oy = 2 * 16;
    for (let y = 0; y < 16; y += 1) {
      for (let x = 0; x < 16; x += 1) {
        const dx = x - 7.5;
        const dy = y - 7.5;
        const r = Math.hypot(dx, dy) / 7.2;
        if (r >= 0.98) continue;
        const specD = Math.hypot(dx + 1.6, dy + 1.6) / 4.2;
        const core = 1 - smoothstep(0.36, 0.56, r);
        const rim = Math.exp(-r * r * 3.1) * (1 - smoothstep(0.76, 0.98, r));
        const alpha = clamp(core * 255 + (1 - core) * rim * 235, 0, 255);
        const spec = Math.max(0, 1 - specD) * 18;
        const lum = clampLum(224 + 26 * Math.max(core, rim) + spec);
        surf.set(ox + x, oy + y, lum, alpha);
      }
    }
  }

  // Tile 15 (col=3, row=3) SOFT_GLOW: smooth circular Gaussian radial glow dot
  {
    const ox = 3 * 16;
    const oy = 3 * 16;
    const rCut = 0.96;
    const edgeBase = Math.exp(-rCut * rCut * 4.2);
    for (let y = 0; y < 16; y += 1) {
      for (let x = 0; x < 16; x += 1) {
        const r = Math.hypot(x - 7.5, y - 7.5) / 7.2;
        if (r >= rCut) continue;
        const gRaw = (Math.exp(-r * r * 4.2) - edgeBase) / (1 - edgeBase);
        const win = smoothstep(rCut, 0.72, r);
        const g = clamp(gRaw * win, 0, 1);
        const alpha = Math.round(255 * g);
        if (alpha > 0) {
          surf.set(ox + x, oy + y, 224 + 31 * g, alpha);
        }
      }
    }
  }

  return surf;
}

// ---------------------------------------------------------------------------
// 2. trail_atlas.png (128x128 = 4 horizontally seamless bands of 128x32)
// ---------------------------------------------------------------------------

function buildTrailAtlas() {
  const surf = createSurface(128, 128);
  const TAU = Math.PI * 2;

  // Band 0 (y=0..31): SLASH — razor-sharp leading edge + crisp speed streaks + pixel-art tapered dither
  for (let x = 0; x < 128; x += 1) {
    const u = x / 128;
    const waveEdge =
      0.65 * Math.sin(u * TAU * 3) +
      0.4 * Math.sin(u * TAU * 7 + 1.2) +
      0.25 * Math.cos(u * TAU * 11 + 0.4);
    const edgeGlow = 0.88 + 0.12 * Math.sin(u * TAU * 4 + 0.5);

    for (let ly = 1; ly <= 30; ly += 1) {
      const y = ly;
      // Leading edge razor core at ly = 1..5
      if (ly <= 4) {
        const coreA = ly === 1 ? 235 : 255;
        const lum = ly <= 3 ? 255 : 250;
        surf.set(x, y, lum, coreA * edgeGlow);
        continue;
      }

      // Distance from leading edge
      const d = (ly - 4) / 26;
      const streakFast =
        0.5 +
        0.5 *
          Math.sin(u * TAU * (ly % 3 === 0 ? 6 : ly % 2 === 0 ? 4 : 8) + ly * 1.7);
      const n1 = periodicNoise2D(u, ly * 0.22, 16, 16, 101);
      const n2 = periodicNoise2D(u, ly * 0.45, 32, 32, 102);
      const streak = smoothstep(0.28, 0.86, 0.55 * n1 + 0.45 * streakFast);

      // Tapered energy envelope modulated by periodic wave
      const maxDepth = 20.5 + waveEdge * 3.4 + streak * 5.8;
      const bodyRatio = clamp(1 - (ly - 4) / maxDepth, 0, 1);

      let alpha = 0;
      let lum = 236;

      if (ly <= 11) {
        // Dense high-velocity blade wake with crisp speed grooves
        const groove = 0.72 + 0.28 * streak;
        alpha = 250 * Math.pow(bodyRatio, 0.55) * groove;
        lum = 240 + 15 * streak * (1 - d);
      } else {
        // Crisp pixel-art Bayer dithered taper + long speed streaks
        const bayer = (BAYER_4X4[ly & 3][x & 3] + 0.5) / 16;
        const density = Math.pow(bodyRatio, 0.95) * (0.58 + 0.52 * streak);
        if (density > bayer * 0.88) {
          alpha = clamp(75 + 175 * density, 0, 235);
          lum = 228 + 24 * density;
        } else if (n2 > 0.78 && ly <= 28 && (ly % 2 === 0)) {
          // Crisp trailing speed-line needle glints
          const dash = periodicNoise1D(u + ly * 0.13, 32, 109 + ly);
          if (dash > 0.58) {
            alpha = clamp((1 - d) * 210, 45, 190);
            lum = 244;
          }
        }
      }

      // Smooth guard fade near ly=29..30
      if (ly >= 29) {
        alpha *= (31 - ly) / 3;
      }
      if (alpha >= 8) {
        surf.set(x, y, lum, alpha);
      }
    }
  }

  // Band 1 (y=32..63): FLAME — seamless wave-modulated licking flame tongues, turbulent fire ridges & ember speckles
  for (let x = 0; x < 128; x += 1) {
    const u = x / 128;
    const centerY =
      15.5 +
      2.2 * Math.sin(u * TAU * 2) +
      1.3 * Math.sin(u * TAU * 5 + 0.9) +
      0.7 * Math.cos(u * TAU * 9 + 0.3);
    // Licking flame tongue envelope on top and bottom edges
    const topTongue =
      6.2 +
      3.8 * Math.pow(0.5 + 0.5 * Math.sin(u * TAU * 4 + 0.6 * Math.sin(u * TAU * 2)), 1.5) +
      2.2 * periodicNoise1D(u, 16, 201);
    const botTongue =
      6.8 +
      4.2 * Math.pow(0.5 + 0.5 * Math.sin(u * TAU * 3 + 1.7 + 0.7 * Math.cos(u * TAU * 5)), 1.4) +
      2.4 * periodicNoise1D(u + 0.31, 16, 202);

    for (let ly = 1; ly <= 30; ly += 1) {
      const y = 32 + ly;
      // Quantize subtle flame turbulence to crisp 1px/2px pixel ridges
      const turb1 = periodicNoise2D(u, ly * 0.16, 16, 16, 211);
      const turb2 = periodicNoise2D(u + ly * 0.015, ly * 0.32, 32, 32, 212);
      const ridge = 1 - Math.abs(2 * (0.62 * turb1 + 0.38 * turb2) - 1); // sharp fire ridge

      const dy = ly - centerY;
      const halfSpan = dy < 0 ? topTongue : botTongue;
      const warpedD = Math.abs(dy) / Math.max(2.5, halfSpan) - (ridge - 0.5) * 0.38;

      const edgeGuard = smoothstep(0, 2.5, ly) * smoothstep(31, 28.5, ly);

      if (warpedD < 1.0) {
        const coreStrength = clamp(1 - warpedD, 0, 1);
        const quant = Math.floor(coreStrength * 6) / 6; // crisp pixel-art flame contour bands
        const shaped = lerp(coreStrength, quant, 0.45);
        const bayer = (BAYER_4X4[ly & 3][x & 3] + 0.5) / 16;
        if (shaped > 0.14 || shaped * 1.4 > bayer * 0.45) {
          const hotCore = smoothstep(0.45, 0.85, coreStrength + ridge * 0.22);
          const alpha = clamp((65 + 190 * Math.pow(shaped, 0.72) + 45 * hotCore) * edgeGuard, 0, 255);
          const lum = clampLum(224 + 20 * shaped + 16 * hotCore);
          if (alpha >= 10) {
            surf.set(x, y, lum, alpha);
          }
        }
      } else if (warpedD < 1.48 && ly >= 2 && ly <= 29) {
        // Trailing glowing ember speckles outside main tongues
        const ex = x >> 1;
        const ey = ly >> 1;
        const eHash = hash2i(ex, ey, 299);
        if (eHash > 0.935) {
          const sub = (x & 1) === 0 || eHash > 0.965;
          if (sub && (ly & 1) === 0) {
            const emberA = clamp((1.5 - warpedD) * 420 * edgeGuard, 130, 255);
            surf.set(x, y, 255, emberA);
          }
        }
      }
    }
  }

  // Band 2 (y=64..95): LIGHTNING — high-contrast jagged forked electric arc core + plasma branches & scanline sparks
  {
    const baseY = 64;
    const segCount = 16;
    const stepX = 128 / segCount; // 8px per jagged segment
    const boltY = [];
    const boltOffsets = [0, -6.5, 4.5, -5.0, 6.2, -3.2, 5.5, -7.0, 2.5, -5.5, 6.8, -4.2, 4.0, -6.0, 5.2, -2.5];
    for (let i = 0; i < segCount; i += 1) {
      boltY.push(baseY + 15.5 + boltOffsets[i]);
    }

    // Primary jagged bolt (periodic wrap: vertex 16 == vertex 0) with plasma halo + hot white core
    for (let i = 0; i < segCount; i += 1) {
      const x0 = i * stepX;
      const y0 = boltY[i];
      const x1 = (i + 1) * stepX;
      const y1 = boltY[(i + 1) % segCount];
      // Soft outer corona
      surf.drawSegment(x0, y0, x1, y1, 2.7, 232, 115, 128);
      // Crisp inner plasma jacket
      surf.drawSegment(x0, y0, x1, y1, 1.45, 246, 215, 128);
      // Razor-sharp hot core
      surf.drawSegment(x0, y0, x1, y1, 0.72, 255, 255, 128);
    }

    // Secondary faint counter-arc weaving across the primary bolt
    const secOffsets = [-2.5, 3.0, -4.0, 5.5, -4.5, 3.5, -6.0, 4.0, -3.0, 5.0, -5.5, 3.0, -4.5, 4.5, -3.5, 2.0];
    for (let i = 0; i < segCount; i += 1) {
      const x0 = i * stepX;
      const y0 = baseY + 15.5 + secOffsets[i];
      const x1 = (i + 1) * stepX;
      const y1 = baseY + 15.5 + secOffsets[(i + 1) % segCount];
      surf.drawSegment(x0, y0, x1, y1, 0.55, 240, 125, 128);
    }

    // Crackling forked plasma branches splitting off jagged knees
    const branches = [
      { idx: 1, dx1: 6, dy1: -4.5, dx2: 12, dy2: -2.5 },
      { idx: 4, dx1: 5, dy1: 4.5, dx2: 11, dy2: 3.0 },
      { idx: 7, dx1: 6, dy1: -4.0, dx2: 13, dy2: -5.0 },
      { idx: 10, dx1: 5, dy1: 4.2, dx2: 10, dy2: 5.2 },
      { idx: 13, dx1: 6, dy1: -4.5, dx2: 12, dy2: -3.2 },
      { idx: 14, dx1: 5, dy1: 4.5, dx2: 11, dy2: 5.5 },
    ];
    for (const br of branches) {
      const sx = br.idx * stepX;
      const sy = boltY[br.idx];
      const mx = sx + br.dx1;
      const my = clamp(sy + br.dy1, baseY + 3, baseY + 28);
      const ex = sx + br.dx2;
      const ey = clamp(sy + br.dy2, baseY + 3, baseY + 28);
      surf.drawSegment(sx, sy, mx, my, 1.0, 244, 175, 128);
      surf.drawSegment(sx, sy, mx, my, 0.5, 255, 245, 128);
      surf.drawSegment(mx, my, ex, ey, 0.55, 246, 185, 128);
    }

    // Crisp horizontal scanline discharge sparks
    for (let s = 0; s < 20; s += 1) {
      const sx = Math.floor(hash2i(s, 1, 331) * 128);
      const sy = baseY + 3 + Math.floor(hash2i(s, 2, 331) * 25);
      const slen = 2 + Math.floor(hash2i(s, 3, 331) * 5);
      for (let k = 0; k < slen; k += 1) {
        const px = (sx + k) % 128;
        const edgeFade = k === 0 || k === slen - 1 ? 0.65 : 1.0;
        surf.blendMax(px, sy, 252, 225 * edgeFade);
      }
    }

    // Strictly clear band guard rows y=64 and y=95
    for (let x = 0; x < 128; x += 1) {
      surf.set(x, baseY, 0, 0);
      surf.set(x, baseY + 31, 0, 0);
    }
  }

  // Band 3 (y=96..127): ARCANE_HOLY — luminous double-bordered ethereal weave + periodic glowing diamond rune nodes
  {
    const baseY = 96;
    for (let x = 0; x < 128; x += 1) {
      const u = x / 128;
      const phase = u * TAU * 4; // 4 repeating 32px motifs seamlessly across 128px
      const weaveA = 15.5 + 6.4 * Math.sin(phase);
      const weaveB = 15.5 - 6.4 * Math.sin(phase);
      const shimmer = 0.84 + 0.16 * Math.cos(u * TAU * 8);

      for (let ly = 1; ly <= 30; ly += 1) {
        const y = baseY + ly;
        let alpha = 0;
        let lum = 232;

        // Soft ethereal inner tapestry field between rails
        if (ly >= 4 && ly <= 27) {
          const centerDist = Math.abs(ly - 15.5) / 12.0;
          const mist = (1 - centerDist * centerDist) * (36 + 18 * shimmer);
          alpha = Math.max(alpha, mist);
          lum = 228;
        }

        // Outer luminous holy double rails at ly = 3 and ly = 28
        const dOuter = Math.min(Math.abs(ly - 3), Math.abs(ly - 28));
        if (dOuter <= 1.5) {
          const railA = dOuter === 0 ? 245 * shimmer : 105 * shimmer;
          if (railA > alpha) {
            alpha = railA;
            lum = dOuter === 0 ? 255 : 238;
          }
        }

        // Inner filigree rails at ly = 6 and ly = 25 with periodic sacred notches every 8px
        const dInner = Math.min(Math.abs(ly - 6), Math.abs(ly - 25));
        if (dInner === 0) {
          const notch = x % 8 === 0 || x % 8 === 1 ? 220 : 145;
          if (notch > alpha) {
            alpha = notch;
            lum = notch > 180 ? 250 : 238;
          }
        }

        // Intertwined ethereal sine weave strands
        const dWeave = Math.min(Math.abs(ly - weaveA), Math.abs(ly - weaveB));
        if (dWeave <= 2.1) {
          const wFall = 1 - smoothstep(0.45, 2.1, dWeave);
          const wA = 230 * wFall;
          if (wA > alpha) {
            alpha = wA;
            lum = lerp(236, 255, wFall);
          }
        }

        // Periodic glowing diamond rune nodes along the center (period 32px)
        const localX = x % 32;
        // Major ornate diamond seal centered at localX = 15.5, ly = 15.5
        const md = Math.abs(localX - 15.5) + Math.abs(ly - 15.5);
        if (md <= 6.2) {
          const isRing = Math.abs(md - 5.0) <= 0.95;
          const isCore = md <= 2.2;
          if (isCore) {
            alpha = 255;
            lum = 255;
          } else if (isRing) {
            alpha = Math.max(alpha, 245);
            lum = 252;
          } else if (md < 5.0) {
            alpha = Math.max(alpha, 95);
            lum = Math.max(lum, 236);
          }
        }

        // Secondary crisp diamond star node at weave crossings (localX = 0 / 32 -> wraps seamlessly!)
        const crossDx = Math.min(localX, 32 - localX);
        const cd = crossDx + Math.abs(ly - 15.5);
        if (cd <= 3.5) {
          const cFall = 1 - smoothstep(0.8, 3.5, cd);
          const cA = 250 * cFall;
          if (cA > alpha) {
            alpha = cA;
            lum = lerp(240, 255, cFall);
          }
        }

        if (alpha >= 8) {
          surf.set(x, y, lum, alpha);
        }
      }
    }
  }

  return surf;
}

// ---------------------------------------------------------------------------
// 3. decal_atlas.png (256x256 = 2x2 grid of 128x128 decals, rendered at 64x64 logical pixels doubled 2x)
// ---------------------------------------------------------------------------

function blitDoubled(dst, src64, tileCol, tileRow) {
  const ox = tileCol * 128;
  const oy = tileRow * 128;
  for (let y = 0; y < 64; y += 1) {
    for (let x = 0; x < 64; x += 1) {
      const si = (y * 64 + x) * 4;
      const r = src64.data[si];
      const a = src64.data[si + 3];
      for (let dy = 0; dy < 2; dy += 1) {
        for (let dx = 0; dx < 2; dx += 1) {
          dst.set(ox + x * 2 + dx, oy + y * 2 + dy, r, a);
        }
      }
    }
  }
}

function clearBorder1(s) {
  for (let i = 0; i < s.width; i += 1) {
    s.set(i, 0, 0, 0);
    s.set(i, s.height - 1, 0, 0);
  }
  for (let j = 0; j < s.height; j += 1) {
    s.set(0, j, 0, 0);
    s.set(s.width - 1, j, 0, 0);
  }
}

function drawDiamondDot(s, vx, vy, radius, lum, alpha) {
  const minX = Math.max(1, Math.floor(vx - radius - 1));
  const maxX = Math.min(s.width - 2, Math.ceil(vx + radius + 1));
  const minY = Math.max(1, Math.floor(vy - radius - 1));
  const maxY = Math.min(s.height - 2, Math.ceil(vy + radius + 1));
  for (let y = minY; y <= maxY; y += 1) {
    for (let x = minX; x <= maxX; x += 1) {
      const d = Math.abs(x + 0.5 - vx) + Math.abs(y + 0.5 - vy);
      if (d <= radius) {
        const f = 1 - smoothstep(radius * 0.35, radius, d);
        s.blendMax(x, y, lerp(Math.max(220, lum - 12), lum, f), alpha * Math.max(0.45, f));
      }
    }
  }
}

function buildDecalMagicCircle64() {
  const s = createSurface(64, 64);
  const cx = 32.0;
  const cy = 32.0;
  const TAU = Math.PI * 2;

  // Base rings, soft ground glow, and 16 outer rune ticks (pixel-center coordinates)
  for (let y = 1; y < 63; y += 1) {
    for (let x = 1; x < 63; x += 1) {
      const dx = x + 0.5 - cx;
      const dy = y + 0.5 - cy;
      const r = Math.hypot(dx, dy);
      if (r > 29.2) continue;
      const ang = (Math.atan2(dy, dx) + TAU) % TAU;

      // Soft ambient arcane floor glow inside circle
      if (r < 28.4) {
        const glow = 22 + 26 * Math.exp(-Math.pow((r - 24.0) / 5.2, 2)) + 36 * Math.exp(-Math.pow(r / 9.2, 2));
        s.blendMax(x, y, 226, glow);
      }

      // Outer double summoning rings (r = 26.8 and r = 21.0) + inner ring (r = 10.8)
      const dOut = Math.abs(r - 26.8);
      if (dOut <= 1.25) {
        const f = 1 - smoothstep(0.35, 1.25, dOut);
        s.blendMax(x, y, lerp(236, 255, f), 252 * f);
      }
      const dMid = Math.abs(r - 21.0);
      if (dMid <= 1.15) {
        const f = 1 - smoothstep(0.3, 1.15, dMid);
        s.blendMax(x, y, lerp(236, 255, f), 248 * f);
      }
      const dIn = Math.abs(r - 10.8);
      if (dIn <= 1.05) {
        const f = 1 - smoothstep(0.25, 1.05, dIn);
        s.blendMax(x, y, lerp(234, 252, f), 232 * f);
      }

      // 16 outer rune ticks & mini glyphs in track r = 21.8..26.0
      if (r >= 21.8 && r <= 26.0) {
        const sector = (ang / TAU) * 16;
        const frac = sector - Math.floor(sector);
        const idx = Math.floor(sector) % 16;
        const distFromCenter = Math.abs(frac - 0.5);
        if (distFromCenter < 0.14) {
          s.blendMax(x, y, 250, 235);
        } else if (distFromCenter < 0.30) {
          const band = (r - 22.0) / 3.8;
          const glyphHit =
            (idx % 3 === 0 && Math.abs(band - 0.5) < 0.19) ||
            (idx % 3 === 1 && (band < 0.26 || band > 0.74)) ||
            (idx % 3 === 2 && Math.abs(band - (frac > 0.5 ? 0.72 : 0.28)) < 0.2);
          if (glyphHit) {
            s.blendMax(x, y, 242, 200);
          }
        }
      }
    }
  }

  // 8-pointed octagram star (two overlapping squares rotated 0 deg and 45 deg, inscribed at r = 20.6)
  const octR = 20.6;
  for (const offsetDeg of [0, 45]) {
    const pts = [];
    for (let k = 0; k < 4; k += 1) {
      const a = ((offsetDeg + k * 90) * Math.PI) / 180;
      pts.push([cx + Math.cos(a) * octR, cy + Math.sin(a) * octR]);
    }
    for (let k = 0; k < 4; k += 1) {
      const p0 = pts[k];
      const p1 = pts[(k + 1) % 4];
      s.drawSegment(p0[0], p0[1], p1[0], p1[1], 1.15, 242, 165);
      s.drawSegment(p0[0], p0[1], p1[0], p1[1], 0.55, 255, 255);
    }
  }

  // 8 bright vertex nodes on outer ring (0, 45, ..., 315 deg) with outward cardinal spikes
  for (let k = 0; k < 8; k += 1) {
    const a = (k * Math.PI) / 4;
    const vx = cx + Math.cos(a) * 26.8;
    const vy = cy + Math.sin(a) * 26.8;
    const tipX = cx + Math.cos(a) * 28.6;
    const tipY = cy + Math.sin(a) * 28.6;
    s.drawSegment(vx, vy, tipX, tipY, 0.7, 255, 255);
    drawDiamondDot(s, vx, vy, 2.2, 255, 255);
  }

  // Radiant center glyph (4-point star + diagonal cross + blazing diamond core)
  for (let k = 0; k < 8; k += 1) {
    const a = (k * Math.PI) / 4;
    const armLen = k % 2 === 0 ? 9.2 : 6.2;
    s.drawSegment(cx, cy, cx + Math.cos(a) * armLen, cy + Math.sin(a) * armLen, k % 2 === 0 ? 0.72 : 0.48, 255, 255);
  }
  drawDiamondDot(s, cx, cy, 4.4, 255, 255);

  clearBorder1(s);
  return s;
}

function buildDecalCrackImpact64() {
  const s = createSurface(64, 64);
  const cx = 32.0;
  const cy = 32.0;
  const TAU = Math.PI * 2;

  // 10 bold, jagged, branching radial stone fracture lines radiating from a shattered polygonal crater ring
  const numCracks = 10;
  const crackAngles = [];
  const ringPts = [];
  for (let i = 0; i < numCracks; i += 1) {
    const jitter = (hash2i(i, 1, 501) - 0.5) * 0.22;
    const ang = (i / numCracks) * TAU + 0.14 + jitter;
    crackAngles.push(ang);
    const ringR = 6.8 + hash2i(i, 3, 504) * 3.0;
    ringPts.push([cx + Math.cos(ang) * ringR, cy + Math.sin(ang) * ringR, ringR]);
  }

  // Shattered 10-vertex polygonal crater rim (sharp angular plates, NO round splat-dot fill)
  for (let i = 0; i < numCracks; i += 1) {
    const p0 = ringPts[i];
    const p1 = ringPts[(i + 1) % numCracks];
    const midAng = crackAngles[i] + (((crackAngles[(i + 1) % numCracks] - crackAngles[i] + TAU) % TAU) * 0.5);
    const midR = (p0[2] + p1[2]) * 0.5 + (i % 2 === 0 ? 1.5 : -1.2);
    const mx = cx + Math.cos(midAng) * midR;
    const my = cy + Math.sin(midAng) * midR;
    s.drawSegment(p0[0], p0[1], mx, my, 1.55, 234, 130);
    s.drawSegment(p0[0], p0[1], mx, my, 0.92, 255, 255);
    s.drawSegment(mx, my, p1[0], p1[1], 1.55, 234, 130);
    s.drawSegment(mx, my, p1[0], p1[1], 0.92, 255, 255);
  }

  // Interior cross-fracture fault lines shattering the crater floor into angular stone slabs
  for (const [ia, ib] of [[0, 4], [2, 7], [5, 9]]) {
    const a = ringPts[ia];
    const b = ringPts[ib];
    const jx = cx + (hash2i(ia, ib, 511) - 0.5) * 3.2;
    const jy = cy + (hash2i(ib, ia, 512) - 0.5) * 3.2;
    s.drawSegment(a[0], a[1], jx, jy, 0.78, 252, 235);
    s.drawSegment(jx, jy, b[0], b[1], 0.72, 248, 220);
  }

  // 10 bold jagged radial fracture fissures + sharp branching side-cracks
  for (let i = 0; i < numCracks; i += 1) {
    const baseAng = crackAngles[i];
    const maxR = 26.2 + hash2i(i, 2, 501) * 3.0;
    const steps = 5;
    let px = ringPts[i][0];
    let py = ringPts[i][1];
    const startR = ringPts[i][2];
    let curAng = baseAng;

    for (let st = 1; st <= steps; st += 1) {
      const frac = st / steps;
      const rad = lerp(startR, maxR, frac);
      const zigSign = ((i + st) % 2 === 0 ? 1 : -1);
      const jag = zigSign * (0.12 + hash2i(i, st + 10, 502) * 0.14) * (1 - frac * 0.25);
      curAng = baseAng + jag;
      const nx = clamp(cx + Math.cos(curAng) * rad, 2.5, 61.5);
      const ny = clamp(cy + Math.sin(curAng) * rad, 2.5, 61.5);

      const widthCore = lerp(1.48, 0.52, frac);
      const widthGlow = lerp(2.15, 0.95, frac);
      const alphaCore = lerp(255, 205, frac);
      s.drawSegment(px, py, nx, ny, widthGlow, 230, alphaCore * 0.42);
      s.drawSegment(px, py, nx, ny, widthCore, 255, alphaCore);

      if (st === 2 || st === 3) {
        const side = (i + st) % 2 === 0 ? 1 : -1;
        const bAng = curAng + side * (0.52 + hash2i(i, st, 503) * 0.34);
        const bLen = lerp(9.8, 6.4, frac);
        const bmx = clamp(nx + Math.cos(bAng) * (bLen * 0.52), 2.5, 61.5);
        const bmy = clamp(ny + Math.sin(bAng) * (bLen * 0.52), 2.5, 61.5);
        const bAng2 = bAng - side * 0.28;
        const bex = clamp(bmx + Math.cos(bAng2) * (bLen * 0.58), 2.5, 61.5);
        const bey = clamp(bmy + Math.sin(bAng2) * (bLen * 0.58), 2.5, 61.5);

        s.drawSegment(nx, ny, bmx, bmy, 1.35, 232, 110);
        s.drawSegment(nx, ny, bmx, bmy, 0.85, 255, 240);
        s.drawSegment(bmx, bmy, bex, bey, 0.52, 246, 195);
      }

      px = nx;
      py = ny;
    }
  }

  // Jagged polygonal shatter bridges linking neighboring radial fissures into broken stone slabs
  for (let i = 0; i < numCracks; i += 2) {
    const a0 = crackAngles[i];
    const a1 = crackAngles[(i + 1) % numCracks];
    const midA = a0 + (((a1 - a0 + TAU) % TAU) * 0.5);
    const rr = 15.5 + hash2i(i, 7, 509) * 3.5;
    const p0x = cx + Math.cos(a0) * rr;
    const p0y = cy + Math.sin(a0) * rr;
    const pmx = cx + Math.cos(midA) * (rr + 2.0);
    const pmy = cy + Math.sin(midA) * (rr + 2.0);
    const p1x = cx + Math.cos(a1) * (rr - 1.2);
    const p1y = cy + Math.sin(a1) * (rr - 1.2);
    s.drawSegment(p0x, p0y, pmx, pmy, 0.72, 250, 225);
    s.drawSegment(pmx, pmy, p1x, p1y, 0.65, 246, 210);
  }

  clearBorder1(s);
  return s;
}

function buildDecalFrostStar64() {
  const s = createSurface(64, 64);
  const cx = 32.0;
  const cy = 32.0;

  // Subtle icy crystalline aura under core
  for (let y = 2; y < 62; y += 1) {
    for (let x = 2; x < 62; x += 1) {
      const r = Math.hypot(x + 0.5 - cx, y + 0.5 - cy);
      if (r <= 23.5) {
        const aura = 52 * Math.exp(-(r * r) / 140);
        if (aura >= 6) s.blendMax(x, y, 228, aura);
      }
    }
  }

  // 6 primary crystalline lance arms + geometric 60-deg snowflake barbs
  for (let k = 0; k < 6; k += 1) {
    const a = (k * Math.PI) / 3 - Math.PI / 2;
    const ux = Math.cos(a);
    const uy = Math.sin(a);

    const tipX = cx + ux * 28.0;
    const tipY = cy + uy * 28.0;
    s.drawSegment(cx, cy, tipX, tipY, 1.45, 238, 155);
    s.drawSegment(cx, cy, tipX, tipY, 0.75, 255, 255);

    for (const side of [-1, 1]) {
      const b1a = a + (side * Math.PI) / 3;
      const m0x = cx + ux * 13.0;
      const m0y = cy + uy * 13.0;
      const m1x = m0x + Math.cos(b1a) * 8.8;
      const m1y = m0y + Math.sin(b1a) * 8.8;
      s.drawSegment(m0x, m0y, m1x, m1y, 1.0, 236, 150);
      s.drawSegment(m0x, m0y, m1x, m1y, 0.55, 255, 250);

      const o0x = cx + ux * 20.0;
      const o0y = cy + uy * 20.0;
      const o1x = o0x + Math.cos(b1a) * 6.2;
      const o1y = o0y + Math.sin(b1a) * 6.2;
      s.drawSegment(o0x, o0y, o1x, o1y, 0.9, 236, 145);
      s.drawSegment(o0x, o0y, o1x, o1y, 0.5, 255, 245);

      const t0x = cx + ux * 24.4;
      const t0y = cy + uy * 24.4;
      const t1x = t0x + Math.cos(b1a) * 2.9;
      const t1y = t0y + Math.sin(b1a) * 2.9;
      s.drawSegment(t0x, t0y, t1x, t1y, 0.45, 252, 225);
    }

    // 6 bisecting secondary crystalline spurs at +30 deg
    const ba = a + Math.PI / 6;
    const s0x = cx + Math.cos(ba) * 9.2;
    const s0y = cy + Math.sin(ba) * 9.2;
    const s1x = cx + Math.cos(ba) * 17.6;
    const s1y = cy + Math.sin(ba) * 17.6;
    s.drawSegment(s0x, s0y, s1x, s1y, 0.55, 248, 225);

    // Symmetric crystal twinkle diamond at r = 22.4 in the open bay
    drawDiamondDot(s, cx + Math.cos(ba) * 22.4, cy + Math.sin(ba) * 22.4, 2.0, 255, 235);
  }

  // Double hexagonal crystalline inner core (outer hex r = 10.2, inner hex r = 5.2)
  for (const hexR of [10.2, 5.2]) {
    const pts = [];
    for (let k = 0; k < 6; k += 1) {
      const a = (k * Math.PI) / 3 - Math.PI / 2;
      pts.push([cx + Math.cos(a) * hexR, cy + Math.sin(a) * hexR]);
    }
    for (let k = 0; k < 6; k += 1) {
      const p0 = pts[k];
      const p1 = pts[(k + 1) % 6];
      s.drawSegment(p0[0], p0[1], p1[0], p1[1], 1.15, 238, 165);
      s.drawSegment(p0[0], p0[1], p1[0], p1[1], 0.58, 255, 255);
    }
  }

  // Blazing crystalline center core
  for (let y = 28; y <= 35; y += 1) {
    for (let x = 28; x <= 35; x += 1) {
      const r = Math.hypot(x + 0.5 - cx, y + 0.5 - cy);
      if (r <= 3.2) {
        const f = 1 - smoothstep(1.2, 3.2, r);
        s.blendMax(x, y, 255, 255 * Math.max(0.6, f));
      }
    }
  }

  clearBorder1(s);
  return s;
}

function buildDecalSanctumSeal64() {
  const s = createSurface(64, 64);
  const cx = 32.0;
  const cy = 32.0;
  const TAU = Math.PI * 2;

  // Ornate outer halo ring (r = 27.0) + inner bastion halo (r = 12.4) + soft sanctified glow
  for (let y = 1; y < 63; y += 1) {
    for (let x = 1; x < 63; x += 1) {
      const dx = x + 0.5 - cx;
      const dy = y + 0.5 - cy;
      const r = Math.hypot(dx, dy);
      if (r > 29.0) continue;

      if (r < 28.0) {
        const g = 24 + 42 * Math.exp(-(r * r) / 160) + 18 * Math.exp(-Math.pow((r - 21.0) / 3.5, 2));
        s.blendMax(x, y, 228, g);
      }

      const dHalo = Math.abs(r - 27.0);
      if (dHalo <= 1.25) {
        const f = 1 - smoothstep(0.3, 1.25, dHalo);
        s.blendMax(x, y, lerp(236, 255, f), 240 * f);
      }

      const dInner = Math.abs(r - 12.4);
      if (dInner <= 1.05) {
        const f = 1 - smoothstep(0.25, 1.05, dInner);
        s.blendMax(x, y, lerp(236, 252, f), 225 * f);
      }
    }
  }

  // Noble octagonal bastion shield double wall (vertices aligned at 0, 45, ..., 315 deg)
  for (const [octR, thick, alpha] of [
    [23.4, 0.88, 255],
    [19.8, 0.7, 238],
  ]) {
    const pts = [];
    for (let k = 0; k < 8; k += 1) {
      const a = (k * Math.PI) / 4;
      pts.push([cx + Math.cos(a) * octR, cy + Math.sin(a) * octR]);
    }
    for (let k = 0; k < 8; k += 1) {
      const p0 = pts[k];
      const p1 = pts[(k + 1) % 8];
      s.drawSegment(p0[0], p0[1], p1[0], p1[1], thick + 0.65, 236, alpha * 0.55);
      s.drawSegment(p0[0], p0[1], p1[0], p1[1], thick, 255, alpha);
    }
  }

  // Bastion crenellation pillars between outer and inner octagon walls (every 22.5 deg)
  for (let k = 0; k < 16; k += 1) {
    const a = (k * TAU) / 16;
    const p0x = cx + Math.cos(a) * 19.8;
    const p0y = cy + Math.sin(a) * 19.8;
    const p1x = cx + Math.cos(a) * 23.4;
    const p1y = cy + Math.sin(a) * 23.4;
    s.drawSegment(p0x, p0y, p1x, p1y, k % 2 === 0 ? 0.72 : 0.44, 250, k % 2 === 0 ? 245 : 190);
  }

  // Bold cardinal paladin cross beams (N/S/E/W) piercing out to r = 28.4 with flared bastion finials
  for (let k = 0; k < 4; k += 1) {
    const a = (k * Math.PI) / 2;
    const ux = Math.cos(a);
    const uy = Math.sin(a);
    const px = -uy;
    const py = ux;

    s.drawSegment(cx, cy, cx + ux * 28.4, cy + uy * 28.4, 1.85, 238, 175);
    s.drawSegment(cx, cy, cx + ux * 28.4, cy + uy * 28.4, 0.92, 255, 255);

    s.drawSegment(
      cx + ux * 24.2 - px * 3.5,
      cy + uy * 24.2 - py * 3.5,
      cx + ux * 24.2 + px * 3.5,
      cy + uy * 24.2 + py * 3.5,
      0.72,
      255,
      245
    );
  }

  // Diagonal bastion support beams (45, 135, 225, 315 deg)
  for (let k = 0; k < 4; k += 1) {
    const a = (k * Math.PI) / 2 + Math.PI / 4;
    s.drawSegment(
      cx + Math.cos(a) * 7.8,
      cy + Math.sin(a) * 7.8,
      cx + Math.cos(a) * 25.6,
      cy + Math.sin(a) * 25.6,
      0.62,
      248,
      225
    );
  }

  // Radiant inner diamond crest with blazing center paladin cross
  const dPts = [
    [cx, cy - 9.0],
    [cx + 9.0, cy],
    [cx, cy + 9.0],
    [cx - 9.0, cy],
  ];
  for (let k = 0; k < 4; k += 1) {
    const p0 = dPts[k];
    const p1 = dPts[(k + 1) % 4];
    s.drawSegment(p0[0], p0[1], p1[0], p1[1], 1.15, 240, 185);
    s.drawSegment(p0[0], p0[1], p1[0], p1[1], 0.62, 255, 255);
  }
  for (let y = 22; y <= 41; y += 1) {
    for (let x = 22; x <= 41; x += 1) {
      const dx = x + 0.5 - cx;
      const dy = y + 0.5 - cy;
      const d = Math.abs(dx) + Math.abs(dy);
      if (d <= 8.2) {
        const core = 1 - d / 8.2;
        const crossBoost = Math.abs(dx) <= 1.2 || Math.abs(dy) <= 1.2 ? 0.35 : 0;
        const alpha = clamp(130 + 125 * core + 120 * crossBoost, 0, 255);
        const lum = clampLum(234 + 21 * Math.min(1, core + crossBoost));
        s.blendMax(x, y, lum, alpha);
      }
    }
  }

  clearBorder1(s);
  return s;
}

function buildDecalAtlas() {
  const atlas = createSurface(256, 256);
  blitDoubled(atlas, buildDecalMagicCircle64(), 0, 0);
  blitDoubled(atlas, buildDecalCrackImpact64(), 1, 0);
  blitDoubled(atlas, buildDecalFrostStar64(), 0, 1);
  blitDoubled(atlas, buildDecalSanctumSeal64(), 1, 1);
  return atlas;
}

// ---------------------------------------------------------------------------
// 4. glow_halo.png (64x64 smooth radially symmetric soft HDR bloom halo)
// ---------------------------------------------------------------------------

function buildGlowHalo() {
  const surf = createSurface(64, 64);
  const cx = 31.5;
  const cy = 31.5;
  const rScale = 31.5;
  const rCut = 0.96;
  const edgeBase = Math.exp(-rCut * rCut * 4.5);

  for (let y = 0; y < 64; y += 1) {
    for (let x = 0; x < 64; x += 1) {
      const r = Math.hypot(x - cx, y - cy) / rScale;
      if (r >= rCut) continue;
      const gRaw = (Math.exp(-r * r * 4.5) - edgeBase) / (1 - edgeBase);
      const win = smoothstep(rCut, 0.78, r);
      const g = clamp(gRaw * win, 0, 1);
      const alpha = Math.round(255 * g);
      if (alpha > 0) {
        const lum = clampLum(224 + 31 * Math.pow(g, 0.55));
        surf.set(x, y, lum, alpha);
      }
    }
  }

  return surf;
}

// ---------------------------------------------------------------------------
// Validation & Writing
// ---------------------------------------------------------------------------

function validateSurface(name, surf, expectedW, expectedH) {
  if (surf.width !== expectedW || surf.height !== expectedH) {
    throw new Error(`${name}: expected ${expectedW}x${expectedH}, got ${surf.width}x${surf.height}`);
  }
  let nonZeroAlpha = 0;
  let minRgb = 255;
  let maxRgb = 0;
  const d = surf.data;
  for (let i = 0; i < d.length; i += 4) {
    const r = d[i];
    const g = d[i + 1];
    const b = d[i + 2];
    const a = d[i + 3];
    if (a === 0) {
      if (r !== 0 || g !== 0 || b !== 0) {
        throw new Error(`${name}: transparent pixel has non-zero RGB (${r},${g},${b})`);
      }
    } else {
      nonZeroAlpha += 1;
      if (r !== g || g !== b || r < 220 || r > 255) {
        throw new Error(`${name}: non-transparent pixel RGB (${r},${g},${b}) outside neutral [220..255]`);
      }
      if (r < minRgb) minRgb = r;
      if (r > maxRgb) maxRgb = r;
    }
  }
  if (nonZeroAlpha === 0) {
    throw new Error(`${name}: image has zero non-transparent pixels`);
  }

  // Extra guards for particle_atlas.png: clean 1px transparent border on tiles 4,5,6,8,9,10 & exact white center on tile 11 ORB
  if (name === "particle_atlas.png") {
    for (const tileIdx of [4, 5, 6, 8, 9, 10]) {
      const ox = (tileIdx % 4) * 16;
      const oy = Math.floor(tileIdx / 4) * 16;
      for (let k = 0; k < 16; k += 1) {
        for (const [bx, by] of [[ox + k, oy], [ox + k, oy + 15], [ox, oy + k], [ox + 15, oy + k]]) {
          const a = d[(by * surf.width + bx) * 4 + 3];
          if (a !== 0) {
            throw new Error(`particle_atlas.png: tile ${tileIdx} border pixel (${bx},${by}) has non-zero alpha ${a}`);
          }
        }
      }
    }
    for (let y = 39; y <= 40; y += 1) {
      for (let x = 55; x <= 56; x += 1) {
        const idx = (y * surf.width + x) * 4;
        if (d[idx] !== 255 || d[idx + 1] !== 255 || d[idx + 2] !== 255 || d[idx + 3] !== 255) {
          throw new Error(
            `particle_atlas.png: tile 11 ORB center (${x},${y}) must be [255,255,255,255], got [${d[idx]},${d[idx + 1]},${d[idx + 2]},${d[idx + 3]}]`
          );
        }
      }
    }
  }

  // Extra guard for glow_halo.png: r >= 0.96 must be strictly alpha === 0 and radially symmetric
  if (name === "glow_halo.png") {
    for (let y = 0; y < surf.height; y += 1) {
      for (let x = 0; x < surf.width; x += 1) {
        const r = Math.hypot(x - 31.5, y - 31.5) / 31.5;
        const a = d[(y * surf.width + x) * 4 + 3];
        if (r >= 0.96 && a !== 0) {
          throw new Error(`glow_halo.png: non-zero alpha (${a}) at r=${r.toFixed(3)} (${x},${y})`);
        }
        const mirrorA = d[(y * surf.width + (surf.width - 1 - x)) * 4 + 3];
        const flipA = d[((surf.height - 1 - y) * surf.width + x) * 4 + 3];
        if (a !== mirrorA || a !== flipA) {
          throw new Error(`glow_halo.png: asymmetry at (${x},${y})`);
        }
      }
    }
  }

  const coveragePct = ((nonZeroAlpha / (surf.width * surf.height)) * 100).toFixed(1);
  return { nonZeroAlpha, coveragePct, minRgb, maxRgb };
}

function main() {
  fs.mkdirSync(FABRIC_VFX_DIR, { recursive: true });
  fs.mkdirSync(STUDIO_VFX_DIR, { recursive: true });

  const specs = [
    { filename: "particle_atlas.png", width: 64, height: 64, build: buildParticleAtlas },
    { filename: "trail_atlas.png", width: 128, height: 128, build: buildTrailAtlas },
    { filename: "decal_atlas.png", width: 256, height: 256, build: buildDecalAtlas },
    { filename: "glow_halo.png", width: 64, height: 64, build: buildGlowHalo },
  ];

  const results = [];
  for (const spec of specs) {
    const surf = spec.build();
    const stats = validateSurface(spec.filename, surf, spec.width, spec.height);
    const pngBuf = encodePngRgba(surf.width, surf.height, surf.data);
    const sha256 = crypto.createHash("sha256").update(pngBuf).digest("hex");

    const fabricPath = path.join(FABRIC_VFX_DIR, spec.filename);
    const studioPath = path.join(STUDIO_VFX_DIR, spec.filename);
    fs.writeFileSync(fabricPath, pngBuf);
    fs.writeFileSync(studioPath, pngBuf);

    // Verify exact byte-for-byte identity on disk
    const fabricDisk = fs.readFileSync(fabricPath);
    const studioDisk = fs.readFileSync(studioPath);
    if (!fabricDisk.equals(studioDisk)) {
      throw new Error(`Disk copy mismatch for ${spec.filename}`);
    }

    results.push({
      filename: spec.filename,
      width: spec.width,
      height: spec.height,
      bytes: pngBuf.length,
      sha256,
      ...stats,
    });
  }

  for (const r of results) {
    console.log(
      `[vfx-atlas] ${r.filename.padEnd(20)} ${`${r.width}x${r.height}`.padEnd(8)} ${String(r.bytes).padStart(6)} bytes  cov=${r.coveragePct}%  rgb=${r.minRgb}..${r.maxRgb}  sha256=${r.sha256}`
    );
  }
}

main();
