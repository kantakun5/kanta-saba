import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  createErrorDigest,
  loadDefaultPatterns,
} from '../lib/error-digest.mjs';

const ALLOWED_ACTIONS = new Set([
  'refresh-state',
  'rcon-list',
  'rcon-tps',
  'plugins-list',
  'fugu-status',
  'fugu-reload',
  'pack-reload',
  'server-restart',
]);

function rec(overrides = {}) {
  return {
    id: 1,
    time: '12:00:00',
    level: 'ERROR',
    thread: 'Server thread',
    source: 'FuguCore',
    message: 'something failed',
    exceptionClass: '',
    exceptionMessage: '',
    stack: [],
    fingerprint: 'aaaaaaaaaaaaaaaa',
    rawLines: [],
    ...overrides,
  };
}

test('ingest aggregates by fingerprint and counts occurrences', () => {
  const digest = createErrorDigest();
  const first = digest.ingest(rec());
  const second = digest.ingest(rec({ message: 'something failed again' }));
  assert.equal(first.count, 1);
  assert.equal(second.count, 2);
  assert.equal(second.fingerprint, 'aaaaaaaaaaaaaaaa');
  assert.ok(second.lastSeen >= second.firstSeen);
  assert.equal(digest.list().length, 1);
  assert.equal(digest.get('aaaaaaaaaaaaaaaa').count, 2);
  assert.equal(digest.get('bbbbbbbbbbbbbbbb'), null);
});

test('list is sorted by lastSeen descending', async () => {
  const digest = createErrorDigest();
  digest.ingest(rec({ fingerprint: 'aaaaaaaaaaaaaaaa' }));
  await new Promise((resolve) => setTimeout(resolve, 5));
  digest.ingest(rec({ fingerprint: 'bbbbbbbbbbbbbbbb' }));
  await new Promise((resolve) => setTimeout(resolve, 5));
  digest.ingest(rec({ fingerprint: 'aaaaaaaaaaaaaaaa' }));
  const list = digest.list();
  assert.equal(list[0].fingerprint, 'aaaaaaaaaaaaaaaa');
  assert.equal(list[1].fingerprint, 'bbbbbbbbbbbbbbbb');
});

test('only ERROR/FATAL/WARN are aggregated', () => {
  const digest = createErrorDigest();
  assert.equal(digest.ingest(rec({ level: 'INFO' })), null);
  assert.equal(digest.ingest(rec({ level: 'DEBUG' })), null);
  assert.equal(digest.ingest(null), null);
  assert.equal(digest.list().length, 0);
  digest.ingest(rec({ level: 'WARN', fingerprint: 'cccccccccccccccc' }));
  assert.equal(digest.list().length, 1);
});

test('unknown fingerprint falls back to uncategorized summary', () => {
  const digest = createErrorDigest();
  const entry = digest.ingest(rec({ source: 'FuguCooking' }));
  assert.equal(entry.isNew, true);
  assert.equal(entry.patternId, null);
  assert.equal(entry.pattern, null);
  assert.equal(entry.titleJa, '未分類のエラー（FuguCooking）');
  assert.equal(entry.severity, 'error');
  assert.equal(entry.category, 'unknown');
  assert.equal(digest.summaryFor(entry.fingerprint), null);
});

test('severity fallback derives from level', () => {
  const digest = createErrorDigest();
  assert.equal(
    digest.ingest(rec({ level: 'FATAL', fingerprint: '1111111111111111' }))
      .severity,
    'critical',
  );
  assert.equal(
    digest.ingest(rec({ level: 'WARN', fingerprint: '2222222222222222' }))
      .severity,
    'warn',
  );
});

test('known pattern match is not new and carries the pattern summary', () => {
  const digest = createErrorDigest({ patterns: loadDefaultPatterns() });
  const entry = digest.ingest(
    rec({
      message: 'Failed to save data',
      exceptionClass: 'java.sql.SQLException',
      exceptionMessage: '[SQLITE_BUSY] database is locked',
      fingerprint: 'dddddddddddddddd',
    }),
  );
  assert.equal(entry.isNew, false);
  assert.equal(entry.patternId, 'database-locked');
  assert.equal(entry.category, 'database');
  assert.equal(entry.severity, 'error');
  assert.match(entry.titleJa, /ロック/);
  assert.ok(entry.pattern);
  assert.equal(entry.pattern.id, 'database-locked');
  assert.ok(entry.pattern.causeJa.length > 0);
  assert.ok(entry.pattern.recommendationJa.length > 0);
  assert.deepEqual(
    entry.pattern.suggestedActions,
    digest.summaryFor('dddddddddddddddd').suggestedActions,
  );
});

