import * as THREE from '../vendor/three.module.min.js';
import { OrbitControls } from '../vendor/OrbitControls.js';
import { quadToWorldVertices, stripIndexForWorldDirection } from './codecs.js';

const NEAR_SECTION_RADIUS = 12;
const FAR_LOD_RADIUS = 48;
const MAX_CUSTOM_BLOCK_TEXTURES = 256;
const OVERVIEW_SWITCH_HEIGHT = 260;
const AO_CURVE = Object.freeze([0.52, 0.7, 0.85, 1.0]);
// B-242h W2: MC UI v2 dark-stone tone for unloaded/empty areas (no pure black).
const MAP_EMPTY_BACKGROUND = 0x1f1e1c;
const DEG2RAD = Math.PI / 180;

const TERRAIN_VERT = `
in float aLayer;
in vec3 aColor;
in float aShade;
out vec2 vUv;
out float vLayer;
out vec3 vColor;
out float vWorldY;
out float vShade;
void main() {
  vec4 worldPos = modelMatrix * vec4(position, 1.0);
  vWorldY = worldPos.y;
  vUv = uv;
  vLayer = aLayer;
  vColor = aColor;
  vShade = aShade;
  gl_Position = projectionMatrix * viewMatrix * worldPos;
}
`;

const TERRAIN_FRAG = `
precision highp float;
precision highp sampler2DArray;
uniform sampler2DArray uTexArray;
uniform float uMaxY;
uniform float uAlphaCutout;
uniform float uOpacity;
in vec2 vUv;
in float vLayer;
in vec3 vColor;
in float vWorldY;
in float vShade;
out vec4 fragColor;
void main() {
  if (vWorldY > uMaxY) {
    discard;
  }
  vec4 texel = texture(uTexArray, vec3(vUv.x, -vUv.y, vLayer));
  if (texel.a < uAlphaCutout) {
    discard;
  }
  fragColor = vec4(texel.rgb * vColor * vShade, texel.a * uOpacity);
}
`;

const CUSTOM_BLOCK_VERT = `
in float aStripIdx;
in float aShade;
out vec2 vUv;
out float vStripIdx;
out float vShade;
out float vWorldY;
void main() {
  vec4 worldPos = modelMatrix * vec4(position, 1.0);
  vWorldY = worldPos.y;
  vUv = uv;
  vStripIdx = aStripIdx;
  vShade = aShade;
  gl_Position = projectionMatrix * viewMatrix * worldPos;
}
`;

const CUSTOM_BLOCK_FRAG = `
precision highp float;
uniform sampler2D uStripTex;
uniform float uMaxY;
uniform float uAlphaCutout;
uniform float uOpacity;
uniform float uStripLayout;
in vec2 vUv;
in float vStripIdx;
in float vShade;
in float vWorldY;
out vec4 fragColor;
void main() {
  if (vWorldY > uMaxY) {
    discard;
  }
  vec2 sampleUv = vUv;
  if (uStripLayout > 0.5 && uStripLayout < 1.5) {
    sampleUv = vec2((vStripIdx + vUv.x) / 6.0, vUv.y);
  } else if (uStripLayout >= 1.5) {
    sampleUv = vec2(vUv.x, 1.0 - (vStripIdx + (1.0 - vUv.y)) / 6.0);
  }
  vec4 texel = texture(uStripTex, sampleUv);
  if (texel.a < uAlphaCutout) {
    discard;
  }
  fragColor = vec4(texel.rgb * vShade, texel.a * uOpacity);
}
`;

function faceShadeForNormal(nx, ny, nz) {
  if (ny > 0.5) return 1.0;
  if (ny < -0.5) return 0.55;
  if (Math.abs(nx) > 0.5) return 0.8;
  if (Math.abs(nz) > 0.5) return 0.88;
  return 0.92;
}

function createFallbackTexArray() {
  const white = new Uint8Array(16 * 16 * 4);
  white.fill(255);
  const tex = new THREE.DataArrayTexture(white, 16, 16, 1);
  tex.format = THREE.RGBAFormat;
  tex.type = THREE.UnsignedByteType;
  tex.wrapS = THREE.RepeatWrapping;
  tex.wrapT = THREE.RepeatWrapping;
  tex.magFilter = THREE.NearestFilter;
  tex.minFilter = THREE.NearestMipmapLinearFilter;
  tex.generateMipmaps = true;
  tex.needsUpdate = true;
  return tex;
}

function buildQuadGroupGeometry(quads, chunkX, sectionY, chunkZ, layerResolver) {
  const count = quads.length;
  if (count === 0) {
    return null;
  }
  const positions = new Float32Array(count * 12);
  const uvs = new Float32Array(count * 8);
  const layers = new Float32Array(count * 4);
  const colors = new Float32Array(count * 12);
  const shades = new Float32Array(count * 4);
  const indices = count * 4 > 65535 ? new Uint32Array(count * 6) : new Uint16Array(count * 6);

  for (let i = 0; i < count; i++) {
    const q = quads[i];
    const vtx = quadToWorldVertices(q, chunkX, sectionY, chunkZ);
    positions.set(vtx.positions, i * 12);
    uvs.set(vtx.uvs, i * 8);
    const layer = layerResolver(q.textureLayerId);
    const r = ((q.biomeColorRgb >> 16) & 0xff) / 255;
    const g = ((q.biomeColorRgb >> 8) & 0xff) / 255;
    const b = (q.biomeColorRgb & 0xff) / 255;
    const fShade = faceShadeForNormal(vtx.normal[0], vtx.normal[1], vtx.normal[2]);
    for (let c = 0; c < 4; c++) {
      const vi = i * 4 + c;
      layers[vi] = layer;
      shades[vi] = fShade;
      const ao = AO_CURVE[vtx.aos[c]] ?? 1.0;
      colors[vi * 3] = r * ao;
      colors[vi * 3 + 1] = g * ao;
      colors[vi * 3 + 2] = b * ao;
    }
    const baseV = i * 4;
    indices[i * 6] = baseV;
    indices[i * 6 + 1] = baseV + 1;
    indices[i * 6 + 2] = baseV + 2;
    indices[i * 6 + 3] = baseV;
    indices[i * 6 + 4] = baseV + 2;
    indices[i * 6 + 5] = baseV + 3;
  }

  const geom = new THREE.BufferGeometry();
  geom.setAttribute('position', new THREE.BufferAttribute(positions, 3));
  geom.setAttribute('uv', new THREE.BufferAttribute(uvs, 2));
  geom.setAttribute('aLayer', new THREE.BufferAttribute(layers, 1));
  geom.setAttribute('aColor', new THREE.BufferAttribute(colors, 3));
  geom.setAttribute('aShade', new THREE.BufferAttribute(shades, 1));
  geom.setIndex(new THREE.BufferAttribute(indices, 1));
  geom.computeBoundingSphere();
  return geom;
}

