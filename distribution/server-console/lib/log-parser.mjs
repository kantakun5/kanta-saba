import { createHash } from 'node:crypto';

const LEVELS = new Set(['INFO', 'WARN', 'ERROR', 'FATAL', 'DEBUG', 'TRACE']);
const LINE_RE = /^\[(\d{2}:\d{2}:\d{2})\] \[([^\]]+)\]: ?(.*)$/;
const SOURCE_RE = /^\[([A-Za-z0-9_.\- ]+)\](?:\s+|$)/;
const EXCEPTION_CLASS_RE =
  /^([A-Za-z_$][\w.$]*(?:Exception|Error|Throwable))(?::\s*(.*))?$/;
const UUID_RE =
  /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/g;

function normalizeText(value) {
  return String(value ?? '')
    .replace(UUID_RE, '<uuid>')
    .replace(/:\d+/g, '')
    .replace(/\d+/g, '#')
    .replace(/\s+/g, ' ')
    .trim();
}

function sha1_16(text) {
  return createHash('sha1').update(text).digest('hex').slice(0, 16);
}

function parseExceptionHeaderText(text) {
  const trimmed = String(text ?? '').trim();
  if (!trimmed) return null;
  let body = trimmed;
  if (body.startsWith('Caused by:')) {
    body = body.slice('Caused by:'.length).trim();
  }
  const match = EXCEPTION_CLASS_RE.exec(body);
  if (!match) return null;
  return {
    exceptionClass: match[1],
    exceptionMessage: (match[2] ?? '').trim(),
  };
}

function findInlineException(message) {
  const afterSource = String(message).replace(/^\[[^\]]+\]\s*/, '');
  const candidates =
    afterSource === message ? [message] : [afterSource, message];
  for (const candidate of candidates) {
    const parsed = parseExceptionHeaderText(candidate);
    if (parsed) return parsed;
  }
  return null;
}

function isStackLine(line) {
  return (
    /^\s+at\s+/.test(line) ||
    /^\s+\.\.\.\s+\d+\s+more\b/.test(line) ||
    /^\s+Suppressed:\s/.test(line)
  );
}

function finalizeRecord(record) {
  let key;
  if (record.exceptionClass) {
    const frame =
      record.stack.find((line) => /fugu/i.test(line)) ?? record.stack[0] ?? '';
    key = `${record.exceptionClass}|${normalizeText(record.exceptionMessage)}|${normalizeText(frame)}`;
  } else {
    key = `${record.level}|${record.source}|${normalizeText(record.message)}`;
  }
  record.fingerprint = sha1_16(key);
  return record;
}

function makeRecord(id, fields) {
  return {
    id,
    time: fields.time ?? '',
    level: fields.level ?? 'INFO',
    thread: fields.thread ?? '',
    source: fields.source ?? '',
    message: fields.message ?? '',
    exceptionClass: fields.exceptionClass ?? '',
    exceptionMessage: fields.exceptionMessage ?? '',
    stack: fields.stack ?? [],
    fingerprint: '',
    rawLines: fields.rawLines ?? [],
  };
}

function parseTimestampedLine(text, id) {
  const match = LINE_RE.exec(text);
  if (!match) return null;
  const [, time, inner, message] = match;
  const slash = inner.lastIndexOf('/');
  let thread = inner;
  let level = 'INFO';
  if (slash >= 0) {
    const candidate = inner.slice(slash + 1).trim().toUpperCase();
    if (LEVELS.has(candidate)) {
      level = candidate;
      thread = inner.slice(0, slash);
    }
  }
  const sourceMatch = SOURCE_RE.exec(message);
  const source = sourceMatch ? sourceMatch[1] : thread;
  const record = makeRecord(id, {
    time,
    level,
    thread,
    source,
    message,
    rawLines: [text],
  });
  const inline = findInlineException(message);
  if (inline) {
    record.exceptionClass = inline.exceptionClass;
    record.exceptionMessage = inline.exceptionMessage;
  }
  return record;
}

function stripEol(line) {
  return line.replace(/\r?\n$/, '').replace(/\r$/, '');
}

/**
 * Streaming Paper log parser. push() returns the previously buffered record
 * once a following normal log line confirms it (or null); flush() returns
 * the buffered record at end of stream (or null). Unknown and empty lines
 * return null and never throw.
 */
export function createLogParser() {
  let nextId = 1;
  let pending = null;

  function push(line) {
    if (typeof line !== 'string') return null;
    const text = stripEol(line);
    if (text.trim() === '') {
      if (pending && (pending.exceptionClass || pending.stack.length > 0)) {
        const done = finalizeRecord(pending);
        pending = null;
        return done;
      }
      return null;
    }

    const parsed = parseTimestampedLine(text, nextId);
    if (parsed) {
      nextId += 1;
      const completed = pending ? finalizeRecord(pending) : null;
      pending = parsed;
      return completed;
    }

    if (isStackLine(text)) {
      if (pending) {
        pending.stack.push(text);
        pending.rawLines.push(text);
      }
      return null;
    }

    // Continuation lines extend an in-progress exception block (design §3.3).
    if (
      pending &&
      (pending.exceptionClass || pending.stack.length > 0) &&
      !parseExceptionHeaderText(text)
    ) {
      pending.stack.push(text);
      pending.rawLines.push(text);
      return null;
    }

    const header = parseExceptionHeaderText(text);
    if (header) {
      if (!pending) {
        pending = makeRecord(nextId, {
          time: '',
          level: 'ERROR',
          thread: '',
          source: '',
          message: text,
          exceptionClass: header.exceptionClass,
          exceptionMessage: header.exceptionMessage,
          stack: [text],
          rawLines: [text],
        });
        nextId += 1;
      } else {
        pending.rawLines.push(text);
        pending.stack.push(text);
        if (!pending.exceptionClass) {
          pending.exceptionClass = header.exceptionClass;
          pending.exceptionMessage = header.exceptionMessage;
        }
      }
      return null;
    }

    return null;
  }

  function flush() {
    if (!pending) return null;
    const done = finalizeRecord(pending);
    pending = null;
    return done;
  }

  return { push, flush };
}

/** Parse a single timestamped log line (no stack joining). */
let standaloneId = 0;

export function parseLogLine(line) {
  if (typeof line !== 'string') return null;
  const text = stripEol(line);
  if (text.trim() === '') return null;
  standaloneId += 1;
  const record = parseTimestampedLine(text, standaloneId);
  if (!record) {
    standaloneId -= 1;
    return null;
  }
  return finalizeRecord(record);
}