test('実ログ: DEVELOPMENT shared secret は dev-shared-secret、worker DOWN は integration-proposal-bridge に一致する', () => {
  const digest = createErrorDigest({ patterns: loadDefaultPatterns() });

  // slot-2 latest.log 17:14:34 の実行
  const devSecret = digest.ingest(
    rec({
      level: 'ERROR',
      source: 'FuguProposalBridge',
      message:
        '[FuguProposalBridge] FuguProposalBridge is using the DEVELOPMENT shared secret. This is verify-only; set a real secret before production.',
      fingerprint: 'a1a1a1a1a1a1a1a1',
    }),
  );
  assert.equal(devSecret.patternId, 'dev-shared-secret');
  assert.equal(devSecret.category, 'config');
  assert.equal(devSecret.severity, 'warn');
  assert.equal(devSecret.isNew, false);
  assert.match(devSecret.titleJa, /共有シークレット/);

  // slot-2 latest.log 17:15:05 の実行
  const workerDown = digest.ingest(
    rec({
      level: 'WARN',
      source: 'FuguProposalBridge',
      message: '[FuguProposalBridge] schedule skip: worker DOWN',
      fingerprint: 'b2b2b2b2b2b2b2b2',
    }),
  );
  assert.equal(workerDown.patternId, 'integration-proposal-bridge');
  assert.equal(workerDown.category, 'integration');
  assert.equal(workerDown.isNew, false);

  // ProposalBridge 単独の言及（実際の接続失敗を示す語なし）は連携失敗に分類しない。
  const benign = digest.ingest(
    rec({
      level: 'ERROR',
      source: 'FuguProposalBridge',
      message: '[FuguProposalBridge] Enabling FuguProposalBridge v0.1.0-S11',
      fingerprint: 'c3c3c3c3c3c3c3c3',
    }),
  );
  assert.equal(benign.patternId, null);
  assert.equal(benign.isNew, true);
});

test('custom patterns match with AND semantics and bad regex is tolerated', () => {
  const digest = createErrorDigest({
    patterns: [
      { id: 'broken', match: { messageRegex: '[' }, category: 'x', severity: 'error', titleJa: 'broken', causeJa: '', recommendationJa: '', suggestedActions: [] },
      {
        id: 'both-required',
        match: { messageRegex: 'boom', sourceRegex: 'FuguCore' },
        category: 'custom',
        severity: 'warn',
        titleJa: 'custom',
        causeJa: 'c',
        recommendationJa: 'r',
        suggestedActions: ['refresh-state'],
      },
    ],
  });
  const matched = digest.ingest(
    rec({ message: 'boom happened', fingerprint: 'eeeeeeeeeeeeeeee' }),
  );
  assert.equal(matched.patternId, 'both-required');
  const unmatched = digest.ingest(
    rec({
      message: 'boom happened',
      source: 'OtherPlugin',
      fingerprint: 'ffffffffffffffff',
    }),
  );
  assert.equal(unmatched.patternId, null);
  assert.equal(unmatched.isNew, true);
});

test('banner counts ERROR/FATAL in window with new/known split', () => {
  const digest = createErrorDigest({ patterns: loadDefaultPatterns() });
  // Unknown ERROR x2 (new), known ERROR x1, WARN x3 (excluded from banner).
  digest.ingest(rec({ fingerprint: 'aaaaaaaaaaaaaaaa' }));
  digest.ingest(rec({ fingerprint: 'aaaaaaaaaaaaaaaa' }));
  digest.ingest(
    rec({
      fingerprint: 'dddddddddddddddd',
      exceptionClass: 'java.sql.SQLException',
      exceptionMessage: 'database is locked',
      message: 'save failed',
    }),
  );
  digest.ingest(
    rec({ level: 'WARN', fingerprint: 'cccccccccccccccc', message: 'slow' }),
  );
  digest.ingest(
    rec({ level: 'WARN', fingerprint: 'cccccccccccccccc', message: 'slow' }),
  );
  digest.ingest(
    rec({ level: 'WARN', fingerprint: 'cccccccccccccccc', message: 'slow' }),
  );

  const banner = digest.banner(Date.now());
  assert.equal(banner.windowMinutes, 15);
  assert.equal(banner.totalErrors, 3);
  assert.equal(banner.newErrors, 2);
  assert.equal(banner.knownErrors, 1);
  assert.equal(banner.totalErrors, banner.newErrors + banner.knownErrors);
  assert.equal(banner.topError.fingerprint, 'aaaaaaaaaaaaaaaa');
  assert.equal(banner.topError.count, 2);
  assert.match(banner.topError.titleJa, /未分類/);
  assert.equal(typeof banner.lastErrorAt, 'number');
});

