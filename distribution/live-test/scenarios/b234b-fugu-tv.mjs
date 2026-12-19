// B-234b Wave 2A gate-3 dedicated harness (gate 2: implementation only).
// Self-contained: own Source-RCON client (node:net), own bot socket supervision
// from the TCP-open instant, own strict TV wire codec. No shared live-test
// runner libraries are imported or called; only the log/report leaf helpers
// are imported from ../lib/. Real runs happen only in gate 3, driven by the
// dedicated stage script through the B234B_* environment contract.
import { execFile } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { promisify } from "node:util";
import { fileURLToPath } from "node:url";
import { openLog } from "../lib/log.mjs";
import { writeReport } from "../lib/report.mjs";

const execFileAsync = promisify(execFile);

// ---------------------------------------------------------------------------
// Constants (design section 6.3 / 5.2 / 2.2)
// ---------------------------------------------------------------------------

export const TV_VERSION = 2;
export const TV_DIRECTION_S2C = 0x01;
export const TV_DIRECTION_C2S = 0x02;
export const TV_MAGICS = ["FTV1", "FTQ1", "FTH1", "FTK1", "FTC1"];
export const TV_MAX_BYTES = {
  FTV1: 28_672,
  FTQ1: 28_672,
  FTH1: 28_672,
  FTK1: 4_096,
  FTC1: 4_096, // S2C result frame; C2S actions allow 16,384 (checked on encode)
};
export const TV_MAX_ACTION_C2S_BYTES = 16_384;
export const TV_FRAME_KEYS = {
  FTV1: [
    "connectionId", "tvId", "subscriptionGeneration", "stateRevision",
    "timelineGeneration", "queueRevision", "explicitSeekSeq", "world",
    "x", "y", "z", "facing", "sizeType", "mountType", "ownerUuid",
    "ownerName", "permissionMode", "playState", "currentMedia",
    "anchorVideoPosMs", "anchorServerEpochMs", "playbackRate", "queueLength",
    "viewerCount", "subscribeRequestIdOrEmpty", "previousSubscriptionGeneration",
  ],
  FTQ1: [
    "connectionId", "tvId", "subscriptionGeneration", "queueRevision",
    "pageIndex", "totalCount", "hasMore", "items",
  ],
  FTH1: [
    "connectionId", "tvId", "subscriptionGeneration", "pageIndex",
    "totalCount", "hasMore", "shelfId", "shelfTitle", "queryOrEmpty", "items",
  ],
  FTK1: [
    "pingId", "subscriptionGeneration", "clientSendMonoMs",
    "serverEpochMs", "expiresAtEpochMs",
  ],
  FTC1: [
    "connectionId", "requestId", "tvId", "activeSubscriptionGeneration",
    "activeTimelineGeneration", "activeStateRevision", "activeQueueRevision",
    "accepted", "rejectionCode", "detailOrEmpty",
  ],
};
export const TV_MEDIA_KEYS = [
  "normalizedId", "serviceCandidate", "title", "durationSec",
  "thumbnailUrlOrEmpty", "accessStatus", "seekability", "liveHint",
];
export const TV_REJECTION_CODES = new Set([
  "INVALID_FRAME", "UNSUPPORTED_VERSION", "FRAME_TOO_LARGE",
  "STALE_SUBSCRIPTION_GENERATION", "STALE_TIMELINE_GENERATION",
  "STALE_STATE_REVISION", "STALE_QUEUE_REVISION",
  "REMOTE_WATCH_ALONG_READ_ONLY", "PERMISSION_DENIED", "OUT_OF_RANGE",
  "TV_NOT_ACTIVE", "UNSUPPORTED_COMMAND", "UNAPPROVED_LOCAL_MEDIA",
  "INVALID_PLAYBACK_STATE", "QUEUE_EMPTY_OR_BOUNDARY",
  "ACTOR_SESSION_INVALIDATED", "RESYNC_RESUBSCRIBE_REQUIRED",
  "SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED",
  "PURCHASE_WIRE_DISABLED_IN_WAVE2A", "RATE_LIMITED",
]);
export const TV_CHANNEL_MAGIC = {
  "fugu:tv_state_s2c": "FTV1",
  "fugu:tv_queue_s2c": "FTQ1",
  "fugu:tv_home_s2c": "FTH1",
  "fugu:tv_clock_s2c": "FTK1",
  "fugu:tv_action_s2c": "FTC1",
};
export const TV_S2C_CHANNELS = Object.keys(TV_CHANNEL_MAGIC);
export const TV_ACTION_C2S_CHANNEL = "fugu:tv_action_c2s";
export const TV_CLOCK_C2S_CHANNEL = "fugu:tv_clock_c2s";
export const FIXTURE_MEDIA_ID = "fixture.b234a.sync-test-10s";

export const SEVEN_FEATURE_KEYS = [
  "purchase.enabled",
  "purchase.verify-harness-enabled",
  "external-catalog.enabled",
  "public-history.enabled",
  "admin.issue-commands-enabled",
  "admin.no-return-remove-enabled",
  "purchase.auto-refund-on-delivery-failure",
];
export const CORE_RUNTIME_FLAG_KEYS = [
  "login-reward-enabled", "online-bonus-enabled", "server-day-enabled",
  "achievement-rewards-enabled", "daily-challenge-enabled",
  "phase-a-auto-verify", "unified-resource-pack.enabled",
  "companion-hud-enabled",
];

export const TV_SKUS = {
  small: { key: "small", skuId: "fugu_tv:tv_small_1x1", priceMajor: 5_000, display: "Fugu TV 1x1" },
  wide: { key: "wide", skuId: "fugu_tv:tv_wide_3x2", priceMajor: 15_000, display: "Fugu TV 3x2" },
  theater: { key: "theater", skuId: "fugu_tv:tv_theater_4x3", priceMajor: 30_000, display: "Fugu TV 4x3" },
};
export const FUND_MAJOR = 55_000;
// The funding table CHECKs stage IN ('verify-run1','verify-run2'), so the
// other-key singleton retry must vary outerRunId AND switch to the other
// schema-valid stage; appending an arbitrary suffix would violate the CHECK
// constraint and never reach the singleton_slot UNIQUE rejection.
export function otherFundStage(stage) {
  return stage === "verify-run2" ? "verify-run1" : "verify-run2";
}
export const PLOT_COUNT = 16;
export const PLOT_CYCLES = 2;

// Scenario budgets (StrictMode): general-off/on 60s, verify main 420s,
// restart-check 90s. The environment value must equal the table value.
export const BUDGET_MS_BY_MODE = {
  "general-off": 60_000,
  "general-on": 60_000,
  main: 420_000,
  "restart-check": 90_000,
};
export const LAUNCH_BUDGET_TABLE = [
  { label: "general-off", prepareS: 20, paperS: 140, osS: 15, scenarioS: 60, stopS: 45, restoreS: 15 },
  { label: "general-on", prepareS: 20, paperS: 140, osS: 15, scenarioS: 60, stopS: 45, restoreS: 15 },
  { label: "verify-run1/main", prepareS: 25, paperS: 140, osS: 15, scenarioS: 420, stopS: 45, restoreS: 15 },
  { label: "verify-run1/restart-check", prepareS: 10, paperS: 140, osS: 15, scenarioS: 90, stopS: 45, restoreS: 15 },
  { label: "verify-run2/main", prepareS: 25, paperS: 140, osS: 15, scenarioS: 420, stopS: 45, restoreS: 15 },
];
export const PREP_CLEANUP_BUDGET_S = 60;

// Expectation table: purchases 4 + returns 32 = issued 36; consumed 35 +
// unspent 1 = 36; installed 3; mailbox AVAILABLE 0; balance 0.00 C.
export function computeExpectationTable() {
  const firstThreeMajor =
    TV_SKUS.small.priceMajor + TV_SKUS.wide.priceMajor + TV_SKUS.theater.priceMajor;
  const additionalMajor = TV_SKUS.small.priceMajor;
  const purchases = 4;
  const returns = PLOT_COUNT * PLOT_CYCLES; // 32
  const issued = purchases + returns; // 36
  const consumed = returns + 3; // 32 cycle placements + 3 simultaneous = 35
  const unspent = issued - consumed; // 1 (4th eligible item refused by max-3)
  return {
    purchases,
    returns,
    issued,
    consumed,
    unspent,
    installed: 3,
    mailboxAvailable: 0,
    balanceMinorAtScale2: 0,
    fullRefusals: 1,
    firstThreeMajor,
    additionalMajor,
    fundMajor: FUND_MAJOR,
    fundMinorAtScale2: FUND_MAJOR * 100,
    totalSpendMajor: firstThreeMajor + additionalMajor,
    scale2: 2,
  };
}

// ---------------------------------------------------------------------------
// Small utilities
// ---------------------------------------------------------------------------

export function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

// Fatal logging must survive the immediate process.exit() that follows it:
// asynchronous stderr logging can be truncated to zero bytes when stderr
// is piped, so write synchronously to fd 2 (with a trailing newline) instead.
export function writeFatalStderr(message) {
  const text = String(message ?? "");
  try {
    fs.writeSync(2, text.endsWith("\n") ? text : `${text}\n`);
  } catch {
    // stderr itself is unavailable; the recorded exit code still signals failure.
  }
}

export function stripColor(text) {
  return String(text ?? "").replace(/§./g, "");
}

export function assert(condition, message) {
  if (!condition) throw new Error(message);
}

export function parseJavaMap(text) {
  // Parses Java Map.toString() bodies like {k1=v1, k2=false} (values have no commas).
  const out = {};
  const body = String(text ?? "").replace(/^\{/, "").replace(/\}$/, "");
  for (const part of body.split(",")) {
    const trimmed = part.trim();
    if (!trimmed) continue;
    const eq = trimmed.indexOf("=");
    if (eq > 0) out[trimmed.slice(0, eq).trim()] = trimmed.slice(eq + 1).trim();
  }
  return out;
}

export function parseKeyValues(text) {
  const out = {};
  const re = /([A-Za-z0-9_.\-]+)=([^\s,\[\]]+)/g;
  let m;
  while ((m = re.exec(String(text ?? ""))) !== null) out[m[1]] = m[2];
  return out;
}

export function mapsEqual(a, b) {
  if (!a || !b) return false;
  const ka = Object.keys(a).sort();
  const kb = Object.keys(b).sort();
  if (ka.length !== kb.length) return false;
  return ka.every((k, i) => k === kb[i] && String(a[k]) === String(b[k]));
}

export function stableStringify(value) {
  if (value === null || typeof value !== "object") return JSON.stringify(value ?? null);
  if (Array.isArray(value)) return `[${value.map((v) => stableStringify(v)).join(",")}]`;
  const parts = Object.keys(value).sort().map((k) => `${JSON.stringify(k)}:${stableStringify(value[k])}`);
  return `{${parts.join(",")}}`;
}

export function fingerprintOf(value) {
  return crypto.createHash("sha256").update(stableStringify(value), "utf8").digest("hex");
}

// Restart-check column-D guard: a non-empty map whose every value is 0.
export function assertBootApiAllZero(map, label) {
  assert(map && typeof map === "object" && !Array.isArray(map), `${label}: bootApiInvocations must be a map`);
  const keys = Object.keys(map);
  assert(keys.length > 0, `${label}: bootApiInvocations must be non-empty (vacuous all-zero pass forbidden)`);
  for (const k of keys) {
    assert(String(map[k]) === "0", `${label}: bootApiInvocations.${k}=${map[k]}, want 0`);
  }
  return keys.length;
}

// persistedCasReservations is the purchase-family CAS cumulative counter
// (TvPurchaseService); playback consumption (manual NEXT / automatic next)
// must leave a fresh coreBusinessSnapshot map exactly unchanged (increment 0).
// Consumption itself is proved by strict queueLength/queueRevision/
// stateRevision/currentMedia matching in the wire scenarios, never by this map.
export function assertPersistedUnchanged(before, after, label) {
  assert(before && typeof before === "object" && !Array.isArray(before), `${label}: before persisted map missing`);
  assert(after && typeof after === "object" && !Array.isArray(after), `${label}: after persisted map missing`);
  assert(Object.keys(before).length > 0, `${label}: persistedCasReservations (before) must be non-empty`);
  assert(Object.keys(after).length > 0, `${label}: persistedCasReservations (after) must be non-empty`);
  assert(mapsEqual(before, after),
    `${label}: persistedCasReservations must be unchanged (increment 0): before=${JSON.stringify(before)} after=${JSON.stringify(after)}`);
  return true;
}

export function assertQueuePageConsistency(payload, expected) {
  const label = "FTQ1 page";
  if (expected.tvId !== undefined) assert(payload.tvId === expected.tvId, `${label}: tvId ${payload.tvId} != ${expected.tvId}`);
  if (expected.connectionId !== undefined) assert(payload.connectionId === expected.connectionId, `${label}: connectionId mismatch`);
  if (expected.subscriptionGeneration !== undefined) {
    assert(payload.subscriptionGeneration === expected.subscriptionGeneration,
      `${label}: subscriptionGeneration ${payload.subscriptionGeneration} != ${expected.subscriptionGeneration}`);
  }
  if (expected.queueRevision !== undefined) {
    assert(payload.queueRevision === expected.queueRevision,
      `${label}: queueRevision ${payload.queueRevision} != snapshot ${expected.queueRevision}`);
  }
  if (expected.queueLength !== undefined) {
    assert(payload.totalCount === expected.queueLength,
      `${label}: totalCount ${payload.totalCount} != snapshot queueLength ${expected.queueLength}`);
  }
  assert(Array.isArray(payload.items), `${label}: items must be an array`);
  assert(payload.items.length <= TV_MAX_QUEUE_ITEMS_PER_PAGE,
    `${label}: items length ${payload.items.length} exceeds FTQ1 page limit ${TV_MAX_QUEUE_ITEMS_PER_PAGE}`);
  assert(payload.items.length <= payload.totalCount,
    `${label}: items length ${payload.items.length} > totalCount ${payload.totalCount}`);
  if (payload.pageIndex === 0 && payload.hasMore === false) {
    assert(payload.items.length === payload.totalCount,
      `${label}: single-page items ${payload.items.length} != totalCount ${payload.totalCount}`);
  }
  return { totalCount: payload.totalCount, queueRevision: payload.queueRevision, itemCount: payload.items.length, pageIndex: payload.pageIndex };
}

export function assertHomePageConsistency(payload, expected) {
  const label = "FTH1 home page";
  if (expected.tvId !== undefined) assert(payload.tvId === expected.tvId, `${label}: tvId ${payload.tvId} != ${expected.tvId}`);
  if (expected.connectionId !== undefined) assert(payload.connectionId === expected.connectionId, `${label}: connectionId mismatch`);
  if (expected.subscriptionGeneration !== undefined) {
    assert(payload.subscriptionGeneration === expected.subscriptionGeneration,
      `${label}: subscriptionGeneration ${payload.subscriptionGeneration} != ${expected.subscriptionGeneration}`);
  }
  if (expected.shelfId !== undefined) assert(payload.shelfId === expected.shelfId, `${label}: shelfId ${payload.shelfId} != ${expected.shelfId}`);
  // Java TvHomePageFrame maps null->"" and the real server sends "" (no
  // minLength); empty is allowed, only the maximum applies. When an expected
  // value is supplied (including "") it must match exactly.
  assert(typeof payload.shelfTitle === "string", `${label}: shelfTitle must be a string`);
  if (expected.shelfTitle !== undefined) assert(payload.shelfTitle === expected.shelfTitle,
    `${label}: shelfTitle ${JSON.stringify(payload.shelfTitle)} != expected ${JSON.stringify(expected.shelfTitle)}`);
  if (expected.queryOrEmpty !== undefined) {
    assert(payload.queryOrEmpty === expected.queryOrEmpty,
      `${label}: queryOrEmpty ${JSON.stringify(payload.queryOrEmpty)} != ${JSON.stringify(expected.queryOrEmpty)}`);
  }
  assert(Array.isArray(payload.items), `${label}: items must be an array`);
  assert(payload.items.length <= TV_MAX_HOME_ITEMS_PER_PAGE,
    `${label}: items length ${payload.items.length} exceeds FTH1 page limit ${TV_MAX_HOME_ITEMS_PER_PAGE}`);
  assert(payload.items.length <= payload.totalCount,
    `${label}: items length ${payload.items.length} > totalCount ${payload.totalCount}`);
  if (payload.pageIndex === 0 && payload.hasMore === false) {
    assert(payload.items.length === payload.totalCount,
      `${label}: single-page items ${payload.items.length} != totalCount ${payload.totalCount}`);
  }
  return {
    shelfId: payload.shelfId, shelfTitle: payload.shelfTitle,
    totalCount: payload.totalCount, itemCount: payload.items.length, pageIndex: payload.pageIndex,
  };
}

// Final pass requires scenario pass, zero failures, in-budget and a written report.
export function computeFinalPass({ scenarioPass, failureCount, budgetOk, writeOk }) {
  return scenarioPass === true && failureCount === 0 && budgetOk === true && writeOk === true;
}

// ---------------------------------------------------------------------------
// VarInt (Minecraft-style signed 32-bit LEB128) helpers.
// The Source-RCON wire length itself is a fixed int32-LE field (see codec
// below); these helpers are implemented and exercised by --self-check.
// ---------------------------------------------------------------------------

export function encodeVarInt(value) {
  let v = value >>> 0;
  const bytes = [];
  do {
    let byte = v & 0x7f;
    v >>>= 7;
    if (v !== 0) byte |= 0x80;
    bytes.push(byte);
  } while (v !== 0);
  return Buffer.from(bytes);
}

export function decodeVarInt(buffer, offset = 0) {
  let result = 0;
  let shift = 0;
  let read = 0;
  for (;;) {
    if (offset + read >= buffer.length) throw new Error("VarInt truncated");
    const byte = buffer[offset + read];
    read += 1;
    result |= (byte & 0x7f) << shift;
    if ((byte & 0x80) === 0) break;
    shift += 7;
    if (shift > 28) throw new Error("VarInt too large");
  }
  return { value: result | 0, bytesRead: read };
}

// ---------------------------------------------------------------------------
// Source-RCON codec (self-contained): int32-LE length prefix, request id,
// type (3=auth, 2=command, 0=response), NUL-terminated body x2.
// ---------------------------------------------------------------------------

export function encodeRconFrame(id, type, body = "") {
  const payload = Buffer.from(String(body), "utf8");
  const size = 4 + 4 + payload.length + 2;
  const buf = Buffer.alloc(4 + size);
  buf.writeInt32LE(size, 0);
  buf.writeInt32LE(id | 0, 4);
  buf.writeInt32LE(type | 0, 8);
  payload.copy(buf, 12);
  buf[12 + payload.length] = 0;
  buf[13 + payload.length] = 0;
  return buf;
}

export class RconFrameSplitter {
  constructor() {
    this.buffer = Buffer.alloc(0);
  }

  feed(chunk) {
    this.buffer = Buffer.concat([this.buffer, Buffer.from(chunk)]);
    const packets = [];
    while (this.buffer.length >= 4) {
      const size = this.buffer.readInt32LE(0);
      if (size < 10 || size > 4_000_000) throw new Error(`bad RCON packet size ${size}`);
      if (this.buffer.length < 4 + size) break;
      const slice = this.buffer.subarray(4, 4 + size);
      const bodyLen = Math.max(0, slice.length - 10);
      packets.push({
        id: slice.readInt32LE(0),
        type: slice.readInt32LE(4),
        body: slice.subarray(8, 8 + bodyLen).toString("utf8"),
      });
      this.buffer = Buffer.from(this.buffer.subarray(4 + size));
    }
    return packets;
  }
}

// ---------------------------------------------------------------------------
// TV wire codec: 8-byte header [magic(4) | version | direction | flags=0 |
// reserved=0] + strict JSON. Decoding is exact-key and never substitutes
// chat/console text; any violation throws.
// ---------------------------------------------------------------------------

function assertExactKeys(obj, expectedKeys, label) {
  const actual = Object.keys(obj).sort();
  const expected = [...expectedKeys].sort();
  const missing = expected.filter((k) => !actual.includes(k));
  const extra = actual.filter((k) => !expected.includes(k));
  if (missing.length || extra.length) {
    throw new Error(
      `${label} key mismatch missing=[${missing.join(",")}] extra=[${extra.join(",")}]`,
    );
  }
}

export const TV_FACING_VALUES = new Set(["NORTH", "SOUTH", "EAST", "WEST"]);
export const TV_SIZE_TYPE_VALUES = new Set(["SMALL_1X1", "WIDE_3X2", "THEATER_4X3"]);
export const TV_MOUNT_TYPE_VALUES = new Set(["STAND", "WALL"]);
export const TV_PERMISSION_MODE_VALUES = new Set(["OWNER_ONLY", "QUEUE_ONLY", "EVERYONE"]);
export const TV_PLAY_STATE_VALUES = new Set(["IDLE", "PLAYING", "PAUSED", "BUFFERING", "ERROR"]);
export const TV_SERVICE_CANDIDATE_VALUES = new Set(["YOUTUBE", "NICO_NICO", "DIRECT_MEDIA", "UNKNOWN"]);
export const TV_MAX_ID_BYTES = 64;
export const TV_MAX_NORMALIZED_ID_BYTES = 64;
export const TV_MAX_TITLE_BYTES = 256;
export const TV_MAX_QUERY_CHARS = 128;
export const TV_MAX_DETAIL_BYTES = 256;
export const TV_MAX_QUEUE_ITEMS_PER_PAGE = 50;
export const TV_MAX_HOME_ITEMS_PER_PAGE = 20;
export const TV_FORBIDDEN_URL_PARAMS = new Set([
  "signature", "sig", "awsaccesskeyid", "x-amz-signature", "x-amz-credential",
  "x-amz-security-token", "x-amz-signedheaders", "x-amz-algorithm", "x-amz-date", "x-amz-expires",
  "policy", "key-pair-id", "expires",
  "x-goog-signature", "x-goog-credential", "x-goog-security-token", "x-goog-algorithm",
  "googleaccessid",
  "access_token", "accesstoken", "refresh_token", "refreshtoken", "id_token", "idtoken",
  "client_secret", "clientsecret", "session_token", "sessiontoken", "token",
  "api_key", "apikey", "auth", "authorization", "cookie", "credential",
  "password", "passwd", "secret", "key",
]);
export const TV_ACCESS_STATUS_VALUES = new Set(["UNVERIFIED", "VERIFIED_PUBLIC", "RESTRICTED"]);
export const TV_SEEKABILITY_VALUES = new Set(["UNKNOWN", "SEEKABLE", "NON_SEEKABLE_LIVE"]);
const TV_UUID_RE = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;

export function utf8ByteLength(value) {
  return Buffer.byteLength(String(value), "utf8");
}

function percentDecodeOnce(value) {
  let out = "";
  for (let i = 0; i < value.length; i += 1) {
    const c = value[i];
    if (c === "%" && i + 2 < value.length) {
      const hi = parseInt(value[i + 1], 16);
      const lo = parseInt(value[i + 2], 16);
      if (Number.isFinite(hi) && Number.isFinite(lo) && /^[0-9a-fA-F]$/.test(value[i + 1]) && /^[0-9a-fA-F]$/.test(value[i + 2])) {
        out += String.fromCharCode((hi << 4) | lo);
        i += 2;
        continue;
      }
    }
    out += c;
  }
  return out;
}

function rejectForbiddenUrlParams(rawParams, isFragment, label) {
  if (rawParams === null || rawParams === undefined || rawParams === "") return;
  const combined = isFragment ? String(rawParams).replaceAll("?", "&") : String(rawParams);
  for (const pair of combined.split(/[&;]/)) {
    if (pair === "") continue;
    const eq = pair.indexOf("=");
    const name = eq >= 0 ? pair.slice(0, eq) : pair;
    const decoded = percentDecodeOnce(name).toLowerCase();
    if (TV_FORBIDDEN_URL_PARAMS.has(decoded)) {
      throw new Error(`${label} contains signed/credential URL parameter '${decoded}'`);
    }
  }
}

function validateUrlCandidate(candidate, label) {
  const schemeEnd = candidate.indexOf("://");
  const rest = candidate.slice(schemeEnd + 3);
  let authorityEnd = rest.length;
  for (let i = 0; i < rest.length; i += 1) {
    const c = rest[i];
    if (c === "/" || c === "?" || c === "#") { authorityEnd = i; break; }
  }
  const authority = rest.slice(0, authorityEnd);
  if (authority.includes("@")) throw new Error(`${label} URL userinfo is forbidden`);
  const hash = candidate.indexOf("#");
  const question = candidate.indexOf("?");
  const fragment = hash >= 0 ? candidate.slice(hash + 1) : null;
  const query = question >= 0 && (hash < 0 || question < hash)
    ? candidate.slice(question + 1, hash >= 0 ? hash : candidate.length)
    : null;
  rejectForbiddenUrlParams(query, false, label);
  rejectForbiddenUrlParams(fragment, true, label);
}

const TV_URL_TERMINATORS = new Set(['"', "'", "`", "<", ">", "\\", "|", "(", ")", "[", "]", "{", "}",
  "「", "『", "【", "」", "』", "】", "（", "）", "。", "、", "，", "．", "：", "；", "！", "？", "«", "»"]);
function isUrlTerminator(c) {
  return c.charCodeAt(0) <= 0x20 || c.charCodeAt(0) === 0x7f || TV_URL_TERMINATORS.has(c);
}

// Java TvPayloadSafetyGuard free-text rule: every "://" occurrence is examined
// independently; an ordinary URL mention passes, a candidate carrying
// userinfo or a signed/credential parameter is rejected.
export function validateFreeTextUrlCandidates(value, label) {
  let idx = 0;
  for (;;) {
    const schemeEnd = value.indexOf("://", idx);
    if (schemeEnd < 0) return value;
    let candidateStart = schemeEnd;
    while (candidateStart > 0 && /[A-Za-z0-9+\-.]/.test(value[candidateStart - 1])) candidateStart -= 1;
    let candidateEnd = value.length;
    for (let i = schemeEnd + 3; i < value.length; i += 1) {
      if (isUrlTerminator(value[i])) { candidateEnd = i; break; }
    }
    if (candidateEnd > schemeEnd + 3) {
      validateUrlCandidate(value.slice(candidateStart, candidateEnd), label);
    }
    idx = schemeEnd + 3;
  }
}

function tvCheckString(value, label, { minLength = 0, maxLength = 1024, maxBytes = null, urlMode = "reject-any" } = {}) {
  if (typeof value !== "string") throw new Error(`${label} must be a string`);
  if (value.length < minLength) throw new Error(`${label} must be non-empty`);
  if (value.length > maxLength) throw new Error(`${label} exceeds ${maxLength} chars (${value.length})`);
  if (maxBytes !== null && utf8ByteLength(value) > maxBytes) {
    throw new Error(`${label} exceeds ${maxBytes} bytes (${utf8ByteLength(value)})`);
  }
  if (/[\u0000-\u001f\u007f]/.test(value)) throw new Error(`${label} contains control characters`);
  if (urlMode === "reject-any" && value.includes("://")) {
    throw new Error(`${label} must not contain a URL scheme`);
  }
  if (urlMode === "free-text") validateFreeTextUrlCandidates(value, label);
  return value;
}

function tvCheckId(value, label, maxBytes = TV_MAX_ID_BYTES, { allowEmpty = false } = {}) {
  tvCheckString(value, label, { minLength: allowEmpty ? 0 : 1, maxLength: 4096, maxBytes, urlMode: "reject-any" });
  if (value !== "" && /\s/.test(value)) throw new Error(`${label} must not contain whitespace`);
  return value;
}

function tvCheckInt(value, label, { min = 0, max = Number.MAX_SAFE_INTEGER } = {}) {
  if (typeof value !== "number" || !Number.isInteger(value)) throw new Error(`${label} must be an integer`);
  if (value < min || value > max) throw new Error(`${label} out of range [${min},${max}]: ${value}`);
  return value;
}

function tvCheckFiniteNumber(value, label) {
  if (typeof value !== "number" || !Number.isFinite(value)) throw new Error(`${label} must be a finite number`);
  return value;
}

function tvCheckBool(value, label) {
  if (typeof value !== "boolean") throw new Error(`${label} must be a boolean`);
  return value;
}

function tvCheckEnum(value, label, allowed) {
  tvCheckString(value, label, { minLength: 1, maxLength: 64 });
  if (!allowed.has(value)) throw new Error(`${label} not in enum: ${value}`);
  return value;
}

function validateThumbnailUrl(value, label) {
  if (typeof value !== "string") throw new Error(`${label} must be a string`);
  if (value === "") return value;
  if (/[\s\u0000-\u001f\u007f]/.test(value)) throw new Error(`${label} contains whitespace/control characters`);
  // Java TvPayloadSafetyGuard dedicated-URL rule (TvPayloadSafetyGuard.java:170-186):
  // URI.create(value) must parse, raw userinfo is forbidden, and signed/
  // credential parameters are rejected in query and fragment. Java imposes
  // NO scheme restriction, NO host requirement and NO length cap here, so
  // non-http(s) schemes and long harmless URLs pass exactly as in Java;
  // only the dangerous-URL checks (userinfo / forbidden params) are kept.
  let parsed = null;
  try {
    parsed = new URL(value);
  } catch {
    parsed = null;
  }
  if (parsed) {
    if (parsed.username || parsed.password) throw new Error(`${label} URL userinfo is forbidden`);
    rejectForbiddenUrlParams(parsed.search ? parsed.search.slice(1) : null, false, label);
    rejectForbiddenUrlParams(parsed.hash ? parsed.hash.slice(1) : null, true, label);
    return value;
  }
  // No absolute-URL parse: Java URI.create still accepts relative references
  // (and scheme-relative "//host/path"), while a dangling "://" with no
  // parseable scheme is a URISyntaxException there. Mirror that: reject
  // scheme-like malformed values, apply the same userinfo/forbidden-param
  // checks to relative and scheme-relative references.
  if (value.includes("://")) {
    throw new Error(`${label} is not a valid URL: ${value.slice(0, 80)}`);
  }
  if (value.startsWith("//")) {
    const rest = value.slice(2);
    const authorityEnd = rest.search(/[/?#]/);
    const authority = authorityEnd >= 0 ? rest.slice(0, authorityEnd) : rest;
    if (authority.includes("@")) throw new Error(`${label} URL userinfo is forbidden`);
  }
  const hashAt = value.indexOf("#");
  const queryAt = value.indexOf("?");
  const query = queryAt >= 0 && (hashAt < 0 || queryAt < hashAt)
    ? value.slice(queryAt + 1, hashAt >= 0 ? hashAt : value.length)
    : null;
  const fragment = hashAt >= 0 ? value.slice(hashAt + 1) : null;
  rejectForbiddenUrlParams(query, false, label);
  rejectForbiddenUrlParams(fragment, true, label);
  return value;
}

// Duplicate JSON keys are silently collapsed by JSON.parse; detect them with a
// small structural scanner (input is already known to be syntactically valid).
export function assertNoDuplicateJsonKeys(text, label) {
  let i = 0;
  const n = text.length;
  const skipWs = () => { while (i < n && /\s/.test(text[i])) i += 1; };
  const parseString = () => {
    const start = i;
    i += 1;
    while (i < n) {
      if (text[i] === "\\") { i += 2; continue; }
      if (text[i] === '"') { i += 1; break; }
      i += 1;
    }
    return JSON.parse(text.slice(start, i));
  };
  const parseValue = () => {
    skipWs();
    const c = text[i];
    if (c === "{") {
      i += 1;
      const keys = new Set();
      skipWs();
      if (text[i] === "}") { i += 1; return; }
      for (;;) {
        skipWs();
        const key = parseString();
        if (keys.has(key)) throw new Error(`${label} duplicate JSON key: ${key}`);
        keys.add(key);
        skipWs();
        if (text[i] === ":") i += 1;
        parseValue();
        skipWs();
        if (text[i] === ",") { i += 1; continue; }
        if (text[i] === "}") { i += 1; break; }
        throw new Error(`${label} malformed JSON object in duplicate-key scan`);
      }
      return;
    }
    if (c === "[") {
      i += 1;
      skipWs();
      if (text[i] === "]") { i += 1; return; }
      for (;;) {
        parseValue();
        skipWs();
        if (text[i] === ",") { i += 1; continue; }
        if (text[i] === "]") { i += 1; break; }
        throw new Error(`${label} malformed JSON array in duplicate-key scan`);
      }
      return;
    }
    if (c === '"') { parseString(); return; }
    while (i < n && !/[\s,\]\}]/.test(text[i])) i += 1;
  };
  parseValue();
}

function validateMediaView(media, label, { allowNull = false } = {}) {
  if (media === null) {
    if (allowNull) return;
    throw new Error(`${label} must not be null`);
  }
  if (typeof media !== "object" || Array.isArray(media)) {
    throw new Error(`${label} must be an object or null`);
  }
  assertExactKeys(media, TV_MEDIA_KEYS, `${label}.currentMedia/media`);
  tvCheckId(media.normalizedId, `${label}.normalizedId`, TV_MAX_NORMALIZED_ID_BYTES);
  tvCheckEnum(media.serviceCandidate, `${label}.serviceCandidate`, TV_SERVICE_CANDIDATE_VALUES);
  tvCheckString(media.title, `${label}.title`, { maxLength: 4096, maxBytes: TV_MAX_TITLE_BYTES, urlMode: "free-text" });
  if (typeof media.durationSec !== "number" || !Number.isFinite(media.durationSec) || media.durationSec < 0) {
    throw new Error(`${label} media.durationSec must be a finite number >= 0`);
  }
  validateThumbnailUrl(media.thumbnailUrlOrEmpty, `${label}.thumbnailUrlOrEmpty`);
  tvCheckEnum(media.accessStatus, `${label}.accessStatus`, TV_ACCESS_STATUS_VALUES);
  tvCheckEnum(media.seekability, `${label}.seekability`, TV_SEEKABILITY_VALUES);
  tvCheckBool(media.liveHint, `${label}.liveHint`);
}

export function encodeTvFrame(magic, direction, payload, maxBytes) {
  const body = Buffer.from(JSON.stringify(payload), "utf8");
  const out = Buffer.alloc(8 + body.length);
  out.write(magic, 0, "ascii");
  out[4] = TV_VERSION;
  out[5] = direction;
  out[6] = 0;
  out[7] = 0;
  body.copy(out, 8);
  if (maxBytes && out.length > maxBytes) {
    throw new Error(`TV frame ${magic} exceeds ${maxBytes} bytes: ${out.length}`);
  }
  return out;
}

export function encodeTvAction(payload) {
  return encodeTvFrame("FTC1", TV_DIRECTION_C2S, payload, TV_MAX_ACTION_C2S_BYTES);
}

