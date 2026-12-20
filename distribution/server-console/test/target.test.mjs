import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  SLOT_DEFS,
  ALLOWED_TARGETS,
  resolveTarget,
  assertTargetMatchesCoord,
} from '../lib/target.mjs';
import * as targetModule from '../lib/target.mjs';

const isStrictDescendantPath = targetModule.isStrictDescendantPath;

function writeProps(dir, {
  serverPort,
  rconPort,
  enableRcon = 'true',
  omitRconPort = false,
  omitServerPort = false,
} = {}) {
  fs.mkdirSync(dir, { recursive: true });
  const lines = [];
  if (!omitServerPort) lines.push(`server-port=${serverPort}`);
  if (!omitRconPort) lines.push(`rcon.port=${rconPort}`);
  if (enableRcon !== null) lines.push(`enable-rcon=${enableRcon}`);
  lines.push('rcon.password=test-password-value', '');
  fs.writeFileSync(
    path.join(dir, 'server.properties'),
    lines.join('\n'),
    'utf8',
  );
}

// slot-1 / beta 用の一時フォルダ env（USERPROFILE/TEMP はテストルートへ固定し実環境に触れない）
function consoleEnv(root, overrides = {}) {
  return {
    TEMP: os.tmpdir(),
    TMP: os.tmpdir(),
    LOCALAPPDATA: path.join(os.tmpdir(), 'fugu-console-test-localappdata'),
    USERPROFILE: root,
    ...overrides,
  };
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

test('SLOT_DEFS が slot-1 / slot-2 / slot-3 のポート定義であり、ALLOWED_TARGETS が 4 件である', () => {
  assert.deepEqual(SLOT_DEFS['slot-1'], { serverPort: 1123, rconPort: 25575 });
  assert.deepEqual(SLOT_DEFS['slot-2'], { serverPort: 1124, rconPort: 25576 });
  assert.deepEqual(SLOT_DEFS['slot-3'], { serverPort: 1125, rconPort: 25577 });
  assert.deepEqual([...ALLOWED_TARGETS], ['slot-1', 'slot-2', 'slot-3', 'beta']);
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

test('slot-1 を解決できる（coordManaged:true / restartSupported:false）', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-1');
  writeProps(slotPath, { serverPort: 1123, rconPort: 25575 });
  const env = consoleEnv(root, { FUGU_CONSOLE_SLOT1_DIR: slotPath });
  const coordStatus = coordFor('slot-1', slotPath);
  const target = resolveTarget('slot-1', { env, coordStatus });
  assert.equal(target.slot, 'slot-1');
  assert.equal(target.serverPort, 1123);
  assert.equal(target.rconPort, 25575);
  assert.equal(target.path, fs.realpathSync(slotPath));
  assert.equal(target.coordManaged, true);
  assert.equal(target.restartSupported, false);
});

test('slot-1 のポート不一致は TARGET_MISMATCH', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-1');
  writeProps(slotPath, { serverPort: 1124, rconPort: 25575 });
  const env = consoleEnv(root, { FUGU_CONSOLE_SLOT1_DIR: slotPath });
  assert.throws(
    () => resolveTarget('slot-1', { env, coordStatus: coordFor('slot-1', slotPath) }),
    assertCode('TARGET_MISMATCH'),
  );

  const slotPath2 = path.join(root, 'slot-1b');
  writeProps(slotPath2, { serverPort: 1123, rconPort: 25576 });
  const env2 = consoleEnv(root, { FUGU_CONSOLE_SLOT1_DIR: slotPath2 });
  assert.throws(
    () => resolveTarget('slot-1', { env: env2, coordStatus: coordFor('slot-1', slotPath2) }),
    assertCode('TARGET_MISMATCH'),
  );
});

test('slot-1 は coordStatus が無ければ COORD_UNAVAILABLE', (t) => {
  const root = makeRoot(t);
  const slotPath = path.join(root, 'slot-1');
  writeProps(slotPath, { serverPort: 1123, rconPort: 25575 });
  const env = consoleEnv(root, { FUGU_CONSOLE_SLOT1_DIR: slotPath });
  assert.throws(
    () => resolveTarget('slot-1', { env, coordStatus: null }),
    assertCode('COORD_UNAVAILABLE'),
  );
});

test('beta を解決できる（coordStatus:null でも / coordManaged:false / restartSupported:false）', (t) => {
  const root = makeRoot(t);
  const betaPath = path.join(root, 'beta');
  writeProps(betaPath, { serverPort: 25565, rconPort: 25578, enableRcon: 'true' });
  const env = consoleEnv(root, { FUGU_CONSOLE_BETA_DIR: betaPath });
  const target = resolveTarget('beta', { env, coordStatus: null });
  assert.equal(target.slot, 'beta');
  assert.equal(target.serverPort, 25565);
  assert.equal(target.rconPort, 25578);
  assert.equal(target.path, fs.realpathSync(betaPath));
  assert.equal(target.coordManaged, false);
  assert.equal(target.restartSupported, false);
  // coordStatus を渡しても照合されず解決できる
  const target2 = resolveTarget('beta', { env, coordStatus: { slots: {} } });
  assert.equal(target2.slot, 'beta');
});

test('beta: RCON 無効かつ rcon.port 未記載なら rconPort:null で解決できる', (t) => {
  const root = makeRoot(t);
  const betaPath = path.join(root, 'beta');
  writeProps(betaPath, { serverPort: 25565, enableRcon: 'false', omitRconPort: true });
  const env = consoleEnv(root, { FUGU_CONSOLE_BETA_DIR: betaPath });
  const target = resolveTarget('beta', { env, coordStatus: null });
  assert.equal(target.slot, 'beta');
  assert.equal(target.serverPort, 25565);
  assert.equal(target.rconPort, null);
});

test('beta: RCON 有効で rcon.port 欠落・server-port 同値・範囲外なら TARGET_MISMATCH', (t) => {
  const root = makeRoot(t);
  const cases = [
    { serverPort: 25565, omitRconPort: true, enableRcon: 'true' },
    { serverPort: 25565, rconPort: 25565, enableRcon: 'true' },
    { serverPort: 25565, rconPort: 70000, enableRcon: 'true' },
    { serverPort: 25565, rconPort: 70000, enableRcon: 'false' },
    { omitServerPort: true, rconPort: 25578, enableRcon: 'true' },
    { serverPort: 0, rconPort: 25578, enableRcon: 'true' },
  ];
  cases.forEach((props, i) => {
    const betaPath = path.join(root, `beta-${i}`);
    writeProps(betaPath, props);
    const env = consoleEnv(root, { FUGU_CONSOLE_BETA_DIR: betaPath });
    assert.throws(
      () => resolveTarget('beta', { env, coordStatus: null }),
      assertCode('TARGET_MISMATCH'),
      `case=${i} ${JSON.stringify(props)}`,
    );
  });
});

test('一時フォルダ外の FUGU_CONSOLE_SLOT1_DIR / FUGU_CONSOLE_BETA_DIR は TARGET_REFUSED', (t) => {
  const root = makeRoot(t);
  const outsideDirs = [
    'C:\\Windows',
    path.join('C:\\', 'fugu-b315-nonexistent-outside-temp'),
  ];
  for (const outside of outsideDirs) {
    const envBeta = consoleEnv(root, { FUGU_CONSOLE_BETA_DIR: outside });
    assert.throws(
      () => resolveTarget('beta', { env: envBeta, coordStatus: null }),
      assertCode('TARGET_REFUSED'),
      `beta dir=${outside}`,
    );
    const envSlot1 = consoleEnv(root, { FUGU_CONSOLE_SLOT1_DIR: outside });
    const coordStatus = {
      slots: {
        'slot-1': { targetPath: outside, serverPort: 1123, rconPort: 25575 },
      },
    };
    assert.throws(
      () => resolveTarget('slot-1', { env: envSlot1, coordStatus }),
      assertCode('TARGET_REFUSED'),
      `slot-1 dir=${outside}`,
    );
  }
});

test('isStrictDescendantPath の境界（Temp\\opencode-evil は false / 子孫は true）', () => {
  assert.equal(
    typeof isStrictDescendantPath,
    'function',
    'lib/target.mjs が isStrictDescendantPath を export する',
  );
  const baseReal = path.join(fs.realpathSync(os.tmpdir()), 'opencode');
  const evilReal = path.join(fs.realpathSync(os.tmpdir()), 'opencode-evil');
  assert.equal(isStrictDescendantPath(path.join(baseReal, 'sub'), baseReal), true);
  assert.equal(isStrictDescendantPath(path.join(baseReal, 'sub', 'deep'), baseReal), true);
  assert.equal(isStrictDescendantPath(evilReal, baseReal), false);
  assert.equal(isStrictDescendantPath(baseReal, baseReal), false, '厳密子孫のため同一パスは false');
  assert.equal(isStrictDescendantPath(path.dirname(baseReal), baseReal), false);
  assert.equal(isStrictDescendantPath(path.join(path.dirname(baseReal), 'other'), baseReal), false);
});

test('本番ダミーフォルダ（同一パス・ジャンクション別名）は FUGU_CONSOLE_BETA_DIR 指定でも TARGET_REFUSED', (t) => {
  const root = makeRoot(t);
  const prodDummy = path.join(root, '26.2 - コピー');
  writeProps(prodDummy, { serverPort: 25565, rconPort: 25578, enableRcon: 'true' });
  const envSame = consoleEnv(root, {
    FUGU_CONSOLE_BETA_DIR: prodDummy,
    FUGU_CONSOLE_TEST_PROD_DIR: prodDummy,
  });
  assert.throws(
    () => resolveTarget('beta', { env: envSame, coordStatus: null }),
    assertCode('TARGET_REFUSED'),
    '同一パス（dev/ino 一致）',
  );

  const aliasPath = path.join(root, 'prod-alias');
  let aliasCreated = false;
  try {
    fs.symlinkSync(prodDummy, aliasPath, 'junction');
    aliasCreated = true;
  } catch {
    aliasCreated = false;
  }
  if (aliasCreated) {
    t.after(() => {
      try {
        fs.rmSync(aliasPath, { recursive: false, force: true });
      } catch {
        // ignore
      }
    });
    const envAlias = consoleEnv(root, {
      FUGU_CONSOLE_BETA_DIR: aliasPath,
      FUGU_CONSOLE_TEST_PROD_DIR: prodDummy,
    });
    assert.throws(
      () => resolveTarget('beta', { env: envAlias, coordStatus: null }),
      assertCode('TARGET_REFUSED'),
      'ジャンクション別名（dev/ino 一致）',
    );
  }
});

test('slot-1 と beta に同一フォルダを指定するクロス衝突は TARGET_REFUSED', (t) => {
  const root = makeRoot(t);
  const sharedPath = path.join(root, 'shared-target');
  // slot-1 としても beta としてもポート条件を満たす値にし、衝突判定だけを検証対象にする
  writeProps(sharedPath, { serverPort: 1123, rconPort: 25575, enableRcon: 'true' });
  const env = consoleEnv(root, {
    FUGU_CONSOLE_SLOT1_DIR: sharedPath,
    FUGU_CONSOLE_BETA_DIR: sharedPath,
  });
  assert.throws(
    () => resolveTarget('beta', { env, coordStatus: null }),
    assertCode('TARGET_REFUSED'),
    'beta 解決時',
  );
  assert.throws(
    () => resolveTarget('slot-1', { env, coordStatus: coordFor('slot-1', sharedPath) }),
    assertCode('TARGET_REFUSED'),
    'slot-1 解決時',
  );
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

test('prod・production・本番名・大文字・不明・パストラバーサル等は TARGET_REFUSED', (t) => {
  const root = makeRoot(t);
  const env = { FUGU_VERIFY_SLOTS_ROOT: root, LOCALAPPDATA: root };
  const badSlots = [
    'prod',
    'production',
    '26.2 - コピー',
    'SLOT-1',
    'BETA',
    'slot-9',
    'slot-99',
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
  // slot-1 は許可トークンになったため、slot-2 の実体・coord では不一致（TARGET_MISMATCH）
  assert.throws(
    () => assertTargetMatchesCoord({ ...target, slot: 'slot-1' }, coordStatus),
    assertCode('TARGET_MISMATCH'),
  );
});

test('assertTargetMatchesCoord: beta は coordStatus:null でも true、slot-1 は coord 照合する', (t) => {
  const root = makeRoot(t);

  const betaPath = path.join(root, 'beta');
  writeProps(betaPath, { serverPort: 25565, rconPort: 25578, enableRcon: 'true' });
  const betaEnv = consoleEnv(root, { FUGU_CONSOLE_BETA_DIR: betaPath });
  const betaTarget = resolveTarget('beta', { env: betaEnv, coordStatus: null });
  assert.equal(assertTargetMatchesCoord(betaTarget, null), true);
  assert.equal(assertTargetMatchesCoord(betaTarget, { slots: {} }), true);

  const slot1Path = path.join(root, 'slot-1');
  writeProps(slot1Path, { serverPort: 1123, rconPort: 25575 });
  const slot1Env = consoleEnv(root, { FUGU_CONSOLE_SLOT1_DIR: slot1Path });
  const slot1Coord = coordFor('slot-1', slot1Path);
  const slot1Target = resolveTarget('slot-1', { env: slot1Env, coordStatus: slot1Coord });
  assert.equal(assertTargetMatchesCoord(slot1Target, slot1Coord), true);
  assert.throws(
    () => assertTargetMatchesCoord(slot1Target, null),
    assertCode('COORD_UNAVAILABLE'),
  );
  assert.throws(
    () => assertTargetMatchesCoord(slot1Target, coordFor('slot-1', slot1Path, { serverPort: 9999 })),
    assertCode('TARGET_MISMATCH'),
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
