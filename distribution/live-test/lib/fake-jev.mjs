import fs from "node:fs";
import http from "node:http";
import path from "node:path";

const LEVELS = [
  "Cut the price by 3 percent",
  "Cut the price by 2 percent",
  "Cut the price by 1 percent",
  "Leave the price unchanged at 0 percent",
  "Raise the price by 1 percent",
  "Raise the price by 2 percent",
  "Raise the price by 3 percent",
];

function scoreBody(ids, moveItem) {
  const answers = {};
  for (const id of ids) {
    const score = id === moveItem ? 5 : 3;
    const probabilities = {};
    const legend = {};
    for (let level = 0; level < LEVELS.length; level++) {
      probabilities[String(level)] = level === score ? 1 : 0;
      legend[String(level)] = LEVELS[level];
    }
    answers[id] = {
      type: "score",
      score,
      legend,
      probabilities,
      confidence: 1,
    };
  }
  return {
    model: "jev-1.13.0",
    answers,
    usage: { input_tokens: 40 + ids.length * 30, output_tokens: 4 + ids.length },
  };
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on("data", (chunk) => chunks.push(chunk));
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

function send(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8" });
  res.end(body);
}

/**
 * Fake TypeSafe System One. One catalog id (default minecraft:diamond) scores +2%.
 * Every other id scores 0%. POST /control {"item":"minecraft:emerald"} changes the mover.
 * GET /last-request returns the last /v1/systemone body. If FUGU_FAKE_JEV_REQUEST_FILE
 * is set, that body is also written there. The Authorization header is not stored.
 */
export function startFakeJev(port) {
  let moveItem = "minecraft:diamond";
  let lastRequestBody = "";

  function rememberRequest(raw) {
    lastRequestBody = raw;
    const requestFile = process.env.FUGU_FAKE_JEV_REQUEST_FILE;
    if (!requestFile) return;
    fs.mkdirSync(path.dirname(requestFile), { recursive: true });
    fs.writeFileSync(requestFile, raw, "utf8");
  }

  const server = http.createServer(async (req, res) => {
    try {
      const pathname = (req.url || "").split("?")[0];
      if (req.method === "GET" && pathname === "/last-request") {
        if (!lastRequestBody) {
          send(res, 404, { error: "no request yet" });
          return;
        }
        res.writeHead(200, { "Content-Type": "application/json; charset=utf-8" });
        res.end(lastRequestBody);
        return;
      }
      if (req.method === "POST" && req.url === "/control") {
        const raw = await readBody(req);
        const body = raw ? JSON.parse(raw) : {};
        if (typeof body.item === "string" && body.item.startsWith("minecraft:")) {
          moveItem = body.item;
        }
        send(res, 200, { ok: true, item: moveItem });
        return;
      }
      if (req.method === "POST" && req.url === "/v1/systemone") {
        const auth = req.headers.authorization || "";
        if (!auth.startsWith("Bearer ") || auth.length < 12) {
          send(res, 401, { error: "missing bearer" });
          return;
        }
        const raw = await readBody(req);
        rememberRequest(raw);
        const body = JSON.parse(raw);
        if (body.model !== "jev-1.13.0" || !body.questions || typeof body.questions !== "object") {
          send(res, 422, { error: "bad request" });
          return;
        }
        const ids = Object.keys(body.questions);
        for (const id of ids) {
          const q = body.questions[id];
          if (!q || q.type !== "score" || !Array.isArray(q.criteria) || q.criteria.length !== 7) {
            send(res, 422, { error: "bad score question" });
            return;
          }
        }
        send(res, 200, scoreBody(ids, moveItem));
        return;
      }
      send(res, 404, { error: "not found" });
    } catch (err) {
      send(res, 500, { error: "fake jev" });
    }
  });
  return new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(port, "127.0.0.1", () => {
      resolve({
        port,
        close() {
          return new Promise((done) => server.close(() => done()));
        },
      });
    });
  });
}
