import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createLogParser } from '../lib/log-parser.mjs';

function collect(parser, lines) {
  const out = [];
  for (const line of lines) {
    const record = parser.push(line);
    if (record) out.push(record);
  }
  const flushed = parser.flush();
  if (flushed) out.push(flushed);
  return out;
}

test('normal INFO line fields', () => {
  const parser = createLogParser();
  const [record] = collect(parser, [
    '[12:34:56] [Server thread/INFO]: [FuguCore] loaded',
  ]);
  assert.equal(record.time, '12:34:56');
  assert.equal(record.level, 'INFO');
  assert.equal(record.thread, 'Server thread');
  assert.equal(record.source, 'FuguCore');
  assert.match(record.message, /loaded/);
  assert.equal(record.exceptionClass, '');
  assert.deepEqual(record.stack, []);
  assert.equal(record.id, 1);
  assert.match(record.fingerprint, /^[0-9a-f]{16}$/);
  assert.deepEqual(record.rawLines, [
    '[12:34:56] [Server thread/INFO]: [FuguCore] loaded',
  ]);
});

test('all levels parsed and normalized to upper case', () => {
  for (const level of ['INFO', 'WARN', 'ERROR', 'FATAL', 'DEBUG', 'TRACE']) {
    const parser = createLogParser();
    const [record] = collect(parser, [
      `[01:02:03] [Server thread/${level.toLowerCase()}]: hello`,
    ]);
    assert.equal(record.level, level);
  }
});

test('source falls back to thread name without [Name] prefix', () => {
  const parser = createLogParser();
  const [record] = collect(parser, [
    '[09:00:00] [Async Chat Thread #1/INFO]: plain message',
  ]);
  assert.equal(record.source, 'Async Chat Thread #1');
});

test('exception block is joined into one record finalized by next log line', () => {
  const parser = createLogParser();
  const records = collect(parser, [
    '[12:34:57] [Server thread/ERROR]: [FuguCooking] Failed to save',
    'java.sql.SQLException: database is locked',
    '\tat com.example.Store.save(Store.java:42)',
    'Caused by: java.lang.IllegalStateException: locked by worker 12345',
    '\tat com.example.Lock.acquire(Lock.java:7)',
    '\t... 3 more',
    '[12:34:58] [Server thread/INFO]: [FuguCore] recovered',
  ]);
  assert.equal(records.length, 2);
  const [errorRecord, infoRecord] = records;
  assert.equal(errorRecord.level, 'ERROR');
  assert.equal(errorRecord.source, 'FuguCooking');
  assert.equal(errorRecord.exceptionClass, 'java.sql.SQLException');
  assert.equal(errorRecord.exceptionMessage, 'database is locked');
  assert.ok(errorRecord.stack.some((line) => line.includes('Store.save')));
  assert.ok(
    errorRecord.stack.some((line) => line.startsWith('Caused by:')),
  );
  assert.ok(errorRecord.stack.some((line) => line.includes('... 3 more')));
  assert.equal(errorRecord.rawLines.length, 6);
  assert.equal(infoRecord.level, 'INFO');
  assert.ok(infoRecord.id > errorRecord.id);
});

test('Suppressed lines are attached to the exception stack', () => {
  const parser = createLogParser();
  const [record] = collect(parser, [
    '[10:00:00] [Server thread/ERROR]: [FuguCore] boom',
    'java.lang.RuntimeException: top',
    '\tSuppressed: java.io.IOException: close failed',
    '\tat com.example.Close.close(Close.java:1)',
  ]);
  assert.equal(record.exceptionClass, 'java.lang.RuntimeException');
  assert.ok(record.stack.some((line) => line.includes('Suppressed:')));
});

test('continuation lines extend an exception block', () => {
  const parser = createLogParser();
  const [record] = collect(parser, [
    '[10:00:03] [Server thread/ERROR]: [FuguCore] fail',
    'java.lang.RuntimeException: top failure',
    'wrapped detail line from the logger',
    '\tat com.example.X.y(X.java:1)',
  ]);
  assert.equal(record.exceptionClass, 'java.lang.RuntimeException');
  assert.ok(
    record.stack.some((line) => line.includes('wrapped detail line')),
  );
  assert.equal(record.rawLines.length, 4);
});

