// B-173 Tier 4 深淵・第4ボス「ヴォイド・ソヴリン」・遭遇イベント(行商人/呪いの黄金箱/ミミック)・新戦術・MVP ライブ検証シナリオ

export const budgetMs = 7 * 60 * 1000;

const BOT1 = "fugubot1";
const SEED = 12345;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function itemBlob(item) {
  if (!item) return "";
  const parts = [item.name, textOf(item.displayName), textOf(item.customName), textOf(item.nbt)];
  if (item.components) parts.push(textOf(item.components));
  if (Array.isArray(item.lore)) parts.push(item.lore.map(textOf).join(" "));
  if (Array.isArray(item.customLore)) parts.push(item.customLore.map(textOf).join(" "));
  return strip(parts.join(" "));
}

function windowTitle(win) {
  const title = win && win.title;
  if (title == null) return "";
  if (typeof title === "string") return strip(title);
  let plain = "";
  try {
    plain = typeof title.toString === "function" ? title.toString() : "";
  } catch {}
  let json = "";
  try {
    json = JSON.stringify(title);
  } catch {}
  return strip(`${plain} ${json}`);
}

function parseRaidMap(lines) {
  const map = {
    floors: 0,
    floorSepX: 256,
    stride: 25,
    cells: [],
    elevators: [],
    chests: [],
    extracts: [],
    peddler: null,
    goldenChests: [],
  };
  for (const raw of lines) {
    const line = strip(raw).trim();
    const header = line.match(/floors=(\d+).*floorSepX=(\d+).*sizeRange=\d+-(\d+)/);
    if (header) {
      map.floors = Number(header[1]);
      map.floorSepX = Number(header[2]);
      map.stride = Number(header[3]);
      continue;
    }
    const cell = line.match(
      /floor=(\d+)\s+cell=(\d+),(\d+)\s+type=([A-Z_]+)\s+size=(\d+)x(\d+)\s+links=([A-Z,]*)(?:\s+theme=([A-Z_]+))?(?:\s+template=([A-Z0-9_]+))?/,
    );
    if (cell) {
      map.cells.push({
        floor: Number(cell[1]),
        x: Number(cell[2]),
        z: Number(cell[3]),
        type: cell[4],
        w: Number(cell[5]),
        d: Number(cell[6]),
        links: cell[7] ? cell[7].split(",").filter(Boolean) : [],
        theme: cell[8] || "",
        template: cell[9] || "",
      });
      continue;
    }
    const elev = line.match(/elevator=(-?\d+),(-?\d+),(-?\d+)\s+floor=(\d+)\s+up=(true|false)\s+down=(true|false)/);
    if (elev) {
      map.elevators.push({
        x: Number(elev[1]),
        y: Number(elev[2]),
        z: Number(elev[3]),
        floor: Number(elev[4]),
        up: elev[5] === "true",
        down: elev[6] === "true",
      });
      continue;
    }
    const gcEarly = line.match(/^golden_chest=(-?\d+),(-?\d+),(-?\d+)\s+floor=(\d+)\s+mimic=(true|false)\s+opened=(true|false)/);
    if (gcEarly) {
      map.goldenChests.push({
        x: Number(gcEarly[1]),
        y: Number(gcEarly[2]),
        z: Number(gcEarly[3]),
        floor: Number(gcEarly[4]),
        mimic: gcEarly[5] === "true",
        opened: gcEarly[6] === "true",
      });
      continue;
    }
    const chest = line.match(/^chest=(-?\d+),(-?\d+),(-?\d+)\s+floor=(\d+)(?:\s+tier=([A-Z0-9_]+))?/);
    if (chest) {
      map.chests.push({
        x: Number(chest[1]),
        y: Number(chest[2]),
        z: Number(chest[3]),
        floor: Number(chest[4]),
        tier: chest[5] || "NONE",
      });
      continue;
    }
    const ext = line.match(/extract=(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)\s+floor=(\d+)\s+id=([a-z0-9_]+)/i);
    if (ext) {
      map.extracts.push({
        x: Number(ext[1]),
        y: Number(ext[2]),
        z: Number(ext[3]),
        floor: Number(ext[4]),
        id: ext[5],
      });
      continue;
    }
    const ped = line.match(/peddler=(-?\d+),(-?\d+),(-?\d+)\s+floor=(\d+)/);
    if (ped) {
      map.peddler = {
        x: Number(ped[1]),
        y: Number(ped[2]),
        z: Number(ped[3]),
        floor: Number(ped[4]),
      };
      continue;
    }
    const gc = line.match(/golden_chest=(-?\d+),(-?\d+),(-?\d+)\s+floor=(\d+)\s+mimic=(true|false)\s+opened=(true|false)/);
    if (gc) {
      map.goldenChests.push({
        x: Number(gc[1]),
        y: Number(gc[2]),
        z: Number(gc[3]),
        floor: Number(gc[4]),
        mimic: gc[5] === "true",
        opened: gc[6] === "true",
      });
    }
  }
  return map;
}

