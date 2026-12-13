export const MAGIC_FM3D = 0x464d3344;
export const MAGIC_FMA2 = 0x464d4132;
export const FM3D_VERSION_1 = 1;
export const FMA2_VERSION_1 = 1;

export const MAX_FM3D_BYTES = 131072;
export const MAX_FM3D_DECOMPRESSED_BYTES = 1048576;
export const FM3D_HEADER_BYTES = 21;

export const MAX_FMA2_BYTES = 131072;
export const FMA2_HEADER_BYTES = 25;
export const FMA2_ACTOR_BYTES = 38;

export const FACING_NORTH = 0;
export const FACING_SOUTH = 1;
export const FACING_EAST = 2;
export const FACING_WEST = 3;
export const FACING_UP = 4;
export const FACING_DOWN = 5;

export const FACING_NAMES = Object.freeze(['NORTH', 'SOUTH', 'EAST', 'WEST', 'UP', 'DOWN']);

export const FMA2_FLAGS = Object.freeze({
  SNEAKING: 0x0001,
  DASHING: 0x0002,
  SWIMMING: 0x0004,
  FALL_FLYING: 0x0008,
  RIDING: 0x0010,
  SLIM_SKIN: 0x0020,
  ON_GROUND: 0x0040,
  SPRINTING: 0x0080,
  APPROXIMATE: 0x0100,
  IN_PARTY: 0x0200,
  SELF: 0x0400,
});

const QUAD_RECORD_BYTES = 17;
const OVERLAY_RECORD_BYTES = 40;
const TEMPLATE_RECORD_BYTES = 37;

const FACING_DELTAS = Object.freeze([
  [0, 0, -1],
  [0, 0, 1],
  [1, 0, 0],
  [-1, 0, 0],
  [0, 1, 0],
  [0, -1, 0],
]);

// GreedySectionMesher.java:758-810 exact SO(3) rotation table.
// Index: facingId (NORTH=0..DOWN=5) -> array indexed by worldDirId (NORTH=0..DOWN=5)
// Output: canonical strip index (UP=0, DOWN=1, NORTH=2, SOUTH=3, WEST=4, EAST=5).
const STRIP_ROTATION_TABLE = Object.freeze([
  Object.freeze([3, 2, 4, 5, 0, 1]), // facing=NORTH (0)
  Object.freeze([2, 3, 5, 4, 0, 1]), // facing=SOUTH (1)
  Object.freeze([5, 4, 3, 2, 0, 1]), // facing=EAST  (2)
  Object.freeze([4, 5, 2, 3, 0, 1]), // facing=WEST  (3)
  Object.freeze([0, 1, 5, 4, 3, 2]), // facing=UP    (4)
  Object.freeze([1, 0, 5, 4, 2, 3]), // facing=DOWN  (5)
]);

const PRIMITIVE_SHAPES = Object.freeze([
  'NONE',
  'SLAB_BOTTOM',
  'SLAB_TOP',
  'STAIR',
  'FENCE',
  'GLASS_PANE',
]);

const RENDER_CATEGORIES = Object.freeze([
  'AIR',
  'FULL_OPAQUE',
  'PRIMITIVE_SHAPE',
  'CROSS_QUAD',
  'TRANSLUCENT',
]);

const RENDER_LAYERS = Object.freeze(['SOLID', 'CUTOUT', 'TRANSLUCENT']);

function toUint8Array(input, label) {
  if (input instanceof Uint8Array) {
    return input;
  }
  if (input instanceof ArrayBuffer) {
    return new Uint8Array(input);
  }
  if (ArrayBuffer.isView(input)) {
    return new Uint8Array(input.buffer, input.byteOffset, input.byteLength);
  }
  throw new TypeError(`${label} must be Uint8Array or ArrayBuffer`);
}

function formatUuid(bytes, offset) {
  let hex = '';
  for (let i = 0; i < 16; i++) {
    hex += bytes[offset + i].toString(16).padStart(2, '0');
  }
  return (
    hex.slice(0, 8) +
    '-' +
    hex.slice(8, 12) +
    '-' +
    hex.slice(12, 16) +
    '-' +
    hex.slice(16, 20) +
    '-' +
    hex.slice(20, 32)
  );
}

function bytesToHex64(bytes, offset) {
  let out = '';
  for (let i = 0; i < 32; i++) {
    out += bytes[offset + i].toString(16).padStart(2, '0');
  }
  return out;
}

