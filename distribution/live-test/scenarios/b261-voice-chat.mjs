// B-261 チャット ボイスメッセージ: 2-Bot ライブ検証（サーバー側コマンド経路）。
// 実 Gateway は起動も停止もしない。検証スロットの FuguMediaBridge/config.yml が指す
// control-base-url（無ければ gateway-base-url）のポートが空いている場合のみ、
// シナリオ内で Node の HTTP モック Gateway を起動する。使用中なら明確なエラーで停止する
// （実 Gateway は kill しない）。終了時には必ずモックを close する。
// 実 Gateway プロセスでの検証は distribution/scripts/verify-b261-voice-gateway.ps1 を使う。
//
// プレイヤーチャットコマンドは 11 秒間隔を守る（command-spam-threshold-seconds=10 対策）。
// 例外はステップ6の連投抑止確認のみ（意図的に短く送る）。
//
// bot1 は minecraft:register で fugu:voice_offer を登録した「Companion 相当」として振る舞い、
// show 経路（Gateway への read-token 要求まで）を検証する。実 Companion の録音・再生は
// real-client-test 側（chat-voice-ui シナリオ）の担当範囲。
// bot2 はチャネル未登録のままにし、Companion なし時の案内（ステップ7）を検証する。
// 秘密（制御シークレット・Webhook URL）は読まない・出力しない。

import crypto from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import { fileURLToPath } from "node:url";

const COMMAND_GAP_MS = 11_000;

// モック Gateway が返すアセット定義（assetId は固定の検証用 UUID）。
const UNKNOWN_ID = "00000000-0000-4000-8000-000000000001";
const EXPIRED_ID = "00000000-0000-4000-8000-000000000002";
const BOT2_OWNED_ID = "00000000-0000-4000-8000-000000000003";
const BOT1_ASSET1 = "00000000-0000-4000-8000-000000000004";
const BOT1_ASSET2 = "00000000-0000-4000-8000-000000000005";
const MOCK_READ_TOKEN = "mock-read-token";

export const budgetMs = 8 * 60 * 1000;

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

// 本番パス（26.2 - コピー等）を拒否する。検証スロット（26.2 / slot-N 等）のみ許可。
function assertVerifyServer(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))
  ) {
    throw new Error(`検証スロット以外のサーバーパスを拒否しました: ${serverHome}`);
  }
}

// control-base-url を優先し、無ければ gateway-base-url を読む（設計メモ §4.3 /
// GatewayClient は制御系を control-base-url へ送る）。
function readControlBaseUrl(serverHome) {
  const configPath = path.join(serverHome, "plugins", "FuguMediaBridge", "config.yml");
  if (!fs.existsSync(configPath)) {
    throw new Error(`FuguMediaBridge の config.yml がありません: ${configPath}`);
  }
  const text = fs.readFileSync(configPath, "utf8");
  const pick = (key) => {
    const m = text.match(new RegExp(`^${key}:\\s*["']?([^"'\\r\\n]+)["']?\\s*$`, "m"));
    return m ? m[1].trim().replace(/\/$/, "") : null;
  };
  const urlText = pick("control-base-url") || pick("gateway-base-url");
  if (!urlText) throw new Error("config.yml に control-base-url / gateway-base-url がありません");
  let url;
  try {
    url = new URL(urlText);
  } catch {
    throw new Error("control-base-url / gateway-base-url を URL として解釈できません");
  }
  if (url.protocol !== "http:") {
    throw new Error("モック Gateway は http の制御 URL 前提です（https は未対応）");
  }
  if (!["127.0.0.1", "localhost", "::1"].includes(url.hostname.toLowerCase())) {
    throw new Error("制御 URL がループバックではありません（モック対象外）");
  }
  const port = Number(url.port);
  if (!Number.isInteger(port) || port <= 0 || port > 65535) {
    throw new Error("制御 URL にポートが明示されていません（モック用ポートを指定してください）");
  }
  return { host: url.hostname.toLowerCase(), port };
}

