import { cleanSecret } from "./secrets.mjs";

function word(text) {
  return new RegExp(`(?<![A-Za-z0-9_])${text}(?![A-Za-z0-9_])`, "i");
}

const FRIENDS_RULES = [
  ["batch-id", /B-\d{3}/i],
  ["module", /fugu-[a-z]/i],
  ["drive-path", /[A-Za-z]:\\/],
  ["url", /https?:\/\//i],
  ["extension", /\.(?:java|mjs|ps1|md|yml|json)\b/i],
  ["jev", word("jev")],
  ["typesafe", word("typesafe")],
  ["kimi", word("kimi")],
  ["moonshot", word("moonshot")],
  ["kanntakun05", word("kanntakun05")],
  ["poterian0818", word("poterian0818")],
  ["kantatest", word("kantatest")],
  ["sato", word("sato")],
  ["ttmhs417", word("ttmhs417")],
  ["fugubot", /fugubot/i],
  ["token", word("token")],
  ["api-key", /(?<![A-Za-z0-9_])api(?:_key| key|key)(?![A-Za-z0-9_])/i],
];

export function friendsDenyHits(text) {
  const value = String(text ?? "");
  const hits = [];
  for (const [rule, pattern] of FRIENDS_RULES) {
    const flags = pattern.flags.includes("g") ? pattern.flags : `${pattern.flags}g`;
    const re = new RegExp(pattern.source, flags);
    const seen = new Set();
    let match;
    while ((match = re.exec(value)) !== null) {
      if (match[0].length === 0) {
        re.lastIndex += 1;
        continue;
      }
      const found = match[0];
      const key = found.toLowerCase();
      if (!seen.has(key)) {
        seen.add(key);
        hits.push({ rule, match: found });
      }
      if (hits.length >= 20) return hits;
    }
  }
  return hits;
}

export function secretHits(text, secrets) {
  const value = String(text ?? "");
  const rules = [];
  const key = cleanSecret(secrets?.kimiApiKey);
  const friends = cleanSecret(secrets?.webhookFriends);
  const dev = cleanSecret(secrets?.webhookDev);
  if (key.length >= 8 && value.includes(key)) rules.push("api-key");
  if (friends.length >= 8 && value.includes(friends)) rules.push("webhook-friends");
  if (dev.length >= 8 && value.includes(dev)) rules.push("webhook-dev");
  if (/sk-[A-Za-z0-9]{16,}/.test(value)) rules.push("sk-token");
  return rules;
}