function cellCenter(map, c) {
  const half = Math.floor(map.stride / 2);
  return {
    x: c.floor * map.floorSepX + c.x * map.stride + half + 0.5,
    z: c.z * map.stride + half + 0.5,
  };
}

function linkVec(link) {
  if (link === "N") return { dx: 0, dz: -1 };
  if (link === "S") return { dx: 0, dz: 1 };
  if (link === "E") return { dx: 1, dz: 0 };
  if (link === "W") return { dx: -1, dz: 0 };
  return { dx: 1, dz: 0 };
}

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

function findItems(bot, pred) {
  return (bot.inventory?.items() || []).filter((item) => item && pred(item));
}

function isAppraisedArtifact(item) {
  if (!item) return false;
  const blob = itemBlob(item);
  return blob.includes("artifact_id") || blob.includes("鑑定額");
}

function isSealedTome(item) {
  if (!item || item.name !== "enchanted_book") return false;
  const blob = itemBlob(item);
  return blob.includes("sealed_skill_tier") || blob.includes("スキル封印書");
}

function isTacticalKind(item, kind) {
  if (!item) return false;
  const blob = itemBlob(item);
  return blob.includes(kind);
}

async function lookAtPoint(bot, tx, ty, tz) {
  const pos = bot.entity.position;
  const dx = tx - pos.x;
  const dy = ty - (pos.y + 1.62);
  const dz = tz - pos.z;
  const yaw = Math.atan2(-dx, -dz);
  const horiz = Math.hypot(dx, dz);
  const pitch = Math.atan2(dy, Math.max(0.001, horiz));
  await bot.look(yaw, pitch, true);
}

function isClearSightBlock(bot, x, y, z) {
  const b = bot.blockAt(vec(bot, Math.floor(x), Math.floor(y), Math.floor(z)));
  if (!b) return false;
  return b.boundingBox === "empty" || b.name === "air" || b.name === "cave_air" || b.name === "void_air";
}

function isSolidFloorBlock(bot, x, y, z) {
  const b = bot.blockAt(vec(bot, Math.floor(x), Math.floor(y), Math.floor(z)));
  return Boolean(b && b.boundingBox === "block");
}

function hasClearLineOfSight(bot, camX, camY, camZ, tx, ty, tz) {
  const steps = 8;
  for (let i = 1; i < steps; i++) {
    const t = i / steps;
    const px = camX + (tx - camX) * t;
    const py = camY + (ty - camY) * t;
    const pz = camZ + (tz - camZ) * t;
    if (!isClearSightBlock(bot, px, py, pz)) return false;
  }
  return true;
}

function hasBlockingMobNear(bot, cx, cz, excludeEntityId = null, minDist = 2.2) {
  return Boolean(
    findNearbyEntity(bot, { x: cx, z: cz }, minDist, (e) => {
      if (excludeEntityId != null && e.id === excludeEntityId) return false;
      return e.type === "mob" || e.type === "hostile" || e.type === "passive";
    }),
  );
}

function findClearCameraPos(bot, tx, ty, tz, preferDx, preferDz, dists = [2.2, 1.8, 1.5, 2.8], excludeEntityId = null) {
  const dirs = [
    { dx: preferDx, dz: preferDz },
    { dx: -preferDx, dz: -preferDz },
    { dx: 1, dz: 0 },
    { dx: -1, dz: 0 },
    { dx: 0, dz: 1 },
    { dx: 0, dz: -1 },
    { dx: 0.707, dz: 0.707 },
    { dx: -0.707, dz: 0.707 },
    { dx: 0.707, dz: -0.707 },
    { dx: -0.707, dz: -0.707 },
  ];
  for (const avoidMobs of [true, false]) {
    for (const dist of dists) {
      for (const dir of dirs) {
        const len = Math.hypot(dir.dx, dir.dz);
        if (len < 0.01) continue;
        const cx = tx + (dir.dx / len) * dist;
        const cz = tz + (dir.dz / len) * dist;
        const fy = Math.floor(ty);
        if (!isSolidFloorBlock(bot, cx, fy - 1, cz)) continue;
        if (!isClearSightBlock(bot, cx, fy, cz) || !isClearSightBlock(bot, cx, fy + 1, cz)) continue;
        if (!hasClearLineOfSight(bot, cx, fy + 1.55, cz, tx, ty + 0.9, tz)) continue;
        if (avoidMobs && hasBlockingMobNear(bot, cx, cz, excludeEntityId, 2.2)) continue;
        return { x: cx, y: fy + 0.1, z: cz };
      }
    }
  }
  const len = Math.max(0.01, Math.hypot(preferDx, preferDz));
  return { x: tx + (preferDx / len) * dists[0], y: Math.floor(ty) + 0.1, z: tz + (preferDz / len) * dists[0] };
}

