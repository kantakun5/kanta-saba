// B-282 audit.mjs 単体テスト（node:test / assert strict / 一時 dataDir）
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { appendAudit, readAudit, rotateIfNeeded } from '../lib/audit.mjs';

function makeDir(t) {
  const dir = mkdtempSync(join(tmpdir(), 'fugu-audit-test-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function sample(i, at = '2026-12-19T01:02:03.000Z') {
  return { at, actor: 'local-console', actionId: 'rcon-list', phase: 'execute', params: {}, ok: true, durationMs: i, summaryJa: `件${i}` };
}

test('appendAudit: 追記され readAudit で新しい順に読める', (t) => {
  const dir = makeDir(t);
  appendAudit(dir, sample(1));
  appendAudit(dir, sample(2));
  appendAudit(dir, sample(3));
  const entries = readAudit(dir);
  assert.equal(entries.length, 3);
  assert.deepEqual(entries.map((e) => e.durationMs), [3, 2, 1]);
  assert.equal(entries[0].summaryJa, '件3');
});

test('appendAudit: dataDir が無ければ作成される', (t) => {
  const base = makeDir(t);
  const dir = join(base, 'nested', 'console');
  appendAudit(dir, sample(1));
  assert.ok(existsSync(join(dir, 'audit-20261219.jsonl')));
  assert.equal(readAudit(dir).length, 1);
});

test('readAudit: limit は 1..2000 にクランプされる', (t) => {
  const dir = makeDir(t);
  for (let i = 0; i < 5; i += 1) appendAudit(dir, sample(i));
  assert.equal(readAudit(dir, { limit: 0 }).length, 1);
  assert.equal(readAudit(dir, { limit: -10 }).length, 1);
  assert.equal(readAudit(dir, { limit: 2 }).length, 2);
  assert.equal(readAudit(dir, { limit: 99999 }).length, 5);
  assert.equal(readAudit(dir).length, 5);
});

test('readAudit: 存在しない dataDir は空配列', () => {
  assert.deepEqual(readAudit(join(tmpdir(), 'fugu-no-such-dir-xyz-12345')), []);
});

test('rotateIfNeeded: 小さい maxBytes で世代ローテーションする', (t) => {
  const dir = makeDir(t);
  const file = join(dir, 'audit-20261219.jsonl');
  writeFileSync(file, `${'x'.repeat(200)}\n`, 'utf8');
  rotateIfNeeded(file, { maxBytes: 100, maxGenerations: 3 });
  assert.ok(!existsSync(file));
  assert.ok(existsSync(join(dir, 'audit-20261219.1.jsonl')));

  // 2回目: .1 -> .2
  writeFileSync(file, `${'y'.repeat(200)}\n`, 'utf8');
  rotateIfNeeded(file, { maxBytes: 100, maxGenerations: 3 });
  assert.ok(existsSync(join(dir, 'audit-20261219.2.jsonl')));
  assert.ok(existsSync(join(dir, 'audit-20261219.1.jsonl')));

  // 4回目で .3 まで進み、5回目で最古（.3の旧内容）は消える
  writeFileSync(join(dir, 'audit-20261219.3.jsonl'), 'oldest\n', 'utf8');
  writeFileSync(file, `${'z'.repeat(200)}\n`, 'utf8');
  rotateIfNeeded(file, { maxBytes: 100, maxGenerations: 3 });
  const gen3 = readFileSync(join(dir, 'audit-20261219.3.jsonl'), 'utf8');
  const gen2 = readFileSync(join(dir, 'audit-20261219.2.jsonl'), 'utf8');
  const gen1 = readFileSync(join(dir, 'audit-20261219.1.jsonl'), 'utf8');
  assert.ok(!gen3.includes('oldest'));
  assert.ok(gen3.includes('x'));
  assert.ok(gen2.includes('y'));
  assert.ok(gen1.includes('z'));
});

test('rotateIfNeeded: 上限以下なら何もしない／無いファイルでも例外なし', (t) => {
  const dir = makeDir(t);
  const file = join(dir, 'audit-20261219.jsonl');
  writeFileSync(file, 'small\n', 'utf8');
  rotateIfNeeded(file, { maxBytes: 1024 });
  assert.equal(readFileSync(file, 'utf8'), 'small\n');
  rotateIfNeeded(join(dir, 'audit-20990101.jsonl'), { maxBytes: 1 });
  assert.ok(!existsSync(join(dir, 'audit-20990101.1.jsonl')));
});

test('readAudit: ローテーション世代も新しい順に含む', (t) => {
  const dir = makeDir(t);
  writeFileSync(join(dir, 'audit-20261219.jsonl'), `${JSON.stringify(sample(30))}\n${JSON.stringify(sample(31))}\n`, 'utf8');
  writeFileSync(join(dir, 'audit-20261219.1.jsonl'), `${JSON.stringify(sample(20))}\n`, 'utf8');
  writeFileSync(join(dir, 'audit-20261218.jsonl'), `${JSON.stringify(sample(10, '2026-12-18T01:02:03.000Z'))}\n`, 'utf8');
  const entries = readAudit(dir, { limit: 10 });
  assert.deepEqual(entries.map((e) => e.durationMs), [31, 30, 20, 10]);
});

test('appendAudit: 破損行があっても読み飛ばす', (t) => {
  const dir = makeDir(t);
  appendAudit(dir, sample(1));
  // 人為的に壊れた行を足す
  writeFileSync(join(dir, 'audit-20261219.jsonl'), `${readFileSync(join(dir, 'audit-20261219.jsonl'), 'utf8')}not-json\n`, 'utf8');
  appendAudit(dir, sample(2));
  const entries = readAudit(dir);
  assert.deepEqual(entries.map((e) => e.durationMs), [2, 1]);
});
