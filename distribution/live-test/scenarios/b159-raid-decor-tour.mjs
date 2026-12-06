// B-159 3階層ダンジョン建築・装飾ツアー検証シナリオ
// Tier 2 (3F: 1F FACILITY / 2F ARCHIVE / 3F VAULT_FORGE) を生成し、
// ドアアーチ＆天井梁/シャンデリア・リフト鎖シャフト・2F古書庫(高層本棚＆紫絨毯＆魂シャンデリア)・
// 3Fボスアリーナ(4柱巨大柱頭＆天井八角形)・3F脱出ビーコンキャノピーを撮影して建築実在を証明する。

export const budgetMs = 5 * 60 * 1000;

const BOT1 = "fugubot1";
const SEED = 12345;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function parseRaidMap(lines) {
  const map = { floors: 0, floorSepX: 256, stride: 25, cells: [], elevators: [], extracts: [] };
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
    const ext = line.match(/extract=(-?\d+),(-?\d+),(-?\d+)\s+floor=(\d+)\s+id=([a-z0-9_]+)/i);
    if (ext) {
      map.extracts.push({
        x: Number(ext[1]),
        y: Number(ext[2]),
        z: Number(ext[3]),
        floor: Number(ext[4]),
        id: ext[5],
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

async function tpAndWait(ctx, bot, x, y, z) {
  await ctx.rcon.command(`execute in fugu_raid run tp ${BOT1} ${x.toFixed(2)} ${y.toFixed(2)} ${z.toFixed(2)}`);
  const deadline = Date.now() + 8000;
  while (Date.now() < deadline) {
    const p = bot.entity?.position;
    if (p && Math.hypot(p.x - x, p.z - z) <= 1.5 && Math.abs(p.y - y) <= 2.0) {
      await ctx.sleep(800);
      return;
    }
    await ctx.sleep(150);
  }
  const p = bot.entity?.position;
  throw new Error(`TP arrival timeout to (${x.toFixed(1)},${y.toFixed(1)},${z.toFixed(1)}), actual=(${p?.x?.toFixed(1)},${p?.y?.toFixed(1)},${p?.z?.toFixed(1)})`);
}

export async function run(ctx) {
  let bot1 = null;
  try {
    await ctx.step("setup-tier2-3floor-raid", async () => {
      bot1 = await ctx.bots.join(BOT1);
      await ctx.sleep(1500);
      await ctx.rcon.command(`op ${BOT1}`);
      await ctx.sleep(400);
      const funded = ctx.bots.waitMessage(bot1, (m) => strip(m).includes("asyncreward OK"), 12_000);
      bot1.chat("/fugu asyncreward 10000");
      await funded;
      await ctx.rcon.command(`effect give ${BOT1} minecraft:resistance 600 4 true`);
      await ctx.rcon.command(`effect give ${BOT1} minecraft:regeneration 600 2 true`);
      await ctx.rcon.command(`raid resetcd ${BOT1}`);
      await ctx.rcon.command(`raid end`);
      await ctx.sleep(1000);

      const started = ctx.bots.waitMessage(bot1, (m) => strip(m).includes("レイドラン開始"), 35_000);
      bot1.chat(`/raid start tier2 ${SEED}`);
      await started;
      await ctx.sleep(2500);
      return "tier2 started";
    }, 60_000);

    let raidMap = null;
    await ctx.step("parse-3floor-map", async () => {
      const collected = [];
      const handler = (json) => collected.push(json.toString());
      bot1.on("message", handler);
      try {
        bot1.chat("/raid map");
        const deadline = Date.now() + 10_000;
        while (Date.now() < deadline) {
          const parsed = parseRaidMap(collected);
          if (parsed.floors >= 3 && parsed.cells.length > 0 && parsed.elevators.length > 0 && parsed.extracts.length > 0) {
            await ctx.sleep(600);
            break;
          }
          await ctx.sleep(200);
        }
      } finally {
        bot1.off("message", handler);
      }
      raidMap = parseRaidMap(collected);
      if (raidMap.floors < 3 || raidMap.cells.length === 0 || raidMap.elevators.length === 0 || raidMap.extracts.length === 0) {
        throw new Error(`incomplete 3-floor map: floors=${raidMap.floors} cells=${raidMap.cells.length} elev=${raidMap.elevators.length} ext=${raidMap.extracts.length}`);
      }
      ctx.note(`3-floor map parsed: floors=${raidMap.floors} cells=${raidMap.cells.length}`);
      return `floors=${raidMap.floors} cells=${raidMap.cells.length}`;
    }, 25_000);

    await ctx.step("shot-1f-facility-arch-and-elevator", async () => {
      const ent = raidMap.cells.find((c) => c.floor === 0 && c.type === "ENTRANCE");
      if (!ent) throw new Error("1F ENTRANCE cell not found");
      const entC = cellCenter(raidMap, ent);
      const entV = linkVec(ent.links[0] || "E");
      // P0 軸上に 2m 下がり、接続ドアアーチ・シャンデリア・装飾柱を正面フレームに収める
      await tpAndWait(ctx, bot1, entC.x - entV.dx * 2.0, 64.5, entC.z - entV.dz * 2.0);
      await lookAtPoint(bot1, entC.x + entV.dx * 5.0, 67.3, entC.z + entV.dz * 5.0);
      await ctx.sleep(1000);
      await ctx.shot(bot1, "1f-facility-arch-chandelier");

      const elev = raidMap.elevators.find((e) => e.floor === 0);
      if (!elev) throw new Error("1F elevator not found");
      const elevCell = raidMap.cells.find((c) => c.floor === 0 && c.type === "ELEVATOR");
      const elevV = linkVec((elevCell && elevCell.links[0]) || "W");
      // 接続ドア側の P0 軸上に立ち、リフト床と ly=4..H 鎖シャフト＋発光天井枠を見上げる
      await tpAndWait(ctx, bot1, elev.x + 0.5 + elevV.dx * 3.2, 64.5, elev.z + 0.5 + elevV.dz * 3.2);
      await lookAtPoint(bot1, elev.x + 0.5, 68.4, elev.z + 0.5);
      await ctx.sleep(1000);
      await ctx.shot(bot1, "1f-elevator-chain-shaft");
      return "1F shots captured";
    }, 45_000);

    await ctx.step("shot-2f-archive-library", async () => {
      const floor2 = raidMap.cells.filter((c) => c.floor === 1);
      if (floor2.length === 0) throw new Error("2F cells not found");
      const arch =
        floor2.find((c) => c.template.includes("LIBRARY") || c.template.includes("READING")) ||
        floor2.filter((c) => c.type !== "ELEVATOR").sort((a, b) => b.w * b.d - a.w * a.d)[0] ||
        floor2[0];
      const ac = cellCenter(raidMap, arch);
      const av = linkVec(arch.links[0] || "E");
      // P0 軸上に立ち、古書庫の紫床インレイ・3段本棚＋上段棚・魂シャンデリアを水平〜微見上げで撮影
      await tpAndWait(ctx, bot1, ac.x + av.dx * 3.2, 64.5, ac.z + av.dz * 3.2);
      await lookAtPoint(bot1, ac.x - av.dx * 2.5 + av.dz * 1.2, 65.8, ac.z - av.dz * 2.5 - av.dx * 1.2);
      await ctx.sleep(1000);
      await ctx.shot(bot1, "2f-archive-library-decor");
      return `2F template=${arch.template || arch.type} size=${arch.w}x${arch.d}`;
    }, 35_000);

    await ctx.step("shot-3f-vault-boss-octagon-and-exit", async () => {
      const boss = raidMap.cells.find((c) => c.floor === 2 && c.type === "BOSS_ARENA");
      if (!boss) throw new Error("3F BOSS_ARENA cell not found");
      const bc = cellCenter(raidMap, boss);
      const bv = linkVec(boss.links[0] || "W");
      // ボスアリーナ(20x20x9)の P0 軸上 6.2m 位置から 4 柱・天井八角形・黒曜/金床を一望
      await tpAndWait(ctx, bot1, bc.x + bv.dx * 6.2, 64.5, bc.z + bv.dz * 6.2);
      await lookAtPoint(bot1, bc.x - bv.dx * 2.0, 70.6, bc.z - bv.dz * 2.0);
      await ctx.sleep(1000);
      await ctx.shot(bot1, "3f-vault-boss-capitals-octagon");

      // P0 軸上 2.5m 位置から北東柱の巨大階段柱頭(ly=7..8)＋壁接続フライングバットレスを近接見上げ撮影
      await tpAndWait(ctx, bot1, bc.x + 2.5, 64.5, bc.z);
      await lookAtPoint(bot1, bc.x + 5.8, 70.6, bc.z - 5.5);
      await ctx.sleep(1000);
      await ctx.shot(bot1, "3f-boss-pillar-capital-closeup");

      const ext = raidMap.extracts.find((e) => e.id === "primary") || raidMap.extracts[0];
      if (!ext) throw new Error("3F extract point not found");
      const extCell = raidMap.cells.find((c) => c.floor === ext.floor && c.type === "EXIT");
      const ev = linkVec((extCell && extCell.links[0]) || "W");
      // 脱出パッド床(シーランタン/エメラルド)と上部プリズマリンキャノピーを同時フレーミング
      await tpAndWait(ctx, bot1, ext.x + 0.5 + ev.dx * 2.8, 64.5, ext.z + 0.5 + ev.dz * 2.8);
      await lookAtPoint(bot1, ext.x + 0.5, 66.4, ext.z + 0.5);
      await ctx.sleep(1000);
      await ctx.shot(bot1, "3f-exit-beacon-canopy");
      return "3F shots captured";
    }, 55_000);
  } finally {
    try {
      await ctx.rcon.command("raid end");
    } catch {}
    try {
      await ctx.rcon.command(`effect clear ${BOT1}`);
    } catch {}
    try {
      await ctx.rcon.command(`raid resetcd ${BOT1}`);
    } catch {}
    try {
      await ctx.rcon.command(`deop ${BOT1}`);
    } catch {}
  }
}