test('banner window excludes old events and honors custom window', () => {
  const digest = createErrorDigest();
  digest.ingest(rec());
  const now = Date.now();
  const custom = digest.banner(now, 5 * 60 * 1000);
  assert.equal(custom.windowMinutes, 5);
  assert.equal(custom.totalErrors, 1);
  const later = digest.banner(now + 16 * 60 * 1000);
  assert.equal(later.totalErrors, 0);
  assert.equal(later.topError, null);
});

test('banner counts only ERROR/FATAL events per event level, not the latest level', async () => {
  const digest = createErrorDigest();
  // Same fingerprint: WARN, WARN, then one ERROR. The banner must count
  // exactly one error even though the entry's latest level is ERROR, and
  // must keep counting one after a later WARN flips the latest level back.
  digest.ingest(rec({ level: 'WARN' }));
  digest.ingest(rec({ level: 'WARN' }));
  digest.ingest(rec({ level: 'ERROR' }));
  let banner = digest.banner(Date.now());
  assert.equal(banner.totalErrors, 1);
  assert.equal(banner.newErrors, 1);
  assert.equal(banner.knownErrors, 0);
  await new Promise((resolve) => setTimeout(resolve, 5));
  digest.ingest(rec({ level: 'WARN' }));
  banner = digest.banner(Date.now());
  assert.equal(banner.totalErrors, 1);
  assert.equal(digest.get('aaaaaaaaaaaaaaaa').count, 4);
  assert.equal(digest.get('aaaaaaaaaaaaaaaa').level, 'WARN');
});

test('late pattern match on a later ingest flips isNew to false', () => {
  const digest = createErrorDigest({ patterns: loadDefaultPatterns() });
  const first = digest.ingest(
    rec({ message: 'save failed', fingerprint: 'abababababababab' }),
  );
  assert.equal(first.isNew, true);
  assert.equal(first.patternId, null);
  const second = digest.ingest(
    rec({
      message: 'save failed',
      exceptionClass: 'java.sql.SQLException',
      exceptionMessage: 'database is locked',
      fingerprint: 'abababababababab',
    }),
  );
  assert.equal(second.isNew, false);
  assert.equal(second.patternId, 'database-locked');
  assert.equal(second.category, 'database');
  assert.match(second.titleJa, /ロック/);
  assert.equal(second.count, 2);
  assert.equal(
    digest.summaryFor('abababababababab').id,
    'database-locked',
  );
  const banner = digest.banner(Date.now());
  assert.equal(banner.knownErrors, 2);
  assert.equal(banner.newErrors, 0);
});

test('banner prunes events outside the retained window', () => {
  const digest = createErrorDigest();
  digest.ingest(rec());
  const now = Date.now();
  // A banner 16 minutes later sees nothing and prunes the stale event, so
  // even a wider window at the original time no longer counts it.
  const later = digest.banner(now + 16 * 60 * 1000);
  assert.equal(later.totalErrors, 0);
  const wider = digest.banner(now, 60 * 60 * 1000);
  assert.equal(wider.totalErrors, 0);
});

test('suggestedActions are filtered to the allowed action ids', () => {
  const digest = createErrorDigest({
    patterns: [
      {
        id: 'custom-actions',
        match: { messageRegex: 'boom' },
        category: 'custom',
        severity: 'error',
        titleJa: 'custom',
        causeJa: 'c',
        recommendationJa: 'r',
        suggestedActions: ['refresh-state', 'evil-action', 'server-restart'],
      },
    ],
  });
  const entry = digest.ingest(
    rec({ message: 'boom happened', fingerprint: 'cdcdcdcdcdcdcdcd' }),
  );
  assert.deepEqual(entry.pattern.suggestedActions, [
    'refresh-state',
    'server-restart',
  ]);
  assert.deepEqual(digest.summaryFor('cdcdcdcdcdcdcdcd').suggestedActions, [
    'refresh-state',
    'server-restart',
  ]);
});