async function inflateZlibBounded(compressed, maxDecompressedBytes) {
  if (typeof DecompressionStream !== 'function') {
    throw new Error('DecompressionStream is not supported in this runtime');
  }
  const ds = new DecompressionStream('deflate');
  const writer = ds.writable.getWriter();
  const writePromise = writer
    .write(compressed)
    .then(() => writer.close())
    .catch(() => {});

  const reader = ds.readable.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) {
        break;
      }
      if (value && value.byteLength > 0) {
        total += value.byteLength;
        if (total > maxDecompressedBytes) {
          await reader.cancel(new RangeError('FM3D decompressed payload exceeds 1 MiB cap'));
          throw new RangeError(
            `FM3D decompressed payload exceeds Zip Bomb cap ${maxDecompressedBytes}`
          );
        }
        chunks.push(value);
      }
    }
  } finally {
    await writePromise;
  }
  const out = new Uint8Array(total);
  let pos = 0;
  for (const chunk of chunks) {
    out.set(chunk, pos);
    pos += chunk.byteLength;
  }
  return out;
}

class ByteReader {
  constructor(bytes) {
    this.bytes = bytes;
    this.view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    this.offset = 0;
  }

  remaining() {
    return this.bytes.byteLength - this.offset;
  }

  require(needed, what) {
    if (this.remaining() < needed) {
      throw new RangeError(`truncated FM3D payload while reading ${what}`);
    }
  }

  u8() {
    this.require(1, 'u8');
    const v = this.bytes[this.offset];
    this.offset += 1;
    return v;
  }

  u16() {
    this.require(2, 'u16');
    const v = this.view.getUint16(this.offset, false);
    this.offset += 2;
    return v;
  }

  i32() {
    this.require(4, 'i32');
    const v = this.view.getInt32(this.offset, false);
    this.offset += 4;
    return v;
  }

  rgb() {
    this.require(3, 'rgb');
    const r = this.bytes[this.offset];
    const g = this.bytes[this.offset + 1];
    const b = this.bytes[this.offset + 2];
    this.offset += 3;
    return (r << 16) | (g << 8) | b;
  }

  readCount(minRecordBytes, name) {
    const count = this.i32();
    if (count < 0) {
      throw new RangeError(`${name} count must be >= 0: ${count}`);
    }
    const maxPossible = Math.floor(this.remaining() / Math.max(1, minRecordBytes));
    if (count > maxPossible) {
      throw new RangeError(`${name} count exceeds payload size: ${count}`);
    }
    return count;
  }
}

function requireRange(value, min, max, label) {
  if (!Number.isInteger(value) || value < min || value > max) {
    throw new RangeError(`${label} out of range ${min}..${max}: ${value}`);
  }
}

function readQuads(reader) {
  const count = reader.readCount(QUAD_RECORD_BYTES, 'quad');
  const out = new Array(count);
  for (let i = 0; i < count; i++) {
    reader.require(QUAD_RECORD_BYTES, 'quad record');
    const direction = reader.u8();
    requireRange(direction, 0, 5, 'direction');
    const plane = reader.u8();
    requireRange(plane, 0, 16, 'plane');
    const u = reader.u8();
    requireRange(u, 0, 15, 'u');
    const v = reader.u8();
    requireRange(v, 0, 15, 'v');
    const width = reader.u8();
    const height = reader.u8();
    if (width < 1 || height < 1 || u + width > 16 || v + height > 16) {
      throw new RangeError('quad width/height out of 16x16 slice');
    }
    const textureLayerId = reader.i32();
    if (textureLayerId < 0) {
      throw new RangeError(`textureLayerId must be >= 0: ${textureLayerId}`);
    }
    const biomeColorRgb = reader.rgb();
    const ao0 = reader.u8();
    const ao1 = reader.u8();
    const ao2 = reader.u8();
    const ao3 = reader.u8();
    requireRange(ao0, 0, 3, 'ao0');
    requireRange(ao1, 0, 3, 'ao1');
    requireRange(ao2, 0, 3, 'ao2');
    requireRange(ao3, 0, 3, 'ao3');
    out[i] = {
      direction,
      plane,
      u,
      v,
      width,
      height,
      textureLayerId,
      biomeColorRgb,
      ao0,
      ao1,
      ao2,
      ao3,
    };
  }
  return out;
}

