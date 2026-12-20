// Bot sells 64 bones and buys 1 coal through the /shop GUI, then /fuguai pull.
// /shop has no per-item command: /shop sell opens buyback, and a shift-click on the
// player-inventory stack sells that whole stack. /shop buy opens the catalog; coal is
// the first item in the ores category. Oracle cooldown may refuse the apply; this
// scenario checks the fake Jev request, not whether a price changed.

import { spawn, spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { startFakeJev } from "../lib/fake-jev.mjs";

export const budgetMs = 8 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguProposalBridge/config.yml", overlay: "overlays/ai-price.yml" },
];

const COMMAND_GAP_MS = 11_000;
const SELL_ID = "minecraft:bone";
const SELL_NAME = "bone";
const SELL_QTY = 64;
const BUY_ID = "minecraft:coal";
const BUY_NAME = "coal";
const FLOW_KEYS = ["buy_qty_7d", "sell_qty_7d", "buy_minor_7d", "sell_minor_7d", "trades_7d"];

function javaExe() {
  const home = process.env.JAVA_HOME;
  if (!home) throw new Error("JAVA_HOME is not set");
  return path.join(home, "bin", process.platform === "win32" ? "java.exe" : "java");
}

function workerJar() {
  const buildRoot =
    process.env.FUGU_BUILD_ROOT && process.env.FUGU_BUILD_ROOT.trim()
      ? process.env.FUGU_BUILD_ROOT.trim()
      : path.join(process.env.LOCALAPPDATA || "", "Temp", "fugu-build");
  const libs = path.join(buildRoot, "fugu-economy-proposal-worker", "libs");
  if (!fs.existsSync(libs)) throw new Error(`no worker libs at ${libs}`);
  const jars = fs
    .readdirSync(libs)
    .filter((name) => name.startsWith("FuguEconomyProposalWorker") && name.endsWith(".jar"))
    .map((name) => path.join(libs, name));
  if (jars.length === 0) throw new Error(`no worker jar in ${libs}`);
  jars.sort((a, b) => fs.statSync(b).mtimeMs - fs.statSync(a).mtimeMs);
  return jars[0];
}

function yamlValue(text, key) {
  for (const line of text.split(/\r?\n/)) {
    if (line.startsWith(key + ":")) {
      return line.slice(key.length + 1).trim().replace(/^["']|["']$/g, "");
    }
  }
  throw new Error(`bridge config missing ${key}`);
}

function parsePrices(text) {
  const prices = new Map();
  const re = /(minecraft:[a-z0-9_]+)=([0-9.]+)\s+v(\d+)/g;
  let match;
  while ((match = re.exec(text))) {
    prices.set(match[1], { price: Number(match[2]), version: Number(match[3]) });
  }
  return prices;
}

function parseShopCategories(text) {
  const lines = text.split(/\r?\n/);
  const cats = [];
  let inCategories = false;
  let current = null;
  let inItems = false;
  for (const line of lines) {
    if (!inCategories) {
      if (line === "categories:") inCategories = true;
      continue;
    }
    if (line.length > 0 && !line.startsWith(" ") && !line.startsWith("#")) break;
    const cat = line.match(/^  ([A-Za-z0-9_-]+):\s*$/);
    if (cat) {
      current = { id: cat[1], items: [] };
      cats.push(current);
      inItems = false;
      continue;
    }
    if (!current) continue;
    if (/^    items:\s*$/.test(line)) {
      inItems = true;
      continue;
    }
    if (!inItems) continue;
    const item = line.match(/^      - ([A-Z0-9_]+)\s*$/);
    if (item) current.items.push(item[1]);
    else if (/^    [A-Za-z0-9_]/.test(line)) inItems = false;
  }
  return cats;
}

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function killPid(pid) {
  if (!pid) return;
  spawnSync("taskkill", ["/PID", String(pid), "/T", "/F"], { windowsHide: true });
}

function waitWindow(bot, ms = 12_000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      bot.removeListener("windowOpen", onOpen);
      reject(new Error("shop window timeout"));
    }, ms);
    function onOpen(window) {
      clearTimeout(timer);
      resolve(window);
    }
    bot.once("windowOpen", onOpen);
  });
}

function findSlot(window, name, minCount, from) {
  const slots = window.slots || [];
  for (let i = from; i < slots.length; i += 1) {
    const slot = slots[i];
    if (slot && slot.name === name && slot.count >= minCount) return i;
  }
  return -1;
}

function slotNames(window, from, to) {
  const slots = window.slots || [];
  const end = Math.min(to, slots.length);
  const names = [];
  for (let i = from; i < end; i += 1) {
    if (slots[i]) names.push(`${i}:${slots[i].name}x${slots[i].count}`);
  }
  return names.join(",") || "(empty)";
}

