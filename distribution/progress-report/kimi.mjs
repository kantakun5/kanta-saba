export const DEFAULT_MODEL = "kimi-k2.7-code";
export const DEFAULT_BASE = "https://api.moonshot.ai/v1";
export const KIMI_TIMEOUT_MS = 120_000;

export function stripFences(text) {
  let value = String(text ?? "").trim();
  if (!value.startsWith("```")) return value;
  const newline = value.indexOf("\n");
  if (newline < 0) {
    return value.replace(/^```[a-zA-Z0-9_+-]*\s?/, "").replace(/```$/, "").trim();
  }
  value = value.slice(newline + 1);
  if (value.endsWith("```")) value = value.slice(0, -3);
  return value.trim();
}

export function rewriteRequest(hits) {
  const lines = (hits || []).map((hit) => {
    const match = hit.match.length > 80 ? `${hit.match.slice(0, 80)}…` : hit.match;
    return `- ${hit.rule}: ${match}`;
  });
  return [
    "前の下書きは公開できません。次の表現が禁止パターンに当たりました。",
    ...lines,
    "これらを出さないように、同じ意味のまま書き直してください。説明や前置きは書かず、投稿する文だけを返してください。",
  ].join("\n");
}

export function kimiMessages(systemPrompt, material, extra) {
  const messages = [
    { role: "system", content: systemPrompt },
    { role: "user", content: JSON.stringify(material, null, 2) },
  ];
  if (extra?.previous) {
    messages.push({ role: "assistant", content: extra.previous });
    messages.push({ role: "user", content: rewriteRequest(extra.hits || []) });
  }
  return messages;
}

function isRetryableStatus(status) {
  return status === 429 || status >= 500;
}

function isRetryableError(error) {
  if (!error || error.retryable === false) return false;
  if (error.retryable === true) return true;
  const name = error.name || "";
  if (name === "TimeoutError" || name === "AbortError" || name === "TypeError") return true;
  if (error instanceof TypeError) return true;
  const code = error.cause?.code || error.code;
  return [
    "ECONNRESET",
    "ECONNREFUSED",
    "ENOTFOUND",
    "ETIMEDOUT",
    "EAI_AGAIN",
    "UND_ERR_CONNECT_TIMEOUT",
    "UND_ERR_HEADERS_TIMEOUT",
    "UND_ERR_BODY_TIMEOUT",
    "UND_ERR_SOCKET",
  ].includes(code);
}

export async function kimiChat({
  base,
  model,
  apiKey,
  messages,
  fetch: fetchImpl,
  timeoutMs = KIMI_TIMEOUT_MS,
}) {
  const root = String(base || "").replace(/\/+$/, "");
  const url = `${root}/chat/completions`;
  const body = JSON.stringify({ model, messages });
  let lastError = null;
  for (let attempt = 0; attempt < 2; attempt++) {
    try {
      const response = await fetchImpl(url, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${apiKey}`,
          "Content-Type": "application/json",
        },
        body,
        signal: AbortSignal.timeout(timeoutMs),
      });
      if (isRetryableStatus(response.status)) {
        await response.text().catch(() => "");
        lastError = new Error(`Kimi HTTP ${response.status}`);
        lastError.retryable = true;
        if (attempt === 0) continue;
        throw lastError;
      }
      if (!response.ok) {
        await response.text().catch(() => "");
        const error = new Error(`Kimi HTTP ${response.status}`);
        error.retryable = false;
        throw error;
      }
      const json = await response.json();
      const content = json?.choices?.[0]?.message?.content;
      if (typeof content !== "string") {
        const error = new Error("Kimi response missing content");
        error.retryable = false;
        throw error;
      }
      const text = stripFences(content);
      if (!text) {
        const error = new Error("Kimi response missing content");
        error.retryable = false;
        throw error;
      }
      return text;
    } catch (error) {
      lastError = error;
      if (attempt === 0 && isRetryableError(error)) continue;
      throw error;
    }
  }
  throw lastError ?? new Error("Kimi failed");
}