function readOverlays(reader) {
  const count = reader.readCount(OVERLAY_RECORD_BYTES, 'overlay');
  const out = new Array(count);
  for (let i = 0; i < count; i++) {
    reader.require(OVERLAY_RECORD_BYTES, 'overlay record');
    const x = reader.u8();
    const y = reader.u8();
    const z = reader.u8();
    requireRange(x, 0, 15, 'overlay x');
    requireRange(y, 0, 15, 'overlay y');
    requireRange(z, 0, 15, 'overlay z');
    const facing = reader.u8();
    requireRange(facing, 0, 5, 'overlay facing');
    const stateByte = reader.u8();
    requireRange(stateByte, 0, 7, 'overlay stateByte');
    const textureSha256 = bytesToHex64(reader.bytes, reader.offset);
    reader.offset += 32;
    const resolution = reader.u8();
    if (resolution !== 16 && resolution !== 32 && resolution !== 64) {
      throw new RangeError(`overlay resolution must be 16/32/64: ${resolution}`);
    }
    const renderLayer = reader.u8();
    requireRange(renderLayer, 0, RENDER_LAYERS.length - 1, 'overlay renderLayer');
    const lightLevel = reader.u8();
    requireRange(lightLevel, 0, 15, 'overlay lightLevel');
    out[i] = {
      x,
      y,
      z,
      facing,
      stateByte,
      textureSha256,
      resolution,
      renderLayer,
      renderLayerName: RENDER_LAYERS[renderLayer],
      lightLevel,
    };
  }
  return out;
}

function readTemplates(reader) {
  const count = reader.readCount(TEMPLATE_RECORD_BYTES, 'template');
  const out = new Array(count);
  for (let i = 0; i < count; i++) {
    reader.require(TEMPLATE_RECORD_BYTES, 'template record');
    const shape = reader.u8();
    requireRange(shape, 0, PRIMITIVE_SHAPES.length - 1, 'template shape');
    const category = reader.u8();
    requireRange(category, 0, RENDER_CATEGORIES.length - 1, 'template category');
    const textureLayerId = reader.i32();
    if (textureLayerId < 0) {
      throw new RangeError(`template textureLayerId must be >= 0: ${textureLayerId}`);
    }
    const biomeColorRgb = reader.rgb();
    const ao0 = reader.u8();
    const ao1 = reader.u8();
    const ao2 = reader.u8();
    const ao3 = reader.u8();
    requireRange(ao0, 0, 3, 'ao0');
    requireRange(ao1, 0, 3, 'ao1');
    requireRange(ao2, 0, 3, 'ao2');
    requireRange(ao3, 0, 3, 'ao3');
    const vertices = new Float32Array(12);
    for (let j = 0; j < 12; j++) {
      const q = reader.u16();
      if (q > 256) {
        throw new RangeError(`template vertex out of range: ${q / 16}`);
      }
      vertices[j] = q / 16.0;
    }
    out[i] = {
      shape,
      shapeName: PRIMITIVE_SHAPES[shape],
      category,
      categoryName: RENDER_CATEGORIES[category],
      textureLayerId,
      biomeColorRgb,
      ao0,
      ao1,
      ao2,
      ao3,
      vertices,
    };
  }
  return out;
}

export async function decodeFm3d(input) {
  const bytes = toUint8Array(input, 'FM3D frame');
  if (bytes.byteLength > MAX_FM3D_BYTES) {
    throw new RangeError(`FM3D frame too large: ${bytes.byteLength} > ${MAX_FM3D_BYTES}`);
  }
  if (bytes.byteLength < FM3D_HEADER_BYTES + 2) {
    throw new RangeError(`FM3D frame too short: ${bytes.byteLength}`);
  }
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const magic = view.getUint32(0, false);
  if (magic !== MAGIC_FM3D) {
    throw new RangeError(`invalid FM3D magic: 0x${magic.toString(16)}`);
  }
  const version = bytes[4];
  if (version !== FM3D_VERSION_1) {
    throw new RangeError(`unsupported FM3D version: ${version}`);
  }
  const chunkX = view.getInt32(5, false);
  const sectionY = view.getInt32(9, false);
  const chunkZ = view.getInt32(13, false);
  const sectionRev = view.getInt32(17, false);
  if (sectionRev < 0) {
    throw new RangeError(`invalid sectionRev: ${sectionRev}`);
  }
  const raw = await inflateZlibBounded(bytes.subarray(FM3D_HEADER_BYTES), MAX_FM3D_DECOMPRESSED_BYTES);
  const reader = new ByteReader(raw);
  const opaqueQuads = readQuads(reader);
  const translucentQuads = readQuads(reader);
  const customBlockOverlays = readOverlays(reader);
  const primitiveQuads = readTemplates(reader);
  const crossQuads = readTemplates(reader);
  if (reader.remaining() > 0) {
    throw new RangeError(`trailing bytes in decompressed FM3D payload: ${reader.remaining()}`);
  }
  return {
    chunkX,
    sectionY,
    chunkZ,
    sectionRev,
    opaqueQuads,
    translucentQuads,
    customBlockOverlays,
    primitiveQuads,
    crossQuads,
  };
}

