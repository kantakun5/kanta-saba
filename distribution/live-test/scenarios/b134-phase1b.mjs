// B-134 Phase 1B live verification on the desktop verify server (26.2).
// Bots: fugubot1 (+ fugubot2 for read-only jukebox ownership check).
// 11s gap between player chat commands, idempotent across 2+ consecutive runs, 5 screenshots.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 8 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

const SPOTS = [
  [25250, 250, 26250],
  [25250, 230, 25250],
  [-16250, 250, -16250],
  [12250, 250, -20250],
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function clip(text, max = 240) {
  const flat = String(text ?? "").replace(/\s+/g, " ").trim();
  return flat.length <= max ? flat : `${flat.slice(0, max)}…`;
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

function windowTitle(window) {
  if (!window || window.title == null) return "";
  const title = window.title;
  if (typeof title === "string") return strip(title);
  const parts = [];
  try {
    if (typeof title.toString === "function") {
      const plain = title.toString();
      if (plain && plain !== "[object Object]") parts.push(strip(plain));
    }
  } catch {
    // ignore
  }
  try {
    parts.push(strip(JSON.stringify(title.json ?? title)));
  } catch {
    parts.push(strip(String(title)));
  }
  return parts.join(" ");
}

function passed(reply) {
  const raw = String(reply ?? "");
  return /passed|成功/i.test(raw) && !/failed|失敗/i.test(raw);
}

function cmdFailed(reply) {
  return /error|unknown|expected|incorrect|invalid|couldn't|could not|not a valid|cannot|out of/i.test(
    String(reply ?? "")
  );
}

function resolveGatewayBaseUrl() {
  const home = process.env.FUGU_SERVER;
  if (!home) return "http://127.0.0.1:8787";
  const full = path.resolve(home);
  if (home.includes("コピー") || full.includes("コピー") || /26\.2\s*-\s*/.test(full)) {
    throw new Error(`REFUSAL: production-looking FUGU_SERVER refused: ${home}`);
  }
  const cfg = path.join(full, "plugins", "FuguMediaBridge", "config.yml");
  if (!fs.existsSync(cfg)) return "http://127.0.0.1:8787";
  const text = fs.readFileSync(cfg, "utf8");
  const match = text.match(/^control-base-url:\s*["']?([^"'\r\n]+)["']?\s*$/m);
  return match ? match[1].trim().replace(/\/+$/, "") : "http://127.0.0.1:8787";
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  const lastCmd = new Map();
  let platform = null;
  let forceload = null;
  let jukeboxPos = null;
  let placeSeq = 1;
  let testError = null;

  function overworld(cmd) {
    return `execute in minecraft:overworld run ${cmd}`;
  }

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function pauseUntil(name) {
    const target = (lastCmd.get(name) || 0) + COMMAND_GAP_MS;
    const wait = target - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(name, Date.now());
  }

  async function playerCommand(bot, cmd, pred, timeoutMs = 15_000) {
    await pauseUntil(bot.username);
    const seen = [];
    const onMsg = (line) => seen.push(strip(line));
    bot.on("messagestr", onMsg);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeoutMs) : null;
    if (heard) heard.catch(() => {});
    bot.chat(cmd);
    try {
      return heard ? strip(await heard) : "";
    } catch (err) {
      throw new Error(`${bot.username} ${cmd}: ${err.message}; saw=${seen.join(" | ") || "(none)"}`);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  async function collectChatCommand(bot, cmd, waitMs = 2_200) {
    await pauseUntil(bot.username);
    const lines = [];
    const onMsg = (line) => {
      const clean = strip(line).trim();
      if (clean) lines.push(clean);
    };
    bot.on("messagestr", onMsg);
    try {
      bot.chat(cmd);
      await ctx.sleep(waitMs);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
    return lines;
  }

  async function collectChatCommandUntil(bot, cmd, donePred, timeoutMs = 15_000, settleMs = 400) {
    await pauseUntil(bot.username);
    const lines = [];
    const onMsg = (line) => {
      const clean = strip(line).trim();
      if (clean) lines.push(clean);
    };
    bot.on("messagestr", onMsg);
    try {
      bot.chat(cmd);
      const deadline = Date.now() + timeoutMs;
      while (Date.now() < deadline) {
        if (donePred(lines)) {
          if (settleMs > 0) await ctx.sleep(settleMs);
          return lines;
        }
        await ctx.sleep(100);
      }
      throw new Error(`${bot.username} ${cmd} timed out; saw=${lines.join(" | ") || "(none)"}`);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  async function capture(bot, name) {
    const file = await ctx.shot(bot, name);
    if (process.env.FUGU_NO_SHOTS === "1") {
      return `${name} (shots disabled)`;
    }
    if (!file) throw new Error(`screenshot ${name} was not written`);
    const stat = fs.statSync(file);
    if (!stat.isFile() || stat.size <= 0) {
      throw new Error(`screenshot ${name} is empty (${stat.size} bytes)`);
    }
    return `${name} (${stat.size} bytes)`;
  }

  function waitWindow(bot, timeoutMs = 12_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("windowOpen timeout"));
      }, timeoutMs);
      function onOpen(win) {
        clearTimeout(timer);
        resolve(win);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function closeGui(bot) {
    if (!bot || !bot.currentWindow) return;
    try {
      bot.closeWindow(bot.currentWindow);
    } catch {
      // already closed
    }
    const deadline = Date.now() + 2_500;
    while (bot.currentWindow && Date.now() < deadline) {
      await ctx.sleep(50);
    }
    await ctx.sleep(150);
  }

  async function openWindowAfter(bot, cmd, expectedTitle, timeoutMs = 15_000) {
    await closeGui(bot);
    await pauseUntil(bot.username);
    const pending = waitWindow(bot, timeoutMs);
    bot.chat(cmd);
    const win = await pending;
    await ctx.sleep(300);
    const title = windowTitle(win);
    if (expectedTitle && !title.includes(expectedTitle)) {
      throw new Error(`unexpected window title for ${cmd}: ${title || "(empty)"}`);
    }
    return win;
  }

  function posOf(bot) {
    const p = bot && bot.entity && bot.entity.position;
    return p ? { x: p.x, y: p.y, z: p.z } : null;
  }

  async function tpFacing(bot, x, y, z, lookX, lookY, lookZ) {
    const reply = await rcon(overworld(`tp ${bot.username} ${x} ${y} ${z} facing ${lookX} ${lookY} ${lookZ}`));
    if (cmdFailed(reply)) {
      throw new Error(`tp ${bot.username} failed: ${clip(reply, 180)}`);
    }
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      const pos = posOf(bot);
      if (pos && Math.abs(pos.x - x) < 1.5 && Math.abs(pos.y - y) < 2.0 && Math.abs(pos.z - z) < 1.5) {
        bot.physicsEnabled = false;
        break;
      }
      await ctx.sleep(100);
    }
    try {
      const Vec = bot.entity.position.constructor;
      await bot.lookAt(new Vec(lookX, lookY, lookZ), true);
    } catch {
      // server-side facing already set by tp ... facing
    }
  }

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

  async function preparePlatformAt(x, y, z) {
    const x1 = x - 4;
    const x2 = x + 4;
    const z1 = z - 4;
    const z2 = z + 4;
    const forced = await rcon(overworld(`forceload add ${x1} ${z1} ${x2} ${z2}`));
    const probe = await waitBlockLoaded(x, y, z);
    if (/not loaded/i.test(probe)) {
      await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z2}`));
      return { ok: false, reason: `unloaded (${clip(forced, 40)})` };
    }
    const floor = await rcon(overworld(`fill ${x1} ${y - 1} ${z1} ${x2} ${y - 1} ${z2} minecraft:stone`));
    const clear = await rcon(overworld(`fill ${x1} ${y} ${z1} ${x2} ${y + 4} ${z2} minecraft:air`));
    if (cmdFailed(floor) || cmdFailed(clear)) {
      await rcon(overworld(`forceload remove ${x1} ${z1} ${x2} ${z2}`));
      return { ok: false, reason: `fill failed (${clip(floor, 40)} / ${clip(clear, 40)})` };
    }
    return { ok: true, x, y, z, x1, x2, z1, z2 };
  }

  async function writeBlockPlace(bot, x, y, z, direction = 1, cursorY = 0.5) {
    const Vec = bot.entity.position.constructor;
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: new Vec(x, y, z),
      direction,
      cursorX: 0.5,
      cursorY,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
  }

  async function cleanup() {
    const problems = [];
    for (const bot of [bot1, bot2]) {
      if (!bot) continue;
      try {
        bot.setControlState("sneak", false);
      } catch {
        // ignore
      }
      try {
        await closeGui(bot);
      } catch {
        // ignore
      }
    }
    if (jukeboxPos) {
      try {
        await rcon(overworld(`setblock ${jukeboxPos.x} ${jukeboxPos.y} ${jukeboxPos.z} minecraft:air`));
      } catch (err) {
        problems.push(`clear jukebox: ${err.message}`);
      }
      jukeboxPos = null;
    }
    try {
      await rcon("jb admin cleanup");
    } catch {
      // optional
    }
    if (platform) {
      try {
        await rcon(
          overworld(
            `fill ${platform.x1} ${platform.y - 1} ${platform.z1} ${platform.x2} ${platform.y + 4} ${platform.z2} minecraft:air`
          )
        );
      } catch (err) {
        problems.push(`clear platform: ${err.message}`);
      }
      platform = null;
    }
    if (forceload) {
      try {
        await rcon(
          overworld(`forceload remove ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`)
        );
      } catch (err) {
        problems.push(`forceload remove: ${err.message}`);
      }
      forceload = null;
    }
    for (const name of [BOT1, BOT2]) {
      try {
        await rcon(`deop ${name}`);
        await rcon(`gamemode survival ${name}`);
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      } catch (err) {
        problems.push(`reset ${name}: ${err.message}`);
      }
    }
    await ctx.bots.disconnect();
    if (problems.length) {
      ctx.note(`cleanup warnings: ${problems.join("; ")}`);
    }
  }

  try {
    // =========================================================================
    // Setup: Join fugubot1 (non-OP, clean inventory)
    // =========================================================================
    await ctx.step(
      "join fugubot1 as non-OP",
      async () => {
        await rcon(`deop ${BOT1}`);
        bot1 = await ctx.bots.join(BOT1, 90_000);
        await rcon(`gamemode survival ${BOT1}`);
        await rcon(`effect clear ${BOT1}`);
        await rcon(`clear ${BOT1}`);
        return `${BOT1} joined`;
      },
      120_000
    );

    // =========================================================================
    // Step 1: Core Mailbox Humanized UI & OP Gate (/fugu mailbox, /fugu claim)
    // =========================================================================
    await ctx.step(
      "step1 core mailbox UI & OP gate",
      async () => {
        // FuguCore /fugu reward requires Player + fugu.admin/OP: temporarily OP -> reward -> immediate deop.
        const rewardKey = `b134-mail-${Date.now()}-${Math.floor(Math.random() * 10000)}`;
        await rcon(`op ${BOT1}`);
        await ctx.sleep(250);
        let rewardMsg = "";
        try {
          rewardMsg = await playerCommand(
            bot1,
            `/fugu reward ${rewardKey}`,
            (line) => line.includes("reward ok") || line.includes("reward failed"),
            20_000
          );
        } finally {
          await rcon(`deop ${BOT1}`);
        }
        if (!rewardMsg.includes("reward ok")) {
          throw new Error(`/fugu reward failed: ${rewardMsg}`);
        }
        await ctx.sleep(300);

        // Non-OP /fugu mailbox raw -> OP only denial
        const rawLines = await collectChatCommand(bot1, "/fugu mailbox raw", 2_200);
        const rawJoined = rawLines.join(" | ");
        if (!rawLines.some((l) => l.includes("この操作は OP 専用です"))) {
          throw new Error(`non-OP /fugu mailbox raw did not deny: ${rawJoined}`);
        }
        if (rawLines.some((l) => l.includes("payload=") || l.includes("{"))) {
          throw new Error(`non-OP /fugu mailbox raw leaked payload: ${rawJoined}`);
        }

        // Non-OP /fugu claim nosave -> OP only denial (no internal tokens leaked)
        const nosaveLines = await collectChatCommand(bot1, "/fugu claim nosave", 2_200);
        const nosaveJoined = nosaveLines.join(" | ");
        if (!nosaveLines.some((l) => l.includes("この操作は OP 専用です"))) {
          throw new Error(`non-OP /fugu claim nosave did not deny: ${nosaveJoined}`);
        }
        if (nosaveLines.some((l) => l.includes("attempt=") || l.includes("saveObserved=") || l.includes("claimStatus="))) {
          throw new Error(`non-OP /fugu claim nosave leaked internal fields: ${nosaveJoined}`);
        }

        // /fugu mailbox -> human-readable Japanese list without raw JSON/payload
        const mailboxLines = await collectChatCommandUntil(
          bot1,
          "/fugu mailbox",
          (rows) => rows.some((l) => l.includes("受け取り: /fugu claim")),
          15_000,
          400
        );
        const mailboxJoined = mailboxLines.join(" | ");
        if (!mailboxLines.some((l) => l.includes("=== 郵便受け（未受取"))) {
          throw new Error(`unexpected /fugu mailbox header: ${mailboxJoined}`);
        }
        if (mailboxLines.some((l) => l.includes("{") || l.includes("payload="))) {
          throw new Error(`/fugu mailbox leaked raw JSON: ${mailboxJoined}`);
        }

        // /fugu claim -> human-readable summary in chat + claimStatus=CLAIMED saveObserved=true in server log
        const logPosBeforeClaim = ctx.log.length();
        const claimLines = await collectChatCommandUntil(
          bot1,
          "/fugu claim",
          (rows) => rows.some((l) => l.includes("件受け取りました")),
          20_000,
          500
        );
        const claimJoined = claimLines.join(" | ");
        if (claimLines.some((l) => l.includes("saveObserved=") || l.includes("claimStatus=") || l.includes("attempt="))) {
          throw new Error(`/fugu claim exposed internal diagnostic flags to chat: ${claimJoined}`);
        }
        const logClaim = await ctx.log.waitForSince(
          /mailbox claim player=fugubot1[^\r\n]*claimStatus=CLAIMED saveObserved=true/,
          15_000,
          logPosBeforeClaim
        );

        const shot = await capture(bot1, "b134-01-mailbox-ui-clean");
        await rcon(`clear ${BOT1}`);
        return `reward=${rewardKey}; raw/nosave=denied; claim="${clip(claimJoined, 90)}"; log="${clip(logClaim.text, 90)}"; ${shot}`;
      },
      120_000
    );

    // =========================================================================
    // Step 2: Core 3-System Resource Pack Coordinator (/fugu packs)
    // =========================================================================
    await ctx.step(
      "step2 core resource pack coordinator",
      async () => {
        const packLines = await collectChatCommandUntil(
          bot1,
          "/fugu packs",
          (rows) =>
            rows.some(
              (l) =>
                l.includes("再適用: /fugu packs apply") ||
                l.includes("登録されたリソースパックはありません")
            ),
          15_000,
          400
        );
        const joined = packLines.join(" | ");
        if (!packLines.some((l) => l.includes("=== リソースパック"))) {
          throw new Error(`/fugu packs missing registered pack header: ${joined}`);
        }
        if (
          !packLines.some(
            (l) => l.includes("gacha_tickets") || l.includes("soundboard") || l.includes("hunt_models")
          )
        ) {
          throw new Error(`/fugu packs missing expected coordinator keys: ${joined}`);
        }
        const shot = await capture(bot1, "b134-02-resource-packs");
        return `${clip(joined, 160)}; ${shot}`;
      },
      60_000
    );

    // =========================================================================
    // Step 3: Discord Hub /chatsound Persistence & /fugudiscord Identity Validation
    // =========================================================================
    await ctx.step(
      "step3 discord chatsound & identity validation",
      async () => {
        // Non-OP /fugudiscord identity inspect mc:not-a-uuid -> admin-only denial
        const nonAdminMsg = await playerCommand(
          bot1,
          "/fugudiscord identity inspect mc:not-a-uuid",
          (line) => line.includes("この操作は管理者専用です"),
          15_000
        );
        if (!nonAdminMsg.includes("この操作は管理者専用です")) {
          throw new Error(`unexpected non-OP /fugudiscord reply: ${nonAdminMsg}`);
        }

        // RCON (console admin) strict validation checks
        const inspectErr = await rcon("fugudiscord identity inspect mc:not-a-uuid");
        if (!inspectErr.includes("不正な Minecraft UUID です")) {
          throw new Error(`RCON inspect invalid UUID not rejected cleanly: ${inspectErr}`);
        }
        const rebindErr = await rcon("fugudiscord identity rebind mc:not-a-uuid bad person");
        if (!rebindErr.includes("不正な Minecraft UUID です")) {
          throw new Error(`RCON rebind invalid UUID not rejected cleanly: ${rebindErr}`);
        }
        const badPersonErr = await rcon(
          "fugudiscord identity rebind mc:00000000-0000-0000-0000-000000000001 bad!person"
        );
        if (!badPersonErr.includes("不正な personId です")) {
          throw new Error(`RCON rebind invalid personId not rejected cleanly: ${badPersonErr}`);
        }

        // /chatsound status -> off -> status -> discord -> status
        const stInitial = await playerCommand(
          bot1,
          "/chatsound status",
          (l) => l.includes("チャット着信音:"),
          15_000
        );
        const setOff = await playerCommand(
          bot1,
          "/chatsound off",
          (l) => l.includes("チャット着信音:"),
          15_000
        );
        if (!setOff.includes("チャット着信音: オフ")) {
          throw new Error(`/chatsound off unexpected: ${setOff}`);
        }
        const stOff = await playerCommand(
          bot1,
          "/chatsound status",
          (l) => l.includes("チャット着信音:"),
          15_000
        );
        if (!stOff.includes("チャット着信音: オフ")) {
          throw new Error(`/chatsound status after off unexpected: ${stOff}`);
        }

        const setDiscord = await playerCommand(
          bot1,
          "/chatsound discord",
          (l) => l.includes("チャット着信音:"),
          15_000
        );
        if (!setDiscord.includes("チャット着信音: Discord のみ")) {
          throw new Error(`/chatsound discord unexpected: ${setDiscord}`);
        }
        const stDiscord = await playerCommand(
          bot1,
          "/chatsound status",
          (l) => l.includes("チャット着信音:"),
          15_000
        );
        if (!stDiscord.includes("チャット着信音: Discord のみ")) {
          throw new Error(`/chatsound status after discord unexpected: ${stDiscord}`);
        }

        const shot = await capture(bot1, "b134-03-discord-chatsound");
        return `nonAdmin=denied; rcon=strict-rejected; chatsound: ${stInitial} -> ${stOff} -> ${stDiscord}; ${shot}`;
      },
      150_000
    );

    // =========================================================================
    // Step 4: Jukebox Non-MOD Read-Only / Fallback GUI & Command Smoke
    // =========================================================================
    await ctx.step(
      "step4 jukebox non-MOD read-only & fallback GUI",
      async () => {
        // /jb help smoke
        const helpLines = await collectChatCommand(bot1, "/jb", 2_200);
        const helpJoined = helpLines.join(" | ");
        if (!helpJoined.includes("[Jukebox]") || !helpJoined.includes("/jb add")) {
          throw new Error(`/jb help unexpected: ${helpJoined}`);
        }

        // /jb ui own fallback Chest GUI smoke
        const ownWin = await openWindowAfter(bot1, "/jb ui", "Jukebox — ライブラリ", 15_000);
        if (!ownWin.slots || ownWin.slots.length < 54) {
          throw new Error(`/jb ui unexpected slot count: ${ownWin.slots ? ownWin.slots.length : 0}`);
        }
        await closeGui(bot1);

        // Join fugubot2 to own a placed jukebox, then open it as non-MOD fugubot1 -> read-only
        let spot = null;
        for (const [x, y, z] of SPOTS) {
          const built = await preparePlatformAt(x, y, z);
          if (built.ok) {
            spot = built;
            break;
          }
        }
        if (!spot) throw new Error("no clear sky spot for b134 jukebox read-only test");
        platform = spot;
        forceload = { x1: spot.x1, z1: spot.z1, x2: spot.x2, z2: spot.z2 };
        jukeboxPos = { x: spot.x, y: spot.y, z: spot.z };

        await rcon(`deop ${BOT2}`);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        bot2.physicsEnabled = false;
        bot1.physicsEnabled = false;
        await rcon(`gamemode survival ${BOT2}`);
        await rcon(`effect clear ${BOT2}`);
        await rcon(`clear ${BOT2}`);
        await rcon(overworld(`setblock ${jukeboxPos.x} ${jukeboxPos.y} ${jukeboxPos.z} minecraft:jukebox`));

        await tpFacing(
          bot2,
          jukeboxPos.x + 2.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 0.5,
          jukeboxPos.z + 0.5
        );
        bot2.setControlState("sneak", true);
        await ctx.sleep(200);
        const bot2WinPending = waitWindow(bot2, 12_000);
        await writeBlockPlace(bot2, jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
        const bot2Win = await bot2WinPending;
        bot2.setControlState("sneak", false);
        if (!windowTitle(bot2Win).includes("Jukebox")) {
          throw new Error(`fugubot2 failed to open owner jukebox GUI: ${windowTitle(bot2Win)}`);
        }
        await closeGui(bot2);

        await tpFacing(
          bot1,
          jukeboxPos.x - 2.5,
          jukeboxPos.y,
          jukeboxPos.z + 0.5,
          jukeboxPos.x + 0.5,
          jukeboxPos.y + 0.5,
          jukeboxPos.z + 0.5
        );
        bot1.setControlState("sneak", true);
        await ctx.sleep(200);
        const guestWinPending = waitWindow(bot1, 12_000);
        await writeBlockPlace(bot1, jukeboxPos.x, jukeboxPos.y, jukeboxPos.z, 1, 0.5);
        const guestWin = await guestWinPending;
        bot1.setControlState("sneak", false);
        await ctx.sleep(250);

        const guestTitle = windowTitle(guestWin);
        if (!guestTitle.includes("聴取専用")) {
          throw new Error(`expected read-only jukebox GUI title for guest fugubot1, got: ${guestTitle}`);
        }
        if (!guestWin.slots[49] || guestWin.slots[49].name !== "oak_sign") {
          throw new Error(`expected slot 49 oak_sign read-only badge, got: ${guestWin.slots[49]?.name}`);
        }
        const readOnlyMsgFuture = ctx.bots.waitMessage(
          bot1,
          (line) => line.includes("このジュークボックスは聴取専用です"),
          10_000
        );
        await bot1.clickWindow(49, 0, 0);
        const readOnlyMsg = strip(await readOnlyMsgFuture);
        await ctx.sleep(200);
        const shot = await capture(bot1, "b134-04-jukebox-ux");
        await closeGui(bot1);

        await rcon(overworld(`setblock ${jukeboxPos.x} ${jukeboxPos.y} ${jukeboxPos.z} minecraft:air`));
        jukeboxPos = null;
        await rcon("jb admin cleanup");

        return `help+ui ok; guestTitle="${guestTitle}"; msg="${clip(readOnlyMsg, 80)}"; ${shot}`;
      },
      120_000
    );

    // =========================================================================
    // Step 5: MediaBridge /media status + Live MediaGateway /health & /v1/view 401
    // =========================================================================
    await ctx.step(
      "step5 media status & gateway /v1/view auth boundary",
      async () => {
        const gatewayUrl = resolveGatewayBaseUrl();
        const mediaLines = await collectChatCommandUntil(
          bot1,
          "/media status",
          (rows) => rows.some((l) => l.includes("gateway=")),
          15_000,
          300
        );
        const mediaJoined = mediaLines.join(" | ");
        if (!mediaJoined.includes("gateway=UP")) {
          throw new Error(`/media status did not report gateway=UP: ${mediaJoined}`);
        }

        const healthRes = await fetch(`${gatewayUrl}/health`, { signal: AbortSignal.timeout(5_000) });
        const healthBody = await healthRes.text();
        if (healthRes.status !== 200) {
          throw new Error(`gateway /health returned ${healthRes.status}: ${clip(healthBody, 180)}`);
        }
        let healthJson;
        try {
          healthJson = JSON.parse(healthBody);
        } catch {
          throw new Error(`gateway /health non-JSON: ${clip(healthBody, 180)}`);
        }
        if (healthJson.ok !== true) {
          throw new Error(`gateway /health ok!=true: ${clip(healthBody, 180)}`);
        }

        const viewUrl = `${gatewayUrl}/v1/view/00000000-0000-0000-0000-000000000001`;
        const viewRes = await fetch(viewUrl, { signal: AbortSignal.timeout(5_000) });
        const viewBody = await viewRes.text();
        if (viewRes.status !== 401) {
          throw new Error(`expected 401 from ${viewUrl} without token, got ${viewRes.status}: ${clip(viewBody, 180)}`);
        }

        const shot = await capture(bot1, "b134-05-media-gateway");
        return `/media status=UP; health=200; /v1/view(no token)=401; ${shot}`;
      },
      60_000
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
