import fs from "node:fs";
import path from "node:path";

export function cleanSecret(value) {
  if (value == null) return "";
  let text = String(value);
  if (text.charCodeAt(0) === 0xfeff) text = text.slice(1);
  return text.trim();
}

function readFileSecret(file) {
  try {
    return cleanSecret(fs.readFileSync(file, "utf8"));
  } catch {
    return "";
  }
}

function fromEnvOrFile(envValue, fileValue) {
  const fromEnv = cleanSecret(envValue);
  if (fromEnv) return fromEnv;
  return cleanSecret(fileValue);
}

export function loadSecrets(root, env = {}) {
  const dir = path.join(root, "secrets", "progress-report");
  return {
    kimiApiKey: fromEnvOrFile(env.KIMI_API_KEY, readFileSecret(path.join(dir, "kimi-api-key.txt"))),
    webhookFriends: fromEnvOrFile(
      env.FUGU_WEBHOOK_FRIENDS,
      readFileSecret(path.join(dir, "discord-webhook-friends.url")),
    ),
    webhookDev: fromEnvOrFile(
      env.FUGU_WEBHOOK_DEV,
      readFileSecret(path.join(dir, "discord-webhook-dev.url")),
    ),
  };
}

export function secretNeedles(secrets) {
  return [secrets?.kimiApiKey, secrets?.webhookFriends, secrets?.webhookDev]
    .map((value) => cleanSecret(value))
    .filter((value) => value.length >= 8);
}
