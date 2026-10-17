// B-071 horn soundboard on the verify server. fugubot1 holds the horn,
// fugubot2 stands ~10 blocks away, fugubot3 ~40 (then ~25).
//
// The menu opens only from /soundboard while a goat horn is in the main hand
// (off hand is the fallback). Sneak-use does not open it. Left-click assigns.
// Right-click previews to the clicker only, at preview-volume 1, with no chat.
//
// An assigned horn's instrument becomes fugu:silent_horn. The sound key and the
// original instrument stay in the horn PDC, and the lore line is "♪ {name}".
// Air use is cancelled: listeners inside 32 blocks get one positioned
// sound_effect (category RECORDS). At listener volume 100 the packet volume is
// ~2 at every distance inside that range; the client fades it. Volume 0 sends
// nothing. The same player is ignored for 500ms after an accepted toot.
// An unassigned horn is left to vanilla (entity_sound_effect and a cooldown).
// A chest click is not cancelled.
//
// Player chat commands stay 11s apart. Items, the platform, the chest, and
// per-player volume are reset on the way out. This file does not stage the jar
// or swap config. Sound identity is learned with /playsound because 26.1 may
// send a registry id instead of a name; the raw fields are written to notes.
// playsound carries soundName. The horn packet's soundId is the 26.1 sounds.json index.

import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const SOUND_INDEX = new Map();
try {
  const table = require("minecraft-data/minecraft-data/data/pc/26.1/sounds.json");
  for (let index = 0; index < table.length; index += 1) {
    const name = table[index] && table[index].name;
    if (name) SOUND_INDEX.set(name, index);
  }
} catch {
  // named playsound packets still match without the registry table
}

// window_items for the horn menu often throws inside Slot (custom instrument)
// and protodef drops the packet without an error event. The header is still
// intact, so keep windowId/stateId and click by the config slot index.
const menuHeaders = [];
function readVarIntAt(buf, offset) {
  let value = 0;
  let shift = 0;
  let cursor = offset;
  while (cursor < buf.length && shift <= 28) {
    const byte = buf[cursor];
    value |= (byte & 0x7f) << shift;
    cursor += 1;
    if ((byte & 0x80) === 0) return { value, next: cursor };
    shift += 7;
  }
  return null;
}
try {
  const { FullPacketParser } = require("protodef/src/serializer.js");
  const originalTransform = FullPacketParser.prototype._transform;
  FullPacketParser.prototype._transform = function (chunk, enc, cb) {
    try {
      this.parsePacketBuffer(chunk);
    } catch (err) {
      if (err && err.partialReadError) {
        const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
        const id = readVarIntAt(buf, 0);
        const windowId = id && id.value === 0x12 ? readVarIntAt(buf, id.next) : null;
        const stateId = windowId ? readVarIntAt(buf, windowId.next) : null;
        if (stateId) menuHeaders.push({ windowId: windowId.value, stateId: stateId.value });
      }
    }
    return originalTransform.call(this, chunk, enc, cb);
  };
} catch {
  // clicks fall back to mineflayer when the menu slots do parse
}

export const budgetMs = 8 * 60 * 1000;

const USER = "fugubot1";
const NEAR = "fugubot2";
const FAR = "fugubot3";
const BOTS = [USER, NEAR, FAR];

const COMMAND_GAP_MS = 11_000;
const NEAR_BLOCKS = 10;
const FAR_BLOCKS = 40;
const MID_BLOCKS = 25;
const CAT_SLOT = 11;
const PIG_SLOT = 13;
const CAT_SOUND = "entity.cat.ambient";
const PIG_SOUND = "entity.pig.ambient";
const COOLDOWN_GAP_MS = 700;
const REPEAT_GAP_MS = 180;
const REPEAT_SAFE_MS = 700;

const ASSIGNED = "角笛に ネコ を割り当てました";
const VOLUME_MUTED = "みんなの音を 0 にしました。ほかの人の角笛は聞こえません";
const VOLUME_50 = "みんなの音を 50 にしました";
const VOLUME_100 = "みんなの音を 100 にしました";
const HELP_LINES = [
  { text: "サウンドボード", color: "yellow" },
  { text: "/soundboard  ヤギの角笛を手に持って使うと、音を選んで割り当てられます", color: "white" },
  { text: "/soundboard volume  自分の音とみんなの音を表示します", color: "white" },
  {
    text: "/soundboard volume self <0〜100>  自分の音を変えます（0 で自分の角笛は聞こえない）",
    color: "white",
  },
  {
    text: "/soundboard volume others <0〜100>  みんなの音を変えます（0 でほかの人の角笛は聞こえない）",
    color: "white",
  },
  { text: "/soundboard volume <0〜100>  みんなの音を変えます（0 で聞こえない）", color: "white" },
];

const HORN_SPECS = [
  'minecraft:goat_horn[minecraft:instrument="minecraft:ponder_goat_horn"]',
  "minecraft:goat_horn[instrument=minecraft:ponder_goat_horn]",
  "minecraft:goat_horn",
];

const SPOTS = [
  [25000, 250, 26000],
  [25000, 230, 25000],
  [-16000, 250, -16000],
  [12000, 250, -20000],
];

const SILENT_MISSING = "Silent instrument fugu:silent_horn is missing";
const SILENT_UNDERFLOW = "Silent instrument constants no longer underflow";

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function clip(text, max = 240) {
  const flat = String(text ?? "").replace(/\s+/g, " ").trim();
  if (flat.length <= max) return flat;
  return `${flat.slice(0, max)}…`;
}

