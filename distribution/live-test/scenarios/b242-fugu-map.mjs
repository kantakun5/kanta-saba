// B-242e Wave 5: FuguMap unified system end-to-end live verification.
//
// 2-Bot (fugubot1/fugubot2 only; fugubot3 is a web-only viewer and never joins MC)
// + FuguMapGateway real HTTP/WS (started by live-test.ps1 for this scenario only)
// + Playwright Chromium. Bots: mineflayer via ctx.bots.

import crypto from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import net from "node:net";
import path from "node:path";

export const budgetMs = 18 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const BOT3 = "fugubot3";
const EMOJI_NAME = "00_maptest";
const EMOJI_ID = "123456789012345678";
const GL_ARGS = [
  "--use-angle=swiftshader",
  "--enable-unsafe-swiftshader",
  "--ignore-gpu-blocklist",
  "--enable-webgl",
  "--disable-gpu-sandbox",
];

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function assertVerify(serverHome) {
  if (!serverHome) return;
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))
  ) {
    throw new Error(`refusing server path ${serverHome}`);
  }
}

function offlineUuid(name) {
  const digest = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  digest[6] = (digest[6] & 0x0f) | 0x30;
  digest[8] = (digest[8] & 0x3f) | 0x80;
  const hex = digest.toString("hex");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20, 32)}`;
}

// Minimal RFC6455 client for the gateway /map/ws endpoint. Needed because the
// Node global WebSocket cannot attach the session Cookie header. Server frames
// from WebSocketHub are unfragmented, but continuations are handled anyway.
class GatewayWsClient {
  constructor(wsUrl, cookieHeader, origin) {
    this.url = new URL(wsUrl);
    this.cookieHeader = cookieHeader;
    this.origin = origin;
    this.messages = [];
    this.binaryCount = 0;
    this.closed = false;
    this.connected = false;
    this.socket = null;
    this.buffer = Buffer.alloc(0);
    this.fragments = [];
    this.fragmentOpcode = 0;
    this.connectError = null;
  }

  connect(timeoutMs = 15_000) {
    const port = this.url.port ? Number(this.url.port) : 80;
    const key = crypto.randomBytes(16).toString("base64");
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        const err = new Error(`ws connect timeout ${this.url.origin}`);
        try {
          this.socket?.destroy();
        } catch {
          // ignore
        }
        reject(err);
      }, timeoutMs);
      const done = (err) => {
        clearTimeout(timer);
        if (err) {
          this.connectError = err;
          reject(err);
        } else {
          resolve();
        }
      };
      const socket = net.connect(port, this.url.hostname);
      this.socket = socket;
      let handshaken = false;
      socket.once("error", (err) => {
        this.closed = true;
        if (!handshaken) done(err instanceof Error ? err : new Error(String(err)));
      });
      socket.on("close", () => {
        this.closed = true;
        this.connected = false;
        if (!handshaken) done(new Error("ws socket closed during handshake"));
      });
      socket.on("connect", () => {
        const lines = [
          `GET ${this.url.pathname} HTTP/1.1`,
          `Host: ${this.url.host}`,
          "Upgrade: websocket",
          "Connection: Upgrade",
          `Sec-WebSocket-Key: ${key}`,
          "Sec-WebSocket-Version: 13",
          `Origin: ${this.origin}`,
          `Cookie: ${this.cookieHeader}`,
          "",
          "",
        ];
        socket.write(lines.join("\r\n"));
      });
      socket.on("data", (chunk) => {
        this.buffer = Buffer.concat([this.buffer, chunk]);
        if (!handshaken) {
          const marker = this.buffer.indexOf("\r\n\r\n");
          if (marker < 0) return;
          const head = this.buffer.subarray(0, marker).toString("latin1");
          const statusLine = head.split("\r\n")[0] || "";
          if (!/^HTTP\/1\.1 101\b/.test(statusLine)) {
            handshaken = true;
            done(new Error(`ws handshake refused: ${statusLine}`));
            try {
              socket.destroy();
            } catch {
              // ignore
            }
            return;
          }
          const expect = crypto
            .createHash("sha1")
            .update(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
            .digest("base64");
          const acceptLine = head
            .split("\r\n")
            .find((line) => /^sec-websocket-accept:/i.test(line));
          if (!acceptLine || !acceptLine.includes(expect)) {
            handshaken = true;
            done(new Error("ws handshake accept key mismatch"));
            try {
              socket.destroy();
            } catch {
              // ignore
            }
            return;
          }
          this.buffer = this.buffer.subarray(marker + 4);
          handshaken = true;
          this.connected = true;
          done(null);
        }
        try {
          this.drainFrames();
        } catch (err) {
          this.closed = true;
          this.connectError = err instanceof Error ? err : new Error(String(err));
        }
      });
    });
  }

  drainFrames() {
    for (;;) {
      if (this.buffer.length < 2) return;
      const b0 = this.buffer[0];
      const b1 = this.buffer[1];
      const fin = (b0 & 0x80) !== 0;
      const opcode = b0 & 0x0f;
      let len = b1 & 0x7f;
      let offset = 2;
      if (len === 126) {
        if (this.buffer.length < offset + 2) return;
        len = this.buffer.readUInt16BE(offset);
        offset += 2;
      } else if (len === 127) {
        if (this.buffer.length < offset + 8) return;
        const big = this.buffer.readBigUInt64BE(offset);
        if (big > 1_048_576n) throw new Error(`ws frame too large: ${big}`);
        len = Number(big);
        offset += 8;
      }
      const masked = (b1 & 0x80) !== 0;
      let mask = null;
      if (masked) {
        if (this.buffer.length < offset + 4) return;
        mask = this.buffer.subarray(offset, offset + 4);
        offset += 4;
      }
      if (this.buffer.length < offset + len) return;
      const payload = Buffer.from(this.buffer.subarray(offset, offset + len));
      if (mask) {
        for (let i = 0; i < payload.length; i += 1) payload[i] ^= mask[i & 3];
      }
      this.buffer = this.buffer.subarray(offset + len);
      this.handleFrame(fin, opcode, payload);
    }
  }

  handleFrame(fin, opcode, payload) {
    if (opcode === 0x9) {
      this.sendFrame(0xa, payload);
      return;
    }
    if (opcode === 0xa) return;
    if (opcode === 0x8) {
      this.closed = true;
      try {
        this.socket?.end();
      } catch {
        // ignore
      }
      return;
    }
    if (opcode === 0x1 || opcode === 0x2) {
      if (fin) {
        this.deliver(opcode, payload);
      } else {
        this.fragmentOpcode = opcode;
        this.fragments = [payload];
      }
      return;
    }
    if (opcode === 0x0) {
      this.fragments.push(payload);
      if (fin) {
        const full = Buffer.concat(this.fragments);
        const op = this.fragmentOpcode;
        this.fragments = [];
        this.fragmentOpcode = 0;
        this.deliver(op, full);
      }
    }
  }

  deliver(opcode, payload) {
    if (opcode === 0x2) {
      this.binaryCount += 1;
      return;
    }
    const text = payload.toString("utf8");
    try {
      this.messages.push(JSON.parse(text));
    } catch {
      this.messages.push({ type: "_raw", text });
    }
    if (this.messages.length > 300) {
      this.messages.splice(0, this.messages.length - 300);
    }
  }

  sendFrame(opcode, payload) {
    if (!this.socket || this.closed) return;
    const mask = crypto.randomBytes(4);
    const len = payload.length;
    let header;
    if (len <= 125) {
      header = Buffer.from([0x80 | opcode, 0x80 | len]);
    } else if (len <= 65_535) {
      header = Buffer.alloc(4);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | 126;
      header.writeUInt16BE(len, 2);
    } else {
      header = Buffer.alloc(10);
      header[0] = 0x80 | opcode;
      header[1] = 0x80 | 127;
      header.writeBigUInt64BE(BigInt(len), 2);
    }
    const masked = Buffer.alloc(len);
    for (let i = 0; i < len; i += 1) masked[i] = payload[i] ^ mask[i & 3];
    this.socket.write(Buffer.concat([header, mask, masked]));
  }

  mark() {
    return this.messages.length;
  }

  findSince(mark, predicate) {
    for (let i = Math.max(0, mark); i < this.messages.length; i += 1) {
      if (predicate(this.messages[i])) return this.messages[i];
    }
    return null;
  }

  async waitSince(mark, predicate, label, timeoutMs = 20_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const hit = this.findSince(mark, predicate);
      if (hit) return hit;
      if (this.closed && !this.connected) {
        throw new Error(`ws closed while waiting for ${label}`);
      }
      await delay(120);
    }
    const recent = this.messages.slice(-4).map((m) => JSON.stringify(m).slice(0, 160));
    throw new Error(`timeout waiting for ws ${label}; recent=[${recent.join(" | ")}] binary=${this.binaryCount}`);
  }

  close() {
    try {
      if (this.socket && !this.closed) {
        this.sendFrame(0x8, Buffer.from([0x03, 0xe8]));
      }
    } catch {
      // ignore
    }
    this.closed = true;
    this.connected = false;
    try {
      this.socket?.end();
    } catch {
      // ignore
    }
    try {
      this.socket?.destroy();
    } catch {
      // ignore
    }
    this.socket = null;
  }
}

export async function run(ctx) {
  assertVerify(process.env.FUGU_SERVER);
  if (!process.env.PLAYWRIGHT_BROWSERS_PATH && process.env.LOCALAPPDATA) {
    process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(process.env.LOCALAPPDATA, "ms-playwright");
  }
  const gwUrl = (
    process.env.FUGU_MAP_GW_URL || `http://127.0.0.1:${process.env.FUGU_MAP_GW_PORT || "8789"}`
  ).replace(/\/+$/, "");
  const gwToken = process.env.FUGU_MAP_GW_DEV_TOKEN || "";
  let shotsDir = (process.env.FUGU_MAP_SHOTS_DIR || "").trim();
  if (!shotsDir) {
    const evidence = process.env.FUGU_EVIDENCE || "";
    shotsDir = evidence
      ? evidence.replace(/\.json$/i, "") + "-mapshots"
      : path.join(process.cwd(), "b242-fugu-map-shots");
  }
  fs.mkdirSync(shotsDir, { recursive: true });
  const shotFiles = [];

  let bot1 = null;
  let bot2 = null;
  let col1 = null;
  let col2 = null;
  let ws1 = null;
  let ws2 = null;
  let ws3 = null;
  let login1 = null;
  let login2 = null;
  let login3 = null;
  let browser = null;
  const monitors = [];
  const lastChatAt = new Map();
  const runStamp = Date.now().toString(36);
  const testPinName = `テスト拠点-${runStamp}`;
  const testEventTitle = `テストイベント-${runStamp}`;
  let createdPinName = "";
  let createdEventId = "";
  let createdEventTitle = "";
  let bodyError = null;

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  function attachCollector(bot) {
    const lines = [];
    let deaths = 0;
    const onMsg = (msg) => {
      const text = strip(msg);
      if (!text) return;
      lines.push(text);
      if (lines.length > 400) lines.shift();
    };
    const onDeath = () => {
      deaths += 1;
    };
    bot.on("messagestr", onMsg);
    bot.on("death", onDeath);
    return {
      bot,
      lines,
      mark: () => lines.length,
      deathMark: () => deaths,
      since: (mark) => lines.slice(mark),
    };
  }

  async function waitBotLine(collector, mark, predicate, label, timeoutMs = 20_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const hit = collector.since(mark).find((line) => predicate(line));
      if (hit) return hit;
      await delay(120);
    }
    const recent = collector.since(mark).slice(-8).join(" | ");
    throw new Error(`timeout waiting for chat ${label} on ${collector.bot.username}; saw=[${recent}]`);
  }

  async function waitUntil(fn, label, timeoutMs = 15_000, intervalMs = 200) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        const value = await fn();
        if (value) return value;
      } catch (err) {
        lastErr = err && err.message ? err.message : String(err);
      }
      await delay(intervalMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  async function chatPaced(bot, text) {
    const nextAt = (lastChatAt.get(bot.username) || 0) + 700;
    const waitMs = nextAt - Date.now();
    if (waitMs > 0) await delay(waitMs);
    lastChatAt.set(bot.username, Date.now());
    bot.chat(text);
  }

  async function botCommand(bot, collector, text, predicate, label, timeoutMs = 20_000) {
    const mark = collector.mark();
    await chatPaced(bot, text);
    return waitBotLine(collector, mark, predicate, label, timeoutMs);
  }

  async function removePinByName(pinName) {
    if (!bot1 || !col1 || !pinName) return false;
    const mark = col1.mark();
    await chatPaced(bot1, "/map pin list");
    const deadline = Date.now() + 8_000;
    let index = null;
    while (Date.now() < deadline) {
      const lines = col1.since(mark);
      for (const line of lines) {
        const m = line.match(/^\s*(\d+)\.\s/);
        if (m && line.includes(pinName)) {
          index = m[1];
          break;
        }
      }
      if (index || lines.some((t) => t.includes("ピンはありません"))) break;
      await delay(150);
    }
    if (!index) return true;
    await botCommand(
      bot1,
      col1,
      `/map pin remove ${index}`,
      (t) =>
        t.includes("ピンを削除しました") ||
        t.includes("ピンを削除できませんでした") ||
        t.includes("ピンが見つかりません"),
      "pin remove cleanup",
      10_000
    );
    return true;
  }

  async function resolveCreatedEventId() {
    if (createdEventId) return createdEventId;
    if (!bot1 || !col1 || !createdEventTitle) return "";
    const mark = col1.mark();
    await chatPaced(bot1, "/map event list");
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      const lines = col1.since(mark);
      for (const line of lines) {
        if (!line.includes(createdEventTitle)) continue;
        const m = line.trim().match(/^(\S+)\s+/);
        if (m) {
          createdEventId = m[1];
          return createdEventId;
        }
      }
      if (lines.some((t) => t.includes("イベントはありません"))) break;
      await delay(150);
    }
    return "";
  }

  async function cleanupMapTestArtifacts(reason) {
    const parts = [];
    if (!bot1 || !col1) return "";
    if (createdEventTitle || createdEventId) {
      try {
        const eventId = await resolveCreatedEventId();
        if (eventId) {
          const line = await botCommand(
            bot1,
            col1,
            `/map event remove ${eventId}`,
            (t) => t.includes("イベントを削除しました") || t.includes("イベントが見つかりません"),
            `${reason}: event remove`,
            10_000
          );
          parts.push(`eventRemove=${line}`);
          createdEventId = "";
          createdEventTitle = "";
        } else {
          parts.push("eventRemove=absent");
          createdEventTitle = "";
        }
      } catch (err) {
        parts.push(`eventRemoveWarn=${err && err.message ? err.message : String(err)}`);
      }
    }
    if (createdPinName) {
      try {
        await removePinByName(createdPinName);
        parts.push("pinRemove=done");
        createdPinName = "";
      } catch (err) {
        parts.push(`pinRemoveWarn=${err && err.message ? err.message : String(err)}`);
      }
    }
    if (parts.length) {
      ctx.note(`cleanupMapTestArtifacts(${reason}): ${parts.join(" | ").slice(0, 600)}`);
    }
    return parts.join(" | ");
  }

  async function restoreBotStateBestEffort() {
    if (!bot1 || !col1) return;
    try {
      await botCommand(
        bot1,
        col1,
        "/coords visibility public",
        (t) => t.includes("TAB座標表示: public"),
        "finally visibility public",
        6_000
      );
    } catch {
      // best effort only
    }
    try {
      await botCommand(
        bot1,
        col1,
        "/party disband",
        (t) => t.includes("パーティを解散しました") || t.includes("パーティに所属していません"),
        "finally party disband",
        6_000
      );
    } catch {
      // best effort only
    }
    if (bot2 && col2) {
      try {
        await botCommand(
          bot2,
          col2,
          "/party leave",
          (t) => t.includes("パーティを脱退しました") || t.includes("パーティに所属していません"),
          "finally party leave",
          6_000
        );
      } catch {
        // best effort only
      }
    }
  }

  function csrfHeaders() {
    return {
      "Content-Type": "application/json",
      Origin: gwUrl,
      "Sec-Fetch-Site": "same-origin",
      "X-Fugu-CSRF": "1",
    };
  }

  // node:http is used for the gateway API (not fetch) so that Origin /
  // Sec-Fetch-Site / X-Forwarded-For headers are sent exactly as given.
  function httpRequestText(method, urlString, headers, bodyText) {
    return new Promise((resolve, reject) => {
      const url = new URL(urlString);
      const finalHeaders = { ...headers };
      if (bodyText) finalHeaders["Content-Length"] = Buffer.byteLength(bodyText);
      const req = http.request(
        {
          hostname: url.hostname,
          port: url.port ? Number(url.port) : 80,
          path: url.pathname + url.search,
          method,
          headers: finalHeaders,
        },
        (res) => {
          const chunks = [];
          res.on("data", (chunk) => chunks.push(chunk));
          res.on("end", () =>
            resolve({
              status: res.statusCode || 0,
              headers: res.headers,
              text: Buffer.concat(chunks).toString("utf8"),
            })
          );
        }
      );
      req.on("error", reject);
      req.setTimeout(15_000, () => req.destroy(new Error(`http timeout ${method} ${url.pathname}`)));
      if (bodyText) req.write(bodyText);
      req.end();
    });
  }

  function parseHttpResponse(raw) {
    let json = null;
    try {
      json = JSON.parse(raw.text);
    } catch {
      json = null;
    }
    const setCookieRaw = raw.headers["set-cookie"];
    const setCookie = Array.isArray(setCookieRaw) ? setCookieRaw : setCookieRaw ? [setCookieRaw] : [];
    return { status: raw.status, json, text: raw.text, headers: raw.headers, setCookie };
  }

  function sessionCookiePair(setCookie) {
    for (const entry of setCookie || []) {
      const pair = String(entry).split(";")[0].trim();
      if (pair.startsWith("fugu_map_sid=")) return pair;
    }
    return "";
  }

  async function devLogin(identity, extraHeaders = {}) {
    const raw = await httpRequestText(
      "POST",
      `${gwUrl}/map/auth/dev-login`,
      {
        ...csrfHeaders(),
        "X-Fugu-Dev-Mock-Token": gwToken,
        ...extraHeaders,
      },
      JSON.stringify(identity)
    );
    const parsed = parseHttpResponse(raw);
    return { ...parsed, cookieHeader: sessionCookiePair(parsed.setCookie) };
  }

  async function authFetch(cookieHeader, suffix, options = {}) {
    const method = options.method || "GET";
    const headers = { Cookie: cookieHeader };
    if (options.csrf && method !== "GET") Object.assign(headers, csrfHeaders());
    else if (options.body) headers["Content-Type"] = "application/json";
    const raw = await httpRequestText(method, `${gwUrl}${suffix}`, headers, options.body ? JSON.stringify(options.body) : null);
    return parseHttpResponse(raw);
  }

  async function pollState(cookieHeader, predicate, label, timeoutMs = 20_000) {
    const deadline = Date.now() + timeoutMs;
    let lastStatus = 0;
    let lastJson = null;
    while (Date.now() < deadline) {
      const res = await authFetch(cookieHeader, "/map/api/state");
      lastStatus = res.status;
      lastJson = res.json;
      if (res.status === 200 && res.json) {
        const value = predicate(res.json);
        if (value) return value;
      }
      await delay(500);
    }
    throw new Error(
      `timeout waiting for state ${label}; lastStatus=${lastStatus} last=${JSON.stringify(lastJson)?.slice(0, 400)}`
    );
  }

  function actorOf(state, name) {
    const actors = Array.isArray(state?.actors) ? state.actors : [];
    return actors.find((a) => (a.name || a.mcName) === name) || null;
  }

  async function shot(page, name) {
    const file = path.join(shotsDir, name);
    await page.screenshot({ path: file, type: "png" });
    shotFiles.push(file);
    return file;
  }

  function monitorPage(page) {
    const bucket = { consoleErrors: [], pageErrors: [], http5xx: [] };
    page.on("console", (msg) => {
      if (msg.type() === "error") {
        let locationUrl = "";
        try {
          locationUrl = msg.location()?.url || "";
        } catch {
          locationUrl = "";
        }
        bucket.consoleErrors.push(locationUrl ? `${msg.text()} @${locationUrl}` : msg.text());
      }
    });
    page.on("pageerror", (err) => {
      bucket.pageErrors.push(String((err && err.message) || err));
    });
    page.on("response", (res) => {
      if (res.status() >= 500) bucket.http5xx.push(`${res.status()} ${res.url()}`);
    });
    monitors.push(bucket);
    return bucket;
  }

  async function openAuthedPage(login, label) {
    const context = await browser.newContext({ viewport: { width: 1280, height: 720 } });
    const cookieValue = (login.cookieHeader.split(";")[0] || "").slice("fugu_map_sid=".length);
    const url = new URL(gwUrl);
    await context.addCookies([
      {
        name: "fugu_map_sid",
        value: cookieValue,
        domain: url.hostname,
        path: "/map",
        httpOnly: true,
        sameSite: "Lax",
      },
    ]);
    const page = await context.newPage();
    monitorPage(page);
    const wsTrace = { urls: [], sentText: [], recvText: [], recvBinaryCount: 0, closes: [] };
    try {
      page.on("websocket", (ws) => {
        let wsUrl = "";
        try {
          wsUrl = ws.url();
          wsTrace.urls.push(wsUrl);
        } catch {
          // ignore trace url failure (non-invasive)
        }
        try {
          ws.on("framesent", (frame) => {
            try {
              const payload = frame?.payload;
              if (typeof payload === "string") {
                wsTrace.sentText.push(payload.slice(0, 1000));
                if (wsTrace.sentText.length > 20) wsTrace.sentText.splice(0, wsTrace.sentText.length - 20);
              }
            } catch {
              // ignore trace frame failure (non-invasive)
            }
          });
        } catch {
          // ignore ws framesent hook failure (non-invasive)
        }
        try {
          ws.on("framereceived", (frame) => {
            try {
              const payload = frame?.payload;
              if (typeof payload === "string") {
                wsTrace.recvText.push(payload.slice(0, 1000));
                if (wsTrace.recvText.length > 20) wsTrace.recvText.splice(0, wsTrace.recvText.length - 20);
              } else if (Buffer.isBuffer(payload)) {
                wsTrace.recvBinaryCount += 1;
              }
            } catch {
              // ignore trace frame failure (non-invasive)
            }
          });
        } catch {
          // ignore ws framereceived hook failure (non-invasive)
        }
        try {
          ws.on("close", () => {
            wsTrace.closes.push(wsUrl || "(unknown url)");
          });
        } catch {
          // ignore ws close hook failure (non-invasive)
        }
      });
    } catch {
      // ignore page websocket hook failure (non-invasive)
    }
    await page.goto(`${gwUrl}/map`, { waitUntil: "domcontentloaded", timeout: 30_000 });
    ctx.note(`authed page opened: ${label}`);
    return { context, page, wsTrace };
  }

  async function assertComputedDisplay(page, selector, expected, label) {
    const actual = await page.evaluate((sel) => {
      const el = document.querySelector(sel);
      if (!el) return null;
      return window.getComputedStyle(el).display;
    }, selector);
    const pass = expected === "none" ? actual === "none" : actual !== null && actual !== "none";
    ctx.note(`displayCheck ${label}: ${selector} getComputedStyle().display=${actual} expected=${expected} pass=${pass}`);
    if (!pass) {
      throw new Error(
        `computed display check failed (${label}): ${selector} expected ${expected}, got ${actual}`
      );
    }
    return actual;
  }

  async function assertElementClass(page, selector, className, shouldBeActive, label) {
    const present = await page.evaluate(
      ({ sel, cls }) => {
        const el = document.querySelector(sel);
        return Boolean(el && el.classList.contains(cls));
      },
      { sel: selector, cls: className }
    );
    const pass = shouldBeActive ? present : !present;
    ctx.note(
      `classCheck ${label}: ${selector} .${className}=${present} expectedActive=${shouldBeActive} pass=${pass}`
    );
    if (!pass) {
      throw new Error(
        `class check failed (${label}): ${selector} .${className} expected active=${shouldBeActive}, got ${present}`
      );
    }
    return present;
  }

  // B-269: opt-in Web 3D motion capture. No-op unless
  // FUGU_MAP_WEB3D_MOTION_DIR is set; callers also guard on the env var so
  // the default run keeps the exact existing timing/order.
  const WEB3D_MOTION_DIR = (process.env.FUGU_MAP_WEB3D_MOTION_DIR || "").trim();
  const WEB3D_MOTION_CLIP = { x: 0, y: 56, width: 896, height: 504 };
  const WEB3D_MOTION_STAGE_DEFAULT = { x: 176.5, y: 73.0, z: 173.5, yawDeg: 135, pitchDeg: 0 };
  function parseWeb3dMotionStage(raw) {
    const fallback = { ...WEB3D_MOTION_STAGE_DEFAULT };
    const text = String(raw || "").trim();
    if (!text) return fallback;
    const parts = text.split(",").map((part) => Number(String(part).trim()));
    if (parts.length < 3 || parts.slice(0, 3).some((value) => !Number.isFinite(value))) return fallback;
    return {
      x: parts[0],
      y: parts[1],
      z: parts[2],
      yawDeg: Number.isFinite(parts[3]) ? parts[3] : fallback.yawDeg,
      pitchDeg: Number.isFinite(parts[4]) ? parts[4] : fallback.pitchDeg,
    };
  }
  const WEB3D_MOTION_STAGE = parseWeb3dMotionStage(process.env.FUGU_MAP_WEB3D_MOTION_STAGE);
  const web3dMotionClips = {};

  function web3dWrapDeg180(deg) {
    let d = Number(deg) || 0;
    while (d > 180) d -= 360;
    while (d <= -180) d += 360;
    return d;
  }

  function web3dYawRadToDeg(rad) {
    return web3dWrapDeg180(-(Number(rad) || 0) * (180 / Math.PI));
  }

  function web3dPitchRadToDeg(rad) {
    return (Number(rad) || 0) * (180 / Math.PI);
  }

  async function captureWeb3dMotionClip(page, label, durationMs, wsTrace = null) {
    if (!WEB3D_MOTION_DIR) return null;
    if (!bot1 || !bot1.entity?.position) {
      throw new Error(`web3d motion capture (${label}): fugubot1 entity unavailable`);
    }
    const clipDir = path.join(WEB3D_MOTION_DIR, label);
    fs.mkdirSync(clipDir, { recursive: true });
    const originalAnchorPos = bot1.entity.position;
    const originalAnchor = {
      x: Number(originalAnchorPos.x),
      y: Number(originalAnchorPos.y),
      z: Number(originalAnchorPos.z),
      yawRad: Number(bot1.entity.yaw || 0),
      pitchRad: Number(bot1.entity.pitch || 0),
    };
    originalAnchor.yawDeg = web3dYawRadToDeg(originalAnchor.yawRad);
    originalAnchor.pitchDeg = web3dPitchRadToDeg(originalAnchor.pitchRad);
    // Capture anchor: replaced with the measured stage position by
    // stageBotForCapture() below; finally restores originalAnchor instead.
    let anchor = { ...originalAnchor };
    let staged = false;
    let sectionsBefore = null;
    let sectionsAfter = null;
    let coordsConfirmed = false;
    let backfillWaitMs = 0;
    const targetIntervalMs = 90;
    const wsBinaryStart = wsTrace && typeof wsTrace.recvBinaryCount === "number" ? wsTrace.recvBinaryCount : null;
    const framePath = (index) => path.join(clipDir, `frame-${String(index).padStart(3, "0")}.png`);

    async function restoreToBestEffort(target) {
      try {
        bot1.setControlState("forward", false);
      } catch {
        // ignore
      }
      try {
        bot1.setControlState("sprint", false);
      } catch {
        // ignore
      }
      try {
        bot1.setControlState("jump", false);
      } catch {
        // ignore
      }
      try {
        await rcon(
          `tp ${BOT1} ${target.x.toFixed(2)} ${target.y.toFixed(2)} ${target.z.toFixed(2)} ${target.yawDeg.toFixed(1)} ${target.pitchDeg.toFixed(1)}`
        );
      } catch {
        // ignore: bot1.look below still attempts to restore facing
      }
      try {
        await bot1.look(target.yawRad, target.pitchRad, true);
      } catch {
        // ignore
      }
      await delay(300);
    }

    // Mid-capture restore (rcon-arc fallback restart): back to the stage anchor.
    async function restoreAnchorBestEffort() {
      await restoreToBestEffort(anchor);
    }

    // CSP (style-src 'self') blocks injected <style> elements, so hide the
    // HUD via direct CSSOM inline-style manipulation instead.
    async function hideMotionHud() {
      try {
        await page.evaluate(() => {
          for (const id of ["pov-hud", "hud-banner"]) {
            const el = document.getElementById(id);
            if (!el) continue;
            if (el.dataset.b269MotionPrevVisibility === undefined) {
              el.dataset.b269MotionPrevVisibility = el.style.getPropertyValue("visibility") || "";
              el.dataset.b269MotionPrevPriority = el.style.getPropertyPriority("visibility") || "";
            }
            el.style.setProperty("visibility", "hidden", "important");
          }
        });
      } catch {
        // ignore
      }
    }

    async function restoreMotionHud() {
      try {
        await page.evaluate(() => {
          for (const id of ["pov-hud", "hud-banner"]) {
            const el = document.getElementById(id);
            if (!el) continue;
            const prev = el.dataset.b269MotionPrevVisibility;
            if (prev === undefined) continue;
            const prevPriority = el.dataset.b269MotionPrevPriority || "";
            el.style.removeProperty("visibility");
            if (prev) el.style.setProperty("visibility", prev, prevPriority);
            delete el.dataset.b269MotionPrevVisibility;
            delete el.dataset.b269MotionPrevPriority;
          }
        });
      } catch {
        // ignore
      }
    }

    function clearFrames() {
      try {
        for (const name of fs.readdirSync(clipDir)) {
          if (/^frame-\d+\.png$/.test(name)) {
            try {
              fs.unlinkSync(path.join(clipDir, name));
            } catch {
              // ignore
            }
          }
        }
      } catch {
        // ignore
      }
    }

    function botSnapshot() {
      const pos = bot1.entity?.position;
      if (!pos) return null;
      return {
        x: Number(pos.x),
        y: Number(pos.y),
        z: Number(pos.z),
        yawRad: Number(bot1.entity.yaw || 0),
        pitchRad: Number(bot1.entity.pitch || 0),
      };
    }

    async function screenshotFrame(index) {
      await page.screenshot({ path: framePath(index), type: "png", clip: WEB3D_MOTION_CLIP });
    }

    async function readRenderSections() {
      try {
        return await page.evaluate(() => {
          const el = document.querySelector("#render-stats");
          if (!el) return null;
          const raw = el.getAttribute("data-sections");
          if (raw === null || raw === "") return null;
          const value = Number(raw);
          return Number.isFinite(value) ? value : null;
        });
      } catch {
        return null;
      }
    }

    // Move fugubot1 onto the showcase stage (terrain/buildings present) and
    // re-anchor capture coordinates there. Original position is restored in
    // the finally block via originalAnchor.
    async function stageBotForCapture() {
      const stage = WEB3D_MOTION_STAGE;
      sectionsBefore = await readRenderSections();
      await rcon(
        `tp ${BOT1} ${stage.x.toFixed(2)} ${stage.y.toFixed(2)} ${stage.z.toFixed(2)} ${stage.yawDeg.toFixed(1)} ${stage.pitchDeg.toFixed(1)}`
      );
      const arriveDeadline = Date.now() + 8_000;
      while (Date.now() < arriveDeadline) {
        const pos = bot1.entity?.position;
        if (
          pos &&
          Math.hypot(Number(pos.x) - stage.x, Number(pos.z) - stage.z) <= 2.5 &&
          Math.abs(Number(pos.y) - stage.y) <= 3
        ) {
          break;
        }
        await delay(200);
      }
      try {
        await bot1.look((-stage.yawDeg * Math.PI) / 180, (stage.pitchDeg * Math.PI) / 180, true);
      } catch {
        // ignore: tp already set facing server-side
      }
      // data-sections>=24 alone is satisfied by stale origin (0,0) sections,
      // so also confirm the POV camera actually focused the stage coords,
      // then give subscribe_chunks backfill time to arrive and render.
      const backfillStart = Date.now();
      coordsConfirmed = false;
      const coordsDeadline = Date.now() + 10_000;
      while (Date.now() < coordsDeadline) {
        try {
          const hit = await page.evaluate((stagePos) => {
            const el = document.querySelector("#coords-readout");
            const text = el ? String(el.textContent || "") : "";
            const m = text.match(/視点\s*X:\s*(-?\d+)\s+Y:\s*(-?\d+)\s+Z:\s*(-?\d+)/);
            if (!m) return false;
            return Math.abs(Number(m[1]) - stagePos.x) <= 8 && Math.abs(Number(m[3]) - stagePos.z) <= 8;
          }, { x: stage.x, z: stage.z });
          if (hit) {
            coordsConfirmed = true;
            break;
          }
        } catch {
          // ignore: recorded only; retry until deadline
        }
        await delay(250);
      }
      await delay(1_400);
      backfillWaitMs = Date.now() - backfillStart;
      const sectionsDeadline = Date.now() + 20_000;
      while (Date.now() < sectionsDeadline) {
        sectionsAfter = await readRenderSections();
        if (sectionsAfter !== null && sectionsAfter >= 24) break;
        await delay(500);
      }
      if (sectionsAfter === null) sectionsAfter = await readRenderSections();
      await delay(600);
      const snap = botSnapshot();
      if (snap) {
        anchor = {
          ...snap,
          yawDeg: web3dYawRadToDeg(snap.yawRad),
          pitchDeg: web3dPitchRadToDeg(snap.pitchRad),
        };
        staged = true;
      }
    }

    try {
      await stageBotForCapture();
      await hideMotionHud();
      await delay(150);

      // Primary capture: actually walk/turn fugubot1 with Mineflayer.
      const walkStart = Date.now();
      let walkFrames = 0;
      let pitchMinDeg = anchor.pitchDeg;
      let pitchMaxDeg = anchor.pitchDeg;
      const yawSweepRad = label === "1p" ? -1.8 : 2.0;
      try {
        try {
          bot1.setControlState("forward", true);
        } catch {
          // ignore
        }
        try {
          bot1.setControlState("sprint", true);
        } catch {
          // ignore
        }
        while (Date.now() - walkStart < durationMs) {
          const frameStart = Date.now();
          const progress = Math.min(1, (frameStart - walkStart) / durationMs);
          const yaw = anchor.yawRad + yawSweepRad * progress;
          const pitchRad = Math.max(
            -1.4,
            Math.min(1.4, anchor.pitchRad + Math.sin(progress * Math.PI * 2) * 0.15)
          );
          const pitchDegNow = web3dPitchRadToDeg(pitchRad);
          pitchMinDeg = Math.min(pitchMinDeg, pitchDegNow);
          pitchMaxDeg = Math.max(pitchMaxDeg, pitchDegNow);
          try {
            bot1.setControlState("jump", progress > 0.42 && progress < 0.5);
          } catch {
            // ignore
          }
          await bot1.look(yaw, pitchRad, true);
          await screenshotFrame(walkFrames);
          walkFrames += 1;
          const waitMs = targetIntervalMs - (Date.now() - frameStart);
          if (waitMs > 0 && Date.now() - walkStart < durationMs) await delay(waitMs);
        }
      } finally {
        try {
          bot1.setControlState("forward", false);
        } catch {
          // ignore
        }
        try {
          bot1.setControlState("sprint", false);
        } catch {
          // ignore
        }
        try {
          bot1.setControlState("jump", false);
        } catch {
          // ignore
        }
      }
      const walkElapsedMs = Date.now() - walkStart;
      const walkEnd = botSnapshot();
      const walkDisplacement = walkEnd ? Math.hypot(walkEnd.x - anchor.x, walkEnd.z - anchor.z) : 0;

      let method = "bot-walk";
      let frames = walkFrames;
      let elapsedMs = walkElapsedMs;
      let endSnap = walkEnd;
      let displacement = walkDisplacement;
      let yawChangeDeg = walkEnd
        ? web3dWrapDeg180(web3dYawRadToDeg(walkEnd.yawRad) - anchor.yawDeg)
        : 0;
      let pitchRangeDeg = pitchMaxDeg - pitchMinDeg;

      if (walkDisplacement < 1.2) {
        // Fallback: smooth RCON arc teleport (radius 2-2.5 blocks, ~3/4 turn).
        clearFrames();
        await restoreAnchorBestEffort();
        method = "rcon-arc";
        const radius = label === "1p" ? 2.0 : 2.35;
        const sweepRad = Math.PI * 1.5;
        const arcStart = Date.now();
        let arcFrames = 0;
        let arcPitchMinDeg = anchor.pitchDeg;
        let arcPitchMaxDeg = anchor.pitchDeg;
        let arcYawChangeDeg = 0;
        let prevYawDeg = null;
        let maxDisplacement = 0;
        let lastArcSnap = null;
        while (Date.now() - arcStart < durationMs) {
          const frameStart = Date.now();
          const progress = Math.min(1, (frameStart - arcStart) / durationMs);
          const theta = sweepRad * progress;
          const x = anchor.x + radius * Math.cos(theta);
          const z = anchor.z + radius * Math.sin(theta);
          const tx = -Math.sin(theta);
          const tz = Math.cos(theta);
          const yawDeg = web3dWrapDeg180(Math.atan2(-tx, tz) * (180 / Math.PI));
          const pitchDeg = anchor.pitchDeg + Math.sin(progress * Math.PI * 2) * 8;
          arcPitchMinDeg = Math.min(arcPitchMinDeg, pitchDeg);
          arcPitchMaxDeg = Math.max(arcPitchMaxDeg, pitchDeg);
          if (prevYawDeg !== null) arcYawChangeDeg += web3dWrapDeg180(yawDeg - prevYawDeg);
          prevYawDeg = yawDeg;
          await rcon(
            `tp ${BOT1} ${x.toFixed(2)} ${anchor.y.toFixed(2)} ${z.toFixed(2)} ${yawDeg.toFixed(1)} ${pitchDeg.toFixed(1)}`
          );
          await delay(30);
          const snap = botSnapshot();
          if (snap) {
            lastArcSnap = snap;
            maxDisplacement = Math.max(maxDisplacement, Math.hypot(snap.x - anchor.x, snap.z - anchor.z));
          }
          await screenshotFrame(arcFrames);
          arcFrames += 1;
          const waitMs = targetIntervalMs - (Date.now() - frameStart);
          if (waitMs > 0 && Date.now() - arcStart < durationMs) await delay(waitMs);
        }
        if (maxDisplacement < 1.2) {
          throw new Error(
            `web3d motion capture (${label}): rcon-arc fallback did not move fugubot1 (maxDisplacement=${maxDisplacement.toFixed(2)})`
          );
        }
        frames = arcFrames;
        elapsedMs = Date.now() - arcStart;
        endSnap = lastArcSnap || botSnapshot();
        displacement = endSnap ? Math.hypot(endSnap.x - anchor.x, endSnap.z - anchor.z) : maxDisplacement;
        yawChangeDeg = arcYawChangeDeg;
        pitchRangeDeg = arcPitchMaxDeg - arcPitchMinDeg;
      }

      const meta = {
        label,
        method,
        frames,
        elapsedMs,
        avgFps: elapsedMs > 0 ? Number((frames / (elapsedMs / 1000)).toFixed(2)) : 0,
        clip: { ...WEB3D_MOTION_CLIP },
        staged,
        stage: { ...WEB3D_MOTION_STAGE },
        sectionsBefore,
        sectionsAfter,
        coordsConfirmed,
        backfillWaitMs,
        originalAnchor: { ...originalAnchor },
        anchor: {
          x: anchor.x,
          y: anchor.y,
          z: anchor.z,
          yawRad: anchor.yawRad,
          pitchRad: anchor.pitchRad,
          yawDeg: anchor.yawDeg,
          pitchDeg: anchor.pitchDeg,
        },
        end: endSnap
          ? {
              x: endSnap.x,
              y: endSnap.y,
              z: endSnap.z,
              yawRad: endSnap.yawRad,
              pitchRad: endSnap.pitchRad,
              yawDeg: web3dYawRadToDeg(endSnap.yawRad),
              pitchDeg: web3dPitchRadToDeg(endSnap.pitchRad),
            }
          : null,
        displacement: Number(displacement.toFixed(3)),
        yawChangeDeg: Number(yawChangeDeg.toFixed(1)),
        pitchRangeDeg: Number(pitchRangeDeg.toFixed(1)),
        wsBinaryReceived:
          wsBinaryStart !== null && wsTrace && typeof wsTrace.recvBinaryCount === "number"
            ? wsTrace.recvBinaryCount - wsBinaryStart
            : null,
        capturedAt: new Date().toISOString(),
      };
      web3dMotionClips[label] = meta;
      fs.mkdirSync(WEB3D_MOTION_DIR, { recursive: true });
      fs.writeFileSync(
        path.join(WEB3D_MOTION_DIR, "motion-capture.json"),
        JSON.stringify(
          { clip: { ...WEB3D_MOTION_CLIP }, clips: web3dMotionClips, updatedAt: new Date().toISOString() },
          null,
          2
        ) + "\n",
        "utf8"
      );
      ctx.note(
        `web3d motion capture ${label}: method=${method} frames=${frames} elapsedMs=${elapsedMs} avgFps=${meta.avgFps} displacement=${meta.displacement} staged=${staged} sections=${sectionsBefore}->${sectionsAfter} coordsConfirmed=${coordsConfirmed} backfillWaitMs=${backfillWaitMs}`
      );
      return meta;
    } finally {
      await restoreMotionHud();
      await restoreToBestEffort(originalAnchor);
    }
  }

  // B-269: pre-stage both bots in Step 1 (right after join) so the gateway
  // has Steps 1-4 to load/generate terrain mesh around the showcase area
  // before Step 5 opens pages. Originals are kept in run scope and are the
  // Step 5 restore target; Step 5 staging must not overwrite them.
  let web3dPreStageOriginal = null;

  function snapshotBotForWeb3dStage(bot) {
    const pos = bot?.entity?.position;
    if (!pos) return null;
    return {
      x: Number(pos.x),
      y: Number(pos.y),
      z: Number(pos.z),
      yawRad: Number(bot.entity.yaw || 0),
      pitchRad: Number(bot.entity.pitch || 0),
    };
  }

  async function stageBotsForWeb3dMotion() {
    if (!WEB3D_MOTION_DIR) return;
    if (web3dPreStageOriginal) return;
    const orig1 = snapshotBotForWeb3dStage(bot1);
    const orig2 = snapshotBotForWeb3dStage(bot2);
    if (!orig1 || !orig2) return;
    web3dPreStageOriginal = { bot1: orig1, bot2: orig2 };
    const stage = WEB3D_MOTION_STAGE;
    const targets = [
      { bot: bot1, name: BOT1, x: stage.x, y: stage.y, z: stage.z },
      { bot: bot2, name: BOT2, x: stage.x - 1.8, y: stage.y, z: stage.z + 0.6 },
    ];
    for (const target of targets) {
      try {
        await rcon(
          `tp ${target.name} ${target.x.toFixed(2)} ${target.y.toFixed(2)} ${target.z.toFixed(2)} ${stage.yawDeg.toFixed(1)} ${stage.pitchDeg.toFixed(1)}`
        );
      } catch {
        // ignore: arrival wait below still polls entity position
      }
      const deadline = Date.now() + 8_000;
      while (Date.now() < deadline) {
        const pos = target.bot.entity?.position;
        if (
          pos &&
          Math.hypot(Number(pos.x) - target.x, Number(pos.z) - target.z) <= 2.5 &&
          Math.abs(Number(pos.y) - target.y) <= 3
        ) {
          break;
        }
        await delay(200);
      }
      try {
        await target.bot.look((-stage.yawDeg * Math.PI) / 180, (stage.pitchDeg * Math.PI) / 180, true);
      } catch {
        // ignore: tp already set facing server-side
      }
    }
    ctx.note(
      `web3d motion prestaged (step1): bot1=${stage.x},${stage.y},${stage.z} bot2=${(stage.x - 1.8).toFixed(1)},${stage.y},${(stage.z + 0.6).toFixed(1)} yawDeg=${stage.yawDeg}`
    );
  }

  try {
    await ctx.step("1. Gateway接続とFail-Closed認証ゲート", async () => {
      if (!gwToken) {
        throw new Error("FUGU_MAP_GW_DEV_TOKEN is not set (live-test.ps1 must start the gateway for b242-fugu-map)");
      }
      bot1 = await ctx.bots.join(BOT1, 90_000);
      bot2 = await ctx.bots.join(BOT2, 90_000);
      col1 = attachCollector(bot1);
      col2 = attachCollector(bot2);
      await rcon(`op ${BOT1}`);
      await rcon(`op ${BOT2}`);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon("minecraft:time set 6000").catch(() => {});
      await rcon(`minecraft:effect give ${BOT1} minecraft:resistance 300 4 true`);
      await rcon(`minecraft:effect give ${BOT2} minecraft:resistance 300 4 true`);
      await rcon("weather clear").catch(() => {});
      await delay(1_000);
      await stageBotsForWeb3dMotion();
      if (WEB3D_MOTION_DIR) {
        // Re-scan terrain around the (now online) bots: the plugin's initial
        // mesh scan at gateway connect time ran before login and only covered
        // spawn (0,0), so the stage chunks have no FM3D in the gateway cache.
        let reloadReply = "";
        let reloadError = "";
        try {
          reloadReply = await rcon("map reload");
        } catch (reloadErr) {
          reloadError = reloadErr && reloadErr.message ? reloadErr.message : String(reloadErr);
        }
        const fetchMapHealth = async () => {
          try {
            const res = await fetch(`${gwUrl}/map/health`, { signal: AbortSignal.timeout(2_000) });
            if (!res.ok) return null;
            return await res.json().catch(() => null);
          } catch {
            return null;
          }
        };
        let sawDisconnect = false;
        const disconnectDeadline = Date.now() + 4_000;
        while (Date.now() < disconnectDeadline) {
          const health = await fetchMapHealth();
          if (health && health.paperConnected === false) {
            sawDisconnect = true;
            break;
          }
          await delay(250);
        }
        if (!sawDisconnect) await delay(400);
        let reconnected = false;
        const reconnectDeadline = Date.now() + 25_000;
        while (Date.now() < reconnectDeadline) {
          const health = await fetchMapHealth();
          if (health && health.ok === true && health.paperConnected === true) {
            reconnected = true;
            break;
          }
          await delay(500);
        }
        if (!reconnected) {
          throw new Error(
            `web3d motion map reload: gateway paperConnected did not recover within 25s (reply=${String(reloadReply).slice(0, 120)}${reloadError ? ` error=${reloadError}` : ""})`
          );
        }
        ctx.note(
          `web3d motion map reload: reply=${String(reloadReply).slice(0, 120)}${reloadError ? ` error=${reloadError}` : ""} sawDisconnect=${sawDisconnect} reconnected=true`
        );
      }

      const uuid1 = String(bot1.player?.uuid || bot1.uuid || "").toLowerCase();
      const uuid2 = String(bot2.player?.uuid || bot2.uuid || "").toLowerCase();
      if (!uuid1 || !uuid2) throw new Error(`bot uuid missing uuid1=${uuid1} uuid2=${uuid2}`);
      if (offlineUuid(BOT1) !== uuid1 || offlineUuid(BOT2) !== uuid2) {
        throw new Error(`offline uuid mismatch bots=${uuid1},${uuid2} computed=${offlineUuid(BOT1)},${offlineUuid(BOT2)}`);
      }
      const identity1 = {
        discordUserId: "100000000000000001",
        mcUuid: uuid1,
        mcName: BOT1,
        discordName: BOT1,
      };
      const identity2 = {
        discordUserId: "100000000000000002",
        mcUuid: uuid2,
        mcName: BOT2,
        discordName: BOT2,
      };

      await waitUntil(
        async () => {
          const res = await fetch(`${gwUrl}/map/health`, { signal: AbortSignal.timeout(2_000) });
          if (!res.ok) return null;
          const json = await res.json().catch(() => null);
          return json && json.ok === true && json.paperConnected === true ? json : null;
        },
        "gateway health ok+paperConnected",
        30_000,
        500
      );

      const unauthMap = await fetch(`${gwUrl}/map`, { redirect: "manual" });
      const unauthLocation = unauthMap.headers.get("location") || "";
      await unauthMap.text().catch(() => {});
      if (unauthMap.status !== 302 || !unauthLocation.includes("/map/login")) {
        throw new Error(`unauth /map expected 302 to /map/login, got status=${unauthMap.status} location=${unauthLocation}`);
      }
      const unauthState = await fetch(`${gwUrl}/map/api/state`, { redirect: "manual" });
      await unauthState.text().catch(() => {});
      if (unauthState.status !== 401) {
        throw new Error(`unauth /map/api/state expected 401, got ${unauthState.status}`);
      }

      for (const uiTextureName of ["stone-panel.png", "spruce-header.png"]) {
        const uiTextureRes = await fetch(`${gwUrl}/map/assets/ui/${uiTextureName}`, { redirect: "manual" });
        const uiTextureContentType = uiTextureRes.headers.get("content-type") || "";
        const uiTextureBody = new Uint8Array(await uiTextureRes.arrayBuffer());
        if (uiTextureRes.status !== 200) {
          throw new Error(`unauth UI texture ${uiTextureName} expected HTTP 200, got ${uiTextureRes.status}`);
        }
        if (!uiTextureContentType.includes("image/png")) {
          throw new Error(
            `unauth UI texture ${uiTextureName} expected Content-Type image/png, got ${uiTextureContentType}`
          );
        }
        const PNG_SIGNATURE = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
        if (
          uiTextureBody.length < PNG_SIGNATURE.length ||
          PNG_SIGNATURE.some((byte, i) => uiTextureBody[i] !== byte)
        ) {
          throw new Error(
            `unauth UI texture ${uiTextureName} body does not start with PNG signature (len=${uiTextureBody.length})`
          );
        }
      }
      const uiTextureMissingRes = await fetch(`${gwUrl}/map/assets/ui/nonexistent-uiv2.png`, {
        redirect: "manual",
      });
      await uiTextureMissingRes.arrayBuffer().catch(() => new ArrayBuffer(0));
      if (uiTextureMissingRes.status !== 404) {
        throw new Error(
          `unauth UI texture nonexistent-uiv2.png expected HTTP 404, got ${uiTextureMissingRes.status}`
        );
      }
      ctx.note(
        "ui textures verified unauth: stone-panel.png,spruce-header.png HTTP 200 image/png PNG signature, nonexistent-uiv2.png HTTP 404"
      );

      // B-242g: self-hosted IBM Plex fonts must be reachable without cookies
      // (the unauthenticated login page needs them); unknown / OFL files stay 404.
      const fontsCssRes = await fetch(`${gwUrl}/map/assets/fonts.css`, { redirect: "manual" });
      const fontsCssContentType = fontsCssRes.headers.get("content-type") || "";
      const fontsCssBody = await fontsCssRes.text();
      if (fontsCssRes.status !== 200) {
        throw new Error(`unauth fonts.css expected HTTP 200, got ${fontsCssRes.status}`);
      }
      if (!fontsCssContentType.includes("text/css")) {
        throw new Error(`unauth fonts.css expected Content-Type text/css, got ${fontsCssContentType}`);
      }
      if (!fontsCssBody.includes("IBM Plex Sans JP") || !fontsCssBody.includes("IBM Plex Mono")) {
        throw new Error(
          `unauth fonts.css body missing IBM Plex Sans JP / IBM Plex Mono: ${fontsCssBody.slice(0, 300)}`
        );
      }
      for (const woff2Name of [
        "ibm-plex-sans-jp-latin-400-normal.woff2",
        "ibm-plex-mono-latin-400-normal.woff2",
      ]) {
        const woff2Res = await fetch(`${gwUrl}/map/assets/fonts/${woff2Name}`, { redirect: "manual" });
        const woff2ContentType = woff2Res.headers.get("content-type") || "";
        const woff2Body = new Uint8Array(await woff2Res.arrayBuffer());
        if (woff2Res.status !== 200) {
          throw new Error(`unauth font ${woff2Name} expected HTTP 200, got ${woff2Res.status}`);
        }
        if (!woff2ContentType.includes("font/woff2")) {
          throw new Error(`unauth font ${woff2Name} expected Content-Type font/woff2, got ${woff2ContentType}`);
        }
        const WOFF2_SIGNATURE = [0x77, 0x4f, 0x46, 0x32]; // "wOF2"
        if (
          woff2Body.length < WOFF2_SIGNATURE.length ||
          WOFF2_SIGNATURE.some((byte, i) => woff2Body[i] !== byte)
        ) {
          throw new Error(
            `unauth font ${woff2Name} body does not start with WOFF2 signature wOF2 (len=${woff2Body.length} first4=${Array.from(woff2Body.slice(0, 4)).join(",")})`
          );
        }
      }
      for (const fontMissingName of ["nonexistent-b242g.woff2", "OFL-IBM-PLEX.txt"]) {
        const fontMissingRes = await fetch(`${gwUrl}/map/assets/fonts/${fontMissingName}`, {
          redirect: "manual",
        });
        await fontMissingRes.arrayBuffer().catch(() => new ArrayBuffer(0));
        if (fontMissingRes.status !== 404) {
          throw new Error(`unauth font ${fontMissingName} expected HTTP 404, got ${fontMissingRes.status}`);
        }
      }
      ctx.note(
        "ibm fonts verified unauth: fonts.css HTTP 200 text/css (IBM Plex Sans JP + IBM Plex Mono), ibm-plex-sans-jp-latin-400-normal.woff2 + ibm-plex-mono-latin-400-normal.woff2 HTTP 200 font/woff2 wOF2 signature, nonexistent-b242g.woff2 + OFL-IBM-PLEX.txt HTTP 404"
      );

      const forwarded = await devLogin(identity1, { "X-Forwarded-For": "127.0.0.1" });
      if (forwarded.status !== 403) {
        throw new Error(`dev-login with forwarded header expected 403, got ${forwarded.status} body=${forwarded.text.slice(0, 200)}`);
      }

      login1 = await devLogin(identity1);
      if (login1.status !== 200 || !login1.cookieHeader) {
        throw new Error(`dev-login ${BOT1} failed status=${login1.status} body=${login1.text.slice(0, 200)}`);
      }
      login2 = await devLogin(identity2);
      if (login2.status !== 200 || !login2.cookieHeader) {
        throw new Error(`dev-login ${BOT2} failed status=${login2.status} body=${login2.text.slice(0, 200)}`);
      }

      const csrfLess = await authFetch(login1.cookieHeader, "/map/api/chat", {
        method: "POST",
        body: { message: "csrfなしテスト" },
        csrf: false,
      });
      if (csrfLess.status !== 403) {
        throw new Error(`CSRF-less POST /map/api/chat expected 403, got ${csrfLess.status} body=${csrfLess.text.slice(0, 200)}`);
      }

      const { chromium } = await import("playwright");
      browser = await chromium.launch({ headless: true, args: GL_ARGS });
      const anonContext = await browser.newContext({ viewport: { width: 1280, height: 720 } });
      const anonPage = await anonContext.newPage();
      monitorPage(anonPage);
      await anonPage.goto(`${gwUrl}/map/login`, { waitUntil: "domcontentloaded", timeout: 30_000 });
      const gateText = await anonPage.evaluate(() => document.body?.textContent || "");
      if (!gateText.includes("Fugu Map") || !gateText.includes("Discord")) {
        throw new Error(`login gate text missing Fugu Map/Discord: ${gateText.slice(0, 200)}`);
      }
      const shotGate = await shot(anonPage, "04-web-auth-gate.png");
      await anonPage.goto(`${gwUrl}/map/login?error=unlinked`, { waitUntil: "domcontentloaded", timeout: 30_000 });
      const deniedText = await anonPage.evaluate(() => document.body?.textContent || "");
      if (!deniedText.includes("紐付け")) {
        throw new Error(`login denied text missing unlinked message: ${deniedText.slice(0, 200)}`);
      }
      const shotDenied = await shot(anonPage, "04b-web-auth-denied.png");
      await anonContext.close().catch(() => {});

      ws1 = new GatewayWsClient(`${gwUrl.replace(/^http/, "ws")}/map/ws`, login1.cookieHeader, gwUrl);
      await ws1.connect(15_000);
      ws2 = new GatewayWsClient(`${gwUrl.replace(/^http/, "ws")}/map/ws`, login2.cookieHeader, gwUrl);
      await ws2.connect(15_000);
      ctx.note(`screenshots: ${shotGate} ${shotDenied}`);
      return `health ok unauth302/401 forwarded403 csrf403 shots=04,04b ws1+ws2 open (binary=${ws1.binaryCount + ws2.binaryCount})`;
    }, 240_000);

    await ctx.step("2. パーティ・位置バイパス・ピン・共有・イベント", async () => {
      await botCommand(bot1, col1, "/party create", (t) => t.includes("探索パーティ(最大8人)を作成しました"), "party create");
      const inviteMark2 = col2.mark();
      const inviteLine = await botCommand(bot1, col1, `/party invite ${BOT2}`, (t) => t.includes("招待しました"), "party invite");
      const inviteHeard = await waitBotLine(col2, inviteMark2, (t) => t.includes("招待されました"), "party invite notice", 10_000);
      const acceptLine = await botCommand(bot2, col2, `/party accept ${BOT1}`, (t) => t.includes("パーティに参加しました"), "party accept");
      await botCommand(bot1, col1, "/coords visibility hidden", (t) => t.includes("TAB座標表示: hidden"), "visibility hidden");

      const precise = await pollState(
        login2.cookieHeader,
        (state) => {
          const actor = actorOf(state, BOT1);
          if (!actor || actor.approximate === true) return null;
          const level = String(actor.displayLevel || "");
          if (level && level !== "FULL_DETAIL") return null;
          const pos = bot1.entity?.position;
          if (!pos) return null;
          const dx = Number(actor.x || 0) - pos.x;
          const dz = Number(actor.z || 0) - pos.z;
          const dy = Number(actor.y || 0) - pos.y;
          if (Math.hypot(dx, dz) <= 3 && Math.abs(dy) <= 2.5) return actor;
          return null;
        },
        "party bypass precise fugubot1 for fugubot2",
        25_000
      );

      createdPinName = testPinName;
      await botCommand(bot1, col1, `/map pin add ${testPinName}`, (t) => t.includes("ピンを作成しました"), "pin add");
      const pinListLine = await botCommand(
        bot1,
        col1,
        "/map pin list",
        (t) => t.includes(testPinName),
        "pin list",
        20_000
      );

      const coordsMark2 = col2.mark();
      await chatPaced(bot1, "/coords");
      await waitBotLine(
        col2,
        coordsMark2,
        (t) => t.includes("[座標]") && t.includes(BOT1) && /-?\d+/.test(t),
        "coords share broadcast to fugubot2",
        15_000
      );

      createdEventTitle = testEventTitle;
      const eventLine = await botCommand(
        bot1,
        col1,
        `/map event add 40 ${testEventTitle}`,
        (t) => t.includes("イベントを作成しました"),
        "map event add"
      );
      const eventIdMatch = eventLine.match(/イベントを作成しました[:：]\s*(\S+)/);
      if (eventIdMatch) createdEventId = eventIdMatch[1];
      await pollState(
        login2.cookieHeader,
        (state) => {
          const events = Array.isArray(state.events) ? state.events : [];
          return events.some((e) => String(e.title || "").includes(testEventTitle)) ? true : null;
        },
        "admin event visible in /map/api/state",
        25_000
      );

      await botCommand(bot2, col2, "/party leave", (t) => t.includes("パーティを脱退しました"), "party leave");
      await pollState(
        login2.cookieHeader,
        (state) => (actorOf(state, BOT1) ? null : true),
        "fugubot1 hidden again after party leave",
        25_000
      );
      const disbandLine = await botCommand(bot1, col1, "/party disband", (t) => t.includes("パーティを解散しました"), "party disband");
      await botCommand(bot1, col1, "/coords visibility public", (t) => t.includes("TAB座標表示: public"), "visibility public restore");
      const cleanupResult = await cleanupMapTestArtifacts("step2-end");

      return `invite=(${inviteLine}/${inviteHeard}) accept=${acceptLine} precise=(${precise.name} level=${precise.displayLevel || "?"}) pin=${pinListLine} event=${eventLine} disband=${disbandLine} cleanup=${cleanupResult}`;
    }, 240_000);

    await ctx.step("3. 死亡3状態と地面回収/nav death", async () => {
      const hasSword = () => {
        try {
          return (bot1.inventory.items() || []).some((item) => item && item.name === "diamond_sword");
        } catch {
          return false;
        }
      };
      async function killAndRespawn(label) {
        const deathMark = col1.deathMark();
        await rcon(`kill ${BOT1}`);
        await waitUntil(
          () => col1.deathMark() > deathMark || bot1.health <= 0,
          `${label} death event`,
          15_000,
          150
        );
        const deadline = Date.now() + 25_000;
        const waitStartedAt = Date.now();
        let triedRespawn = false;
        while (Date.now() < deadline) {
          if (bot1.health > 0) break;
          if (!triedRespawn && Date.now() - waitStartedAt > 3_000) {
            try {
              bot1.respawn();
            } catch {
              // mineflayer auto-respawn may already be in flight
            }
            triedRespawn = true;
          }
          await delay(300);
        }
        if (!(bot1.health > 0)) throw new Error(`${label}: fugubot1 did not respawn (health=${bot1.health})`);
        await delay(800);
        if (bot1.currentWindow) {
          try {
            bot1.closeWindow(bot1.currentWindow);
          } catch {
            // ignore window close race
          }
          await delay(400);
        }
      }
      async function navDeath(label) {
        return botCommand(
          bot1,
          col1,
          "/map nav death",
          (t) =>
            t.includes("死亡地点へ案内を開始しました") ||
            t.includes("アクティブな死亡記録はありません") ||
            t.includes("死亡地点への案内を開始できませんでした"),
          label,
          20_000
        );
      }
      async function teleportToDeathPos(pos) {
        await rcon(`tp ${BOT1} ${pos.x} ${pos.y} ${pos.z}`);
        await waitUntil(
          () => {
            const p = bot1.entity?.position;
            return p && Math.hypot(p.x - pos.x, p.z - pos.z) <= 2.5 && Math.abs(p.y - pos.y) <= 3;
          },
          "teleport to death pos",
          8_000,
          150
        );
        try {
          bot1.setControlState("jump", true);
          await delay(350);
          bot1.setControlState("jump", false);
        } catch {
          // jump is a pickup aid only
        }
      }

      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:diamond_sword 1`);
      await rcon(`give ${BOT1} minecraft:diamond_chestplate 1`);
      await waitUntil(() => hasSword(), "test equipment given", 8_000, 150);
      const anchor = bot2.entity?.position;
      if (!anchor) throw new Error("fugubot2 position unavailable for death arena");
      const arenaPos = { x: anchor.x + 2.5, y: anchor.y, z: anchor.z + 0.5 };
      bot1.physicsEnabled = true;
      await rcon(`tp ${BOT1} ${arenaPos.x} ${arenaPos.y} ${arenaPos.z}`);
      await waitUntil(
        () => {
          const p = bot1.entity?.position;
          return p && Math.hypot(p.x - arenaPos.x, p.z - arenaPos.z) <= 2.5;
        },
        "death arena teleport",
        8_000,
        150
      );
      await delay(500);
      const deathPos = {
        x: Number(bot1.entity.position.x),
        y: Number(bot1.entity.position.y),
        z: Number(bot1.entity.position.z),
      };

      await killAndRespawn("first death");
      const nav1 = await navDeath("nav death after first death");
      let recovered = false;
      let branch = "";
      let nav2 = "";
      if (hasSword()) {
        recovered = true;
        branch = "inventory-after-respawn";
      } else {
        await teleportToDeathPos(deathPos);
        await waitUntil(() => hasSword(), "ground pickup after first death", 8_000, 200).catch(() => {});
        if (hasSword()) {
          recovered = true;
          branch = "ground-drop-pickup";
        }
      }
      if (recovered) {
        nav2 = await navDeath("nav death after recovery");
      } else {
        // DeathKeep escrow branch: a naked second death drops the held escrow
        // to the ground without burying the first record (EMPTY_DEATH stays
        // separate), which is the recovery path that works for both configs.
        await killAndRespawn("naked second death (escrow drop)");
        nav2 = await navDeath("nav death after naked re-death");
        await teleportToDeathPos(deathPos);
        await waitUntil(() => hasSword(), "escrow ground pickup", 10_000, 200).catch(() => {});
        recovered = hasSword();
        branch = recovered ? "escrow-drop-after-naked-redeath" : "escrow-held-nav-only";
      }
      await botCommand(bot1, col1, "/map nav stop", (t) => t.includes("案内を終了しました"), "nav stop").catch(
        async () => {
          await chatPaced(bot1, "/map nav stop");
        }
      );
      const navStarted =
        nav1.includes("案内を開始しました") || nav2.includes("案内を開始しました");
      if (!navStarted) {
        throw new Error(`nav death never started: nav1=${nav1} nav2=${nav2}`);
      }
      if (!recovered && !nav1.includes("案内を開始しました")) {
        throw new Error(`death recovery not proven: branch=${branch} nav1=${nav1} nav2=${nav2}`);
      }
      await rcon(`minecraft:effect give ${BOT1} minecraft:resistance 300 4 true`);
      return `branch=${branch} deathPos=${deathPos.x.toFixed(1)},${deathPos.y.toFixed(1)},${deathPos.z.toFixed(1)} recovered=${recovered} nav1=${nav1} nav2=${nav2}`;
    }, 240_000);

    await ctx.step("4. 絵文字同期・双方向チャット・全経路囁き", async () => {
      const injectEmojiReply = await rcon(`fugudiscord inject-emoji ${EMOJI_NAME} ${EMOJI_ID} false`);
      if (!injectEmojiReply.includes(EMOJI_NAME)) {
        throw new Error(`inject-emoji failed: ${injectEmojiReply.slice(0, 200)}`);
      }
      await waitUntil(
        async () => {
          const res = await authFetch(login1.cookieHeader, "/map/api/emojis");
          if (res.status !== 200 || !res.json || !Array.isArray(res.json.emojis)) return null;
          const hit = res.json.emojis.find(
            (entry) =>
              (entry.name === EMOJI_NAME || entry.alias === EMOJI_NAME) && String(entry.id) === EMOJI_ID
          );
          return hit || null;
        },
        "GET /map/api/emojis contains 00_maptest",
        25_000,
        500
      );

      const webChatText = `こんにちは :${EMOJI_NAME}: @everyone`;
      const mcMark2 = col2.mark();
      const wsMarkWeb = ws1.mark();
      const webChatRes = await authFetch(login1.cookieHeader, "/map/api/chat", {
        method: "POST",
        body: { message: webChatText },
        csrf: true,
      });
      if (webChatRes.status !== 200 || (webChatRes.json && webChatRes.json.ok === false)) {
        throw new Error(
          `POST /map/api/chat failed status=${webChatRes.status} body=${webChatRes.text.slice(0, 300)}`
        );
      }
      const webLine = await waitBotLine(
        col2,
        mcMark2,
        (t) => t.includes("[Web]") && t.includes("こんにちは"),
        "web chat delivered to MC fugubot2",
        20_000
      );
      await delay(1_500);
      const webCount = col2.since(mcMark2).filter((t) => t.includes("[Web]") && t.includes("こんにちは")).length;
      if (webCount !== 1) {
        throw new Error(`web chat MC duplicate/missing count=${webCount} line=${webLine}`);
      }
      // The rendered MC line must not contain a Discord mention tag or the raw
      // emoji snowflake (component insertion payloads are not rendered text).
      if (webLine.includes("<@") || webLine.includes(EMOJI_ID)) {
        throw new Error(`web chat leaked mention tag or emoji snowflake on MC: ${webLine}`);
      }
      const wsWeb = await ws1.waitSince(
        wsMarkWeb,
        (m) => m.type === "chat" && m.source === "WEB" && String(m.message || "").includes("こんにちは"),
        "ws chat source=WEB",
        20_000
      );

      const wsMarkMc = ws1.mark();
      await chatPaced(bot1, "MCからのテストチャット");
      const wsMc = await ws1.waitSince(
        wsMarkMc,
        (m) => m.type === "chat" && m.source === "MC" && String(m.message || "").includes("MCからのテストチャット"),
        "ws chat source=MC",
        20_000
      );

      const wsMarkDc = ws1.mark();
      const injectReply = await rcon("fugudiscord inject TestDcUser テストDiscord");
      const wsDc = await ws1.waitSince(
        wsMarkDc,
        (m) => m.type === "chat" && m.source === "DISCORD" && String(m.message || "").includes("テストDiscord"),
        "ws chat source=DISCORD",
        20_000
      );

      // Web-only viewer: fugubot3 never joins MC, only dev-login + WS.
      const uuid3 = offlineUuid(BOT3);
      login3 = await devLogin({
        discordUserId: "100000000000000003",
        mcUuid: uuid3,
        mcName: BOT3,
        discordName: BOT3,
      });
      if (login3.status !== 200 || !login3.cookieHeader) {
        throw new Error(`dev-login ${BOT3} failed status=${login3.status} body=${login3.text.slice(0, 200)}`);
      }
      ws3 = new GatewayWsClient(`${gwUrl.replace(/^http/, "ws")}/map/ws`, login3.cookieHeader, gwUrl);
      await ws3.connect(15_000);
      await waitUntil(
        async () => {
          const res = await authFetch(login1.cookieHeader, "/map/api/whisper/targets");
          if (res.status !== 200 || !res.json || !Array.isArray(res.json.targets)) return null;
          const hit = res.json.targets.find((entry) => {
            const name = entry.name || entry.targetName || entry.mcName;
            const viewing = entry.viewingWeb === true || entry.viewing === true || entry.web === true;
            return name === BOT3 && viewing;
          });
          return hit || null;
        },
        "whisper targets contains web-only fugubot3 viewingWeb",
        15_000,
        500
      );

      const ws3Mark1 = ws3.mark();
      const wMark1 = col1.mark();
      await chatPaced(bot1, `/w ${BOT3} ウェブ宛てテスト`);
      const webOnlyNotice = await waitBotLine(col1, wMark1, (t) => t.includes("[Web閲覧中へ送信]"), "web-only notice to MC sender", 20_000);
      const wsWhisper1 = await ws3.waitSince(
        ws3Mark1,
        (m) => m.type === "whisper" && String(m.message || "").includes("ウェブ宛てテスト"),
        "ws whisper MC->web-only",
        20_000
      );

      const replyRes = await authFetch(login3.cookieHeader, "/map/api/whisper", {
        method: "POST",
        body: { reply: true, message: "ウェブからの返信テスト" },
        csrf: true,
      });
      if (replyRes.status !== 200 || (replyRes.json && replyRes.json.ok === false)) {
        throw new Error(
          `POST /map/api/whisper reply failed status=${replyRes.status} body=${replyRes.text.slice(0, 300)}`
        );
      }
      await waitBotLine(
        col1,
        wMark1,
        (t) => t.includes("[Whisper]") && t.includes(BOT3) && t.includes("ウェブからの返信テスト"),
        "web reply delivered to MC fugubot1",
        20_000
      );

      const ws3Mark2 = ws3.mark();
      await chatPaced(bot1, "/r MCからの返信テスト");
      await ws3.waitSince(
        ws3Mark2,
        (m) => m.type === "whisper" && String(m.message || "").includes("MCからの返信テスト"),
        "ws whisper MC /r roundtrip",
        20_000
      );
      await delay(1_200);

      await botCommand(
        bot1,
        col1,
        "/w @a セレクタテスト",
        (t) => t.includes("ターゲットセレクタは使用できません"),
        "MC @a selector rejected"
      );
      const selectorWeb = await authFetch(login1.cookieHeader, "/map/api/whisper", {
        method: "POST",
        body: { targetName: "@a", message: "セレクタテスト" },
        csrf: true,
      });
      if (selectorWeb.status !== 400) {
        throw new Error(`web @a selector expected HTTP 400, got ${selectorWeb.status} body=${selectorWeb.text.slice(0, 200)}`);
      }

      return `emojiSync ok webChat count=1 wsWEB=${wsWeb.senderName} wsMC=${wsMc.senderName} wsDC=${wsDc.senderName} inject=${injectReply.slice(0, 60)} whisperWebOnly=(${webOnlyNotice}/${wsWhisper1.fromName}) reply+roundtrip ok selectorRejected ok webLine=${webLine.slice(0, 120)}`;
    }, 300_000);

    await ctx.step("5. 実ブラウザ3D/2D・視点＆pov_revoked・絵文字ピッカー", async () => {
      if (!browser) throw new Error("browser not launched (step 1 must run first)");
      await botCommand(bot1, col1, "/coords visibility public", (t) => t.includes("TAB座標表示: public"), "visibility public for POV");

      // B-269 (motion capture only): stage both bots near the showcase area
      // before opening pages so the existing data-sections>=1 waits pass on
      // terrain-rich chunks instead of timing out in an empty far world.
      let step5MotionOriginals = null;
      function snapshotBotForStep5(bot) {
        const pos = bot?.entity?.position;
        if (!pos) return null;
        return {
          x: Number(pos.x),
          y: Number(pos.y),
          z: Number(pos.z),
          yawRad: Number(bot.entity.yaw || 0),
          pitchRad: Number(bot.entity.pitch || 0),
        };
      }
      async function stageBotsForStep5() {
        if (!WEB3D_MOTION_DIR) return;
        if (web3dPreStageOriginal) return; // already staged in Step 1; keep Step 1 originals
        const orig1 = snapshotBotForStep5(bot1);
        const orig2 = snapshotBotForStep5(bot2);
        if (!orig1 || !orig2) return;
        step5MotionOriginals = { bot1: orig1, bot2: orig2 };
        const stage = WEB3D_MOTION_STAGE;
        const targets = [
          { bot: bot1, name: BOT1, x: stage.x, y: stage.y, z: stage.z },
          { bot: bot2, name: BOT2, x: stage.x - 1.8, y: stage.y, z: stage.z + 0.6 },
        ];
        for (const target of targets) {
          try {
            await rcon(
              `tp ${target.name} ${target.x.toFixed(2)} ${target.y.toFixed(2)} ${target.z.toFixed(2)} ${stage.yawDeg.toFixed(1)} ${stage.pitchDeg.toFixed(1)}`
            );
          } catch {
            // ignore: arrival wait below still polls entity position
          }
          const deadline = Date.now() + 8_000;
          while (Date.now() < deadline) {
            const pos = target.bot.entity?.position;
            if (
              pos &&
              Math.hypot(Number(pos.x) - target.x, Number(pos.z) - target.z) <= 2.5 &&
              Math.abs(Number(pos.y) - target.y) <= 3
            ) {
              break;
            }
            await delay(200);
          }
          try {
            await target.bot.look((-stage.yawDeg * Math.PI) / 180, (stage.pitchDeg * Math.PI) / 180, true);
          } catch {
            // ignore: tp already set facing server-side
          }
        }
        ctx.note(
          `web3d motion step5 staged: bot1=${stage.x},${stage.y},${stage.z} bot2=${(stage.x - 1.8).toFixed(1)},${stage.y},${(stage.z + 0.6).toFixed(1)} yawDeg=${stage.yawDeg}`
        );
      }
      async function restoreBotsForStep5() {
        const saved = web3dPreStageOriginal || step5MotionOriginals;
        if (!saved) return;
        web3dPreStageOriginal = null;
        step5MotionOriginals = null;
        for (const [bot, name, snap] of [
          [bot1, BOT1, saved.bot1],
          [bot2, BOT2, saved.bot2],
        ]) {
          try {
            await rcon(
              `tp ${name} ${snap.x.toFixed(2)} ${snap.y.toFixed(2)} ${snap.z.toFixed(2)} ${web3dYawRadToDeg(snap.yawRad).toFixed(1)} ${web3dPitchRadToDeg(snap.pitchRad).toFixed(1)}`
            );
          } catch {
            // ignore: look below still attempts to restore facing
          }
          try {
            await bot.look(snap.yawRad, snap.pitchRad, true);
          } catch {
            // ignore
          }
        }
        await delay(300);
      }
      await stageBotsForStep5();

      try {
      const pageB1 = await openAuthedPage(login1, BOT1);
      const pageB2 = await openAuthedPage(login2, BOT2);
      const page1 = pageB1.page;
      const page2 = pageB2.page;
      try {
        await page1.waitForFunction(
          (name) => {
            const el = document.querySelector("#player-list");
            return Boolean(el && el.textContent.includes(name));
          },
          BOT2,
          { timeout: 30_000 }
        );
        await page2.waitForFunction(
          (name) => {
            const el = document.querySelector("#player-list");
            return Boolean(el && el.textContent.includes(name));
          },
          BOT1,
          { timeout: 30_000 }
        );
        // WS 接続完了を待つ: HTTP /map/api/state の先行描画では #ws-status が
        // 「接続中...」のまま #player-list が埋まるため、WS 未接続のまま POV 操作へ
        // 進むと startPov の pov_start が届かず pov_revoked 待機がタイムアウトする。
        await page1.waitForFunction(
          () => {
            const el = document.querySelector("#ws-status");
            return Boolean(el && (el.textContent || "").includes("接続済み"));
          },
          null,
          { timeout: 20_000 }
        );
        await page2.waitForFunction(
          () => {
            const el = document.querySelector("#ws-status");
            return Boolean(el && (el.textContent || "").includes("接続済み"));
          },
          null,
          { timeout: 20_000 }
        );
        const wsStatusText1 = await page1.locator("#ws-status").textContent().catch(() => null);
        const wsStatusText2 = await page2.locator("#ws-status").textContent().catch(() => null);
        ctx.note(
          `05 ws-status connected page1="${String(wsStatusText1 || "").trim()}" page2="${String(wsStatusText2 || "").trim()}"`
        );

        await page1
          .locator("#player-list li", { hasText: BOT1 })
          .locator("button", { hasText: "注目" })
          .first()
          .click()
          .catch(() => {});
        await delay(1_800);
        if (WEB3D_MOTION_DIR) {
          // First focus click can race FMA2 actor arrival and leave the
          // camera at the origin default (視点 X: 0 Y: 64 Z: 0); retry once.
          const coordsAfterFocus = await page1
            .evaluate(() => {
              const el = document.querySelector("#coords-readout");
              return el ? String(el.textContent || "") : "";
            })
            .catch(() => "");
          const focusMatch = String(coordsAfterFocus).match(/視点\s*X:\s*(-?\d+)\s+Y:\s*(-?\d+)\s+Z:\s*(-?\d+)/);
          const nearOriginFocus =
            Boolean(focusMatch) && Math.abs(Number(focusMatch[1])) <= 8 && Math.abs(Number(focusMatch[3])) <= 8;
          if (nearOriginFocus) {
            await page1
              .locator("#player-list li", { hasText: BOT1 })
              .locator("button", { hasText: "注目" })
              .first()
              .click()
              .catch(() => {});
            await delay(1_200);
          }
        }
        const viewport3dVisible = await page1.locator("#viewport-3d").isVisible().catch(() => false);
        if (!viewport3dVisible) throw new Error("#viewport-3d is not visible on the 3D map page");
        const playerListText = await page1.locator("#player-list").textContent();
        if (!playerListText.includes(BOT1) || !playerListText.includes(BOT2)) {
          throw new Error(`player list missing bots: ${String(playerListText).slice(0, 200)}`);
        }
        const eventListPresent = (await page1.locator("#event-list").count()) > 0;
        if (!eventListPresent) throw new Error("#event-list element missing");
        await page1.waitForFunction(
          () => {
            const el = document.querySelector("#render-stats");
            const sections = el ? Number(el.getAttribute("data-sections")) : 0;
            return Boolean(el && sections >= 1);
          },
          null,
          { timeout: 20_000 }
        );
        const renderStatsText = (await page1.locator("#render-stats").textContent()) || "";
        const renderStatsMode05 = await page1.locator("#render-stats").getAttribute("data-mode");
        const sectionCount = Number(await page1.locator("#render-stats").getAttribute("data-sections"));
        if (!(sectionCount >= 1)) {
          throw new Error(
            `3D sections not rendered before 05 shot: render-stats="${String(renderStatsText).trim()}" data-sections=${sectionCount} data-mode=${renderStatsMode05}`
          );
        }
        // B-242i W1/W2: 3D hint + data-mode + 視点 coords label, no developer wording.
        const coordsText05 = (await page1.locator("#coords-readout").textContent()) || "";
        if (renderStatsMode05 !== "3D") {
          throw new Error(`05 render-stats data-mode must be "3D", got ${renderStatsMode05}`);
        }
        if (!String(renderStatsText).includes("回転")) {
          throw new Error(`05 render-stats must show the 3D hint (回転): "${String(renderStatsText).trim()}"`);
        }
        if (String(renderStatsText).includes("セクション:")) {
          throw new Error(`05 render-stats visible text must not contain セクション:: "${String(renderStatsText).trim()}"`);
        }
        if (!String(coordsText05).trim().startsWith("視点 ")) {
          throw new Error(`05 coords-readout must start with "視点 " in 3D: "${String(coordsText05).trim()}"`);
        }
        ctx.note(
          `05 render-stats="${String(renderStatsText).trim()}" sections=${sectionCount} data-mode=${renderStatsMode05} coords="${String(coordsText05).trim()}"`
        );
        // B-242j W1: info-card first line follows the mode (3D = 回転).
        const mapGuideText05 = (await page1.locator("#map-guide-drag").textContent()) || "";
        if (!String(mapGuideText05).includes("回転")) {
          throw new Error(
            `05 #map-guide-drag must show the 3D wording (回転): "${String(mapGuideText05).trim()}"`
          );
        }
        ctx.note(`05 map-guide-drag="${String(mapGuideText05).trim()}" (B-242j W1)`);
        await assertComputedDisplay(page1, "#pov-hud", "none", "05 before shot");
        await assertComputedDisplay(page1, "#viewport-2d", "none", "05 before shot");
        await assertComputedDisplay(page1, "#nether-slice-wrap", "none", "05 before shot");
        // B-242g: IBM Plex Sans JP must actually be loaded/applied before the
        // 05 screenshot, not merely declared in fonts.css.
        const ibmFontDiag = await page1.evaluate(async () => {
          await document.fonts.ready;
          const collect = () => {
            const faces = Array.from(document.fonts).map((face) => ({
              family: String(face.family || ""),
              status: String(face.status || ""),
              weight: String(face.weight || ""),
              style: String(face.style || ""),
            }));
            const hasSansLoaded = faces.some(
              (face) =>
                face.family.replace(/^['"]|['"]$/g, "").trim().toLowerCase().includes("ibm plex sans jp") &&
                face.status === "loaded"
            );
            return {
              fontFamily: window.getComputedStyle(document.body).fontFamily || "",
              hasSansLoaded,
              faces: faces.slice(0, 24),
              faceCount: faces.length,
            };
          };
          let diag = collect();
          const deadline = Date.now() + 10_000;
          while (
            !(diag.fontFamily.includes("IBM Plex Sans JP") && diag.hasSansLoaded) &&
            Date.now() < deadline
          ) {
            await document.fonts.ready;
            await new Promise((resolve) => setTimeout(resolve, 250));
            diag = collect();
          }
          return diag;
        });
        const ibmFontPass =
          ibmFontDiag.fontFamily.includes("IBM Plex Sans JP") && ibmFontDiag.hasSansLoaded;
        ctx.note(
          `05 ibm font check: computedFontFamily="${ibmFontDiag.fontFamily}" hasSansLoaded=${ibmFontDiag.hasSansLoaded} faceCount=${ibmFontDiag.faceCount} faces=${JSON.stringify(ibmFontDiag.faces).slice(0, 800)} pass=${ibmFontPass}`
        );
        if (!ibmFontPass) {
          throw new Error(
            `B-242g IBM Plex Sans JP not loaded/applied on /map: computedFontFamily="${ibmFontDiag.fontFamily}" hasSansLoaded=${ibmFontDiag.hasSansLoaded} faceCount=${ibmFontDiag.faceCount} faces=${JSON.stringify(ibmFontDiag.faces).slice(0, 800)}`
          );
        }
        const cut5a = await shot(page1, "05-web-map-3d-2d.png");

        // B-242f UIv2: 5 creative tabs + floating dock toggle (05d on jukebox tab).
        await assertElementClass(page1, "#tab-players", "is-active", true, "05 initial tab-players");
        const initialTabPlayersAriaSelected = await page1
          .locator("#tab-players")
          .getAttribute("aria-selected")
          .catch(() => null);
        if (initialTabPlayersAriaSelected !== "true") {
          throw new Error(
            `05 initial #tab-players aria-selected expected "true", got ${initialTabPlayersAriaSelected}`
          );
        }
        ctx.note(`05 initial #tab-players aria-selected=${initialTabPlayersAriaSelected}`);
        await assertComputedDisplay(page1, "#pane-players", "not-none", "05 initial tab-players");
        await assertComputedDisplay(page1, "#pane-chat", "none", "05 initial tab-players");

        await page1.locator("#tab-party").click();
        await page1.waitForFunction(
          () => {
            const tab = document.querySelector("#tab-party");
            const pane = document.querySelector("#pane-party");
            const playersPane = document.querySelector("#pane-players");
            return Boolean(
              tab &&
                tab.classList.contains("is-active") &&
                tab.getAttribute("aria-selected") === "true" &&
                pane &&
                !pane.hidden &&
                window.getComputedStyle(pane).display !== "none" &&
                playersPane &&
                window.getComputedStyle(playersPane).display === "none"
            );
          },
          null,
          { timeout: 15_000 }
        );
        await assertElementClass(page1, "#tab-party", "is-active", true, "05 tab-party");
        const tabPartyAriaSelected = await page1
          .locator("#tab-party")
          .getAttribute("aria-selected")
          .catch(() => null);
        if (tabPartyAriaSelected !== "true") {
          throw new Error(`05 #tab-party aria-selected expected "true", got ${tabPartyAriaSelected}`);
        }
        ctx.note(`05 #tab-party aria-selected=${tabPartyAriaSelected}`);
        await assertComputedDisplay(page1, "#pane-party", "not-none", "05 tab-party");
        await assertComputedDisplay(page1, "#pane-players", "none", "05 tab-party");

        await page1.locator("#tab-events").click();
        await page1.waitForFunction(
          () => {
            const tab = document.querySelector("#tab-events");
            const pane = document.querySelector("#pane-events");
            const partyPane = document.querySelector("#pane-party");
            return Boolean(
              tab &&
                tab.classList.contains("is-active") &&
                tab.getAttribute("aria-selected") === "true" &&
                pane &&
                !pane.hidden &&
                window.getComputedStyle(pane).display !== "none" &&
                partyPane &&
                window.getComputedStyle(partyPane).display === "none"
            );
          },
          null,
          { timeout: 15_000 }
        );
        await assertElementClass(page1, "#tab-events", "is-active", true, "05 tab-events");
        const tabEventsAriaSelected = await page1
          .locator("#tab-events")
          .getAttribute("aria-selected")
          .catch(() => null);
        if (tabEventsAriaSelected !== "true") {
          throw new Error(`05 #tab-events aria-selected expected "true", got ${tabEventsAriaSelected}`);
        }
        ctx.note(`05 #tab-events aria-selected=${tabEventsAriaSelected}`);
        await assertComputedDisplay(page1, "#pane-events", "not-none", "05 tab-events");
        await assertComputedDisplay(page1, "#pane-party", "none", "05 tab-events");

        await page1.locator("#tab-jukebox").click();
        await page1.waitForFunction(
          () => {
            const tab = document.querySelector("#tab-jukebox");
            const pane = document.querySelector("#pane-jukebox");
            const eventsPane = document.querySelector("#pane-events");
            return Boolean(
              tab &&
                tab.classList.contains("is-active") &&
                tab.getAttribute("aria-selected") === "true" &&
                pane &&
                !pane.hidden &&
                window.getComputedStyle(pane).display !== "none" &&
                eventsPane &&
                window.getComputedStyle(eventsPane).display === "none"
            );
          },
          null,
          { timeout: 15_000 }
        );
        await assertElementClass(page1, "#tab-jukebox", "is-active", true, "05 tab-jukebox");
        const tabJukeboxAriaSelected = await page1
          .locator("#tab-jukebox")
          .getAttribute("aria-selected")
          .catch(() => null);
        if (tabJukeboxAriaSelected !== "true") {
          throw new Error(`05 #tab-jukebox aria-selected expected "true", got ${tabJukeboxAriaSelected}`);
        }
        ctx.note(`05 #tab-jukebox aria-selected=${tabJukeboxAriaSelected}`);
        await assertComputedDisplay(page1, "#pane-jukebox", "not-none", "05 tab-jukebox");
        await assertComputedDisplay(page1, "#pane-events", "none", "05 tab-jukebox");
        await delay(250);
        const cut5d = await shot(page1, "05d-web-map-tab-jukebox.png");

        await page1.locator("#btn-panel-toggle").click();
        await page1.waitForFunction(
          () => {
            const panel = document.querySelector("#side-panel");
            const btn = document.querySelector("#btn-panel-toggle");
            return Boolean(
              panel &&
                panel.classList.contains("is-collapsed") &&
                btn &&
                btn.getAttribute("aria-expanded") === "false"
            );
          },
          null,
          { timeout: 15_000 }
        );
        await assertElementClass(page1, "#side-panel", "is-collapsed", true, "05 dock collapsed");
        const dockCollapsedAriaExpanded = await page1
          .locator("#btn-panel-toggle")
          .getAttribute("aria-expanded")
          .catch(() => null);
        if (dockCollapsedAriaExpanded !== "false") {
          throw new Error(
            `05 dock collapsed #btn-panel-toggle aria-expanded expected "false", got ${dockCollapsedAriaExpanded}`
          );
        }
        ctx.note(`05 dock collapsed #btn-panel-toggle aria-expanded=${dockCollapsedAriaExpanded}`);

        await page1.locator("#btn-panel-toggle").click();
        await page1.waitForFunction(
          () => {
            const panel = document.querySelector("#side-panel");
            const btn = document.querySelector("#btn-panel-toggle");
            return Boolean(
              panel &&
                !panel.classList.contains("is-collapsed") &&
                btn &&
                btn.getAttribute("aria-expanded") === "true"
            );
          },
          null,
          { timeout: 15_000 }
        );
        await assertElementClass(page1, "#side-panel", "is-collapsed", false, "05 dock expanded");
        const dockExpandedAriaExpanded = await page1
          .locator("#btn-panel-toggle")
          .getAttribute("aria-expanded")
          .catch(() => null);
        if (dockExpandedAriaExpanded !== "true") {
          throw new Error(
            `05 dock expanded #btn-panel-toggle aria-expanded expected "true", got ${dockExpandedAriaExpanded}`
          );
        }
        ctx.note(`05 dock expanded #btn-panel-toggle aria-expanded=${dockExpandedAriaExpanded}`);

        await page1.locator("#tab-players").click();
        await page1.waitForFunction(
          () => {
            const pane = document.querySelector("#pane-players");
            const jukeboxPane = document.querySelector("#pane-jukebox");
            return Boolean(
              pane &&
                !pane.hidden &&
                window.getComputedStyle(pane).display !== "none" &&
                jukeboxPane &&
                window.getComputedStyle(jukeboxPane).display === "none"
            );
          },
          null,
          { timeout: 15_000 }
        );
        await assertComputedDisplay(page1, "#pane-players", "not-none", "05 back to tab-players");
        await assertComputedDisplay(page1, "#pane-jukebox", "none", "05 back to tab-players");

        await page1.locator("#btn-mode-2d").click();
        await page1.waitForFunction(
          () => {
            const canvas = document.querySelector("#viewport-2d");
            const btn = document.querySelector("#btn-mode-2d");
            return Boolean(canvas && !canvas.hidden && btn && btn.classList.contains("is-active"));
          },
          null,
          { timeout: 15_000 }
        );
        await assertElementClass(page1, "#btn-mode-2d", "is-active", true, "05c before shot");
        await assertElementClass(page1, "#btn-mode-3d", "is-active", false, "05c before shot");
        await assertComputedDisplay(page1, "#viewport-3d", "none", "05c before shot");
        await assertComputedDisplay(page1, "#viewport-2d", "not-none", "05c before shot");
        await assertComputedDisplay(page1, "#pov-hud", "none", "05c before shot");
        // B-242h W2: 1P/3P は 2D モードでは無効化される（3D へ戻すと再有効化）。
        await page1.waitForFunction(
          () => {
            const btns = Array.from(document.querySelectorAll("#player-list button")).filter(
              (b) => b.textContent.trim() === "1P" || b.textContent.trim() === "3P"
            );
            return btns.length > 0 && btns.every((b) => b.disabled);
          },
          null,
          { timeout: 15_000 }
        );
        ctx.note("05c 2D mode: all 1P/3P buttons in #player-list are disabled (B-242h W2)");
        // B-242i W1/W2: 2D hint + data-mode=2D + カーソル coords label without Y.
        const renderStatsText05c = (await page1.locator("#render-stats").textContent()) || "";
        const renderStatsMode05c = await page1.locator("#render-stats").getAttribute("data-mode");
        const coordsText05c = (await page1.locator("#coords-readout").textContent()) || "";
        if (renderStatsMode05c !== "2D") {
          throw new Error(`05c render-stats data-mode must be "2D", got ${renderStatsMode05c}`);
        }
        if (!String(renderStatsText05c).includes("移動")) {
          throw new Error(`05c render-stats must show the 2D hint (移動): "${String(renderStatsText05c).trim()}"`);
        }
        if (String(renderStatsText05c).includes("セクション:")) {
          throw new Error(`05c render-stats visible text must not contain セクション:: "${String(renderStatsText05c).trim()}"`);
        }
        if (!String(coordsText05c).trim().startsWith("カーソル ") || String(coordsText05c).includes("Y:")) {
          throw new Error(
            `05c coords-readout must start with "カーソル " and contain no Y: in 2D: "${String(coordsText05c).trim()}"`
          );
        }
        ctx.note(
          `05c render-stats="${String(renderStatsText05c).trim()}" data-mode=${renderStatsMode05c} coords="${String(coordsText05c).trim()}"`
        );
        // B-242j W1/W3: 2D info-card wording (移動) and data-sections reset to "0".
        const mapGuideText05c = (await page1.locator("#map-guide-drag").textContent()) || "";
        if (!String(mapGuideText05c).includes("移動")) {
          throw new Error(
            `05c #map-guide-drag must show the 2D wording (移動): "${String(mapGuideText05c).trim()}"`
          );
        }
        const sections05c = await page1.locator("#render-stats").getAttribute("data-sections");
        if (sections05c !== "0") {
          throw new Error(`05c render-stats data-sections must be "0" in 2D, got ${sections05c}`);
        }
        ctx.note(
          `05c map-guide-drag="${String(mapGuideText05c).trim()}" data-sections=${sections05c} (B-242j W1/W3)`
        );
        await delay(600);
        const cut5c = await shot(page1, "05c-web-map-2d-overworld.png");

        await page1.locator("#world-select").selectOption("world_nether");
        await page1.waitForFunction(
          () => {
            const sel = document.querySelector("#world-select");
            return Boolean(sel && sel.value === "world_nether");
          },
          null,
          { timeout: 15_000 }
        );
        await page1.locator("#btn-mode-3d").click();
        await page1.waitForFunction(
          () => {
            const wrap = document.querySelector("#nether-slice-wrap");
            const slider = document.querySelector("#nether-y-slider");
            return Boolean(wrap && !wrap.hidden && slider);
          },
          null,
          { timeout: 15_000 }
        );
        await assertComputedDisplay(page1, "#nether-slice-wrap", "not-none", "05b before shot");
        const netherSliderRendered = await page1.evaluate(() => {
          const slider = document.querySelector("#nether-y-slider");
          if (!slider) return false;
          const rect = slider.getBoundingClientRect();
          return rect.width > 0 && rect.height > 0 && window.getComputedStyle(slider).display !== "none";
        });
        ctx.note(`05b nether-y-slider rendered=${netherSliderRendered}`);
        if (!netherSliderRendered) {
          throw new Error("#nether-y-slider is not rendered in Nether 3D mode");
        }
        await page1.waitForFunction(
          () => {
            const btn3d = document.querySelector("#btn-mode-3d");
            const btn2d = document.querySelector("#btn-mode-2d");
            return Boolean(
              btn3d &&
                btn3d.classList.contains("is-active") &&
                btn2d &&
                !btn2d.classList.contains("is-active")
            );
          },
          null,
          { timeout: 15_000 }
        );
        await assertElementClass(page1, "#btn-mode-3d", "is-active", true, "05b before shot");
        await assertElementClass(page1, "#btn-mode-2d", "is-active", false, "05b before shot");
        await assertComputedDisplay(page1, "#viewport-3d", "not-none", "05b before shot");
        await assertComputedDisplay(page1, "#viewport-2d", "none", "05b before shot");
        const netherRenderStatsText = (await page1.locator("#render-stats").textContent()) || "";
        const netherSectionCount = Number(await page1.locator("#render-stats").getAttribute("data-sections"));
        const netherRenderStatsMode = await page1.locator("#render-stats").getAttribute("data-mode");
        ctx.note(
          `05b render-stats="${String(netherRenderStatsText).trim()}" sections=${netherSectionCount} data-mode=${netherRenderStatsMode} (nether may have 0 chunks when bots never visited; section count is informational only)`
        );
        await delay(300);
        const cut5b = await shot(page1, "05b-web-map-2d-nether.png");

        // POV: 3P -> exit -> 1P -> revoke by hiding the target.
        // 3P クリック前に page2 の WS 接続を再確認する（切断・再接続中なら待機）。
        await page2.waitForFunction(
          () => {
            const el = document.querySelector("#ws-status");
            return Boolean(el && (el.textContent || "").includes("接続済み"));
          },
          null,
          { timeout: 20_000 }
        );
        const rowForBot1 = page2.locator("#player-list li", { hasText: BOT1 });
        await rowForBot1.locator("button", { hasText: "3P" }).first().click();
        await page2.waitForFunction(
          () => {
            const hud = document.querySelector("#pov-hud");
            return Boolean(hud && !hud.hidden);
          },
          null,
          { timeout: 15_000 }
        );
        if (WEB3D_MOTION_DIR) {
          await captureWeb3dMotionClip(page2, "3p", 5_200, pageB2.wsTrace);
        }
        await page2.locator("#btn-pov-exit").click();
        await page2.waitForFunction(
          () => {
            const hud = document.querySelector("#pov-hud");
            return Boolean(hud && hud.hidden);
          },
          null,
          { timeout: 15_000 }
        );
        await rowForBot1.locator("button", { hasText: "1P" }).first().click();
        await page2.waitForFunction(
          () => {
            const hud = document.querySelector("#pov-hud");
            return Boolean(hud && !hud.hidden);
          },
          null,
          { timeout: 15_000 }
        );

        if (WEB3D_MOTION_DIR) {
          await captureWeb3dMotionClip(page2, "1p", 4_600, pageB2.wsTrace);
        }
        const ws2MarkPov = ws2 ? ws2.mark() : 0;
        // pov_start フレームが Gateway へ到達する猶予を設けてから非公開化する。
        await delay(250);
        await botCommand(bot1, col1, "/coords visibility hidden", (t) => t.includes("TAB座標表示: hidden"), "visibility hidden for pov revoke");
        try {
          await page2.waitForFunction(
            () => {
              const hud = document.querySelector("#pov-hud");
              const banner = document.querySelector("#hud-banner");
              return Boolean(hud && hud.hidden && banner && !banner.hidden && banner.textContent.trim().length > 0);
            },
            null,
            { timeout: 20_000 }
          );
        } catch (povRevokedErr) {
          // タイムアウト時に page2 の状態・ws2 の pov_revoked 受信有無・
          // monitor のエラー件数を集めて例外へ明示する（原因切り分け用）。
          let povDiag = null;
          let povDiagError = "";
          try {
            povDiag = await page2.evaluate(() => {
              const wsEl = document.querySelector("#ws-status");
              const hudEl = document.querySelector("#pov-hud");
              const bannerEl = document.querySelector("#hud-banner");
              const statsEl = document.querySelector("#render-stats");
              const statsMode = statsEl ? statsEl.getAttribute("data-mode") : null;
              const btn3dActive = Boolean(
                document.querySelector("#btn-mode-3d")?.classList.contains("is-active")
              );
              const btn2dActive = Boolean(
                document.querySelector("#btn-mode-2d")?.classList.contains("is-active")
              );
              return {
                wsStatus: wsEl ? String(wsEl.textContent || "").trim() : null,
                hudHidden: hudEl ? Boolean(hudEl.hidden) : null,
                bannerHidden: bannerEl ? Boolean(bannerEl.hidden) : null,
                bannerText: bannerEl ? String(bannerEl.textContent || "").trim().slice(0, 200) : null,
                mode: statsMode || (btn3dActive ? "3D" : btn2dActive ? "2D" : null),
                povLabel: (document.querySelector("#pov-label") || {}).textContent?.trim().slice(0, 120) || null,
                playerListLen: document.querySelectorAll("#player-list li").length,
              };
            });
          } catch (diagErr) {
            povDiagError = diagErr instanceof Error ? diagErr.message : String(diagErr);
          }
          const ws2PovRevokedSeen = ws2
            ? Boolean(ws2.findSince(ws2MarkPov, (m) => m.type === "pov_revoked"))
            : false;
          const monitorConsoleCount = monitors.reduce((n, m) => n + (m.consoleErrors?.length || 0), 0);
          const monitorPageErrorCount = monitors.reduce((n, m) => n + (m.pageErrors?.length || 0), 0);
          const monitor5xxCount = monitors.reduce((n, m) => n + (m.http5xx?.length || 0), 0);
          if (povDiag && typeof povDiag === "object") povDiag.wsTrace = pageB2.wsTrace;
          throw new Error(
            `pov_revoked timeout on page2 (hud hidden + banner visible): ${
              povRevokedErr instanceof Error ? povRevokedErr.message : String(povRevokedErr)
            } diag=${JSON.stringify(povDiag)}${povDiagError ? ` diagError=${povDiagError}` : ""}` +
              ` ws2PovRevokedSeen=${ws2PovRevokedSeen}` +
              ` monitorErrors=console:${monitorConsoleCount} page:${monitorPageErrorCount} http5xx:${monitor5xxCount}`
          );
        }
        let povWsSeen = false;
        if (ws2) {
          const hit = ws2.findSince(ws2MarkPov, (m) => m.type === "pov_revoked");
          povWsSeen = Boolean(hit);
        }
        const bannerText = await page2.locator("#hud-banner").textContent();
        await assertComputedDisplay(page2, "#pov-hud", "none", "06 before shot");
        await assertComputedDisplay(page2, "#hud-banner", "not-none", "06 before shot");
        const cut6 = await shot(page2, "06-web-pov-and-revoked.png");
        await botCommand(bot1, col1, "/coords visibility public", (t) => t.includes("TAB座標表示: public"), "visibility public restore after revoke");

        // Emoji picker + live chat/whisper on the fugubot1 page.
        // 07 Overworld 復帰前に page1 の WS 接続を再確認する（切断・再接続中なら最大15秒待機）。
        await page1.waitForFunction(
          () => {
            const el = document.querySelector("#ws-status");
            return Boolean(el && (el.textContent || "").includes("接続済み"));
          },
          null,
          { timeout: 15_000 }
        );
        await page1.locator("#world-select").selectOption("world");
        await page1.waitForFunction(
          () => {
            const sel = document.querySelector("#world-select");
            const btn3d = document.querySelector("#btn-mode-3d");
            const wrap = document.querySelector("#nether-slice-wrap");
            return Boolean(
              sel &&
                sel.value === "world" &&
                btn3d &&
                btn3d.classList.contains("is-active") &&
                wrap &&
                window.getComputedStyle(wrap).display === "none"
            );
          },
          null,
          { timeout: 15_000 }
        );
        const worldSelectValueFor07 = await page1.evaluate(
          () => document.querySelector("#world-select")?.value ?? null
        );
        ctx.note(`07 world-select value=${worldSelectValueFor07}`);
        if (worldSelectValueFor07 !== "world") {
          throw new Error(`07 overworld restore: #world-select expected "world", got ${worldSelectValueFor07}`);
        }
        await assertElementClass(page1, "#btn-mode-3d", "is-active", true, "07 overworld restore before shot");
        await assertComputedDisplay(page1, "#nether-slice-wrap", "none", "07 overworld restore before shot");
        // B-242h W2 (Patrol follow-up): back in 3D, the 1P/3P buttons that
        // were disabled in 2D (checked at 05c) must be re-enabled.
        await page1.waitForFunction(
          () => {
            const btns = Array.from(document.querySelectorAll("#player-list button")).filter(
              (b) => b.textContent.trim() === "1P" || b.textContent.trim() === "3P"
            );
            return btns.length > 0 && btns.every((b) => b.disabled === false);
          },
          null,
          { timeout: 15_000 }
        );
        ctx.note("07 back in 3D: all 1P/3P buttons in #player-list are re-enabled (B-242h W2)");
        const focusBtnFor07 = page1
          .locator("#player-list li", { hasText: BOT1 })
          .locator("button", { hasText: "注目" })
          .first();
        if ((await focusBtnFor07.count()) > 0) {
          await focusBtnFor07.click().catch(() => {});
        }
        try {
          await page1.waitForFunction(
            () => {
              const el = document.querySelector("#render-stats");
              const sections = el ? Number(el.getAttribute("data-sections")) : 0;
              return Boolean(el && sections >= 1);
            },
            null,
            { timeout: 20_000 }
          );
        } catch (overworldRestoreErr) {
          // タイムアウト時に page1 の状態と monitor のエラー件数を集めて例外へ明示する（原因切り分け用）。
          let overworldDiag = null;
          let overworldDiagError = "";
          try {
            overworldDiag = await page1.evaluate(() => {
              const wsEl = document.querySelector("#ws-status");
              const statsEl = document.querySelector("#render-stats");
              const coordsEl = document.querySelector("#coords-readout");
              const worldEl = document.querySelector("#world-select");
              const bannerEl = document.querySelector("#hud-banner");
              return {
                wsStatus: wsEl ? String(wsEl.textContent || "").trim() : null,
                renderStats: statsEl ? String(statsEl.textContent || "").trim().slice(0, 200) : null,
                renderStatsMode: statsEl ? statsEl.getAttribute("data-mode") : null,
                renderStatsSections: statsEl ? statsEl.getAttribute("data-sections") : null,
                coordsReadout: coordsEl ? String(coordsEl.textContent || "").trim().slice(0, 120) : null,
                worldValue: worldEl ? worldEl.value ?? null : null,
                mode3dActive: Boolean(document.querySelector("#btn-mode-3d")?.classList.contains("is-active")),
                bannerHidden: bannerEl ? Boolean(bannerEl.hidden) : null,
                bannerText: bannerEl ? String(bannerEl.textContent || "").trim().slice(0, 200) : null,
                playerListLen: document.querySelectorAll("#player-list li").length,
              };
            });
          } catch (diagErr) {
            overworldDiagError = diagErr instanceof Error ? diagErr.message : String(diagErr);
          }
          const monitorConsoleCount = monitors.reduce((n, m) => n + (m.consoleErrors?.length || 0), 0);
          const monitorPageErrorCount = monitors.reduce((n, m) => n + (m.pageErrors?.length || 0), 0);
          const monitor5xxCount = monitors.reduce((n, m) => n + (m.http5xx?.length || 0), 0);
          if (!overworldDiag || typeof overworldDiag !== "object") overworldDiag = {};
          overworldDiag.wsTrace = pageB1.wsTrace;
          overworldDiag.consoleErrors = monitors.flatMap((m) => m.consoleErrors || []).slice(0, 6);
          throw new Error(
            `07 overworld 3D restore timeout (render-stats data-sections >=1): ${
              overworldRestoreErr instanceof Error ? overworldRestoreErr.message : String(overworldRestoreErr)
            } diag=${JSON.stringify(overworldDiag)}${overworldDiagError ? ` diagError=${overworldDiagError}` : ""}` +
              ` monitorErrors=console:${monitorConsoleCount} page:${monitorPageErrorCount} http5xx:${monitor5xxCount}`
          );
        }
        const restoredStatsText = (await page1.locator("#render-stats").textContent()) || "";
        const restoredSectionCount = Number(await page1.locator("#render-stats").getAttribute("data-sections"));
        const restoredStatsMode = await page1.locator("#render-stats").getAttribute("data-mode");
        const restoredCoordsText = (await page1.locator("#coords-readout").textContent()) || "";
        ctx.note(
          `07 overworld 3D restored render-stats="${String(restoredStatsText).trim()}" sections=${restoredSectionCount} data-mode=${restoredStatsMode} coords="${String(restoredCoordsText).trim()}"`
        );
        if (restoredSectionCount < 1) {
          throw new Error(
            `07 overworld 3D not restored before shot: render-stats="${String(restoredStatsText).trim()}" data-sections=${restoredSectionCount} data-mode=${restoredStatsMode}`
          );
        }
        if (restoredStatsMode !== "3D") {
          throw new Error(`07 render-stats data-mode must be "3D" after restore, got ${restoredStatsMode}`);
        }
        if (!String(restoredStatsText).includes("回転")) {
          throw new Error(`07 render-stats must show the 3D hint (回転): "${String(restoredStatsText).trim()}"`);
        }
        if (String(restoredStatsText).includes("セクション:")) {
          throw new Error(`07 render-stats visible text must not contain セクション:: "${String(restoredStatsText).trim()}"`);
        }
        if (!String(restoredCoordsText).trim().startsWith("視点 ")) {
          throw new Error(`07 coords-readout must start with "視点 " in 3D: "${String(restoredCoordsText).trim()}"`);
        }
        await page1.locator("#tab-chat").click();
        await page1.waitForFunction(
          () => {
            const pane = document.querySelector("#pane-chat");
            const tab = document.querySelector("#tab-chat");
            return Boolean(
              pane &&
                !pane.hidden &&
                window.getComputedStyle(pane).display !== "none" &&
                tab &&
                tab.classList.contains("is-active") &&
                tab.getAttribute("aria-selected") === "true"
            );
          },
          null,
          { timeout: 15_000 }
        );
        await assertElementClass(page1, "#tab-chat", "is-active", true, "07 tab-chat activation");
        const tabChatAriaSelected = await page1
          .locator("#tab-chat")
          .getAttribute("aria-selected")
          .catch(() => null);
        if (tabChatAriaSelected !== "true") {
          throw new Error(`07 #tab-chat aria-selected expected "true", got ${tabChatAriaSelected}`);
        }
        ctx.note(`07 #tab-chat aria-selected=${tabChatAriaSelected}`);
        // B-242j W2: chat heading and whisper-mode button use the 囁き wording.
        const chatHeading07 = ((await page1.locator("#pane-chat h2").textContent()) || "").trim();
        if (chatHeading07 !== "チャット / 囁き") {
          throw new Error(`07 #pane-chat h2 must be "チャット / 囁き", got "${chatHeading07}"`);
        }
        const whisperModeText07 =
          ((await page1.locator("#btn-whisper-mode").textContent()) || "").trim();
        if (whisperModeText07 !== "囁き /w") {
          throw new Error(`07 #btn-whisper-mode must be "囁き /w", got "${whisperModeText07}"`);
        }
        ctx.note(`07 chat heading="${chatHeading07}" whisper-mode="${whisperModeText07}" (B-242j W2)`);
        await assertComputedDisplay(page1, "#pane-chat", "not-none", "07 tab-chat activation");
        await assertComputedDisplay(page1, "#pane-players", "none", "07 tab-chat activation");
        await page1.locator("#btn-chat-mode").click().catch(() => {});
        await page1.locator("#btn-emoji-picker").click();
        await page1.locator("#emoji-picker-popover").waitFor({ state: "visible", timeout: 15_000 });
        await page1.waitForFunction(
          (needle) => {
            const grid = document.querySelector("#emoji-grid");
            return Boolean(grid && grid.textContent.includes(needle));
          },
          EMOJI_NAME,
          { timeout: 15_000 }
        );
        const emojiSelectors = [
          '#emoji-grid button[title=":00_maptest:"]',
          '#emoji-grid button:has-text("00_maptest")',
          '#emoji-grid [data-emoji-alias="00_maptest"]',
          '#emoji-grid [data-alias="00_maptest"]',
        ];
        let emojiClicked = false;
        for (const selector of emojiSelectors) {
          const locator = page1.locator(selector);
          if ((await locator.count()) > 0) {
            await locator.first().click();
            emojiClicked = true;
            break;
          }
        }
        if (!emojiClicked) throw new Error("emoji picker item for 00_maptest not found/clickable");
        await page1.waitForFunction(
          (needle) => {
            const input = document.querySelector("#chat-input");
            return Boolean(input && input.value.includes(needle));
          },
          ":00_maptest:",
          { timeout: 10_000 }
        );

        let realEmojiEntry = null;
        try {
          const emojisRes = await authFetch(login1.cookieHeader, "/map/api/emojis");
          if (emojisRes.status === 200 && emojisRes.json && Array.isArray(emojisRes.json.emojis)) {
            realEmojiEntry =
              emojisRes.json.emojis.find(
                (entry) =>
                  entry &&
                  String(entry.id || "") !== EMOJI_ID &&
                  String(entry.id || "").length > 0 &&
                  Boolean(entry.alias || entry.name)
              ) || null;
          }
        } catch {
          realEmojiEntry = null;
        }
        if (realEmojiEntry) {
          const realEmojiAlias = String(realEmojiEntry.alias || realEmojiEntry.name);
          const realEmojiId = String(realEmojiEntry.id);
          const realEmojiTag = realEmojiEntry.animated
            ? `<a:${realEmojiAlias}:${realEmojiId}>`
            : `<:${realEmojiAlias}:${realEmojiId}>`;
          const realEmojiChatRes = await authFetch(login1.cookieHeader, "/map/api/chat", {
            method: "POST",
            body: { message: `実絵文字テスト ${realEmojiTag}` },
            csrf: true,
          });
          if (realEmojiChatRes.status !== 200 || (realEmojiChatRes.json && realEmojiChatRes.json.ok === false)) {
            throw new Error(
              `real Discord emoji web chat failed status=${realEmojiChatRes.status} body=${realEmojiChatRes.text.slice(0, 200)}`
            );
          }
          try {
            await page1.waitForFunction(
              (emojiId) => {
                const imgs = document.querySelectorAll("#chat-log img.chat-emoji");
                for (const img of imgs) {
                  if (
                    img.src.includes(`/map/api/emojis/${emojiId}`) &&
                    img.complete &&
                    img.naturalWidth > 0
                  ) {
                    return true;
                  }
                }
                return false;
              },
              realEmojiId,
              // Tolerate Discord CDN cold-fetch jitter; the predicate above
              // still strictly requires img.complete && naturalWidth > 0.
              { timeout: 25_000 }
            );
          } catch (realEmojiErr) {
            // Log timeout diagnostics before re-throwing (see thrown error too).
            let realEmojiDiag = null;
            let realEmojiDiagError = "";
            try {
              realEmojiDiag = await page1.evaluate(() => {
                const log = document.querySelector("#chat-log");
                const chatLogLines = log
                  ? Array.from(log.children).map((el) => String(el.textContent || "").trim().slice(0, 200))
                  : [];
                return {
                  chatLogLineCount: chatLogLines.length,
                  chatLogLast3Lines: chatLogLines.slice(-3),
                  chatEmojis: Array.from(document.querySelectorAll("#chat-log img.chat-emoji")).map((img) => ({
                    src: img.src,
                    complete: img.complete,
                    naturalWidth: img.naturalWidth,
                  })),
                };
              });
            } catch (diagErr) {
              realEmojiDiagError = diagErr instanceof Error ? diagErr.message : String(diagErr);
            }
            if (realEmojiDiag && typeof realEmojiDiag === "object") {
              realEmojiDiag.wsTrace = pageB1.wsTrace;
            }
            const monitorConsoleCount = monitors.reduce((n, m) => n + (m.consoleErrors?.length || 0), 0);
            const monitor5xxCount = monitors.reduce((n, m) => n + (m.http5xx?.length || 0), 0);
            const realEmojiDiagText =
              `realEmojiId=${realEmojiId} realEmojiAlias=${realEmojiAlias} ` +
              `diag=${JSON.stringify(realEmojiDiag)}${realEmojiDiagError ? ` diagError=${realEmojiDiagError}` : ""} ` +
              `monitorErrors=console:${monitorConsoleCount} http5xx:${monitor5xxCount}`;
            ctx.note(`real Discord emoji inline render timeout diag: ${realEmojiDiagText}`);
            throw new Error(
              `real Discord emoji inline render timeout (${realEmojiDiagText}): ${
                realEmojiErr instanceof Error ? realEmojiErr.message : String(realEmojiErr)
              }`
            );
          }
          ctx.note(`real Discord emoji rendered inline in chat-log: :${realEmojiAlias}:`);
        } else if (process.env.FUGU_MAP_ALLOW_NO_REAL_EMOJI === "1") {
          ctx.note(
            "real Discord emoji entries=0; skipped inline image render check (FUGU_MAP_ALLOW_NO_REAL_EMOJI=1 explicitly allowed)"
          );
        } else {
          throw new Error(
            "real Discord emoji entry not found in /map/api/emojis (id != injected fake); refusing silent skip (set FUGU_MAP_ALLOW_NO_REAL_EMOJI=1 to explicitly allow offline fallback)"
          );
        }

        const mcMark2ForWeb = col2.mark();
        await page1.locator("#btn-chat-send").click();
        await waitBotLine(
          col2,
          mcMark2ForWeb,
          (t) => t.includes("[Web]") && t.includes(EMOJI_NAME),
          "picker web chat delivered to MC",
          20_000
        );
        await page1.waitForFunction(
          () => {
            const log = document.querySelector("#chat-log");
            return Boolean(log && log.textContent.includes("[Web]"));
          },
          null,
          { timeout: 15_000 }
        );

        await chatPaced(bot2, "MC画面チャットテスト");
        await page1.waitForFunction(
          (needle) => {
            const log = document.querySelector("#chat-log");
            return Boolean(log && log.textContent.includes("[MC]") && log.textContent.includes(needle));
          },
          "MC画面チャットテスト",
          { timeout: 15_000 }
        );

        const mcMark2Whisper = col2.mark();
        await page1.locator("#btn-whisper-mode").click();
        await page1.locator("#whisper-target").waitFor({ state: "visible", timeout: 10_000 });
        // B-242h W3: 囁きモードでは送信ボタンが「囁き送信」になる。
        await page1.waitForFunction(
          () => {
            const btn = document.querySelector("#btn-chat-send");
            return Boolean(btn && (btn.textContent || "").trim() === "囁き送信");
          },
          null,
          { timeout: 15_000 }
        );
        ctx.note("07 whisper mode: #btn-chat-send label is 囁き送信 (B-242h W3)");
        await page1.locator("#whisper-target").fill(BOT2);
        await page1.locator("#chat-input").fill("画面ウィスパーテスト");
        await page1.locator("#btn-chat-send").click();
        await waitBotLine(
          col2,
          mcMark2Whisper,
          (t) => t.includes("[Whisper]") && t.includes("画面ウィスパーテスト"),
          "UI whisper delivered to MC fugubot2",
          20_000
        );
        await page1.waitForFunction(
          (needle) => {
            const log = document.querySelector("#chat-log");
            return Boolean(log && log.textContent.includes(needle));
          },
          "画面ウィスパーテスト",
          { timeout: 15_000 }
        );
        // B-242h W3 (Patrol follow-up): returning to normal chat mode must
        // restore the send button label from 囁き送信 back to 送信.
        await page1.locator("#btn-chat-mode").click();
        await page1.waitForFunction(
          () => {
            const btn = document.querySelector("#btn-chat-send");
            return Boolean(btn && (btn.textContent || "").trim() === "送信");
          },
          null,
          { timeout: 15_000 }
        );
        ctx.note("07 back in chat mode: #btn-chat-send label restored to 送信 (B-242h W3)");
        const popoverDisplayBefore = await page1.evaluate(() => {
          const el = document.querySelector("#emoji-picker-popover");
          return el ? window.getComputedStyle(el).display : null;
        });
        if (popoverDisplayBefore === "none") {
          await page1.locator("#btn-emoji-picker").click();
        }
        await page1.waitForFunction(
          () => {
            const popover = document.querySelector("#emoji-picker-popover");
            const grid = document.querySelector("#emoji-grid");
            if (!popover || !grid) return false;
            if (window.getComputedStyle(popover).display === "none") return false;
            const buttons = grid.querySelectorAll("button");
            for (const btn of buttons) {
              if (window.getComputedStyle(btn).display !== "none") return true;
            }
            return false;
          },
          null,
          { timeout: 15_000 }
        );
        await assertComputedDisplay(page1, "#viewport-2d", "none", "07 before shot");
        await assertComputedDisplay(page1, "#viewport-3d", "not-none", "07 before shot");
        await assertComputedDisplay(page1, "#pov-hud", "none", "07 before shot");
        await delay(300);
        const cut7 = await shot(page1, "07-web-chat-emoji-whisper.png");

        const allConsole = monitors.flatMap((m) => m.consoleErrors);
        const allPageErrors = monitors.flatMap((m) => m.pageErrors);
        const all5xxRaw = monitors.flatMap((m) => m.http5xx);
        // Expected noise only: GPU/GL driver chatter, favicon, and resource
        // failures for the injected fake emoji id (upstream CDN has no such
        // emoji, so /map/api/emojis/{id} legitimately returns 404/502 and the
        // UI falls back to text). Real JS errors still fail the step.
        const driverNoise = /swiftshader|webgl|gpu|egl|angle|dawn|vulkan/i;
        const expectedResourceNoise = /favicon|\/map\/api\/emojis\/\d+/i;
        const appConsoleErrors = allConsole.filter((t) => !driverNoise.test(t) && !expectedResourceNoise.test(t));
        const driverCount = allConsole.length - appConsoleErrors.length;
        const all5xx = all5xxRaw.filter((t) => !expectedResourceNoise.test(t));
        const emojiProxy5xxCount = all5xxRaw.length - all5xx.length;
        if (allPageErrors.length > 0) {
          throw new Error(`browser pageerrors=${allPageErrors.length}: ${allPageErrors.slice(0, 3).join(" | ")}`);
        }
        if (all5xx.length > 0) {
          throw new Error(`browser HTTP 5xx=${all5xx.length}: ${all5xx.slice(0, 3).join(" | ")}`);
        }
        if (appConsoleErrors.length > 0) {
          throw new Error(`browser console errors=${appConsoleErrors.length}: ${appConsoleErrors.slice(0, 3).join(" | ")}`);
        }
        ctx.note(
          `browser monitors consoleErrors=${allConsole.length} appErrors=${appConsoleErrors.length} noiseExcluded=${driverCount} emojiProxy5xxExcluded=${emojiProxy5xxCount} pageErrors=0 http5xx=0 povWsSeen=${povWsSeen} banner=${String(bannerText || "").slice(0, 120)}`
        );
        ctx.note(`screenshots(${shotFiles.length}): ${shotFiles.join(", ")}`);
        await restoreBotsForStep5();
        return `cut5=${path.basename(cut5a)} sections=${sectionCount} cut5d=${path.basename(cut5d)} cut5c=${path.basename(cut5c)} cut5b=${path.basename(cut5b)} cut6=${path.basename(cut6)} (povWs=${povWsSeen}) cut7=${path.basename(cut7)} shots=${shotFiles.length} consoleAppErrors=0 pageErrors=0 http5xx=0`;
      } finally {
        await pageB1.context.close().catch(() => {});
        await pageB2.context.close().catch(() => {});
      }
      } finally {
        await restoreBotsForStep5();
      }
    }, 300_000);
  } catch (bodyErr) {
    bodyError = bodyErr;
    throw bodyErr;
  } finally {
    try {
      await rcon(`minecraft:effect clear ${BOT1}`);
    } catch {
      // best effort only
    }
    try {
      await rcon(`minecraft:effect clear ${BOT2}`);
    } catch {
      // best effort only
    }
    try {
      await cleanupMapTestArtifacts("finally");
    } catch {
      // best effort only
    }
    try {
      await restoreBotStateBestEffort();
    } catch {
      // best effort only
    }
    try {
      ws1?.close();
    } catch {
      // ignore
    }
    try {
      ws2?.close();
    } catch {
      // ignore
    }
    try {
      ws3?.close();
    } catch {
      // ignore
    }
    try {
      await browser?.close();
    } catch {
      // ignore
    }
    try {
      await ctx.bots.disconnect();
    } catch {
      // ignore
    }
  }
}