function buildTemplateGroupGeometry(templates, chunkX, sectionY, chunkZ, layerResolver) {
  const count = templates.length;
  if (count === 0) {
    return null;
  }
  const ox = chunkX * 16;
  const oy = sectionY * 16;
  const oz = chunkZ * 16;
  const positions = new Float32Array(count * 12);
  const uvs = new Float32Array(count * 8);
  const layers = new Float32Array(count * 4);
  const colors = new Float32Array(count * 12);
  const shades = new Float32Array(count * 4);
  const indices = count * 4 > 65535 ? new Uint32Array(count * 6) : new Uint16Array(count * 6);

  for (let i = 0; i < count; i++) {
    const t = templates[i];
    const v = t.vertices;
    const ux = v[3] - v[0];
    const uy = v[4] - v[1];
    const uz = v[5] - v[2];
    const wx = v[6] - v[3];
    const wy = v[7] - v[4];
    const wz = v[8] - v[5];
    const nx = uy * wz - uz * wy;
    const ny = uz * wx - ux * wz;
    const nz = ux * wy - uy * wx;
    const nLen = Math.hypot(nx, ny, nz) || 1;
    const fShade = faceShadeForNormal(nx / nLen, ny / nLen, nz / nLen);

    const layer = layerResolver(t.textureLayerId);
    const r = ((t.biomeColorRgb >> 16) & 0xff) / 255;
    const g = ((t.biomeColorRgb >> 8) & 0xff) / 255;
    const b = (t.biomeColorRgb & 0xff) / 255;
    const aos = [t.ao0, t.ao1, t.ao2, t.ao3];
    const quadUvs = [0, 0, 1, 0, 1, 1, 0, 1];
    for (let c = 0; c < 4; c++) {
      const vi = i * 4 + c;
      positions[vi * 3] = ox + v[c * 3];
      positions[vi * 3 + 1] = oy + v[c * 3 + 1];
      positions[vi * 3 + 2] = oz + v[c * 3 + 2];
      uvs[vi * 2] = quadUvs[c * 2];
      uvs[vi * 2 + 1] = quadUvs[c * 2 + 1];
      layers[vi] = layer;
      shades[vi] = fShade;
      const ao = AO_CURVE[aos[c]] ?? 1.0;
      colors[vi * 3] = r * ao;
      colors[vi * 3 + 1] = g * ao;
      colors[vi * 3 + 2] = b * ao;
    }
    const baseV = i * 4;
    indices[i * 6] = baseV;
    indices[i * 6 + 1] = baseV + 1;
    indices[i * 6 + 2] = baseV + 2;
    indices[i * 6 + 3] = baseV;
    indices[i * 6 + 4] = baseV + 2;
    indices[i * 6 + 5] = baseV + 3;
  }

  const geom = new THREE.BufferGeometry();
  geom.setAttribute('position', new THREE.BufferAttribute(positions, 3));
  geom.setAttribute('uv', new THREE.BufferAttribute(uvs, 2));
  geom.setAttribute('aLayer', new THREE.BufferAttribute(layers, 1));
  geom.setAttribute('aColor', new THREE.BufferAttribute(colors, 3));
  geom.setAttribute('aShade', new THREE.BufferAttribute(shades, 1));
  geom.setIndex(new THREE.BufferAttribute(indices, 1));
  geom.computeBoundingSphere();
  return geom;
}

// World face order: NORTH=0, SOUTH=1, EAST=2, WEST=3, UP=4, DOWN=5 (all outward CCW, upright UVs)
const UNIT_CUBE_FACES = Object.freeze([
  { dir: 0, shade: 0.88, verts: [1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 1, 0], uvs: [0, 0, 1, 0, 1, 1, 0, 1] },
  { dir: 1, shade: 0.88, verts: [0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, 1], uvs: [0, 0, 1, 0, 1, 1, 0, 1] },
  { dir: 2, shade: 0.80, verts: [1, 0, 1, 1, 0, 0, 1, 1, 0, 1, 1, 1], uvs: [0, 0, 1, 0, 1, 1, 0, 1] },
  { dir: 3, shade: 0.80, verts: [0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0], uvs: [0, 0, 1, 0, 1, 1, 0, 1] },
  { dir: 4, shade: 1.00, verts: [0, 1, 1, 1, 1, 1, 1, 1, 0, 0, 1, 0], uvs: [0, 0, 1, 0, 1, 1, 0, 1] },
  { dir: 5, shade: 0.55, verts: [0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1], uvs: [0, 0, 1, 0, 1, 1, 0, 1] },
]);

function buildCustomOverlayGeometry(overlays, chunkX, sectionY, chunkZ) {
  const faceCount = overlays.length * 6;
  const positions = new Float32Array(faceCount * 12);
  const uvs = new Float32Array(faceCount * 8);
  const stripIdxAttr = new Float32Array(faceCount * 4);
  const shades = new Float32Array(faceCount * 4);
  const indices = faceCount * 4 > 65535 ? new Uint32Array(faceCount * 6) : new Uint16Array(faceCount * 6);
  const ox = chunkX * 16;
  const oy = sectionY * 16;
  const oz = chunkZ * 16;

  let fi = 0;
  for (const ov of overlays) {
    const bx = ox + ov.x;
    const by = oy + ov.y;
    const bz = oz + ov.z;
    const lightBoost = 0.65 + (ov.lightLevel / 15) * 0.35;
    for (const f of UNIT_CUBE_FACES) {
      const stripIdx = stripIndexForWorldDirection(ov.facing, f.dir);
      for (let c = 0; c < 4; c++) {
        const vi = fi * 4 + c;
        positions[vi * 3] = bx + f.verts[c * 3];
        positions[vi * 3 + 1] = by + f.verts[c * 3 + 1];
        positions[vi * 3 + 2] = bz + f.verts[c * 3 + 2];
        uvs[vi * 2] = f.uvs[c * 2];
        uvs[vi * 2 + 1] = f.uvs[c * 2 + 1];
        stripIdxAttr[vi] = stripIdx;
        shades[vi] = Math.min(1.0, f.shade * lightBoost);
      }
      const baseV = fi * 4;
      indices[fi * 6] = baseV;
      indices[fi * 6 + 1] = baseV + 1;
      indices[fi * 6 + 2] = baseV + 2;
      indices[fi * 6 + 3] = baseV;
      indices[fi * 6 + 4] = baseV + 2;
      indices[fi * 6 + 5] = baseV + 3;
      fi++;
    }
  }
  const geom = new THREE.BufferGeometry();
  geom.setAttribute('position', new THREE.BufferAttribute(positions, 3));
  geom.setAttribute('uv', new THREE.BufferAttribute(uvs, 2));
  geom.setAttribute('aStripIdx', new THREE.BufferAttribute(stripIdxAttr, 1));
  geom.setAttribute('aShade', new THREE.BufferAttribute(shades, 1));
  geom.setIndex(new THREE.BufferAttribute(indices, 1));
  geom.computeBoundingSphere();
  return geom;
}