export function decodeTvFrame(rawInput, expectedMagic, expectedDirection = TV_DIRECTION_S2C) {
  const raw = Buffer.isBuffer(rawInput) ? rawInput : Buffer.from(rawInput);
  if (raw.length < 8) throw new Error(`${expectedMagic} frame truncated (${raw.length}B)`);
  const magic = raw.subarray(0, 4).toString("ascii");
  if (magic !== expectedMagic) throw new Error(`magic mismatch: got ${magic}, want ${expectedMagic}`);
  const maxBytes = TV_MAX_BYTES[expectedMagic] ?? 28_672;
  if (raw.length > maxBytes) throw new Error(`${magic} frame exceeds ${maxBytes}B: ${raw.length}`);
  if (raw[4] !== TV_VERSION) throw new Error(`${magic} unsupported version ${raw[4] & 0xff}`);
  if (raw[5] !== expectedDirection) {
    throw new Error(`${magic} wrong direction ${raw[5] & 0xff}, want ${expectedDirection}`);
  }
  if (raw[6] !== 0) throw new Error(`${magic} non-zero flags ${raw[6] & 0xff}`);
  if (raw[7] !== 0) throw new Error(`${magic} non-zero reserved byte`);
  const bodyText = raw.subarray(8).toString("utf8");
  let payload;
  try {
    payload = JSON.parse(bodyText);
  } catch (err) {
    throw new Error(`${magic} invalid JSON: ${err.message}`);
  }
  assertNoDuplicateJsonKeys(bodyText, magic);
  if (payload === null || typeof payload !== "object" || Array.isArray(payload)) {
    throw new Error(`${magic} payload must be a JSON object`);
  }
  assertExactKeys(payload, TV_FRAME_KEYS[expectedMagic], magic);
  // Field-wise strict validation: types, identifiers (64 UTF-8 bytes),
  // lengths, enums and numeric ranges per Java records. URL handling follows
  // TvPayloadSafetyGuard: structured/reject-any fields forbid "://" entirely,
  // free-text title/shelfTitle only forbid userinfo/signed candidates, and
  // thumbnailUrlOrEmpty gets dedicated URL validation.
  if (expectedMagic === "FTV1") {
    tvCheckId(payload.connectionId, "FTV1.connectionId", TV_MAX_ID_BYTES);
    tvCheckId(payload.tvId, "FTV1.tvId", TV_MAX_ID_BYTES);
    tvCheckInt(payload.subscriptionGeneration, "FTV1.subscriptionGeneration");
    tvCheckInt(payload.stateRevision, "FTV1.stateRevision");
    tvCheckInt(payload.timelineGeneration, "FTV1.timelineGeneration");
    tvCheckInt(payload.queueRevision, "FTV1.queueRevision");
    tvCheckInt(payload.explicitSeekSeq, "FTV1.explicitSeekSeq");
    // Java TvStateAnchorFrame:66 requireNonBlank(world) only: no 128-char cap.
    tvCheckString(payload.world, "FTV1.world", { minLength: 1, maxLength: Number.MAX_SAFE_INTEGER });
    tvCheckFiniteNumber(payload.x, "FTV1.x");
    tvCheckFiniteNumber(payload.y, "FTV1.y");
    tvCheckFiniteNumber(payload.z, "FTV1.z");
    tvCheckEnum(payload.facing, "FTV1.facing", TV_FACING_VALUES);
    tvCheckEnum(payload.sizeType, "FTV1.sizeType", TV_SIZE_TYPE_VALUES);
    tvCheckEnum(payload.mountType, "FTV1.mountType", TV_MOUNT_TYPE_VALUES);
    tvCheckString(payload.ownerUuid, "FTV1.ownerUuid", { minLength: 36, maxLength: 36 });
    if (!TV_UUID_RE.test(payload.ownerUuid)) throw new Error("FTV1.ownerUuid must be a UUID");
    // Java TvStateAnchorFrame:74 maps ownerName null->"" with no length/byte
    // cap (only the overall frame-size limit applies); free-text URL rule kept.
    tvCheckString(payload.ownerName, "FTV1.ownerName", { maxLength: Number.MAX_SAFE_INTEGER, urlMode: "free-text" });
    tvCheckEnum(payload.permissionMode, "FTV1.permissionMode", TV_PERMISSION_MODE_VALUES);
    tvCheckEnum(payload.playState, "FTV1.playState", TV_PLAY_STATE_VALUES);
    validateMediaView(payload.currentMedia, "FTV1", { allowNull: true });
    tvCheckInt(payload.anchorVideoPosMs, "FTV1.anchorVideoPosMs");
    tvCheckInt(payload.anchorServerEpochMs, "FTV1.anchorServerEpochMs");
    tvCheckFiniteNumber(payload.playbackRate, "FTV1.playbackRate");
    if (payload.playbackRate <= 0 || payload.playbackRate > 10) {
      throw new Error(`FTV1.playbackRate out of range (0,10]: ${payload.playbackRate}`);
    }
    tvCheckInt(payload.queueLength, "FTV1.queueLength");
    tvCheckInt(payload.viewerCount, "FTV1.viewerCount");
    if (payload.subscribeRequestIdOrEmpty !== "") {
      tvCheckId(payload.subscribeRequestIdOrEmpty, "FTV1.subscribeRequestIdOrEmpty", TV_MAX_ID_BYTES);
    } else {
      tvCheckString(payload.subscribeRequestIdOrEmpty, "FTV1.subscribeRequestIdOrEmpty", { maxBytes: TV_MAX_ID_BYTES });
    }
    tvCheckInt(payload.previousSubscriptionGeneration, "FTV1.previousSubscriptionGeneration");
  }
  if (expectedMagic === "FTQ1") {
    tvCheckId(payload.connectionId, "FTQ1.connectionId", TV_MAX_ID_BYTES);
    tvCheckId(payload.tvId, "FTQ1.tvId", TV_MAX_ID_BYTES);
    tvCheckInt(payload.subscriptionGeneration, "FTQ1.subscriptionGeneration");
    tvCheckInt(payload.queueRevision, "FTQ1.queueRevision");
    tvCheckInt(payload.pageIndex, "FTQ1.pageIndex");
    tvCheckInt(payload.totalCount, "FTQ1.totalCount");
    tvCheckBool(payload.hasMore, "FTQ1.hasMore");
    if (payload.items === null || !Array.isArray(payload.items)) {
      throw new Error("FTQ1 items must be a non-null array");
    }
    if (payload.items.length > TV_MAX_QUEUE_ITEMS_PER_PAGE) {
      throw new Error(`FTQ1 items length ${payload.items.length} exceeds page limit ${TV_MAX_QUEUE_ITEMS_PER_PAGE}`);
    }
    if (payload.totalCount < payload.items.length) {
      throw new Error(`FTQ1 totalCount ${payload.totalCount} < items length ${payload.items.length}`);
    }
    payload.items.forEach((item, idx) => validateMediaView(item, `FTQ1.items[${idx}]`, { allowNull: false }));
  }
  if (expectedMagic === "FTH1") {
    tvCheckId(payload.connectionId, "FTH1.connectionId", TV_MAX_ID_BYTES);
    tvCheckId(payload.tvId, "FTH1.tvId", TV_MAX_ID_BYTES);
    tvCheckInt(payload.subscriptionGeneration, "FTH1.subscriptionGeneration");
    tvCheckInt(payload.pageIndex, "FTH1.pageIndex");
    tvCheckInt(payload.totalCount, "FTH1.totalCount");
    tvCheckBool(payload.hasMore, "FTH1.hasMore");
    tvCheckString(payload.shelfId, "FTH1.shelfId", { maxLength: 4096, maxBytes: TV_MAX_ID_BYTES, urlMode: "reject-any" });
    // Java TvHomePageFrame:30 maps shelfTitle null->"" with no length/byte
    // cap (only the overall frame-size limit applies); free-text URL rule kept.
    tvCheckString(payload.shelfTitle, "FTH1.shelfTitle", { maxLength: Number.MAX_SAFE_INTEGER, urlMode: "free-text" });
    tvCheckString(payload.queryOrEmpty, "FTH1.queryOrEmpty", { maxLength: TV_MAX_QUERY_CHARS, urlMode: "reject-any" });
    if (payload.items === null || !Array.isArray(payload.items)) {
      throw new Error("FTH1 items must be a non-null array");
    }
    if (payload.items.length > TV_MAX_HOME_ITEMS_PER_PAGE) {
      throw new Error(`FTH1 items length ${payload.items.length} exceeds page limit ${TV_MAX_HOME_ITEMS_PER_PAGE}`);
    }
    if (payload.totalCount < payload.items.length) {
      throw new Error(`FTH1 totalCount ${payload.totalCount} < items length ${payload.items.length}`);
    }
    payload.items.forEach((item, idx) => validateMediaView(item, `FTH1.items[${idx}]`, { allowNull: false }));
  }
  if (expectedMagic === "FTK1") {
    tvCheckId(payload.pingId, "FTK1.pingId", TV_MAX_ID_BYTES);
    tvCheckInt(payload.subscriptionGeneration, "FTK1.subscriptionGeneration");
    tvCheckInt(payload.clientSendMonoMs, "FTK1.clientSendMonoMs");
    tvCheckInt(payload.serverEpochMs, "FTK1.serverEpochMs");
    tvCheckInt(payload.expiresAtEpochMs, "FTK1.expiresAtEpochMs");
  }
  if (expectedMagic === "FTC1") {
    tvCheckId(payload.connectionId, "FTC1.connectionId", TV_MAX_ID_BYTES);
    tvCheckId(payload.requestId, "FTC1.requestId", TV_MAX_ID_BYTES);
    tvCheckString(payload.tvId, "FTC1.tvId", { maxLength: 4096, maxBytes: TV_MAX_ID_BYTES, urlMode: "reject-any" });
    tvCheckInt(payload.activeSubscriptionGeneration, "FTC1.activeSubscriptionGeneration");
    tvCheckInt(payload.activeTimelineGeneration, "FTC1.activeTimelineGeneration");
    tvCheckInt(payload.activeStateRevision, "FTC1.activeStateRevision");
    tvCheckInt(payload.activeQueueRevision, "FTC1.activeQueueRevision");
    tvCheckBool(payload.accepted, "FTC1.accepted");
    if (payload.accepted && payload.rejectionCode !== null) {
      throw new Error("FTC1 accepted=true requires rejectionCode=null");
    }
    if (!payload.accepted) {
      if (typeof payload.rejectionCode !== "string" || !TV_REJECTION_CODES.has(payload.rejectionCode)) {
        throw new Error(`FTC1 rejectionCode not in the strict 20: ${payload.rejectionCode}`);
      }
    }
    tvCheckString(payload.detailOrEmpty, "FTC1.detailOrEmpty", { maxLength: 4096, maxBytes: TV_MAX_DETAIL_BYTES, urlMode: "reject-any" });
  }
  return { magic, version: raw[4], direction: raw[5], payload, rawLength: raw.length };
}

// ---------------------------------------------------------------------------
// Scenario budget (StrictMode): wall-clock deadline; exceeding it is an
// immediate failure and cleanup evidence is still recorded.
// ---------------------------------------------------------------------------

export class ScenarioBudget {
  constructor(totalMs) {
    this.totalMs = totalMs;
    this.startedAtEpochMs = Date.now();
  }

  elapsedMs() {
    return Date.now() - this.startedAtEpochMs;
  }

  remainingMs() {
    return this.totalMs - this.elapsedMs();
  }

  check(phase) {
    if (this.remainingMs() <= 0) {
      throw new Error(
        `SCENARIO_BUDGET_EXCEEDED phase=${phase} elapsedMs=${this.elapsedMs()} budgetMs=${this.totalMs}`,
      );
    }
  }
}

// ---------------------------------------------------------------------------
// OS socket-ownership validation (pure core; the PowerShell child supplies
// the record). Freshness <= 2000 ms, owning process == Paper PID, endpoint
// 127.0.0.1:<port>, wildcard listens == 0.
// ---------------------------------------------------------------------------

export function normalizeStageRealPath(value) {
  if (typeof value !== "string" || value.trim() === "") return null;
  let full;
  try { full = path.resolve(value); } catch { return null; }
  full = full.replaceAll("/", "\\");
  if (full.length > 3) full = full.replace(/\\+$/, "");
  return full;
}

function stagePathsEqual(a, b) {
  const na = normalizeStageRealPath(a);
  const nb = normalizeStageRealPath(b);
  if (na === null || nb === null) return false;
  return na.toLowerCase() === nb.toLowerCase();
}

export function assertOwnershipFreshAtConnect(gate, atEpochMs, label = "socket") {
  const observed = gate?.observedAtEpochMs;
  assert(Number.isInteger(observed) && observed > 0,
    `${label} ownership gate observedAtEpochMs missing/invalid: ${observed}`);
  assert(Number.isInteger(atEpochMs), `${label} connect epoch ms invalid: ${atEpochMs}`);
  const elapsedMs = atEpochMs - observed;
  assert(elapsedMs >= 0 && elapsedMs <= 2000,
    `${label} ownership gate stale at connect: observedAtEpochMs=${observed} atEpochMs=${atEpochMs} elapsedMs=${elapsedMs} > 2000`);
  return elapsedMs;
}

export function validateOwnershipRecord(record, paperPid, port, expectedStageRealPath) {
  const reasons = [];
  if (!record || typeof record !== "object" || Array.isArray(record)) {
    return { ok: false, reasons: ["ownership record missing/not an object"], normalized: {} };
  }
  // Fixed H1 contract: every field is mandatory and fail-closed. Node verifies
  // ok===true, mode, port, freshnessMs<=2000, freshnessLimitMs===2000,
  // owningProcess===paperPid, expectedProcess===paperPid,
  // localAddress==="127.0.0.1", wildcardCount===0, stageRealPath normalized
  // equality with the expected stage, errors is an empty array, and
  // observedAtEpochMs is a positive integer (rechecked at connect time).
  if (record.ok !== true) reasons.push(`ok=${JSON.stringify(record.ok)} != true`);
  if (record.mode !== "verify-socket-ownership") {
    reasons.push(`mode=${JSON.stringify(record.mode)} != "verify-socket-ownership"`);
  }
  if (record.port !== port) reasons.push(`port=${JSON.stringify(record.port)} != ${port}`);
  const freshnessMs = record.freshnessMs;
  if (!Number.isInteger(freshnessMs) || freshnessMs < 0 || freshnessMs > 2000) {
    reasons.push(`freshnessMs=${JSON.stringify(record.freshnessMs)} violates <=2000`);
  }
  if (record.freshnessLimitMs !== 2000) {
    reasons.push(`freshnessLimitMs=${JSON.stringify(record.freshnessLimitMs)} != 2000`);
  } else if (Number.isInteger(freshnessMs) && freshnessMs > record.freshnessLimitMs) {
    reasons.push(`freshnessMs=${record.freshnessMs} exceeds freshnessLimitMs=${record.freshnessLimitMs}`);
  }
  if (record.owningProcess !== Number(paperPid)) {
    reasons.push(`owningProcess=${JSON.stringify(record.owningProcess)} != paperPid=${paperPid}`);
  }
  if (record.expectedProcess !== Number(paperPid)) {
    reasons.push(`expectedProcess=${JSON.stringify(record.expectedProcess)} != paperPid=${paperPid}`);
  }
  if (record.wildcardCount !== 0) {
    reasons.push(`wildcardCount=${JSON.stringify(record.wildcardCount)} != 0`);
  }
  if (record.localAddress !== "127.0.0.1") {
    reasons.push(`localAddress=${JSON.stringify(record.localAddress)} != 127.0.0.1`);
  }
  if (typeof record.stageRealPath !== "string" || record.stageRealPath.trim() === "") {
    reasons.push(`stageRealPath=${JSON.stringify(record.stageRealPath)} missing/not a string`);
  } else if (!stagePathsEqual(record.stageRealPath, expectedStageRealPath)) {
    reasons.push(`stageRealPath=${JSON.stringify(record.stageRealPath)} != expected ${JSON.stringify(expectedStageRealPath)} (normalized)`);
  }
  if (!Array.isArray(record.errors)) {
    reasons.push(`errors=${JSON.stringify(record.errors)} must be an array (empty)`);
  } else if (record.errors.length > 0) {
    reasons.push(`gate errors non-empty: ${record.errors.join("; ")}`);
  }
  if (!Number.isInteger(record.observedAtEpochMs) || record.observedAtEpochMs <= 0) {
    reasons.push(`observedAtEpochMs=${JSON.stringify(record.observedAtEpochMs)} missing/invalid`);
  }
  return {
    ok: reasons.length === 0,
    reasons,
    normalized: {
      ok: record.ok === true,
      mode: typeof record.mode === "string" ? record.mode : null,
      port: Number.isInteger(record.port) ? record.port : null,
      freshnessMs: Number.isInteger(freshnessMs) ? freshnessMs : null,
      freshnessLimitMs: Number.isInteger(record.freshnessLimitMs) ? record.freshnessLimitMs : null,
      owningProcess: Number.isInteger(record.owningProcess) ? record.owningProcess : null,
      expectedProcess: Number.isInteger(record.expectedProcess) ? record.expectedProcess : null,
      localAddress: typeof record.localAddress === "string" ? record.localAddress : null,
      wildcardCount: Number.isInteger(record.wildcardCount) ? record.wildcardCount : null,
      stageRealPath: typeof record.stageRealPath === "string" ? record.stageRealPath : null,
      errors: Array.isArray(record.errors) ? record.errors : [],
      observedAtEpochMs: Number.isInteger(record.observedAtEpochMs) ? record.observedAtEpochMs : null,
    },
  };
}

// Socket-session evidence contract (PS verifies the same shape): non-empty,
// every timestamp non-null with connectStarted <= monitorAttached <= connected,
// remote 127.0.0.1:<role port>, unexpectedClose==false, and regated==true from
// the second session *of the same role* onward (per-role counting, matching
// PS Test-TvPlannedReconnectRegate; the rule is one-directional: first
// sessions of a role are minted with regated==false but PS only requires
// true from the second session of that role onward).
export function validateSocketSessions(sessions) {
  const reasons = [];
  if (!Array.isArray(sessions) || sessions.length === 0) {
    return { ok: false, reasons: ["socketSessions must be a non-empty array"] };
  }
  const expectedPortByRole = { rcon: 25578, bot1: 1126, bot2: 1126 };
  const seenIds = new Set();
  const perRoleCount = {};
  sessions.forEach((s, idx) => {
    const roleKey = s && typeof s === "object" ? String(s.role) : "";
    const roleSessionIndex = (perRoleCount[roleKey] ?? 0) + 1;
    perRoleCount[roleKey] = roleSessionIndex;
    const at = `socketSessions[${idx}]`;
    if (!s || typeof s !== "object" || Array.isArray(s)) { reasons.push(`${at}: not an object`); return; }
    if (!Number.isInteger(s.socketSessionId) || s.socketSessionId <= 0) reasons.push(`${at}: socketSessionId invalid`);
    else if (seenIds.has(s.socketSessionId)) reasons.push(`${at}: duplicate socketSessionId ${s.socketSessionId}`);
    else seenIds.add(s.socketSessionId);
    if (!(s.role in expectedPortByRole)) reasons.push(`${at}: role=${JSON.stringify(s.role)} not rcon|bot1|bot2`);
    else if (s.port !== expectedPortByRole[s.role]) reasons.push(`${at}: role=${s.role} port=${s.port}, want ${expectedPortByRole[s.role]}`);
    if (s.host !== "127.0.0.1") reasons.push(`${at}: host=${JSON.stringify(s.host)} != 127.0.0.1`);
    if (s.localAddress !== "127.0.0.1") reasons.push(`${at}: localAddress=${JSON.stringify(s.localAddress)} != 127.0.0.1`);
    if (!Number.isInteger(s.localPort) || s.localPort <= 0) reasons.push(`${at}: localPort invalid: ${s.localPort}`);
    if (s.remoteAddress !== "127.0.0.1") reasons.push(`${at}: remoteAddress=${JSON.stringify(s.remoteAddress)} != 127.0.0.1`);
    if (expectedPortByRole[s.role] !== undefined && s.remotePort !== expectedPortByRole[s.role]) {
      reasons.push(`${at}: remotePort=${s.remotePort} != ${expectedPortByRole[s.role]}`);
    }
    for (const field of ["connectStartedAtEpochMs", "monitorAttachedAtEpochMs", "connectedAtEpochMs", "closedAtEpochMs"]) {
      if (!Number.isInteger(s[field]) || s[field] === null) reasons.push(`${at}: ${field} must be non-null epoch ms: ${s[field]}`);
    }
    if (Number.isInteger(s.connectStartedAtEpochMs) && Number.isInteger(s.monitorAttachedAtEpochMs)
      && Number.isInteger(s.connectedAtEpochMs)) {
      if (!(s.connectStartedAtEpochMs <= s.monitorAttachedAtEpochMs && s.monitorAttachedAtEpochMs <= s.connectedAtEpochMs)) {
        reasons.push(`${at}: ordering violated started=${s.connectStartedAtEpochMs} monitor=${s.monitorAttachedAtEpochMs} connected=${s.connectedAtEpochMs}`);
      }
    }
    if (Number.isInteger(s.closedAtEpochMs) && Number.isInteger(s.connectedAtEpochMs) && s.closedAtEpochMs < s.connectedAtEpochMs) {
      reasons.push(`${at}: closedAtEpochMs ${s.closedAtEpochMs} < connectedAtEpochMs ${s.connectedAtEpochMs}`);
    }
    if (typeof s.plannedClose !== "boolean") reasons.push(`${at}: plannedClose must be boolean`);
    if (typeof s.regated !== "boolean") reasons.push(`${at}: regated must be boolean`);
    if (roleSessionIndex >= 2 && s.regated !== true) {
      reasons.push(`${at}: regated must be true from the second session of role ${s.role} onward (per-role #${roleSessionIndex})`);
    }
    if (s.unexpectedClose !== false) reasons.push(`${at}: unexpectedClose=${JSON.stringify(s.unexpectedClose)} != false`);
  });
  return { ok: reasons.length === 0, reasons };
}

// ---------------------------------------------------------------------------
// --self-check: no network. Exercises RCON frame round-trip, VarInt,
// split/coalesce reassembly, all five magic sample decodes (strict, plus
// negative cases), ownership validation, budget/expectation arithmetic.
// ---------------------------------------------------------------------------

function sampleMedia(overrides = {}) {
  return {
    normalizedId: FIXTURE_MEDIA_ID,
    serviceCandidate: "DIRECT_MEDIA",
    title: "B-234a sync test",
    durationSec: 10,
    thumbnailUrlOrEmpty: "",
    accessStatus: "VERIFIED_PUBLIC",
    seekability: "SEEKABLE",
    liveHint: false,
    ...overrides,
  };
}

