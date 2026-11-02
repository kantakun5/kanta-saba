import fs from "node:fs";

const ERROR_RE = /\bERROR\b|\bSEVERE\b|Exception/;
const STACK_RE = /^\s*at\s|^\s*\.\.\.\s|^\t?at\s|^\s*Caused by:|^\s*Suppressed:/;
const FUGU_VIA_RE = /ViaVersion|ViaBackwards|\bFugu[A-Za-z]|dev\.fugu|\[Fugu/;
const NOTABLE_RE = /BetterModel|bettermodel|PacketEvents|packetevents/i;
// Verify always runs FuguProposalBridge with the development secret. The
// plugin logs this as ERROR on purpose, but it is not a test failure.
const EXPECTED_VERIFY_RE =
  /\[FuguProposalBridge\] FuguProposalBridge is using the DEVELOPMENT shared secret/;

export function openLog(file, startOffset) {
  let offset = Number(startOffset);
  if (!Number.isFinite(offset) || offset < 0) offset = 0;
  let text = "";
  const decoder = new TextDecoder("utf-8", { fatal: false });

  function ensure() {
    if (!fs.existsSync(file)) return;
    const size = fs.statSync(file).size;
    if (offset > size) {
      offset = 0;
      text = "";
    }
    if (size <= offset) return;
    const fd = fs.openSync(file, "r");
    try {
      const length = size - offset;
      const buf = Buffer.alloc(length);
      const read = fs.readSync(fd, buf, 0, length, offset);
      offset += read;
      text += decoder.decode(buf.subarray(0, read), { stream: true });
    } finally {
      fs.closeSync(fd);
    }
  }

  function scanErrors() {
    ensure();
    const lines = text.split(/\r?\n/);
    const blocks = [];
    let i = 0;
    while (i < lines.length) {
      if (!ERROR_RE.test(lines[i])) {
        i += 1;
        continue;
      }
      const block = [lines[i]];
      i += 1;
      while (i < lines.length && STACK_RE.test(lines[i])) {
        block.push(lines[i]);
        i += 1;
      }
      const joined = block.join("\n");
      const expected = EXPECTED_VERIFY_RE.test(joined);
      blocks.push({
        fuguOrVia: !expected && block.some((line) => FUGU_VIA_RE.test(line)),
        notable: NOTABLE_RE.test(joined),
        text: joined.slice(0, 1500),
      });
    }
    return {
      total: blocks.length,
      fuguOrViaCount: blocks.filter((block) => block.fuguOrVia).length,
      lines: blocks.slice(0, 200),
    };
  }

  function textSince(index) {
    ensure();
    const from = Number(index);
    if (!Number.isFinite(from) || from <= 0) return text;
    return text.slice(from);
  }

  function length() {
    ensure();
    return text.length;
  }

  async function waitFor(regex, timeoutMs) {
    const found = await waitForSince(regex, timeoutMs, 0, 200);
    return found.text;
  }

  async function waitForSince(regex, timeoutMs, fromIndex = 0, pollMs = 50) {
    const pattern = regex instanceof RegExp ? regex : new RegExp(regex);
    const started = Date.now();
    const from = Number.isFinite(Number(fromIndex)) && Number(fromIndex) > 0 ? Number(fromIndex) : 0;
    const poll = Number.isFinite(Number(pollMs)) && Number(pollMs) >= 20 ? Number(pollMs) : 50;
    while (Date.now() - started < timeoutMs) {
      ensure();
      const slice = text.slice(from);
      const match = slice.match(pattern);
      if (match) {
        return { text: match[0], end: from + match.index + match[0].length };
      }
      await new Promise((resolve) => setTimeout(resolve, poll));
    }
    throw new Error(`log timeout waiting for ${pattern}`);
  }

  function close() {}

  return { waitFor, waitForSince, textSince, length, scanErrors, close, ensure };
}
