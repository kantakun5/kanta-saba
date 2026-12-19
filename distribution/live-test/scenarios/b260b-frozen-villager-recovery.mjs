// B-260b: frozen named-villager NoAI recovery (PDC marker) — 2-Bot live verification.
//
// Bug under test (B-260 rev.4/5 follow-up): a named villager/wandering trader frozen
// with setAI(false) for mob headbang keeps NoAI in its NBT if the chunk unloads (or
// the server stops) before the normal release runs. B-260b writes the PDC marker
// fugujukebox:headbang_frozen_noai (BYTE 1) at freeze time and recovers AI + removes
// the marker on EntitiesUnloadEvent, EntitiesLoadEvent, and plugin enable scan.
// Player-set NoAI without the marker must never be touched.
//
// Coverage in this harness:
//   1. Marked villager (summon NBT: NoAI:1b + BukkitValues marker) is placed in a far
//      cell, both bots retreat >700m so the chunk unloads, then one bot returns to
//      reload it. PASS requires NoAI tag gone (AI on), marker gone, and the SAME
//      entity UUID back (proves a real unload/reload of the same villager).
//   2. Negative control: an unmarked NoAI named villager survives the same
//      unload/reload cycle with NoAI:1b intact and no marker (player NoAI untouched).
//   3. Cycle 2: the marked villager is killed and re-summoned fresh, then the same
//      unload/reload recovery is asserted again (no stale-record interference).
//
// Explicit constraints of this harness (not silently skipped):
//   - Server-restart recovery (plugin enable scan of already-loaded entities and
//     crash-residual marker+NoAI) CANNOT be exercised here: live-test.ps1 owns the
//     Paper lifecycle and run.mjs ctx exposes no restart control; an RCON `stop`
//     would kill the harness server itself. That path is left to unit tests and a
//     manual restart check.
//   - EntitiesLoadEvent-only recovery cannot be isolated from EntitiesUnloadEvent
//     recovery in this harness: any persisted marker+NoAI state must pass through a
//     chunk unload (where the unload handler runs) before it can be reloaded, and
//     there is no in-scenario way to unload a chunk without that event. The reload
//     assertions therefore prove the unload+load combined path; re-injecting the
//     marker via /data into a loaded entity was rejected as a load-only probe
//     because /data merge persistence of NoAI across a Bukkit save is not the same
//     guarantee as summon-at-creation (fresh re-summon in cycle 2 is used instead).
//
// PDC/NBT method (from existing scenarios, Paper 26.2):
//   - Bukkit entity PDC lives in the BukkitValues NBT compound. Quoted-key SNBT such
//     as BukkitValues:{"fugujukebox:headbang_frozen_noai":1b} is the same form the
//     selector reads use (cf. b235-lounge-lifegame nbt={BukkitValues:{...:1b}}).
//   - Reads use data get entity @e[tag=...] BukkitValues."<key>" with a whole-
//     BukkitValues fallback (cf. b169-pet-reborn pdcHas, craft-affix readKey).
//   - NoAI reads reuse the b165 Step7 parser: Paper writes NoAI only while AI is
//     off, so 1b = frozen and tag-absent replies = AI on; entity-not-found replies
//     are never silently read as false.
//   - If the summon-NBT marker does not read back, one /data modify fallback
//     (craft-affix syntax) is attempted; if it still does not stick, the scenario
//     fails loudly instead of passing on an unproven fixture.
//
// Run: distribution\scripts\live-test.ps1 -Scenario b260b-frozen-villager-recovery
// (No seed/configSwaps needed: this scenario plays no jukebox session and writes no
// plugin files; the harness supplies the server and fugubot1/fugubot2 joins.)

import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const BOTS = [BOT1, BOT2];

const MARKER_KEY = "fugujukebox:headbang_frozen_noai";
const MARKED_TAG = "b260b_marked";
const PLAYER_NOAI_TAG = "b260b_player_noai";