export function runSelfCheck() {
  const checks = [];
  const check = (name, fn) => {
    try {
      const detail = fn();
      checks.push({ name, ok: true, detail: detail ?? null });
    } catch (err) {
      checks.push({ name, ok: false, detail: String(err?.message ?? err) });
    }
  };

  check("rcon-frame-roundtrip", () => {
    const cases = [
      { id: 11, type: 3, body: "secret-password" },
      { id: 12, type: 2, body: "tv admin status" },
      { id: -1, type: 2, body: "" },
      { id: 13, type: 0, body: "multi\nline\nbody" },
    ];
    for (const c of cases) {
      const splitter = new RconFrameSplitter();
      const packets = splitter.feed(encodeRconFrame(c.id, c.type, c.body));
      assert(packets.length === 1, `expected 1 packet for id=${c.id}, got ${packets.length}`);
      assert(packets[0].id === c.id && packets[0].type === c.type && packets[0].body === c.body,
        `roundtrip mismatch for id=${c.id}: ${JSON.stringify(packets[0])}`);
    }
    return `${cases.length} frames round-tripped (auth type=3 / command type=2 / response type=0)`;
  });

  check("varint-roundtrip", () => {
    const values = [0, 1, 127, 128, 255, 300, 16383, 16384, 2_000_000_000, -1, -12345];
    for (const v of values) {
      const encoded = encodeVarInt(v);
      const decoded = decodeVarInt(encoded, 0);
      assert(decoded.value === v, `VarInt ${v} -> ${decoded.value}`);
      assert(decoded.bytesRead === encoded.length, `VarInt ${v} length mismatch`);
    }
    // Offset decoding inside a larger buffer.
    const buf = Buffer.concat([Buffer.from([0xaa]), encodeVarInt(300), Buffer.from([0xbb])]);
    const at = decodeVarInt(buf, 1);
    assert(at.value === 300 && at.bytesRead === 2, "offset VarInt decode failed");
    return `${values.length} values + offset decode`;
  });

  check("rcon-split-and-coalesce", () => {
    const frames = [
      encodeRconFrame(21, 2, "fill 1 2 3 4 5 6 minecraft:stone"),
      encodeRconFrame(22, 0, "Successfully filled"),
      encodeRconFrame(23, 0, ""),
    ];
    const joined = Buffer.concat(frames);
    const expected = [
      { id: 21, type: 2, body: "fill 1 2 3 4 5 6 minecraft:stone" },
      { id: 22, type: 0, body: "Successfully filled" },
      { id: 23, type: 0, body: "" },
    ];
    for (const chunkSize of [1, 3, 7, 64, joined.length]) {
      const splitter = new RconFrameSplitter();
      const got = [];
      for (let off = 0; off < joined.length; off += chunkSize) {
        got.push(...splitter.feed(joined.subarray(off, Math.min(joined.length, off + chunkSize))));
      }
      assert(got.length === expected.length, `chunk=${chunkSize} packets=${got.length}`);
      for (let i = 0; i < expected.length; i += 1) {
        assert(got[i].id === expected[i].id && got[i].type === expected[i].type && got[i].body === expected[i].body,
          `chunk=${chunkSize} packet ${i} mismatch`);
      }
    }
    return "byte-wise/7B/coalesced reassembly identical";
  });

  check("rcon-sentinel-after-first-response", () => {
    const fakeSocket = {
      writes: [],
      write(buf) { this.writes.push(Buffer.from(buf)); },
    };
    const rcon = new SelfContainedRcon({});
    rcon.socket = fakeSocket;
    const pendingPromise = rcon.exchange(2, "help", { timeoutMs: 5_000 });
    pendingPromise.catch(() => {});
    assert(fakeSocket.writes.length === 1,
      `sentinel pipelined behind command: writes=${fakeSocket.writes.length}`);
    const decodeOne = (buf) => {
      const packets = new RconFrameSplitter().feed(buf);
      assert(packets.length === 1, `expected exactly 1 frame, got ${packets.length}`);
      return packets[0];
    };
    const cmdFrame = decodeOne(fakeSocket.writes[0]);
    assert(cmdFrame.type === 2 && cmdFrame.body === "help",
      `first write is not the command frame: ${JSON.stringify(cmdFrame)}`);
    rcon.onPacket({ id: cmdFrame.id, type: 0, body: "chunk-1" });
    assert(fakeSocket.writes.length === 2, "sentinel not sent after first response packet");
    const sentinelFrame = decodeOne(fakeSocket.writes[1]);
    assert(sentinelFrame.type === 0 && sentinelFrame.body === "" && sentinelFrame.id !== cmdFrame.id,
      `second write is not an empty sentinel: ${JSON.stringify(sentinelFrame)}`);
    rcon.onPacket({ id: cmdFrame.id, type: 0, body: "chunk-2" });
    assert(rcon.pending !== null, "exchange settled before sentinel response");
    rcon.onPacket({ id: sentinelFrame.id, type: 0, body: "Unknown request 0" });
    assert(rcon.pending === null, "exchange did not settle on sentinel response");
    return "1 write at exchange, sentinel after first response chunk, settle on sentinel id";
  });

  const sampleFrames = () => {
    const ftv1 = encodeTvFrame("FTV1", TV_DIRECTION_S2C, {
      connectionId: "conn-1", tvId: "tv-1", subscriptionGeneration: 1,
      stateRevision: 2, timelineGeneration: 1, queueRevision: 3,
      explicitSeekSeq: 0, world: "world", x: 120.5, y: 100, z: 0.5,
      facing: "NORTH", sizeType: "SMALL_1X1", mountType: "STAND",
      ownerUuid: "11111111-1111-1111-1111-111111111111", ownerName: "fugubot1",
      permissionMode: "OWNER_ONLY", playState: "IDLE", currentMedia: null,
      anchorVideoPosMs: 0, anchorServerEpochMs: 1_700_000_000_000,
      playbackRate: 1, queueLength: 0, viewerCount: 1,
      subscribeRequestIdOrEmpty: "req-1", previousSubscriptionGeneration: 0,
    }, TV_MAX_BYTES.FTV1);
    const ftq1 = encodeTvFrame("FTQ1", TV_DIRECTION_S2C, {
      connectionId: "conn-1", tvId: "tv-1", subscriptionGeneration: 1,
      queueRevision: 3, pageIndex: 0, totalCount: 1, hasMore: false,
      items: [sampleMedia()],
    }, TV_MAX_BYTES.FTQ1);
    const fth1 = encodeTvFrame("FTH1", TV_DIRECTION_S2C, {
      connectionId: "conn-1", tvId: "tv-1", subscriptionGeneration: 1,
      pageIndex: 0, totalCount: 1, hasMore: false, shelfId: "home",
      shelfTitle: "", queryOrEmpty: "", items: [sampleMedia()],
    }, TV_MAX_BYTES.FTH1);
    const ftk1 = encodeTvFrame("FTK1", TV_DIRECTION_S2C, {
      pingId: "ping-1", subscriptionGeneration: 1, clientSendMonoMs: 42,
      serverEpochMs: 1_700_000_000_000, expiresAtEpochMs: 1_700_000_030_000,
    }, TV_MAX_BYTES.FTK1);
    const ftc1 = encodeTvFrame("FTC1", TV_DIRECTION_S2C, {
      connectionId: "conn-1", requestId: "req-9", tvId: "tv-1",
      activeSubscriptionGeneration: 1, activeTimelineGeneration: 1,
      activeStateRevision: 2, activeQueueRevision: 3, accepted: false,
      rejectionCode: "RESYNC_RESUBSCRIBE_REQUIRED", detailOrEmpty: "",
    }, TV_MAX_BYTES.FTC1);
    return { FTV1: ftv1, FTQ1: ftq1, FTH1: fth1, FTK1: ftk1, FTC1: ftc1 };
  };

  check("tv-wire-all-magics-decode", () => {
    assert(TV_MAGICS.length === 5, "expected exactly 5 magics");
    const frames = sampleFrames();
    const expectedKeys = { FTV1: 26, FTQ1: 8, FTH1: 10, FTK1: 5, FTC1: 10 };
    for (const magic of TV_MAGICS) {
      const decoded = decodeTvFrame(frames[magic], magic, TV_DIRECTION_S2C);
      assert(decoded.magic === magic && decoded.version === 2 && decoded.direction === 1, `${magic} header`);
      assert(Object.keys(decoded.payload).length === expectedKeys[magic],
        `${magic} key count ${Object.keys(decoded.payload).length} != ${expectedKeys[magic]}`);
    }
    // FTC1 C2S action encode/decode shape (direction separated).
    const action = encodeTvAction({
      kind: "subscribe", tvId: "tv-1", requestId: "req-1",
      previousSubscriptionGeneration: 0, watchAlong: false,
    });
    assert(action.subarray(0, 4).toString("ascii") === "FTC1" && action[5] === 2, "C2S action header");
    return "FTV1/FTQ1/FTH1/FTK1/FTC1 strict decode + FTC1 C2S encode";
  });

  check("tv-wire-negative-cases", () => {
    const frames = sampleFrames();
    const badVersion = Buffer.from(frames.FTV1);
    badVersion[4] = 1;
    let threw = 0;
    const expectThrow = (fn, label) => {
      let ok = false;
      try { fn(); } catch { ok = true; }
      assert(ok, `${label} must throw`);
      threw += 1;
    };
    expectThrow(() => decodeTvFrame(badVersion, "FTV1", 1), "bad version");
    expectThrow(() => decodeTvFrame(frames.FTV1, "FTQ1", 1), "wrong magic");
    expectThrow(() => decodeTvFrame(frames.FTV1, "FTV1", 2), "wrong direction");
    const badFlags = Buffer.from(frames.FTK1);
    badFlags[6] = 9;
    expectThrow(() => decodeTvFrame(badFlags, "FTK1", 1), "non-zero flags");
    const extraKey = encodeTvFrame("FTK1", 1, {
      pingId: "p", subscriptionGeneration: 1, clientSendMonoMs: 1,
      serverEpochMs: 2, expiresAtEpochMs: 3, surprise: true,
    }, TV_MAX_BYTES.FTK1);
    expectThrow(() => decodeTvFrame(extraKey, "FTK1", 1), "extra key");
    const missingKey = encodeTvFrame("FTK1", 1, {
      pingId: "p", subscriptionGeneration: 1, clientSendMonoMs: 1, serverEpochMs: 2,
    }, TV_MAX_BYTES.FTK1);
    expectThrow(() => decodeTvFrame(missingKey, "FTK1", 1), "missing key");
    const badResult = encodeTvFrame("FTC1", 1, {
      connectionId: "c", requestId: "r", tvId: "t",
      activeSubscriptionGeneration: 0, activeTimelineGeneration: 0,
      activeStateRevision: 0, activeQueueRevision: 0,
      accepted: true, rejectionCode: "RATE_LIMITED", detailOrEmpty: "",
    }, TV_MAX_BYTES.FTC1);
    expectThrow(() => decodeTvFrame(badResult, "FTC1", 1), "accepted+rejectionCode");
    const urlPayload = encodeTvFrame("FTK1", 1, {
      pingId: "http://example.invalid/x", subscriptionGeneration: 1,
      clientSendMonoMs: 1, serverEpochMs: 2, expiresAtEpochMs: 3,
    }, TV_MAX_BYTES.FTK1);
    expectThrow(() => decodeTvFrame(urlPayload, "FTK1", 1), "url scheme in identifier pingId");
    return `${threw} negative cases rejected`;
  });

  check("ownership-gate-validation", () => {
    const without = (obj, key) => { const c = { ...obj }; delete c[key]; return c; };
    const base = {
      ok: true, mode: "verify-socket-ownership", port: 1126,
      freshnessMs: 2000, freshnessLimitMs: 2000,
      owningProcess: 4242, expectedProcess: 4242, localAddress: "127.0.0.1",
      wildcardCount: 0, stageRealPath: "C:\\stage", errors: [],
      observedAtEpochMs: 1_700_000_000_000,
    };
    const good = validateOwnershipRecord(base, 4242, 1126, "C:\\stage");
    assert(good.ok, `valid record must pass: ${good.reasons.join(";")}`);
    const goodRcon = validateOwnershipRecord({ ...base, port: 25578 }, 4242, 25578, "c:/stage/");
    assert(goodRcon.ok, `valid RCON record (normalized stage) must pass: ${goodRcon.reasons.join(";")}`);
    const cases = [
      [{ ...base, freshnessMs: 2001 }, "stale"],
      [{ ...base, owningProcess: 9999 }, "wrong pid"],
      [{ ...base, expectedProcess: 9999 }, "wrong expected pid"],
      [{ ...base, localAddress: "0.0.0.0" }, "wildcard addr"],
      [{ ...base, port: 25578 }, "wrong port"],
      [{ ...base, wildcardCount: 1 }, "wildcard count"],
      [{ ...base, ok: false }, "ok false"],
      [{ ...base, errors: ["boom"] }, "errors non-empty"],
      [{ ...base, freshnessLimitMs: 9999 }, "freshnessLimitMs != 2000"],
      [{ ...base, mode: "other" }, "wrong mode"],
      [{ ...base, stageRealPath: "C:\\other" }, "stage mismatch"],
      [without(base, "freshnessLimitMs"), "missing freshnessLimitMs"],
      [without(base, "expectedProcess"), "missing expectedProcess"],
      [without(base, "localAddress"), "missing localAddress"],
      [without(base, "stageRealPath"), "missing stageRealPath"],
      [without(base, "errors"), "missing errors"],
      [{ ...base, errors: "none" }, "errors not array"],
      [without(base, "mode"), "missing mode"],
      [without(base, "observedAtEpochMs"), "missing observedAtEpochMs"],
      [{ ...base, observedAtEpochMs: 0 }, "zero observedAtEpochMs"],
      [{ freshnessMs: 10, owningProcess: 4242, remoteAddress: "127.0.0.1", remotePort: 1126 }, "legacy shape rejected"],
    ];
    for (const [rec, label] of cases) {
      const res = validateOwnershipRecord(rec, 4242, 1126, "C:\\stage");
      assert(!res.ok, `${label} must fail`);
    }
    assert(!validateOwnershipRecord(base, 4242, 1126).ok, "missing expected stage must fail closed");
    // Connect-time freshness recheck against observedAtEpochMs.
    assert(assertOwnershipFreshAtConnect(good.normalized, base.observedAtEpochMs + 2000, "self-check") === 2000,
      "exactly 2000ms at connect must pass");
    let staleThrew = false;
    try { assertOwnershipFreshAtConnect(good.normalized, base.observedAtEpochMs + 2001, "self-check"); } catch { staleThrew = true; }
    assert(staleThrew, "2001ms at connect must fail");
    let missingThrew = false;
    try { assertOwnershipFreshAtConnect({ observedAtEpochMs: null }, base.observedAtEpochMs, "self-check"); } catch { missingThrew = true; }
    assert(missingThrew, "missing observedAt at connect must fail");
    return "all mandatory fields fail-closed + stage normalized + connect-time <=2000ms recheck";
  });

  check("socket-sessions-schema", () => {
    const mk = (id, role, port, extra = {}) => ({
      socketSessionId: id, role, host: "127.0.0.1", port,
      localAddress: "127.0.0.1", localPort: 51000 + id,
      remoteAddress: "127.0.0.1", remotePort: port,
      connectStartedAtEpochMs: 1000 * id, monitorAttachedAtEpochMs: 1000 * id + 1,
      connectedAtEpochMs: 1000 * id + 2, closedAtEpochMs: 1000 * id + 3,
      plannedClose: true, regated: false, unexpectedClose: false,
      ...extra,
    });
    // Per-role regated: first session of each role is un-regated (even when
    // it is not the first session overall); only the 2nd+ session *of the
    // same role* must carry regated==true. mk(4, bot2) is bot2's second.
    const good = [
      mk(1, "rcon", 25578),
      mk(2, "bot1", 1126),
      mk(3, "bot2", 1126),
      mk(4, "bot2", 1126, { regated: true }),
      mk(5, "rcon", 25578, { regated: true }),
    ];
    const verdict = validateSocketSessions(good);
    assert(verdict.ok, `valid sessions must pass: ${verdict.reasons.join(";")}`);
    // The second session overall being the first of its role with
    // regated==false must PASS (per-role counting, not overall counting).
    assert(validateSocketSessions([mk(1, "rcon", 25578), mk(2, "bot1", 1126)]).ok,
      "first session of a role (overall 2nd) with regated=false must pass");
    const badCases = [
      [[], "empty"],
      [[mk(1, "rcon", 25578, { connectedAtEpochMs: null })], "null connectedAt"],
      [[mk(1, "rcon", 25578, { monitorAttachedAtEpochMs: 999 })], "ordering"],
      [[mk(1, "rcon", 25578), mk(2, "bot1", 1126, { remoteAddress: "10.0.0.1" })], "remote host"],
      [[mk(1, "bot1", 1126), mk(2, "bot1", 1126, { regated: false })], "second session of same role regated false"],
      [[mk(1, "rcon", 25578), mk(2, "bot1", 1126), mk(3, "bot1", 1126, { regated: false })], "second bot1 regated false"],
      [[mk(1, "rcon", 25578, { unexpectedClose: true })], "unexpectedClose"],
      [[mk(1, "rcon", 1126)], "role port mismatch"],
      [[mk(1, "rcon", 25578), mk(1, "bot1", 1126)], "duplicate id"],
    ];
    for (const [sessions, label] of badCases) {
      assert(!validateSocketSessions(sessions).ok, `${label} must fail`);
    }
    return "schema/order/endpoint/per-role-regated/unexpected accept+reject paths";
  });

  check("tv-wire-strict-fields", () => {
    const expectThrow = (fn, label) => {
      let ok = false;
      try { fn(); } catch { ok = true; }
      assert(ok, `${label} must throw`);
    };
    const ftqBase = () => ({
      connectionId: "conn-1", tvId: "tv-1", subscriptionGeneration: 1,
      queueRevision: 3, pageIndex: 0, totalCount: 1, hasMore: false,
      items: [sampleMedia()],
    });
    const dupBody = Buffer.from(JSON.stringify(ftqBase()).replace('"tvId":"tv-1"', '"tvId":"tv-1","tvId":"tv-2"'), "utf8");
    const header = Buffer.alloc(8);
    header.write("FTQ1", 0, "ascii"); header[4] = 2; header[5] = 1;
    const dupFrame = Buffer.concat([header, dupBody]);
    expectThrow(() => decodeTvFrame(dupFrame, "FTQ1", 1), "duplicate key");
    const thumbOk = encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "https://example.invalid/t.jpg" })] }, TV_MAX_BYTES.FTQ1);
    assert(decodeTvFrame(thumbOk, "FTQ1", 1).payload.items[0].thumbnailUrlOrEmpty.startsWith("https://"), "valid thumbnail URL must pass");
    // Java TvPayloadSafetyGuard:170-186 imposes no scheme/host/length rule on
    // dedicated URLs: a relative reference and a non-http(s) scheme parse via
    // URI.create and pass unless they carry userinfo/forbidden params. A
    // dangling "://" malformed value still fails (URISyntaxException there).
    assert(decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "not-a-url" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1)
      .payload.items[0].thumbnailUrlOrEmpty === "not-a-url", "relative thumbnail reference must pass (Java URI.create)");
    assert(decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "ftp://example.invalid/t.jpg" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1)
      .payload.items[0].thumbnailUrlOrEmpty.startsWith("ftp://"), "non-http(s) thumbnail scheme must pass (Java has no scheme restriction)");
    assert(decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: `https://example.invalid/${"a".repeat(1100)}.jpg` })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1)
      .payload.items[0].thumbnailUrlOrEmpty.length > 1024, "long harmless thumbnail URL must pass (Java has no 1024-byte cap)");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "://example.invalid/t.jpg" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "malformed scheme thumbnail");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "ftp://user@example.invalid/t.jpg" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "ftp thumbnail userinfo");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "ftp://example.invalid/t.jpg?token=abc" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "ftp thumbnail token query");
    // Free-text title: an ordinary URL mention passes (Java guard), while a
    // candidate with userinfo or a signed/credential parameter is rejected.
    const titleUrlOk = encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ title: "see http://example.invalid/x" })] }, TV_MAX_BYTES.FTQ1);
    assert(decodeTvFrame(titleUrlOk, "FTQ1", 1).payload.items[0].title.includes("http://"), "ordinary URL mention in title must pass");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ title: "see https://user:pass@example.invalid/x" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "userinfo URL candidate in title");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ title: "see https://example.invalid/x?token=abc" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "signed param URL candidate in title");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "https://user@example.invalid/t.jpg" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "thumbnail userinfo");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "https://example.invalid/t.jpg?token=abc" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "thumbnail token query");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "https://example.invalid/t.jpg?%74oken=abc" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "thumbnail percent-decoded token query");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "https://example.invalid/t.jpg?a=1;signature=abc" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "thumbnail semicolon signature query");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "https://example.invalid/t.jpg#token=abc" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "thumbnail token fragment");
    const thumbQueryOk = encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ thumbnailUrlOrEmpty: "https://example.invalid/t.jpg?v=2" })] }, TV_MAX_BYTES.FTQ1);
    assert(decodeTvFrame(thumbQueryOk, "FTQ1", 1).payload.items[0].thumbnailUrlOrEmpty.includes("?v=2"), "harmless thumbnail query must pass");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: null }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "items null");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [null] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "item null");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), queueRevision: -1 }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "negative queueRevision");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), connectionId: "" }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "empty connectionId");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ durationSec: -1 })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "negative durationSec");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ accessStatus: "BOGUS" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "bad accessStatus enum");
    const ftvBase = {
      connectionId: "conn-1", tvId: "tv-1", subscriptionGeneration: 1,
      stateRevision: 2, timelineGeneration: 1, queueRevision: 3,
      explicitSeekSeq: 0, world: "world", x: 1, y: 64, z: 2,
      facing: "UP", sizeType: "SMALL_1X1", mountType: "STAND",
      ownerUuid: "11111111-1111-1111-1111-111111111111", ownerName: "fugubot1",
      permissionMode: "OWNER_ONLY", playState: "IDLE", currentMedia: null,
      anchorVideoPosMs: 0, anchorServerEpochMs: 1700000000000,
      playbackRate: 1, queueLength: 0, viewerCount: 1,
      subscribeRequestIdOrEmpty: "", previousSubscriptionGeneration: 0,
    };
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTV1", 1, ftvBase, TV_MAX_BYTES.FTV1), "FTV1", 1), "bad facing enum");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTV1", 1, { ...ftvBase, facing: "NORTH", ownerUuid: "not-a-uuid" }, TV_MAX_BYTES.FTV1), "FTV1", 1), "bad ownerUuid");
    return "duplicate-keys/thumbnail-userinfo+signed-params/title-free-text-url/null-items/enum/range guards";
  });

  check("tv-wire-java-contract", () => {
    const expectThrow = (fn, label) => {
      let ok = false;
      try { fn(); } catch { ok = true; }
      assert(ok, `${label} must throw`);
    };
    const ftqBase = () => ({
      connectionId: "conn-1", tvId: "tv-1", subscriptionGeneration: 1,
      queueRevision: 3, pageIndex: 0, totalCount: 1, hasMore: false,
      items: [sampleMedia()],
    });
    const fthBase = () => ({
      connectionId: "conn-1", tvId: "tv-1", subscriptionGeneration: 1,
      pageIndex: 0, totalCount: 1, hasMore: false, shelfId: "home",
      shelfTitle: "", queryOrEmpty: "", items: [sampleMedia()],
    });
    // UNKNOWN service candidate is a real Java enum value.
    assert(decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ serviceCandidate: "UNKNOWN" })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1)
      .payload.items[0].serviceCandidate === "UNKNOWN", "UNKNOWN serviceCandidate must decode");
    // Byte-length limits (Java requireUtf8Within): ids/normalizedId 64B.
    assert(decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), tvId: "a".repeat(64), items: [sampleMedia({ normalizedId: "b".repeat(64) })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1)
      .payload.tvId.length === 64, "64-byte tvId/normalizedId must pass");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), tvId: "a".repeat(65) }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "65-byte tvId");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ normalizedId: "b".repeat(65) })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "65-byte normalizedId");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), connectionId: "c".repeat(65) }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "65-byte connectionId");
    // Media title 256-byte limit; shelfTitle has no Java cap (see below).
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, { ...ftqBase(), items: [sampleMedia({ title: "a".repeat(257) })] }, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "257-byte title");
    assert(decodeTvFrame(encodeTvFrame("FTH1", 1, { ...fthBase(), shelfTitle: "see https://example.invalid/x" }, TV_MAX_BYTES.FTH1), "FTH1", 1)
      .payload.shelfTitle.includes("https://"), "ordinary URL mention in shelfTitle must pass");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTH1", 1, { ...fthBase(), shelfTitle: "https://example.invalid/x?api_key=1" }, TV_MAX_BYTES.FTH1), "FTH1", 1), "signed URL candidate in shelfTitle");
    // Java TvHomePageFrame:30 imposes no shelfTitle length/byte cap.
    assert(decodeTvFrame(encodeTvFrame("FTH1", 1, { ...fthBase(), shelfTitle: "a".repeat(300) }, TV_MAX_BYTES.FTH1), "FTH1", 1)
      .payload.shelfTitle.length === 300, "300-char shelfTitle must pass (Java has no shelfTitle cap)");
    // shelfId empty allowed but any URL scheme rejected; query 128 chars.
    assert(decodeTvFrame(encodeTvFrame("FTH1", 1, { ...fthBase(), shelfId: "", queryOrEmpty: "q".repeat(128) }, TV_MAX_BYTES.FTH1), "FTH1", 1)
      .payload.shelfId === "", "empty shelfId + 128-char query must pass");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTH1", 1, { ...fthBase(), shelfId: "http://example.invalid" }, TV_MAX_BYTES.FTH1), "FTH1", 1), "URL scheme in shelfId");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTH1", 1, { ...fthBase(), queryOrEmpty: "q".repeat(129) }, TV_MAX_BYTES.FTH1), "FTH1", 1), "129-char query");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTH1", 1, { ...fthBase(), queryOrEmpty: "see http://example.invalid" }, TV_MAX_BYTES.FTH1), "FTH1", 1), "URL scheme in query");
    // Page item limits: FTQ1 50, FTH1 20.
    const ftq51 = { ...ftqBase(), totalCount: 51, hasMore: true, items: Array.from({ length: 51 }, () => sampleMedia()) };
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTQ1", 1, ftq51, TV_MAX_BYTES.FTQ1), "FTQ1", 1), "FTQ1 51 items");
    const fth21 = { ...fthBase(), totalCount: 21, hasMore: true, items: Array.from({ length: 21 }, () => sampleMedia()) };
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTH1", 1, fth21, TV_MAX_BYTES.FTH1), "FTH1", 1), "FTH1 21 items");
    // FTC1: tvId "" (unidentified) allowed; detailOrEmpty forbids schemes.
    const ftcBase = {
      connectionId: "conn-1", requestId: "req-9", tvId: "",
      activeSubscriptionGeneration: 1, activeTimelineGeneration: 1,
      activeStateRevision: 2, activeQueueRevision: 3, accepted: false,
      rejectionCode: "TV_NOT_ACTIVE", detailOrEmpty: "",
    };
    assert(decodeTvFrame(encodeTvFrame("FTC1", 1, ftcBase, TV_MAX_BYTES.FTC1), "FTC1", 1).payload.tvId === "",
      "FTC1 tvId empty must pass");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTC1", 1, { ...ftcBase, tvId: "a".repeat(65) }, TV_MAX_BYTES.FTC1), "FTC1", 1), "FTC1 65-byte tvId");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTC1", 1, { ...ftcBase, detailOrEmpty: "see http://example.invalid" }, TV_MAX_BYTES.FTC1), "FTC1", 1), "URL scheme in detailOrEmpty");
    // FTV1: ownerName empty allowed (Java null->""), no length cap.
    const ftvBase = {
      connectionId: "conn-1", tvId: "tv-1", subscriptionGeneration: 1,
      stateRevision: 2, timelineGeneration: 1, queueRevision: 3,
      explicitSeekSeq: 0, world: "world", x: 1, y: 64, z: 2,
      facing: "NORTH", sizeType: "SMALL_1X1", mountType: "STAND",
      ownerUuid: "11111111-1111-1111-1111-111111111111", ownerName: "",
      permissionMode: "OWNER_ONLY", playState: "IDLE", currentMedia: null,
      anchorVideoPosMs: 0, anchorServerEpochMs: 1700000000000,
      playbackRate: 1, queueLength: 0, viewerCount: 1,
      subscribeRequestIdOrEmpty: "", previousSubscriptionGeneration: 0,
    };
    assert(decodeTvFrame(encodeTvFrame("FTV1", 1, ftvBase, TV_MAX_BYTES.FTV1), "FTV1", 1).payload.ownerName === "",
      "empty ownerName must pass");
    // Java TvStateAnchorFrame:74 (ownerName) and :66 (world) impose no
    // length/byte caps beyond non-blank for world.
    assert(decodeTvFrame(encodeTvFrame("FTV1", 1, { ...ftvBase, ownerName: "a".repeat(200) }, TV_MAX_BYTES.FTV1), "FTV1", 1)
      .payload.ownerName.length === 200, "200-char ownerName must pass (Java has no ownerName cap)");
    assert(decodeTvFrame(encodeTvFrame("FTV1", 1, { ...ftvBase, world: "w".repeat(200) }, TV_MAX_BYTES.FTV1), "FTV1", 1)
      .payload.world.length === 200, "200-char world must pass (Java has no world cap)");
    expectThrow(() => decodeTvFrame(encodeTvFrame("FTV1", 1, { ...ftvBase, world: "" }, TV_MAX_BYTES.FTV1), "FTV1", 1), "empty world");
    return "64B ids / 256B titles / 128-char query / UNKNOWN / page 50+20 / empty-allowed fields";
  });

  check("queue-home-page-consistency", () => {
    const q = assertQueuePageConsistency(
      { connectionId: "c1", tvId: "tv-1", subscriptionGeneration: 2, queueRevision: 7, pageIndex: 0, totalCount: 1, hasMore: false, items: [sampleMedia()] },
      { tvId: "tv-1", connectionId: "c1", subscriptionGeneration: 2, queueRevision: 7, queueLength: 1 });
    assert(q.totalCount === 1 && q.itemCount === 1, "queue page detail");
    let threw = false;
    try {
      assertQueuePageConsistency(
        { connectionId: "c1", tvId: "tv-1", subscriptionGeneration: 2, queueRevision: 8, pageIndex: 0, totalCount: 1, hasMore: false, items: [sampleMedia()] },
        { tvId: "tv-1", connectionId: "c1", subscriptionGeneration: 2, queueRevision: 7, queueLength: 1 });
    } catch { threw = true; }
    assert(threw, "queueRevision mismatch must throw");
    const h = assertHomePageConsistency(
      { connectionId: "c1", tvId: "tv-1", subscriptionGeneration: 2, pageIndex: 0, totalCount: 1, hasMore: false, shelfId: "home", shelfTitle: "", queryOrEmpty: "", items: [sampleMedia()] },
      { tvId: "tv-1", connectionId: "c1", subscriptionGeneration: 2, shelfId: "home", shelfTitle: "", queryOrEmpty: "" });
    assert(h.shelfId === "home" && h.shelfTitle === "" && h.totalCount === 1, "home page detail (empty shelfTitle matches expected empty)");
    let shelfThrew = false;
    try {
      assertHomePageConsistency(
        { connectionId: "c1", tvId: "tv-1", subscriptionGeneration: 2, pageIndex: 0, totalCount: 1, hasMore: false, shelfId: "home", shelfTitle: "Home", queryOrEmpty: "", items: [sampleMedia()] },
        { tvId: "tv-1", connectionId: "c1", subscriptionGeneration: 2, shelfId: "home", shelfTitle: "", queryOrEmpty: "" });
    } catch { shelfThrew = true; }
    assert(shelfThrew, "shelfTitle mismatch against expected empty must throw");
    return "FTQ1/FTH1 shelf+revision+total consistency + empty shelfTitle";
  });

  check("final-pass-and-budget", () => {
    assert(computeFinalPass({ scenarioPass: true, failureCount: 0, budgetOk: true, writeOk: true }) === true, "all-good pass");
    assert(computeFinalPass({ scenarioPass: true, failureCount: 0, budgetOk: true, writeOk: false }) === false, "write failure must fail stale pass");
    assert(computeFinalPass({ scenarioPass: true, failureCount: 0, budgetOk: false, writeOk: true }) === false, "budget exceeded must fail");
    assert(computeFinalPass({ scenarioPass: true, failureCount: 1, budgetOk: true, writeOk: true }) === false, "recorded failure must fail");
    const budget = new ScenarioBudget(10);
    budget.startedAtEpochMs = Date.now() - 1000;
    let threwFinal = false;
    try { budget.check("final"); } catch (err) { threwFinal = String(err.message).includes("phase=final"); }
    assert(threwFinal, "budget.check(final) must throw after expiry");
    return "computeFinalPass truth table + budget.check(final) expiry";
  });

  check("restart-column-guards", () => {
    let threw = 0;
    const expectThrow = (fn, label) => { let ok = false; try { fn(); } catch { ok = true; } assert(ok, `${label} must throw`); threw += 1; };
    expectThrow(() => assertBootApiAllZero({}, "D"), "empty bootApi map");
    assert(assertBootApiAllZero({ buy: "0", fund: "0" }, "D") === 2, "all-zero non-empty map passes");
    expectThrow(() => assertBootApiAllZero({ buy: "1" }, "D"), "non-zero bootApi");
    assert(assertPersistedUnchanged({ fund: "1", q: "0" }, { fund: "1", q: "0" }, "C") === true, "unchanged persisted map passes");
    expectThrow(() => assertPersistedUnchanged({ fund: "1" }, { fund: "2" }, "C"), "incremented persisted map");
    expectThrow(() => assertPersistedUnchanged({}, {}, "C"), "empty persisted maps (vacuous)");
    expectThrow(() => assertPersistedUnchanged({ fund: "1" }, {}, "C"), "missing-key persisted map");
    assert(fingerprintOf({ b: 1, a: [1, 2] }) === fingerprintOf({ a: [1, 2], b: 1 }), "fingerprint key-order stable");
    assert(fingerprintOf({ a: 1 }) !== fingerprintOf({ a: 2 }), "fingerprint distinguishes values");
    return `${threw} vacuous/unchanged guards + fingerprint`;
  });

  check("config-strict-contract", () => {
    assert(resolveMode("", "main").mode === "unknown", "main alone must be unknown");
    assert(resolveMode("verify-run1", "main").mode === "verify-main", "verify-run1+main");
    assert(resolveMode("verify-run1", "restart-check").mode === "restart-check", "verify-run1+restart-check");
    assert(resolveMode("general-off", "general-off").mode === "general", "general-off pair");
    assert(resolveMode("general-off", "general-on").mode === "unknown", "mismatched general pair");
    const base = {
      mode: "restart-check", stage: "verify-run1", bootLabel: "restart-check",
      budgetKey: "restart-check", budgetExpectedMs: 90_000, budgetEnvMs: 90_000, budgetStrictOk: true,
      paperPid: 4242, rconHost: "127.0.0.1", rconPort: 25578, gamePort: 1126,
      outerRunId: "run1", launchNonce: "nonce-1", expectedBootInstanceId: "boot-1", deploymentId: "dep-1",
      stageRealPath: "C:\\stage", harnessScript: fileURLToPath(import.meta.url),
      evidenceDir: "C:\\stage\\evidence\\restart-check", isolationMode: "A",
      bot1: "fugubot1", bot2: "fugubot2", rconPassword: "pw",
      t0Sha256: "a".repeat(64), t1Sha256: "a".repeat(64),
    };
    assert(validateConfig(base).length === 0, `valid restart config: ${validateConfig(base).join(";")}`);
    for (const [mutation, label] of [
      [{ t0Sha256: "" }, "missing T0"],
      [{ t1Sha256: "xyz" }, "non-hex T1"],
      [{ rconPassword: "" }, "missing RCON password"],
      [{ budgetEnvMs: null, budgetStrictOk: false }, "missing budget env"],
      [{ deploymentId: "" }, "missing deploymentId"],
      [{ expectedBootInstanceId: "" }, "missing expected boot id"],
      [{ launchNonce: "" }, "missing launch nonce"],
      [{ isolationMode: "" }, "missing isolation mode"],
      [{ isolationMode: "C" }, "isolation mode not A|B"],
      [{ isolationMode: "a" }, "lowercase isolation mode"],
      [{ evidenceDir: "" }, "missing evidence dir"],
      [{ harnessScript: "" }, "missing harness script"],
    ]) {
      assert(validateConfig({ ...base, ...mutation }).length > 0, `${label} must fail config`);
    }
    return "pair mode resolution + restart hash/env strictness";
  });

  check("env-contract-strict", () => {
    const keys = ["B234B_HARNESS_SCRIPT", "B234B_EVIDENCE_DIR", "B234B_RCON_PASSWORD",
      "FUGU_RCON_PASSWORD", "RCON_PASSWORD", "B234B_ISOLATION_MODE", "B234B_STAGE_REAL_PATH"];
    const saved = Object.fromEntries(keys.map((k) => [k, process.env[k]]));
    try {
      delete process.env.B234B_HARNESS_SCRIPT;
      delete process.env.B234B_EVIDENCE_DIR;
      delete process.env.B234B_RCON_PASSWORD;
      process.env.FUGU_RCON_PASSWORD = "fallback-pw-1";
      process.env.RCON_PASSWORD = "fallback-pw-2";
      process.env.B234B_STAGE_REAL_PATH = "C:\\stage";
      delete process.env.B234B_ISOLATION_MODE;
      const unset = readConfig();
      assert(unset.harnessScript === "", `harness script must have no default derivation, got ${unset.harnessScript}`);
      assert(unset.evidenceDir === "", `evidence dir must have no default derivation, got ${unset.evidenceDir}`);
      assert(unset.rconPassword === "", "RCON password must ignore every non-B234B fallback variable");
      process.env.B234B_RCON_PASSWORD = "real-pw";
      process.env.B234B_ISOLATION_MODE = "B";
      const set = readConfig();
      assert(set.rconPassword === "real-pw", "B234B_RCON_PASSWORD must be the only password source");
      assert(set.isolationMode === "B", "B234B_ISOLATION_MODE must pass through for A|B validation");
    } finally {
      for (const k of keys) {
        if (saved[k] === undefined) delete process.env[k];
        else process.env[k] = saved[k];
      }
    }
    return "no harness/evidence defaults + B234B_RCON_PASSWORD only";
  });

  check("rcon-password-redaction", () => {
    const secret = "super-secret-rcon-value";
    const authMsg = rconExchangeTimeoutMessage(3, secret, true, 15_000);
    assert(authMsg.includes("body=<redacted>"), `auth timeout must redact body: ${authMsg}`);
    assert(!authMsg.includes(secret), "auth timeout must never carry the password");
    const cmdMsg = rconExchangeTimeoutMessage(2, "tv admin status", false, 30_000);
    assert(cmdMsg.includes("body=tv admin status"), "non-auth timeout keeps the (non-secret) command body");
    return "auth body=<redacted>, password absent from timeout message";
  });

  check("column-b-mailbox-entry-fingerprint", () => {
    const lines = [
      "tv verify admin-diag core-business-snapshot player=fugubot1 mailbox: apiOk=true errorCode=OK observedStatusScope=AVAILABLE_ONLY count=2",
      "tv verify admin-diag core-business-snapshot player=fugubot1 mailboxEntry: entitlementId=ent-2 status=AVAILABLE type=TV_ITEM payloadSha256=bbb mailboxRight=created recipientClaimed=false",
      "tv verify admin-diag core-business-snapshot player=fugubot1 mailboxEntry: entitlementId=ent-1 status=AVAILABLE type=TV_ITEM payloadSha256=aaa mailboxRight=created recipientClaimed=false",
      "tv verify admin-diag core-business-snapshot player=fugubot2 mailbox: apiOk=true errorCode=OK observedStatusScope=AVAILABLE_ONLY count=0",
    ];
    const parsed = parseCoreBusinessSnapshot(lines);
    const entries = mailboxEntriesProjection(parsed.players.fugubot1);
    assert(entries.length === 2, `parsed mailboxEntries=${entries.length}, want 2`);
    assert(entries[0].entitlementId === "ent-1" && entries[0].payloadSha256 === "aaa"
      && entries[0].status === "AVAILABLE" && entries[0].type === "TV_ITEM",
      `sorted entry projection mismatch: ${JSON.stringify(entries[0])}`);
    const fp = fingerprintOf(entries);
    const mutated = parseCoreBusinessSnapshot(lines.map((l) => l.replace("payloadSha256=aaa", "payloadSha256=zzz")));
    assert(fingerprintOf(mailboxEntriesProjection(mutated.players.fugubot1)) !== fp,
      "payloadSha256 change must change the mailbox-entry fingerprint");
    assert(fingerprintOf(entries) === fp, "mailbox-entry fingerprint must be deterministic");
    // Empty detail is still compared as a fingerprint (never skipped).
    const emptyEntries = mailboxEntriesProjection(parsed.players.fugubot2);
    assert(Array.isArray(emptyEntries) && emptyEntries.length === 0, "empty mailboxEntries must project to []");
    assert(fingerprintOf(emptyEntries) === fingerprintOf([]), "empty mailbox fingerprint must equal fingerprintOf([])");
    const proj1 = playerProjection(parsed.players.fugubot1);
    assert(Array.isArray(proj1.mailboxEntries) && proj1.mailboxEntries.length === 2,
      "player projection must include mailboxEntries");
    return "mailboxEntry parse + sorted projection fingerprint + empty-list comparison";
  });

  check("core-runtime-flags-real-output", () => {
    // Exact Java output shapes: TvCommand.java:403-410 (admin status) and
    // TvVerifyCommandHandler.java:900-907 (runtime-state). The eight reward
    // keys are prefixed one per line; currency-id is prefixed on the combined
    // line while currency-scale is BARE after it.
    const statusLines = [
      "tv admin status bootInstanceId=boot-1 launchNonce=nonce-1 releaseChannel=verify dbMode=rw_normal startupRecoveryPhase=READY_NORMAL shutdownPhase=NONE shutdownWinner=NONE unresolvedCoreCallsRemaining=0 trackedActiveOpsRemaining=0",
      "tv admin status features={purchase.enabled=false}",
      ...CORE_RUNTIME_FLAG_KEYS.map((k) => `tv admin status coreRuntimeConfigFlags.${k}=false`),
      "tv admin status coreRuntimeConfigFlags.currency-id=fugu_coin currency-scale=2",
    ];
    const status = parseAdminStatus(statusLines);
    assert(status.hasFullOutput, "admin status sample must be full output");
    assertCoreFlagsFalse(status.coreRuntimeFlags, "self-check admin status");
    assert(status.coreRuntimeFlags["currency-scale"] === "2",
      `bare currency-scale must parse, got ${status.coreRuntimeFlags["currency-scale"]}`);
    const runtimeLines = [
      ...CORE_RUNTIME_FLAG_KEYS.map((k) => `tv verify admin-diag runtime-state coreRuntimeConfigFlags.${k}=false`),
      "tv verify admin-diag runtime-state coreRuntimeConfigFlags.currency-id=fugu_coin currency-scale=2",
      "tv verify admin-diag runtime-state gatePhase=main",
      "tv verify admin-diag runtime-state control: stateActive=true deploymentIdMatch=true controlEpochMatch=true",
    ];
    const runtime = parseRuntimeState(runtimeLines);
    assertCoreFlagsFalse(runtime.flags, "self-check runtime-state");
    assert(runtime.flags["currency-scale"] === "2" && runtime.flags["currency-id"] === "fugu_coin",
      "runtime-state bare currency-scale + prefixed currency-id must parse");
    // Wrong/unavailable scale must fail the fugu_coin/scale==2 assertion.
    for (const bad of ["5", "UNAVAILABLE"]) {
      const badFlags = parseFlags([`tv admin status coreRuntimeConfigFlags.currency-id=fugu_coin currency-scale=${bad}`], "coreRuntimeConfigFlags");
      assert(badFlags["currency-scale"] === bad, `scale sample ${bad} must parse literally`);
      let threw = false;
      try { assertCoreFlagsFalse({ ...Object.fromEntries(CORE_RUNTIME_FLAG_KEYS.map((k) => [k, "false"])), ...badFlags }, "self-check bad scale"); } catch { threw = true; }
      assert(threw, `currency-scale=${bad} must fail fugu_coin/scale==2`);
    }
    // Prefixed currency-scale (never emitted by Java) still parses via the
    // prefixed branch, so both shapes converge on the same key.
    assert(parseFlags(["x coreRuntimeConfigFlags.currency-scale=2"], "coreRuntimeConfigFlags")["currency-scale"] === "2",
      "prefixed currency-scale must also parse");
    return "admin-status + runtime-state real lines: bare currency-scale captured, fugu_coin/scale==2 enforced";
  });

  check("return-token-tracking", () => {
    const expectThrow = (fn, label) => {
      let ok = false;
      try { fn(); } catch { ok = true; }
      assert(ok, `${label} must throw`);
    };
    const tracker = createTokenTracker();
    // Purchase issue -> placement consumes it.
    noteTokenIssued(tracker, "small", "purchase-small");
    assert(latestTokenOf(tracker, "small") === "purchase-small", "latest must be purchase token");
    assertHeldTokensMatch(tracker, "small", ["purchase-small"], "self-check purchase");
    noteTokenPlaced(tracker, "small", "purchase-small");
    assertHeldTokensMatch(tracker, "small", [], "self-check placed");
    assert(latestTokenOf(tracker, "small") === "purchase-small", "latest stays until a return claim supersedes it");
    // Pickup claim mints a FRESH token: set-difference extraction.
    const returnToken = extractNewlyClaimedToken("small", [], ["return-small-1"]);
    assert(returnToken === "return-small-1" && returnToken !== "purchase-small",
      "return token must be the newly issued token, distinct from the placed purchase token");
    noteTokenIssued(tracker, "small", returnToken);
    assert(latestTokenOf(tracker, "small") === "return-small-1", "latest must advance to the return token");
    assertHeldTokensMatch(tracker, "small", ["return-small-1"], "self-check return held");
    // Fourth purchase while the return token is still held: held set = both.
    noteTokenIssued(tracker, "small", "fourth-small");
    assert(JSON.stringify(heldTokensOf(tracker, "small")) === JSON.stringify(["return-small-1", "fourth-small"]),
      `held small set must be latest return + fourth purchase, got ${heldTokensOf(tracker, "small").join(",")}`);
    noteTokenPlaced(tracker, "small", "return-small-1");
    assert(JSON.stringify(heldTokensOf(tracker, "small")) === JSON.stringify(["fourth-small"]),
      "remaining held small token must be the fourth purchase token");
    // Extraction and reconciliation fail closed on ambiguous/desynced data.
    expectThrow(() => extractNewlyClaimedToken("small", [], ["a", "b"]), "two fresh tokens");
    expectThrow(() => extractNewlyClaimedToken("small", ["a"], ["a"]), "no fresh token");
    expectThrow(() => extractNewlyClaimedToken("small", ["a"], ["a", "b", "c"]), "count jump >1");
    expectThrow(() => extractNewlyClaimedToken("small", [], [null]), "unobservable delivered token");
    expectThrow(() => noteTokenPlaced(tracker, "small", "never-issued"), "placing an untracked token");
    expectThrow(() => assertHeldTokensMatch(tracker, "small", ["purchase-small"], "self-check stale purchase token"),
      "stale purchase token must not match held set");
    expectThrow(() => noteTokenIssued(tracker, "wide", ""), "empty issued token");
    return "purchase->place->fresh-return->fourth-held-set extraction + fail-closed guards";
  });

  check("fixed-window-seed-and-emergency-receipts", () => {
    const expectThrow = (fn, label) => {
      let ok = false;
      try { fn(); } catch { ok = true; }
      assert(ok, `${label} must throw`);
    };
    const prev = {
      fromIso: "2026-01-01T00:00:00.000Z", toIso: "2026-01-02T00:00:00.000Z",
      fromMs: Date.parse("2026-01-01T00:00:00.000Z"), toMs: Date.parse("2026-01-02T00:00:00.000Z"),
    };
    const ctx = { budget: { startedAtEpochMs: 9_999_999_999_999 }, measurements: {} };
    const seeded = seedFixedWindow(ctx, prev, "previous-main-scenario-result:x.json");
    assert(seeded.fromMs === prev.fromMs && seeded.toMs === prev.toMs, "seeded window must equal the previous window");
    assert(fixedWindowIso(ctx).fromMs === prev.fromMs && fixedWindowIso(ctx).toMs === prev.toMs,
      "seeded window must not be re-minted from this process start");
    assert(fixedWindowsEqual(prev, ctx.measurements.fixedWindow), "windows must compare equal after seeding");
    const other = { ...prev, fromMs: prev.fromMs + 1000, fromIso: new Date(prev.fromMs + 1000).toISOString() };
    assert(!fixedWindowsEqual(prev, other), "shifted window must not compare equal");
    expectThrow(() => seedFixedWindow({ measurements: {} }, null, "test"), "missing previous window");
    expectThrow(() => seedFixedWindow({ measurements: {} }, { ...prev, toMs: prev.fromMs }, "test"), "empty/inverted window");
    expectThrow(() => seedFixedWindow({ measurements: {} }, { ...prev, fromMs: prev.fromMs + 5 }, "test"), "iso/ms mismatch window");
    // Both emergency-stop prefixes are detected (EvidenceReceipts shapes).
    const hits = emergencyStopReceiptNames([
      "shutdown-prepare-main-boot1.json",
      "shutdown-unexpected-main-boot1.json",
      "shutdown-disable-note-main-boot1.json",
      "process-exit-receipt-boot1.json",
    ]);
    assert(JSON.stringify(hits) === JSON.stringify([
      "shutdown-disable-note-main-boot1.json", "shutdown-unexpected-main-boot1.json",
    ]), `both emergency prefixes must be found, got ${hits.join(",")}`);
    assert(emergencyStopReceiptNames(["shutdown-prepare-main-boot1.json"]).length === 0,
      "clean prepare receipt alone must not count as emergency evidence");
    return "fixed window inherited verbatim from previous result + both emergency prefixes detected";
  });

  check("plugin-dir-manifest-and-mailbox-detail", () => {
    const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), "b234b-selfcheck-"));
    try {
      const stageDir = path.join(tmpRoot, "stage");
      const tvDir = path.join(stageDir, "plugins", "FuguTv", "sub");
      fs.mkdirSync(tvDir, { recursive: true });
      fs.writeFileSync(path.join(stageDir, "plugins", "FuguTv", "tv.db"), "db-bytes");
      fs.writeFileSync(path.join(tvDir, "config.yml"), "cfg");
      const manifest = collectPluginDirManifest(stageDir);
      assert(manifest.fileCount === 2, `recursive listing must find 2 files, got ${manifest.fileCount}`);
      assert(manifest.files.every((f) => /^[0-9a-f]{64}$/.test(f.sha256)), "every listed file must carry a SHA-256");
      assert(manifest.canonical.includes("ps-manifest-is-canonical"), "PS manifest must be recorded as canonical");
      assert(manifest.tmpFiles.length === 0, "no .tmp files in the clean fixture");
      fs.writeFileSync(path.join(stageDir, "plugins", "FuguTv", "leftover.tmp"), "partial");
      const withTmp = collectPluginDirManifest(stageDir);
      assert(withTmp.tmpFiles.includes("leftover.tmp"), ".tmp leftover must be detected");
      const comparison = comparePluginDirManifests(manifest, withTmp);
      assert(JSON.stringify(comparison.added) === JSON.stringify(["leftover.tmp"]) && !comparison.unchanged,
        `added file must be detected: ${JSON.stringify(comparison)}`);
      fs.writeFileSync(path.join(stageDir, "plugins", "FuguTv", "tv.db"), "db-bytes-v2");
      const changedCmp = comparePluginDirManifests(withTmp, collectPluginDirManifest(stageDir));
      assert(changedCmp.changed.includes("tv.db"), `changed file must be detected: ${JSON.stringify(changedCmp)}`);
    } finally {
      fs.rmSync(tmpRoot, { recursive: true, force: true });
    }
    // Mailbox detail for restart column B comes from the snapshot projection.
    const player = {
      mailbox: { apiOk: true, observedStatusScope: "AVAILABLE_ONLY", count: 1 },
      mailboxEntries: [{ entitlementId: "ent-1", status: "AVAILABLE", type: "TV_ITEM", payloadSha256: "abc" }],
    };
    const detail = mailboxDetailFromSnapshot(player);
    assert(detail.count === 1 && detail.entryCount === 1 && detail.entitlementIds[0] === "ent-1",
      `snapshot-derived mailbox detail mismatch: ${JSON.stringify(detail)}`);
    assert(detail.fingerprint === fingerprintOf(mailboxEntriesProjection(player)),
      "mailbox detail fingerprint must be the mailboxEntries projection fingerprint");
    return "recursive plugins/FuguTv listing+SHA/.tmp+added/changed detection; snapshot-derived mailbox detail";
  });

  check("budget-arithmetic", () => {
    assert(BUDGET_MS_BY_MODE["general-off"] === 60_000, "general-off budget 60s");
    assert(BUDGET_MS_BY_MODE["general-on"] === 60_000, "general-on budget 60s");
    assert(BUDGET_MS_BY_MODE.main === 420_000, "main budget 420s");
    assert(BUDGET_MS_BY_MODE["restart-check"] === 90_000, "restart-check budget 90s");
    const launchTotal = (row) => row.prepareS + row.paperS + row.osS + row.scenarioS + row.stopS + row.restoreS;
    const totals = LAUNCH_BUDGET_TABLE.map(launchTotal);
    assert(totals[0] === 295 && totals[1] === 295 && totals[2] === 660 && totals[3] === 315 && totals[4] === 660,
      `launch totals ${totals.join(",")}`);
    const capTotal = totals.reduce((a, b) => a + b, 0) + PREP_CLEANUP_BUDGET_S;
    assert(capTotal === 2285 && capTotal <= 2400, `cap total ${capTotal}s <= 2400s`);
    assert(totals[2] + totals[3] === 975 && 975 <= 1020, "verify-run1 17-minute non-extension deadline");
    assert(totals[4] === 660 && 660 <= 720, "verify-run2 12-minute deadline");
    const budget = new ScenarioBudget(50);
    budget.check("within");
    return `scenario budgets strict; launch cap sum=${capTotal}s<=2400s`;
  });

  check("fund-other-key-stage", () => {
    assert(otherFundStage("verify-run1") === "verify-run2", "run1 other-key stage must be schema-valid verify-run2");
    assert(otherFundStage("verify-run2") === "verify-run1", "run2 other-key stage must be schema-valid verify-run1");
    return "other-key stage stays within CHECK(stage IN verify-run1/verify-run2) so the singleton UNIQUE is what rejects";
  });

  check("expectation-table-arithmetic", () => {
    const t = computeExpectationTable();
    assert(t.purchases === 4 && t.returns === 32 && t.issued === 36, "4+32=36");
    assert(t.consumed === 35 && t.unspent === 1 && t.consumed + t.unspent === 36, "35+1=36");
    assert(t.installed === 3 && t.mailboxAvailable === 0, "installed=3 mailbox=0");
    assert(t.firstThreeMajor === 50_000 && t.totalSpendMajor === 55_000, "spend 50,000+5,000=55,000");
    assert(t.fundMinorAtScale2 === 5_500_000 && t.totalSpendMajor * 100 === t.fundMinorAtScale2,
      "fund 55,000.00 C == 5,500,000 minor == total spend");
    assert(TV_SKUS.small.priceMajor === 5_000 && TV_SKUS.wide.priceMajor === 15_000
      && TV_SKUS.theater.priceMajor === 30_000, "SKU prices 5,000/15,000/30,000");
    return "4+32=36 / 35+1=36 / installed=3 / mailbox=0 / fund==spend=55,000C";
  });

  const pass = checks.every((c) => c.ok);
  return {
    schema: "b234b-fugu-tv/self-check/v1",
    pass,
    checks,
    expectationTable: computeExpectationTable(),
    budgetsMs: BUDGET_MS_BY_MODE,
  };
}

