import fs from 'node:fs';
import { createHash } from 'node:crypto';

const TARGET_LEVELS = new Set(['ERROR', 'FATAL', 'WARN']);
const MAX_EVENTS_PER_ENTRY = 5000;
const MAX_ENTRIES = 500;
const DEFAULT_WINDOW_MS = 15 * 60 * 1000;
const FINGERPRINT_RE = /^[0-9a-f]{16}$/;
const ALLOWED_ACTION_IDS = new Set([
  'refresh-state',
  'rcon-list',
  'rcon-tps',
  'plugins-list',
  'fugu-status',
  'fugu-reload',
  'pack-reload',
  'server-restart',
]);
const UUID_RE =
  /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/g;

export function loadDefaultPatterns() {
  const url = new URL('./known-patterns.json', import.meta.url);
  const parsed = JSON.parse(fs.readFileSync(url, 'utf8'));
  if (!Array.isArray(parsed)) {
    throw new TypeError('known-patterns.json must contain an array');
  }
  return parsed;
}

function isValidFingerprint(value) {
  return typeof value === 'string' && FINGERPRINT_RE.test(value);
}

function normalizeText(value) {
  return String(value ?? '')
    .replace(UUID_RE, '<uuid>')
    .replace(/:\d+/g, '')
    .replace(/\d+/g, '#')
    .replace(/\s+/g, ' ')
    .trim();
}

function deriveFingerprint(record, level) {
  if (isValidFingerprint(record.fingerprint)) {
    return record.fingerprint;
  }
  const key = `${level}|${record.source ?? ''}|${record.exceptionClass ?? ''}|${normalizeText(record.message || record.exceptionMessage || '')}`;
  return createHash('sha1').update(key).digest('hex').slice(0, 16);
}

function compilePatterns(patterns) {
  const compiled = [];
  for (const pattern of patterns) {
    if (!pattern || typeof pattern !== 'object') continue;
    const match =
      pattern.match && typeof pattern.match === 'object' ? pattern.match : {};
    const regexes = {};
    let ok = true;
    for (const key of ['exceptionRegex', 'messageRegex', 'sourceRegex']) {
      if (typeof match[key] === 'string' && match[key]) {
        try {
          regexes[key] = new RegExp(match[key], 'i');
        } catch {
          ok = false;
          break;
        }
      }
    }
    if (!ok || Object.keys(regexes).length === 0) continue;
    compiled.push({ pattern, regexes });
  }
  return compiled;
}

function matchPattern(record, compiled) {
  const exceptionHaystack = `${record.exceptionClass ?? ''} ${record.exceptionMessage ?? ''}`;
  const messageHaystack = [record.message, record.exceptionMessage]
    .filter((value) => typeof value === 'string' && value)
    .join('\n');
  const sourceHaystack = String(record.source ?? '');
  for (const { pattern, regexes } of compiled) {
    if (
      regexes.exceptionRegex &&
      !regexes.exceptionRegex.test(exceptionHaystack)
    ) {
      continue;
    }
    if (regexes.messageRegex && !regexes.messageRegex.test(messageHaystack)) {
      continue;
    }
    if (regexes.sourceRegex && !regexes.sourceRegex.test(sourceHaystack)) {
      continue;
    }
    return pattern;
  }
  return null;
}

function patternView(pattern) {
  return {
    id: typeof pattern.id === 'string' ? pattern.id : null,
    category:
      typeof pattern.category === 'string' ? pattern.category : 'unknown',
    severity:
      typeof pattern.severity === 'string' ? pattern.severity : 'error',
    titleJa: typeof pattern.titleJa === 'string' ? pattern.titleJa : '',
    causeJa: typeof pattern.causeJa === 'string' ? pattern.causeJa : '',
    recommendationJa:
      typeof pattern.recommendationJa === 'string'
        ? pattern.recommendationJa
        : '',
    suggestedActions: Array.isArray(pattern.suggestedActions)
      ? pattern.suggestedActions.filter((id) => ALLOWED_ACTION_IDS.has(id))
      : [],
  };
}

function fallbackTitle(source, exceptionClass) {
  const label = source || exceptionClass || '';
  return label ? `未分類のエラー（${label}）` : '未分類のエラー';
}

function severityForLevel(level) {
  if (level === 'FATAL') return 'critical';
  if (level === 'WARN') return 'warn';
  return 'error';
}

function publicEntry(entry) {
  return {
    fingerprint: entry.fingerprint,
    level: entry.level,
    source: entry.source,
    exceptionClass: entry.exceptionClass,
    messageSample: entry.messageSample,
    count: entry.count,
    firstSeen: entry.firstSeen,
    lastSeen: entry.lastSeen,
    isNew: entry.isNew,
    patternId: entry.patternId,
    pattern: entry.pattern
      ? {
          ...entry.pattern,
          suggestedActions: [...entry.pattern.suggestedActions],
        }
      : null,
    titleJa: entry.titleJa,
    severity: entry.severity,
    category: entry.category,
  };
}

