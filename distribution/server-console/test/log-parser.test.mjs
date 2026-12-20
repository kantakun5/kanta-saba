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

test('unknown level is preserved instead of folding to INFO', () => {
  const parser = createLogParser();
  const [record] = collect(parser, [
    '[01:02:03] [Server thread/severe]: severe thing',
  ]);
  assert.equal(record.level, 'SEVERE');
  assert.equal(record.thread, 'Server thread');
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

test('plain line terminates a pending exception and is preserved separately', () => {
  const parser = createLogParser();
  const records = collect(parser, [
    '[10:00:03] [Server thread/ERROR]: [FuguCore] fail',
    'java.lang.RuntimeException: top failure',
    'wrapped detail line from the logger',
    '\tat com.example.X.y(X.java:1)',
  ]);
  assert.equal(records.length, 2);
  const [exceptionRecord, plainRecord] = records;
  assert.equal(exceptionRecord.exceptionClass, 'java.lang.RuntimeException');
  assert.ok(
    !exceptionRecord.rawLines.some((line) =>
      line.includes('wrapped detail line'),
    ),
    'plain line must not be swallowed into the exception record',
  );
  assert.match(plainRecord.message, /wrapped detail line/);
  assert.ok(plainRecord.rawLines.some((line) => line.includes('at com.example.X.y')));
});

test('plain line after stack frames finalizes the exception as its own record', () => {
  const parser = createLogParser();
  const records = collect(parser, [
    '[10:00:04] [Server thread/ERROR]: [FuguCore] fail',
    'java.lang.RuntimeException: boom',
    '\tat com.example.X.y(X.java:1)',
    'a plain follow-up line',
    '[10:00:05] [Server thread/INFO]: [FuguCore] recovered',
  ]);
  assert.equal(records.length, 3);
  assert.equal(records[0].exceptionClass, 'java.lang.RuntimeException');
  assert.ok(records[0].stack.some((line) => line.includes('X.y')));
  assert.match(records[1].message, /plain follow-up line/);
  assert.equal(records[1].exceptionClass, '');
  assert.equal(records[2].level, 'INFO');
});

test('plain line before an exception header is not lost', () => {
  const parser = createLogParser();
  const records = collect(parser, [
    'a plain line before the header',
    'java.lang.RuntimeException: boom',
    '\tat com.example.X.y(X.java:1)',
    '[10:00:06] [Server thread/INFO]: [FuguCore] recovered',
  ]);
  assert.equal(records.length, 2);
  assert.match(records[0].message, /plain line before the header/);
  assert.equal(records[0].rawLines[0], 'a plain line before the header');
  assert.equal(records[0].exceptionClass, 'java.lang.RuntimeException');
  assert.ok(records[0].stack.some((line) => line.includes('X.y')));
});

test('two independent exception headers stay in separate records', () => {
  const parser = createLogParser();
  const records = collect(parser, [
    'java.lang.IllegalStateException: first',
    '\tat com.example.First.a(First.java:1)',
    'java.io.IOException: second',
    '\tat com.example.Second.b(Second.java:2)',
    '[10:00:07] [Server thread/INFO]: [FuguCore] recovered',
  ]);
  assert.equal(records.length, 3);
  assert.equal(records[0].exceptionClass, 'java.lang.IllegalStateException');
  assert.ok(!records[0].rawLines.some((line) => line.includes('IOException')));
  assert.equal(records[1].exceptionClass, 'java.io.IOException');
  assert.ok(records[1].stack.some((line) => line.includes('Second.b')));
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

test('bare Exception: and Error: headers without a class name are parsed', () => {
  const bare = createLogParser();
  const [bareRecord] = collect(bare, [
    '[10:00:01] [Server thread/ERROR]: [FuguCore] fail',
    'Exception: something broke',
    '\tat com.example.X.y(X.java:1)',
  ]);
  assert.equal(bareRecord.exceptionClass, 'Exception');
  assert.equal(bareRecord.exceptionMessage, 'something broke');

  const errOnly = createLogParser();
  const [errRecord] = collect(errOnly, ['Error: fatal-ish', '\tat com.example.X.y(X.java:1)']);
  assert.equal(errRecord.exceptionClass, 'Error');
  assert.equal(errRecord.exceptionMessage, 'fatal-ish');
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

test('empty line does not finalize a pending exception; frames survive it', () => {
  const parser = createLogParser();
  parser.push('[10:00:02] [Server thread/ERROR]: [FuguCore] fail');
  parser.push('java.lang.RuntimeException: x');
  assert.equal(parser.push(''), null);
  assert.equal(parser.push('   '), null);
  parser.push('\tat com.example.X.y(X.java:1)');
  assert.equal(parser.push(''), null);
  parser.push('\tat com.example.Z.w(Z.java:2)');
  const record = parser.flush();
  assert.equal(record.exceptionClass, 'java.lang.RuntimeException');
  assert.ok(record.stack.some((line) => line.includes('X.y')));
  assert.ok(record.stack.some((line) => line.includes('Z.w')));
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

test('fingerprint frame selection only considers at-frames, not message text', () => {
  const make = (exceptionMessage, frame) => {
    const parser = createLogParser();
    const [record] = collect(parser, [
      '[11:00:00] [Server thread/ERROR]: [FuguCore] fail',
      `java.lang.RuntimeException: ${exceptionMessage}`,
      `\tat ${frame}(X.java:1)`,
    ]);
    return record.fingerprint;
  };
  // Header mentions dev.fugu but the first/only frame is outside dev.fugu.
  const headerMentionsFugu = make('dev.fugu.Store broke', 'com.example.Other.run');
  const headerAndFrameDiffer = make('dev.fugu.Store broke', 'dev.fugu.Real.run');
  const plainHeaderOtherFrame = make('plain broke', 'com.example.Other.run');
  assert.notEqual(headerMentionsFugu, headerAndFrameDiffer);
  assert.notEqual(headerMentionsFugu, plainHeaderOtherFrame);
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

test('unknown plain lines are preserved as records and never throw', () => {
  const parser = createLogParser();
  assert.equal(parser.push(''), null);
  assert.equal(parser.push('   '), null);
  assert.equal(parser.push('not a log line at all'), null);
  assert.equal(parser.push(undefined), null);
  assert.equal(parser.push(null), null);
  const record = parser.flush();
  assert.ok(record);
  assert.match(record.message, /not a log line at all/);
  assert.equal(record.level, 'INFO');
  assert.equal(parser.flush(), null);
});

test('reset discards the pending record and ids keep increasing', () => {
  const parser = createLogParser();
  parser.push('[12:00:00] [Server thread/INFO]: one');
  const first = parser.push('[12:00:01] [Server thread/INFO]: two');
  assert.equal(first.id, 1);
  parser.reset();
  assert.equal(parser.push('[12:00:02] [Server thread/INFO]: three'), null);
  const third = parser.flush();
  assert.equal(third.id, 3);
  assert.match(third.message, /three/);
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