async function tpAndWait(ctx, bot, x, y, z) {
  await ctx.rcon.command(`execute in minecraft:fugu_raid run tp ${BOT1} ${x.toFixed(2)} ${y.toFixed(2)} ${z.toFixed(2)}`);
  const deadline = Date.now() + 9000;
  while (Date.now() < deadline) {
    const p = bot.entity?.position;
    if (p && Math.hypot(p.x - x, p.z - z) <= 2.0 && Math.abs(p.y - y) <= 2.5) {
      await ctx.sleep(600);
      return;
    }
    await ctx.sleep(150);
  }
  const p = bot.entity?.position;
  throw new Error(`TP arrival timeout to (${x.toFixed(1)},${y.toFixed(1)},${z.toFixed(1)}), actual=(${p?.x?.toFixed(1)},${p?.y?.toFixed(1)},${p?.z?.toFixed(1)})`);
}

async function closeIfOpen(bot, ctx) {
  if (bot && bot.currentWindow) {
    try {
      await bot.closeWindow(bot.currentWindow);
    } catch {}
    await ctx.sleep(250);
  }
}

function waitWindowTitle(bot, titleSub, ms = 12_000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      bot.removeListener("windowOpen", onOpen);
      reject(new Error(`window timeout waiting for '${titleSub}'`));
    }, ms);
    function onOpen(win) {
      const t = windowTitle(win);
      if (titleSub && !t.includes(titleSub)) return;
      clearTimeout(timer);
      bot.removeListener("windowOpen", onOpen);
      resolve(win);
    }
    bot.on("windowOpen", onOpen);
  });
}

async function until(ctx, label, pred, timeoutMs = 12_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const v = await pred();
    if (v) return v;
    await ctx.sleep(200);
  }
  throw new Error(`${label} timed out`);
}

function findNearbyEntity(bot, center, maxDist, matcher) {
  const list = Object.values(bot.entities || {}).filter((e) => {
    if (!e || e === bot.entity || !e.position) return false;
    if (center && Math.hypot(e.position.x - center.x, e.position.z - center.z) > maxDist) return false;
    return matcher(e);
  });
  if (!list.length) return null;
  if (!center) return list[0];
  list.sort((a, b) => Math.hypot(a.position.x - center.x, a.position.z - center.z) - Math.hypot(b.position.x - center.x, b.position.z - center.z));
  return list[0];
}