export function javaStringHash32(str) {
  const s = String(str ?? '');
  let h = 0;
  for (let i = 0; i < s.length; i++) {
    h = (Math.imul(31, h) + s.charCodeAt(i)) | 0;
  }
  return h;
}

export function dequantizeAngle(quantized) {
  requireRange(quantized, 0, 255, 'quantized angle');
  return (quantized * 360.0) / 256.0;
}

export function decodeFma2Flags(flags) {
  return {
    sneaking: (flags & FMA2_FLAGS.SNEAKING) !== 0,
    dashing: (flags & FMA2_FLAGS.DASHING) !== 0,
    swimming: (flags & FMA2_FLAGS.SWIMMING) !== 0,
    fallFlying: (flags & FMA2_FLAGS.FALL_FLYING) !== 0,
    riding: (flags & FMA2_FLAGS.RIDING) !== 0,
    slimSkin: (flags & FMA2_FLAGS.SLIM_SKIN) !== 0,
    onGround: (flags & FMA2_FLAGS.ON_GROUND) !== 0,
    sprinting: (flags & FMA2_FLAGS.SPRINTING) !== 0,
    approximate: (flags & FMA2_FLAGS.APPROXIMATE) !== 0,
    inParty: (flags & FMA2_FLAGS.IN_PARTY) !== 0,
    self: (flags & FMA2_FLAGS.SELF) !== 0,
  };
}

export function decodeFma2(input) {
  const bytes = toUint8Array(input, 'FMA2 frame');
  if (bytes.byteLength > MAX_FMA2_BYTES) {
    throw new RangeError(`FMA2 frame exceeds limit ${MAX_FMA2_BYTES}: ${bytes.byteLength}`);
  }
  if (bytes.byteLength < FMA2_HEADER_BYTES) {
    throw new RangeError(`FMA2 frame truncated: ${bytes.byteLength}`);
  }
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const magic = view.getUint32(0, false);
  if (magic !== MAGIC_FMA2) {
    throw new RangeError(`wrong FMA2 magic: 0x${magic.toString(16)}`);
  }
  const version = bytes[4];
  if (version !== FMA2_VERSION_1) {
    throw new RangeError(`unsupported FMA2 version: ${version}`);
  }
  const frameTimeMsBig = view.getBigInt64(5, false);
  if (frameTimeMsBig < 0n) {
    throw new RangeError(`FMA2 frameTimeMs must be >= 0: ${frameTimeMsBig}`);
  }
  const worldHash = view.getBigInt64(13, false);
  const actorCount = view.getInt32(21, false);
  if (actorCount < 0) {
    throw new RangeError(`FMA2 actorCount negative: ${actorCount}`);
  }
  const remaining = bytes.byteLength - FMA2_HEADER_BYTES;
  if (actorCount * FMA2_ACTOR_BYTES !== remaining) {
    throw new RangeError(
      `FMA2 actorCount ${actorCount} inconsistent with remaining bytes ${remaining}`
    );
  }
  const actors = new Array(actorCount);
  let off = FMA2_HEADER_BYTES;
  for (let i = 0; i < actorCount; i++) {
    const uuid = formatUuid(bytes, off);
    const x = view.getFloat32(off + 16, false);
    const y = view.getFloat32(off + 20, false);
    const z = view.getFloat32(off + 24, false);
    if (!Number.isFinite(x) || !Number.isFinite(y) || !Number.isFinite(z)) {
      throw new RangeError('FMA2 actor coordinate must be finite');
    }
    const yawQuantized = bytes[off + 28];
    const pitchQuantized = bytes[off + 29];
    const headYawQuantized = bytes[off + 30];
    const flags = view.getUint16(off + 31, false);
    const motionShortId = view.getUint16(off + 33, false);
    const motionProgress = bytes[off + 35];
    const heldItemShortId = view.getUint16(off + 36, false);
    actors[i] = {
      uuid,
      x,
      y,
      z,
      yawQuantized,
      pitchQuantized,
      headYawQuantized,
      yawDeg: dequantizeAngle(yawQuantized),
      pitchDeg: dequantizeAngle(pitchQuantized),
      headYawDeg: dequantizeAngle(headYawQuantized),
      flags,
      flagBits: decodeFma2Flags(flags),
      motionShortId,
      motionProgress,
      motionProgressNorm: motionProgress / 255.0,
      heldItemShortId,
    };
    off += FMA2_ACTOR_BYTES;
  }
  return {
    frameTimeMs: Number(frameTimeMsBig),
    worldHash,
    actors,
  };
}

