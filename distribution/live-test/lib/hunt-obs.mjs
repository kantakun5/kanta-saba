const COMMAND_GAP_MS = 11_000;
const ARENA = { x: 18000.5, y: 180, z: 18000.5 };

function plain(value) {
  if (value == null) return "";
  if (typeof value === "string") return value.replace(/§./g, "");
  if (typeof value.toString === "function") {
    const text = value.toString();
    if (text && text !== "[object Object]") return String(text).replace(/§./g, "");
  }
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function parseDebug(line) {
  const at = line.indexOf("hunt debug ");
  if (at < 0) return null;
  const parts = line.slice(at + "hunt debug ".length).trim().split(/\s+/);
  const fields = { kind: parts[0] || "", raw: line.trim() };
  for (const token of parts.slice(1)) {
    const eq = token.indexOf("=");
    if (eq > 0) fields[token.slice(0, eq)] = token.slice(eq + 1);
  }
  return fields;
}

function near(actual, expected) {
  const a = Number(actual);
  const e = Number(expected);
  if (!Number.isFinite(a) || !Number.isFinite(e)) return false;
  return Math.abs(a - e) <= Math.max(0.05, Math.abs(e) * 0.08);
}

function yawError(line) {
  const dx = Number(line.tx) - Number(line.x);
  const dz = Number(line.tz) - Number(line.z);
  if (dx * dx + dz * dz < 1) return 180;
  const expected = (Math.atan2(-dx, dz) * 180) / Math.PI;
  let delta = ((Number(line.yaw) - expected + 540) % 360) - 180;
  if (delta < -180) delta += 360;
  return Math.abs(delta);
}

export function createHunt(ctx) {
  const lastCommand = new Map();
  const results = [];
  let cursor = 0;

  function noteResult(status, name, detail) {
    const line = `${status} ${name}: ${detail}`;
    results.push({ status, name, detail });
    ctx.note(line);
    if (status === "FAIL") {
      const error = new Error(line);
      error.checkFail = true;
      throw error;
    }
  }

  function pull() {
    const text = ctx.log.textSince(cursor);
    const nl = text.lastIndexOf("\n");
    const cut = nl >= 0 ? nl + 1 : 0;
    const stable = text.slice(0, cut);
    const lines = [];
    const re = /hunt debug [^\r\n]+/g;
    let match;
    while ((match = re.exec(stable))) {
      const parsed = parseDebug(match[0]);
      if (parsed) lines.push(parsed);
    }
    cursor += cut;
    return lines;
  }

  async function until(ms, pred) {
    const started = Date.now();
    const found = [];
    while (Date.now() - started < ms) {
      for (const line of pull()) {
        if (!pred || pred(line)) found.push(line);
      }
      if (found.length) return found;
      await ctx.sleep(50);
    }
    pull();
    return found;
  }

  async function arm(bot) {
    const remain = COMMAND_GAP_MS - (Date.now() - (lastCommand.get(bot.username) || 0));
    if (remain > 0) await ctx.sleep(remain);
  }

  async function say(bot, text, critical = false) {
    const key = bot.username;
    const prev = lastCommand.get(key) || 0;
    const remain = COMMAND_GAP_MS - (Date.now() - prev);
    if (remain > 0) {
      if (critical) {
        throw new Error(`command gap not armed for ${key} (${remain}ms left)`);
      }
      await ctx.sleep(remain);
    }
    bot.chat(text);
    lastCommand.set(key, Date.now());
  }

  async function chat(bot, text, pred, timeoutMs = 8_000) {
    await arm(bot);
    const heard = ctx.bots.waitMessage(bot, pred, timeoutMs);
    bot.chat(text);
    lastCommand.set(bot.username, Date.now());
    return heard;
  }

  async function joinBot(name) {
    const logWait = ctx.log.waitFor(new RegExp(`${name} joined the game|${name} がゲームに参加`), 90_000);
    const bot = await ctx.bots.join(name, 90_000);
    await logWait;
    return bot;
  }

  async function rcon(command) {
    const reply = await ctx.rcon.command(command);
    return String(reply ?? "").trim();
  }

  async function tpWorld(bot, x, y, z) {
    const reply = await rcon(`tp ${bot.username} ${x} ${y} ${z}`);
    const deadline = Date.now() + 12_000;
    while (Date.now() < deadline) {
      const pos = bot.entity && bot.entity.position;
      if (pos && Math.abs(pos.x - x) < 2 && Math.abs(pos.z - z) < 2) return pos;
      await ctx.sleep(200);
    }
    const pos = bot.entity && bot.entity.position;
    throw new Error(
      `tp ${bot.username} stuck at ${pos ? `${pos.x},${pos.y},${pos.z}` : "unknown"} reply=${reply}`
    );
  }

  async function tpBoss(bot, dx, dz) {
    const reply = await rcon(
      `execute at @e[tag=fugu_hunt_boss,limit=1] run tp ${bot.username} ~${dx} ~ ~${dz}`
    );
    if (/no entity|Could not|Incorrect|Unknown|いません|見つかりません/i.test(reply)) {
      throw new Error(`tp at boss failed: ${reply}`);
    }
    const deadline = Date.now() + 6_000;
    while (Date.now() < deadline) {
      const pos = bot.entity && bot.entity.position;
      if (pos && Math.hypot(pos.x - ARENA.x, pos.z - ARENA.z) < 30) return reply;
      await ctx.sleep(200);
    }
    const pos = bot.entity && bot.entity.position;
    throw new Error(
      `tp at boss did not reach the arena (${pos ? `${pos.x},${pos.y},${pos.z}` : "unknown"}): ${reply}`
    );
  }

  async function heal(bot, regen = true) {
    await rcon(`effect clear ${bot.username}`);
    await rcon(`effect give ${bot.username} minecraft:instant_health 1 10 true`);
    await rcon(`effect give ${bot.username} minecraft:saturation 1 20 true`);
    if (regen) {
      await rcon(`effect give ${bot.username} minecraft:regeneration 8 0 true`);
    }
    await ctx.sleep(300);
  }

  async function joinJob(bot, job) {
    const seen = [];
    const onMsg = (message) => seen.push(plain(message));
    bot.on("messagestr", onMsg);
    await say(bot, `/jobs join ${job}`);
    const deadline = Date.now() + 8_000;
    let reply = "";
    while (Date.now() < deadline) {
      reply =
        seen.find(
          (text) =>
            text.includes("就") ||
            text.includes("join") ||
            text.includes("上限") ||
            text.toLowerCase().includes(job.toLowerCase())
        ) || "";
      if (reply) break;
      await ctx.sleep(200);
    }
    bot.removeListener("messagestr", onMsg);
    ctx.note(`${bot.username} /jobs join ${job} chat=${JSON.stringify(seen.slice(0, 6))}`);
    if (reply.includes("上限")) throw new Error(`jobs join ${job} failed: ${reply}`);
    if (reply) return reply;
    const info = await rcon(`jobs playerinfo ${bot.username}`);
    ctx.note(`${bot.username} playerinfo: ${info}`);
    const lowered = info.toLowerCase();
    if (lowered.includes(job.toLowerCase()) || info.includes("就")) return info;
    throw new Error(`jobs join ${job} was not confirmed: ${info}`);
  }

  async function bind(bot, job) {
    const reply = await chat(
      bot,
      `/jobskill bind 1 ${job}`,
      (text) => text.includes("スロット") || text.includes("未加入") || text.includes("未知"),
      10_000
    );
    if (String(reply).includes("未加入") || String(reply).includes("未知")) {
      throw new Error(`bind ${job} failed: ${reply}`);
    }
    return reply;
  }

  function watchTitle(bot, needle) {
    const hits = [];
    const onTitle = (value) => {
      const text = plain(value);
      if (text.includes(needle)) hits.push({ at: Date.now(), text });
    };
    bot.on("title", onTitle);
    return {
      hits,
      stop() {
        bot.removeListener("title", onTitle);
      },
    };
  }

  function effects(bot) {
    const raw = bot.entity && bot.entity.effects ? bot.entity.effects : {};
    const names = [];
    for (const [id, effect] of Object.entries(raw)) {
      const n = Number(id);
      const label = String(effect && effect.name ? effect.name : id).toLowerCase();
      if (n === 1 || n === 2 || label.includes("slow")) names.push("slowness");
      if (n === 17 || n === 18 || label.includes("weak")) names.push("weakness");
    }
    return names;
  }

  function watchEffects(bot) {
    const ids = [];
    const onEffect = (entity, effect) => {
      if (!bot.entity || entity.id !== bot.entity.id) return;
      ids.push(effect && effect.id != null ? effect.id : "?");
    };
    bot.on("entityEffect", onEffect);
    return {
      ids,
      stop() {
        bot.removeListener("entityEffect", onEffect);
      },
    };
  }

  function effectPresent(reply) {
    const text = String(reply || "");
    if (/found no elements|does not have|no entity|unknown|incorrect|error|ありません|持っていません|見つかりません/i.test(text)) {
      return false;
    }
    return /following entity data:\s*-?\d+/i.test(text);
  }

  async function serverDebuffs(name) {
    const slow = await rcon(
      `data get entity ${name} active_effects[{id:"minecraft:slowness"}].duration`
    );
    const weak = await rcon(
      `data get entity ${name} active_effects[{id:"minecraft:weakness"}].duration`
    );
    const slowness = effectPresent(slow);
    const weakness = effectPresent(weak);
    const unreadable =
      !slowness &&
      !weakness &&
      !/found no elements|does not have|no entity|ありません|持っていません/i.test(`${slow}\n${weak}`);
    return {
      slowness,
      weakness,
      unreadable,
      reply: `slow=${String(slow).replace(/\s+/g, " ")} weak=${String(weak).replace(/\s+/g, " ")}`.slice(0, 500),
    };
  }

  function summary() {
    return results.map((item) => `${item.status} ${item.name}`).join("; ");
  }

  return {
    ARENA,
    results,
    noteResult,
    pull,
    until,
    say,
    arm,
    chat,
    joinBot,
    rcon,
    tpWorld,
    tpBoss,
    heal,
    joinJob,
    bind,
    watchTitle,
    effects,
    watchEffects,
    serverDebuffs,
    summary,
    yawError,
    near,
    mark() {
      pull();
      return cursor;
    },
  };
}

export { near, yawError, plain, ARENA };