// Far cells, deliberately disjoint from the B-260 CUT04 arena around
// (10000..10008, 150, 9994..10002) and from b165 platform spots.
const MAIN = { x: 35200, y: 200, z: 36200 };
const NEG = { x: 35232, y: 200, z: 36200 }; // 32 blocks east: different chunk, same trip
const FAR = { x: 35900, y: 200, z: 36900 }; // ~700m retreat pad (>> view distance)

const ENTITY_NOT_FOUND_RE =
  /found no entities|found no entity|no entities were found|no entity was found|no entity matches/i;
const NBT_MISSING_RE =
  /has no data|no data tag|found no elements|tag doesn't exist|tag does not exist|no elements matching|no such element|found nothing|doesn't have|does not have/i;

// ---- Pure helpers (b165 conventions) ---------------------------------------

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function clip(text, max = 240) {
  const flat = String(text ?? "").replace(/\s+/g, " ").trim();
  return flat.length <= max ? flat : `${flat.slice(0, max)}…`;
}

function cmdFailed(reply) {
  return /error|unknown|expected|incorrect|invalid|couldn't|could not|not a valid|cannot|failed|out of/i.test(
    String(reply ?? "")
  );
}

function assertVerifyServerHome() {
  const home = process.env.FUGU_SERVER;
  if (!home) throw new Error("FUGU_SERVER is not set");
  const full = path.resolve(home);
  const folder = path.basename(full.replace(/[\\/]+$/, ""));
  if (
    home.includes("コピー") ||
    full.includes("コピー") ||
    /26\.2\s*-\s*/.test(home) ||
    /26\.2\s*-\s*/.test(full) ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))
  ) {
    throw new Error(`REFUSAL: production-looking FUGU_SERVER refused: ${home}`);
  }
  return full;
}

function parseNbtIntList(reply) {
  const match = String(reply ?? "").match(
    /\[I;\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*\]/
  );
  return match ? match.slice(1).join(",") : "";
}

// ---- Main scenario ----------------------------------------------------------

