import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  parseServerProperties,
  readServerProperties,
} from '../lib/server-properties.mjs';

test('key=value をパースする', () => {
  const props = parseServerProperties('server-port=1124\nrcon.port=25576\nenable-rcon=true\n');
  assert.equal(props['server-port'], '1124');
  assert.equal(props['rcon.port'], '25576');
  assert.equal(props['enable-rcon'], 'true');
});

test('key:value をパースする', () => {
  const props = parseServerProperties('server-port:1124\nrcon.port:25576\n');
  assert.equal(props['server-port'], '1124');
  assert.equal(props['rcon.port'], '25576');
});

test('# と ! のコメント・空行を無視する', () => {
  const text = [
    '#Minecraft server properties',
    '! another comment',
    '',
    '   ',
    'server-port=1124',
    '#rcon.password=should-not-appear',
  ].join('\n');
  const props = parseServerProperties(text);
  assert.deepEqual(props, { 'server-port': '1124' });
});

test('前後空白をトリムする', () => {
  const props = parseServerProperties('  server-port  =  1124  \n  rcon.port : 25576 \n');
  assert.equal(props['server-port'], '1124');
  assert.equal(props['rcon.port'], '25576');
});

test('値に含まれる = や : は保持される', () => {
  const props = parseServerProperties('motd=a=b:c\nurl=https://example.invalid/x\n');
  assert.equal(props.motd, 'a=b:c');
  assert.equal(props.url, 'https://example.invalid/x');
});

test('重複キーは最後の値になる', () => {
  const props = parseServerProperties('server-port=1111\nserver-port=1124\n');
  assert.equal(props['server-port'], '1124');
});

test('CRLF でもパースできる', () => {
  const props = parseServerProperties('server-port=1124\r\nrcon.port=25576\r\n');
  assert.equal(props['server-port'], '1124');
  assert.equal(props['rcon.port'], '25576');
});

test('readServerProperties が UTF-8 ファイルを読む', (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fugu-props-test-'));
  t.after(() => {
    fs.rmSync(dir, { recursive: true, force: true });
  });
  fs.writeFileSync(
    path.join(dir, 'server.properties'),
    'server-port=1124\nmotd=こんにちは世界\n',
    'utf8',
  );
  const props = readServerProperties(dir);
  assert.equal(props['server-port'], '1124');
  assert.equal(props.motd, 'こんにちは世界');
});

test('ファイルが無ければ PROPERTIES_MISSING を投げる', (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fugu-props-test-'));
  t.after(() => {
    fs.rmSync(dir, { recursive: true, force: true });
  });
  assert.throws(
    () => readServerProperties(dir),
    (err) => err instanceof Error && err.code === 'PROPERTIES_MISSING',
  );
});
