import { execFile } from "node:child_process";
import { createRequire } from "node:module";
import fs from "node:fs";
import http from "node:http";
import net from "node:net";
import path from "node:path";

const require = createRequire(import.meta.url);

const SHOT_BUDGET_MS = 10_000;
const CHUNK_WAIT_MS = 5_000;
const CHAT_LINES = 8;

const MC_COLORS = {
  0: "#000000",
  1: "#0000aa",
  2: "#00aa00",
  3: "#00aaaa",
  4: "#aa0000",
  5: "#aa00aa",
  6: "#ffaa00",
  7: "#aaaaaa",
  8: "#555555",
  9: "#5555ff",
  a: "#55ff55",
  b: "#55ffff",
  c: "#ff5555",
  d: "#ff55ff",
  e: "#ffff55",
  f: "#ffffff",
};

const GL_ARG_SETS = [
  ["--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--ignore-gpu-blocklist", "--enable-webgl", "--disable-gpu-sandbox"],
  ["--use-gl=swiftshader", "--enable-unsafe-swiftshader", "--ignore-gpu-blocklist", "--enable-webgl", "--disable-gpu-sandbox"],
  ["--enable-webgl", "--ignore-gpu-blocklist"],
];

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function escapeHtml(text) {
  return String(text).replace(/[&<>]/g, (ch) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;" }[ch]));
}

export function motdToHtml(raw) {
  const text = String(raw ?? "");
  let color = "#ffffff";
  let bold = false;
  let italic = false;
  let under = false;
  let strike = false;
  let buf = "";
  let html = "";

  function flush() {
    if (!buf) return;
    const deco = [under ? "underline" : "", strike ? "line-through" : ""].filter(Boolean).join(" ");
    const style = [
      `color:${color}`,
      bold ? "font-weight:700" : "",
      italic ? "font-style:italic" : "",
      deco ? `text-decoration:${deco}` : "",
    ].filter(Boolean).join(";");
    html += `<span style="${style}">${escapeHtml(buf)}</span>`;
    buf = "";
  }

  for (let i = 0; i < text.length; i += 1) {
    if (text[i] !== "§" || i + 1 >= text.length) {
      buf += text[i];
      continue;
    }
    const code = text[i + 1].toLowerCase();
    if (code === "x") {
      const hex = [];
      let j = i + 2;
      let ok = true;
      for (let n = 0; n < 6; n += 1) {
        if (text[j] !== "§" || j + 1 >= text.length) {
          ok = false;
          break;
        }
        hex.push(text[j + 1]);
        j += 2;
      }
      if (ok && /^[0-9a-f]{6}$/i.test(hex.join(""))) {
        flush();
        color = `#${hex.join("")}`;
        i = j - 1;
        continue;
      }
    }
    flush();
    if (MC_COLORS[code]) color = MC_COLORS[code];
    else if (code === "l") bold = true;
    else if (code === "o") italic = true;
    else if (code === "n") under = true;
    else if (code === "m") strike = true;
    else if (code === "r") {
      color = "#ffffff";
      bold = false;
      italic = false;
      under = false;
      strike = false;
    }
    i += 1;
  }
  flush();
  return html;
}

export function plainMotd(raw) {
  return String(raw ?? "").replace(/§x(§[0-9a-fA-F]){6}/g, "").replace(/§./g, "");
}

function motdOf(jsonMsg) {
  if (jsonMsg == null) return "";
  if (typeof jsonMsg === "string") return jsonMsg;
  if (typeof jsonMsg.toMotd === "function") {
    try {
      return String(jsonMsg.toMotd());
    } catch {
      // fall through
    }
  }
  if (typeof jsonMsg.toString === "function") {
    try {
      return String(jsonMsg.toString());
    } catch {
      // fall through
    }
  }
  return String(jsonMsg);
}

export function rememberChat(bot) {
  if (!bot || bot.fuguRecentChat) return;
  const lines = [];
  bot.fuguRecentChat = lines;
  bot.on("message", (jsonMsg, position) => {
    if (position === "game_info") return;
    const line = motdOf(jsonMsg).replace(/\r?\n/g, " ").trim();
    if (!line) return;
    lines.push(line);
    if (lines.length > 40) lines.shift();
  });
}

function recentChat(bot) {
  const lines = bot && bot.fuguRecentChat ? bot.fuguRecentChat : [];
  return lines.slice(-CHAT_LINES);
}

function safeName(name) {
  const cleaned = String(name ?? "").replace(/[<>:"/\\|?*\u0000-\u001f]/g, "_").trim();
  return (cleaned || "shot").slice(0, 80);
}

function freePort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.unref();
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => {
      const { port } = server.address();
      server.close(() => resolve(port));
    });
  });
}

