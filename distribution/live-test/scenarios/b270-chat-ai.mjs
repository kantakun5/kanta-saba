// B-270 チャット内 AI アシスタント: 2-Bot ライブ検証（合成モック LLM のみ）。
//
// 前提: 検証スロットの plugins/FuguChatAi/config.yml へ overlays/b270-chat-ai.yml が
// configSwaps で適用済みであること（local.base-url=http://127.0.0.1:28999/v1、
// allow-verified-local / budget.enabled ON、timeout 30s、cooldown 10s）。
// 本シナリオはループバック 127.0.0.1:28999 に Node HTTP モック LLM を起動する。
// ポート使用中なら kill せず明確なエラーで停止する（b261-voice-chat.mjs の流儀）。
// 実 API・外部ネットワーク・実プレイヤーデータは一切使わない。質問・回答は合成文のみで、
// 証跡（notes / step 詳細）には件数と真偽フラグだけを残し、本文・nonce・鍵は残さない。
//
// 検証範囲（正本: 設計メモ §7.3 / 追加設計 §8 / Dot 判定 P1）:
// - /ai help・引数なし、/a 短縮、/ai docs 一覧・本文・検索、enabled:false でも docs 等が動作
// - 同意なし質問はモックへ送信されない、同意ボタン案内、grant/deny 相当の本人限定、
//   他人の nonce 拒否（BOT2 で試行→効かないことを行動で確認）、撤回・再同意、既存同意状態
// - 遅いモックで段階表示、速いモックで即応、成功後に履歴確定、clear/revoke/reload 中の旧出力抑止、
//   切断/再接続で自動転送なし、失敗/タイムアウト/非 identity 応答は履歴を作らない
// - 外部経路（personal-data:false）では履歴・人格・player_data を送らないこと、
//   予算 OFF では送信されないこと、送信ペイロードに Bot 名・UUID・座標センチネル・
//   自由文アイテム名センチネルが混ざらないこと（型付き許可リストのライブ側確認）
// - /ai status は読取専用（状態を変えず、直後の質問が通常どおり動くこと）
// - アクションバー既定はチャットのみ: B-270 固有の実相当証跡・owner 使用別承認までは
//   有効化しない契約のため、"[AI]" アクションバー 0 件・空アクションバー 0 件を送信記録で確認
//
// プレイヤーチャットコマンドは 11 秒間隔（command-spam-threshold-seconds=10 / AI CD 10s）を守る。
// 例外はステップ10の CD 即時再送のみ（意図的に短く送り、モック件数が増えないことで確認する）。
// 設定の書き換えを伴うエピソード（外部相当・予算 OFF・enabled:false）は、シナリオ内で
// スロット側 config.yml を書き換えて /ai reload し、終了時に元の文面へ復元する
// （ハーネスの configSwaps 復元とは独立に、開始時点の文面をバイト保持する）。

import fs from "node:fs";
import http from "node:http";
import path from "node:path";

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const MOCK_HOST = "127.0.0.1";
const MOCK_PORT = 28999;
const COMMAND_GAP_MS = 11_000;
const PERSONA_SENTINEL = "B270PERSONA相棒";
const COORD_SENTINEL = "10000.5";
const FREE_ITEM_SENTINEL = "B270FREEITEM";
const UUID_RE = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i;

// bot1 のプレイヤーコマンド約60回×11秒（約11分）に、飛行中エピソードの待ち
// （20秒モック×複数＋タイムアウト45秒＋再送なし確認35秒）と各種待機を加えると
// 通常経路でも15分前後になるため、1〜2回のタイムアウト発生にも耐える30分とする
// （Patrol D [P3 D-5]）。
export const budgetMs = 30 * 60 * 1000;

export const configSwaps = [
  {
    target: "plugins/FuguChatAi/config.yml",
    overlay: "overlays/b270-chat-ai.yml",
  },
];

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

