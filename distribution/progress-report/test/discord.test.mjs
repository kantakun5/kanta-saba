import assert from "node:assert/strict";
import test from "node:test";
import { buildPayload, planMessages, postDiscord, splitContent, withWait } from "../discord.mjs";

test("splits on paragraphs, then lines, then a hard cut", () => {
  assert.deepEqual(splitContent("hello\n\nworld", 2000), ["hello\n\nworld"]);
  assert.equal(splitContent("あ".repeat(2000), 2000)[0].length, 2000);

  const para = "あ".repeat(1500);
  assert.deepEqual(splitContent(`${para}\n\n${para}`, 2000), [para, para]);
  assert.deepEqual(splitContent(`${para}\r\n\r\n${para}`, 2000), [para, para]);

  const line = "い".repeat(800);
  const packed = splitContent([line, line, line].join("\n"), 2000);
  assert.deepEqual(packed, [`${line}\n${line}`, line]);

  const cut = splitContent("う".repeat(4500), 2000);
  assert.deepEqual(cut.map((chunk) => chunk.length), [2000, 2000, 500]);
  assert.ok(splitContent(`${"え".repeat(1990)}\n${"お".repeat(50)}`, 2000).every((chunk) => chunk.length <= 2000));
});

test("builds payload_json with mentions cleared and attachments on the first message only", () => {
  const files = Array.from({ length: 12 }, (_, index) => ({
    filename: `${index}.png`,
    bytes: Buffer.from([index]),
  }));
  const text = `${"a".repeat(20)}\n\n${"b".repeat(20)}`;
  const messages = planMessages(text, files, 30);
  assert.equal(messages.length, 2);
  assert.equal(messages[0].files.length, 10);
  assert.equal(messages[1].files.length, 0);
  const first = buildPayload(messages[0].content, messages[0].files);
  const second = buildPayload(messages[1].content, messages[1].files);
  assert.equal(first.username, "Fugu 進捗");
  assert.deepEqual(first.allowed_mentions, { parse: [] });
  assert.equal(first.attachments.length, 10);
  assert.equal(first.attachments[0].id, 0);
  assert.equal(first.attachments[9].filename, "9.png");
  assert.equal(Object.hasOwn(second, "attachments"), false);
  assert.deepEqual(withWait("https://example/hook"), "https://example/hook?wait=true");
  assert.deepEqual(withWait("https://example/hook?foo=1"), "https://example/hook?foo=1&wait=true");
});

test("posts multipart payload_json and retries a 429 once", async () => {
  const calls = [];
  const waits = [];
  let n = 0;
  const fetch = async (url, init) => {
    n += 1;
    calls.push({ url: String(url), form: init.body });
    if (n === 1) {
      return new Response(JSON.stringify({ retry_after: 0.5 }), {
        status: 429,
        headers: { "content-type": "application/json" },
      });
    }
    return new Response(JSON.stringify({ id: "999" }), {
      status: 200,
      headers: { "content-type": "application/json" },
    });
  };
  const posted = await postDiscord({
    url: "https://discord.example/api/webhooks/1/token",
    text: 'say "hi"',
    files: [
      { filename: "01-売却前.png", bytes: Buffer.from("one"), contentType: "image/png" },
      { filename: "02-grow.png", bytes: Buffer.from("two"), contentType: "image/png" },
    ],
    fetch,
    sleep: async (ms) => {
      waits.push(ms);
    },
  });
  assert.deepEqual(posted.ids, ["999"]);
  assert.deepEqual(waits, [500]);
  assert.equal(calls[0].url, "https://discord.example/api/webhooks/1/token?wait=true");
  const payload = JSON.parse(calls[1].form.get("payload_json"));
  assert.equal(payload.content, 'say "hi"');
  assert.equal(payload.username, "Fugu 進捗");
  assert.deepEqual(payload.allowed_mentions, { parse: [] });
  assert.deepEqual(payload.attachments, [
    { id: 0, filename: "01-売却前.png" },
    { id: 1, filename: "02-grow.png" },
  ]);
  assert.equal(calls[1].form.get("files[0]").name, "01-売却前.png");
  assert.equal(calls[1].form.get("files[1]").name, "02-grow.png");
  assert.equal(calls[1].form.get("files[0]").type, "image/png");
});

test("puts attachments only on the first Discord message", async () => {
  const seen = [];
  const fetch = async (url, init) => {
    seen.push(JSON.parse(init.body.get("payload_json")));
    assert.equal(String(url), "https://discord.example/hook?thread_id=1&wait=true");
    return new Response(JSON.stringify({ id: `m${seen.length}` }), { status: 200 });
  };
  const posted = await postDiscord({
    url: "https://discord.example/hook?thread_id=1",
    text: `${"a".repeat(20)}\n\n${"b".repeat(20)}`,
    files: [{ filename: "01.png", bytes: Buffer.from("x") }],
    fetch,
    sleep: async () => {},
    limit: 30,
  });
  assert.deepEqual(posted.ids, ["m1", "m2"]);
  assert.equal(seen[0].attachments.length, 1);
  assert.equal(Object.hasOwn(seen[1], "attachments"), false);
  assert.equal(seen[0].allowed_mentions.parse.length, 0);
  assert.equal(String(posted.messages[0].content).length <= 30, true);
});

test("does not retry Discord after a second 429", async () => {
  let n = 0;
  const fetch = async () => {
    n += 1;
    return new Response(JSON.stringify({ retry_after: 0 }), { status: 429 });
  };
  await assert.rejects(
    () => postDiscord({
      url: "https://discord.example/hook",
      text: "hello",
      files: [],
      fetch,
      sleep: async () => {},
    }),
    /Discord HTTP 429/,
  );
  assert.equal(n, 2);
});
