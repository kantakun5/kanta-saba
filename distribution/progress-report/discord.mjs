export const DISCORD_USERNAME = "Fugu 進捗";
export const CONTENT_LIMIT = 2000;
export const DISCORD_FILE_LIMIT = 10;

export function withWait(url) {
  return url.includes("?") ? `${url}&wait=true` : `${url}?wait=true`;
}

export function splitContent(text, limit = CONTENT_LIMIT) {
  const src = String(text ?? "").replace(/\r\n/g, "\n").replace(/\r/g, "\n");
  if (limit < 1) throw new Error("limit must be positive");
  if (src.length <= limit) return [src];

  const chunks = [];
  let buf = "";
  const flush = () => {
    if (buf.length > 0) {
      chunks.push(buf);
      buf = "";
    }
  };
  const append = (piece, sep) => {
    if (piece.length === 0) return;
    if (buf.length === 0) {
      buf = piece;
      return;
    }
    if (sep.length > 0 && buf.length + sep.length + piece.length <= limit) {
      buf += sep + piece;
      return;
    }
    flush();
    buf = piece;
  };

  for (const para of src.split(/\n(?:[ \t]*\n)+/)) {
    if (para.length === 0) continue;
    if (para.length <= limit) {
      append(para, "\n\n");
      continue;
    }
    flush();
    for (const line of para.split("\n")) {
      if (line.length === 0) continue;
      if (line.length <= limit) {
        append(line, "\n");
        continue;
      }
      flush();
      for (let i = 0; i < line.length; i += limit) {
        append(line.slice(i, i + limit), "");
        flush();
      }
    }
  }
  flush();
  if (chunks.length === 0) {
    for (let i = 0; i < src.length; i += limit) chunks.push(src.slice(i, i + limit));
  }
  return chunks;
}

export function buildPayload(content, files) {
  const payload = {
    content,
    username: DISCORD_USERNAME,
    allowed_mentions: { parse: [] },
  };
  if (files && files.length) {
    payload.attachments = files.map((file, index) => ({
      id: index,
      filename: file.filename,
    }));
  }
  return payload;
}

export function planMessages(text, files, limit = CONTENT_LIMIT) {
  let chunks = splitContent(text, limit).filter((chunk) => chunk.length > 0);
  if (chunks.length === 0) chunks = [""];
  const attached = (files || []).slice(0, DISCORD_FILE_LIMIT);
  return chunks.map((content, index) => ({
    content,
    files: index === 0 ? attached : [],
  }));
}

function defaultSleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function postOne({ endpoint, message, fetch: fetchImpl, sleep }) {
  const send = () => {
    const form = new FormData();
    form.append("payload_json", JSON.stringify(buildPayload(message.content, message.files)));
    for (let i = 0; i < message.files.length; i++) {
      const file = message.files[i];
      const blob = new Blob([file.bytes], { type: file.contentType || "image/png" });
      form.append(`files[${i}]`, blob, file.filename);
    }
    return fetchImpl(endpoint, { method: "POST", body: form });
  };

  let response = await send();
  if (response.status === 429) {
    let waitMs = 1000;
    try {
      const body = await response.json();
      const seconds = Number(body?.retry_after);
      if (Number.isFinite(seconds) && seconds >= 0) waitMs = Math.min(seconds * 1000, 60_000);
    } catch {
      waitMs = 1000;
    }
    await sleep(waitMs);
    response = await send();
  }
  const raw = await response.text();
  if (!response.ok) {
    const error = new Error(`Discord HTTP ${response.status}`);
    error.status = response.status;
    throw error;
  }
  let json;
  try {
    json = JSON.parse(raw);
  } catch {
    throw new Error("Discord response is not JSON");
  }
  if (json.id == null || json.id === "") throw new Error("Discord response missing id");
  return String(json.id);
}

export async function postDiscord({
  url,
  text,
  files,
  fetch: fetchImpl,
  sleep = defaultSleep,
  limit = CONTENT_LIMIT,
}) {
  const endpoint = withWait(url);
  const messages = planMessages(text, files, limit);
  const ids = [];
  try {
    for (const message of messages) {
      ids.push(await postOne({ endpoint, message, fetch: fetchImpl, sleep }));
    }
    return { ids, messages };
  } catch (error) {
    error.postedIds = ids;
    throw error;
  }
}
