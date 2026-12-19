import fs from 'node:fs';
import { createLogParser } from './log-parser.mjs';

/**
 * Polling tail for a Paper latest.log file. Missing files are waited on.
 * Each delivered batch ends with a parser flush, so a trailing record is
 * reported promptly; partial lines are buffered until their newline arrives.
 */
export function createLogTail({
  filePath,
  initialLines = 500,
  pollMs = 250,
  onRecords,
} = {}) {
  if (!filePath || typeof filePath !== 'string') {
    throw new TypeError('filePath is required');
  }
  const notify = typeof onRecords === 'function' ? onRecords : () => {};
  const intervalMs = Number.isFinite(pollMs) && pollMs > 0 ? pollMs : 250;
  const maxInitial = Number.isFinite(initialLines)
    ? Math.max(0, Math.floor(initialLines))
    : 500;

  let started = false;
  let timer = null;
  let offset = 0;
  let leftover = '';
  let initialized = false;
  let parser = createLogParser();
  let decoder = new TextDecoder('utf-8');

  function safeNotify(records, meta) {
    try {
      notify(records, meta);
    } catch {
      // A consumer error must not kill the tail timer.
    }
  }

  function feed(lines) {
    const out = [];
    for (const line of lines) {
      const record = parser.push(line);
      if (record) out.push(record);
    }
    const flushed = parser.flush();
    if (flushed) out.push(flushed);
    return out;
  }

  function splitComplete(text) {
    const parts = text.split('\n');
    const partial = parts.pop() ?? '';
    const lines = parts.map((line) =>
      line.endsWith('\r') ? line.slice(0, -1) : line,
    );
    return { lines, partial };
  }

  function readInitial() {
    let buf;
    try {
      buf = fs.readFileSync(filePath);
    } catch {
      return false;
    }
    offset = buf.length;
    const text = decoder.decode(buf, { stream: true });
    const { lines, partial } = splitComplete(text);
    leftover = partial;
    const tailLines = maxInitial === 0 ? [] : lines.slice(-maxInitial);
    const records = feed(tailLines);
    initialized = true;
    safeNotify(records, { initial: true, reset: false });
    return true;
  }

  function readReset() {
    const flushed = parser.flush();
    const carried = flushed ? [flushed] : [];
    parser = createLogParser();
    decoder = new TextDecoder('utf-8');
    leftover = '';
    offset = 0;
    let buf;
    try {
      buf = fs.readFileSync(filePath);
    } catch {
      safeNotify(carried, { initial: false, reset: true });
      return;
    }
    offset = buf.length;
    const text = decoder.decode(buf, { stream: true });
    const { lines, partial } = splitComplete(text);
    leftover = partial;
    const records = [...carried, ...feed(lines)];
    safeNotify(records, { initial: false, reset: true });
  }

  function readIncremental(size) {
    const length = size - offset;
    if (length <= 0) return;
    let chunk;
    let fd;
    try {
      fd = fs.openSync(filePath, 'r');
      const buf = Buffer.alloc(length);
      let pos = 0;
      while (pos < length) {
        const read = fs.readSync(fd, buf, pos, length - pos, offset + pos);
        if (read <= 0) break;
        pos += read;
      }
      chunk = buf.subarray(0, pos);
    } catch {
      return;
    } finally {
      if (fd !== undefined) {
        try {
          fs.closeSync(fd);
        } catch {
          // ignore
        }
      }
    }
    offset += chunk.length;
    const text = leftover + decoder.decode(chunk, { stream: true });
    const { lines, partial } = splitComplete(text);
    leftover = partial;
    if (lines.length === 0) return;
    const records = feed(lines);
    if (records.length > 0) {
      safeNotify(records, { initial: false, reset: false });
    }
  }

  function poll() {
    if (!initialized) {
      readInitial();
      return;
    }
    let size;
    try {
      size = fs.statSync(filePath).size;
    } catch {
      return;
    }
    if (size < offset) {
      readReset();
      return;
    }
    if (size > offset) {
      readIncremental(size);
    }
  }

  function start() {
    if (started) return;
    started = true;
    try {
      if (!initialized) readInitial();
    } catch {
      // readInitial tolerates a missing file; never let start() throw for it.
    }
    timer = setInterval(() => {
      try {
        poll();
      } catch {
        // Tolerate transient file errors between polls.
      }
    }, intervalMs);
  }

  function stop() {
    if (timer !== null) {
      clearInterval(timer);
      timer = null;
    }
    started = false;
  }

  function isStarted() {
    return started;
  }

  return { start, stop, isStarted };
}