function strip(text) {
  return String(text ?? "").replace(/§x(§[0-9a-fA-F]){6}/gi, "").replace(/§./g, "");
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

// 開始時の OP 状態（ops.json）を記録し、終了時に戻すために使う。読めなければ null。
function readBaselineOp(serverHome, name) {
  try {
    const opsPath = path.join(serverHome, "ops.json");
    if (!fs.existsSync(opsPath)) return null;
    const entries = JSON.parse(fs.readFileSync(opsPath, "utf8"));
    if (!Array.isArray(entries)) return null;
    return entries.some((entry) => entry && entry.name === name);
  } catch {
    return null;
  }
}

// --- 合成モック LLM -----------------------------------------------------------
// POST */chat/completions を受ける。モードはシナリオ側で切り替え、応答本文には
// リクエスト連番を含む合成トークン（MOCKANSWER-<seq>）だけを載せる。
// ペイロード本文はメモリ内での真偽判定のためだけに保持し、証跡へは出さない。
function createMockLlm() {
  const requests = []; // {seq, at, mode, roles, badJson...} の要約と検査用本文（メモリのみ）
  let completed = 0;
  const current = { mode: "fast", delayMs: 0 };

  function sendJson(res, status, obj, extraHeaders = {}) {
    const body = typeof obj === "string" ? obj : JSON.stringify(obj);
    res.writeHead(status, {
      "Content-Type": "application/json; charset=utf-8",
      "Content-Length": Buffer.byteLength(body),
      ...extraHeaders,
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
      const url = new URL(req.url, `http://${MOCK_HOST}:${MOCK_PORT}`);
      if (req.method === "GET" && url.pathname === "/health") {
        return sendJson(res, 200, { ok: true, service: "B270MockLlm" });
      }
      if (req.method !== "POST" || !url.pathname.endsWith("/chat/completions")) {
        return sendJson(res, 404, { ok: false, code: "NOT_FOUND" });
      }
      const raw = await readBody(req);
      let parsed = null;
      try {
        parsed = JSON.parse(raw || "{}");
      } catch {
        parsed = null;
      }
      const messages = parsed && Array.isArray(parsed.messages) ? parsed.messages : [];
      const seq = requests.length + 1;
      const mode = current.mode;
      const delayMs = current.delayMs;
      requests.push({
        seq,
        at: Date.now(),
        mode,
        // Accept-Encoding は有無の真偽だけを記録する（認証ヘッダなどの値は読まない・残さない）。
        identityRequested: String(req.headers["accept-encoding"] ?? "").includes("identity"),
        roles: messages.map((m) => (m && typeof m.role === "string" ? m.role : "?")),
        payloadText: raw, // メモリ内検査専用。証跡には出さない。
      });

      const respond = () => {
        completed += 1;
        const token = `MOCKANSWER-${seq}`;
        try {
          if (mode === "error500") {
            return sendJson(res, 500, { error: { message: "mock error500" } });
          }
          if (mode === "badjson") {
            return sendJson(res, 200, "this-is-not-json");
          }
          const body = {
            id: `chatcmpl-mock-${seq}`,
            object: "chat.completion",
            model: (parsed && parsed.model) || "mock-gemini",
            choices: [
              {
                index: 0,
                message: { role: "assistant", content: `${token} 合成モックの回答です。` },
                finish_reason: "stop",
              },
            ],
            usage: { prompt_tokens: 10, completion_tokens: 5, total_tokens: 15 },
          };
          if (mode === "nonidentity") {
            // 本体は平文のまま Content-Encoding: gzip を名乗らせる。クライアントが
            // identity 以外を拒否する契約（追加設計 §4.2）の確認が目的で、展開はしない。
            return sendJson(res, 200, body, { "Content-Encoding": "gzip" });
          }
          return sendJson(res, 200, body);
        } catch {
          // クライアント切断後の遅延応答など。モック側で握りつぶす。
        }
      };

      if (delayMs > 0) {
        const timer = setTimeout(respond, delayMs);
        req.on("close", () => clearTimeout(timer));
        res.on("close", () => clearTimeout(timer));
      } else {
        respond();
      }
    } catch {
      try {
        sendJson(res, 500, { ok: false, code: "MOCK_ERROR" });
      } catch {
        // 応答済みの場合は何もしない。
      }
    }
  });

  return {
    server,
    requests,
    setMode(mode, delayMs = 0) {
      current.mode = mode;
      current.delayMs = delayMs;
    },
    get completedCount() {
      return completed;
    },
  };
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

// --- アクションバー採取（b272-actionbar-arbiter.mjs の流儀） -------------------
function extractComponentText(node) {
  if (node == null) return "";
  if (typeof node === "string") return node;
  if (typeof node === "number" || typeof node === "boolean") return String(node);
  if (Array.isArray(node)) return node.map(extractComponentText).join("");
  if (typeof node === "object") {
    if (typeof node.type === "string" && "value" in node && !("text" in node) && !("extra" in node)) {
      return extractComponentText(node.value);
    }
    if (typeof node.toString === "function" && node.toString !== Object.prototype.toString) {
      const s = node.toString();
      if (s && s !== "[object Object]") return s;
    }
    let out = "";
    if ("text" in node) out += extractComponentText(node.text);
    if ("" in node) out += extractComponentText(node[""]);
    if ("translate" in node && !out) out += extractComponentText(node.translate);
    if ("with" in node) out += extractComponentText(node.with);
    if ("extra" in node) out += extractComponentText(node.extra);
    if (out) return out;
    try {
      return JSON.stringify(node);
    } catch {
      return "";
    }
  }
  return "";
}

function isBlankActionBarText(text) {
  return !/\S/.test(String(text ?? ""));
}

// チャットメッセージオブジェクトから /ai consent grant|deny の実行コマンドを拾う。
// 値はメモリ内変数にだけ保持し、証跡（notes/step 詳細）には絶対に出さない。
function collectConsentCommands(node, store, depth = 0, seen = new Set()) {
  if (node == null || depth > 8) return;
  if (typeof node === "string") {
    const grant = node.match(/ai consent grant\s+(\S+)/);
    if (grant) store.grant = grant[1];
    const deny = node.match(/ai consent deny\s+(\S+)/);
    if (deny) store.deny = deny[1];
    return;
  }
  if (typeof node !== "object" || seen.has(node)) return;
  seen.add(node);
  if (Array.isArray(node)) {
    for (const item of node) collectConsentCommands(item, store, depth + 1, seen);
    return;
  }
  for (const value of Object.values(node)) collectConsentCommands(value, store, depth + 1, seen);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerifyServer(serverHome);
  const configPath = path.join(serverHome, "plugins", "FuguChatAi", "config.yml");
  if (!fs.existsSync(configPath)) {
    throw new Error(
      `plugins/FuguChatAi/config.yml がありません: ${configPath}（FuguChatAi.jar をスロットへ配置し、初回起動で生成してから再実行してください）`
    );
  }
  // 開始時点（configSwaps 適用後）の文面をバイト保持し、書き換えエピソード後に復元する。
  const originalConfigText = fs.readFileSync(configPath, "utf8");
  let configDirty = false;

  const baselineBot1Op = readBaselineOp(serverHome, BOT1);
  const baselineBot2Op = readBaselineOp(serverHome, BOT2);
  let bot1OppedByScenario = false;

  const mock = createMockLlm();
  // 検査用の復号ビュー: 生 JSON のままでは本文中の改行が "\n"（2文字）になり、
  // 行頭アンカー (^) や複数行前提の検査が壊れる（2026-12-19 Run1 step9 で実証）。
  // req.payloadText（メモリ内生保持）はそのまま保持し、ここでのみ parse して
  // messages[].content を "\n" 連結した実プロンプト本文を返す。
  // content が文字列でない形式（parts配列）にも対応し、parse できない場合は raw へ戻す。
  const payloadOf = (req) => {
    const raw = req && req.payloadText ? req.payloadText : "";
    if (!raw) return "";
    try {
      const parsed = JSON.parse(raw);
      if (!parsed || !Array.isArray(parsed.messages)) return raw;
      const texts = [];
      for (const message of parsed.messages) {
        const content = message && "content" in message ? message.content : "";
        if (typeof content === "string") {
          texts.push(content);
        } else if (Array.isArray(content)) {
          for (const part of content) {
            if (part && typeof part.text === "string") texts.push(part.text);
            else if (typeof part === "string") texts.push(part);
          }
        }
      }
      return texts.join("\n");
    } catch {
      return raw;
    }
  };

  let bot1 = null;
  let bot2 = null;
  let bot1Ended = false;
  const heard1 = [];
  const heard2 = [];
  const actionBarPackets1 = [];
  const actionBarPackets2 = [];
  let actionBarBaseline1 = 0;
  let actionBarBaseline2 = 0;
  const lastCommandAt = new Map();
  // 本人別に最新の同意ボタン実行コマンド（nonce 含むためメモリ専用・非出力）。
  const consentStore1 = { grant: null, deny: null };
  const consentStore2 = { grant: null, deny: null };

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  function attachCollector(bot, heard) {
    bot.on("messagestr", (message) => {
      const text = strip(String(message ?? ""));
      if (text) heard.push({ at: Date.now(), text });
    });
  }

  function attachConsentWalker(bot, store) {
    bot.on("message", (message) => {
      try {
        collectConsentCommands(message, store);
      } catch {
        // 採取失敗は無視する（行動確認側で検出される）。
      }
    });
  }

  function attachActionBarCollector(bot, log) {
    const push = (raw) => {
      try {
        const text = strip(extractComponentText(raw)).slice(0, 300);
        const now = Date.now();
        for (let i = log.length - 1; i >= 0; i -= 1) {
          if (now - log[i].at >= 250) break;
          if (log[i].text === text) return;
        }
        log.push({ at: now, text });
      } catch {
        // ignore malformed action_bar packet
      }
    };
    const onRaw = (pkt) => push(pkt?.text ?? pkt);
    for (const name of ["set_action_bar_text", "action_bar"]) {
      try {
        bot._client?.on(name, onRaw);
      } catch {
        // raw リスナが付けられなくても bot "actionBar" 側で採取する
      }
    }
    bot.on("actionBar", (chat) => push(chat));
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

  async function waitHeardWindow(heard, fromIndex, waitMs) {
    await ctx.sleep(waitMs);
    return heard.slice(fromIndex).map((entry) => entry.text).join("\n");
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

  // 周期アクションバー送信元（FuguCore / FuguCombat）を抑止するチャネルを登録する（b272 と同手法）。
  async function registerQuietChannels(bot) {
    bot._client.write("custom_payload", {
      channel: "minecraft:register",
      data: Buffer.from("fugu:state_s2c\0fugu:combat_state_s2c\0", "utf8"),
    });
    await ctx.sleep(1500);
  }

  async function joinBot(name, heard, store, actionLog) {
    const logWait = ctx.log.waitFor(joinPattern(name), 90_000);
    const bot = await ctx.bots.join(name, 90_000);
    await logWait;
    attachCollector(bot, heard);
    attachConsentWalker(bot, store);
    attachActionBarCollector(bot, actionLog);
    await registerQuietChannels(bot);
    return bot;
  }

  // config.yml の dotted キー（field / section.field）を書き換える（行単位・改行/コメント保持）。
  function rewriteConfigText(text, dottedValues) {
    const nl = text.includes("\r\n") ? "\r\n" : "\n";
    const trailing = text.endsWith("\n");
    const lines = text.split(/\r?\n/);
    if (trailing) lines.pop();
    function setTop(field, value) {
      const re = new RegExp(`^(${field.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\s*:\\s*)(\\S+)(.*)$`);
      for (let i = 0; i < lines.length; i += 1) {
        if (re.test(lines[i])) {
          lines[i] = lines[i].replace(re, `$1${value}$3`);
          return true;
        }
      }
      return false;
    }
    function setSectionField(section, field, value) {
      let sectionAt = -1;
      for (let i = 0; i < lines.length; i += 1) {
        if (lines[i] === `${section}:` || lines[i].startsWith(`${section}:`)) {
          if (/^\S/.test(lines[i])) {
            sectionAt = i;
            break;
          }
        }
      }
      if (sectionAt < 0) throw new Error(`config section ${section} が見つかりません`);
      let end = lines.length;
      for (let i = sectionAt + 1; i < lines.length; i += 1) {
        if (/^[A-Za-z0-9_-]+:\s*(#.*)?$/.test(lines[i]) || /^[A-Za-z0-9_-]+:\s+\S/.test(lines[i])) {
          end = i;
          break;
        }
      }
      const fieldRe = new RegExp(`^(\\s+)${field.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\s*:\\s*(\\S+)(.*)$`);
      for (let i = sectionAt + 1; i < end; i += 1) {
        if (fieldRe.test(lines[i])) {
          lines[i] = lines[i].replace(fieldRe, `$1${field}: ${value}$3`);
          return;
        }
      }
      lines.splice(sectionAt + 1, 0, `  ${field}: ${value}`);
    }
    for (const [dotted, value] of Object.entries(dottedValues)) {
      const parts = dotted.split(".");
      if (parts.length === 1) {
        if (!setTop(parts[0], value)) throw new Error(`config key ${dotted} が見つかりません`);
      } else if (parts.length === 2) {
        setSectionField(parts[0], parts[1], value);
      } else {
        throw new Error(`bad dotted key: ${dotted}`);
      }
    }
    return lines.join(nl) + (trailing ? nl : "");
  }

  function writeConfigText(text) {
    fs.writeFileSync(configPath, text, "utf8");
    configDirty = text !== originalConfigText;
  }

  async function reloadAi() {
    await ensureCommandGap(BOT1);
    const from = heard1.length;
    sendChat(bot1, BOT1, "/ai reload");
    return waitHeardSinceOptional(
      heard1,
      from,
      (text) => /再読込|リロード|reload|読み込/i.test(text),
      15_000
    );
  }

  async function restoreConfigAndReload() {
    writeConfigText(originalConfigText);
    const line = await reloadAi();
    return line ? "復元+reload済み" : "復元+reload送信済み（確認文言なし）";
  }

  function heardContains(from, heard, needle) {
    return heard.slice(from).some((entry) => entry.text.includes(needle));
  }

  // 同意が有効か、プローブ質問の成否で判定する。同意が無ければ案内（モック不達）になる。
  // 案内が出た場合は最新 nonce を拾って本人が grant し、再同意完了を返す。
  // プローブ自体は同意なしでは送信されず、同意ありでは通常質問として消費される点に注意。
  async function ensureConsented(label) {
    mock.setMode("fast", 0);
    const reqBefore = mock.requests.length;
    const from = heard1.length;
    consentStore1.grant = null;
    await ensureCommandGap(BOT1);
    sendChat(bot1, BOT1, "/ai 同意状態の確認用プローブ質問です");
    const hitMock = async (timeoutMs) => {
      const deadline = Date.now() + timeoutMs;
      while (Date.now() < deadline) {
        if (mock.requests.length > reqBefore) return true;
        await ctx.sleep(100);
      }
      return false;
    };
    if (await hitMock(6000)) {
      return `${label}: 既存同意あり（プローブがモックへ到達）`;
    }
    // 案内が出ているはず。nonce（run_command）を拾って本人 grant する。
    await sleepUntilNonce(consentStore1, 8000).catch(() => null);
    if (!consentStore1.grant) {
      throw new Error(`${label}: 同意案内の nonce を採取できませんでした（同意ボタン未提示の可能性）`);
    }
    await ensureCommandGap(BOT1);
    const gFrom = heard1.length;
    sendChat(bot1, BOT1, `/ai consent grant ${consentStore1.grant}`);
    await waitHeardSinceOptional(
      heard1,
      gFrom,
      (text) => text.includes("同意") && /完了|しました|有効|ありがとう/.test(text),
      15_000
    );
    const guided = heardContains(from, heard1, "同意する");
    return `${label}: 再同意を実施（案内確認=${guided}）`;
  }

  async function sleepUntilNonce(store, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (store.grant) return store.grant;
      await ctx.sleep(100);
    }
    return null;
  }

  try {
    await ctx.step("0. モックLLMをループバック固定ポートで起動（使用中ならエラー停止）", async () => {
      try {
        await listenMock(mock.server, MOCK_HOST, MOCK_PORT);
      } catch (err) {
        if (err && err.code === "EADDRINUSE") {
          throw new Error(
            `モックLLM用ポート ${MOCK_PORT} が使用中です（killしません）。` +
              `既存プロセスを停止するか空きポートへ変更してから再実行してください`
          );
        }
        throw new Error(`モックLLMの起動に失敗しました（port=${MOCK_PORT}): ${err.message}`);
      }
      return `mock llm listening ${MOCK_HOST}:${MOCK_PORT}`;
    }, 30_000);

    await ctx.step("1. プラグイン有効・両Bot参加・状態正規化（同意撤回/clear/persona reset）", async () => {
      const pluginsOut = strip(await ctx.rcon.command("plugins"));
      if (!pluginsOut.includes("FuguChatAi")) {
        throw new Error(`FuguChatAi が有効ではありません: ${pluginsOut.slice(0, 400)}`);
      }
      const logText = ctx.log.textSince(0);
      if (/Error occurred while enabling FuguChatAi/.test(logText)) {
        throw new Error("FuguChatAi の有効化エラーがログにあります");
      }
      bot1 = await joinBot(BOT1, heard1, consentStore1, actionBarPackets1);
      bot1.once("end", () => {
        bot1Ended = true;
      });
      bot2 = await joinBot(BOT2, heard2, consentStore2, actionBarPackets2);
      await rcon(`op ${BOT1}`);
      bot1OppedByScenario = true;

      // 前回実行で残った同意・履歴・人格を正規化する（送信内容は合成のみ）。
      for (const [bot, name] of [
        [bot1, BOT1],
        [bot2, BOT2],
      ]) {
        for (const cmd of ["/ai consent revoke", "/ai clear", "/ai persona reset"]) {
          await ensureCommandGap(name);
          sendChat(bot, name, cmd);
          await ctx.sleep(400);
        }
      }
      // アクションバー累計検証の起点（周期送信元を抑止した後）。
      await ctx.sleep(3000);
      actionBarBaseline1 = actionBarPackets1.length;
      actionBarBaseline2 = actionBarPackets2.length;
      // 証跡にはボット名と真偽だけを残す（UUID・本文・nonceは出さない。Patrol D [P3 D-6]）。
      ctx.note(`baselineOp bot1=${baselineBot1Op} bot2=${baselineBot2Op} bots=${BOT1},${BOT2}`);
      return "FuguChatAi 有効、両Bot参加、正規化コマンド送信済み";
    }, 300_000);

    await ctx.step("2. /ai help と引数なし /ai のヘルプ（モック不達）", async () => {
      const reqBefore = mock.requests.length;
      await ensureCommandGap(BOT1);
      let from = heard1.length;
      sendChat(bot1, BOT1, "/ai help");
      // 実文言は複数行（"[AI] 使い方" に続く各行）ため、単一行条件でなく
      // 受信ウィンドウ全体を結合して検査する（ChatAiCommand.sendHelp の実出力に基づく）。
      const helpHead = await waitHeardSince(heard1, from, (t) => t.includes("使い方"), 20_000, "/ai help");
      const helpWindow = await waitHeardWindow(heard1, from, 2500);
      if (!helpWindow.includes("docs") || !helpWindow.includes("persona") || !helpWindow.includes("consent")) {
        throw new Error("/ai help の本文に docs/persona/consent の案内が揃っていません");
      }
      void helpHead;
      await ensureCommandGap(BOT1);
      from = heard1.length;
      sendChat(bot1, BOT1, "/ai");
      const bareHead = await waitHeardSince(heard1, from, (t) => t.includes("使い方"), 20_000, "引数なし /ai");
      void bareHead;
      const bareWindow = await waitHeardWindow(heard1, from, 2500);
      if (!bareWindow.includes("docs") || !bareWindow.includes("persona")) {
        throw new Error("引数なし /ai のヘルプ本文が help と同等ではありません");
      }
      if (mock.requests.length !== reqBefore) throw new Error("help でモックLLMへリクエストが送信されました");
      return `help/docs/persona 系の案内を確認（モック不達）`;
    }, 180_000);

    await ctx.step("3. /ai docs 一覧・本文・検索（モック不達）", async () => {
      const reqBefore = mock.requests.length;
      await ensureCommandGap(BOT1);
      let from = heard1.length;
      sendChat(bot1, BOT1, "/ai docs");
      const listHit = await waitHeardSinceOptional(
        heard1,
        from,
        (t) => /ガイド|docs|はじめに|生活職/.test(t),
        20_000
      );
      if (!listHit) throw new Error("/ai docs 一覧の応答が得られませんでした");
      await ensureCommandGap(BOT1);
      from = heard1.length;
      sendChat(bot1, BOT1, "/ai docs 3");
      const bodyHit = await waitHeardSince(
        heard1,
        from,
        (t) => t.includes("ガイド 3") || t.includes("ガイド3") || t.includes("[ガイド"),
        25_000,
        "/ai docs 3 本文"
      );
      await ensureCommandGap(BOT1);
      from = heard1.length;
      sendChat(bot1, BOT1, "/ai docs デイリー");
      const searchHit = await waitHeardSince(
        heard1,
        from,
        (t) => /デイリー|生活職|依頼|検索|件|ガイド/.test(t),
        20_000,
        "/ai docs デイリー 検索"
      );
      if (mock.requests.length !== reqBefore) throw new Error("docs 閲覧でモックLLMへリクエストが送信されました");
      return "一覧・番号3本文・デイリー検索の応答を確認（モック不達）";
    }, 240_000);

    await ctx.step("4. 同意なし質問は送信されず本人へ案内（他人の nonce は効かない）", async () => {
      const reqBefore = mock.requests.length;
      consentStore1.grant = null;
      consentStore1.deny = null;
      await ensureCommandGap(BOT1);
      let from1 = heard1.length;
      let from2 = heard2.length;
      sendChat(bot1, BOT1, "/ai 今日のデイリー依頼の受け方を教えてください");
      const guide = await waitHeardSince(
        heard1,
        from1,
        (t) => t.includes("同意") && (t.includes("同意する") || t.includes("送信先") || t.includes("撤回")),
        25_000,
        "同意案内"
      );
      await sleepUntilNonce(consentStore1, 5000).catch(() => null);
      if (!consentStore1.grant) {
        throw new Error("同意ボタンの grant コマンド（nonce）を採取できませんでした");
      }
      await ctx.sleep(2500);
      if (mock.requests.length !== reqBefore) {
        throw new Error("同意なし質問がモックLLMへ送信されました（送信前同意ゲート違反）");
      }
      if (heardContains(from2, heard2, "同意する")) {
        throw new Error("同意案内が質問者以外（bot2）にも表示されました（本人限定違反）");
      }
      // BOT2 が BOT1 の nonce で grant を試みても効かないこと（行動で確認する）。
      const stolenNonce = consentStore1.grant;
      await ensureCommandGap(BOT2);
      sendChat(bot2, BOT2, `/ai consent grant ${stolenNonce}`);
      await ctx.sleep(2000);
      await ensureCommandGap(BOT1);
      from1 = heard1.length;
      const reqBefore2 = mock.requests.length;
      sendChat(bot1, BOT1, "/ai 今日のデイリー依頼の受け方を教えてください");
      await waitHeardSinceOptional(heard1, from1, (t) => t.includes("同意"), 15_000);
      await ctx.sleep(2000);
      if (mock.requests.length !== reqBefore2) {
        throw new Error("他人の nonce で同意が成立してしまいました（本人限定違反）");
      }
      return "同意案内は本人のみ・モック不達・他人nonce無効を確認";
    }, 240_000);

    await ctx.step("5. 本人 grant で同意成立（以降の質問がモックへ届く）", async () => {
      if (!consentStore1.grant) throw new Error("grant nonce が保持されていません（ステップ4の失敗）");
      await ensureCommandGap(BOT1);
      const from = heard1.length;
      sendChat(bot1, BOT1, `/ai consent grant ${consentStore1.grant}`);
      const done = await waitHeardSinceOptional(
        heard1,
        from,
        (t) => t.includes("同意") && /完了|しました|有効|ありがとう/.test(t),
        20_000
      );
      await ensureCommandGap(BOT1);
      const from2 = heard1.length;
      sendChat(bot1, BOT1, "/ai consent");
      const state = await waitHeardSinceOptional(heard1, from2, (t) => t.includes("[AI]"), 20_000);
      ctx.note(`同意完了文言あり=${Boolean(done)} 同意状態応答あり=${Boolean(state)}`);
      return "本人 grant 送信済み・同意状態の応答を確認（成否は次ステップの到達で確定）";
    }, 180_000);

    let slowToken = "";
    await ctx.step("6. 遅いモックで段階表示→回答、本人限定、履歴確定", async () => {
      mock.setMode("slow", 2500);
      const reqBefore = mock.requests.length;
      const from1 = heard1.length;
      const from2 = heard2.length;
      const sentAt = Date.now();
      await ensureCommandGap(BOT1);
      sendChat(bot1, BOT1, "/ai 今日のデイリー依頼の受け方を教えてください");
      const answer = await waitHeardSince(
        heard1,
        from1,
        (t) => t.includes("MOCKANSWER-"),
        30_000,
        "遅いモックの回答"
      );
      const slice = heard1.slice(from1).map((e) => e.text);
      const stages = ["質問を受け付けました", "思考中", "調査中", "回答を作成中"].filter((s) =>
        slice.some((t) => t.includes(s))
      );
      if (stages.length < 2) {
        throw new Error(`段階表示が不足しています（検出=${stages.join(",")} / 行数=${slice.length}）`);
      }
      const m = answer.match(/MOCKANSWER-\d+/);
      slowToken = m ? m[0] : "";
      if (heardContains(from2, heard2, "MOCKANSWER-") || heardContains(from2, heard2, "思考中")) {
        throw new Error("回答・段階表示が質問者以外（bot2）にも表示されました（本人限定違反）");
      }
      const req = mock.requests[reqBefore];
      if (!req) throw new Error("モックリクエストが記録されていません");
      const payload = payloadOf(req);
      // 実データブロックの有無は開閉タグのペアで判定する（固定安全ルールが
      // 説明文としてリテラル "<player_data>" を含むため、単なる includes では
      // 常にtrueになり誤判定する。step17 と同基準に統一）。
      const pdMatch = payload.match(/<player_data>([\s\S]*?)<\/player_data>/);
      const flags = {
        requests: mock.requests.length - reqBefore,
        identityRequested: req.identityRequested,
        hasPlayerDataTag: Boolean(pdMatch),
        hasBalanceHeading: payload.includes("所持金"),
        hasBotName: payload.includes(BOT1) || payload.includes(BOT2),
        hasUuid: UUID_RE.test(payload),
        elapsedMs: Date.now() - sentAt,
      };
      ctx.note(`slow payload flags=${JSON.stringify(flags)} hasPlayerDataBlock=${Boolean(pdMatch)} stages=${stages.join(",")}`);
      if (flags.hasBotName || flags.hasUuid) {
        throw new Error("送信ペイロードに Bot 名または UUID が混入しています");
      }
      if (pdMatch && pdMatch[1].includes("所持金")) {
        throw new Error("Life 質問で所持金項目が player_data へ送信されました（主題外項目の混入）");
      }
      // 履歴確定の確認（モデルへは送られない）。
      const reqBeforeHist = mock.requests.length;
      await ensureCommandGap(BOT1);
      const hFrom = heard1.length;
      sendChat(bot1, BOT1, "/ai history 5");
      const histText = await waitHeardWindow(heard1, hFrom, 5000);
      if (mock.requests.length !== reqBeforeHist) throw new Error("history 表示でモックへ送信が発生しました");
      if (slowToken && !histText.includes(slowToken)) {
        throw new Error("成功回答が /ai history に確定していません");
      }
      return `段階=${stages.join(",")} 本人限定・履歴確定を確認（所要約 ${flags.elapsedMs}ms）`;
    }, 240_000);

    await ctx.step("7. 速いモック＋/a 短縮形で即応（段階は省略され得る）", async () => {
      mock.setMode("fast", 0);
      const reqBefore = mock.requests.length;
      const from1 = heard1.length;
      const sentAt = Date.now();
      await ensureCommandGap(BOT1);
      sendChat(bot1, BOT1, "/a 速いモックへの短縮形テスト質問です");
      const answer = await waitHeardSince(heard1, from1, (t) => t.includes("MOCKANSWER-"), 20_000, "/a 短縮形の回答");
      const elapsed = Date.now() - sentAt;
      if (mock.requests.length !== reqBefore + 1) throw new Error("/a 短縮形でモック送信が1件ではありません");
      const headerOk = heard1.slice(from1).some((e) => e.text.includes("フグAI") || e.text.includes("[AI]"));
      ctx.note(`fast elapsedMs=${elapsed} headerLine=${headerOk} answerSeen=${answer.includes("MOCKANSWER-")}`);
      return "/a 短縮形・即応を確認";
    }, 180_000);

    await ctx.step("8. 人格設定→system反映→reset（ローカル経路）", async () => {
      mock.setMode("fast", 0);
      await ensureCommandGap(BOT1);
      let from = heard1.length;
      sendChat(bot1, BOT1, `/ai persona ${PERSONA_SENTINEL}として案内して`);
      await waitHeardSinceOptional(heard1, from, (t) => /保存|設定|完了|反映/.test(t), 15_000);

      let reqBefore = mock.requests.length;
      await ensureCommandGap(BOT1);
      from = heard1.length;
      sendChat(bot1, BOT1, "/ai 人格反映テストの質問です");
      await waitHeardSince(heard1, from, (t) => t.includes("MOCKANSWER-"), 20_000, "人格設定後の回答");
      let req = mock.requests[reqBefore];
      const personaSeen = req ? payloadOf(req).includes(PERSONA_SENTINEL) : false;
      const customHeader = heard1.slice(from).some((e) => e.text.includes("[AI]"));
      if (!personaSeen) throw new Error("設定した人格センチネルがローカル経路の送信内容に含まれていません");
      if (!customHeader) throw new Error("カスタム人格時の回答ヘッダ [AI] が確認できませんでした");

      await ensureCommandGap(BOT1);
      from = heard1.length;
      sendChat(bot1, BOT1, "/ai persona reset");
      await waitHeardSinceOptional(heard1, from, (t) => /初期|既定|リセット|戻し|完了/.test(t), 15_000);

      reqBefore = mock.requests.length;
      await ensureCommandGap(BOT1);
      from = heard1.length;
      sendChat(bot1, BOT1, "/ai 人格リセット後の質問です");
      await waitHeardSince(heard1, from, (t) => t.includes("MOCKANSWER-"), 20_000, "人格リセット後の回答");
      req = mock.requests[reqBefore];
      const personaAfterReset = req ? payloadOf(req).includes(PERSONA_SENTINEL) : false;
      const defaultHeader = heard1.slice(from).some((e) => e.text.includes("フグAI"));
      if (personaAfterReset) throw new Error("persona reset 後も旧人格センチネルが送信されています");
      ctx.note(`personaSeen=${personaSeen} customHeader=${customHeader} defaultHeader=${defaultHeader}`);
      return "人格の反映（[AI] ヘッダ）と reset を確認";
    }, 300_000);

    await ctx.step("9. ハンター質問: 2系統の型付き項目、座標/自由文アイテムの非混入", async () => {
      mock.setMode("fast", 0);
      // 座標センチネル: 既知座標へ立たせ、その文字列が送信されないことを見る。
      await rcon(`tp ${BOT1} ${COORD_SENTINEL} 150 10000.5`);
      await ctx.sleep(800);
      // 自由文アイテムセンチネル（ベストエフォート。投入確認できなければ検査をスキップして明記）。
      let freeItemSeeded = false;
      try {
        await rcon(
          `give ${BOT1} minecraft:stone[minecraft:custom_name='{"text":"${FREE_ITEM_SENTINEL}"}'] 1`
        );
        await ctx.sleep(1500);
        const items = bot1?.inventory?.items?.() ?? [];
        freeItemSeeded = items.some((item) => String(item?.customName ?? item?.name ?? "").includes(FREE_ITEM_SENTINEL));
      } catch {
        freeItemSeeded = false;
      }
      const reqBefore = mock.requests.length;
      await ensureCommandGap(BOT1);
      const from = heard1.length;
      sendChat(bot1, BOT1, "/ai ハンターのレベルとあと何XPで次のレベルか教えてください");
      await waitHeardSince(heard1, from, (t) => t.includes("MOCKANSWER-"), 25_000, "ハンター質問の回答");
      const req = mock.requests[reqBefore];
      if (!req) throw new Error("ハンター質問のモックリクエストが記録されていません");
      const payload = payloadOf(req);
      // 2系統を別々に照合する（Patrol D [P2 D-3]）。形式は PlayerDataSnapshot の
      // 実出力に基づく: Combatハンターは戦闘職セクションの
      // 「・戦闘職<名>: XP …、算出SP …、次レベルまで残り…」行、Jobsハンターは
      // 「Jobsの職業」セクションの「・<Hunter|ハンター>: レベル…、現在XP…、次レベルまで残り…」行。
      const pdMatch = payload.match(/<player_data>([\s\S]*?)<\/player_data>/);
      const pd = pdMatch ? pdMatch[1] : "";
      const hasCombatHunter = /^・戦闘職[^\n]*: XP [^\n]*、算出SP [^\n]*、次レベルまで残り/m.test(pd);
      const hasJobsSection = pd.includes("Jobsの職業");
      const hasJobsHunter =
        hasJobsSection && /^・[^\n]*(?:Hunter|ハンター)[^\n]*レベル[^\n]*現在XP[^\n]*次レベルまで残り/m.test(pd);
      const hasCoord = payload.includes(COORD_SENTINEL);
      const hasFreeItem = payload.includes(FREE_ITEM_SENTINEL);
      const hasUuid = UUID_RE.test(payload);
      ctx.note(
        `hunter payload: playerData=${Boolean(pdMatch)} combatHunter=${hasCombatHunter} ` +
          `jobsSection=${hasJobsSection} jobsHunter=${hasJobsHunter} coordSentinel=${hasCoord} ` +
          `freeItemSeeded=${freeItemSeeded} freeItemInPayload=${hasFreeItem} uuid=${hasUuid}`
      );
      if (!pdMatch) {
        throw new Error("ハンター質問で <player_data> が送信されていません（ローカル経路の型付き項目欠落）");
      }
      if (!hasCombatHunter) {
        throw new Error("Combatハンター行（XP/算出SP/次レベルまで残り）が <player_data> に見つかりません");
      }
      if (!hasJobsHunter) {
        throw new Error("Jobsハンター行（レベル/現在XP/次レベルまで残り）が <player_data> に見つかりません");
      }
      if (hasCoord) throw new Error("正確な座標のセンチネルが送信ペイロードに混入しています");
      if (freeItemSeeded && hasFreeItem) throw new Error("自由文アイテム名のセンチネルが送信ペイロードに混入しています");
      if (hasUuid) throw new Error("UUID が送信ペイロードに混入しています");
      return "ハンター項目の到達と座標/UUID/自由文の非混入を確認";
    }, 240_000);

    await ctx.step("10. CD即時再送はモックへ届かない（抑止の確認）", async () => {
      mock.setMode("fast", 0);
      const reqBefore = mock.requests.length;
      const from = heard1.length;
      // 意図的に間隔を空けず連続送信する（b261 ステップ6と同方針。MC側抑制も許容し、
      // PASS 条件は「追加のリクエストがモックに届かない」こと）。
      await ensureCommandGap(BOT1);
      sendChat(bot1, BOT1, "/ai CD確認用の質問です");
      await waitHeardSinceOptional(heard1, from, (t) => t.includes("MOCKANSWER-"), 15_000);
      sendChat(bot1, BOT1, "/ai CD確認用の連続質問です");
      const cdLine = await waitHeardSinceOptional(
        heard1,
        from,
        (t) => /少し待ってください|待って|クールダウン|あと .* 秒/.test(t),
        6000
      );
      await ctx.sleep(3000);
      let rejoinedNote = "";
      if (bot1Ended || !bot1?.entity) {
        ctx.note("連投で bot1 が切断されたため再参加します（抑止確認はモック件数で行います）");
        bot1 = await joinBot(BOT1, heard1, consentStore1, actionBarPackets1);
        bot1.once("end", () => {
          bot1Ended = true;
        });
        rejoinedNote = "bot1再参加済み";
      }
      const got = mock.requests.length - reqBefore;
      ctx.note(`cdLineSeen=${Boolean(cdLine)} mockDelta=${got} ${rejoinedNote}`);
      if (got > 1) throw new Error(`CD即時再送でモック送信が増えました（delta=${got}）`);
      return `CD抑止を確認（追加送信なし${cdLine ? "・CD文言あり" : "・CD文言は未受信（MC側抑制の可能性）"}）${rejoinedNote}`;
    }, 180_000);

    // 飛行中の中断系共通: 遅いモックで質問を飛ばし、11秒以上の間隔を置いて中断コマンドを送る。
    async function inFlightInterrupt(interruptCmd, label) {
      mock.setMode("slow", 20_000);
      const reqBefore = mock.requests.length;
      const completedBefore = mock.completedCount;
      await ensureCommandGap(BOT1);
      const from = heard1.length;
      const sentAt = Date.now();
      sendChat(bot1, BOT1, "/ai 飛行中中断テストの質問です");
      await waitHeardSinceOptional(heard1, from, (t) => t.includes("思考中") || t.includes("受け付け"), 8000);
      // コマンド間隔を満たしてから中断コマンドを送る（モックはまだ未完了のはず）。
      const elapsedBeforeInterrupt = Date.now() - sentAt;
      if (elapsedBeforeInterrupt < COMMAND_GAP_MS) {
        await ctx.sleep(COMMAND_GAP_MS - elapsedBeforeInterrupt);
      }
      if (interruptCmd) {
        sendChat(bot1, BOT1, interruptCmd);
      }
      // モック完了（20秒）+ 猶予まで、対象トークンの表示が無いことを見る。
      const deadline = Date.now() + 30_000;
      while (Date.now() < deadline) {
        if (mock.completedCount > completedBefore) break;
        await ctx.sleep(200);
      }
      await ctx.sleep(5000);
      const answered = heardContains(from, heard1, "MOCKANSWER-");
      const reqDelta = mock.requests.length - reqBefore;
      ctx.note(`${label}: answeredAfterInterrupt=${answered} mockRequests=${reqDelta}`);
      return { answered, reqDelta, from };
    }

    await ctx.step("11. clear 飛行中: 旧回答は保存・表示・次回文脈へ復活しない", async () => {
      const { answered } = await inFlightInterrupt("/ai clear", "clear-flight");
      if (answered) throw new Error("clear 後に旧要求の回答が表示されました（旧世代出力の復活）");
      // 履歴に無いこと（トークンは直近の成功分も含め clear 済みのはず）。
      await ensureCommandGap(BOT1);
      const hFrom = heard1.length;
      sendChat(bot1, BOT1, "/ai history 20");
      const histText = await waitHeardWindow(heard1, hFrom, 5000);
      if (histText.includes("MOCKANSWER-")) {
        throw new Error("clear 後の /ai history に旧回答トークンが残っています");
      }
      // 次回質問のペイロードに旧文脈（直前の成功トークン）が復活していないこと。
      mock.setMode("fast", 0);
      const reqBefore = mock.requests.length;
      await ensureCommandGap(BOT1);
      const from = heard1.length;
      sendChat(bot1, BOT1, "/ai clear後の確認質問です");
      await waitHeardSince(heard1, from, (t) => t.includes("MOCKANSWER-"), 20_000, "clear後質問の回答");
      const req = mock.requests[reqBefore];
      const payload = req ? payloadOf(req) : "";
      if (slowToken && payload.includes(slowToken)) {
        throw new Error("clear した旧履歴トークンが次回送信文脈に復活しています");
      }
      return "clear 飛行中の旧出力抑止・履歴消去・文脈非復活を確認";
    }, 300_000);

    await ctx.step("12. 同意撤回 飛行中: 旧出力なし→案内→再同意で復旧", async () => {
      const { answered } = await inFlightInterrupt("/ai consent revoke", "revoke-flight");
      if (answered) throw new Error("同意撤回後に旧要求の回答が表示されました");
      // 撤回後は再び案内が出てモックへ届かないこと。
      mock.setMode("fast", 0);
      const reqBefore = mock.requests.length;
      consentStore1.grant = null;
      await ensureCommandGap(BOT1);
      const from = heard1.length;
      sendChat(bot1, BOT1, "/ai 撤回後の確認質問です");
      await waitHeardSinceOptional(heard1, from, (t) => t.includes("同意"), 15_000);
      await ctx.sleep(2000);
      if (mock.requests.length !== reqBefore) throw new Error("撤回後に質問がモックへ送信されました");
      // 再同意して復旧する。
      const note = await ensureConsented("12-reconsent");
      await ensureCommandGap(BOT1);
      const from2 = heard1.length;
      const reqBefore2 = mock.requests.length;
      sendChat(bot1, BOT1, "/ai 再同意後の確認質問です");
      await waitHeardSince(heard1, from2, (t) => t.includes("MOCKANSWER-"), 20_000, "再同意後質問の回答");
      if (mock.requests.length !== reqBefore2 + 1) throw new Error("再同意後にモックへ届いていません");
      return `撤回飛行中抑止・撤回後の無送信・再同意復旧を確認（${note}）`;
    }, 300_000);

    await ctx.step("13. 失敗系: HTTP500/不正JSON/非identity/タイムアウトは履歴を作らない", async () => {
      const failureLines = [];
      const failureTokens = [];
      const cases = [
        ["error500", 0, 25_000],
        ["badjson", 0, 25_000],
        ["nonidentity", 0, 25_000],
        ["timeout", 45_000, 60_000],
      ];
      for (const [mode, delay] of cases) {
        mock.setMode(mode, delay);
        const reqBefore = mock.requests.length;
        await ensureCommandGap(BOT1);
        const from = heard1.length;
        sendChat(bot1, BOT1, `/ai 失敗系テスト（${mode}）の質問です`);
        const line = await waitHeardSinceOptional(
          heard1,
          from,
          (t) => /取得できませんでした|処理結果を確認中|応答を取得|失敗|できませんでした|確認中/.test(t),
          delay > 0 ? 50_000 : 25_000
        );
        if (!line) throw new Error(`${mode}: 失敗系の案内が得られませんでした`);
        failureLines.push(`${mode}=案内あり`);
        if (mock.requests.length <= reqBefore) {
          throw new Error(`${mode}: モックへリクエストが届いていません（失敗系の前提が崩壊）`);
        }
        failureTokens.push(`MOCKANSWER-${reqBefore + 1}`);
      }
      // いずれの失敗トークンも履歴に入っていないこと（直近20ターン表示で全数検査）。
      await ensureCommandGap(BOT1);
      const hFrom = heard1.length;
      sendChat(bot1, BOT1, "/ai history 20");
      const histText = await waitHeardWindow(heard1, hFrom, 5000);
      // 直近の成功トークン（12の再同意後）は残ってよいが、失敗系3モードの識別は
      // シーケンス番号が隣接するため、成功数と照らして「失敗分が増えていない」ことを見る。
      const histTokens = histText.match(/MOCKANSWER-\d+/g) ?? [];
      const leaked = failureTokens.filter((token) => histText.includes(token));
      ctx.note(`failure history tokens=${histTokens.length} leaked=${leaked.length} lines=${failureLines.join(",")}`);
      if (leaked.length > 0) throw new Error("失敗系のトークンが履歴に残っています（失敗を成功として確定）");
      return `失敗系4種の案内と非履歴化を確認（${failureLines.join(" / ")}）`;
    }, 420_000);

    await ctx.step("13b. タイムアウト後に自動再送されない＋通常質問へ復旧（予算保留の間接確認）", async () => {
      // Patrol D [P2 D-1] の低リスク追加分。予算台帳の UNKNOWN_PENDING そのものの
      // 表示は /ai status に無い（ChatAiCommand.handleStatus の出力に予算行が無いことを
      // ソースで確認済み）ため、チャット経路から観測できる範囲で間接確認する:
      // (1) タイムアウト後しばらくモックへ再送リクエストが飛ばない（自動再送なし）、
      // (2) 次の通常質問がそのまま成功する（保留枠で経路が詰まらない）。
      // 台帳内部状態（非解放の確定）は単体テスト（BudgetLedgerTest 等）へ委譲する。
      mock.setMode("fast", 0);
      const reqBefore = mock.requests.length;
      await ctx.sleep(35_000);
      if (mock.requests.length !== reqBefore) {
        throw new Error("タイムアウト後に自動再送リクエストがモックへ届きました（自動再送禁止違反）");
      }
      await ensureCommandGap(BOT1);
      const from = heard1.length;
      sendChat(bot1, BOT1, "/ai タイムアウト後の復旧確認質問です");
      await waitHeardSince(heard1, from, (t) => t.includes("MOCKANSWER-"), 20_000, "復旧確認の回答");
      if (mock.requests.length !== reqBefore + 1) {
        throw new Error("タイムアウト後の通常質問がモックへ届いていません（経路の詰まり）");
      }
      return "自動再送なし（35秒静観）＋通常質問の復旧を確認";
    }, 240_000);

    await ctx.step("13c. 同時2件: 他者の飛行中でも自分の質問は進み、同一人物の再質問は拒否される", async () => {
      // Patrol D [P2 D-1] の低リスク追加分（全体同時2・個人in-flight 1・通信枠の終端保持）。
      // bot2 の同意が無い場合はプローブ→nonce採取→grantで本人の同意を成立させてから測る。
      mock.setMode("fast", 0);
      consentStore2.grant = null;
      await ensureCommandGap(BOT2);
      const probeReqBefore = mock.requests.length;
      const probeFrom2 = heard2.length;
      sendChat(bot2, BOT2, "/ai 同時実行テスト前の同意確認質問です");
      const probeHit = await (async () => {
        const deadline = Date.now() + 6000;
        while (Date.now() < deadline) {
          if (mock.requests.length > probeReqBefore) return true;
          await ctx.sleep(100);
        }
        return false;
      })();
      if (!probeHit) {
        await sleepUntilNonce(consentStore2, 8000).catch(() => null);
        if (!consentStore2.grant) throw new Error("bot2 の同意案内 nonce を採取できませんでした");
        await ensureCommandGap(BOT2);
        sendChat(bot2, BOT2, `/ai consent grant ${consentStore2.grant}`);
        await waitHeardSinceOptional(
          heard2,
          probeFrom2,
          (t) => t.includes("同意") && /保存|完了|しました|有効/.test(t),
          15_000
        );
      }
      // bot1 は遅い飛行（20秒）、bot2 は即応で同時に進める。
      mock.setMode("slow", 20_000);
      const reqBeforePair = mock.requests.length;
      await ensureCommandGap(BOT1);
      const from1 = heard1.length;
      sendChat(bot1, BOT1, "/ai 同時実行テストのbot1質問です");
      // bot1 のリクエストがモックに届いて遅延モードで固定されてから即応へ切り替える
      // （モードは受信時に固定されるため、切替を先行させると bot1 も即応になってしまう）。
      {
        const deadline = Date.now() + 15_000;
        while (mock.requests.length <= reqBeforePair && Date.now() < deadline) {
          await ctx.sleep(100);
        }
        if (mock.requests.length <= reqBeforePair) {
          throw new Error("bot1 の同時実行質問がモックに届きませんでした");
        }
      }
      mock.setMode("fast", 0);
      await ensureCommandGap(BOT2);
      const from2 = heard2.length;
      sendChat(bot2, BOT2, "/ai 同時実行テストのbot2質問です");
      await waitHeardSince(heard2, from2, (t) => t.includes("MOCKANSWER-"), 20_000, "bot2 同時質問の回答");
      // bot1 飛行中に同一人物が再質問しても、個人in-flightで拒否されモックへ届かない。
      await ensureCommandGap(BOT1);
      const from1b = heard1.length;
      const reqBeforeDup = mock.requests.length;
      sendChat(bot1, BOT1, "/ai 同時実行中のbot1再質問です");
      const refusalLine = await waitHeardSinceOptional(
        heard1,
        from1b,
        (t) => t.includes("前の質問に回答を作成中です"),
        10_000
      );
      await ctx.sleep(3000);
      if (mock.requests.length !== reqBeforeDup) {
        throw new Error("個人in-flight中の再質問がモックへ送信されました（個人同時1件違反）");
      }
      // bot1 の元の回答が届き（通信枠の終端保持）、続く質問が通常どおり動く（枠解放）。
      await waitHeardSince(heard1, from1, (t) => t.includes("MOCKANSWER-"), 35_000, "bot1 遅い質問の回答");
      await ensureCommandGap(BOT1);
      const from3 = heard1.length;
      sendChat(bot1, BOT1, "/ai 同時実行後の確認質問です");
      await waitHeardSince(heard1, from3, (t) => t.includes("MOCKANSWER-"), 20_000, "枠解放後の質問の回答");
      ctx.note(
        `concurrency: pairRequests=${mock.requests.length - reqBeforePair} ` +
          `refusalLineSeen=${Boolean(refusalLine)} bot2ProbeHit=${probeHit}`
      );
      return "同時2件の並行・個人in-flight拒否・枠解放を確認";
    }, 420_000);

    await ctx.step("14. 切断/再接続: 自動転送なし・切断後の確定は履歴にも載らない", async () => {
      mock.setMode("slow", 8000);
      const reqBefore = mock.requests.length;
      const disconnectToken = `MOCKANSWER-${reqBefore + 1}`;
      await ensureCommandGap(BOT1);
      sendChat(bot1, BOT1, "/ai 切断テスト用の遅い質問です");
      await ctx.sleep(2000);
      bot1.quit("b270 disconnect step");
      await ctx.sleep(12000); // モック完了（8秒）後まで待つ
      bot1Ended = false;
      bot1 = await joinBot(BOT1, heard1, consentStore1, actionBarPackets1);
      bot1.once("end", () => {
        bot1Ended = true;
      });
      const rejoinFrom = heard1.length;
      await ctx.sleep(3000);
      const autoForwarded = heard1.slice(rejoinFrom).some((e) => e.text.includes(disconnectToken));
      if (autoForwarded) {
        throw new Error("切断前に確定しなかった回答が再ログインへ自動転送されました");
      }
      await ensureCommandGap(BOT1);
      const hFrom = heard1.length;
      sendChat(bot1, BOT1, "/ai history 20");
      const histText = await waitHeardWindow(heard1, hFrom, 5000);
      ctx.note(`disconnect tokenInHistory=${histText.includes(disconnectToken)} autoForwarded=${autoForwarded}`);
      if (histText.includes(disconnectToken)) {
        throw new Error("切断後に完了した回答が履歴へ確定しています（切断後の成功確定）");
      }
      return "切断/再接続で自動転送なし・切断後の確定なしを確認";
    }, 300_000);

    await ctx.step("15. reload 飛行中: 旧出力抑止と reload 後の通常動作", async () => {
      const { answered } = await inFlightInterrupt("/ai reload", "reload-flight");
      if (answered) throw new Error("reload 後に旧要求の回答が表示されました");
      mock.setMode("fast", 0);
      const note = await ensureConsented("15-after-reload");
      await ensureCommandGap(BOT1);
      const from = heard1.length;
      sendChat(bot1, BOT1, "/ai reload後の確認質問です");
      await waitHeardSince(heard1, from, (t) => t.includes("MOCKANSWER-"), 20_000, "reload後質問の回答");
      return `reload 飛行中抑止と復旧を確認（${note}）`;
    }, 300_000);

    await ctx.step("16. /ai status は読取専用（非管理者は拒否・状態不変）", async () => {
      const reqBefore = mock.requests.length;
      await ensureCommandGap(BOT1);
      let from = heard1.length;
      sendChat(bot1, BOT1, "/ai status");
      const s1 = await waitHeardSinceOptional(heard1, from, (t) => t.includes("[AI]"), 20_000);
      if (!s1) throw new Error("/ai status の応答が得られませんでした");
      await ensureCommandGap(BOT1);
      from = heard1.length;
      sendChat(bot1, BOT1, "/ai status");
      const s2 = await waitHeardSinceOptional(heard1, from, (t) => t.includes("[AI]"), 20_000);
      if (!s2) throw new Error("/ai status の2回目の応答が得られませんでした");
      if (mock.requests.length !== reqBefore) throw new Error("status 実行でモック送信が発生しました");
      let denyNote = "bot2拒否を確認";
      if (baselineBot2Op === true) {
        denyNote = "bot2 が開始時点で OP のため拒否確認はスキップ（ベースラインOP）";
      } else {
        await ensureCommandGap(BOT2);
        const from2 = heard2.length;
        sendChat(bot2, BOT2, "/ai status");
        const denied = await waitHeardSinceOptional(
          heard2,
          from2,
          (t) => /権限|permission/i.test(t),
          15_000
        );
        if (!denied) throw new Error("非管理者（bot2）の /ai status が拒否されませんでした");
      }
      // status が状態を変えていないこと: 直後の質問がそのまま届く。
      mock.setMode("fast", 0);
      await ensureCommandGap(BOT1);
      const from3 = heard1.length;
      sendChat(bot1, BOT1, "/ai status後の確認質問です");
      await waitHeardSince(heard1, from3, (t) => t.includes("MOCKANSWER-"), 20_000, "status後質問の回答");
      return `status 読取専用を確認（${denyNote}）`;
    }, 300_000);

    await ctx.step("17. 外部相当経路: 履歴・人格・player_data を送らない（復元付き）", async () => {
      // ローカルで人格センチネルを再設定してから外部相当へ切り替える。
      await ensureCommandGap(BOT1);
      let from = heard1.length;
      sendChat(bot1, BOT1, `/ai persona ${PERSONA_SENTINEL}として案内して`);
      await waitHeardSinceOptional(heard1, from, (t) => /保存|設定|完了|反映/.test(t), 15_000);

      writeConfigText(
        rewriteConfigText(originalConfigText, {
          provider: "sarashina",
          "sarashina.base-url": '"http://127.0.0.1:28999/v1"',
          "sarashina.external-enabled": "true",
          "sarashina.personal-data": "false",
          "budget.max-cost-micros-per-day": "1000000",
          "budget.input-cost-micros-per-mtok": "1000",
          "budget.output-cost-micros-per-mtok": "1000",
        })
      );
      const reloadLine = await reloadAi();
      try {
        mock.setMode("fast", 0);
        const consented = await ensureConsented("17-external");
        const reqBefore = mock.requests.length;
        await ensureCommandGap(BOT1);
        from = heard1.length;
        sendChat(bot1, BOT1, "/ai 外部経路での送信項目確認の質問です");
        await waitHeardSince(heard1, from, (t) => t.includes("MOCKANSWER-"), 25_000, "外部相当の回答");
        const req = mock.requests[reqBefore];
        if (!req) throw new Error("外部相当でモックリクエストが記録されていません");
        const payload = payloadOf(req);
        // 実データブロックは開閉タグのペアで判定する。固定安全ルール
        // （ChatPromptBuilder.safetySystemText）の説明文がリテラル
        // "<player_data>" を含むため、単なる includes では常にtrueになり
        // 誤失敗する（2026-12-19 Run1 step17 で実証）。外部経路
        // （personal-data:false）では承認カテゴリが空でブロック自体が出ない。
        const pdMatch = payload.match(/<player_data>([\s\S]*?)<\/player_data>/);
        const flags = {
          hasPersonaSentinel: payload.includes(PERSONA_SENTINEL),
          hasPlayerDataBlock: Boolean(pdMatch),
          // 履歴非送信の実検査: 過去回答の合成トークンが外部ペイロードに
          // 含まれていれば履歴が送られたことになる（設計§7.3-5 / 追加§2.2）。
          hasHistoryToken: /MOCKANSWER-\d+/.test(payload),
          hasBotName: payload.includes(BOT1) || payload.includes(BOT2),
          hasUuid: UUID_RE.test(payload),
          identityRequested: req.identityRequested,
        };
        ctx.note(`external flags=${JSON.stringify(flags)} reloaded=${Boolean(reloadLine)} ${consented}`);
        if (flags.hasPersonaSentinel) throw new Error("外部経路で人格が送信されました（常時非送信違反）");
        if (flags.hasHistoryToken) throw new Error("外部経路で会話履歴（過去回答トークン）が送信されました（履歴常時非送信違反）");
        if (flags.hasPlayerDataBlock) throw new Error("外部経路（personal-data:false）で player_data 実データブロックが送信されました");
        if (flags.hasBotName || flags.hasUuid) throw new Error("外部経路のペイロードに Bot 名/UUID が混入しています");
        return `外部相当で履歴・人格・個人データの非送信を確認（${consented}）`;
      } finally {
        await restoreConfigAndReload();
      }
    }, 360_000);

    await ctx.step("18. 予算ゲート OFF では送信されない（復元付き）", async () => {
      writeConfigText(rewriteConfigText(originalConfigText, { "budget.enabled": "false" }));
      await reloadAi();
      try {
        const reqBefore = mock.requests.length;
        await ensureCommandGap(BOT1);
        const from = heard1.length;
        sendChat(bot1, BOT1, "/ai 予算OFF確認の質問です");
        await waitHeardSinceOptional(heard1, from, (t) => t.includes("[AI]"), 15_000);
        await ctx.sleep(3000);
        if (mock.requests.length !== reqBefore) {
          throw new Error("budget.enabled:false でモックへ送信されました（予算ゲート違反）");
        }
        return "予算OFF時の無送信を確認";
      } finally {
        await restoreConfigAndReload();
      }
    }, 300_000);

    await ctx.step("19. enabled:false でも docs/consent は動作し質問は止まる（復元付き）", async () => {
      writeConfigText(rewriteConfigText(originalConfigText, { enabled: "false" }));
      await reloadAi();
      try {
        const reqBefore = mock.requests.length;
        await ensureCommandGap(BOT1);
        let from = heard1.length;
        sendChat(bot1, BOT1, "/ai 停止中確認の質問です");
        const stopped = await waitHeardSince(
          heard1,
          from,
          (t) => t.includes("停止中"),
          20_000,
          "停止中メッセージ"
        );
        await ctx.sleep(2000);
        if (mock.requests.length !== reqBefore) throw new Error("enabled:false で質問がモックへ送信されました");
        void stopped;
        await ensureCommandGap(BOT1);
        from = heard1.length;
        sendChat(bot1, BOT1, "/ai docs");
        const docsHit = await waitHeardSinceOptional(
          heard1,
          from,
          (t) => /ガイド|docs|はじめに|生活職/.test(t),
          20_000
        );
        if (!docsHit) throw new Error("enabled:false で /ai docs が動作しませんでした");
        await ensureCommandGap(BOT1);
        from = heard1.length;
        sendChat(bot1, BOT1, "/ai consent");
        const consentHit = await waitHeardSinceOptional(heard1, from, (t) => t.includes("[AI]"), 20_000);
        if (!consentHit) throw new Error("enabled:false で /ai consent が動作しませんでした");
        return "停止中メッセージ・docs・consent の動作を確認";
      } finally {
        const restored = await restoreConfigAndReload();
        const note = await ensureConsented("19-restore");
        ctx.note(`disabled restore: ${restored} ${note}`);
      }
    }, 360_000);

    await ctx.step("20. アクションバー既定チャットのみ（[AI]バー0件・空バー0件）＋shot", async () => {
      const sum = (log, from) => {
        const slice = log.slice(from);
        return {
          total: slice.length,
          empty: slice.filter((e) => isBlankActionBarText(e.text)).length,
          aiBar: slice.filter((e) => e.text.includes("[AI]") || e.text.includes("思考中") || e.text.includes("調査中")).length,
        };
      };
      const s1 = sum(actionBarPackets1, actionBarBaseline1);
      const s2 = sum(actionBarPackets2, actionBarBaseline2);
      ctx.note(`actionBar bot1=${JSON.stringify(s1)} bot2=${JSON.stringify(s2)}`);
      if (s1.empty > 0 || s2.empty > 0) throw new Error("空/空白のみのアクションバーパケットを受信しました");
      if (s1.aiBar > 0 || s2.aiBar > 0) {
        throw new Error("B-270 のアクションバーが送信されました（既定はチャットのみ。実相当証跡・別承認まで有効化しない契約）");
      }
      try {
        const shot = await ctx.shot(bot1, "b270-chat-ai");
        return `アクションバー集計 bot1=${s1.total}件 bot2=${s2.total}件（[AI]バー0・空0） shot=${shot ? path.basename(String(shot)) : "なし"}`;
      } catch (err) {
        ctx.note(`shot 例外: ${err.message}`);
        return `アクションバー集計 bot1=${s1.total}件 bot2=${s2.total}件（[AI]バー0・空0） shot例外`;
      }
    }, 60_000);
  } finally {
    try {
      if (configDirty) {
        writeConfigText(originalConfigText);
        ctx.note("config.yml を開始時点の文面へ復元しました（reload はサーバー停止側で追随）");
      }
    } catch (err) {
      ctx.note(`config restore: ${err.message}`);
    }
    try {
      if (bot1 && !bot1Ended && bot1.entity) {
        bot1.chat("/ai consent revoke");
        bot1.chat("/ai clear");
      }
    } catch (err) {
      ctx.note(`final revoke/clear: ${err.message}`);
    }
    try {
      if (baselineBot1Op === true) {
        await rcon(`op ${BOT1}`);
      } else if (baselineBot1Op === false) {
        await rcon(`deop ${BOT1}`);
      } else if (bot1OppedByScenario) {
        await rcon(`deop ${BOT1}`);
      }
    } catch (err) {
      ctx.note(`restore op ${BOT1}: ${err.message}`);
    }
    await closeMock(mock.server);
    ctx.note(
      `モックLLM記録（件数のみ）: requests=${mock.requests.length} completed=${mock.completedCount} ` +
        `modes=${[...new Set(mock.requests.map((r) => r.mode))].join(",")}`
    );
  }
}