test('invalid fingerprint input is normalized to a valid derived fingerprint', () => {
  const digest = createErrorDigest();
  const entry = digest.ingest(rec({ fingerprint: 'NOT-HEX!' }));
  assert.match(entry.fingerprint, /^[0-9a-f]{16}$/);
  assert.ok(digest.get(entry.fingerprint));
  assert.equal(digest.get('NOT-HEX!'), null);
  assert.equal(digest.summaryFor('NOT-HEX!'), null);
});

test('entry count is capped at 500, evicting the least recently seen', () => {
  const digest = createErrorDigest();
  for (let i = 0; i <= 500; i += 1) {
    digest.ingest(rec({ fingerprint: String(i).padStart(16, '0') }));
  }
  assert.equal(digest.list().length, 500);
  assert.equal(digest.get('0000000000000000'), null);
  assert.ok(digest.get('0000000000000500'));
});

test('banner of empty digest is all zeros with nulls', () => {
  const digest = createErrorDigest();
  const banner = digest.banner(Date.now());
  assert.equal(banner.totalErrors, 0);
  assert.equal(banner.newErrors, 0);
  assert.equal(banner.knownErrors, 0);
  assert.equal(banner.topError, null);
  assert.equal(banner.lastErrorAt, null);
});

test('reset clears all entries', () => {
  const digest = createErrorDigest();
  digest.ingest(rec());
  assert.equal(digest.list().length, 1);
  digest.reset();
  assert.equal(digest.list().length, 0);
  assert.equal(digest.get('aaaaaaaaaaaaaaaa'), null);
  assert.equal(digest.banner(Date.now()).totalErrors, 0);
});

test('messageSample follows the latest record for a fingerprint', () => {
  const digest = createErrorDigest();
  digest.ingest(rec({ message: 'first attempt' }));
  const entry = digest.ingest(rec({ message: 'second attempt' }));
  assert.equal(entry.messageSample, 'second attempt');
});

test('records without a fingerprint still aggregate stably', () => {
  const digest = createErrorDigest();
  const a = digest.ingest(
    rec({ fingerprint: undefined, message: 'retry 12 failed' }),
  );
  const b = digest.ingest(
    rec({ fingerprint: undefined, message: 'retry 34 failed' }),
  );
  assert.match(a.fingerprint, /^[0-9a-f]{16}$/);
  assert.equal(a.fingerprint, b.fingerprint);
  assert.equal(digest.list().length, 1);
});

test('default patterns are well-formed and cover the required categories', () => {
  const patterns = loadDefaultPatterns();
  assert.ok(Array.isArray(patterns) && patterns.length > 0);
  const ids = new Set();
  const categories = new Set();
  for (const pattern of patterns) {
    assert.equal(typeof pattern.id, 'string');
    assert.ok(!ids.has(pattern.id), `duplicate id ${pattern.id}`);
    ids.add(pattern.id);
    categories.add(pattern.category);
    assert.ok(['critical', 'error', 'warn'].includes(pattern.severity));
    assert.ok(pattern.titleJa.length > 0);
    assert.ok(pattern.causeJa.length > 0);
    assert.ok(pattern.recommendationJa.length > 0);
    assert.ok(Array.isArray(pattern.suggestedActions));
    for (const action of pattern.suggestedActions) {
      assert.ok(ALLOWED_ACTIONS.has(action), `unknown action ${action}`);
    }
    assert.ok(pattern.match && typeof pattern.match === 'object');
    // Regexes must compile.
    for (const key of ['exceptionRegex', 'messageRegex', 'sourceRegex']) {
      if (pattern.match[key]) {
        new RegExp(pattern.match[key], 'i');
      }
    }
  }
  for (const category of [
    'database',
    'config',
    'plugin',
    'network',
    'performance',
    'integration',
    'chunk',
  ]) {
    assert.ok(categories.has(category), `missing category ${category}`);
  }
});