function listenersOn(port) {
  return new Promise((resolve) => {
    execFile("netstat.exe", ["-ano", "-p", "tcp"], { windowsHide: true }, (err, stdout) => {
      if (err) {
        resolve([]);
        return;
      }
      const hits = [];
      const re = new RegExp(String.raw`^\s*TCP\s+(\S+):${port}\s+\S+\s+LISTENING\b`, "i");
      for (const line of String(stdout).split(/\r?\n/)) {
        const match = line.match(re);
        if (match) hits.push(match[1]);
      }
      resolve(hits);
    });
  });
}

function bindViewer(port, start) {
  const proto = http.Server.prototype;
  const orig = proto.listen;
  const state = { error: null };
  proto.listen = function (gotPort, ...rest) {
    const callback = rest.find((arg) => typeof arg === "function");
    const server = orig.call(this, gotPort, "127.0.0.1", callback);
    server.on("error", (err) => {
      state.error = err;
    });
    return server;
  };
  try {
    start();
  } finally {
    proto.listen = orig;
  }
  return state;
}

async function waitForHttp(port, deadline) {
  while (Date.now() < deadline) {
    try {
      const res = await fetch(`http://127.0.0.1:${port}/`, { signal: AbortSignal.timeout(800) });
      if (res.status < 500) return;
    } catch {
      // not up yet
    }
    await sleep(150);
  }
  throw new Error(`viewer not listening on 127.0.0.1:${port}`);
}

async function webglProbe(browser) {
  const page = await browser.newPage();
  try {
    await page.setContent("<!doctype html><canvas id='c'></canvas>");
    return await page.evaluate(() => {
      const canvas = document.createElement("canvas");
      const gl = canvas.getContext("webgl2") || canvas.getContext("webgl");
      if (!gl) return { ok: false, renderer: "" };
      const dbg = gl.getExtension("WEBGL_debug_renderer_info");
      const renderer = dbg ? gl.getParameter(dbg.UNMASKED_RENDERER_WEBGL) : String(gl.getParameter(gl.RENDERER));
      return { ok: true, renderer };
    });
  } finally {
    await page.close().catch(() => {});
  }
}

async function launchBrowser() {
  const { chromium } = await import("playwright");
  let last = "no attempt";
  for (const args of GL_ARG_SETS) {
    const browser = await chromium.launch({ headless: true, args });
    try {
      const probe = await webglProbe(browser);
      if (probe.ok) {
        console.log(`SHOT webgl renderer=${probe.renderer} args=${args.join(" ")}`);
        return { browser, args, renderer: probe.renderer };
      }
      last = `no webgl context args=${args.join(" ")}`;
      console.warn(`SHOT WARN ${last}`);
    } catch (err) {
      last = `${err.message} args=${args.join(" ")}`;
      console.warn(`SHOT WARN ${last}`);
    }
    await browser.close().catch(() => {});
  }
  throw new Error(`headless WebGL unavailable (${last})`);
}