// ---------------------------------------------------------------------------
// Environment contract (stage script -> this harness)
// ---------------------------------------------------------------------------

function resolveMode(stageRaw, labelRaw) {
  // Pair judgment only: B234B_STAGE and B234B_BOOT_LABEL_OR_PHASE must agree.
  // A bare label=="main" (or any single-sided value) never resolves a mode.
  const stage = String(stageRaw ?? "").trim().toLowerCase().split("/")[0];
  const label = String(labelRaw ?? "").trim().toLowerCase().split("/")[0];
  if (stage === "general-off" && label === "general-off") {
    return { mode: "general", budgetKey: "general-off", label: "general-off" };
  }
  if (stage === "general-on" && label === "general-on") {
    return { mode: "general", budgetKey: "general-on", label: "general-on" };
  }
  if (/^verify-run[12]$/.test(stage) && label === "main") {
    return { mode: "verify-main", budgetKey: "main", label: "main" };
  }
  if (stage === "verify-run1" && label === "restart-check") {
    return { mode: "restart-check", budgetKey: "restart-check", label: "restart-check" };
  }
  return { mode: "unknown", budgetKey: "main", label: label || stage || "unknown" };
}

function readConfig() {
  const env = process.env;
  const stage = env.B234B_STAGE ?? "";
  const bootLabel = env.B234B_BOOT_LABEL_OR_PHASE ?? "";
  const resolved = resolveMode(stage, bootLabel);
  const budgetExpected = BUDGET_MS_BY_MODE[resolved.budgetKey] ?? 420_000;
  const budgetEnvRaw = env.B234B_SCENARIO_BUDGET_MS;
  const budgetFromEnv = budgetEnvRaw === undefined || budgetEnvRaw === "" ? null : Number(budgetEnvRaw);
  const paperPid = env.B234B_PAPER_PID ? Number(env.B234B_PAPER_PID) : null;
  const gamePort = env.B234B_GAME_PORT ? Number(env.B234B_GAME_PORT) : 1126;
  const rconPort = env.B234B_RCON_PORT ? Number(env.B234B_RCON_PORT) : 25578;
  const rconHost = env.B234B_RCON_HOST ?? "127.0.0.1";
  // Strict section 2.2 contract: no default derivation for the harness script
  // or the evidence directory; PS must supply both (validateConfig fails closed).
  const harnessScript = env.B234B_HARNESS_SCRIPT ?? "";
  const stageRealPath = env.B234B_STAGE_REAL_PATH ?? "";
  const evidenceDir = env.B234B_EVIDENCE_DIR ?? "";
  // Only B234B_RCON_PASSWORD is consulted; no other environment fallback.
  const rconPassword = env.B234B_RCON_PASSWORD ?? "";
  return {
    stage,
    bootLabel,
    mode: resolved.mode,
    budgetKey: resolved.budgetKey,
    budgetLabel: resolved.label,
    budgetExpectedMs: budgetExpected,
    budgetEnvMs: budgetFromEnv,
    budgetStrictOk: budgetFromEnv === budgetExpected,
    outerRunId: env.B234B_OUTER_RUN_ID ?? "",
    launchNonce: env.B234B_LAUNCH_NONCE ?? "",
    expectedBootInstanceId: env.B234B_EXPECTED_BOOT_INSTANCE_ID ?? "",
    deploymentId: env.B234B_DEPLOYMENT_ID ?? "",
    paperPid,
    rconHost,
    rconPort,
    gamePort,
    stageRealPath,
    evidenceDir,
    isolationMode: env.B234B_ISOLATION_MODE ?? "",
    bot1: env.B234B_BOT1 ?? "fugubot1",
    bot2: env.B234B_BOT2 ?? "fugubot2",
    harnessScript,
    rconPassword,
    t0Sha256: env.B234B_T0_SHA256 ?? "",
    t1Sha256: env.B234B_T1_SHA256 ?? "",
  };
}

function validateConfig(config) {
  const errors = [];
  if (config.mode === "unknown") errors.push(`unknown B234B_STAGE/BOOT_LABEL pair: stage=${config.stage} label=${config.bootLabel}`);
  if (config.budgetEnvMs === null || config.budgetEnvMs === undefined) {
    errors.push("B234B_SCENARIO_BUDGET_MS missing (PS must supply; StrictMode)");
  } else if (!config.budgetStrictOk) {
    errors.push(`B234B_SCENARIO_BUDGET_MS=${config.budgetEnvMs} != expected ${config.budgetExpectedMs} for ${config.budgetKey} (StrictMode)`);
  }
  if (!Number.isInteger(config.paperPid) || config.paperPid <= 0) errors.push(`B234B_PAPER_PID invalid: ${config.paperPid}`);
  if (config.rconHost !== "127.0.0.1") errors.push(`B234B_RCON_HOST must be 127.0.0.1, got ${config.rconHost}`);
  if (config.rconPort !== 25578) errors.push(`B234B_RCON_PORT must be 25578, got ${config.rconPort}`);
  if (config.gamePort !== 1126) errors.push(`B234B_GAME_PORT must be 1126, got ${config.gamePort}`);
  if (!config.outerRunId) errors.push("B234B_OUTER_RUN_ID missing");
  if (!config.expectedBootInstanceId) errors.push("B234B_EXPECTED_BOOT_INSTANCE_ID missing");
  if (!config.launchNonce) errors.push("B234B_LAUNCH_NONCE missing");
  if (!config.deploymentId) errors.push("B234B_DEPLOYMENT_ID missing");
  if (!config.rconPassword) errors.push("B234B_RCON_PASSWORD missing (PS must supply; no fallback)");
  if (config.isolationMode !== "A" && config.isolationMode !== "B") {
    errors.push(`B234B_ISOLATION_MODE must be A|B, got ${JSON.stringify(config.isolationMode ?? "")}`);
  }
  if (!config.stageRealPath) errors.push("B234B_STAGE_REAL_PATH missing");
  if (!config.evidenceDir) errors.push("B234B_EVIDENCE_DIR missing (PS must supply; no default derivation)");
  if (!config.harnessScript) {
    errors.push("B234B_HARNESS_SCRIPT missing (PS must supply; no default derivation)");
  } else if (!fs.existsSync(config.harnessScript)) {
    errors.push(`harness script not found: ${config.harnessScript} (set B234B_HARNESS_SCRIPT)`);
  }
  // restart-check parent hashes are mandatory 64-hex env values; in other
  // modes they are optional but must be 64 hex when supplied.
  const hashOk = (v) => typeof v === "string" && /^[0-9a-fA-F]{64}$/.test(v);
  if (config.mode === "restart-check") {
    if (!hashOk(config.t0Sha256)) errors.push(`B234B_T0_SHA256 missing or not 64 hex: ${config.t0Sha256 ?? "missing"}`);
    if (!hashOk(config.t1Sha256)) errors.push(`B234B_T1_SHA256 missing or not 64 hex: ${config.t1Sha256 ?? "missing"}`);
    if (hashOk(config.t0Sha256) && hashOk(config.t1Sha256)
      && String(config.t0Sha256).toLowerCase() !== String(config.t1Sha256).toLowerCase()) {
      errors.push("restart-check B234B_T0_SHA256 != B234B_T1_SHA256");
    }
  } else {
    if (config.t0Sha256 && !hashOk(config.t0Sha256)) errors.push(`B234B_T0_SHA256 not 64 hex: ${config.t0Sha256}`);
    if (config.t1Sha256 && !hashOk(config.t1Sha256)) errors.push(`B234B_T1_SHA256 not 64 hex: ${config.t1Sha256}`);
  }
  if (config.bot1 !== "fugubot1" || config.bot2 !== "fugubot2") {
    errors.push(`B234B_BOT1/BOT2 must be fugubot1/fugubot2, got ${config.bot1}/${config.bot2}`);
  }
  return errors;
}

// ---------------------------------------------------------------------------
// Scenario context, socket-session registry, step recording
// ---------------------------------------------------------------------------

function createContext(config) {
  return {
    config,
    budget: new ScenarioBudget(config.budgetExpectedMs),
    failures: [],
    steps: [],
    socketSessions: [],
    ownershipGates: [],
    wireDecodes: [],
    bots: new Map(),
    rcon: null,
    logTail: null,
    cleaningUp: false,
    unexpectedDisconnect: null,
    nextSocketSessionId: 1,
    counters: { purchases: 0, returns: 0, placed: 0, fullRefusals: 0, claims: 0 },
    tokenTracker: createTokenTracker(),
    measurements: {},
  };
}

// Minted immediately after net.connect returns (connectStartedAtEpochMs is
// captured immediately before the call). The stored object is exactly the
// reported schema; per-session diagnostics live on the owning handle instead.
function createSocketSession(ctx, { role, port, connectStartedAtEpochMs }) {
  const session = {
    socketSessionId: ctx.nextSocketSessionId,
    role,
    host: "127.0.0.1",
    port,
    localAddress: null,
    localPort: null,
    remoteAddress: null,
    remotePort: null,
    connectStartedAtEpochMs,
    monitorAttachedAtEpochMs: null,
    connectedAtEpochMs: null,
    closedAtEpochMs: null,
    plannedClose: false,
    // Per-role minting: only a reconnect of the same role is a re-gated
    // session; the first session of each role (even if it is not the first
    // session overall) starts un-regated.
    regated: ctx.socketSessions.some((s) => s.role === role),
    unexpectedClose: false,
  };
  ctx.nextSocketSessionId += 1;
  ctx.socketSessions.push(session);
  return session;
}

function noteFailure(ctx, message) {
  ctx.failures.push(message);
}

function noteUnexpectedDisconnect(ctx, session, username, kind, detail) {
  session.unexpectedClose = true;
  const record = {
    socketSessionId: session.socketSessionId,
    role: session.role,
    username: username ?? null,
    kind,
    atEpochMs: Date.now(),
    detail: detail ? String(detail?.message ?? detail).slice(0, 300) : null,
  };
  if (!ctx.unexpectedDisconnect) ctx.unexpectedDisconnect = record;
  noteFailure(ctx,
    `UNEXPECTED_DISCONNECT session=${session.socketSessionId} role=${session.role} user=${username ?? null} kind=${kind} (reconnect forbidden)`);
}

function assertAlive(ctx) {
  ctx.budget.check("assertAlive");
  if (ctx.unexpectedDisconnect) {
    throw new Error(`unexpected disconnect already recorded: ${JSON.stringify(ctx.unexpectedDisconnect)}`);
  }
}

async function runStep(ctx, name, fn) {
  const record = { name, ok: false, startedAtEpochMs: Date.now() };
  try {
    ctx.budget.check(name);
    const detail = await fn();
    record.ok = true;
    if (detail !== undefined) record.detail = detail;
    return detail;
  } catch (err) {
    record.ok = false;
    record.error = String(err?.message ?? err);
    noteFailure(ctx, `${name}: ${record.error}`);
    throw err;
  } finally {
    record.finishedAtEpochMs = Date.now();
    ctx.steps.push(record);
  }
}

// ---------------------------------------------------------------------------
// Ownership gate: one PowerShell child invocation immediately before each
// socket open. Any failure aborts the scenario (exit 3 after evidence).
// ---------------------------------------------------------------------------

async function assertSocketOwnership(ctx, port) {
  ctx.budget.check(`ownership:${port}`);
  const { harnessScript } = ctx.config;
  let stdout = "";
  try {
    const result = await execFileAsync("powershell.exe",
      [
        "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", harnessScript,
        "-VerifySocketOwnership", "-Json",
        "-Port", String(port),
        "-PaperPid", String(ctx.config.paperPid),
        "-ExpectedBootInstanceId", String(ctx.config.expectedBootInstanceId),
        "-LaunchNonce", String(ctx.config.launchNonce),
        "-DeploymentId", String(ctx.config.deploymentId),
      ],
      { timeout: 15_000, windowsHide: true, maxBuffer: 4 * 1024 * 1024 });
    stdout = String(result.stdout ?? "");
  } catch (err) {
    // PS exits non-zero on a failed verdict but still emits the JSON record:
    // parse and validate it so the evidence carries the gate reasons.
    const errOut = String(err?.stdout ?? "");
    const s = errOut.indexOf("{");
    const e = errOut.lastIndexOf("}");
    let gateRecord = null;
    let gateReasons = [String(err?.message ?? err)];
    if (s >= 0 && e > s) {
      try {
        gateRecord = JSON.parse(errOut.slice(s, e + 1));
        gateReasons = validateOwnershipRecord(gateRecord, ctx.config.paperPid, port, ctx.config.stageRealPath).reasons;
      } catch { /* keep invocation error only */ }
    }
    ctx.ownershipGates.push({
      port, atEpochMs: Date.now(), ok: false, error: String(err?.message ?? err),
      reasons: gateReasons, raw: gateRecord,
    });
    throw new Error(`SOCKET_OWNERSHIP_GATE_FAILED port=${port}: ${gateReasons.join("; ")}`);
  }
  const start = stdout.indexOf("{");
  const end = stdout.lastIndexOf("}");
  if (start < 0 || end <= start) {
    ctx.ownershipGates.push({ port, atEpochMs: Date.now(), ok: false, error: "no JSON object in gate output", stdoutHead: stdout.slice(0, 300) });
    throw new Error(`SOCKET_OWNERSHIP_GATE_FAILED port=${port} gate output is not JSON`);
  }
  let record;
  try {
    record = JSON.parse(stdout.slice(start, end + 1));
  } catch (err) {
    ctx.ownershipGates.push({ port, atEpochMs: Date.now(), ok: false, error: `JSON parse: ${err.message}` });
    throw new Error(`SOCKET_OWNERSHIP_GATE_FAILED port=${port} JSON parse failed: ${err.message}`);
  }
  const verdict = validateOwnershipRecord(record, ctx.config.paperPid, port, ctx.config.stageRealPath);
  ctx.ownershipGates.push({
    port,
    role: port === 25578 ? "rcon" : "bot",
    atEpochMs: Date.now(),
    ok: verdict.ok,
    reasons: verdict.reasons,
    ...verdict.normalized,
    raw: record,
  });
  if (!verdict.ok) {
    throw new Error(`SOCKET_OWNERSHIP_GATE_FAILED port=${port}: ${verdict.reasons.join("; ")}`);
  }
  return verdict.normalized;
}

// ---------------------------------------------------------------------------
// Self-contained Source-RCON client (default port 25578, loopback only).
// Multi-packet responses are terminated by an empty sentinel request whose
// correlated response marks the end; request ids are strictly matched.
// ---------------------------------------------------------------------------

export function rconExchangeTimeoutMessage(type, body, auth, timeoutMs) {
  const shownBody = auth ? "<redacted>" : String(body ?? "").slice(0, 80);
  return `RCON timeout after ${timeoutMs}ms type=${type} body=${shownBody}`;
}

class SelfContainedRcon {
  constructor(ctx) {
    this.ctx = ctx;
    this.socket = null;
    this.session = null;
    this.splitter = new RconFrameSplitter();
    this.nextId = 1000;
    this.pending = null;
    this.chain = Promise.resolve();
  }

  allocateId() {
    const id = this.nextId;
    this.nextId += 1;
    return id;
  }

  onPacket(packet) {
    const pending = this.pending;
    if (!pending) return;
    if (pending.auth) {
      if (packet.id === -1) {
        this.settlePending(new Error("RCON auth failed (id=-1)"));
        return;
      }
      if (packet.id === pending.id && packet.type === 2) {
        this.settlePending(null, "");
      }
      return;
    }
    if (packet.id === pending.id && packet.type === 0) {
      pending.parts.push(packet.body);
      // Send the sentinel only after the first command-response packet.
      // Paper's RconClient performs a single read() (<=1460 bytes) per packet
      // and closes the connection when one read returns a partial or
      // coalesced packet, so the sentinel must never be pipelined directly
      // behind the command. The server emits the full response (all chunks)
      // before its next read, and the sentinel response (type 0 reaches its
      // default branch) still arrives after every command chunk.
      if (!pending.sentinelSent) {
        pending.sentinelSent = true;
        this.socket.write(encodeRconFrame(pending.sentinelId, 0, ""));
      }
    }
    if (packet.id === pending.sentinelId) this.settlePending(null, pending.parts.join(""));
  }

  settlePending(err, value) {
    const pending = this.pending;
    if (!pending) return;
    this.pending = null;
    clearTimeout(pending.timer);
    if (err) pending.reject(err);
    else pending.resolve(value);
  }

  exchange(type, body, { auth = false, timeoutMs = 30_000 } = {}) {
    if (!this.socket) return Promise.reject(new Error("RCON socket not connected"));
    const id = this.allocateId();
    const sentinelId = auth ? null : this.allocateId();
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.settlePending(new Error(rconExchangeTimeoutMessage(type, body, auth, timeoutMs)));
      }, timeoutMs);
      this.pending = { id, sentinelId, auth, parts: [], sentinelSent: false, resolve, reject, timer };
      // One frame per write, and no sentinel yet: see onPacket. Pipelining
      // the sentinel behind the command can coalesce into a single server
      // read() and get the connection closed by Paper's RconClient.
      this.socket.write(encodeRconFrame(id, type, body));
    });
  }

  async connect() {
    const ctx = this.ctx;
    const gate = await assertSocketOwnership(ctx, 25578);
    const connectStartedAtEpochMs = Date.now();
    assertOwnershipFreshAtConnect(gate, connectStartedAtEpochMs, "rcon");
    const socket = net.connect({ host: "127.0.0.1", port: 25578, family: 4 });
    const session = createSocketSession(ctx, { role: "rcon", port: 25578, connectStartedAtEpochMs });
    this.session = session;
    this.socket = socket;
    let endpointVerified = false;
    const verifyEndpoint = () => {
      session.remoteAddress = socket.remoteAddress ?? null;
      session.remotePort = socket.remotePort ?? null;
      session.localAddress = socket.localAddress ?? null;
      session.localPort = socket.localPort ?? null;
      endpointVerified = socket.remoteAddress === "127.0.0.1" && socket.remotePort === 25578
        && typeof socket.localAddress === "string" && socket.localAddress.length > 0
        && Number.isInteger(socket.localPort) && socket.localPort > 0;
      if (!endpointVerified) {
        noteFailure(ctx,
          `RCON connect endpoint mismatch: local=${session.localAddress}:${session.localPort} remote=${session.remoteAddress}:${session.remotePort}`);
      }
      return endpointVerified;
    };
    socket.on("data", (chunk) => {
      try {
        for (const packet of this.splitter.feed(chunk)) this.onPacket(packet);
      } catch (err) {
        this.settlePending(err instanceof Error ? err : new Error(String(err)));
      }
    });
    socket.on("connect", () => {
      if (session.connectedAtEpochMs === null) session.connectedAtEpochMs = Date.now();
      verifyEndpoint();
    });
    const onGone = (kind, err) => {
      if (session.closedAtEpochMs === null) {
        session.closedAtEpochMs = Date.now();
        this.lastCloseKind = kind;
        if (err) this.lastSocketError = String(err?.message ?? err).slice(0, 300);
      }
      if (!session.plannedClose && !ctx.cleaningUp) noteUnexpectedDisconnect(ctx, session, null, kind, err);
      this.settlePending(new Error(`RCON socket ${kind} during pending exchange`));
    };
    socket.on("close", () => onGone("close"));
    socket.on("error", (err) => onGone("error", err));
    socket.on("end", () => onGone("end"));
    session.monitorAttachedAtEpochMs = Date.now();
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("RCON connect timeout")), 15_000);
      socket.once("connect", () => { clearTimeout(timer); resolve(); });
      socket.once("error", (err) => { clearTimeout(timer); reject(err); });
    });
    if (session.connectedAtEpochMs === null) session.connectedAtEpochMs = Date.now();
    verifyEndpoint();
    if (!endpointVerified) {
      throw new Error(`RCON endpoint verification failed: local=${session.localAddress}:${session.localPort} remote=${session.remoteAddress}:${session.remotePort}`);
    }
    await this.exchange(3, ctx.config.rconPassword, { auth: true, timeoutMs: 15_000 });
  }

  command(body, timeoutMs = 30_000) {
    const run = this.chain.then(() => this.exchange(2, body, { auth: false, timeoutMs }));
    this.chain = run.then(() => {}, () => {});
    return run;
  }

  close() {
    if (this.session) this.session.plannedClose = true;
    if (this.socket) {
      try { this.socket.destroy(); } catch { /* already gone */ }
      this.socket = null;
    }
  }
}

// ---------------------------------------------------------------------------
// Bot supervision: mineflayer opened through a custom minecraft-protocol
// connect hook so the raw TCP socket is supervised from the open instant.
// ---------------------------------------------------------------------------

let mineflayerModule = null;

async function loadMineflayer() {
  // Module import and --self-check must have zero dependency/network side
  // effects; mineflayer loads only on a real run, and always BEFORE the
  // ownership gate so the fresh gate result is never aged by a dynamic import.
  if (!mineflayerModule) mineflayerModule = (await import("mineflayer")).default;
  return mineflayerModule;
}

async function joinBot(ctx, username) {
  const mineflayer = await loadMineflayer();
  const gate = await assertSocketOwnership(ctx, 1126);
  return await new Promise((resolve, reject) => {
    let settled = false;
    let session = null;
    const role = username === ctx.config.bot2 ? "bot2" : "bot1";
    const timer = setTimeout(() => {
      if (settled) return;
      settled = true;
      reject(new Error(`bot spawn timeout ${username}`));
    }, 60_000);
    const finish = (err, handle) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      if (err) reject(err);
      else resolve(handle);
    };
    const handle = {
      username,
      bot: null,
      socket: null,
      session: null,
      frames: [],
      results: [],
      latestFTV1: null,
      connectionId: null,
      subGen: 0,
      lastConfirmedSubGen: 0,
      wireError: null,
      plannedReconnect: false,
      lastSocketError: null,
    };
    const onSocketGone = (kind, err) => {
      if (session && session.closedAtEpochMs === null) {
        session.closedAtEpochMs = Date.now();
        handle.lastCloseKind = kind;
        if (err) handle.lastSocketError = String(err?.message ?? err).slice(0, 300);
      }
      if (!settled) {
        finish(err instanceof Error ? err : new Error(`bot socket ${kind} before spawn (${username})`));
        return;
      }
      if (session && !session.plannedClose && !handle.plannedReconnect && !ctx.cleaningUp) {
        noteUnexpectedDisconnect(ctx, session, username, kind, err);
      }
    };
    const bot = mineflayer.createBot({
      host: "127.0.0.1",
      port: 1126,
      username,
      version: "26.1",
      auth: "offline",
      disableChatSigning: true,
      checkTimeoutInterval: 60_000,
      hideErrors: false,
      connect: (client) => {
        const connectStartedAtEpochMs = Date.now();
        try {
          assertOwnershipFreshAtConnect(gate, connectStartedAtEpochMs, username);
        } catch (err) {
          finish(err instanceof Error ? err : new Error(String(err)));
          return new net.Socket();
        }
        const sock = net.connect({ host: "127.0.0.1", port: 1126, family: 4 });
        session = createSocketSession(ctx, { role, port: 1126, connectStartedAtEpochMs });
        handle.session = session;
        handle.socket = sock;
        sock.on("connect", () => {
          if (session.connectedAtEpochMs === null) session.connectedAtEpochMs = Date.now();
          session.remoteAddress = sock.remoteAddress ?? null;
          session.remotePort = sock.remotePort ?? null;
          session.localAddress = sock.localAddress ?? null;
          session.localPort = sock.localPort ?? null;
          const endpointVerified = sock.remoteAddress === "127.0.0.1" && sock.remotePort === 1126
            && typeof sock.localAddress === "string" && sock.localAddress.length > 0
            && Number.isInteger(sock.localPort) && sock.localPort > 0;
          if (!endpointVerified) {
            noteFailure(ctx,
              `bot ${username} connect endpoint mismatch: local=${session.localAddress}:${session.localPort} remote=${session.remoteAddress}:${session.remotePort}`);
            finish(new Error(
              `bot ${username} endpoint verification failed: local=${session.localAddress}:${session.localPort} remote=${session.remoteAddress}:${session.remotePort}`));
            try { sock.destroy(); } catch { /* already gone */ }
            return;
          }
        });
        sock.on("close", () => onSocketGone("close"));
        sock.on("error", (err) => onSocketGone("error", err));
        sock.on("end", () => onSocketGone("end"));
        session.monitorAttachedAtEpochMs = Date.now();
        // minecraft-protocol ignores the connect hook's return value: the
        // hook must call client.setSocket(sock) itself, synchronously, while
        // the socket is still connecting. setSocket registers the listener
        // that re-emits the client 'connect' event triggering
        // handshake+login_start; calling it from our own 'connect' handler
        // is too late (that dispatch already happened) and login is never
        // sent, so the server closes the socket at its login timeout.
        client.setSocket(sock);
        return sock;
      },
    });
    handle.bot = bot;
    handle.client = bot._client;
    bot.on("resourcePack", () => {
      try { bot.acceptResourcePack(); } catch { /* optional pack */ }
    });
    bot.once("spawn", () => finish(null, handle));
    bot.on("kicked", (reason) => {
      const detail = stripColor(
        typeof reason === "string" ? reason : JSON.stringify(reason ?? "kicked")).slice(0, 300);
      if (!settled) {
        finish(new Error(`bot kicked before spawn (${username}): ${detail}`));
        return;
      }
      if (session && !session.plannedClose && !handle.plannedReconnect && !ctx.cleaningUp) {
        noteUnexpectedDisconnect(ctx, session, username, "kicked", new Error(detail));
      }
    });
    bot.on("error", (err) => { if (!settled) finish(err instanceof Error ? err : new Error(String(err))); });
    ctx.bots.set(username, handle);
  });
}

// Sole planned reconnect path (SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED test):
// old socket close completes -> ownership re-gate -> new createBot with a
// fresh socketSessionId. Any other disconnect is an immediate failure.
async function plannedReconnectBot(ctx, oldHandle) {
  oldHandle.plannedReconnect = true;
  oldHandle.session.plannedClose = true;
  try { oldHandle.bot.quit("planned-reconnect"); } catch { try { oldHandle.bot.end(); } catch { /* gone */ } }
  const deadline = Date.now() + 10_000;
  while (oldHandle.session.closedAtEpochMs === null && Date.now() < deadline) await sleep(100);
  assert(oldHandle.session.closedAtEpochMs !== null, `planned reconnect: old socket of ${oldHandle.username} did not close`);
  const previousSessionId = oldHandle.session.socketSessionId;
  const fresh = await joinBot(ctx, oldHandle.username); // includes the ownership re-gate
  assert(fresh.session.socketSessionId !== previousSessionId, "planned reconnect must mint a new socketSessionId");
  return fresh;
}

function updateHandleFromFrame(handle, decoded) {
  const payload = decoded.payload;
  // connectionId is bound to one TCP connection: any change on any magic is
  // a wire error and is re-verified at the end of the wire scenarios.
  if (typeof payload.connectionId === "string" && payload.connectionId.length > 0) {
    if (handle.connectionId && payload.connectionId !== handle.connectionId) {
      handle.wireError = `connectionId changed ${handle.connectionId} -> ${payload.connectionId} (${decoded.magic})`;
    } else {
      handle.connectionId = payload.connectionId;
    }
  }
  if (decoded.magic === "FTV1") {
    handle.latestFTV1 = payload;
    if (payload.subscribeRequestIdOrEmpty) {
      handle.subGen = payload.subscriptionGeneration;
      handle.lastConfirmedSubGen = payload.subscriptionGeneration;
    }
  }
  if (decoded.magic === "FTC1") handle.results.push(payload);
}

function assertConnectionIdStable(handle, label) {
  assert(!handle.wireError, `${label} wireError recorded: ${handle.wireError}`);
  assert(typeof handle.connectionId === "string" && handle.connectionId.length > 0,
    `${label} never established a connectionId`);
  for (const frame of handle.frames) {
    if (!frame.ok || !frame.payload || typeof frame.payload.connectionId !== "string") continue;
    assert(frame.payload.connectionId === handle.connectionId,
      `${label} connectionId instability: frame has ${frame.payload.connectionId}, handle has ${handle.connectionId}`);
  }
  return handle.connectionId;
}

function attachWire(ctx, handle) {
  const client = handle.bot._client;
  for (const channel of TV_S2C_CHANNELS) {
    try { client.registerChannel(channel, null, true); } catch { /* recorded on decode failure */ }
  }
  for (const channel of TV_S2C_CHANNELS) {
    const magic = TV_CHANNEL_MAGIC[channel];
    client.on(channel, (buf) => {
      const buffer = Buffer.isBuffer(buf) ? buf : Buffer.from(buf ?? []);
      const record = {
        channel,
        atEpochMs: Date.now(),
        rawLength: buffer.length,
        magic: null,
        ok: false,
        payload: null,
        error: null,
      };
      try {
        const decoded = decodeTvFrame(buffer, magic, TV_DIRECTION_S2C);
        record.magic = decoded.magic;
        record.payload = decoded.payload;
        record.ok = true;
        updateHandleFromFrame(handle, decoded);
        ctx.wireDecodes.push({
          username: handle.username,
          magic: decoded.magic,
          channel,
          atEpochMs: record.atEpochMs,
          rawLength: buffer.length,
          ok: true,
          requestId: decoded.payload.requestId ?? decoded.payload.subscribeRequestIdOrEmpty ?? null,
          subscriptionGeneration: decoded.payload.subscriptionGeneration
            ?? decoded.payload.activeSubscriptionGeneration ?? null,
          keys: Object.keys(decoded.payload),
        });
      } catch (err) {
        record.error = String(err?.message ?? err);
        handle.wireError = record.error;
        ctx.wireDecodes.push({ username: handle.username, magic, channel, atEpochMs: record.atEpochMs, rawLength: buffer.length, ok: false, error: record.error });
        noteFailure(ctx, `wire decode failed on ${channel} (${magic}): ${record.error}`);
      }
      handle.frames.push(record);
    });
  }
}

async function waitForFrame(ctx, handle, predicate, { timeoutMs = 15_000, label = "frame", sinceIndex = 0 } = {}) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    assertAlive(ctx);
    const found = handle.frames.slice(sinceIndex).find((f) => f.ok && predicate(f));
    if (found) return found;
    if (handle.wireError) throw new Error(`wire error while waiting for ${label}: ${handle.wireError}`);
    await sleep(50);
  }
  const recent = handle.frames.slice(-8).map((f) => `${f.magic ?? "?"}:${f.ok ? "ok" : f.error}`).join(", ");
  throw new Error(`timeout waiting for ${label} (bot=${handle.username}); recent=[${recent || "none"}]`);
}

function sendTvAction(handle, payload) {
  const data = encodeTvAction(payload);
  handle.bot._client.write("custom_payload", { channel: TV_ACTION_C2S_CHANNEL, data });
  return data;
}

function sendClockPing(handle, payload) {
  const data = encodeTvFrame("FTK1", TV_DIRECTION_C2S, payload, TV_MAX_BYTES.FTK1);
  handle.bot._client.write("custom_payload", { channel: TV_CLOCK_C2S_CHANNEL, data });
  return data;
}

async function waitResult(ctx, handle, requestId, { timeoutMs = 15_000, sinceIndex = 0 } = {}) {
  const frame = await waitForFrame(ctx, handle,
    (f) => f.magic === "FTC1" && f.payload.requestId === requestId,
    { timeoutMs, label: `FTC1 result ${requestId}`, sinceIndex });
  return frame.payload;
}

function expectedTuple(handle) {
  const latest = handle.latestFTV1;
  assert(latest, "no FTV1 snapshot seen yet");
  return {
    expectedSubscriptionGeneration: handle.subGen,
    expectedTimelineGeneration: latest.timelineGeneration,
    expectedStateRevision: latest.stateRevision,
    expectedQueueRevision: latest.queueRevision,
  };
}

async function refreshState(ctx, handle, tvId) {
  const since = handle.frames.length;
  const requestId = crypto.randomUUID();
  const latest = handle.latestFTV1;
  sendTvAction(handle, {
    kind: "sync_query",
    tvId,
    requestId,
    expectedSubscriptionGeneration: handle.subGen,
    lastAppliedTimelineGeneration: latest ? latest.timelineGeneration : 0,
    lastAppliedStateRevision: latest ? latest.stateRevision : 0,
    lastAppliedQueueRevision: latest ? latest.queueRevision : 0,
    resyncRequired: false,
  });
  const frame = await waitForFrame(ctx, handle, (f) => f.magic === "FTV1",
    { timeoutMs: 10_000, label: "sync_query FTV1 refresh", sinceIndex: since });
  return frame.payload;
}

// ---------------------------------------------------------------------------
// Chat / console command helpers
// ---------------------------------------------------------------------------

async function botCommand(ctx, handle, cmd, { timeoutMs = 15_000, until = null, settleMs = 350 } = {}) {
  assertAlive(ctx);
  // Pace bot chats: sustained rapid command bursts trip Paper's packet/chat
  // spam limiter and kick the bot (disconnect.spam). Enforce a minimum
  // interval between chat sends per bot; console/RCON traffic is unaffected.
  const lastChatAt = handle.lastBotChatAtMs ?? 0;
  const paceWaitMs = 900 - (Date.now() - lastChatAt);
  if (paceWaitMs > 0) await sleep(paceWaitMs);
  handle.lastBotChatAtMs = Date.now();
  const lines = [];
  const onMsg = (message) => lines.push(stripColor(String(message ?? "")));
  handle.bot.on("messagestr", onMsg);
  try {
    handle.bot.chat(cmd);
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      assertAlive(ctx);
      if (until && until(lines)) {
        await sleep(settleMs);
        break;
      }
      await sleep(50);
    }
    if (until && !until(lines)) {
      throw new Error(`chat timeout (${cmd}) after ${timeoutMs}ms; got: ${lines.join(" | ").slice(0, 400) || "(none)"}`);
    }
    if (!until) await sleep(Math.min(timeoutMs, 1200));
    return lines;
  } finally {
    handle.bot.removeListener("messagestr", onMsg);
  }
}

async function consoleCommand(ctx, cmd, { timeoutMs = 20_000, until = null } = {}) {
  assertAlive(ctx);
  const startOffset = ctx.logTail ? ctx.logTail.length() : 0;
  let rconText = "";
  let rconError = null;
  let rconDone = false;
  const rconPromise = ctx.rcon.command(cmd, Math.min(timeoutMs, 30_000))
    .then((text) => { rconText = text ?? ""; rconDone = true; })
    .catch((err) => { rconError = err; rconDone = true; });
  const gather = () => {
    const logText = ctx.logTail ? ctx.logTail.textSince(startOffset) : "";
    return { rconText, logText, combined: `${rconText}\n${logText}` };
  };
  const deadline = Date.now() + timeoutMs;
  for (;;) {
    ctx.budget.check(`consoleCommand:${String(cmd).slice(0, 40)}`);
    const now = gather();
    if (until && until(now.combined)) break;
    if (!until && rconDone) break;
    if (Date.now() >= deadline) {
      if (until) {
        throw new Error(`console timeout (${cmd}); rconError=${rconError?.message ?? "none"} tail=${now.combined.replace(/\s+/g, " ").slice(-400)}`);
      }
      break;
    }
    await sleep(100);
  }
  await Promise.race([rconPromise, sleep(300)]);
  const gathered = gather();
  if (rconError && !until) throw rconError;
  return { ...gathered, lines: gathered.combined.split(/\r?\n/) };
}

// ---------------------------------------------------------------------------
// Output parsers for /tv admin status and /tv verify admin-diag families
// ---------------------------------------------------------------------------