function unescapeText(text) {
  return String(text ?? "").replace(/\\u([0-9a-fA-F]{4})/g, (_, hex) =>
    String.fromCharCode(Number.parseInt(hex, 16))
  );
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  if (typeof value.toString === "function") {
    const plain = value.toString();
    if (plain && plain !== "[object Object]") return plain;
  }
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function itemBlob(item) {
  if (!item) return "";
  return unescapeText(
    strip(`${item.name || ""} ${textOf(item.displayName)} ${textOf(item.customName)} ${textOf(item.nbt)}`)
  );
}

function packetJson(packet) {
  try {
    return JSON.stringify(packet, (_, value) => (typeof value === "bigint" ? value.toString() : value));
  } catch (err) {
    return `unprintable:${err.message}`;
  }
}

function snapshot(packet) {
  try {
    return JSON.parse(packetJson(packet));
  } catch {
    return { unparsed: packetJson(packet) };
  }
}

function asInt(value) {
  if (typeof value === "number" && Number.isInteger(value)) return value;
  if (typeof value === "bigint") return Number(value);
  if (typeof value === "string" && /^-?\d+$/.test(value)) return Number(value);
  return null;
}

function dropKey(key, value) {
  if (/^(x|y|z|volume|pitch|seed)$/i.test(key)) return true;
  if (/^(soundcategory|category)$/i.test(key)) return true;
  if (/^source$/i.test(key) && (typeof value === "number" || typeof value === "bigint")) return true;
  return false;
}

function stable(value, key) {
  if (typeof value === "bigint") return value.toString();
  if (Array.isArray(value)) return value.map((item) => stable(item, key));
  if (value && typeof value === "object") {
    const out = {};
    for (const child of Object.keys(value).sort()) {
      if (dropKey(child, value[child])) continue;
      out[child] = stable(value[child], child);
    }
    return out;
  }
  return value;
}

function soundKey(packet) {
  try {
    const body = JSON.stringify(stable(packet, ""));
    if (!body || body === "{}" || body === "null") return "";
    return body;
  } catch {
    return "";
  }
}

function soundIds(packet) {
  const ids = new Set();
  function walk(value, key) {
    if (value == null || dropKey(key, value)) return;
    const interesting = key !== "" && /sound|id|name|event|type/i.test(key);
    const as = asInt(value);
    if (interesting && as != null && as > 0 && as < 100_000) ids.add(as);
    if (value && typeof value === "object") {
      for (const [child, inner] of Object.entries(value)) walk(inner, child);
    }
  }
  walk(packet, "");
  return ids;
}

function sameIdSet(packet, learned) {
  if (!learned.ids || learned.ids.size === 0) return false;
  const ids = soundIds(packet);
  for (const id of learned.ids) {
    if (ids.has(id)) return true;
  }
  return false;
}

function registrySoundIndex(needle) {
  const bare = String(needle || "").replace(/^minecraft:/, "");
  const index = SOUND_INDEX.get(bare);
  return Number.isInteger(index) ? index : -1;
}

function matches(packet, learned) {
  if (!packet || !learned) return false;
  const raw = packetJson(packet).toLowerCase();
  if (learned.needle && raw.includes(String(learned.needle).toLowerCase())) return true;
  const key = soundKey(packet);
  if (learned.key && key && key === learned.key) return true;
  return sameIdSet(packet, learned);
}

function numberField(packet, field) {
  if (!packet || typeof packet !== "object") return null;
  if (typeof packet[field] === "number") return packet[field];
  let found = null;
  function walk(value, key) {
    if (key === field) {
      if (typeof value === "number") found = value;
      else if (typeof value === "string" && /^-?\d+(?:\.\d+)?$/.test(value)) found = Number(value);
      return;
    }
    if (value && typeof value === "object") {
      for (const [child, inner] of Object.entries(value)) walk(inner, child);
    }
  }
  walk(packet, "");
  return found;
}

function volumeOf(packet) {
  return numberField(packet, "volume");
}

function pitchOf(packet) {
  return numberField(packet, "pitch");
}

function isCategoryField(value) {
  if (typeof value === "number") return value >= 0 && value <= 15;
  if (typeof value === "string") {
    return /^(master|music|records?|weather|blocks?|hostile|neutral|players?|ambient|voice|\d+)$/i.test(value);
  }
  return false;
}

function categoryValue(packet) {
  if (!packet || typeof packet !== "object") return null;
  for (const key of ["soundCategory", "category", "source"]) {
    if (isCategoryField(packet[key])) return { key, value: packet[key] };
  }
  return null;
}

function isRecords(value) {
  if (typeof value === "number") return value === 2;
  if (typeof value === "string") return /^records?$/i.test(value);
  return false;
}

function entityIdOf(packet) {
  if (!packet || typeof packet !== "object") return null;
  for (const key of ["entityId", "entity_id", "entityID"]) {
    const id = asInt(packet[key]);
    if (id != null) return id;
  }
  return null;
}

function packetKeys(packet) {
  if (!packet || typeof packet !== "object") return "";
  return Object.keys(packet).join(",");
}

function cooldownTicks(packet) {
  if (!packet || typeof packet !== "object") return null;
  for (const key of ["cooldown", "ticks", "duration", "cooldownTicks", "cooldown_ticks"]) {
    if (typeof packet[key] === "number") return packet[key];
  }
  let found = null;
  function walk(value, key) {
    if (typeof value === "number" && /tick|cool|duration/i.test(key)) found = value;
    else if (value && typeof value === "object") {
      for (const [child, inner] of Object.entries(value)) walk(inner, child);
    }
  }
  walk(packet, "");
  return found;
}

function describe(row) {
  if (!row) return "(none)";
  const vol = volumeOf(row.packet);
  const pitch = pitchOf(row.packet);
  const cat = categoryValue(row.packet);
  const eid = entityIdOf(row.packet);
  return [
    row.via,
    `vol=${vol == null ? "?" : vol}`,
    `pitch=${pitch == null ? "?" : pitch}`,
    `cat=${cat ? cat.value : "?"}`,
    `entity=${eid == null ? "?" : eid}`,
    `keys=${packetKeys(row.packet)}`,
    clip(packetJson(row.packet), 220),
  ].join(" ");
}

function fmt(n) {
  return typeof n === "number" && Number.isFinite(n) ? n.toFixed(2) : String(n);
}

function fmtPos(pos) {
  if (!pos) return "unknown";
  return `${pos.x.toFixed(1)} ${pos.y.toFixed(1)} ${pos.z.toFixed(1)}`;
}

function distance(a, b) {
  const dx = a.x - b.x;
  const dy = a.y - b.y;
  const dz = a.z - b.z;
  return Math.hypot(dx, dy, dz);
}

function hasLore(text) {
  const folded = unescapeText(text);
  return folded.includes("♪") && folded.includes("ネコ");
}

function replaceFailed(reply) {
  return /error|unknown|expected|incorrect|invalid|couldn't|could not|not a valid/i.test(reply);
}

function passed(reply) {
  const raw = String(reply ?? "");
  return /passed|成功/i.test(raw) && !/failed|失敗/i.test(raw);
}

function chunkOf(block) {
  return Math.floor(block / 16);
}

function windowTitle(window) {
  if (!window) return "";
  return strip(textOf(window.title));
}

function colorOf(json) {
  if (!json || typeof json !== "object") return null;
  if (typeof json.color === "string") return json.color.toLowerCase();
  if (Array.isArray(json.extra)) {
    for (const part of json.extra) {
      const found = colorOf(part);
      if (found) return found;
    }
  }
  return null;
}

function hits(rows, learned) {
  return (rows || []).filter((row) => matches(row.packet, learned));
}

export async function run(ctx) {
  const bots = {};
  const bags = {};
  const lastCmd = new Map();
  let platform = null;
  let load = null;
  let chest = null;
  let catSound = null;
  let pigSound = null;
  let fullVolume = null;
  let lastTootAt = 0;
  let testError = null;

  ctx.note(
    "menu opens from /soundboard with a goat horn in the main hand (off hand is the fallback). Sneak-use is not an open path."
  );
  ctx.note(
    "not covered: missing-horn reply, invalid volume text, bare /soundboard volume, console players-only reply, the exact 32-block edge, and whether a rejected repeat extends the window."
  );

  function overworld(command) {
    return `execute in minecraft:overworld run ${command}`;
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function pauseUntil(name) {
    const at = (lastCmd.get(name) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(name, Date.now());
  }

  async function playerCommand(bot, text, pred, timeout = 15_000) {
    await pauseUntil(bot.username);
    const seen = [];
    const onMsg = (message) => seen.push(strip(message));
    bot.on("messagestr", onMsg);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    bot.chat(text);
    try {
      return heard ? strip(await heard) : "";
    } catch (err) {
      throw new Error(`${text}: ${err.message}; saw=${seen.join(" | ") || "(none)"}`);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  function watchChat(bot) {
    const rows = [];
    function onMessage(msg, position) {
      if (position === "game_info" || position === 2) return;
      const json = msg && msg.json != null ? msg.json : msg;
      rows.push({
        text: strip(textOf(msg)),
        color: colorOf(json),
        json: clip(typeof json === "string" ? json : textOf(json), 280),
      });
    }
    bot.on("message", onMessage);
    return {
      rows,
      stop() {
        bot.removeListener("message", onMessage);
      },
    };
  }

  function hook(bot) {
    const bag = { effects: [], entities: [], cooldowns: [] };
    const push = (list, via, packet) => {
      list.push({ at: Date.now(), via, packet: snapshot(packet) });
    };
    const onEffect = (packet) => push(bag.effects, "sound_effect", packet);
    const onNamed = (packet) => push(bag.effects, "named_sound_effect", packet);
    const onEntity = (packet) => push(bag.entities, "entity_sound_effect", packet);
    const onCool = (via) => (packet) => push(bag.cooldowns, via, packet);
    const onSetCooldown = onCool("set_cooldown");
    const onCooldown = onCool("cooldown");
    bot._client.on("sound_effect", onEffect);
    bot._client.on("named_sound_effect", onNamed);
    bot._client.on("entity_sound_effect", onEntity);
    bot._client.on("set_cooldown", onSetCooldown);
    bot._client.on("cooldown", onCooldown);
    bag.stop = () => {
      bot._client.removeListener("sound_effect", onEffect);
      bot._client.removeListener("named_sound_effect", onNamed);
      bot._client.removeListener("entity_sound_effect", onEntity);
      bot._client.removeListener("set_cooldown", onSetCooldown);
      bot._client.removeListener("cooldown", onCooldown);
    };
    return bag;
  }

  function mark(bag) {
    return {
      effects: bag.effects.length,
      entities: bag.entities.length,
      cooldowns: bag.cooldowns.length,
    };
  }

  function since(bag, from) {
    return {
      effects: bag.effects.slice(from.effects),
      entities: bag.entities.slice(from.entities),
      cooldowns: bag.cooldowns.slice(from.cooldowns),
    };
  }

  function arm() {
    return {
      [USER]: mark(bags[USER]),
      [NEAR]: mark(bags[NEAR]),
      [FAR]: mark(bags[FAR]),
    };
  }

  function take(marks) {
    return {
      [USER]: since(bags[USER], marks[USER]),
      [NEAR]: since(bags[NEAR], marks[NEAR]),
      [FAR]: since(bags[FAR], marks[FAR]),
    };
  }

  function userId() {
    const id = bots[USER] && bots[USER].entity && bots[USER].entity.id;
    return Number.isInteger(id) ? id : null;
  }

  function posOf(bot) {
    const pos = bot && bot.entity && bot.entity.position;
    if (!pos) return null;
    return { x: pos.x, y: pos.y, z: pos.z };
  }

  async function isAir(x, y, z) {
    const reply = await rcon(`execute if block ${x} ${y} ${z} minecraft:air`);
    return passed(reply);
  }

  async function waitBlock(x, y, z) {
    const started = Date.now();
    let last = "";
    while (Date.now() - started < 20_000) {
      last = await rcon(`execute if block ${x} ${y} ${z} minecraft:air`);
      if (!/not loaded/i.test(last)) return last;
      await ctx.sleep(400);
    }
    return last;
  }

  async function columnClear(x, y, z) {
    const x1 = x - 1;
    const x2 = x + 42;
    const z1 = z;
    // This Paper's forceload takes block coordinates. Chunk indexes land ~16x too close to the origin.
    const forced = await rcon(overworld(`forceload add ${x1} ${z1} ${x2} ${z1}`));
    const loaded = await waitBlock(x, y, z);
    const farLoaded = await waitBlock(x + FAR_BLOCKS, y, z);
    if (/not loaded/i.test(loaded) || /not loaded/i.test(farLoaded)) {
      ctx.note(`prep ${x} ${y} ${z}: ${clip(forced, 40)} still unloaded feet=${clip(loaded, 40)} far=${clip(farLoaded, 40)}`);
      await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z1}`));
      return { ok: false, at: `${x} ${y} ${z}` };
    }
    const floor = await rcon(
      overworld(`fill ${x - 1} ${y - 1} ${z} ${x + 42} ${y - 1} ${z} minecraft:stone`)
    );
    const carved = await rcon(overworld(`fill ${x - 1} ${y} ${z} ${x + 42} ${y + 6} ${z} minecraft:air`));
    const feet = await rcon(`execute if block ${x} ${y} ${z} minecraft:air`);
    const head = await rcon(`execute if block ${x} ${y + 1} ${z} minecraft:air`);
    const far = await rcon(`execute if block ${x + FAR_BLOCKS} ${y} ${z} minecraft:air`);
    ctx.note(
      `prep ${x} ${y} ${z}: ${clip(forced, 40)} loaded=${clip(loaded, 30)} floor=${clip(floor, 40)} carve=${clip(carved, 40)} feet=${clip(feet, 30)} far=${clip(far, 30)}`
    );
    const ok =
      passed(feet) &&
      passed(head) &&
      passed(far) &&
      !replaceFailed(floor) &&
      !replaceFailed(carved);
    if (!ok) {
      await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z1}`));
      return { ok: false, at: `${x} ${y} ${z}` };
    }
    return { ok: true, at: "" };
  }

  async function tp(bot, x, y, z) {
    const reply = await rcon(overworld(`tp ${bot.username} ${x} ${y} ${z}`));
    ctx.note(`tp ${bot.username} -> ${x} ${y} ${z}: ${clip(reply, 140)}`);
    if (/error|unknown|not found|no entity|world border|out of/i.test(reply)) {
      throw new Error(`tp ${bot.username} failed: ${clip(reply, 180)}`);
    }
    const start = Date.now();
    while (Date.now() - start < 8_000) {
      const pos = posOf(bot);
      if (pos && Math.abs(pos.x - x) < 1.5 && Math.abs(pos.y - y) < 2 && Math.abs(pos.z - z) < 1.5) {
        bot.physicsEnabled = false;
        return pos;
      }
      await ctx.sleep(100);
    }
    throw new Error(`${bot.username} stayed at ${fmtPos(posOf(bot))} after tp to ${x} ${y} ${z}`);
  }

  async function closeGui(bot) {
    if (!bot) return;
    const window = bot.currentWindow;
    if (!window) return;
    try {
      bot.closeWindow(window);
    } catch {
      // already closed
    }
    const start = Date.now();
    while (bot.currentWindow && Date.now() - start < 2_000) await ctx.sleep(50);
  }

  function waitWindow(bot, ms = 10_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("window timeout"));
      }, ms);
      function onOpen(window) {
        clearTimeout(timer);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function openBoard(bot) {
    // window_items for the 24-horn menu sometimes fails to parse (custom instrument
    // component), which drops that packet and never emits windowOpen. A later open
    // on the same connection can still parse, so retry across the chat gap.
    let lastPackets = "(none)";
    let lastChat = "(none)";
    for (let attempt = 1; attempt <= 4; attempt += 1) {
      await closeGui(bot);
      await pauseUntil(bot.username);
      const chat = [];
      const packets = [];
      const onMsg = (message) => chat.push(strip(message));
      const onPacket = (_data, meta) => {
        const packetName = meta && meta.name;
        if (!packetName || packets.length >= 50) return;
        if (/window|slot|container|screen|inventory|bundle/i.test(packetName)) packets.push(packetName);
      };
      const onErr = (err) => {
        const hex = err.buffer ? Buffer.from(err.buffer).subarray(0, 48).toString("hex") : "";
        ctx.note(`open parse: ${clip(err.message, 220)} hex=${hex}`);
      };
      bot.on("messagestr", onMsg);
      bot._client.on("packet", onPacket);
      bot._client.on("error", onErr);
      const pending = waitWindow(bot, 3_000);
      bot.chat("/soundboard");
      try {
        return await pending;
      } catch (err) {
        lastPackets = packets.join(",") || "(none)";
        lastChat = chat.join(" | ") || "(none)";
        const current = bot.currentWindow;
        const title = windowTitle(current);
        const horns =
          current && current.slots
            ? current.slots.filter((slot) => slot && slot.name === "goat_horn").length
            : 0;
        ctx.note(
          `open attempt ${attempt}: ${err.message}; packets=${lastPackets}; chat=${lastChat}; title=${title || "(none)"} horns=${horns}`
        );
        if (title.includes("角笛サウンドボード")) {
          ctx.note(
            `open attempt ${attempt} title ok horns=${horns} headers=${menuHeaders
              .map((row) => `${row.windowId}:${row.stateId}`)
              .join(",") || "(none)"}`
          );
          return current;
        }
      } finally {
        bot.removeListener("messagestr", onMsg);
        bot._client.removeListener("packet", onPacket);
        bot._client.removeListener("error", onErr);
      }
    }
    throw new Error(
      `soundboard window did not open after 4 tries; packets=${lastPackets}; chat=${lastChat}`
    );
  }

  async function pollUntil(read, pred, ms) {
    const start = Date.now();
    let last = "";
    while (Date.now() - start < ms) {
      last = await read();
      if (pred(last)) return last;
      await ctx.sleep(200);
    }
    return last;
  }

  async function selectedItem() {
    return rcon(`data get entity ${USER} SelectedItem`);
  }

  // A whole-item data get collapses once the horn has lore, so the sound key
  // has to be read from the PDC leaf. Missing paths come back as "no elements".
  function dataValue(reply) {
    const raw = String(reply ?? "");
    if (/Found no elements|No element|Found more than one/i.test(raw)) return "";
    return raw;
  }

  async function hornLeaf(path) {
    return dataValue(await rcon(`data get entity ${USER} SelectedItem.${path}`));
  }

  async function hornFacts() {
    const sound = await hornLeaf(
      'components."minecraft:custom_data".PublicBukkitValues."fugusoundboard:sound"'
    );
    const original = await hornLeaf(
      'components."minecraft:custom_data".PublicBukkitValues."fugusoundboard:original_instrument"'
    );
    const instrument = await hornLeaf('components."minecraft:instrument"');
    const lore = await hornLeaf('components."minecraft:lore"');
    return `sound=${sound}\noriginal=${original}\ninstrument=${instrument}\nlore=${lore}`;
  }

  function clickMenu(bot, slot, mouseButton) {
    const window = bot.currentWindow;
    if (!window) throw new Error("soundboard is not open");
    const item = window.slots && window.slots[slot];
    if (item && item.name === "goat_horn") return bot.clickWindow(slot, mouseButton, 0);
    const header = [...menuHeaders].reverse().find((row) => row.windowId === window.id);
    if (!header) throw new Error(`menu window ${window.id} has no captured stateId`);
    ctx.note(`raw menu click slot ${slot} button ${mouseButton} stateId ${header.stateId}`);
    bot._client.write("window_click", {
      windowId: window.id,
      stateId: header.stateId,
      slot,
      mouseButton,
      mode: 0,
      changedSlots: [],
      cursorItem: { itemId: 0, itemCount: 0, components: [], removeComponents: [] },
    });
  }
  let useSequence = 1;
  function useMainHand(bot) {
    useSequence += 1;
    const yaw = bot.entity && Number.isFinite(bot.entity.yaw) ? bot.entity.yaw : 0;
    bot._client.write("use_item", {
      hand: "main_hand",
      sequence: useSequence,
      rotation: {
        x: ((Math.PI - yaw) * 180) / Math.PI,
        // Negative notchian pitch looks up, so the use is RIGHT_CLICK_AIR and not the stone floor.
        y: -80,
      },
    });
  }

  async function giveMainHorn() {
    bots[USER].setQuickBarSlot(0);
    await ctx.sleep(300);
    let last = "";
    for (const spec of HORN_SPECS) {
      last = await rcon(`item replace entity ${USER} hotbar.0 with ${spec} 1`);
      ctx.note(`hotbar.0 ${spec}: ${clip(last, 160)}`);
      if (replaceFailed(last)) continue;
      bots[USER].setQuickBarSlot(0);
      const data = await pollUntil(selectedItem, (text) => /goat_horn/i.test(text), 3_000);
      if (/goat_horn/i.test(data)) return { spec, data };
    }
    throw new Error(`could not put a goat horn in ${USER}'s hand (${clip(last, 180)})`);
  }

  async function lookSky(bot) {
    const yaw = bot.entity && Number.isFinite(bot.entity.yaw) ? bot.entity.yaw : 0;
    await bot.look(yaw, -1.2, true);
  }

  async function waitRepeatGap() {
    const wait = lastTootAt + REPEAT_SAFE_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
  }

  function releaseHorn(bot) {
    try {
      bot.deactivateItem();
    } catch {
      // the server already clears the active item when it cancels the horn
    }
  }

  async function pressOnce(bot) {
    await lookSky(bot);
    lastTootAt = Date.now();
    useMainHand(bot);
    await ctx.sleep(40);
    releaseHorn(bot);
  }

  async function waitUntil(marks, pred, ms) {
    const start = Date.now();
    while (Date.now() - start < ms) {
      if (pred(take(marks))) {
        await ctx.sleep(150);
        return take(marks);
      }
      await ctx.sleep(20);
    }
    return take(marks);
  }

  function oneSound(rows, learned, who) {
    const found = hits(rows, learned);
    if (found.length !== 1) {
      const dumped = (rows || []).slice(0, 4).map(describe).join(" || ");
      throw new Error(
        `${who} expected 1 ${learned.needle} sound_effect, got ${found.length}; ${dumped || "no packets"}`
      );
    }
    if (found[0].via !== "sound_effect") {
      throw new Error(`${who} ${learned.needle} arrived as ${found[0].via}, not sound_effect; ${describe(found[0])}`);
    }
    return found[0];
  }

  function noSound(rows, learned, who) {
    const found = hits(rows, learned);
    if (found.length !== 0) {
      throw new Error(
        `${who} expected no ${learned.needle}, got ${found.length}; ${found.slice(0, 2).map(describe).join(" || ")}`
      );
    }
  }

  function assertRecords(row, who) {
    const cat = categoryValue(row.packet);
    if (!cat) return "category=absent";
    if (!isRecords(cat.value)) {
      throw new Error(`${who} sound category ${cat.key}=${cat.value}, want RECORDS (2); ${describe(row)}`);
    }
    return `category=${cat.value}`;
  }

  function assertFullVolume(value, who) {
    if (!(typeof value === "number" && value > 1 && value <= 2.25)) {
      throw new Error(`${who} packet volume ${value} is not the flat ~2.0 used at listener volume 100 (need > 1 and <= 2.25)`);
    }
  }

  function assertPitch(row, who) {
    const pitch = pitchOf(row.packet);
    if (typeof pitch === "number" && Math.abs(pitch - 1) > 0.15) {
      throw new Error(`${who} pitch ${pitch}, want 1; ${describe(row)}`);
    }
  }

  function assertNoUserEntity(got) {
    const id = userId();
    for (const name of BOTS) {
      const hitsFromUser = [];
      const other = [];
      for (const row of got[name].entities) {
        const eid = entityIdOf(row.packet);
        const raw = packetJson(row.packet);
        if (id != null && eid === id) hitsFromUser.push(row);
        else if (eid == null && /goat|horn|silent_horn|cat\.ambient|button\.click/i.test(raw)) hitsFromUser.push(row);
        else other.push(row);
      }
      if (other.length) {
        ctx.note(`${name} other entity_sound_effect: ${other.slice(0, 2).map(describe).join(" || ")}`);
      }
      if (hitsFromUser.length) {
        throw new Error(`${name} got entity_sound_effect from ${USER}: ${describe(hitsFromUser[0])}`);
      }
    }
  }

  function assertNoCooldown(rows, who) {
    const positive = (rows || []).filter((row) => {
      const ticks = cooldownTicks(row.packet);
      return typeof ticks === "number" && ticks > 0;
    });
    if (positive.length) {
      throw new Error(`${who} assigned horn started a cooldown: ${positive.map(describe).join(" || ")}`);
    }
  }

  async function learn(bot, needle) {
    const attempts = [
      `execute in minecraft:overworld at ${bot.username} run playsound minecraft:${needle} master ${bot.username} ~ ~ ~ 0.25 1`,
      `execute in minecraft:overworld at ${bot.username} run playsound ${needle} master ${bot.username} ~ ~ ~ 0.25 1`,
    ];
    let lastReply = "";
    for (const commandText of attempts) {
      const from = mark(bags[bot.username]);
      lastReply = await rcon(commandText);
      ctx.note(`playsound ${needle}: ${clip(lastReply, 180)}`);
      if (replaceFailed(lastReply)) continue;
      const rows = await waitRows(bags[bot.username], from, 2_000, (row) =>
        packetJson(row.packet).toLowerCase().includes(needle.toLowerCase())
      );
      const named = rows.filter((row) => packetJson(row.packet).toLowerCase().includes(needle.toLowerCase()));
      const pool = named.length ? named : rows.length === 1 ? rows : [];
      if (!pool.length) {
        ctx.note(
          `playsound ${needle} unmatched packets=${rows.length} ${rows.slice(0, 3).map(describe).join(" || ")}`
        );
        continue;
      }
      const chosen = pool[0];
      const ids = soundIds(chosen.packet);
      // playsound arrives as soundName; the horn packet uses the registry index as soundId.
      const index = registrySoundIndex(needle);
      if (index >= 0) ids.add(index);
      const learned = {
        needle,
        key: soundKey(chosen.packet),
        ids,
        via: chosen.via,
        sample: clip(packetJson(chosen.packet), 360),
      };
      ctx.note(
        `learned ${needle} via=${learned.via} keys=${packetKeys(chosen.packet)} ids=${[...learned.ids].join(",")} ${learned.sample}`
      );
      return learned;
    }
    throw new Error(`could not learn ${needle} from playsound (${clip(lastReply, 180)})`);
  }

  async function waitRows(bag, from, ms, pred) {
    const start = Date.now();
    while (Date.now() - start < ms) {
      const rows = since(bag, from).effects;
      if (rows.some(pred)) {
        await ctx.sleep(80);
        return since(bag, from).effects;
      }
      await ctx.sleep(20);
    }
    return since(bag, from).effects;
  }

  async function cleanup() {
    const problems = [];
    for (const bag of Object.values(bags)) {
      try {
        bag.stop();
      } catch {
        // listener already gone
      }
    }
    for (const name of BOTS) {
      const bot = bots[name];
      if (!bot) continue;
      try {
        await closeGui(bot);
      } catch (err) {
        ctx.note(`close ${name}: ${err.message}`);
      }
    }
    await Promise.all(
      BOTS.map(async (name) => {
        const bot = bots[name];
        if (!bot || !bot.entity) return;
        try {
          const line = await playerCommand(
            bot,
            "/soundboard volume 100",
            (text) => text.includes(VOLUME_100) || text.includes("音量は 0〜100"),
            15_000
          );
          if (!line.includes(VOLUME_100)) problems.push(`${name} volume reset: ${line}`);
        } catch (err) {
          problems.push(`${name} volume reset: ${err.message}`);
        }
      })
    );
    for (const name of BOTS) {
      try {
        await rcon(`clear ${name}`);
      } catch (err) {
        problems.push(`clear ${name}: ${err.message}`);
      }
      try {
        await rcon(`effect clear ${name}`);
      } catch (err) {
        problems.push(`effect clear ${name}: ${err.message}`);
      }
    }
    if (chest) {
      try {
        const reply = await rcon(overworld(`setblock ${chest.x} ${chest.y} ${chest.z} minecraft:air`));
        ctx.note(`chest clear: ${clip(reply, 140)}`);
        chest = null;
      } catch (err) {
        problems.push(`chest clear: ${err.message}`);
      }
    }
    if (platform) {
      try {
        const reply = await rcon(
          overworld(
            `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
          )
        );
        ctx.note(`platform clear: ${clip(reply, 140)}`);
        if (/error|unknown|cannot/i.test(reply)) problems.push(`platform clear: ${clip(reply, 180)}`);
        platform = null;
      } catch (err) {
        problems.push(`platform clear: ${err.message}`);
      }
    }
    if (load) {
      try {
        const reply = await rcon(overworld(`forceload remove ${load.x1} ${load.z1} ${load.x2} ${load.z2}`));
        ctx.note(`forceload remove: ${clip(reply, 140)}`);
        load = null;
      } catch (err) {
        problems.push(`forceload remove: ${err.message}`);
      }
    }
    if (problems.length) throw new Error(problems.join("; "));
  }

  try {
    await ctx.step(
      "plugin enabled",
      async () => {
        const line = await ctx.log.waitFor(/FuguSoundboard enabled \(\d+ sounds\)/, 20_000);
        const count = Number(line.match(/(\d+)/)[1]);
        const fresh = ctx.log.textSince(0);
        const severe = fresh
          .split(/\r?\n/)
          .filter((row) => row.includes(SILENT_MISSING) || row.includes(SILENT_UNDERFLOW));
        const skipped = fresh.split(/\r?\n/).filter((row) => row.includes("Skipping unknown sound key"));
        if (count !== 24) throw new Error(`enabled with ${count} sounds, want 24 (${line})`);
        if (severe.length) throw new Error(severe.slice(0, 2).join(" | "));
        if (skipped.length) throw new Error(skipped.slice(0, 4).join(" | "));
        const plugins = await rcon("plugins");
        if (!plugins.includes("FuguSoundboard")) {
          throw new Error(`plugins list has no FuguSoundboard: ${clip(plugins, 240)}`);
        }
        const version = await rcon("version FuguSoundboard");
        if (!/FuguSoundboard/i.test(version) || /unknown command|not found|no such/i.test(version)) {
          throw new Error(`version FuguSoundboard: ${clip(version, 200)}`);
        }
        return `enabled 24 sounds; no silent-instrument severe; ${clip(version, 80)}`;
      },
      30_000
    );

    await ctx.step(
      "place three bots",
      async () => {
        for (const name of BOTS) {
          bots[name] = await ctx.bots.join(name, 90_000);
          bots[name].physicsEnabled = false;
          bots[name]._client.on("error", (err) => {
            const hex = err.buffer ? Buffer.from(err.buffer).subarray(0, 40).toString("hex") : "";
            ctx.note(`parse ${name}: ${clip(err.message, 240)} hex=${hex}`);
          });
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect clear ${name}`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          await rcon(`clear ${name}`);
          bags[name] = hook(bots[name]);
        }
        let found = null;
        for (const [x, y, z] of SPOTS) {
          const column = await columnClear(x, y, z);
          ctx.note(`spot ${x} ${y} ${z}: ${column.ok ? "clear" : `blocked at ${column.at}`}`);
          if (column.ok) {
            found = { x, y, z };
            break;
          }
        }
        if (!found) throw new Error("no clear spot for a 44-block soundboard platform");
        const base = found;
        platform = {
          x1: base.x - 1,
          y: base.y - 1,
          z1: base.z,
          x2: base.x + 42,
          z2: base.z,
          standX: base.x + 0.5,
          standY: base.y,
          standZ: base.z + 0.5,
        };
        const filled = await rcon(
          overworld(
            `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
          )
        );
        ctx.note(`fill: ${clip(filled, 160)}`);
        if (/error|unknown|cannot|out of/i.test(filled)) throw new Error(`fill failed: ${clip(filled, 180)}`);
        const forced = await rcon(
          overworld(`forceload add ${platform.x1} ${platform.z1} ${platform.x2} ${platform.z2}`)
        );
        ctx.note(`forceload blocks ${platform.x1} ${platform.z1} .. ${platform.x2} ${platform.z2}: ${clip(forced, 140)}`);
        if (!/error|unknown|out of|cannot/i.test(forced)) {
          load = { x1: platform.x1, z1: platform.z1, x2: platform.x2, z2: platform.z2 };
        }
        await tp(bots[USER], platform.standX, platform.standY, platform.standZ);
        await tp(bots[NEAR], platform.standX + NEAR_BLOCKS, platform.standY, platform.standZ);
        await tp(bots[FAR], platform.standX + FAR_BLOCKS, platform.standY, platform.standZ);
        const userPos = posOf(bots[USER]);
        const nearPos = posOf(bots[NEAR]);
        const farPos = posOf(bots[FAR]);
        const nearDist = distance(userPos, nearPos);
        const farDist = distance(userPos, farPos);
        if (nearDist < 8 || nearDist > 14) throw new Error(`${NEAR} distance ${fmt(nearDist)} is not ~10`);
        if (farDist < 36 || farDist > 45) throw new Error(`${FAR} distance ${fmt(farDist)} is not ~40`);
        return `${fmtPos(userPos)} near=${fmt(nearDist)} far=${fmt(farDist)} entity=${userId()}`;
      },
      180_000
    );

    await ctx.step(
      "learn cat and pig ids",
      async () => {
        await ctx.sleep(300);
        catSound = await learn(bots[NEAR], CAT_SOUND);
        pigSound = await learn(bots[NEAR], PIG_SOUND);
        if (catSound.key && catSound.key === pigSound.key) {
          throw new Error("cat and pig playsound packets collapsed to the same sound key");
        }
        return `cat via=${catSound.via} ids=${[...catSound.ids].join(",") || "name"}; pig via=${pigSound.via}`;
      },
      30_000
    );

    await ctx.step(
      "open soundboard",
      async () => {
        await rcon(`clear ${USER}`);
        const gave = await giveMainHorn();
        ctx.note(`horn before menu: ${clip(gave.data, 300)}`);
        if (/silent_horn|entity\.cat\.ambient/i.test(gave.data)) {
          throw new Error(`fresh horn already looks assigned: ${clip(gave.data, 240)}`);
        }
        const window = await openBoard(bots[USER]);
        const readyAt = Date.now();
        let current = window;
        while (Date.now() - readyAt < 2_000) {
          current = bots[USER].currentWindow || current;
          const horn = current && current.slots && current.slots[CAT_SLOT];
          if (horn && horn.name === "goat_horn" && windowTitle(current).includes("角笛サウンドボード")) break;
          await ctx.sleep(50);
        }
        current = bots[USER].currentWindow || current;
        const title = windowTitle(current);
        const start = Number.isFinite(current.inventoryStart)
          ? current.inventoryStart
          : current.slots.length > 27
            ? 27
            : current.slots.length;
        if (!title.includes("角笛サウンドボード")) throw new Error(`window title: ${title || "(empty)"}`);
        if (start !== 27) {
          throw new Error(`top inventory is ${start} slots (window slots=${current.slots.length}), want 27`);
        }
        let parsedHorns = 0;
        for (let i = 0; i < 24; i += 1) {
          const slot = current.slots[i];
          if (slot && slot.name === "goat_horn") parsedHorns += 1;
        }
        if (parsedHorns === 24) {
          for (let i = 24; i < 27; i += 1) {
            const slot = current.slots[i];
            if (!slot || slot.name !== "gray_stained_glass_pane") {
              throw new Error(`slot ${i} is ${slot ? slot.name : "empty"}, want gray_stained_glass_pane`);
            }
          }
          const catBlob = itemBlob(current.slots[CAT_SLOT]);
          const pigBlob = itemBlob(current.slots[PIG_SLOT]);
          ctx.note(`slot ${CAT_SLOT}: ${clip(catBlob, 180)}`);
          ctx.note(`slot ${PIG_SLOT}: ${clip(pigBlob, 180)}`);
          if (/ニワトリ|ブタ|村人|カエル/.test(catBlob) && !catBlob.includes("ネコ")) {
            throw new Error(`slot ${CAT_SLOT} is not the cat: ${clip(catBlob, 180)}`);
          }
          if (!catBlob.includes("ネコ")) {
            ctx.note(`slot ${CAT_SLOT} has no ネコ on the client item; the click still uses config index ${CAT_SLOT}`);
          }
        } else {
          ctx.note(
            `client parsed ${parsedHorns}/24 menu horns; custom instrument slots were dropped. Clicks use config indexes ${CAT_SLOT} and ${PIG_SLOT}`
          );
        }
        await ctx.shot(bots[USER], "サウンドボード");
        return parsedHorns === 24
          ? `title ok; 24 horns + 3 gray panes; cat slot ${CAT_SLOT}`
          : `title ok; client slots unparsed; cat slot ${CAT_SLOT}`;
      },
      90_000
    );

    await ctx.step(
      "preview pig",
      async () => {
        const window = bots[USER].currentWindow;
        if (!window) throw new Error("soundboard closed before the preview click");
        const marks = arm();
        const chat = [];
        const onMsg = (message) => chat.push(strip(message));
        bots[USER].on("messagestr", onMsg);
        let clickNote = "ok";
        try {
          await clickMenu(bots[USER], PIG_SLOT, 1);
        } catch (err) {
          clickNote = err.message;
        }
        const got = await waitUntil(marks, (sample) => hits(sample[USER].effects, pigSound).length >= 1, 2_000);
        await ctx.sleep(250);
        bots[USER].removeListener("messagestr", onMsg);
        ctx.note(`preview click: ${clickNote}`);
        const heard = chat.filter((line) => /割り当て|試し|音量|サウンドボード/.test(line));
        if (heard.length) throw new Error(`preview was not silent: ${heard.join(" | ")}`);
        const row = oneSound(got[USER].effects, pigSound, USER);
        noSound(got[NEAR].effects, pigSound, NEAR);
        noSound(got[FAR].effects, pigSound, FAR);
        const vol = volumeOf(row.packet);
        if (!(typeof vol === "number" && vol >= 0.75 && vol <= 1.25)) {
          throw new Error(`preview packet volume ${vol}, want ~1; ${describe(row)}`);
        }
        const category = assertRecords(row, "preview");
        assertPitch(row, "preview");
        assertNoUserEntity(got);
        const after = `${await selectedItem()}\n${await hornFacts()}`;
        if (/silent_horn|entity\.cat\.ambient|entity\.pig\.ambient/i.test(after)) {
          throw new Error(`preview click changed the horn: ${clip(after, 240)}`);
        }
        return `${category} vol=${fmt(vol)}; only ${USER}; horn unchanged`;
      },
      25_000
    );

    await ctx.step(
      "assign cat",
      async () => {
        const before = await hornLeaf('components."minecraft:instrument"');
        const window = bots[USER].currentWindow;
        if (!window) throw new Error("soundboard closed before the assign click");
        const chat = [];
        const onMsg = (message) => chat.push(strip(message));
        bots[USER].on("messagestr", onMsg);
        const pending = ctx.bots.waitMessage(bots[USER], (line) => strip(line).includes("割り当て"), 12_000);
        let clickNote = "ok";
        try {
          await clickMenu(bots[USER], CAT_SLOT, 0);
        } catch (err) {
          clickNote = err.message;
        }
        let line = "";
        try {
          line = strip(await pending);
        } catch (err) {
          throw new Error(`assign click ${clickNote}; ${err.message}; chat=${chat.join(" | ") || "(none)"}`);
        } finally {
          bots[USER].removeListener("messagestr", onMsg);
        }
        ctx.note(`assign click: ${clickNote}`);
        if (line !== ASSIGNED && !line.includes(ASSIGNED)) throw new Error(`assign reply: ${line}`);
        const after = await pollUntil(
          hornFacts,
          (text) => /entity\.cat\.ambient/i.test(text) && /silent_horn/i.test(text),
          4_000
        );
        ctx.note(`horn after assign: ${clip(after, 400)}`);
        if (!/entity\.cat\.ambient/i.test(after)) {
          throw new Error(`PDC is missing ${CAT_SOUND}: ${clip(after, 300)}`);
        }
        if (!/fugu:silent_horn|silent_horn/i.test(after)) {
          throw new Error(`instrument is not fugu:silent_horn: ${clip(after, 300)}`);
        }
        if (!hasLore(after)) throw new Error(`lore is missing ♪ ネコ: ${clip(after, 300)}`);
        if (/ponder_goat_horn/i.test(before)) {
          if (!/original_instrument/i.test(after) || !/ponder_goat_horn/i.test(after)) {
            throw new Error(`original ponder instrument was not kept: ${clip(after, 300)}`);
          }
        } else if (/_goat_horn/i.test(before)) {
          if (!/original_instrument/i.test(after)) {
            throw new Error(`original instrument key missing: ${clip(after, 300)}`);
          }
        } else {
          ctx.note("horn had no instrument component before assign; original_instrument was not required");
        }
        const held = bots[USER].heldItem;
        ctx.note(`client held: ${clip(itemBlob(held), 220)}`);
        const still = bots[USER].currentWindow;
        if (still && still.slots && still.slots[CAT_SLOT]) {
          const blob = itemBlob(still.slots[CAT_SLOT]);
          ctx.note(`slot ${CAT_SLOT} after assign: ${clip(blob, 180)}`);
          if (blob.includes("この角笛に割り当て中")) ctx.note("client slot shows the assigned marker");
        }
        return `assigned ネコ; silent_horn; lore ♪ ネコ`;
      },
      30_000
    );

    await ctx.step(
      "screenshot bots",
      async () => {
        try {
          await bots[NEAR].lookAt(bots[USER].entity.position.offset(0, 1.6, 0), true);
        } catch (err) {
          ctx.note(`look at horn user: ${err.message}`);
        }
        await ctx.sleep(250);
        await ctx.shot(bots[NEAR], "配置");
        return `${NEAR} looking at ${USER}; ${FAR} is ~40 blocks away and not in this frame`;
      },
      20_000
    );

    await ctx.step(
      "toot near and far",
      async () => {
        await closeGui(bots[USER]);
        await ctx.sleep(300);
        await waitRepeatGap();
        let marks = arm();
        await pressOnce(bots[USER]);
        let firstAt = lastTootAt;
        let got = await waitUntil(marks, (sample) => hits(sample[NEAR].effects, catSound).length >= 1, 1_200);
        if (hits(got[NEAR].effects, catSound).length < 1) {
          ctx.note("first air-use produced no cat sound; closing the menu again and retrying");
          await closeGui(bots[USER]);
          await ctx.sleep(600);
          marks = arm();
          await pressOnce(bots[USER]);
          firstAt = lastTootAt;
          got = await waitUntil(marks, (sample) => hits(sample[NEAR].effects, catSound).length >= 1, 1_500);
        }
        const nearRow = oneSound(got[NEAR].effects, catSound, NEAR);
        const selfRow = oneSound(got[USER].effects, catSound, USER);
        noSound(got[FAR].effects, catSound, FAR);
        const nearVol = volumeOf(nearRow.packet);
        const selfVol = volumeOf(selfRow.packet);
        assertFullVolume(nearVol, NEAR);
        assertFullVolume(selfVol, USER);
        fullVolume = nearVol;
        const category = assertRecords(nearRow, NEAR);
        assertPitch(nearRow, NEAR);
        assertNoUserEntity(got);
        assertNoCooldown(got[USER].cooldowns, USER);
        ctx.note(`first toot ${NEAR}: ${describe(nearRow)}`);
        ctx.note(`first toot ${USER}: ${describe(selfRow)}`);
        ctx.note("listener volume 100 is packet volume ~2 at every distance inside 32; the client fades it");

        const rest = firstAt + COOLDOWN_GAP_MS - Date.now();
        if (rest > 0) await ctx.sleep(rest);
        const againMarks = arm();
        await pressOnce(bots[USER]);
        const gap = lastTootAt - firstAt;
        const again = await waitUntil(
          againMarks,
          (sample) => hits(sample[NEAR].effects, catSound).length >= 1,
          1_500
        );
        const second = oneSound(again[NEAR].effects, catSound, NEAR);
        noSound(again[FAR].effects, catSound, FAR);
        assertNoUserEntity(again);
        assertNoCooldown(again[USER].cooldowns, USER);
        const secondVol = volumeOf(second.packet);
        assertFullVolume(secondVol, `${NEAR} second`);
        return `${category} ${NEAR}=${fmt(nearVol)} ${USER}=${fmt(selfVol)} ${FAR}=0; second gap=${gap}ms vol=${fmt(secondVol)}`;
      },
      25_000
    );

    await ctx.step(
      "repeat within 200ms",
      async () => {
        await waitRepeatGap();
        await lookSky(bots[USER]);
        const marks = arm();
        const started = Date.now();
        lastTootAt = started;
        useMainHand(bots[USER]);
        await ctx.sleep(40);
        releaseHorn(bots[USER]);
        await ctx.sleep(REPEAT_GAP_MS - 40);
        useMainHand(bots[USER]);
        const gap = Date.now() - started;
        lastTootAt = Date.now();
        await ctx.sleep(40);
        releaseHorn(bots[USER]);
        if (gap > 450) throw new Error(`repeat presses were ${gap}ms apart (want ~${REPEAT_GAP_MS}, server window is 500)`);
        await ctx.sleep(500);
        const got = take(marks);
        oneSound(got[NEAR].effects, catSound, NEAR);
        oneSound(got[USER].effects, catSound, USER);
        noSound(got[FAR].effects, catSound, FAR);
        assertNoUserEntity(got);
        return `presses ${gap}ms apart; ${NEAR} and ${USER} each got 1; ${FAR}=0`;
      },
      20_000
    );

    await ctx.step(
      "volume 0",
      async () => {
        const line = await playerCommand(
          bots[NEAR],
          "/soundboard volume 0",
          (text) => text.includes(VOLUME_MUTED) || text.includes("音量は 0〜100"),
          15_000
        );
        if (!line.includes(VOLUME_MUTED)) throw new Error(`volume 0 reply: ${line}`);
        const probe = await rcon(`data get entity ${NEAR} BukkitValues`);
        ctx.note(`volume pdc probe: ${clip(probe, 220)}`);
        await waitRepeatGap();
        const marks = arm();
        await pressOnce(bots[USER]);
        await waitUntil(marks, (sample) => hits(sample[USER].effects, catSound).length >= 1, 1_500);
        await ctx.sleep(300);
        const got = take(marks);
        oneSound(got[USER].effects, catSound, USER);
        noSound(got[NEAR].effects, catSound, NEAR);
        noSound(got[FAR].effects, catSound, FAR);
        assertNoUserEntity(got);
        return `${NEAR} muted; ${USER} still heard the toot`;
      },
      40_000
    );

    await ctx.step(
      "volume 50",
      async () => {
        const line = await playerCommand(
          bots[NEAR],
          "/soundboard volume 50",
          (text) => text.includes(VOLUME_50) || text.includes("音量は 0〜100"),
          15_000
        );
        if (!line.includes(VOLUME_50)) throw new Error(`volume 50 reply: ${line}`);
        await waitRepeatGap();
        const marks = arm();
        await pressOnce(bots[USER]);
        const got = await waitUntil(marks, (sample) => hits(sample[NEAR].effects, catSound).length >= 1, 1_500);
        const nearRow = oneSound(got[NEAR].effects, catSound, NEAR);
        const selfRow = oneSound(got[USER].effects, catSound, USER);
        const nearVol = volumeOf(nearRow.packet);
        const selfVol = volumeOf(selfRow.packet);
        ctx.note(`volume 50 ${NEAR}: ${describe(nearRow)}`);
        if (!(typeof nearVol === "number" && nearVol > 0)) {
          throw new Error(`${NEAR} volume-50 packet volume ${nearVol}; ${describe(nearRow)}`);
        }
        if (!(nearVol < fullVolume)) {
          throw new Error(`volume 50 packet ${fmt(nearVol)} is not below the volume-100 packet ${fmt(fullVolume)}`);
        }
        if (typeof selfVol === "number" && !(nearVol < selfVol)) {
          throw new Error(`volume 50 packet ${fmt(nearVol)} is not below ${USER}'s simultaneous ${fmt(selfVol)}`);
        }
        assertNoUserEntity(got);
        return `${NEAR}=${fmt(nearVol)} below full ${fmt(fullVolume)} and ${USER}=${fmt(selfVol)}`;
      },
      40_000
    );

    await ctx.step(
      "volume 100",
      async () => {
        const line = await playerCommand(
          bots[NEAR],
          "/soundboard volume 100",
          (text) => text.includes(VOLUME_100) || text.includes("音量は 0〜100"),
          15_000
        );
        if (!line.includes(VOLUME_100)) throw new Error(`volume 100 reply: ${line}`);
        await waitRepeatGap();
        const marks = arm();
        await pressOnce(bots[USER]);
        const got = await waitUntil(marks, (sample) => hits(sample[NEAR].effects, catSound).length >= 1, 1_500);
        const nearRow = oneSound(got[NEAR].effects, catSound, NEAR);
        const nearVol = volumeOf(nearRow.packet);
        assertFullVolume(nearVol, NEAR);
        if (Math.abs(nearVol - fullVolume) > 0.35) {
          throw new Error(`restored volume ${fmt(nearVol)} is not back near ${fmt(fullVolume)}`);
        }
        assertNoUserEntity(got);
        return `${NEAR} restored vol=${fmt(nearVol)}`;
      },
      40_000
    );

    await ctx.step(
      "far bot moves inside 32",
      async () => {
        const userPos = posOf(bots[USER]);
        await tp(bots[FAR], userPos.x + MID_BLOCKS, userPos.y, userPos.z);
        const farDist = distance(posOf(bots[USER]), posOf(bots[FAR]));
        if (farDist < 22 || farDist > 28) throw new Error(`${FAR} distance ${fmt(farDist)} is not ~25`);
        await waitRepeatGap();
        const marks = arm();
        await pressOnce(bots[USER]);
        const got = await waitUntil(marks, (sample) => hits(sample[FAR].effects, catSound).length >= 1, 1_500);
        const farRow = oneSound(got[FAR].effects, catSound, FAR);
        const nearRow = oneSound(got[NEAR].effects, catSound, NEAR);
        const farVol = volumeOf(farRow.packet);
        assertFullVolume(farVol, FAR);
        assertRecords(farRow, FAR);
        assertNoUserEntity(got);
        ctx.note(`inside range ${FAR}: ${describe(farRow)}`);
        return `${FAR} at ${fmt(farDist)} vol=${fmt(farVol)}; ${NEAR} vol=${fmt(volumeOf(nearRow.packet))}`;
      },
      30_000
    );

    await ctx.step(
      "vanilla horn",
      async () => {
        let last = "";
        let placedHorn = false;
        for (const spec of ["minecraft:goat_horn", HORN_SPECS[0], HORN_SPECS[1]]) {
          last = await rcon(`item replace entity ${USER} hotbar.1 with ${spec} 1`);
          ctx.note(`vanilla horn ${spec}: ${clip(last, 160)}`);
          if (!replaceFailed(last)) {
            placedHorn = true;
            break;
          }
        }
        if (!placedHorn) throw new Error(`could not give a second goat horn (${clip(last, 180)})`);
        const packetNames = [];
        const onPacket = (data, meta) => {
          const name = meta && meta.name;
          if (name && /cool|sound/i.test(String(name))) packetNames.push(String(name));
        };
        bots[USER]._client.on("packet", onPacket);
        try {
          bots[USER].setQuickBarSlot(1);
          const heldSlot = await pollUntil(
            async () => rcon(`data get entity ${USER} SelectedItemSlot`),
            (text) => /data:\s*1\s*$/i.test(String(text).trim()),
            4_000
          );
          ctx.note(`vanilla selected slot: ${clip(heldSlot, 120)}`);
          if (!/data:\s*1\s*$/i.test(String(heldSlot).trim())) {
            throw new Error(`vanilla horn slot did not become 1: ${clip(heldSlot, 160)}`);
          }
          const data = await hornFacts();
          ctx.note(`vanilla selected: ${clip(data, 240)}`);
          const hornId = await hornLeaf("id");
          if (!/goat_horn/i.test(hornId)) throw new Error(`vanilla horn is not in hand: ${clip(hornId, 200)}`);
          if (/silent_horn|entity\.cat\.ambient/i.test(data)) {
            throw new Error(`vanilla slot still looks assigned: ${clip(data, 240)}`);
          }
          await lookSky(bots[USER]);
          const marks = arm();
          lastTootAt = Date.now();
          useMainHand(bots[USER]);
          await ctx.sleep(40);
          releaseHorn(bots[USER]);
          await ctx.sleep(400);
          const mid = take(marks);
          useMainHand(bots[USER]);
          await ctx.sleep(40);
          releaseHorn(bots[USER]);
          await ctx.sleep(400);
          const end = take(marks);
          const id = userId();
          function vanillaRows(sample) {
            const entityHits = [];
            const hornSounds = [];
            for (const name of BOTS) {
              for (const row of sample[name].entities) {
                const eid = entityIdOf(row.packet);
                const raw = packetJson(row.packet);
                if ((id != null && eid === id) || /goat_horn|goat\.horn/i.test(raw)) entityHits.push(row);
              }
              for (const row of sample[name].effects) {
                if (/goat_horn|item\.goat_horn/i.test(packetJson(row.packet))) hornSounds.push(row);
              }
            }
            return { entityHits, hornSounds };
          }
          const first = vanillaRows(mid);
          const second = vanillaRows(end);
          const firstCount = first.entityHits.length + first.hornSounds.length;
          const secondCount = second.entityHits.length + second.hornSounds.length;
          ctx.note(
            `vanilla first entity=${first.entityHits.length} hornSound=${first.hornSounds.length} ${first.entityHits
              .slice(0, 2)
              .map(describe)
              .join(" || ")}`
          );
          if (firstCount < 1) {
            const dumped = [...mid[USER].entities, ...mid[NEAR].entities, ...mid[USER].effects]
              .slice(0, 3)
              .map(describe)
              .join(" || ");
            throw new Error(
              `unassigned horn produced no entity_sound_effect and no goat-horn sound; ${dumped || "no sound packets"}`
            );
          }
          if (secondCount !== firstCount) {
            throw new Error(
              `second press was not on cooldown (vanilla sounds ${firstCount} -> ${secondCount})`
            );
          }
          const cools = end[USER].cooldowns;
          const ticks = cools
            .map((row) => cooldownTicks(row.packet))
            .filter((n) => typeof n === "number");
          const positive = ticks.filter((n) => n > 0);
          if (positive.length) {
            ctx.note(`vanilla cooldown ticks=${positive.join(",")}`);
          } else {
            ctx.note(
              `no set_cooldown/cooldown packet with ticks>0 (${cools.length} cooldown packets); the second press added no vanilla sound`
            );
          }
          const shown = positive.length ? `cooldown=${positive[0]}` : "cooldown packet absent, second press silent";
          return `vanilla sounds=${firstCount}; ${shown}`;
        } finally {
          bots[USER]._client.removeListener("packet", onPacket);
          if (packetNames.length) {
            ctx.note(`user sound/cooldown packet names: ${[...new Set(packetNames)].join(",")}`);
          }
        }
      },
      30_000
    );

    await ctx.step(
      "chest is not hijacked",
      async () => {
        bots[USER].setQuickBarSlot(0);
        const hand = await pollUntil(
          hornFacts,
          (text) => /silent_horn/i.test(text) && /entity\.cat\.ambient/i.test(text),
          4_000
        );
        if (!/silent_horn/i.test(hand) || !/entity\.cat\.ambient/i.test(hand)) {
          throw new Error(`assigned horn is not back in hand: ${clip(hand, 220)}`);
        }
        const pos = posOf(bots[USER]);
        const spot = { x: Math.floor(pos.x) + 2, y: Math.floor(pos.y), z: Math.floor(pos.z) };
        const air = await isAir(spot.x, spot.y, spot.z);
        if (!air) throw new Error(`chest spot ${spot.x} ${spot.y} ${spot.z} is not air`);
        chest = spot;
        const placed = await rcon(overworld(`setblock ${spot.x} ${spot.y} ${spot.z} minecraft:chest`));
        ctx.note(`chest: ${clip(placed, 140)}`);
        if (!/changed the block/i.test(placed)) throw new Error(`setblock chest failed: ${clip(placed, 180)}`);
        const arrow = await rcon(
          overworld(`item replace block ${spot.x} ${spot.y} ${spot.z} container.0 with minecraft:arrow 1`)
        );
        ctx.note(`arrow: ${clip(arrow, 140)}`);
        const Vec = bots[USER].entity.position.constructor;
        const block = await (async () => {
          const start = Date.now();
          while (Date.now() - start < 6_000) {
            const found = bots[USER].blockAt(new Vec(spot.x, spot.y, spot.z));
            if (found && found.name === "chest") return found;
            await ctx.sleep(150);
          }
          const found = bots[USER].blockAt(new Vec(spot.x, spot.y, spot.z));
          throw new Error(`chest block is ${found ? found.name : "unloaded"}`);
        })();
        const marks = arm();
        const beforeId = bots[USER].currentWindow ? bots[USER].currentWindow.id : null;
        let opened = null;
        try {
          await bots[USER].lookAt(new Vec(spot.x + 0.5, spot.y + 0.5, spot.z + 0.5), true);
          const pending = waitWindow(bots[USER], 4_000);
          useSequence += 1;
          // mineflayer's openChest writes block_place.hand as 0, which 26.1's mapper rejects.
          bots[USER]._client.write("block_place", {
            hand: "main_hand",
            location: new Vec(spot.x, spot.y, spot.z),
            direction: 4,
            cursorX: 0.5,
            cursorY: 0.5,
            cursorZ: 0.5,
            insideBlock: false,
            worldBorderHit: false,
            sequence: useSequence,
          });
          opened = await pending;
        } catch (err) {
          opened = bots[USER].currentWindow;
          ctx.note(
            `chest windowOpen missed (${err.message}); title=${windowTitle(opened) || "(none)"} id=${opened ? opened.id : "none"}`
          );
        }
        await ctx.sleep(200);
        const got = take(marks);
        noSound(got[USER].effects, catSound, USER);
        noSound(got[NEAR].effects, catSound, NEAR);
        assertNoUserEntity(got);
        if (!opened || opened.id === beforeId) {
          const catCount = hits(got[USER].effects, catSound).length;
          throw new Error(`chest did not open a new window; cat sounds on ${USER}=${catCount}`);
        }
        const title = windowTitle(opened);
        if (title.includes("角笛サウンドボード")) throw new Error("chest click opened the soundboard");
        const slot0 = opened.slots && opened.slots[0];
        const arrowData = await rcon(
          overworld(`data get block ${spot.x} ${spot.y} ${spot.z} Items[{Slot:0b}].id`)
        );
        ctx.note(`chest arrow: ${clip(arrowData, 160)}`);
        if (!/arrow/i.test(arrowData)) throw new Error(`chest lost the arrow: ${clip(arrowData, 180)}`);
        if (slot0 && slot0.name === "arrow") {
          ctx.note("client chest slot 0 is the arrow");
        } else {
          ctx.note(
            `client chest slot 0 is ${slot0 ? slot0.name : "empty"} (assigned-horn components often drop window_items); server slot is the arrow`
          );
        }
        try {
          if (typeof opened.close === "function") opened.close();
          else await closeGui(bots[USER]);
        } catch {
          await closeGui(bots[USER]);
        }
        const removed = await rcon(overworld(`setblock ${spot.x} ${spot.y} ${spot.z} minecraft:air`));
        ctx.note(`chest removed: ${clip(removed, 140)}`);
        if (!/error|unknown|cannot/i.test(removed)) chest = null;
        return `chest opened with the arrow; title=${title || "(empty)"}; no cat sound`;
      },
      30_000
    );

    await ctx.step(
      "help text",
      async () => {
        await pauseUntil(FAR);
        const watch = watchChat(bots[FAR]);
        bots[FAR].chat("/soundboard help");
        const start = Date.now();
        while (Date.now() - start < 5_000) {
          if (HELP_LINES.every((line) => watch.rows.some((row) => row.text.trim() === line.text))) break;
          await ctx.sleep(50);
        }
        watch.stop();
        const missing = [];
        for (const line of HELP_LINES) {
          const row = watch.rows.find((item) => item.text.trim() === line.text);
          if (!row) {
            missing.push(line.text);
            continue;
          }
          if (!row.color) throw new Error(`help line has no color: ${line.text} json=${row.json}`);
          if (row.color !== line.color) {
            throw new Error(`help color for ${line.text} is ${row.color}, want ${line.color}`);
          }
        }
        if (missing.length) {
          throw new Error(
            `help missing ${missing.join(" || ")}; saw=${watch.rows.map((row) => row.text).join(" | ") || "(none)"}`
          );
        }
        return `${HELP_LINES.length} help lines, title yellow, body white`;
      },
      20_000
    );
  } catch (err) {
    testError = err;
  } finally {
    try {
      await cleanup();
    } catch (err) {
      ctx.note(`cleanup: ${err.message}`);
      if (!testError) testError = err;
    }
  }
  if (testError) throw testError;
}
