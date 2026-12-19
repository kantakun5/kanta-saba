import fs from 'node:fs';
import { createLogParser } from './log-parser.mjs';

const READ_CHUNK_BYTES = 64 * 1024;
const CHECKPOINT_BYTES = 128;

/**
 * Polling tail for a Paper latest.log file. Missing files are waited on.
 * Polls never flush the parser, so a pending record (notably an exception
 * whose stack lines arrive in a later poll) stays buffered until the next
 * log line confirms it. stop() flushes the pending record; a rotation/reset
 * flushes the old pending record, then parser.reset() (ids keep increasing)
 * before the replacement file is re-read from the start.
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
  let identity = null;
  let checkpoints = null;
  const parser = createLogParser();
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

  function identityOf(stat) {
    return {
      ino: stat.ino ?? 0,
      birthtimeMs: stat.birthtimeMs ?? 0,
      mtimeMs: stat.mtimeMs ?? 0,
    };
  }

  function isReplacement(stat) {
    if (!identity) return false;
    if (stat.ino && identity.ino && stat.ino !== identity.ino) return true;
    if (
      stat.birthtimeMs &&
      identity.birthtimeMs &&
      stat.birthtimeMs !== identity.birthtimeMs
    ) {
      return true;
    }
    // Appends only move mtime forward; a backwards mtime on the same path
    // means the file was replaced/copied over.
    if (stat.mtimeMs && identity.mtimeMs && stat.mtimeMs < identity.mtimeMs) {
      return true;
    }
    return false;
  }

  function readExactAt(fd, start, length) {
    const buf = Buffer.alloc(length);
    let pos = 0;
    while (pos < length) {
      const read = fs.readSync(fd, buf, pos, length - pos, start + pos);
      if (read <= 0) break;
      pos += read;
    }
    return buf.subarray(0, pos);
  }

  // Head/tail byte checkpoints catch an in-place overwrite (same inode,
  // same birthtime, larger size) that stat alone cannot distinguish from
  // an append. Appends never alter already-read bytes, so they never mismatch.
  function captureCheckpoints(fd, end) {
    const length = Math.min(CHECKPOINT_BYTES, end);
    if (length <= 0) return { head: Buffer.alloc(0), tail: Buffer.alloc(0) };
    return {
      head: Buffer.from(readExactAt(fd, 0, length)),
      tail: Buffer.from(readExactAt(fd, end - length, length)),
    };
  }

  function checkpointsMatch() {
    if (
      !checkpoints ||
      (checkpoints.head.length === 0 && checkpoints.tail.length === 0)
    ) {
      return true;
    }
    let fd;
    try {
      fd = fs.openSync(filePath, 'r');
      if (checkpoints.head.length > 0) {
        const head = readExactAt(fd, 0, checkpoints.head.length);
        if (head.length !== checkpoints.head.length || !head.equals(checkpoints.head)) {
          return false;
        }
      }
      if (checkpoints.tail.length > 0) {
        if (offset < checkpoints.tail.length) return false;
        const tail = readExactAt(
          fd,
          offset - checkpoints.tail.length,
          checkpoints.tail.length,
        );
        if (tail.length !== checkpoints.tail.length || !tail.equals(checkpoints.tail)) {
          return false;
        }
      }
      return true;
    } catch {
      // Transient open/read failure: defer to the next poll instead of
      // emitting a spurious reset.
      return true;
    } finally {
      closeQuietly(fd);
    }
  }

  function countNewlines(buf) {
    let count = 0;
    for (let i = 0; i < buf.length; i += 1) {
      if (buf[i] === 10) count += 1;
    }
    return count;
  }

  function closeQuietly(fd) {
    if (fd !== undefined) {
      try {
        fs.closeSync(fd);
      } catch {
        // ignore
      }
    }
  }

  function readInitial() {
    let fd;
    let stat;
    try {
      stat = fs.statSync(filePath);
      fd = fs.openSync(filePath, 'r');
    } catch {
      return false;
    }
    try {
      const size = stat.size;
      // Read backwards in chunks until more than maxInitial newlines are
      // covered, so the whole file is never loaded for the initial tail.
      const parts = [];
      let cursor = size;
      let newlines = 0;
      while (cursor > 0 && newlines <= maxInitial) {
        const length = Math.min(READ_CHUNK_BYTES, cursor);
        const start = cursor - length;
        const chunk = readExactAt(fd, start, length);
        if (chunk.length === 0) break;
        parts.unshift(chunk);
        newlines += countNewlines(chunk);
        cursor = start;
        if (chunk.length < length) break;
      }
      let buf = Buffer.concat(parts);
      if (cursor > 0 && buf.length > 0) {
        // Drop the partial first line this segment starts in the middle of.
        const firstNewline = buf.indexOf(10);
        buf = firstNewline >= 0 ? buf.subarray(firstNewline + 1) : Buffer.alloc(0);
      }
      offset = size;
      identity = identityOf(stat);
      checkpoints = captureCheckpoints(fd, size);
      decoder = new TextDecoder('utf-8');
      const text = decoder.decode(buf, { stream: true });
      const { lines, partial } = splitComplete(text);
      leftover = partial;
      const tailLines = maxInitial === 0 ? [] : lines.slice(-maxInitial);
      const records = feed(tailLines);
      initialized = true;
      safeNotify(records, { initial: true, reset: false });
      return true;
    } catch {
      checkpoints = null;
      return false;
    } finally {
      closeQuietly(fd);
    }
  }

  function readReset() {
    const flushed = parser.flush();
    const records = flushed ? [flushed] : [];
    // Reuse the parser so record ids continue across the rotation.
    parser.reset();
    decoder = new TextDecoder('utf-8');
    leftover = '';
    offset = 0;
    let fd;
    let stat;
    try {
      stat = fs.statSync(filePath);
      fd = fs.openSync(filePath, 'r');
    } catch {
      identity = null;
      checkpoints = null;
      safeNotify(records, { initial: false, reset: true });
      return;
    }
    try {
      const size = stat.size;
      let pos = 0;
      while (pos < size) {
        const length = Math.min(READ_CHUNK_BYTES, size - pos);
        const chunk = readExactAt(fd, pos, length);
        if (chunk.length === 0) break;
        pos += chunk.length;
        const text = leftover + decoder.decode(chunk, { stream: true });
        const { lines, partial } = splitComplete(text);
        leftover = partial;
        records.push(...feed(lines));
      }
      offset = pos;
      identity = identityOf(stat);
      checkpoints = captureCheckpoints(fd, pos);
      initialized = true;
    } catch {
      identity = null;
      checkpoints = null;
    } finally {
      closeQuietly(fd);
    }
    safeNotify(records, { initial: false, reset: true });
  }

  function readIncremental(stat) {
    const length = stat.size - offset;
    if (length <= 0) return;
    let fd;
    let chunk;
    let nextCheckpoints = null;
    try {
      fd = fs.openSync(filePath, 'r');
      chunk = readExactAt(fd, offset, length);
      try {
        nextCheckpoints = captureCheckpoints(fd, offset + chunk.length);
      } catch {
        nextCheckpoints = null;
      }
    } catch {
      return;
    } finally {
      closeQuietly(fd);
    }
    offset += chunk.length;
    identity = identityOf(stat);
    if (nextCheckpoints) checkpoints = nextCheckpoints;
    if (chunk.length === 0) return;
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
    let stat;
    try {
      stat = fs.statSync(filePath);
    } catch {
      return;
    }
    if (stat.size < offset || isReplacement(stat) || !checkpointsMatch()) {
      readReset();
      return;
    }
    if (stat.size > offset) {
      readIncremental(stat);
    } else {
      identity = identityOf(stat);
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
    const flushed = parser.flush();
    if (flushed) {
      safeNotify([flushed], { initial: false, reset: false });
    }
  }

  function isStarted() {
    return started;
  }

  return { start, stop, isStarted };
}