// Real plugin output (TvCommand.java:403-410 / TvVerifyCommandHandler.java:900-907):
// one line per CORE_RUNTIME_FLAG_KEYS key as
// "coreRuntimeConfigFlags.<key>=<value>", then ONE combined line
// "coreRuntimeConfigFlags.currency-id=<id> currency-scale=<scale>" where
// currency-scale is BARE (no prefix). The parser must accept both forms or
// currency-scale is silently lost (and the fugu_coin/scale==2 check vacuous).
function parseFlags(lines, prefix) {
  const flags = {};
  for (const line of lines) {
    const re = new RegExp(`${prefix}\\.([A-Za-z0-9_.-]+)=([^\\s]+)`, "g");
    let m;
    while ((m = re.exec(line)) !== null) flags[m[1]] = m[2];
    // Bare currency-scale on the combined currency line (preceded by space
    // or line start, never by the prefix dot handled above).
    const bare = /(?:^|\s)currency-scale=([^\s]+)/g;
    while ((m = bare.exec(line)) !== null) flags["currency-scale"] = m[1];
  }
  return flags;
}

function parseAdminStatus(lines) {
  const text = lines.join("\n");
  const main = {};
  const mainLine = lines.find((l) => l.includes("tv admin status:"));
  if (mainLine) Object.assign(main, parseKeyValues(mainLine));
  const featuresLine = lines.find((l) => l.includes("tv admin status features="));
  const features = featuresLine ? parseJavaMap(featuresLine.slice(featuresLine.indexOf("features=") + "features=".length)) : {};
  const casLine = lines.find((l) => l.includes("persistedCasReservations="));
  let persisted = {};
  let boot = {};
  if (casLine) {
    const pm = casLine.match(/persistedCasReservations=(\{[^}]*\})/);
    if (pm) persisted = parseJavaMap(pm[1]);
    const bm = casLine.match(/bootApiInvocations=BootApiInvocations\[([^\]]*)\]/);
    if (bm) boot = parseJavaMap(`{${bm[1]}}`);
  }
  const classification = [];
  for (const line of lines) {
    const m = line.match(/classification table=(\S+) uOld=(\d+) iClassified=(\d+) tClean=(\d+)/);
    if (m) classification.push({ table: m[1], uOld: Number(m[2]), iClassified: Number(m[3]), tClean: Number(m[4]) });
  }
  return {
    bootInstanceId: main.bootInstanceId ?? null,
    launchNonce: main.launchNonce ?? null,
    releaseChannel: main.releaseChannel ?? null,
    verifyHarnessCompiled: main.verifyHarnessCompiled ?? null,
    dbMode: main.dbMode ?? null,
    features,
    persistedCasReservations: persisted,
    bootApiInvocations: boot,
    classification,
    coreRuntimeFlags: parseFlags(lines, "coreRuntimeConfigFlags"),
    rawLines: lines.filter((l) => l.includes("tv admin status")),
    hasFullOutput: text.includes("coreRuntimeConfigFlags.currency-id="),
  };
}

async function adminStatus(ctx) {
  const { lines } = await consoleCommand(ctx, "tv admin status", {
    timeoutMs: 20_000,
    until: (t) => t.includes("coreRuntimeConfigFlags.currency-id="),
  });
  return parseAdminStatus(lines);
}

function parseRuntimeState(lines) {
  const controlLine = lines.find((l) => l.includes("runtime-state control:"));
  return {
    flags: parseFlags(lines, "coreRuntimeConfigFlags"),
    gatePhase: (lines.join("\n").match(/runtime-state gatePhase=(\S*)/) || [])[1] ?? null,
    control: controlLine ?? null,
    verifyLine: lines.find((l) => l.includes("runtime-state verifyHarnessCompiled=")) ?? null,
    rawLines: lines.filter((l) => l.includes("runtime-state")),
  };
}

async function runtimeState(ctx) {
  const { lines } = await consoleCommand(ctx, "tv verify admin-diag runtime-state", {
    timeoutMs: 20_000,
    until: (t) => t.includes("runtime-state control:"),
  });
  return parseRuntimeState(lines);
}

function parseSnapshotDiag(lines) {
  const text = lines.join("\n");
  const pm = text.match(/persistedCasReservations=(\{[^}]*\})/);
  const bm = text.match(/bootApiInvocations=BootApiInvocations\[([^\]]*)\]/);
  const bootLine = lines.find((l) => l.includes("admin-diag snapshot: bootInstanceId="));
  const bootKv = bootLine ? parseKeyValues(bootLine) : {};
  return {
    bootInstanceId: bootKv.bootInstanceId ?? null,
    unresolvedCoreCallsRemaining: bootKv.unresolvedCoreCallsRemaining ?? null,
    persistedCasReservations: pm ? parseJavaMap(pm[1]) : {},
    bootApiInvocations: bm ? parseJavaMap(`{${bm[1]}}`) : {},
    rawLines: lines.filter((l) => l.includes("admin-diag snapshot")),
  };
}

async function snapshotDiag(ctx) {
  const { lines } = await consoleCommand(ctx, "tv verify admin-diag snapshot", {
    timeoutMs: 20_000,
    until: (t) => t.includes("admin-diag snapshot: persistedCasReservations="),
  });
  return parseSnapshotDiag(lines);
}

export function parseCoreBusinessSnapshot(lines) {
  const players = {};
  const ensure = (name) => {
    if (!players[name]) players[name] = { balance: null, mailbox: null, trader: null, mailboxEntries: [] };
    if (!Array.isArray(players[name].mailboxEntries)) players[name].mailboxEntries = [];
    return players[name];
  };
  let persisted = {};
  let boot = {};
  let trade = null;
  for (const line of lines) {
    let m = line.match(/core-business-snapshot player=(\S+) balance: apiOk=(\w+) errorCode=(\S+)(?: currencyId=(\S+) scale=(\d+) amountMinor=(-?\d+))?/);
    if (m) {
      ensure(m[1]).balance = {
        apiOk: m[2] === "true", errorCode: m[3],
        currencyId: m[4] ?? null, scale: m[5] ? Number(m[5]) : null,
        amountMinor: m[6] !== undefined ? Number(m[6]) : null,
      };
      continue;
    }
    m = line.match(/core-business-snapshot player=(\S+) mailboxEntry: (.*)$/);
    if (m) {
      const kv = parseKeyValues(m[2]);
      ensure(m[1]).mailboxEntries.push({
        entitlementId: kv.entitlementId ?? null,
        status: kv.status ?? null,
        type: kv.type ?? null,
        payloadSha256: kv.payloadSha256 ?? kv.sha256 ?? null,
      });
      continue;
    }
    m = line.match(/core-business-snapshot player=(\S+) mailbox: apiOk=(\w+) errorCode=(\S+)(?: observedStatusScope=(\S+))?(?: count=(\d+))?/);
    if (m) {
      ensure(m[1]).mailbox = {
        apiOk: m[2] === "true", errorCode: m[3],
        observedStatusScope: m[4] ?? null,
        count: m[5] !== undefined ? Number(m[5]) : null,
      };
      continue;
    }
    m = line.match(/core-business-snapshot player=(\S+) trader: apiOk=(\w+)(?: blocksUnlocked=(\w+))?/);
    if (m) {
      ensure(m[1]).trader = { apiOk: m[2] === "true", blocksUnlocked: m[3] === "true" };
      continue;
    }
    if (line.includes("core-business-snapshot trade:")) {
      const apiOk = /apiOk=true/.test(line);
      const entries = {};
      if (apiOk) {
        for (const tok of line.split(/\s+/)) {
          const em = tok.match(/^([^=\s]+)=(-?\d+)$/);
          if (em && em[1] !== "apiOk") entries[em[1]] = Number(em[2]);
        }
      }
      trade = { apiOk, entries, raw: line };
      continue;
    }
    const pm = line.match(/persistedCasReservations=(\{[^}]*\})/);
    if (pm) persisted = parseJavaMap(pm[1]);
    const bm = line.match(/bootApiInvocations=BootApiInvocations\[([^\]]*)\]/);
    if (bm) boot = parseJavaMap(`{${bm[1]}}`);
  }
  return {
    players,
    trade,
    persistedCasReservations: persisted,
    bootApiInvocations: boot,
    rawLines: lines.filter((l) => l.includes("core-business-snapshot")),
  };
}

// Fixed observation window. In the main launch it is pinned at process
// start; restart-check (④) must NOT mint its own window from its later
// process start, but inherit the main launch's (③) window verbatim from the
// previous scenario result so the column-B trade/mailbox comparison covers
// the identical [from, to) range. seedFixedWindow enforces that hand-off.
export function normalizeFixedWindow(value) {
  if (!value || typeof value !== "object" || Array.isArray(value)) return null;
  const fromMs = Number.isInteger(value.fromMs) ? value.fromMs
    : (typeof value.fromIso === "string" ? Date.parse(value.fromIso) : NaN);
  const toMs = Number.isInteger(value.toMs) ? value.toMs
    : (typeof value.toIso === "string" ? Date.parse(value.toIso) : NaN);
  if (!Number.isFinite(fromMs) || !Number.isFinite(toMs) || !(fromMs < toMs)) return null;
  if (typeof value.fromIso === "string" && Date.parse(value.fromIso) !== fromMs) return null;
  if (typeof value.toIso === "string" && Date.parse(value.toIso) !== toMs) return null;
  return {
    fromIso: new Date(fromMs).toISOString(),
    toIso: new Date(toMs).toISOString(),
    fromMs,
    toMs,
  };
}

export function seedFixedWindow(ctx, previousWindow, source) {
  const normalized = normalizeFixedWindow(previousWindow);
  assert(normalized,
    `fixed window from ${source} missing/invalid: ${JSON.stringify(previousWindow)}`);
  ctx.measurements.fixedWindow = normalized;
  ctx.measurements.fixedWindowSource = source;
  return normalized;
}

export function fixedWindowsEqual(a, b) {
  const na = normalizeFixedWindow(a);
  const nb = normalizeFixedWindow(b);
  return !!na && !!nb && na.fromMs === nb.fromMs && na.toMs === nb.toMs;
}

function fixedWindowIso(ctx) {
  if (!ctx.measurements.fixedWindow) {
    const from = new Date(ctx.budget.startedAtEpochMs - 5 * 60 * 1000);
    const to = new Date(ctx.budget.startedAtEpochMs + 24 * 60 * 60 * 1000);
    ctx.measurements.fixedWindow = {
      fromIso: from.toISOString(),
      toIso: to.toISOString(),
      fromMs: from.getTime(),
      toMs: to.getTime(),
    };
    ctx.measurements.fixedWindowSource = "process-start";
  }
  return ctx.measurements.fixedWindow;
}

async function coreBusinessSnapshot(ctx) {
  const win = fixedWindowIso(ctx);
  const { lines } = await consoleCommand(ctx,
    `tv verify admin-diag core-business-snapshot ${win.fromIso} ${win.toIso}`, {
      timeoutMs: 25_000,
      until: (t) => t.includes("core-business-snapshot boot:"),
    });
  return parseCoreBusinessSnapshot(lines);
}

function assertCoreFlagsFalse(flags, label) {
  for (const key of CORE_RUNTIME_FLAG_KEYS) {
    assert(flags[key] === "false", `${label}: FuguCore flag ${key}=${flags[key]} (want "false")`);
  }
  assert(flags["currency-id"] === "fugu_coin", `${label}: currency-id=${flags["currency-id"]}`);
  // currency-scale arrives bare on the combined line (see parseFlags); the
  // pair fugu_coin / scale==2 is what the minor-unit expectations rely on.
  assert(flags["currency-scale"] === "2" && Number(flags["currency-scale"]) === 2,
    `${label}: currency-scale=${flags["currency-scale"]} (want fugu_coin with scale == 2)`);
}

// ---------------------------------------------------------------------------
// Placement-token tracking (purchase issue vs pickup return re-issue)
// ---------------------------------------------------------------------------
// Java facts: a pickup does NOT hand back the placed item. TvFurnitureManager
// mints a FRESH issuedToken UUID per pickup start (TvFurnitureManager.java:1239),
// builds the return item carrying it as the PDC placement_token
// (TvItems.java:43 via items.create at TvFurnitureManager.java:1410-1411), and
// records it as the pickup row's issued_token (source_placement_token stays
// the consumed placed token; the schema even forces them apart). Neither
// observable claim surface exposes that new token: `tv verify my-mailbox`
// (TvVerifyCommandHandler.java:688-694) and the admin-diag mailboxEntry lines
// (:1097-1101) carry only entitlementId/status/type/payloadSha256, and the
// /fugu claim reply carries only a claimed count/status
// (MailboxClaimRunner.java:165-173). The new token is therefore observable
// only on the delivered item itself, so every claim reconciles by inventory
// set difference and the tracker keeps, per SKU, the currently held tokens
// (purchase token until placed, then each successive return token) plus the
// latest issued token.

export function createTokenTracker() {
  return { heldBySku: {}, latestBySku: {}, historyBySku: {} };
}

function ensureTokenTracker(ctx) {
  if (!ctx.tokenTracker) ctx.tokenTracker = createTokenTracker();
  return ctx.tokenTracker;
}

export function noteTokenIssued(tracker, skuKey, token) {
  assert(typeof token === "string" && token.length > 0,
    `issued token for ${skuKey} missing/invalid: ${JSON.stringify(token)}`);
  const held = tracker.heldBySku[skuKey] ?? [];
  if (!held.includes(token)) held.push(token);
  tracker.heldBySku[skuKey] = held;
  tracker.latestBySku[skuKey] = token;
  const history = tracker.historyBySku[skuKey] ?? [];
  if (history[history.length - 1] !== token) history.push(token);
  tracker.historyBySku[skuKey] = history;
  return token;
}

export function noteTokenPlaced(tracker, skuKey, token) {
  const held = tracker.heldBySku[skuKey] ?? [];
  const idx = held.indexOf(token);
  if (idx >= 0) {
    held.splice(idx, 1);
    return token;
  }
  assert(tracker.latestBySku[skuKey] === undefined,
    `placed token ${token} for ${skuKey} is not in the tracked held set [${held.join(",")}] (tracker desync)`);
  return token;
}

export function heldTokensOf(tracker, skuKey) {
  return [...(tracker?.heldBySku?.[skuKey] ?? [])];
}

export function latestTokenOf(tracker, skuKey) {
  return tracker?.latestBySku?.[skuKey] ?? null;
}

export function tokenTrackerSnapshot(tracker) {
  const src = tracker ?? createTokenTracker();
  return {
    heldBySku: Object.fromEntries(Object.entries(src.heldBySku ?? {}).map(([k, v]) => [k, [...v]])),
    latestBySku: { ...(src.latestBySku ?? {}) },
    historyBySku: Object.fromEntries(Object.entries(src.historyBySku ?? {}).map(([k, v]) => [k, [...v]])),
  };
}

// Extract the single newly issued token from a claim by inventory set
// difference: exactly one delivered item of this SKU must carry a token that
// was not held before the claim, and the SKU inventory must grow by one.
export function extractNewlyClaimedToken(skuKey, beforeTokens, afterTokens) {
  assert(Array.isArray(beforeTokens) && Array.isArray(afterTokens),
    `${skuKey} claim: before/after token lists must be arrays`);
  assert(afterTokens.every((t) => typeof t === "string" && t.length > 0),
    `${skuKey} claim: a delivered item token is not observable (afterTokens=${JSON.stringify(afterTokens)})`);
  const before = new Set(beforeTokens.filter((t) => typeof t === "string" && t.length > 0));
  const fresh = afterTokens.filter((t) => !before.has(t));
  assert(fresh.length === 1,
    `${skuKey} claim: expected exactly 1 newly issued token, got ${fresh.length} (before=[${[...before].join(",")}] after=[${afterTokens.join(",")}])`);
  assert(afterTokens.length === before.size + 1,
    `${skuKey} claim: ${skuKey} inventory ${before.size} -> ${afterTokens.length}, want +1`);
  return fresh[0];
}

export function assertHeldTokensMatch(tracker, skuKey, actualTokens, label) {
  const held = heldTokensOf(tracker, skuKey);
  assert(Array.isArray(actualTokens)
    && actualTokens.every((t) => typeof t === "string" && t.length > 0),
    `${label}: ${skuKey} held item token not observable: ${JSON.stringify(actualTokens)}`);
  const sortedHeld = [...held].sort();
  const sortedActual = [...actualTokens].sort();
  assert(sortedHeld.length === sortedActual.length
    && sortedHeld.every((v, i) => v === sortedActual[i]),
    `${label}: tracked held ${skuKey} tokens [${sortedHeld.join(",")}] != inventory [${sortedActual.join(",")}]`);
  return held;
}

// ---------------------------------------------------------------------------
// Inventory helpers (client-observable token/sku identity)
// ---------------------------------------------------------------------------

function serializeItem(item) {
  try {
    return JSON.stringify(item, (key, value) => {
      if (key === "slot" || typeof value === "function") return undefined;
      return value;
    }) ?? "";
  } catch {
    return "";
  }
}

