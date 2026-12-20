import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { readServerProperties } from './server-properties.mjs';

export const ALLOWED_TARGETS = Object.freeze(['slot-1', 'slot-2', 'slot-3', 'beta']);

export const SLOT_DEFS = Object.freeze({
  'slot-1': Object.freeze({ serverPort: 1123, rconPort: 25575 }),
  'slot-2': Object.freeze({ serverPort: 1124, rconPort: 25576 }),
  'slot-3': Object.freeze({ serverPort: 1125, rconPort: 25577 }),
});

const PROD_DIR_NAME = '26.2 - コピー';

function makeError(code, message) {
  const e = new Error(message);
  e.code = code;
  return e;
}

function normalizeForCompare(p) {
  let normalized = path.normalize(p);
  // 末尾セパレータを落とす (ドライブルート除く)。
  const sep = path.sep;
  if (normalized.length > sep.length && normalized.endsWith(sep)) {
    normalized = normalized.slice(0, -sep.length);
  }
  if (process.platform === 'win32') {
    normalized = normalized.toLowerCase();
  }
  return normalized;
}

function realpathOf(p) {
  try {
    return fs.realpathSync(p);
  } catch {
    return null;
  }
}

function resolveSlotsRoot(env) {
  const fromEnv = typeof env?.FUGU_VERIFY_SLOTS_ROOT === 'string'
    ? env.FUGU_VERIFY_SLOTS_ROOT.trim()
    : '';
  if (fromEnv) {
    return fromEnv;
  }
  const localAppData = typeof env?.LOCALAPPDATA === 'string' ? env.LOCALAPPDATA : '';
  return path.join(localAppData || '', 'fugu-verify');
}

function getUserProfile(env) {
  return typeof env?.USERPROFILE === 'string' && env.USERPROFILE.trim() !== ''
    ? env.USERPROFILE.trim()
    : 'C:\\Users\\12100f';
}

function envOverrideValue(env, key) {
  return typeof env?.[key] === 'string' ? env[key].trim() : '';
}

function candidateForTarget(rawTarget, env) {
  if (rawTarget === 'slot-2' || rawTarget === 'slot-3') {
    const root = resolveSlotsRoot(env ?? {});
    return { candidate: path.join(root, rawTarget), isEnvOverride: false };
  }
  if (rawTarget === 'slot-1') {
    const override = envOverrideValue(env, 'FUGU_CONSOLE_SLOT1_DIR');
    if (override) {
      return { candidate: override, isEnvOverride: true };
    }
    return {
      candidate: path.join(getUserProfile(env), 'Desktop', '26.2'),
      isEnvOverride: false,
    };
  }
  // beta
  const override = envOverrideValue(env, 'FUGU_CONSOLE_BETA_DIR');
  if (override) {
    return { candidate: override, isEnvOverride: true };
  }
  return {
    candidate: path.join(getUserProfile(env), 'Desktop', '26.2 beta'),
    isEnvOverride: false,
  };
}

export function isStrictDescendantPath(childReal, baseReal) {
  if (typeof childReal !== 'string' || childReal === ''
    || typeof baseReal !== 'string' || baseReal === '') {
    return false;
  }
  const child = path.normalize(childReal);
  const rel = path.relative(baseReal, child);
  if (rel === '' || path.isAbsolute(rel)) {
    return false;
  }
  if (rel === '..' || rel.startsWith('..' + path.sep)) {
    return false;
  }
  // 親ディレクトリをルートまで順にたどり、baseReal に到達するか二重確認する。
  let current = child;
  for (;;) {
    const parent = path.dirname(current);
    if (normalizeForCompare(parent) === normalizeForCompare(baseReal)) {
      return true;
    }
    if (parent === current) {
      return false;
    }
    current = parent;
  }
}

function statBigIntOrNull(p) {
  try {
    return fs.statSync(p, { bigint: true });
  } catch {
    return null;
  }
}

function sameFileId(p1, p2) {
  const a = statBigIntOrNull(p1);
  const b = statBigIntOrNull(p2);
  return !!a && !!b && a.ino !== 0n && b.ino !== 0n && a.dev === b.dev && a.ino === b.ino;
}

function prodCandidates(env) {
  const userProfile = getUserProfile(env);
  const list = [
    path.join(userProfile, 'Desktop', PROD_DIR_NAME),
    'C:\\Users\\12100f\\Desktop\\' + PROD_DIR_NAME,
  ];
  const testProd = envOverrideValue(env, 'FUGU_CONSOLE_TEST_PROD_DIR');
  if (testProd) {
    list.push(testProd);
  }
  return list;
}

function isProdTarget(candidate, candidateReal, env) {
  const prodNameLower = PROD_DIR_NAME.toLowerCase();
  for (const p of [candidate, candidateReal]) {
    if (typeof p === 'string' && path.basename(p).toLowerCase() === prodNameLower) {
      return true;
    }
  }
  for (const prod of prodCandidates(env)) {
    if (normalizeForCompare(candidateReal) === normalizeForCompare(prod)) {
      return true;
    }
    const prodReal = realpathOf(prod);
    if (prodReal && normalizeForCompare(prodReal) === normalizeForCompare(candidateReal)) {
      return true;
    }
    if (sameFileId(candidateReal, prod)) {
      return true;
    }
  }
  return false;
}