function setBoxSkinUVs(geometry, texW, texH, u, v, w, h, d) {
  // BoxGeometry face order: +X(right), -X(left), +Y(top), -Y(bottom), +Z(front), -Z(back)
  const rects = [
    [u + d + w, v + d, d, h],
    [u, v + d, d, h],
    [u + d, v, w, d],
    [u + d + w, v, w, d],
    [u + d, v + d, w, h],
    [u + d + w + d, v + d, w, h],
  ];
  const uvAttr = geometry.attributes.uv;
  for (let face = 0; face < 6; face++) {
    const [rx, ry, rw, rh] = rects[face];
    const u0 = rx / texW;
    const u1 = (rx + rw) / texW;
    const v1 = 1 - ry / texH;
    const v0 = 1 - (ry + rh) / texH;
    const base = face * 4;
    uvAttr.setXY(base, u0, v1);
    uvAttr.setXY(base + 1, u1, v1);
    uvAttr.setXY(base + 2, u0, v0);
    uvAttr.setXY(base + 3, u1, v0);
  }
  uvAttr.needsUpdate = true;
}

function shortestAngleLerp(a, b, t) {
  let diff = ((b - a + Math.PI) % (Math.PI * 2)) - Math.PI;
  if (diff < -Math.PI) diff += Math.PI * 2;
  return a + diff * t;
}