export async function run(ctx) {
  let bot1 = null;
  const allChat = [];
  const allUiText = [];
  let raidMap = null;

  function waitUiText(pred, timeoutMs = 12_000, mark = allUiText.length) {
    return until(
      ctx,
      "uiText match",
      () => allUiText.slice(mark).find((line) => pred(line)) || null,
      timeoutMs,
    );
  }

  try {
    // 1. 準備 & 4-Tier ロビー GUI 検証
    await ctx.step("setup-and-verify-4tier-lobby-gui", async () => {
      bot1 = await ctx.bots.join(BOT1, 90_000);
      bot1.on("messagestr", (msg) => {
        const s = strip(msg);
        allChat.push(s);
        allUiText.push(s);
      });
      bot1.on("message", (json) => {
        const s = strip(typeof json === "string" ? json : json?.toString?.() ?? "");
        if (s) allUiText.push(s);
      });
      bot1._client?.on("action_bar", (pkt) => {
        const s = strip(textOf(pkt?.text ?? pkt));
        if (s) allUiText.push(s);
      });
      await ctx.sleep(1200);
      await ctx.rcon.command(`op ${BOT1}`);
      await ctx.rcon.command(`gamemode survival ${BOT1}`);
      await ctx.rcon.command(`clear ${BOT1}`);
      await ctx.rcon.command(`effect clear ${BOT1}`);
      await ctx.rcon.command(`effect give ${BOT1} minecraft:resistance 600 4 true`);
      await ctx.rcon.command(`effect give ${BOT1} minecraft:regeneration 600 2 true`);
      await ctx.rcon.command(`item replace entity ${BOT1} hotbar.0 with minecraft:diamond_sword`);
      await ctx.rcon.command(`raid end`);
      await ctx.rcon.command(`raid resetcd ${BOT1}`);
      await ctx.sleep(500);

      const funded = ctx.bots.waitMessage(bot1, (m) => strip(m).toLowerCase().includes("asyncreward ok"), 15_000);
      bot1.chat("/fugu asyncreward 100000");
      await funded;
      await ctx.sleep(500);

      // /raid で 4-Tier ロビー GUI を開き、slots 10, 12, 14, 16 を検証
      const lobbyP = waitWindowTitle(bot1, "ふぐレイド ロビー", 15_000);
      bot1.chat("/raid");
      const lobbyWin = await lobbyP;
      await ctx.sleep(300);
      const s10 = lobbyWin.slots[10];
      const s12 = lobbyWin.slots[12];
      const s14 = lobbyWin.slots[14];
      const s16 = lobbyWin.slots[16];
      if (!s10 || s10.name !== "iron_sword") throw new Error(`slot 10 not iron_sword: ${s10?.name}`);
      if (!s12 || s12.name !== "diamond_sword") throw new Error(`slot 12 not diamond_sword: ${s12?.name}`);
      if (!s14 || s14.name !== "netherite_sword") throw new Error(`slot 14 not netherite_sword: ${s14?.name}`);
      if (!s16 || s16.name !== "nether_star") throw new Error(`slot 16 not nether_star: ${s16?.name}`);
      const t4Blob = itemBlob(s16);
      if (!t4Blob.includes("深淵") || !t4Blob.includes("35,000") || !t4Blob.includes("ヴォイド・ソヴリン")) {
        throw new Error(`Tier 4 lobby card lore mismatch: ${t4Blob}`);
      }
      await closeIfOpen(bot1, ctx);
      return "4-Tier Lobby GUI slots(10,12,14,16) verified";
    }, 90_000);

    // 2. Tier 4 深淵 4F ダンジョン開始 & /raid map 遭遇検証
    await ctx.step("start-tier4-abyss-and-verify-4f-map", async () => {
      const started = ctx.bots.waitMessage(bot1, (m) => strip(m).includes("レイドラン開始"), 60_000);
      bot1.chat(`/raid start tier4 ${SEED}`);
      await started;
      await ctx.sleep(2500);

      const mark = allChat.length;
      bot1.chat("/raid map");
      try {
        await until(
          ctx,
          "4F raid map with encounters",
          () => {
            const p = parseRaidMap(allChat.slice(mark));
            return p.floors === 4 && p.peddler !== null && p.goldenChests.length >= 1 && p.extracts.length >= 1;
          },
          15_000,
        );
      } catch (err) {
        const slice = allChat.slice(mark);
        const p = parseRaidMap(slice);
        throw new Error(
          `${err.message} | lines=${slice.length} floors=${p.floors} cells=${p.cells.length} extracts=${p.extracts.length} peddler=${JSON.stringify(p.peddler)} golden=${p.goldenChests.length} head=${JSON.stringify(slice.slice(0, 3))} tail=${JSON.stringify(slice.slice(-6))}`,
        );
      }
      await ctx.sleep(500);
      raidMap = parseRaidMap(allChat.slice(mark));
      const f4Cells = raidMap.cells.filter((c) => c.floor === 3);
      if (f4Cells.length === 0) throw new Error("4F cells missing");
      if (!f4Cells.every((c) => c.theme === "ABYSS_SANCTUM")) {
        throw new Error(`4F theme mismatch: ${f4Cells.map((c) => c.theme).join(",")}`);
      }
      const bossCell = f4Cells.find((c) => c.type === "BOSS_ARENA");
      if (!bossCell || bossCell.template !== "ABYSS_BOSS_ARENA") {
        throw new Error(`4F ABYSS_BOSS_ARENA missing: ${JSON.stringify(bossCell)}`);
      }

      const statusLine = ctx.bots.waitMessage(bot1, (m) => strip(m).includes("templates="), 10_000);
      bot1.chat("/raid status");
      const statusText = strip(await statusLine);
      if (!statusText.includes("/53")) {
        throw new Error(`expected catalog /53 in status, got: ${statusText}`);
      }
      // Prismarine WebGL viewer を 1F 入口で事前ウォームアップし、以降の 4F / 遭遇撮影で未メッシュ空色(#ADD8E6)が出ない状態にする
      await ctx.shot(bot1, "00-tier4-1f-entrance-warmup");
      await ctx.sleep(1500);
      ctx.note(`Tier4 4F map OK: cells=${raidMap.cells.length} f4=${f4Cells.length} peddler=F${raidMap.peddler.floor + 1} golden=${raidMap.goldenChests.length}`);
      return `floors=4 f4Cells=${f4Cells.length} golden=${raidMap.goldenChests.length}`;
    }, 90_000);

    // 3. 迷宮の行商人 GUI・物々交換・新戦術 & 呪いの黄金箱 検証
    await ctx.step("verify-peddler-barter-tactical-and-golden-chest", async () => {
      // まず未抽出のお宝を 1〜2 点回収（通常宝箱から）
      const nonGoldenChests = raidMap.chests.filter(
        (c) => !raidMap.goldenChests.some((g) => g.x === c.x && g.y === c.y && g.z === c.z),
      );
      for (const spec of nonGoldenChests.slice(0, 8)) {
        if (findItems(bot1, isAppraisedArtifact).length >= 2) break;
        await tpAndWait(ctx, bot1, spec.x + 0.5, spec.y + 1, spec.z + 0.5);
        const chestBlock = bot1.blockAt(vec(bot1, spec.x, spec.y, spec.z));
        if (!chestBlock) continue;
        try {
          const win = await bot1.openContainer(chestBlock);
          await ctx.sleep(250);
          const artSlots = (win.slots || []).slice(0, 27).filter((s) => isAppraisedArtifact(s));
          for (const slot of artSlots) {
            await win.withdraw(slot.type, null, slot.count);
            await ctx.sleep(150);
          }
          await win.close();
          await ctx.sleep(250);
        } catch {
          await closeIfOpen(bot1, ctx);
        }
      }
      const artCount = findItems(bot1, isAppraisedArtifact).length;
      if (artCount < 1) throw new Error("failed to loot any unextracted artifact from dungeon chests");

      // 迷宮の行商人へ移動して撮影＆右クリック GUI 検証 (P0-1 実機証明)
      const ped = raidMap.peddler;
      const pedCell = raidMap.cells.find(
        (c) =>
          c.floor === ped.floor &&
          Math.abs(cellCenter(raidMap, c).x - ped.x) <= raidMap.stride / 2 &&
          Math.abs(cellCenter(raidMap, c).z - ped.z) <= raidMap.stride / 2,
      );
      const pv = linkVec((pedCell && pedCell.links[0]) || "E");
      await ctx.rcon.command(`gamemode creative ${BOT1}`);
      await tpAndWait(ctx, bot1, ped.x + 0.5 + pv.dx * 2.2, ped.y + 0.2, ped.z + 0.5 + pv.dz * 2.2);
      const traderEntity = await until(
        ctx,
        "WanderingTrader peddler entity",
        () =>
          findNearbyEntity(bot1, { x: ped.x + 0.5, z: ped.z + 0.5 }, 10, (e) => {
            const n = String(e.name || "").toLowerCase();
            return n.includes("wandering_trader");
          }),
        10_000,
      );
      const pedCam = findClearCameraPos(
        bot1,
        traderEntity.position.x,
        traderEntity.position.y,
        traderEntity.position.z,
        pv.dx,
        pv.dz,
        [2.6, 2.2, 3.0, 1.9],
        traderEntity.id,
      );
      await tpAndWait(ctx, bot1, pedCam.x, pedCam.y, pedCam.z);
      await lookAtPoint(bot1, traderEntity.position.x, traderEntity.position.y + 1.15, traderEntity.position.z);
      await ctx.sleep(3200);
      await lookAtPoint(bot1, traderEntity.position.x, traderEntity.position.y + 1.15, traderEntity.position.z);
      await ctx.sleep(300);
      await ctx.shot(bot1, "01-peddler-npc");
      await ctx.rcon.command(`gamemode survival ${BOT1}`);
      await ctx.sleep(250);
      const chatMarkBeforePeddler = allChat.length;
      const pedGuiPromise = waitWindowTitle(bot1, "迷宮の行商人", 10_000);
      await bot1.activateEntity(traderEntity);
      const pedWin = await pedGuiPromise;
      await ctx.sleep(300);
      const recentPedChat = allChat.slice(chatMarkBeforePeddler).join(" | ");
      if (recentPedChat.includes("エンティティ格納") || recentPedChat.includes("外部ストレージ")) {
        throw new Error(`RaidSessionGuardListener leaked denial on Peddler: ${recentPedChat}`);
      }
      if (!pedWin.slots[10] || !pedWin.slots[12] || !pedWin.slots[14] || !pedWin.slots[16]) {
        throw new Error("Peddler GUI missing one of slots 10/12/14/16");
      }
      // slot 10 (戦術パック: 回復キットx2 + スモークボムx1, >= ¥1,000) を交換
      const barterMsg = ctx.bots.waitMessage(bot1, (m) => strip(m).includes("[迷宮の行商人]"), 10_000);
      await bot1.clickWindow(10, 0, 0);
      await barterMsg;
      await closeIfOpen(bot1, ctx);
      await ctx.sleep(300);

      // スモークボム発動確認
      const smoke = findItems(bot1, (s) => isTacticalKind(s, "smoke_bomb") || itemBlob(s).includes("スモークボム"))[0];
      if (!smoke) throw new Error("smoke_bomb not received from Peddler tactical pack");
      await bot1.equip(smoke, "hand");
      await bot1.look(0, 0.8, true);
      await ctx.sleep(200);
      bot1.activateItem();
      await until(
        ctx,
        "smoke bomb consumed",
        () => findItems(bot1, (s) => isTacticalKind(s, "smoke_bomb") || itemBlob(s).includes("スモークボム")).length === 0,
        8_000,
      );

      // 呪いの黄金箱へ移動・撮影＆初開封検証（大当たり＋ミミック両方存在すれば両方検証）
      const goldenResults = [];
      let mimicShotTaken = false;
      for (let gi = 0; gi < raidMap.goldenChests.length; gi++) {
        const gc = raidMap.goldenChests[gi];
        await tpAndWait(ctx, bot1, gc.x + 0.5, gc.y + 1.0, gc.z + 0.5);
        const gcBlock = bot1.blockAt(vec(bot1, gc.x, gc.y, gc.z));
        if (!gcBlock) throw new Error(`golden chest block not loaded at ${gc.x},${gc.y},${gc.z}`);
        const uiMark = allUiText.length;
        if (gc.mimic) {
          await bot1.lookAt(vec(bot1, gc.x + 0.5, gc.y + 0.5, gc.z + 0.5), true);
          await bot1.activateBlock(gcBlock);
          const mimicEntity = await until(
            ctx,
            "Treasure Mimic PiglinBrute spawn",
            () =>
              findNearbyEntity(bot1, { x: gc.x + 0.5, z: gc.z + 0.5 }, 16, (e) =>
                String(e.name || "").toLowerCase().includes("piglin_brute"),
              ),
            10_000,
          );
          if (!mimicShotTaken) {
            // Prismarine WebGL は Chest BlockEntity を描画しないため、呪いの黄金箱から出現したトレジャー・ミミック(PiglinBrute)をクリアに撮影
            await ctx.rcon.command(`gamemode creative ${BOT1}`);
            const gcCell = raidMap.cells.find(
              (c) =>
                c.floor === gc.floor &&
                Math.abs(cellCenter(raidMap, c).x - gc.x) <= raidMap.stride / 2 &&
                Math.abs(cellCenter(raidMap, c).z - gc.z) <= raidMap.stride / 2,
            );
            const center = gcCell ? cellCenter(raidMap, gcCell) : { x: gc.x + 2.0, z: gc.z + 2.0 };
            const dx = center.x - mimicEntity.position.x;
            const dz = center.z - mimicEntity.position.z;
            const mimicCam = findClearCameraPos(
              bot1,
              mimicEntity.position.x,
              mimicEntity.position.y,
              mimicEntity.position.z,
              dx,
              dz,
              [3.2, 2.6, 3.8, 2.2],
              mimicEntity.id,
            );
            await tpAndWait(ctx, bot1, mimicCam.x, mimicCam.y, mimicCam.z);
            await ctx.sleep(2400);
            const liveMimic =
              findNearbyEntity(bot1, { x: gc.x + 0.5, z: gc.z + 0.5 }, 16, (e) =>
                String(e.name || "").toLowerCase().includes("piglin_brute"),
              ) || mimicEntity;
            await lookAtPoint(bot1, liveMimic.position.x, liveMimic.position.y + 1.05, liveMimic.position.z);
            await ctx.sleep(300);
            await ctx.shot(bot1, "02-treasure-mimic-encounter");
            await ctx.rcon.command(`gamemode survival ${BOT1}`);
            await ctx.sleep(250);
            mimicShotTaken = true;
          }
          await ctx.rcon.command(`effect give ${BOT1} minecraft:strength 120 100 true`);
          bot1.setQuickBarSlot(0);
          for (let i = 0; i < 30; i++) {
            const mimic = findNearbyEntity(bot1, { x: gc.x + 0.5, z: gc.z + 0.5 }, 16, (e) =>
              String(e.name || "").toLowerCase().includes("piglin_brute"),
            );
            if (!mimic) break;
            await tpAndWait(ctx, bot1, mimic.position.x + 1.1, mimic.position.y, mimic.position.z + 0.5);
            const mNow = findNearbyEntity(bot1, { x: gc.x + 0.5, z: gc.z + 0.5 }, 16, (e) =>
              String(e.name || "").toLowerCase().includes("piglin_brute"),
            ) || mimic;
            await bot1.lookAt(mNow.position.offset(0, 1.0, 0), true);
            bot1.attack(mNow);
            await ctx.sleep(450);
          }
          await until(
            ctx,
            "Mimic defeated",
            () =>
              !findNearbyEntity(bot1, { x: gc.x + 0.5, z: gc.z + 0.5 }, 16, (e) =>
                String(e.name || "").toLowerCase().includes("piglin_brute"),
              ),
            10_000,
          );
          goldenResults.push("MIMIC_SLAIN");
        } else {
          const gcWin = await bot1.openContainer(gcBlock);
          await ctx.sleep(350);
          const chestItems = (gcWin.slots || []).slice(0, 27).filter(Boolean);
          const hasArt = chestItems.some((s) => isAppraisedArtifact(s));
          await gcWin.close();
          if (!hasArt) throw new Error("Jackpot golden chest missing appraised artifact");
          goldenResults.push("JACKPOT");
        }
      }
      return `peddlerBarter=OK smokeBomb=OK goldenChests=[${goldenResults.join(",")}]`;
    }, 120_000);

    // 4. 4F 深淵聖域ツアー撮影 & 第4ボス「ヴォイド・ソヴリン」討伐 & 2x封印書・MVP 確認
    await ctx.step("tour-4f-abyss-sanctum-and-slay-void-sovereign", async () => {
      // ツアー撮影中のみ creative にして近接 Mob / ボスのカメラ突撃を防止（討伐前に survival へ戻す）
      await ctx.rcon.command(`gamemode creative ${BOT1}`);
      const f4NonBoss = raidMap.cells.filter((c) => c.floor === 3 && c.type !== "BOSS_ARENA" && c.type !== "ELEVATOR");
      const sampleRoom = f4NonBoss.sort((a, b) => b.w * b.d - a.w * a.d)[0] || raidMap.cells.find((c) => c.floor === 3);
      const sc = cellCenter(raidMap, sampleRoom);
      const sv = linkVec(sampleRoom.links[0] || "E");
      await tpAndWait(ctx, bot1, sc.x + sv.dx * 3.0, 64.5, sc.z + sv.dz * 3.0);
      await ctx.sleep(500);
      const roomCam = findClearCameraPos(bot1, sc.x, 64.5, sc.z, sv.dx, sv.dz, [4.2, 3.4, 2.8, 5.0]);
      await tpAndWait(ctx, bot1, roomCam.x, roomCam.y, roomCam.z);
      await lookAtPoint(bot1, sc.x, 65.8, sc.z);
      await ctx.sleep(2800);
      await lookAtPoint(bot1, sc.x, 65.8, sc.z);
      await ctx.sleep(300);
      await ctx.shot(bot1, "03-4f-abyss-sanctum-room");

      const f4Exit = raidMap.extracts.find((e) => e.floor === 3) || raidMap.extracts[0];
      if (f4Exit) {
        const exitCell = raidMap.cells.find((c) => c.floor === f4Exit.floor && c.type === "EXIT");
        const ev = linkVec((exitCell && exitCell.links[0]) || "W");
        await tpAndWait(ctx, bot1, f4Exit.x + 0.5 + ev.dx * 2.8, 64.5, f4Exit.z + 0.5 + ev.dz * 2.8);
        await ctx.sleep(400);
        const exitCam = findClearCameraPos(bot1, f4Exit.x + 0.5, 64.5, f4Exit.z + 0.5, ev.dx, ev.dz, [3.4, 2.8, 4.0, 2.2]);
        await tpAndWait(ctx, bot1, exitCam.x, exitCam.y, exitCam.z);
        await lookAtPoint(bot1, f4Exit.x + 0.5, 66.0, f4Exit.z + 0.5);
        await ctx.sleep(2200);
        await lookAtPoint(bot1, f4Exit.x + 0.5, 66.0, f4Exit.z + 0.5);
        await ctx.sleep(300);
        await ctx.shot(bot1, "04-4f-abyss-exit");
      }

      // 4F ボスアリーナ (ABYSS_BOSS_ARENA) 撮影 & ヴォイド・ソヴリン討伐
      const bossCell = raidMap.cells.find((c) => c.floor === 3 && c.type === "BOSS_ARENA");
      const bc = cellCenter(raidMap, bossCell);
      const bv = linkVec(bossCell.links[0] || "W");
      await tpAndWait(ctx, bot1, bc.x + bv.dx * 6.0, 64.5, bc.z + bv.dz * 6.0);
      const boss = await until(
        ctx,
        "Void Sovereign boss visible",
        () =>
          findNearbyEntity(bot1, bc, 16, (e) => {
            const n = String(e.name || "").toLowerCase();
            const d = strip(textOf(e.displayName || e.metadata || ""));
            return n === "wither_skeleton" || d.includes("ヴォイド・ソヴリン");
          }),
        12_000,
      );
      // ヴォイド・ソヴリン本体と 4F 深淵アリーナ建築（紫柱・床・天井）の両方を水平フレーミング
      const bossCam = findClearCameraPos(
        bot1,
        boss.position.x,
        boss.position.y,
        boss.position.z,
        bv.dx,
        bv.dz,
        [5.2, 4.5, 6.0, 3.8],
        boss.id,
      );
      await tpAndWait(ctx, bot1, bossCam.x, bossCam.y, bossCam.z);
      await ctx.sleep(2500);
      const liveBoss = findNearbyEntity(bot1, bc, 18, (e) => {
        const n = String(e.name || "").toLowerCase();
        const d = strip(textOf(e.displayName || e.metadata || ""));
        return n === "wither_skeleton" || d.includes("ヴォイド・ソヴリン");
      }) || boss;
      await lookAtPoint(bot1, liveBoss.position.x, liveBoss.position.y + 1.45, liveBoss.position.z);
      await ctx.sleep(300);
      await ctx.shot(bot1, "05-4f-void-sovereign-arena");
      await ctx.rcon.command(`gamemode survival ${BOT1}`);
      await ctx.sleep(250);

      await ctx.rcon.command(`effect give ${BOT1} minecraft:strength 120 250 true`);
      bot1.setQuickBarSlot(0);
      const bossKillMark = allUiText.length;
      for (let i = 0; i < 65; i++) {
        if (findItems(bot1, isSealedTome).length >= 2) break;
        // Phase 2 深淵水晶柱 (Blaze) が出現したら優先破壊してブレイク窓を発動
        const pillar = findNearbyEntity(bot1, bc, 18, (e) => String(e.name || "").toLowerCase() === "blaze");
        const target =
          pillar ||
          findNearbyEntity(bot1, bc, 18, (e) => strip(textOf(e.displayName || e.metadata || "")).includes("ヴォイド・ソヴリン")) ||
          findNearbyEntity(bot1, bc, 18, (e) => String(e.name || "").toLowerCase() === "wither_skeleton");
        if (!target) break;
        const dx = bc.x - target.position.x;
        const dz = bc.z - target.position.z;
        const len = Math.max(0.2, Math.hypot(dx, dz));
        await tpAndWait(ctx, bot1, target.position.x + (dx / len) * 1.5, target.position.y, target.position.z + (dz / len) * 1.5);
        await bot1.lookAt(target.position.offset(0, 1.3, 0), true);
        bot1.attack(target);
        await ctx.sleep(450);
      }
      await waitUiText(
        (m) => m.includes("ヴォイド・ソヴリン を討伐しました") || m.includes("秘伝スキル封印書"),
        15_000,
        bossKillMark,
      );
      await until(ctx, "2x sealed tomes from Tier 4 boss", () => findItems(bot1, isSealedTome).length >= 2, 10_000);
      return `boss=VOID_SOVEREIGN_SLAIN tomes=${findItems(bot1, isSealedTome).length}`;
    }, 120_000);

    // 5. ラン終了・MVP 表示・エンティティ完全清掃検証
    await ctx.step("end-run-verify-mvp-and-zero-residue", async () => {
      const mvpWait = ctx.bots.waitMessage(bot1, (m) => strip(m).includes("MVP") || strip(m).includes("与ダメージ"), 15_000);
      await ctx.rcon.command("raid end");
      await mvpWait;
      await ctx.sleep(1000);

      const encLeft = strip(await ctx.rcon.command("execute in minecraft:fugu_raid if entity @e[tag=fugu_raid_encounter]"));
      const mobLeft = strip(await ctx.rcon.command("execute in minecraft:fugu_raid if entity @e[tag=fugu_raid_mob]"));
      const decorLeft = strip(await ctx.rcon.command("execute in minecraft:fugu_raid if entity @e[tag=fugu_raid_decor]"));
      if (encLeft.includes("passed") || mobLeft.includes("passed") || decorLeft.includes("passed")) {
        throw new Error(`residual entities after /raid end: enc=${encLeft} mob=${mobLeft} decor=${decorLeft}`);
      }
      return "mvp=OK residualEntities=0";
    }, 45_000);
  } finally {
    try {
      await ctx.rcon.command("raid end");
      await ctx.rcon.command(`raid resetcd ${BOT1}`);
      await ctx.rcon.command(`effect clear ${BOT1}`);
      await ctx.rcon.command(`clear ${BOT1}`);
      await ctx.rcon.command(`deop ${BOT1}`);
    } catch {}
  }
}
