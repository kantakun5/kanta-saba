import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createLogTail } from '../lib/log-tail.mjs';
import { createLogParser } from '../lib/log-parser.mjs';

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function waitFor(condition, timeoutMs = 4000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (condition()) return;
    await sleep(20);
  }
  assert.fail('waitFor timed out');
}

function makeTempDir(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fugu-log-tail-'));
  t.after(() => {
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return dir;
}

function collect() {
  const calls = [];
  return {
    calls,
    onRecords(records, meta) {
      calls.push({ records, meta });
    },
    allRecords() {
      return calls.flatMap((call) => call.records);
    },
  };
}

const INFO = (n) => `[12:00:0${n}] [Server thread/INFO]: [FuguCore] line-${n}\n`;
const bulkLine = (i) =>
  `[12:00:00] [Server thread/INFO]: [FuguCore] bulk-${i}\n`;

test('initial read delivers last lines with initial:true (last line pending until next line)', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1) + INFO(2) + INFO(3), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  assert.equal(tail.isStarted(), false);
  tail.start();
  assert.equal(tail.isStarted(), true);
  await waitFor(() => sink.calls.length >= 1);
  const first = sink.calls[0];
  assert.equal(first.meta.initial, true);
  assert.equal(first.meta.reset, false);
  // line-3 is still pending in the parser; it is delivered once line-4 arrives.
  assert.equal(first.records.length, 2);
  fs.appendFileSync(file, INFO(4), 'utf8');
  await waitFor(() => sink.allRecords().length >= 3);
  assert.match(sink.allRecords()[2].message, /line-3/);
});

test('initialLines limits the initial read to the tail', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1) + INFO(2) + INFO(3) + INFO(4), 'utf8');
  const sink = collect();
  const tail = createLogTail({
    filePath: file,
    initialLines: 2,
    pollMs: 20,
    onRecords: sink.onRecords,
  });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.calls.length >= 1);
  assert.match(sink.calls[0].records[0].message, /line-3/);
  fs.appendFileSync(file, INFO(5), 'utf8');
  await waitFor(() =>
    sink.allRecords().some((record) => /line-4/.test(record.message)),
  );
});

test('initial read of a large file starts at the tail without losing the boundary line', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  let content = '';
  for (let i = 1; i <= 600; i += 1) content += bulkLine(i);
  fs.writeFileSync(file, content, 'utf8');
  const sink = collect();
  const tail = createLogTail({
    filePath: file,
    initialLines: 500,
    pollMs: 20,
    onRecords: sink.onRecords,
  });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.calls.length >= 1);
  const records = sink.calls[0].records;
  assert.equal(records.length, 499);
  assert.match(records[0].message, /bulk-101/);
  assert.match(records[records.length - 1].message, /bulk-599/);
  fs.appendFileSync(file, bulkLine(601), 'utf8');
  await waitFor(() =>
    sink.allRecords().some((record) => /bulk-600/.test(record.message)),
  );
});

test('missing file at start is waited on without crashing', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await sleep(120);
  assert.equal(sink.calls.length, 0);
  fs.writeFileSync(file, INFO(1) + INFO(2), 'utf8');
  await waitFor(() => sink.allRecords().length >= 1);
  assert.equal(sink.calls[0].meta.initial, true);
});

test('appended lines are delivered incrementally', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1) + INFO(2), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.allRecords().length >= 1);
  fs.appendFileSync(file, INFO(3) + INFO(4), 'utf8');
  await waitFor(() => sink.allRecords().length >= 3);
  const later = sink.calls.slice(1);
  assert.ok(later.every((call) => call.meta.initial === false));
  assert.ok(later.every((call) => call.meta.reset === false));
  const messages = sink.allRecords().map((record) => record.message);
  assert.match(messages[2], /line-3/);
});

