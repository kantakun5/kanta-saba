import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath, pathToFileURL } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const DEFAULT_PORT = 4173;
const DEFAULT_HOST = "127.0.0.1";
const MAX_BODY_BYTES = 512 * 1024;
const ID_REGEX = /^[a-z0-9_-]{1,48}$/;
const LOOPBACK_HOSTS = new Set(["127.0.0.1", "localhost", "::1"]);

const MIME_TYPES = {
  ".html": "text/html; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".mjs": "application/javascript; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".png": "image/png",
  ".svg": "image/svg+xml",
  ".ico": "image/x-icon",
};

function parseArgs(argv) {
  let port = DEFAULT_PORT;
  let host = DEFAULT_HOST;
  let motionsDir = path.join(__dirname, "motions");
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === "--port" && i + 1 < argv.length) {
      const parsed = Number(argv[++i]);
      if (!Number.isInteger(parsed) || parsed < 0 || parsed > 65535) {
        throw new Error(`Invalid --port value: ${argv[i]}`);
      }
      port = parsed;
    } else if (arg === "--host" && i + 1 < argv.length) {
      host = String(argv[++i]).trim();
    } else if (arg === "--motions" && i + 1 < argv.length) {
      motionsDir = path.resolve(String(argv[++i]));
    }
  }
  if (!LOOPBACK_HOSTS.has(host)) {
    throw new Error(`Refusing non-loopback host "${host}". Only 127.0.0.1/localhost/::1 allowed.`);
  }
  return { port, host, motionsDir };
}

function sendJson(res, statusCode, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
  });
  res.end(body);
}

function sendError(res, statusCode, message) {
  sendJson(res, statusCode, { ok: false, error: message });
}