// オフライン UUID（Java UUID.nameUUIDFromBytes("OfflinePlayer:"+name) と同じ MD5 v3 形式）。
function offlineUuid(name) {
  const digest = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  digest[6] = (digest[6] & 0x0f) | 0x30;
  digest[8] = (digest[8] & 0x3f) | 0x80;
  const hex = digest.toString("hex");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function fixtureByteLength() {
  const here = path.dirname(fileURLToPath(import.meta.url));
  const fixture = path.join(here, "..", "fixtures", "b261-voice-fixture.ogg");
  try {
    const size = fs.statSync(fixture).size;
    if (size > 0) return size;
  } catch {
    // fixture が無い環境でもシナリオ自体は成立させる（meta の bytes は情報値）。
  }
  return 8192;
}

// モック Gateway。制御シークレットは検証せず、ヘッダ自体を読まない（表示しない）。
// 応答 JSON は Bridge の抽出（"ok":true 等）に合わせてコンパクトに返す。
function createMockGateway({ assets, expiredIds }) {
  const discordPosts = [];
  const readTokenRequests = [];
  const metaRequests = [];

  function sendJson(res, status, obj) {
    const body = JSON.stringify(obj);
    res.writeHead(status, {
      "Content-Type": "application/json; charset=utf-8",
      "Content-Length": Buffer.byteLength(body),
    });
    res.end(body);
  }

  function readBody(req) {
    return new Promise((resolve) => {
      const chunks = [];
      req.on("data", (chunk) => chunks.push(chunk));
      req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
      req.on("error", () => resolve(""));
    });
  }

  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url, "http://127.0.0.1");
      const pathname = url.pathname;

      if (req.method === "GET" && pathname === "/health") {
        return sendJson(res, 200, { ok: true, service: "MockMediaGateway", voiceAssetTtlSec: 604800 });
      }

      const metaMatch = pathname.match(/^\/v1\/assets\/([^/]+)\/meta$/);
      if (req.method === "GET" && metaMatch) {
        const id = metaMatch[1].toLowerCase();
        metaRequests.push(id);
        if (expiredIds.has(id)) return sendJson(res, 410, { ok: false, code: "ASSET_EXPIRED" });
        const asset = assets.get(id);
        if (!asset) return sendJson(res, 404, { ok: false, code: "UNKNOWN_ASSET" });
        return sendJson(res, 200, {
          ok: true,
          assetId: id,
          mime: "audio/ogg",
          bytes: asset.bytes,
          durationMs: asset.durationMs,
          sub: asset.sub,
          expires: asset.expires,
        });
      }

      const readTokenMatch = pathname.match(/^\/v1\/assets\/([^/]+)\/read-token$/);
      if (req.method === "POST" && readTokenMatch) {
        const id = readTokenMatch[1].toLowerCase();
        await readBody(req);
        readTokenRequests.push(id);
        if (expiredIds.has(id)) return sendJson(res, 410, { ok: false, code: "ASSET_EXPIRED" });
        const asset = assets.get(id);
        if (!asset) return sendJson(res, 404, { ok: false, code: "UNKNOWN_ASSET" });
        return sendJson(res, 200, {
          ok: true,
          assetId: id,
          mime: "audio/ogg",
          bytes: asset.bytes,
          durationMs: asset.durationMs,
          readToken: MOCK_READ_TOKEN,
        });
      }

      if (req.method === "POST" && pathname === "/v1/discord/post") {
        const raw = await readBody(req);
        let parsed = {};
        try {
          parsed = JSON.parse(raw || "{}");
        } catch {
          parsed = {};
        }
        discordPosts.push({ assetId: parsed.assetId ?? null, caption: parsed.caption ?? null });
        return sendJson(res, 200, {
          ok: true,
          assetId: parsed.assetId ?? null,
          messageUrl: "https://discord.com/channels/1/2/3",
          attachmentUrl: "https://cdn.discordapp.com/attachments/1/2/voice-message.ogg",
          voiceMessage: true,
        });
      }

      // 以下は Bridge が起動・参加時に叩き得る補助エンドポイント（失敗しても致命傷ではない）。
      if (req.method === "POST" && pathname === "/v1/token") {
        await readBody(req);
        return sendJson(res, 200, { ok: true, token: "mock-upload-token", aud: "media-upload" });
      }
      if (req.method === "POST" && pathname === "/v1/emoji/catalog") {
        await readBody(req);
        return sendJson(res, 200, { ok: true });
      }

      return sendJson(res, 404, { ok: false, code: "NOT_FOUND" });
    } catch {
      try {
        sendJson(res, 500, { ok: false, code: "MOCK_ERROR" });
      } catch {
        // 応答済みの場合は何もしない。
      }
    }
  });

  return { server, discordPosts, readTokenRequests, metaRequests };
}