test('partial line is buffered until its newline arrives', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1) + INFO(2), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.allRecords().length >= 1);
  fs.appendFileSync(file, '[12:00:09] [Server thread/INFO]: [FuguCore] part', 'utf8');
  await sleep(150);
  assert.equal(sink.allRecords().length, 1);
  fs.appendFileSync(file, 'ial-done\n' + INFO(3), 'utf8');
  await waitFor(() =>
    sink.allRecords().some((record) => /partial-done/.test(record.message)),
  );
});

test('exception blocks arrive as single records via tail', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(
    file,
    '[12:00:00] [Server thread/ERROR]: [FuguCore] save failed\n' +
      'java.sql.SQLException: database is locked\n' +
      '\tat dev.fugu.Store.save(Store.java:42)\n' +
      '[12:00:01] [Server thread/INFO]: [FuguCore] recovered\n',
    'utf8',
  );
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.allRecords().length >= 1);
  const [record] = sink.allRecords();
  assert.equal(record.level, 'ERROR');
  assert.equal(record.exceptionClass, 'java.sql.SQLException');
  assert.equal(record.stack.length, 2);
});

test('exception spanning polls is one record with the single-batch fingerprint', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1) + INFO(2), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.allRecords().length >= 1);

  const errorLine =
    '[12:00:05] [Server thread/ERROR]: [FuguCore] save failed\n';
  const headerLine = 'java.sql.SQLException: database is locked\n';
  const frameLine = '\tat dev.fugu.Store.save(Store.java:42)\n';
  const recoveredLine =
    '[12:00:06] [Server thread/INFO]: [FuguCore] recovered\n';

  // Poll 1: only the ERROR line. Poll 2: header + frame. Poll 3: next line
  // confirms the exception. No poll boundary may split the record.
  fs.appendFileSync(file, errorLine, 'utf8');
  await sleep(120);
  assert.equal(
    sink.allRecords().filter((r) => r.exceptionClass).length,
    0,
  );
  fs.appendFileSync(file, headerLine + frameLine, 'utf8');
  await sleep(120);
  assert.equal(
    sink.allRecords().filter((r) => r.exceptionClass).length,
    0,
  );
  fs.appendFileSync(file, recoveredLine, 'utf8');
  await waitFor(() =>
    sink.allRecords().some((r) => r.exceptionClass === 'java.sql.SQLException'),
  );

  const exceptions = sink
    .allRecords()
    .filter((r) => r.exceptionClass === 'java.sql.SQLException');
  assert.equal(exceptions.length, 1);
  assert.equal(exceptions[0].stack.length, 2);
  assert.match(exceptions[0].stack[1], /Store\.save/);

  const single = createLogParser();
  let expected = null;
  for (const line of [errorLine, headerLine, frameLine, recoveredLine]) {
    const done = single.push(line.trimEnd());
    if (done) expected = done;
  }
  const flushed = single.flush();
  assert.ok(expected);
  assert.ok(flushed);
  assert.equal(exceptions[0].fingerprint, expected.fingerprint);
});

test('truncation triggers reset:true, rereads from the start, and ids continue', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1) + INFO(2) + INFO(3) + INFO(4) + INFO(5), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.allRecords().length >= 4);
  const maxIdBeforeReset = Math.max(
    ...sink.allRecords().map((record) => record.id),
  );
  // Shorter replacement content (size shrink => rotation/truncation).
  fs.writeFileSync(file, INFO(9) + INFO(8), 'utf8');
  await waitFor(() => sink.calls.some((call) => call.meta.reset === true));
  const resetCall = sink.calls.find((call) => call.meta.reset === true);
  assert.equal(resetCall.meta.initial, false);
  assert.ok(
    resetCall.records.some((record) => /line-9/.test(record.message)),
  );
  for (const record of resetCall.records) {
    if (/line-9/.test(record.message)) {
      assert.ok(record.id > maxIdBeforeReset, 'ids must continue, not restart');
    }
  }
  // Incremental reading still works after reset.
  fs.appendFileSync(file, INFO(7), 'utf8');
  await waitFor(() =>
    sink.allRecords().some((record) => /line-8/.test(record.message)),
  );
});

