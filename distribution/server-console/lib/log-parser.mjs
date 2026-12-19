import { createHash } from 'node:crypto';

const LINE_RE = /^\[(\d{2}:\d{2}:\d{2})\] \[([^\]]+)\]: ?(.*)$/;
const SOURCE_RE = /^\[([A-Za-z0-9_.\- ]+)\](?:\s+|$)/;
const EXCEPTION_CLASS_RE =
  /^((?:[A-Za-z_$][\w.$]*(?:Exception|Error|Throwable))|Exception|Error|Throwable)(?::\s*(.*))?$/;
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
  let causedBy = false;
  if (body.startsWith('Caused by:')) {
    causedBy = true;
    body = body.slice('Caused by:'.length).trim();
  }
  const match = EXCEPTION_CLASS_RE.exec(body);
  if (!match) return null;
  return {
    exceptionClass: match[1],
    exceptionMessage: (match[2] ?? '').trim(),
    causedBy,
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
    /^\s+Suppressed:(?:\s|$)/.test(line)
  );
}

function finalizeRecord(record) {
  let key;
  if (record.exceptionClass) {
    // Only real stack frames participate in fingerprint frame selection, so
    // a "dev.fugu." mention in the header/message cannot pollute it.
    const frames = record.stack.filter((line) => /^\s+at\s+/.test(line));
    const frame =
      frames.find((line) => /dev\.fugu\./i.test(line)) ?? frames[0] ?? '';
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
    // Preserve unknown levels (e.g. SEVERE) instead of folding them to INFO.
    if (candidate) {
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

function isExceptionPending(record) {
  return Boolean(record && (record.exceptionClass || record.stack.length > 0));
}

function makeStandaloneException(id, text, header) {
  return makeRecord(id, {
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
}

function makePlainRecord(id, text) {
  return makeRecord(id, {
    time: '',
    level: 'INFO',
    thread: '',
    source: '',
    message: text,
    rawLines: [text],
  });
}

/**
 * Streaming Paper log parser. push() returns the previously buffered record
 * once a following line confirms it (or null); flush() returns the buffered
 * record at end of stream (or null). reset() discards the buffered record
 * while keeping the id sequence monotonic. Unknown and empty lines return
 * null and never throw; non-empty plain lines are preserved as records.
 */
export function createLogParser() {
  let nextId = 1;
  let pending = null;

  function finishPending() {
    const done = pending ? finalizeRecord(pending) : null;
    pending = null;
    return done;
  }

  function push(line) {
    if (typeof line !== 'string') return null;
    const text = stripEol(line);
    // A blank line never finalizes a pending exception; a stack frame after
    // the blank still belongs to the same record.
    if (text.trim() === '') return null;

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
      } else {
        pending = makeRecord(nextId, {
          time: '',
          level: 'ERROR',
          thread: '',
          source: '',
          message: text,
          stack: [text],
          rawLines: [text],
        });
        nextId += 1;
      }
      return null;
    }

    const header = parseExceptionHeaderText(text);
    if (header) {
      if (header.causedBy) {
        if (pending && isExceptionPending(pending)) {
          // Cause chain continues the current exception; keep its primary
          // exceptionClass/exceptionMessage.
          pending.rawLines.push(text);
          pending.stack.push(text);
          return null;
        }
        if (pending) {
          pending.rawLines.push(text);
          pending.stack.push(text);
          if (!pending.exceptionClass) {
            pending.exceptionClass = header.exceptionClass;
            pending.exceptionMessage = header.exceptionMessage;
          }
          return null;
        }
        pending = makeStandaloneException(nextId, text, header);
        nextId += 1;
        return null;
      }

      // A new independent exception header never merges into a pending
      // exception record; the previous exception is finalized first.
      if (pending && isExceptionPending(pending)) {
        const done = finishPending();
        pending = makeStandaloneException(nextId, text, header);
        nextId += 1;
        return done;
      }
      if (pending) {
        pending.rawLines.push(text);
        pending.stack.push(text);
        if (!pending.exceptionClass) {
          pending.exceptionClass = header.exceptionClass;
          pending.exceptionMessage = header.exceptionMessage;
        }
        return null;
      }
      pending = makeStandaloneException(nextId, text, header);
      nextId += 1;
      return null;
    }

    // Plain line: when an exception is pending, the exception ends here and
    // the plain line is preserved as the start of its own record.
    if (pending && isExceptionPending(pending)) {
      const done = finishPending();
      pending = makePlainRecord(nextId, text);
      nextId += 1;
      return done;
    }
    if (pending) {
      // Continuation of a not-yet-exception log record (kept in rawLines;
      // standalone plain records also extend their message).
      pending.rawLines.push(text);
      if (
        pending.time === '' &&
        pending.thread === '' &&
        pending.source === '' &&
        !pending.exceptionClass &&
        pending.stack.length === 0
      ) {
        pending.message = pending.message ? `${pending.message}\n${text}` : text;
      }
      return null;
    }
    pending = makePlainRecord(nextId, text);
    nextId += 1;
    return null;
  }

  function flush() {
    if (!pending) return null;
    const done = finalizeRecord(pending);
    pending = null;
    return done;
  }

  function reset() {
    pending = null;
  }

  return { push, flush, reset };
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
