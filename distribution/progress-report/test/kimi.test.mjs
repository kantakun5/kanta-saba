import assert from "node:assert/strict";
import test from "node:test";
import { kimiChat, kimiMessages, stripFences } from "../kimi.mjs";

function jsonResponse(status, body) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json" },
  });
}

test("strips a fenced Kimi reply", () => {
  assert.equal(stripFences("```json\nhello\n```"), "hello");
  assert.equal(stripFences("  plain  "), "plain");
  assert.equal(stripFences("```markdown\nline\n```"), "line");
});

test("adds one rewrite user message after the first draft", () => {
  const messages = kimiMessages("system", { audience: "friends" }, {
    previous: "draft B-062",
    hits: [{ rule: "batch-id", match: "B-062" }],
  });
  assert.deepEqual(messages.map((message) => message.role), ["system", "user", "assistant", "user"]);
  assert.match(messages[3].content, /B-062/);
  assert.match(messages[3].content, /書き直してください/);
  assert.equal(JSON.parse(messages[1].content).audience, "friends");
});

test("retries Kimi once on 500, 429, and network errors", async () => {
  for (const status of [500, 429]) {
    let n = 0;
    const text = await kimiChat({
      base: "https://api.moonshot.ai/v1/",
      model: "kimi-k2.7-code",
      apiKey: "test-key",
      messages: [{ role: "user", content: "hi" }],
      fetch: async (url, init) => {
        n += 1;
        assert.equal(url, "https://api.moonshot.ai/v1/chat/completions");
        assert.equal(init.headers.Authorization, "Bearer test-key");
        assert.equal(init.signal.aborted, false);
        if (n === 1) return new Response("nope", { status });
        return jsonResponse(200, { choices: [{ message: { content: "```\nhello\n```" } }] });
      },
    });
    assert.equal(text, "hello");
    assert.equal(n, 2);
  }

  let network = 0;
  const recovered = await kimiChat({
    base: "https://api.moonshot.ai/v1",
    model: "kimi-k2.7-code",
    apiKey: "test-key",
    messages: [],
    fetch: async () => {
      network += 1;
      if (network === 1) throw new TypeError("network down");
      return jsonResponse(200, { choices: [{ message: { content: "ok" } }] });
    },
  });
  assert.equal(recovered, "ok");
  assert.equal(network, 2);
});

test("does not retry Kimi on 400 or an empty reply", async () => {
  let bad = 0;
  await assert.rejects(
    () => kimiChat({
      base: "https://api.moonshot.ai/v1",
      model: "m",
      apiKey: "k",
      messages: [],
      fetch: async () => {
        bad += 1;
        return new Response("no", { status: 400 });
      },
    }),
    /Kimi HTTP 400/,
  );
  assert.equal(bad, 1);

  let empty = 0;
  await assert.rejects(
    () => kimiChat({
      base: "https://api.moonshot.ai/v1",
      model: "m",
      apiKey: "k",
      messages: [],
      fetch: async () => {
        empty += 1;
        return jsonResponse(200, { choices: [{ message: { content: "```\n```" } }] });
      },
    }),
    /missing content/,
  );
  assert.equal(empty, 1);
});

test("stops after a second 5xx", async () => {
  let n = 0;
  await assert.rejects(
    () => kimiChat({
      base: "https://api.moonshot.ai/v1",
      model: "m",
      apiKey: "k",
      messages: [],
      fetch: async () => {
        n += 1;
        return new Response("down", { status: 502 });
      },
    }),
    /Kimi HTTP 502/,
  );
  assert.equal(n, 2);
});
