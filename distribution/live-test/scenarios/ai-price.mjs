import { spawn, spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { startFakeJev } from "../lib/fake-jev.mjs";

export const budgetMs = 5 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguProposalBridge/config.yml", overlay: "overlays/ai-price.yml" },
];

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

function killPid(pid) {
  if (!pid) return;
  spawnSync("taskkill", ["/PID", String(pid), "/T", "/F"], { windowsHide: true });
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const bridgeConfig = path.join(serverHome, "plugins", "FuguProposalBridge", "config.yml");
  const bridgeText = fs.readFileSync(bridgeConfig, "utf8");
  const deploymentId = yamlValue(bridgeText, "deployment-id");
  const secret = yamlValue(bridgeText, "shared-secret");
  const secretFile = path.join(os.tmpdir(), `fugu-ai-price-secret-${process.pid}.txt`);
  const keyFile = path.join(os.tmpdir(), `fugu-ai-price-jev-key-${process.pid}.txt`);
  fs.writeFileSync(secretFile, secret, "utf8");
  fs.writeFileSync(keyFile, "live-test-dummy\n", "utf8");

  let fake = null;
  let worker = null;
  try {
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
        // B-295: B-061's few-trades gate holds zero-trade items at NO_CHANGE; the
        // scenario has no trades, so relax the gate for this harness worker only.
        "--min-trades",
        "0",
        "--min-qty",
        "0",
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

    const beforeText = await ctx.step(
      "prices before",
      async () => ctx.rcon.command("fuguai prices"),
      20_000
    );
    const before = parsePrices(String(beforeText));
    if (before.size < 5) throw new Error(`price list too short: ${String(beforeText).slice(0, 200)}`);
    let moveItem = "";
    for (const [id, quote] of before) {
      if (quote.version === 0 && quote.price >= 10) {
        moveItem = id;
        break;
      }
    }
    if (!moveItem) {
      for (const [id, quote] of before) {
        if (quote.price >= 10) {
          moveItem = id;
          break;
        }
      }
    }
    if (!moveItem) throw new Error("no catalog item priced at least 10");
    const control = await fetch("http://127.0.0.1:8792/control", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ item: moveItem }),
    });
    if (!control.ok) throw new Error(`fake jev control ${control.status}`);
    const priceBefore = before.get(moveItem).price;
    ctx.note(`move ${moveItem} from ${priceBefore} v${before.get(moveItem).version}`);

    await ctx.step(
      "first pull applies",
      async () => {
        const logWait = ctx.log.waitFor(new RegExp(`相場価格更新.*${moveItem}`), 60_000);
        const reply = await ctx.rcon.command("fuguai pull");
        const line = await logWait;
        if (!line.includes(moveItem)) throw new Error(`log missed ${moveItem}: ${line}`);
        return `${reply} | ${line}`;
      },
      70_000
    );

    const afterText = await ctx.step(
      "prices after",
      async () => ctx.rcon.command("fuguai prices"),
      20_000
    );
    const after = parsePrices(String(afterText));
    const priceAfter = after.get(moveItem)?.price;
    if (!(priceAfter > 0)) throw new Error(`missing ${moveItem} after apply`);
    const rel = Math.abs(priceAfter - priceBefore) / priceBefore;
    if (!(rel > 0 && rel <= 0.03 + 1e-9)) {
      throw new Error(`${moveItem} ${priceBefore} -> ${priceAfter} rel=${rel}`);
    }
    for (const [id, quote] of after) {
      const was = before.get(id);
      if (!was || was.price <= 0) continue;
      const itemRel = Math.abs(quote.price - was.price) / was.price;
      if (itemRel > 0.03 + 1e-9) throw new Error(`${id} moved ${itemRel}`);
    }
    ctx.note(`${moveItem} ${priceBefore} -> ${priceAfter}`);

    const shown = await ctx.step(
      "proposal is jev",
      async () => {
        const list = String(await ctx.rcon.command("fuguai list"));
        const applied = list
          .split(/\r?\n/)
          .map((line) => line.trim())
          .filter((line) => line.includes("status=APPLIED"));
        if (applied.length === 0) throw new Error(`no APPLIED in ${list.slice(0, 300)}`);
        let last = "";
        for (const line of applied) {
          const id = line.split(/\s+/)[0];
          last = String(await ctx.rcon.command(`fuguai show ${id}`));
          if (last.includes("jev-1.16.0") && !last.includes("jev-fallback-heuristic")) {
            return last.slice(0, 400);
          }
        }
        throw new Error(last.slice(0, 400));
      },
      20_000
    );
    ctx.note(shown);

    const idsBeforeSecond = new Set(
      String(await ctx.rcon.command("fuguai list"))
        .split(/\r?\n/)
        .map((line) => line.trim().split(/\s+/)[0])
        .filter(Boolean)
    );

    await ctx.step(
      "second pull cooldown",
      async () => {
        // B-295: the manual PullGate cools down for manual-pull-cooldown-ms (default 60s);
        // retry until the second pull is accepted, then wait for the per-target 24h
        // Oracle cooldown to reject the fresh proposal with APPLY_FAILED/COOLDOWN.
        const deadline = Date.now() + 95_000;
        let started = false;
        while (Date.now() < deadline) {
          const reply = String(await ctx.rcon.command("fuguai pull"));
          if (!reply.includes("クールダウン") && !reply.includes("実行中")) {
            started = true;
            break;
          }
          await ctx.sleep(2000);
        }
        if (!started) throw new Error("second pull never started");
        let last = "";
        while (Date.now() < deadline) {
          await ctx.sleep(400);
          const list = String(await ctx.rcon.command("fuguai list"));
          const failed = list
            .split(/\r?\n/)
            .map((line) => line.trim())
            .filter((line) => line.includes("status=APPLY_FAILED"))
            .map((line) => line.split(/\s+/)[0])
            .filter((id) => id && !idsBeforeSecond.has(id));
          if (failed.length === 0) continue;
          last = String(await ctx.rcon.command(`fuguai show ${failed[0]}`));
          if (last.includes("COOLDOWN")) return last.slice(0, 400);
        }
        throw new Error(`no cooldown: ${last.slice(0, 400)}`);
      },
      110_000
    );

    const still = parsePrices(String(await ctx.rcon.command("fuguai prices")));
    const priceStill = still.get(moveItem)?.price;
    if (priceStill !== priceAfter) {
      throw new Error(`cooldown still changed ${moveItem} ${priceAfter} -> ${priceStill}`);
    }

    const health = await fetch("http://127.0.0.1:8791/health");
    const healthText = await health.text();
    if (!healthText.includes('"input_tokens":') || healthText.includes('"input_tokens":0')) {
      throw new Error(`health tokens missing: ${healthText}`);
    }
    ctx.note(healthText);
  } finally {
    if (worker && worker.pid) killPid(worker.pid);
    if (fake) await fake.close();
    fs.rmSync(secretFile, { force: true });
    fs.rmSync(keyFile, { force: true });
  }
}
