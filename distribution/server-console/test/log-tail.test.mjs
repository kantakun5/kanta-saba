import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createLogTail } from '../lib/log-tail.mjs';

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

test('initial read delivers last lines with initial:true', async (t) => {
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
  assert.equal(first.records.length, 3);
  assert.match(first.records[2].message, /line-3/);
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
  const messages = sink.calls[0].records.map((record) => record.message);
  assert.equal(messages.length, 2);
  assert.match(messages[0], /line-3/);
  assert.match(messages[1], /line-4/);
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
  fs.writeFileSync(file, INFO(1), 'utf8');
  await waitFor(() => sink.allRecords().length >= 1);
  assert.equal(sink.calls[0].meta.initial, true);
});

test('appended lines are delivered incrementally', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.allRecords().length >= 1);
  fs.appendFileSync(file, INFO(2) + INFO(3), 'utf8');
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
  fs.writeFileSync(file, INFO(1), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.allRecords().length >= 1);
  fs.appendFileSync(file, '[12:00:09] [Server thread/INFO]: [FuguCore] part', 'utf8');
  await sleep(150);
  assert.equal(sink.allRecords().length, 1);
  fs.appendFileSync(file, 'ial-done\n', 'utf8');
  await waitFor(() => sink.allRecords().length >= 2);
  assert.match(sink.allRecords()[1].message, /partial-done/);
});

test('exception blocks arrive as single records via tail', async (t) => {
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
  await waitFor(() => sink.allRecords().length >= 1);
  const [record] = sink.allRecords();
  assert.equal(record.level, 'ERROR');
  assert.equal(record.exceptionClass, 'java.sql.SQLException');
  assert.equal(record.stack.length, 2);
});

test('truncation triggers reset:true and rereads from the start', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1) + INFO(2) + INFO(3) + INFO(4), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  t.after(() => tail.stop());
  tail.start();
  await waitFor(() => sink.allRecords().length >= 4);
  // Shorter replacement content (size shrink => rotation/truncation).
  fs.writeFileSync(file, INFO(9), 'utf8');
  await waitFor(() => sink.calls.some((call) => call.meta.reset === true));
  const resetCall = sink.calls.find((call) => call.meta.reset === true);
  assert.equal(resetCall.meta.initial, false);
  assert.ok(
    resetCall.records.some((record) => /line-9/.test(record.message)),
  );
  // Incremental reading still works after reset.
  fs.appendFileSync(file, INFO(8), 'utf8');
  await waitFor(() =>
    sink.allRecords().some((record) => /line-8/.test(record.message)),
  );
});

test('stop clears the timer and prevents further delivery', async (t) => {
  const dir = makeTempDir(t);
  const file = path.join(dir, 'latest.log');
  fs.writeFileSync(file, INFO(1), 'utf8');
  const sink = collect();
  const tail = createLogTail({ filePath: file, pollMs: 20, onRecords: sink.onRecords });
  tail.start();
  await waitFor(() => sink.allRecords().length >= 1);
  tail.stop();
  assert.equal(tail.isStarted(), false);
  const before = sink.allRecords().length;
  fs.appendFileSync(file, INFO(2), 'utf8');
  await sleep(150);
  assert.equal(sink.allRecords().length, before);
});
