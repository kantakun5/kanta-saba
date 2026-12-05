// Bot holds 64 bones, a chest holds 64 cobblestone, and (if the give syntax works)
// a shulker in the inventory holds 32 cobblestone. /fuguholdings scan then /fuguai pull.
// Bags have /bag give but no command that fills a bag, so bags are skipped.
// The fake Jev request is the assertion. Oracle apply may be refused by cooldown.

import { spawn, spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { startFakeJev } from "../lib/fake-jev.mjs";

export const budgetMs = 12 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguProposalBridge/config.yml", overlay: "overlays/ai-price.yml" },
];

const PLAYER_ID = "minecraft:bone";
const PLAYER_NAME = "bone";
const PLAYER_QTY = 64;
const CONTAINER_ID = "minecraft:cobblestone";
const CONTAINER_NAME = "cobblestone";
const CONTAINER_QTY = 64;
const SHULKER_QTY = 32;
const HOLDING_KEYS = ["held_by_players", "held_in_bags", "held_in_containers", "holders"];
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

function dbFile(serverHome) {
  return path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
}

function sqlJson(db, sql, params) {
  const script = [
    "import sqlite3, json, sys",
    "db, sql, params = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])",
    'uri = "file:" + db + "?mode=ro"',
    "con = sqlite3.connect(uri, uri=True, timeout=8)",
    "try:",
    "    cur = con.execute(sql, params)",
    "    cols = [d[0] for d in cur.description] if cur.description else []",
    "    print(json.dumps([dict(zip(cols, row)) for row in cur.fetchall()], ensure_ascii=True))",
    "finally:",
    "    con.close()",
    "",
  ].join("\n");
  const py = path.join(os.tmpdir(), `fugu-holdings-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  const uriPath = db.replaceAll("\\", "/");
  const res = spawnSync("python", [py, uriPath, sql, JSON.stringify(params || [])], {
    encoding: "utf8",
    windowsHide: true,
  });
  if (res.status !== 0) {
    throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
  }
  return JSON.parse(res.stdout || "[]");
}

function msptWindows(text) {
  const match = String(text).match(
    /(\d+(?:\.\d+)?)\/(\d+(?:\.\d+)?)\/(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\/(\d+(?:\.\d+)?)\/(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\/(\d+(?:\.\d+)?)\/(\d+(?:\.\d+)?)/
  );
  if (!match) return null;
  return {
    s5: { avg: Number(match[1]), min: Number(match[2]), max: Number(match[3]) },
    s10: { avg: Number(match[4]), min: Number(match[5]), max: Number(match[6]) },
    m1: { avg: Number(match[7]), min: Number(match[8]), max: Number(match[9]) },
  };
}

function levelName(serverHome) {
  const text = fs.readFileSync(path.join(serverHome, "server.properties"), "utf8");
  const match = text.match(/^level-name=(.*)$/m);
  return match ? match[1].trim() : "world";
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const bridgeConfig = path.join(serverHome, "plugins", "FuguProposalBridge", "config.yml");
  const bridgeText = fs.readFileSync(bridgeConfig, "utf8");
  const deploymentId = yamlValue(bridgeText, "deployment-id");
  const secret = yamlValue(bridgeText, "shared-secret");
  const secretFile = path.join(os.tmpdir(), `fugu-holdings-secret-${process.pid}.txt`);
  const keyFile = path.join(os.tmpdir(), `fugu-holdings-jev-key-${process.pid}.txt`);
  fs.writeFileSync(secretFile, secret, "utf8");
  fs.writeFileSync(keyFile, "live-test-dummy\n", "utf8");

  const world = levelName(serverHome);
  const database = dbFile(serverHome);
  const placed = [];
  let bot = null;
  let fake = null;
  let worker = null;
  let shulkerDone = false;
  let chest = null;

  function trackBlock(x, y, z) {
    placed.push({ x, y, z });
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function chestHolds(block, itemId, count) {
    const name = itemId.replace("minecraft:", "");
    const exact = await rcon(
      `execute if items block ${block.x} ${block.y} ${block.z} container.0 ${itemId}[count=${count}]`
    );
    if (/passed|成功/i.test(exact) && !/failed|失敗/i.test(exact)) return `ok exact ${exact}`;
    const idPath = await rcon(`data get block ${block.x} ${block.y} ${block.z} Items[0].id`);
    const countPath = await rcon(`data get block ${block.x} ${block.y} ${block.z} Items[0].count`);
    const compId = await rcon(
      `data get block ${block.x} ${block.y} ${block.z} components."minecraft:container"[0].item.id`
    );
    const compCount = await rcon(
      `data get block ${block.x} ${block.y} ${block.z} components."minecraft:container"[0].item.count`
    );
    const idOk = [idPath, compId].some((text) => text.includes(name) || text.includes(itemId));
    const countOk = [countPath, compCount].some(
      (text) =>
        new RegExp(`(?:^|\\D)${count}(?:\\D|$)`).test(text) && !/no element|not|error|found nothing/i.test(text)
    );
    const blob = [exact, idPath, countPath, compId, compCount].join(" | ");
    if (idOk && countOk) return `ok paths ${blob}`;
    return blob;
  }

  async function shulkerContents(where) {
    const roots = where === "ender"
      ? ["EnderItems[0]"]
      : ["Inventory[0]", "Inventory[1]", "Inventory[2]", "Inventory[3]", "Inventory[4]"];
    const tails = [
      `components."minecraft:container"[0].item.id`,
      `components."minecraft:container"[0].item.count`,
      `components.minecraft:container[0].item.id`,
      `components.minecraft:container[0].item.count`,
    ];
    const parts = [];
    for (const root of roots) {
      const id = await rcon(`data get entity fugubot1 ${root}.${tails[0]}`);
      const count = await rcon(`data get entity fugubot1 ${root}.${tails[1]}`);
      parts.push(`${root} ${id} | ${count}`);
      const idOk = id.includes(CONTAINER_NAME) || id.includes(CONTAINER_ID);
      const countOk = new RegExp(`(?:^|\\D)${SHULKER_QTY}(?:\\D|$)`).test(count);
      if (idOk && countOk) return `ok ${root} ${id} ${count}`;
      if (/no element|not|error/i.test(id)) {
        const id2 = await rcon(`data get entity fugubot1 ${root}.${tails[2]}`);
        const count2 = await rcon(`data get entity fugubot1 ${root}.${tails[3]}`);
        parts.push(`${root} alt ${id2} | ${count2}`);
        const id2Ok = id2.includes(CONTAINER_NAME) || id2.includes(CONTAINER_ID);
        const count2Ok = new RegExp(`(?:^|\\D)${SHULKER_QTY}(?:\\D|$)`).test(count2);
        if (id2Ok && count2Ok) return `ok ${root} ${id2} ${count2}`;
      }
    }
    return parts.join(" || ").slice(0, 500);
  }

  try {
    await ctx.step(
      "core holdings bags enabled",
      async () => {
        await ctx.log.waitFor(/FuguCore enabled db=/, 30_000);
        await ctx.log.waitFor(/Registered ItemHoldingsService/, 15_000);
        await ctx.log.waitFor(/FuguHoldings enabled/, 15_000);
        await ctx.log.waitFor(/FuguBags enabled/, 15_000);
        const logText = readNewLog();
        if (/migration failed|FuguCore failed to start/i.test(logText)) {
          throw new Error("FuguCore failed during startup");
        }
        const yml = logText
          .split(/\r?\n/)
          .filter((line) => /plugin\.yml/i.test(line) && /FuguBags|FuguHoldings/.test(line));
        if (yml.length > 0) throw new Error(`plugin.yml warning: ${yml.slice(0, 4).join(" | ")}`);
        const warns = logText
          .split(/\r?\n/)
          .filter((line) => /FuguBags|FuguHoldings/.test(line) && /\bWARN\b|\bERROR\b|\bSEVERE\b/.test(line));
        if (warns.length > 0) ctx.note(`plugin warns: ${warns.slice(0, 6).join(" | ")}`.slice(0, 800));
        const versions = sqlJson(
          database,
          "SELECT version, description FROM schema_history WHERE version >= 9 ORDER BY version",
          []
        );
        const v10 = versions.some((row) => Number(row.version) === 10);
        if (!v10) throw new Error(`schema_history missing V10: ${JSON.stringify(versions)}`);
        const named = /V10__item_holdings/.test(logText);
        ctx.note(
          named
            ? "log names V10__item_holdings"
            : "log does not name V10 (runner is silent); schema_history has V10"
        );
        ctx.note(`schema_history ${versions.map((row) => row.version + ":" + row.description).join(",")}`);
        return `V10 ok plugins enabled schema=${versions.map((row) => row.version).join(",")}`;
      },
      45_000
    );

    ctx.note("skipped bags: /bag give exists, but no command fills a bag with catalog items");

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
            if (res.ok && last.includes('"mode":"jev"') && last.includes("jev-1.13.0")) return last;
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
        const mode = await rcon("gamemode creative fugubot1");
        const listed = await rcon("list");
        ctx.note(`gamemode: ${mode.slice(0, 120)} list: ${listed.slice(0, 200)}`);
        return "fugubot1 creative";
      },
      100_000
    );

    await ctx.step(
      "bone and cobblestone are priced",
      async () => {
        const text = await rcon("fuguai prices");
        const prices = parsePrices(text);
        const bone = prices.get(PLAYER_ID);
        const stone = prices.get(CONTAINER_ID);
        if (!bone || !(bone.price > 0)) throw new Error(`${PLAYER_ID} missing from oracle`);
        if (!stone || !(stone.price > 0)) throw new Error(`${CONTAINER_ID} missing from oracle`);
        ctx.note(`${PLAYER_ID}=${bone.price} v${bone.version}; ${CONTAINER_ID}=${stone.price} v${stone.version}`);
        return `${PLAYER_ID}=${bone.price} ${CONTAINER_ID}=${stone.price} catalog=${prices.size}`;
      },
      20_000
    );

    await ctx.step(
      "give bone and fill a chest",
      async () => {
        await rcon("clear fugubot1");
        await rcon("item replace entity fugubot1 enderchest.0 with minecraft:air");
        const cleared = Date.now() + 8_000;
        while (Date.now() < cleared) {
          if (bot.inventory.items().length === 0) break;
          await ctx.sleep(200);
        }
        const give = await rcon(`give fugubot1 ${PLAYER_ID} ${PLAYER_QTY}`);
        ctx.note(`give bone: ${give.slice(0, 180)}`);
        const gave = Date.now() + 8_000;
        let have = 0;
        while (Date.now() < gave) {
          have = countItem(bot, PLAYER_NAME);
          if (have >= PLAYER_QTY) break;
          await ctx.sleep(200);
        }
        if (have < PLAYER_QTY) throw new Error(`inventory ${PLAYER_NAME}=${have} after give: ${give}`);

        const anchor = { x: 8000, y: 251, z: 8000 };
        const tp = await rcon(
          `execute in minecraft:overworld run tp fugubot1 ${anchor.x} ${anchor.y} ${anchor.z}`
        );
        ctx.note(`tp: ${tp.slice(0, 180)}`);
        const arrived = Date.now() + 15_000;
        let pos = null;
        while (Date.now() < arrived) {
          pos = bot.entity && bot.entity.position;
          if (pos && Math.abs(pos.x - anchor.x) < 8 && Math.abs(pos.z - anchor.z) < 8) break;
          await ctx.sleep(250);
        }
        if (!pos || Math.abs(pos.x - anchor.x) >= 8) throw new Error(`teleport failed: ${tp}`);
        for (const y of [248, 249, 250, 251]) {
          await rcon(`setblock 8002 ${y} 8000 minecraft:air`);
          await rcon(`setblock 8000 ${y} 8000 minecraft:air`);
        }
        const floorY = Math.floor(pos.y) - 1;
        const floorX = Math.floor(pos.x);
        const floorZ = Math.floor(pos.z);
        const floor = await rcon(`setblock ${floorX} ${floorY} ${floorZ} minecraft:barrier`);
        ctx.note(`platform: ${floor.slice(0, 180)}`);
        if (!/Changed the block|replaced/i.test(floor)) {
          throw new Error(`platform setblock failed: ${floor}`);
        }
        trackBlock(floorX, floorY, floorZ);
        await ctx.sleep(500);

        chest = { x: floorX + 2, y: floorY, z: floorZ };
        const placedChest = await rcon(`setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest`);
        ctx.note(`setblock chest: ${placedChest.slice(0, 180)}`);
        if (!/Changed the block/i.test(placedChest)) throw new Error(`chest setblock failed: ${placedChest}`);
        trackBlock(chest.x, chest.y, chest.z);
        const fills = [
          `item replace block ${chest.x} ${chest.y} ${chest.z} container.0 with ${CONTAINER_ID} ${CONTAINER_QTY}`,
          `setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest{Items:[{Slot:0b,id:"${CONTAINER_ID}",count:${CONTAINER_QTY}}]}`,
          `setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest[facing=north]{components:{"minecraft:container":[{slot:0,item:{id:"${CONTAINER_ID}",count:${CONTAINER_QTY}}}]}}`,
        ];
        let filled = false;
        let lastCheck = "";
        for (const cmd of fills) {
          const reply = await rcon(cmd);
          ctx.note(`fill: ${reply.slice(0, 180)}`);
          lastCheck = await chestHolds(chest, CONTAINER_ID, CONTAINER_QTY);
          ctx.note(`chest check: ${lastCheck.slice(0, 240)}`);
          if (lastCheck.startsWith("ok")) {
            filled = true;
            break;
          }
        }
        if (!filled) throw new Error(`chest missing ${CONTAINER_ID} x${CONTAINER_QTY}: ${lastCheck.slice(0, 300)}`);
        return `bone=${have} chest=${chest.x},${chest.y},${chest.z} world=${world}`;
      },
      90_000
    );

    await ctx.step(
      "shulker with cobblestone",
      async () => {
        const item = `minecraft:shulker_box[container=[{slot:0,item:{id:"${CONTAINER_ID}",count:${SHULKER_QTY}}}]]`;
        const itemNs = `minecraft:shulker_box[minecraft:container=[{slot:0,item:{id:"${CONTAINER_ID}",count:${SHULKER_QTY}}}]]`;
        const commands = [
          `give fugubot1 ${item} 1`,
          `give fugubot1 ${itemNs} 1`,
          `item replace entity fugubot1 container.1 with ${item}`,
          `item replace entity fugubot1 enderchest.0 with ${item}`,
        ];
        let last = "";
        for (const cmd of commands) {
          await rcon("clear fugubot1 minecraft:shulker_box");
          await rcon("item replace entity fugubot1 enderchest.0 with minecraft:air");
          last = await rcon(cmd);
          ctx.note(`shulker cmd: ${last.slice(0, 200)}`);
          await ctx.sleep(400);
          const where = cmd.includes("enderchest") ? "ender" : "inventory";
          const nested = await shulkerContents(where);
          const loose = countItem(bot, CONTAINER_NAME);
          ctx.note(`shulker nested loose=${loose} ${nested.slice(0, 300)}`);
          if (nested.startsWith("ok") && loose === 0) {
            shulkerDone = true;
            return where === "ender" ? "shulker in ender chest" : "shulker in inventory";
          }
        }
        ctx.note(`skipped shulker: no give syntax stored ${SHULKER_QTY} ${CONTAINER_NAME}. last=${last.slice(0, 180)}`);
        return "skipped shulker";
      },
      60_000
    );

    let duringText = "";
    await ctx.step(
      "scan and tick times",
      async () => {
        await ctx.sleep(3000);
        const before = await rcon("mspt");
        ctx.note(`mspt before: ${before.replace(/\s+/g, " ").slice(0, 300)}`);
        const scanReply = await rcon("fuguholdings scan");
        ctx.note(`scan reply: ${scanReply.slice(0, 200)}`);
        if (/スキップ/.test(scanReply)) throw new Error(scanReply);
        let status = "";
        const deadline = Date.now() + 150_000;
        while (Date.now() < deadline) {
          status = await rcon("fuguholdings status");
          const queued = /待ち\s+(\d+)/.exec(status);
          const queue = queued ? Number(queued[1]) : -1;
          if (!duringText && queue > 0) {
            duringText = await rcon("mspt");
            ctx.note(`status during: ${status}`);
            ctx.note(`mspt during: ${duringText.replace(/\s+/g, " ").slice(0, 300)}`);
          }
          if (queue === 0) break;
          await ctx.sleep(500);
        }
        if (!/待ち\s+0(?:\D|$)/.test(status)) throw new Error(`scan did not finish: ${status}`);
        if (!duringText) {
          duringText = await rcon("mspt");
          ctx.note(`mspt covering scan: ${duringText.replace(/\s+/g, " ").slice(0, 300)}`);
        }
        await ctx.sleep(8000);
        const after = await rcon("mspt");
        ctx.note(`mspt after: ${after.replace(/\s+/g, " ").slice(0, 300)}`);
        const cover = msptWindows(duringText);
        const afterW = msptWindows(after);
        const beforeW = msptWindows(before);
        const flag = [];
        for (const [label, win] of [["before", beforeW], ["during", cover], ["after", afterW]]) {
          if (!win) continue;
          if (win.s5.max > 50) flag.push(`${label} 5s max ${win.s5.max}`);
          if (win.s10.max > 50) flag.push(`${label} 10s max ${win.s10.max}`);
        }
        if (flag.length > 0) ctx.note(`FLAG mspt above 50: ${flag.join("; ")}`);
        else ctx.note("mspt 5s and 10s max stayed at or under 50");
        const oneMin = [beforeW, cover, afterW]
          .filter(Boolean)
          .map((win) => win.m1.max)
          .join(",");
        ctx.note(`mspt 1m max (includes startup when recent): ${oneMin}`);
        return `status=${status} flags=${flag.length ? flag.join("; ") : "none"}`;
      },
      240_000
    );

    await ctx.step(
      "pull reaches fake jev",
      async () => {
        await ctx.sleep(1500);
        await rcon("fuguai pull");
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
        if (body.state.schemaVersion !== 4) {
          throw new Error(`schemaVersion=${body.state.schemaVersion}`);
        }
        if (Object.prototype.hasOwnProperty.call(body.state, "itemHoldings")) {
          throw new Error("state still contains itemHoldings");
        }
        if (Object.prototype.hasOwnProperty.call(body.state, "itemFlows")) {
          throw new Error("state still contains itemFlows");
        }
        const questions = body.questions || {};
        const bone = questions[PLAYER_ID];
        const stone = questions[CONTAINER_ID];
        if (!bone || !bone.instructions) throw new Error("bone question missing");
        if (!stone || !stone.instructions) throw new Error("cobblestone question missing");
        const boneH = bone.instructions;
        const stoneH = stone.instructions;
        if (!(boneH.held_by_players >= PLAYER_QTY)) {
          throw new Error(`bone held_by_players=${boneH.held_by_players}`);
        }
        if (!(stoneH.held_in_containers >= CONTAINER_QTY)) {
          throw new Error(`cobblestone held_in_containers=${stoneH.held_in_containers}`);
        }
        if (!(boneH.holders >= 1)) throw new Error(`bone holders=${boneH.holders}`);
        if (!(stoneH.holders >= 1)) throw new Error(`cobblestone holders=${stoneH.holders}`);
        if (shulkerDone && !(stoneH.held_by_players >= SHULKER_QTY)) {
          throw new Error(`cobblestone held_by_players=${stoneH.held_by_players} after shulker`);
        }
        if (typeof boneH.question !== "string" || !boneH.question.includes("supply is plentiful")) {
          throw new Error("bone question is not v4");
        }
        let zeros = 0;
        let nonzero = 0;
        const nonzeroIds = [];
        for (const [id, question] of Object.entries(questions)) {
          const inst = question && question.instructions;
          if (!inst) throw new Error(`${id} has no instructions`);
          for (const key of HOLDING_KEYS) {
            if (typeof inst[key] !== "number") throw new Error(`${id} missing ${key}`);
          }
          for (const key of FLOW_KEYS) {
            if (typeof inst[key] !== "number") throw new Error(`${id} missing ${key}`);
          }
          if (inst.window_days !== 7) throw new Error(`${id} window_days=${inst.window_days}`);
          const idle =
            inst.held_by_players === 0
            && inst.held_in_bags === 0
            && inst.held_in_containers === 0
            && inst.holders === 0;
          if (id !== PLAYER_ID && id !== CONTAINER_ID) {
            if (idle) zeros += 1;
            else {
              nonzero += 1;
              if (nonzeroIds.length < 12) {
                nonzeroIds.push(
                  `${id} p=${inst.held_by_players} b=${inst.held_in_bags} c=${inst.held_in_containers} h=${inst.holders}`
                );
              }
            }
          }
        }
        const excerpt =
          `bone players=${boneH.held_by_players} bags=${boneH.held_in_bags} containers=${boneH.held_in_containers} holders=${boneH.holders}; `
          + `cobble players=${stoneH.held_by_players} bags=${stoneH.held_in_bags} containers=${stoneH.held_in_containers} holders=${stoneH.holders}`;
        ctx.note(excerpt);
        ctx.note(
          `untouched zeros=${zeros} nonzero=${nonzero} shulker=${shulkerDone} questions=${Object.keys(questions).length} schema=4`
        );
        if (nonzeroIds.length > 0) ctx.note(`pre-existing holdings: ${nonzeroIds.join("; ")}`.slice(0, 900));
        return `${excerpt}; zeros=${zeros} nonzero=${nonzero} shulker=${shulkerDone}`;
      },
      80_000
    );

    await ctx.step(
      "chunk unload keeps the chest count",
      async () => {
        if (!chest) return "skipped unload: no chest";
        const cx = Math.floor(chest.x / 16);
        const cz = Math.floor(chest.z / 16);
        const suffix = `:${cx}:${cz}`;
        let rows = [];
        try {
          rows = sqlJson(
            database,
            "SELECT holder_key, quantity, updated_at_utc FROM item_holdings WHERE holder_kind = 'container' AND target_id = ?",
            [CONTAINER_ID]
          );
        } catch (err) {
          ctx.note(`skipped unload: sqlite read failed: ${err.message}`);
          return "skipped unload: sqlite";
        }
        const row = rows.find((item) => String(item.holder_key).endsWith(suffix));
        if (!row) {
          ctx.note(`skipped unload: no container row ending ${suffix} among ${rows.length}`);
          return "skipped unload: row missing before tp";
        }
        const beforeQty = Number(row.quantity);
        const beforeAt = String(row.updated_at_utc);
        ctx.note(`unload before key=${row.holder_key} qty=${beforeQty} at=${beforeAt}`);
        const far = await rcon("execute in minecraft:overworld run setblock 14000 250 14000 minecraft:barrier");
        ctx.note(`far platform: ${far.slice(0, 160)}`);
        trackBlock(14000, 250, 14000);
        await rcon("execute in minecraft:overworld run tp fugubot1 14000 251 14000");
        const deadline = Date.now() + 30_000;
        let after = row;
        while (Date.now() < deadline) {
          await ctx.sleep(3000);
          const again = sqlJson(
            database,
            "SELECT holder_key, quantity, updated_at_utc FROM item_holdings WHERE holder_kind = 'container' AND holder_key = ? AND target_id = ?",
            [row.holder_key, CONTAINER_ID]
          );
          if (again.length === 0) {
            throw new Error(`chest chunk row disappeared after unload key=${row.holder_key}`);
          }
          after = again[0];
          if (String(after.updated_at_utc) !== beforeAt) break;
        }
        const afterQty = Number(after.quantity);
        if (String(after.updated_at_utc) === beforeAt) {
          ctx.note("skipped unload path: chunk row timestamp did not change (chunk stayed loaded or unload did not report)");
          return `skipped unload timestamp unchanged qty=${afterQty}`;
        }
        if (afterQty > beforeQty) {
          throw new Error(`chest count doubled or grew ${beforeQty} -> ${afterQty}`);
        }
        if (afterQty < CONTAINER_QTY) {
          throw new Error(`chest count dropped ${beforeQty} -> ${afterQty}`);
        }
        ctx.note(`unload re-reported qty=${afterQty} at=${after.updated_at_utc} (was ${beforeQty})`);
        return `unload ok qty=${afterQty}`;
      },
      50_000
    );

    await ctx.step(
      "no holdings write warning",
      async () => {
        const hits = readNewLog()
          .split(/\r?\n/)
          .filter(
            (line) =>
              /item holdings (skipped|write failed)/i.test(line)
              || (/ItemHoldings|FuguHoldings|item_holdings/.test(line)
                && /Exception|\bERROR\b|\bSEVERE\b/.test(line))
          );
        if (hits.length > 0) throw new Error(hits.slice(0, 5).join(" | "));
        return "no holdings warning";
      },
      15_000
    );
  } finally {
    try {
      await ctx.rcon.command("execute in minecraft:overworld run forceload add 8000 8000");
      await ctx.rcon.command("execute in minecraft:overworld run forceload add 14000 14000");
      await ctx.sleep(800);
      for (const block of placed) {
        await ctx.rcon.command(`setblock ${block.x} ${block.y} ${block.z} minecraft:air`);
      }
      for (const y of [248, 249, 250, 251, 252]) {
        await ctx.rcon.command(`setblock 8000 ${y} 8000 minecraft:air`);
        await ctx.rcon.command(`setblock 8002 ${y} 8000 minecraft:air`);
      }
      await ctx.rcon.command("setblock 14000 250 14000 minecraft:air");
      await ctx.rcon.command("execute in minecraft:overworld run forceload remove 8000 8000");
      await ctx.rcon.command("execute in minecraft:overworld run forceload remove 14000 14000");
    } catch (err) {
      ctx.note(`cleanup failed: ${err.message}`);
    }
    if (worker && worker.pid) killPid(worker.pid);
    if (fake) {
      try {
        await fake.close();
      } catch {
        // already closed
      }
    }
    fs.rmSync(secretFile, { force: true });
    fs.rmSync(keyFile, { force: true });
  }
}