function listenMock(server, host, port) {
  return new Promise((resolve, reject) => {
    const onError = (err) => {
      server.removeListener("listening", onListening);
      reject(err);
    };
    const onListening = () => {
      server.removeListener("error", onError);
      resolve();
    };
    server.once("error", onError);
    server.once("listening", onListening);
    server.listen(port, host);
  });
}

async function closeMock(server) {
  if (!server || !server.listening) return;
  await new Promise((resolve) => {
    let done = false;
    const finish = () => {
      if (!done) {
        done = true;
        resolve();
      }
    };
    server.close(finish);
    if (typeof server.closeAllConnections === "function") server.closeAllConnections();
    setTimeout(finish, 3000);
  });
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerifyServer(serverHome);
  const { host, port } = readControlBaseUrl(serverHome);
  const bindHost = host === "localhost" ? "127.0.0.1" : host;

  const bot1Uuid = offlineUuid("fugubot1");
  const bot2Uuid = offlineUuid("fugubot2");
  const assetBytes = fixtureByteLength();
  const expires = Math.floor(Date.now() / 1000) + 604800;
  const assets = new Map([
    [BOT2_OWNED_ID, { bytes: assetBytes, durationMs: 2000, sub: bot2Uuid, expires }],
    [BOT1_ASSET1, { bytes: assetBytes, durationMs: 2000, sub: bot1Uuid, expires }],
    [BOT1_ASSET2, { bytes: assetBytes, durationMs: 3000, sub: bot1Uuid, expires }],
  ]);
  const mock = createMockGateway({ assets, expiredIds: new Set([EXPIRED_ID]) });

  let bot1 = null;
  let bot2 = null;
  let bot1Ended = false;
  const heard1 = [];
  const heard2 = [];
  const lastCommandAt = new Map();

  function attachCollector(bot, heard) {
    bot.on("messagestr", (message) => {
      const text = strip(String(message ?? ""));
      if (text) heard.push({ at: Date.now(), text });
    });
  }

  async function waitHeardSince(heard, fromIndex, predicate, timeoutMs, label) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const hit = heard.slice(fromIndex).find((entry) => predicate(entry.text));
      if (hit) return hit.text;
      await ctx.sleep(100);
    }
    throw new Error(`チャット待ちタイムアウト: ${label}`);
  }

  async function waitHeardSinceOptional(heard, fromIndex, predicate, timeoutMs) {
    try {
      return await waitHeardSince(heard, fromIndex, predicate, timeoutMs, "optional");
    } catch {
      return null;
    }
  }

  function voiceLineCount(heard) {
    return heard.filter((entry) => entry.text.includes("[ボイス]")).length;
  }

  async function ensureCommandGap(name) {
    const last = lastCommandAt.get(name);
    if (!last) return;
    const waitMs = COMMAND_GAP_MS - (Date.now() - last);
    if (waitMs > 0) await ctx.sleep(waitMs);
  }

  function sendChat(bot, name, text) {
    bot.chat(text);
    lastCommandAt.set(name, Date.now());
  }

  function assertNoLeak(line, label) {
    for (const needle of ["http", "cdn.discordapp", MOCK_READ_TOKEN]) {
      if (line.includes(needle)) {
        throw new Error(`${label} に ${needle} 相当の情報が含まれています: ${line}`);
      }
    }
  }

  // bot1 を Companion 相当にする（fugu:voice_offer / fugu:media_offer を listen 宣言）。
  // サーバー側の hasVoiceCompanion 判定は listen チャネルを見るため、これで show 経路が通る。
  async function registerVoiceOffer(bot) {
    bot._client.write("custom_payload", {
      channel: "minecraft:register",
      data: Buffer.from("fugu:voice_offer\0fugu:media_offer\0", "utf8"),
    });
    await ctx.sleep(1500);
  }

  async function joinBot1() {
    const logWait = ctx.log.waitFor(joinPattern("fugubot1"), 90_000);
    bot1 = await ctx.bots.join("fugubot1", 90_000);
    await logWait;
    bot1Ended = false;
    bot1.once("end", () => {
      bot1Ended = true;
    });
    attachCollector(bot1, heard1);
    await registerVoiceOffer(bot1);
  }

  try {
    await ctx.step("0. モックGatewayを空きポートで起動（実Gatewayは起動・停止しない）", async () => {
      try {
        await listenMock(mock.server, bindHost, port);
      } catch (err) {
        if (err && err.code === "EADDRINUSE") {
          throw new Error(
            `モックGateway用ポート ${port} が使用中です。実Gatewayが起動中の可能性があります` +
              `（killしません）。plugins/FuguMediaBridge/config.yml の control-base-url を空きポートに` +
              `変更するか、実Gatewayを停止してから再実行してください`
          );
        }
        throw new Error(`モックGatewayの起動に失敗しました（port=${port}): ${err.message}`);
      }
      ctx.note(`fixtureBytes=${assetBytes} bot1Uuid=${bot1Uuid} bot2Uuid=${bot2Uuid}`);
      return `mock gateway listening ${bindHost}:${port}（control-base-url ポート）`;
    }, 30_000);

    await ctx.step("1. プラグイン有効・fugubot1/fugubot2参加（bot1のみvoice_offer登録）", async () => {
      const pluginsOut = strip(await ctx.rcon.command("plugins"));
      if (!pluginsOut.includes("FuguMediaBridge")) {
        throw new Error(`FuguMediaBridge が有効ではありません: ${pluginsOut.slice(0, 400)}`);
      }
      const logText = ctx.log.textSince(0);
      if (/Error occurred while enabling FuguMediaBridge/.test(logText)) {
        throw new Error("FuguMediaBridge の有効化エラーがログにあります");
      }
      await joinBot1();
      const logWait2 = ctx.log.waitFor(joinPattern("fugubot2"), 90_000);
      bot2 = await ctx.bots.join("fugubot2", 90_000);
      await logWait2;
      attachCollector(bot2, heard2);
      return "FuguMediaBridge 有効、両ボット参加、bot1は fugu:voice_offer 登録済み・bot2は未登録";
    }, 240_000);

    await ctx.step("2. show 未知ID → 「不明なボイスメッセージ」（URL/トークン非表示）", async () => {
      await ensureCommandGap("fugubot1");
      const from = heard1.length;
      const readBefore = mock.readTokenRequests.length;
      sendChat(bot1, "fugubot1", `/media voice show ${UNKNOWN_ID}`);
      const message = await waitHeardSince(
        heard1,
        from,
        (text) => text.includes("不明なボイスメッセージ"),
        20_000,
        "不明なボイスメッセージ"
      );
      assertNoLeak(message, "ステップ2");
      if (mock.readTokenRequests.length <= readBefore || mock.readTokenRequests.at(-1) !== UNKNOWN_ID) {
        throw new Error("未知IDへの read-token 要求がモックに届いていません（Gateway経路を通っていません）");
      }
      return message;
    }, 60_000);

    await ctx.step("3. show 期限切れID → 「ボイスメッセージは期限切れです」", async () => {
      await ensureCommandGap("fugubot1");
      const from = heard1.length;
      const readBefore = mock.readTokenRequests.length;
      sendChat(bot1, "fugubot1", `/media voice show ${EXPIRED_ID}`);
      const message = await waitHeardSince(
        heard1,
        from,
        (text) => text.includes("ボイスメッセージは期限切れです"),
        20_000,
        "ボイスメッセージは期限切れです"
      );
      assertNoLeak(message, "ステップ3");
      if (mock.readTokenRequests.length <= readBefore || mock.readTokenRequests.at(-1) !== EXPIRED_ID) {
        throw new Error("期限切れIDへの read-token 要求がモックに届いていません");
      }
      return message;
    }, 60_000);

    await ctx.step("4. 所有外アセットの公開試行を拒否（チャット行なし・Discord投稿なし）", async () => {
      await ensureCommandGap("fugubot1");
      const from = heard1.length;
      const postsBefore = mock.discordPosts.length;
      const voice1Before = voiceLineCount(heard1);
      const voice2Before = voiceLineCount(heard2);
      sendChat(bot1, "fugubot1", `/media voice ${BOT2_OWNED_ID}`);
      const message = await waitHeardSince(
        heard1,
        from,
        (text) => text.includes("このボイスメッセージの所有者ではありません"),
        20_000,
        "所有者ではありません"
      );
      await ctx.sleep(3000);
      if (mock.discordPosts.length !== postsBefore) {
        throw new Error("所有外アセットで Discord 投稿が発生しました");
      }
      if (voiceLineCount(heard1) !== voice1Before || voiceLineCount(heard2) !== voice2Before) {
        throw new Error("所有外アセットで [ボイス] 行が配信されました");
      }
      return `${message}（追加行なし・Discord投稿なし）`;
    }, 60_000);

    await ctx.step("5. bot1所有アセット1を公開 → 両ボットへ [ボイス] 行・Discord投稿1件", async () => {
      await ensureCommandGap("fugubot1");
      const from1 = heard1.length;
      const from2 = heard2.length;
      const postsBefore = mock.discordPosts.length;
      sendChat(bot1, "fugubot1", `/media voice ${BOT1_ASSET1}`);
      const onBot2 = await waitHeardSince(
        heard2,
        from2,
        (text) => text.includes("[ボイス] fugubot1 ▶ 0:02"),
        30_000,
        "bot2 への [ボイス] 行"
      );
      const onBot1 = await waitHeardSince(
        heard1,
        from1,
        (text) => text.includes("[ボイス] fugubot1 ▶ 0:02"),
        30_000,
        "bot1 への [ボイス] 行"
      );
      const sender = await waitHeardSince(
        heard1,
        from1,
        (text) => text.includes("ボイスメッセージを送信しました"),
        30_000,
        "送信者への成功通知"
      );
      assertNoLeak(onBot2, "ステップ5 bot2行");
      assertNoLeak(onBot1, "ステップ5 bot1行");
      if (mock.discordPosts.length !== postsBefore + 1) {
        throw new Error(`Discord 投稿が増えていません: ${mock.discordPosts.length}（before=${postsBefore}）`);
      }
      const post = mock.discordPosts.at(-1);
      if (post.assetId !== BOT1_ASSET1 || post.caption !== "MC:fugubot1") {
        throw new Error(`Discord 投稿内容が想定外です: assetId=${post.assetId} caption=${post.caption}`);
      }
      // モック応答の voiceMessage:true は Bridge が ok:true として処理する
      // （DiscordPostResult は messageUrl/attachmentUrl のみ抽出する）。
      // 送信者への「送信しました」通知をもって Discord 投稿成功の間接証拠とする。
      return `${onBot2} | ${sender} | discordPosts=${mock.discordPosts.length} caption=${post.caption}`;
    }, 90_000);

    await ctx.step("6. 10秒以内の連投を抑止（追加のチャット行・Discord投稿なし）", async () => {
      // 意図的にコマンド間隔を空けずに再送する（ステップ5のPublishから数秒後）。
      // Minecraft のコマンドスパム間隔（command-spam-threshold-seconds=10）の影響を受け得るため、
      // PASS条件は「追加の[ボイス]行が出ない・Discord投稿が増えない」とし、
      // クールダウン文言（ボイス送信の間隔が短すぎます…）が見えた場合は証拠として記録する。
      // 文言が見えない場合は Minecraft 側の抑制も許容し、ステップ6b（11秒以上空けて成功）で補う。
      const postsBefore = mock.discordPosts.length;
      const voice1Before = voiceLineCount(heard1);
      const voice2Before = voiceLineCount(heard2);
      const from = heard1.length;
      await ctx.sleep(2000);
      sendChat(bot1, "fugubot1", `/media voice ${BOT1_ASSET2}`);
      const cooldown = await waitHeardSinceOptional(
        heard1,
        from,
        (text) => text.includes("ボイス送信の間隔が短すぎます"),
        6000
      );
      await ctx.sleep(2000);
      let rejoinedNote = "";
      if (bot1Ended || !bot1?.entity) {
        // Minecraft のコマンドスパムで切断された場合は再参加して以降のステップを続ける。
        ctx.note("連投で bot1 が切断されたため再参加します（抑止の確認自体は追加行なしで行います）");
        await joinBot1();
        rejoinedNote = "bot1再参加済み";
      }
      if (mock.discordPosts.length !== postsBefore) {
        throw new Error("連投で Discord 投稿が増えました（クールダウンが効いていません）");
      }
      if (voiceLineCount(heard1) !== voice1Before || voiceLineCount(heard2) !== voice2Before) {
        throw new Error("連投で追加の [ボイス] 行が配信されました（クールダウンが効いていません）");
      }
      return cooldown
        ? `クールダウン文言を確認: ${cooldown}（追加行なし・追加投稿なし）${rejoinedNote}`
        : `追加行なし・追加投稿なし（クールダウン文言は未受信。MC側抑制の可能性を含む）${rejoinedNote}`;
    }, 150_000);

    await ctx.step("6b. 11秒以上空けて再実行 → 成功（[ボイス] 0:03 行・Discord投稿が増える）", async () => {
      await ensureCommandGap("fugubot1");
      const from1 = heard1.length;
      const from2 = heard2.length;
      const postsBefore = mock.discordPosts.length;
      sendChat(bot1, "fugubot1", `/media voice ${BOT1_ASSET2}`);
      const onBot2 = await waitHeardSince(
        heard2,
        from2,
        (text) => text.includes("[ボイス] fugubot1 ▶ 0:03"),
        30_000,
        "bot2 への [ボイス] 0:03 行"
      );
      const onBot1 = await waitHeardSince(
        heard1,
        from1,
        (text) => text.includes("[ボイス] fugubot1 ▶ 0:03"),
        30_000,
        "bot1 への [ボイス] 0:03 行"
      );
      assertNoLeak(onBot2, "ステップ6b bot2行");
      assertNoLeak(onBot1, "ステップ6b bot1行");
      if (mock.discordPosts.length !== postsBefore + 1 || mock.discordPosts.at(-1)?.assetId !== BOT1_ASSET2) {
        throw new Error("再実行で Discord 投稿（アセット2）が確認できません");
      }
      return `${onBot2} | discordPosts=${mock.discordPosts.length}`;
    }, 90_000);

    await ctx.step("7. Companionなしbotでのshow → Companion案内・read-tokenリクエスト不増", async () => {
      const readBefore = mock.readTokenRequests.length;
      const from2 = heard2.length;
      sendChat(bot2, "fugubot2", `/media voice show ${BOT1_ASSET1}`);
      const message = await waitHeardSince(
        heard2,
        from2,
        (text) => text.includes("ボイス再生には Fugu Companion が必要です"),
        20_000,
        "Fugu Companion が必要です"
      );
      await ctx.sleep(2000);
      if (mock.readTokenRequests.length !== readBefore) {
        throw new Error("Companionなしでも read-token 要求が発生しました");
      }
      assertNoLeak(message, "ステップ7");
      return message;
    }, 60_000);

    await ctx.step("8. スクリーンショット（チャット行の証跡・任意）", async () => {
      try {
        const shot = await ctx.shot(bot2, "b261-voice-chat");
        return shot ? `shot=${path.basename(String(shot))}` : "shot なし（無効化または失敗。run.mjs 側の shotErrors を参照）";
      } catch (err) {
        ctx.note(`shot 例外: ${err.message}`);
        return "shot 例外（証跡取得のみのためステップ自体は継続）";
      }
    }, 30_000);
  } finally {
    await closeMock(mock.server);
    ctx.note(
      `モックGateway記録（件数のみ）: discordPosts=${mock.discordPosts.length} ` +
        `readTokenRequests=${mock.readTokenRequests.length} metaRequests=${mock.metaRequests.length}`
    );
  }
}