function extractPlacementToken(serialized, botUuidLike) {
  const direct = serialized.match(/placement_token["'\s:=]+([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/);
  if (direct) return { token: direct[1], method: "placement_token-key" };
  let parsed = null;
  try { parsed = JSON.parse(serialized); } catch { parsed = null; }
  if (parsed && typeof parsed === "object") {
    const candidates = [];
    const walk = (value, trail) => {
      if (typeof value === "string") {
        const m = value.match(/^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/);
        if (m && value.toLowerCase() !== String(botUuidLike ?? "").toLowerCase()) {
          candidates.push({ value, trail });
        }
        return;
      }
      if (Array.isArray(value)) value.forEach((v) => walk(v, trail));
      else if (value && typeof value === "object") {
        for (const [k, v] of Object.entries(value)) walk(v, `${trail}.${k}`);
      }
    };
    walk(parsed, "$");
    const preferred = candidates.find((c) => /custom|PublicBukkit|placement/i.test(c.trail));
    if (preferred) return { token: preferred.value, method: `components-walk:${preferred.trail}` };
    if (candidates.length === 1) return { token: candidates[0].value, method: "components-walk-single" };
  }
  return { token: null, method: "unavailable" };
}

function tvItemInfos(bot) {
  const infos = [];
  for (const item of bot.inventory.items()) {
    if (!item || item.name !== "polished_blackstone_slab") continue;
    const serialized = serializeItem(item);
    let skuKey = null;
    for (const spec of Object.values(TV_SKUS)) {
      if (serialized.includes(spec.skuId) || serialized.includes(spec.display)) skuKey = spec.key;
    }
    const botUuid = bot.player?.uuid ?? bot.username;
    const { token, method } = extractPlacementToken(serialized, botUuid);
    infos.push({ item, skuKey, token, tokenMethod: method, serializedLength: serialized.length });
  }
  return infos;
}

function countSku(bot, skuKey) {
  return tvItemInfos(bot).filter((i) => i.skuKey === skuKey).length;
}

function occupiedSlots(bot) {
  const slots = bot.inventory.slots ?? [];
  let occupied = 0;
  for (let i = 9; i <= 44 && i < slots.length; i += 1) if (slots[i]) occupied += 1;
  return occupied;
}

function freeSlots(bot) {
  return 36 - occupiedSlots(bot);
}

function cobbleSlots(bot) {
  return bot.inventory.items().filter((i) => i.name === "cobblestone").length;
}

async function findTvItem(bot, skuKey) {
  const info = tvItemInfos(bot).find((i) => i.skuKey === skuKey);
  assert(info, `no inventory item for sku ${skuKey}; infos=${JSON.stringify(tvItemInfos(bot).map((i) => ({ sku: i.skuKey, token: i.token })))}`);
  return info;
}

// ---------------------------------------------------------------------------
// Bot command helpers: mailbox / token-status / list / claim / buy
// ---------------------------------------------------------------------------

async function myMailbox(ctx, handle) {
  const lines = await botCommand(ctx, handle, "/tv verify my-mailbox", {
    timeoutMs: 15_000,
    until: (ls) => ls.some((l) => l.includes("tv verify my-mailbox: count=") || l.includes("tv verify my-mailbox: rejected")),
  });
  const rejected = lines.find((l) => l.includes("tv verify my-mailbox: rejected"));
  assert(!rejected, `my-mailbox rejected: ${lines.join(" | ")}`);
  const countLine = lines.find((l) => l.includes("tv verify my-mailbox: count="));
  const parsed = parseKeyValues(countLine);
  const entitlementIds = lines
    .map((l) => l.match(/entitlementId=(\S+)/)?.[1])
    .filter(Boolean);
  return { count: Number(parsed.count), observedStatusScope: parsed.observedStatusScope ?? null, entitlementIds, lines };
}

async function myTokenStatus(ctx, handle) {
  const lines = await botCommand(ctx, handle, "/tv verify my-token-status", {
    timeoutMs: 15_000,
    until: (ls) => ls.some((l) => l.includes("tv verify my-token-status:")),
  });
  const orders = [];
  for (const line of lines) {
    const kv = parseKeyValues(line);
    if (kv.orderId) orders.push({ orderId: kv.orderId, orderState: kv.orderState ?? null, tokenStatus: kv.tokenStatus ?? null });
  }
  const none = lines.some((l) => l.includes("tv verify my-token-status: none"));
  return { none, orders, lines };
}

async function listTvIds(ctx, handle) {
  // /tv list reads the playback snapshot cache only; placement/pickup commits
  // republish into it via the writer-side status refresh, which the verify
  // admin-diag snapshot read triggers. Refresh first (console, not bot chat)
  // so the listing reflects the latest commits instead of waiting ~100s.
  try { await snapshotDiag(ctx); } catch { /* cache refresh is best-effort */ }
  await sleep(250);
  const lines = await botCommand(ctx, handle, "/tv list", {
    timeoutMs: 15_000,
    until: (ls) => ls.some((l) => l.includes("tv list:")),
  });
  const ids = [];
  for (const line of lines) {
    const m = line.match(/tv list: tv=(\S+) state=/);
    if (m) ids.push(m[1]);
  }
  return { ids, lines };
}

async function claimMailbox(ctx, handle) {
  const lines = await botCommand(ctx, handle, "/fugu claim", {
    timeoutMs: 20_000,
    until: (ls) => ls.some((l) => l.includes("CLAIMED")),
  });
  ctx.counters.claims += 1;
  return lines;
}

async function buySku(ctx, handle, skuKey, { foreignProbeHandle = null } = {}) {
  ctx.budget.check(`buy:${skuKey}`);
  const spec = TV_SKUS[skuKey];
  const expectedMinor = spec.priceMajor * 100;
  const quoteLines = await botCommand(ctx, handle, `/tv verify quote ${spec.skuId}`, {
    timeoutMs: 20_000,
    until: (ls) => ls.some((l) => l.includes("tv verify quote:")),
  });
  const quoteLine = quoteLines.find((l) => l.includes("quoteId="));
  assert(quoteLine, `quote not issued for ${spec.skuId}: ${quoteLines.join(" | ")}`);
  const quoteKv = parseKeyValues(quoteLine);
  assert(Number(quoteKv.unitPriceMinor) === expectedMinor,
    `quote price ${quoteKv.unitPriceMinor} != ${expectedMinor} for ${spec.skuId}`);
  const quoteId = quoteKv.quoteId;

  let foreignBuyLines = null;
  if (foreignProbeHandle) {
    foreignBuyLines = await botCommand(ctx, foreignProbeHandle, `/tv verify buy ${spec.skuId} ${quoteId}`, {
      timeoutMs: 15_000,
      until: (ls) => ls.some((l) => l.includes("tv verify buy:")),
    });
    const joined = foreignBuyLines.join(" | ");
    assert(joined.includes("tv verify buy: rejected"), `foreign buy must be rejected: ${joined}`);
  }

  const beforeMailbox = await myMailbox(ctx, handle);
  const buyLines = await botCommand(ctx, handle, `/tv verify buy ${spec.skuId} ${quoteId}`, {
    timeoutMs: 25_000,
    until: (ls) => ls.some((l) => l.includes("tv verify buy:")),
  });
  const buyJoined = buyLines.join(" | ");
  const orderMatch = buyJoined.match(/orderId=(\S+)/);
  assert(buyJoined.includes("accepted") && buyJoined.includes("state=DELIVERED") && orderMatch,
    `buy not accepted/DELIVERED for ${spec.skuId}: ${buyJoined.slice(0, 400)}`);
  const orderId = orderMatch[1];
  assert(buyJoined.includes("mailboxRight=created"), `buy output lacks mailboxRight=created: ${buyJoined}`);

  const afterMailbox = await myMailbox(ctx, handle);
  assert(afterMailbox.count === beforeMailbox.count + 1,
    `mailbox AVAILABLE ${beforeMailbox.count} -> ${afterMailbox.count}, want +1`);

  const skuBefore = countSku(handle.bot, skuKey);
  const beforeInfos = tvItemInfos(handle.bot).filter((i) => i.skuKey === skuKey);
  const beforeTokens = new Set(beforeInfos.map((i) => i.token).filter(Boolean));
  await claimMailbox(ctx, handle);
  const skuAfter = countSku(handle.bot, skuKey);
  assert(skuAfter === skuBefore + 1, `inventory ${skuKey} ${skuBefore} -> ${skuAfter}, want +1 on claim`);

  // Identify the newly claimed item by token-set difference against the
  // pre-claim inventory (a plain first-match picks a previously returned
  // item of the same SKU on the fourth purchase). The extractor fails closed
  // unless exactly one fresh token appears and the SKU count grows by one.
  const afterInfos = tvItemInfos(handle.bot).filter((i) => i.skuKey === skuKey);
  const claimedToken = extractNewlyClaimedToken(skuKey, [...beforeTokens], afterInfos.map((i) => i.token));
  const info = afterInfos.find((i) => i.token === claimedToken);
  assert(info, `claimed item for ${spec.skuId} not identifiable as the new claim in inventory`);
  assert(info.token, `placement_token not observable on claimed ${spec.skuId} item (method=${info.tokenMethod})`);
  assert(!beforeTokens.has(info.token), `claimed token ${info.token} already existed before this purchase`);
  noteTokenIssued(ensureTokenTracker(ctx), skuKey, info.token);
  ctx.counters.purchases += 1;
  return {
    skuKey,
    skuId: spec.skuId,
    quoteId,
    orderId,
    unitPriceMinor: expectedMinor,
    entitlementId: afterMailbox.entitlementIds[afterMailbox.entitlementIds.length - 1] ?? null,
    token: info.token,
    tokenMethod: info.tokenMethod,
    tokensBeforeClaim: [...beforeTokens],
    tokensAfterClaim: afterInfos.map((i) => i.token).filter(Boolean),
    foreignBuyRejected: foreignBuyLines !== null,
  };
}

// ---------------------------------------------------------------------------
// Plots / teleport / placement / pickup
// ---------------------------------------------------------------------------

function plotDef(index) {
  const id = `P${String(index).padStart(2, "0")}`;
  const cx = 120 + (index - 1) * 20;
  const cz = 0;
  const mount = index <= 8 ? "STAND" : "WALL";
  return {
    id,
    index,
    cx,
    cz,
    mount,
    skuKey: mount === "STAND" ? "small" : "theater",
    floorY: 99,
    standPoint: mount === "STAND"
      ? { x: cx, y: 100, z: cz + 3 }
      : { x: cx + 3, y: 100, z: cz },
    clicked: mount === "STAND"
      ? { x: cx, y: 99, z: cz }
      : { x: cx, y: 102, z: cz },
  };
}

async function teleportFacing(ctx, handle, dest, look) {
  ctx.budget.check(`teleport:${handle.username}`);
  const reply = await ctx.rcon.command(
    `tp ${handle.username} ${dest.x} ${dest.y} ${dest.z} facing ${look.x} ${look.y} ${look.z}`, 15_000);
  const deadline = Date.now() + 10_000;
  while (Date.now() < deadline) {
    assertAlive(ctx);
    const pos = handle.bot.entity?.position;
    if (pos && Math.abs(pos.x - dest.x) < 1.6 && Math.abs(pos.y - dest.y) < 2.2 && Math.abs(pos.z - dest.z) < 1.6) break;
    await sleep(120);
  }
  try {
    const Vec = handle.bot.entity.position.constructor;
    await handle.bot.lookAt(new Vec(look.x, look.y, look.z), true);
  } catch { /* server-side facing already applied */ }
  await sleep(250);
  return String(reply ?? "");
}

async function buildPlots(ctx) {
  await ctx.rcon.command("time set day", 10_000).catch(() => "");
  await ctx.rcon.command("weather clear", 10_000).catch(() => "");
  const replies = {};
  for (let i = 1; i <= PLOT_COUNT; i += 1) {
    ctx.budget.check(`build:${i}`);
    const p = plotDef(i);
    replies[p.id] = {};
    // /fill refuses unloaded chunks ("That position is not loaded"). Force
    // load the plot chunks server-side first (teleporting the bot into
    // unloaded chunks instead makes it fall to its death).
    await ctx.rcon.command(`forceload add ${p.cx - 16} ${p.cz - 16} ${p.cx + 16} ${p.cz + 16}`, 15_000).catch(() => "");
    replies[p.id].platform = await ctx.rcon.command(
      `fill ${p.cx - 4} ${p.floorY} ${p.cz - 4} ${p.cx + 4} ${p.floorY} ${p.cz + 4} minecraft:stone`, 15_000);
    assert(String(replies[p.id].platform).includes("Successfully filled"),
      `${p.id} platform fill failed: ${replies[p.id].platform}`);
    if (p.mount === "WALL") {
      replies[p.id].wall = await ctx.rcon.command(
        `fill ${p.cx} 100 ${p.cz - 3} ${p.cx} 104 ${p.cz + 2} minecraft:stone`, 15_000);
      replies[p.id].clearEast = await ctx.rcon.command(
        `fill ${p.cx + 1} 100 ${p.cz - 3} ${p.cx + 3} 104 ${p.cz + 2} minecraft:air`, 15_000);
    } else {
      replies[p.id].clearAbove = await ctx.rcon.command(
        `fill ${p.cx - 2} 100 ${p.cz - 2} ${p.cx + 2} 103 ${p.cz + 2} minecraft:air`, 15_000);
    }
  }
  return replies;
}

async function placeTvItem(ctx, handle, plot, skuKey, { expectRefusal = false } = {}) {
  ctx.budget.check(`place:${plot.id}:${skuKey}`);
  const before = await listTvIds(ctx, handle);
  const beforeCount = countSku(handle.bot, skuKey);
  // Pick the item by tracked held token, not by first match: after pickup
  // cycles the held item carries the latest return token, and with two
  // small items held (return + fourth purchase) either held token is valid
  // but an untracked one is not. Tracker/inventory equality is asserted
  // whenever the tracker has issued tokens for this SKU.
  const tracker = ensureTokenTracker(ctx);
  const skuInfos = tvItemInfos(handle.bot).filter((i) => i.skuKey === skuKey);
  assert(skuInfos.length > 0,
    `no inventory item for sku ${skuKey} at ${plot.id}; infos=${JSON.stringify(skuInfos.map((i) => ({ sku: i.skuKey, token: i.token })))}`);
  const trackedHeld = heldTokensOf(tracker, skuKey);
  if (trackedHeld.length > 0) {
    assertHeldTokensMatch(tracker, skuKey, skuInfos.map((i) => i.token), `place:${plot.id}`);
  }
  const info = (trackedHeld.length > 0 ? skuInfos.find((i) => trackedHeld.includes(i.token)) : undefined) ?? skuInfos[0];
  assert(typeof info.token === "string" && info.token.length > 0,
    `placement item token not observable for ${skuKey} at ${plot.id} (method=${info.tokenMethod})`);
  await handle.bot.equip(info.item, "hand");
  await sleep(200);
  const look = { x: plot.clicked.x + 0.5, y: plot.clicked.y + 0.5, z: plot.clicked.z + 0.5 };
  await teleportFacing(ctx, handle, plot.standPoint, look);
  const Vec = handle.bot.entity.position.constructor;
  // Chunk data can lag the teleport position sync on the client; poll until
  // the support block is observable instead of failing on a transient miss.
  let block = handle.bot.blockAt(new Vec(plot.clicked.x, plot.clicked.y, plot.clicked.z));
  const blockDeadline = Date.now() + 15_000;
  while ((!block || block.name !== "stone") && Date.now() < blockDeadline) {
    assertAlive(ctx);
    await sleep(300);
    block = handle.bot.blockAt(new Vec(plot.clicked.x, plot.clicked.y, plot.clicked.z));
  }
  assert(block && block.name === "stone",
    `support block at ${JSON.stringify(plot.clicked)} is ${block?.name ?? "unknown"}, want stone`);
  // Tighten position before interacting: the loose teleport tolerance can
  // leave the bot beyond item-use reach of the clicked block.
  const posDeadline = Date.now() + 10_000;
  while (Date.now() < posDeadline) {
    const posNow = handle.bot.entity?.position;
    if (posNow && Math.abs(posNow.x - plot.standPoint.x) < 0.6
      && Math.abs(posNow.z - plot.standPoint.z) < 0.6
      && Math.abs(posNow.y - plot.standPoint.y) < 1.0) break;
    await sleep(200);
  }
  await sleep(800);
  await handle.bot.lookAt(new Vec(look.x, look.y, look.z), true);
  await sleep(400);
  // mineflayer's activateBlock defaults the clicked face to UP; WALL plots
  // must send the actual face normal (stand side of the clicked block) or
  // the server treats the click as a STAND placement and rejects the mount.
  const faceDx = Math.sign(plot.standPoint.x - plot.clicked.x);
  const faceDz = Math.sign(plot.standPoint.z - plot.clicked.z);
  const faceDir = plot.mount === "WALL"
    ? (Math.abs(plot.standPoint.x - plot.clicked.x) >= Math.abs(plot.standPoint.z - plot.clicked.z)
      ? new Vec(faceDx, 0, 0)
      : new Vec(0, 0, faceDz))
    : undefined;
  await handle.bot.activateBlock(block, faceDir);
  if (!expectRefusal) {
    await sleep(1200);
    if (countSku(handle.bot, skuKey) === beforeCount) {
      await handle.bot.lookAt(new Vec(look.x, look.y, look.z), true);
      await sleep(400);
      await handle.bot.activateBlock(block, faceDir);
    }
  }
  if (expectRefusal) {
    await sleep(3000);
    const after = await listTvIds(ctx, handle);
    const afterCount = countSku(handle.bot, skuKey);
    assert(afterCount === beforeCount,
      `refused placement consumed an item (${beforeCount} -> ${afterCount})`);
    assert(after.ids.length === before.ids.length && after.ids.every((id) => before.ids.includes(id)),
      `refused placement changed installed set: ${before.ids.join(",")} -> ${after.ids.join(",")}`);
    return { tvId: null, refused: true, beforeCount, itemToken: info.token, token: info.token };
  }
  const deadline = Date.now() + 25_000;
  let placedId = null;
  while (Date.now() < deadline) {
    assertAlive(ctx);
    const now = await listTvIds(ctx, handle);
    placedId = now.ids.find((id) => !before.ids.includes(id)) ?? null;
    if (placedId && countSku(handle.bot, skuKey) === beforeCount - 1) break;
    placedId = placedId ?? null;
    await sleep(900);
  }
  assert(placedId, `placement at ${plot.id} (${skuKey}) produced no new tvId within 25s`);
  assert(countSku(handle.bot, skuKey) === beforeCount - 1,
    `placement did not consume exactly one ${skuKey} item`);
  noteTokenPlaced(tracker, skuKey, info.token);
  ctx.counters.placed += 1;
  return { tvId: placedId, refused: false, itemToken: info.token, token: info.token };
}

async function pickupTv(ctx, handle, tvId, { expectRefusal = false } = {}) {
  const lines = await botCommand(ctx, handle, `/tv pickup ${tvId}`, {
    timeoutMs: 20_000,
    until: (ls) => ls.some((l) => l.includes("tv pickup:")),
  });
  const joined = lines.join(" | ");
  if (expectRefusal) {
    assert(!joined.includes("tv pickup: accepted"), `pickup unexpectedly accepted: ${joined}`);
    assert(/rejected|unavailable/.test(joined), `pickup refusal line unexpected: ${joined}`);
    return { accepted: false, lines };
  }
  assert(joined.includes("tv pickup: accepted"), `pickup not accepted: ${joined.slice(0, 300)}`);
  ctx.counters.returns += 1;
  return { accepted: true, lines };
}

// ---------------------------------------------------------------------------
// Scenario: general-off / general-on
// ---------------------------------------------------------------------------

async function runGeneralScenario(ctx) {
  const config = ctx.config;
  const measurements = ctx.measurements;

  const status = await runStep(ctx, "general-admin-status", () => adminStatus(ctx));
  measurements.adminStatus = status;
  assert(status.dbMode === "rw_normal", `dbMode=${status.dbMode}, want rw_normal`);
  // Wave 2B feature matrix (B-234b-2 section 2.1): in the general JAR,
  // PURCHASE and PUBLIC_HISTORY follow their config flags, while
  // VERIFY_HARNESS / EXTERNAL_CATALOG / ADMIN_ISSUE / ADMIN_NO_RETURN /
  // AUTO_REFUND stay physically sealed OFF. general-off launches with the
  // all-false baseline, so every feature is effectively OFF there;
  // general-on applies the all-true overlay, of which only purchase.enabled
  // and public-history.enabled take effect in a general JAR.
  const generalOn = config.budgetKey === "general-on";
  const expectedFeatures = Object.fromEntries(SEVEN_FEATURE_KEYS.map((k) => [k, "false"]));
  if (generalOn) {
    expectedFeatures["purchase.enabled"] = "true";
    expectedFeatures["public-history.enabled"] = "true";
  }
  for (const key of SEVEN_FEATURE_KEYS) {
    assert(status.features[key] === expectedFeatures[key],
      `feature ${key}=${status.features[key]}, want effective ${expectedFeatures[key]} (${config.budgetKey})`);
  }
  measurements.expectedFeatures = expectedFeatures;
  measurements.featuresEffective = { ...status.features };
  // No measurement channel exists for external fetches / public history in
  // this harness: record null (unobserved), never a fabricated fixed 0. The
  // effective feature states are asserted separately above.
  measurements.externalFetches = null;
  measurements.publicHistoryEntries = null;
  measurements.externalFetchesObservation = "unobserved: no fetch measurement channel; EXTERNAL_CATALOG asserted sealed OFF";
  measurements.publicHistoryObservation = generalOn
    ? "unobserved: no playback/history read channel in general scenario; PUBLIC_HISTORY asserted config-following ON (history recording is measured by b234b2-fugu-tv-general)"
    : "unobserved: no public-history read channel; PUBLIC_HISTORY asserted OFF";
  assertCoreFlagsFalse(status.coreRuntimeFlags, "general-admin-status");
  if (config.expectedBootInstanceId) {
    assert(status.bootInstanceId === config.expectedBootInstanceId,
      `bootInstanceId ${status.bootInstanceId} != expected ${config.expectedBootInstanceId}`);
  }
  if (config.launchNonce) {
    assert(status.launchNonce === config.launchNonce,
      `launchNonce ${status.launchNonce} != expected ${config.launchNonce}`);
  }

  let bot1 = null;
  await runStep(ctx, "general-join-fugubot1", async () => {
    bot1 = await joinBot(ctx, config.bot1);
    // JSON-safe plain detail only: never return the live bot/client handle.
    return { username: bot1.username, socketSessionId: bot1.session.socketSessionId, role: bot1.session.role };
  });

  await runStep(ctx, "general-verify-unavailable", async () => {
    const before = await adminStatus(ctx);
    const lines = await botCommand(ctx, bot1, "/tv verify quote fugu_tv:tv_small_1x1", {
      timeoutMs: 15_000,
      until: (ls) => ls.some((l) => l.includes("tv verify")),
    });
    const joined = lines.join(" | ");
    assert(joined.includes("tv verify: unavailable in this JAR"),
      `general JAR /tv verify must be immediately unavailable: ${joined.slice(0, 300)}`);
    const after = await adminStatus(ctx);
    assert(mapsEqual(before.persistedCasReservations, after.persistedCasReservations),
      "unavailable /tv verify changed persisted CAS reservations (must be zero-charge)");
    assert(mapsEqual(before.bootApiInvocations, after.bootApiInvocations),
      "unavailable /tv verify changed boot API invocations (must be zero-charge)");
    return { refusalLine: joined.slice(0, 200) };
  });

  await runStep(ctx, "general-nonop-denials", async () => {
    const statusLines = await botCommand(ctx, bot1, "/tv admin status", {
      timeoutMs: 15_000,
      until: (ls) => ls.some((l) => l.includes("tv admin")),
    });
    assert(statusLines.join(" | ").includes("tv admin: permission denied"),
      `non-OP /tv admin status must be denied: ${statusLines.join(" | ")}`);
    const shutdownLines = await botCommand(ctx, bot1, "/tv admin prepare-shutdown", {
      timeoutMs: 15_000,
      until: (ls) => ls.some((l) => l.includes("prepare-shutdown")),
    });
    assert(shutdownLines.join(" | ").includes("console-only command"),
      `non-OP prepare-shutdown must be console-only denied: ${shutdownLines.join(" | ")}`);
    return { statusDenied: true, prepareShutdownConsoleOnly: true };
  });

  measurements.general = {
    dbMode: status.dbMode,
    featuresEffective: { ...status.features },
    expectedFeatures,
    externalFetches: null,
    publicHistoryEntries: null,
    externalFetchesObservation: measurements.externalFetchesObservation,
    publicHistoryObservation: measurements.publicHistoryObservation,
  };
  return measurements.general;
}

// ---------------------------------------------------------------------------
// Scenario: verify-run1/main and verify-run2/main
// ---------------------------------------------------------------------------

async function runVerifyMainScenario(ctx) {
  const config = ctx.config;
  const measurements = ctx.measurements;
  const win = fixedWindowIso(ctx);

  await runStep(ctx, "verify-join-bots", async () => {
    const b1 = await joinBot(ctx, config.bot1);
    const b2 = await joinBot(ctx, config.bot2);
    return {
      bot1: b1.username, bot2: b2.username,
      bot1SocketSessionId: b1.session.socketSessionId,
      bot2SocketSessionId: b2.session.socketSessionId,
    };
  });
  const handle1 = ctx.bots.get(config.bot1);
  const handle2 = ctx.bots.get(config.bot2);

  let preSnapshot = null;
  await runStep(ctx, "verify-premeasure", async () => {
    const runtime = await runtimeState(ctx);
    assertCoreFlagsFalse(runtime.flags, "runtime-state");
    assert(runtime.gatePhase === "main", `gatePhase=${runtime.gatePhase}, want main`);
    preSnapshot = await coreBusinessSnapshot(ctx);
    measurements.preSnapshot = preSnapshot;
    assert(preSnapshot.players[config.bot1]?.balance?.apiOk === true,
      `premeasure bot1 balance apiOk must be true: ${JSON.stringify(preSnapshot.players[config.bot1])}`);
    assert(preSnapshot.players[config.bot1].balance.amountMinor === 0,
      `initial balance fugubot1=${preSnapshot.players[config.bot1].balance.amountMinor}, want 0`);
    assert(preSnapshot.players[config.bot2].balance.amountMinor === 0,
      `initial balance fugubot2=${preSnapshot.players[config.bot2].balance.amountMinor}, want 0`);
    assert(preSnapshot.players[config.bot1].trader?.blocksUnlocked === false,
      "premeasure: blocks trader must start locked");
    assert(preSnapshot.players[config.bot1].mailbox?.count === 0,
      `initial AVAILABLE mailbox=${preSnapshot.players[config.bot1].mailbox?.count}, want 0`);
    const mailbox = await myMailbox(ctx, handle1);
    assert(mailbox.count === 0 && mailbox.observedStatusScope === "AVAILABLE_ONLY",
      `my-mailbox premeasure count=${mailbox.count}`);
    const tokens = await myTokenStatus(ctx, handle1);
    assert(tokens.none && tokens.orders.length === 0, "premeasure: existing orders must be 0");
    // Non-OP live-bot denials (single-machine evidence only; quadrant proof is unit-level).
    for (const [handle, name] of [[handle1, config.bot1], [handle2, config.bot2]]) {
      const s = await botCommand(ctx, handle, "/tv admin status", {
        timeoutMs: 15_000, until: (ls) => ls.some((l) => l.includes("tv admin")) });
      assert(s.join(" | ").includes("tv admin: permission denied"), `${name} /tv admin status not denied`);
      const f = await botCommand(ctx, handle, `/tv verify fund ${name} ${config.outerRunId} ${config.stage}`, {
        timeoutMs: 15_000, until: (ls) => ls.some((l) => l.includes("tv verify fund:")) });
      assert(f.join(" | ").includes("console-only command"), `${name} fund must be console-only`);
      const p = await botCommand(ctx, handle, "/tv admin prepare-shutdown", {
        timeoutMs: 15_000, until: (ls) => ls.some((l) => l.includes("prepare-shutdown")) });
      assert(p.join(" | ").includes("console-only command"), `${name} prepare-shutdown must be console-only`);
    }
    return { initialBalanceMinor: 0, initialOrders: 0, initialMailboxAvailable: 0, traderLocked: true };
  });

  await runStep(ctx, "verify-fund-and-retries", async () => {
    async function fundOnce(cmd) {
      const { lines } = await consoleCommand(ctx, cmd, {
        timeoutMs: 25_000,
        until: (t) => t.includes("tv verify fund:"),
      });
      return lines.filter((l) => l.includes("tv verify fund:")).join(" | ");
    }
    const first = await fundOnce(`tv verify fund ${config.bot1} ${config.outerRunId} ${config.stage}`);
    assert(first.includes("state=FUND_COMMITTED"), `fund must commit: ${first}`);
    const afterFund = await coreBusinessSnapshot(ctx);
    assert(afterFund.players[config.bot1].balance.amountMinor === 5_500_000,
      `balance after fund=${afterFund.players[config.bot1].balance.amountMinor}, want 5500000 (55,000.00 C)`);
    // Fresh-snapshot verification only: snapshotDiag is a cached observation
    // and must never judge the just-committed fund counters.
    assert(afterFund.persistedCasReservations.fund === "1",
      `persistedCasReservations.fund=${afterFund.persistedCasReservations.fund}, want 1`);
    assert(afterFund.bootApiInvocations.fund === "1",
      `bootApiInvocations.fund=${afterFund.bootApiInvocations.fund}, want 1`);
    const sameKey = await fundOnce(`tv verify fund ${config.bot1} ${config.outerRunId} ${config.stage}`);
    assert(sameKey.includes("rejected singleton"), `same-key retry must hit singleton entry: ${sameKey}`);
    const counters2 = await coreBusinessSnapshot(ctx);
    assert(counters2.players[config.bot1].balance.amountMinor === 5_500_000,
      "same-key retry changed balance (must be +0)");
    assert(mapsEqual(afterFund.persistedCasReservations, counters2.persistedCasReservations)
      && mapsEqual(afterFund.bootApiInvocations, counters2.bootApiInvocations),
      "same-key retry changed CAS/API counters (must be +0)");
    const otherKey = await fundOnce(
      `tv verify fund ${config.bot1} ${config.outerRunId}-retry ${otherFundStage(config.stage)}`);
    assert(otherKey.includes("rejected singleton"), `other-key retry must hit singleton entry: ${otherKey}`);
    const counters3 = await coreBusinessSnapshot(ctx);
    assert(counters3.players[config.bot1].balance.amountMinor === 5_500_000,
      "other-key retry changed balance (must be +0)");
    assert(mapsEqual(afterFund.persistedCasReservations, counters3.persistedCasReservations)
      && mapsEqual(afterFund.bootApiInvocations, counters3.bootApiInvocations),
      "other-key retry changed CAS/API counters (must be +0)");
    measurements.fund = {
      amountMinor: 5_500_000,
      balanceAfterMinor: afterFund.players[config.bot1].balance.amountMinor,
      persistedCasAfterFund: afterFund.persistedCasReservations,
      bootApiAfterFund: afterFund.bootApiInvocations,
      sameKeyRetry: sameKey,
      otherKeyRetry: otherKey,
    };
    return measurements.fund;
  });

  await runStep(ctx, "verify-locked-refusal", async () => {
    const spec = TV_SKUS.small;
    const quoteLines = await botCommand(ctx, handle1, `/tv verify quote ${spec.skuId}`, {
      timeoutMs: 20_000,
      until: (ls) => ls.some((l) => l.includes("tv verify quote:")),
    });
    const joined = quoteLines.join(" | ");
    let refusedAt = "quote";
    if (joined.includes("quoteId=")) {
      const quoteId = parseKeyValues(quoteLines.find((l) => l.includes("quoteId="))).quoteId;
      const buyLines = await botCommand(ctx, handle1, `/tv verify buy ${spec.skuId} ${quoteId}`, {
        timeoutMs: 20_000,
        until: (ls) => ls.some((l) => l.includes("tv verify buy:")),
      });
      assert(!buyLines.join(" | ").includes("accepted"),
        `locked-trader buy must be refused: ${buyLines.join(" | ")}`);
      refusedAt = "buy";
    } else {
      assert(joined.includes("rejected"), `locked quote must be rejected: ${joined}`);
    }
    const snap = await coreBusinessSnapshot(ctx);
    assert(snap.players[config.bot1].balance.amountMinor === 5_500_000,
      `locked refusal changed balance: ${snap.players[config.bot1].balance.amountMinor}`);
    measurements.lockedRefusal = { refusedAt, balanceUnchangedMinor: 5_500_000 };
    return measurements.lockedRefusal;
  });

  await runStep(ctx, "verify-unlock-blocks", async () => {
    const reply = await ctx.rcon.command(`fuguvillager unlock ${config.bot1} blocks b234b-gate3`, 15_000);
    const snap = await coreBusinessSnapshot(ctx);
    assert(snap.players[config.bot1].trader?.blocksUnlocked === true,
      `blocks must be unlocked after fuguvillager unlock: ${JSON.stringify(snap.players[config.bot1].trader)}`);
    measurements.unlock = { reply: String(reply ?? "").slice(0, 200), blocksUnlocked: true };
    return measurements.unlock;
  });

  const purchases = [];
  await runStep(ctx, "verify-buy-three-sizes", async () => {
    purchases.push(await buySku(ctx, handle1, "small", { foreignProbeHandle: handle2 }));
    purchases.push(await buySku(ctx, handle1, "wide"));
    purchases.push(await buySku(ctx, handle1, "theater"));
    const tokens = purchases.map((p) => p.token);
    assert(new Set(tokens).size === tokens.length, `issued tokens must be unique: ${tokens.join(",")}`);
    // Other-player non-disclosure against a real order id.
    const realOrder = await botCommand(ctx, handle2, `/tv verify order ${purchases[0].orderId}`, {
      timeoutMs: 15_000, until: (ls) => ls.some((l) => l.includes("tv verify order:")) });
    const fakeOrder = await botCommand(ctx, handle2, "/tv verify order tv-order-does-not-exist", {
      timeoutMs: 15_000, until: (ls) => ls.some((l) => l.includes("tv verify order:")) });
    assert(realOrder.join(" | ").includes("tv verify order: not found"),
      `foreign real orderId must be indistinguishable: ${realOrder.join(" | ")}`);
    assert(fakeOrder.join(" | ").includes("tv verify order: not found"),
      `fake orderId must read not found: ${fakeOrder.join(" | ")}`);
    const foreignTokens = await myTokenStatus(ctx, handle2);
    assert(foreignTokens.none, "fugubot2 must see none of fugubot1 token states");
    measurements.purchases = purchases;
    measurements.otherPlayerDisclosure = {
      foreignBuyRejected: purchases[0].foreignBuyRejected,
      realOrderMaskedAsNotFound: true,
      fakeOrderNotFound: true,
      foreignTokenStatusNone: true,
    };
    return { count: purchases.length, orderIds: purchases.map((p) => p.orderId) };
  });

  measurements.plotBuild = await runStep(ctx, "verify-build-plots", () => buildPlots(ctx));

  const cycleResults = [];
  await runStep(ctx, "verify-plot-cycles", async () => {
    for (let i = 1; i <= PLOT_COUNT; i += 1) {
      const plot = plotDef(i);
      for (let cycle = 1; cycle <= PLOT_CYCLES; cycle += 1) {
        ctx.budget.check(`cycle:${plot.id}:${cycle}`);
        const placed = await placeTvItem(ctx, handle1, plot, plot.skuKey);
        const isFullTest = plot.id === "P16" && cycle === 2;
        // The pickup return is re-issued under a fresh token (see tracker
        // header): after the claim, extract that newest token from the
        // inventory set difference and make it the tracked latest for the SKU.
        let returnToken = null;
        if (isFullTest) {
          const full = await runFullInventoryPickup(ctx, handle1, plot, placed.tvId, plot.skuKey);
          returnToken = full?.returnToken ?? null;
        } else {
          await pickupTv(ctx, handle1, placed.tvId);
          const mailbox = await myMailbox(ctx, handle1);
          assert(mailbox.count === 1, `${plot.id} cycle ${cycle}: pickup mailbox count=${mailbox.count}, want 1`);
          const beforeClaimTokens = tvItemInfos(handle1.bot)
            .filter((i) => i.skuKey === plot.skuKey).map((i) => i.token);
          await claimMailbox(ctx, handle1);
          returnToken = extractNewlyClaimedToken(plot.skuKey, beforeClaimTokens,
            tvItemInfos(handle1.bot).filter((i) => i.skuKey === plot.skuKey).map((i) => i.token));
          noteTokenIssued(ensureTokenTracker(ctx), plot.skuKey, returnToken);
        }
        assert(typeof placed.itemToken === "string" && placed.itemToken.length > 0,
          `${plot.id} cycle ${cycle}: placed itemToken missing`);
        assert(typeof returnToken === "string" && returnToken.length > 0 && returnToken !== placed.itemToken,
          `${plot.id} cycle ${cycle}: return token must be newly issued (return=${returnToken} placed=${placed.itemToken})`);
        cycleResults.push({
          plot: plot.id, cycle, tvId: placed.tvId, skuKey: plot.skuKey,
          itemToken: placed.itemToken, placementToken: placed.itemToken, returnToken,
          fullTest: isFullTest,
        });
      }
    }
    measurements.cycles = cycleResults;
    measurements.tokenTrackerAfterCycles = tokenTrackerSnapshot(ensureTokenTracker(ctx));
    return { cyclesCompleted: cycleResults.length };
  });

  await runStep(ctx, "verify-pre-fourth-checks", async () => {
    const listed = await listTvIds(ctx, handle1);
    assert(listed.ids.length === 0, `installed must be 0 before 4th purchase, got ${listed.ids.length}`);
    const mailbox = await myMailbox(ctx, handle1);
    assert(mailbox.count === 0, `mailbox AVAILABLE must be 0, got ${mailbox.count}`);
    assert(cobbleSlots(handle1.bot) === 0, `filler cobblestone must be 0, got ${cobbleSlots(handle1.bot)} slots`);
    const infos = tvItemInfos(handle1.bot);
    assert(infos.length === 3, `eligible hand items=${infos.length}, want 3 (one per size)`);
    for (const key of ["small", "wide", "theater"]) {
      assert(countSku(handle1.bot, key) === 1, `hand ${key} count != 1`);
    }
    // Latest-token reconciliation: small/theater have been through 16 pickup
    // cycles each, so their held tokens are the latest RETURN tokens minted
    // by TvFurnitureManager per pickup, not the purchase tokens. Wide was
    // never cycled, so its held token is still the purchase token. The
    // tracker (updated on every claim) must match inventory exactly.
    const tracker = ensureTokenTracker(ctx);
    for (const skuKey of ["small", "wide", "theater"]) {
      assertHeldTokensMatch(tracker, skuKey,
        infos.filter((i) => i.skuKey === skuKey).map((i) => i.token), "pre-fourth");
    }
    assert(freeSlots(handle1.bot) === 33, `free inventory slots=${freeSlots(handle1.bot)}, want 33`);
    measurements.preFourth = {
      installed: 0, mailboxAvailable: 0, fillerSlots: 0,
      handItems: infos.map((i) => ({ skuKey: i.skuKey, token: i.token })),
      tokenTracking: tokenTrackerSnapshot(tracker),
      freeSlots: 33,
    };
    return measurements.preFourth;
  });

  let finalTvIds = [];
  await runStep(ctx, "verify-fourth-buy-and-limit", async () => {
    const tracker = ensureTokenTracker(ctx);
    const smallTokensBeforeFourth = heldTokensOf(tracker, "small");
    const extra = await buySku(ctx, handle1, "small");
    purchases.push(extra);
    // The fourth purchase token must be a NEW small token (set difference in
    // buySku), distinct from the currently held latest return token. After
    // this purchase the hand holds TWO small tokens: that latest return
    // token plus the fourth purchase token (buySku noted the issue).
    assert(extra.token && !smallTokensBeforeFourth.includes(extra.token),
      `fourth small token ${extra.token} must differ from currently held small tokens ${smallTokensBeforeFourth.join(",")}`);
    const heldSmallTokens = heldTokensOf(tracker, "small");
    assertHeldTokensMatch(tracker, "small",
      tvItemInfos(handle1.bot).filter((i) => i.skuKey === "small").map((i) => i.token),
      "verify-fourth-buy-and-limit");
    assert(heldSmallTokens.length === 2 && heldSmallTokens.includes(extra.token),
      `held small tokens after 4th purchase=${heldSmallTokens.join(",")}, want latest return + fourth purchase`);
    let snap = await coreBusinessSnapshot(ctx);
    assert(snap.players[config.bot1].balance.amountMinor === 0,
      `balance after 4th purchase=${snap.players[config.bot1].balance.amountMinor}, want 0`);
    const p01 = await placeTvItem(ctx, handle1, plotDef(1), "small");
    const p02 = await placeTvItem(ctx, handle1, plotDef(2), "wide");
    const p09 = await placeTvItem(ctx, handle1, plotDef(9), "theater");
    finalTvIds = [p01.tvId, p02.tvId, p09.tvId];
    // Caller-side itemToken reconciliation against the CURRENTLY HELD token
    // set: P01's small token is one of {latest return token, fourth purchase
    // token}; wide's token is its (never cycled) purchase token, still the
    // tracked latest; theater's token is the latest return token from the
    // P16 cycle-2 claim, not its purchase token.
    assert(heldSmallTokens.includes(p01.itemToken),
      `P01 small itemToken ${p01.itemToken} not in currently held small tokens ${heldSmallTokens.join(",")}`);
    assert(p02.itemToken === latestTokenOf(tracker, "wide"),
      `P02 wide itemToken ${p02.itemToken} != latest wide token ${latestTokenOf(tracker, "wide")}`);
    assert(p09.itemToken === latestTokenOf(tracker, "theater"),
      `P09 theater itemToken ${p09.itemToken} != latest theater token ${latestTokenOf(tracker, "theater")} (last return claim, not purchase)`);
    const refused = await placeTvItem(ctx, handle1, plotDef(3), "small", { expectRefusal: true });
    assert(refused.refused === true, "4th simultaneous placement must be refused by max-3");
    const remainingHeldSmall = heldTokensOf(tracker, "small");
    assert(remainingHeldSmall.length === 1,
      `remaining held small tokens=${remainingHeldSmall.join(",")}, want exactly 1 after the P01 placement consumed one`);
    const remainingSmallToken = remainingHeldSmall[0];
    assert(heldSmallTokens.includes(remainingSmallToken) && remainingSmallToken !== p01.itemToken,
      `remaining small token ${remainingSmallToken} must be the held small token not placed at P01`);
    assert(refused.itemToken === remainingSmallToken,
      `refused placement itemToken ${refused.itemToken} != remaining held small token ${remainingSmallToken}`);
    measurements.finalPlacement = {
      p01SmallTvId: p01.tvId, p02WideTvId: p02.tvId, p09TheaterTvId: p09.tvId,
      p01ItemToken: p01.itemToken, p02ItemToken: p02.itemToken, p09ItemToken: p09.itemToken,
      refusedItemToken: refused.itemToken,
      heldSmallTokensBeforePlacements: heldSmallTokens,
      tokenTrackingAfterPlacements: tokenTrackerSnapshot(tracker),
      fourthRefusedUnconsumed: true, balanceMinor: 0,
    };
    return measurements.finalPlacement;
  });

  const expected = computeExpectationTable();
  await runStep(ctx, "verify-expectation-table", async () => {
    const listed = await listTvIds(ctx, handle1);
    assert(listed.ids.length === 3, `installed=${listed.ids.length}, want 3`);
    const mailbox = await myMailbox(ctx, handle1);
    assert(mailbox.count === 0, `terminal mailbox=${mailbox.count}, want 0`);
    const table = {
      purchases: ctx.counters.purchases,
      returns: ctx.counters.returns,
      issued: ctx.counters.purchases + ctx.counters.returns,
      consumed: ctx.counters.placed,
      unspent: tvItemInfos(handle1.bot).length,
      installed: listed.ids.length,
      mailboxAvailable: mailbox.count,
      balanceMinorAtScale2: (await coreBusinessSnapshot(ctx)).players[config.bot1].balance.amountMinor,
      fullRefusals: ctx.counters.fullRefusals,
      expected,
    };
    assert(table.purchases === 4 && table.returns === 32 && table.issued === 36,
      `issued term mismatch: ${JSON.stringify(table)}`);
    assert(table.consumed === 35 && table.unspent === 1 && table.consumed + table.unspent === 36,
      `consumption term mismatch: ${JSON.stringify(table)}`);
    assert(table.installed === 3 && table.balanceMinorAtScale2 === 0 && table.fullRefusals === 1,
      `terminal term mismatch: ${JSON.stringify(table)}`);
    measurements.expectationTable = table;
    return { purchases: 4, returns: 32, issued: 36, consumed: 35, unspent: 1, installed: 3, mailbox: 0, balanceMinor: 0 };
  });

  measurements.wire = await runStep(ctx, "verify-wire-scenarios",
    () => runWireScenarios(ctx, handle1, handle2, finalTvIds[0]));

  await runStep(ctx, "verify-final-diag", async () => {
    const snapDiag = await snapshotDiag(ctx);
    assert(snapDiag.unresolvedCoreCallsRemaining === "0",
      `unresolvedCoreCallsRemaining=${snapDiag.unresolvedCoreCallsRemaining}`);
    const trade = await consoleCommand(ctx,
      `tv verify admin-diag trade-volume ${win.fromMs} ${win.toMs}`, {
        timeoutMs: 20_000,
        until: (t) => t.includes("tv verify admin-diag trade-volume: apiOk="),
      });
    const tradeLine = trade.lines.find((l) => l.includes("trade-volume:"));
    assert(tradeLine && tradeLine.includes("apiOk=true"), `trade-volume must be apiOk=true: ${tradeLine}`);
    const amounts = [...tradeLine.matchAll(/ ([^=\s]+)=(-?\d+)/g)].map((m) => Number(m[2]));
    assert(amounts.every((n) => n === 0), `fixed-window trade volume must be 0: ${tradeLine}`);
    const business = await coreBusinessSnapshot(ctx);
    assert(business.players[config.bot1].balance.apiOk === true
      && business.players[config.bot1].balance.amountMinor === 0, "final bot1 balance must be 0");
    assert(business.players[config.bot2].balance.amountMinor === 0, "final bot2 balance must be 0");
    assert(business.players[config.bot1].mailbox.count === 0
      && business.players[config.bot2].mailbox.count === 0, "final AVAILABLE mailbox must be 0/0");
    assert(business.trade?.apiOk === true, "final core snapshot trade apiOk must be true");
    measurements.finalDiag = { snapshot: snapDiag, tradeLine, coreBusinessSnapshot: business };
    return { tradeVolumeZero: true, unresolvedCoreCallsRemaining: 0 };
  });

  measurements.coreBusinessSnapshotFinal = measurements.finalDiag.coreBusinessSnapshot;
  return measurements;
}

async function runFullInventoryPickup(ctx, handle, plot, tvId, skuKey) {
  // P16 cycle-2 full-inventory refusal: 34 cobblestone stacks fill the two
  // remaining slots beside the two held TV items (36/36 occupied).
  for (let attempt = 0; attempt < 40 && occupiedSlots(handle.bot) < 36; attempt += 1) {
    ctx.budget.check("full:give-cobblestone");
    await ctx.rcon.command(`give ${handle.username} minecraft:cobblestone 64`, 10_000);
    await sleep(150);
  }
  const occupiedFull = occupiedSlots(handle.bot);
  const cobbleFull = cobbleSlots(handle.bot);
  assert(occupiedFull === 36, `full inventory occupied=${occupiedFull}, want 36/36`);
  assert(cobbleFull === 34, `cobblestone slots=${cobbleFull}, want 34 beside 2 held TV items`);
  await pickupTv(ctx, handle, tvId, { expectRefusal: true });
  ctx.counters.fullRefusals += 1;
  const mailboxAfterRefusal = await myMailbox(ctx, handle);
  assert(mailboxAfterRefusal.count === 0, "full refusal must not create mailbox mail");
  const stillInstalled = await listTvIds(ctx, handle);
  assert(stillInstalled.ids.includes(tvId), "full refusal must preserve the installation");
  const cobbleItem = handle.bot.inventory.items().find((i) => i.name === "cobblestone");
  assert(cobbleItem, "no cobblestone stack to evacuate");
  await handle.bot.tossStack(cobbleItem);
  const deadline = Date.now() + 10_000;
  while (Date.now() < deadline && occupiedSlots(handle.bot) !== 35) await sleep(150);
  assert(occupiedSlots(handle.bot) === 35,
    `after evacuating one stack occupied=${occupiedSlots(handle.bot)}, want 35/36`);
  await pickupTv(ctx, handle, tvId);
  const mailbox = await myMailbox(ctx, handle);
  assert(mailbox.count === 1, `post-evacuation pickup mailbox=${mailbox.count}, want 1`);
  const beforeClaimTokens = tvItemInfos(handle.bot)
    .filter((i) => i.skuKey === skuKey).map((i) => i.token);
  await claimMailbox(ctx, handle);
  assert(occupiedSlots(handle.bot) === 36,
    `after final claim occupied=${occupiedSlots(handle.bot)}, want 36/36 (3 TV + 33 filler)`);
  assert(countSku(handle.bot, skuKey) >= 1, "returned TV item missing after final claim");
  // Same fresh-return-token rule as the other cycles: extract by set
  // difference and record it as the tracked latest for this SKU.
  const returnToken = extractNewlyClaimedToken(skuKey, beforeClaimTokens,
    tvItemInfos(handle.bot).filter((i) => i.skuKey === skuKey).map((i) => i.token));
  noteTokenIssued(ensureTokenTracker(ctx), skuKey, returnToken);
  await ctx.rcon.command(`clear ${handle.username} minecraft:cobblestone`, 10_000);
  const clearDeadline = Date.now() + 10_000;
  while (Date.now() < clearDeadline && cobbleSlots(handle.bot) !== 0) await sleep(150);
  assert(cobbleSlots(handle.bot) === 0, "filler evacuation via clear failed");
  ctx.measurements.fullInventoryTest = {
    plot: plot.id, occupiedFull, cobbleSlotsFull: cobbleFull,
    refusalNonDestructive: true, occupiedAfterEvacuation: 35,
    occupiedAfterFinalClaim: 36, fillerCleared: true, returnToken,
  };
  return { returnToken };
}

// ---------------------------------------------------------------------------
// Wire scenarios on the finally installed SMALL TV (P01 stand plot)
// ---------------------------------------------------------------------------

async function subscribeWire(ctx, handle, tvId, { previousSubscriptionGeneration, watchAlong }) {
  const since = handle.frames.length;
  const requestId = crypto.randomUUID();
  sendTvAction(handle, {
    kind: "subscribe", tvId, requestId, previousSubscriptionGeneration, watchAlong,
  });
  const frame = await waitForFrame(ctx, handle,
    (f) => f.magic === "FTV1" && f.payload.subscribeRequestIdOrEmpty === requestId,
    { timeoutMs: 15_000, label: `initial FTV1 subscribe ${requestId}`, sinceIndex: since });
  const p = frame.payload;
  assert(p.subscriptionGeneration === previousSubscriptionGeneration + 1,
    `subGen ${p.subscriptionGeneration} != previous+1 (${previousSubscriptionGeneration + 1})`);
  assert(p.tvId === tvId, "initial FTV1 tvId mismatch");
  assert(typeof p.connectionId === "string" && p.connectionId.length > 0, "initial FTV1 connectionId empty");
  handle.subGen = p.subscriptionGeneration;
  handle.lastConfirmedSubGen = p.subscriptionGeneration;
  handle.connectionId = p.connectionId;
  return p;
}

async function wirePlayback(ctx, handle, tvId, command, { explicitSeekSeq = 0, targetVideoPosMs = 0, playbackRate = 1, skipRefresh = false } = {}) {
  const fresh = skipRefresh ? null : await refreshState(ctx, handle, tvId);
  const requestId = crypto.randomUUID();
  const since = handle.frames.length;
  sendTvAction(handle, {
    kind: "playback",
    tvId,
    requestId,
    ...expectedTuple(handle),
    command,
    explicitSeekSeq,
    targetVideoPosMs,
    playbackRate,
  });
  const result = await waitResult(ctx, handle, requestId, { sinceIndex: since });
  return { result, fresh, requestId };
}

async function runWireScenarios(ctx, handle1, handle2, tvId) {
  const out = { tvId, steps: [] };
  const note = (name, detail) => out.steps.push({ name, ...detail });
  attachWire(ctx, handle1);
  attachWire(ctx, handle2);
  await sleep(400);
  async function setModeWire(mode) {
    await refreshState(ctx, handle1, tvId);
    const tuple = expectedTuple(handle1);
    const requestId = crypto.randomUUID();
    const since = handle1.frames.length;
    sendTvAction(handle1, {
      kind: "set_permission_mode", tvId, requestId,
      expectedSubscriptionGeneration: tuple.expectedSubscriptionGeneration,
      expectedTimelineGeneration: tuple.expectedTimelineGeneration,
      expectedStateRevision: tuple.expectedStateRevision,
      permissionMode: mode,
    });
    return waitResult(ctx, handle1, requestId, { sinceIndex: since });
  }

  const plot = plotDef(1);
  await teleportFacing(ctx, handle1, plot.standPoint, {
    x: plot.clicked.x + 0.5, y: plot.clicked.y + 0.5, z: plot.clicked.z + 0.5,
  });

  const initial = await subscribeWire(ctx, handle1, tvId, {
    previousSubscriptionGeneration: 0, watchAlong: false,
  });
  note("subscribe-near", {
    connectionId: initial.connectionId,
    subscriptionGeneration: initial.subscriptionGeneration,
    timelineGeneration: initial.timelineGeneration,
    stateRevision: initial.stateRevision,
    queueRevision: initial.queueRevision,
  });

  // FTQ1 page query (real wire bytes, strict decode in the frame listener).
  {
    const since = handle1.frames.length;
    const requestId = crypto.randomUUID();
    sendTvAction(handle1, {
      kind: "query_queue_page", tvId, requestId,
      expectedSubscriptionGeneration: handle1.subGen, pageIndex: 0,
    });
    const frame = await waitForFrame(ctx, handle1, (f) => f.magic === "FTQ1",
      { timeoutMs: 15_000, label: "FTQ1 queue page", sinceIndex: since });
    const queueDetail = assertQueuePageConsistency(frame.payload, {
      tvId, connectionId: handle1.connectionId, subscriptionGeneration: handle1.subGen,
      queueRevision: initial.queueRevision, queueLength: initial.queueLength,
    });
    assert(frame.payload.pageIndex === 0, "FTQ1 pageIndex must be 0");
    // Initial FTQ1 makes no fixture claim (the queue may legitimately be
    // empty here, which would make an every() check vacuous); the fixture
    // claim for the initial state is carried by FTH1 below, and FTQ1 is
    // re-queried with a non-empty fixture assertion after enqueue.
    if (initial.queueLength === 0) {
      assert(frame.payload.items.length === 0 && frame.payload.totalCount === 0,
        `initial FTQ1 must mirror the empty queue snapshot: ${JSON.stringify(frame.payload)}`);
    }
    note("query-queue-page-FTQ1", { ...queueDetail, shelfConsistent: true, initialQueueLength: initial.queueLength });
  }

  // FTH1 home query must surface the approved fixture in real wire bytes.
  {
    const since = handle1.frames.length;
    const requestId = crypto.randomUUID();
    sendTvAction(handle1, {
      kind: "query_home_page", tvId, requestId,
      expectedSubscriptionGeneration: handle1.subGen, shelfId: "home",
      queryOrEmpty: "", pageIndex: 0,
    });
    const frame = await waitForFrame(ctx, handle1, (f) => f.magic === "FTH1",
      { timeoutMs: 15_000, label: "FTH1 home page", sinceIndex: since });
    const homeDetail = assertHomePageConsistency(frame.payload, {
      tvId, connectionId: handle1.connectionId, subscriptionGeneration: handle1.subGen,
      shelfId: "home", shelfTitle: "", queryOrEmpty: "",
    });
    assert(frame.payload.pageIndex === 0, "FTH1 pageIndex must be 0");
    assert(frame.payload.shelfId === "home", `FTH1 shelfId=${frame.payload.shelfId}, want home`);
    assert(frame.payload.shelfTitle === "", `FTH1 shelfTitle=${JSON.stringify(frame.payload.shelfTitle)}, want "" (real server value)`);
    const ids = frame.payload.items.map((i) => i.normalizedId);
    assert(ids.includes(FIXTURE_MEDIA_ID),
      `FTH1 items must include ${FIXTURE_MEDIA_ID}: ${JSON.stringify(ids)}`);
    const fixtureItem = frame.payload.items.find((i) => i.normalizedId === FIXTURE_MEDIA_ID);
    assert(fixtureItem.durationSec === 10 && fixtureItem.seekability === "SEEKABLE"
      && fixtureItem.accessStatus === "VERIFIED_PUBLIC" && fixtureItem.liveHint === false,
      `FTH1 fixture item mismatch: ${JSON.stringify(fixtureItem)}`);
    note("query-home-page-FTH1", { items: ids, ...homeDetail });
  }

  // FTK1 clock ping/pong correlation.
  {
    const since = handle1.frames.length;
    const pingId = crypto.randomUUID();
    const nowMono = Date.now();
    sendClockPing(handle1, {
      pingId, subscriptionGeneration: handle1.subGen,
      clientSendMonoMs: nowMono, serverEpochMs: 0, expiresAtEpochMs: nowMono + 30_000,
    });
    const frame = await waitForFrame(ctx, handle1,
      (f) => f.magic === "FTK1" && f.payload.pingId === pingId,
      { timeoutMs: 15_000, label: "FTK1 pong", sinceIndex: since });
    assert(frame.payload.subscriptionGeneration === handle1.subGen, "FTK1 pong subGen mismatch");
    note("clock-ping-pong-FTK1", { pingId, subscriptionGeneration: frame.payload.subscriptionGeneration });
  }

  // Queue: one fixture by command, one by FTC1 wire Enqueue.
  {
    const lines = await botCommand(ctx, handle1, `/tv queue add ${FIXTURE_MEDIA_ID}`, {
      timeoutMs: 15_000, until: (ls) => ls.some((l) => l.includes("tv queue add:")) });
    assert(lines.join(" | ").includes("tv queue add: accepted"),
      `command queue add must accept: ${lines.join(" | ")}`);
    const fresh = await refreshState(ctx, handle1, tvId);
    assert(fresh.queueLength === 1, `queueLength after command add=${fresh.queueLength}, want 1`);
    const requestId = crypto.randomUUID();
    const since = handle1.frames.length;
    sendTvAction(handle1, {
      kind: "queue_enqueue", tvId, requestId, ...expectedTuple(handle1),
      serviceCandidate: "DIRECT_MEDIA", normalizedId: FIXTURE_MEDIA_ID, titleHintOrEmpty: "",
    });
    const result = await waitResult(ctx, handle1, requestId, { sinceIndex: since });
    assert(result.accepted === true, `wire enqueue must accept: ${JSON.stringify(result)}`);
    const after = await refreshState(ctx, handle1, tvId);
    assert(after.queueLength === 2 && after.queueRevision === fresh.queueRevision + 1,
      `wire enqueue queue state mismatch: ${JSON.stringify({ q: after.queueLength, qr: after.queueRevision })}`);
    note("enqueue-command-and-wire", { queueLength: after.queueLength, queueRevision: after.queueRevision });
    // Non-vacuous FTQ1 fixture re-query after enqueue: the page must be
    // non-empty, mirror the after-enqueue snapshot, and contain only the
    // approved fixture items (length is asserted before the every() check).
    const pageSince = handle1.frames.length;
    const pageRequestId = crypto.randomUUID();
    sendTvAction(handle1, {
      kind: "query_queue_page", tvId, requestId: pageRequestId,
      expectedSubscriptionGeneration: handle1.subGen, pageIndex: 0,
    });
    const pageFrame = await waitForFrame(ctx, handle1, (f) => f.magic === "FTQ1",
      { timeoutMs: 15_000, label: "FTQ1 queue page after enqueue", sinceIndex: pageSince });
    const pageDetail = assertQueuePageConsistency(pageFrame.payload, {
      tvId, connectionId: handle1.connectionId, subscriptionGeneration: handle1.subGen,
      queueRevision: after.queueRevision, queueLength: after.queueLength,
    });
    assert(pageFrame.payload.pageIndex === 0, "FTQ1 after-enqueue pageIndex must be 0");
    assert(pageFrame.payload.items.length === 2 && pageFrame.payload.totalCount === 2,
      `FTQ1 after enqueue must carry 2 items: ${JSON.stringify(pageFrame.payload.items.map((i) => i.normalizedId))}`);
    assert(pageFrame.payload.items.every((it) => it.normalizedId === FIXTURE_MEDIA_ID),
      `FTQ1 after-enqueue items must be the approved fixture: ${JSON.stringify(pageFrame.payload.items.map((i) => i.normalizedId))}`);
    note("query-queue-page-FTQ1-after-enqueue", { ...pageDetail, fixtureItems: pageFrame.payload.items.map((i) => i.normalizedId) });
  }

  // Explicit play by command, then bot2 near-subscribe sync comparison.
  {
    const lines = await botCommand(ctx, handle1, `/tv play ${FIXTURE_MEDIA_ID}`, {
      timeoutMs: 15_000, until: (ls) => ls.some((l) => l.includes("tv: ")) });
    assert(lines.join(" | ").includes("tv: accepted"), `explicit play must accept: ${lines.join(" | ")}`);
    // OWNER_ONLY viewing is owner/admin-only in the implemented permission
    // matrix, so the non-owner mid-join subscribe must run under EVERYONE;
    // restore OWNER_ONLY before the PLAY denial check below.
    const toEveryone = await setModeWire("EVERYONE");
    assert(toEveryone.accepted === true, `set EVERYONE for mid-join subscribe must accept: ${JSON.stringify(toEveryone)}`);
    await teleportFacing(ctx, handle2, plot.standPoint, {
      x: plot.clicked.x + 0.5, y: plot.clicked.y + 0.5, z: plot.clicked.z + 0.5,
    });
    const b2Initial = await subscribeWire(ctx, handle2, tvId, {
      previousSubscriptionGeneration: 0, watchAlong: false,
    });
    const b1Latest = await refreshState(ctx, handle1, tvId);
    assert(b2Initial.timelineGeneration === b1Latest.timelineGeneration
      && b2Initial.stateRevision === b1Latest.stateRevision
      && b2Initial.queueRevision === b1Latest.queueRevision,
      `bot2 mid-join snapshot must converge: b2=${JSON.stringify({
        t: b2Initial.timelineGeneration, s: b2Initial.stateRevision, q: b2Initial.queueRevision })} b1=${JSON.stringify({
        t: b1Latest.timelineGeneration, s: b1Latest.stateRevision, q: b1Latest.queueRevision })}`);
    assert(b2Initial.currentMedia?.normalizedId === FIXTURE_MEDIA_ID
      && b2Initial.currentMedia?.durationSec === 10
      && b2Initial.currentMedia?.seekability === "SEEKABLE",
      `fixture anchor mismatch: ${JSON.stringify(b2Initial.currentMedia)}`);
    note("two-person-sync-midjoin", {
      bot1: { s: b1Latest.stateRevision, q: b1Latest.queueRevision },
      bot2: { s: b2Initial.stateRevision, q: b2Initial.queueRevision },
      currentMedia: b2Initial.currentMedia.normalizedId,
    });
    const restoredOwnerOnly = await setModeWire("OWNER_ONLY");
    assert(restoredOwnerOnly.accepted === true, `restore OWNER_ONLY must accept: ${JSON.stringify(restoredOwnerOnly)}`);
    // Design section 5.1/471 + S5: restoring OWNER_ONLY revokes bot2's
    // viewing right, so its subscription is invalidated server-side and no
    // further frames are delivered to it. Verify non-delivery, then expect
    // the PLAY probe to be answered STALE_SUBSCRIPTION_GENERATION (S5 gate)
    // rather than a sync_query FTV1 refresh (which is never sent).
    const bot2FramesAfterRestore = handle2.frames.length;
    await sleep(1200);
    assert(handle2.frames.length === bot2FramesAfterRestore,
      `bot2 must receive no frames while its subscription is revoked under OWNER_ONLY (frames ${bot2FramesAfterRestore} -> ${handle2.frames.length})`);
    const denied = await wirePlayback(ctx, handle2, tvId, "PLAY", { skipRefresh: true });
    assert(denied.result.accepted === false
      && denied.result.rejectionCode === "STALE_SUBSCRIPTION_GENERATION",
      `bot2 PLAY after OWNER_ONLY revocation must be STALE_SUBSCRIPTION_GENERATION: ${JSON.stringify(denied.result)}`);
    note("owner-only-denial", {
      rejectionCode: denied.result.rejectionCode,
      subscriptionRevoked: true,
      ftv1SuppressedWhileRevoked: true,
    });
    // Re-grant viewing (EVERYONE) and explicitly re-subscribe bot2 with the
    // strict generation progression so later wire steps act on a live session.
    const toEveryoneAgain = await setModeWire("EVERYONE");
    assert(toEveryoneAgain.accepted === true, `re-set EVERYONE for bot2 resubscribe must accept: ${JSON.stringify(toEveryoneAgain)}`);
    const b2Resub = await subscribeWire(ctx, handle2, tvId, {
      previousSubscriptionGeneration: handle2.lastConfirmedSubGen, watchAlong: false,
    });
    assert(b2Resub.subscriptionGeneration === handle2.subGen,
      "bot2 resubscribe generation must advance strictly by one");
    const restoredOwnerOnlyAgain = await setModeWire("OWNER_ONLY");
    assert(restoredOwnerOnlyAgain.accepted === true, `restore OWNER_ONLY after resubscribe must accept: ${JSON.stringify(restoredOwnerOnlyAgain)}`);
  }

  // PAUSE / SEEK / resume / NEXT over FTC1.
  {
    const beforePause = await refreshState(ctx, handle1, tvId);
    const paused = await wirePlayback(ctx, handle1, tvId, "PAUSE");
    assert(paused.result.accepted === true, `PAUSE must accept: ${JSON.stringify(paused.result)}`);
    const afterPause = await refreshState(ctx, handle1, tvId);
    assert(afterPause.queueLength === beforePause.queueLength
      && afterPause.queueRevision === beforePause.queueRevision,
      `PAUSE must not consume the queue: len ${beforePause.queueLength}->${afterPause.queueLength} rev ${beforePause.queueRevision}->${afterPause.queueRevision}`);
    const seekSeq = (handle1.latestFTV1.explicitSeekSeq ?? 0) + 1;
    const seeked = await wirePlayback(ctx, handle1, tvId, "SEEK", {
      explicitSeekSeq: seekSeq, targetVideoPosMs: 3000,
    });
    assert(seeked.result.accepted === true, `SEEK must accept: ${JSON.stringify(seeked.result)}`);
    const afterSeek = await refreshState(ctx, handle1, tvId);
    assert(afterSeek.anchorVideoPosMs === 3000,
      `seek anchor=${afterSeek.anchorVideoPosMs}, want 3000`);
    const resumed = await wirePlayback(ctx, handle1, tvId, "PLAY");
    assert(resumed.result.accepted === true, `resume PLAY must accept: ${JSON.stringify(resumed.result)}`);
    const beforeNext = await refreshState(ctx, handle1, tvId);
    const persistedBeforeNext = (await coreBusinessSnapshot(ctx)).persistedCasReservations;
    const next = await wirePlayback(ctx, handle1, tvId, "NEXT");
    assert(next.result.accepted === true, `NEXT must accept: ${JSON.stringify(next.result)}`);
    const afterNext = await refreshState(ctx, handle1, tvId);
    assert(afterNext.queueLength === beforeNext.queueLength - 1,
      `NEXT must consume exactly one: ${beforeNext.queueLength} -> ${afterNext.queueLength}`);
    assert(afterNext.queueRevision === beforeNext.queueRevision + 1,
      `NEXT queueRevision must increase by 1: ${beforeNext.queueRevision} -> ${afterNext.queueRevision}`);
    assert(afterNext.stateRevision === beforeNext.stateRevision + 1,
      `NEXT stateRevision must increase by 1: ${beforeNext.stateRevision} -> ${afterNext.stateRevision}`);
    assert(next.result.activeStateRevision === afterNext.stateRevision
      && next.result.activeQueueRevision === afterNext.queueRevision,
      `NEXT result revisions must match the after-next snapshot: ${JSON.stringify(next.result)}`);
    assert(afterNext.currentMedia?.normalizedId === FIXTURE_MEDIA_ID
      && afterNext.currentMedia?.durationSec === 10
      && afterNext.currentMedia?.serviceCandidate === "DIRECT_MEDIA",
      `NEXT must land on queued fixture: ${JSON.stringify(afterNext.currentMedia)}`);
    const persistedAfterNext = (await coreBusinessSnapshot(ctx)).persistedCasReservations;
    assertPersistedUnchanged(persistedBeforeNext, persistedAfterNext, "manual NEXT");
    note("pause-seek-play-next", {
      seekAnchorMs: afterSeek.anchorVideoPosMs,
      queueBeforeNext: beforeNext.queueLength,
      queueAfterNext: afterNext.queueLength,
      queueRevisionBeforeNext: beforeNext.queueRevision,
      queueRevisionAfterNext: afterNext.queueRevision,
      stateRevisionBeforeNext: beforeNext.stateRevision,
      stateRevisionAfterNext: afterNext.stateRevision,
      currentMediaAfterNext: afterNext.currentMedia?.normalizedId ?? null,
      pauseQueueUnchanged: true,
      persistedCasUnchanged: true,
    });
  }

  // Automatic next at known-duration end: seek near the end, resume, and
  // observe exactly one queued consumption without any client command.
  {
    const paused = await wirePlayback(ctx, handle1, tvId, "PAUSE");
    assert(paused.result.accepted === true, "auto-next setup PAUSE must accept");
    const seekSeq = (handle1.latestFTV1.explicitSeekSeq ?? 0) + 1;
    const seeked = await wirePlayback(ctx, handle1, tvId, "SEEK", {
      explicitSeekSeq: seekSeq, targetVideoPosMs: 9500,
    });
    assert(seeked.result.accepted === true, "auto-next setup SEEK must accept");
    const before = await refreshState(ctx, handle1, tvId);
    // Fresh snapshot while paused, before resume: playback consumption must
    // leave the purchase-family CAS map exactly unchanged (increment 0).
    const persistedBeforeAuto = (await coreBusinessSnapshot(ctx)).persistedCasReservations;
    const resumed = await wirePlayback(ctx, handle1, tvId, "PLAY");
    assert(resumed.result.accepted === true, "auto-next setup PLAY must accept");
    // Resume is a strict non-consuming revision step anchored to `before`;
    // the automatic advance must then add exactly one state/queue revision.
    assert(resumed.result.activeStateRevision === before.stateRevision + 1
      && resumed.result.activeQueueRevision === before.queueRevision,
      `auto-next resume must bump only stateRevision: ${JSON.stringify(resumed.result)}`);
    const expectedAutoStateRevision = resumed.result.activeStateRevision + 1;
    const expectedAutoQueueRevision = resumed.result.activeQueueRevision + 1;
    const expectedAutoQueueLength = before.queueLength - 1;
    const since = handle1.frames.length;
    const advanced = await waitForFrame(ctx, handle1,
      (f) => f.magic === "FTV1"
        && f.payload.stateRevision === expectedAutoStateRevision
        && f.payload.queueRevision === expectedAutoQueueRevision
        && f.payload.queueLength === expectedAutoQueueLength
        && f.payload.currentMedia?.normalizedId === FIXTURE_MEDIA_ID,
      { timeoutMs: 20_000, label: "automatic NEXT consumption", sinceIndex: since });
    assert(advanced.payload.currentMedia?.durationSec === 10
      && advanced.payload.currentMedia?.serviceCandidate === "DIRECT_MEDIA",
      `automatic next must land on queued fixture: ${JSON.stringify(advanced.payload.currentMedia)}`);
    const afterAuto = await refreshState(ctx, handle1, tvId);
    assert(afterAuto.stateRevision === advanced.payload.stateRevision
      && afterAuto.queueRevision === advanced.payload.queueRevision
      && afterAuto.queueLength === advanced.payload.queueLength
      && afterAuto.currentMedia?.normalizedId === FIXTURE_MEDIA_ID,
      "automatic next refresh must strictly match the advanced frame");
    const persistedAfterAuto = (await coreBusinessSnapshot(ctx)).persistedCasReservations;
    assertPersistedUnchanged(persistedBeforeAuto, persistedAfterAuto, "automatic next");
    note("automatic-next", {
      stateRevisionFrom: before.stateRevision,
      stateRevisionTo: advanced.payload.stateRevision,
      queueRevisionFrom: before.queueRevision,
      queueRevisionTo: advanced.payload.queueRevision,
      queueLengthFrom: before.queueLength,
      queueLengthTo: advanced.payload.queueLength,
      currentMediaTo: advanced.payload.currentMedia?.normalizedId ?? null,
      persistedCasUnchanged: true,
    });
  }

  // PREVIOUS is unsupported in Wave 2A with zero ledger change.
  {
    const before = await refreshState(ctx, handle1, tvId);
    const prev = await wirePlayback(ctx, handle1, tvId, "PREVIOUS");
    assert(prev.result.accepted === false
      && prev.result.rejectionCode === "UNSUPPORTED_COMMAND",
      `PREVIOUS must be UNSUPPORTED_COMMAND: ${JSON.stringify(prev.result)}`);
    assert(prev.result.activeStateRevision === before.stateRevision
      && prev.result.activeQueueRevision === before.queueRevision,
      "PREVIOUS must not change state/queue revisions");
    note("previous-unsupported", { rejectionCode: prev.result.rejectionCode });
  }

  // Unapproved local media: wire + command both refused, zero writes.
  {
    const before = await refreshState(ctx, handle1, tvId);
    const requestId = crypto.randomUUID();
    const since = handle1.frames.length;
    sendTvAction(handle1, {
      kind: "queue_enqueue", tvId, requestId, ...expectedTuple(handle1),
      serviceCandidate: "DIRECT_MEDIA", normalizedId: "fixture.unapproved.test1", titleHintOrEmpty: "",
    });
    const result = await waitResult(ctx, handle1, requestId, { sinceIndex: since });
    assert(result.accepted === false && result.rejectionCode === "UNAPPROVED_LOCAL_MEDIA",
      `unapproved local id must be UNAPPROVED_LOCAL_MEDIA: ${JSON.stringify(result)}`);
    assert(result.activeQueueRevision === before.queueRevision, "unapproved enqueue changed queueRevision");
    const cmdLines = await botCommand(ctx, handle1, "/tv queue add fixture.unapproved.test1", {
      timeoutMs: 15_000, until: (ls) => ls.some((l) => l.includes("tv queue add:")) });
    assert(cmdLines.join(" | ").includes("UNAPPROVED_LOCAL_MEDIA"),
      `command unapproved add must refuse: ${cmdLines.join(" | ")}`);
    note("unapproved-local-media", { rejectionCode: result.rejectionCode, queueRevisionUnchanged: true });
  }

  // Unverified external media: accepted as UNVERIFIED/UNKNOWN/duration 0,
  // SEEK refused, no automatic advance, STOP preserves the (empty) queue.
  {
    const requestId = crypto.randomUUID();
    const since = handle1.frames.length;
    sendTvAction(handle1, {
      kind: "queue_enqueue", tvId, requestId, ...expectedTuple(handle1),
      serviceCandidate: "YOUTUBE", normalizedId: "b234btest01", titleHintOrEmpty: "",
    });
    const enq = await waitResult(ctx, handle1, requestId, { sinceIndex: since });
    assert(enq.accepted === true, `unverified external enqueue must accept: ${JSON.stringify(enq)}`);
    const next = await wirePlayback(ctx, handle1, tvId, "NEXT");
    assert(next.result.accepted === true, `NEXT onto external media must accept: ${JSON.stringify(next.result)}`);
    const current = await refreshState(ctx, handle1, tvId);
    assert(current.currentMedia?.serviceCandidate === "YOUTUBE"
      && current.currentMedia?.accessStatus === "UNVERIFIED"
      && current.currentMedia?.seekability === "UNKNOWN"
      && current.currentMedia?.durationSec === 0,
      `external media classification mismatch: ${JSON.stringify(current.currentMedia)}`);
    const seekSeq = (current.explicitSeekSeq ?? 0) + 1;
    const seek = await wirePlayback(ctx, handle1, tvId, "SEEK", {
      explicitSeekSeq: seekSeq, targetVideoPosMs: 1000,
    });
    assert(seek.result.accepted === false
      && seek.result.rejectionCode === "INVALID_PLAYBACK_STATE",
      `SEEK on unknown-duration media must be INVALID_PLAYBACK_STATE: ${JSON.stringify(seek.result)}`);
    const stateBeforeWait = (await refreshState(ctx, handle1, tvId)).stateRevision;
    await sleep(2000);
    const afterWait = await refreshState(ctx, handle1, tvId);
    assert(afterWait.stateRevision === stateBeforeWait,
      "unknown-duration media must not auto-advance");
    const stopped = await wirePlayback(ctx, handle1, tvId, "STOP");
    assert(stopped.result.accepted === true, `STOP must accept: ${JSON.stringify(stopped.result)}`);
    const afterStop = await refreshState(ctx, handle1, tvId);
    assert(afterStop.playState === "IDLE" && afterStop.currentMedia === null,
      `STOP must idle: ${JSON.stringify({ s: afterStop.playState, m: afterStop.currentMedia })}`);
    note("unverified-external-media", {
      accessStatus: current.currentMedia.accessStatus,
      seekability: current.currentMedia.seekability,
      durationSec: current.currentMedia.durationSec,
      seekRejection: seek.result.rejectionCode,
      autoAdvance: false,
    });
  }

  // QUEUE_ONLY: non-owner may enqueue + remove own unplayed item only;
  // removing another's item and Clear are denied; owner restores OWNER_ONLY.
  {
    async function setMode(mode) {
      await refreshState(ctx, handle1, tvId);
      const tuple = expectedTuple(handle1);
      const requestId = crypto.randomUUID();
      const since = handle1.frames.length;
      // SetPermissionMode wire shape carries no expectedQueueRevision key.
      sendTvAction(handle1, {
        kind: "set_permission_mode", tvId, requestId,
        expectedSubscriptionGeneration: tuple.expectedSubscriptionGeneration,
        expectedTimelineGeneration: tuple.expectedTimelineGeneration,
        expectedStateRevision: tuple.expectedStateRevision,
        permissionMode: mode,
      });
      return waitResult(ctx, handle1, requestId, { sinceIndex: since });
    }
    const modeNow = await refreshState(ctx, handle1, tvId);
    assert(modeNow.permissionMode === "OWNER_ONLY", `initial mode=${modeNow.permissionMode}`);
    const setQueueOnly = await setMode("QUEUE_ONLY");
    assert(setQueueOnly.accepted === true, `set QUEUE_ONLY must accept: ${JSON.stringify(setQueueOnly)}`);
    // Bot2's subscription was delivery-invalidated while OWNER_ONLY was in
    // effect; re-subscribe explicitly (generation strictly progresses) so
    // its sync_query/enqueue actions below act on a live session.
    await subscribeWire(ctx, handle2, tvId, {
      previousSubscriptionGeneration: handle2.lastConfirmedSubGen, watchAlong: false,
    });

    async function enqueueBy(handle, normalizedId) {
      await refreshState(ctx, handle, tvId);
      const requestId = crypto.randomUUID();
      const since = handle.frames.length;
      sendTvAction(handle, {
        kind: "queue_enqueue", tvId, requestId, ...expectedTuple(handle),
        serviceCandidate: "DIRECT_MEDIA", normalizedId, titleHintOrEmpty: "",
      });
      return waitResult(ctx, handle, requestId, { sinceIndex: since });
    }
    const ownerEnq = await enqueueBy(handle1, FIXTURE_MEDIA_ID);
    assert(ownerEnq.accepted === true, `owner enqueue under QUEUE_ONLY: ${JSON.stringify(ownerEnq)}`);
    const guestEnq = await enqueueBy(handle2, FIXTURE_MEDIA_ID);
    assert(guestEnq.accepted === true, `non-owner enqueue under QUEUE_ONLY: ${JSON.stringify(guestEnq)}`);

    async function removeBy(handle, index) {
      await refreshState(ctx, handle, tvId);
      const requestId = crypto.randomUUID();
      const since = handle.frames.length;
      sendTvAction(handle, {
        kind: "queue_remove", tvId, requestId, ...expectedTuple(handle), queueIndex: index,
      });
      return waitResult(ctx, handle, requestId, { sinceIndex: since });
    }
    const foreignRemove = await removeBy(handle2, 0);
    assert(foreignRemove.accepted === false
      && foreignRemove.rejectionCode === "PERMISSION_DENIED",
      `non-owner removing another's item must be PERMISSION_DENIED: ${JSON.stringify(foreignRemove)}`);
    const ownState = await refreshState(ctx, handle1, tvId);
    assert(ownState.queueLength === 2, `queue must still hold 2 after denied remove: ${ownState.queueLength}`);
    const ownRemove = await removeBy(handle2, 1);
    assert(ownRemove.accepted === true, `non-owner removing own item must accept: ${JSON.stringify(ownRemove)}`);

    await refreshState(ctx, handle2, tvId);
    const clearRequestId = crypto.randomUUID();
    const clearSince = handle2.frames.length;
    sendTvAction(handle2, {
      kind: "queue_clear", tvId, requestId: clearRequestId, ...expectedTuple(handle2),
    });
    const clearResult = await waitResult(ctx, handle2, clearRequestId, { sinceIndex: clearSince });
    assert(clearResult.accepted === false && clearResult.rejectionCode === "PERMISSION_DENIED",
      `non-owner Clear under QUEUE_ONLY must be PERMISSION_DENIED: ${JSON.stringify(clearResult)}`);
    const afterClear = await refreshState(ctx, handle1, tvId);
    assert(afterClear.queueLength === 1, `denied Clear must not write: queue=${afterClear.queueLength}, want 1`);

    const restored = await setMode("OWNER_ONLY");
    assert(restored.accepted === true, `restore OWNER_ONLY must accept: ${JSON.stringify(restored)}`);
    note("queue-only-permissions", {
      foreignRemoveRejection: foreignRemove.rejectionCode,
      ownRemoveAccepted: true,
      clearRejection: clearResult.rejectionCode,
      queueLengthAfter: afterClear.queueLength,
    });
  }

  // Remote watchAlong: read-only even after moving near; only an explicit
  // near unsubscribe + resubscribe (watchAlong=false) restores reads.
  {
    // Remote viewing also requires the viewing right; run this block under
    // EVERYONE (the preceding block restored OWNER_ONLY).
    const remoteEveryone = await setModeWire("EVERYONE");
    assert(remoteEveryone.accepted === true, `set EVERYONE for remote watchAlong must accept: ${JSON.stringify(remoteEveryone)}`);
    const far = { x: plot.cx + 140, y: 100, z: plot.cz };
    await teleportFacing(ctx, handle2, far, {
      x: plot.clicked.x + 0.5, y: plot.clicked.y + 0.5, z: plot.clicked.z + 0.5,
    });
    const remoteInitial = await subscribeWire(ctx, handle2, tvId, {
      previousSubscriptionGeneration: handle2.lastConfirmedSubGen, watchAlong: true,
    });
    const remotePlay = await wirePlayback(ctx, handle2, tvId, "PLAY");
    assert(remotePlay.result.accepted === false
      && remotePlay.result.rejectionCode === "REMOTE_WATCH_ALONG_READ_ONLY",
      `remote PLAY must be REMOTE_WATCH_ALONG_READ_ONLY: ${JSON.stringify(remotePlay.result)}`);

    // Remote resyncRequired sync query: zero ledger writes.
    const remoteBefore = remotePlay.result;
    const syncRequestId = crypto.randomUUID();
    const syncSince = handle2.frames.length;
    sendTvAction(handle2, {
      kind: "sync_query", tvId, requestId: syncRequestId,
      expectedSubscriptionGeneration: handle2.subGen,
      lastAppliedTimelineGeneration: handle2.latestFTV1.timelineGeneration,
      lastAppliedStateRevision: handle2.latestFTV1.stateRevision,
      lastAppliedQueueRevision: handle2.latestFTV1.queueRevision,
      resyncRequired: true,
    });
    const syncResult = await waitResult(ctx, handle2, syncRequestId, { sinceIndex: syncSince });
    assert(syncResult.accepted === false
      && syncResult.rejectionCode === "RESYNC_RESUBSCRIBE_REQUIRED",
      `remote resyncRequired must be RESYNC_RESUBSCRIBE_REQUIRED: ${JSON.stringify(syncResult)}`);
    assert(syncResult.activeStateRevision === remoteBefore.activeStateRevision
      && syncResult.activeQueueRevision === remoteBefore.activeQueueRevision,
      "remote resyncRequired must write 0 (revisions unchanged)");

    await teleportFacing(ctx, handle2, plot.standPoint, {
      x: plot.clicked.x + 0.5, y: plot.clicked.y + 0.5, z: plot.clicked.z + 0.5,
    });
    const nearButRemote = await wirePlayback(ctx, handle2, tvId, "PLAY");
    assert(nearButRemote.result.accepted === false
      && nearButRemote.result.rejectionCode === "REMOTE_WATCH_ALONG_READ_ONLY",
      `near-but-watchAlong PLAY must stay read-only: ${JSON.stringify(nearButRemote.result)}`);

    const unsubRequestId = crypto.randomUUID();
    const unsubSince = handle2.frames.length;
    sendTvAction(handle2, {
      kind: "unsubscribe", tvId, requestId: unsubRequestId,
      expectedSubscriptionGeneration: handle2.subGen,
    });
    const unsubResult = await waitResult(ctx, handle2, unsubRequestId, { sinceIndex: unsubSince });
    assert(unsubResult.accepted === true && unsubResult.activeSubscriptionGeneration === 0,
      `unsubscribe must accept with generation 0: ${JSON.stringify(unsubResult)}`);
    const nearInitial = await subscribeWire(ctx, handle2, tvId, {
      previousSubscriptionGeneration: handle2.lastConfirmedSubGen, watchAlong: false,
    });
    const pageSince = handle2.frames.length;
    const pageRequestId = crypto.randomUUID();
    sendTvAction(handle2, {
      kind: "query_queue_page", tvId, requestId: pageRequestId,
      expectedSubscriptionGeneration: handle2.subGen, pageIndex: 0,
    });
    const page = await waitForFrame(ctx, handle2, (f) => f.magic === "FTQ1",
      { timeoutMs: 15_000, label: "near-resubscribe FTQ1", sinceIndex: pageSince });
    const nearPageDetail = assertQueuePageConsistency(page.payload, {
      tvId, connectionId: handle2.connectionId, subscriptionGeneration: handle2.subGen,
      queueRevision: nearInitial.queueRevision, queueLength: nearInitial.queueLength,
    });
    // After the near resubscribe the remote read-only restriction is lifted:
    // under EVERYONE the non-owner PLAY is now accepted, proving the
    // watchAlong restriction (not the permission mode) was what blocked it.
    const nearResubPlay = await wirePlayback(ctx, handle2, tvId, "PLAY");
    assert(nearResubPlay.result.accepted === true,
      `near-resubscribe PLAY must accept under EVERYONE: ${JSON.stringify(nearResubPlay.result)}`);
    note("remote-watchalong-and-near-resubscribe", {
      remoteSubGen: remoteInitial.subscriptionGeneration,
      remotePlayRejection: remotePlay.result.rejectionCode,
      remoteResyncWrites: 0,
      nearPlayStillRemoteRejection: nearButRemote.result.rejectionCode,
      nearResubscribeSubGen: nearInitial.subscriptionGeneration,
      nearPageTotalCount: page.payload.totalCount,
      nearPageDetail,
      nearResubscribePlayRejection: nearResubPlay.result.rejectionCode,
    });
  }

  // Near resyncRequired: zero writes, then explicit resubscribe converges.
  {
    // Setup so the post-resubscribe PLAY is a true resume: explicit play by
    // command, then wire PAUSE.
    const setupPlay = await botCommand(ctx, handle1, `/tv play ${FIXTURE_MEDIA_ID}`, {
      timeoutMs: 15_000, until: (ls) => ls.some((l) => l.includes("tv: ")) });
    assert(setupPlay.join(" | ").includes("tv: accepted"),
      `resync setup explicit play must accept: ${setupPlay.join(" | ")}`);
    const setupPause = await wirePlayback(ctx, handle1, tvId, "PAUSE");
    assert(setupPause.result.accepted === true, "resync setup PAUSE must accept");
    const before = await refreshState(ctx, handle1, tvId);
    const requestId = crypto.randomUUID();
    const since = handle1.frames.length;
    sendTvAction(handle1, {
      kind: "sync_query", tvId, requestId,
      expectedSubscriptionGeneration: handle1.subGen,
      lastAppliedTimelineGeneration: before.timelineGeneration,
      lastAppliedStateRevision: before.stateRevision,
      lastAppliedQueueRevision: before.queueRevision,
      resyncRequired: true,
    });
    const result = await waitResult(ctx, handle1, requestId, { sinceIndex: since });
    assert(result.accepted === false && result.rejectionCode === "RESYNC_RESUBSCRIBE_REQUIRED",
      `near resyncRequired must be RESYNC_RESUBSCRIBE_REQUIRED: ${JSON.stringify(result)}`);
    assert(result.activeStateRevision === before.stateRevision
      && result.activeQueueRevision === before.queueRevision
      && result.activeTimelineGeneration === before.timelineGeneration,
      "near resyncRequired must write 0 (all revisions unchanged)");
    const resub = await subscribeWire(ctx, handle1, tvId, {
      previousSubscriptionGeneration: handle1.lastConfirmedSubGen, watchAlong: false,
    });
    // After the near resubscribe, PLAY (resume of the paused fixture) must
    // be accepted by the owner.
    const resumedAfterResub = await wirePlayback(ctx, handle1, tvId, "PLAY");
    assert(resumedAfterResub.result.accepted === true,
      `PLAY after near resubscribe must accept: ${JSON.stringify(resumedAfterResub.result)}`);
    note("resync-required-zero-write-near", {
      rejectionCode: result.rejectionCode,
      resubscribeSubGen: resub.subscriptionGeneration,
      writes: 0,
      nearResubscribePlayAccepted: true,
    });
  }

  // Planned reconnect: provoke SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, then
  // the single permitted reconnect (close -> re-gate -> fresh socket).
  let reconnectedHandle = null;
  {
    const requestId = crypto.randomUUID();
    const since = handle2.frames.length;
    sendTvAction(handle2, {
      kind: "subscribe", tvId, requestId,
      previousSubscriptionGeneration: handle2.lastConfirmedSubGen + 50,
      watchAlong: false,
    });
    const provoked = await waitResult(ctx, handle2, requestId, { sinceIndex: since });
    assert(provoked.accepted === false
      && provoked.rejectionCode === "SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED",
      `future-generation subscribe must require reconnect: ${JSON.stringify(provoked)}`);
    const oldConnectionId = handle2.connectionId;
    const oldSessionId = handle2.session.socketSessionId;
    const fresh = await plannedReconnectBot(ctx, handle2);
    reconnectedHandle = fresh;
    attachWire(ctx, fresh);
    const initial = await subscribeWire(ctx, fresh, tvId, {
      previousSubscriptionGeneration: 0, watchAlong: false,
    });
    assert(initial.connectionId !== oldConnectionId,
      "planned reconnect must receive a fresh connectionId");
    ctx.bots.set(ctx.config.bot2, fresh);
    note("planned-reconnect", {
      provokedRejection: provoked.rejectionCode,
      oldSocketSessionId: oldSessionId,
      newSocketSessionId: fresh.session.socketSessionId,
      oldConnectionId,
      newConnectionId: initial.connectionId,
      newSubGen: initial.subscriptionGeneration,
    });
    out.reconnectedBot2 = fresh.username;
  }

  const magicDecodes = {};
  for (const magic of TV_MAGICS) {
    magicDecodes[magic] = ctx.wireDecodes.filter((d) => d.magic === magic && d.ok).length;
  }
  out.magicDecodeCounts = magicDecodes;
  for (const magic of TV_MAGICS) {
    assert(magicDecodes[magic] >= 1, `magic ${magic} was never decoded from real wire bytes`);
  }
  out.wireFailureCount = ctx.wireDecodes.filter((d) => !d.ok).length;
  assert(out.wireFailureCount === 0, `wire decode failures recorded: ${out.wireFailureCount}`);
  // Final connectionId stability verification for every wire handle.
  assertConnectionIdStable(handle1, "bot1 wire handle");
  assertConnectionIdStable(handle2, "bot2 pre-reconnect wire handle");
  if (reconnectedHandle) assertConnectionIdStable(reconnectedHandle, "bot2 reconnected wire handle");
  out.connectionIdStable = true;
  return out;
}

// ---------------------------------------------------------------------------
// Scenario: verify-run1/restart-check (columns A-D)
// ---------------------------------------------------------------------------

function readJsonFile(file) {
  try {
    return { ok: true, value: JSON.parse(fs.readFileSync(file, "utf8")) };
  } catch (err) {
    return { ok: false, error: String(err?.message ?? err) };
  }
}

function collectPhaseHashes(stageRealPath) {
  // Parent-side T0/T1 attestation may live in env or in evidence JSON files.
  const found = {};
  for (const [key, envName] of [["T0", "B234B_T0_SHA256"], ["T1", "B234B_T1_SHA256"],
    ["T2", "B234B_T2_SHA256"], ["T3", "B234B_T3_SHA256"]]) {
    if (process.env[envName]) found[key] = process.env[envName];
  }
  const dirs = [
    path.join(stageRealPath, "evidence", "restart-check"),
    path.join(stageRealPath, "evidence", "main"),
    path.join(stageRealPath, "evidence"),
  ];
  const visit = (value) => {
    if (!value || typeof value !== "object") return;
    for (const [k, v] of Object.entries(value)) {
      const m = String(k).match(/^T([0-3])(Sha256|Hash)?$/i);
      if (m && typeof v === "string" && /^[0-9a-fA-F]{64}$/.test(v)) {
        const key = `T${m[1]}`;
        if (!found[key]) found[key] = v;
      }
      visit(v);
    }
  };
  for (const dir of dirs) {
    if (!fs.existsSync(dir)) continue;
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (!entry.isFile() || !entry.name.endsWith(".json")) continue;
      const parsed = readJsonFile(path.join(dir, entry.name));
      if (parsed.ok) visit(parsed.value);
    }
  }
  return found;
}

function sha256File(file) {
  if (!fs.existsSync(file)) return null;
  return crypto.createHash("sha256").update(fs.readFileSync(file)).digest("hex");
}

// Latest ③ scenario-result under evidence/main (shared by the restart
// preconditions, which seed the fixed window from it, and column B).
function findLatestMainScenarioResult(stageRealPath) {
  const mainDir = path.join(stageRealPath, "evidence", "main");
  const candidates = (fs.existsSync(mainDir) ? fs.readdirSync(mainDir) : [])
    .filter((n) => n.startsWith("scenario-result-main-") && n.endsWith(".json"))
    .map((n) => path.join(mainDir, n))
    .sort((a, b) => fs.statSync(b).mtimeMs - fs.statSync(a).mtimeMs);
  return { mainDir, candidates };
}

// Emergency-stop receipts come in two shapes (EvidenceReceipts.java:41-46):
// shutdown-unexpected-<label>-<boot>.json and the supplementary
// shutdown-disable-note-<label>-<boot>.json. PS counts both patterns
// (Get-TvEmergencyStopEvidenceCount); Node must inspect both prefixes, not
// only shutdown-unexpected-main-.
export function emergencyStopReceiptNames(names) {
  return (names ?? [])
    .filter((n) => typeof n === "string"
      && (n.startsWith("shutdown-unexpected-") || n.startsWith("shutdown-disable-note-")))
    .sort();
}

// Supplementary column-A evidence: recursive listing + SHA-256 of every file
// under plugins/FuguTv/. The PS protected-snapshot manifest
// (Get-TvProtectedSnapshot) remains canonical; this Node-side listing is
// recorded alongside it so .tmp leftovers and files appearing during
// restart-check are visible in the scenario result as well.
export function collectPluginDirManifest(stageRealPath) {
  const root = path.join(stageRealPath, "plugins", "FuguTv");
  const files = [];
  const stack = [root];
  while (stack.length > 0) {
    const dir = stack.pop();
    if (!fs.existsSync(dir)) continue;
    let entries = [];
    try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { continue; }
    for (const entry of entries) {
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) { stack.push(full); continue; }
      if (!entry.isFile()) continue;
      let size = null;
      try { size = fs.statSync(full).size; } catch { size = null; }
      files.push({
        path: path.relative(root, full).replace(/\\/g, "/"),
        size,
        sha256: sha256File(full),
      });
    }
  }
  files.sort((a, b) => a.path.localeCompare(b.path));
  const tmpFiles = files.filter((f) => f.path.toLowerCase().includes(".tmp")).map((f) => f.path);
  return {
    root: "plugins/FuguTv",
    canonical: "ps-manifest-is-canonical; Node listing below is supplementary evidence only",
    fileCount: files.length,
    files,
    tmpFiles,
    manifestSha256: fingerprintOf(files.map((f) => ({ path: f.path, sha256: f.sha256, size: f.size }))),
  };
}

