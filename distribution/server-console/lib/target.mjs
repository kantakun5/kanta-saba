import fs from 'node:fs';
import path from 'node:path';
import { readServerProperties } from './server-properties.mjs';

export const SLOT_DEFS = Object.freeze({
  'slot-2': Object.freeze({ serverPort: 1124, rconPort: 25576 }),
  'slot-3': Object.freeze({ serverPort: 1125, rconPort: 25577 }),
});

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

export function resolveTarget(rawSlot, { env = process.env, coordStatus = null } = {}) {
  if (rawSlot !== 'slot-2' && rawSlot !== 'slot-3') {
    throw makeError('TARGET_REFUSED', 'target slot is not allowed');
  }

  const root = resolveSlotsRoot(env ?? {});
  const candidate = path.join(root, rawSlot);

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
  const rootReal = realpathOf(root);
  if (!candidateReal || !rootReal) {
    throw makeError('TARGET_REFUSED', 'target directory cannot be resolved');
  }
  const expectedReal = path.join(rootReal, rawSlot);
  if (normalizeForCompare(candidateReal) !== normalizeForCompare(expectedReal)) {
    throw makeError('TARGET_REFUSED', 'target realpath does not match expected slot path');
  }

  checkCoordSlot(rawSlot, coordStatus, candidateReal);
  checkServerPropertiesPorts(candidateReal, rawSlot);

  const defs = SLOT_DEFS[rawSlot];
  return {
    slot: rawSlot,
    path: candidateReal,
    serverPort: defs.serverPort,
    rconPort: defs.rconPort,
  };
}

export function assertTargetMatchesCoord(target, coordStatus) {
  if (!target || typeof target !== 'object') {
    throw makeError('TARGET_REFUSED', 'target is missing');
  }
  const rawSlot = target.slot;
  if (rawSlot !== 'slot-2' && rawSlot !== 'slot-3') {
    throw makeError('TARGET_REFUSED', 'target slot is not allowed');
  }
  const defs = SLOT_DEFS[rawSlot];
  if (target.serverPort !== undefined && Number(target.serverPort) !== defs.serverPort) {
    throw makeError('TARGET_MISMATCH', 'target serverPort does not match slot definition');
  }
  if (target.rconPort !== undefined && Number(target.rconPort) !== defs.rconPort) {
    throw makeError('TARGET_MISMATCH', 'target rconPort does not match slot definition');
  }
  if (typeof target.path !== 'string' || target.path.trim() === '') {
    throw makeError('TARGET_REFUSED', 'target path is missing');
  }
  const targetReal = realpathOf(target.path);
  if (!targetReal) {
    throw makeError('TARGET_REFUSED', 'target directory does not exist');
  }
  checkCoordSlot(rawSlot, coordStatus, targetReal);
  checkServerPropertiesPorts(targetReal, rawSlot);
  return true;
}