function crossOthersFor(rawTarget) {
  if (rawTarget === 'beta') {
    return ['slot-1', 'slot-2', 'slot-3'];
  }
  if (rawTarget === 'slot-1') {
    return ['beta', 'slot-2', 'slot-3'];
  }
  return [];
}

function checkCrossCollision(rawTarget, candidateReal, env) {
  for (const other of crossOthersFor(rawTarget)) {
    const otherCandidate = candidateForTarget(other, env).candidate;
    const otherReal = realpathOf(otherCandidate);
    if (!otherReal) {
      continue;
    }
    if (normalizeForCompare(otherReal) === normalizeForCompare(candidateReal)) {
      throw makeError('TARGET_REFUSED', 'target collides with another target');
    }
    if (sameFileId(candidateReal, otherCandidate)) {
      throw makeError('TARGET_REFUSED', 'target collides with another target');
    }
  }
}

function validateCandidateDirectory(candidate) {
  let lst;
  try {
    lst = fs.lstatSync(candidate);
  } catch {
    throw makeError('TARGET_REFUSED', 'target directory does not exist');
  }
  if (lst.isSymbolicLink()) {
    throw makeError('TARGET_REFUSED', 'target directory is a symbolic link');
  }
  if (!lst.isDirectory()) {
    throw makeError('TARGET_REFUSED', 'target is not a directory');
  }
  const candidateReal = realpathOf(candidate);
  const parentReal = realpathOf(path.dirname(candidate));
  if (!candidateReal || !parentReal) {
    throw makeError('TARGET_REFUSED', 'target directory cannot be resolved');
  }
  const expectedReal = path.join(parentReal, path.basename(candidate));
  if (normalizeForCompare(candidateReal) !== normalizeForCompare(expectedReal)) {
    throw makeError('TARGET_REFUSED', 'target realpath does not match expected path');
  }
  return candidateReal;
}

function checkEnvOverrideUnderTemp(candidateReal, env) {
  const roots = [
    os.tmpdir(),
    typeof env?.TEMP === 'string' ? env.TEMP : '',
    typeof env?.TMP === 'string' ? env.TMP : '',
    typeof env?.LOCALAPPDATA === 'string' && env.LOCALAPPDATA
      ? path.join(env.LOCALAPPDATA, 'Temp')
      : '',
  ];
  for (const root of roots) {
    if (typeof root !== 'string' || root.trim() === '') {
      continue;
    }
    const rootReal = realpathOf(root);
    if (rootReal && isStrictDescendantPath(candidateReal, rootReal)) {
      return;
    }
  }
  throw makeError('TARGET_REFUSED', 'env override target is not under a temporary directory');
}

function compareCoordTargetPath(coordTargetPath, expectedRealPath) {
  if (typeof coordTargetPath !== 'string' || coordTargetPath.trim() === '') {
    return false;
  }
  const coordReal = realpathOf(coordTargetPath);
  const coordResolved = coordReal ?? path.resolve(coordTargetPath);
  return normalizeForCompare(coordResolved) === normalizeForCompare(expectedRealPath);
}

function checkCoordSlot(rawSlot, coordStatus, expectedRealPath) {
  if (coordStatus === null || coordStatus === undefined) {
    throw makeError('COORD_UNAVAILABLE', 'coord status is unavailable');
  }
  const coordSlot = coordStatus.slots?.[rawSlot];
  if (!coordSlot || typeof coordSlot !== 'object') {
    throw makeError('TARGET_MISMATCH', 'coord slot entry is missing');
  }
  if (!compareCoordTargetPath(coordSlot.targetPath, expectedRealPath)) {
    throw makeError('TARGET_MISMATCH', 'coord targetPath does not match resolved target');
  }
  const defs = SLOT_DEFS[rawSlot];
  if (Number(coordSlot.serverPort) !== defs.serverPort || Number(coordSlot.rconPort) !== defs.rconPort) {
    throw makeError('TARGET_MISMATCH', 'coord ports do not match slot definition');
  }
  return coordSlot;
}

function checkServerPropertiesPorts(targetPath, rawSlot) {
  const defs = SLOT_DEFS[rawSlot];
  let props;
  try {
    props = readServerProperties(targetPath);
  } catch (err) {
    if (err && err.code === 'PROPERTIES_MISSING') {
      throw makeError('TARGET_MISMATCH', 'server.properties is missing under target');
    }
    throw err;
  }
  const serverPort = Number(props['server-port']);
  const rconPort = Number(props['rcon.port']);
  if (!Number.isInteger(serverPort) || serverPort !== defs.serverPort) {
    throw makeError('TARGET_MISMATCH', 'server-port does not match slot definition');
  }
  if (!Number.isInteger(rconPort) || rconPort !== defs.rconPort) {
    throw makeError('TARGET_MISMATCH', 'rcon.port does not match slot definition');
  }
  return props;
}