test('inline exception in the timestamped message is detected', () => {
  const parser = createLogParser();
  const [record] = collect(parser, [
    '[10:00:01] [Server thread/ERROR]: java.lang.NullPointerException: oops',
    '\tat dev.fugu.Foo.bar(Foo.java:10)',
  ]);
  assert.equal(record.exceptionClass, 'java.lang.NullPointerException');
  assert.equal(record.exceptionMessage, 'oops');
  assert.equal(record.stack.length, 1);
});

test('standalone exception header creates a record', () => {
  const parser = createLogParser();
  assert.equal(parser.push('java.lang.IllegalStateException: alone'), null);
  assert.equal(parser.push('\tat com.example.X.y(X.java:1)'), null);
  const record = parser.flush();
  assert.equal(record.level, 'ERROR');
  assert.equal(record.time, '');
  assert.equal(record.exceptionClass, 'java.lang.IllegalStateException');
  assert.equal(record.exceptionMessage, 'alone');
  assert.equal(parser.flush(), null);
});

test('empty line finalizes a pending exception block', () => {
  const parser = createLogParser();
  parser.push('[10:00:02] [Server thread/ERROR]: [FuguCore] fail');
  parser.push('java.lang.RuntimeException: x');
  const record = parser.push('');
  assert.equal(record.exceptionClass, 'java.lang.RuntimeException');
  assert.equal(parser.flush(), null);
});

test('fingerprint is stable across UUIDs, numbers, and frame line numbers', () => {
  const make = (uuid, num, lineNo) => {
    const parser = createLogParser();
    const [record] = collect(parser, [
      `[11:00:00] [Server thread/ERROR]: [FuguCore] save ${uuid} attempt ${num}`,
      `java.sql.SQLException: write failed for ${uuid} after ${num}`,
      `\tat dev.fugu.Store.save(Store.java:${lineNo})`,
    ]);
    return record.fingerprint;
  };
  const a = make('123e4567-e89b-12d3-a456-426614174000', '42', '42');
  const b = make('123e4567-e89b-12d3-a456-426614174999', '99', '900');
  assert.equal(a, b);
});

test('fingerprint differs for different error messages', () => {
  const make = (message) => {
    const parser = createLogParser();
    const [record] = collect(parser, [
      `[11:00:00] [Server thread/ERROR]: [FuguCore] ${message}`,
    ]);
    return record.fingerprint;
  };
  assert.notEqual(make('disk full'), make('permission denied'));
});

test('non-exception fingerprint normalizes digit runs', () => {
  const make = (message) => {
    const parser = createLogParser();
    const [record] = collect(parser, [
      `[11:00:00] [Server thread/WARN]: [FuguCore] ${message}`,
    ]);
    return record.fingerprint;
  };
  assert.equal(make('retry 12 for player'), make('retry 98765 for player'));
});

test('unknown formats and empty lines return null without throwing', () => {
  const parser = createLogParser();
  assert.equal(parser.push(''), null);
  assert.equal(parser.push('   '), null);
  assert.equal(parser.push('not a log line at all'), null);
  assert.equal(parser.push(undefined), null);
  assert.equal(parser.push(null), null);
  assert.equal(parser.flush(), null);
});

test('CRLF line endings are tolerated', () => {
  const parser = createLogParser();
  const [record] = collect(parser, [
    '[12:00:00] [Server thread/INFO]: [FuguCore] hi\r\n',
  ]);
  assert.match(record.message, /hi$/);
  assert.ok(!record.rawLines[0].endsWith('\r'));
});

test('ids increase monotonically across records', () => {
  const parser = createLogParser();
  const records = collect(parser, [
    '[12:00:00] [Server thread/INFO]: one',
    '[12:00:01] [Server thread/INFO]: two',
    '[12:00:02] [Server thread/INFO]: three',
  ]);
  assert.equal(records.length, 3);
  assert.ok(records[1].id > records[0].id);
  assert.ok(records[2].id > records[1].id);
});

test('japanese message text is preserved', () => {
  const parser = createLogParser();
  const [record] = collect(parser, [
    '[12:00:00] [Server thread/INFO]: [FuguCore] ロード完了しました',
  ]);
  assert.match(record.message, /ロード完了しました/);
  assert.equal(record.source, 'FuguCore');
});
