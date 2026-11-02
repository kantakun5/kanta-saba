// B-110d-2: sign-shop public browse/search and sold-out notifications.
// Owner = fugubot1, buyer = fugubot2. The shop has 1 diamond at 1.00 coin.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const OWNER = "fugubot1";
const BUYER = "fugubot2";
const COMMAND_GAP_MS = 11_000;
const SPOTS = [
  [32000, 200, 32000],
  [32000, 160, 32000],
  [33000, 200, 33000],
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

function passed(reply) {
  return /passed|成功/i.test(strip(reply));
}

export async function run(ctx) {
  let owner = null;
  let buyer = null;
  let platform = null;
  let forceload = null;
  let chest = null;
  let shopId = "";
  let lastCmd = 0;

  async function pause() {
    const wait = lastCmd + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd = Date.now();
  }

  async function command(bot, text, pred, timeout = 20_000) {
    await pause();
    const heard = ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout);
    bot.chat(text);
    return strip(await heard);
  }

  async function until(label, pred, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const value = pred();
      if (value) return value;
      await ctx.sleep(200);
    }
    throw new Error(`${label} timed out`);
  }

  async function waitPos(bot, x, y, z) {
    const deadline = Date.now() + 15_000;
    while (Date.now() < deadline) {
      const pos = bot.entity && bot.entity.position;
      if (pos && Math.abs(pos.x - x) < 3 && Math.abs(pos.y - y) < 5 && Math.abs(pos.z - z) < 3) return;
      await ctx.sleep(200);
    }
    throw new Error(`${bot.username} did not arrive near ${x} ${y} ${z}`);
  }

  async function leftClick(bot, block, mode) {
    await bot.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
    await ctx.sleep(250);
    if (mode === "dig") {
      let digError = "";
      const digging = bot.dig(block, true).catch((err) => {
        digError = err && err.message ? err.message : String(err);
      });
      await ctx.sleep(250);
      try {
        bot.stopDigging();
      } catch (err) {
        digError = digError || err.message;
      }
      await Promise.race([digging, ctx.sleep(800)]);
      if (digError) ctx.note(`dig ${bot.username}: ${digError}`);
      return;
    }
    const sequence = ((bot._shopDigSeq || 0) + 1) & 65535;
    bot._shopDigSeq = sequence;
    try {
      bot.swingArm();
    } catch (err) {
      ctx.note(`swing ${bot.username}: ${err.message}`);
    }
    try {
      bot._client.write("block_dig", {
        status: 0,
        location: block.position,
        face: 1,
        sequence,
      });
      bot._client.write("block_dig", {
        status: 1,
        location: block.position,
        face: 1,
        sequence,
      });
    } catch (err) {
      ctx.note(`block_dig ${bot.username}: ${err.message}`);
    }
  }

  function shopsFile() {
    return path.join(process.env.FUGU_SERVER, "plugins", "FuguSignShop", "shops.yml");
  }

  function soldOutFlag(id) {
    const text = fs.readFileSync(shopsFile(), "utf8");
    const lines = text.split(/\r?\n/);
    let inShop = false;
    for (const line of lines) {
      if (line.trim() === `${id}:`) {
        inShop = true;
        continue;
      }
      if (inShop && /^  \S/.test(line) && !line.startsWith("    ")) {
        break;
      }
      if (inShop && line.includes("soldOutNotified:")) {
        return line.includes("true");
      }
    }
    return false;
  }

  async function restock() {
    const out = await ctx.rcon.command(
      `item replace block ${chest.x} ${chest.y} ${chest.z} container.0 with minecraft:diamond 1`
    );
    const check = await ctx.rcon.command(
      `execute in minecraft:overworld if items block ${chest.x} ${chest.y} ${chest.z} container.0 minecraft:diamond`
    );
    if (!passed(check)) throw new Error(`restock failed: ${out} | ${check}`);
  }

  async function positionBuyer() {
    const bx = chest.x - 2.5;
    const bz = chest.z + 0.5;
    await ctx.rcon.command(
      `execute in minecraft:overworld run tp ${BUYER} ${bx} ${chest.y} ${bz}`
    );
    await waitPos(buyer, bx, chest.y, bz);
    await buyer.lookAt(vec(buyer, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
    await ctx.sleep(300);
  }

  async function buyOnce(label) {
    const buyerLines = [];
    const ownerLines = [];
    const onBuyer = (msg) => buyerLines.push(strip(msg));
    const onOwner = (msg) => ownerLines.push(strip(msg));
    buyer.on("messagestr", onBuyer);
    owner.on("messagestr", onOwner);
    try {
      await positionBuyer();
      const block = await until(
        "shop chest",
        () => {
          const found = buyer.blockAt(vec(buyer, chest.x, chest.y, chest.z));
          return found && found.name.includes("chest") ? found : null;
        },
        10_000
      );
      await leftClick(buyer, block, "packet");
      const purchase =
        await until(
          `${label} purchase`,
          () => buyerLines.find((line) => line.includes("購入:") || /在庫がありません|残高が足りません|購入できません/.test(line)),
          15_000
        ).catch(async () => {
          await leftClick(buyer, block, "dig");
          return until(
            `${label} purchase retry`,
            () =>
              buyerLines.find(
                (line) => line.includes("購入:") || /在庫がありません|残高が足りません|購入できません/.test(line)
              ),
            15_000
          );
        });
      if (!purchase.includes("購入:")) throw new Error(`${label}: ${purchase}`);
      const notice = await until(
        `${label} owner notice`,
        () => ownerLines.find((line) => line.includes("看板店が売り切れです")),
        15_000
      );
      return { purchase, notice };
    } finally {
      buyer.removeListener("messagestr", onBuyer);
      owner.removeListener("messagestr", onOwner);
    }
  }

  try {
    await ctx.step(
      "join and fund",
      async () => {
        owner = await ctx.bots.join(OWNER, 90_000);
        buyer = await ctx.bots.join(BUYER, 90_000);
        owner.physicsEnabled = false;
        buyer.physicsEnabled = false;
        for (const name of [OWNER, BUYER]) {
          await ctx.rcon.command(`gamemode survival ${name}`);
          await ctx.rcon.command(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          await ctx.rcon.command(`effect give ${name} minecraft:resistance 1000000 4 true`);
          const granted = strip(await ctx.rcon.command(`fugujobs grant ${name} 100`));
          if (!granted.includes("通します") && !granted.includes(name)) {
            throw new Error(`grant refused ${name}: ${granted}`);
          }
        }
        return "both bots joined";
      },
      180_000
    );

    await ctx.step(
      "build shop platform",
      async () => {
        let spot = null;
        for (const [x, y, z] of SPOTS) {
          await ctx.rcon.command(`execute in minecraft:overworld run forceload add ${x} ${z}`);
          forceload = { x, z };
          await ctx.sleep(400);
          const below = strip(
            await ctx.rcon.command(
              `execute in minecraft:overworld if block ${x} ${y - 1} ${z} minecraft:air`
            )
          );
          const feet = strip(
            await ctx.rcon.command(
              `execute in minecraft:overworld if block ${x} ${y} ${z} minecraft:air`
            )
          );
          if (passed(below) && passed(feet)) {
            spot = { x, y, z };
            break;
          }
          await ctx.rcon.command(`execute in minecraft:overworld run forceload remove ${x} ${z}`);
          forceload = null;
        }
        if (!spot) throw new Error("no clear spot for the sign shop");
        platform = { x1: spot.x - 3, y: spot.y - 1, z1: spot.z - 3, x2: spot.x + 3, z2: spot.z + 3 };
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        chest = { x: spot.x, y: spot.y, z: spot.z };
        const placed = await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest`
        );
        if (!/Changed the block/i.test(placed)) throw new Error(`chest setblock failed: ${placed}`);
        await restock();
        return `spot=${spot.x} ${spot.y} ${spot.z}`;
      },
      90_000
    );

    await ctx.step(
      "create shop",
      async () => {
        await ctx.rcon.command(`clear ${OWNER}`);
        await ctx.rcon.command(`item replace entity ${OWNER} weapon.mainhand with minecraft:diamond 1`);
        await ctx.sleep(500);
        const stands = [
          [2, 0],
          [-2, 0],
          [0, 2],
          [0, -2],
        ];
        let created = "";
        for (const [dx, dz] of stands) {
          const sx = chest.x + dx;
          const sz = chest.z + dz;
          await ctx.rcon.command(
            `execute in minecraft:overworld run tp ${OWNER} ${sx + 0.5} ${chest.y} ${sz + 0.5}`
          );
          await waitPos(owner, sx + 0.5, chest.y, sz + 0.5);
          await owner.lookAt(vec(owner, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
          await ctx.sleep(400);
          await command(
            owner,
            "/fugushop remove",
            (text) => /削除しました|見つかりません|見てください/.test(text),
            15_000
          ).catch((err) => ctx.note(`stale shop remove: ${err.message}`));
          created = await command(
            owner,
            "/fugushop create 1 販売",
            (text) => /店を作成しました|見てください|手に持って|空きがありません|既に店|価格が不正|モードは/.test(text)
          );
          if (created.includes("店を作成しました")) break;
        }
        if (!created.includes("店を作成しました")) throw new Error(`shop create failed: ${created}`);
        await ctx.sleep(500);
        const info = await command(owner, "/fugushop info", (text) => text.includes("id="), 15_000);
        const match = info.match(/id=([0-9a-fA-F-]{36})/);
        if (!match) throw new Error(`shop id missing: ${info}`);
        shopId = match[1];
        return `shop=${shopId}`;
      },
      120_000
    );

    await ctx.step(
      "browse and search",
      async () => {
        const browseLines = [];
        const onMsg = (msg) => browseLines.push(strip(msg));
        owner.on("messagestr", onMsg);
        try {
          const header = await command(
            owner,
            "/fugushop browse",
            (text) => text.includes("看板店一覧"),
            15_000
          );
          const pageMatch = header.match(/看板店一覧 \d+件 1\/(\d+)/);
          const lastPage = pageMatch ? Number(pageMatch[1]) : 1;
          if (lastPage > 1) {
            browseLines.length = 0;
            await command(
              owner,
              `/fugushop browse ${lastPage}`,
              (text) => text.includes("看板店一覧"),
              15_000
            );
          }
          await until(
            "browse line",
            () => browseLines.find((line) => line.includes("ダイヤモンド") && line.includes("在庫 1")),
            8_000
          );
          browseLines.length = 0;
          await command(owner, "/fugushop search ダイヤ", (text) => text.includes("検索: ダイヤ"), 15_000);
          await until(
            "search line",
            () => browseLines.find((line) => line.includes("ダイヤモンド") && line.includes("販売")),
            8_000
          );
        } finally {
          owner.removeListener("messagestr", onMsg);
        }
        return "browse and search found the diamond shop";
      },
      90_000
    );

    await ctx.step(
      "online sold-out notification",
      async () => {
        const result = await buyOnce("online");
        if (!soldOutFlag(shopId)) throw new Error("soldOutNotified was not saved (online)");
        return `${result.purchase.slice(0, 120)} / ${result.notice.slice(0, 120)}`;
      },
      90_000
    );

    await ctx.step(
      "restock clears the flag",
      async () => {
        await restock();
        const refreshed = await command(
          owner,
          "/fugushop refresh",
          (text) => text.includes("再配置しました"),
          15_000
        );
        if (soldOutFlag(shopId)) throw new Error("soldOutNotified was not cleared after restock");
        return refreshed;
      },
      60_000
    );

    await ctx.step(
      "offline sold-out and login notice",
      async () => {
        const left = ctx.log.waitFor(/fugubot1 left the game/, 20_000);
        owner.quit("offline-soldout");
        await left;
        const buyerResult = await buyOnceOffline();
        if (!soldOutFlag(shopId)) throw new Error("soldOutNotified was not saved (offline)");
        owner = await ctx.bots.join(OWNER, 90_000);
        owner.physicsEnabled = false;
        await ctx.sleep(2_500);
        if (soldOutFlag(shopId)) throw new Error("soldOutNotified was not cleared on login");
        return buyerResult;
      },
      120_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        await ctx.rcon.command(
          `execute in minecraft:overworld run tp ${OWNER} ${chest.x + 2.5} ${chest.y} ${chest.z + 0.5}`
        );
        await waitPos(owner, chest.x + 2.5, chest.y, chest.z + 0.5);
        await owner.lookAt(vec(owner, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
        await ctx.sleep(400);
        await command(owner, "/fugushop remove", (text) => /削除しました|見つかりません|見てください/.test(text));
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:air`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
        if (forceload) {
          await ctx.rcon.command(
            `execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`
          );
        }
        await ctx.rcon.command(`clear ${OWNER}`);
        await ctx.rcon.command(`clear ${BUYER}`);
        return "shop and platform removed";
      },
      60_000
    );
  } finally {
    try {
      if (owner) owner.quit("cleanup");
      if (buyer) buyer.quit("cleanup");
    } catch (err) {
      ctx.note(`quit: ${err.message}`);
    }
    try {
      if (platform) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      }
      if (chest) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:air`
        );
      }
      if (forceload) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`
        );
      }
    } catch (err) {
      ctx.note(`cleanup: ${err.message}`);
    }
  }

  async function buyOnceOffline() {
    const lines = [];
    const onMsg = (msg) => lines.push(strip(msg));
    buyer.on("messagestr", onMsg);
    try {
      await positionBuyer();
      const block = await until(
        "offline shop chest",
        () => {
          const found = buyer.blockAt(vec(buyer, chest.x, chest.y, chest.z));
          return found && found.name.includes("chest") ? found : null;
        },
        10_000
      );
      await leftClick(buyer, block, "packet");
      const purchase =
        await until(
          "offline purchase",
          () => lines.find((line) => line.includes("購入:") || /在庫がありません|残高が足りません|購入できません/.test(line)),
          15_000
        ).catch(async () => {
          await leftClick(buyer, block, "dig");
          return until(
            "offline purchase retry",
            () => lines.find((line) => line.includes("購入:") || /在庫がありません|残高が足りません|購入できません/.test(line)),
            15_000
          );
        });
      if (!purchase.includes("購入:")) throw new Error(`offline: ${purchase}`);
      return purchase;
    } finally {
      buyer.removeListener("messagestr", onMsg);
    }
  }
}