export function createErrorDigest({ patterns = [] } = {}) {
  const compiled = compilePatterns(Array.isArray(patterns) ? patterns : []);
  const entries = new Map();

  function enforceEntryCap() {
    while (entries.size > MAX_ENTRIES) {
      let oldestFingerprint = null;
      let oldestLastSeen = Infinity;
      for (const [fingerprint, entry] of entries) {
        if (entry.lastSeen < oldestLastSeen) {
          oldestLastSeen = entry.lastSeen;
          oldestFingerprint = fingerprint;
        }
      }
      if (oldestFingerprint === null) break;
      entries.delete(oldestFingerprint);
    }
  }

  function ingest(record) {
    if (!record || typeof record !== 'object') return null;
    const level = String(record.level || 'ERROR').toUpperCase();
    if (!TARGET_LEVELS.has(level)) return null;
    const fingerprint = deriveFingerprint(record, level);
    const now = Date.now();

    let entry = entries.get(fingerprint);
    const isNewEntry = !entry;
    if (!entry) {
      entry = {
        fingerprint,
        level,
        source: typeof record.source === 'string' ? record.source : '',
        exceptionClass:
          typeof record.exceptionClass === 'string'
            ? record.exceptionClass
            : '',
        messageSample: '',
        count: 0,
        firstSeen: now,
        lastSeen: now,
        isNew: true,
        patternId: null,
        pattern: null,
        titleJa: fallbackTitle(record.source, record.exceptionClass),
        severity: severityForLevel(level),
        category: 'unknown',
        _events: [],
        _exceptionMessage: '',
      };
      entries.set(fingerprint, entry);
    }

    entry.level = level;
    if (typeof record.source === 'string' && record.source) {
      entry.source = record.source;
    }
    if (
      typeof record.exceptionClass === 'string' &&
      record.exceptionClass
    ) {
      entry.exceptionClass = record.exceptionClass;
    }
    if (
      typeof record.exceptionMessage === 'string' &&
      record.exceptionMessage
    ) {
      entry._exceptionMessage = record.exceptionMessage;
    }
    const sample =
      typeof record.message === 'string' && record.message
        ? record.message
        : typeof record.exceptionMessage === 'string'
          ? record.exceptionMessage
          : '';
    if (sample) entry.messageSample = sample;
    entry.count += 1;
    entry.lastSeen = now;
    entry._events.push({ at: now, level });
    if (entry._events.length > MAX_EVENTS_PER_ENTRY) {
      entry._events.splice(
        0,
        entry._events.length - MAX_EVENTS_PER_ENTRY,
      );
    }

    if (!entry.pattern) {
      // Re-evaluate patterns on every ingest while unmatched, using the
      // merged latest sample, so a later record that finally matches flips
      // the entry to known (isNew=false) instead of staying "new" forever.
      const matched = matchPattern(
        {
          source: entry.source,
          exceptionClass: entry.exceptionClass,
          exceptionMessage: entry._exceptionMessage,
          message: entry.messageSample,
        },
        compiled,
      );
      if (matched) {
        const view = patternView(matched);
        entry.pattern = view;
        entry.patternId = view.id;
        entry.titleJa = view.titleJa;
        entry.severity = view.severity;
        entry.category = view.category;
        entry.isNew = false;
      } else {
        entry.patternId = null;
        entry.titleJa = fallbackTitle(entry.source, entry.exceptionClass);
        entry.severity = severityForLevel(level);
        entry.category = 'unknown';
        entry.isNew = true;
      }
    }

    if (isNewEntry) enforceEntryCap();
    return publicEntry(entry);
  }

  function list() {
    return [...entries.values()]
      .sort((a, b) => b.lastSeen - a.lastSeen)
      .map(publicEntry);
  }

  function get(fingerprint) {
    if (!isValidFingerprint(fingerprint)) return null;
    const entry = entries.get(fingerprint);
    return entry ? publicEntry(entry) : null;
  }

  function summaryFor(fingerprint) {
    if (!isValidFingerprint(fingerprint)) return null;
    const entry = entries.get(fingerprint);
    if (!entry || !entry.pattern) return null;
    return {
      ...entry.pattern,
      suggestedActions: [...entry.pattern.suggestedActions],
    };
  }

  function banner(
    nowMs = Date.now(),
    windowMs = DEFAULT_WINDOW_MS,
  ) {
    const now = Number.isFinite(nowMs) ? nowMs : Date.now();
    const window = Number.isFinite(windowMs) && windowMs > 0
      ? windowMs
      : DEFAULT_WINDOW_MS;
    const from = now - window;
    // Prune events older than the retained horizon (at least the default
    // 15 minutes) so repeated banners do not rescan stale history.
    const pruneFrom = now - Math.max(window, DEFAULT_WINDOW_MS);
    let totalErrors = 0;
    let newErrors = 0;
    let knownErrors = 0;
    let lastErrorAt = null;
    let topError = null;
    let topLastCountedAt = null;

    for (const entry of entries.values()) {
      entry._events = entry._events.filter((event) => event.at >= pruneFrom);
      let inWindow = 0;
      let lastCountedAt = null;
      for (const event of entry._events) {
        if (event.at < from || event.at > now) continue;
        const eventLevel = String(event.level || '').toUpperCase();
        if (eventLevel !== 'ERROR' && eventLevel !== 'FATAL') continue;
        inWindow += 1;
        if (lastCountedAt === null || event.at > lastCountedAt) {
          lastCountedAt = event.at;
        }
      }
      if (inWindow === 0) continue;
      totalErrors += inWindow;
      if (entry.isNew) newErrors += inWindow;
      else knownErrors += inWindow;
      if (lastErrorAt === null || lastCountedAt > lastErrorAt) {
        lastErrorAt = lastCountedAt;
      }
      if (
        !topError ||
        inWindow > topError.count ||
        (inWindow === topError.count && lastCountedAt > topLastCountedAt)
      ) {
        topError = {
          fingerprint: entry.fingerprint,
          titleJa: entry.titleJa,
          count: inWindow,
        };
        topLastCountedAt = lastCountedAt;
      }
    }

    return {
      windowMinutes: Math.round(window / 60000),
      totalErrors,
      newErrors,
      knownErrors,
      topError,
      lastErrorAt,
    };
  }

  function reset() {
    entries.clear();
  }

  return { ingest, list, get, summaryFor, banner, reset };
}