export function stripIndexForWorldDirection(facingId, worldDirId) {
  requireRange(facingId, 0, 5, 'facingId');
  requireRange(worldDirId, 0, 5, 'worldDirId');
  return STRIP_ROTATION_TABLE[facingId][worldDirId];
}

export function axisOf(direction) {
  requireRange(direction, 0, 5, 'direction');
  if (direction === FACING_EAST || direction === FACING_WEST) {
    return 0;
  }
  if (direction === FACING_UP || direction === FACING_DOWN) {
    return 1;
  }
  return 2;
}

export function isPositiveDirection(direction) {
  requireRange(direction, 0, 5, 'direction');
  return direction === FACING_EAST || direction === FACING_UP || direction === FACING_SOUTH;
}

export function uAxisOf(direction) {
  requireRange(direction, 0, 5, 'direction');
  if (direction === FACING_EAST || direction === FACING_WEST) {
    return 2;
  }
  return 0;
}

export function vAxisOf(direction) {
  requireRange(direction, 0, 5, 'direction');
  if (direction === FACING_UP || direction === FACING_DOWN) {
    return 2;
  }
  return 1;
}

export function quadToWorldVertices(quad, chunkX, sectionY, chunkZ) {
  const dir = quad.direction;
  const axis = axisOf(dir);
  const uAxis = uAxisOf(dir);
  const vAxis = vAxisOf(dir);
  const ox = chunkX * 16;
  const oy = sectionY * 16;
  const oz = chunkZ * 16;

  const rawUs = [quad.u, quad.u + quad.width, quad.u + quad.width, quad.u];
  const rawVs = [quad.v, quad.v, quad.v + quad.height, quad.v + quad.height];
  const rawUvU = [0, quad.width, quad.width, 0];
  const rawUvV = [0, 0, quad.height, quad.height];
  const rawAo = [quad.ao0, quad.ao1, quad.ao2, quad.ao3];

  // GreedySectionMesher.Quad.vertices() corner order gives outward CCW for SOUTH/WEST/DOWN;
  // NORTH/EAST/UP reverse winding [0, 3, 2, 1] so all 6 faces have outward CCW front-faces.
  const reverseWinding = dir === FACING_NORTH || dir === FACING_EAST || dir === FACING_UP;
  const cornerOrder = reverseWinding ? [0, 3, 2, 1] : [0, 1, 2, 3];

  const positions = new Float32Array(12);
  const uvs = new Float32Array(8);
  const aos = new Uint8Array(4);
  const cell = [0, 0, 0];

  for (let i = 0; i < 4; i++) {
    const c = cornerOrder[i];
    cell[axis] = quad.plane;
    cell[uAxis] = rawUs[c];
    cell[vAxis] = rawVs[c];
    positions[i * 3] = ox + cell[0];
    positions[i * 3 + 1] = oy + cell[1];
    positions[i * 3 + 2] = oz + cell[2];
    uvs[i * 2] = rawUvU[c];
    uvs[i * 2 + 1] = rawUvV[c];
    aos[i] = rawAo[c];
  }

  return {
    positions,
    uvs,
    aos,
    indices: [0, 1, 2, 0, 2, 3],
    normal: FACING_DELTAS[dir],
  };
}
