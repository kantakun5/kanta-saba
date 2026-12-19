import test from 'node:test';
import assert from 'node:assert/strict';
import { createMasker, maskSecrets } from '../lib/secrets-mask.mjs';

test('literalSecrets を置換する', () => {
  const { mask } = createMasker({ literalSecrets: ['hunter2-secret', 'tok_abc123XYZ'] });
  assert.equal(
    mask('pw is hunter2-secret and tok_abc123XYZ ok'),
    'pw is [REDACTED_LITERAL] and [REDACTED_LITERAL] ok',
  );
});

test('literalSecrets は正規表現エスケープされる', () => {
  const secret = 'p.*ss+word?';
  const { mask } = createMasker({ literalSecrets: [secret] });
  assert.equal(mask(`value=${secret} end`), 'value=[REDACTED_LITERAL] end');
  // 正規表現として解釈されないことを確認する。
  assert.equal(mask('pXYZssword'), 'pXYZssword');
});

test('1 文字以下の literalSecrets は無視される', () => {
  const { mask } = createMasker({ literalSecrets: ['', 'a'] });
  assert.equal(mask('a b c'), 'a b c');
});

test('key=value / key:value 形式をマスクする', () => {
  const { mask } = createMasker();
  assert.equal(mask('password=hunter2'), 'password=[REDACTED]');
  assert.equal(mask('passwd: hunter2'), 'passwd=[REDACTED]');
  assert.equal(mask('rcon.password=abc123'), 'rcon.password=[REDACTED]');
  assert.equal(mask('secret: xyz'), 'secret=[REDACTED]');
  assert.equal(mask('token=abc123'), 'token=[REDACTED]');
  assert.equal(mask('api_key=abc123'), 'api_key=[REDACTED]');
  assert.equal(mask('apikey=abc123'), 'apikey=[REDACTED]');
  assert.equal(mask('api-key: abc123'), 'api-key=[REDACTED]');
  assert.equal(mask('API_KEY = abc123'), 'API_KEY=[REDACTED]');
  assert.equal(mask('Password=hunter2'), 'Password=[REDACTED]');
});

test('Authorization Bearer と単独 Bearer をマスクする', () => {
  const { mask } = createMasker();
  assert.equal(
    mask('Authorization: Bearer abc.def.ghi'),
    'Authorization: Bearer [REDACTED]',
  );
  assert.equal(mask('Bearer abc.def.ghi'), 'Bearer [REDACTED]');
  assert.equal(
    mask('header Bearer xyz123 trailing'),
    'header Bearer [REDACTED] trailing',
  );
});

test('Discord webhook URL をマスクする', () => {
  const { mask } = createMasker();
  assert.equal(
    mask('see https://discord.com/api/webhooks/123456/abcdef-token end'),
    'see [REDACTED_WEBHOOK] end',
  );
  assert.equal(
    mask('https://discordapp.com/api/webhooks/111/222'),
    '[REDACTED_WEBHOOK]',
  );
  assert.equal(
    mask('https://canary.discord.com/api/webhooks/111/222'),
    '[REDACTED_WEBHOOK]',
  );
  assert.equal(
    mask('https://ptb.discord.com/api/webhooks/111/222'),
    '[REDACTED_WEBHOOK]',
  );
});

test('sk- キーをマスクし、短いものは変化しない', () => {
  const { mask } = createMasker();
  assert.equal(
    mask('key sk-1234567890abcdefghij end'),
    'key [REDACTED_KEY] end',
  );
  assert.equal(mask('key sk-short end'), 'key sk-short end');
});

test('PRIVATE KEY ブロックをマスクする', () => {
  const { mask } = createMasker();
  const text = [
    'before',
    '-----BEGIN OPENSSH PRIVATE KEY-----',
    'b3BlbnNzaC1rZXktdjEAAAAA',
    'secretline',
    '-----END OPENSSH PRIVATE KEY-----',
    'after',
  ].join('\n');
  const result = mask(text);
  assert.equal(result, 'before\n[REDACTED_KEY]\nafter');
  assert.ok(!result.includes('b3BlbnNzaC1rZXktdjEAAAAA'));
});

test('通常文は変化しない', () => {
  const { mask } = createMasker({ literalSecrets: ['hunter2-secret'] });
  const sentence = 'サーバーは正常に起動しました。プレイヤー数は 3 人です。';
  assert.equal(mask(sentence), sentence);
  assert.equal(mask('The quick brown fox jumps over the lazy dog.'), 'The quick brown fox jumps over the lazy dog.');
  assert.equal(mask('token amount is 42'), 'token amount is 42');
});

test('maskDeep はオブジェクト/配列を再帰処理する', () => {
  const { maskDeep } = createMasker({ literalSecrets: ['hunter2-secret'] });
  const input = {
    message: 'password=hunter2',
    count: 42,
    enabled: true,
    nothing: null,
    nested: {
      list: ['Bearer abc123', 'plain', 7, { token: 'token=xyz' }],
      literal: 'hunter2-secret',
    },
  };
  const out = maskDeep(input);
  assert.deepEqual(out, {
    message: 'password=[REDACTED]',
    count: 42,
    enabled: true,
    nothing: null,
    nested: {
      list: ['Bearer [REDACTED]', 'plain', 7, { token: 'token=[REDACTED]' }],
      literal: '[REDACTED_LITERAL]',
    },
  });
  // 元オブジェクトは変更しない。
  assert.equal(input.message, 'password=hunter2');
});

test('maskDeep は文字列以外をそのまま返す', () => {
  const { maskDeep } = createMasker();
  assert.equal(maskDeep(123), 123);
  assert.equal(maskDeep(true), true);
  assert.equal(maskDeep(null), null);
  assert.equal(maskDeep(undefined), undefined);
});

test('maskSecrets はデフォルトマスクとして働く', () => {
  assert.equal(maskSecrets('password=hunter2'), 'password=[REDACTED]');
  assert.equal(maskSecrets('Bearer abc123'), 'Bearer [REDACTED]');
});