function parseValidPort(value) {
  if (value === undefined || value === null) {
    return null;
  }
  const s = String(value).trim();
  if (!/^\d+$/.test(s)) {
    return null;
  }
  const n = Number(s);
  return n >= 1 && n <= 65535 ? n : null;
}

function parseBetaProperties(targetPath) {
  let props;
  try {
    props = readServerProperties(targetPath);
  } catch (err) {
    if (err && err.code === 'PROPERTIES_MISSING') {
      throw makeError('TARGET_MISMATCH', 'server.properties is missing under target');
    }
    throw err;
  }
  const serverPort = parseValidPort(props?.['server-port']);
  if (serverPort === null) {
    throw makeError('TARGET_MISMATCH', 'server-port is missing or invalid');
  }
  const rconEnabled = String(props?.['enable-rcon'] ?? '').trim().toLowerCase() === 'true';
  const rconRaw = props?.['rcon.port'];
  const rconPresent = rconRaw !== undefined && rconRaw !== null && String(rconRaw).trim() !== '';
  let rconPort = null;
  if (rconEnabled) {
    rconPort = parseValidPort(rconRaw);
    if (rconPort === null || rconPort === serverPort) {
      throw makeError('TARGET_MISMATCH', 'rcon.port is missing or invalid');
    }
  } else if (rconPresent) {
    rconPort = parseValidPort(rconRaw);
    if (rconPort === null || rconPort === serverPort) {
      throw makeError('TARGET_MISMATCH', 'rcon.port is invalid');
    }
  }
  return { props, serverPort, rconPort };
}

export function resolveTarget(rawTarget, { env = process.env, coordStatus = null } = {}) {
  if (!ALLOWED_TARGETS.includes(rawTarget)) {
    throw makeError('TARGET_REFUSED', 'target slot is not allowed');
  }
  const envObj = env ?? {};
  const { candidate, isEnvOverride } = candidateForTarget(rawTarget, envObj);
  const candidateReal = validateCandidateDirectory(candidate);

  if (isEnvOverride) {
    checkEnvOverrideUnderTemp(candidateReal, envObj);
  }
  if (isProdTarget(candidate, candidateReal, envObj)) {
    throw makeError('TARGET_REFUSED', 'production target is refused');
  }
  checkCrossCollision(rawTarget, candidateReal, envObj);

  if (rawTarget === 'beta') {
    const { serverPort, rconPort } = parseBetaProperties(candidateReal);
    return {
      slot: 'beta',
      path: candidateReal,
      serverPort,
      rconPort,
      coordManaged: false,
      restartSupported: false,
    };
  }

  checkCoordSlot(rawTarget, coordStatus, candidateReal);
  checkServerPropertiesPorts(candidateReal, rawTarget);

  const defs = SLOT_DEFS[rawTarget];
  return {
    slot: rawTarget,
    path: candidateReal,
    serverPort: defs.serverPort,
    rconPort: defs.rconPort,
    coordManaged: true,
    restartSupported: rawTarget !== 'slot-1',
  };
}

export function assertTargetMatchesCoord(target, coordStatus) {
  if (!target || typeof target !== 'object') {
    throw makeError('TARGET_REFUSED', 'target is missing');
  }
  const rawSlot = target.slot;
  if (!ALLOWED_TARGETS.includes(rawSlot)) {
    throw makeError('TARGET_REFUSED', 'target slot is not allowed');
  }
  if (typeof target.path !== 'string' || target.path.trim() === '') {
    throw makeError('TARGET_REFUSED', 'target path is missing');
  }
  const env = process.env;
  const targetReal = validateCandidateDirectory(target.path);
  if (isProdTarget(target.path, targetReal, env)) {
    throw makeError('TARGET_REFUSED', 'production target is refused');
  }
  checkCrossCollision(rawSlot, targetReal, env);

  if (rawSlot === 'beta') {
    const { serverPort, rconPort } = parseBetaProperties(targetReal);
    if (target.serverPort !== undefined && Number(target.serverPort) !== serverPort) {
      throw makeError('TARGET_MISMATCH', 'target serverPort does not match server.properties');
    }
    if (target.rconPort !== undefined && target.rconPort !== null
      && (rconPort === null || Number(target.rconPort) !== rconPort)) {
      throw makeError('TARGET_MISMATCH', 'target rconPort does not match server.properties');
    }
    return true;
  }

  const defs = SLOT_DEFS[rawSlot];
  if (target.serverPort !== undefined && Number(target.serverPort) !== defs.serverPort) {
    throw makeError('TARGET_MISMATCH', 'target serverPort does not match slot definition');
  }
  if (target.rconPort !== undefined && Number(target.rconPort) !== defs.rconPort) {
    throw makeError('TARGET_MISMATCH', 'target rconPort does not match slot definition');
  }
  checkCoordSlot(rawSlot, coordStatus, targetReal);
  checkServerPropertiesPorts(targetReal, rawSlot);
  return true;
}
