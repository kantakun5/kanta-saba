import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  SLOT_DEFS,
  resolveTarget,
  assertTargetMatchesCoord,
} from '../lib/target.mjs';

function writeProps(dir, { serverPort, rconPort, enableRcon = 'true' }) {
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(
    path.join(dir, 'server.properties'),
    [
      `server-port=${serverPort}`,
      `rcon.port=${rconPort}`,
      `enable-rcon=${enableRcon}`,
      'rcon.password=test-password-value',
      '',
    ].join('\n'),
    'utf8',
  );
}

function makeRoot(t, prefix = 'fugu-target-test-') {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), prefix));
  t.after(() => {
    fs.rmSync(root, { recursive: true, force: true });
  });
  return root;
}

function coordFor(slot, targetPath, overrides = {}) {
  const defs = SLOT_DEFS[slot];
  return {
    slots: {
      [slot]: {
        targetPath,
        serverPort: defs.serverPort,
        rconPort: defs.rconPort,
        ...overrides,
      },
    },
  };
}

function assertCode(code) {
  return (err) => err instanceof Error && err.code === code;
}

test('SLOT_DEFS が slot-2 / slot-3 のポート定義である', () => {
  assert.deepEqual(SLOT_DEFS['slot-2'], { serverPort: 1124, rconPort: 25576 });
  assert.deepEqual(SLOT_DEFS['slot-3'], { serverPort: 1125, rconPort: 25577 });
});

test('slot-2 を解決できる', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-2');
  writeProps(slotPath, { serverPort: 1124, rconPort: 25576 });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  const coordStatus = coordFor('slot-2', slotPath);
  const target = resolveTarget('slot-2', { env, coordStatus });
  assert.equal(target.slot, 'slot-2');
  assert.equal(target.serverPort, 1124);
  assert.equal(target.rconPort, 25576);
  assert.equal(target.path, fs.realpathSync(slotPath));
});

test('slot-3 を解決できる', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-3');
  writeProps(slotPath, { serverPort: 1125, rconPort: 25577 });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  const coordStatus = coordFor('slot-3', slotPath);
  const target = resolveTarget('slot-3', { env, coordStatus });
  assert.equal(target.slot, 'slot-3');
  assert.equal(target.serverPort, 1125);
  assert.equal(target.rconPort, 25577);
});

test('FUGU_VERIFY_SLOTS_ROOT 未設定時は LOCALAPPDATA 配下へフォールバックする', (t) => {
  const localAppData = makeRoot(t);
  const root = path.join(localAppData, 'fugu-verify');
  const slotPath = path.join(root, 'slot-2');
  writeProps(slotPath, { serverPort: 1124, rconPort: 25576 });
  const env = { LOCALAPPDATA: localAppData };
  delete env.FUGU_VERIFY_SLOTS_ROOT;
  const coordStatus = coordFor('slot-2', slotPath);
  const target = resolveTarget('slot-2', { env, coordStatus });
  assert.equal(target.slot, 'slot-2');
});

test('slot-1・不明・パストラバーサル等は TARGET_REFUSED', (t) => {
  const root = makeRoot(t);
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  const badSlots = [
    'slot-1',
    'slot-9',
    '',
    '..',
    '../slot-2',
    'slot-2/../slot-3',
    path.join(root, 'slot-2'),
    'SLOT-2',
    null,
    undefined,
    42,
  ];
  for (const bad of badSlots) {
    assert.throws(
      () => resolveTarget(bad, { env, coordStatus: {} }),
      assertCode('TARGET_REFUSED'),
      `slot=${String(bad)}`,
    );
  }
});

test('対象ディレクトリが存在しなければ TARGET_REFUSED', (t) => {
  const root = makeRoot(t);
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus: coordFor('slot-2', path.join(root, 'slot-2')) }),
    assertCode('TARGET_REFUSED'),
  );
});

test('coordStatus が null なら COORD_UNAVAILABLE', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-2');
  writeProps(slotPath, { serverPort: 1124, rconPort: 25576 });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus: null }),
    assertCode('COORD_UNAVAILABLE'),
  );
  assert.throws(
    () => resolveTarget('slot-2', { env }),
    assertCode('COORD_UNAVAILABLE'),
  );
});

test('coord に対応スロットが無ければ TARGET_MISMATCH', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-2');
  writeProps(slotPath, { serverPort: 1124, rconPort: 25576 });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus: { slots: {} } }),
    assertCode('TARGET_MISMATCH'),
  );
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus: { slots: { 'slot-2': {} } } }),
    assertCode('TARGET_MISMATCH'),
  );
});

