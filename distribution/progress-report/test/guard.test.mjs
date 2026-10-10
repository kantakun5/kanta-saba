import assert from "node:assert/strict";
import test from "node:test";
import { friendsDenyHits, secretHits } from "../guard.mjs";

function rules(text) {
  return friendsDenyHits(text).map((hit) => hit.rule);
}

test("flags friends deny patterns", () => {
  const samples = [
    ["batch B-062 done", "batch-id"],
    ["see b-001", "batch-id"],
    ["module fugu-holdings", "module"],
    ["Fugu-Potions", "module"],
    ["path C:\\Users\\me", "drive-path"],
    ["go to https://example.com", "url"],
    ["HTTP://X", "url"],
    ["read Foo.java today", "extension"],
    ["out.YML", "extension"],
    ["note.json", "extension"],
    ["script.ps1", "extension"],
    ["ask Jev", "jev"],
    ["TypeSafe", "typesafe"],
    ["use Kimi", "kimi"],
    ["model kimi-k2.7-code", "kimi"],
    ["via Moonshot", "moonshot"],
    ["host api.moonshot.ai", "moonshot"],
    ["op kanntakun05", "kanntakun05"],
    ["op poterian0818", "poterian0818"],
    ["op kantatest", "kantatest"],
    ["hello sato today", "sato"],
    ["名前は SATO", "sato"],
    ["これはsatoです", "sato"],
    ["op ttmhs417", "ttmhs417"],
    ["bot fugubot joined", "fugubot"],
    ["join fugubot1", "fugubot"],
    ["the token is hidden", "token"],
    ["an API key", "api-key"],
    ["api_key", "api-key"],
    ["ApiKey", "api-key"],
  ];
  for (const [text, rule] of samples) {
    assert.ok(rules(text).includes(rule), `${rule} should match ${text}`);
  }
});

test("does not flag words inside other words or lookalike paths", () => {
  const samples = [
    "satoumi",
    "SatoUmi",
    "disator",
    "jevons",
    "typesafeconfig",
    "tokenizer",
    "mytoken",
    "xapikey",
    "fugu_holdings",
    "just fugu",
    "B-06",
    "file.jsonl",
    "file.markdown",
    "example.com",
    "C:/Users/me",
  ];
  for (const text of samples) {
    assert.deepEqual(friendsDenyHits(text), [], text);
  }
});

test("secret guard matches keys, webhook urls, and sk tokens only", () => {
  const secrets = {
    kimiApiKey: "kimi-test-secret-value",
    webhookFriends: "https://discord.example/api/webhooks/111/friendssecretvalue",
    webhookDev: "https://discord.example/api/webhooks/222/devsecretvaluexxxx",
  };
  assert.deepEqual(secretHits("kimi-test-secret-value", secrets), ["api-key"]);
  assert.deepEqual(secretHits(secrets.webhookFriends, secrets), ["webhook-friends"]);
  assert.deepEqual(secretHits(secrets.webhookDev, secrets), ["webhook-dev"]);
  assert.deepEqual(secretHits("prefix sk-ABCDEFGHIJKLMNOP", secrets), ["sk-token"]);
  assert.deepEqual(secretHits("sk-ABCDEFGHIJKLMNO", secrets), []);
  assert.deepEqual(secretHits("ordinary progress", secrets), []);
  assert.deepEqual(secretHits("abcd", { kimiApiKey: "abcd" }), []);
});