async function sampleTerrain(page) {
  return page.evaluate(() => {
    const canvas = document.querySelector("canvas");
    if (!canvas || canvas.width < 8 || canvas.height < 8) {
      return { terrain: false, reason: "no canvas", nonBg: 0, colors: 0 };
    }
    const w = 48;
    const h = 36;
    const probe = document.createElement("canvas");
    probe.width = w;
    probe.height = h;
    const ctx = probe.getContext("2d", { willReadFrequently: true });
    ctx.drawImage(canvas, 0, 0, canvas.width, canvas.height, 0, 0, w, h);
    const data = ctx.getImageData(0, 0, w, h).data;
    let nonBg = 0;
    let dark = 0;
    const colors = new Set();
    let samples = 0;
    for (let i = 0; i < data.length; i += 16) {
      const r = data[i];
      const g = data[i + 1];
      const b = data[i + 2];
      samples += 1;
      colors.add(`${r >> 4},${g >> 4},${b >> 4}`);
      const sky = Math.abs(r - 173) < 22 && Math.abs(g - 216) < 22 && Math.abs(b - 230) < 22;
      const black = r < 14 && g < 14 && b < 14;
      if (black) dark += 1;
      if (!sky && !black) nonBg += 1;
    }
    return {
      terrain: nonBg > samples * 0.08 && colors.size > 4,
      nonBg,
      dark,
      colors: colors.size,
      samples,
      width: canvas.width,
      height: canvas.height,
    };
  });
}