test('coord targetPath が不一致なら TARGET_MISMATCH', (t) => {
  const root = makeRoot(t);
  const slot2Path = path.join(root, 'slot-2');
  const slot3Path = path.join(root, 'slot-3');
  writeProps(slot2Path, { serverPort: 1124, rconPort: 25576 });
  writeProps(slot3Path, { serverPort: 1125, rconPort: 25577 });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  const coordStatus = coordFor('slot-2', slot3Path);
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus }),
    assertCode('TARGET_MISMATCH'),
  );
});

test('coord ポートが SLOT_DEFS と不一致なら TARGET_MISMATCH', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-2');
  writeProps(slotPath, { serverPort: 1124, rconPort: 25576 });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus: coordFor('slot-2', slotPath, { serverPort: 9999 }) }),
    assertCode('TARGET_MISMATCH'),
  );
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus: coordFor('slot-2', slotPath, { rconPort: 9999 }) }),
    assertCode('TARGET_MISMATCH'),
  );
});

test('server.properties の server-port 不一致なら TARGET_MISMATCH', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-2');
  writeProps(slotPath, { serverPort: 1125, rconPort: 25576 });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus: coordFor('slot-2', slotPath) }),
    assertCode('TARGET_MISMATCH'),
  );
});

test('server.properties の rcon.port 不一致なら TARGET_MISMATCH (enable-rcon=false でも)', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-2');
  writeProps(slotPath, { serverPort: 1124, rconPort: 25577, enableRcon: 'false' });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus: coordFor('slot-2', slotPath) }),
    assertCode('TARGET_MISMATCH'),
  );
});

test('enable-rcon=false でもポート一致なら解決できる', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-3');
  writeProps(slotPath, { serverPort: 1125, rconPort: 25577, enableRcon: 'false' });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  const target = resolveTarget('slot-3', { env, coordStatus: coordFor('slot-3', slotPath) });
  assert.equal(target.slot, 'slot-3');
});

test('server.properties が無ければ TARGET_MISMATCH', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-2');
  fs.mkdirSync(slotPath, { recursive: true });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus: coordFor('slot-2', slotPath) }),
    assertCode('TARGET_MISMATCH'),
  );
});

test('シンボリックリンク/ジャンクションは TARGET_REFUSED', (t) => {
  const root = makeRoot(t);
  const realDir = path.join(root, 'real-slot2');
  writeProps(realDir, { serverPort: 1124, rconPort: 25576 });
  const slotsRoot = path.join(root, 'slots');
  fs.mkdirSync(slotsRoot, { recursive: true });
  const linkPath = path.join(slotsRoot, 'slot-2');
  try {
    fs.symlinkSync(realDir, linkPath, 'junction');
  } catch {
    t.skip('symlink/junction の作成権限が無く検証できません');
    return;
  }
  t.after(() => {
    try {
      fs.rmSync(linkPath, { recursive: false, force: true });
    } catch {
      // ignore
    }
  });
  const env = { FUGU_VERIFY_SLOTS_ROOT: slotsRoot, LOCALAPPDATA: root };
  const coordStatus = coordFor('slot-2', linkPath);
  assert.throws(
    () => resolveTarget('slot-2', { env, coordStatus }),
    assertCode('TARGET_REFUSED'),
  );
});

test('assertTargetMatchesCoord が成功・不一致・coord 無しを検証する', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-2');
  writeProps(slotPath, { serverPort: 1124, rconPort: 25576 });
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  const coordStatus = coordFor('slot-2', slotPath);
  const target = resolveTarget('slot-2', { env, coordStatus });
  assert.equal(assertTargetMatchesCoord(target, coordStatus), true);
  assert.throws(
    () => assertTargetMatchesCoord(target, null),
    assertCode('COORD_UNAVAILABLE'),
  );
  assert.throws(
    () => assertTargetMatchesCoord(target, coordFor('slot-2', slotPath, { rconPort: 1 })),
    assertCode('TARGET_MISMATCH'),
  );
  assert.throws(
    () => assertTargetMatchesCoord({ ...target, slot: 'slot-1' }, coordStatus),
    assertCode('TARGET_REFUSED'),
  );
});

if (process.platform === 'win32') {
  test('Windows では coord targetPath の大文字小文字差を許容する', (t) => {
    const root = makeRoot(t);
    const slotPath = path.join(root, 'slot-2');
    writeProps(slotPath, { serverPort: 1124, rconPort: 25576 });
    const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
    const coordStatus = coordFor('slot-2', slotPath.toUpperCase());
    const target = resolveTarget('slot-2', { env, coordStatus });
    assert.equal(target.slot, 'slot-2');
  });
}