function readNewLog() {
  const file = process.env.FUGU_LOG;
  if (!file) throw new Error("FUGU_LOG is not set");
  const offset = Number(process.env.FUGU_LOG_OFFSET || 0);
  const stat = fs.statSync(file);
  const start = Number.isFinite(offset) && offset > 0 && offset < stat.size ? offset : 0;
  const fd = fs.openSync(file, "r");
  try {
    const buf = Buffer.alloc(stat.size - start);
    fs.readSync(fd, buf, 0, buf.length, start);
    return buf.toString("utf8");
  } finally {
    fs.closeSync(fd);
  }
}

function tradeLogHits(text) {
  const hits = [];
  const lines = text.split(/\r?\n/);
  for (const line of lines) {
    if (/item trade log (skipped|write failed)/i.test(line)) hits.push(line.trim());
    else if (/ItemTradeLog|item_trade_log/.test(line) && /Exception|\bERROR\b|\bSEVERE\b/.test(line)) {
      hits.push(line.trim());
    }
  }
  return hits;
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const bridgeConfig = path.join(serverHome, "plugins", "FuguProposalBridge", "config.yml");
  const bridgeText = fs.readFileSync(bridgeConfig, "utf8");
  const deploymentId = yamlValue(bridgeText, "deployment-id");
  const secret = yamlValue(bridgeText, "shared-secret");
  const shopText = fs.readFileSync(
    path.join(serverHome, "plugins", "FuguServerShop", "config.yml"),
    "utf8"
  );
  const categories = parseShopCategories(shopText);
  const boneCat = categories.findIndex((cat) => cat.items.includes("BONE"));
  const coalCat = categories.findIndex((cat) => cat.items.includes("COAL"));
  if (boneCat < 0) throw new Error("shop catalog has no BONE");
  if (coalCat < 0) throw new Error("shop catalog has no COAL");
  const coalSlot = categories[coalCat].items.indexOf("COAL");
  ctx.note(
    `shop bone category=${categories[boneCat].id}#${boneCat} coal category=${categories[coalCat].id}#${coalCat} slot=${coalSlot}`
  );

  const secretFile = path.join(os.tmpdir(), `fugu-item-flows-secret-${process.pid}.txt`);
  const keyFile = path.join(os.tmpdir(), `fugu-item-flows-jev-key-${process.pid}.txt`);
  fs.writeFileSync(secretFile, secret, "utf8");
  fs.writeFileSync(keyFile, "live-test-dummy\n", "utf8");

  const lastCmd = new Map();
  let bot = null;
  let fake = null;
  let worker = null;

  async function pauseCommand(username) {
    const at = (lastCmd.get(username) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(username, Date.now());
  }

  async function openShop(text) {
    await pauseCommand(bot.username);
    const pending = waitWindow(bot);
    bot.chat(text);
    return pending;
  }

  async function click(slot, button, mode) {
    try {
      await bot.clickWindow(slot, button, mode);
      return "accepted";
    } catch (err) {
      const message = err && err.message ? err.message : String(err);
      ctx.note(`click slot=${slot} button=${button} mode=${mode}: ${message}`);
      return message;
    }
  }

  try {
    await ctx.step(
      "core and shop enabled",
      async () => {
        const core = await ctx.log.waitFor(/FuguCore enabled db=/, 30_000);
        const shop = await ctx.log.waitFor(/FuguServerShop enabled/, 30_000);
        const logText = readNewLog();
        if (/migration failed|FuguCore failed to start/i.test(logText)) {
          throw new Error("FuguCore failed during startup");
        }
        const namedV9 = /V9__item_trade_log/.test(logText);
        ctx.note(namedV9 ? "log names V9__item_trade_log" : "log does not name V9 (runner is silent)");
        return `${core.trim()} | ${shop.trim()}`;
      },
      40_000
    );

    fake = await startFakeJev(8792);
    const jar = workerJar();
    const stderr = [];
    worker = spawn(
      javaExe(),
      [
        "-jar",
        jar,
        "--port",
        "8791",
        "--secret-file",
        secretFile,
        "--deployment-id",
        deploymentId,
        "--jev-base-url",
        "http://127.0.0.1:8792",
        "--jev-key-file",
        keyFile,
      ],
      { windowsHide: true, stdio: ["ignore", "ignore", "pipe"] }
    );
    worker.stderr.on("data", (chunk) => {
      stderr.push(chunk.toString("utf8"));
      if (stderr.length > 20) stderr.shift();
    });
    worker.stderrTail = () => stderr.join("").slice(-500);
    ctx.note(`worker pid=${worker.pid} jar=${path.basename(jar)}`);

    await ctx.step(
      "worker health jev",
      async () => {
        const deadline = Date.now() + 20_000;
        let last = "";
        while (Date.now() < deadline) {
          if (worker.exitCode != null) throw new Error(`worker exited ${worker.exitCode}`);
          try {
            const res = await fetch("http://127.0.0.1:8791/health");
            last = await res.text();
            if (res.ok && last.includes('"mode":"jev"') && last.includes("jev-1.16.0")) {
              return last;
            }
          } catch {
            // still starting
          }
          await ctx.sleep(200);
        }
        throw new Error(`worker health not jev: ${last} stderr=${worker.stderrTail()}`);
      },
      30_000
    );

    await ctx.step(
      "join bot",
      async () => {
        bot = await ctx.bots.join("fugubot1", 90_000);
        await ctx.sleep(1500);
        await ctx.rcon.command("gamemode survival fugubot1");
        return "fugubot1";
      },
      100_000
    );

    await ctx.step(
      "bone and coal are priced",
      async () => {
        const text = String(await ctx.rcon.command("fuguai prices"));
        const prices = parsePrices(text);
        const bone = prices.get(SELL_ID);
        const coal = prices.get(BUY_ID);
        if (!bone || !(bone.price > 0)) throw new Error(`${SELL_ID} missing from oracle`);
        if (!coal || !(coal.price > 0)) throw new Error(`${BUY_ID} missing from oracle`);
        ctx.note(`${SELL_ID}=${bone.price} v${bone.version}; ${BUY_ID}=${coal.price} v${coal.version}`);
        return `${SELL_ID}=${bone.price} ${BUY_ID}=${coal.price} catalog=${prices.size}`;
      },
      20_000
    );

    await ctx.step(
      "sell 64 bone",
      async () => {
        await ctx.rcon.command("clear fugubot1");
        const cleared = Date.now() + 8_000;
        while (Date.now() < cleared) {
          if (bot.inventory.items().length === 0) break;
          await ctx.sleep(200);
        }
        const reply = String(await ctx.rcon.command(`give fugubot1 ${SELL_ID} ${SELL_QTY}`));
        ctx.note(`give: ${reply}`.slice(0, 200));
        const gave = Date.now() + 8_000;
        let have = 0;
        while (Date.now() < gave) {
          have = countItem(bot, SELL_NAME);
          if (have >= SELL_QTY) break;
          await ctx.sleep(200);
        }
        if (have < SELL_QTY) throw new Error(`inventory ${SELL_NAME}=${have}`);
        const window = await openShop("/shop sell");
        await ctx.sleep(700);
        const start = Number.isFinite(window.inventoryStart) ? window.inventoryStart : 54;
        const slot = findSlot(window, SELL_NAME, SELL_QTY, start);
        if (slot < 0) {
          throw new Error(`bone not in shop window [${slotNames(window, start, start + 36)}]`);
        }
        ctx.note(`sell click slot=${slot} start=${start}`);
        await ctx.shot(bot, "売却前");
        const heard = ctx.bots.waitMessage(
          bot,
          (line) => /売却|買い取れ|売却に失敗|処理中/.test(strip(line)),
          20_000
        );
        await click(slot, 0, 1);
        const line = strip(await heard);
        if (!line.includes("売却")) throw new Error(`sell refused: ${line}`);
        if (!/[×x]\s*64(?!\d)/.test(line)) throw new Error(`sell qty not ${SELL_QTY}: ${line}`);
        await ctx.shot(bot, "売却後");
        try {
          bot.closeWindow(window);
        } catch {
          // already closed
        }
        return line.slice(0, 300);
      },
      90_000
    );

    await ctx.step(
      "buy 1 coal",
      async () => {
        const window = await openShop("/shop buy");
        await ctx.sleep(700);
        await click(coalCat, 0, 0);
        const listed = Date.now() + 8_000;
        let itemSlot = -1;
        while (Date.now() < listed) {
          const current = bot.currentWindow || window;
          itemSlot = findSlot(current, BUY_NAME, 1, 0);
          if (itemSlot >= 0 && itemSlot < 45) break;
          await ctx.sleep(200);
        }
        if (itemSlot < 0 || itemSlot >= 45) {
          const current = bot.currentWindow || window;
          throw new Error(`coal not in shop page [${slotNames(current, 0, 45)}]`);
        }
        await ctx.sleep(500);
        ctx.note(`buy click slot=${itemSlot}`);
        const heard = ctx.bots.waitMessage(
          bot,
          (line) => /購入|残高が足り|購入できません|この品は購入/.test(strip(line)),
          20_000
        );
        await click(itemSlot, 0, 0);
        const line = strip(await heard);
        if (!line.includes("購入")) throw new Error(`buy refused: ${line}`);
        if (!/[×x]\s*1(?!\d)/.test(line)) throw new Error(`buy qty not 1: ${line}`);
        const got = Date.now() + 8_000;
        let have = 0;
        while (Date.now() < got) {
          have = countItem(bot, BUY_NAME);
          if (have >= 1) break;
          await ctx.sleep(200);
        }
        if (have < 1) throw new Error(`inventory ${BUY_NAME}=${have} after buy`);
        await ctx.shot(bot, "購入後");
        try {
          bot.closeWindow(bot.currentWindow || window);
        } catch {
          // already closed
        }
        return line.slice(0, 300);
      },
      90_000
    );

    await ctx.step(
      "pull reaches fake jev",
      async () => {
        await ctx.sleep(1500);
        await ctx.rcon.command("fuguai pull");
        const deadline = Date.now() + 60_000;
        let raw = "";
        while (Date.now() < deadline) {
          try {
            const res = await fetch("http://127.0.0.1:8792/last-request");
            if (res.ok) {
              raw = await res.text();
              break;
            }
          } catch {
            // worker has not called yet
          }
          await ctx.sleep(400);
        }
        if (!raw) throw new Error(`no fake jev request stderr=${worker.stderrTail()}`);
        const body = JSON.parse(raw);
        if (!body.state || typeof body.state !== "object" || Array.isArray(body.state)) {
          throw new Error("request state is not an object");
        }
        if (Object.prototype.hasOwnProperty.call(body.state, "itemFlows")) {
          throw new Error("state still contains itemFlows");
        }
        const questions = body.questions || {};
        const bone = questions[SELL_ID];
        const coal = questions[BUY_ID];
        if (!bone || !bone.instructions) throw new Error("bone question missing");
        if (!coal || !coal.instructions) throw new Error("coal question missing");
        const boneFlow = bone.instructions;
        const coalFlow = coal.instructions;
        if (!(boneFlow.sell_qty_7d >= SELL_QTY)) {
          throw new Error(`bone sell_qty_7d=${boneFlow.sell_qty_7d}`);
        }
        if (!(boneFlow.trades_7d >= 1)) throw new Error(`bone trades_7d=${boneFlow.trades_7d}`);
        if (!(coalFlow.buy_qty_7d >= 1)) throw new Error(`coal buy_qty_7d=${coalFlow.buy_qty_7d}`);
        let zeros = 0;
        for (const [id, question] of Object.entries(questions)) {
          const flow = question && question.instructions;
          if (!flow) throw new Error(`${id} has no instructions`);
          for (const key of FLOW_KEYS) {
            if (typeof flow[key] !== "number") throw new Error(`${id} missing ${key}`);
          }
          if (flow.window_days !== 7) throw new Error(`${id} window_days=${flow.window_days}`);
          const idle =
            flow.buy_qty_7d === 0
            && flow.sell_qty_7d === 0
            && flow.buy_minor_7d === 0
            && flow.sell_minor_7d === 0
            && flow.trades_7d === 0;
          if (id !== SELL_ID && id !== BUY_ID) {
            if (!idle) throw new Error(`${id} expected zeros ${JSON.stringify(flow)}`);
            zeros += 1;
          }
        }
        const summary =
          `bone sell_qty_7d=${boneFlow.sell_qty_7d} trades_7d=${boneFlow.trades_7d} `
          + `sell_minor_7d=${boneFlow.sell_minor_7d} buy_qty_7d=${boneFlow.buy_qty_7d}; `
          + `coal buy_qty_7d=${coalFlow.buy_qty_7d} buy_minor_7d=${coalFlow.buy_minor_7d} `
          + `trades_7d=${coalFlow.trades_7d} sell_qty_7d=${coalFlow.sell_qty_7d}; `
          + `zeros=${zeros} questions=${Object.keys(questions).length} schema=${body.state.schemaVersion}`;
        ctx.note(summary);
        return summary;
      },
      80_000
    );

    await ctx.step(
      "no item trade log exception",
      async () => {
        await ctx.sleep(1500);
        const hits = tradeLogHits(readNewLog());
        if (hits.length > 0) throw new Error(hits.slice(0, 5).join(" | "));
        return "no item trade log warning";
      },
      20_000
    );
  } finally {
    if (worker && worker.pid) killPid(worker.pid);
    if (fake) await fake.close();
    fs.rmSync(secretFile, { force: true });
    fs.rmSync(keyFile, { force: true });
  }
}