export function createRenderer3D(container, callbacks = {}) {
  const canvas = document.createElement('canvas');
  const gl2 = canvas.getContext('webgl2', { antialias: true, powerPreference: 'high-performance' });
  if (!gl2) {
    return null;
  }
  container.replaceChildren(canvas);

  const renderer = new THREE.WebGLRenderer({ canvas, context: gl2, antialias: true });
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
  renderer.setClearColor(MAP_EMPTY_BACKGROUND, 1);

  const scene = new THREE.Scene();
  scene.background = new THREE.Color(MAP_EMPTY_BACKGROUND);
  // Calm distance fade into the same dark-stone tone. Note: THREE.Fog only
  // applies to built-in materials (MeshLambertMaterial far-LOD chunks,
  // actor/marker basic materials); the custom ShaderMaterial terrain
  // (opaque/cutout/translucent/custom-block shaders) does not implement
  // fog in this build, so near terrain shading and camera/POV behaviour
  // are unchanged. Fogging the terrain shaders is out of scope for W2.
  scene.fog = new THREE.Fog(MAP_EMPTY_BACKGROUND, 200, 700);
  const camera = new THREE.PerspectiveCamera(60, 1, 0.2, 1600);
  camera.position.set(24, 96, 48);

  const controls = new OrbitControls(camera, canvas);
  controls.enableDamping = true;
  controls.dampingFactor = 0.08;
  controls.maxDistance = 650;
  controls.minDistance = 2;
  controls.target.set(0, 64, 0);

  const ambientLight = new THREE.AmbientLight(0xfff6e5, 0.85);
  const sunLight = new THREE.DirectionalLight(0xfff2d6, 0.75);
  sunLight.position.set(60, 140, 45);
  scene.add(ambientLight, sunLight);

  const worldGroup = new THREE.Group();
  const lodGroup = new THREE.Group();
  const actorGroup = new THREE.Group();
  const overlayGroup = new THREE.Group();
  scene.add(worldGroup, lodGroup, actorGroup, overlayGroup);

  let texArray = createFallbackTexArray();
  const layerMap = new Map();
  let maxSliceY = 1e6;

  const opaqueMaterial = new THREE.ShaderMaterial({
    glslVersion: THREE.GLSL3,
    vertexShader: TERRAIN_VERT,
    fragmentShader: TERRAIN_FRAG,
    uniforms: {
      uTexArray: { value: texArray },
      uMaxY: { value: maxSliceY },
      uAlphaCutout: { value: 0.5 },
      uOpacity: { value: 1.0 },
    },
  });

  const cutoutMaterial = new THREE.ShaderMaterial({
    glslVersion: THREE.GLSL3,
    vertexShader: TERRAIN_VERT,
    fragmentShader: TERRAIN_FRAG,
    side: THREE.DoubleSide,
    uniforms: {
      uTexArray: { value: texArray },
      uMaxY: { value: maxSliceY },
      uAlphaCutout: { value: 0.1 },
      uOpacity: { value: 1.0 },
    },
  });

  const translucentMaterial = new THREE.ShaderMaterial({
    glslVersion: THREE.GLSL3,
    vertexShader: TERRAIN_VERT,
    fragmentShader: TERRAIN_FRAG,
    transparent: true,
    depthWrite: false,
    side: THREE.DoubleSide,
    uniforms: {
      uTexArray: { value: texArray },
      uMaxY: { value: maxSliceY },
      uAlphaCutout: { value: 0.02 },
      uOpacity: { value: 0.78 },
    },
  });

  const lodMaterial = new THREE.MeshLambertMaterial({ vertexColors: true });

  // Map<sectionKey, { cx, sy, cz, rev, meshes: THREE.Mesh[], materials: THREE.Material[] }>
  const sectionMeshes = new Map();
  // Map<chunkKey, { cx, cz, mesh: THREE.Mesh, heights: Int32Array, colors: Uint32Array }>
  const lodChunks = new Map();
  // Map<sha256, { texture: THREE.Texture, layout: number, materials: Set<THREE.ShaderMaterial> }>
  const customTexCache = new Map();
  // Map<uuid, ActorRig>
  const actorRigs = new Map();
  // Map<uuid, THREE.Texture>
  const skinTexCache = new Map();
  // Map<id, THREE.Group>
  const markerGroups = new Map();

  const sharedCustomFallbackTex = new THREE.DataTexture(
    new Uint8Array([200, 190, 180, 255]), 1, 1, THREE.RGBAFormat
  );
  sharedCustomFallbackTex.magFilter = THREE.NearestFilter;
  sharedCustomFallbackTex.minFilter = THREE.NearestFilter;
  sharedCustomFallbackTex.needsUpdate = true;

  let active = true;
  let disposed = false;
  let worldName = 'world';
  let povState = null; // { targetUuid, mode: '1P'|'3P' }
  let overviewTriggered = false;
  let rafId = 0;
  let lastTickMs = performance.now();
  let lastEmitCx = null;
  let lastEmitCz = null;
  let lastStatsUpdateMs = 0;

  function getFocusPoint() {
    return povState && povState.mode === '1P' ? camera.position : controls.target;
  }

  function resolveLayer(textureLayerId) {
    if (layerMap.has(textureLayerId)) {
      return layerMap.get(textureLayerId);
    }
    const count = texArray.image?.depth || 1;
    return textureLayerId >= 0 && textureLayerId < count ? textureLayerId : 0;
  }

  function evictCustomBlockTexture(currentSha) {
    let victimKey = null;
    for (const [k, v] of customTexCache) {
      if (k === currentSha) continue;
      if (v.materials.size === 0) {
        victimKey = k;
        break;
      }
      if (victimKey === null) { // fallback to oldest in-use entry if all entries are referenced
        victimKey = k;
      }
    }
    if (victimKey === null) return false;
    const victim = customTexCache.get(victimKey);
    customTexCache.delete(victimKey);
    if (victim) {
      for (const mat of victim.materials) {
        if (mat.uniforms?.uStripTex) mat.uniforms.uStripTex.value = sharedCustomFallbackTex;
        if (mat.uniforms?.uStripLayout) mat.uniforms.uStripLayout.value = 0;
        if (mat.userData) mat.userData.customTexEntry = null;
      }
      victim.materials.clear();
      if (victim.ownsTexture) {
        victim.texture.dispose();
      }
    }
    return true;
  }

  function getOrLoadCustomBlockTexture(sha256) {
    if (!/^[0-9a-f]{64}$/.test(sha256)) {
      return null;
    }
    const existing = customTexCache.get(sha256);
    if (existing) {
      customTexCache.delete(sha256);
      customTexCache.set(sha256, existing);
      return existing;
    }
    const entry = { texture: sharedCustomFallbackTex, ownsTexture: false, layout: 0, materials: new Set() };
    customTexCache.set(sha256, entry);

    while (customTexCache.size > MAX_CUSTOM_BLOCK_TEXTURES) {
      if (!evictCustomBlockTexture(sha256)) break;
    }

    const img = new Image();
    img.addEventListener('load', () => {
      if (disposed || customTexCache.get(sha256) !== entry) {
        return;
      }
      const canvasTex = new THREE.Texture(img);
      canvasTex.magFilter = THREE.NearestFilter;
      canvasTex.minFilter = THREE.NearestFilter;
      canvasTex.generateMipmaps = false;
      canvasTex.colorSpace = THREE.SRGBColorSpace;
      canvasTex.needsUpdate = true;
      if (entry.ownsTexture) {
        entry.texture.dispose();
      }
      entry.texture = canvasTex;
      entry.ownsTexture = true;
      if (img.width >= img.height * 5.5) {
        entry.layout = 1; // horizontal 6-face strip
      } else if (img.height >= img.width * 5.5) {
        entry.layout = 2; // vertical 6-face strip
      } else {
        entry.layout = 0;
      }
      for (const mat of entry.materials) {
        mat.uniforms.uStripTex.value = canvasTex;
        mat.uniforms.uStripLayout.value = entry.layout;
      }
    });
    img.src = `/map/api/blocks/textures/${sha256}.png`;
    return entry;
  }

  function disposeSectionEntry(key) {
    const entry = sectionMeshes.get(key);
    if (!entry) return;
    for (const m of entry.meshes) {
      worldGroup.remove(m);
      m.geometry.dispose();
    }
    for (const mat of entry.materials) {
      if (mat.userData?.customTexEntry) {
        mat.userData.customTexEntry.materials.delete(mat);
      }
      mat.dispose();
    }
    sectionMeshes.delete(key);
  }

  function disposeLodEntry(key) {
    const entry = lodChunks.get(key);
    if (!entry) return;
    if (entry.mesh) {
      lodGroup.remove(entry.mesh);
      entry.mesh.geometry.dispose();
    }
    lodChunks.delete(key);
  }

  function rebuildLodChunkMesh(entry) {
    if (entry.mesh) {
      lodGroup.remove(entry.mesh);
      entry.mesh.geometry.dispose();
      entry.mesh = null;
    }
    const focus = getFocusPoint();
    const nearDist = Math.max(
      Math.abs(entry.cx - Math.floor(focus.x / 16)),
      Math.abs(entry.cz - Math.floor(focus.z / 16))
    );
    if (nearDist <= NEAR_SECTION_RADIUS) {
      return; // Near chunks use full 3D sections
    }
    let validCount = 0;
    for (let i = 0; i < 256; i++) {
      if (entry.heights[i] > -99999) validCount++;
    }
    if (validCount === 0) return;

    const positions = new Float32Array(validCount * 12);
    const colors = new Float32Array(validCount * 12);
    const normals = new Float32Array(validCount * 12);
    const indices = new Uint16Array(validCount * 6);
    const baseX = entry.cx * 16;
    const baseZ = entry.cz * 16;
    let vi = 0;
    for (let lz = 0; lz < 16; lz++) {
      for (let lx = 0; lx < 16; lx++) {
        const idx = (lz << 4) | lx;
        const wy = entry.heights[idx];
        if (wy <= -99999) continue;
        const rgb = entry.colors[idx];
        const r = ((rgb >> 16) & 0xff) / 255;
        const g = ((rgb >> 8) & 0xff) / 255;
        const b = (rgb & 0xff) / 255;
        const wx = baseX + lx;
        const wz = baseZ + lz;
        const p = vi * 12;
        positions.set([wx, wy, wz, wx, wy, wz + 1, wx + 1, wy, wz + 1, wx + 1, wy, wz], p);
        for (let c = 0; c < 4; c++) {
          colors[p + c * 3] = r;
          colors[p + c * 3 + 1] = g;
          colors[p + c * 3 + 2] = b;
          normals[p + c * 3 + 1] = 1;
        }
        const bIdx = vi * 4;
        indices.set([bIdx, bIdx + 1, bIdx + 2, bIdx, bIdx + 2, bIdx + 3], vi * 6);
        vi++;
      }
    }
    const geom = new THREE.BufferGeometry();
    geom.setAttribute('position', new THREE.BufferAttribute(positions, 3));
    geom.setAttribute('color', new THREE.BufferAttribute(colors, 3));
    geom.setAttribute('normal', new THREE.BufferAttribute(normals, 3));
    geom.setIndex(new THREE.BufferAttribute(indices, 1));
    geom.computeBoundingSphere();
    const mesh = new THREE.Mesh(geom, lodMaterial);
    entry.mesh = mesh;
    lodGroup.add(mesh);
  }

  function updateLodAndPrune(centerCx, centerCz) {
    for (const [key, entry] of sectionMeshes) {
      if (
        Math.abs(entry.cx - centerCx) > NEAR_SECTION_RADIUS ||
        Math.abs(entry.cz - centerCz) > NEAR_SECTION_RADIUS
      ) {
        disposeSectionEntry(key);
      }
    }
    for (const [key, entry] of lodChunks) {
      const dist = Math.max(Math.abs(entry.cx - centerCx), Math.abs(entry.cz - centerCz));
      if (dist > FAR_LOD_RADIUS) {
        disposeLodEntry(key);
      } else if (dist <= NEAR_SECTION_RADIUS && entry.mesh) {
        lodGroup.remove(entry.mesh);
        entry.mesh.geometry.dispose();
        entry.mesh = null;
      } else if (dist > NEAR_SECTION_RADIUS && !entry.mesh) {
        rebuildLodChunkMesh(entry);
      }
    }
  }

  function createActorRig(uuid, slim) {
    const root = new THREE.Group();
    const tex = loadSkinTexture(uuid);
    const mat = new THREE.MeshLambertMaterial({ map: tex, alphaTest: 0.1 });
    const matTrans = new THREE.MeshLambertMaterial({ map: tex, transparent: true, alphaTest: 0.1 });

    const headGeom = new THREE.BoxGeometry(0.5, 0.5, 0.5);
    setBoxSkinUVs(headGeom, 64, 64, 0, 0, 8, 8, 8);
    const head = new THREE.Mesh(headGeom, mat);
    head.position.set(0, 1.75, 0);

    const bodyGeom = new THREE.BoxGeometry(0.5, 0.75, 0.25);
    setBoxSkinUVs(bodyGeom, 64, 64, 16, 16, 8, 12, 4);
    const body = new THREE.Mesh(bodyGeom, mat);
    body.position.set(0, 1.125, 0);

    const armW = slim ? 0.1875 : 0.25;
    const armPxW = slim ? 3 : 4;
    const rightArmPivot = new THREE.Group();
    rightArmPivot.position.set(slim ? -0.34375 : -0.375, 1.5, 0);
    const rightArmGeom = new THREE.BoxGeometry(armW, 0.75, 0.25);
    setBoxSkinUVs(rightArmGeom, 64, 64, 40, 16, armPxW, 12, 4);
    const rightArmMesh = new THREE.Mesh(rightArmGeom, mat);
    rightArmMesh.position.set(0, -0.375, 0);
    rightArmPivot.add(rightArmMesh);

    const heldGeom = new THREE.BoxGeometry(0.12, 0.55, 0.12);
    const heldMat = new THREE.MeshLambertMaterial({ color: 0xd4a23c });
    const heldItem = new THREE.Mesh(heldGeom, heldMat);
    heldItem.position.set(0, -0.7, 0.2);
    heldItem.rotation.x = Math.PI * 0.35;
    heldItem.visible = false;
    rightArmPivot.add(heldItem);

    const leftArmPivot = new THREE.Group();
    leftArmPivot.position.set(slim ? 0.34375 : 0.375, 1.5, 0);
    const leftArmGeom = new THREE.BoxGeometry(armW, 0.75, 0.25);
    setBoxSkinUVs(leftArmGeom, 64, 64, 32, 48, armPxW, 12, 4);
    const leftArmMesh = new THREE.Mesh(leftArmGeom, mat);
    leftArmMesh.position.set(0, -0.375, 0);
    leftArmPivot.add(leftArmMesh);

    const rightLegPivot = new THREE.Group();
    rightLegPivot.position.set(-0.125, 0.75, 0);
    const rightLegGeom = new THREE.BoxGeometry(0.25, 0.75, 0.25);
    setBoxSkinUVs(rightLegGeom, 64, 64, 0, 16, 4, 12, 4);
    const rightLegMesh = new THREE.Mesh(rightLegGeom, mat);
    rightLegMesh.position.set(0, -0.375, 0);
    rightLegPivot.add(rightLegMesh);

    const leftLegPivot = new THREE.Group();
    leftLegPivot.position.set(0.125, 0.75, 0);
    const leftLegGeom = new THREE.BoxGeometry(0.25, 0.75, 0.25);
    setBoxSkinUVs(leftLegGeom, 64, 64, 16, 48, 4, 12, 4);
    const leftLegMesh = new THREE.Mesh(leftLegGeom, mat);
    leftLegMesh.position.set(0, -0.375, 0);
    leftLegPivot.add(leftLegMesh);

    const approxRing = new THREE.Group();
    const approxCylGeom = new THREE.CylinderGeometry(50, 50, 280, 48, 1, true);
    const approxMat = new THREE.MeshBasicMaterial({
      color: 0xd4a23c,
      transparent: true,
      opacity: 0.16,
      side: THREE.DoubleSide,
      depthWrite: false,
    });
    const approxCyl = new THREE.Mesh(approxCylGeom, approxMat);
    approxCyl.position.y = 100;
    approxCyl.renderOrder = 5;

    const approxEdgeGeom = new THREE.RingGeometry(48.5, 50, 48);
    approxEdgeGeom.rotateX(-Math.PI / 2);
    const approxEdgeMat = new THREE.MeshBasicMaterial({
      color: 0xd4a23c,
      transparent: true,
      opacity: 0.42,
      side: THREE.DoubleSide,
      depthTest: false,
      depthWrite: false,
    });
    const approxEdge = new THREE.Mesh(approxEdgeGeom, approxEdgeMat);
    approxEdge.position.y = 64;
    approxEdge.renderOrder = 6;
    approxRing.add(approxCyl, approxEdge);
    approxRing.visible = false;

    root.add(head, body, rightArmPivot, leftArmPivot, rightLegPivot, leftLegPivot, approxRing);
    actorGroup.add(root);

    return {
      uuid,
      root,
      head,
      body,
      rightArm: rightArmPivot,
      leftArm: leftArmPivot,
      rightLeg: rightLegPivot,
      leftLeg: leftLegPivot,
      heldItem,
      approxRing,
      mat,
      matTrans,
      heldMat,
      approxMat,
      approxEdgeMat,
      slim,
      targetPos: new THREE.Vector3(0, 64, 0),
      currentPos: new THREE.Vector3(0, 64, 0),
      targetYaw: 0,
      currentYaw: 0,
      targetHeadYaw: 0,
      currentHeadYaw: 0,
      targetPitch: 0,
      currentPitch: 0,
      flags: 0,
      motionShortId: 0,
      motionProgress: 0,
      heldItemShortId: 0,
      hitstopFrames: 0,
      walkPhase: 0,
      activeMotion: null,
    };
  }

  function loadSkinTexture(uuid) {
    if (skinTexCache.has(uuid)) {
      return skinTexCache.get(uuid);
    }
    const fallback = new THREE.DataTexture(new Uint8Array([190, 165, 140, 255]), 1, 1, THREE.RGBAFormat);
    fallback.magFilter = THREE.NearestFilter;
    fallback.minFilter = THREE.NearestFilter;
    fallback.needsUpdate = true;
    skinTexCache.set(uuid, fallback);

    const img = new Image();
    img.addEventListener('load', () => {
      if (disposed) {
        return;
      }
      const tex = new THREE.Texture(img);
      tex.magFilter = THREE.NearestFilter;
      tex.minFilter = THREE.NearestFilter;
      tex.generateMipmaps = false;
      tex.colorSpace = THREE.SRGBColorSpace;
      tex.needsUpdate = true;
      const old = skinTexCache.get(uuid);
      skinTexCache.set(uuid, tex);
      const rig = actorRigs.get(uuid);
      if (rig) {
        rig.mat.map = tex;
        rig.mat.needsUpdate = true;
        rig.matTrans.map = tex;
        rig.matTrans.needsUpdate = true;
      }
      if (old && old !== tex) old.dispose();
    });
    img.src = `/map/api/skins/${encodeURIComponent(uuid)}.png`;
    return fallback;
  }

  function disposeActorRig(rig) {
    actorGroup.remove(rig.root);
    rig.root.traverse((obj) => {
      if (obj.geometry) obj.geometry.dispose();
    });
    rig.mat.dispose();
    rig.matTrans.dispose();
    rig.heldMat.dispose();
    rig.approxMat.dispose();
    rig.approxEdgeMat?.dispose();
  }

  function updateActorRigs(dt) {
    const lerpAlpha = Math.min(1, dt * 10); // smooth 10Hz interpolation
    for (const rig of actorRigs.values()) {
      const prevX = rig.currentPos.x;
      const prevZ = rig.currentPos.z;
      rig.currentPos.lerp(rig.targetPos, lerpAlpha);
      rig.currentYaw = shortestAngleLerp(rig.currentYaw, rig.targetYaw, lerpAlpha);
      rig.currentHeadYaw = shortestAngleLerp(rig.currentHeadYaw, rig.targetHeadYaw, lerpAlpha);
      rig.currentPitch = shortestAngleLerp(rig.currentPitch, rig.targetPitch, lerpAlpha);

      rig.root.position.copy(rig.currentPos);
      rig.root.rotation.y = rig.currentYaw;

      const isApprox = (rig.flags & 0x0100) !== 0;
      const isHiddenSelf1P = Boolean(povState && povState.mode === '1P' && povState.targetUuid === rig.uuid);
      rig.approxRing.visible = isApprox;
      rig.head.visible = !isApprox && !isHiddenSelf1P;
      rig.body.visible = !isApprox && !isHiddenSelf1P;
      rig.leftLeg.visible = !isApprox && !isHiddenSelf1P;
      rig.rightLeg.visible = !isApprox && !isHiddenSelf1P;
      rig.leftArm.visible = !isApprox && !isHiddenSelf1P;
      rig.rightArm.visible = !isApprox;
      rig.heldItem.visible = !isApprox && rig.heldItemShortId > 0;

      if (isApprox) {
        continue;
      }

      if (rig.hitstopFrames > 0) {
        rig.hitstopFrames -= 1;
        continue;
      }

      const sneaking = (rig.flags & 0x0001) !== 0;
      const swimming = (rig.flags & 0x0004) !== 0;
      const flying = (rig.flags & 0x0008) !== 0;
      const moveSpeed = Math.hypot(rig.currentPos.x - prevX, rig.currentPos.z - prevZ) / Math.max(dt, 0.001);
      if (moveSpeed > 0.15) {
        rig.walkPhase += dt * Math.min(18, moveSpeed * 2.4);
      } else {
        rig.walkPhase = 0;
      }

      rig.head.rotation.y = rig.currentHeadYaw - rig.currentYaw;
      rig.head.rotation.x = rig.currentPitch;
      rig.body.position.y = sneaking ? 1.0 : 1.125;
      rig.head.position.y = sneaking ? 1.52 : 1.75;
      rig.root.rotation.x = swimming || flying ? Math.PI * 0.42 : 0;

      const swing = moveSpeed > 0.15 ? Math.sin(rig.walkPhase) * 0.65 : 0;
      rig.rightLeg.rotation.x = swing;
      rig.leftLeg.rotation.x = -swing;
      if (rig.activeMotion || rig.motionShortId > 0) {
        const mPhase = (rig.motionProgress / 255) * Math.PI;
        rig.rightArm.rotation.x = -Math.sin(mPhase) * 1.9 - 0.3;
        rig.leftArm.rotation.x = -Math.sin(mPhase) * 0.6;
      } else {
        rig.rightArm.rotation.x = -swing * 0.8;
        rig.leftArm.rotation.x = swing * 0.8;
      }
    }
  }

  function updatePovCamera() {
    if (!povState) {
      return;
    }
    const rig = actorRigs.get(povState.targetUuid);
    if (!rig) {
      return;
    }
    const eyeY = (rig.flags & 0x0001) !== 0 ? 1.27 : 1.62;
    const yaw = rig.currentHeadYaw;
    const pitch = rig.currentPitch;
    const forwardX = Math.sin(yaw) * Math.cos(pitch);
    const forwardY = -Math.sin(pitch);
    const forwardZ = Math.cos(yaw) * Math.cos(pitch);
    if (povState.mode === '1P') {
      controls.target.set(rig.currentPos.x, rig.currentPos.y + eyeY, rig.currentPos.z);
      camera.position.set(rig.currentPos.x, rig.currentPos.y + eyeY, rig.currentPos.z);
      camera.lookAt(
        camera.position.x + forwardX * 16,
        camera.position.y + forwardY * 16,
        camera.position.z + forwardZ * 16
      );
    } else {
      controls.target.set(rig.currentPos.x, rig.currentPos.y + 1.35, rig.currentPos.z);
      const dist = 5.5;
      camera.position.set(
        rig.currentPos.x - forwardX * dist,
        rig.currentPos.y + 2.4 - forwardY * 2.5,
        rig.currentPos.z - forwardZ * dist
      );
      controls.update();
    }
  }

  function resize() {
    const rect = container.getBoundingClientRect();
    const w = Math.max(1, Math.floor(rect.width));
    const h = Math.max(1, Math.floor(rect.height));
    renderer.setSize(w, h, false);
    camera.aspect = w / h;
    camera.updateProjectionMatrix();
  }

  function animate(nowMs) {
    if (!active) {
      return;
    }
    rafId = window.requestAnimationFrame(animate);
    const dt = Math.min(0.1, Math.max(0.001, (nowMs - lastTickMs) / 1000));
    lastTickMs = nowMs;

    updateActorRigs(dt);
    if (povState) {
      updatePovCamera();
    } else {
      controls.update();
      const alt = camera.position.y - controls.target.y;
      if (alt > OVERVIEW_SWITCH_HEIGHT && !overviewTriggered) {
        overviewTriggered = true;
        callbacks.onAutoSwitch2D?.();
      } else if (alt < OVERVIEW_SWITCH_HEIGHT * 0.8) {
        overviewTriggered = false;
      }
    }

    const focus = getFocusPoint();
    const focusX = focus.x;
    const focusY = focus.y;
    const focusZ = focus.z;
    const cx = Math.floor(focusX / 16);
    const cz = Math.floor(focusZ / 16);
    if (cx !== lastEmitCx || cz !== lastEmitCz) {
      lastEmitCx = cx;
      lastEmitCz = cz;
      updateLodAndPrune(cx, cz);
      callbacks.onCameraChunkMove?.(cx, cz, focusX, focusY, focusZ);
    }

    if (nowMs - lastStatsUpdateMs > 250) {
      lastStatsUpdateMs = nowMs;
      callbacks.onReadout?.(Math.round(focusX), Math.round(focusY), Math.round(focusZ), sectionMeshes.size);
    }

    renderer.render(scene, camera);
  }

  resize();
  rafId = window.requestAnimationFrame(animate);

  return {
    setActive(flag) {
      active = Boolean(flag);
      container.hidden = !active;
      if (active) {
        overviewTriggered = false;
        if (camera.position.y - controls.target.y > OVERVIEW_SWITCH_HEIGHT) {
          camera.position.y = controls.target.y + 96;
        }
        resize();
        lastTickMs = performance.now();
        if (!rafId) {
          rafId = window.requestAnimationFrame(animate);
        }
      } else if (rafId) {
        window.cancelAnimationFrame(rafId);
        rafId = 0;
      }
    },
    setTextures(manifest, arrayBuffer) {
      const tileSize = Math.max(1, Number(manifest?.tileSize || 16));
      const layerCount = Math.max(1, Number(manifest?.layerCount || 1));
      layerMap.clear();
      const rawMap = manifest?.textureLayerIdToIndex || manifest?.idToIndex || manifest?.layers || {};
      if (rawMap && typeof rawMap === 'object') {
        for (const [k, v] of Object.entries(rawMap)) {
          layerMap.set(Number(k), Number(v));
        }
      }
      const expectedBytes = tileSize * tileSize * 4 * layerCount;
      let newTex;
      if (arrayBuffer && arrayBuffer.byteLength >= expectedBytes) {
        const rgba = new Uint8Array(arrayBuffer, 0, expectedBytes);
        newTex = new THREE.DataArrayTexture(rgba, tileSize, tileSize, layerCount);
        newTex.format = THREE.RGBAFormat;
        newTex.type = THREE.UnsignedByteType;
        newTex.wrapS = THREE.RepeatWrapping;
        newTex.wrapT = THREE.RepeatWrapping;
        newTex.magFilter = THREE.NearestFilter;
        newTex.minFilter = THREE.NearestMipmapLinearFilter;
        newTex.generateMipmaps = true;
        newTex.needsUpdate = true;
      } else {
        newTex = createFallbackTexArray();
      }
      texArray.dispose();
      texArray = newTex;
      opaqueMaterial.uniforms.uTexArray.value = texArray;
      cutoutMaterial.uniforms.uTexArray.value = texArray;
      translucentMaterial.uniforms.uTexArray.value = texArray;
    },
    setWorld(nextWorld) {
      if (!nextWorld || nextWorld === worldName) {
        return;
      }
      worldName = nextWorld;
      povState = null;
      controls.enabled = true;
      for (const key of [...sectionMeshes.keys()]) {
        disposeSectionEntry(key);
      }
      for (const key of [...lodChunks.keys()]) {
        disposeLodEntry(key);
      }
      for (const rig of actorRigs.values()) {
        disposeActorRig(rig);
      }
      actorRigs.clear();
      for (const grp of markerGroups.values()) {
        overlayGroup.remove(grp);
        grp.traverse((o) => {
          if (o.geometry) o.geometry.dispose();
          if (o.material) o.material.dispose();
        });
      }
      markerGroups.clear();
      lastEmitCx = null;
      lastEmitCz = null;
    },
    setMaxSliceY(y) {
      maxSliceY = Number.isFinite(y) ? y : 1e6;
      opaqueMaterial.uniforms.uMaxY.value = maxSliceY;
      cutoutMaterial.uniforms.uMaxY.value = maxSliceY;
      translucentMaterial.uniforms.uMaxY.value = maxSliceY;
      for (const entry of sectionMeshes.values()) {
        for (const mat of entry.materials) {
          if (mat.uniforms?.uMaxY) { // sync slice height to custom blocks too
            mat.uniforms.uMaxY.value = maxSliceY;
          }
        }
      }
    },
    ingestFm3d(decoded) {
      const cx = decoded.chunkX;
      const sy = decoded.sectionY;
      const cz = decoded.chunkZ;
      const focus = getFocusPoint();
      const focusCx = Math.floor(focus.x / 16);
      const focusCz = Math.floor(focus.z / 16);
      if (Math.abs(cx - focusCx) > NEAR_SECTION_RADIUS || Math.abs(cz - focusCz) > NEAR_SECTION_RADIUS) {
        return; // Ignore out-of-range section beyond near radius 12
      }
      const key = `${cx},${sy},${cz}`;
      const prev = sectionMeshes.get(key);
      if (prev && prev.rev >= decoded.sectionRev) {
        return;
      }
      disposeSectionEntry(key);

      const meshes = [];
      const materials = [];

      const opaqueGeom = buildQuadGroupGeometry(decoded.opaqueQuads, cx, sy, cz, resolveLayer);
      if (opaqueGeom) {
        const m = new THREE.Mesh(opaqueGeom, opaqueMaterial);
        worldGroup.add(m);
        meshes.push(m);
      }
      const primGeom = buildTemplateGroupGeometry(decoded.primitiveQuads, cx, sy, cz, resolveLayer);
      if (primGeom) {
        const m = new THREE.Mesh(primGeom, cutoutMaterial);
        worldGroup.add(m);
        meshes.push(m);
      }
      const crossGeom = buildTemplateGroupGeometry(decoded.crossQuads, cx, sy, cz, resolveLayer);
      if (crossGeom) {
        const m = new THREE.Mesh(crossGeom, cutoutMaterial);
        worldGroup.add(m);
        meshes.push(m);
      }
      const transGeom = buildQuadGroupGeometry(decoded.translucentQuads, cx, sy, cz, resolveLayer);
      if (transGeom) {
        const m = new THREE.Mesh(transGeom, translucentMaterial);
        m.renderOrder = 2;
        worldGroup.add(m);
        meshes.push(m);
      }

      if (decoded.customBlockOverlays.length > 0) {
        const bySha = new Map();
        for (const ov of decoded.customBlockOverlays) {
          const groupKey = `${ov.textureSha256}:${ov.renderLayer}`;
          let list = bySha.get(groupKey);
          if (!list) {
            list = [];
            bySha.set(groupKey, list);
          }
          list.push(ov);
        }
        for (const list of bySha.values()) {
          const sample = list[0];
          const texEntry = getOrLoadCustomBlockTexture(sample.textureSha256);
          if (!texEntry) continue;
          const geom = buildCustomOverlayGeometry(list, cx, sy, cz);
          const mat = new THREE.ShaderMaterial({
            glslVersion: THREE.GLSL3,
            vertexShader: CUSTOM_BLOCK_VERT,
            fragmentShader: CUSTOM_BLOCK_FRAG,
            transparent: sample.renderLayer === 2,
            depthWrite: sample.renderLayer !== 2,
            uniforms: {
              uStripTex: { value: texEntry.texture },
              uMaxY: { value: maxSliceY },
              uAlphaCutout: { value: sample.renderLayer === 1 ? 0.1 : 0.01 },
              uOpacity: { value: sample.renderLayer === 2 ? 0.78 : 1.0 },
              uStripLayout: { value: texEntry.layout },
            },
          });
          mat.userData.customTexEntry = texEntry;
          texEntry.materials.add(mat);
          const m = new THREE.Mesh(geom, mat);
          if (sample.renderLayer === 2) m.renderOrder = 3;
          worldGroup.add(m);
          meshes.push(m);
          materials.push(mat);
        }
      }

      sectionMeshes.set(key, { cx, sy, cz, rev: decoded.sectionRev, meshes, materials });

      // Update mid/far heightmap cache from UP faces
      const cKey = `${cx},${cz}`;
      let lod = lodChunks.get(cKey);
      if (!lod) {
        lod = { cx, cz, mesh: null, heights: new Int32Array(256).fill(-99999), colors: new Uint32Array(256) };
        lodChunks.set(cKey, lod);
      }
      const baseY = sy * 16;
      for (const q of decoded.opaqueQuads) {
        if (q.direction !== 4) continue;
        const wy = baseY + q.plane;
        for (let dz = 0; dz < q.height; dz++) {
          for (let dx = 0; dx < q.width; dx++) {
            const idx = ((q.v + dz) << 4) | (q.u + dx);
            if (wy >= lod.heights[idx]) {
              lod.heights[idx] = wy;
              lod.colors[idx] = q.biomeColorRgb;
            }
          }
        }
      }
    },
    ingestFma2(frame) {
      const seen = new Set();
      for (const a of frame.actors) {
        if (a.restrictedBadge || a.mappedWorld === false) {
          continue;
        }
        seen.add(a.uuid);
        const slim = Boolean(a.flagBits?.slimSkin);
        let rig = actorRigs.get(a.uuid);
        if (!rig || rig.slim !== slim) {
          if (rig) disposeActorRig(rig);
          rig = createActorRig(a.uuid, slim);
          rig.currentPos.set(a.x, a.y, a.z);
          actorRigs.set(a.uuid, rig);
        }
        rig.targetPos.set(a.x, a.y, a.z);
        rig.targetYaw = -a.yawDeg * DEG2RAD;
        rig.targetHeadYaw = -a.headYawDeg * DEG2RAD;
        rig.targetPitch = (a.pitchDeg > 180 ? a.pitchDeg - 360 : a.pitchDeg) * DEG2RAD;
        rig.flags = a.flags;
        rig.motionShortId = a.motionShortId;
        rig.motionProgress = a.motionProgress;
        rig.heldItemShortId = a.heldItemShortId;
      }
      for (const [uuid, rig] of actorRigs) {
        if (!seen.has(uuid)) {
          disposeActorRig(rig);
          actorRigs.delete(uuid);
        }
      }
    },
    applyMotionEvent(msg) {
      if (!msg || !msg.actorUuid) return;
      const rig = actorRigs.get(msg.actorUuid);
      if (!rig) return;
      if (msg.op === 'STOP') {
        rig.activeMotion = null;
        rig.hitstopFrames = 0;
      } else if (msg.op === 'HITSTOP') {
        rig.hitstopFrames = Math.max(0, Number(msg.hitstopFrames || 0));
      } else if (msg.op === 'PLAY') {
        rig.activeMotion = { id: msg.motionId, speed: Number(msg.speed || 1) };
      }
    },
    updateMarkers(events = [], jukeboxes = []) {
      const keep = new Set();
      for (const ev of events) {
        const evWorld = ev.worldName || ev.world;
        if (ev.locationVisible === false || (evWorld && evWorld !== worldName)) continue;
        const key = `ev:${ev.eventId || ev.title}:${ev.x}:${ev.z}`;
        keep.add(key);
        if (!markerGroups.has(key)) {
          const grp = new THREE.Group();
          const pillarGeom = new THREE.CylinderGeometry(0.35, 0.35, 10, 8);
          const pillarMat = new THREE.MeshBasicMaterial({ color: 0xd4a23c, transparent: true, opacity: 0.72 });
          const mesh = new THREE.Mesh(pillarGeom, pillarMat);
          mesh.position.set(Number(ev.x || 0), Number(ev.y || 64) + 5, Number(ev.z || 0));
          grp.add(mesh);
          overlayGroup.add(grp);
          markerGroups.set(key, grp);
        }
      }
      for (const jb of jukeboxes) {
        const jbWorld = jb.worldName || jb.world;
        if (jbWorld && jbWorld !== worldName) continue;
        if (jb.x == null || jb.z == null) continue;
        const key = `jb:${jb.sessionId}`;
        keep.add(key);
        if (!markerGroups.has(key)) {
          const grp = new THREE.Group();
          const r = Math.max(4, Number(jb.maxRange ?? jb.radius ?? 24));
          const ringGeom = new THREE.RingGeometry(r - 0.3, r, 48);
          ringGeom.rotateX(-Math.PI / 2);
          const ringMat = new THREE.MeshBasicMaterial({
            color: 0xd4a23c,
            transparent: true,
            opacity: 0.45,
            side: THREE.DoubleSide,
          });
          const ring = new THREE.Mesh(ringGeom, ringMat);
          ring.position.set(Number(jb.x), Number(jb.y || 64) + 0.2, Number(jb.z));
          grp.add(ring);
          overlayGroup.add(grp);
          markerGroups.set(key, grp);
        }
      }
      for (const [key, grp] of markerGroups) {
        if (!keep.has(key)) {
          overlayGroup.remove(grp);
          grp.traverse((o) => {
            if (o.geometry) o.geometry.dispose();
            if (o.material) o.material.dispose();
          });
          markerGroups.delete(key);
        }
      }
    },
    focusActor(uuid) {
      const rig = actorRigs.get(uuid);
      if (!rig) return;
      controls.target.copy(rig.currentPos).add(new THREE.Vector3(0, 1.4, 0));
      camera.position.set(rig.currentPos.x + 18, rig.currentPos.y + 18, rig.currentPos.z + 18);
      controls.update();
    },
    setPov(targetUuid, mode) {
      povState = { targetUuid, mode: mode === '1P' ? '1P' : '3P' };
      controls.enabled = povState.mode !== '1P';
      updatePovCamera();
    },
    clearPov(resetCamera = true) {
      const prevUuid = povState?.targetUuid;
      povState = null;
      controls.enabled = true;
      for (const rig of actorRigs.values()) {
        const isApprox = (rig.flags & 0x0100) !== 0;
        rig.head.visible = !isApprox;
        rig.body.visible = !isApprox;
        rig.leftLeg.visible = !isApprox;
        rig.rightLeg.visible = !isApprox;
        rig.leftArm.visible = !isApprox;
      }
      if (resetCamera) {
        const rig = prevUuid ? actorRigs.get(prevUuid) : null;
        const tx = rig ? rig.currentPos.x : controls.target.x;
        const ty = rig ? rig.currentPos.y : controls.target.y;
        const tz = rig ? rig.currentPos.z : controls.target.z;
        controls.target.set(tx, ty, tz);
        camera.position.set(tx + 24, Math.max(ty + 48, 96), tz + 48);
        controls.update();
      }
    },
    getCenter() {
      const focus = getFocusPoint();
      return { x: focus.x, z: focus.z };
    },
    setCenter(x, z) {
      if (Number.isFinite(x) && Number.isFinite(z)) {
        const dx = camera.position.x - controls.target.x;
        const dz = camera.position.z - controls.target.z;
        controls.target.x = x;
        controls.target.z = z;
        camera.position.x = x + dx;
        camera.position.z = z + dz;
        controls.update();
      }
    },
    resize,
    dispose() {
      active = false;
      disposed = true;
      if (rafId) window.cancelAnimationFrame(rafId);
      for (const key of [...sectionMeshes.keys()]) disposeSectionEntry(key);
      for (const key of [...lodChunks.keys()]) disposeLodEntry(key);
      for (const rig of actorRigs.values()) disposeActorRig(rig);
      actorRigs.clear();
      for (const tex of skinTexCache.values()) tex.dispose();
      skinTexCache.clear();
      for (const entry of customTexCache.values()) {
        if (entry.ownsTexture) entry.texture.dispose();
      }
      customTexCache.clear();
      sharedCustomFallbackTex.dispose();
      for (const grp of markerGroups.values()) {
        overlayGroup.remove(grp);
        grp.traverse((o) => {
          if (o.geometry) o.geometry.dispose();
          if (o.material) o.material.dispose();
        });
      }
      markerGroups.clear();
      texArray.dispose();
      opaqueMaterial.dispose();
      cutoutMaterial.dispose();
      translucentMaterial.dispose();
      lodMaterial.dispose();
      controls.dispose();
      renderer.dispose();
    },
  };
}
