import fs from 'node:fs';
import path from 'node:path';

export function parseServerProperties(text) {
  const result = {};
  if (typeof text !== 'string') {
    return result;
  }
  const lines = text.split(/\r?\n/);
  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (line === '') {
      continue;
    }
    if (line.startsWith('#') || line.startsWith('!')) {
      continue;
    }
    const eqIndex = line.indexOf('=');
    const colonIndex = line.indexOf(':');
    let sepIndex = -1;
    if (eqIndex === -1) {
      sepIndex = colonIndex;
    } else if (colonIndex === -1) {
      sepIndex = eqIndex;
    } else {
      sepIndex = Math.min(eqIndex, colonIndex);
    }
    if (sepIndex === -1) {
      result[line] = '';
      continue;
    }
    const key = line.slice(0, sepIndex).trim();
    const value = line.slice(sepIndex + 1).trim();
    if (key === '') {
      continue;
    }
    result[key] = value;
  }
  return result;
}

export function readServerProperties(targetPath) {
  const filePath = path.join(targetPath, 'server.properties');
  let text;
  try {
    text = fs.readFileSync(filePath, 'utf8');
  } catch (err) {
    if (err && (err.code === 'ENOENT' || err.code === 'ENOTDIR' || err.code === 'EISDIR')) {
      const e = new Error('server.properties not found under target');
      e.code = 'PROPERTIES_MISSING';
      throw e;
    }
    throw err;
  }
  return parseServerProperties(text);
}