function readBody(req, maxBytes) {
  return new Promise((resolve, reject) => {
    let total = 0;
    let aborted = false;
    const chunks = [];
    req.on("data", (chunk) => {
      if (aborted) return;
      total += chunk.length;
      if (total > maxBytes) {
        aborted = true;
        req.pause();
        reject(Object.assign(new Error("Payload too large"), { statusCode: 413 }));
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (!aborted) resolve(Buffer.concat(chunks).toString("utf8"));
    });
    req.on("error", (err) => {
      if (!aborted) reject(err);
    });
  });
}

function getClientMotionsTargetDir() {
  const appData = process.env.APPDATA;
  if (!appData || !appData.trim()) return null;
  return path.join(appData, ".minecraft", "config", "fugu-companion", "motions");
}

function getBundledMotionsTargetDir() {
  const repoRoot = path.resolve(__dirname, "..", "..");
  const candidate = path.join(
    repoRoot,
    "fugu-companion-client",
    "src",
    "main",
    "resources",
    "fugu-companion",
    "motions"
  );
  try {
    if (fs.existsSync(candidate) && fs.statSync(candidate).isDirectory()) {
      return candidate;
    }
  } catch {
    return null;
  }
  return null;
}

function atomicWriteUtf8(targetPath, content) {
  const dir = path.dirname(targetPath);
  fs.mkdirSync(dir, { recursive: true });
  const rand = crypto.randomBytes(6).toString("hex");
  const tmpPath = path.join(dir, `.${path.basename(targetPath)}.tmp.${process.pid}.${Date.now()}.${rand}`);
  try {
    fs.writeFileSync(tmpPath, content, "utf8");
    fs.renameSync(tmpPath, targetPath);
  } finally {
    try {
      if (fs.existsSync(tmpPath)) fs.unlinkSync(tmpPath);
    } catch {
      // Ignore temp cleanup failure
    }
  }
}

function resolveSafeMotionPath(motionsDir, id) {
  if (!ID_REGEX.test(id)) return null;
  const resolvedDir = path.resolve(motionsDir);
  const candidate = path.resolve(resolvedDir, `${id}.json`);
  const rel = path.relative(resolvedDir, candidate);
  if (rel.startsWith("..") || path.isAbsolute(rel) || rel !== `${id}.json`) {
    return null;
  }
  return candidate;
}

const JOB_ORDER = ["hunter", "warrior", "mage", "assassin", "priest", "necromancer"];

function motionSortTuple(id, jobHint) {
  const prefix = String(id || "").split("_")[0];
  const job = JOB_ORDER.includes(jobHint) ? jobHint : prefix;
  const jobIdx = JOB_ORDER.indexOf(job);
  const jobRank = jobIdx === -1 ? JOB_ORDER.length : jobIdx;
  const suffix = id.startsWith(`${job}_`) ? id.slice(job.length + 1) : id;

  let catRank = 3;
  let subRank = 0;
  if (suffix.startsWith("basic")) {
    catRank = 0;
    const m = /^basic_(\d+)$/.exec(suffix);
    subRank = m ? Number(m[1]) : 99;
  } else if (suffix === "heavy") {
    catRank = 1;
    subRank = 0;
  } else if (suffix === "heavy_combo") {
    catRank = 1;
    subRank = 1;
  } else if (suffix.startsWith("heavy")) {
    catRank = 1;
    subRank = 99;
  } else if (suffix === "dodge") {
    catRank = 2;
    subRank = 0;
  } else if (suffix === "just_dodge") {
    catRank = 2;
    subRank = 1;
  } else if (suffix === "dash_attack") {
    catRank = 3;
    subRank = 0;
  } else if (suffix === "plunge") {
    catRank = 3;
    subRank = 1;
  } else if (suffix === "ult") {
    catRank = 4;
    subRank = 0;
  } else if (suffix === "ult_evolved") {
    catRank = 5;
    subRank = 0;
  } else {
    catRank = 3;
    subRank = 2;
  }
  return [jobRank, catRank, subRank];
}

function compareMotions(aId, aJob, bId, bJob) {
  const ta = motionSortTuple(aId, aJob);
  const tb = motionSortTuple(bId, bJob);
  for (let i = 0; i < ta.length; i += 1) {
    if (ta[i] !== tb[i]) return ta[i] - tb[i];
  }
  return aId.localeCompare(bId);
}

function listMotionFiles(motionsDir) {
  if (!fs.existsSync(motionsDir)) return [];
  const entries = fs.readdirSync(motionsDir, { withFileTypes: true });
  const files = [];
  for (const entry of entries) {
    if (!entry.isFile() || !entry.name.endsWith(".json")) continue;
    const id = entry.name.slice(0, -5);
    if (!ID_REGEX.test(id)) continue;
    files.push({ id, filePath: path.join(motionsDir, entry.name) });
  }
  files.sort((a, b) => compareMotions(a.id, undefined, b.id, undefined));
  return files;
}

function validateMotionPayload(data, expectedId) {
  if (!data || typeof data !== "object" || Array.isArray(data)) {
    return "Body must be a JSON object";
  }
  if (data.schemaVersion !== 1) {
    return "schemaVersion must equal 1";
  }
  if (typeof data.id !== "string" || data.id !== expectedId) {
    return `id must match "${expectedId}"`;
  }
  if (!Number.isFinite(data.fps) || data.fps <= 0) {
    return "fps must be a positive number";
  }
  if (!Number.isInteger(data.totalFrames) || data.totalFrames <= 0) {
    return "totalFrames must be a positive integer";
  }
  if (!data.bones || typeof data.bones !== "object" || Array.isArray(data.bones)) {
    return "bones must be an object";
  }
  return null;
}

export function createStudioServer({ motionsDir, publicDir, threeRoot } = {}) {
  const resolvedMotionsDir = path.resolve(motionsDir || path.join(__dirname, "motions"));
  const resolvedPublicDir = path.resolve(publicDir || path.join(__dirname, "public"));
  const realPublicDir = fs.existsSync(resolvedPublicDir) ? fs.realpathSync(resolvedPublicDir) : resolvedPublicDir;
  const resolvedThreeRoot = path.resolve(threeRoot || path.join(__dirname, "..", "live-test", "node_modules", "three"));

  const threeModulePath = path.join(resolvedThreeRoot, "build", "three.module.js");
  const orbitControlsPath = path.join(resolvedThreeRoot, "examples", "jsm", "controls", "OrbitControls.js");

  fs.mkdirSync(resolvedMotionsDir, { recursive: true });

  const server = http.createServer(async (req, res) => {
    try {
      const urlObj = new URL(req.url || "/", "http://127.0.0.1");
      let pathname;
      try {
        pathname = decodeURIComponent(urlObj.pathname);
      } catch {
        sendError(res, 400, "Malformed URL encoding");
        return;
      }
      const method = (req.method || "GET").toUpperCase();

      if (method === "GET" && pathname === "/api/health") {
        const files = listMotionFiles(resolvedMotionsDir);
        sendJson(res, 200, {
          ok: true,
          motionsDir: resolvedMotionsDir,
          count: files.length,
        });
        return;
      }

      if (method === "GET" && pathname === "/api/motions") {
        const files = listMotionFiles(resolvedMotionsDir);
        const list = [];
        for (const { id, filePath } of files) {
          try {
            const parsed = JSON.parse(fs.readFileSync(filePath, "utf8"));
            list.push({
              id: parsed.id || id,
              name: parsed.name || id,
              job: parsed.job || "hunter",
              totalFrames: Number(parsed.totalFrames) || 60,
              fps: Number(parsed.fps) || 60,
              weapon: parsed.weapon || "DIAMOND_SWORD",
            });
          } catch {
            // Skip malformed files in listing
          }
        }
        list.sort((a, b) => compareMotions(a.id, a.job, b.id, b.job));
        sendJson(res, 200, list);
        return;
      }

      if (pathname.startsWith("/api/motions/")) {
        const id = pathname.slice("/api/motions/".length);
        const filePath = resolveSafeMotionPath(resolvedMotionsDir, id);
        if (!filePath) {
          sendError(res, 400, "Invalid motion id");
          return;
        }

        if (method === "GET") {
          if (!fs.existsSync(filePath)) {
            sendError(res, 404, "Motion not found");
            return;
          }
          const raw = fs.readFileSync(filePath, "utf8");
          res.writeHead(200, {
            "Content-Type": "application/json; charset=utf-8",
            "Cache-Control": "no-store",
          });
          res.end(raw);
          return;
        }

        if (method === "PUT") {
          const rawBody = await readBody(req, MAX_BODY_BYTES);
          let parsed;
          try {
            parsed = JSON.parse(rawBody);
          } catch {
            sendError(res, 400, "Invalid JSON body");
            return;
          }
          const errMsg = validateMotionPayload(parsed, id);
          if (errMsg) {
            sendError(res, 400, errMsg);
            return;
          }
          const syncBundledFromBody = parsed?.syncBundled === true;
          if (parsed && Object.prototype.hasOwnProperty.call(parsed, "syncBundled")) {
            delete parsed.syncBundled;
          }
          const formatted = `${JSON.stringify(parsed, null, 2)}\n`;
          atomicWriteUtf8(filePath, formatted);

          let synced = false;
          let targetPath = null;
          if (urlObj.searchParams.get("syncClient") === "1") {
            const targetDir = getClientMotionsTargetDir();
            if (targetDir) {
              const safeTarget = resolveSafeMotionPath(targetDir, id);
              if (safeTarget) {
                targetPath = safeTarget;
                atomicWriteUtf8(targetPath, formatted);
                synced = true;
              }
            }
          }
          let bundledSynced = false;
          let bundledPath = null;
          if (urlObj.searchParams.get("syncBundled") === "1" || syncBundledFromBody) {
            const bundledDir = getBundledMotionsTargetDir();
            if (bundledDir) {
              const safeBundled = resolveSafeMotionPath(bundledDir, id);
              if (safeBundled) {
                bundledPath = safeBundled;
                atomicWriteUtf8(bundledPath, formatted);
                bundledSynced = true;
              }
            }
          }
          sendJson(res, 200, { ok: true, id, synced, targetPath, bundledSynced, bundledPath });
          return;
        }

        sendError(res, 405, "Method not allowed");
        return;
      }

      if (method === "POST" && pathname === "/api/sync-all") {
        let syncBundled = urlObj.searchParams.get("syncBundled") === "1";
        if (!syncBundled) {
          try {
            const rawBody = await readBody(req, 16 * 1024);
            if (rawBody.trim()) {
              const bodyObj = JSON.parse(rawBody);
              if (bodyObj?.syncBundled === true) syncBundled = true;
            }
          } catch (err) {
            if (err?.statusCode === 413) throw err;
            // Ignore optional body parse errors
          }
        }
        const files = listMotionFiles(resolvedMotionsDir);
        const targetDir = getClientMotionsTargetDir();
        let syncedCount = 0;
        if (targetDir) {
          fs.mkdirSync(targetDir, { recursive: true });
          for (const { id, filePath } of files) {
            const safeTarget = resolveSafeMotionPath(targetDir, id);
            if (!safeTarget) continue;
            const content = fs.readFileSync(filePath, "utf8");
            atomicWriteUtf8(safeTarget, content);
            syncedCount += 1;
          }
        }
        const bundledDir = syncBundled ? getBundledMotionsTargetDir() : null;
        let bundledCount = 0;
        if (bundledDir) {
          for (const { id, filePath } of files) {
            const safeBundled = resolveSafeMotionPath(bundledDir, id);
            if (!safeBundled) continue;
            const content = fs.readFileSync(filePath, "utf8");
            atomicWriteUtf8(safeBundled, content);
            bundledCount += 1;
          }
        }
        sendJson(res, 200, { ok: true, syncedCount, targetDir, bundledCount, bundledDir });
        return;
      }

      if (method === "GET" && pathname === "/vendor/three/three.module.js") {
        if (!fs.existsSync(threeModulePath)) {
          sendError(res, 404, "three.module.js not found");
          return;
        }
        res.writeHead(200, {
          "Content-Type": "application/javascript; charset=utf-8",
          "Cache-Control": "public, max-age=3600",
        });
        fs.createReadStream(threeModulePath).pipe(res);
        return;
      }

      if (method === "GET" && pathname === "/vendor/three/OrbitControls.js") {
        if (!fs.existsSync(orbitControlsPath)) {
          sendError(res, 404, "OrbitControls.js not found");
          return;
        }
        const raw = fs.readFileSync(orbitControlsPath, "utf8");
        const rewritten = raw.replace(/from\s+['"]three['"]/g, "from '/vendor/three/three.module.js'");
        res.writeHead(200, {
          "Content-Type": "application/javascript; charset=utf-8",
          "Cache-Control": "public, max-age=3600",
        });
        res.end(rewritten);
        return;
      }

      if (method === "GET" || method === "HEAD") {
        if (pathname.includes("\0") || pathname.includes("\\")) {
          sendError(res, 403, "Forbidden");
          return;
        }
        const relReq = pathname === "/" ? "index.html" : pathname.replace(/^\/+/, "");
        if (!relReq || relReq.split("/").some((seg) => seg === "..")) {
          sendError(res, 403, "Forbidden");
          return;
        }
        const candidate = path.resolve(resolvedPublicDir, relReq);
        const rel = path.relative(resolvedPublicDir, candidate);
        if (!rel || rel === ".." || rel.startsWith(`..${path.sep}`) || path.isAbsolute(rel)) {
          sendError(res, 403, "Forbidden");
          return;
        }
        let stat;
        try {
          stat = fs.statSync(candidate);
        } catch {
          sendError(res, 404, "Not found");
          return;
        }
        if (!stat.isFile()) {
          sendError(res, 404, "Not found");
          return;
        }
        const realCandidate = fs.realpathSync(candidate);
        const realRel = path.relative(realPublicDir, realCandidate);
        if (!realRel || realRel === ".." || realRel.startsWith(`..${path.sep}`) || path.isAbsolute(realRel)) {
          sendError(res, 403, "Forbidden");
          return;
        }
        const ext = path.extname(realCandidate).toLowerCase();
        res.writeHead(200, {
          "Content-Type": MIME_TYPES[ext] || "application/octet-stream",
          "Content-Length": String(stat.size),
          "Cache-Control": "no-store",
          "X-Content-Type-Options": "nosniff",
        });
        if (method === "HEAD") {
          res.end();
          return;
        }
        const stream = fs.createReadStream(realCandidate);
        stream.on("error", () => {
          if (!res.headersSent) {
            sendError(res, 500, "Failed to read static file");
          } else if (!res.writableEnded) {
            res.end();
          }
        });
        stream.pipe(res);
        return;
      }

      sendError(res, 404, "Not found");
    } catch (err) {
      const code = err && Number.isInteger(err.statusCode) ? err.statusCode : 500;
      if (code === 413) {
        res.once("finish", () => {
          try { req.destroy(); } catch {}
        });
      }
      if (!res.headersSent) {
        sendError(res, code, err?.message || "Internal error");
      } else if (!res.writableEnded) {
        res.end();
      }
    }
  });

  return server;
}

const isMain = process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url;
if (isMain) {
  const { port, host, motionsDir } = parseArgs(process.argv.slice(2));
  const server = createStudioServer({ motionsDir });
  server.listen(port, host, () => {
    const addr = server.address();
    const actualPort = typeof addr === "object" && addr ? addr.port : port;
    console.log(`COMBAT_STUDIO_READY http://${host}:${actualPort} motions=${motionsDir}`);
  });

  const shutdown = () => {
    server.close(() => process.exit(0));
    setTimeout(() => process.exit(0), 500).unref();
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
}