export function createShots({ evidencePath, disabled }) {
  const files = [];
  const errors = [];
  const sessions = new Map();
  let browserPromise = null;
  let closed = false;

  function dir() {
    const parsed = path.parse(evidencePath);
    return path.join(parsed.dir, `${parsed.name}-shots`);
  }

  function browserHandle() {
    if (!browserPromise) browserPromise = launchBrowser();
    return browserPromise;
  }

  if (!disabled) {
    browserHandle().catch((err) => {
      console.warn(`SHOT WARN browser: ${err.message}`);
    });
  }

  async function closeSession(bot) {
    const session = sessions.get(bot);
    if (!session) return;
    sessions.delete(bot);
    try {
      if (session.page) await session.page.close();
    } catch {
      // page already gone
    }
    try {
      if (bot.viewer && typeof bot.viewer.close === "function") bot.viewer.close();
    } catch {
      // viewer already gone
    }
  }

  async function ensureViewer(bot, deadline) {
    const existing = sessions.get(bot);
    if (existing && existing.page && !existing.page.isClosed()) return existing;
    if (existing) await closeSession(bot);

    const { mineflayer: startViewer } = require("prismarine-viewer");
    const port = await freePort();
    console.log(`SHOT viewer ${bot.username} version=${bot.version} port=${port}`);
    const listenState = bindViewer(port, () => {
      startViewer(bot, { port, firstPerson: true });
    });
    await sleep(50);
    if (listenState.error) throw listenState.error;
    await waitForHttp(port, Math.min(deadline, Date.now() + 4_000));
    const bound = await listenersOn(port);
    const foreign = bound.filter((addr) => addr !== "127.0.0.1" && addr !== "[::1]");
    if (foreign.length) {
      try {
        if (bot.viewer && bot.viewer.close) bot.viewer.close();
      } catch {
        // closing a bad bind
      }
      throw new Error(`viewer bound outside loopback: ${bound.join(",")}`);
    }
    if (!bound.includes("127.0.0.1")) {
      throw new Error(`viewer port ${port} not on 127.0.0.1 (${bound.join(",") || "none"})`);
    }

    const { browser } = await browserHandle();
    const page = await browser.newPage({ viewport: { width: 1280, height: 720 }, deviceScaleFactor: 1 });
    page.on("dialog", (dialog) => {
      dialog.dismiss().catch(() => {});
    });
    const pageErrors = [];
    page.on("pageerror", (err) => pageErrors.push(String(err && err.message ? err.message : err)));
    page.on("console", (msg) => {
      if (msg.type() === "error") pageErrors.push(msg.text());
    });
    await page.addInitScript(() => {
      const orig = HTMLCanvasElement.prototype.getContext;
      HTMLCanvasElement.prototype.getContext = function (type, attrs) {
        if (type === "webgl" || type === "webgl2" || type === "experimental-webgl") {
          attrs = Object.assign({}, attrs, { preserveDrawingBuffer: true });
        }
        return orig.call(this, type, attrs);
      };
    });
    await page.goto(`http://127.0.0.1:${port}/`, { waitUntil: "domcontentloaded", timeout: 8_000 });
    const session = { port, page, ready: false, pageErrors };
    sessions.set(bot, session);
    if (!bot.__fuguShotEnd) {
      bot.__fuguShotEnd = true;
      bot.once("end", () => {
        closeSession(bot).catch(() => {});
      });
    }
    return session;
  }

  async function paintChat(page, lines) {
    const html = lines.map((line) => motdToHtml(line));
    await page.evaluate((rows) => {
      let bar = document.getElementById("fugu-chat");
      if (!bar) {
        bar = document.createElement("div");
        bar.id = "fugu-chat";
        bar.style.cssText = [
          "position:fixed",
          "left:0",
          "right:0",
          "bottom:0",
          "z-index:20",
          "box-sizing:border-box",
          "min-height:44px",
          "max-height:46%",
          "overflow:hidden",
          "padding:8px 12px 10px",
          "background:rgba(0,0,0,0.62)",
          "color:#fff",
          "font:16px/1.35 Meiryo,Segoe UI,sans-serif",
          "text-shadow:1px 1px 0 #000",
          "pointer-events:none",
        ].join(";");
        document.body.appendChild(bar);
      }
      bar.innerHTML = rows.length
        ? rows.map((row) => `<div style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis">${row}</div>`).join("")
        : `<div style="color:#aaa">（チャットなし）</div>`;
    }, html);
  }

  async function shot(bot, name) {
    if (disabled || closed) return null;
    if (!bot) {
      errors.push(`${name}: no bot`);
      console.warn(`SHOT WARN ${name}: no bot`);
      return null;
    }
    rememberChat(bot);
    const started = Date.now();
    const deadline = started + SHOT_BUDGET_MS;
    try {
      const session = await ensureViewer(bot, deadline);
      const chunkBudget = Math.min(CHUNK_WAIT_MS, Math.max(0, deadline - Date.now() - 700));
      let sample = null;
      if (!session.ready && chunkBudget > 0) {
        const until = Date.now() + chunkBudget;
        while (Date.now() < until) {
          sample = await sampleTerrain(session.page);
          if (sample.terrain) {
            session.ready = true;
            break;
          }
          await sleep(250);
        }
      } else {
        await sleep(Math.min(300, Math.max(0, deadline - Date.now())));
        sample = await sampleTerrain(session.page);
      }
      const lines = recentChat(bot);
      await paintChat(session.page, lines);
      fs.mkdirSync(dir(), { recursive: true });
      const base = `${String(files.length + 1).padStart(2, "0")}-${safeName(name)}.png`;
      const file = path.join(dir(), base);
      await session.page.screenshot({ path: file, type: "png" });
      files.push(base);
      const ms = Date.now() - started;
      const terrain = sample && sample.terrain ? "terrain" : "empty";
      console.log(
        `SHOT ${file} ${ms}ms ${terrain} colors=${sample ? sample.colors : "?"} chat=${lines.map(plainMotd).join(" | ")}`
      );
      if (ms > SHOT_BUDGET_MS) console.warn(`SHOT WARN ${base} took ${ms}ms`);
      if (session.pageErrors.length) {
        console.warn(`SHOT WARN ${base} page: ${session.pageErrors.slice(-3).join(" || ")}`);
      }
      return file;
    } catch (err) {
      const message = `${name}: ${err && err.message ? err.message : err}`;
      errors.push(message.slice(0, 500));
      console.warn(`SHOT WARN ${message}`);
      return null;
    }
  }

  async function close() {
    closed = true;
    const bots = [...sessions.keys()];
    for (const bot of bots) {
      await closeSession(bot);
    }
    if (browserPromise) {
      try {
        const { browser } = await browserPromise;
        await browser.close();
      } catch {
        // launch never finished
      }
      browserPromise = null;
    }
  }

  return { shot, close, files, errors, rememberChat };
}