export async function run(ctx) {
  assertVerifyServerHome();

  const bots = {};
  let testError = null;
  let doMobSpawningOriginal = null; // null = untouched / unreadable, never restored
  let doMobSpawningChanged = false;
  let mainUuid = "";
  let negUuid = "";

  function overworld(command) {
    return `execute in minecraft:overworld run ${command}`;
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  function posOf(bot) {
    const p = bot && bot.entity && bot.entity.position;
    return p ? { x: p.x, y: p.y, z: p.z } : null;
  }

  async function tpFacing(bot, x, y, z, lookX, lookY, lookZ) {
    const reply = await rcon(overworld(`tp ${bot.username} ${x} ${y} ${z} facing ${lookX} ${lookY} ${lookZ}`));
    if (cmdFailed(reply)) {
      throw new Error(`tp ${bot.username} to ${x},${y},${z} failed: ${clip(reply, 180)}`);
    }
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      const pos = posOf(bot);
      if (pos && Math.abs(pos.x - x) < 1.5 && Math.abs(pos.y - y) < 2.0 && Math.abs(pos.z - z) < 1.5) {
        return;
      }
      await ctx.sleep(100);
    }
    throw new Error(`tp ${bot.username} to ${x},${y},${z} did not settle (pos=${JSON.stringify(posOf(bot))})`);
  }

  // ---- NoAI / marker / UUID readers -----------------------------------------

  async function readNoAI(tag) {
    const reply = await rcon(overworld(`data get entity @e[tag=${tag},limit=1] NoAI`));
    const text = String(reply ?? "");
    if (ENTITY_NOT_FOUND_RE.test(text)) {
      throw new Error(`entity not found for tag=${tag}: ${clip(text, 180)}`);
    }
    if (NBT_MISSING_RE.test(text)) return { value: false, reply: text };
    const matches = [...text.matchAll(/\b([01])b\b/g)];
    if (matches.length) return { value: matches[matches.length - 1][1] === "1", reply: text };
    throw new Error(`failed to parse NoAI reply for tag=${tag}: ${clip(text, 180)}`);
  }

  async function waitForNoAI(tag, expected, label, timeoutMs = 12_000) {
    const deadline = Date.now() + timeoutMs;
    let lastError = null;
    let lastReply = "";
    while (Date.now() < deadline) {
      try {
        const observed = await readNoAI(tag);
        lastReply = observed.reply;
        if (observed.value === expected) return observed.value;
        lastError = null;
      } catch (err) {
        lastError = err;
      }
      await ctx.sleep(200);
    }
    throw new Error(
      `${label}: NoAI for tag=${tag} did not become ${expected} within ${timeoutMs}ms ` +
        `(lastReply=${clip(lastReply, 160)} lastError=${lastError ? lastError.message : "(none)"})`
    );
  }

  // Marker present/absent via the specific quoted path, with the whole-compound
  // fallback used by b169/craft-affix. Throws only on entity-not-found/unreadable;
  // a missing key on a confirmed-existing entity reads as absent (false).
  async function readMarkerOnce(tag) {
    const specific = await rcon(
      overworld(`data get entity @e[tag=${tag},limit=1] BukkitValues."${MARKER_KEY}"`)
    );
    if (ENTITY_NOT_FOUND_RE.test(specific)) {
      throw new Error(`entity not found for tag=${tag}: ${clip(specific, 180)}`);
    }
    if (!NBT_MISSING_RE.test(specific) && (/\b1b\b/.test(specific) || /\[B;\s*1\s*\]/.test(specific))) {
      return { present: true, reply: specific };
    }
    const blob = await rcon(overworld(`data get entity @e[tag=${tag},limit=1] BukkitValues`));
    if (ENTITY_NOT_FOUND_RE.test(blob)) {
      throw new Error(`entity not found for tag=${tag}: ${clip(blob, 180)}`);
    }
    if (NBT_MISSING_RE.test(blob)) return { present: false, reply: blob };
    return { present: blob.includes(MARKER_KEY), reply: blob };
  }

  async function waitForMarker(tag, expected, label, timeoutMs = 12_000) {
    const deadline = Date.now() + timeoutMs;
    let lastError = null;
    let lastReply = "";
    while (Date.now() < deadline) {
      try {
        // Confirm the entity itself is loaded/readable first, so a missing-tag
        // reply for the marker is only ever read on a confirmed-existing entity.
        await readNoAI(tag);
        const observed = await readMarkerOnce(tag);
        lastReply = observed.reply;
        if (observed.present === expected) return observed.present;
        lastError = null;
      } catch (err) {
        lastError = err;
      }
      await ctx.sleep(200);
    }
    throw new Error(
      `${label}: marker ${MARKER_KEY} presence for tag=${tag} did not become ${expected} ` +
        `within ${timeoutMs}ms (lastReply=${clip(lastReply, 160)} lastError=${lastError ? lastError.message : "(none)"})`
    );
  }

  async function readUuidOnce(tag) {
    const reply = await rcon(overworld(`data get entity @e[tag=${tag},limit=1] UUID`));
    if (ENTITY_NOT_FOUND_RE.test(reply)) {
      throw new Error(`entity not found for tag=${tag}: ${clip(reply, 180)}`);
    }
    const uuid = parseNbtIntList(reply);
    if (!uuid) throw new Error(`failed to parse UUID reply for tag=${tag}: ${clip(reply, 180)}`);
    return uuid;
  }

  async function waitForUuid(tag, label, timeoutMs = 12_000) {
    const deadline = Date.now() + timeoutMs;
    let lastError = null;
    while (Date.now() < deadline) {
      try {
        return await readUuidOnce(tag);
      } catch (err) {
        lastError = err;
      }
      await ctx.sleep(200);
    }
    throw new Error(`${label}: UUID for tag=${tag} unreadable within ${timeoutMs}ms (${lastError?.message ?? "(none)"})`);
  }

  // Entity-selector absence is the chunk-unload proxy: /data get on @e only sees
  // loaded entities and does not itself load the chunk.
  async function waitForEntityGone(tag, label, timeoutMs = 120_000) {
    const deadline = Date.now() + timeoutMs;
    let lastReply = "";
    while (Date.now() < deadline) {
      try {
        lastReply = await rcon(overworld(`data get entity @e[tag=${tag},limit=1] NoAI`));
      } catch (err) {
        lastReply = err.message;
        await ctx.sleep(500);
        continue;
      }
      if (ENTITY_NOT_FOUND_RE.test(lastReply)) return true;
      await ctx.sleep(500);
    }
    throw new Error(
      `${label}: entity tag=${tag} still loaded after ${timeoutMs}ms (chunk never unloaded?): ${clip(lastReply, 180)}`
    );
  }

  async function waitForEntityLoaded(tag, label, timeoutMs = 30_000) {
    const deadline = Date.now() + timeoutMs;
    let lastError = null;
    while (Date.now() < deadline) {
      try {
        await readNoAI(tag);
        return true;
      } catch (err) {
        lastError = err;
      }
      await ctx.sleep(250);
    }
    throw new Error(`${label}: entity tag=${tag} did not load within ${timeoutMs}ms (${lastError?.message ?? "(none)"})`);
  }

  // ---- World preparation ------------------------------------------------------

  async function waitBlockLoaded(x, y, z) {
    const deadline = Date.now() + 20_000;
    let last = "";
    while (Date.now() < deadline) {
      last = await rcon(overworld(`execute if block ${x} ${y} ${z} minecraft:air`));
      if (!/not loaded/i.test(last)) return last;
      await ctx.sleep(300);
    }
    return last;
  }

  // Builds a floor + optional glass pen, then drops the build forceload. Callers
  // must keep a bot nearby afterwards so the chunk stays loaded on proximity alone
  // (a leftover forceload would make the unload assertions meaningless).
  async function prepareCell(cell, { pen = false, half = 6 } = {}) {
    const { x, y, z } = cell;
    const x1 = x - half;
    const x2 = x + half;
    const z1 = z - half;
    const z2 = z + half;
    await rcon(overworld(`forceload add ${x1} ${z1} ${x2} ${z2}`));
    const probe = await waitBlockLoaded(x, y, z);
    if (/not loaded/i.test(probe)) {
      await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z2}`));
      throw new Error(`cell ${x},${y},${z} never loaded during build (${clip(probe, 120)})`);
    }
    const floor = await rcon(overworld(`fill ${x1} ${y - 1} ${z1} ${x2} ${y - 1} ${z2} minecraft:stone`));
    const clear = await rcon(overworld(`fill ${x1} ${y} ${z1} ${x2} ${y + 3} ${z2} minecraft:air`));
    if (cmdFailed(floor) || cmdFailed(clear)) {
      await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z2}`));
      throw new Error(`cell fill failed at ${x},${y},${z}: ${clip(floor, 120)} / ${clip(clear, 120)}`);
    }
    if (pen) {
      for (let layerY = y; layerY <= y + 2; layerY += 1) {
        await rcon(overworld(`fill ${x - 1} ${layerY} ${z - 1} ${x + 1} ${layerY} ${z - 1} minecraft:glass`));
        await rcon(overworld(`fill ${x - 1} ${layerY} ${z + 1} ${x + 1} ${layerY} ${z + 1} minecraft:glass`));
        await rcon(overworld(`fill ${x - 1} ${layerY} ${z} ${x - 1} ${layerY} ${z} minecraft:glass`));
        await rcon(overworld(`fill ${x + 1} ${layerY} ${z} ${x + 1} ${layerY} ${z} minecraft:glass`));
      }
    }
    await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z2}`));
  }

  async function clearCellBlocks(cell, half = 6) {
    const { x, y, z } = cell;
    await rcon(overworld(`forceload add ${x - half} ${z - half} ${x + half} ${z + half}`));
    await rcon(
      overworld(`fill ${x - half} ${y - 1} ${z - half} ${x + half} ${y + 3} ${z + half} minecraft:air`)
    );
    await rcon(overworld(`forceload remove ${x - half} ${z - half} ${x + half} ${z + half}`));
  }

  function markedSummonCommand(cell) {
    return overworld(
      `summon minecraft:villager ${cell.x + 0.5} ${cell.y} ${cell.z + 0.5} ` +
        `{CustomName:'{"text":"B260bMarked"}',CustomNameVisible:1b,PersistenceRequired:1b,NoAI:1b,` +
        `Tags:["${MARKED_TAG}"],BukkitValues:{"${MARKER_KEY}":1b}}`
    );
  }

  function playerNoAiSummonCommand(cell) {
    return overworld(
      `summon minecraft:villager ${cell.x + 0.5} ${cell.y} ${cell.z + 0.5} ` +
        `{CustomName:'{"text":"B260bPlayerNoAI"}',CustomNameVisible:1b,PersistenceRequired:1b,NoAI:1b,` +
        `Tags:["${PLAYER_NOAI_TAG}"]}`
    );
  }

  async function summonChecked(command, label) {
    const reply = await rcon(command);
    if (reply && cmdFailed(reply)) {
      throw new Error(`${label} summon failed: ${clip(reply, 200)}`);
    }
    await ctx.sleep(300);
    return reply;
  }

  // Summons the marked villager and proves the fixture stuck (NoAI + marker both
  // readable on the loaded entity) before any unload assertion builds on it.
  async function placeMarkedVillager(label) {
    await summonChecked(markedSummonCommand(MAIN), `${label} marked`);
    try {
      await waitForNoAI(MARKED_TAG, true, `${label} initial NoAI`, 8_000);
      await waitForMarker(MARKED_TAG, true, `${label} initial marker`, 8_000);
    } catch (firstErr) {
      // Fallback only: inject the marker with the data-modify syntax proven in
      // craft-affix, re-merge NoAI, then require the same read-back proof.
      ctx.note(`${label}: summon-NBT marker not readable (${firstErr.message}); trying data modify fallback`);
      const modifyReply = await rcon(
        overworld(`data modify entity @e[tag=${MARKED_TAG},limit=1] BukkitValues."${MARKER_KEY}" set value 1b`)
      );
      if (cmdFailed(modifyReply)) {
        throw new Error(`${label}: data modify marker fallback failed: ${clip(modifyReply, 200)}`);
      }
      const mergeReply = await rcon(overworld(`data merge entity @e[tag=${MARKED_TAG},limit=1] {NoAI:1b}`));
      if (cmdFailed(mergeReply)) {
        throw new Error(`${label}: data merge NoAI fallback failed: ${clip(mergeReply, 200)}`);
      }
      await waitForNoAI(MARKED_TAG, true, `${label} fallback NoAI`, 8_000);
      await waitForMarker(MARKED_TAG, true, `${label} fallback marker`, 8_000);
      ctx.note(`${label}: marker applied via data-modify fallback`);
    }
    return waitForUuid(MARKED_TAG, `${label} initial UUID`);
  }

  async function retreatBothBotsFar() {
    await tpFacing(bots[BOT1], FAR.x + 0.5, FAR.y, FAR.z + 0.5, MAIN.x + 0.5, MAIN.y + 1, MAIN.z + 0.5);
    await tpFacing(bots[BOT2], FAR.x + 2.5, FAR.y, FAR.z + 0.5, MAIN.x + 0.5, MAIN.y + 1, MAIN.z + 0.5);
  }

  async function cleanup() {
    const problems = [];
    // Restore doMobSpawning first so leftover cleanup never depends on it.
    if (doMobSpawningChanged && doMobSpawningOriginal) {
      try {
        const reply = await rcon(`gamerule doMobSpawning ${doMobSpawningOriginal}`);
        const back = await rcon("gamerule doMobSpawning");
        if (!back.includes(doMobSpawningOriginal)) {
          problems.push(`doMobSpawning restore unverified (${clip(back, 120)}; set reply ${clip(reply, 80)})`);
        }
      } catch (err) {
        problems.push(`doMobSpawning restore: ${err.message}`);
      }
      doMobSpawningChanged = false;
    }
    // Kill by tag; teleport a bot onto each cell first so an entity left in an
    // unloaded chunk is loaded and therefore actually killable/removable.
    const bot1 = bots[BOT1];
    if (bot1 && bot1.entity) {
      try {
        await tpFacing(bot1, MAIN.x + 0.5, MAIN.y, MAIN.z + 2.5, MAIN.x + 0.5, MAIN.y + 1, MAIN.z + 0.5);
      } catch (err) {
        problems.push(`cleanup tp main: ${err.message}`);
      }
    }
    try {
      await rcon(overworld(`kill @e[tag=${MARKED_TAG}]`));
    } catch {
      // best effort
    }
    if (bot1 && bot1.entity) {
      try {
        await tpFacing(bot1, NEG.x + 0.5, NEG.y, NEG.z + 2.5, NEG.x + 0.5, NEG.y + 1, NEG.z + 0.5);
      } catch (err) {
        problems.push(`cleanup tp neg: ${err.message}`);
      }
    }
    try {
      await rcon(overworld(`kill @e[tag=${PLAYER_NOAI_TAG}]`));
      await rcon(overworld(`kill @e[tag=${MARKED_TAG}]`));
    } catch {
      // best effort
    }
    for (const cell of [MAIN, NEG, FAR]) {
      try {
        await clearCellBlocks(cell, cell === FAR ? 3 : 6);
      } catch (err) {
        problems.push(`clear cell ${cell.x},${cell.z}: ${err.message}`);
      }
    }
    for (const name of BOTS) {
      const bot = bots[name];
      try {
        await rcon(`gamemode survival ${name}`);
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      } catch (err) {
        problems.push(`reset ${name}: ${err.message}`);
      }
      if (bot) {
        try {
          bot.physicsEnabled = true;
        } catch {
          // runner disconnects bots anyway
        }
      }
    }
    if (problems.length) ctx.note(`cleanup warnings: ${problems.join("; ")}`);
  }

  try {
    // -----------------------------------------------------------------------
    // Step 1: plugin present + join fugubot1/fugubot2
    // -----------------------------------------------------------------------
    await ctx.step(
      "plugin load & join bots",
      async () => {
        const plugins = await rcon("plugins");
        if (!plugins.includes("FuguJukebox")) {
          throw new Error(`plugins list missing FuguJukebox: ${clip(plugins, 240)}`);
        }
        const status = await rcon("jb status");
        if (!status.includes("稼働中")) {
          throw new Error(`unexpected /jb status output: ${clip(status, 200)}`);
        }
        for (const name of BOTS) {
          bots[name] = await ctx.bots.join(name, 90_000);
          bots[name].physicsEnabled = false;
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect clear ${name}`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          await rcon(`clear ${name}`);
        }
        ctx.note(
          "harness constraint: no server-restart control in ctx; plugin-enable scan recovery is not exercised in-scenario (see header)"
        );
        ctx.note(
          "load-handler isolation constraint: persisted marker+NoAI cannot reload without passing chunk unload first; unload+load combined path is asserted"
        );
        return `${clip(status, 140)}; bots joined`;
      },
      120_000
    );

    // -----------------------------------------------------------------------
    // Step 2: gamerule, cells, summons, initial-state proof
    // -----------------------------------------------------------------------
    await ctx.step(
      "prepare cells & summon marked/player-NoAI villagers",
      async () => {
        const ruleReply = await rcon("gamerule doMobSpawning");
        const ruleMatch = ruleReply.match(/set to:\s*(true|false)/i);
        if (ruleMatch) {
          doMobSpawningOriginal = ruleMatch[1].toLowerCase();
          if (doMobSpawningOriginal !== "false") {
            const setReply = await rcon("gamerule doMobSpawning false");
            if (cmdFailed(setReply)) {
              throw new Error(`gamerule doMobSpawning false failed: ${clip(setReply, 160)}`);
            }
            doMobSpawningChanged = true;
            const back = await rcon("gamerule doMobSpawning");
            if (!/set to:\s*false/i.test(back)) {
              throw new Error(`doMobSpawning did not read back false: ${clip(back, 160)}`);
            }
          }
        } else {
          ctx.note(`doMobSpawning reply unparseable, leaving gamerule untouched: ${clip(ruleReply, 160)}`);
        }

        await prepareCell(MAIN, { pen: true });
        await prepareCell(NEG, { pen: true });
        await prepareCell(FAR, { pen: false, half: 3 });

        // Bots onto the villager cells first (chunk stays loaded on proximity
        // after prepareCell dropped its build forceload).
        await tpFacing(bots[BOT1], MAIN.x + 0.5, MAIN.y, MAIN.z + 2.5, MAIN.x + 0.5, MAIN.y + 1, MAIN.z + 0.5);
        await tpFacing(bots[BOT2], NEG.x + 0.5, NEG.y, NEG.z + 2.5, NEG.x + 0.5, NEG.y + 1, NEG.z + 0.5);
        await ctx.sleep(500);

        // Remove leftovers from any previously aborted run of this scenario.
        await rcon(overworld(`kill @e[tag=${MARKED_TAG}]`));
        await rcon(overworld(`kill @e[tag=${PLAYER_NOAI_TAG}]`));
        await ctx.sleep(300);

        mainUuid = await placeMarkedVillager("cycle1");
        await summonChecked(playerNoAiSummonCommand(NEG), "player-NoAI");
        await waitForNoAI(PLAYER_NOAI_TAG, true, "player-NoAI initial NoAI", 8_000);
        await waitForMarker(PLAYER_NOAI_TAG, false, "player-NoAI initial marker-absent", 8_000);
        negUuid = await waitForUuid(PLAYER_NOAI_TAG, "player-NoAI initial UUID");

        return (
          `marked tag=${MARKED_TAG} UUID=${mainUuid} NoAI=1b marker=present (verified loaded); ` +
          `player-NoAI tag=${PLAYER_NOAI_TAG} UUID=${negUuid} NoAI=1b marker=absent; ` +
          `doMobSpawning original=${doMobSpawningOriginal ?? "(untouched)"} changed=${doMobSpawningChanged}`
        );
      },
      180_000
    );

    // -----------------------------------------------------------------------
    // Step 3: marked villager — unload -> reload recovery (cycle 1)
    // -----------------------------------------------------------------------
    await ctx.step(
      "marked villager unload/reload recovery (cycle 1)",
      async () => {
        await retreatBothBotsFar();
        await waitForEntityGone(MARKED_TAG, "cycle1 unload", 120_000);
        ctx.note("cycle1: marked villager chunk unloaded (entity selector empty)");
        await waitForEntityGone(PLAYER_NOAI_TAG, "cycle1 unload (negative cell)", 60_000);

        await tpFacing(bots[BOT1], MAIN.x + 0.5, MAIN.y, MAIN.z + 2.5, MAIN.x + 0.5, MAIN.y + 1, MAIN.z + 0.5);
        await waitForEntityLoaded(MARKED_TAG, "cycle1 reload");
        const reloadedUuid = await waitForUuid(MARKED_TAG, "cycle1 reload UUID");
        if (reloadedUuid !== mainUuid) {
          throw new Error(`cycle1: reloaded entity is not the same villager (before=${mainUuid} after=${reloadedUuid})`);
        }
        await waitForNoAI(MARKED_TAG, false, "cycle1 recovered NoAI (AI on)", 15_000);
        await waitForMarker(MARKED_TAG, false, "cycle1 recovered marker-absent", 15_000);

        try {
          await ctx.shot(bots[BOT1], "b260b-recovered-main");
        } catch (err) {
          ctx.note(`screenshot skipped: ${err.message}`);
        }
        return `same UUID=${reloadedUuid} back after unload/reload with NoAI absent (AI on) and marker ${MARKER_KEY} removed`;
      },
      240_000
    );

    // -----------------------------------------------------------------------
    // Step 4: player-set NoAI (no marker) must be untouched by the same cycle
    // -----------------------------------------------------------------------
    await ctx.step(
      "player-NoAI villager untouched after unload/reload",
      async () => {
        await tpFacing(bots[BOT1], NEG.x + 0.5, NEG.y, NEG.z + 2.5, NEG.x + 0.5, NEG.y + 1, NEG.z + 0.5);
        await waitForEntityLoaded(PLAYER_NOAI_TAG, "negative reload");
        const reloadedUuid = await waitForUuid(PLAYER_NOAI_TAG, "negative reload UUID");
        if (reloadedUuid !== negUuid) {
          throw new Error(`negative: reloaded entity is not the same villager (before=${negUuid} after=${reloadedUuid})`);
        }
        await waitForNoAI(PLAYER_NOAI_TAG, true, "negative NoAI preserved", 15_000);
        await waitForMarker(PLAYER_NOAI_TAG, false, "negative marker still absent", 15_000);
        return `same UUID=${reloadedUuid}; NoAI still 1b and no marker after unload/reload (player NoAI untouched)`;
      },
      120_000
    );

    // -----------------------------------------------------------------------
    // Step 5: cycle 2 — kill + fresh re-summon, same unload/reload proof
    // -----------------------------------------------------------------------
    await ctx.step(
      "marked villager cycle 2 re-summon unload/reload recovery",
      async () => {
        // Bot1 is on the negative cell; main cell is 32 blocks away and loaded.
        await tpFacing(bots[BOT1], MAIN.x + 0.5, MAIN.y, MAIN.z + 2.5, MAIN.x + 0.5, MAIN.y + 1, MAIN.z + 0.5);
        await rcon(overworld(`kill @e[tag=${MARKED_TAG}]`));
        await ctx.sleep(400);
        const cycle2Uuid = await placeMarkedVillager("cycle2");
        ctx.note(`cycle2 fresh marked villager UUID=${cycle2Uuid} (was ${mainUuid})`);

        await retreatBothBotsFar();
        await waitForEntityGone(MARKED_TAG, "cycle2 unload", 120_000);
        await tpFacing(bots[BOT1], MAIN.x + 0.5, MAIN.y, MAIN.z + 2.5, MAIN.x + 0.5, MAIN.y + 1, MAIN.z + 0.5);
        await waitForEntityLoaded(MARKED_TAG, "cycle2 reload");
        const reloadedUuid = await waitForUuid(MARKED_TAG, "cycle2 reload UUID");
        if (reloadedUuid !== cycle2Uuid) {
          throw new Error(`cycle2: reloaded entity is not the fresh villager (before=${cycle2Uuid} after=${reloadedUuid})`);
        }
        await waitForNoAI(MARKED_TAG, false, "cycle2 recovered NoAI (AI on)", 15_000);
        await waitForMarker(MARKED_TAG, false, "cycle2 recovered marker-absent", 15_000);
        return `cycle2 same UUID=${reloadedUuid}; NoAI absent (AI on) and marker removed after unload/reload`;
      },
      240_000
    );

    // -----------------------------------------------------------------------
    // Step 6: no Fugu/Via errors in the server log
    // -----------------------------------------------------------------------
    await ctx.step(
      "no fugu/via errors",
      async () => {
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines
            .filter((line) => line.fuguOrVia)
            .slice(0, 3)
            .map((line) => line.text)
            .join(" || ");
          throw new Error(sample || `fugu/via errors=${scan.fuguOrViaCount}`);
        }
        return `newErrorCount=${scan.total} fuguVia=0`;
      },
      15_000
    );
  } catch (err) {
    testError = err;
  } finally {
    try {
      await cleanup();
    } catch (cleanupErr) {
      if (!testError) testError = cleanupErr;
      else ctx.note(`cleanup error after failure: ${cleanupErr.message}`);
    }
  }
  if (testError) throw testError;
}