export function comparePluginDirManifests(before, after) {
  const beforeByPath = new Map((before?.files ?? []).map((f) => [f.path, f]));
  const afterByPath = new Map((after?.files ?? []).map((f) => [f.path, f]));
  const added = [...afterByPath.keys()].filter((p) => !beforeByPath.has(p)).sort();
  const removed = [...beforeByPath.keys()].filter((p) => !afterByPath.has(p)).sort();
  const changed = [...afterByPath.keys()]
    .filter((p) => beforeByPath.has(p)
      && (beforeByPath.get(p).sha256 !== afterByPath.get(p).sha256
        || beforeByPath.get(p).size !== afterByPath.get(p).size))
    .sort();
  return {
    added,
    removed,
    changed,
    unchanged: added.length === 0 && removed.length === 0 && changed.length === 0,
  };
}

// Column-B mailbox detail derived from the core-business-snapshot projection
// (mailbox + mailboxEntries). restart-check must use this, never a live
// `tv verify my-mailbox` call: that command gates on phase "main" only
// (TvVerifyCommandHandler.java:663 gateFreshAsync(ctx, true)), so in
// restart-check it is always rejected, whereas admin-diag
// core-business-snapshot gates on the current phase (:854).
export function mailboxDetailFromSnapshot(player) {
  const entries = mailboxEntriesProjection(player);
  const mailbox = player?.mailbox ?? null;
  return {
    count: mailbox?.count ?? null,
    observedStatusScope: mailbox?.observedStatusScope ?? null,
    entitlementIds: entries.map((e) => e.entitlementId),
    entryCount: entries.length,
    entries,
    fingerprint: fingerprintOf(entries),
    source: "core-business-snapshot mailboxEntries projection (my-mailbox is main-phase-only and rejected in restart-check)",
  };
}

