import fs from 'node:fs';
import { createHash } from 'node:crypto';

const TARGET_LEVELS = new Set(['ERROR', 'FATAL', 'WARN']);
const MAX_TIMES_PER_ENTRY = 5000;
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

function normalizeText(value) {
  return String(value ?? '')
    .replace(UUID_RE, '<uuid>')
    .replace(/:\d+/g, '')
    .replace(/\d+/g, '#')
    .replace(/\s+/g, ' ')
    .trim();
}

function deriveFingerprint(record, level) {
  if (typeof record.fingerprint === 'string' && record.fingerprint) {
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
      ? [...pattern.suggestedActions]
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

  function ingest(record) {
    if (!record || typeof record !== 'object') return null;
    const level = String(record.level || 'ERROR').toUpperCase();
    if (!TARGET_LEVELS.has(level)) return null;
    const fingerprint = deriveFingerprint(record, level);
    const now = Date.now();

    let entry = entries.get(fingerprint);
    if (!entry) {
      const matched = matchPattern(record, compiled);
      const view = matched ? patternView(matched) : null;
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
        isNew: !view,
        patternId: view ? view.id : null,
        pattern: view,
        titleJa: view
          ? view.titleJa
          : fallbackTitle(record.source, record.exceptionClass),
        severity: view ? view.severity : severityForLevel(level),
        category: view ? view.category : 'unknown',
        _times: [],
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
    const sample =
      typeof record.message === 'string' && record.message
        ? record.message
        : typeof record.exceptionMessage === 'string'
          ? record.exceptionMessage
          : '';
    if (sample) entry.messageSample = sample;
    if (!entry.pattern) {
      entry.titleJa = fallbackTitle(entry.source, entry.exceptionClass);
      entry.severity = severityForLevel(level);
      entry.category = 'unknown';
    }
    entry.count += 1;
    entry.lastSeen = now;
    entry._times.push(now);
    if (entry._times.length > MAX_TIMES_PER_ENTRY) {
      entry._times.splice(0, entry._times.length - MAX_TIMES_PER_ENTRY);
    }
    return publicEntry(entry);
  }

  function list() {
    return [...entries.values()]
      .sort((a, b) => b.lastSeen - a.lastSeen)
      .map(publicEntry);
  }

  function get(fingerprint) {
    if (typeof fingerprint !== 'string') return null;
    const entry = entries.get(fingerprint);
    return entry ? publicEntry(entry) : null;
  }

  function summaryFor(fingerprint) {
    if (typeof fingerprint !== 'string') return null;
    const entry = entries.get(fingerprint);
    if (!entry || !entry.pattern) return null;
    return {
      ...entry.pattern,
      suggestedActions: [...entry.pattern.suggestedActions],
    };
  }

  function banner(
    nowMs = Date.now(),
    windowMs = 15 * 60 * 1000,
  ) {
    const now = Number.isFinite(nowMs) ? nowMs : Date.now();
    const window = Number.isFinite(windowMs) && windowMs > 0
      ? windowMs
      : 15 * 60 * 1000;
    const from = now - window;
    let totalErrors = 0;
    let newErrors = 0;
    let knownErrors = 0;
    let lastErrorAt = null;
    let topError = null;

    for (const entry of entries.values()) {
      if (entry.level !== 'ERROR' && entry.level !== 'FATAL') continue;
      if (lastErrorAt === null || entry.lastSeen > lastErrorAt) {
        lastErrorAt = entry.lastSeen;
      }
      let inWindow = 0;
      for (const at of entry._times) {
        if (at >= from && at <= now) inWindow += 1;
      }
      if (inWindow === 0) continue;
      totalErrors += inWindow;
      if (entry.isNew) newErrors += inWindow;
      else knownErrors += inWindow;
      if (
        !topError ||
        inWindow > topError.count ||
        (inWindow === topError.count &&
          entry.lastSeen > (topError._lastSeen ?? 0))
      ) {
        topError = {
          fingerprint: entry.fingerprint,
          titleJa: entry.titleJa,
          count: inWindow,
          _lastSeen: entry.lastSeen,
        };
      }
    }
    if (topError) delete topError._lastSeen;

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