test('larger rename replacement is detected even though size grows', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  let oldContent = '';
  for (let i = 1; i <= 20; i += 1) oldContent += bulkLine(i);
  fs.writeFileSync(file, oldContent, 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.calls.length >= 1 && sink.allRecords().length >= 19);
  const maxIdBefore = Math.max(...sink.allRecords().map((r) => r.id));

  let newContent = '[12:00:00] [Server thread/INFO]: [FuguCore] new-first\n';
  for (let i = 1; i <= 30; i += 1) {
    newContent += `[12:00:00] [Server thread/INFO]: [FuguCore] new-${i}\n`;
  }
  assert.ok(Buffer.byteLength(newContent) > Buffer.byteLength(oldContent));
  const replacement = path.join(dir, 'latest.log.new');
  fs.writeFileSync(replacement, newContent, 'utf8');
  fs.renameSync(replacement, file);

  await waitFor(() => sink.calls.some((call) => call.meta.reset === true));
  const resetCall = sink.calls.find((call) => call.meta.reset === true);
  const firstNew = resetCall.records.find((r) => /new-first/.test(r.message));
  assert.ok(firstNew, 'first line of the replacement must not be skipped');
  assert.ok(firstNew.id > maxIdBefore, 'ids continue across replacement');
  const ids = sink.allRecords().map((r) => r.id);
  for (let i = 1; i < ids.length; i += 1) {
    assert.ok(ids[i] > ids[i - 1], `ids strictly increase at ${i}`);
  }
});

test('in-place larger overwrite on the same path is detected as a reset', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  let oldContent = '';
  for (let i = 1; i <= 10; i += 1) oldContent += bulkLine(i);
  fs.writeFileSync(file, oldContent, 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.calls.length >= 1 && sink.allRecords().length >= 9);
  const maxIdBefore = Math.max(...sink.allRecords().map((r) => r.id));

  let newContent = '[12:00:00] [Server thread/INFO]: [FuguCore] rewritten-first\n';
  for (let i = 1; i <= 25; i += 1) {
    newContent += `[12:00:00] [Server thread/INFO]: [FuguCore] rewritten-${i}\n`;
  }
  assert.ok(Buffer.byteLength(newContent) > Buffer.byteLength(oldContent));
  // Same path/inode overwritten with larger content: stat size grows, so
  // only the replacement detection (identity/checkpoints) can catch this.
  fs.writeFileSync(file, newContent, 'utf8');

  await waitFor(() => sink.calls.some((call) => call.meta.reset === true));
  const resetCall = sink.calls.find((call) => call.meta.reset === true);
  const firstNew = resetCall.records.find((r) =>
    /rewritten-first/.test(r.message),
  );
  assert.ok(firstNew, 'first line of the overwritten file must be re-read');
  assert.ok(firstNew.id > maxIdBefore);
});

test('stop flushes the pending record once and prevents further delivery', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1) + INFO(2), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.allRecords().length >= 1);
  tail.stop();
  assert.equal(tail.isStarted(), false);
  // line-2 was pending; stop() flushed it.
  assert.ok(sink.allRecords().some((r) => /line-2/.test(r.message)));
  const before = sink.allRecords().length;
  fs.appendFileSync(file, INFO(3), 'utf8');
  await sleep(150);
  assert.equal(sink.allRecords().length, before);
  tail.stop();
  assert.equal(sink.allRecords().length, before);
});

test('stop flushes a pending cross-poll exception as one record', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(
    file,
    '[12:00:00] [Server thread/ERROR]: [FuguCore] save failed\n' +
      'java.sql.SQLException: database is locked\n' +
      '\tat dev.fugu.Store.save(Store.java:42)\n',
    'utf8',
  );
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await sleep(150);
  assert.equal(sink.allRecords().length, 0);
  tail.stop();
  const records = sink.allRecords();
  assert.equal(records.length, 1);
  assert.equal(records[0].exceptionClass, 'java.sql.SQLException');
  assert.equal(records[0].stack.length, 2);
});