// The restart-check launch-context.json (written by PS for this launch)
// carries t0Sha256/t1Sha256; collect it under evidence/restart-check/ for
// exact comparison with the env values. Other launches' contexts are out of
// scope because their phase hashes legitimately differ.
function findLaunchContextHashSets(stageRealPath) {
  const results = [];
  const root = path.join(stageRealPath, "evidence", "restart-check");
  const stack = [root];
  while (stack.length > 0) {
    const dir = stack.pop();
    if (!fs.existsSync(dir)) continue;
    let entries = [];
    try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { continue; }
    for (const entry of entries) {
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) { stack.push(full); continue; }
      if (!entry.isFile() || entry.name !== "launch-context.json") continue;
      const parsed = readJsonFile(full);
      if (!parsed.ok) continue;
      const found = {};
      const visit = (value) => {
        if (!value || typeof value !== "object") return;
        for (const [k, v] of Object.entries(value)) {
          if ((k === "t0Sha256" || k === "t1Sha256") && typeof v === "string" && !found[k]) found[k] = v;
          visit(v);
        }
      };
      visit(parsed.value);
      if (found.t0Sha256 && found.t1Sha256) {
        results.push({ file: path.relative(stageRealPath, full).replace(/\\/g, "/"), t0Sha256: found.t0Sha256, t1Sha256: found.t1Sha256 });
      }
    }
  }
  return results;
}

export function mailboxEntriesProjection(player) {
  const raw = Array.isArray(player?.mailboxEntries)
    ? player.mailboxEntries
    : (Array.isArray(player?.mailbox?.mailboxEntries) ? player.mailbox.mailboxEntries : []);
  return raw.map((e) => ({
    entitlementId: e?.entitlementId ?? null,
    status: e?.status ?? null,
    type: e?.type ?? null,
    payloadSha256: e?.payloadSha256 ?? e?.sha256 ?? null,
  })).sort((a, b) =>
    String(a.entitlementId ?? "").localeCompare(String(b.entitlementId ?? ""))
    || String(a.status ?? "").localeCompare(String(b.status ?? ""))
    || String(a.type ?? "").localeCompare(String(b.type ?? ""))
    || String(a.payloadSha256 ?? "").localeCompare(String(b.payloadSha256 ?? "")));
}

function playerProjection(player) {
  if (!player || typeof player !== "object") return null;
  return {
    balance: player.balance ? {
      apiOk: player.balance.apiOk ?? null, errorCode: player.balance.errorCode ?? null,
      currencyId: player.balance.currencyId ?? null, scale: player.balance.scale ?? null,
      amountMinor: player.balance.amountMinor ?? null,
    } : null,
    mailbox: player.mailbox ? {
      apiOk: player.mailbox.apiOk ?? null, errorCode: player.mailbox.errorCode ?? null,
      observedStatusScope: player.mailbox.observedStatusScope ?? null, count: player.mailbox.count ?? null,
    } : null,
    mailboxEntries: mailboxEntriesProjection(player),
    trader: player.trader ? {
      apiOk: player.trader.apiOk ?? null, blocksUnlocked: player.trader.blocksUnlocked ?? null,
    } : null,
  };
}

async function runRestartCheckScenario(ctx) {
  const config = ctx.config;
  const measurements = ctx.measurements;
  const stage = config.stageRealPath;

  await runStep(ctx, "restart-preconditions", async () => {
    const intentPath = path.join(stage, ".verify-launch-intent-restart-check.json");
    const intent = readJsonFile(intentPath);
    assert(intent.ok, `restart-check launch intent unreadable (${intentPath}): ${intent.error}`);
    const previousBoot = intent.value.previousBootInstanceId;
    assert(previousBoot, "restart-check intent lacks previousBootInstanceId");
    const evidenceMain = path.join(stage, "evidence", "main");
    const receiptA = readJsonFile(path.join(evidenceMain, `shutdown-prepare-main-${previousBoot}.json`));
    const receiptB = readJsonFile(path.join(evidenceMain, `process-exit-receipt-${previousBoot}.json`));
    assert(receiptA.ok, `evidence A (③ prepare-shutdown) unreadable: ${receiptA.error}`);
    assert(receiptB.ok, `evidence B (③ process-exit) unreadable: ${receiptB.error}`);
    const a = receiptA.value;
    const b = receiptB.value;
    assert(a.cleanPrepare === true, `③ evidence A cleanPrepare=${a.cleanPrepare}`);
    assert(a.unresolvedCoreCallsRemaining === 0,
      `③ evidence A unresolvedCoreCallsRemaining=${a.unresolvedCoreCallsRemaining}`);
    assert(a.winner === "CLEAN_DRAIN" || a.shutdownWinner === "CLEAN_DRAIN",
      `③ evidence A winner=${a.winner ?? a.shutdownWinner}`);
    assert(b.cleanProcessExit === true, `③ evidence B cleanProcessExit=${b.cleanProcessExit}`);
    assert(b.receiptASha256Verified === true, `③ evidence B receiptASha256Verified=${b.receiptASha256Verified}`);
    // Both emergency-stop prefixes must be absent (Java
    // EvidenceReceipts.java:41-46; PS counts shutdown-unexpected-* and
    // shutdown-disable-note-* alike).
    const emergencyReceipts = emergencyStopReceiptNames(
      fs.existsSync(evidenceMain) ? fs.readdirSync(evidenceMain) : []);
    assert(emergencyReceipts.length === 0,
      `③ emergency-stop receipts present (shutdown-unexpected-*/shutdown-disable-note-*): ${emergencyReceipts.join(",")}`);
    // Inherit the ③ fixed observation window BEFORE any snapshot is taken in
    // this launch, so column B compares the identical [from, to) range.
    const { candidates } = findLatestMainScenarioResult(stage);
    assert(candidates.length >= 1, `③ scenario-result not found under ${evidenceMain} (needed to seed the fixed window)`);
    const thirdResult = readJsonFile(candidates[0]);
    assert(thirdResult.ok, `③ scenario-result unreadable: ${thirdResult.error}`);
    const seededWindow = seedFixedWindow(ctx, thirdResult.value?.measurements?.fixedWindow,
      `previous-main-scenario-result:${path.basename(candidates[0])}`);
    measurements.restartPreconditions = {
      previousBootInstanceId: previousBoot,
      cleanPrepare: true,
      unresolvedCoreCallsRemaining: 0,
      cleanProcessExit: true,
      receiptASha256Verified: true,
      unexpectedStopReceipts: 0,
      disableNoteReceipts: 0,
      emergencyStopReceipts: [],
      fixedWindowSeededFrom: path.basename(candidates[0]),
      fixedWindow: seededWindow,
    };
    return measurements.restartPreconditions;
  });

  await runStep(ctx, "restart-join-bots", async () => {
    const b1 = await joinBot(ctx, config.bot1);
    const b2 = await joinBot(ctx, config.bot2);
    return {
      bot1: b1.username, bot2: b2.username,
      bot1SocketSessionId: b1.session.socketSessionId,
      bot2SocketSessionId: b2.session.socketSessionId,
    };
  });
  const handle1 = ctx.bots.get(config.bot1);
  const handle2 = ctx.bots.get(config.bot2);

  const columns = {};
  let snapshotDuring = null;
  await runStep(ctx, "restart-observe-columns", async () => {
    const runtime = await runtimeState(ctx);
    assert(runtime.gatePhase === "restart-check", `gatePhase=${runtime.gatePhase}, want restart-check`);
    const status = await adminStatus(ctx);
    assert(status.dbMode === "ro", `dbMode=${status.dbMode}, want ro`);
    assert(status.classification.length >= 1, "classification counts unavailable in status");
    for (const row of status.classification) {
      assert(row.uOld === 0 && row.iClassified === 0,
        `read-pass set must be empty on ${row.table}: U_old=${row.uOld} I_classified=${row.iClassified}`);
    }
    if (config.expectedBootInstanceId) {
      assert(status.bootInstanceId === config.expectedBootInstanceId,
        `bootInstanceId mismatch for restart-check boot`);
    }
    snapshotDuring = await coreBusinessSnapshot(ctx);
    measurements.snapshotDuring = snapshotDuring;

    // Column A: phase hashes. Env T0/T1 are mandatory (validated at config
    // time) and must match launch-context.json and own observations.
    const dbFile = path.join(stage, "plugins", "FuguTv", "tv.db");
    const ownT2 = sha256File(dbFile);
    const t0 = String(config.t0Sha256 ?? "").toLowerCase();
    const t1 = String(config.t1Sha256 ?? "").toLowerCase();
    assert(/^[0-9a-f]{64}$/.test(t0), `column A: B234B_T0_SHA256 missing/not 64 hex: ${config.t0Sha256}`);
    assert(/^[0-9a-f]{64}$/.test(t1), `column A: B234B_T1_SHA256 missing/not 64 hex: ${config.t1Sha256}`);
    assert(t0 === t1, `column A: parent T0 != T1 (${t0} vs ${t1})`);
    const launchSets = findLaunchContextHashSets(stage);
    assert(launchSets.length >= 1, "column A: launch-context.json with t0Sha256/t1Sha256 not found under evidence/");
    for (const set of launchSets) {
      assert(String(set.t0Sha256).toLowerCase() === t0 && String(set.t1Sha256).toLowerCase() === t1,
        `column A: launch-context ${set.file} hashes diverge from env T0/T1`);
    }
    const parentHashes = collectPhaseHashes(stage);
    measurements.parentPhaseHashes = parentHashes;
    // Env-sourced T0/T1 in the collected set must agree with the mandatory
    // env values (T2/T3 remain PS-side primary evidence, recorded only).
    if (parentHashes.T0) assert(String(parentHashes.T0).toLowerCase() === t0, "column A: collected T0 diverges from env");
    if (parentHashes.T1) assert(String(parentHashes.T1).toLowerCase() === t1, "column A: collected T1 diverges from env");
    assert(ownT2 !== null, `column A: tv.db unreadable at ${dbFile}`);
    assert(String(ownT2).toLowerCase() === t0, `column A: parent T0 != observed during-hash ${ownT2}`);
    const sidecarAbsent = {};
    for (const suffix of ["-wal", "-shm", "-journal"]) {
      sidecarAbsent[suffix] = !fs.existsSync(dbFile + suffix);
    }
    const sidecarsAbsent = Object.values(sidecarAbsent).every(Boolean);
    assert(sidecarsAbsent,
      `column A: tv.db sidecar files must be absent (-wal/-shm/-journal): ${JSON.stringify(sidecarAbsent)}`);
    // Supplementary Node-side plugins/FuguTv recursive listing + SHA-256
    // (PS protected-snapshot manifest remains canonical; see helper).
    const pluginDirManifest = collectPluginDirManifest(stage);
    assert(pluginDirManifest.tmpFiles.length === 0,
      `column A: .tmp files under plugins/FuguTv/: ${pluginDirManifest.tmpFiles.join(",")}`);
    const listed = await listTvIds(ctx, handle1);
    assert(listed.ids.length === 3, `installed TVs in restart-check=${listed.ids.length}, want 3`);
    columns.A = {
      dbMode: status.dbMode,
      classification: status.classification,
      installed: listed.ids.length,
      parentHashes: { t0, t1 },
      launchContextHashes: launchSets,
      launchContextMatchesEnv: true,
      ownHashDuring: ownT2,
      sidecarAbsent,
      sidecarFilesAbsent: sidecarsAbsent,
      pluginDirManifest,
      expectationTable: computeExpectationTable(),
    };

    // Read-only write refusal: queue add near an installed TV must refuse.
    const plot = plotDef(1);
    await teleportFacing(ctx, handle1, plot.standPoint, {
      x: plot.clicked.x + 0.5, y: plot.clicked.y + 0.5, z: plot.clicked.z + 0.5,
    });
    const writeLines = await botCommand(ctx, handle1, `/tv queue add ${FIXTURE_MEDIA_ID}`, {
      timeoutMs: 15_000,
      until: (ls) => ls.some((l) => l.includes("tv queue add:") || l.includes("tv: rejected")),
    });
    const writeJoined = writeLines.join(" | ");
    assert(!writeJoined.includes("tv queue add: accepted") && /rejected|unavailable/.test(writeJoined),
      `restart-check queue add must refuse writes: ${writeJoined.slice(0, 300)}`);
    columns.A.writeRefusedInRo = writeJoined.slice(0, 200);
    columns.A.immutable = status.dbMode === "ro" && sidecarsAbsent && String(ownT2).toLowerCase() === t0 && t0 === t1
      && pluginDirManifest.tmpFiles.length === 0;
    columns.A.query_only = status.dbMode === "ro"
      && status.classification.every((row) => row.uOld === 0 && row.iClassified === 0)
      && columns.A.writeRefusedInRo.length > 0;
    assert(columns.A.immutable, "column A: immutable evidence incomplete");
    assert(columns.A.query_only, "column A: query_only evidence incomplete");

    // Column C requires a non-empty persisted map (no vacuous pass);
    // column D requires a non-empty all-zero boot API map.
    assert(snapshotDuring.persistedCasReservations
      && Object.keys(snapshotDuring.persistedCasReservations).length > 0,
      `column C: persistedCasReservations during restart-check must be a non-empty map: ${JSON.stringify(snapshotDuring.persistedCasReservations)}`);
    columns.C = {
      persistedDuring: snapshotDuring.persistedCasReservations,
      persistedDuringNonEmpty: true,
    };
    const bootApiDuringCount = assertBootApiAllZero(snapshotDuring.bootApiInvocations, "column D during");
    columns.D = {
      bootApiDuring: snapshotDuring.bootApiInvocations,
      bootApiDuringNonEmpty: bootApiDuringCount > 0,
      allZeroDuring: true,
    };
    return { dbMode: "ro", classificationZero: true, installed: 3, parentHashes: { t0, t1 } };
  });

  await runStep(ctx, "restart-column-b", async () => {
    // ③ terminal snapshot lives in the sibling main evidence directory.
    const { mainDir, candidates } = findLatestMainScenarioResult(stage);
    assert(candidates.length >= 1, `③ scenario-result not found under ${mainDir}`);
    const third = readJsonFile(candidates[0]);
    assert(third.ok, `③ scenario-result unreadable: ${third.error}`);
    const thirdSnapshot = third.value?.measurements?.coreBusinessSnapshotFinal;
    assert(thirdSnapshot, "③ scenario-result lacks measurements.coreBusinessSnapshotFinal");
    // Full projection comparison (balance/mailbox/trader detail, not counts
    // only) plus SHA-256 fingerprints of the projections and of the
    // fixed-window trade aggregation.
    const mismatch = [];
    const fingerprints = {};
    const mailboxEntryFingerprints = {};
    for (const name of [config.bot1, config.bot2]) {
      const before = playerProjection(thirdSnapshot.players?.[name]);
      const now = playerProjection(snapshotDuring.players?.[name]);
      if (!before || !now) { mismatch.push(`${name}:missing`); continue; }
      const fpBefore = fingerprintOf(before);
      const fpNow = fingerprintOf(now);
      fingerprints[name] = { third: fpBefore, during: fpNow, equal: fpBefore === fpNow };
      if (fpBefore !== fpNow) mismatch.push(`${name}:projection`);
      if (before.balance?.amountMinor !== now.balance?.amountMinor) mismatch.push(`${name}:balance`);
      if (before.mailbox?.count !== now.mailbox?.count) mismatch.push(`${name}:mailbox`);
      if (before.trader?.blocksUnlocked !== now.trader?.blocksUnlocked) mismatch.push(`${name}:trader-blocks`);
      // Mailbox-entry detail fingerprint (entitlementId/status/type/
      // payloadSha256) is mandatory even when both lists are empty: the
      // fingerprint is always computed and compared, never skipped.
      const entryFpThird = fingerprintOf(before.mailboxEntries);
      const entryFpDuring = fingerprintOf(now.mailboxEntries);
      mailboxEntryFingerprints[name] = {
        third: entryFpThird, during: entryFpDuring,
        equal: entryFpThird === entryFpDuring,
        thirdCount: before.mailboxEntries.length,
        duringCount: now.mailboxEntries.length,
      };
      if (entryFpThird !== entryFpDuring) mismatch.push(`${name}:mailboxEntries`);
      if (before.mailbox?.apiOk && before.mailboxEntries.length !== before.mailbox?.count) {
        mismatch.push(`${name}:mailboxEntriesThirdCount`);
      }
      if (now.mailbox?.apiOk && now.mailboxEntries.length !== now.mailbox?.count) {
        mismatch.push(`${name}:mailboxEntriesDuringCount`);
      }
    }
    if (!snapshotDuring.trade?.apiOk) mismatch.push("trade:apiNotOk");
    if (!thirdSnapshot.trade?.apiOk) mismatch.push("tradeThird:apiNotOk");
    const tradeThird = { apiOk: thirdSnapshot.trade?.apiOk ?? null, entries: thirdSnapshot.trade?.entries ?? null };
    const tradeDuring = { apiOk: snapshotDuring.trade?.apiOk ?? null, entries: snapshotDuring.trade?.entries ?? null };
    const tradeFpThird = fingerprintOf(tradeThird);
    const tradeFpDuring = fingerprintOf(tradeDuring);
    if (tradeFpThird !== tradeFpDuring) mismatch.push("trade:entries");
    // The comparison window must be the identical range seeded from ③ in
    // restart-preconditions; a re-minted window would silently widen/narrow
    // the trade aggregation being compared here.
    const thirdFixedWindow = normalizeFixedWindow(third.value?.measurements?.fixedWindow);
    const duringFixedWindow = normalizeFixedWindow(ctx.measurements.fixedWindow);
    const fixedWindowEqual = fixedWindowsEqual(thirdFixedWindow, duringFixedWindow);
    if (!fixedWindowEqual) mismatch.push("fixedWindow");
    // AVAILABLE mailbox detail per bot derived from the snapshots' mailbox
    // entry projections. Never call `tv verify my-mailbox` here: it is gated
    // on phase "main" (gateFreshAsync(ctx, true),
    // TvVerifyCommandHandler.java:663) and always rejected in restart-check,
    // while core-business-snapshot gates on the current phase (:854) and its
    // mailboxEntries detail was already fingerprint-compared above.
    const mailboxDetail = {};
    for (const name of [config.bot1, config.bot2]) {
      const detail = mailboxDetailFromSnapshot(snapshotDuring.players?.[name]);
      assert(detail.observedStatusScope === "AVAILABLE_ONLY",
        `column B: ${name} mailbox scope=${detail.observedStatusScope}, want AVAILABLE_ONLY`);
      assert(detail.entryCount === detail.count,
        `column B: ${name} mailbox entry detail ${detail.entryCount} != snapshot count ${detail.count}`);
      mailboxDetail[name] = detail;
    }
    columns.B = {
      thirdResultFile: path.basename(candidates[0]),
      mismatches: mismatch,
      bot1: playerProjection(snapshotDuring.players[config.bot1]),
      bot2: playerProjection(snapshotDuring.players[config.bot2]),
      bot1Third: playerProjection(thirdSnapshot.players?.[config.bot1]),
      bot2Third: playerProjection(thirdSnapshot.players?.[config.bot2]),
      fingerprints,
      mailboxEntryFingerprints,
      tradeThird, tradeDuring,
      tradeFingerprints: { third: tradeFpThird, during: tradeFpDuring, equal: tradeFpThird === tradeFpDuring },
      fixedWindow: {
        third: thirdFixedWindow, during: duringFixedWindow, equal: fixedWindowEqual,
        source: ctx.measurements.fixedWindowSource ?? null,
      },
      mailboxDetail,
    };
    assert(mismatch.length === 0, `column B mismatches vs ③: ${mismatch.join(",")}`);
    // Column C: non-empty map, exactly equal to ③.
    assert(thirdSnapshot.persistedCasReservations
      && Object.keys(thirdSnapshot.persistedCasReservations).length > 0,
      `column C: ③ persistedCasReservations must be a non-empty map: ${JSON.stringify(thirdSnapshot.persistedCasReservations)}`);
    columns.C.thirdPersisted = thirdSnapshot.persistedCasReservations;
    columns.C.equalToThird = mapsEqual(columns.C.thirdPersisted, columns.C.persistedDuring);
    assert(columns.C.equalToThird,
      `column C: persistedCasReservations diverged from ③ (${JSON.stringify(columns.C.thirdPersisted)} vs ${JSON.stringify(columns.C.persistedDuring)})`);
    return {
      mismatches: mismatch,
      tradeFingerprints: columns.B.tradeFingerprints,
      mailboxCounts: Object.fromEntries(Object.entries(mailboxDetail).map(([k, v]) => [k, v.count])),
    };
  });

  await runStep(ctx, "restart-finalize-columns", async () => {
    const final = await snapshotDiag(ctx);
    const bootApiFinalCount = assertBootApiAllZero(final.bootApiInvocations, "column D final");
    assert(final.persistedCasReservations
      && Object.keys(final.persistedCasReservations).length > 0,
      `column C: final persistedCasReservations must be non-empty: ${JSON.stringify(final.persistedCasReservations)}`);
    assert(mapsEqual(final.persistedCasReservations, columns.C.persistedDuring),
      "column C: final diag persistedCasReservations diverged from during map (increment must be 0)");
    const endSnapshot = await coreBusinessSnapshot(ctx);
    assert(endSnapshot.persistedCasReservations
      && Object.keys(endSnapshot.persistedCasReservations).length > 0,
      "column C: end persistedCasReservations must be non-empty");
    assertBootApiAllZero(endSnapshot.bootApiInvocations, "column D end");
    assert(mapsEqual(endSnapshot.persistedCasReservations, columns.C.persistedDuring),
      "column C: persistedCasReservations changed during restart-check (increment must be 0)");
    columns.C.persistedFinal = endSnapshot.persistedCasReservations;
    columns.C.incrementDuringRestart = 0;
    columns.C.unchangedDuringRestart = true;
    const dbFile = path.join(stage, "plugins", "FuguTv", "tv.db");
    const ownT3 = sha256File(dbFile);
    columns.A.ownHashAfter = ownT3;
    columns.A.ownHashStable = columns.A.ownHashDuring !== null
      && columns.A.ownHashDuring === ownT3;
    assert(columns.A.ownHashStable, "column A: tv.db hash changed during restart-check (T2 != T3)");
    assert(columns.A.parentHashes.t0 === String(columns.A.ownHashDuring).toLowerCase(),
      "column A: parent T0 != observed during-hash");
    assert(columns.A.parentHashes.t1 === String(ownT3).toLowerCase(),
      "column A: parent T1 != observed after-hash");
    const sidecarAbsentFinal = {};
    for (const suffix of ["-wal", "-shm", "-journal"]) {
      sidecarAbsentFinal[suffix] = !fs.existsSync(dbFile + suffix);
    }
    columns.A.sidecarAbsentFinal = sidecarAbsentFinal;
    assert(Object.values(sidecarAbsentFinal).every(Boolean),
      `column A: tv.db sidecar files present at end (-wal/-shm/-journal): ${JSON.stringify(sidecarAbsentFinal)}`);
    // Supplementary plugins/FuguTv listing at the end: no file may have been
    // added, removed or changed during restart-check, and no .tmp leftover
    // may exist (PS manifest remains canonical; this is recorded alongside).
    const pluginDirManifestFinal = collectPluginDirManifest(stage);
    const pluginDirComparison = comparePluginDirManifests(columns.A.pluginDirManifest, pluginDirManifestFinal);
    columns.A.pluginDirManifestFinal = pluginDirManifestFinal;
    columns.A.pluginDirComparisonDuringRestart = pluginDirComparison;
    assert(pluginDirManifestFinal.tmpFiles.length === 0,
      `column A: .tmp files under plugins/FuguTv/ at end: ${pluginDirManifestFinal.tmpFiles.join(",")}`);
    assert(pluginDirComparison.unchanged,
      `column A: plugins/FuguTv changed during restart-check: ${JSON.stringify(pluginDirComparison)}`);
    columns.A.immutable = columns.A.immutable === true && columns.A.ownHashStable
      && pluginDirComparison.unchanged && pluginDirManifestFinal.tmpFiles.length === 0;
    assert(columns.A.immutable, "column A: immutable evidence incomplete at end");
    columns.D.bootApiFinal = final.bootApiInvocations;
    columns.D.bootApiFinalNonEmpty = bootApiFinalCount > 0;
    columns.D.allZeroFinal = true;
    measurements.restartColumns = columns;
    return {
      A: "dbMode=ro, U/I=0, installed=3, hashes stable, immutable/query_only, no sidecars",
      B: "core public projection + fingerprints match ③",
      C: "persistedCasReservations non-empty, equal to ③ and unchanged (increment 0)",
      D: "bootApiInvocations non-empty and all 0",
    };
  });

  return measurements;
}

// ---------------------------------------------------------------------------
// Report + main
// ---------------------------------------------------------------------------

function buildReport(ctx, pass) {
  const config = ctx.config;
  const counters = ctx.counters;
  const expected = computeExpectationTable();
  const observed = {
    purchases: counters.purchases,
    returns: counters.returns,
    issued: counters.purchases + counters.returns,
    consumed: counters.placed,
    unspent: ctx.bots.get(config.bot1)
      ? tvItemInfos(ctx.bots.get(config.bot1).bot).length
      : null,
    installed: ctx.measurements.expectationTable?.installed
      ?? ctx.measurements.restartColumns?.A?.installed
      ?? null,
    mailboxAvailable: ctx.measurements.expectationTable?.mailboxAvailable
      ?? ctx.measurements.coreBusinessSnapshotFinal?.players?.[config.bot1]?.mailbox?.count
      ?? null,
    fullRefusals: counters.fullRefusals,
  };
  return {
    schema: "b234b-fugu-tv/scenario-result/v1",
    pass,
    mode: config.mode,
    stage: config.stage,
    bootLabelOrPhase: config.bootLabel,
    label: config.budgetLabel,
    outerRunId: config.outerRunId,
    launchNonce: config.launchNonce,
    expectedBootInstanceId: config.expectedBootInstanceId,
    deploymentId: config.deploymentId,
    paperPid: config.paperPid,
    isolationMode: config.isolationMode,
    startedAtEpochMs: ctx.budget.startedAtEpochMs,
    finishedAtEpochMs: Date.now(),
    budgetMs: config.budgetExpectedMs,
    budgetRemainingMs: ctx.budget.remainingMs(),
    steps: ctx.steps,
    failures: ctx.failures,
    unexpectedDisconnect: ctx.unexpectedDisconnect,
    socketSessions: ctx.socketSessions,
    ownershipGates: ctx.ownershipGates,
    wireDecodes: ctx.wireDecodes,
    expectationTable: { expected, observed },
    measurements: ctx.measurements,
    cleanup: ctx.cleanupRecord ?? { note: "cleanup record filled by main" },
  };
}

async function cleanup(ctx) {
  ctx.cleaningUp = true;
  const notes = [];
  const rawSockets = [];
  for (const handle of ctx.bots.values()) {
    if (handle.session) handle.session.plannedClose = true;
    if (handle.socket) rawSockets.push(handle.socket);
    try { handle.bot.quit("b234b scenario done"); } catch {
      try { handle.bot.end(); } catch { /* already gone */ }
    }
    notes.push(`bot quit requested: ${handle.username} session=${handle.session?.socketSessionId ?? "none"}`);
  }
  if (ctx.rcon) {
    if (ctx.rcon.socket) rawSockets.push(ctx.rcon.socket);
    ctx.rcon.close();
    notes.push("rcon socket destroy requested (planned)");
  }
  // Await every session close (bounded), then destroy anything still open.
  const currentSessions = ctx.socketSessions.filter((s) => s.closedAtEpochMs === null);
  const waitDeadline = Date.now() + 3000;
  while (ctx.socketSessions.some((s) => s.closedAtEpochMs === null) && Date.now() < waitDeadline) {
    await sleep(50);
  }
  let destroyed = 0;
  for (const sock of rawSockets) {
    try { if (!sock.destroyed) { sock.destroy(); destroyed += 1; } } catch { /* already gone */ }
  }
  if (destroyed > 0) notes.push(`destroyed ${destroyed} still-open socket(s) after quit wait`);
  const destroyDeadline = Date.now() + 1000;
  while (ctx.socketSessions.some((s) => s.closedAtEpochMs === null) && Date.now() < destroyDeadline) {
    await sleep(50);
  }
  const unclosed = currentSessions
    .filter((s) => s.closedAtEpochMs === null)
    .map((s) => s.socketSessionId);
  // Any session minted after the snapshot above (none expected) is also reported.
  for (const s of ctx.socketSessions) {
    if (s.closedAtEpochMs !== null) notes.push(`session ${s.socketSessionId} (${s.role}) closedAtEpochMs=${s.closedAtEpochMs}`);
  }
  ctx.cleanupRecord = {
    notes,
    unclosedSocketSessionIds: unclosed,
    budgetElapsedMs: ctx.budget.elapsedMs(),
    budgetRemainingMs: ctx.budget.remainingMs(),
    budgetExceeded: ctx.budget.remainingMs() <= 0,
    atEpochMs: Date.now(),
  };
}

async function main() {
  if (process.argv.includes("--self-check")) {
    const result = runSelfCheck();
    console.log(JSON.stringify(result, null, 2));
    process.exitCode = result.pass ? 0 : 3;
    return;
  }
  const config = readConfig();
  const ctx = createContext(config);
  const configErrors = validateConfig(config);
  let pass = false;
  try {
    if (configErrors.length) {
      throw new Error(`CONFIG_INVALID: ${configErrors.join("; ")}`);
    }
    const logPath = config.stageRealPath
      ? path.join(config.stageRealPath, "logs", "latest.log")
      : null;
    if (logPath && fs.existsSync(logPath)) ctx.logTail = openLog(logPath, 0);
    // Pre-load mineflayer before any ownership gate so the dynamic import
    // can never age the 2,000 ms gate freshness window.
    await loadMineflayer();
    ctx.rcon = new SelfContainedRcon(ctx);
    await runStep(ctx, "connect-rcon", () => ctx.rcon.connect());
    if (config.mode === "general") {
      await runGeneralScenario(ctx);
    } else if (config.mode === "verify-main") {
      await runVerifyMainScenario(ctx);
    } else if (config.mode === "restart-check") {
      await runRestartCheckScenario(ctx);
    } else {
      throw new Error(`unknown mode ${config.mode}`);
    }
    assert(ctx.unexpectedDisconnect === null,
      `unexpected disconnect recorded: ${JSON.stringify(ctx.unexpectedDisconnect)}`);
    pass = ctx.failures.length === 0;
  } catch (err) {
    noteFailure(ctx, `SCENARIO_FAILED: ${String(err?.message ?? err)}`);
    pass = false;
  } finally {
    try { await cleanup(ctx); } catch (err) { noteFailure(ctx, `cleanup error: ${err?.message ?? err}`); pass = false; }
    // Mandatory final budget gate before any success determination.
    let budgetOk = true;
    try {
      ctx.budget.check("final");
    } catch (err) {
      budgetOk = false;
      noteFailure(ctx, `BUDGET_FINAL_FAILED: ${String(err?.message ?? err)}`);
    }
    // Socket-session evidence must satisfy the PS contract before passing.
    let socketsOk = true;
    if (ctx.socketSessions.length > 0) {
      const sockVerdict = validateSocketSessions(ctx.socketSessions);
      ctx.socketSessionValidation = sockVerdict;
      if (!sockVerdict.ok) {
        socketsOk = false;
        noteFailure(ctx, `SOCKET_SESSIONS_INVALID: ${sockVerdict.reasons.join("; ")}`);
      }
    }
    const reportPass = pass && ctx.failures.length === 0 && budgetOk && socketsOk;
    const report = buildReport(ctx, reportPass);
    const label = String(config.bootLabel || config.budgetLabel || config.mode).replace(/[\\/]/g, "-");
    const outPath = path.join(config.evidenceDir, `scenario-result-${label}-${config.launchNonce}.json`);
    let writeOk = false;
    try {
      writeReport(outPath, report);
      writeOk = true;
    } catch (err) {
      noteFailure(ctx, `writeReport failed for ${outPath}: ${String(err?.message ?? err)}`);
      writeFatalStderr(`failed to write evidence report ${outPath}: ${err?.message ?? err}`);
      writeOk = false;
    }
    process.exitCode = report.pass && writeOk && budgetOk ? 0 : 3;
  }
}

const runningAsScript = (() => {
  try {
    const entry = process.argv[1];
    if (!entry) return false;
    return path.resolve(entry) === fileURLToPath(import.meta.url);
  } catch {
    return false;
  }
})();

if (runningAsScript) {
  main().catch((err) => {
    writeFatalStderr(`b234b-fugu-tv fatal: ${err?.message ?? err}`);
    process.exitCode = 3;
  }).finally(() => {
    // mineflayer timers can keep the event loop alive long after main()
    // finishes (even on failure), so exit explicitly with the recorded code.
    // writeReport above is a synchronous write, so nothing is lost.
    // --self-check keeps the traditional exitCode-only termination (it loads
    // no mineflayer and must not risk truncating its stdout JSON).
    if (!process.argv.includes("--self-check")) {
      process.exit(process.exitCode ?? 0);
    }
  });
}
